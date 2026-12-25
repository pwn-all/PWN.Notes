package com.pwnall.note

import com.pwnall.note.ui.newTableRows
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import java.util.Locale
import kotlin.random.Random

/**
 * Круг «блоки → Markdown → блоки», который заметка проходит при каждой правке в режиме разметки
 * и при выгрузке в .md: текст, типы строк, таблицы, код и точки на карте обязаны вернуться теми же.
 */
class MarkdownRoundTripTest {

    private val locale = Locale.getDefault()

    @After
    fun restoreLocale() = Locale.setDefault(locale)

    /** Правка в режиме разметки: заметка уходит в текст и тут же разбирается обратно. */
    private fun viaMarkdown(blocks: List<Block>) = markdownToNoteBlocks(blocksToMarkdown(blocks), blocks)

    private fun List<Block>.sansIds() = map { it.copy(id = "") }

    private fun tableRoundTrip(rows: List<List<String>>) =
        markdownToBlocks(blocksToMarkdown(listOf(Block(type = BlockType.TABLE, rows = rows))))
            .map { it.type to it.rows }

    private fun codeRoundTrip(code: String, lang: String = "") =
        markdownToBlocks(blocksToMarkdown(listOf(Block(type = BlockType.CODE, lang = lang, html = escapeHtmlText(code)))))
            .map { Triple(it.type, it.lang, it.html.htmlToPlainText()) }

    // ------------------------------------------------------------------ таблицы

    @Test
    fun `пустая таблица и ячейки со знаками разметки возвращаются как есть`() {
        assertEquals(listOf(BlockType.TABLE to newTableRows()), tableRoundTrip(newTableRows()))
        val raw = listOf(listOf("**b**", "a&b"), listOf("<i>", "`x`"))
        assertEquals(listOf(BlockType.TABLE to raw), tableRoundTrip(raw))
    }

    @Test
    fun `вертикальная черта в ячейке не делит её на две`() {
        val rows = listOf(listOf("a|b", "c"), listOf("1", "2"))
        assertEquals(listOf(BlockType.TABLE to rows), tableRoundTrip(rows))
    }

    @Test
    fun `строка из одних дефисов остаётся строкой данных`() {
        val rows = listOf(listOf("Имя", "Возраст"), listOf("-", "-"), listOf("Боб", "3"))
        assertEquals(listOf(BlockType.TABLE to rows), tableRoundTrip(rows))
    }

    @Test
    fun `перевод строки в ячейке не разваливает таблицу`() {
        val rows = listOf(listOf("a\nb", "c"), listOf("1", "2"))
        assertEquals(listOf(BlockType.TABLE to rows), tableRoundTrip(rows))
    }

    // ------------------------------------------------------------------ код

    @Test
    fun `текст кода проходит через хранение без изменений`() {
        val samples = listOf(
            "", "a < b && c > d", "&amp;", "&lt;b&gt;", "<b>x</b>", "&#60;", "&#x3C;", "&nbsp;", "&quot;",
            "  indent\n\ttab\n\n", "😀", "a\r\nb", "a\\b",
        )
        assertEquals(samples, samples.map { escapeHtmlText(it).htmlToPlainText() })
        // Сущности внутри сущностей: декодер не имеет права раскрыть их дважды.
        val tokens = listOf("&", "<", ">", "amp;", "lt;", "gt;", "#60;", "#x3C;", "nbsp;", "quot;", "&amp;", "&lt;", "a", "\n")
        val random = Random(1)
        val broken = List(2000) { List(1 + random.nextInt(8)) { tokens.random(random) }.joinToString("") }
            .firstOrNull { escapeHtmlText(it).htmlToPlainText() != it }
        assertNull(broken)
    }

    @Test
    fun `код с пустыми строками, отступами и знаками разметки возвращается как есть`() {
        listOf(
            "fun a() {\n\n    return 1\n}" to "kotlin",
            "**не жирный** `x` [a](b) <u>u</u> &amp;" to "",
            "\n\tx = 1  \n" to "python",
        ).forEach { (code, lang) ->
            assertEquals(listOf(Triple(BlockType.CODE, lang, code)), codeRoundTrip(code, lang))
        }
    }

    @Test
    fun `строка из трёх обратных кавычек внутри кода не рвёт блок`() {
        val code = "README:\n```\nnpm i\n```"
        assertEquals(listOf(Triple(BlockType.CODE, "", code)), codeRoundTrip(code))
    }

