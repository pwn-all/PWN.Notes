package com.pwnall.note

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Канал «экран — камера»: данные едут пачкой пронумерованных QR-кадров.
 *
 * Принцип тот же, что у libcimbar: кадр самодостаточен (в заголовке лежит свой номер, общее
 * число и контрольная сумма), отправитель крутит их по кругу бесконечно, приёмник собирает в
 * любом порядке и за сколько угодно оборотов. Потерянный кадр не рвёт передачу — он просто
 * приедет на следующем витке, поэтому обратный канал не нужен вовсе.
 *
 * shortcut: fountain-кодов (LT/wirehair, как в самом libcimbar) здесь нет — они экономят
 * лишний виток, но тянут за собой декодер с распространением доверия. Если скорости станет
 * не хватать, начинать надо с них, а не с плотности кадра.
 *
 * Кадр: `'Z' | версия кадра | поток (2) | номер (2) | всего (2) | CRC32 куска (4) | кусок`.
 * Номер потока — первые два байта SHA-256 сжатого пакета: кадры двух разных передач
 * никогда не смешаются в один пакет, даже если камера поймает и те, и другие.
 */

private const val QR_MAGIC = 'Z'.code.toByte()
private const val QR_HEADER = 12

/**
 * Версия формата кадра, а не протокола ([SYNC_VERSION]): кадр не менялся с первого выпуска. Пока она
 * та же, старое приложение собирает поток до конца и говорит о чужой версии описи, а не ищет код вечно.
 */
private const val QR_VERSION = 1

/**
 * Сколько байт может развернуть gzip. Кадры приходят с чужого экрана, и килобайты нулей в gzip-бомбе
 * иначе разворачивались бы, пока не кончится память. Опись — десятки байт на заметку, 16 МиБ хватит на
 * сотню тысяч. Пакету предел ставит время под камерой: 128 МиБ даже со сжатием — часы съёмки.
 */
const val MANIFEST_LIMIT = 16 shl 20
const val PACKAGE_LIMIT = 128 shl 20

/**
 * Байт данных в кадре. 1212 байт с заголовком — это QR версии 25 (117 модулей) при ECC L:
 * на кадре камеры 1920x1080 это около семи пикселей на модуль, читается уверенно, а кадров
 * на ту же фотографию уходит в полтора раза меньше.
 */
const val QR_CHUNK = 1200

/**
 * Сколько показывать один кадр. 200 мс — это ~6 кадров камеры на каждый QR: даже если половина
 * смазана или поймана в момент перерисовки, кадр всё равно прочитается с первого витка.
 * shortcut: подобрано на глаз, узкое место — камера и автофокус, а не кодек.
 */
const val QR_FRAME_MS = 200L

/** Максимум кадров: номер и общее число лежат в двух байтах. 65535 x 1200 байт — около 78 МБ ([fitsFrames]). */
private const val QR_MAX_FRAMES = 65_535

/**
 * ISO-8859-1 и в кодере, и в декодере: байт 0..255 становится ровно одним символом и обратно.
 * Без этой подсказки zxing угадывает кодировку по содержимому и портит двоичные данные.
 */
private val encodeHints = mapOf(
    EncodeHintType.CHARACTER_SET to "ISO-8859-1",
    EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.L,
    EncodeHintType.MARGIN to 2,
)

private val decodeHints = mapOf(DecodeHintType.CHARACTER_SET to "ISO-8859-1")

/** Буфер сразу под размер входа: фотографии и звук не сжимаются, а рост удвоением копирует их заново. */
fun gzip(bytes: ByteArray): ByteArray = ByteArrayOutputStream(bytes.size).also { out ->
    GZIPOutputStream(out).use { it.write(bytes) }
}.toByteArray()

/**
 * null, если это не gzip, он побит или разворачивается больше чем в [limit] байт. Контрольную сумму
 * проверяет сам GZIPInputStream.
 */
fun gunzip(bytes: ByteArray, limit: Int): ByteArray? = runCatching {
    GZIPInputStream(bytes.inputStream()).use { input ->
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var read = input.read(buffer)
        while (read >= 0) {
            if (read > limit - out.size()) return null
            out.write(buffer, 0, read)
            read = input.read(buffer)
        }
        out.toByteArray()
    }
}.getOrNull()

/**
 * Пакет к отправке: сжать, затем зашифровать ключом сеанса. Именно в таком порядке —
 * шифротекст не сжимается.
 */
fun packStream(plain: ByteArray, key: ByteArray?): ByteArray {
    val zipped = gzip(plain)
    return if (key == null) zipped else Crypto.encrypt(key.asKey(), zipped)
}

/**
 * Обратный разбор с [from]-го байта (зашифрованного: перед ним ключ отправителя, [openPackage]). null — чужой
 * ключ, битые данные, мусор вместо пакета или больше [limit] байт.
 */
fun unpackStream(blob: ByteArray, key: ByteArray?, limit: Int = PACKAGE_LIMIT, from: Int = 0): ByteArray? {
    require(key != null || from == 0)
    val zipped = if (key == null) blob else Crypto.decrypt(key.asKey(), blob, from) ?: return null
    return gunzip(zipped, limit)
}

