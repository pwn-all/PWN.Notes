package com.pwnall.note

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.room.withTransaction
import com.pwnall.note.ui.hasClearPixels
import com.pwnall.note.vault.Container
import com.pwnall.note.vault.Space
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.DecodeSequenceMode
import kotlinx.serialization.json.decodeToSequence
import java.io.Closeable
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.spec.GCMParameterSpec
import kotlin.coroutines.resume

/**
 * Заголовок зашифрованной копии: magic | итерации PBKDF2 (4) | salt (16) | префикс nonce (7), дальше куски STREAM
 * ([Sealing]). Заголовок целиком — AAD каждого куска: подменённые итерации или соль не дадут ни байта.
 */
const val EXPORT_MAGIC = "NOTESBK3"

/** Копия 4.0: `magic | итерации (4) | salt (16) | iv (12) | AES-256-GCM(zip)` одним куском — читается, но не пишется. */
const val EXPORT_MAGIC_V2 = "NOTESBK2"

/** Копия прежних выпусков: без числа итераций в заголовке, ключ на [OLD_PBKDF2_ITERATIONS]. */
const val OLD_EXPORT_MAGIC = "NOTESBK1"

/** Кусок STREAM: GCM на Android (Conscrypt) держит всё до doFinal в памяти, поэтому шифруем частями. */
private const val SEAL_CHUNK = 64 * 1024
private const val SEAL_TAG = 16
private const val SEAL_PREFIX = 7
private const val SALT_BYTES = 16

/** Версия содержимого копии (`manifest.json`): по ней восстановление сверяет, всё ли доехало. */
private const val BACKUP_FORMAT = 3

/**
 * Всё, что копия пространства возвращает на другом телефоне: заметки (и корзина), история, папки, настройки
 * пространства и вложения — по именам из его хранилища. Ключи телефона (Keystore, отпечаток) сюда не входят:
 * копия открывается паролем на любом телефоне, а «открывать по отпечатку» включают там заново. Из настроек
 * возвращается только вид ([RESTORED_PREFS]), а место напоминания защищённой заметки в копию не едет ([portable]).
 */
class BackupContent(
    val notes: List<Note>,
    /** По версии за раз: их до [REVISIONS] на заметку, и вся история в памяти телефона может не поместиться ([History]). */
    val revisions: Iterable<Revision> = emptyList(),
    val folders: List<Folder> = emptyList(),
    val prefs: Map<String, String> = emptyMap(),
    val attachments: List<String> = namesOf(notes.map { it.media }, emptyList()),
    /**
     * Записей, которых в копии нет: не прочитавшиеся при открытии ([Vault.unreadableRecords]) и целая история заметок,
     * чья запись среди них, — без своей заметки она в копию не едет.
     */
    val damaged: Int = 0,
) : Closeable {
    override fun close() {
        (revisions as? Closeable)?.close()
    }
}

/** Версии заметок в стороне от памяти, в том же виде, что и в копии: списком в зашифрованном временном файле. */
private class History(private val file: EphemeralFile) : Iterable<Revision>, Closeable by file {
    override fun iterator(): Iterator<Revision> =
        if (file.size == 0L) emptyList<Revision>().iterator() else file.inputStream().buffered(COPY_CHUNK).readList<Revision>().iterator()

    /** Куда писать список; прежний стёрт. */
    fun output(): OutputStream {
        file.truncate()
        return file.outputStream().buffered(COPY_CHUNK)
    }
}

/** Список в JSON по элементу, как их отдаёт [each]: одной строкой вся история большой книжки в память не помещается. */
private inline fun <reified T> OutputStream.writeList(each: ((T) -> Unit) -> Unit) {
    var sign = '['
    each { item ->
        write(sign.code)
        sign = ','
        write(json.encodeToString(item).toByteArray())
    }
    if (sign == '[') write('['.code)
    write(']'.code)
}

/**
 * Список из JSON по элементу. Предел памяти — четверть кучи — на каждый: в него, а не в конец памяти, упирается бомба.
 * [whole] — и половина кучи на весь список: его элементы остаются в памяти все.
 */
@OptIn(ExperimentalSerializationApi::class)
private inline fun <reified T> InputStream.readList(whole: Boolean = false): Sequence<T> {
    val portion = Portion(this, whole)
    return json.decodeToSequence<T>(portion, DecodeSequenceMode.ARRAY_WRAPPED).onEach { portion.taken = 0 }
}

private class Portion(input: InputStream, private val whole: Boolean = false) : FilterInputStream(input) {
    var taken = 0L
    private var total = 0L

    override fun read(): Int = super.read().also { if (it >= 0) take(1) }

    override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { take(it) }

    private fun take(count: Int) {
        taken += count
        total += count
        val heap = Runtime.getRuntime().maxMemory()
        if (taken > heap / 4 || whole && total > heap / 2) throw ArchiveTooBig()
    }
}

/**
 * Настройки, которые восстановление вправе принести: вид и привычки. Замок, скрытие из «Недавних», напоминания
 * и виджет вне хранилища, движок речи и модели сюда не входят: копия бывает чужой или из пространства с другими
 * правилами, и незаданное здесь — это умолчание, которое человек видит в настройках, а не пустое место.
 */
private val RESTORED_PREFS = setOf("tool_rows", "grid_view", "search_attachments", "dictation_language")

/** Фон списка ([Prefs.listBackground]) — одна настройка в четырёх ключах: снимок копии поверх здешнего цвета закрыл бы его. */
private val RESTORED_BACKGROUND = setOf("list_bg_colour", LIST_BG_PHOTO, "list_bg_opacity", "list_bg_blur")

/** Настройки копии, которые лягут в пространство с настройками [current]: только вид и только незаданные. */
internal fun restorable(prefs: Map<String, String>, current: Map<String, String>): Map<String, String> {
    val background = if (RESTORED_BACKGROUND.any { it in current }) emptySet() else RESTORED_BACKGROUND
    return prefs.filterKeys { it in RESTORED_PREFS + background && it !in current }
}

/** Опись копии — последней записью zip: что в ней должно быть, по ней же копия проверяется после записи. */
@kotlinx.serialization.Serializable
class BackupManifest(
    val format: Int = BACKUP_FORMAT,
    val notes: Int = 0,
    val revisions: Int = 0,
    val folders: Int = 0,
    val files: List<BackupFile> = emptyList(),
    /** Вложения, которых в копии нет: не прочлись или на них лишь ссылаются. Для человека, в саму опись не пишется. */
    @kotlinx.serialization.Transient val missing: List<String> = emptyList(),
    /** Заголовки защищённых заметок, чьи ещё открытые версии в копию без пароля не вошли ([exportNotes]). Тоже для человека. */
    @kotlinx.serialization.Transient val unsealed: List<String> = emptyList(),
)

@kotlinx.serialization.Serializable
class BackupFile(val name: String, val size: Long, val sha256: String) {
    fun matches(read: BackupFile?): Boolean = read != null && read.size == size && read.sha256 == sha256
}

/** Всё открытое пространство — и только оно: границы пространства копия не пересекает. Закрывает её тот, кто позвал. */
suspend fun backupOf(vault: Vault): BackupContent {
    val db = vault.db
    var history: History? = null
    try {
        // Заметки, история и имена вложений — на один миг: правка или уборка в другом окне между чтениями дала бы
        // копию, где заметка ссылается на вложение, которого в ней нет, — а с описью такая копия сходится.
        return withContext(Dispatchers.IO) { mediaLock.withLock { db.withTransaction {
            val ids = db.notes().allIds()
            val unread = vault.unreadableRecords
            val versions = History(EphemeralFile(vault.context)).also { history = it }
            versions.output().use { out -> out.writeList<Revision> { put -> ids.forEach { db.history(it).forEach(put) } } }
            BackupContent(
                notes = ids.mapNotNull { db.note(it) },
                revisions = versions,
                folders = db.folders().list(),
                prefs = vault.prefs.flow.value,
                // Кроме ничьих: среди них бывают снимки стёртых заметок и открытые копии закрытых паролем — и те, что ещё
                // держит редактор другого окна.
                attachments = vault.attachmentNames().let { all -> all - strays(vault, all, open = "").toSet() },
                damaged = unread.size + vault.space.entries().count { record ->
                    record.id !in unread && Records.historyOf(record.id)?.let { Records.note(it) in unread } == true
                },
            )
        } } }
    } catch (e: Throwable) {
        // Здесь, а не внутри: отменённая на самом возврате работа готовую копию уже никому не отдаёт.
        history?.close()
        throw e
    }
}

