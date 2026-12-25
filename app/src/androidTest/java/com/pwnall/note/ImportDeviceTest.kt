package com.pwnall.note

import android.content.Context
import android.content.res.Configuration
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.pwnall.note.ui.importImage
import com.pwnall.note.ui.importSummary
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.apache.commons.compress.archivers.zip.Zip64Mode
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Ввоз на настоящем устройстве: ENEX идёт через SAX-разборщик Android, а файлы — всем путём
 * [importFiles] до Room и папки вложений, и отчёт о ввозе не выдаёт потери за чистый ввоз.
 */
@RunWith(AndroidJUnit4::class)
class ImportDeviceTest {

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val db = Db.get(context)
    private val secret = File(context.filesDir, "xxe.txt")

    @Before
    @After
    fun clean() {
        db.clearAllTables()
        Vault.current!!.let { it.deleteAttachments(it.attachmentNames()) }
        secret.delete()
    }

    // ------------------------------------------------------------------ помощники

    private fun enex(doctype: String, notes: String) =
        "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n$doctype\n<en-export>$notes</en-export>".toByteArray()

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            entries.forEach { (name, data) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(data)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    /** Архив, как его пишет Bear: размеры стоят после данных и по восемь байт. */
    private fun bearZip(entries: List<Pair<String, ByteArray>>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipArchiveOutputStream(out).use { zip ->
            zip.setUseZip64(Zip64Mode.Always)
            entries.forEach { (name, data) ->
                zip.putArchiveEntry(ZipArchiveEntry(name))
                zip.write(data)
                zip.closeArchiveEntry()
            }
        }
        return out.toByteArray()
    }

    /** Ввоз одного файла так, как его выбирают в системном окне: по адресу, а не байтами. */
    private fun importFile(name: String, bytes: ByteArray, spare: Long = vaultSpare(context)): ImportReport {
        val file = File(context.cacheDir, name).apply { writeBytes(bytes) }
        try {
            return runBlocking { importFiles(context, listOf(Uri.fromFile(file)), spare) }
        } finally {
            file.delete()
        }
    }

    @Test
    fun снимок_и_документ_не_становятся_заметкой_из_нечитаемых_знаков() {
        val files = mapOf("Снимок.jpg" to byteArrayOf(-1, -40, -1, -32, 0, 16), "Счёт.pdf" to "%PDF-1.7\n1 0 obj".toByteArray())
        for ((name, bytes) in files) {
            val report = importFile(name, bytes)
            assertEquals(name, 0 to 1, report.added to report.failed)
            assertEquals(name, report.lost.single().note)
        }
        assertEquals(emptyList<String>(), titles())
    }

    /** Заметка Keep, которую [parseKeep] не может разобрать: пункт списка — число, а не объект. */
    private val badKeep = "Takeout/Keep/bad.json" to """{"listContent":[1]}""".toByteArray()

    private fun titles() = runBlocking { db.notes().titles().map { it.title }.sorted() }

    private fun media() = Vault.current!!.attachmentNames()

    // ------------------------------------------------------------------ большие файлы

    /**
     * В Android каждый Matcher копирует весь текст: заводить его на каждое совпадение — гигабайты копий на заметку. На JVM
     * этого не увидеть, там текст не копируется.
     */
    @Test(timeout = 120_000)
    fun большая_заметка_разбирается_за_секунды() {
        fun note(content: String) =
            parseEnex(enex("", "<note><title>x</title><content><![CDATA[<en-note>$content</en-note>]]></content></note>")).single()

        val lines = 60_000
        assertEquals(lines, note("<div>строка заметки длиной в полсотни знаков, не меньше</div>".repeat(lines)).blocks.size)
        val words = 150_000
        assertEquals(words, note("слово &amp; <b>дело</b> ".repeat(words)).blocks.single().html.split("&amp;").size - 1)
        assertEquals("*x".repeat(words), markdownToBlocks("\\*x".repeat(words)).single().html)
    }

    /** Замок ждёт ввоза, и блокнот в тысячи заметок хранилище открытым не держит. */
    @Test
    fun остановленный_ввоз_бросает_большой_блокнот() = runBlocking {
        val note = "<note><title>x</title><content><![CDATA[<en-note>${"<div>строка <b>заметки</b></div>".repeat(60)}</en-note>]]></content></note>"
        val file = File(context.cacheDir, "big.enex").apply { writeBytes(enex("", note.repeat(8_000))) }
        try {
            val running = launch(Dispatchers.Default) { importFiles(context, listOf(Uri.fromFile(file))) }
            delay(1_000)
            val asked = System.nanoTime()
            running.cancelAndJoin()
            val waited = (System.nanoTime() - asked) / 1_000_000
            assertTrue("ждали $waited мс", waited < 3_000)
            assertEquals(emptyList<String>(), titles())
        } finally {
            file.delete()
        }
    }

    // ------------------------------------------------------------------ Bear

    /** Закреплённая закрепляется, корзина не ввозится, а зашифрованная, чьего текста в копии нет, названа. */
    @Test
    fun копия_bear_сохраняет_закрепление_и_не_поднимает_корзину() {
        fun note(name: String, text: String, flags: String) = listOf(
            "Bear Notes.bear2bk/$name.textbundle/text.md" to text.toByteArray(),
            "Bear Notes.bear2bk/$name.textbundle/info.json" to """{"creatorIdentifier":"net.shinyfrog.bear","version":2,
                "net.shinyfrog.bear":{"creationDate":"2023-10-11T08:10:15Z","modificationDate":"2023-10-11T08:10:36Z",$flags}}""".toByteArray(),
        )
        val report = importFile(
            "Bear Notes.bear2bk",
            bearZip(
                note("Главная", "# Главная\nтекст", """"pinned":1,"archived":0,"trashed":0""") +
                    note("Старая", "# Старая\nтекст", """"pinned":0,"archived":1,"trashed":0""") +
                    note("Мусор", "# Мусор\nтекст", """"pinned":0,"archived":0,"trashed":1""") +
                    note("Тайна", "", """"pinned":0,"archived":0,"trashed":0,"encrypted":1"""),
            ),
        )
        assertEquals(listOf("Главная", "Старая"), titles())
        val notes = runBlocking { db.notes().titles().map { db.note(it.id)!! } }.associateBy { it.title }
        assertEquals(true to false, notes.getValue("Главная").let { it.pinned to it.archived })
        assertEquals(false to true, notes.getValue("Старая").let { it.pinned to it.archived })
        assertEquals(Triple(2, 1, 1), Triple(report.added, report.skipped, report.failed))
        assertEquals(
            setOf(LostItem("Мусор", Loss(R.string.import_lost_trashed)), LostItem("Тайна", Loss(R.string.import_lost_encrypted))),
            report.lost.toSet(),
        )
    }

    // ------------------------------------------------------------------ нехватка памяти

    /** Работа, когда свободно около [LEFT] байт кучи: остальное занято. */
    private fun <T> starved(work: () -> T): T {
        val runtime = Runtime.getRuntime()
        val ballast = ArrayList<ByteArray>()
        runtime.gc()
        while (runtime.maxMemory() - runtime.totalMemory() + runtime.freeMemory() > LEFT) ballast += ByteArray(1 shl 20)
        return work().also { ballast.clear() }
    }

    /** Нехватка памяти — не Exception: обработчик её пропускал, и приложение падало. */
    @Test
    fun снимок_которому_не_хватило_памяти_не_ложится_и_не_роняет() {
        val file = File(context.cacheDir, "huge.jpg")
        try {
            java.io.RandomAccessFile(file, "rw").use { it.setLength(2 * LEFT) }
            assertNull(starved { runBlocking { importImage(context, Uri.fromFile(file), null) } })
        } finally {
            file.delete()
        }
    }

    /** Часть архива, которой не хватило памяти, названа, а остальное ввезено. */
    @Test
    fun вложенный_архив_больше_памяти_не_отменяет_соседей() {
        val inner = zip("нули.bin" to ByteArray((2 * LEFT).toInt()))
        val report = starved { importFile("export.zip", zip("часть.zip" to inner, "заметка.md" to "текст".toByteArray())) }

        assertEquals(1, report.added)
        assertEquals(listOf("заметка"), titles())
        assertTrue(report.lost.toString(), report.lost.any { it.toString().contains("часть.zip") })
    }

    /** Кончилось место, а не «файл не прочитался»: человек освободит его, а не станет искать ошибку в архиве. */
    @Test
    fun без_места_отчёт_называет_место_и_то_что_ввезено() {
        val export = zip(
            "Часть.zip" to zip("Внутри.md" to "текст".toByteArray()),
            "Снаружи.md" to "![](a.bin)".toByteArray(),
            "a.bin" to ByteArray(100_000),
        )
        val resources = (1..2).joinToString("") {
            val data = java.util.Base64.getEncoder().encodeToString(ByteArray(100_000 + it))
            "<resource><data encoding=\"base64\">$data</data><mime>image/png</mime></resource>"
        }
        val evernote = enex("", "<note><title>Evernote</title><content><![CDATA[<en-note>текст</en-note>]]></content>$resources</note>")

        val (zipped, single) = TestVault.full { importFile("export.zip", export) to importFile("a.enex", evernote) }

        val full = Loss(R.string.vault_reserve_full)
        assertEquals(1 to 1, zipped.added to zipped.failed)
        assertEquals(listOf(LostItem("export.zip", full)), zipped.lost)
        assertEquals(1, single.added)
        assertEquals(listOf(LostItem("Evernote", full)), single.lost.filter { it.what == full })
        assertEquals(listOf("Evernote", "Внутри"), titles())
    }

    /** Архивы в архиве: в память помещается каждый, а хранилище назад не сжимается. Записанное до предела остаётся. */
    @Test
    fun маленький_архив_не_занимает_весь_телефон() {
        val many = "a ".repeat(100_000).toByteArray()
        val export = zip(
            "1.zip" to zip("А.md" to "см. [[Б]]".toByteArray(), "Б.md" to "текст".toByteArray(), "В.md" to many),
            "2.zip" to zip("Г.md" to many),
            "3.zip" to zip("Д.md" to "![](a.bin)".toByteArray(), "a.bin" to ByteArray(1 shl 20)),
        )

        val report = importFile("export.zip", export, spare = 20_000)

        assertEquals(2 to 3, report.added to report.failed)
        assertEquals(setOf(Loss(R.string.vault_reserve_full)), report.lost.mapTo(HashSet()) { it.what })
        assertEquals(listOf("А", "Б"), titles())
        assertEquals(emptySet<String>(), media().toSet())
        val ids = runBlocking { db.notes().titles() }.associate { it.title to it.id }
        assertEquals(listOf(ids["А"]), runBlocking { db.links().backlinks(ids.getValue("Б")) })
        // Свободного места хватает — ввозится всё, а повтор пропускается.
        val whole = importFile("export.zip", export)
        assertEquals(Triple(3, 2, 0), Triple(whole.added, whole.skipped, whole.failed))
    }

    /** Папка и заголовок занимают место, как и текст, а непоместившиеся заметки сосчитаны все. */
    @Test
    fun папки_и_заголовки_тоже_идут_в_счёт_места() {
        val deep = zip(*(1..200).map { "у$it/${"а/".repeat(60)}n$it.md" to "x".toByteArray() }.toTypedArray())
        val before = runBlocking { db.folders().list().size }

        val report = importFile("deep.zip", deep, spare = 0)

        assertEquals(200, report.added + report.failed)
        assertTrue("$report", report.added in 1..60)
        assertTrue(runBlocking { db.folders().list().size } - before < 60 * 62)
        val title = importFile("title.zip", zip("t.md" to "# ${"я".repeat(1_000_000)}".toByteArray()), spare = 100_000)
        assertEquals(0 to 1, title.added to title.failed)
    }

    /** Строку длиннее двух мегабайт не прочёл бы список заголовков, а с ним — ни редактор, ни следующий ввоз. */
    @Test
    fun заголовок_в_мегабайты_не_запирает_ни_списка_ни_следующего_ввоза() {
        val long = "а".repeat(1_500_000)
        val bytes = "# $long\n\nтекст".toByteArray()
        assertEquals(1, importFile("long.md", bytes).added)
        assertEquals(listOf("а".repeat(TITLE_MAX)), titles())
        assertEquals(1, importFile("long.md", bytes).skipped)
        assertEquals(1, importFile("next.md", "# Вторая".toByteArray()).added)
        val kept = runBlocking { db.note(db.notes().titles().first { it.title != "Вторая" }.id)!! }
        assertTrue("заголовок целиком стоит перед текстом", long.chunked(TITLE_MAX) + "текст" == decodeBlocks(kept.body).map { it.html })

        // Длинный заголовок приходит и мимо ввоза — из копии и с другого телефона.
        runBlocking { db.write("s", Seen()) { Note(id = "s", title = long, remindAt = 1, placeRadius = 1f) } }
        runBlocking {
            assertEquals(3, db.notes().titles().size)
            assertEquals(TITLE_MAX, db.notes().reminderRows().single().title.length)
            assertEquals(TITLE_MAX, db.notes().placeRows().single().title.length)
        }
        assertEquals(1, importFile("third.md", "# Третья".toByteArray()).added)
    }

    /** В хранилище Obsidian сотни файлов с одними и теми же свойствами: отчёт говорит о них по строке на весь ввоз. */
    @Test
    fun свойства_и_файлы_без_текста_названы_по_строке_на_весь_ввоз() {
        val files = (1..20).map { "Заметка $it.md" to "---\nurl: x\ncreated: 2024\n---\nтекст $it".toByteArray() }
        val report = importFile(
            "vault.zip",
            zip(*files.toTypedArray(), "Одни свойства.md" to "---\ncreated: 2024\n---\n".toByteArray(), "Пусто.md" to ByteArray(0)),
        )
        assertEquals(20 to 2, report.added to report.skipped)

        val lines = importSummary(context.resources, report).lines().filter { it.startsWith("• ") }

        assertEquals(
            listOf(
                "• 2 (Одни свойства.md, Пусто.md): ${context.getString(R.string.import_lost_textless)}",
                "• ${context.getString(R.string.import_lost_properties, "2 (created, url)")}",
            ),
            lines,
        )
    }

    /** Причины потерь — на языке приложения: раньше их писал по-русски сам разбор. */
    @Test
    fun отчёт_о_ввозе_переведён() {
        val note = "<note><title></title><content><![CDATA[<en-note>text</en-note>]]></content><task><title>x</title></task></note>"
        val report = importFile("a.enex", enex("", note)) + importFile("b.json", "{}".toByteArray())
        val german = context.createConfigurationContext(
            Configuration(context.resources.configuration).apply { setLocale(Locale.GERMAN) },
        ).resources

        val lines = importSummary(german, report).lines()

        assertTrue("$lines", "• Ohne Titel: ${german.getString(R.string.import_lost_task)}" in lines)
        assertTrue("$lines", "• b.json: ${german.getString(R.string.import_lost_unknown)}" in lines)
        assertTrue("$lines", lines.none { line -> line.any { it in 'А'..'я' } })
    }

    // ------------------------------------------------------------------ ENEX на разборщике Android

    /** ICU на Android строже регулярок JVM: голая «}» здесь роняла ввоз, а юнит-тесты её пропускали. */
    @Test
    fun размер_картинки_Bear_снимается_на_устройстве() {
        val (out, lost) = bearToMarkdown("""![a](b.png)<!-- {"width":200} -->""")
        assertEquals("![a](b.png)", out)
        assertEquals(1, lost.size)
    }

    @Test
    fun настоящая_шапка_Evernote_с_DOCTYPE_разбирается_без_сети() {
        val doctype = """<!DOCTYPE en-export SYSTEM "http://xml.evernote.com/pub/evernote-export4.dtd">"""
        val notes = """
            <note><title>Первая</title><content><![CDATA[<en-note><div>текст</div></en-note>]]></content></note>
            <note><title>Вторая</title><content><![CDATA[<en-note><div>ещё</div></en-note>]]></content></note>"""
        assertEquals(listOf("Первая", "Вторая"), parseEnex(enex(doctype, notes)).map { it.title })
    }

    @Test
    fun дата_из_будущего_не_держит_заметку_сверху() {
        val note = { title: String, updated: String -> "<note><title>$title</title><content><![CDATA[<en-note>x</en-note>]]></content><created>20240115T101500Z</created><updated>$updated</updated></note>" }
        val before = System.currentTimeMillis()
        importFile("dates.enex", enex("", note("Обычная", "20240116T101500Z") + note("Будущая", "20990101T000000Z")))
        val dates = runBlocking { db.notes().titles().associate { it.title to db.note(it.id)!!.updatedAt } }
        assertEquals(1705400100000, dates["Обычная"])
        // Дата создания в прошлом — вместо даты правки из будущего.
        assertEquals(1705313700000, dates["Будущая"])
        assertTrue(before >= dates.values.max())
    }

    @Test
    fun внешняя_сущность_не_читает_файлы_устройства() {
        secret.writeText("SECRET")
        val doctype = """<!DOCTYPE en-export [<!ENTITY e SYSTEM "file://${secret.absolutePath}">]>"""
        val titles = parseEnex(enex(doctype, "<note><title>A&e;B</title><content></content></note>")).map { it.title }
        // Заметка при этом ввозится: иначе проверка прошла бы и на разборе, который просто упал.
        assertFalse("$titles", "SECRET" in titles.single())
    }

    @Test(timeout = 20_000)
    fun вложенные_сущности_не_раздувают_заметку() {
        // «Миллиард смешков»: девять уровней по десять ссылок — 10⁹ копий трёх букв.
        val levels = (1..9).joinToString("") { level -> "<!ENTITY l$level \"${"&l${level - 1};".repeat(10)}\">" }
        val doctype = "<!DOCTYPE en-export [<!ENTITY l0 \"lol\">$levels]>"
        val titles = parseEnex(enex(doctype, "<note><title>&l9;</title><content></content></note>")).map { it.title }
        assertTrue("${titles.sumOf { it.length }} знаков", titles.sumOf { it.length } < 1_000_000)
    }

    @Test
    fun обрезанный_ENEX_отдаёт_целые_заметки_до_обрыва() {
        val cut = "<en-export><note><title>ok</title><content></content></note><note><title>broken"
        assertEquals(listOf("ok"), parseEnex(cut.toByteArray()).map { it.title })
    }

    // ------------------------------------------------------------------ весь путь ввоза

    @Test
    fun битый_ENEX_не_выдаётся_за_чистый_ввоз() {
        val garbage = importFile("garbage.enex", "<en-export><note".toByteArray())
        val broken = "<en-export><note><title>Целая</title><content></content></note><note><title>Оборванная"
        val cut = importFile("cut.enex", broken.toByteArray())
        assertEquals(listOf("Целая"), titles())
        assertTrue("мусор: $garbage; обрыв: $cut", !garbage.clean && !cut.clean)
    }

    @Test
    fun резервная_копия_Standard_Notes_в_архиве_ввозится_заметками() {
        val backup = """{"items":[{"uuid":"u1","content_type":"Note",""" +
            """"content":{"title":"Из Standard Notes","text":"тело"}}]}"""
        val report = importFile("backup.zip", zip("Standard Notes Backup and Import File.txt" to backup.toByteArray()))
        assertEquals(listOf("Из Standard Notes"), titles())
        assertEquals(1, report.added)
    }

    @Test
    fun один_битый_файл_Keep_не_отменяет_ввоз_всего_архива() {
        val report = importFile(
            "takeout.zip",
            zip(badKeep, "good.md" to "# Хорошая\nтекст".toByteArray()),
        )
        // Как поступить с самим битым файлом — дело разбора Keep; здесь важно, что соседи ввезены.
        assertTrue("${titles()}", "Хорошая" in titles())
        assertFalse("$report", report.clean)
    }

    @Test
    fun оборванный_ввоз_архива_не_оставляет_файлов() {
        importFile(
            "takeout.zip",
            zip(badKeep, "Takeout/Keep/photo.png" to byteArrayOf(1, 2, 3)),
        )
        assertEquals(emptyList<String>(), media())
    }

    @Test
    fun вложение_заметки_Keep_остаётся_на_диске_а_лишние_стираются() {
        val photo = ByteArray(5_000) { (it * 7).toByte() }
        val keep = """{"title":"Кот","textContent":"мяу","attachments":[{"filePath":"cat.png"}]}"""
        val report = importFile(
            "takeout.zip",
            zip(
                "Takeout/Keep/Кот.json" to keep.toByteArray(),
                "Takeout/Keep/cat.png" to photo,
                "Takeout/Keep/unused.jpg" to byteArrayOf(9, 9),
            ),
        )
        assertEquals(1, report.added)
        val note = runBlocking { db.notes().all().first() }.single()
        val image = decodeBlocks(note.body).single { it.type == BlockType.IMAGE }
        assertEquals(listOf(image.file), media())
        assertArrayEquals(photo, com.pwnall.note.ui.readMedia(context, image.file, null))
    }

    /** Takeout кладёт каждую заметку Keep и `.json`, и `.html` рядом, корзину — тоже. */
    @Test
    fun заметка_Keep_ввозится_один_раз_а_корзина_только_названа() {
        val report = importFile(
            "takeout.zip",
            zip(
                "Takeout/Keep/Кот.html" to "<html><body>мяу</body></html>".toByteArray(),
                "Takeout/Keep/Кот.json" to """{"title":"Кот","textContent":"мяу","isPinned":true}""".toByteArray(),
                "Takeout/Keep/Старое.json" to """{"title":"Старое","textContent":"x","isTrashed":true}""".toByteArray(),
                "Takeout/Keep/Старое.html" to "<html><body>x</body></html>".toByteArray(),
                "Takeout/Keep/Пёс.html" to "<html><body>гав</body></html>".toByteArray(),
            ),
        )
        assertEquals(listOf("Кот", "Пёс"), titles())
        assertEquals(2, report.added)
        assertEquals(1, report.skipped)
        assertEquals(listOf("Старое"), report.lost.map { it.note })
        // Осталась заметка из json: с закреплением, которого на странице нет.
        assertTrue(runBlocking { db.notes().all().first() }.single { it.title == "Кот" }.pinned)

        val single = importFile("Старое.json", """{"title":"Старое","textContent":"x","isTrashed":true}""".toByteArray())
        assertEquals(0, single.added)
        assertEquals(1, single.skipped)
    }

    @Test
    fun архив_в_пятидесяти_вложенных_архивах_ввозится() {
        var bytes = zip("Глубокая.md" to "# Глубокая\nтекст".toByteArray())
        repeat(49) { bytes = zip("level$it.zip" to bytes) }
        importFile("deep.zip", bytes)
        assertEquals(listOf("Глубокая"), titles())
    }

    @Test
    fun Markdown_с_BOM_получает_заголовок_из_первой_строки() {
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        importFile("bom.md", bom + "# Заголовок\nтекст".toByteArray())
        assertEquals(listOf("Заголовок"), titles())
    }

    @Test
    fun файл_Obsidian_без_архива_приносит_заголовок_и_метки() {
        importFile("Файл.md", "---\ntags: [дом, дела]\n---\n# Тема\nтекст".toByteArray())
        val note = runBlocking { db.notes().all().first() }.single()
        assertEquals(listOf("Тема", "дом, дела", "текст"), listOf(note.title, note.tag, decodeBlocks(note.body).single().html))
    }

    /** Единственная заметка с заголовком [title] — и её вложения в хранилище. */
    private fun attached(title: String): List<Block> {
        val note = runBlocking { db.notes().all().first() }.single { it.title == title }
        return decodeBlocks(note.body).filter { it.file.isNotBlank() }.onEach { assertTrue(it.file, it.file in media()) }
    }

    @Test
    fun архив_внутри_архива_не_прячет_заметок_и_вложений_рядом() {
        val photo = byteArrayOf(1, 2, 3)
        val report = importFile(
            "vault.zip",
            zip(
                "notes/Рядом.md" to "# Рядом\n![](../img/a.png)".toByteArray(),
                "img/a.png" to photo,
                "img/лишнее.png" to photo,
                "part.zip" to zip("Внутри.md" to "# Внутри\nтекст".toByteArray()),
            ),
        )
        assertEquals(listOf("Внутри", "Рядом"), titles())
        assertEquals(1, report.attachments)
        assertEquals(photo.size.toLong(), attached("Рядом").single().sizeBytes)
        // Файл, на который никто не сослался, в хранилище не остаётся — и об этом сказано.
        assertEquals(1, media().size)
        assertTrue("$report", report.lost.any { "лишнее.png" in it.what.name })
    }

    @Test
    fun таблица_и_json_из_архива_ложатся_вложениями_а_лишние_названы() {
        val report = importFile(
            "vault.zip",
            zip(
                "Смета.md" to "# Смета\n[счёт](files/счёт.csv)".toByteArray(),
                "files/счёт.csv" to "a,b\n1,2".toByteArray(),
                "files/настройки.json" to "{\"a\":1}".toByteArray(),
            ),
        )
        assertEquals(listOf(BlockType.FILE to "счёт"), attached("Смета").map { it.type to it.html })
        assertEquals(1, media().size)
        assertTrue("$report", report.lost.any { "настройки.json" in it.what.name && "счёт.csv" !in it.what.name })
    }

    /** Архив под паролем или битый лежит в хранилище Obsidian просто вложением: соседей он не отменяет. */
    @Test
    fun нечитаемый_архив_внутри_архива_не_отменяет_соседей() {
        // Флаг «зашифровано» в заголовке записи: такой zip система читать отказывается.
        val locked = zip("a.md" to "# A".toByteArray()).also { it[6] = (it[6].toInt() or 1).toByte() }
        val report = importFile(
            "vault.zip",
            zip(
                "files/под паролем.zip" to locked,
                "part.zip" to zip("Внутри.md" to "# Внутри\nтекст".toByteArray()),
                "Рядом.md" to "# Рядом\nтекст".toByteArray(),
            ),
        )
        assertEquals(listOf("Внутри", "Рядом"), titles())
        assertEquals(1, report.failed)
        assertTrue("$report", report.lost.any { "под паролем.zip" in it.note })
    }

    @Test
    fun оборванный_архив_приносит_целые_заметки_и_назван_в_отчёте() {
        val whole = zip("Первая.md" to "# Первая\nтекст".toByteArray(), "Вторая.md" to "# Вторая\nтекст".toByteArray())
        val second = (4..whole.size - 4).first { whole.copyOfRange(it, it + 4).contentEquals(byteArrayOf(0x50, 0x4B, 3, 4)) }
        // Посреди второй записи и ровно перед ней: молча чтение кончается и там.
        listOf(second + 40, second).forEachIndexed { index, cut ->
            val report = importFile("vault$index.zip", whole.copyOf(cut))
            assertEquals(listOf("Первая"), titles())
            assertEquals(1, report.failed)
            assertTrue("$report", report.lost.any { "vault$index.zip" in it.note })
        }
        // Архив, из которого не прочиталось ничего, — сорванный, а не пропущенный.
        assertEquals(1 to 0, importFile("пусто.zip", whole.copyOf(20)).let { it.failed to it.skipped })
    }

    @Test
    fun ENEX_в_архиве_приносит_вложения_как_и_сам_по_себе() {
        val photo = byteArrayOf(1, 2, 3)
        val b64 = java.util.Base64.getEncoder().encodeToString(photo)
        fun enexOf(title: String) = """<en-export><note><title>$title</title>
            <content><![CDATA[<en-note><en-media hash="${md5Hex(photo)}"/></en-note>]]></content>
            <resource><data encoding="base64">$b64</data><mime>image/png</mime></resource></note></en-export>""".toByteArray()

        importFile("one.enex", enexOf("Сама"))
        importFile("two.zip", zip("two.enex" to enexOf("В архиве")))

        assertEquals(attached("Сама").map { it.file }, attached("В архиве").map { it.file })
    }

    /** Объекты Joplin — в tar: заголовок в 512 байт, содержимое до целых блоков и нулевой блок в конце. */
    private fun jex(vararg items: String): ByteArray {
        val out = ByteArrayOutputStream()
        items.forEachIndexed { index, item ->
            val data = item.toByteArray()
            val header = ByteArray(512)
            "$index.md".toByteArray().copyInto(header)
            data.size.toString(8).padStart(11, '0').toByteArray().copyInto(header, 124)
            header[156] = '0'.code.toByte()
            out.write(header)
            out.write(data.copyOf((data.size + 511) / 512 * 512))
        }
        out.write(ByteArray(1024))
        return out.toByteArray()
    }

    @Test
    fun блокноты_Joplin_ложатся_вложенными_папками() = runBlocking {
        val report = importFile(
            "notes.jex",
            jex(
                "Молоко\n\nid: n1\nparent_id: f3\nis_todo: 1\ntodo_completed: 5\ntype_: 1",
                "Отчёт\n\nтекст\n\nid: n2\nparent_id: f2\nuser_updated_time: 2024-01-16T10:15:00.250Z\ntype_: 1",
                "Входящие\n\nid: f2\nparent_id: \ntype_: 2",
                "Входящие\n\nid: f3\nparent_id: f1\ntype_: 2",
                "Дом\n\nid: f1\nparent_id: \ntype_: 2",
                "еда\n\nid: t1\ntype_: 5",
                "id: l1\nnote_id: n1\ntag_id: t1\ntype_: 6",
            ),
        )
        assertTrue("$report", report.clean)
        val folders = db.folders().list().associateBy { it.id }
        val notes = db.notes().all().first().associateBy { it.title }
        val milk = notes.getValue("Молоко")
        val inbox = folders.getValue(milk.folderId)
        assertEquals("Входящие" to "Дом", inbox.name to folders.getValue(inbox.parentId).name)
        assertEquals("еда", milk.tag)
        assertEquals(BlockType.CHECK to true, decodeBlocks(milk.body).single().let { it.type to it.done })
        // Одноимённый блокнот верхнего уровня — другая папка.
        assertEquals(1705400100250, notes.getValue("Отчёт").updatedAt)
        val top = folders.getValue(notes.getValue("Отчёт").folderId)
        assertEquals("Входящие" to "", top.name to top.parentId)
        assertEquals(3, folders.size)
    }

    /** Повтор — тот же заголовок, текст и вложения. Одноимённая заметка с другим текстом не пропадает, а без заголовка — узнаётся. */
    @Test
    fun повторный_ввоз_пропускает_только_те_же_заметки() {
        fun keep(title: String, text: String, photo: Byte) = zip(
            "Takeout/Keep/n.json" to
                """{"title":"$title","textContent":"$text","attachments":[{"filePath":"p.png"}]}""".toByteArray(),
            "Takeout/Keep/p.png" to ByteArray(3_000) { photo },
        )
        fun import(bytes: ByteArray) = importFile("keep.zip", bytes).let { it.added to it.skipped }

        assertEquals(1 to 0, import(keep("Покупки", "молоко", 1)))
        assertEquals(0 to 1, import(keep("Покупки", "молоко", 1)))
        assertEquals(1 to 0, import(keep("Покупки", "хлеб", 1)))
        // Без заголовка и слов заметки различает только снимок, и длина у этих двух одна.
        assertEquals(1 to 0, import(keep("", "", 1)))
        assertEquals(0 to 1, import(keep("", "", 1)))
        assertEquals(1 to 0, import(keep("", "", 2)))
        assertEquals(listOf("", "", "Покупки", "Покупки"), runBlocking { db.notes().all().first() }.map { it.title }.sorted())
        assertEquals("вложения пропущенных остались лежать", 4, Vault.current!!.attachmentNames().size)

        // Внутри одного архива неотличимые заметки остаются обе: терять их незачем.
        val same = "# Список\nтекст".toByteArray()
        assertEquals(2, importFile("two.zip", zip("a/Список.md" to same, "b/Список.md" to same)).added)
    }

    /** Страница одним файлом — страница, а не Markdown с тегами в тексте; картинка, которой рядом нет, названа. */
    @Test
    fun страница_html_одним_файлом_разбирается_как_страница() = runBlocking {
        val report = importFile(
            "Рецепт.HTML",
            """<!DOCTYPE html><html><head><title>Борщ</title><style>p { color: red }</style></head>
                <body><h1>Борщ</h1><ul><li>свёкла</li></ul><p><u>варить</u><img src="a/b.png"></p></body></html>""".toByteArray(),
        )
        val note = db.notes().all().first().single()
        assertEquals("Борщ", note.title)
        assertEquals(
            listOf(BlockType.HEAD to "Борщ", BlockType.BULLET to "свёкла", BlockType.TEXT to "<u>варить</u>"),
            decodeBlocks(note.body).map { it.type to it.html },
        )
        assertEquals(listOf(LostItem("Борщ", Loss(R.string.import_lost_attachment, "b.png"))), report.lost)
    }

    /** Папки, дата файла и заметка «text» из хранилища Obsidian; дерево глубже предела список папок не роняет. */
    @Test
    fun хранилище_obsidian_сохраняет_папки_и_дату() = runBlocking {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            listOf("Дом/Ремонт/Смета.md", "Работа/Ремонт/text.md", "x/".repeat(3_000) + "Дно.md").forEach { name ->
                zip.putNextEntry(ZipEntry(name).apply { time = 1_700_000_000_000 })
                zip.write("текст #1".toByteArray())
                zip.closeEntry()
            }
        }
        assertEquals(3, importFile("vault.zip", out.toByteArray()).added)
        val folders = db.folders().list().associateBy { it.id }
        fun path(id: String): List<String> = folders[id]?.let { path(it.parentId) + it.name }.orEmpty()
        val notes = db.notes().all().first().associateBy { it.title }
        assertEquals(listOf("Дом", "Ремонт"), path(notes.getValue("Смета").folderId))
        assertEquals(listOf("Работа", "Ремонт"), path(notes.getValue("text").folderId))
        assertEquals(1_700_000_000_000, notes.getValue("Смета").updatedAt)
        assertEquals(64, path(notes.getValue("Дно").folderId).size)
    }

