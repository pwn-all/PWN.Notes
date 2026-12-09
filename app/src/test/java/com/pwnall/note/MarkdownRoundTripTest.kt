package com.pwnall.note

import com.pwnall.note.ui.newTableRows
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Ignore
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
    @Ignore("Баг: `|` в ячейке не экранируется при выгрузке и режет ячейку при разборе — Markdown.kt:119, Import.kt:518")
    fun `вертикальная черта в ячейке не делит её на две`() {
        val rows = listOf(listOf("a|b", "c"), listOf("1", "2"))
        assertEquals(listOf(BlockType.TABLE to rows), tableRoundTrip(rows))
    }

    @Test
    @Ignore("Баг: строка данных из одних `-` принимается за разделитель и пропадает — Import.kt:520")
    fun `строка из одних дефисов остаётся строкой данных`() {
        val rows = listOf(listOf("Имя", "Возраст"), listOf("-", "-"), listOf("Боб", "3"))
        assertEquals(listOf(BlockType.TABLE to rows), tableRoundTrip(rows))
    }

    @Test
    @Ignore("Баг: перевод строки в ячейке пишется как есть, и строка таблицы становится текстом — Markdown.kt:119, Import.kt:513")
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
    @Ignore("Баг: ограда всегда из трёх кавычек, и ``` внутри кода закрывает блок — Markdown.kt:114, Import.kt:501")
    fun `строка из трёх обратных кавычек внутри кода не рвёт блок`() {
        val code = "README:\n```\nnpm i\n```"
        assertEquals(listOf(Triple(BlockType.CODE, "", code)), codeRoundTrip(code))
    }

    // ------------------------------------------------------------------ строки текста

    @Test
    @Ignore("Баг: хвостовой пробел пустого пункта обрезается, а метке нужен \\s+ после неё — Import.kt:493, Import.kt:538")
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
    @Ignore("Баг: метка в начале строки текста не экранируется при выгрузке — Markdown.kt:137")
    fun `текст, похожий на метку строки, остаётся текстом`() {
        val blocks = listOf("- не список", "1. не нумерация", "# не заголовок", "&gt; не цитата", "- [ ] не галочка")
            .map { Block(html = it) }
        assertEquals(blocks.sansIds(), viaMarkdown(blocks).sansIds())
    }

    @Test
    @Ignore("Баг: знаки разметки и `<u>` из текста не экранируются при выгрузке, `* b *` читается курсивом — Markdown.kt:68, Import.kt:463")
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
    @Ignore("Баг: знак, снятый обратной чертой, при выгрузке не экранируется заново — Markdown.kt:68")
    fun `разметка устаканивается после первого разбора`() {
        val atoms = listOf("a", "б", "5", " ", "*", "_", "\\", ">", "[", "]", "(", ")", "-", "#", "`", "~", "=", "^", "&", "<", ".")
        val random = Random(7)
        val unstable = (1..5000).asSequence()
            .map { List(1 + random.nextInt(10)) { atoms.random(random) }.joinToString("") }
            .firstOrNull { normalise(normalise(it)) != normalise(it) }
        assertNull(unstable?.let { "«$it» → «${normalise(it)}» → «${normalise(normalise(it))}»" })
    }

    private fun normalise(markdown: String) = blocksToMarkdown(markdownToBlocks(markdown))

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
    @Ignore("Баг: координаты форматируются по языку устройства, geo:55,75000,37,61000 — Markdown.kt:133")
    fun `точка на карте пишется через точку при любом языке`() {
        val md = listOf("ru-RU", "fa-IR").map {
            Locale.setDefault(Locale.forLanguageTag(it))
            blocksToMarkdown(listOf(Block(type = BlockType.LOCATION, latitude = 55.75, longitude = 37.61)))
        }
        assertEquals(List(2) { "[55.75000, 37.61000](geo:55.75000,37.61000)\n" }, md)
    }

    @Test
    @Ignore("Баг: ключ точки на карте зависит от языка устройства — Markdown.kt:133, Markdown.kt:325")
    fun `точка на карте находит свой блок после смены языка`() {
        val place = Block(type = BlockType.LOCATION, latitude = 55.75, longitude = 37.61)
        Locale.setDefault(Locale.forLanguageTag("ru-RU"))
        val md = blocksToMarkdown(listOf(place))
        Locale.setDefault(Locale.US)
        assertSame(place, markdownToNoteBlocks(md, listOf(place)).single())
    }

    // ------------------------------------------------------------------ генератор заметок

    private fun Random.line(): String =
        List(1 + nextInt(4)) { STYLES.random(this)(escapeHtmlText(WORDS.random(this))) }.joinToString(" ")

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