/** Прежний вызов: только заметки и их вложения. */
suspend fun exportNotes(
    target: OutputStream,
    notes: List<Note>,
    password: String?,
    attachment: (String) -> InputStream?,
): BackupManifest = exportNotes(target, BackupContent(notes), password, attachment)

/**
 * Бэкап: zip с `notes.json`, `revisions.json`, `folders.json`, `prefs.json`, файлами вложений и описью
 * `manifest.json`. [attachment] отдаёт байты вложения по имени из хранилища открытого пространства.
 *
 * Защищённые заметки выгружаются как есть — их тело и вложения уже зашифрованы своими паролями. [password]
 * добавляет второй слой поверх всего архива. Последний кусок дописывается явно и до возврата: ошибка записи —
 * исключение, а не «выгружено». Вложение, которого нет или блоки которого потеряны, копию не отменяет — остальное
 * тем нужнее, — но называется в [BackupManifest.missing].
 *
 * У защищённой заметки бывает открытая версия: правка, разошедшаяся с паролем с другого телефона. Закроется она, когда
 * заметку откроют ([NotesVm.seal]), а до тех пор без [password] в копию не идёт — [BackupManifest.unsealed].
 */
suspend fun exportNotes(
    target: OutputStream,
    content: BackupContent,
    password: String?,
    attachment: (String) -> InputStream?,
): BackupManifest = withContext(Dispatchers.IO) {
    val sealing = password?.let { Sealing.start(target, it) }
    val buffered = (sealing ?: target).buffered()
    val zip = ZipOutputStream(buffered)
    fun entry(name: String, bytes: ByteArray) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(bytes)
        zip.closeEntry()
    }
    val guarded = if (password == null) content.notes.filter { it.encrypted }.associateBy { it.id } else emptyMap()
    val named = (content.notes.map { "${it.media} ${it.bgPhoto}" } + listOfNotNull(content.prefs[LIST_BG_PHOTO])).toMutableList()
    // Открытые версии защищённых заметок: сами они в копию не идут, а здесь — чьи они и какие у них файлы.
    val open = LinkedHashMap<String, MutableList<String>>()
    var revisions = 0
    zip.putNextEntry(ZipEntry("notes.json"))
    zip.writeList<Note> { put -> content.notes.forEach { put(it.portable()) } }
    zip.closeEntry()
    zip.putNextEntry(ZipEntry("revisions.json"))
    zip.writeList<Revision> { put ->
        content.revisions.forEach { version ->
            if (version.noteId in guarded && version.body.startsWith("[")) {
                open.getOrPut(version.noteId) { mutableListOf() } += version.files()
            } else {
                put(version)
                revisions++
                version.media?.let { named += it }
            }
        }
    }
    zip.closeEntry()
    val attachments = content.attachments - (namedIn(open.values.flatten(), content.attachments) - namedIn(named, content.attachments))
    entry("folders.json", json.encodeToString(content.folders).toByteArray())
    entry("prefs.json", json.encodeToString(content.prefs).toByteArray())
    val missing = namesOf(named, attachments).minus(attachments.toSet()).toMutableList()
    // Снимки, звук и всё защищённое не сжимаются и так, а сжатое во много раз восстановление приняло бы за бомбу.
    zip.setLevel(java.util.zip.Deflater.NO_COMPRESSION)
    val files = attachments.distinct().mapNotNull { name ->
        // Имя из заметки, а заметка могла приехать чужая: путь в нём испортил бы архив. Читается ли вложение, надо
        // знать до начала записи zip: начатую не отменить, и в копии остался бы обрывок под именем целого.
        val source = if (validMediaName(name) && readable(name, attachment)) attachment(name) else null
        if (source == null) {
            missing += name
            return@mapNotNull null
        }
        zip.putNextEntry(ZipEntry("media/$name"))
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        val size = source.use { java.security.DigestInputStream(it, digest).copyTo(zip) }
        zip.closeEntry()
        BackupFile(name, size, digest.digest().toHex())
    }
    val manifest = BackupManifest(
        notes = content.notes.size, revisions = revisions, folders = content.folders.size, files = files, missing = missing,
        unsealed = open.keys.map { guarded.getValue(it).title },
    )
    entry("manifest.json", json.encodeToString(manifest).toByteArray())
    zip.finish()
    buffered.flush()
    sealing?.finish()
    target.flush()
    manifest
}

/** Файлы открытой версии. Прежние выпуски их у неё не писали (null) — тогда по телу. */
private fun Revision.files(): String = media ?: filesIn(body).joinToString(" ")

/** Вложение есть и читается до конца. Потерянные блоки — «нет»; прочее (замок посреди работы) — ошибка всей работы. */
internal fun readable(name: String, attachment: (String) -> InputStream?): Boolean = try {
    attachment(name)?.use { it.copyTo(NOWHERE) } != null
} catch (_: Space.LostRecordException) {
    false
}

/** Короткая опись копии — в память, с тем же пределом, что и элемент списка ([readList]). */
private fun InputStream.readListing(): String = Portion(this).readBytes().decodeToString()

/**
 * Проверка записанной копии: прочесть её заново, как прочтёт восстановление, и сверить с описью — заметки,
 * история, папки и каждое вложение по длине и SHA-256. «Файл создан» — ещё не копия.
 */
fun verifyBackup(source: InputStream, password: String?, expected: BackupManifest): Boolean = runCatching {
    val plain = openBackup(source.buffered(), password) ?: return false
    var manifest: BackupManifest? = null
    val seen = HashMap<String, BackupFile>()
    var notes = -1
    var revisions = -1
    var folders = -1
    ZipInputStream(plain).let { zip ->
        while (true) {
            val entry = zip.nextEntry ?: break
            when {
                entry.name == "notes.json" -> notes = zip.readList<Note>(whole = true).count()
                entry.name == "revisions.json" -> revisions = zip.readList<Revision>().count()
                entry.name == "folders.json" -> folders = json.decodeFromString<List<Folder>>(zip.readListing()).size
                entry.name == "manifest.json" -> manifest = json.decodeFromString<BackupManifest>(zip.readListing())
                entry.name.startsWith("media/") -> {
                    val digest = java.security.MessageDigest.getInstance("SHA-256")
                    val size = java.security.DigestInputStream(zip, digest).copyTo(NOWHERE)
                    val name = entry.name.removePrefix("media/")
                    seen[name] = BackupFile(name, size, digest.digest().toHex())
                }
            }
        }
        drain(plain)
    }
    val found = manifest ?: return false
    found.notes == expected.notes && notes == expected.notes &&
        found.revisions == expected.revisions && revisions == expected.revisions &&
        found.folders == expected.folders && folders == expected.folders &&
        expected.files.all { it.matches(seen[it.name]) }
}.getOrDefault(false)

/** Подпись записи конца каталога zip и её длина без примечания. */
private val ZIP_END = byteArrayOf('P'.code.toByte(), 'K'.code.toByte(), 5, 6)
private const val ZIP_END_BYTES = 22

/**
 * Помнит хвост прочитанного. Потоковое чтение zip не отличает архив, оборванный между записями, от целого: у
 * целого последним стоит конец каталога. Своя копия примечания к архиву не пишет, поэтому место у него одно.
 */
internal class ZipTail(input: InputStream) : java.io.FilterInputStream(input) {
    private var tail = ByteArray(0)

    /** Сколько байт архива уже прочитано. */
    var taken = 0L
        private set

    val complete: Boolean
        get() = tail.size == ZIP_END_BYTES && tail.copyOf(ZIP_END.size).contentEquals(ZIP_END)

    override fun read(): Int = super.read().also { if (it >= 0) keep(byteArrayOf(it.toByte()), 0, 1) }

    override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) keep(b, off, it) }

    override fun markSupported(): Boolean = false

    private fun keep(b: ByteArray, off: Int, count: Int) {
        taken += count
        val joined = tail + b.copyOfRange(off + maxOf(0, count - ZIP_END_BYTES), off + count)
        tail = joined.copyOfRange(maxOf(0, joined.size - ZIP_END_BYTES), joined.size)
    }
}

fun exportFileName(date: String, encrypted: Boolean): String =
    "notes-$date" + if (encrypted) ".notes" else ".zip"

/** Magic зашифрованной копии в начале файла; у простого zip его нет — null. */
private fun backupMagic(source: InputStream): String? {
    val head = ByteArray(EXPORT_MAGIC.length)
    var at = 0
    while (at < head.size) {
        val read = source.read(head, at, head.size - at)
        // Файл короче метки — не зашифрованная копия; что это, скажет разбор zip.
        if (read < 0) return null
        at += read
    }
    return head.decodeToString().takeIf { it == EXPORT_MAGIC || it == EXPORT_MAGIC_V2 || it == OLD_EXPORT_MAGIC }
}

