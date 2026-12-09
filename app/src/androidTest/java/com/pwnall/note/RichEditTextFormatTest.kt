package com.pwnall.note

import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.ImageSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.URLSpan
import android.text.style.UnderlineSpan
import android.view.ActionMode
import android.view.ContextThemeWrapper
import android.view.Menu
import android.view.MenuInflater
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.PopupMenu
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.pwnall.note.ui.BOLD
import com.pwnall.note.ui.HIGHLIGHT
import com.pwnall.note.ui.ITALIC
import com.pwnall.note.ui.RichEditText
import com.pwnall.note.ui.RichEditor
import com.pwnall.note.ui.STRIKE
import com.pwnall.note.ui.UNDERLINE
import com.pwnall.note.ui.htmlToPlain
import com.pwnall.note.ui.linkHtml
import com.pwnall.note.ui.toSpanned
import com.pwnall.note.ui.toStoredHtml
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Ignore
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Оформление в поле текста: кнопки пометок, меню выделения, хранение в html и обратно,
 * абзацы поля, связь поля с экраном. Html — формат тела каждой заметки: его ломать нельзя.
 */
@RunWith(AndroidJUnit4::class)
class RichEditTextFormatTest {

    @get:Rule
    val compose = createEmptyComposeRule()

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val themed = ContextThemeWrapper(context, android.R.style.Theme_Material_Light)
    private val plain = TextStyle(color = Color.Black, fontSize = 16.sp)

    // ------------------------------------------------------------------ помощники

    /** Выполняет на главном потоке и возвращает результат; исключение летит в тест, а не роняет приложение. */
    private fun <T> onMain(block: () -> T): T {
        var out: Result<T>? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync { out = runCatching(block) }
        return out!!.getOrThrow()
    }

    /** Поле с абзацами [paragraphs]. Только на главном потоке: поле заводит себе обработчик жестов. */
    private fun field(vararg paragraphs: String, multiline: Boolean = false, context: Context = themed) =
        RichEditText(context).apply {
            setMultiline(multiline)
            setParagraphs(paragraphs.toList())
        }

    /** Выделение не жёлтым, а красным — так видно, что цвет берётся из текста, а не по умолчанию. */
    private fun redHighlight(inner: String) =
        "<span style=\"background-color:#FF8A80;\"><span style=\"color:#1B1B1B;\">$inner</span></span>"

    /** Строка [html], выделение от [start] до [end] и правка [edit]: что поле после неё сохранит. */
    private fun styled(html: String, start: Int, end: Int, edit: RichEditText.() -> Unit): String = onMain {
        field(html).run {
            setSelection(start, end)
            edit()
            paragraphs().single()
        }
    }

    /**
     * Пометки сохранённого html кусками: `ab[b,i]` — буквы ab жирные и курсивом. Сравнение
     * не зависит от порядка тегов; цвет — без альфы, как он лежит в html.
     */
    private fun runs(html: String): List<String> {
        val text = html.toSpanned()
        val out = mutableListOf<Pair<StringBuilder, String>>()
        for (i in text.indices) {
            val marks = text.getSpans(i, i + 1, Any::class.java).flatMap { span ->
                when (span) {
                    is StyleSpan -> listOfNotNull(
                        "b".takeIf { span.style and Typeface.BOLD != 0 },
                        "i".takeIf { span.style and Typeface.ITALIC != 0 },
                    )
                    is UnderlineSpan -> listOf("u")
                    is StrikethroughSpan -> listOf("s")
                    is BackgroundColorSpan -> listOf("bg=%06X".format(span.backgroundColor and 0xFFFFFF))
                    is ForegroundColorSpan -> listOf("fg=%06X".format(span.foregroundColor and 0xFFFFFF))
                    else -> emptyList()
                }
            }.sorted().joinToString(",")
            val last = out.lastOrNull()
            if (last != null && last.second == marks) last.first.append(text[i]) else out += StringBuilder().append(text[i]) to marks
        }
        return out.map { (letters, marks) -> "$letters[$marks]" }
    }

    /** Меню действий без системы: пишет в [log], что с ним делали. */
    private class FakeMode(private val log: MutableList<String>) : ActionMode() {
        override fun invalidate() {
            log += "invalidate"
        }

