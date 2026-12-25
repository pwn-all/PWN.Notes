package com.pwnall.note

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.StatFs
import android.os.storage.StorageManager
import android.system.ErrnoException
import android.system.OsConstants
import com.pwnall.note.vault.Space
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Откуда можно читать с любого места: запись хранилища, байты в памяти или временный файл. */
interface RandomSource : Closeable {
    val size: Long

    /** Сколько прочитано; 0 — конец. */
    fun read(position: Long, into: ByteArray, offset: Int, count: Int): Int

    override fun close() = Unit
}

/** Расшифрованное в памяти. Как и запись хранилища, читается только в сеансе [vault]: дескриптор у чужого просмотрщика его переживает. */
class BytesSource(private val bytes: ByteArray, private val vault: Vault) : RandomSource {
    override val size: Long get() = bytes.size.toLong()

    override fun read(position: Long, into: ByteArray, offset: Int, count: Int): Int {
        if (Vault.current !== vault) {
            close()
            throw LockedException()
        }
        if (position >= bytes.size) return 0
        val take = minOf(count.toLong(), bytes.size - position).toInt()
        bytes.copyInto(into, offset, position.toInt(), position.toInt() + take)
        return take
    }

    override fun close() = bytes.fill(0)
}

/** Запись хранилища: вложение читается блоками прямо из контейнера, без копии на диске. */
class RecordSource(private val stream: Space.RecordStream) : RandomSource {
    override val size: Long get() = stream.length

    override fun read(position: Long, into: ByteArray, offset: Int, count: Int): Int {
        if (position >= size) return 0
        stream.seek(position)
        var done = 0
        while (done < count) {
            val read = stream.read(into, offset + done, count - done)
            if (read < 0) break
            done += read
        }
        return done
    }

    override fun close() = stream.close()
}

/**
 * Дескриптор поверх [RandomSource] через `openProxyFileDescriptor`: проигрыватель, чужой просмотрщик и
 * декодер читают «файл», которого на диске нет. Ответы идут из своего потока; источник закрывается,
 * когда дескриптор отпустит последний, кто его держал, а если дескриптор не открылся — сразу.
 */
object ProxyFd {
    private val handler by lazy { Handler(HandlerThread("vault-fd").apply { start() }.looper) }

    fun read(context: Context, source: RandomSource): ParcelFileDescriptor = try {
        open(context, ParcelFileDescriptor.MODE_READ_ONLY, object : ProxyFileDescriptorCallback() {
            override fun onGetSize(): Long = source.size

            override fun onRead(offset: Long, size: Int, data: ByteArray): Int = guarded { source.read(offset, data, 0, size) }

            override fun onRelease() = runCatching { source.close() }.let { }
        })
    } catch (e: Throwable) {
        // onRelease не придёт: поток записи остался бы в списке открытых у пространства.
        runCatching { source.close() }
        throw e
    }

    /**
     * Дескриптор на чтение и запись во временный файл: для снимка камеры и печати. Медиасерверу (MediaRecorder)
     * он не годится — в appfuse SELinux пускает его только читать; запись с микрофона идёт через pipe.
     */
    fun readWrite(context: Context, file: EphemeralFile, mode: Int = ParcelFileDescriptor.MODE_READ_WRITE): ParcelFileDescriptor =
        open(context, mode, object : ProxyFileDescriptorCallback() {
            override fun onGetSize(): Long = file.size

            override fun onRead(offset: Long, size: Int, data: ByteArray): Int = guarded { file.read(offset, data, 0, size) }

            override fun onWrite(offset: Long, size: Int, data: ByteArray): Int = guarded { file.write(offset, data, 0, size); size }

            override fun onFsync() = guarded { file.fsync() }

            override fun onRelease() = Unit
        })

    private fun open(context: Context, mode: Int, callback: ProxyFileDescriptorCallback): ParcelFileDescriptor =
        context.getSystemService(StorageManager::class.java).openProxyFileDescriptor(mode, callback, handler)

    private inline fun <T> guarded(block: () -> T): T = try {
        block()
    } catch (e: Exception) {
        throw ErrnoException("vault", OsConstants.EIO)
    }
}

/** Запись [count] байт: не вышла, потому что свободно меньше ([free]), — [Space.NoSpaceException], а не «файл не читается». */
internal inline fun <T> orNoSpace(free: () -> Long, count: Int, write: () -> T): T = try {
    write()
} catch (e: IOException) {
    throw if (free() < count) Space.NoSpaceException() else e
}