fun isLockedBackup(source: InputStream): Boolean = backupMagic(source) != null

/**
 * Расшифрованный поток копии любого выпуска; простой zip — как есть. null — копия зашифрована, а пароля нет.
 * [source] должен уметь mark/reset (buffered).
 */
private fun openBackup(source: InputStream, password: String?): InputStream? {
    source.mark(EXPORT_MAGIC.length + 64)
    val magic = backupMagic(source)
    if (magic == null) {
        source.reset()
        return source
    }
    if (password == null) return null
    return when (magic) {
        EXPORT_MAGIC -> Sealing.open(source, password)
        else -> {
            val iterations = if (magic == OLD_EXPORT_MAGIC) OLD_PBKDF2_ITERATIONS
                else ByteBuffer.wrap(ByteArray(4).also { readFully(source, it) }).int
            val salt = ByteArray(SALT_BYTES).also { readFully(source, it) }
            val iv = ByteArray(12).also { readFully(source, it) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.DECRYPT_MODE, Crypto.deriveKey(password, salt, iterations), GCMParameterSpec(128, iv))
            }
            CipherInputStream(source, cipher)
        }
    }
}

/**
 * Столько копия или ввоз может положить в хранилище, как бы оно ни сжалось; дальше предел растёт с размером файла ([UnpackBudget]).
 * Доля свободного места, а не число: в копиях до 4.0.5 вложения сжаты, и честное бывает сжато в сотни раз, а бомбе
 * такой доли, чтобы занять телефон, не хватит — хранилище берёт до восьми раз больше самих вложений.
 */
internal fun vaultSpare(context: Context): Long = maxOf(64L shl 20, android.os.StatFs(context.filesDir.path).availableBytes / 32)

/** Сколько ещё текста примет база в памяти, пока система не взялась закрывать приложения. */
private fun memoryRoom(context: Context): Long = maxOf(64L shl 20, android.app.ActivityManager.MemoryInfo()
    .also { context.getSystemService(android.app.ActivityManager::class.java).getMemoryInfo(it) }.run { availMem - threshold })

/**
 * Восстановление из копии: тот же zip, только наоборот. Заметки с уже известным `id` не трогаем —
 * восстановление не должно затирать то, что человек успел написать после копии.
 *
 * Ничего не публикуется, пока копия не дочитана до конца и (у зашифрованной) последний кусок не прошёл проверку,
 * а опись не сошлась — у вложений по длине и SHA-256: вложения до этого лежат в хранилище ничьими и при сбое
 * убираются. Заметки, история и папки — одной транзакцией. Пространство сменилось посреди (замок, другой пароль) — отказ, в чужое не пишется ничего.
 *
 * Вложение с тем же именем, но другим содержимым остаётся прежним; если на него ссылается добавленная заметка, имена
 * получает [onKept]: она покажет не то, что было в копии. А потерявшее здесь свои блоки (RFC 7.3) возвращается из копии,
 * чья бы заметка на него ни ссылалась.
 *
 * Папка, чья запись здесь не прочлась, не восстанавливается, как и такая же заметка: поверх этой записи ничего не
 * пишется ([Persist]), и папка исчезла бы с замком. Имена папок получает [onFolders], число заметок — [onNotes], и тех,
 * у кого здесь не прочлась история: без него человек решил бы, что в копии их нет, и мог бы стереть последнюю целую.
 *
 * Возвращает, сколько заметок добавилось, или null, если архив не читается (обычно — пароль) или это не копия.
 * Архив больше предела распаковки или история больше [room] — [ArchiveTooBig], кончилось место — [Space.NoSpaceException], прочиталось, но до
 * хранилища не дошло — [UnsavedException]: это не пароль, и человеку говорится иначе.
 */