        override fun finish() {
            log += "finish"
        }

        override fun setTitle(title: CharSequence?) = Unit
        override fun setTitle(resId: Int) = Unit
        override fun setSubtitle(subtitle: CharSequence?) = Unit
        override fun setSubtitle(resId: Int) = Unit
        override fun setCustomView(view: View?) = Unit
        override fun getMenu(): Menu? = null
        override fun getTitle(): CharSequence? = null
        override fun getSubtitle(): CharSequence? = null
        override fun getCustomView(): View? = null
        override fun getMenuInflater(): MenuInflater? = null
    }

    /** Меню выделения поля, как его строит система: создать, затем подготовить. */
    private fun selectionMenu(view: RichEditText, mode: ActionMode): Menu =
        PopupMenu(view.context, view).menu.also {
            view.customSelectionActionModeCallback.onCreateActionMode(mode, it)
            view.customSelectionActionModeCallback.onPrepareActionMode(mode, it)
        }

    private fun Menu.items() = (0 until size()).map { getItem(it) }

    /** Id пунктов закрыты — ищем, как человек, по надписи. */
    private fun Menu.titled(id: Int) = items().single { it.title.toString() == context.getString(id) }

    private fun Menu.swatch() =
        items().single { it.contentDescription?.toString() == context.getString(R.string.highlight_colour) }

    /** Что поле доложило экрану: пометки под курсором и абзац курсора. */
    private class Reports(view: RichEditText) {
        val styles = mutableListOf<Long>()
        val carets = mutableListOf<Int>()

        init {
            view.onStyleState = { styles += it }
            view.onCaretParagraph = { carets += it }
        }
    }

