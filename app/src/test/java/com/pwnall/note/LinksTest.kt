package com.pwnall.note

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LinksTest {
    @Test
    fun `набранному адресу дописывается схема, если её нет`() {
        val typed = mapOf(
            "example.com" to "https://example.com", "www.example.com/a?b=c:d" to "https://www.example.com/a?b=c:d",
            "example.com:8080" to "https://example.com:8080", "пример.рф" to "https://пример.рф",
            "a@example.com" to "mailto:a@example.com", "example.com/@a" to "https://example.com/@a",
        )
        typed.forEach { (address, full) -> assertEquals(full to "т", typedLink(address, "т")) }
        for (ready in listOf("https://a.b", "HTTP://a.b", "mailto:a@b.c", "tel:+7.999", "geo:1.5,2.5", "#глава", "/путь")) {
            assertEquals(ready to "т", typedLink(ready, "т"))
        }
        // Сайт без подписи — сам адрес, а почта и телефон в тексте не нажимаются и подписаны собой.
        assertEquals("https://example.com" to "", typedLink("example.com", ""))
        assertEquals("слово" to "", typedLink("слово", ""))
        assertEquals("mailto:a@example.com" to "a@example.com", typedLink("a@example.com", ""))
        assertEquals("tel:+7999" to "tel:+7999", typedLink("tel:+7999", ""))
    }

    @Test
    fun `адреса сайтов в тексте находятся вместе с местом и без знаков фразы`() {
        assertEquals(listOf("https://a.b/c_(d)" to 4, "www.e.f" to 24), webLinks("см. https://a.b/c_(d)), www.e.f."))
        assertEquals(emptyList<Pair<String, Int>>(), webLinks("a.b mailto:a@b.c"))
    }

    private fun text(html: String) = Block(html = html)

    @Test
    fun `находит ссылки в тексте`() {
        val blocks = listOf(
            text("см. [[Покупки]] и ещё [[План на год]]"),
            text("без ссылок"),
        )
        assertEquals(listOf("Покупки", "План на год"), wikiTargets(blocks))
    }

    @Test
    fun `ссылка под пальцем находится по всей своей длине`() {
        val line = "см. [[Покупки]] дальше"
        assertEquals(LinkTarget("Покупки", external = false), linkAt(line, 4))
        assertEquals(LinkTarget("Покупки", external = false), linkAt(line, 10))
        assertEquals(LinkTarget("Покупки", external = false), linkAt(line, 15))
        assertNull(linkAt(line, 2))
        assertNull(linkAt(line, 18))
    }

    @Test
    fun `внешний адрес отличается от ссылки на заметку`() {
        assertEquals(
            LinkTarget("https://example.com/a", external = true),
            linkAt("тут https://example.com/a, дальше", 10),
        )
        assertEquals(LinkTarget("www.example.com", external = true), linkAt("www.example.com", 0))
    }

    @Test
    fun `обычный текст ссылкой не считается`() {
        assertNull(linkAt("просто слова 3.14", 5))
        assertNull(linkAt("пусто", -1))
    }

    @Test
    fun `повторы схлопываются, порядок сохраняется`() {
        val blocks = listOf(text("[[Б]] [[А]] [[Б]]"))
        assertEquals(listOf("Б", "А"), wikiTargets(blocks))
    }

    @Test
    fun `ссылки внутри вложений не ищутся`() {
        val blocks = listOf(Block(type = BlockType.IMAGE, file = "x.jpg", html = "[[Не ссылка]]"))
        assertTrue(wikiTargets(blocks).isEmpty())
    }

    @Test
    fun `экранированные теги не мешают разбору`() {
        val blocks = listOf(text("<b>жирный</b> [[Цель]]"))
        assertEquals(listOf("Цель"), wikiTargets(blocks))
    }

    @Test
    fun `незакрытая скобка ссылкой не считается`() {
        assertTrue(wikiTargets(listOf(text("[[висит"))).isEmpty())
    }

    @Test
    fun `заголовок разрешается без учёта регистра`() {
        val titles = listOf(NoteTitle("1", "Покупки"), NoteTitle("2", "Отпуск"))
        val links = resolveLinks("9", listOf("покупки", "ОТПУСК"), titleIndex(titles))
        assertEquals(listOf(NoteLink("9", "1"), NoteLink("9", "2")), links)
    }

    @Test
    fun `ссылка на несуществующий заголовок связью не становится`() {
        val links = resolveLinks("9", listOf("Нет такой"), titleIndex(listOf(NoteTitle("1", "Есть"))))
        assertTrue(links.isEmpty())
    }

    @Test
    fun `ссылка на себя игнорируется`() {
        val links = resolveLinks("1", listOf("Сам"), titleIndex(listOf(NoteTitle("1", "Сам"))))
        assertTrue(links.isEmpty())
    }

    @Test
    fun `при одинаковых заголовках побеждает первый`() {
        val titles = listOf(NoteTitle("1", "Дубль"), NoteTitle("2", "Дубль"))
        assertEquals(listOf(NoteLink("9", "1")), resolveLinks("9", listOf("Дубль"), titleIndex(titles)))
    }

    @Test
    fun `раскладка графа детерминированна`() {
        val notes = (1..12).map { NoteTitle("$it", "Заметка $it") }
        val links = listOf(NoteLink("1", "2"), NoteLink("2", "3"), NoteLink("3", "1"), NoteLink("4", "5"))
        val a = layoutGraph(notes, links)
        val b = layoutGraph(notes, links)
        assertEquals(a.nodes, b.nodes)
        assertEquals(a.edges, b.edges)
    }

    @Test
    fun `устаревшая раскладка обрывается на полпути`() {
        val notes = (1..12).map { NoteTitle("$it", "N$it") }
        var steps = 0
        val stopped = runCatching { layoutGraph(notes, emptyList()) { check(++steps < 3) } }

        assertTrue(stopped.isFailure)
        assertEquals(3, steps)
    }

    @Test
    fun `узлы остаются на холсте`() {
        val notes = (1..40).map { NoteTitle("$it", "N$it") }
        val links = (1..39).map { NoteLink("$it", "${it + 1}") }
        layoutGraph(notes, links).nodes.forEach {
            assertTrue("x=${it.x}", it.x in 0f..1f)
            assertTrue("y=${it.y}", it.y in 0f..1f)
        }
    }

    @Test
    fun `степень узла считает обе стороны связи`() {
        val notes = listOf(NoteTitle("1", "A"), NoteTitle("2", "B"), NoteTitle("3", "C"))
        val graph = layoutGraph(notes, listOf(NoteLink("1", "2"), NoteLink("1", "3")))
        assertEquals(2, graph.nodes.first { it.id == "1" }.degree)
        assertEquals(1, graph.nodes.first { it.id == "2" }.degree)
    }

    @Test
    fun `связи на удалённые заметки в граф не попадают`() {
        val graph = layoutGraph(listOf(NoteTitle("1", "A")), listOf(NoteLink("1", "нет")))
        assertTrue(graph.edges.isEmpty())
        assertEquals(1, graph.nodes.size)
    }

    @Test
    fun `пустой граф не падает`() {
        val graph = layoutGraph(emptyList(), listOf(NoteLink("1", "2")))
        assertTrue(graph.nodes.isEmpty())
        assertTrue(graph.edges.isEmpty())
    }

    @Test
    fun `связанные узлы ближе друг к другу, чем несвязанные`() {
        val notes = (1..8).map { NoteTitle("$it", "N$it") }
        // Два плотных треугольника, между собой не связанных.
        val links = listOf(
            NoteLink("1", "2"), NoteLink("2", "3"), NoteLink("3", "1"),
            NoteLink("6", "7"), NoteLink("7", "8"), NoteLink("8", "6"),
        )
        val nodes = layoutGraph(notes, links).nodes.associateBy { it.id }
        fun dist(a: String, b: String): Float {
            val p = nodes.getValue(a)
            val q = nodes.getValue(b)
            return kotlin.math.hypot(p.x - q.x, p.y - q.y)
        }
        val inside = (dist("1", "2") + dist("2", "3") + dist("3", "1")) / 3
        val across = (dist("1", "6") + dist("2", "7") + dist("3", "8")) / 3
        assertTrue("внутри $inside, между $across", inside < across)
    }

    @Test
    fun `угловые скобки в заголовке не ломают разбор`() {
        val html = escapeHtmlText("см. [[Список <дел>]]")
        assertEquals(listOf("Список <дел>"), wikiTargets(listOf(Block(html = html))))
    }

    @Test
    fun `выбранная руками связь идёт в граф наравне со ссылкой в тексте`() {
        val notes = listOf(
            Note(id = "1", nextId = "2"),
            Note(id = "2", prevId = "1"),
            Note(id = "3"),
        )
        val wiki = listOf(NoteLink("3", "1"))

        assertEquals(
            listOf(NoteLink("3", "1"), NoteLink("1", "2"), NoteLink("2", "1")),
            allLinks(notes, wiki),
        )
    }

    @Test
    fun `связь на исчезнувшую заметку в граф не идёт`() {
        val notes = listOf(Note(id = "1", nextId = "нет такой"), Note(id = "2", prevId = "2"))

        assertEquals(emptyList<NoteLink>(), allLinks(notes, emptyList()))
    }
}
