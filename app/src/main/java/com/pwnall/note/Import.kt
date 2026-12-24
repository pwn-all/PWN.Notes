package com.pwnall.note

import android.content.Context
import android.net.Uri
import com.pwnall.note.ui.htmlToPlain
import com.pwnall.note.ui.savedHere
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import java.util.zip.ZipInputStream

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
private const val COPY_CHUNK = 64 * 1024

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
 */
class UnpackBudget(private val maxBytes: Long = UNPACK_MAX_BYTES) {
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

    private fun take(count: Long) {
        bytes += count
        if (bytes > maxBytes) throw ArchiveTooBig()
    }
}

/**
 * Один ввозимый файл. Счёт распаковки — общий на все его уровни вложенности; заголовки, по
 * которым узнаётся повтор, — общие на весь заход (null — они берутся из базы).
 */
private class Intake(val context: Context, val titles: MutableSet<String>?) {
    val budget = UnpackBudget()

    /** Архив больше предела распаковки: в отчёт — сорванным и с настоящей причиной. */
    fun tooBig(name: String) =
        ImportReport(failed = 1, lost = listOf(LostItem(name, context.getString(R.string.import_archive_too_big))))
}

/**
 * [shownTitles] — заголовки заметок, которые человек сейчас видит. Повтор узнаётся только по ним:
 * пропуск по заголовку скрытой заметки выдал бы, что она есть. null — по всем живым заметкам.
 */
suspend fun importFiles(context: Context, sources: List<Uri>, shownTitles: Collection<String>? = null): ImportReport =
    withContext(Dispatchers.IO) {
        val vault = Vault.current ?: throw LockedException()
        // Ввоз — работа сеанса: замок отменяет его и дожидается уборки ниже ([Vault.attach]), прежде чем
        // записать последнее и закрыть базу.
        vault.attach(currentCoroutineContext().job)
        val before = vault.attachmentNames().toSet()
        val titles = shownTitles?.mapTo(HashSet()) { it.trim().lowercase() }
        var report = ImportReport()
        try {
            sources.forEach { uri ->
                // Остановленный ввоз не читает следующих файлов: их записи всё равно не лягут.
                ensureActive()
                val name = fileName(context, uri)
                val intake = Intake(context, titles)
                report += runCatching { importOne(intake, uri, name) }
                    .getOrElse { if (it is ArchiveTooBig) intake.tooBig(name) else unreadable(name) }
            }
        } finally {
            // Вложения ложатся на диск раньше заметок, и не всем находится заметка: повтор по заголовку
            // пропущен, ресурс ни на что не сослался, чтение оборвалось, ввоз остановил замок. Такие
            // стираются сразу.
            withContext(NonCancellable) { mediaLock.withLock { dropFiles(context, vault.attachmentNames().toSet() - before) } }
        }
        // Окно на рабочем столе показывает заголовки: новые заметки должны появиться и там.
        Widget.refresh(context)
        checkpoint(context)
        report
    }

/** Файл, который не прочитался или прочитался не до конца: в отчёт — сорванным, со своим именем. */
private fun unreadable(name: String) = ImportReport(failed = 1, lost = listOf(LostItem(name, "файл не прочитался")))

private suspend fun importOne(intake: Intake, uri: Uri, name: String): ImportReport {
    val bytes = intake.context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
        ?: return ImportReport(failed = 1, lost = listOf(LostItem(name, "файл не открылся")))
    return importBytes(intake, bytes, name)
}

/** Разбор одного файла по его имени и содержимому. Вынесено отдельно ради вложенных архивов. */
private suspend fun importBytes(intake: Intake, bytes: ByteArray, name: String): ImportReport {
    val lower = name.lowercase()
    return when {
        lower.endsWith(".enex") -> {
            // Оборванный файл отдаёт целые заметки до обрыва, но чистым такой ввоз не считается.
            var broken = ImportReport()
            writeAll(intake, parseEnex(bytes, name.substringBeforeLast('.')) { broken = unreadable(name) }) + broken
        }
        lower.endsWith(".jex") -> importJex(intake, bytes)
        lower.endsWith(".zip") || lower.endsWith(".bear2bk") || lower.endsWith(".textpack") ->
            importZip(intake, bytes)
        lower.endsWith(".json") -> importJson(intake, bytes, name)
        else -> importPlainText(intake, bytes, name)
    }
}

