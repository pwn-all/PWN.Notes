package com.pwnall.note

import com.pwnall.note.ui.TooBigToSeal
import com.pwnall.note.ui.sealedLimit
import com.pwnall.note.ui.sealing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** Правила, по которым вложения переименовываются, считаются занятыми и стираются. */
class MediaRulesTest {

    @Test
    fun `расширение из чужого имени не ломает ни список файлов, ни признак шифра, ни путь`() {
        assertEquals("jpg", mediaExtension("JPG"))
        // Пробел разорвал бы имя в Note.media на два.
        assertEquals("2final", mediaExtension("2 final"))
        // `.enc` на конце значит «зашифрован» — у открытого файла так заканчиваться не должно.
        assertEquals("bin", mediaExtension("enc"))
        assertEquals("bin", mediaExtension("ENC"))
        // Путь из архива: «Папка.v2/картинка» дал бы расширение с разделителем каталогов.
        assertEquals("v2", mediaExtension("v2/картинка"))
        assertEquals("bin", mediaExtension(""))
        assertEquals("svgxml", mediaExtension("svg+xml"))
        assertEquals(10, mediaExtension("abcdefghijklmnop").length)
    }

    @Test
    fun `переименование трогает только переехавшие файлы`() {
        val blocks = listOf(
            Block(type = BlockType.IMAGE, file = "a.jpg"),
            Block(html = "текст"),
            Block(type = BlockType.AUDIO, file = "b.m4a"),
        )
        val renamed = blocks.renamed(mapOf("a.jpg" to "c.jpg.enc"))

        assertEquals(listOf("c.jpg.enc", "", "b.m4a"), renamed.map { it.file })
        assertEquals(blocks.map { it.id }, renamed.map { it.id })
        assertEquals(listOf("a.jpg", "b.m4a"), namesOf(" a.jpg  b.m4a "))
        assertEquals(emptyList<String>(), namesOf(null))
    }

    @Test
    fun `файл занят, пока на него ссылается заметка или версия — любая, своя или чужая`() {
        val candidates = listOf("note.jpg", "history.jpg", "free.jpg", "free.jpg", "")
        val notes = listOf("note.jpg", "")
        val revisions = listOf<String?>("history.jpg other.jpg", "")

        assertEquals(listOf("free.jpg"), unreferenced(candidates, notes, revisions))
    }

    @Test
    fun `пока файлы старой версии неизвестны, зашифрованные файлы не стираются, а открытые — да`() {
        val candidates = listOf("old.jpg.enc", "plain.jpg")

        assertEquals(listOf("plain.jpg"), unreferenced(candidates, emptyList(), listOf(null, "x.jpg")))
        assertEquals(candidates, unreferenced(candidates, emptyList(), listOf("x.jpg")))
    }

    @Test
    fun `уборка не трогает свежие файлы — их ещё не успели записать в заметку`() {
        val now = 10 * MEDIA_GRACE_MS
        val files = mapOf(
            "fresh.jpg" to now - 1_000,
            "old.jpg" to now - MEDIA_GRACE_MS - 1,
            "used.jpg" to 0L,
            "future.jpg" to now + MEDIA_GRACE_MS,
        )

        assertEquals(listOf("old.jpg"), sweepable(files, listOf("used.jpg"), emptyList(), now))
        // Файл, оставленный процессом, который умер до нынешнего запуска, «ещё пишется» быть не может.
        assertEquals(listOf("fresh.jpg", "old.jpg"), sweepable(files, listOf("used.jpg"), emptyList(), now, since = now))
    }

    @Test
    fun `имя с пробелом ищется целиком, а не по кускам`() {
        val spaced = "legacy.03 page 1"

        assertEquals(emptyList<String>(), unreferenced(listOf(spaced), listOf("a.jpg $spaced"), emptyList()))
        assertEquals(listOf(spaced), unreferenced(listOf(spaced), listOf("legacy.03 page"), emptyList()))
    }

    @Test
    fun `имена файлов вынимаются из json блоков кусками, не путаясь с текстом`() {
        val blocks = listOf(
            // Текст, похожий на поле файла: в JSON его кавычки экранированы, и за поле он не сойдёт.
            Block(html = "\"file\":\"подделка.jpg\""),
            Block(type = BlockType.IMAGE, file = "a b.jpg"),
            Block(html = "длинный абзац ".repeat(500)),
            Block(type = BlockType.AUDIO, file = "c.m4a.enc"),
            Block(type = BlockType.FILE, file = "d\"e.bin"),
            Block(type = BlockType.IMAGE, file = "a b.jpg"),
        )
        val json = blocks.encode()

        val read = { from: Int, count: Int -> json.substring(from, minOf(json.length, from + count)) }
        // Куски меньше поля и нахлёст больше куска — имя всё равно целиком попадает хоть в один.
        assertEquals(setOf("a b.jpg", "c.m4a.enc", "d\"e.bin"), filesInJson(json.length, chunk = 7, read = read))
        assertEquals(setOf("a b.jpg", "c.m4a.enc", "d\"e.bin"), filesInJson(json.length, read = read))
        assertEquals(emptySet<String>(), filesInJson(0, read = read))
    }

    /** Файл защищённой заметки шифруется в памяти целиком. Больше предела — отказ с причиной, а не падение. */
    @Test
    fun `вложение, которому не хватит памяти, под ключ заметки не берётся`() {
        val mb = 1024L * 1024
        assertEquals(64 * mb, sealedLimit(192 * mb, sdk = 34))
        // До Android 14 шифр держит ещё и буфер вдвое больше файла.
        assertEquals(32 * mb, sealedLimit(192 * mb, sdk = 33))

        assertEquals("готово", sealing(64 * mb, limit = 64 * mb) { "готово" })
        assertThrows(TooBigToSeal::class.java) { sealing(64 * mb + 1, limit = 64 * mb) { error("за предел не читаем") } }
        // И в пределах куча бывает занята другим.
        assertThrows(TooBigToSeal::class.java) { sealing(1, limit = 64 * mb) { throw OutOfMemoryError() } }
    }
}
