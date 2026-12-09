package com.pwnall.note

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.OffsetMapping
import com.pwnall.note.ui.CodeColors
import com.pwnall.note.ui.CodeHighlight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Ignore
import org.junit.Test
import kotlin.random.Random

/**
 * Подсветка блока кода только красит: текст и смещения курсора в поле остаются прежними,
 * а лексер на любом вводе отдаёт спаны в границах и по порядку. Плюс схема и формула.
 */
@Suppress("DEPRECATION") // Сверяем смещения курсора в действующем BasicTextField.
class CodeHighlightTest {

    private val colors = CodeColors(
        plain = Color.Black,
        keyword = Color.Red,
        type = Color.Blue,
        string = Color.Green,
        comment = Color.Gray,
        number = Color.Magenta,
        meta = Color.Cyan,
    )

    private fun parts(code: String, lang: String, token: Token): List<String> =
        highlight(code, lang).filter { it.token == token }.map { code.substring(it.start, it.end) }

    @Test
    fun `подсветка красит каждую роль своим цветом, не трогая ни текста, ни смещений`() {
        val code = "@Deprecated fun f(s: String) = \"x\" + 42 // c"
        val shown = CodeHighlight("kotlin", colors).filter(AnnotatedString(code))

        assertEquals(code, shown.text.text)
        // Любое другое отображение смещений уронит BasicTextField или сдвинет курсор.
        assertSame(OffsetMapping.Identity, shown.offsetMapping)
        fun at(part: String, color: Color) = Triple(color, code.indexOf(part), code.indexOf(part) + part.length)
        assertEquals(
            listOf(
                at("@Deprecated", Color.Cyan),
                at("fun", Color.Red),
                at("String", Color.Blue),
                at("\"x\"", Color.Green),
                at("42", Color.Magenta),
                at("// c", Color.Gray),
            ),
            shown.text.spanStyles.map { Triple(it.item.color, it.start, it.end) },
        )
    }

    @Test
    fun `без языка текст отдаётся как есть, у незнакомого — без красок`() {
        val source = AnnotatedString("fun main() {}")

        val plain = CodeHighlight("", colors).filter(source)
        assertSame(source, plain.text)
        assertSame(OffsetMapping.Identity, plain.offsetMapping)

        val unknown = CodeHighlight("brainfuck", colors).filter(source)
        assertEquals(source.text, unknown.text.text)
        assertTrue(unknown.text.spanStyles.isEmpty())
        assertSame(OffsetMapping.Identity, unknown.offsetMapping)
    }

    @Test
    fun `на случайном вводе спаны в границах, по порядку и без пересечений во всех языках`() {
        val symbols = "a1_ \n\t\"'`/*#@\$[]{}()\\%-<>:ж".map(Char::toString) + "😀"
        val random = Random(42)
        repeat(3000) {
            val code = buildString { repeat(random.nextInt(81)) { append(symbols.random(random)) } }
            for (lang in LANGS) {
                val spans = highlight(code, lang.key)
                spans.forEach {
                    assertTrue("${lang.key}: $it вне «$code»", it.start >= 0 && it.start < it.end && it.end <= code.length)
                }
                spans.zipWithNext { a, b -> assertTrue("${lang.key}: $a и $b в «$code»", a.end <= b.start) }

                val shown = CodeHighlight(lang.key, colors).filter(AnnotatedString(code))
                assertEquals(code, shown.text.text)
                assertEquals(spans.map { it.start to it.end }, shown.text.spanStyles.map { it.start to it.end })
            }
        }
    }

    @Test
    fun `mermaid - ключевые слова, подписи в кавычках и комментарий с двух процентов`() {
        val code = "graph TD\n%% note\nA[\"it's\"]-->B\nsubgraph one\nend"

        assertEquals(listOf("graph", "subgraph", "end"), parts(code, "mermaid", Token.KEYWORD))
        assertEquals(listOf("%% note"), parts(code, "mermaid", Token.COMMENT))
        assertEquals(listOf("\"it's\""), parts(code, "mermaid", Token.STRING))
    }

    @Test
    fun `math - команда подписью, процент до конца строки комментарием`() {
        val code = "\\frac{a}{b} % c"

        assertEquals(listOf("\\frac"), parts(code, "math", Token.META))
        assertEquals(listOf("% c"), parts(code, "math", Token.COMMENT))
    }

    @Ignore("Баг: ветка подписи шагает только через «\\», и следующий «%» открывает комментарий — Highlight.kt:251")
    @Test
    fun `math - экранированный процент не открывает комментарий`() {
        // В LaTeX \% — это знак процента в тексте, комментарий начинается только со второго %.
        val code = "50\\% of x % c"

        assertEquals(listOf("% c"), parts(code, "math", Token.COMMENT))
    }

    @Ignore("Баг: апостроф времени жизни открывает строку до следующего апострофа — кавычки RUST по умолчанию, Highlight.kt:54")
    @Test
    fun `rust - время жизни не открывает строку, символьный литерал открывает`() {
        val code = "fn f<'a>(x: &'a str) -> char { 'x' }"

        assertEquals(listOf("'x'"), parts(code, "rust", Token.STRING))
        assertTrue("str" in parts(code, "rust", Token.TYPE))
    }

    @Test
    fun `язык ищется по ключу, пустой ключ — без языка`() {
        assertNull(langByKey(""))
        assertEquals("C#", langByKey("csharp")?.label)
        LANGS.forEach { assertSame(it, langByKey(it.key)) }
    }
}
