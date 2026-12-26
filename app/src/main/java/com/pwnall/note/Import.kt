package com.pwnall.note

import android.content.Context
import android.net.Uri
import com.pwnall.note.ui.savedHere
import com.pwnall.note.vault.Container
import com.pwnall.note.vault.Space
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveInputStream
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.CRC32

/**
 * Ввоз заметок из чужих приложений.
 *
 * Формат определяется по расширению и по содержимому архива, а не по выбору человека в меню:
 * из Evernote выгрузка называется `.enex`, из Keep — это zip из Takeout, из Joplin — `.jex`,
 * а Obsidian, Anytype и Notesnook отдают папку с `.md`. Спрашивать «откуда вы переезжаете»
 * незачем — это видно из самого файла.
 *
 * Чего нельзя сделать честно, того и не обещаем:
 *  * **Apple Notes** — с телефона доступа к `NoteStore.sqlite` нет вовсе. Работает путь через
 *    выгрузку в Markdown (OS 26 и новее) или через `.enex`.
 *  * **OneNote** — `.one`/`.onepkg` это CAB с LZX внутри и двоичный MS-ONESTORE поверх;
 *    разбирать его на телефоне мы не будем. Работает путь через `onenote-md-exporter`.
 *  * **Samsung Notes** — `.sdocx` закрытый; работает путь через экспорт в PDF или в текст.
 *
 * Каждый ввоз заканчивается [ImportReport] — сколько добавлено и что именно потерялось.
 * Молчаливая зелёная галочка здесь была бы враньём: ни один формат не переносится без потерь.
 */

/** Сколько байт читаем из архива за раз. */
internal const val COPY_CHUNK = 64 * 1024

/** Больше этого одна запись архива в память не читается; остаток дочитывается вхолостую, но со счётом. */
internal const val MAX_ENTRY_BYTES = 64L * 1024 * 1024

/**
 * Предел распаковки одного архива — по всем записям и уровням вложенности вместе. Держит бомбы:
 * двадцать записей по 64 МиБ нулей весят в архиве мегабайт, а распаковываются в гигабайт.
 * Заметки он не ограничивает — только то, что вынимается из архива.
 *
 * shortcut: ввоз держит распакованное в памяти, и куча кончается раньше 2 ГБ — такой файл
 * срывается как нечитаемый (нехватку памяти ловит runCatching). Потоковый разбор понадобится,
 * только если выгрузки больше кучи станут обычным делом.
 */
internal const val UNPACK_MAX_BYTES = 2L * 1024 * 1024 * 1024
private const val UNPACK_MAX_ENTRIES = 200_000

/** Во столько раз сжимаются разве что журналы: снимки, звук и всё защищённое — почти никак, а бомба — в тысячу. */
private const val HONEST_RATIO = 50L

/**
 * Предел для архива модели речи: распакованная модель лежит на диске, а не в памяти, и большая
 * whisper в fp32 вместе с int8 честно весит больше 2 ГБ. Бомбу держит и такой предел.
 */
internal const val MODEL_UNPACK_MAX_BYTES = 8L * 1024 * 1024 * 1024

/**
 * Архивы в архивах. Notion кладёт один уровень; предел — против архива, вложенного в самого себя:
 * у каждого его уровня одна запись, и до предела записей рекурсия съела бы стек.
 */
private const val MAX_ZIP_DEPTH = 64

/** Архив распаковался бы больше предела: это не «битый файл», и человеку говорится именно так. */
class ArchiveTooBig : IOException("archive too big")

/**
 * Счёт распаковки одного архива: объём и число записей, превышение — [ArchiveTooBig]. Считается
 * выход распаковщика, а не вход: мегабайт bzip2 разворачивается в десятки гигабайт.
 *
 * [packed] — сколько сжатого уже прочитано, где общего предела быть не может: он растёт вместе с прочитанным, по
 * [HONEST_RATIO] на байт. [over] — чем кончается превышение. [alive] бросает, когда работу остановили: замок её ждёт.
 */
class UnpackBudget(
    private val maxBytes: Long = UNPACK_MAX_BYTES,
    private val packed: () -> Long = { 0 },
    private val over: () -> IOException = ::ArchiveTooBig,
    private val alive: () -> Unit = {},
) {
    private var bytes = 0L
    private var entries = 0

    /** Следующая запись архива. */
    fun entry() {
        if (++entries > UNPACK_MAX_ENTRIES) throw ArchiveTooBig()
    }

    /**
     * Поток, который считает всё, что из него прочли. Пропуск тоже идёт через чтение: иначе
     * архив промотал бы запись сам, одним вызовом — мимо счёта.
     */
    fun counted(input: InputStream): InputStream = object : FilterInputStream(input) {
        override fun read(): Int = super.read().also { if (it >= 0) take(1) }

        override fun read(b: ByteArray, off: Int, len: Int): Int =
            super.read(b, off, len).also { if (it > 0) take(it.toLong()) }

        override fun skip(n: Long): Long {
            val chunk = ByteArray(COPY_CHUNK)
            var left = n
            while (left > 0) {
                val read = read(chunk, 0, minOf(left, COPY_CHUNK.toLong()).toInt())
                if (read < 0) break
                left -= read
            }
            return n - left
        }
    }

    fun take(count: Long) {
        alive()
        bytes += count
        if (bytes > maxBytes + HONEST_RATIO * packed()) throw over()
    }
}

/**
 * Один ввозимый файл. Счёт распаковки — общий на все его уровни вложенности; [files] — имена вложений, которые он
 * положил или взял готовыми, — общие на весь заход. [spare] — см. [vaultSpare].
 */
private class Intake(val context: Context, val files: MutableSet<String>, spare: Long, val alive: () -> Unit) {
    val budget = UnpackBudget(alive = alive)

    /** Сколько весит сам файл. */
    var packed = 0L

    /**
     * Записанное в хранилище. Архивы в архиве распаковываются по одному, и память их не держит, а разметка в блоках
     * весит в сотню раз больше самой себя: без этого предела файл в мегабайт занял бы телефон насовсем.
     */
    private val written = UnpackBudget(spare, { packed }, Space::NoSpaceException)

    /** Запись длиной [size] — до того, как она легла. Меньше блока не занимает ни одна. */
    fun writing(size: Int) = written.take(Container.BLOCK.toLong() + size)

    /** Вложение из чужой выгрузки — в хранилище открытого пространства. */
    fun store(name: String, data: ByteArray) {
        val vault = Vault.current ?: throw LockedException()
        // Раньше записи: уборка в другом окне не должна застать файл ничьим.
        files += name
        // Имя у вложения из ENEX — хэш содержимого: лежащее вложение с тем же размером — то же самое,
        // и переписывать его незачем. Если читается: потерявшее блоки ввоз возвращает.
        if (vault.attachmentLength(name) == data.size.toLong() && vault.attachmentReads(name)) return
        // Место съёмки из чужой выгрузки дальше не едет — ни в копию, ни в синхронизацию.
        val clean = stripExifLocation(data)
        writing(clean.size)
        // Put заменяет запись одним коммитом; удаление перед ним оставляло миг, в который вложения нет вовсе.
        vault.putAttachment(name, clean.size.toLong(), clean.inputStream())
        savedHere[name] = System.currentTimeMillis()
    }

}

suspend fun importFiles(context: Context, sources: List<Uri>, spare: Long = vaultSpare(context)): ImportReport =
    withContext(Dispatchers.IO) {
        val vault = Vault.current ?: throw LockedException()
        // Ввоз — работа сеанса: замок отменяет его и дожидается уборки ниже ([Vault.attach]), прежде чем
        // записать последнее и закрыть базу.
        vault.attach(currentCoroutineContext().job)
        // Вложения ложатся раньше заметок: пока те не записаны, файлы держим сами, иначе второй ввоз или уборка в
        // другом окне сочли бы их брошенными. И стираем в конце только своё — у того ввоза на руках тоже ничьи.
        val owner = Any()
        val files: MutableSet<String> = ConcurrentHashMap.newKeySet()
        LiveMedia.hold(owner, files)
        var report = ImportReport()
        try {
            val alive = alive()
            withContext(importAlive.asContextElement(alive)) {
                sources.forEach { uri ->
                    // Остановленный ввоз не читает следующих файлов: их записи всё равно не лягут.
                    ensureActive()
                    val name = fileName(context, uri)
                    val intake = Intake(context, files, spare, alive)
                    report += runCatching { importOne(intake, uri, name) }
                        .getOrElse { if (it is CancellationException) throw it else unreadable(name, it) }
                }
            }
        } finally {
            // Вложения ложатся на диск раньше заметок, и не всем находится заметка: повтор
            // пропущен, ресурс ни на что не сослался, чтение оборвалось, ввоз остановил замок. Такие
            // стираются сразу.
            withContext(NonCancellable) {
                mediaLock.withLock {
                    LiveMedia.release(owner)
                    dropFiles(context, files)
                }
            }
        }
        // Окно на рабочем столе показывает заголовки: новые заметки должны появиться и там.
        Widget.refresh(context)
        // Не записалось — об этом говорит полоса над экраном ([Persist.error]), а отчёт о ввозе не пропадает.
        vault.persist.flush()
        report
    }

/**
 * Файл, который не ввёзся или ввёзся не до конца: в отчёт — сорванным, со своим именем и настоящей причиной. Предел
 * распаковки и кончившееся место — не «битый файл».
 */
private fun unreadable(name: String, error: Throwable? = null): ImportReport {
    val reason = when (error) {
        is ArchiveTooBig -> R.string.import_archive_too_big
        is Space.NoSpaceException -> R.string.vault_reserve_full
        else -> R.string.import_lost_unreadable
    }
    return ImportReport(failed = 1, lost = listOf(LostItem(name, Loss(reason))))
}