    // ------------------------------------------------------------------ строки текста

    @Test
    fun `пустые пункты и пустой заголовок не меняют тип после правки разметкой`() {
        val blocks = listOf(
            Block(type = BlockType.CHECK),
            Block(type = BlockType.BULLET, html = "a"),
            Block(type = BlockType.BULLET),
            Block(type = BlockType.NUMBER),
            Block(type = BlockType.HEAD, level = 2),
            Block(html = "x"),
        )
        assertEquals(blocks.sansIds(), viaMarkdown(blocks).sansIds())
    }

    @Test
    fun `текст, похожий на метку строки, остаётся текстом`() {
        val blocks = listOf("- не список", "1. не нумерация", "# не заголовок", "&gt; не цитата", "- [ ] не галочка")
            .map { Block(html = it) }
        assertEquals(blocks.sansIds(), viaMarkdown(blocks).sansIds())
    }

    @Test
    fun `звёздочки и теги, набранные буквами, оформлением не становятся`() {
        val blocks = listOf("a * b * c", "*не курсив*", "**не жирный**", "a &lt;u&gt;b&lt;/u&gt; c")
            .map { Block(html = it) }
        assertEquals(blocks.sansIds(), viaMarkdown(blocks).sansIds())
    }

    @Test
    fun `случайная заметка из простых слов проходит круг через разметку без потерь`() {
        val random = Random(42)
        repeat(1000) {
            val blocks = List(1 + random.nextInt(8)) { random.block() }
            assertEquals(blocksToMarkdown(blocks), blocks.sansIds(), viaMarkdown(blocks).sansIds())
        }
    }

    @Test
    fun `разметка устаканивается после первого разбора`() {
        val atoms = listOf("a", "б", "5", " ", "*", "_", "\\", ">", "[", "]", "(", ")", "-", "#", "`", "~", "=", "^", "&", "<", ".")
        val random = Random(7)
        val unstable = (1..5000).asSequence()
            .map { List(1 + random.nextInt(10)) { atoms.random(random) }.joinToString("") }
            .firstOrNull { normalise(normalise(it)) != normalise(it) }
        assertNull(unstable?.let { "«$it» → «${normalise(it)}» → «${normalise(normalise(it))}»" })
    }

    private fun normalise(markdown: String) = blocksToMarkdown(markdownToBlocks(markdown))

    @Test
    fun `строки и знаки, у которых в разметке своё значение, остаются текстом`() {
        // Определение ссылки, черта, ограда, строка таблицы, галочка внутри пункта, сноски и ссылки между заметками.
        val texts = listOf("[PIN]: 1234", "см. [PIN]", "---", "***", "```", "```js {1,2}", "~~~", "~~~~ слово", "  ~~~", "~~~x~~~", "| a |", "a|b", "2 * 3 * 4", "\\*", "&lt;https://a.b&gt;", "[[Имя]] *и*")
        val blocks = texts.map { Block(html = it) } + Block(type = BlockType.BULLET, html = "[ ] не галочка")
        assertEquals(blocks.sansIds(), viaMarkdown(blocks).sansIds())
        // Черта ставится только там, где без неё текст изменился бы.
        assertEquals("a|b, 2 * 3 * 4, snake_case, C:\\dir [1]", inlineToMarkdown("a|b, 2 * 3 * 4, snake_case, C:\\dir [1]"))
        assertEquals("[[Имя]] \\*и\\*", inlineToMarkdown("[[Имя]] *и*"))
    }

    @Test
    fun `оформление с пробелом на краю, встык и посреди слова не оставляет звёздочек в тексте`() {
        val cases = listOf(
            "<i>слово </i>дальше" to "<i>слово</i> дальше",
            "<b>hi</b><b> </b><b>there</b>" to "<b>hi there</b>",
            "<b>раз <i>два</i></b>" to "<b>раз <i>два</i></b>",
            "<b>незакрытый" to "<b>незакрытый</b>",
            "<sup>два слова</sup>" to "<sup>два</sup> <sup>слова</sup>",
            "<tt>a`b\\</tt>" to "<tt>a`b\\</tt>",
            """<a href="https://a.b/M_(p)">[1]</a>""" to """<a href="https://a.b/M_(p)">[1]</a>""",
            // Курсив посреди слова разметка не читает: текст остаётся целым, а курсив снимается.
            "<i>сло</i>во" to "слово",
        )
        assertEquals(cases.map { it.second }, cases.map { inlineToHtml(inlineToMarkdown(it.first)) })
    }

