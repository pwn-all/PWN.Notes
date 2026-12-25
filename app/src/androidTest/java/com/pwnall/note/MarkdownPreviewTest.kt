package com.pwnall.note

import android.content.Context
import android.widget.EditText
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performFirstLinkClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.core.content.edit
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.matcher.ViewMatchers.isAssignableFrom
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.pwnall.note.ui.BlockMarks
import com.pwnall.note.ui.MarkdownPreview
import com.pwnall.note.ui.NotesTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.random.Random

/**
 * Готовый вид разметки: маркеры, сноски, формулы, схемы и пометки истории рисуются из блоков
 * и не роняют экран ни на какой заметке, а переключение режимов редактора не теряет текст.
 */
@RunWith(AndroidJUnit4::class)
class MarkdownPreviewTest {

    @get:Rule
    val compose = createEmptyComposeRule()

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun text(id: Int) = context.getString(id)

    private var blocks by mutableStateOf(emptyList<Block>())

    /**
     * Своё окно под один компонент. Содержимое ставится через [compose]: исключение из
     * композиции тогда приходит в тест, а не роняет процесс со всеми тестами класса.
     * Прокрутка — как в истории: длинная заметка раскладывается целиком, а не обрезается.
     */
    private fun show(content: @Composable () -> Unit) {
        var activity: ComponentActivity? = null
        ActivityScenario.launch(ComponentActivity::class.java).onActivity { activity = it }
        compose.runOnUiThread {
            checkNotNull(activity).setContent {
                NotesTheme { Column(Modifier.verticalScroll(rememberScrollState())) { content() } }
            }
        }
        compose.waitForIdle()
    }

    private fun preview(vararg shown: Block, marks: BlockMarks? = null) =
        show { MarkdownPreview(shown.toList(), null, marks) }

    private fun shown(text: String, substring: Boolean = false) =
        compose.onAllNodesWithText(text, substring).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun нумерация_начинается_заново_после_другой_строки() {
        preview(
            Block(type = BlockType.NUMBER, html = "раз"),
            Block(type = BlockType.NUMBER, html = "два"),
            Block(html = "разрыв"),
            Block(type = BlockType.NUMBER, html = "снова"),
        )

        compose.onAllNodesWithText("1.").assertCountEquals(2)
        compose.onAllNodesWithText("2.").assertCountEquals(1)
    }