private suspend fun importOne(intake: Intake, uri: Uri, name: String): ImportReport {
    // Без предела, но порциями: чтение, которое остановил замок, не дочитывается до конца.
    val bytes = intake.context.contentResolver.openInputStream(uri)
        ?.use { it.whileAlive(intake.alive).readBytes() }
        ?: return unreadable(name)
    intake.packed = bytes.size.toLong()
    return importBytes(intake, bytes, name)
}

/** Проверка для долгого разбора: ввоз, который остановил замок, бросает его посреди файла. */
internal suspend fun alive(): () -> Unit = currentCoroutineContext().let { context -> { context.ensureActive() } }

/** Тот же поток, но читается, только пока работу не остановили: [alive] спрашивают на каждом куске. */
internal fun InputStream.whileAlive(alive: () -> Unit): InputStream = UnpackBudget(Long.MAX_VALUE, alive = alive).counted(this)

/** Разбор одного файла по его имени и содержимому. Вынесено отдельно ради вложенных архивов. */
private suspend fun importBytes(intake: Intake, bytes: ByteArray, name: String): ImportReport {
    val lower = name.lowercase()
    return when {
        lower.endsWith(".enex") -> {
            // Оборванный файл отдаёт целые заметки до обрыва, но чистым такой ввоз не считается.
            var broken = ImportReport()
            writeAll(intake, parseEnex(bytes, name.substringBeforeLast('.'), alive()) { broken = unreadable(name) }) + broken
        }
        lower.endsWith(".jex") -> importJex(intake, bytes, name)
        lower.endsWith(".zip") || lower.endsWith(".bear2bk") || lower.endsWith(".textpack") ->
            importZip(intake, bytes, name)
        lower.endsWith(".json") -> importJson(intake, bytes, name)
        // Страница без своего архива: картинок рядом нет, и отчёт их назовёт.
        PAGE_FILES.any { lower.endsWith(it) } -> writeAll(intake, listOf(parseNotionPage(bytes.decodeToString(), name) { null }))
        else -> importPlainText(intake, bytes, name)
    }
}

// ------------------------------------------------------------------ отдельные файлы

private suspend fun importPlainText(intake: Intake, bytes: ByteArray, name: String): ImportReport {
    // Снимок, документ или своя же копия, выбранные по ошибке: заметка из нечитаемых знаков — не ввоз.
    if (0 in bytes || bytes.decodeToString(0, minOf(bytes.size, 5)) == "%PDF-") return unreadable(name)
    val text = bytes.decodeToString()
    // Расшифрованную копию Standard Notes отдаёт файлом `.txt`, хотя внутри JSON.
    val standard = parseStandardNotes(text, alive())
    if (standard.isNotEmpty()) return writeAll(intake, standard)
    val note = parseMarkdownFile(text, name)
    return (if (note != null) writeAll(intake, listOf(note)) else textless(name)) + ImportReport(properties = droppedProperties(text))
}

private fun textless(name: String) = ImportReport(skipped = 1, textless = listOf(name))

/** Заметка из файла с разметкой, сам он пришёл или в архиве: заголовок — из текста, а нет его — из имени; null — пусто. */
internal fun parseMarkdownFile(text: String, name: String, attachment: ((String) -> String?)? = null): ImportedNote? {
    val body = stripFrontMatter(text)
    // В `.txt` текст набран руками: `&nbsp;` в нём — это `&nbsp;`.
    val blocks = if (name.endsWith(".txt", ignoreCase = true)) markdownToBlocks(body, attachment) else importedMarkdown(body, attachment)
    val head = (blocks.firstOrNull() ?: return null).takeIf { it.type == BlockType.HEAD }
    return ImportedNote(
        title = head?.html?.htmlToPlainText()?.trim().orEmpty().ifBlank { name.substringBeforeLast('.') },
        blocks = if (head != null) blocks.drop(1) else blocks,
        tag = frontMatterTag(text),
    )
}

/** `.json` — это либо расшифрованная копия Standard Notes, либо одна заметка Google Keep. */
private suspend fun importJson(intake: Intake, bytes: ByteArray, name: String): ImportReport {
    val text = bytes.decodeToString()
    val standard = parseStandardNotes(text, alive())
    if (standard.isNotEmpty()) return writeAll(intake, standard)
    val keep = parseKeep(text) { null }
    if (keep != null) return writeAll(intake, listOf(keep))
    return ImportReport(skipped = 1, lost = listOf(LostItem(name, Loss(R.string.import_lost_unknown))))
}

// ------------------------------------------------------------------ Joplin JEX

/** `.jex` — это обычный tar, внутри которого по файлу на объект и папка `resources`. */
private suspend fun importJex(intake: Intake, bytes: ByteArray, name: String): ImportReport {
    // Оборванный файл отдаёт целые записи до обрыва, но чистым такой ввоз не считается — как и ENEX.
    var broken = ImportReport()
    val entries = readTar(bytes) { broken = unreadable(name) }
    val names = mutableMapOf<String, String>()
    entries.filterKeys { it.contains("resources/") }.forEach { (path, data) ->
        currentCoroutineContext().ensureActive()
        val id = path.substringAfterLast('/')
        val stored = "imp-${UUID.randomUUID()}.${mediaExtension(id.substringAfterLast('.', "bin"))}"
        intake.store(stored, data)
        names[id.substringBeforeLast('.')] = stored
    }
    val items = entries.filterKeys { it.endsWith(".md") && !it.contains("resources/") }.values
    val job = currentCoroutineContext()
    val shelf = JoplinShelf(items.asSequence().onEach { job.ensureActive() }.map { it.decodeToString() })
    // Ссылки Joplin на вложения — вида `:/32-hex`.
    val notes = items.mapNotNull { data ->
        job.ensureActive()
        parseJoplinItem(data.decodeToString(), shelf) { ref -> names[ref.removePrefix(":/")] }
    }
    return writeAll(intake, notes) + unclaimed(name, names, notes) + broken
}

/** Вложения архива [archive], на которые не сослалась ни одна заметка: они стираются, и отчёт об этом говорит. */
private fun unclaimed(archive: String, stored: Map<String, String>, notes: List<ImportedNote>): ImportReport {
    val used = notes.flatMapTo(HashSet()) { note -> note.blocks.map { it.file } }
    val rest = stored.filterValues { it !in used }.entries.distinctBy { it.value }.map { it.key.substringAfterLast('/') }
    if (rest.isEmpty()) return ImportReport()
    return ImportReport(lost = listOf(LostItem(archive, Loss(R.string.import_lost_unclaimed, rest.counted()))))
}

/**
 * Минимальный читатель tar (формат ustar). Нужен ровно для `.jex`, поэтому ни сжатия,
 * ни длинных имён GNU он не знает: Joplin их и не пишет. [onTruncated] — файл кончился раньше архива.
 */
internal fun readTar(bytes: ByteArray, onTruncated: () -> Unit = {}): Map<String, ByteArray> {
    val out = LinkedHashMap<String, ByteArray>()
    var offset = 0
    while (true) {
        // Целый архив кончается нулевым блоком: не дошли до него — файл оборван, хотя бы и ровно между записями.
        if (offset + 512 > bytes.size) {
            onTruncated()
            break
        }
        val header = bytes.copyOfRange(offset, offset + 512)
        if (header.all { it == 0.toByte() }) break
        val name = String(header, 0, 100).trimEnd('\u0000', ' ')
        val sizeField = String(header, 124, 12).trim().trimEnd('\u0000', ' ')
        val size = sizeField.takeIf { it.isNotEmpty() }?.toLongOrNull(8) ?: 0L
        val type = header[156].toInt().toChar()
        offset += 512
        if (offset + size > bytes.size) {
            onTruncated()
            break
        }
        if (size > 0) {
            // '0' и '\u0000' — обычный файл; каталоги и ссылки пропускаем.
            if (type == '0' || type == '\u0000') {
                out[name] = bytes.copyOfRange(offset, offset + size.toInt())
            }
            // Содержимое всегда дополняется нулями до границы в 512 байт.
            offset += ((size + 511) / 512 * 512).toInt()
        }
    }
    return out
}

// ------------------------------------------------------------------ ZIP

