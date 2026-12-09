package com.pwnall.note

import android.content.Context
import android.text.InputType
import android.view.ContextThemeWrapper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.core.content.edit
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.pwnall.note.ui.BOLD
import com.pwnall.note.ui.HIGHLIGHT
import com.pwnall.note.ui.RichEditText
import com.pwnall.note.ui.UNDERLINE
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Ignore
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Поле ввода заметки глазами клавиатуры: Enter и Backspace от экранной и настоящей клавиатуры,
 * набор с пометками и составной набор — и как это доходит до строк заметки в редакторе.
 */
@RunWith(AndroidJUnit4::class)
class RichEditTextInputTest {

    @get:Rule
    val compose = createEmptyComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext

    // Тема нужна соединению с клавиатурой: из неё берётся подчёркивание составного слова.
    private val themed = ContextThemeWrapper(context, R.style.Theme_Notes)

    private var scenario: ActivityScenario<MainActivity>? = null

    @After
    fun closeApp() {
        val opened = scenario ?: return
        opened.close()
        Db.get(context).clearAllTables()
    }

    /** Поле живёт на главном потоке; падение проверки оттуда возвращается в тест. */
    private fun onMain(block: () -> Unit) {
        var failure: Throwable? = null
        instrumentation.runOnMainSync { failure = runCatching(block).exceptionOrNull() }
        failure?.let { throw it }
    }

    /** Поле вне окна, как его собирает редактор; всё, что оно отдало наружу, копится по порядку. */
    private class Field(val view: RichEditText) {
        val events = mutableListOf<String>()
        val ic: InputConnection = view.onCreateInputConnection(EditorInfo())!!

        init {
            view.onParagraphs = { events += "абзацы $it" }
            view.onSplit = { events += "разрез $it" }
            view.onBackspaceAtStart = { events += "склейка" }
        }
    }

    private fun field(vararg paragraphs: String, multiline: Boolean = false, caret: Int = 0) =
        Field(RichEditText(themed).apply {
            setMultiline(multiline)
            setParagraphs(paragraphs.toList())
            setSelection(caret)
        })

    /** Нажатие настоящей клавиши: оно приходит в поле мимо соединения с клавиатурой. */
    private fun RichEditText.press(code: Int) {
        dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }

    // ------------------------------------------------------------------ Enter

    @Test
    fun действие_клавиатуры_режет_строку_по_курсору() = onMain {
        val cuts = listOf(2, 5, 0).map { caret ->
            val f = field("hello", caret = caret)
            f.ic.performEditorAction(EditorInfo.IME_ACTION_NEXT)
            f.events
        }
        // Сначала поле отдаёт укороченную строку, потом хвост: экран вставляет хвост уже после неё.
        assertEquals(
            listOf(
                listOf("абзацы [he]", "разрез [llo]"),
                listOf("абзацы [hello]", "разрез []"),
                listOf("абзацы []", "разрез [hello]"),
            ),
            cuts,
        )
    }

    @Test
    fun разрезанная_строка_уносит_свои_пометки() = onMain {
        val f = field("<b>hello</b>", caret = 2)
        f.ic.performEditorAction(EditorInfo.IME_ACTION_NEXT)
        assertEquals(listOf("абзацы [<b>he</b>]", "разрез [<b>llo</b>]"), f.events)
    }

    @Test
    fun действие_далее_с_выделением_режет_строку_перед_ним() = onMain {
        val f = field("abcd")
        f.view.setSelection(1, 3)
        f.ic.performEditorAction(EditorInfo.IME_ACTION_NEXT)
        // Выделенное не стирается, а уезжает в новую строку целиком: ничего не пропадает.
        assertEquals(listOf("абзацы [a]", "разрез [bcd]"), f.events)
    }

    @Test
    fun вставка_из_нескольких_строк_становится_несколькими_строками() = onMain {
        val f = field("ab", caret = 1)
        f.ic.commitText("x\ny\nz", 1)
        assertEquals(listOf("абзацы [ax]", "разрез [y, zb]"), f.events)
    }