    /** Сам знак «☑» из семантики убран: строку TalkBack читает по её состоянию. */
    private fun ticked(state: ToggleableState) = SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, state)

    @Test
    fun галочки_показаны_сделанными_и_несделанными() {
        preview(Block(type = BlockType.CHECK, html = "дело", done = true), Block(type = BlockType.CHECK, html = "ещё"))

        compose.onAllNodes(ticked(ToggleableState.On) and hasText("дело")).assertCountEquals(1)
        compose.onAllNodes(ticked(ToggleableState.Off) and hasText("ещё")).assertCountEquals(1)
    }

    @Test
    fun ссылка_на_сноску_становится_номером_а_определение_уходит_вниз() {
        preview(Block(html = "См.[^1]"), Block(html = "[^1]: пояснение"))

        assertTrue(shown("См.1"))
        assertTrue(shown("1."))
        assertTrue(shown("пояснение"))
        assertFalse(shown("[^1]", substring = true))
    }

    @Test
    fun адрес_без_скобок_нажимается_как_ссылка() {
        // Без схемы просмотр сперва спрашивает — и чужого приложения в тесте не открывает.
        preview(Block(html = "см. www.example.com."))
        compose.onNodeWithText("см. www.example.com.").performFirstLinkClick()
        compose.waitUntil(15_000) { shown(context.getString(R.string.open_link_ask, "www.example.com")) }
    }

    @Test
    fun схема_которую_не_разобрать_остаётся_кодом_а_блок_схема_рисуется() {
        preview(
            Block(type = BlockType.CODE, lang = MERMAID_LANG, html = escapeHtmlText("sequenceDiagram\nA->>B: hi")),
            Block(type = BlockType.CODE, lang = MERMAID_LANG, html = escapeHtmlText("graph TD\nA-->B")),
        )

        assertTrue(shown("A->>B: hi", substring = true))
        // Блок-схема — картинка на холсте, её исходника на экране нет.
        assertFalse(shown("graph TD", substring = true))
    }

    @Test
    fun формула_из_блока_math_собрана_без_знаков_tex() {
        preview(Block(type = BlockType.CODE, lang = MATH_LANG, html = "x^2"))

        assertTrue(shown("x2"))
    }

    @Test
    fun рваная_таблица_показывает_все_ячейки() {
        preview(Block(type = BlockType.TABLE, rows = listOf(listOf("a", "b"), listOf("1"))))

        listOf("a", "b", "1").forEach { assertTrue(it, shown(it)) }
    }

    /** Двадцать столбцов на ширине экрана — по букве в строке: такая таблица прокручивается вбок, а ячейки остаются широкими. */
    @Test
    fun широкая_таблица_прокручивается_вбок() {
        preview(Block(type = BlockType.TABLE, rows = listOf(List(20) { "столбец $it" }, listOf("x"))))

        val first = compose.onNodeWithText("столбец 0").fetchSemanticsNode().size.width
        assertTrue("$first", first >= 100 * context.resources.displayMetrics.density)
        compose.onNodeWithText("столбец 19").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun пометки_истории_меняют_только_изменённые_блоки() {
        val same = Block(html = "как было")
        val edited = Block(html = "стало")
        val table = Block(type = BlockType.TABLE, rows = listOf(listOf("ячейка")))
        val marks = BlockMarks(
            mapOf(
                // Пометка без правок ничего не меняет: блок показывается своим текстом.
                same.id to MarkedBlock(same, "лишнее"),
                edited.id to MarkedBlock(edited, "было стало", gone = listOf(0..3), came = listOf(5..9)),
                table.id to MarkedBlock(table, "", came = listOf(0..0)),
            )
        )

        preview(same, edited, table, marks = marks)

        assertTrue(shown("как было"))
        assertFalse(shown("лишнее"))
        assertTrue(shown("было стало"))
        assertFalse(shown("стало"))
        assertTrue(shown("ячейка"))
    }

    @Test
    fun обратная_косая_черта_в_конце_формулы_не_роняет_просмотр() {
        preview(
            Block(html = "a \$x^\\\$ b"),
            Block(type = BlockType.CODE, lang = MATH_LANG, html = "\\frac\\"),
            Block(html = "\$\$"),
            Block(html = "x_\\"),
            Block(html = "\$\$"),
        )

        assertTrue(shown("a ", substring = true))
    }

    @Test
    fun незакрытая_формула_не_глотает_таблицу_ниже() {
        preview(Block(html = "\$\$"), Block(html = "x"), Block(type = BlockType.TABLE, rows = listOf(listOf("ячейка"))))

        assertTrue(shown("ячейка"))
    }

    @Test
    fun длинная_схема_показывается_без_падения() {
        val chart = "graph TD\n" + (0 until 3000).joinToString("\n") { "N$it --> N${it + 1}" }

        preview(Block(type = BlockType.CODE, lang = MERMAID_LANG, html = escapeHtmlText(chart)), Block(html = "после схемы"))

        assertTrue(shown("после схемы"))
    }

    /** Куски, из которых собирается случайная заметка: всё, что просмотр разбирает сам. */
    private val pieces = listOf(
        "слово", "word", " ", "\n", "\n\n", "# ", "### ", "- ", "1. ", "- [ ] ", "- [x] ", "> ",
        "**", "*", "_", "~~", "==", "^", "~", "`", "<u>", "</u>", "&amp;", "&", "<", ">", "😀",
        "[ссылка](https://x.io)", "[[вики]]", "[", "]", "(", ")", "|", ":", "-", "12",
        "\$", "\$\$", "x^2", "a_{i}", "\\frac{1}{2}", "\\sqrt[3]{x}", "\\alpha", "\\left(", "{", "}",
        "[^1]", "[^1]: сноска\n", "[^", "```\n", "```kotlin\n", "```math\n", "```mermaid\n", "\\",
        "graph TD\n", "A-->B\n", "| a | b |\n", "| --- | --- |\n", "| 1 |\n",
    )

    @Test
    fun случайная_разметка_не_роняет_просмотр() {
        show { MarkdownPreview(blocks, null) }

        repeat(200) { seed ->
            val random = Random(seed)
            val markdown = buildString { repeat(random.nextInt(1, 40)) { append(pieces.random(random)) } }
            val checks = try {
                compose.runOnIdle { blocks = markdownToBlocks(markdown) }
                compose.waitForIdle()
                compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.ToggleableState)).fetchSemanticsNodes().size
            } catch (e: Throwable) {
                throw AssertionError("зерно $seed: $markdown", e)
            }
            // Ни одна галочка не пропала и не задвоилась: просмотр рисует каждый блок, что получил.
            val expected = preparePreview(blocks).blocks.count { it.type == BlockType.CHECK }
            assertEquals("зерно $seed: $markdown", expected, checks)
        }
    }

    // ------------------------------------------------------------------ режимы редактора

    /** Чистое приложение с новой пустой заметкой в редакторе — как в [NotesFlowTest] — или с готовой [note]. */
    private fun openNewNote(note: Note? = null) {
        context.getSharedPreferences("notes", Context.MODE_PRIVATE).edit {
            clear()
            putBoolean("onboarded", true)
        }
        runBlocking {
            val dao = Db.get(context).notes()
            dao.all().first().forEach { dao.delete(it) }
            note?.let { dao.put(it) }
        }
        File(context.filesDir, "media").deleteRecursively()
        ActivityScenario.launch(MainActivity::class.java)
        if (note == null) {
            // Первый кадр ждёт настроек и переноса данных — простоя Compose для этого мало.
            compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription(text(R.string.new_note)).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription(text(R.string.new_note)).performClick()
            compose.onNodeWithText(text(R.string.plain_note)).performClick()
        } else {
            compose.waitUntil(15_000) { compose.onAllNodes(hasContentDescription(note.title, substring = true)).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription(note.title, substring = true).performClick()
        }
        compose.waitUntil(15_000) {
            compose.onAllNodesWithContentDescription(text(R.string.bold)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun разметка_и_просмотр_не_теряют_содержимого_заметки() {
        openNewNote()
        compose.switchMode(R.string.mode_visual)
        val field = compose.onNode(hasSetTextAction() and !hasContentDescription(text(R.string.note_title_field)))
        // «*» вместо «-»: разметка, собранная заново из блоков, отличается от набранной — видно,
        // что её действительно пересобрали, а не оставили в поле как была.
        val typed = "* [ ] дело\n| a | b |\n| --- | --- |\n| 1 | 2 |"
        field.performTextInput(typed)

        compose.onNodeWithContentDescription(text(R.string.mode_preview)).performClick()
        compose.onAllNodes(ticked(ToggleableState.Off)).assertCountEquals(1)
        listOf("дело", "a", "b", "1", "2").forEach { assertTrue(it, shown(it)) }

        compose.onNodeWithContentDescription(text(R.string.mode_preview)).performClick()
        compose.switchMode(R.string.mode_markdown)
        compose.switchMode(R.string.mode_visual)

        // Разметка собрана заново из блоков — и совпадает с тем, что из набранного и получается.
        val expected = blocksToMarkdown(markdownToNoteBlocks(typed, emptyList())).trimEnd('\n')
        assertEquals(expected, field.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
    }

    /** Просмотр берёт бледный цвет у редактора: цвет темы на своём фоне заметки не прочесть. */
    @Test
    fun отмеченный_пункт_и_сноска_читаются_на_цветном_фоне() {
        val ground = Color(0xFF757575)
        openNewNote(
            Note(
                id = "coloured",
                title = "На цвете",
                body = listOf(
                    Block(type = BlockType.CHECK, html = "сделано", done = true),
                    Block(html = "строка[^1]"),
                    Block(html = "[^1]: примечание"),
                ).encode(),
                bgColour = ground.toArgb(),
                bgOpacity = 1f,
            ),
        )
        compose.switchMode(R.string.mode_visual)
        compose.onNodeWithContentDescription(text(R.string.mode_preview)).performClick()
        for (shown in listOf("сделано", "примечание")) {
            val layout = mutableListOf<TextLayoutResult>()
            val node = compose.onNodeWithText(shown, substring = true).fetchSemanticsNode()
            compose.runOnUiThread { node.config[SemanticsActions.GetTextLayoutResult].action!!(layout) }
            val (light, dark) = listOf(layout.first().layoutInput.style.color, ground).map { it.luminance() + 0.05f }.sortedDescending()
            assertTrue("«$shown» — ${light / dark}:1", light / dark >= 4.5f)
        }
    }

    @Test
    fun выровненная_строка_держит_визуальный_режим_до_согласия() {
        openNewNote()
        // Строка визуального режима — обычный EditText, Compose его не видит.
        onView(isAssignableFrom(EditText::class.java)).perform(click())
        compose.onNodeWithContentDescription(text(R.string.align_center)).performSemanticsAction(SemanticsActions.OnClick)

        compose.switchMode(R.string.mode_visual)
        compose.onNodeWithText(text(R.string.mode_markdown_align_lost)).assertExists()
        // Глаз просмотра есть только вне визуального режима.
        compose.onAllNodesWithContentDescription(text(R.string.mode_preview)).assertCountEquals(0)

        compose.onNodeWithText(text(R.string.mode_markdown)).performClick()
        compose.onAllNodesWithContentDescription(text(R.string.mode_preview)).assertCountEquals(1)
    }
}

/** Кнопка режима в панели заметки; на ней написан режим, в котором редактор сейчас. */
internal fun ComposeTestRule.switchMode(current: Int) {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    onNodeWithContentDescription(context.getString(R.string.more)).performClick()
    // Кнопка режима — в конце шторки и может не влезть в экран: жмём действием, а не пальцем.
    onNodeWithText(context.getString(current)).performSemanticsAction(SemanticsActions.OnClick)
    waitForIdle()
}