/** Всё, что приезжает архивом: Takeout, Notion, Bear, Obsidian, Anytype, Notesnook. */
private suspend fun importZip(intake: Intake, bytes: ByteArray, name: String, depth: Int = 0): ImportReport {
    if (depth > MAX_ZIP_DEPTH) throw ArchiveTooBig()
    val oversized = mutableListOf<String>()
    val unsafe = mutableListOf<String>()
    // Оборванный архив отдаёт целые записи до обрыва, но чистым такой ввоз не считается — как и ENEX.
    var broken: ImportReport? = null
    val times = HashMap<String, Long>()
    val unpacked = readZip(bytes, intake.budget, oversized, unsafe, times) { broken = unreadable(name) }
    // Запись больше предела не ввозится вовсе — и не молча: обрезок вместо файла был бы битым вложением.
    val report = Tally()
    report += ImportReport(
        lost = oversized.map { LostItem(it.substringAfterLast('/'), Loss(R.string.import_lost_too_big)) } +
            unsafe.map { LostItem(it, Loss(R.string.import_lost_outside)) },
    )
    broken?.let { report += it }
    if (unpacked.isEmpty()) return report.report() + ImportReport(skipped = if (broken == null) 1 else 0)

    // Вложенные архивы Notion: `Export-{id}-Part-1.zip` внутри общего. Соседи ввозятся следом: в хранилище
    // Obsidian архив лежит и просто вложением.
    val (nested, entries) = unpacked.entries.partition { it.key.lowercase().endsWith(".zip") && !isOwnMedia(it.key) }
        .let { (zips, rest) -> zips to rest.associate { it.key to it.value } }
    for ((inner, data) in nested) {
        try {
            report += importZip(intake, data, inner, depth + 1)
        } catch (e: ArchiveTooBig) {
            // Предел кончился посреди частей: ввезённое до него остаётся и числится в отчёте.
            report += unreadable(inner.substringAfterLast('/'), e)
            break
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // Битый архив — как и прочий битый файл, соседей не отменяет. И тот, что не поместился в память, тоже.
            report += unreadable(inner)
        }
    }
    if (entries.isEmpty()) return report.report()

    val stored = mutableMapOf<String, String>()
    entries.forEach { (path, data) ->
        currentCoroutineContext().ensureActive()
        if (!isAttachment(path, entries) || data.isEmpty()) return@forEach
        val file = "imp-${UUID.randomUUID()}.${mediaExtension(path.substringAfterLast('.', "bin"))}"
        try {
            intake.store(file, data)
        } catch (e: Space.NoSpaceException) {
            // Без вложений заметки архива не кладём: повтор, когда место найдётся, ввезёт их целиком. А вложенные архивы
            // выше уже ввезены и числятся в отчёте.
            return report.report() + unreadable(name.substringAfterLast('/'), e)
        }
        // Ссылаться на вложение могут и по полному пути, и по одному имени.
        stored[path] = file
        stored.putIfAbsent(path.substringAfterLast('/'), file)
    }

    val notes = mutableListOf<ImportedNote>()
    val contents = notionContents(entries)
    // Одна на папку: `text.md` и `TEXT.md` в чужом архиве лежат рядом сотнями.
    val infos = HashMap<String, BundleInfo>()
    entries.forEach { (path, data) ->
        // Замок ждёт ввоза: остановленный не разбирает архив до конца.
        currentCoroutineContext().ensureActive()
        if (isOwnMedia(path)) return@forEach
        val lower = path.lowercase()
        val attachment = { ref: String -> attachmentFor(stored, path, ref) }
        val bundle = bundleOf(path, entries)
        // Один битый файл архива не отменяет ввоз остальных: он уходит в отчёт, соседи ввозятся.
        runCatching<Unit> { when {
            // Bear, Ulysses: каждая заметка — папка `.textbundle` с text.md и info.json рядом.
            bundle != null -> {
                val info = infos.getOrPut(bundle) { parseTextBundleInfo(entries["$bundle/info.json"]?.decodeToString().orEmpty()) }
                val (markdown, lost) = bearToMarkdown(data.decodeToString())
                notes += ImportedNote(
                    title = info.title.ifBlank { bundle.substringAfterLast('/').removeSuffix(".textbundle") },
                    blocks = importedMarkdown(markdown, attachment),
                    tag = bearTags(markdown),
                    createdAt = info.createdAt,
                    updatedAt = info.updatedAt.takeIf { it > 0 } ?: times[path] ?: 0,
                    pinned = info.pinned,
                    archived = info.archived,
                    trashed = info.trashed,
                    // Зашифрованная приезжает без текста: пустая заметка под её именем сошла бы за ввезённую.
                    encrypted = info.encrypted && markdown.isBlank(),
                    lost = lost + listOfNotNull(Loss(R.string.import_lost_source).takeIf { info.sourced }),
                ).inside(bundle.substringBeforeLast('/', "").split('/').filterNot { it.endsWith(".bear2bk") })
            }
            lower.endsWith(".enex") ->
                notes += parseEnex(data, path.substringAfterLast('/').substringBeforeLast('.'), alive()) { report += unreadable(path) }
            lower.endsWith(".json") && inKeep(path) -> {
                parseKeep(data.decodeToString(), attachment)?.let { notes += it }
            }
            PAGE_FILES.any { lower.endsWith(it) } -> {
                if (path in contents || isKeepTwin(path, entries)) return@forEach
                notes += parseNotionPage(data.decodeToString(), path.substringAfterLast('/'), attachment)
                    .inside(path.substringBeforeLast('/', "").split('/').map(::stripNotionId))
            }
            lower.endsWith(".md") || lower.endsWith(".markdown") || lower.endsWith(".txt") -> {
                val text = data.decodeToString()
                // Расшифрованная копия Standard Notes лежит одним файлом `.txt` в корне архива.
                val standard = if (lower.endsWith(".txt")) parseStandardNotes(text, alive()) else emptyList()
                if (standard.isNotEmpty()) {
                    notes += standard
                    return@forEach
                }
                val file = path.substringAfterLast('/')
                val note = parseMarkdownFile(text, file, attachment)
                if (note != null) {
                    // Дата файла Obsidian и есть дата заметки: другой у него нет.
                    notes += note.copy(updatedAt = times[path] ?: 0).inside(path.substringBeforeLast('/', "").split('/'))
                } else {
                    report += textless(file)
                }
                report += ImportReport(properties = droppedProperties(text))
            }
        } }.onFailure { if (it is CancellationException) throw it else report += unreadable(path) }
    }
    return writeAll(intake, notes) + report.report() + unclaimed(name, stored, notes)
}

/** Заметка в папках [path] архива, от верхней. */
private fun ImportedNote.inside(path: List<String>): ImportedNote {
    val folders = path.filter { it.isNotBlank() }
    return copy(folder = folders.lastOrNull().orEmpty(), parents = folders.dropLast(1))
}

/** Имена текста внутри папки TextBundle. */
private val BUNDLE_TEXTS = listOf("text.md", "text.markdown", "text.txt")

/**
 * Папка TextBundle, чей текст — файл [path]; null — обычный файл. Одного имени `text.md` мало: у заметки «text» из
 * хранилища Obsidian ни окончания `.textbundle` у папки, ни `info.json` рядом нет.
 */
internal fun bundleOf(path: String, entries: Map<String, ByteArray>): String? =
    path.substringBeforeLast('/', "").takeIf {
        path.substringAfterLast('/').lowercase() in BUNDLE_TEXTS &&
            (it.endsWith(".textbundle", ignoreCase = true) || it.isNotEmpty() && "$it/info.json" in entries)
    }

private val PAGE_FILES = listOf(".html", ".htm")

/** Файлы архива, которые ввоз разбирает как заметки. */
private val NOTE_FILES = PAGE_FILES + listOf(".md", ".markdown", ".txt", ".enex")

/** Номер страницы Notion в тексте её оглавления — до последней цифры: перед ним в ссылке стоит `%20`. */
private val PAGE_NUMBER = Regex("[0-9a-f]{32}(?![0-9a-f])")

/**
 * Оглавления выгрузки Notion — `index.html` со ссылками на страницы: у тех в имени номер, и он же в ссылке. `index.html`
 * без таких ссылок — обычная страница, и ввозится она как все.
 */
internal fun notionContents(entries: Map<String, ByteArray>): Set<String> {
    val pages = entries.keys.filter { path -> PAGE_FILES.any { path.endsWith(it, ignoreCase = true) } }
    val numbers = pages.mapTo(HashSet(), ::notionId) - ""
    if (numbers.isEmpty()) return emptySet()
    return pages.filter { it.substringAfterLast('/').startsWith("index.") }.filterTo(HashSet()) { path ->
        var linked = false
        entries.getValue(path).decodeToString().eachMatch(PAGE_NUMBER) { if (it.value in numbers) linked = true }
        linked
    }
}

/**
 * Вложение собственной выгрузки ([exportMarkdown]): лежит в `media/` под именем, какое даёт только само приложение, — и
 * остаётся вложением, будь оно хоть текстом, хоть страницей, хоть архивом.
 */
private val OWN_MEDIA = Regex("""(?:^|/)media/(?:imp-)?[0-9a-f-]{32,36}\.[^/]+$""")

internal fun isOwnMedia(path: String): Boolean = OWN_MEDIA.containsMatchIn(path)

/** Папка Google Keep в архиве Takeout. */
private fun inKeep(path: String) = path.contains("Keep", ignoreCase = true)

/**
 * Вложение ли файл [path] архива [entries]: всё, чего ввоз не разбирает сам. Из `.json` он читает заметки Keep и
 * `info.json` заметки Bear; прочие, как и таблицы `.csv`, кладутся, и на кого не сослались — назовёт отчёт ([unclaimed]).
 */
internal fun isAttachment(path: String, entries: Map<String, ByteArray>): Boolean {
    if (isOwnMedia(path)) return true
    val lower = path.lowercase()
    if (NOTE_FILES.any { lower.endsWith(it) }) return false
    if (!lower.endsWith(".json")) return true
    val bundle = path.removeSuffix("info.json")
    if (bundle.endsWith("/") && BUNDLE_TEXTS.any { bundle + it in entries }) return false
    return !inKeep(path) || parseKeep(entries.getValue(path).decodeToString()) { null } == null
}

/**
 * Страница ли [path] заметки, которую приносит `.json` рядом с ней: Takeout кладёт каждую заметку Keep обоими файлами.
 * Страница без такой пары ввозится сама.
 */
internal fun isKeepTwin(path: String, entries: Map<String, ByteArray>): Boolean {
    val note = path.substringBeforeLast('.') + ".json"
    return inKeep(path) && note in entries && !isAttachment(note, entries)
}

/** Метка порядка байтов в начале файла: сама она не текст, а первую строку без неё не узнать. */
private const val BOM = "\uFEFF"

/** Строка YAML-шапки: `ключ: значение`, пункт списка, продолжение с отступом, конец списка, примечание или пустая. */
private val YAML_LINE = Regex("""^(?:[\s#\]}-]|[^:]++:(?:\s|$)|$)""")

/** Ключ меток. Значение — в той же строке через запятую, `[списком]` в одну или несколько строк или пунктами ниже. */
private val YAML_TAGS = Regex("""(?mi)^tags?:[^\S\n]*+""")

/** Примечание в конце строки. `#слово` — не оно: так в шапке пишут и сами метки. */
private val YAML_NOTE = Regex("""(?m)(?:^|[^\S\n])#(?:[^\S\n].*)?$""")

/** С этих знаков строка шапки не ключ, а продолжение, пункт, примечание или конец списка. */
private const val YAML_INNER = " \t#-]}"

/** Значения, которые метками не бывают: пустое и начало многострочного текста. */
private val YAML_NOTHING = setOf("null", "~", "{}", "|", "|-", ">", ">-")