// ------------------------------------------------------------------ отдельные файлы

private suspend fun importPlainText(intake: Intake, bytes: ByteArray, name: String): ImportReport {
    val text = bytes.decodeToString()
    val blocks = markdownToBlocks(text)
    if (blocks.isEmpty()) return ImportReport(skipped = 1, lost = listOf(LostItem(name, "пустой файл")))
    val head = blocks.firstOrNull()?.takeIf { it.type == BlockType.HEAD }
    val title = head?.html?.htmlToPlain()?.trim().orEmpty().ifBlank { name.substringBeforeLast('.') }
    return writeAll(
        intake,
        listOf(ImportedNote(title = title, blocks = if (head != null) blocks.drop(1) else blocks)),
    )
}

/** `.json` — это либо расшифрованная копия Standard Notes, либо одна заметка Google Keep. */
private suspend fun importJson(intake: Intake, bytes: ByteArray, name: String): ImportReport {
    val text = bytes.decodeToString()
    val standard = parseStandardNotes(text)
    if (standard.isNotEmpty()) return writeAll(intake, standard)
    val keep = parseKeep(text) { null }
    if (keep != null) return writeAll(intake, listOf(keep))
    return ImportReport(skipped = 1, lost = listOf(LostItem(name, "не похоже ни на Standard Notes, ни на Keep")))
}

// ------------------------------------------------------------------ Joplin JEX

/** `.jex` — это обычный tar, внутри которого по файлу на объект и папка `resources`. */
private suspend fun importJex(intake: Intake, bytes: ByteArray): ImportReport {
    val entries = readTar(bytes)
    val names = mutableMapOf<String, String>()
    entries.filterKeys { it.contains("resources/") }.forEach { (path, data) ->
        val id = path.substringAfterLast('/')
        val stored = "imp-${UUID.randomUUID()}.${mediaExtension(id.substringAfterLast('.', "bin"))}"
        // Место съёмки из чужой выгрузки дальше не едет — ни в копию, ни в синхронизацию.
        storeAttachment(stored, stripExifLocation(data))
        names[id.substringBeforeLast('.')] = stored
    }
    val notes = entries.filterKeys { it.endsWith(".md") && !it.contains("resources/") }
        .values.mapNotNull { data -> parseJoplinItem(data.decodeToString()) }
        .map { note -> note.copy(blocks = resolveJoplinResources(note.blocks, names)) }
    return writeAll(intake, notes, attachmentsAlreadyOnDisk = true) +
        ImportReport(attachments = names.size)
}

/** Ссылки Joplin вида `:/32-hex` меняются на наши имена файлов. */
private fun resolveJoplinResources(blocks: List<Block>, names: Map<String, String>): List<Block> =
    blocks.flatMap { block ->
        if (!block.isText) return@flatMap listOf(block)
        val plain = block.html.htmlToPlainText()
        val match = Regex("""!?\[[^]]*]\(:/([0-9a-f]{32})\)""").find(plain)
            ?: return@flatMap listOf(block)
        val stored = names[match.groupValues[1]] ?: return@flatMap listOf(block)
        val rest = plain.replace(match.value, "").trim()
        listOfNotNull(
            Block(type = BlockType.IMAGE, file = stored),
            if (rest.isNotEmpty()) block.copy(html = inlineToHtml(rest)) else null,
        )
    }

/**
 * Минимальный читатель tar (формат ustar). Нужен ровно для `.jex`, поэтому ни сжатия,
 * ни длинных имён GNU он не знает: Joplin их и не пишет.
 */