/**
 * Временный файл, которого на диске открытым текстом нет: AES-CTR под ключом, живущим только в памяти
 * процесса. Счётчик — по позиции, поэтому читать и писать можно с любого места: чужая камера пишет
 * через дескриптор так, как ей удобно.
 *
 * Закрытый файл пуст: чтение и запись бросают [IOException], а [truncate], [fsync] и повторный [close]
 * не делают ничего. Так поздний колбэк камеры или запись через ещё не отпущенный дескриптор не роняют
 * приложение.
 *
 * shortcut: перезапись того же места под тем же ключом (камера с «wt») сначала меняет ключ — [truncate].
 */
class EphemeralFile(context: Context) : RandomSource {
    private val file = File(dir(context), "e-${UUID.randomUUID()}")
    // Не сам файл: кэш система чистит и при открытом, а спросить о месте по стёртому пути нельзя.
    private val disk = context.cacheDir.path
    private val channel = RandomAccessFile(file, "rw").channel
    private var key = random(32)
    private var iv = random(16)
    private var closed = false

    @Volatile
    override var size = 0L
        private set

    @Synchronized
    override fun read(position: Long, into: ByteArray, offset: Int, count: Int): Int {
        ensureOpen()
        if (position >= size) return 0
        val take = minOf(count.toLong(), size - position).toInt()
        val raw = ByteArray(take)
        val buffer = ByteBuffer.wrap(raw)
        var at = position
        while (buffer.hasRemaining()) {
            val read = channel.read(buffer, at)
            if (read < 0) throw IOException("временный файл короче записанного")
            at += read
        }
        crypt(position, raw, 0, take, into, offset)
        raw.fill(0)
        return take
    }

    @Synchronized
    fun write(position: Long, from: ByteArray, offset: Int, count: Int) {
        ensureOpen()
        if (count == 0) return
        // Запись дальше конца: пропущенное — нули, как в обычном файле, а не расшифрованная пустота диска.
        val zeros = ByteArray(minOf(position - size, CHUNK.toLong()).coerceAtLeast(0).toInt())
        while (size < position) write(size, zeros, 0, minOf(position - size, zeros.size.toLong()).toInt())
        val sealed = ByteArray(count)
        crypt(position, from, offset, count, sealed, 0)
        val buffer = ByteBuffer.wrap(sealed)
        var at = position
        while (buffer.hasRemaining()) at += orNoSpace({ StatFs(disk).availableBytes }, buffer.remaining()) { channel.write(buffer, at) }
        if (position + count > size) size = position + count
    }

    /** Файл снова пуст, и под новым ключом: старые байты на диске больше ничем не связаны с новыми. */
    @Synchronized
    fun truncate() {
        if (closed) return
        key.fill(0)
        key = random(32)
        iv = random(16)
        channel.truncate(0)
        size = 0
    }

    @Synchronized
    fun fsync() {
        if (!closed) channel.force(false)
    }

    fun fd(context: Context, mode: Int = ParcelFileDescriptor.MODE_READ_WRITE): ParcelFileDescriptor = ProxyFd.readWrite(context, this, mode)

    fun inputStream(): InputStream = object : InputStream() {
        private var position = 0L

        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) <= 0) -1 else one[0].toInt() and 255
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            val read = this@EphemeralFile.read(position, b, off, len)
            if (read <= 0) return -1
            position += read
            return read
        }
    }

    fun outputStream(): OutputStream = object : OutputStream() {
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

        override fun write(b: ByteArray, off: Int, len: Int) = this@EphemeralFile.write(size, b, off, len)
    }

    private fun crypt(position: Long, src: ByteArray, srcOffset: Int, count: Int, dst: ByteArray, dstOffset: Int) {
        val counter = iv.copyOf()
        var carry = position / 16
        for (i in 15 downTo 0) {
            if (carry == 0L) break
            val sum = (counter[i].toLong() and 255) + (carry and 255)
            counter[i] = sum.toByte()
            carry = (carry ushr 8) + (sum ushr 8)
        }
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(counter))
        val skip = (position % 16).toInt()
        if (skip > 0) cipher.update(ByteArray(skip))
        cipher.doFinal(src, srcOffset, count, dst, dstOffset)
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        key.fill(0)
        size = 0
        runCatching { channel.close() }
        file.delete()
    }

    private fun ensureOpen() {
        if (closed) throw IOException("временный файл закрыт")
    }

    companion object {
        private val random = SecureRandom()

        private fun random(count: Int) = ByteArray(count).also { random.nextBytes(it) }

        fun dir(context: Context): File = File(context.cacheDir, "ephemeral").apply { mkdirs() }
    }
}