/**
 * YAML-шапка Obsidian между строками `---` и текст после неё. С черты начинаются и обычные файлы — строкой из многих
 * дефисов или линейкой: в них всё, что между двумя чертами, — текст, и он остаётся на месте, а шапка пуста.
 */
private fun splitFrontMatter(source: String): Pair<String, String> {
    val text = source.removePrefix(BOM)
    val lines = text.split('\n')
    if (lines[0].trimEnd() != "---") return "" to text
    val end = (1 until lines.size).firstOrNull { lines[it].trimEnd().let { line -> line == "---" || line == "..." } } ?: return "" to text
    val head = lines.subList(1, end)
    val yaml = head.all { YAML_LINE.containsMatchIn(it) } && head.any { it.isNotBlank() && it[0] !in YAML_INNER }
    if (!yaml) return "" to text
    return head.joinToString("\n") to lines.subList(end + 1, lines.size).joinToString("\n").trimStart('\n')
}

/** Шапка в текст не идёт, но метку из неё взять можно. */
internal fun stripFrontMatter(source: String): String = splitFrontMatter(source).second

internal fun frontMatterTag(source: String): String {
    val head = splitFrontMatter(source).first.replace(YAML_NOTE, "")
    val key = YAML_TAGS.find(head) ?: return ""
    val value = head.substring(key.range.last + 1)
    val items = when {
        value.trimStart().startsWith("[") -> value.substringAfter('[').substringBefore(']', "").split(',')
        value.startsWith("\n") -> value.lineSequence().filter { it.isNotBlank() }.map { it.trimStart() }
            .takeWhile { it.startsWith("-") }.map { it.drop(1) }.toList()
        else -> value.lineSequence().first().split(",", " #")
    }
    return items.map { it.trim().trim('"', '\'').removePrefix("#") }.filter { it !in YAML_NOTHING }.toTagField()
}

/** Ключи шапки, кроме меток: таких свойств у заметки нет, и отчёт их называет. Свойства без значения не в счёт — терять нечего. */
internal fun droppedProperties(source: String): List<String> {
    val head = splitFrontMatter(source).first.replace(YAML_NOTE, "").lines().filter { it.isNotBlank() }
    return head.mapIndexedNotNull { i, line ->
        val value = line.substringAfter(':').trim().trim('"', '\'', '[', ']', ' ')
        val continued = head.getOrNull(i + 1)?.let { it[0] in " \t-" } == true
        line.substringBefore(':').trim().trim('"', '\'').take(LINK_NAMED)
            .takeIf { line[0] !in YAML_INNER && !YAML_TAGS.containsMatchIn(line) && (continued || value.isNotEmpty() && value !in YAML_NOTHING) }
    }
}

/** Свои пометки macOS в архиве — `__MACOSX/` и `._имя` рядом с файлом: в них нет ничего из заметок. */
private fun macMark(name: String) = name.startsWith("__MACOSX/") || name.substringAfterLast('/').startsWith("._")

/** Сколько записей обещает конец zip: null — конца нет, файл оборван; 0xFFFF — число не поместилось (zip64). */
private fun zipCount(bytes: ByteArray): Int? {
    fun at(index: Int) = bytes[index].toInt() and 0xFF
    // Последняя запись — 22 байта и примечание не длиннее 64 КБ.
    val end = (bytes.size - 22 downTo maxOf(0, bytes.size - 22 - 0xFFFF))
        .firstOrNull { at(it) == 'P'.code && at(it + 1) == 'K'.code && at(it + 2) == 5 && at(it + 3) == 6 } ?: return null
    return at(end + 10) or (at(end + 11) shl 8)
}

/** 2 января 1980 года. Раньше даты в архиве не бывает: первым днём помечают запись, у которой её нет. */
private const val ZIP_FIRST_DAY = 315_619_200_000

/** Имя записи — в UTF-8, есть о том отметка в архиве или нет. Имя, записанное иначе, прочлось бы чужими буквами. */
private fun ZipArchiveEntry.readsName(): Boolean =
    nameSource == ZipArchiveEntry.NameSource.UNICODE_EXTRA_FIELD ||
        runCatching { Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(rawName)) }.isSuccess

/**
 * [oversized] — записи больше [MAX_ENTRY_BYTES], [unsafe] — с путём за пределы архива: в итог они не попадают, их
 * имена — сюда. [times] — когда файлы изменены, у кого это известно. [onBroken] — прочиталось не всё: архив оборван,
 * повреждён или под паролем.
 *
 * Не `java.util.zip`: копию Bear тот обрывает на первой же записи. Размеры в ней стоят после данных и по восемь байт,
 * а он ждёт там по четыре, пока файл не больше 4 ГБ.
 */
internal fun readZip(
    bytes: ByteArray,
    budget: UnpackBudget = UnpackBudget(),
    oversized: MutableList<String>? = null,
    unsafe: MutableList<String>? = null,
    times: MutableMap<String, Long>? = null,
    onBroken: () -> Unit = {},
): Map<String, ByteArray> {
    val out = LinkedHashMap<String, ByteArray>()
    val sums = mutableListOf<Pair<ZipArchiveEntry, Long>>()
    var seen = 0
    var broken = false
    try {
        ZipArchiveInputStream(bytes.inputStream(), "UTF-8", true, true).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                seen++
                // Предел считает файлы, как и говорит о нём сообщение; папки — не файлы, и данных у них нет.
                if (!entry.isDirectory) budget.entry()
                val data = budget.counted(zip)
                // Имя записи из архива в путь не превращается, но проверить его всё равно надо:
                // распаковкой «..» в чужие каталоги ломали не одно приложение. Многоточие в имени — не путь.
                // Пропущенная запись дочитывается вхолостую: иначе её распаковал бы сам архив — мимо счёта.
                val climbs = entry.name.split('/', '\\').any { it == ".." }
                val named = entry.readsName()
                if (!named) broken = true
                if (entry.isDirectory || climbs || !named || macMark(entry.name)) {
                    data.skip(Long.MAX_VALUE)
                    if (climbs && !entry.isDirectory) unsafe?.add(entry.name)
                    continue
                }
                val read = data.readCapped()
                if (read == null) {
                    oversized?.add(entry.name)
                } else {
                    out[entry.name] = read
                    if (entry.time in ZIP_FIRST_DAY..System.currentTimeMillis()) times?.put(entry.name, entry.time)
                    sums += entry to CRC32().apply { update(read) }.value
                }
            }
        }
        // Чтение кончается молча и на обрыве ровно между записями, и на испорченном заголовке посреди архива.
        val promised = zipCount(bytes)
        if (promised == null || promised != 0xFFFF && seen < promised) broken = true
    } catch (e: ArchiveTooBig) {
        throw e
    } catch (_: IOException) {
        broken = true
    }
    // Сумму читалка не сверяет, а стоит она бывает и после данных: известна, только когда прочитано дальше.
    sums.forEach { (entry, sum) ->
        if (entry.crc != sum) {
            out.remove(entry.name)
            broken = true
        }
    }
    if (broken) onBroken()
    return out
}

/**
 * Запись целиком или null, если она больше [MAX_ENTRY_BYTES]: обрезок вместо файла — битое вложение, которое
 * отчёт посчитал бы ввезённым. Остаток дочитывается вхолостую, но со счётом.
 */
private fun InputStream.readCapped(): ByteArray? {
    val buffer = ByteArrayOutputStream()
    val chunk = ByteArray(COPY_CHUNK)
    while (true) {
        val read = read(chunk)
        if (read <= 0) break
        buffer.write(chunk, 0, read)
        if (buffer.size() > MAX_ENTRY_BYTES) {
            skip(Long.MAX_VALUE)
            return null
        }
    }
    return buffer.toByteArray()
}

// ------------------------------------------------------------------ запись в базу

/**
 * Живые заметки, среди которых ввоз ищет повтор: тот же заголовок и тот же текст. По одному заголовку пропала бы другая
 * заметка — «Покупки» бывают у каждого. Текст — [text] — читается только у одноимённых [notes].
 */
internal class Repeats(notes: List<NoteTitle>, private val text: suspend (String) -> String?) {
    private val named = notes.groupBy({ key(it.title) }, { it.id })
    private val read = HashMap<String, Map<String?, List<String>>>()

    private fun key(title: String) = title.trim().lowercase()

    suspend fun of(title: String, plain: String): List<String> =
        read.getOrPut(key(title)) { named[key(title)].orEmpty().groupBy { text(it) } }[plain].orEmpty()
}

/**
 * Те же ли у заметок вложения — по содержимому: имена каждый ввоз даёт новые. Иначе пропала бы заметка-фото без слов.
 * Заметок без слов бывают тысячи, и сверяются они каждая с каждой: файл читается один раз, его хэш помнит [sums].
 */
private fun sameFiles(vault: Vault, sums: MutableMap<String, BackupFile?>, mine: List<String>, theirs: List<String>): Boolean {
    fun sum(name: String) = sums.getOrPut(name) { stored(vault, name) }
    return mine.size == theirs.size && mine.zip(theirs).all { (a, b) ->
        a == b || vault.attachmentLength(a) == vault.attachmentLength(b) && sum(a)?.matches(sum(b)) == true
    }
}

/** Чего не различает поисковый текст заметки ([plainOf]): отступы и строки кода, границы ячеек, адреса ссылок. */
internal fun exactOf(blocks: List<Block>): List<Any> = blocks.map {
    when (it.type) {
        BlockType.CODE -> it.html.htmlToPlainText()
        BlockType.TABLE -> it.rows
        else -> linkAddresses(it.html)
    }
}.filter { it != emptyList<String>() }

private fun fileNames(blocks: List<Block>): List<String> = blocks.map { it.file }.filter { it.isNotBlank() }

private const val MAX_FOLDER_DEPTH = 64

/**
 * Пишет разобранные заметки. Папки создаются по именам из исходного приложения, вложения, которые заметка
 * принесла с собой, кладутся в хранилище, а уже лежащая заметка ([Repeats]) пропускается — повторный ввоз
 * того же архива не должен плодить дубли.
 */