    @Ignore("Баг: строка режется только по \\n, и от \\r\\n в ней остаётся «&#13;» — RichEditText.kt:301")
    @Test
    fun вставка_с_переводами_строк_windows_не_оставляет_возврата_каретки() = onMain {
        val f = field("")
        f.ic.commitText("a\r\nb", 1)
        assertEquals(listOf("абзацы [a]", "разрез [b]"), f.events)
    }

    @Test
    fun в_прозе_перевод_строки_обычный_знак() = onMain {
        val f = field("ab", multiline = true, caret = 1)
        f.ic.commitText("\n", 1)
        assertEquals(listOf("абзацы [a, b]"), f.events)
    }

    @Ignore("Баг: IME_ACTION_NEXT режет и многострочную прозу, хвост уходит через onSplit — RichEditText.kt:264")
    @Test
    fun действие_далее_в_прозе_не_уносит_абзацы_из_поля() = onMain {
        val f = field("p0", "p1", "p2", multiline = true, caret = 4)
        f.ic.performEditorAction(EditorInfo.IME_ACTION_NEXT)
        // Экран вставляет куски после первой строки прогона, а не после абзаца с курсором.
        assertEquals(emptyList<String>(), f.events.filter { it.startsWith("разрез") })
        assertEquals("p0p1p2", f.view.text.toString().replace("\n", ""))
    }

    @Ignore("Баг: аппаратный Enter зовёт слушатель действия и на нажатие, и на отпускание — строка режется дважды — RichEditText.kt:264")
    @Test
    fun клавиша_enter_режет_строку_один_раз() = onMain {
        val f = field("milkbread", caret = 4)
        f.view.press(KeyEvent.KEYCODE_ENTER)
        assertEquals(listOf("абзацы [milk]", "разрез [bread]"), f.events)
    }

    @Test
    fun клавиша_enter_в_прозе_начинает_абзац() = onMain {
        val f = field("a", multiline = true, caret = 1)
        f.view.press(KeyEvent.KEYCODE_ENTER)
        assertEquals(listOf("абзацы [a, ]"), f.events)
    }

    // ------------------------------------------------------------------ Backspace

