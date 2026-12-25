package com.pwnall.note

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.pwnall.note.ui.CodeBlockView
import com.pwnall.note.ui.GrammarSheet
import com.pwnall.note.ui.NotesTheme
import com.pwnall.note.ui.TableBlockView
import com.pwnall.note.ui.applyFix
import com.pwnall.note.ui.newTableRows
import com.pwnall.note.ui.toSpanned
import com.pwnall.note.ui.toStoredHtml
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Блоки редактора сами по себе: таблица и код правят свой [Block] так, как их видно на экране,
 * а проверка текста не шлёт в модель код и таблицы и правит html, не сбивая пометок.
 */
@RunWith(AndroidJUnit4::class)
class EditorBlocksTest {

    @get:Rule
    val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val prefs = Prefs(context)
    private val model = prefs.grammarModel

    private var block by mutableStateOf(Block())
    private var deleted = false

    private fun text(id: Int) = context.getString(id)

    @After
    fun restoreModel() {
        prefs.grammarModel = model
    }

    private fun table(rows: List<List<String>>) {
        block = Block(type = BlockType.TABLE, rows = rows)
        compose.setContent { NotesTheme { TableBlockView(block, { block = it }, { deleted = true }) } }
    }

    private fun code() {
        block = Block(type = BlockType.CODE)
        compose.setContent { NotesTheme { CodeBlockView(block, { block = it }, { deleted = true }) } }
    }

    /** Ячейки таблицы по строкам, слева направо. */
    private val cells get() = compose.onAllNodes(hasSetTextAction())

    private fun rows() = compose.runOnIdle { block.rows }

    private fun shown(id: Int) =
        compose.onAllNodesWithText(text(id), substring = true).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun пустая_таблица_это_два_на_два_и_ввод_в_ячейку_её_сохраняет() {
        table(emptyList())
        cells.assertCountEquals(4)

        cells[0].performTextInput("Имя")

        assertEquals(listOf(listOf("Имя", ""), listOf("", "")), rows())
    }

    @Test
    fun строка_и_столбец_добавляются_пустыми() {
        table(listOf(listOf("a", "b")))

        compose.onNodeWithContentDescription(text(R.string.table_add_row)).performClick()
        assertEquals(listOf(listOf("a", "b"), listOf("", "")), rows())

        compose.onNodeWithContentDescription(text(R.string.table_add_column)).performClick()
        assertEquals(listOf(listOf("a", "b", ""), listOf("", "", "")), rows())
    }

    @Test
    fun удаляются_последняя_строка_и_последний_столбец() {
        val square = listOf(listOf("a", "b"), listOf("c", "d"))
        table(square)

        compose.onNodeWithText(text(R.string.table_delete_row)).performClick()
        assertEquals(listOf(listOf("a", "b")), rows())

        compose.runOnIdle { block = block.copy(rows = square) }
        compose.onNodeWithText(text(R.string.table_delete_column)).performClick()
        assertEquals(listOf(listOf("a"), listOf("c")), rows())
    }

    @Test
    fun последнюю_строку_и_последний_столбец_удалить_нечем() {
        table(listOf(listOf("x")))
        compose.onNodeWithText(text(R.string.table_delete_row)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.table_delete_column)).assertDoesNotExist()