private suspend fun writeAll(intake: Intake, notes: List<ImportedNote>): ImportReport {
    if (notes.isEmpty()) return ImportReport()
    val vault = Vault.current ?: throw LockedException()
    val db = vault.db
    val dao = db.notes()
    val folders = db.folders()
    // Снимок до начала ввоза: заметки из этого же архива в него не попадают и друг друга не вытесняют.
    val before = Repeats(dao.comparable()) { db.note(it)?.plain }
    // Имя — внутри своей папки: «Входящие» бывают в нескольких блокнотах Joplin. Папка без папок над ней находится и
    // по одному имени, где бы она у человека ни лежала.
    val known = folders.list()
    val folderIds = known.associate { (it.parentId to it.name) to it.id }.toMutableMap()
    val byName = known.associate { it.name to it.id }

    val report = Tally()
    val added = mutableListOf<Note>()
    val sums = HashMap<String, BackupFile?>()
    val read = HashMap<String, Pair<List<String>, List<Any>>>()
    suspend fun stored(id: String) =
        read[id] ?: db.note(id)?.let { decodeBlocks(it.body) }?.let { fileNames(it) to exactOf(it) }?.also { read[id] = it }
    notes.forEachIndexed { at, found ->
        val imported = shortTitle(found.title, found.blocks).let { (title, blocks) -> found.copy(title = title, blocks = blocks) }
        val lost = mutableListOf<LostItem>()
        val label = imported.title
        if (imported.trashed) {
            report += ImportReport(skipped = 1, lost = listOf(LostItem(label, Loss(R.string.import_lost_trashed))))
            return@forEachIndexed
        }
        if (imported.encrypted) {
            report += ImportReport(failed = 1, lost = listOf(LostItem(label, Loss(R.string.import_lost_encrypted))))
            return@forEachIndexed
        }
        imported.lost.forEach { lost += LostItem(label, it) }

        imported.attachments.forEach { (name, data) ->
            runCatching {
                require(validMediaName(name))
                intake.store(name, data)
            }.onFailure {
                val what = if (it is Space.NoSpaceException) Loss(R.string.vault_reserve_full) else Loss(R.string.import_lost_unsaved, name)
                // Место кончилось для всех вложений заметки сразу: причина — один раз.
                if (lost.none { item -> item.what == what }) lost += LostItem(label, what)
            }
        }

        val blocks = imported.blocks.ifEmpty { listOf(Block()) }
            .map { if (it.file.isBlank()) it else it.copy(sizeBytes = vault.attachmentLength(it.file) ?: 0L) }
        val plain = plainOf(blocks)
        // Повтор определяем по содержимому: стабильного идентификатора нет ни у Keep, ни у ENEX,
        // а у тех, у кого он есть, он всё равно чужой и в нашей базе не хранится.
        val files = fileNames(blocks)
        val exact = exactOf(blocks)
        if (before.of(imported.title, plain).any { id ->
                stored(id)?.let { (theirs, same) -> same == exact && sameFiles(vault, sums, theirs, files) } == true
            }
        ) {
            report += ImportReport(skipped = 1, lost = lost)
            return@forEachIndexed
        }

        // Папка — только под заметку, которая в неё ляжет: повторный ввоз не возвращает разобранных человеком папок.
        // Глубже [MAX_FOLDER_DEPTH] не кладём: список папок обходит их вглубь, и тысяча уровней из чужого файла его уронила бы.
        val path = (imported.parents + imported.folder).filter { it.isNotBlank() }.take(MAX_FOLDER_DEPTH).map { it.take(NAME_MAX) }
        val media = files.distinct()
        val body = blocks.encode()
        val folderId = try {
            intake.writing(listOf(imported.title, body, plain, imported.tag).sumOf { it.toByteArray().size })
            path.fold("") { parent, name ->
                folderIds.getOrPut(parent to name) {
                    byName[name].takeIf { path.size == 1 } ?: Folder(name = name, parentId = parent).also {
                        intake.writing(name.length)
                        folders.put(it)
                    }.id
                }
            }
        } catch (e: Space.NoSpaceException) {
            // Записанное до предела остаётся и числится в отчёте, непоместившееся — тоже.
            report += unreadable(label, e).copy(failed = notes.size - at)
            db.relink(added)
            return report.report()
        }
        val now = System.currentTimeMillis()
        val note = Note(
            title = imported.title,
            body = body,
            preview = plain.take(400),
            plain = plain,
            tag = imported.tag,
            pinned = imported.pinned,
            archived = imported.archived,
            favorite = imported.favorite,
            folderId = folderId,
            media = media.joinToString(" "),
            updatedAt = listOf(imported.updatedAt, imported.createdAt).firstOrNull { it in 1..now } ?: now,
        )
        db.write(note.id, Seen()) { note }
        added += note
        report += ImportReport(added = 1, attachments = media.size, lost = lost)
    }
    db.relink(added)
    return report.report()
}

fun fileName(context: Context, uri: Uri): String {
    val fromProvider = runCatching {
        context.contentResolver.query(uri, null, null, null, null)?.use { row ->
            val column = row.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            if (column >= 0 && row.moveToFirst()) row.getString(column) else null
        }
    }.getOrNull()
    return fromProvider ?: uri.lastPathSegment.orEmpty().substringAfterLast('/')
}

/**
 * Метки-заполнители для разбора одной строки. Между ними — номер куска, который пережидает все
 * остальные замены в стороне: код в обратных кавычках (внутри него `*` — это звёздочка, а не
 * курсив), адрес ссылки (его звёздочки и подчёркивания — часть адреса) и знаки самих меток,
 * набранные человеком.
 */
private const val MARK_OPEN = '\uE020'
private const val MARK_CLOSE = '\uE021'

/** Знак, снятый с разметки: сам знак едет в области частного использования и не мешает разбору. */
private const val ESCAPE_BASE = 0xE100

/** Отложенный кусок: его номер между метками. */
private val MARKED = Regex("$MARK_OPEN(\\d+)$MARK_CLOSE")

/**
 * Знаки меток и снятых чертой знаков в тексте человека. Они откладываются первыми: иначе номер
 * между U+E020 и U+E021 приняли бы за наш, а U+E12A стал бы звёздочкой.
 */
private val OWN_MARKS = Regex("[$MARK_OPEN$MARK_CLOSE${ESCAPE_BASE.toChar()}-${(ESCAPE_BASE + 127).toChar()}]")

/** Знаки, которые снимает обратная черта. */
private val SIGN = Regex("""[\\`*_{}\[\]()#+\-.!<>~^=|"'&]""")

/** Обратная черта перед знаком разметки ([SIGN]) — `\*звёздочка\*` остаётся звёздочками — или ряд обратных кавычек. */
private val ESCAPED_OR_TICKS = Regex("""\\([\\`*_{}\[\]()#+\-.!<>~^=|"'&])|`+""")

/**
 * Строка, где снятый чертой знак записан через [escaped], а код в обратных кавычках — через [code] (ограда и то, что в
 * ней). Ограда кода бывает и двойной, тогда внутри допустима одиночная: закрывает её ближайший ряд той же длины. Всё
 * одним проходом: чья метка раньше, того и правило — черта внутри кода это просто черта, а снятая чертой кавычка кода
 * не открывает.
 *
 * Строку код не переходит. Ряды кавычек расписаны по длине заранее: искать закрывающий заново от каждого
 * открывшего — квадрат.
 */
private fun String.replaceEscapedOrCode(escaped: (Char) -> String, code: (String, String) -> String): String {
    val runs = HashMap<Int, ArrayDeque<Int>>()
    eachMatch(Regex("`+")) { run -> runs.getOrPut(run.value.length) { ArrayDeque() } += run.range.first }
    val out = StringBuilder()
    var at = 0
    var lineEnd = -1
    eachMatch(ESCAPED_OR_TICKS) { found ->
        // Внутри уже вынутого кода разметки нет.
        if (found.range.first < at) return@eachMatch
        out.append(this, at, found.range.first)
        at = found.range.last + 1
        val sign = found.groupValues[1]
        if (sign.isNotEmpty()) {
            out.append(escaped(sign[0]))
            return@eachMatch
        }
        val fence = found.value
        val closing = runs[fence.length]
        while (closing != null && closing.isNotEmpty() && closing.first() < at) closing.removeFirst()
        val close = closing?.firstOrNull()
        if (lineEnd < at) lineEnd = indexOf('\n', at).let { if (it < 0) length else it }
        if (close == null || close > lineEnd) {
            out.append(fence)
        } else {
            out.append(code(fence, substring(at, close)))
            at = close + fence.length
        }
    }
    return out.append(this, at, length).toString()
}

/** Адрес ссылки: между `](<` и `>` или между `](` и `)`, как у [FILE_LINK]. */
private val LINK_ADDRESS =
    Regex("""(?<=]\(<)[^<>]+(?=>)|(?<=]\()(?!<)[^()\s\[]+(?:\([^()\s\[]*\)[^()\s\[]*){0,50}(?=\)|\s+"[^"]*"\))""")

/** Адрес прямо в тексте. Знаки препинания, метки и черта на его конце — уже не он: `**https://a.b**`, `https://a.b\<br>`. */
private val BARE_ADDRESS =
    Regex("""(?:https?://|www\.)[^\s<>"\[\]]*[^\s<>"\[\]*_~=^.,:;!?)\\]""", RegexOption.IGNORE_CASE)

/**
 * Правка чужой разметки до разбора — только там, где она разметка. [change] не получает ни блоков кода, ни кода внутри
 * строки, ни адресов: те заменены меткой, и правка переступает через них; каким кусок был, вернёт второй её аргумент.
 */