    @Test
    fun `случайный текст с любым оформлением не теряет и не приобретает знаков`() {
        val random = Random(11)
        val types = listOf(BlockType.TEXT, BlockType.HEAD, BlockType.BULLET, BlockType.NUMBER, BlockType.CHECK, BlockType.QUOTE)
        fun text(html: String) = html.htmlToPlainText().replace(Regex("\\s+"), " ").trim()
        repeat(20_000) {
            val block = Block(type = types.random(random), html = random.nasty(0))
            if (text(block.html).isEmpty()) return@repeat
            val back = markdownToBlocks(blocksToMarkdown(listOf(block)))
            assertEquals(block.html, listOf(block.type to text(block.html)), back.map { it.type to text(it.html) })
        }
    }

    @Test
    fun `набранный буквами html возвращается из своего файла буквами`() {
        val random = Random(15)
        val atoms = listOf(
            "&nbsp;", "&amp;", "&#42;", "&lt;", "&gt;", "br", "&lt;br&gt;", "&foo;", "&", ";", "<br>", "<br/>", "<img src=\"a.png\">", "<a href='b.pdf'>", "</a>", "<", ">",
            "\\", "|", "`", "*", " ", "а", "https://e.org/?a=1&amp;b=2", "[", "](", ")", "\uE0200\uE021",
        )
        fun text(from: String) = from.replace(Regex("\\s+"), " ").trim()
        repeat(20_000) {
            val typed = List(1 + random.nextInt(6)) { atoms.random(random) }.joinToString("")
            if (typed.isBlank()) return@repeat
            val note = listOf(Block(html = escapeHtmlText(typed)), Block(type = BlockType.TABLE, rows = listOf(listOf(typed, "x"))))
            val back = importedMarkdown(noteToMarkdown(Note(title = typed), note)) { ref -> "imp-1.png".takeIf { ref == "a.png" || ref == "b.pdf" } }
            assertEquals(typed, listOf(BlockType.HEAD, BlockType.TEXT, BlockType.TABLE), back.map { it.type })
            assertEquals(listOf(text(typed), text(typed)), back.take(2).map { text(it.html.htmlToPlainText()) })
            assertEquals(text(typed), text(back.last().rows.single().first()))
        }
    }

    @Test
    fun `заголовок заметки и расшифровка записи проходят круг как есть`() {
        val file = markdownToBlocks(noteToMarkdown(Note(title = "Итог *5* и `x`"), listOf(Block(html = "тело"))))
        assertEquals("Итог *5* и `x`", file.first().html.htmlToPlainText())
        val audio = listOf(Block(type = BlockType.AUDIO, file = "a.m4a", transcript = "- раз *два*\nтри"), Block(html = "x"))
        assertEquals(audio.sansIds(), viaMarkdown(audio).sansIds())
    }

    // ------------------------------------------------------------------ точка на карте

    @Test
    fun `точка на карте возвращается своим блоком при любом языке`() {
        // Проверка на случай, если язык уберут только из выгрузки, а ключ поиска оставят по языку.
        val place = Block(type = BlockType.LOCATION, latitude = 55.75, longitude = 37.61)
        for (tag in listOf("en-US", "ru-RU", "fa-IR")) {
            Locale.setDefault(Locale.forLanguageTag(tag))
            assertSame(tag, place, viaMarkdown(listOf(place)).single())
        }
    }

    @Test
    fun `точка на карте пишется через точку при любом языке`() {
        val md = listOf("ru-RU", "fa-IR").map {
            Locale.setDefault(Locale.forLanguageTag(it))
            blocksToMarkdown(listOf(Block(type = BlockType.LOCATION, latitude = 55.75, longitude = 37.61)))
        }
        assertEquals(List(2) { "[55.75000, 37.61000](geo:55.75000,37.61000)\n" }, md)
    }