        compose.runOnIdle { block = block.copy(rows = listOf(listOf("a", "b"))) }
        compose.onNodeWithText(text(R.string.table_delete_row)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.table_delete_column)).assertExists()
    }

    @Test
    fun удаление_столбца_в_рваной_таблице_не_трогает_короткие_строки() {
        // Такие строки приходят из импорта Markdown и HTML: там их никто не выравнивает.
        table(listOf(listOf("a", "b", "c"), listOf("d")))
        cells.assertCountEquals(6)

        compose.onNodeWithText(text(R.string.table_delete_column)).performClick()

        // Короткую строку вправе и дополнить пустыми: на экране это та же таблица.
        val padded = rows().map { it + List((2 - it.size).coerceAtLeast(0)) { "" } }
        assertEquals(listOf(listOf("a", "b"), listOf("d", "")), padded)
    }

    @Test
    fun ввод_в_недостающую_ячейку_дополняет_короткую_строку() {
        table(listOf(listOf("a", "b", "c"), listOf("d")))

        cells[5].performTextInput("X")

        assertEquals(listOf(listOf("a", "b", "c"), listOf("d", "", "X")), rows())
    }

    @Test
    fun тип_столбца_выбирается_в_меню_и_числа_подводятся_итогом() {
        table(listOf(listOf("Сумма"), listOf("100"), listOf("23")))

        compose.onNodeWithContentDescription(context.getString(R.string.table_column_menu, "Сумма")).performClick()
        compose.onNodeWithText(text(R.string.table_type_number)).performClick()

        assertEquals(ColumnType.NUMBER, compose.runOnIdle { block.table?.type(0) })
        compose.onNodeWithText("Σ", substring = true).assertTextContains("123", substring = true)
    }

    /** Календарь знает 1900–2100: дата раньше роняла окно выбора, и каждое касание ячейки — приложение. */
    @Test
    fun дата_вне_календаря_открывает_выбор_без_даты() {
        table(listOf(listOf("Битва"), listOf("1815-06-18")))
        compose.runOnIdle { block = block.copy(table = TableMeta(columns = listOf("date"))) }

        compose.onNodeWithText("1815", substring = true).performClick()

        compose.onNodeWithText(text(R.string.done)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.cancel)).performClick()
        assertEquals(listOf(listOf("Битва"), listOf("1815-06-18")), rows())
    }

    @Test
    fun под_сортировкой_и_фильтром_удаляется_нижняя_из_показанных_строк() {
        val rows = listOf(listOf("Задача", "Готово"), listOf("б", "x"), listOf("а", ""), listOf("в", "x"))
        table(rows)
        compose.runOnIdle {
            block = block.copy(table = TableMeta(columns = listOf("text", "check"), sort = 0, filter = 1, filterValue = TableMeta.CHECKED))
        }
        // Видны «б» и «в» — отмеченные, по алфавиту; «а» скрыта фильтром.
        compose.onNodeWithText("а").assertDoesNotExist()

        compose.onNodeWithText(text(R.string.table_delete_row)).performClick()

        assertEquals(listOf(listOf("Задача", "Готово"), listOf("б", "x"), listOf("а", "")), rows())
    }

    /** Таблица из чужого файла: все поля разом вешали приложение при каждом открытии заметки. */
    @Test
    fun большая_таблица_видна_порцией_а_сохраняется_вся() {
        val rows = List(20_000) { r -> listOf("$r", "b$r") }
        table(rows)
        // Порция — двести строк по две ячейки, и заголовок.
        cells.assertCountEquals(402)
        compose.onNodeWithText(text(R.string.more)).assertExists()

        compose.onNodeWithText(text(R.string.table_delete_row)).performSemanticsAction(SemanticsActions.OnClick)
        assertEquals("удалена нижняя из видимых", rows.filterIndexed { r, _ -> r != 200 }, rows())

        compose.onNodeWithContentDescription(text(R.string.table_add_row)).performSemanticsAction(SemanticsActions.OnClick)
        assertEquals("новая — в конце", listOf("", ""), rows()[19_999])
        cells.assertCountEquals(404)
    }

    @Test
    fun новая_строка_большой_таблицы_под_сортировкой_видна_и_заполняется() {
        table(List(1_000) { r -> listOf("a$r", "b$r") })
        compose.runOnIdle { block = block.copy(table = TableMeta(columns = listOf("text", "text"), sort = 0)) }
        cells.assertCountEquals(402)

        repeat(2) { compose.onNodeWithContentDescription(text(R.string.table_add_row)).performSemanticsAction(SemanticsActions.OnClick) }
        cells.assertCountEquals(406)
        cells[402].performTextInput("новое")

        assertEquals(listOf("новое", ""), rows()[1_000])
        cells.assertCountEquals(406)
    }

    /** Откат к версии меняет таблицу целиком: добавленного в ней нет, и показывать весь её хвост незачем. */
    @Test
    fun после_замены_таблицы_снова_видна_только_порция() {
        val rows = List(1_000) { r -> listOf("a$r", "b$r") }
        table(rows)
        compose.onNodeWithContentDescription(text(R.string.table_add_row)).performSemanticsAction(SemanticsActions.OnClick)
        cells.assertCountEquals(404)

        compose.runOnIdle { block = block.copy(rows = List(2_000) { r -> listOf("c$r", "d$r") }) }
        cells.assertCountEquals(402)
    }

    /** Ввод дополняет только свою строку: одна длинная среди тысяч коротких раздула бы таблицу в миллионы ячеек. */
    @Test
    fun ввод_в_рваную_таблицу_не_дополняет_чужих_строк() {
        table(listOf(listOf("a", "b", "c"), listOf("1"), listOf("2")))

        cells[4].performTextInput("x")

        assertEquals(listOf(listOf("a", "b", "c"), listOf("1", "x"), listOf("2")), rows())
    }

    @Test
    fun новый_столбец_широкой_таблицы_виден() {
        table(listOf(List(50) { "h$it" }))
        cells.assertCountEquals(50)

        compose.onNodeWithContentDescription(text(R.string.table_add_column)).performSemanticsAction(SemanticsActions.OnClick)
        cells.assertCountEquals(51)
    }

    /** Такую таблицу приносит только подделанная копия: ввод в неё закрывал приложение. */
    @Test
    fun таблица_без_единой_ячейки_принимает_ввод() {
        table(listOf(emptyList(), emptyList()))
        cells.assertCountEquals(4)

        cells[0].performTextInput("Имя")

        assertEquals(listOf(listOf("Имя", ""), listOf("", "")), rows())
    }

    @Test
    fun крестик_убирает_таблицу() {
        table(listOf(listOf("a")))

        compose.onNodeWithContentDescription(text(R.string.delete)).performClick()

        assertTrue(compose.runOnIdle { deleted })
    }

    @Test
    fun код_лежит_экранированным_а_в_поле_виден_как_набран() {
        code()
        compose.onNodeWithText(text(R.string.block_code)).assertExists()

        val typed = "if (a < b && c > d)"
        compose.onNode(hasSetTextAction()).performTextInput(typed)

        assertEquals("if (a &lt; b &amp;&amp; c &gt; d)", compose.runOnIdle { block.html })
        val field = compose.onNode(hasSetTextAction()).fetchSemanticsNode()
        assertEquals(typed, field.config[SemanticsProperties.EditableText].text)
        compose.onNodeWithText(text(R.string.block_code)).assertDoesNotExist()
    }

    @Test
    fun язык_кода_выбирается_из_меню_и_становится_ярлыком() {
        code()
        val kotlin = checkNotNull(langByKey("kotlin")).label

        compose.onNodeWithText(text(R.string.code_language_none)).performClick()
        compose.onNodeWithText(kotlin).performClick()

        assertEquals("kotlin", compose.runOnIdle { block.lang })
        // Один узел — сам ярлык: меню закрылось.
        compose.onAllNodesWithText(kotlin).assertCountEquals(1)
        compose.onAllNodesWithText(text(R.string.code_language_none)).assertCountEquals(0)

        compose.onNodeWithText(kotlin).performClick()
        compose.onNodeWithText(text(R.string.code_language_none)).performClick()
        assertEquals("", compose.runOnIdle { block.lang })
    }

    @Test
    fun крестик_убирает_блок_кода() {
        code()

        compose.onNodeWithContentDescription(text(R.string.delete)).performClick()

        assertTrue(compose.runOnIdle { deleted })
    }

    @Test
    fun проверка_без_модели_говорит_об_этом_и_не_закрывается() {
        prefs.grammarModel = null
        var dismissed = false
        compose.setContent {
            NotesTheme {
                GrammarSheet(prefs, listOf(Block(html = "teh cat")), onApply = { true }, onDismiss = { dismissed = true })
            }
        }

        compose.waitUntil(15_000) { shown(R.string.grammar_open_failed) }
        assertFalse(compose.runOnIdle { dismissed })
    }

    @Test
    fun код_таблицы_и_пустые_строки_на_проверку_не_идут() {
        // Модели нет: попади на проверку хоть один блок — окно сказало бы, что она не открылась.
        prefs.grammarModel = null
        var dismissed = false
        val blocks = listOf(
            Block(type = BlockType.CODE, html = "teh"),
            Block(type = BlockType.TABLE, rows = newTableRows()),
            Block(html = " "),
        )
        compose.setContent {
            NotesTheme { GrammarSheet(prefs, blocks, onApply = { true }, onDismiss = { dismissed = true }) }
        }

        compose.waitUntil(15_000) { shown(R.string.grammar_clean) }
        // Правок не было вовсе, поэтому окно само не закрывается — ему есть что сказать.
        assertFalse(compose.runOnIdle { dismissed })
    }

    // Редактор хранит буквы сущностями (&#1089;…): ожидаемое прогоняем тем же путём.
    private fun stored(html: String) = html.toSpanned().toStoredHtml()

    @Test
    fun запятая_после_ссылки_в_неё_не_входит_а_буква_внутри_входит() {
        assertEquals(
            stored("<a href=\"https://x.io\">сайт</a>, тут"),
            applyFix("<a href=\"https://x.io\">сайт</a> тут", Fix(4, 4, ","), ""),
        )
        assertEquals(stored("<a href=\"u\">axb</a>"), applyFix("<a href=\"u\">ab</a>", Fix(1, 1, "x"), ""))
    }

    @Test
    fun удаление_и_замена_части_слова_не_сбивают_жирный() {
        // «the the» → «the»: стирается хвост, и жирный сжимается до оставшегося слова.
        assertEquals(
            stored("I saw <b>the</b> cat"),
            applyFix("I saw <b>the the</b> cat", Fix(6, 13, "the"), "the the"),
        )
        // Меняется одна «п», а её жирный не покрывал — новая буква тоже не жирная.
        assertEquals(stored("<b>хле</b>б"), applyFix("<b>хле</b>п", Fix(0, 4, "хлеб"), "хлеп"))
    }

    @Test
    fun правка_за_концом_текста_отвергается() {
        assertNull(applyFix("кот", Fix(5, 8, "пёс"), "abc"))
    }
}
