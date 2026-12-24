package com.pwnall.note

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * Каждое имя, какое 3.x мог дать вложению, проходит всеми дорогами, где имя режут, ищут, экранируют или пишут в адрес.
 * Тот же список на настоящем хранилище — у проверок на устройстве (`legacyNames`).
 */
class MediaNamesTest {
    private val names = listOf(
        "jpg", "03 стр 1", " Финал", "v2  два", "txt ", "2 (final)", "2) *x* __y__ ~z~", "2 [a](b)", "v2\\final", "2 \"q\" 'q'",
        "100% %20 +a", "перенос\nстроки\tтаб", "漢字 🙂", "a<b>&amp;c", "`код` \$1 #x?y=1:2|", "",
    ).flatMap { listOf(it, "$it.enc") }.mapIndexed { at, extension -> "%08x".format(at) + "-3d4e-4f50-8a9b-0c1d2e3f4a5b.$extension" }

    /** Те, что бывают у открытой заметки: выгрузка снимает `.enc`. */
    private val open = names.filterNot { it.endsWith(".enc") }

    private fun bytes(name: String) = "байты $name".toByteArray()

    private fun files(list: List<String>) = list.map { Block(type = BlockType.FILE, file = it, html = "Отчёт (1) [черновик]") }

    private fun note(list: List<String> = names) =
        Note(id = "n", title = "Прежняя", body = files(list).encode(), media = mediaOf(files(list), ""), updatedAt = 1)

    @Test
    fun `имя годится, находится в строке целиком и называется целиком, даже когда файла нет`() {
        names.forEach { assertTrue(it, validMediaName(it)) }
        assertEquals(names, namesOf(listOf(note().media), names))
        names.forEach { name ->
            assertEquals(listOf(name), namesOf(listOf("$name "), listOf(name, "a.jpg")))
            assertEquals(listOf(name.trimEnd()), namesOf(listOf(name), emptyList()))
            assertEquals(listOf("a.jpg", name, "b.jpg"), namesOf(listOf("a.jpg $name b.jpg", null, name), listOf(name, "b.jpg")))
            assertEquals(setOf(name), namedIn(listOf("a.jpg $name b.jpg"), listOf(name, "c.jpg")))
            assertEquals(emptyList<String>(), unreferenced(listOf(name), listOf("a.jpg $name"), emptyList()))
        }
    }

    /** Имя вложения приходит и из чужого пакета: составленное из двух наших, оно не должно ни подменить их, ни отдать уборке. */
    @Test
    fun `файл с именем из двух чужих не выдаёт себя за них`() {
        val present = listOf("a.jpg", "b.jpg", "a.jpg b.jpg")
        assertEquals(listOf("a.jpg", "b.jpg"), namesOf(listOf("a.jpg b.jpg"), present))
        assertEquals(emptyList<String>(), unreferenced(present, listOf("a.jpg b.jpg"), emptyList()))
    }

    @Test
    fun `пакет синхронизации везёт каждый файл`() {
        val note = note()
        val stored = names.associateWith { bytes(it).size.toLong() }
        val theirs = manifestOf(emptyList(), "их", newSessionKeys().public, emptyList())
        val plan = planSend(listOf(note), theirs, stored)
        assertEquals(names, plan.files.map { it.name })
        assertEquals(emptyList<String>(), plan.lost)

        val pkg = readPackage(packageOf(plan.notes, "мой", plan.files.map { it.name }, ::bytes))!!
        assertTrue(verifyPackage(pkg))
        assertTrue(verifyFiles(pkg.payload.files) { pkg.files[it] })
        names.forEach { assertArrayEquals(it, bytes(it), pkg.files[it]) }
        // Получатель показывает их в своей описи — и второй раз они не едут.
        val have = theirs.copy(entries = listOf(SyncEntry("n", note.contentHash(), 1)), files = namesOf(listOf(note.media), names))
        assertTrue(planSend(listOf(note), have, stored).empty)
    }