    @Test
    fun `точка на карте находит свой блок после смены языка`() {
        val place = Block(type = BlockType.LOCATION, latitude = 55.75, longitude = 37.61)
        Locale.setDefault(Locale.forLanguageTag("ru-RU"))
        val md = blocksToMarkdown(listOf(place))
        Locale.setDefault(Locale.US)
        assertSame(place, markdownToNoteBlocks(md, listOf(place)).single())
    }

    @Test
    fun `текст перед ссылкой на точку не пропадает вместе с ней`() {
        val place = Block(type = BlockType.LOCATION, latitude = 55.75, longitude = 37.61)
        val md = "встреча [55.75000, 37.61000](geo:55.75000,37.61000)"
        val (text, kept) = markdownToNoteBlocks(md, listOf(place))
        assertEquals("встреча", text.html)
        assertSame(place, kept)
        // Точки в заметке нет — это просто текст.
        assertEquals(md, markdownToNoteBlocks(md, emptyList()).single().html)
    }

    // ------------------------------------------------------------------ генератор заметок

    private fun Random.line(): String =
        List(1 + nextInt(4)) { STYLES.random(this)(escapeHtmlText(WORDS.random(this))) }.joinToString(" ")

    /** Вложенное как попало оформление вокруг знаков, которые разметка понимает. */
    private fun Random.nasty(depth: Int): String = List(1 + nextInt(4)) {
        if (depth > 2 || nextInt(3) > 0) return@List escapeHtmlText(List(1 + nextInt(3)) { NASTY.random(this) }.joinToString(""))
        val inner = nasty(depth + 1)
        when (val tag = listOf("b", "i", "s", "u", "tt", "sup", "sub", "mark", "a").random(this)) {
            "mark" -> highlightHtml(inner)
            "a" -> if (inner.htmlToPlainText().isBlank()) inner else "<a href=\"https://w.org/M_(p)?a=1&amp;b=*c*\">$inner</a>"
            else -> "<$tag>$inner</$tag>"
        }
    }.joinToString("")

    private fun Random.block(): Block = when (nextInt(8)) {
        0 -> Block(html = line())
        1 -> Block(type = BlockType.HEAD, level = 1 + nextInt(6), html = line())
        2 -> Block(type = BlockType.BULLET, html = line())
        3 -> Block(type = BlockType.NUMBER, html = line())
        4 -> Block(type = BlockType.CHECK, html = line(), done = nextBoolean())
        5 -> Block(type = BlockType.QUOTE, html = line())
        6 -> Block(
            type = BlockType.CODE,
            lang = listOf("", "kotlin", "python", "rust").random(this),
            html = escapeHtmlText(List(nextInt(4)) { CODE_LINES.random(this) }.joinToString("\n")),
        )
        else -> {
            val width = 1 + nextInt(3)
            Block(type = BlockType.TABLE, rows = List(1 + nextInt(3)) { List(width) { WORDS.random(this) } })
        }
    }

    private companion object {
        /** Слова без знаков, которые разметка понимает сама: их круг обязан вернуть буква в букву. */
        val WORDS = listOf(
            "мама", "рама", "Lorem", "ipsum", "x2", "3,14", "a&b", "1<2", "3>2", "да!", "(скобки)",
            "\"кавычки\"", "😀", "a-b", "e=mc", "x.y", "день_ночь",
        )

        val NASTY = listOf(
            "a", "б", "5", " ", "  ", "*", "**", "_", "\\", "\\*", ">", "[", "]", "(", ")", "-", "#", "`", "``", "~", "~~",
            "=", "==", "^", "&", "<", ".", "!", "<u>", "</u>", "https://a.b/_x_(y)", "[[Z]]", "[^1]", "|", "слово", "1.",
            "- ", "# ", "---", "\u00A0", "\"",
        )

        /** Оформление слова так, как его пишет редактор. */
        val STYLES: List<(String) -> String> = listOf(
            { it }, { "<b>$it</b>" }, { "<i>$it</i>" }, { "<u>$it</u>" }, { "<s>$it</s>" }, ::highlightHtml,
            { "<sup>$it</sup>" }, { "<sub>$it</sub>" }, { "<tt>$it</tt>" },
            { "<a href=\"https://example.com/a/b\">$it</a>" },
        )

        val CODE_LINES = listOf(
            "fun a() {", "    return 1 * 2", "}", "", "  ", "\tif (a < b && c > d) x = \"*_~\"", "# не заголовок",
            "- не список", "| не | таблица |",
        )
    }
}