suspend fun importBackup(
    context: Context,
    source: InputStream,
    password: String?,
    spare: Long = vaultSpare(context),
    room: Long = memoryRoom(context),
    onFolders: (List<String>) -> Unit = {},
    onNotes: (Int) -> Unit = {},
    onKept: (List<String>) -> Unit = {},
): Int? = withContext(Dispatchers.IO) {
    val vault = Vault.current ?: throw LockedException()
    // Работа сеанса, как и ввоз: замок отменяет её и дожидается уборки ниже ([Vault.attach]), прежде чем закрыть базу.
    vault.attach(currentCoroutineContext().job)
    val alive = alive()
    val wanted = vault.db.notes().allMedia() + vault.db.revisions().allMedia().filterNotNull() + listOfNotNull(vault.prefs[LIST_BG_PHOTO])
    // Уборка — только по записанному здесь: вложения, появившиеся тем временем (другое окно, ввоз), не её.
    val written = HashSet<String>()
    // Замена повреждённым вложениям ждёт сверки копии в стороне: сорвись восстановление позже, не осталось бы ни остатка,
    // ни её самой.
    val repairs = HashMap<String, EphemeralFile>()
    // Там же ждёт сверки и история: в память она может не поместиться.
    val history = History(EphemeralFile(context))
    // А до записи заметок держим сами всё, что им понадобится, — и записанное, и уже лежавшее: смена защиты или
    // уборка в другом окне иначе сочла бы эти файлы брошенными.
    val owner = Any()
    val held: MutableSet<String> = ConcurrentHashMap.newKeySet()
    LiveMedia.hold(owner, held)
    var kept = emptyList<String>()
    val lostFolders = mutableListOf<String>()
    var lostNotes = 0
    val restored = runCatching {
        val plain = ZipTail(openBackup(source.buffered(), password) ?: return@runCatching null)
        fun sameSpace() = check(Vault.current === vault) { "пространство сменилось" }
        var notes: List<Note>? = null
        var folders: List<Folder> = emptyList()
        var prefs: Map<String, String> = emptyMap()
        var manifest: BackupManifest? = null
        val received = HashMap<String, BackupFile>()
        val here = HashMap<String, BackupFile>()
        // Копия бывает чужой — и бомбой: всё, что читается в память (описи), или пропускается, считается.
        // Вложениям предел — по размеру самой копии: с постоянным копия большого пространства, сделанная самим
        // приложением, не вернулась бы, а без него бомба заняла бы весь телефон насовсем — контейнер не сжимается.
        val budget = UnpackBudget(alive = alive)
        // Места на диске хватит не всякой копии, и сказано так же: освободить место помогает, предел растёт с ним.
        val files = UnpackBudget(spare, { plain.taken }, Space::NoSpaceException, alive)
        val zip = ZipInputStream(plain)
        while (true) {
            alive()
            val entry = zip.nextEntry ?: break
            val data = budget.counted(zip)
            fun text() = data.readListing()
            when {
                entry.name == "notes.json" -> notes = data.readList<Note>(whole = true).toList()
                entry.name == "revisions.json" -> history.output().use { data.copyTo(it) }
                entry.name == "folders.json" -> folders = json.decodeFromString(text())
                entry.name == "prefs.json" -> prefs = json.decodeFromString(text())
                entry.name == "manifest.json" -> manifest = json.decodeFromString(text())
                entry.name.startsWith("media/") -> {
                    // Имя из чужого архива с путём внутри прежде вело к базе заметок; здесь оно только
                    // имя записи, но чужое имя с «..» всё равно не берём.
                    // Имя, повторённое в чужом архиве, — только первое: по нему записано, с ним и сверяется опись.
                    val name = entry.name.removePrefix("media/")
                    if (validMediaName(name) && name !in received) {
                        held += name
                        val hashing = Hashing(files.counted(zip))
                        // Вложение с тем же именем уже лежит и читается: его не трогаем, а тот ли это файл — сверяется ниже.
                        val mine = stored(vault, name, alive)
                        val size = if (mine != null) {
                            here[name] = mine
                            hashing.copyTo(NOWHERE)
                        } else {
                            sameSpace()
                            // До записи: оборванная посреди тоже наша.
                            written += name
                            // Меньше блока вложение в хранилище не занимает, даже пустое.
                            files.take(Container.BLOCK.toLong())
                            if (vault.hasAttachment(name)) {
                                val buffer = EphemeralFile(context)
                                repairs[name] = buffer
                                buffer.outputStream().use { hashing.whileAlive(alive).copyTo(it) }
                            } else {
                                putAttachmentStreamed(context, vault, name, hashing, alive)
                            }
                        }
                        received[name] = BackupFile(name, size, hashing.hex())
                    }
                }
            }
            // Недочитанное — вхолостую, но со счётом: иначе его распаковал бы closeEntry, мимо счёта.
            data.skip(Long.MAX_VALUE)
            zip.closeEntry()
        }
        // До конца файла ([drain]): у STREAM здесь проверяется последний кусок — обрезанная копия не восстановится наполовину.
        drain(plain.whileAlive(alive))
        // Опись заметок есть в копии любого выпуска; нет её — это не копия (мусор, чужой zip): ошибка, а не «восстановлено 0».
        val listed = notes ?: return@runCatching null
        var revisions = 0
        val versioned = HashSet<String>()
        history.forEach {
            alive()
            revisions++
            versioned += it.noteId
        }
        val m = manifest
        // Описи нет и у целой копии прежних выпусков; оборванная после заметок выглядит так же, но без конца архива.
        val complete = if (m == null) plain.complete else {
            m.format <= BACKUP_FORMAT && m.notes == listed.size && m.revisions == revisions &&
                m.folders == folders.size && m.files.all { it.matches(received[it.name]) }
        }
        if (!complete) throw java.io.IOException("копия неполная")
        sameSpace()
        repairs.forEach { (name, buffer) -> putAttachment(vault, name, buffer, alive) }
        val db = vault.db
        // Не прочитавшиеся при открытии заметки и папки тоже «известны»: копия не встанет поверх того, что ещё можно спасти.
        val damaged = vault.unreadableRecords
        val versionFiles = mutableListOf<String>()
        val added = db.withTransaction {
            val known = db.notes().allIds().toSet()
            val (lost, fresh) = listed.filter { it.id !in known && validRecordId(it.id) }.partition { Records.note(it.id) in damaged }
            // У заметки, которая здесь цела, могла не прочесться история: прежние версии остались только в копии.
            lostNotes = lost.size + versioned.count { it in known && Records.revisions(it) in damaged }
            // Отрицательной даты удаления не видит ни список, ни корзина: заметка лежала бы в хранилище невидимой.
            fresh.forEach { note -> db.write(note.id, Seen()) { note.readable().copy(deletedAt = maxOf(note.deletedAt, 0)) } }
            val ids = fresh.mapTo(HashSet()) { it.id }
            // История — только у добавленных заметок; номера версий здесь свои, чужие могли бы совпасть.
            // Прежние выпуски файлов у версии не писали, а с одной неизвестной ни один лишний файл не стирается.
            // Копия бывает чужой: версий — сколько их бывает у заметки (в копии они от свежих к давним), а вся
            // история — сколько примет память: база живёт в ней.
            val versions = HashMap<Pair<String, Boolean>, Int>()
            var left = room
            history.forEach {
                alive()
                if (it.noteId !in ids || versions.merge(it.noteId to it.draft, 1, Int::plus)!! > REVISIONS) return@forEach
                left -= 2L * (it.title.length + it.body.length + (it.media?.length ?: 0))
                if (left < 0) throw ArchiveTooBig()
                it.media?.let(versionFiles::add)
                val media = if (it.body.startsWith("[")) it.files() else it.media
                db.revisions().put(it.copy(id = 0, media = media?.let(::readableFiles)))
            }
            folders.filter { validRecordId(it.id) && db.folders().byId(it.id) == null }.forEach {
                if (Records.folder(it.id) in damaged) lostFolders += it.name.take(NAME_MAX) else db.folders().put(it.readable())
            }
            db.relink(fresh)
            fresh
        }
        // Сверка — только нужного добавленным заметкам: у пропущенных вложения свои, и расходиться им можно.
        val used = namedIn(added.map { "${it.media} ${it.bgPhoto}" } + versionFiles, here.keys)
        kept = here.filter { (name, mine) -> name in used && !received.getValue(name).matches(mine) }.keys.sorted()
        restorable(prefs, vault.prefs.flow.value).forEach { (key, value) -> vault.prefs[key] = value }
        // Напоминания новых заметок — сразу, как при открытии пространства. Сбой здесь — не «копия не читается»:
        // заметки уже на месте.
        if (Vault.current === vault) runCatching { Remind.sync(context, vault) }
        added.size
    }
    // Вложения пропущенных заметок (их id уже есть) и оборванного чтения легли в хранилище зря. Среди
    // них бывает и открытая копия вложения, которое с тех пор закрыли защитой, — стираем сразу. Только в своём
    // пространстве: [dropFiles] стирает в открытом сейчас, а оно могло смениться.
    withContext(NonCancellable) {
        repairs.values.forEach { it.close() }
        history.close()
        mediaLock.withLock {
            LiveMedia.release(owner)
            if (Vault.current === vault) {
                // Копия не подошла, а её файл лёг туда, где здешней заметке его недоставало: не сверенный ни с чем, он
                // остался бы за настоящий, и целая копия его уже не заменила бы.
                if (restored.getOrNull() == null) vault.deleteAttachments(namedIn(wanted, written - repairs.keys))
                dropFiles(context, written)
            }
        }
    }
    Widget.refresh(context)
    // Заметки меньше своего предела ([readList]), а разобранные в память не влезли: копия велика, а не пароль не тот.
    if (restored.exceptionOrNull() is OutOfMemoryError) throw ArchiveTooBig()
    restored.exceptionOrNull()?.takeIf { it is CancellationException || it is ArchiveTooBig || it is Space.NoSpaceException }?.let { throw it }
    if (!vault.persist.flush() && restored.getOrNull() != null) {
        // Заметки в памяти, а замок их потеряет: «восстановлено» было бы неправдой.
        throw vault.persist.error.value.let { it as? Space.NoSpaceException ?: UnsavedException(it) }
    }
    if (kept.isNotEmpty()) onKept(kept)
    if (restored.isSuccess && lostFolders.isNotEmpty()) onFolders(lostFolders)
    if (restored.isSuccess && lostNotes > 0) onNotes(lostNotes)
    restored.getOrNull()
}

/** Прочитано и разобрано, но в хранилище не записалось. */
class UnsavedException(cause: Throwable?) : IOException("изменения не сохранены", cause)

/** Размер и хэш лежащего вложения. null — его нет или блоки потеряны, как в [readable]: место свободно для целого. */
internal fun stored(vault: Vault, name: String, alive: () -> Unit = {}): BackupFile? = try {
    vault.openAttachment(name)?.use { source ->
        val hashing = Hashing(source.whileAlive(alive))
        BackupFile(name, hashing.copyTo(NOWHERE), hashing.hex())
    }
} catch (_: Space.LostRecordException) {
    null
}

private fun readFully(input: InputStream, into: ByteArray) {
    var at = 0
    while (at < into.size) {
        val read = input.read(into, at, into.size - at)
        if (read < 0) throw java.io.EOFException()
        at += read
    }
}

private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

/** OutputStream.nullOutputStream — только с Android 13. */
private val NOWHERE: OutputStream = object : OutputStream() {
    override fun write(b: Int) = Unit
    override fun write(b: ByteArray, off: Int, len: Int) = Unit
}

/**
 * STREAM (Hoang, Reyhanitabar, Rogaway, Vizár, 2015) поверх AES-256-GCM: каждый кусок в [SEAL_CHUNK] байт
 * открытого текста — свой GCM с nonce `префикс(7) ‖ номер(4) ‖ последний(1)` и заголовком копии как AAD. Память
 * не растёт с размером копии; переставленный, выпавший, лишний кусок и обрезанный хвост не проходят проверку.
 */
internal object Sealing {
    fun start(target: OutputStream, password: String): Sink {
        val salt = Crypto.newSalt()
        val prefix = ByteArray(SEAL_PREFIX).also { java.security.SecureRandom().nextBytes(it) }
        val header = EXPORT_MAGIC.toByteArray() + ByteBuffer.allocate(4).putInt(PBKDF2_ITERATIONS).array() + salt + prefix
        target.write(header)
        return Sink(target, Crypto.deriveKey(password, salt, PBKDF2_ITERATIONS), prefix, header)
    }

    /** Поток после magic: остаток заголовка читается здесь. */
    fun open(source: InputStream, password: String): InputStream {
        val iterations = ByteArray(4).also { readFully(source, it) }
        val salt = ByteArray(SALT_BYTES).also { readFully(source, it) }
        val prefix = ByteArray(SEAL_PREFIX).also { readFully(source, it) }
        val header = EXPORT_MAGIC.toByteArray() + iterations + salt + prefix
        val key = Crypto.deriveKey(password, salt, ByteBuffer.wrap(iterations).int)
        return Opening(source, key, prefix, header)
    }