    @Test
    fun повторный_ввоз_не_возвращает_убранных_папок() = runBlocking {
        val archive = zip("Работа/Отчёт.md" to "# Отчёт\nтекст".toByteArray())
        assertEquals(1, importFile("vault.zip", archive).added)
        val folder = db.folders().list().single()
        db.notes().detachFolder(folder.id)
        db.folders().delete(folder)

        assertEquals(1, importFile("vault.zip", archive).skipped)
        assertEquals(emptyList<Folder>(), db.folders().list())
        // Папка появляется вместе с заметкой, которая в неё ляжет.
        assertEquals(1, importFile("vault.zip", zip("Работа/Отчёт.md" to "# Отчёт\nдругое".toByteArray())).added)
        assertEquals("Работа", db.folders().list().single().name)
    }

    @Test
    fun ввоз_не_стирает_вложений_соседнего_ввоза() = runBlocking {
        // Второй ввоз заканчивается, пока первый ещё пишет: чужих вложений без заметки он не трогает.
        val first = (0 until 40).flatMap { n ->
            listOf("a$n.md" to "# A$n\n![](a$n.png)".toByteArray(), "a$n.png" to ByteArray(50_000) { n.toByte() })
        }
        val files = listOf("first.zip" to zip(*first.toTypedArray()), "second.zip" to zip("b.md" to "# B".toByteArray()))
            .map { (name, bytes) -> File(context.cacheDir, name).apply { writeBytes(bytes) } }
        try {
            files.map { async(Dispatchers.IO) { importFiles(context, listOf(Uri.fromFile(it))) } }.awaitAll()
        } finally {
            files.forEach { it.delete() }
        }
        (0 until 40).forEach { assertEquals(1, attached("A$it").size) }
    }

    @Test
    fun метки_ввезённой_заметки_не_обрезаются() {
        val tags = "работа, проекты, заказчики, 2025"
        importFile("tags.zip", zip("Метки.md" to "---\ntags: [$tags]\n---\nтекст".toByteArray()))
        assertEquals(tags, runBlocking { db.notes().all().first() }.single().tag)
    }

    private companion object {
        const val LEFT = 24L shl 20
    }
}