internal fun List<String>.outsideCode(change: (String, original: (String) -> String) -> String): List<String> {
    val code = codeLines(this)
    return mapIndexed { at, line ->
        if (code[at]) return@mapIndexed line
        val plain = '`' !in line && !LINK_ADDRESS.containsMatchIn(line) && !BARE_ADDRESS.containsMatchIn(line)
        if (plain) return@mapIndexed change(line) { it }
        val kept = mutableListOf<String>()
        fun keep(text: String): String {
            kept += text
            return "$MARK_OPEN${kept.size - 1}$MARK_CLOSE"
        }
        fun original(text: String) = text.replaceEach(MARKED) { kept[it.groupValues[1].toInt()] }
        val masked = line.replaceEach(OWN_MARKS) { keep(it.value) }
            .replaceEscapedOrCode(escaped = { "\\$it" }, code = { fence, inner -> keep(fence + original(inner) + fence) })
            .replaceEach(LINK_ADDRESS) { keep(original(it.value)) }
            .replaceEach(BARE_ADDRESS) { keep(original(it.value)) }
        original(change(masked, ::original))
    }
}

/**
 * Голая ссылка в угловых скобках: `<https://…>`. Скобки к этому моменту уже экранированы, и адрес кончается на
 * первой же из них: на тысячах `<http:` без закрывающей поиск иначе шёл бы до конца строки от каждой. Снятая чертой
 * (U+E13C и U+E13E, [ESCAPE_BASE]) адрес тоже кончает.
 */
private val AUTO_LINK = Regex(
    """&lt;((?:https?|mailto):(?!&gt;)[^\s<>&\uE13C\uE13E]*(?:&(?![lg]t;)[^\s<>&\uE13C\uE13E]*){0,200})&gt;""",
    RegexOption.IGNORE_CASE,
)

private fun escapedSign(sign: Char): String = (ESCAPE_BASE + sign.code).toChar().toString()

/** Возвращает снятый обратной чертой знак — снова как текст, а не как разметку. */
private fun restoreEscapes(text: String): String {
    // Обратная черта в тексте — редкость: строку без неё разбирать посимвольно незачем.
    if (text.none { it.code in ESCAPE_BASE..ESCAPE_BASE + 127 }) return text
    return text.map { ch ->
        val code = ch.code - ESCAPE_BASE
        if (code !in 0..127) ch.toString() else escapeHtmlText(code.toChar().toString())
    }.joinToString("")
}

/** `**жирный**` и `*курсив*` в наш inline-HTML. Экранирование — чтобы чужие теги остались текстом. */
internal fun inlineToHtml(line: String): String {
    val kept = mutableListOf<String>()
    fun keep(html: String): String {
        kept += html
        return "$MARK_OPEN${kept.size - 1}$MARK_CLOSE"
    }
    // Отложенный кусок целиком: снятые чертой знаки — обратно в текст, знаки человека — на место.
    fun restored(text: String) = restoreEscapes(text).replaceEach(MARKED) { kept[it.groupValues[1].toInt()] }
    // Кавычка в адресе закрыла бы href, и остаток адреса стал бы атрибутами тега.
    fun href(address: String) = restored(address).replace("\"", "&quot;")
    // Знаки меток из текста уезжают первыми. Знаки, снятые обратной чертой, — следом, а возвращаются
    // последними — до экранирования, иначе черта осталась бы висеть перед `&lt;`.
    val withoutCode = line.replaceEach(OWN_MARKS) { keep(it.value) }.replaceEscapedOrCode(
        escaped = { sign -> escapedSign(sign) },
        // Код вынимается до всего остального: внутри кавычек разметки нет, там текст как есть.
        // Возвращается он тегом `tt`: и Html, и просмотр разметки знают его как моноширинный.
        // Пробел с обеих сторон — часть ограды: он отделяет её от кавычки на краю самого кода.
        code = { _, code ->
            val padded = code.startsWith(' ') && code.endsWith(' ') && code.isNotBlank()
            keep("<tt>" + restored(escapeHtmlText(if (padded) code.substring(1, code.length - 1) else code)) + "</tt>")
        },
    )
    // Ссылка идёт первой, и адрес уходит в сторону: звёздочки и чёрточки в нём разметкой не станут.
    val withoutLinks = withoutCode.replaceEach(FILE_LINK) { link ->
        val (picture, label, spaced, plain) = link.destructured
        val address = escapeHtmlText(spaced.ifBlank { plain })
        // Вложение, точка на карте и чужая картинка ссылками не становятся: по этим же строкам
        // заметка потом находит свой блок обратно, и текста в них не остаётся. Код в скобках — тоже не адрес.
        val own = address.startsWith("media/") || address.startsWith("geo:")
        when {
            picture.isNotEmpty() || own || address.isEmpty() || MARK_OPEN in address ->
                "$picture[$label]" + keep(restored(escapeHtmlText(link.value.substring(picture.length + label.length + 2))))
            label.isBlank() -> keep("<a href=\"${href(address)}\">${restored(address)}</a>")
            else -> keep("<a href=\"${href(address)}\">") + label + keep("</a>")
        }
    }
    // Буква — это \p{L}, а не \w: у \w в Java по умолчанию только латиница, и подчёркивание
    // внутри кириллического слова превращалось в курсив.
    return escapeHtmlText(withoutLinks)
        // Голый адрес в угловых скобках — тоже ссылка.
        .replaceEach(AUTO_LINK) { keep("<a href=\"${href(it.groupValues[1])}\">${restored(it.groupValues[1])}</a>") }
        // А без скобок — текст, но `…/__init__.py` не жирный и `/~имя` не индекс. Остальные метки в адресе метками и
        // остаются: ими сам [inlineToMarkdown] пишет его оформленную часть, а этими — никогда.
        .replaceEach(BARE_ADDRESS) { address ->
            address.value.replaceEach(Regex("_|(?<=/)~(?!~)")) { escapedSign(it.value[0]) }
        }
        // Тройная метка — жирный курсив; она идёт до двойной, иначе от неё осталась бы звёздочка.
        // У меток с проверкой по сторонам ветка `|.*` забирает остаток строки как есть, если
        // закрывающей не нашлось: дальше по строке её нет тоже, а движок искал бы её заново с
        // каждого знака — строка из тысяч « __x» разбиралась бы за квадрат.
        .replace(Regex("""\*\*\*(.+?)\*\*\*"""), "<b><i>$1</i></b>")
        .replaceEach(Regex("""(?<![\p{L}\p{N}])___(?:(.+?)___(?![\p{L}\p{N}])|.*)""")) { it.wrapped { s -> "<b><i>$s</i></b>" } }
        .replace(Regex("""\*\*(.+?)\*\*(?!\*)"""), "<b>$1</b>")
        .replaceEach(Regex("""(?<![\p{L}\p{N}])__(?:(.+?)__(?![\p{L}\p{N}])|.*)""")) { it.wrapped { s -> "<b>$s</b>" } }
        // Метка обязана прилегать к тексту: иначе `a * b * c` стало бы курсивом, а `a == b` в блоке кода — выделением.
        .replace(Regex("""(?<![*\p{L}\p{N}])\*(?=\S)([^*]+?)(?<=\S)\*(?![*\p{L}\p{N}])"""), "<i>$1</i>")
        .replace(Regex("""(?<![_\p{L}\p{N}])_(?=\S)([^_]+?)(?<=\S)_(?![_\p{L}\p{N}])"""), "<i>$1</i>")
        .replaceEach(Regex("""~~(?=\S)(?:(.+?)(?<=\S)~~|.*)""")) { it.wrapped { s -> "<s>$s</s>" } }
        .replaceEach(Regex("""==(?=\S)(?:(.+?)(?<=\S)==|.*)""")) { it.wrapped(::highlightHtml) }
        // Индексы идут после зачёркивания: `~~` уже разобрано, и одиночная тильда —
        // это нижний индекс, а не половина метки.
        .replace(Regex("""\^(?=\S)([^\s^]+)\^"""), "<sup>$1</sup>")
        .replace(Regex("""~(?=\S)([^\s~]+)~"""), "<sub>$1</sub>")
        // Подчёркиванию в Markdown соответствия нет — там оно так и записано тегом.
        .replace(Regex("""&lt;(/?)u&gt;""", RegexOption.IGNORE_CASE), "<$1u>")
        .let(::restoreEscapes)
        .replaceEach(MARKED) { kept[it.groupValues[1].toInt()] }
}

/** Метка разобрана — середина в теги; закрывающей не нашлось (ветка `|.*`) — текст как был. */
private fun MatchResult.wrapped(html: (String) -> String): String = groupValues[1].let { if (it.isEmpty()) value else html(it) }

/**
 * Строки текста в блоки заметки. Одна строка — один блок: у нас так устроен редактор.
 * Пустые строки между абзацами не плодят пустых блоков, но одиночный отступ сохраняется.
 *
 * Тройные обратные кавычки или тильды собираются в блок кода вместе с языком, а строка таблицы
 * вида `| a | b |` — в блок таблицы.
 *
 * [attachment] — наше имя файла по адресу ссылки: такие ссылки становятся вложениями. Правке разметки в редакторе он
 * не нужен: свои вложения она узнаёт сама.
 */