    private fun cipher(mode: Int, key: javax.crypto.SecretKey, prefix: ByteArray, index: Int, last: Boolean, aad: ByteArray): Cipher {
        val nonce = prefix + ByteBuffer.allocate(4).putInt(index).array() + byteArrayOf(if (last) 1 else 0)
        return Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, key, GCMParameterSpec(SEAL_TAG * 8, nonce))
            updateAAD(aad)
        }
    }

    class Sink internal constructor(
        private val out: OutputStream,
        private val key: javax.crypto.SecretKey,
        private val prefix: ByteArray,
        private val aad: ByteArray,
    ) : OutputStream() {
        private val buffer = ByteArray(SEAL_CHUNK)
        private var filled = 0
        private var index = 0
        private var finished = false

        override fun write(b: Int) {
            if (filled == SEAL_CHUNK) seal(last = false)
            buffer[filled++] = b.toByte()
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            var from = off
            var left = len
            while (left > 0) {
                if (filled == SEAL_CHUNK) seal(last = false)
                val take = minOf(left, SEAL_CHUNK - filled)
                System.arraycopy(b, from, buffer, filled, take)
                filled += take
                from += take
                left -= take
            }
        }

        /** Последний кусок — всегда, хоть и пустой: по нему чтение узнаёт, что копия целая. */
        fun finish() {
            if (finished) return
            seal(last = true)
            finished = true
            out.flush()
        }

        private fun seal(last: Boolean) {
            check(!finished)
            out.write(cipher(Cipher.ENCRYPT_MODE, key, prefix, index, last, aad).doFinal(buffer, 0, filled))
            buffer.fill(0, 0, filled)
            filled = 0
            index = Math.addExact(index, 1)
        }

        override fun flush() = out.flush()

        override fun close() {
            finish()
            out.close()
        }
    }

    private class Opening(
        private val input: InputStream,
        private val key: javax.crypto.SecretKey,
        private val prefix: ByteArray,
        private val aad: ByteArray,
    ) : InputStream() {
        private val sealed = ByteArray(SEAL_CHUNK + SEAL_TAG)
        private var plain = ByteArray(0)
        private var at = 0
        private var index = 0
        private var done = false
        private var ahead = -1

        override fun read(): Int = if (fill()) plain[at++].toInt() and 0xFF else -1

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (!fill()) return -1
            val take = minOf(len, plain.size - at)
            System.arraycopy(plain, at, b, off, take)
            at += take
            return take
        }

        private fun fill(): Boolean {
            while (at == plain.size) {
                if (done) return false
                var count = 0
                if (ahead >= 0) {
                    sealed[0] = ahead.toByte()
                    count = 1
                    ahead = -1
                }
                while (count < sealed.size) {
                    val read = input.read(sealed, count, sealed.size - count)
                    if (read < 0) break
                    count += read
                }
                // Кусок последний, только если за ним файл кончился; иначе — проверка с флагом «не последний».
                val next = if (count == sealed.size) input.read() else -1
                val last = next < 0
                if (!last) ahead = next
                if (count < SEAL_TAG) throw java.io.IOException("копия обрезана")
                plain = try {
                    cipher(Cipher.DECRYPT_MODE, key, prefix, index, last, aad).doFinal(sealed, 0, count)
                } catch (e: java.security.GeneralSecurityException) {
                    throw java.io.IOException("копия не сходится", e)
                }
                at = 0
                index = Math.addExact(index, 1)
                if (last) done = true
            }
            return true
        }
    }
}

/**
 * Выгрузка в Markdown: обычный zip с файлом на заметку и папкой `media` рядом.
 *
 * Это второй, «человеческий» формат выгрузки. Первый — `notes.json` в [exportNotes] — нужен,
 * чтобы вернуть всё обратно без потерь; этот нужен, чтобы заметки можно было открыть где угодно
 * и вообще без нас. Защищённые заметки сюда не идут: их тело зашифровано, и класть его
 * в открытый архив было бы обманом. Вложения, которых нет или чьи блоки потеряны, выгрузку не отменяют: их имена
 * получает [onMissing].
 */
suspend fun exportMarkdown(
    target: OutputStream,
    notes: List<Note>,
    untitled: String,
    attachment: (String) -> InputStream?,
    onMissing: (List<String>) -> Unit = {},
): Int = withContext(Dispatchers.IO) {
    val plain = notes.filter { !it.encrypted }
    // «План» и «план» в Windows и macOS — один файл: при распаковке второй затёр бы первого.
    val taken = sortedSetOf(String.CASE_INSENSITIVE_ORDER)
    val files = linkedSetOf<String>()
    val missing = mutableListOf<String>()
    var written = 0
    ZipOutputStream(target.buffered()).use { zip ->
        plain.forEach { note ->
            val blocks = decodeBlocks(note.body)
            val name = markdownFileName(note, taken, untitled)
            taken += name
            files += blocks.map { it.file } + note.bgPhoto
            zip.putNextEntry(ZipEntry(name))
            zip.write(noteToMarkdown(note, blocks).toByteArray())
            zip.closeEntry()
            written++
        }
        files.filter { it.isNotBlank() }.distinctBy(::outsideName).forEach { name ->
            // Читается ли, надо знать до начала записи zip: начатую не отменить ([exportNotes]).
            val source = if (validMediaName(name) && readable(name, attachment)) attachment(name) else null
            if (source == null) {
                missing += name
                return@forEach
            }
            zip.putNextEntry(ZipEntry("media/" + outsideName(name)))
            source.use { it.copyTo(zip) }
            zip.closeEntry()
        }
    }
    if (missing.isNotEmpty()) onMissing(missing)
    written
}

/**
 * Выгрузка заметок в PDF.
 *
 * Печатается разметка через [android.webkit.WebView]: только его печать умеет то, чего от PDF
 * ждут — картинки на своих местах и ссылки, по которым можно нажать. Своей вёрсткой такого
 * не сделать: [android.graphics.pdf.PdfDocument] аннотаций-ссылок не поддерживает вовсе.
 *
 * Путь опирается на [android.print.PdfPrint] — обход закрытого конструктора системных
 * callback'ов. Если он однажды перестанет работать, заметки всё равно выгрузятся: тогда
 * работает запасная построчная вёрстка [drawNotes], без картинок и без ссылок.
 *
 * [key] — ключ вложений защищённой заметки, чьё тело уже открыто: их картинки читаются им. Картинки, которых в PDF
 * не оказалось, получает [onMissing].
 */
suspend fun exportPdf(
    context: Context,
    target: OutputStream,
    notes: List<Note>,
    key: javax.crypto.SecretKey? = null,
    onMissing: (List<String>) -> Unit = {},
): Int {
    val plain = notes.filter { !it.encrypted }
    if (plain.isEmpty()) return 0
    var missing = emptyList<String>()
    val html = withContext(Dispatchers.IO) { notesToPrintHtml(plain, { missing += it }) { imageData(context, it, key) } }
    // Файл печати — вся заметка открытым текстом, у защищённой тоже: поэтому он [EphemeralFile] —
    // на диске только под ключом из памяти, и стирается при любом исходе, в том числе при отмене,
    // сорванной печати и ошибке записи в выбранный файл.
    val out = EphemeralFile(context)
    try {
        val printed = runCatching { printToCache(context, html, out) }.getOrDefault(false)
        withContext(Dispatchers.IO) {
            if (printed) {
                out.inputStream().use { it.copyTo(target) }
            } else {
                drawNotes(target, plain)
                missing = plain.flatMap { decodeBlocks(it.body) }.filter { it.type == BlockType.IMAGE }.map { it.file }
            }
        }
    } finally {
        withContext(NonCancellable + Dispatchers.IO) { out.close() }
    }
    if (missing.isNotEmpty()) onMissing(missing.distinct())
    return plain.size
}

/** Сколько ждём печать, прежде чем считать её зависшей. Страница своя и без сети — это с запасом. */
private const val PRINT_TIMEOUT_MS = 60_000L