/** Один кадр канала. */
class QrFrame(val stream: Int, val seq: Int, val total: Int, val chunk: ByteArray)

private fun ByteArray.putShort(at: Int, value: Int) {
    this[at] = (value ushr 8).toByte()
    this[at + 1] = value.toByte()
}

private fun ByteArray.getShort(at: Int): Int =
    (this[at].toInt() and 0xFF shl 8) or (this[at + 1].toInt() and 0xFF)

private fun crc(chunk: ByteArray): Int = CRC32().apply { update(chunk) }.value.toInt()

/**
 * Пакет, нарезанный на кадры. Номер потока считается по самому пакету, поэтому он одинаков на
 * всех витках. Кадр собирается в момент показа: пакет с фотографиями и так занимает мегабайты,
 * держать в памяти его второй экземпляр в виде готовых кадров незачем.
 */
class FrameStream(private val blob: ByteArray, private val chunk: Int = QR_CHUNK) {

    val stream: Int = streamIdOf(blob)

    val total: Int = ((blob.size + chunk - 1) / chunk).also {
        require(it in 1..QR_MAX_FRAMES) { "кадров $it" }
    }

    fun frame(seq: Int): ByteArray {
        val from = seq * chunk
        val part = blob.copyOfRange(from, minOf(from + chunk, blob.size))
        return ByteArray(QR_HEADER + part.size).also { frame ->
            frame[0] = QR_MAGIC
            frame[1] = QR_VERSION.toByte()
            frame.putShort(2, stream)
            frame.putShort(4, seq)
            frame.putShort(6, total)
            val sum = crc(part)
            frame.putShort(8, sum ushr 16 and 0xFFFF)
            frame.putShort(10, sum and 0xFFFF)
            part.copyInto(frame, QR_HEADER)
        }
    }
}

/**
 * Уместится ли пакет в кадры ([QR_MAX_FRAMES]). Не уместится — [FrameStream] не собрать, а это
 * всего пара часовых записей.
 */
fun fitsFrames(blob: ByteArray, chunk: Int = QR_CHUNK): Boolean = fitsFrames(blob.size.toLong(), chunk)

/** То же по размеру в байтах: прикинуть, не собирая пакета, — собранный он уже держит память. */
fun fitsFrames(size: Long, chunk: Int = QR_CHUNK): Boolean = (size + chunk - 1) / chunk in 1L..QR_MAX_FRAMES.toLong()

fun buildFrames(blob: ByteArray, chunk: Int = QR_CHUNK): List<ByteArray> =
    FrameStream(blob, chunk).let { stream -> (0 until stream.total).map { stream.frame(it) } }

private fun streamIdOf(blob: ByteArray): Int {
    val digest = MessageDigest.getInstance("SHA-256").digest(blob)
    return (digest[0].toInt() and 0xFF shl 8) or (digest[1].toInt() and 0xFF)
}

/** null — это не наш кадр или он побит: чужие QR-коды и помехи отсеиваются здесь. */
fun parseFrame(raw: ByteArray): QrFrame? {
    if (raw.size <= QR_HEADER || raw[0] != QR_MAGIC || raw[1].toInt() != QR_VERSION) return null
    val seq = raw.getShort(4)
    val total = raw.getShort(6)
    if (total == 0 || seq >= total) return null
    val chunk = raw.copyOfRange(QR_HEADER, raw.size)
    val sum = (raw.getShort(8) shl 16) or raw.getShort(10)
    if (sum != crc(chunk)) return null
    return QrFrame(raw.getShort(2), seq, total, chunk)
}

/**
 * Сборка пакета из кадров. Кадры принимаются в любом порядке и с любым числом повторов;
 * кадр из другой передачи начинает сборку заново, а не подмешивается в текущую.
 */
class FrameCollector {
    private var chunks: Array<ByteArray?> = emptyArray()

    var stream = -1
        private set

    var total = 0
        private set

    var received = 0
        private set

    val complete: Boolean get() = total > 0 && received == total

    /** true — кадр оказался новым. */
    fun accept(frame: QrFrame): Boolean {
        if (frame.stream != stream || frame.total != total) {
            stream = frame.stream
            total = frame.total
            chunks = arrayOfNulls(frame.total)
            received = 0
        }
        if (chunks[frame.seq] != null) return false
        chunks[frame.seq] = frame.chunk
        received++
        return true
    }

    fun blob(): ByteArray? {
        if (!complete) return null
        val out = ByteArrayOutputStream()
        chunks.forEach { out.write(it ?: return null) }
        return out.toByteArray()
    }
}

/** Кадр → матрица модулей QR: один модуль = один пиксель, масштабирует уже экран. */
fun qrMatrix(frame: ByteArray): BitMatrix = QRCodeWriter()
    .encode(String(frame, Charsets.ISO_8859_1), BarcodeFormat.QR_CODE, 1, 1, encodeHints)

/** Снимок камеры → байты кадра. null — в кадре нет читаемого QR. */
fun decodeQr(bitmap: BinaryBitmap, reader: QRCodeReader): ByteArray? = runCatching {
    reader.decode(bitmap, decodeHints).text.toByteArray(Charsets.ISO_8859_1)
}.getOrNull().also { reader.reset() }