    /** Пустое окно, к которому клавиатура не подключается: её составные пометки путали бы проверки. */
    private fun quietActivity(): ActivityScenario<ComponentActivity> =
        ActivityScenario.launch(ComponentActivity::class.java)
            .onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM) }
            .also { InstrumentationRegistry.getInstrumentation().waitForIdleSync() }

    /** Поле в окне и с фокусом: только такое докладывает, где курсор и что под ним. */
    private fun focused(vararg paragraphs: String, multiline: Boolean = false, check: (RichEditText, Reports) -> Unit) =
        quietActivity().use { scenario ->
            lateinit var view: RichEditText
            scenario.onActivity { activity ->
                view = field(*paragraphs, multiline = multiline, context = activity)
                activity.setContentView(view)
                view.requestFocus()
            }
            check(view, onMain { Reports(view) })
        }

    /** [RichEditor] с пустыми обработчиками экрана: проверяется само поле. */
    @Composable
    private fun Editor(
        block: Block,
        paragraphs: List<String>,
        style: TextStyle = plain,
        onParagraphs: (List<String>) -> Unit = {},
        unbind: (RichEditText) -> Unit = {},
        bind: (RichEditText) -> Unit,
    ) = RichEditor(
        block = block,
        paragraphs = paragraphs,
        hint = "",
        style = style,
        hintColor = 0,
        onParagraphs = onParagraphs,
        onSplit = {},
        onBackspace = {},
        onFocus = {},
        onStyleState = {},
        onCaretParagraph = {},
        onHeading = {},
        onAlign = {},
        onHighlightColor = {},
        onDictate = {},
        onLinkTap = {},
        bind = bind,
        unbind = unbind,
    )

    // ------------------------------------------------------------------ кнопки пометок

    @Test
    fun каждая_пометка_пишется_своим_тегом_и_снимается_повторным_нажатием() {
        val styles = listOf(BOLD, ITALIC, UNDERLINE, STRIKE, HIGHLIGHT)

        assertEquals(
            listOf(
                "<b>ab</b>",
                "<i>ab</i>",
                "<u>ab</u>",
                // Зачёркивание и выделение Markdown и экспорт разбирают именно как span со стилем.
                "<span style=\"text-decoration:line-through;\">ab</span>",
                highlightHtml("ab"),
            ),
            styles.map { style -> styled("ab", 0, 2) { toggleStyle(style) } },
        )
        assertEquals(
            List(styles.size) { "ab" },
            styles.map { style -> styled("ab", 0, 2) { toggleStyle(style); toggleStyle(style) } },
        )
    }

    @Test
    fun цвет_выделения_и_цвет_букв_пишутся_вложенными_span() {
        assertEquals(
            listOf(
                redHighlight("ab"),
                "<span style=\"color:#E53935;\">ab</span>",
                "ab",
            ),
            listOf(
                styled("ab", 0, 2) { toggleStyle(HIGHLIGHT); recolorHighlight(0xFF8A80) },
                styled("ab", 0, 2) { recolorInk(0xE53935) },
                styled("ab", 0, 2) { recolorInk(0xE53935); recolorInk(null) },
            ),
        )
    }

    @Test
    fun сохранённое_выделение_читается_обратно_как_выделение() {
        // Цвет букв поверх выделения ставится сам: снятое выделение не оставляет его «своим цветом».
        assertEquals("ab", styled(highlightHtml("ab"), 0, 2) { toggleStyle(HIGHLIGHT) })
        // Новый цвет ложится кусками: жирный у первой буквы остаётся.
        assertEquals(
            listOf("a[b,bg=FF8A80,fg=1B1B1B]", "b[bg=FF8A80,fg=1B1B1B]"),
            runs(styled(highlightHtml("<b>a</b>b"), 0, 2) { recolorHighlight(0xFF8A80) }),
        )
    }

    @Test
    fun пометка_шире_выделения_сохраняет_хвосты_и_получает_новую() {
        assertEquals(listOf("ab[b,i]", "cd[]"), runs(styled("<b>ab</b>cd", 0, 2) { toggleStyle(ITALIC) }))
        assertEquals(listOf("a[i]", "bc[b,i]", "d[i]"), runs(styled("<i>abcd</i>", 1, 3) { toggleStyle(BOLD) }))
        assertEquals(listOf("a[u]", "bc[b,u]", "d[u]"), runs(styled("<u>abcd</u>", 1, 3) { toggleStyle(BOLD) }))
        // Хвосты выделения остаются своего прежнего цвета, новый цвет — только у выделенного.
        assertEquals(
            listOf("a[bg=FFF176,fg=1B1B1B]", "bc[bg=FF8A80,fg=1B1B1B]", "d[bg=FFF176,fg=1B1B1B]"),
            runs(styled(highlightHtml("abcd"), 1, 3) { recolorHighlight(0xFF8A80) }),
        )
    }

    @Test
    @Ignore("Баг: кнопка на смешанном выделении снимает пометки, покрывающие его не целиком — RichEditText.kt:529 (stylesIn + applyExact)")
    fun кнопка_на_смешанном_выделении_не_стирает_частичные_пометки() {
        assertEquals(
            listOf(
                listOf("ab[b,i]", "cd[b]"),
                listOf("ab[bg=FFF176,fg=1B1B1B,i]", "cd[i]"),
                listOf("ab[u]", "cd[]"),
            ),
            listOf(
                styled("<i>ab</i>cd", 0, 4) { toggleStyle(BOLD) },
                styled(highlightHtml("ab") + "cd", 0, 4) { toggleStyle(ITALIC) },
                styled("<b><u>ab</u>cd</b>", 0, 4) { toggleStyle(BOLD) },
            ).map(::runs),
        )
    }

    @Test
    @Ignore("Баг: выделение справа налево (start > end) считается курсором — RichEditText.kt:526-528, 552-554")
    fun выделение_справа_налево_оформляется_как_обычное() {
        assertEquals(
            listOf("<b>abc</b>", redHighlight("abc")),
            listOf(
                styled("abc", 3, 0) { toggleStyle(BOLD) },
                styled(highlightHtml("abc"), 3, 0) { recolorHighlight(0xFF8A80) },
            ),
        )
    }

    // ------------------------------------------------------------------ меню выделения и курсора

    @Test
    fun меню_выделения_показывает_кружок_цвета_только_над_выделенным_цветом() {
        val mode = FakeMode(mutableListOf())
        val picked = mutableListOf<Int>()
        val facts = onMain {
            val view = field("abc").apply { setSelection(0, 3) }
            val menu = PopupMenu(view.context, view).menu
            view.customSelectionActionModeCallback.onCreateActionMode(mode, menu)
            val created = menu.swatch().isVisible
            view.customSelectionActionModeCallback.onPrepareActionMode(mode, menu)
            val red = field(redHighlight("abc")).apply { setSelection(0, 3); onHighlightColor = { picked += it } }
            val lit = selectionMenu(red, mode).swatch()
            red.customSelectionActionModeCallback.onActionItemClicked(mode, lit)
            val dot = lit.title as? Spanned
            val image = dot?.getSpans(0, dot.length, ImageSpan::class.java)?.singleOrNull()
            mapOf(
                "пунктов" to menu.size(),
                "кружок сразу" to created,
                "кружок над простым" to menu.swatch().isVisible,
                "кружок над выделенным" to lit.isVisible,
                "кружок — картинка на ●" to (dot?.toString() == "●" && image != null),
                "цвет кружка" to (image?.drawable as? GradientDrawable)?.color?.defaultColor?.let { "%06X".format(it and 0xFFFFFF) },
                "цвет в окно выбора" to picked.map { "%06X".format(it) },
            )
        }

        assertEquals(
            mapOf(
                "пунктов" to 8,
                "кружок сразу" to false,
                "кружок над простым" to false,
                "кружок над выделенным" to true,
                "кружок — картинка на ●" to true,
                "цвет кружка" to "FF8A80",
                "цвет в окно выбора" to listOf("FF8A80"),
            ),
            facts,
        )
    }

    @Test
    @Ignore("Баг: stylesIn(start > end) даёт 0, кружок цвета прячется — RichEditText.kt:331, 735")
    fun кружок_цвета_виден_и_над_выделением_справа_налево() {
        val visible = onMain {
            selectionMenu(field(highlightHtml("abc")).apply { setSelection(3, 0) }, FakeMode(mutableListOf()))
                .swatch().isVisible
        }

        assertTrue("кружка цвета нет", visible)
    }

    @Test
    fun пункты_меню_выделения_делают_своё_и_закрывают_меню_только_ради_строки() {
        val log = mutableListOf<String>()
        val html = onMain {
            val view = field("abc").apply {
                setSelection(0, 3)
                onHeading = { log += "heading" }
                onAlign = { log += it.name }
                onHighlightColor = { log += "colour=%06X".format(it) }
            }
            val mode = FakeMode(log)
            val menu = selectionMenu(view, mode)
            val clicks = listOf(R.string.bold, R.string.italic, R.string.highlight_text).map { menu.titled(it) } +
                menu.swatch() +
                listOf(R.string.heading, R.string.align_start, R.string.align_center, R.string.align_end).map { menu.titled(it) }
            clicks.forEach { view.customSelectionActionModeCallback.onActionItemClicked(mode, it) }
            view.paragraphs().single()
        }

        assertEquals(listOf("abc[b,bg=FFF176,fg=1B1B1B,i]"), runs(html))
        // Выделение перерисовывает меню, кружок меню не закрывает, заголовок и выравнивание — закрывают.
        assertEquals(
            listOf("invalidate", "colour=FFF176", "heading", "finish", "START", "finish", "CENTER", "finish", "END", "finish"),
            log,
        )
    }

    @Test
    fun диктовка_из_меню_курсора_сначала_закрывает_меню() {
        val log = mutableListOf<String>()
        val titles = onMain {
            val view = field("ab").apply { onDictate = { log += "dictate" } }
            val mode = FakeMode(log)
            val menu = PopupMenu(view.context, view).menu
            view.customInsertionActionModeCallback.onCreateActionMode(mode, menu)
            view.customInsertionActionModeCallback.onActionItemClicked(mode, menu.titled(R.string.dictate))
            menu.items().map { it.title.toString() }
        }

        assertEquals(listOf(context.getString(R.string.dictate)), titles)
        assertEquals(listOf("finish", "dictate"), log)
    }

    // ------------------------------------------------------------------ html строки

    @Test
    fun строка_переживает_сохранение_в_html_и_обратно() {
        val samples = listOf("hello", "привет", "مرحبا", "a < b & c > d", "a ", "😀", "👨\u200D👩\u200D👧", "🇺🇦", "👍🏽")
        val stored = samples.map { it.toStoredHtml() }

        assertEquals(samples, stored.map { it.toSpanned().toString() })
        // Не-ASCII едет числовыми ссылками, абзац — без обёртки <p dir=…>: так его и разбирает экспорт.
        assertEquals(
            listOf(
                "hello",
                "&#1087;&#1088;&#1080;&#1074;&#1077;&#1090;",
                "&#1605;&#1585;&#1581;&#1576;&#1575;",
                "a &lt; b &amp; c &gt; d",
                "a ",
                "&#128512;",
            ),
            stored.take(6),
        )
        // Пробелы подряд не слипаются в один: второй едет неразрывным (&nbsp;), на экране их так же два.
        val spaces = "a  b".toStoredHtml()
        assertEquals("a  b", spaces.toSpanned().toString().replace('\u00A0', ' '))
        // По этой длине ставится курсор после склейки строк без поля (Backspace.Merge).
        (stored + spaces).forEach { assertEquals(it, it.htmlToPlain().length, it.htmlToPlainText().length) }
        assertEquals("", "".toStoredHtml())
        assertEquals(0, "".toSpanned().length)
        assertEquals("a", "a<br><br>".toSpanned().toString())
    }

    @Test
    @Ignore("Баг: пробел в начале строки пропадает при чтении html — RichEditText.kt:132")
    fun пробел_в_начале_строки_переживает_сохранение() {
        // Иначе ещё и поле короче, чем считает htmlToPlainText, — курсор склейки (Backspace.Merge) съезжает.
        assertEquals(" a", " a".toStoredHtml().toSpanned().toString())
    }

    @Test
    @Ignore("Баг: табуляция пропадает при чтении html, &#9; выбрасывается разбором — RichEditText.kt:132")
    fun табуляция_переживает_сохранение() {
        val stored = "a\tb".toStoredHtml()

        assertEquals("a&#9;b", stored)
        assertEquals("a\tb", stored.toSpanned().toString())
    }

    // ------------------------------------------------------------------ ссылки

    @Test
    fun адрес_ссылки_с_амперсандом_переживает_сохранение() {
        val url = "https://x.com/?id=1&lang=en&copy=2"
        val stored = onMain {
            listOf(
                field("").run { appendLink("site", url); paragraphs().single() },
                // Из окна вставки ссылка приходит экранированной, но первая же правка строки пересохраняет её.
                field(linkHtml(url, "site")).run { setSelection(4); appendPlain("!"); paragraphs().single() },
            )
        }

        assertEquals(listOf(url, url), stored.map { it.toSpanned().getSpans(0, 4, URLSpan::class.java).single().url })
    }

    @Test
    fun ссылка_ложится_по_курсору_а_адрес_уходит_в_html() {
        val placed = onMain { field("ab").run { setSelection(2); appendLink("site", "https://x.com"); paragraphs() to selectionStart } }
        assertEquals(listOf("ab<a href=\"https://x.com\">site</a>") to 6, placed)

        val cyrillic = onMain { field("").run { appendLink("сайт", "https://x.com"); paragraphs().single() } }
        assertEquals("<a href=\"https://x.com\">&#1089;&#1072;&#1081;&#1090;</a>", cyrillic)
        assertEquals("[сайт](https://x.com)", inlineToMarkdown(cyrillic))
    }

    // ------------------------------------------------------------------ абзацы поля

    @Test
    fun абзацы_и_смещения_поля_сходятся() {
        val facts = onMain {
            field("ab", "cd", "", multiline = true).run {
                setSelection(4)
                val caret = caretInParagraph()
                mapOf(
                    "текст" to text.toString(),
                    "абзацы" to paragraphs(),
                    "абзац по смещению" to listOf(0, 2, 3, 6, -5, 99).map(this::paragraphAt),
                    "начало абзаца" to listOf(0, 1, 2, 9).map(this::paragraphStart),
                    "конец абзаца" to listOf(0, 1, 2).map(this::paragraphEnd),
                    "курсор в абзаце" to caret,
                    // В начале абзаца слова перед курсором нет: перевод строки там или null — вызывающему всё равно.
                    "слово перед курсором" to listOf(0, 2, 3).map { setSelection(it); charBeforeCaret()?.takeUnless(Char::isWhitespace) },
                )
            }
        }

        assertEquals(
            mapOf(
                "текст" to "ab\ncd\n",
                "абзацы" to listOf("ab", "cd", ""),
                "абзац по смещению" to listOf(0, 0, 1, 2, 0, 2),
                "начало абзаца" to listOf(0, 3, 6, 6),
                "конец абзаца" to listOf(2, 5, 6),
                "курсор в абзаце" to 1,
                "слово перед курсором" to listOf(null, 'b', null),
            ),
            facts,
        )
    }

    @Test
    fun отступ_ставится_и_снимается_у_абзаца_курсора() {
        val steps = onMain {
            field("ab", "cd", multiline = true).run {
                setSelection(4)
                listOf(true, false, false).map { deeper -> shiftIndent(deeper); paragraphs() }
            }
        }
        val indent = "&#160;".repeat(MD_INDENT.length)

        assertEquals(listOf(listOf("ab", indent + "cd"), listOf("ab", "cd"), listOf("ab", "cd")), steps)
        // Отступ, приехавший обычными пробелами, снимается так же.
        assertEquals(listOf("x"), onMain { field("x").run { setText("  x"); setSelection(3); shiftIndent(false); paragraphs() } })
    }

    @Test
    fun вставки_ложатся_по_курсору_со_своими_пометками() {
        // Шов считается в буквах, а не в длине html: курсор встаёт между «ab» и «в».
        assertEquals(
            listOf("<b>ab</b><i>&#1074;</i>") to 2,
            onMain { field("<b>ab</b>").run { appendHtml("<i>&#1074;</i>"); paragraphs() to selectionStart } },
        )
        // Пометка, включённая на тулбаре, вставке не достаётся: вставка — не набор.
        assertEquals(
            listOf("<b>ab</b>c") to 3,
            onMain { field("<b>ab</b>").run { setSelection(2); toggleStyle(ITALIC); appendPlain("c"); paragraphs() to selectionStart } },
        )
    }

    // ------------------------------------------------------------------ курсор и тулбар

    @Test
    fun тулбар_видит_пометки_под_курсором_и_под_выделением() = focused("<b>ab</b>cd") { view, seen ->
        val styles = onMain { listOf(1 to 1, 3 to 3, 0 to 2, 1 to 3).map { (s, e) -> view.setSelection(s, e); seen.styles.last() } }

        assertEquals(listOf(BOLD, 0L, BOLD, 0L), styles)
    }

    @Test
    fun курсор_докладывает_свой_абзац() = focused("a", "b", multiline = true) { view, seen ->
        onMain { view.setSelection(2) }

        assertEquals(1, seen.carets.last())
    }

    @Test
    fun пометка_с_тулбара_без_выделения_достаётся_следующей_букве() = focused("<b>ab</b>cd") { view, seen ->
        val (reported, html) = onMain {
            view.setSelection(4)
            view.toggleStyle(ITALIC)
            val reported = seen.styles.last()
            view.onCreateInputConnection(EditorInfo())!!.commitText("x", 1)
            reported to view.paragraphs().single()
        }

        assertEquals(ITALIC, reported)
        assertEquals("<b>ab</b>cd<i>x</i>", html)
    }

    @Test
    fun поле_без_фокуса_молчит_о_курсоре() {
        val seen = onMain {
            val view = field("<b>ab</b>cd")
            Reports(view).also {
                view.setSelection(1)
                view.setSelection(0, 2)
            }
        }

        assertEquals(emptyList<Long>() to emptyList<Int>(), seen.styles to seen.carets)
    }

    @Test
    fun чужая_правка_в_поле_с_фокусом_не_уводит_экран_на_первый_абзац() = focused("ab", "cd", multiline = true) { view, seen ->
        val paragraphs = onMain {
            view.setSelection(4)
            seen.carets.clear()
            view.syncParagraphs(listOf("zz", "yy"))
            view.paragraphs()
        }

        assertEquals(listOf("zz", "yy"), paragraphs)
        assertEquals(listOf(1), seen.carets)
    }

    // ------------------------------------------------------------------ поле в компоновке

    @Test
    fun поле_в_компоновке_не_переписывает_себя_своим_эхом() = quietActivity().use { scenario ->
        var paragraphs by mutableStateOf(listOf("a"))
        lateinit var view: RichEditText
        scenario.onActivity { activity ->
            activity.setContent { Editor(Block(), paragraphs, onParagraphs = { paragraphs = it }) { view = it } }
        }
        compose.waitForIdle()

        val before = onMain { view.setSelection(1); view.appendPlain("b"); view.text }
        compose.waitForIdle()

        assertEquals(listOf("ab"), paragraphs)
        // Перепиши поле себя — это был бы уже другой Editable, а курсор и набор клавиатуры пропали бы.
        assertSame(before, onMain { view.text })
        assertEquals(2, onMain { view.selectionStart })
    }

    @Test
    fun чужая_правка_доезжает_до_поля_а_курсор_остаётся_в_тексте() = quietActivity().use { scenario ->
        var paragraphs by mutableStateOf(listOf("abc"))
        lateinit var view: RichEditText
        scenario.onActivity { activity -> activity.setContent { Editor(Block(), paragraphs) { view = it } } }
        compose.waitForIdle()

        onMain { view.setSelection(3) }
        onMain { paragraphs = listOf("<b>x</b>") }
        compose.waitForIdle()

        assertEquals(listOf("<b>x</b>") to 1, onMain { view.paragraphs() to view.selectionStart })
    }

    @Test
    fun ушедшее_поле_обрывает_все_нити_наружу() = quietActivity().use { scenario ->
        var shown by mutableStateOf(true)
        lateinit var view: RichEditText
        var unbound: RichEditText? = null
        scenario.onActivity { activity ->
            activity.setContent { if (shown) Editor(Block(), listOf("a"), unbind = { unbound = it }) { view = it } }
        }
        compose.waitForIdle()

        onMain { shown = false }
        compose.waitForIdle()

        val left = onMain {
            listOf(view.onParagraphs, view.onSplit, view.onBackspaceAtStart, view.onFocusGained, view.onCaretParagraph, view.onDictate)
        }
        assertEquals(List(left.size) { null }, left)
        assertSame(view, unbound)
    }

    @Test
    fun свойства_блока_доезжают_до_поля() = quietActivity().use { scenario ->
        var block by mutableStateOf(Block())
        lateinit var view: RichEditText
        scenario.onActivity { activity ->
            activity.setContent {
                val style = if (block.type == BlockType.HEAD) plain.copy(fontWeight = FontWeight.SemiBold) else plain
                Editor(block, listOf("a"), style = style) { view = it }
            }
        }
        fun look(next: Block): Map<String, Any> {
            onMain { block = next }
            compose.waitForIdle()
            return onMain {
                mapOf(
                    "текст" to view.paragraphs(),
                    "многострочное" to (view.inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE != 0),
                    "enter" to view.imeOptions,
                    "зачёркнуто" to (view.paintFlags and Paint.STRIKE_THRU_TEXT_FLAG != 0),
                    "по центру" to (view.textAlignment == View.TEXT_ALIGNMENT_CENTER),
                    "жирное" to (view.typeface?.isBold == true),
                )
            }
        }

        val facts = listOf(
            look(Block()),
            look(Block(type = BlockType.BULLET, done = true, align = Align.CENTER)),
            look(Block(type = BlockType.HEAD)),
        )

        fun expect(multiline: Boolean, enter: Int, struck: Boolean, centered: Boolean, bold: Boolean) = mapOf(
            "текст" to listOf("a"),
            "многострочное" to multiline,
            "enter" to enter,
            "зачёркнуто" to struck,
            "по центру" to centered,
            "жирное" to bold,
        )
        assertEquals(
            listOf(
                expect(multiline = true, enter = EditorInfo.IME_ACTION_UNSPECIFIED, struck = false, centered = false, bold = false),
                expect(multiline = false, enter = EditorInfo.IME_ACTION_NEXT, struck = true, centered = true, bold = false),
                expect(multiline = false, enter = EditorInfo.IME_ACTION_NEXT, struck = false, centered = false, bold = true),
            ),
            facts,
        )
    }
}