internal fun readTar(bytes: ByteArray): Map<String, ByteArray> {
    val out = LinkedHashMap<String, ByteArray>()
    var offset = 0
    while (offset + 512 <= bytes.size) {
        val header = bytes.copyOfRange(offset, offset + 512)
        if (header.all { it == 0.toByte() }) break
        val name = String(header, 0, 100).trimEnd('\u0000', ' ')
        val sizeField = String(header, 124, 12).trim().trimEnd('\u0000', ' ')
        val size = sizeField.takeIf { it.isNotEmpty() }?.toLongOrNull(8) ?: 0L
        val type = header[156].toInt().toChar()
        offset += 512
        if (size > 0 && offset + size <= bytes.size) {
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
private suspend fun importZip(intake: Intake, bytes: ByteArray, depth: Int = 0): ImportReport {
    if (depth > MAX_ZIP_DEPTH) throw ArchiveTooBig()
    val oversized = mutableListOf<String>()
    val entries = readZip(bytes, intake.budget, oversized)
    // Запись больше предела не ввозится вовсе — и не молча: обрезок вместо файла был бы битым вложением.
    val tooLarge = ImportReport(lost = oversized.map { LostItem(it.substringAfterLast('/'), "больше 64 МБ — не ввезено") })
    if (entries.isEmpty()) return ImportReport(skipped = 1) + tooLarge

    // Вложенные архивы Notion: `Export-{id}-Part-1.zip` внутри общего.
    val nested = entries.keys.filter { it.lowercase().endsWith(".zip") }
    if (nested.isNotEmpty()) {
        var report = tooLarge
        for (inner in nested) {
            report += try {
                importZip(intake, entries.getValue(inner), depth + 1)
            } catch (_: ArchiveTooBig) {
                // Предел кончился посреди частей: ввезённое до него остаётся и числится в отчёте.
                return report + intake.tooBig(inner.substringAfterLast('/'))
            }
        }
        return report
    }

    val stored = mutableMapOf<String, String>()
    entries.forEach { (path, data) ->
        val lower = path.lowercase()
        val binary = !lower.endsWith(".md") && !lower.endsWith(".markdown") && !lower.endsWith(".txt") &&
            !lower.endsWith(".json") && !lower.endsWith(".html") && !lower.endsWith(".htm") &&
            !lower.endsWith(".enex") && !lower.endsWith(".csv")
        if (!binary || data.isEmpty()) return@forEach
        val name = "imp-${UUID.randomUUID()}.${mediaExtension(path.substringAfterLast('.', "bin"))}"
        // Место съёмки из чужой выгрузки дальше не едет — ни в копию, ни в синхронизацию.
        storeAttachment(name, stripExifLocation(data))
        // Ссылаться на вложение могут и по полному пути, и по одному имени.
        stored[path] = name
        stored[path.substringAfterLast('/')] = name
    }

    val notes = mutableListOf<ImportedNote>()
    var broken = ImportReport()
    entries.forEach { (path, data) ->
        val lower = path.lowercase()
        val folder = path.substringBeforeLast('/', "").substringAfterLast('/')
        // Один битый файл архива не отменяет ввоз остальных: он уходит в отчёт, соседи ввозятся.
        runCatching<Unit> { when {
            // Bear: каждая заметка — папка `.textbundle` с text.md и info.json рядом.
            lower.endsWith("/text.md") || lower.endsWith("/text.markdown") -> {
                val bundle = path.substringBeforeLast('/')
                val info = entries["$bundle/info.json"]?.decodeToString().orEmpty()
                val (created, updated, archived) = parseTextBundleInfo(info)
                val (markdown, lost) = bearToMarkdown(data.decodeToString())
                notes += ImportedNote(
                    title = bundle.substringAfterLast('/').removeSuffix(".textbundle"),
                    blocks = withBundleAssets(markdownToBlocks(markdown), bundle, stored),
                    tag = bearTags(markdown),
                    createdAt = created,
                    updatedAt = updated,
                    archived = archived,
                    lost = lost,
                )
            }
            lower.endsWith(".enex") ->
                notes += parseEnex(data, path.substringAfterLast('/').substringBeforeLast('.')) { broken += unreadable(path) }
            lower.endsWith(".json") && path.contains("Keep", ignoreCase = true) -> {
                parseKeep(data.decodeToString()) { ref -> stored[ref] }?.let { notes += it }
            }
            lower.endsWith(".html") || lower.endsWith(".htm") -> {
                if (path.substringAfterLast('/').startsWith("index.")) return@forEach
                notes += parseNotionPage(data.decodeToString(), path.substringAfterLast('/')) { ref ->
                    stored[ref] ?: stored[ref.substringAfterLast('/')]
                }.let { if (folder.isNotBlank()) it.copy(folder = stripNotionId(folder)) else it }
            }
            lower.endsWith(".md") || lower.endsWith(".markdown") || lower.endsWith(".txt") -> {
                val text = data.decodeToString()
                val blocks = markdownToBlocks(stripFrontMatter(text))
                if (blocks.isEmpty()) return@forEach
                val head = blocks.firstOrNull()?.takeIf { it.type == BlockType.HEAD }
                notes += ImportedNote(
                    title = head?.html?.htmlToPlain()?.trim().orEmpty()
                        .ifBlank { path.substringAfterLast('/').substringBeforeLast('.') },
                    blocks = if (head != null) blocks.drop(1) else blocks,
                    tag = frontMatterTag(text),
                    folder = folder,
                )
            }
            // Расшифрованная копия Standard Notes лежит одним файлом в корне архива.
            lower.endsWith(".txt") -> notes += parseStandardNotes(data.decodeToString())
        } }.onFailure { broken += unreadable(path) }
    }
    return writeAll(intake, notes, attachmentsAlreadyOnDisk = true) + broken + tooLarge +
        ImportReport(attachments = stored.values.distinct().size)
}

/** Картинки внутри `.textbundle` лежат в `assets/` рядом с текстом. */
private fun withBundleAssets(blocks: List<Block>, bundle: String, stored: Map<String, String>): List<Block> =
    blocks.flatMap { block ->
        if (!block.isText) return@flatMap listOf(block)
        val plain = block.html.htmlToPlainText()
        val match = Regex("""!\[[^\[\]]*]\((assets/[^)\[]+)\)""").find(plain) ?: return@flatMap listOf(block)
        val file = stored["$bundle/${match.groupValues[1]}"] ?: stored[match.groupValues[1].substringAfterLast('/')]
            ?: return@flatMap listOf(block)
        val rest = plain.replace(match.value, "").trim()
        listOfNotNull(
            Block(type = BlockType.IMAGE, file = file),
            if (rest.isNotEmpty()) block.copy(html = inlineToHtml(rest)) else null,
        )
    }

/** Метка порядка байтов в начале файла: сама она не текст, а первую строку без неё не узнать. */
private const val BOM = "\uFEFF"

/** YAML-шапка Obsidian: в текст она не идёт, но метку из неё взять можно. */
internal fun stripFrontMatter(source: String): String {
    val text = source.removePrefix(BOM)
    if (!text.startsWith("---")) return text
    val end = text.indexOf("\n---", 3)
    return if (end < 0) text else text.substring(end + 4).trimStart('\n')
}

internal fun frontMatterTag(source: String): String {
    val text = source.removePrefix(BOM)
    if (!text.startsWith("---")) return ""
    val end = text.indexOf("\n---", 3)
    val head = if (end < 0) text else text.substring(0, end)
    val inline = Regex("""(?m)^tags:\s*\[([^]]*)]""").find(head)?.groupValues?.get(1)
    if (inline != null) return inline.split(',').map { it.trim().trim('"', '\'') }.toTagField()
    // Список пунктами: `tags:` и дальше строки с дефисом. Берём все, а не только первую.
    val list = Regex("""(?m)^tags:\s*\n((?:\s*-\s*.+\n?)+)""").find(head)?.groupValues?.get(1)
    return list.orEmpty().lines()
        .mapNotNull { Regex("""^\s*-\s*(.+)$""").find(it)?.groupValues?.get(1) }
        .map { it.trim().trim('"', '\'') }
        .toTagField()
}

/** [oversized] — записи больше [MAX_ENTRY_BYTES]: в итог они не попадают, их имена — сюда. */
internal fun readZip(
    bytes: ByteArray,
    budget: UnpackBudget = UnpackBudget(),
    oversized: MutableList<String>? = null,
): Map<String, ByteArray> {
    val out = LinkedHashMap<String, ByteArray>()
    ZipInputStream(bytes.inputStream()).use { zip ->
        while (true) {
            val entry = zip.nextEntry ?: break
            // Предел считает файлы, как и говорит о нём сообщение; папки — не файлы, и данных у них нет.
            if (!entry.isDirectory) budget.entry()
            val data = budget.counted(zip)
            // Имя записи из архива в путь не превращается, но проверить его всё равно надо:
            // распаковкой «..» в чужие каталоги ломали не одно приложение. Пропущенная запись
            // дочитывается вхолостую: иначе её распаковал бы сам архив — мимо счёта.
            if (entry.isDirectory || entry.name.contains("..")) {
                data.skip(Long.MAX_VALUE)
                continue
            }
            val read = data.readCapped()
            if (read != null) out[entry.name] = read else oversized?.add(entry.name)
        }
    }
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
 * Пишет разобранные заметки. Папки создаются по именам из исходного приложения, вложения
 * кладутся в наш каталог, а заметка с уже известным `sourceId` пропускается — повторный ввоз
 * того же архива не должен плодить дубли.
 */
private suspend fun writeAll(
    intake: Intake,
    notes: List<ImportedNote>,
    attachmentsAlreadyOnDisk: Boolean = false,
): ImportReport {
    if (notes.isEmpty()) return ImportReport()
    val vault = Vault.current ?: throw LockedException()
    val db = vault.db
    val dao = db.notes()
    val folders = db.folders()
    // Снимок заголовков до начала ввоза. Повторный ввоз того же архива не должен плодить дубли,
    // а заметки, добавленные этим же заходом, в снимок не попадают — внутри одного архива
    // одинаковые заголовки бывают у разных заметок.
    val before = intake.titles?.toSet() ?: dao.titles().map { it.title.trim().lowercase() }.toSet()
    val folderIds = folders.list().associate { it.name to it.id }.toMutableMap()

    var report = ImportReport()
    val added = mutableListOf<Note>()
    notes.forEach { imported ->
        val lost = mutableListOf<LostItem>()
        val label = imported.title.ifBlank { "без заголовка" }
        imported.lost.forEach { lost += LostItem(label, it) }

        var attachments = 0
        if (!attachmentsAlreadyOnDisk) {
            imported.attachments.forEach { (name, data) ->
                // Имя у вложения из ENEX — хэш содержимого: лежащее вложение с тем же размером — то же самое,
                // и переписывать его незачем.
                runCatching {
                    if (!validMediaName(name)) error("имя вложения")
                    if (vault.attachmentLength(name) != data.size.toLong()) {
                        // Место съёмки из чужой выгрузки дальше не едет — ни в копию, ни в синхронизацию.
                        storeAttachment(name, stripExifLocation(data))
                    }
                }
                    .onSuccess { attachments++ }
                    .onFailure { lost += LostItem(label, "вложение $name не записалось") }
            }
        }

        val folderId = imported.folder.takeIf { it.isNotBlank() }?.let { name ->
            folderIds.getOrPut(name) {
                val folder = Folder(name = name)
                folders.put(folder)
                folder.id
            }
        }.orEmpty()

        // Повтор определяем по заголовку: стабильного идентификатора нет ни у Keep, ни у ENEX,
        // а у тех, у кого он есть, он всё равно чужой и в нашей базе не хранится.
        if (imported.title.isNotBlank() && imported.title.trim().lowercase() in before) {
            report += ImportReport(skipped = 1, lost = lost)
            return@forEach
        }

        val blocks = imported.blocks.ifEmpty { listOf(Block()) }
        val now = System.currentTimeMillis()
        val note = Note(
            title = imported.title,
            body = blocks.encode(),
            preview = plainOf(blocks).take(400),
            plain = plainOf(blocks),
            tag = imported.tag.take(24),
            pinned = imported.pinned,
            archived = imported.archived,
            folderId = folderId,
            media = blocks.mapNotNull { it.file.ifBlank { null } }.joinToString(" "),
            updatedAt = imported.updatedAt.takeIf { it > 0 } ?: now,
        )
        dao.put(note)
        added += note
        // Видимые заголовки взяты один раз, на входе: для следующего файла ввезённое сейчас — уже повтор.
        intake.titles?.add(imported.title.trim().lowercase())
        report += ImportReport(added = 1, attachments = attachments, lost = lost)
    }
    db.relink(added)
    return report
}

/** Вложение из чужой выгрузки — в хранилище открытого пространства, как есть. */
private fun storeAttachment(name: String, data: ByteArray) {
    val vault = Vault.current ?: throw LockedException()
    // Put заменяет запись одним коммитом; удаление перед ним оставляло миг, в который вложения нет вовсе.
    vault.putAttachment(name, data.size.toLong(), data.inputStream())
    savedHere[name] = System.currentTimeMillis()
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

/**
 * Обратная черта перед знаком разметки — `\*звёздочка\*` остаётся звёздочками — или код в обратных кавычках:
 * ограда бывает и двойной, тогда внутри допустима одиночная. Ищутся одним проходом: чья метка раньше, того и
 * правило — черта внутри кода это просто черта, а снятая чертой кавычка кода не открывает.
 */
private val ESCAPED_OR_CODE =
    Regex("""\\([\\`*_{}\[\]()#+\-.!<>~^=|"'&])|(?<!(?<!\\)`)(`+)(?!`)(.+?)(?<!`)\2(?!`)""")

/** Голая ссылка в угловых скобках: `<https://…>`. Скобки к этому моменту уже экранированы. */
private val AUTO_LINK = Regex("""&lt;((?:https?|mailto):[^\s<>]+)&gt;""", RegexOption.IGNORE_CASE)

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
    fun restored(text: String) = MARKED.replace(restoreEscapes(text)) { kept[it.groupValues[1].toInt()] }
    // Кавычка в адресе закрыла бы href, и остаток адреса стал бы атрибутами тега.
    fun href(address: String) = restored(address).replace("\"", "&quot;")
    // Знаки меток из текста уезжают первыми. Знаки, снятые обратной чертой, — следом, а возвращаются
    // последними — до экранирования, иначе черта осталась бы висеть перед `&lt;`.
    val withoutCode = escapeHtmlText(
        ESCAPED_OR_CODE.replace(OWN_MARKS.replace(line) { keep(it.value) }) { found ->
            val (sign, _, code) = found.destructured
            if (sign.isNotEmpty()) return@replace (ESCAPE_BASE + sign[0].code).toChar().toString()
            // Код вынимается до всего остального: внутри кавычек разметки нет, там текст как есть.
            // Возвращается он тегом `tt`: и Html, и просмотр разметки знают его как моноширинный.
            // Пробел с обеих сторон — часть ограды: он отделяет её от кавычки на краю самого кода.
            val padded = code.startsWith(' ') && code.endsWith(' ') && code.isNotBlank()
            keep("<tt>" + restored(escapeHtmlText(if (padded) code.substring(1, code.length - 1) else code)) + "</tt>")
        }
    )
    // Буква — это \p{L}, а не \w: у \w в Java по умолчанию только латиница, и подчёркивание
    // внутри кириллического слова превращалось в курсив.
    return withoutCode
        // Голый адрес в угловых скобках — тоже ссылка, и разбирается до всего прочего.
        .replace(AUTO_LINK) { keep("<a href=\"${href(it.groupValues[1])}\">${restored(it.groupValues[1])}</a>") }
        // Ссылка идёт первой, и адрес уходит в сторону: звёздочки и чёрточки в нём разметкой не станут.
        // Адрес обрывается на «[»: иначе каждая «[» строки `[a]([a]([a](…` без «)» искала бы до её конца — квадрат.
        .replace(Regex("""(?<!!)\[([^\[\]]*)]\(([^)\s\[]+)\)""")) { link ->
            val label = link.groupValues[1]
            val address = link.groupValues[2]
            when {
                // Вложение и точка на карте ссылками не становятся: по этим же строкам
                // заметка потом находит свой блок обратно, и текста в них не остаётся.
                address.startsWith("media/") || address.startsWith("geo:") -> link.value
                label.isBlank() -> keep("<a href=\"${href(address)}\">${restored(address)}</a>")
                else -> keep("<a href=\"${href(address)}\">") + label + "</a>"
            }
        }
        // Тройная метка — жирный курсив; она идёт до двойной, иначе от неё осталась бы звёздочка.
        // У меток с проверкой по сторонам ветка `|.*` забирает остаток строки как есть, если
        // закрывающей не нашлось: дальше по строке её нет тоже, а движок искал бы её заново с
        // каждого знака — строка из тысяч « __x» разбиралась бы за квадрат.
        .replace(Regex("""\*\*\*(.+?)\*\*\*"""), "<b><i>$1</i></b>")
        .replace(Regex("""(?<![\p{L}\p{N}])___(?:(.+?)___(?![\p{L}\p{N}])|.*)""")) { it.wrapped { s -> "<b><i>$s</i></b>" } }
        .replace(Regex("""\*\*(.+?)\*\*(?!\*)"""), "<b>$1</b>")
        .replace(Regex("""(?<![\p{L}\p{N}])__(?:(.+?)__(?![\p{L}\p{N}])|.*)""")) { it.wrapped { s -> "<b>$s</b>" } }
        // Метка обязана прилегать к тексту: иначе `a * b * c` стало бы курсивом, а `a == b` в блоке кода — выделением.
        .replace(Regex("""(?<![*\p{L}\p{N}])\*(?=\S)([^*]+?)(?<=\S)\*(?![*\p{L}\p{N}])"""), "<i>$1</i>")
        .replace(Regex("""(?<![_\p{L}\p{N}])_(?=\S)([^_]+?)(?<=\S)_(?![_\p{L}\p{N}])"""), "<i>$1</i>")
        .replace(Regex("""~~(?=\S)(?:(.+?)(?<=\S)~~|.*)""")) { it.wrapped { s -> "<s>$s</s>" } }
        .replace(Regex("""==(?=\S)(?:(.+?)(?<=\S)==|.*)""")) { it.wrapped(::highlightHtml) }
        // Индексы идут после зачёркивания: `~~` уже разобрано, и одиночная тильда —
        // это нижний индекс, а не половина метки.
        .replace(Regex("""\^(?=\S)([^\s^]+)\^"""), "<sup>$1</sup>")
        .replace(Regex("""~(?=\S)([^\s~]+)~"""), "<sub>$1</sub>")
        // Подчёркиванию в Markdown соответствия нет — там оно так и записано тегом.
        .replace(Regex("""&lt;(/?)u&gt;""", RegexOption.IGNORE_CASE), "<$1u>")
        .let(::restoreEscapes)
        .replace(MARKED) { kept[it.groupValues[1].toInt()] }
}

/** Метка разобрана — середина в теги; закрывающей не нашлось (ветка `|.*`) — текст как был. */
private fun MatchResult.wrapped(html: (String) -> String): String = groups[1]?.let { html(it.value) } ?: value

/**
 * Строки текста в блоки заметки. Одна строка — один блок: у нас так устроен редактор.
 * Пустые строки между абзацами не плодят пустых блоков, но одиночный отступ сохраняется.
 *
 * Тройные обратные кавычки собираются в блок кода вместе с языком, а строка таблицы
 * вида `| a | b |` — в блок таблицы.
 */
internal fun markdownToBlocks(text: String): List<Block> {
    val blocks = mutableListOf<Block>()
    var blank = 0
    val lines = resolveReferenceLinks(text.removePrefix(BOM).replace("\r\n", "\n").split('\n'))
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
            // Внутри ограды разметки нет: код обязан остаться ровно тем, что набрали.
            blocks += Block(type = BlockType.CODE, lang = lang, html = escapeHtmlText(body.joinToString("\n")))
            blank = 0
            continue
        }

        // --- таблица ---
        if (line.trimStart().startsWith("|") && line.trimEnd().endsWith("|")) {
            val rows = mutableListOf<List<String>>()
            val header = i
            while (i < lines.size) {
                val row = lines[i].trim()
                if (!row.startsWith("|") || !row.endsWith("|")) break
                val cells = tableCells(row)
                // Разделитель `|---|---|` служебный и бывает один — сразу под заголовком; ниже такая строка — данные.
                val divider = i == header + 1 && cells.all { it.isNotEmpty() && it.all { ch -> ch == '-' || ch == ':' } }
                if (!divider) rows += cells
                i++
            }
            if (rows.isNotEmpty()) blocks += Block(type = BlockType.TABLE, rows = rows)
            blank = 0
            continue
        }

        i++
        if (line.isBlank()) {
            blank++
            continue
        }
        // Пустая строка между абзацами — разделитель, а не содержимое; вторая подряд уже отступ.
        if (blank > 1 && blocks.isNotEmpty()) blocks += Block()
        blank = 0
        // Метки ищутся в строке вместе с хвостовыми пробелами: у пустого пункта после метки больше ничего и нет.
        val checked = Regex("""^\s*[-*]\s+\[([ xX])]\s+(.*)$""").find(raw)
        val head = Regex("""^(#{1,6})\s+(.*)$""").find(raw)
        val bullet = Regex("""^\s*[-*+]\s+(.*)$""").find(raw)
        val number = Regex("""^\s*\d+[.)]\s+(.*)$""").find(raw)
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
    return blocks.dropLastWhile { it.html.isBlank() && it.type == BlockType.TEXT && it.rows.isEmpty() }
}

/** Начало блока кода: сама ограда — от трёх обратных кавычек — и язык. */
private val FENCE = Regex("""^\s*(`{3,})\s*([\p{L}#+]*)\s*$""")

/** Закрывает ограду [fence] такая же или длиннее: короткая внутри кода — сам код. */
private fun closesFence(line: String, fence: String): Boolean =
    line.trim().let { it.length >= fence.length && it.all { ch -> ch == '`' } }

/**
 * Знаки, которых ячейка таблицы сама по себе не вмещает: черта — граница ячейки, перевод строки — конец
 * таблицы. В файле черта стоит с обратной чертой, перевод — тегом `<br>`, а набранный буквами `<br>` —
 * тоже с обратной чертой. Обратные черты перед ними удваиваются.
 */
private val CELL_MARK = Regex("""(\\*)(\||<br\s*/?>|\r\n?|\n)""", RegexOption.IGNORE_CASE)

/** Ячейка для строки таблицы — обратное к [tableCells]. */
internal fun cellToMarkdown(cell: String): String = CELL_MARK.replace(cell) { mark ->
    val (slashes, sign) = mark.destructured
    slashes + slashes + if (sign[0] == '\r' || sign[0] == '\n') "<br>" else "\\$sign"
}

/** Ячейки строки таблицы: крайние черты сняты, остальные делят строку. */
private fun tableCells(row: String): List<String> {
    val inner = row.removePrefix("|").removeSuffix("|")
    val cells = mutableListOf(StringBuilder())
    var at = 0
    CELL_MARK.findAll(inner).forEach { mark ->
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
private val SETEXT = Regex("""^ {0,3}(=+|-+)\s*$""")

/** Определение ссылки внизу файла: `[метка]: адрес "подпись"`. */
private val LINK_DEF = Regex("""^ {0,3}\[([^\[\]]+)]:\s*<?(\S+?)>?(?:\s+["'(].*)?\s*$""")

/**
 * Ссылки через метку: `[текст][метка]`, `[метка][]` и просто `[метка]`, а адрес — отдельной
 * строкой внизу. Определения из текста убираются, а ссылки переписываются в обычный вид
 * `[текст](адрес)` — дальше их разбирает [inlineToHtml], и второго вида ссылки ему знать не надо.
 *
 * Подмена идёт только по известной метке, поэтому ни `[[Заголовок]]`, ни галочка `- [ ]`,
 * ни сноска `[^1]` под неё случайно не попадают. Строки внутри ограды кода не трогаются вовсе.
 */
private fun resolveReferenceLinks(lines: List<String>): List<String> {
    val addresses = HashMap<String, String>()
    var fence = ""
    val kept = lines.mapNotNull { line ->
        val inCode = fence.isNotEmpty()
        fence = when {
            !inCode -> FENCE.find(line.trimEnd())?.groupValues?.get(1).orEmpty()
            closesFence(line, fence) -> ""
            else -> fence
        }
        val definition = if (inCode) null else LINK_DEF.find(line)
        // `[^1]: …` — это сноска, а не ссылка: её показывает просмотр разметки.
        val mark = definition?.groupValues?.get(1)?.trim()?.takeUnless { it.startsWith("^") }
        if (mark != null) addresses[mark.lowercase()] = definition.groupValues[2]
        if (mark == null) line to inCode else null
    }
    if (addresses.isEmpty()) return lines
    return kept.map { (line, inCode) ->
        if (inCode) return@map line
        line.replace(Regex("""(!?)\[([^\[\]]+)]\[([^\[\]]*)]""")) { link ->
            val label = link.groupValues[2]
            val address = addresses[link.groupValues[3].ifBlank { label }.trim().lowercase()]
                ?: return@replace link.value
            "${link.groupValues[1]}[$label]($address)"
        }.replace(Regex("""(?<![\[\]])\[([^\[\]]+)](?![(\[\]])""")) { link ->
            val address = addresses[link.groupValues[1].trim().lowercase()] ?: return@replace link.value
            "[${link.groupValues[1]}]($address)"
        }
    }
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
