package com.pwnall.note

import com.pwnall.note.ui.folderTree
import com.pwnall.note.ui.visibleFolders
import com.pwnall.note.ui.monthDays
import com.pwnall.note.ui.startOfDay
import com.pwnall.note.ui.startOfMonth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FilterTest {

    private fun note(
        title: String = "",
        plain: String = "",
        folderId: String = "",
        archived: Boolean = false,
        favorite: Boolean = false,
        template: Boolean = false,
        media: String = "",
        blocks: List<Block> = emptyList(),
        tag: String = "",
        updatedAt: Long = 1_000,
    ) = Note(
        title = title,
        plain = plain,
        preview = plain.take(400),
        folderId = folderId,
        archived = archived,
        favorite = favorite,
        template = template,
        media = media,
        tag = tag,
        updatedAt = updatedAt,
        body = blocks.encode(),
    )

    @Test
    fun `меток у заметки несколько, и фильтр ловит любую`() {
        assertEquals(listOf("дом", "дела"), "дом, дела".toTagList())
        // Пустые, повторы и лишние пробелы в поле не живут.
        assertEquals("дом, дела", listOf(" дом ", "дом", "", "дела").toTagField())

        val note = note(tag = "дом, дела")
        assertEquals(listOf("дом", "дела"), note.tags)
        assertTrue(filterNotes(listOf(note), "", Filter(tag = "дела")).isNotEmpty())
        assertTrue(filterNotes(listOf(note), "", Filter(tag = "ДОМ")).isNotEmpty())
        assertTrue(filterNotes(listOf(note), "", Filter(tag = "работа")).isEmpty())
        // Старая единственная метка читается как была.
        assertEquals(listOf("работа"), note(tag = "работа").tags)
    }

    @Test
    fun `поиск идёт по всему тексту, а не по превью`() {
        val long = "начало " + "x".repeat(900) + " игла"
        val all = listOf(note(title = "Заметка", plain = long))
        assertEquals(1, filterNotes(all, "игла").size)
    }

    @Test
    fun `шаблоны в обычный список не попадают`() {
        val all = listOf(note(title = "Шаблон", template = true), note(title = "Обычная"))
        assertEquals(listOf("Обычная"), filterNotes(all, "").map { it.title })
    }

    @Test
    fun `архив показывается только по запросу`() {
        val all = listOf(note(title = "В архиве", archived = true), note(title = "Живая"))
        assertEquals(listOf("Живая"), filterNotes(all, "").map { it.title })
        assertEquals(
            listOf("В архиве"),
            filterNotes(all, "", Filter(archived = true)).map { it.title },
        )
    }

    @Test
    fun `избранное отбирается отдельно`() {
        val all = listOf(note(title = "Звезда", favorite = true), note(title = "Обычная"))
        assertEquals(listOf("Звезда"), filterNotes(all, "", Filter(favorite = true)).map { it.title })
    }

    @Test
    fun `папка отбирает только своё`() {
        val all = listOf(note(title = "В папке", folderId = "f1"), note(title = "В корне"))
        assertEquals(listOf("В папке"), filterNotes(all, "", Filter(folderId = "f1")).map { it.title })
        assertEquals(listOf("В корне"), filterNotes(all, "", Filter(folderId = "")).map { it.title })
    }

    @Test
    fun `фильтр по вложениям смотрит на колонку media`() {
        val all = listOf(note(title = "С файлом", media = "a.jpg"), note(title = "Без"))
        assertEquals(
            listOf("С файлом"),
            filterNotes(all, "", Filter(hasAttachment = true)).map { it.title },
        )
    }

    @Test
    fun `фильтр по коду разбирает тело заметки`() {
        val withCode = note(title = "С кодом", blocks = listOf(Block(type = BlockType.CODE, html = "x")))
        val withTable = note(title = "С таблицей", blocks = listOf(Block(type = BlockType.TABLE, rows = listOf(listOf("a")))))
        val all = listOf(withCode, withTable, note(title = "Обычная"))
        assertEquals(listOf("С кодом"), filterNotes(all, "", Filter(hasCode = true)).map { it.title })
        assertEquals(listOf("С таблицей"), filterNotes(all, "", Filter(hasTable = true)).map { it.title })
    }

    @Test
    fun `защищённая заметка под фильтр по содержимому не попадает`() {
        val secret = note(title = "Секрет").copy(encrypted = true, body = "шифротекст")
        assertTrue(filterNotes(listOf(secret), "", Filter(hasCode = true)).isEmpty())
    }

    @Test
    fun `границы дат отсекают по времени правки`() {
        val all = listOf(note(title = "Старая", updatedAt = 100), note(title = "Свежая", updatedAt = 5_000))
        assertEquals(listOf("Свежая"), filterNotes(all, "", Filter(from = 1_000)).map { it.title })
        assertEquals(listOf("Старая"), filterNotes(all, "", Filter(to = 1_000)).map { it.title })
    }

    @Test
    fun `метка сравнивается без учёта регистра`() {
        val all = listOf(note(title = "С меткой", tag = "Дом"))
        assertEquals(1, filterNotes(all, "", Filter(tag = "дом")).size)
    }

    @Test
    fun `пустой фильтр считается неактивным`() {
        assertFalse(Filter().active)
        assertTrue(Filter(favorite = true).active)
        assertTrue(Filter(folderId = "").active)
    }

    @Test
    fun `весь текст блоков собирается для поиска`() {
        val blocks = listOf(
            Block(html = "<b>жирный</b> текст"),
            Block(type = BlockType.TABLE, rows = listOf(listOf("ячейка", "вторая"))),
            Block(type = BlockType.AUDIO, file = "voice.m4a", transcript = "голосовая расшифровка"),
            Block(type = BlockType.IMAGE, file = "a.jpg"),
        )
        assertEquals("жирный текст ячейка вторая голосовая расшифровка", plainOf(blocks))
    }

    // ------------------------------------------------------------------ дерево папок

    @Test
    fun `дерево папок собирается по глубине`() {
        val root = Folder(id = "1", name = "Работа")
        val child = Folder(id = "2", name = "Проекты", parentId = "1")
        val grand = Folder(id = "3", name = "Архив", parentId = "2")
        val other = Folder(id = "4", name = "Дом")
        val tree = folderTree(listOf(grand, other, child, root))
        assertEquals(listOf("Дом" to 0, "Работа" to 0, "Проекты" to 1, "Архив" to 2), tree.map { it.first.name to it.second })
    }

    @Test
    fun `глубина не роняет дерево папок`() {
        val chain = List(100_000) { Folder(id = "$it", name = "п", parentId = if (it == 0) "" else "${it - 1}") }
        assertEquals(chain.indices.toList(), folderTree(chain.shuffled(kotlin.random.Random(1))).map { it.second })
    }

    @Test
    fun `свёрнутая папка прячет только то, что глубже неё`() {
        val work = Folder(id = "1", name = "Работа")
        val projects = Folder(id = "2", name = "Проекты", parentId = "1")
        val archive = Folder(id = "3", name = "Архив", parentId = "2")
        val notes = Folder(id = "5", name = "Заметки", parentId = "1")
        val home = Folder(id = "4", name = "Дом")
        val tree = folderTree(listOf(work, projects, archive, notes, home))
        fun names(open: Set<String>) = visibleFolders(tree, open).map { it.first.name }

        assertEquals(listOf("Дом", "Работа"), names(emptySet()))
        assertEquals(listOf("Дом", "Работа", "Заметки", "Проекты"), names(setOf("1")))
        assertEquals(listOf("Дом", "Работа", "Заметки", "Проекты", "Архив"), names(setOf("1", "2")))
        // Раскрытая внутри свёрнутой всё равно не видна: родитель закрыт.
        assertEquals(listOf("Дом", "Работа"), names(setOf("2")))
    }

    @Test
    fun `подпапка потерянного родителя стоит на верхнем уровне вместе со своими`() {
        val home = Folder(id = "1", name = "Дом")
        val orphan = Folder(id = "9", name = "Сирота", parentId = "нет")
        val inner = Folder(id = "10", name = "Внутри", parentId = "9")
        assertEquals(listOf(home to 0, orphan to 0, inner to 1), folderTree(listOf(inner, orphan, home)))
    }

    // ------------------------------------------------------------------ календарь

    @Test
    fun `сетка месяца это шесть полных недель`() {
        val days = monthDays(startOfMonth(System.currentTimeMillis()))
        assertEquals(42, days.size)
        assertTrue(days.any { it.inMonth })
        // Дни идут подряд, без пропусков и повторов.
        days.zipWithNext { a, b -> assertTrue(b.start > a.start) }
    }

    @Test
    fun `начало суток отбрасывает время`() {
        val noon = startOfDay(System.currentTimeMillis())
        assertEquals(noon, startOfDay(noon + 5 * 60 * 60 * 1000))
    }
}