/** Печатает готовую страницу в [out]. Бросает исключение, если напечатать не вышло. */
private suspend fun printToCache(context: Context, html: String, out: EphemeralFile): Boolean =
    withContext(Dispatchers.Main) {
        withTimeout(PRINT_TIMEOUT_MS) {
            suspendCancellableCoroutine { continuation ->
                val web = android.webkit.WebView(context)
                val main = android.os.Handler(android.os.Looper.getMainLooper())
                // Страница целиком лежит внутри строки, вместе с картинками (`data:`): наружу ей незачем.
                // Ни сети, ни файлов, ни content:// — разметка чужой заметки не подтянет в PDF вложения других.
                web.settings.blockNetworkLoads = true
                web.settings.allowFileAccess = false
                web.settings.allowContentAccess = false
                var printing = false
                web.webViewClient = object : android.webkit.WebViewClient() {
                    // Страница рисуется в своём процессе. Он упал или система забрала у него память — без ответа «справились»
                    // она закрыла бы и всё приложение; а так заметки печатает drawNotes.
                    override fun onRenderProcessGone(view: android.webkit.WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                        main.post { runCatching { view.destroy() } }
                        if (continuation.isActive) continuation.resumeWith(Result.failure(IllegalStateException("renderer")))
                        return true
                    }

                    override fun onPageFinished(view: android.webkit.WebView, url: String?) {
                        // Загрузка страницы отзывается и не по одному разу — печатаем однажды. И не
                        // печатаем вовсе, если выгрузку уже отменили: файл печати стёрт, а печать
                        // создала бы его заново — с текстом заметки.
                        if (printing || !continuation.isActive) return
                        printing = true
                        val attributes = android.print.PrintAttributes.Builder()
                            .setMediaSize(android.print.PrintAttributes.MediaSize.ISO_A4)
                            .setResolution(android.print.PrintAttributes.Resolution("pdf", "pdf", 300, 300))
                            .setMinMargins(android.print.PrintAttributes.Margins.NO_MARGINS)
                            .build()
                        // Сломается обход скрытых конструкторов печати — ошибка вылетит здесь, в callback
                        // WebView, мимо runCatching выгрузки. Ловим сами: тогда заметки печатает drawNotes.
                        try {
                            android.print.PdfPrint.toFile(
                                view.createPrintDocumentAdapter("note"),
                                attributes,
                                out.fd(context),
                            ) { ok ->
                                // Уничтожать WebView прямо из его же callback нельзя — откладываем.
                                main.post { runCatching { view.destroy() } }
                                if (!continuation.isActive) return@toFile
                                if (ok) continuation.resume(true)
                                else continuation.resumeWith(Result.failure(IllegalStateException("pdf")))
                            }
                        } catch (e: Throwable) {
                            main.post { runCatching { view.destroy() } }
                            if (continuation.isActive) continuation.resumeWith(Result.failure(e))
                        }
                    }
                }
                continuation.invokeOnCancellation { main.post { runCatching { web.destroy() } } }
                web.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null)
            }
        }
    }

/** Ширина картинки в странице. Больше незачем: поле A4 всё равно уже. */
private const val PDF_IMAGE_WIDTH = 1400

/**
 * Сколько знаков страницы можно занять картинками. Страница — одна строка, и знак её на пике стоит шести байт: четыре в
 * выросшем вдвое буфере и два в копии из него. Двенадцатая часть кучи — это половина её на пике; сотни снимков без
 * предела кончали память, и PDF не выходил вовсе.
 */
private fun pictureRoom(): Long = Runtime.getRuntime().maxMemory() / 12

/**
 * Заметки одной страницей разметки. Инлайновый HTML блоков проходит [printableHtml]: блок
 * бывает чужим — из ввоза, копии или синхронизации. Картинки вкладываются прямо в страницу
 * как `data:`, потому что за пределами приложения путь к файлу вложения ничего не значит: [image] отдаёт её по имени,
 * а не прочлась или уже не вошла в [room] знаков — имя получает [onMissing].
 */
internal fun notesToPrintHtml(
    notes: List<Note>,
    onMissing: (String) -> Unit,
    room: Long = pictureRoom(),
    image: (String) -> String?,
): String {
    val out = StringBuilder()
    var left = room
    fun fitting(name: String): String? {
        // Место кончилось — остальные картинки и не читаются.
        if (left <= 0) return null
        val data = image(name) ?: return null
        left -= data.length
        return data.takeIf { left >= 0 }
    }
    out.append("<!doctype html><html><head><meta charset=\"utf-8\">")
    out.append("<style>")
    out.append("@page{margin:14mm}")
    out.append("body{font-family:sans-serif;font-size:11pt;line-height:1.5;color:#111;margin:0}")
    out.append("h1{font-size:19pt;margin:0 0 10pt}")
    out.append("h2{font-size:16pt}h3{font-size:14pt}h4,h5,h6{font-size:12pt}")
    out.append("p{margin:0 0 8pt}ul,ol{margin:0 0 8pt;padding-left:20pt}")
    out.append("img{max-width:100%;margin:6pt 0}")
    out.append("a{color:#1a4fd6}")
    out.append("table{border-collapse:collapse;margin:6pt 0}")
    out.append("td{border:1px solid #999;padding:3pt 6pt;font-size:10pt}")
    out.append("pre{background:#f1f1f4;padding:8pt;border-radius:6pt;white-space:pre-wrap;")
    out.append("word-break:break-word;font-size:9.5pt;margin:6pt 0}")
    out.append("blockquote{border-left:3px solid #aaa;margin:0 0 8pt;padding-left:10pt;color:#444}")
    out.append(".check{list-style:none;margin-left:-16pt}")
    out.append(".note{page-break-after:always}.note:last-child{page-break-after:auto}")
    out.append("</style></head><body>")
    notes.forEach { note -> noteToPrintHtml(note, out, onMissing, ::fitting) }
    out.append("</body></html>")
    return out.toString()
}

private fun noteToPrintHtml(note: Note, out: StringBuilder, onMissing: (String) -> Unit, image: (String) -> String?) {
    out.append("<div class=\"note\">")
    if (note.title.isNotBlank()) out.append("<h1>").append(escapeHtmlText(note.title)).append("</h1>")
    // Список открывается один на подряд идущие пункты: иначе каждый пункт стал бы своим списком.
    var list: String? = null
    fun openList(tag: String?) {
        if (list == tag) return
        list?.let { out.append("</").append(it).append('>') }
        tag?.let { out.append('<').append(it).append('>') }
        list = tag
    }
    decodeBlocks(note.body).forEach { block ->
        openList(
            when (block.type) {
                BlockType.BULLET, BlockType.CHECK -> "ul"
                BlockType.NUMBER -> "ol"
                else -> null
            }
        )
        when (block.type) {
            BlockType.HEAD -> {
                // Первый уровень занят заголовком самой заметки, поэтому всё внутри — на ступень ниже.
                val level = (if (block.level in 1..6) block.level else 2) + 1
                out.append("<h").append(minOf(level, 6)).append('>')
                    .append(printableHtml(block.html)).append("</h").append(minOf(level, 6)).append('>')
            }
            BlockType.BULLET, BlockType.NUMBER -> out.append("<li>").append(printableHtml(block.html)).append("</li>")
            BlockType.CHECK -> out.append("<li class=\"check\">")
                .append(if (block.done) "&#9745; " else "&#9744; ")
                .append(printableHtml(block.html)).append("</li>")
            BlockType.QUOTE -> out.append("<blockquote>").append(printableHtml(block.html)).append("</blockquote>")
            BlockType.CODE -> out.append("<pre>").append(escapeHtmlText(block.html.htmlToPlainText()))
                .append("</pre>")
            BlockType.TABLE -> {
                out.append("<table>")
                block.rows.forEach { row ->
                    out.append("<tr>")
                    row.forEach { cell -> out.append("<td>").append(escapeHtmlText(cell)).append("</td>") }
                    out.append("</tr>")
                }
                out.append("</table>")
            }
            BlockType.IMAGE -> {
                val data = image(block.file)
                if (data == null) onMissing(block.file) else out.append("<img src=\"").append(data).append("\">")
            }
            BlockType.AUDIO -> {
                out.append("<p>").append(escapeHtmlText(outsideName(block.file))).append("</p>")
                if (block.transcript.isNotBlank()) {
                    out.append("<p>").append(escapeHtmlText(block.transcript.trim())).append("</p>")
                }
            }
            BlockType.FILE -> out.append("<p>").append(escapeHtmlText(shownName(block))).append("</p>")
            BlockType.LOCATION -> {
                val point = geoKey(block)
                out.append("<p><a href=\"geo:").append(point).append("\">").append(point.replace(",", ", ")).append("</a></p>")
            }
            BlockType.TEXT ->
                if (block.html.isBlank()) {
                    out.append("<p>&nbsp;</p>")
                } else {
                    val align = when (block.align) {
                        Align.START -> ""
                        Align.CENTER -> " style=\"text-align:center\""
                        Align.END -> " style=\"text-align:end\""
                    }
                    out.append("<p").append(align).append('>').append(printableHtml(block.html)).append("</p>")
                }
        }
    }
    openList(null)
    out.append("</div>")
}

/** Теги, которые печать берёт из блока, — без атрибутов: их пишут редактор и ввоз. */
private val PRINT_TAGS = setOf("b", "i", "u", "s", "tt", "sup", "sub")

/** Обёртки абзацев из вставленного текста: в печать не идут, но и текстом не печатаются. */
private val PRINT_DROPPED = setOf("p", "div", "blockquote")