internal fun markdownToBlocks(text: String, attachment: ((String) -> String?)? = null): List<Block> {
    val blocks = mutableListOf<Block>()
    var blank = 0
    val source = resolveReferenceLinks(text.removePrefix(BOM).replace("\r\n", "\n").split('\n'))
    val lines = if (attachment == null) source else linkAttachments(source, attachment)
    // Пустая строка между блоками — разделитель, а не содержимое; вторая подряд уже отступ.
    fun keepGap() {
        if (blank > 1 && blocks.isNotEmpty()) blocks += Block()
        blank = 0
    }
    var i = 0
    while (i < lines.size) {
        val raw = lines[i]
        val line = raw.trimEnd()

        // --- блок кода ---
        val fence = FENCE.find(line)
        if (fence != null) {
            val lang = normaliseLang(fence.groupValues[2])
            val body = mutableListOf<String>()
            i++
            while (i < lines.size && !closesFence(lines[i], fence.groupValues[1])) {
                body += lines[i]
                i++
            }
            i++
            keepGap()
            // Внутри ограды разметки нет: код обязан остаться ровно тем, что набрали.
            blocks += Block(type = BlockType.CODE, lang = lang, html = escapeHtmlText(body.joinToString("\n")))
            continue
        }

        // --- таблица ---
        if (isTableRow(line)) {
            val rows = mutableListOf<List<String>>()
            val header = i
            while (i < lines.size) {
                if (!isTableRow(lines[i])) break
                val cells = tableCells(lines[i].trim())
                // Разделитель `|---|---|` служебный и бывает один — сразу под заголовком; ниже такая строка — данные.
                val divider = i == header + 1 && cells.all { it.isNotEmpty() && it.all { ch -> ch == '-' || ch == ':' } }
                if (!divider) rows += cells
                i++
            }
            keepGap()
            if (rows.isNotEmpty()) blocks += Block(type = BlockType.TABLE, rows = rows)
            continue
        }

        i++
        if (line.isBlank()) {
            blank++
            continue
        }
        keepGap()
        // Метки ищутся в строке вместе с хвостовыми пробелами: у пустого пункта после метки больше ничего и нет.
        val checked = Regex("""^\s*[-*]\s+\[([ xX])]\s+(.*)$""").find(raw)
        val head = Regex("""^(#{1,6})\s++(.*)$""").find(raw)
        val bullet = Regex("""^\s*[-*+]\s++(.*)$""").find(raw)
        val number = Regex("""^\s*\d+[.)]\s++(.*)$""").find(raw)
        val quote = Regex("""^\s*>\s?(.*)$""").find(line)
        // Заголовок чертой снизу: `=` — первый уровень, `-` — второй. Смотрим вперёд, потому
        // что метки у самой строки нет: заголовком её делает следующая строка.
        val plain = checked == null && head == null && bullet == null &&
            number == null && quote == null && !RULE.matches(line)
        val setext = if (plain) SETEXT.find(lines.getOrNull(i)?.trimEnd().orEmpty()) else null
        if (setext != null) i++
        blocks += when {
            setext != null -> Block(
                type = BlockType.HEAD,
                level = if (setext.groupValues[1].startsWith("=")) 1 else 2,
                html = inlineToHtml(line),
            )
            checked != null -> Block(
                type = BlockType.CHECK,
                html = inlineToHtml(checked.groupValues[2].trimEnd()),
                done = checked.groupValues[1].lowercase() == "x",
            )
            head != null -> Block(
                type = BlockType.HEAD,
                level = head.groupValues[1].length,
                html = inlineToHtml(head.groupValues[2].trimEnd()),
            )
            bullet != null -> Block(type = BlockType.BULLET, html = inlineToHtml(bullet.groupValues[1].trimEnd()))
            number != null -> Block(type = BlockType.NUMBER, html = inlineToHtml(number.groupValues[1].trimEnd()))
            quote != null -> Block(type = BlockType.QUOTE, html = inlineToHtml(quote.groupValues[1]))
            // Черта из дефисов — не список и не текст: показывать её нечем, пропускаем.
            RULE.matches(line) -> Block()
            else -> Block(html = inlineToHtml(line))
        }
    }
    return (if (attachment == null) blocks else blocks.flatMap(::withAttachments))
        .dropLastWhile { it.html.isBlank() && it.type == BlockType.TEXT && it.rows.isEmpty() }
}

/**
 * HTML внутри строки Markdown: сущность, перевод строки, тег вместе с его текстом, прочий тег. Снятый чертой берётся
 * вместе с ней: `\&nbsp;` и `\<br>` набраны буквами. Через прочие снятые знаки поиск переступает: `\\<br>` — черта и перевод.
 */
private val HTML_IN_LINE = tagRegex(
    """\\?(?:&[#a-z0-9]+;|<br\s*/?>\s*|<(a|audio|video|iframe)\s[^<>]*>([^<>]*)</\1>|<[a-z/!][^<>]*>)|\\.""",
)

/**
 * То же в строке таблицы: там черта снимает только `|` и `<br>` ([CELL_MARK]), и перед прочими знаками она просто черта.
 * `<br>`, написанный сущностями, — один кусок: порознь `<` и `>` сложились бы в перевод строки.
 */
private val HTML_IN_ROW = tagRegex(
    """\\?(?:&(?:lt|#0*60|#x0*3c);br\s*/?(?:>|&(?:gt|#0*62|#x0*3e);)|&[#a-z0-9]+;|<(a|audio|video|iframe)\s[^<>]*>([^<>]*)</\1>|<[a-z/!][^<>]*>)""",
)

private val BREAK = tagRegex("""<br\s*/?>\s*""")

/** Начало строки цитаты. Не длиннее [QUOTE_START]: оно повторяется за каждым `<br>`, и файл из них раздулся бы в квадрат. */
private val QUOTED = Regex("""^\s{0,9}>[>\s]{0,9}""")
private const val QUOTE_START = 19
private val SRC = attribute("src")
private val ALT = attribute("alt")

/** Каждый кусок HTML в разметке вне кода и адресов — через [write]: кусок, его строка, таблица ли она, каким он был. */
private fun List<String>.eachHtml(write: (MatchResult, String, Boolean, (String) -> String) -> String): String =
    outsideCode { line, original ->
        val row = line.trimStart().startsWith("|")
        line.replaceEach(if (row) HTML_IN_ROW else HTML_IN_LINE) { write(it, line, row, original) }
    }.joinToString("\n")

/** Сущности — знаками. Знак наших меток сущностью и остаётся: номер за ним приняли бы за отложенный кусок. */
private fun String.revealed(): String =
    replaceEach(ENTITY) { it.value.decodeEntities().takeUnless(OWN_MARKS::containsMatchIn) ?: it.value }

/** Прочтёт ли ввоз кусок как HTML: известная сущность или тег с адресом. Перевод строки — отдельно ([BREAK]). */
private fun readAsHtml(piece: String): Boolean = when (piece[0]) {
    '&' -> piece.revealed() != piece
    '<' -> SRC.containsMatchIn(piece) || HREF.containsMatchIn(piece)
    else -> false
}

/**
 * Markdown из чужого файла. Редакторы Joplin, Bear и Obsidian пишут прямо в него HTML: сущности, `<br>`, а тегом —
 * картинку, которой задали размер (`<img src=":/id" width="300">`), и вложенный файл. Сущности становятся знаками, но не
 * разметкой, `<br>` — концом строки, а тег с файлом выгрузки — вложением: иначе файл стёрся бы как ничей. Прочие теги
 * остаются текстом. В режиме разметки такое набирает человек, и там это текст ([markdownToBlocks]).
 */
internal fun importedMarkdown(text: String, attachment: ((String) -> String?)? = null): List<Block> {
    val lines = text.removePrefix(BOM).replace("\r\n", "\n").split('\n')
    val markdown = lines.eachHtml { piece, line, row, original ->
        val found = piece.value
        val typed = found.removePrefix("\\")
        when {
            typed != found -> if (row && readAsHtml(typed)) typed else found
            BREAK.matches(found) -> when {
                row -> found
                // В конце строки она и так кончается.
                piece.range.last == line.lastIndex -> ""
                else -> "\n" + QUOTED.find(line.take(QUOTE_START))?.value.orEmpty()
            }
            !readAsHtml(found) -> found
            found[0] == '<' -> fileTag(found, piece.groupValues[2], original, attachment) ?: found
            // Черта и `<br>` из сущностей — тоже знаки: ни границей ячейки, ни переводом строки они не становятся.
            row -> cellToMarkdown(found.revealed().replace('\n', ' ').replace('\r', ' '))
            else -> found.revealed().replace(SIGN, "\\\\$0")
        }
    }
    return markdownToBlocks(markdown, attachment)
}