    @Test
    fun backspace_клавиатуры_в_начале_строки_уходит_редактору() = onMain {
        val f = field("ab")
        f.ic.deleteSurroundingText(1, 0)
        assertTrue(f.ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL)))
        f.ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL))
        val empty = field("")
        empty.ic.deleteSurroundingText(1, 0)
        // Каждое нажатие — ровно одна склейка; отпущенная клавиша вторым нажатием не считается.
        assertEquals(listOf("склейка", "склейка"), f.events)
        assertEquals("ab", f.view.text.toString())
        assertEquals(listOf("склейка"), empty.events)
    }

    @Test
    fun backspace_клавиатуры_не_в_начале_строки_удаляет_знак() = onMain {
        val middle = field("ab", caret = 2)
        middle.ic.deleteSurroundingText(1, 0)
        val selected = field("ab")
        selected.view.setSelection(0, 2)
        selected.ic.deleteSurroundingText(1, 0)
        val prose = field("a", "b", multiline = true, caret = 2)
        prose.ic.deleteSurroundingText(1, 0)
        assertEquals(listOf("абзацы [a]"), middle.events)
        assertEquals(emptyList<String>(), selected.events)
        // Начало абзаца внутри прозы — не начало строки заметки: абзацы склеивает само поле.
        assertEquals(listOf("абзацы [ab]"), prose.events)
    }

    @Ignore("Баг: deleteSurroundingTextInCodePoints не перехвачен, склейки нет — RichEditText.kt:688")
    @Test
    fun backspace_по_кодовым_точкам_в_начале_строки_тоже_уходит_редактору() = onMain {
        val f = field("ab")
        f.ic.deleteSurroundingTextInCodePoints(1, 0)
        assertEquals(listOf("склейка"), f.events)
    }

    @Ignore("Баг: аппаратный Backspace идёт мимо InputConnection, onBackspaceAtStart не зовётся — RichEditText.kt:685")
    @Test
    fun клавиша_backspace_в_начале_строки_уходит_редактору() = onMain {
        val f = field("milk")
        f.view.press(KeyEvent.KEYCODE_DEL)
        assertEquals(listOf("склейка"), f.events)
        assertEquals("milk", f.view.text.toString())
    }

    // ------------------------------------------------------------------ строка и проза

    @Test
    fun клавиатура_видит_в_строке_далее_а_в_прозе_перевод_строки() = onMain {
        val view = RichEditText(themed)
        fun info() = EditorInfo().also { view.onCreateInputConnection(it) }
        val line = info()
        view.setMultiline(true)
        val prose = info()
        val proseLines = view.maxLines
        view.setMultiline(false)
        val back = info()
        for (single in listOf(line, back)) {
            assertEquals(EditorInfo.IME_ACTION_NEXT, single.imeOptions and EditorInfo.IME_MASK_ACTION)
            assertEquals(0, single.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION)
            assertEquals(0, single.inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE)
            assertNotEquals(0, single.inputType and InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
        }
        assertNotEquals(0, prose.inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE)
        // Действие у прозы подставляет система («Далее» или «Готово» — смотря что ниже), но с этим
        // флагом клавиатура шлёт на Enter перевод строки, а не действие.
        assertNotEquals(0, prose.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION)
        // Строка списка переносится, как и проза: однострочность здесь только про Enter.
        assertEquals(listOf(Int.MAX_VALUE, Int.MAX_VALUE), listOf(proseLines, view.maxLines))
    }

    @Ignore("Баг: однострочный inputType пересобирает текст через setText, TextWatcher режет его по \\n и зовёт onSplit — RichEditText.kt:409")
    @Test
    fun проза_ставшая_строкой_не_режет_себя_сама() = onMain {
        val f = field("a", "b", multiline = true)
        f.view.setMultiline(false)
        // Текст поля экран кладёт сам сразу после смены режима, а старый обработчик разреза
        // ещё помнит прежний блок и вставил бы второй абзац повторно.
        assertEquals(emptyList<String>(), f.events)
    }

    @Ignore("Баг: однострочное поле получает системный LengthFilter на 5000 знаков и режет строку — RichEditText.kt:260, 409")
    @Test
    fun длинная_строка_списка_не_обрезается() = onMain {
        val loaded = field("a".repeat(6000))
        val typed = field("")
        typed.ic.commitText("b".repeat(6000), 1)
        val converted = field("c".repeat(6000), multiline = true)
        converted.view.setMultiline(false)
        assertEquals(listOf(6000, 6000, 6000), listOf(loaded, typed, converted).map { it.view.length() })
    }

    // ------------------------------------------------------------------ набор с пометками

    /** Слова приходят от клавиатуры по одному, как при обычном наборе с включённой пометкой. */
    private fun typedWordByWord(style: Long, vararg words: String): List<String> {
        val f = field("")
        f.view.toggleStyle(style)
        words.forEach { f.ic.commitText(it, 1) }
        return f.view.paragraphs()
    }

    @Ignore("Баг: каждая правка ставит свой StyleSpan, соседние не склеиваются — RichEditText.kt:762")
    @Test
    fun жирный_набранный_по_словам_остаётся_одним_тегом() = onMain {
        assertEquals(listOf("<b>hi there</b>"), typedWordByWord(BOLD, "hi", " ", "there"))
    }

    @Ignore("Баг: каждая правка ставит свой фон выделения, соседние не склеиваются — RichEditText.kt:778")
    @Test
    fun выделение_набранное_по_словам_остаётся_одним_куском() = onMain {
        assertEquals(listOf(highlightHtml("a b")), typedWordByWord(HIGHLIGHT, "a", " ", "b"))
    }

    @Ignore("Баг: дробный <b> превращается в «**hi**** **there**» и обратно читается со звёздочками — RichEditText.kt:762, Markdown.kt:79")
    @Test
    fun жирный_набранный_по_словам_переживает_разметку_и_обратно() = onMain {
        val stored = typedWordByWord(BOLD, "hi", " ", "there").single()
        assertEquals("<b>hi there</b>", inlineToHtml(inlineToMarkdown(stored)))
    }

    @Test
    fun жирное_слово_из_составного_набора_одним_тегом() = onMain {
        val f = field("")
        f.view.toggleStyle(BOLD)
        f.ic.setComposingText("h", 1)
        f.ic.setComposingText("hi", 1)
        f.ic.commitText("hi", 1)
        // И подчёркивания составного слова в сохранённом нет.
        assertEquals(listOf("<b>hi</b>"), f.view.paragraphs())
    }

    @Test
    fun жирный_включённый_посреди_слова_красит_только_дописанное() = onMain {
        val f = field("")
        f.ic.setComposingText("a", 1)
        f.view.toggleStyle(BOLD)
        f.ic.setComposingText("ab", 1)
        f.ic.finishComposingText()
        assertEquals(listOf("a<b>b</b>"), f.view.paragraphs())
    }

    // ------------------------------------------------------------------ составное слово

    @Ignore("Баг: подчёркивание составного слова (SPAN_COMPOSING) уходит в сохранённый html — RichEditText.kt:438, 743")
    @Test
    fun подчёркивание_составного_слова_не_попадает_в_сохранённое() = onMain {
        // Клавиатура помечает слово под курсором как составное, не меняя текста, — отданное
        // наружу должно выйти тем же, что и без этой пометки.
        fun stored(composing: Boolean, edit: RichEditText.() -> Unit): String {
            val f = field("hello world", multiline = true)
            if (composing) f.ic.setComposingRegion(0, 5)
            f.view.edit()
            return f.events.last()
        }
        val edits = listOf<RichEditText.() -> Unit>(
            { setSelection(11); appendPlain("!") },
            { shiftIndent(true) },
            { setSelection(0, 5); toggleStyle(BOLD) },
        )
        assertEquals(edits.map { stored(false, it) }, edits.map { stored(true, it) })
    }

    @Ignore("Баг: stylesIn считает подчёркивание составного слова пометкой — RichEditText.kt:743")
    @Test
    fun курсор_в_составном_слове_не_включает_подчёркивание() = onMain {
        val f = field("hello world")
        assertTrue(f.view.requestFocus())
        f.ic.setComposingRegion(0, 5)
        f.view.setSelection(3)
        assertEquals(0L, f.view.styles and UNDERLINE)
    }

    // ------------------------------------------------------------------ в редакторе

    private fun text(id: Int) = context.getString(id)

    /** Заметка с этими строками, открытая из списка, как её открыл бы человек. */
    private fun openNote(vararg blocks: Block): String {
        context.getSharedPreferences("notes", Context.MODE_PRIVATE).edit {
            clear()
            putBoolean("onboarded", true)
        }
        Db.get(context).clearAllTables()
        File(context.filesDir, "media").deleteRecursively()
        val note = Note(title = TITLE, body = blocks.toList().encode())
        runBlocking { Db.get(context).notes().put(note) }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitUntil(15_000) {
            compose.onAllNodesWithContentDescription(TITLE, substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription(TITLE, substring = true).performClick()
        compose.waitUntil(15_000) {
            compose.onAllNodesWithContentDescription(text(R.string.bold)).fetchSemanticsNodes().isNotEmpty()
        }
        return note.id
    }

    private fun fieldsIn(view: View): List<RichEditText> = when (view) {
        is RichEditText -> listOf(view)
        is ViewGroup -> (0 until view.childCount).flatMap { fieldsIn(view.getChildAt(it)) }
        else -> emptyList()
    }

    /** Поле редактора, подходящее под [match], — ждём, пока оно встанет на экран. */
    private fun awaitField(match: (RichEditText) -> Boolean): RichEditText {
        var found: RichEditText? = null
        compose.waitUntil(15_000) {
            scenario!!.onActivity { activity -> found = fieldsIn(activity.window.decorView).firstOrNull(match) }
            found != null
        }
        return found!!
    }

    /** Enter экранной клавиатуры: курсор туда, куда поставил бы палец, и действие «Далее». */
    private fun pressNext(field: RichEditText, caret: Int) {
        onMain {
            field.requestFocus()
            field.setSelection(caret)
            field.onCreateInputConnection(EditorInfo())!!.performEditorAction(EditorInfo.IME_ACTION_NEXT)
        }
        compose.waitForIdle()
    }

    private fun backspaceAtStart(field: RichEditText) {
        onMain {
            field.setSelection(0)
            field.onCreateInputConnection(EditorInfo())!!.deleteSurroundingText(1, 0)
        }
        compose.waitForIdle()
    }

    /** Уход кнопкой «Назад»: редактор сперва дописывает заметку в базу, потом закрывается. */
    private fun leave(id: String): List<Block> {
        compose.onNodeWithContentDescription(text(R.string.back)).performClick()
        compose.waitUntil(15_000) {
            compose.onAllNodesWithContentDescription(text(R.string.bold)).fetchSemanticsNodes().isEmpty()
        }
        return decodeBlocks(runBlocking { Db.get(context).notes().byId(id) }!!.body)
    }

    private fun List<Block>.lines() = map { it.type to it.html }

    @Ignore("Баг: хвост уходит в новую строку с done=false, отметка остаётся у пустой — EditorScreen.kt:1849")
    @Test
    fun enter_в_начале_отмеченного_пункта_оставляет_его_отмеченным() {
        val id = openNote(Block(type = BlockType.CHECK, html = "Buy", done = true))
        pressNext(awaitField { it.text.toString() == "Buy" }, 0)
        val saved = leave(id).map { Triple(it.type, it.html, it.done) }
        // Отметка остаётся при своём тексте, а не у пустой строки, отрезанной перед ним.
        assertEquals(saved.toString(), listOf("Buy"), saved.filter { it.third }.map { it.second })
    }

    @Ignore("Баг: хвост заголовка уходит в строку TEXT, пустой заголовок остаётся — EditorScreen.kt:1843")
    @Test
    fun enter_в_начале_заголовка_оставляет_его_заголовком() {
        val id = openNote(Block(type = BlockType.HEAD, html = "Title"))
        pressNext(awaitField { it.text.toString() == "Title" }, 0)
        assertEquals(BlockType.HEAD, leave(id).single { it.html == "Title" }.type)
    }

    @Test
    fun строки_списка_режутся_enter_и_склеиваются_backspace() {
        val id = openNote(Block(type = BlockType.BULLET, html = "one"))
        pressNext(awaitField { it.text.toString() == "one" }, 3)
        val next = awaitField { it.hasFocus() && it.text.toString().isEmpty() }
        onMain { next.onCreateInputConnection(EditorInfo())!!.commitText("two", 1) }
        compose.waitForIdle()
        // Первый backspace снимает с новой строки маркер, второй склеивает её с предыдущей.
        backspaceAtStart(next)
        backspaceAtStart(awaitField { it.hasFocus() && it.text.toString() == "two" })
        val merged = awaitField { it.hasFocus() && it.text.toString() == "onetwo" }
        onMain { assertEquals(3, merged.selectionStart) }
        assertEquals(listOf(BlockType.BULLET to "onetwo"), leave(id).lines())
    }

    @Test
    fun enter_в_пустом_пункте_заводит_ещё_один_пункт() {
        val id = openNote(Block(type = BlockType.BULLET, html = "one"), Block(type = BlockType.BULLET))
        pressNext(awaitField { it.text.toString().isEmpty() }, 0)
        // Выхода из списка по Enter нет: пустой пункт даёт ещё один пустой пункт.
        assertEquals(
            listOf(BlockType.BULLET to "one", BlockType.BULLET to "", BlockType.BULLET to ""),
            leave(id).lines(),
        )
    }

    @Ignore("Баг: setMultiline(false) режет поле, и прежний onSplit вставляет второй абзац ещё раз — RichEditText.kt:409, 875")
    @Test
    fun первый_абзац_прозы_ставший_пунктом_не_повторяет_следующий() {
        val id = openNote(Block(html = "first"), Block(html = "second"))
        val prose = awaitField { it.text.toString() == "first\nsecond" }
        onMain {
            prose.requestFocus()
            prose.setSelection(2)
        }
        // Кнопка может быть за краем прокручиваемой панели — нажимаем её действием, а не пальцем.
        compose.onNodeWithContentDescription(text(R.string.bullet_list)).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        assertEquals(listOf(BlockType.BULLET to "first", BlockType.TEXT to "second"), leave(id).lines())
    }

    private companion object {
        const val TITLE = "Проверка ввода"
    }
}