/** `<span style="…">`: из стиля печать берёт только цвет букв и выделения. */
private val PRINT_SPAN = Regex("""^span\s+style\s*=\s*"([^"]*)"\s*/?$""", RegexOption.IGNORE_CASE)
private val PRINT_COLOR = Regex("(?:background-)?color:#[0-9a-f]{3,8}")

/** `<a href="…">` и куда ссылка из PDF или чужой выгрузки ([keepInline]) может вести: сеть, почта и телефон. */
private val PRINT_LINK = Regex("""^a\s+href\s*=\s*"([^"]*)"""", RegexOption.IGNORE_CASE)
internal val LINK_SCHEMES = listOf("http://", "https://", "mailto:", "tel:")

/**
 * Инлайновый HTML блока для печати — только по списку: жирный, курсив, подчёркнутый,
 * зачёркнутый, моноширинный, индексы, перенос строки, цвет и выделение, ссылки на сеть, почту
 * и телефон. Ссылка с другим адресом печатается подписью, прочий стиль и обёртки абзацев
 * опускаются. Остальные теги печатаются текстом, как набраны.
 *
 * Страница печатает все заметки разом: `<style>` одной спрятал бы в PDF другие, а ссылка вела
 * бы куда угодно. Незакрытое закрывается в конце блока — иначе жирный или ссылка перетекли бы
 * на соседей. Разбор идёт один раз вперёд: «<» без «>» после неё — уже текст до конца.
 */
internal fun printableHtml(html: String): String {
    val out = StringBuilder()
    // Открытые теги: имя и чем закрыть; null — тег напечатан текстом, и закрывающий тоже.
    val open = ArrayDeque<Pair<String, String?>>()
    // Сколько открыто с каждым именем: закрывающий ищется в стопке, только когда там есть что закрыть.
    val opened = HashMap<String, Int>()
    fun push(name: String, close: String?) {
        open.addLast(name to close)
        opened[name] = (opened[name] ?: 0) + 1
    }
    fun pop(): String? {
        val (name, close) = open.removeLastOrNull() ?: return null
        opened[name] = (opened[name] ?: 0) - 1
        return close
    }
    var at = 0
    while (true) {
        val lt = html.indexOf('<', at)
        val gt = if (lt < 0) -1 else html.indexOf('>', lt)
        if (gt < 0) break
        out.append(html, at, lt)
        val raw = html.substring(lt, gt + 1)
        val tag = raw.substring(1, raw.length - 1)
        val name = tag.removePrefix("/").takeWhile { it.isLetterOrDigit() }.lowercase()
        val kept: String? = when {
            tag.startsWith("/") -> when {
                (opened[name] ?: 0) > 0 -> buildString {
                    // Закрывается ближайший открытый с тем же именем, а с ним и всё, что осталось внутри.
                    while (open.last().first != name) append(pop().orEmpty())
                    append(pop() ?: escapeHtmlText(raw))
                }
                // Лишний закрывающий из списка ничего не открывал — его просто нет.
                name in PRINT_TAGS || name in PRINT_DROPPED || name == "span" || name == "a" -> ""
                else -> null
            }
            name == "br" -> "<br>"
            // Абзацы вставленного текста: Html.toHtml оборачивает в них всё, что пришло из буфера обмена.
            name in PRINT_DROPPED -> ""
            name in PRINT_TAGS -> {
                push(name, "</$name>")
                "<$name>"
            }
            name == "span" -> {
                val style = PRINT_SPAN.find(tag)?.groupValues?.get(1)?.split(';')
                    ?.map { it.filterNot(Char::isWhitespace).lowercase() }?.filter { it.isNotEmpty() }
                when {
                    // Зачёркивание редактор пишет стилем — в печать оно идёт тегом `s`.
                    style == listOf("text-decoration:line-through") -> {
                        push(name, "</s>")
                        "<s>"
                    }
                    style == null -> {
                        push(name, null)
                        null
                    }
                    // Вставленный текст приносит и размер, и шрифт: из них в печать идёт только цвет, остальное —
                    // молча, а не разметкой в тексте своей же заметки.
                    else -> {
                        val colors = style.filter(PRINT_COLOR::matches)
                        if (colors.isEmpty()) {
                            push(name, "")
                            ""
                        } else {
                            push(name, "</span>")
                            "<span style=\"${colors.joinToString(";")}\">"
                        }
                    }
                }
            }
            name == "a" -> {
                val href = PRINT_LINK.find(tag)?.groupValues?.get(1)?.decodeEntities()?.trim()
                when {
                    href == null -> {
                        push(name, null)
                        null
                    }
                    LINK_SCHEMES.any { href.startsWith(it, ignoreCase = true) } -> {
                        push(name, "</a>")
                        "<a href=\"${escapeHtmlText(href).replace("\"", "&quot;")}\">"
                    }
                    // Адрес без схемы («example.com», «Другая.md») или чужая схема: печатается подпись, без ссылки.
                    else -> {
                        push(name, "")
                        ""
                    }
                }
            }
            else -> null
        }
        out.append(kept ?: escapeHtmlText(raw))
        at = gt + 1
    }
    // Хвост без тегов: одиночная «<» в нём — текст.
    out.append(html.substring(at).replace("<", "&lt;"))
    while (open.isNotEmpty()) out.append(pop().orEmpty())
    return out.toString()
}

/** Имя, под которым файл прикрепили: случайное, под которым он лежит, получателю ни о чём не говорит. */
private fun shownName(block: Block): String = block.html.ifBlank { outsideName(block.file) }

/** Вложенная в страницу картинка; [key] — у защищённой заметки. Null — файла нет, он не читается или не картинка. */
private fun imageData(context: Context, name: String, key: javax.crypto.SecretKey?): String? {
    if (name.isBlank()) return null
    return printedImage(runCatching { com.pwnall.note.ui.readMedia(context, name, key) }.getOrNull() ?: return null)
}

/** Картинка строкой `data:` для страницы печати. PNG — если сквозь неё видно: в JPEG прозрачное стало бы чёрным. */
internal fun printedImage(bytes: ByteArray): String? {
    val bitmap = com.pwnall.note.ui.decodeFitted(bytes, com.pwnall.note.ui.PHOTO_PIXELS / 2, PDF_IMAGE_WIDTH) ?: return null
    // По точкам, а не по имени файла: ввезённые WebP и GIF тоже бывают прозрачными.
    val png = bitmap.hasClearPixels()
    val encoded = java.io.ByteArrayOutputStream()
    bitmap.compress(
        if (png) android.graphics.Bitmap.CompressFormat.PNG else android.graphics.Bitmap.CompressFormat.JPEG,
        if (png) 100 else 80,
        encoded,
    )
    bitmap.recycle()
    return "data:image/${if (png) "png" else "jpeg"};base64," + android.util.Base64.encodeToString(
        encoded.toByteArray(),
        android.util.Base64.NO_WRAP,
    )
}

/**
 * Запасная печать: заметки построчно средствами [android.graphics.pdf.PdfDocument].
 *
 * shortcut: это построчная вёрстка, а не типографика. Есть перенос по словам, отступы списков
 * и моноширинный шрифт для кода; нет картинок, стилей внутри строки и ссылок. Работает всегда
 * и без единой зависимости — потому и оставлена запасной.
 */
private fun drawNotes(
    target: OutputStream,
    notes: List<Note>,
) {
    val document = android.graphics.pdf.PdfDocument()
    val body = android.graphics.Paint().apply { textSize = PDF_TEXT_SIZE; isAntiAlias = true }
    val head = android.graphics.Paint().apply {
        textSize = PDF_HEAD_SIZE
        isFakeBoldText = true
        isAntiAlias = true
    }
    val mono = android.graphics.Paint().apply {
        textSize = PDF_CODE_SIZE
        typeface = android.graphics.Typeface.MONOSPACE
        isAntiAlias = true
    }
    notes.forEach { note ->
        val page = PdfPage(document)
        page.line(note.title.ifBlank { "" }, head, 0f)
        decodeBlocks(note.body).forEach { block ->
            when (block.type) {
                BlockType.HEAD -> page.line(block.html.htmlToPlainText(), head, 0f)
                BlockType.BULLET -> page.line("• " + block.html.htmlToPlainText(), body, PDF_INDENT)
                BlockType.NUMBER -> page.line("— " + block.html.htmlToPlainText(), body, PDF_INDENT)
                BlockType.CHECK ->
                    page.line((if (block.done) "☑ " else "☐ ") + block.html.htmlToPlainText(), body, PDF_INDENT)
                BlockType.QUOTE -> page.line("│ " + block.html.htmlToPlainText(), body, PDF_INDENT)
                BlockType.CODE -> block.html.htmlToPlainText().split('\n').forEach {
                    page.line(it, mono, PDF_INDENT)
                }
                BlockType.TABLE -> block.rows.forEach { row ->
                    page.line(row.joinToString("   "), mono, PDF_INDENT)
                }
                BlockType.IMAGE, BlockType.FILE ->
                    page.line("[${shownName(block)}]", body, PDF_INDENT)
                BlockType.AUDIO -> {
                    page.line("[${outsideName(block.file)}]", body, PDF_INDENT)
                    if (block.transcript.isNotBlank()) page.line(block.transcript, body, PDF_INDENT)
                }
                BlockType.LOCATION ->
                    page.line("%.5f, %.5f".format(java.util.Locale.US, block.latitude, block.longitude), body, PDF_INDENT)
                BlockType.TEXT -> page.line(block.html.htmlToPlainText(), body, 0f)
            }
        }
        page.finish()
    }
    document.writeTo(target)
    document.close()
}