/** Тег с файлом выгрузки — ссылкой на него; null — в нём не файл. [inner] — текст внутри тега. */
private fun fileTag(tag: String, inner: String, original: (String) -> String, attachment: ((String) -> String?)?): String? {
    val opening = tag.substringBefore('>')
    val address = (SRC.find(opening) ?: HREF.find(opening))?.attributeValue?.revealed() ?: return null
    val file = attachment?.invoke(original(address)) ?: return null
    val label = (ALT.find(opening)?.attributeValue ?: inner).revealed()
        // Номер файла Joplin человеку ничего не говорит.
        .ifBlank { if (address.startsWith(":/")) "" else address.substringAfterLast('/') }
    return "![${label.replace(Regex("""[\[\]|\\\s]"""), " ")}](media/$file)"
}

/** Разметка файла, из которого набранное буквами `&nbsp;`, `<br>` или `<img …>` буквами и вернётся: перед ним черта. */
internal fun htmlAsText(markdown: String): String = markdown.split('\n').eachHtml { piece, _, row, _ ->
    val found = piece.value
    val read = if (row) readAsHtml(found.removePrefix("\\")) else readAsHtml(found) || BREAK.matches(found)
    if (read) "\\" + found else found
}

/**
 * Ссылка: `[подпись](адрес)`, `[подпись](<адрес с пробелами>)`, `[подпись](адрес "название")`; у картинки впереди `!`.
 * Скобки в адресе — только парные. На «[» он обрывается: иначе каждая «[» строки `[a]([a]([a](…` без «)» искала бы до
 * её конца — квадрат.
 */
private val FILE_LINK =
    Regex("""(!?)\[([^\[\]]*)]\((?:<([^<>]*)>|([^()\s\[]+(?:\([^()\s\[]*\)[^()\s\[]*){0,50}))(?:\s+"[^"]*")?\)""")

/** Вложение по-обсидиановски: `![[имя]]`, `![[имя|ширина]]`. */
private val WIKI_EMBED = Regex("""!\[\[([^\[\]|#]+)(?:[|#][^\[\]]*)?]]""")

/** Ссылка на вложение, которую поставил [linkAttachments]: дальше по ней строка находит свой файл. Код — как в разметке. */
private val OWN_LINK = Regex("""<tt>[^<]*</tt>|!?\[([^\[\]]*)]\(media/(imp-[0-9a-z.-]+)\)""")

/** Черта, которая делит ячейки. */
private val BAR = Regex("""(?<!\\)\|""")

/** Адреса файлов архива — на наши имена. Код не трогается. */
private fun linkAttachments(lines: List<String>, attachment: (String) -> String?) = lines.outsideCode { line, original ->
    val row = line.trimStart().startsWith("|")
    line.replaceEach(WIKI_EMBED) { link ->
        // В таблице черта перед шириной снята: `![[имя\|300]]`.
        val name = original(link.groupValues[1]).trim().trimEnd('\\')
        attachment(name)?.let { "![${name.substringAfterLast('/')}](media/$it)" } ?: link.value
    }.replaceEach(FILE_LINK) { link ->
        val (picture, label, spaced, plain) = link.destructured
        // Черта в подписи делит ячейки: такая ссылка — не ссылка.
        if (row && BAR.containsMatchIn(label)) return@replaceEach link.value
        attachment(original(spaced.ifEmpty { plain }))?.let { "$picture[$label](media/$it)" } ?: link.value
    }
}

private fun withAttachments(block: Block): List<Block> = linksApart(block, OWN_LINK) { link ->
    val (label, file) = link.destructured
    if (file.isEmpty()) null else attachmentBlock(file, if (block.isText) label.htmlToPlainText() else label)
}

/**
 * Ссылки [link], за которыми стоит блок ([known]), — этими блоками, сколько бы их в строке ни было, а остаток её текста —
 * своим: перед ними, если строка с него начиналась, иначе после. Вложения таблицы — под ней: в ячейке место только
 * тексту, подпись там и остаётся.
 */
internal fun linksApart(block: Block, link: Regex, known: (MatchResult) -> Block?): List<Block> {
    val links = mutableListOf<Block>()
    if (block.type == BlockType.TABLE) {
        val rows = block.rows.map { row ->
            row.map { cell ->
                cell.replaceEach(link) { found -> known(found)?.let { links += it; found.groupValues[1] } ?: found.value }.trim()
            }
        }
        return if (links.isEmpty()) listOf(block) else listOf(block.copy(rows = rows)) + links
    }
    if (!block.isText) return listOf(block)
    var lead = false
    val rest = block.html.replaceEach(link) { found ->
        val own = known(found) ?: return@replaceEach found.value
        if (links.isEmpty()) lead = block.html.take(found.range.first).htmlToPlainText().isNotBlank()
        links += own
        ""
    }.trim()
    val text = listOfNotNull(block.copy(html = rest).takeIf { rest.htmlToPlainText().isNotBlank() })
    return if (links.isEmpty()) listOf(block) else if (lead) text + links else links + text
}

/**
 * Начало блока кода: сама ограда — от трёх обратных кавычек или тильд — и язык, первое слово за ней. Что за словом —
 * пометки чужих программ: `js {1,2}`, `rust,ignore`. С тем же знаком дальше по строке это не ограда, а код или
 * зачёркнутое внутри строки.
 */
private val FENCE = Regex("""^\s*+(`{3,}+(?=[^`]*+$)|~{3,}+(?=[^~]*+$))\s*+([^\s`~{,:]*+)""")

/** Ограда, которой строка [line] начинает блок кода; пусто — не начинает. */
internal fun fenceOf(line: String): String = FENCE.find(line.trimEnd())?.groupValues?.get(1).orEmpty()

/** Закрывает ограду [fence] такая же из того же знака или длиннее: короткая или другая внутри кода — сам код. */
internal fun closesFence(line: String, fence: String): Boolean =
    line.trim().let { it.length >= fence.length && it.all { ch -> ch == fence[0] } }

/** Какие из строк — блок кода, вместе с оградами. */
private fun codeLines(lines: List<String>): BooleanArray {
    var fence = ""
    return BooleanArray(lines.size) { at ->
        val inCode = fence.isNotEmpty()
        fence = when {
            !inCode -> fenceOf(lines[at])
            closesFence(lines[at], fence) -> ""
            else -> fence
        }
        inCode || fence.isNotEmpty()
    }
}

/**
 * Знаки, которых ячейка таблицы сама по себе не вмещает: черта — граница ячейки, перевод строки — конец
 * таблицы. В файле черта стоит с обратной чертой, перевод — тегом `<br>`, а набранный буквами `<br>` —
 * тоже с обратной чертой. Обратные черты перед ними удваиваются.
 */
private val CELL_MARK = Regex("""(?<!\\)(\\*)(\||<br\s*/?>|\r\n?|\n)""", RegexOption.IGNORE_CASE)

/** Ячейка для строки таблицы — обратное к [tableCells]. */
internal fun cellToMarkdown(cell: String): String = cell.replaceEach(CELL_MARK) { mark ->
    val (slashes, sign) = mark.destructured
    slashes + slashes + if (sign[0] == '\r' || sign[0] == '\n') "<br>" else "\\$sign"
}

internal fun isTableRow(line: String): Boolean = line.trim().let { it.startsWith("|") && it.endsWith("|") }

/** Ячейки строки таблицы: крайние черты сняты, остальные делят строку. */
private fun tableCells(row: String): List<String> {
    val inner = row.removePrefix("|").removeSuffix("|")
    val cells = mutableListOf(StringBuilder())
    var at = 0
    inner.eachMatch(CELL_MARK) { mark ->
        val (slashes, sign) = mark.destructured
        cells.last().append(inner, at, mark.range.first).append(slashes, 0, slashes.length / 2)
        when {
            slashes.length % 2 == 1 -> cells.last().append(sign)
            sign == "|" -> cells += StringBuilder()
            else -> cells.last().append('\n')
        }
        at = mark.range.last + 1
    }
    cells.last().append(inner, at, inner.length)
    return cells.map { it.trim().toString() }
}

/** Черта во всю строку: `---`, `***`, `___`. Показывать её нечем, поэтому она пропускается. */
private val RULE = Regex("""^\s*([-*_])\1{2,}\s*$""")

/** Черта под строкой, делающая её заголовком: `===` или `---`. */
internal val SETEXT = Regex("""^ {0,3}(=+|-+)\s*$""")

/** Определение ссылки внизу файла: `[метка]: адрес "подпись"`. */
private val LINK_DEF = Regex("""^ {0,3}\[([^\[\]]+)]:\s*<?(\S+?)>?(?:\s+["'(].*|\s*)$""")

/** Определение ссылки: метка и адрес. `[^1]: …` — это сноска, а не ссылка: её показывает просмотр разметки. */
internal fun linkDefinition(line: String): Pair<String, String>? =
    LINK_DEF.find(line)?.destructured?.let { (label, address) -> label.trim() to address }?.takeUnless { it.first.startsWith("^") }

/**
 * Адрес пишется у каждой ссылки на него, и файл в сотню килобайт вырос бы в гигабайт: повторы прибавляют к тексту не
 * больше стольких его длин. Дальше ссылка остаётся как написана.
 */
internal const val LINK_REPEATS = 16L

/**
 * Ссылки через метку: `[текст][метка]`, `[метка][]` и просто `[метка]`, а адрес — отдельной
 * строкой внизу. Ссылки переписываются в обычный вид `[текст](адрес)` — дальше их разбирает
 * [inlineToHtml], и второго вида ссылки ему знать не надо, — а их определения из текста убираются.
 * Определение, на которое никто не сослался, — обычный текст: `[Анна]: привет` пишут и в переписке.
 *
 * Подмена идёт только по известной метке, поэтому ни `[[Заголовок]]`, ни галочка `- [ ]`,
 * ни сноска `[^1]` под неё случайно не попадают. Код не трогается вовсе ([outsideCode]).
 */
private fun resolveReferenceLinks(lines: List<String>): List<String> {
    /** Метка — номер строки с её определением и адрес. */
    val addresses = HashMap<String, Pair<Int, String>>()
    val code = codeLines(lines)
    lines.forEachIndexed { at, line ->
        if (!code[at]) linkDefinition(line)?.let { (label, address) -> addresses[label.lowercase()] = at to address }
    }
    if (addresses.isEmpty()) return lines
    val used = HashSet<Int>()
    var spare = LINK_REPEATS * lines.sumOf { it.length }
    fun address(label: String) = addresses[label.trim().lowercase()]?.takeIf { it.second.length <= spare }?.let { (at, address) ->
        spare -= address.length
        used += at
        address
    }
    val resolved = lines.outsideCode { line, original ->
        // В самом определении ссылок не ищут.
        if (linkDefinition(original(line)) != null) return@outsideCode line
        // Оба вида — одним проходом: второй искал бы метки и в адресе, который вписал первый.
        line.replaceEach(Regex("""(!?)\[([^\[\]]+)]\[([^\[\]]*)]|(?<![\[\]])\[([^\[\]]+)](?![(\[\]])""")) { link ->
            val (picture, named, reference, short) = link.destructured
            val label = named.ifEmpty { short }
            val address = address(original(reference.ifBlank { label })) ?: return@replaceEach link.value
            // Скобки, которых [FILE_LINK] в голом адресе не ждёт, — в угловых.
            "$picture[$label](${if (address.none { it in "()[]" }) address else "<$address>"})"
        }
    }
    return resolved.filterIndexed { at, _ -> at !in used }
}

/** Имя языка из ограды Markdown в наш ключ. Незнакомое — пустая строка, подсветки не будет. */
internal fun normaliseLang(raw: String): String {
    val key = raw.trim().lowercase()
    return when (key) {
        "kt", "kotlin" -> "kotlin"
        "rs", "rust" -> "rust"
        "py", "python", "python3" -> "python"
        "php" -> "php"
        "json" -> "json"
        "cs", "csharp", "c#" -> "csharp"
        "mermaid" -> "mermaid"
        "math", "latex", "tex" -> "math"
        else -> ""
    }
}