    /** 4.0.4 из-за обратной черты в имени отвергал весь пакет: такой файл остаётся и назван, остальное едет. */
    @Test
    fun `прежнему выпуску имя с обратной чертой не шлётся`() {
        val old = json.decodeFromString<SyncManifest>("""{"v":1,"d":"их","k":"","e":[],"f":[],"p":$SYNC_VERSION}""")
        val plan = planSend(listOf(note()), old, names.associateWith { 1L })
        val (slashed, rest) = names.partition { '\\' in it }
        assertEquals(slashed, plan.lost)
        assertEquals(rest, plan.files.map { it.name })
        assertEquals(slashed + rest.take(1), plan.withoutLost { it != rest.first() }.lost)
        assertEquals(rest.map { it.trimEnd() }, planSend(listOf(note(rest)), old, emptyMap()).lost)
    }

    @Test
    fun `копия пространства хранит каждый файл под его именем`() = runBlocking {
        val out = ByteArrayOutputStream()
        val manifest = exportNotes(out, BackupContent(listOf(note()), attachments = names), password = null) { bytes(it).inputStream() }
        assertEquals(emptyList<String>(), manifest.missing)
        assertEquals(names, manifest.files.map { it.name })
        assertTrue(verifyBackup(out.toByteArray().inputStream(), null, manifest))
    }

    @Test
    fun `выгрузка в Markdown читается обратно вместе с файлами`() = runBlocking {
        val out = ByteArrayOutputStream()
        exportMarkdown(out, listOf(note(open)), "Untitled", { bytes(it).inputStream() }) { throw AssertionError("не вошло: $it") }
        val entries = readZip(out.toByteArray())
        val stored = entries.keys.filter { it.startsWith("media/") }.withIndex().associate { (at, path) -> path to "imp-$at.bin" }
        stored.keys.forEach { path -> assertFalse(path, path.removePrefix("media/").any { it in "\\/:*?\"<>|" || it < ' ' }) }

        val read = parseMarkdownFile(entries.getValue("Прежняя.md").decodeToString(), "Прежняя.md") { attachmentFor(stored, "Прежняя.md", it) }!!
        assertEquals(open.size, stored.size)
        assertEquals(stored.values.toList(), read.blocks.map { it.file })
        assertEquals(open.map { bytes(it).decodeToString() }, read.blocks.map { block ->
            entries.getValue(stored.entries.first { it.value == block.file }.key).decodeToString()
        })
    }

    @Test
    fun `правка разметкой оставляет каждое вложение на месте`() {
        val blocks = names.flatMap { name ->
            listOf(BlockType.IMAGE, BlockType.AUDIO, BlockType.FILE).map { Block(type = it, file = name) }
        } + files(names)
        // Одно имя — один блок: разбор узнаёт его по адресу.
        blocks.groupBy { it.type to it.html }.values.forEach { own ->
            assertEquals(own, markdownToNoteBlocks(blocksToMarkdown(own) + "\nещё строка", own).dropLast(1))
        }
        // Прежняя запись простых имён — та же самая: набранный раньше текст узнаётся.
        assertEquals("media/imp-0f8a.m4a", mediaPath("imp-0f8a.m4a"))
    }

    @Test
    fun `имя находится в сыром JSON и повреждённой записи, и её истории`() {
        val record = json.encodeToString(NoteRecord(note(), emptyList(), ""))
        val history = json.encodeToString(listOf(Revision(noteId = "n", title = "", body = files(names).encode(), at = 1, media = "")))
        assertEquals(names, filesIn(files(names).encode()))
        names.forEach { name ->
            listOf(record, history).forEach { raw ->
                assertTrue(name, raw.mentions(name))
                assertEquals(listOf("free.jpg"), spared(listOf(name, "free.jpg"), own = true, added = emptySet(), damaged = listOf("n:1")) { raw })
            }
        }
    }

    @Test
    fun `в печать идёт картинка под своим именем, а имя файла — текстом`() {
        val asked = mutableListOf<String>()
        val html = notesToPrintHtml(listOf(note().copy(body = names.map { Block(type = BlockType.IMAGE, file = it) }.encode())), {}) { asked += it; "data:" }
        assertEquals(names, asked)
        assertEquals(names.size, Regex("<img ").findAll(html).count())
        val audio = notesToPrintHtml(listOf(note().copy(body = names.map { Block(type = BlockType.AUDIO, file = it) }.encode())), {}) { null }
        assertFalse("<b>" in audio)
    }
}