private const val PDF_TEXT_SIZE = 11f
private const val PDF_HEAD_SIZE = 15f
private const val PDF_CODE_SIZE = 9.5f
private const val PDF_INDENT = 16f

/** A4 в точках при 72 dpi — размер по умолчанию для [android.graphics.pdf.PdfDocument]. */
private const val PDF_WIDTH = 595
private const val PDF_HEIGHT = 842

/** Те же размеры в дробных числах — ими считается вёрстка. */
private const val PDF_WIDTH_F = PDF_WIDTH.toFloat()
private const val PDF_HEIGHT_F = PDF_HEIGHT.toFloat()
private const val PDF_MARGIN = 40f

/** Страница PDF, которая сама переносит строки и заводит следующую, когда кончается место. */
private class PdfPage(private val document: android.graphics.pdf.PdfDocument) {
    private var number = 1
    private var page = document.startPage(
        android.graphics.pdf.PdfDocument.PageInfo.Builder(PDF_WIDTH, PDF_HEIGHT, number).create()
    )
    private var y = PDF_MARGIN

    fun line(text: String, paint: android.graphics.Paint, indent: Float) {
        val width = PDF_WIDTH_F - 2 * PDF_MARGIN - indent
        val step = paint.textSize * 1.45f
        if (text.isBlank()) {
            y += step / 2
            return
        }
        wrap(text, paint, width).forEach { part ->
            if (y + step > PDF_HEIGHT_F - PDF_MARGIN) newPage()
            y += step
            page.canvas.drawText(part, PDF_MARGIN + indent, y, paint)
        }
    }

    /** Перенос по словам; слово длиннее строки рвётся по знакам, иначе оно уедет за поле. */
    private fun wrap(text: String, paint: android.graphics.Paint, width: Float): List<String> {
        val out = mutableListOf<String>()
        var current = StringBuilder()
        text.split(' ').forEach { word ->
            val candidate = if (current.isEmpty()) word else "$current $word"
            if (paint.measureText(candidate) <= width) {
                current = StringBuilder(candidate)
                return@forEach
            }
            if (current.isNotEmpty()) out += current.toString()
            current = StringBuilder()
            var at = 0
            while (true) {
                // Не меряя весь остаток на каждой строке: иначе абзац без пробелов — японский — стоил бы минут.
                var end = at + paint.breakText(word, at, word.length, true, width, null).coerceAtLeast(1)
                if (end >= word.length) break
                // Знак из двух половин пополам не режем.
                if (word[end - 1].isHighSurrogate()) end += if (end - at > 1) -1 else 1
                out += word.substring(at, end)
                at = end
            }
            current = StringBuilder(word.substring(at))
        }
        if (current.isNotEmpty()) out += current.toString()
        return out
    }

    private fun newPage() {
        document.finishPage(page)
        number++
        page = document.startPage(
            android.graphics.pdf.PdfDocument.PageInfo.Builder(PDF_WIDTH, PDF_HEIGHT, number).create()
        )
        y = PDF_MARGIN
    }

    fun finish() = document.finishPage(page)
}

/**
 * Выгрузка одной заметки в Markdown — обычным файлом, а не архивом: ради одной заметки
 * распаковывать zip незачем.
 *
 * Возвращает число вложений, которые в файл не попали. Ноль — значит выгружено всё;
 * иначе вызывающий обязан сказать об этом человеку, а не промолчать.
 */
suspend fun exportNoteMarkdown(
    target: OutputStream,
    note: Note,
): Int = withContext(Dispatchers.IO) {
    val blocks = decodeBlocks(note.body)
    target.write(noteToMarkdown(note, blocks).toByteArray())
    blocks.count { it.file.isNotBlank() }
}

/**
 * Выгрузка одной заметки «с файлами»: zip, где лежат сама заметка (.md или .pdf) и папка
 * `media` рядом — ссылки `media/...` из Markdown в нём открываются как есть.
 *
 * Вложения защищённой заметки зашифрованы её [key]; в архив они ложатся открытыми и без
 * суффикса `.enc`, иначе снаружи их не открыть. Возвращает, скольких вложений не хватает — в
 * папке или картинкой в самом PDF, — чтобы вызывающий сказал об этом человеку.
 */
suspend fun exportNoteZip(
    context: Context,
    target: OutputStream,
    note: Note,
    key: javax.crypto.SecretKey?,
    pdf: Boolean,
): Int = withContext(Dispatchers.IO) {
    val blocks = decodeBlocks(note.body)
    val missed = HashSet<String>()
    ZipOutputStream(target.buffered()).use { zip ->
        zip.putNextEntry(ZipEntry(noteFileName(context, note, if (pdf) ".pdf" else ".md")))
        if (pdf) exportPdf(context, zip, listOf(note), key) { missed += it }
        else zip.write(noteToMarkdown(note, blocks).toByteArray())
        zip.closeEntry()
        blocks.map { it.file }.filter { it.isNotBlank() }.distinctBy(::outsideName).forEach { name ->
            // Открытое — потоком: оно бывает больше памяти. Прочтётся ли — до начала записи: начатую не отменить.
            val source = when {
                name.endsWith(".enc") -> com.pwnall.note.ui.readMedia(context, name, key)?.inputStream()
                validMediaName(name) && Vault.current?.attachmentReads(name) == true -> Vault.current?.openAttachment(name)
                else -> null
            }
            if (source == null) {
                missed += name
                return@forEach
            }
            zip.putNextEntry(ZipEntry("media/" + outsideName(name)))
            source.use { it.copyTo(zip) }
            zip.closeEntry()
        }
    }
    missed.size
}

/** Имя файла для выгрузки одной заметки: заголовок плюс нужное расширение. */
fun noteFileName(context: Context, note: Note, extension: String): String =
    markdownFileName(note, emptySet(), context.getString(R.string.untitled)).removeSuffix(".md") + extension

/**
 * Выгрузка в файл, выбранный человеком. Не дописали — ушли с экрана, заперли, кончилось место, — обрезок стираем: под
 * именем готовой копии он обманул бы того, кто на неё рассчитывает. Писать не начинали — стираем, только если он пуст.
 * Файл, выбранный уже за замком ([Vault.leaving], [shut]), не пишется вовсе: телефон мог быть в чужих руках. Замок,
 * решённый посреди записи, стирает и дописанное: весть о погасшем экране опаздывает ([ResultTrip.screenOff]).
 */
internal suspend fun <T> writeDocument(context: Context, uri: Uri, shut: () -> Boolean = { false }, write: suspend (OutputStream) -> T): T {
    var torn = false
    try {
        val session = Vault.current ?: throw LockedException()
        fun check() {
            if (session.leaving || shut()) throw LockedException()
        }
        check()
        return withContext(Dispatchers.IO) {
            // «wt», а не «w»: с Android 10 «w» прежний файл не обрезает, и после короткой выгрузки остался бы его хвост.
            val out = context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("no output stream")
            torn = true
            val written = out.use { write(it) }
            check()
            torn = false
            written
        }
    } catch (e: Throwable) {
        if (torn) withContext(NonCancellable + Dispatchers.IO) { dropDocument(context, uri) } else dropEmpty(context, uri)
        throw e
    }
}

/** До записи не дошло: пустой файл, который завёл выбор места, — мусор, а непустой — прежняя копия, и она ещё цела. */
internal suspend fun dropEmpty(context: Context, uri: Uri) = withContext(NonCancellable + Dispatchers.IO) {
    val size = runCatching {
        context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.SIZE), null, null, null)
            ?.use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null }
    }.getOrNull()
    if (size == 0L) dropDocument(context, uri)
}

/** Провайдер вправе и отказать: тогда файл остаётся, а о неудаче человеку уже сказано. */
internal fun dropDocument(context: Context, uri: Uri) {
    runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }
}
