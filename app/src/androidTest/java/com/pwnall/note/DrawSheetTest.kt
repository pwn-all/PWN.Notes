package com.pwnall.note

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.click
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.pwnall.note.ui.ColourPicker
import com.pwnall.note.ui.DrawSheet
import com.pwnall.note.ui.NotesTheme
import com.pwnall.note.ui.TOUCH_TARGET
import com.pwnall.note.ui.rasterizeSketch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/**
 * Рисование: что жесты и панель [DrawSheet] кладут в рисунок, что отдаёт круг цветов
 * и какой PNG получается из штрихов.
 */
@RunWith(AndroidJUnit4::class)
class DrawSheetTest {

    @get:Rule
    val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun text(id: Int) = context.getString(id)

    private var got: Sketch? = null
    private var cancelled = false

    private fun draw(initial: Sketch = Sketch()) {
        compose.setContent {
            NotesTheme { DrawSheet(initial, onDone = { got = it }, onCancel = { cancelled = true }) }
        }
    }

    @Test
    fun уход_из_приложения_отдаёт_нарисованное() {
        val owner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }
        }
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                NotesTheme { DrawSheet(Sketch(), onDone = { got = it }, onCancel = { cancelled = true }) }
            }
        }
        tap()

        compose.runOnIdle { owner.lifecycle.currentState = Lifecycle.State.CREATED }

        assertEquals(1, compose.runOnIdle { got }?.strokes?.size)
        assertFalse(cancelled)
    }

    private fun tool(id: Int) = compose.onNodeWithContentDescription(text(id))

    @Test
    fun на_узком_экране_всем_инструментам_хватает_места() {
        draw()

        listOf(R.string.pen_colour, R.string.background_colour, R.string.line_width, R.string.eraser, R.string.undo_stroke, R.string.redo)
            .forEach { tool(it).assertWidthIsAtLeast(TOUCH_TARGET) }
    }

    /** Касание посередине экрана — это середина холста: над ним только заголовок, под ним панель. */
    private fun tap() = compose.onNode(isDialog()).performTouchInput { click(center) }

    private fun done(): Sketch {
        // Прошлый ответ стираем: иначе «Готово», которое не сработало, вернуло бы старый рисунок.
        compose.runOnIdle { got = null }
        tool(R.string.done).performClick()
        return checkNotNull(compose.runOnIdle { got })
    }

    private fun preset(number: Int) = SemanticsMatcher("готовый цвет $number") {
        it.config.getOrNull(SemanticsActions.OnClick)?.label == context.getString(R.string.ink_colour, number)
    }

    /** Цвет круга идёт через HSV туда и обратно: каналы вправе разойтись на единицу. */
    private fun assertColour(expected: Int, actual: Int) {
        for (shift in intArrayOf(24, 16, 8, 0)) {
            val want = (expected ushr shift) and 0xFF
            val have = (actual ushr shift) and 0xFF
            assertTrue("%08X вместо %08X".format(actual, expected), abs(want - have) <= 1)
        }
    }

    // ------------------------------------------------------------------ холст

    @Test
    fun пустой_рисунок_принять_и_отменить_нечего() {
        draw()

        tool(R.string.done).assertIsNotEnabled()
        tool(R.string.undo_stroke).assertIsNotEnabled()
        tool(R.string.redo).assertIsNotEnabled()
    }

    @Test
    fun касание_ставит_точку_из_двух_одинаковых_точек() {
        draw()

        tap()
        val sketch = done()

        val stroke = sketch.strokes.single()
        assertEquals(4, stroke.points.size)
        assertEquals(stroke.points[0], stroke.points[2])
        assertEquals(stroke.points[1], stroke.points[3])
        assertEquals(3f, stroke.width)
        // Нажим не менялся — толщины по точкам не хранятся.
        assertTrue(stroke.widths.isEmpty())
        assertFalse(stroke.eraser)
        assertEquals(0xFF4C8DFF.toInt(), stroke.color)
        assertTrue(sketch.width > 0f && sketch.height > 0f)
        assertEquals(0, sketch.background)
    }

    @Test
    fun толщина_и_ластик_ложатся_в_следующий_штрих() {
        draw()

        tool(R.string.line_width).performClick()
        tap()
        tool(R.string.eraser).performClick()
        tap()
        val (first, second) = done().strokes

        assertEquals(7f, first.width)
        assertFalse(first.eraser)
        assertEquals(7f, second.width)
        assertTrue(second.eraser)
    }

    @Test
    fun протяжка_даёт_линию_по_пути_пальца() {
        draw()

        compose.onNode(isDialog()).performTouchInput {
            swipe(center - Offset(150f, 0f), center + Offset(150f, 0f))
        }
        val stroke = done().strokes.single()

        assertTrue(stroke.points.size >= 4)
        val xs = stroke.points.filterIndexed { i, _ -> i % 2 == 0 }
        val ys = stroke.points.filterIndexed { i, _ -> i % 2 == 1 }
        assertTrue("$ys", ys.all { abs(it - ys[0]) < 1f })
        assertTrue("$xs", xs.max() - xs.min() > 200f)
    }

    @Test
    fun отмена_и_возврат_штрихов_а_новый_штрих_возврат_закрывает() {
        draw()
        tap()
        tap()

        tool(R.string.undo_stroke).performClick()
        assertEquals(1, done().strokes.size)
        tool(R.string.redo).performClick()
        assertEquals(2, done().strokes.size)

        tool(R.string.undo_stroke).performClick()
        tool(R.string.redo).assertIsEnabled()
        tap()
        tool(R.string.redo).assertIsNotEnabled()
        assertEquals(2, done().strokes.size)
    }

    @Test
    fun пустой_рисунок_закрывается_без_вопроса() {
        draw()

        tool(R.string.cancel).performClick()
        assertTrue(compose.runOnIdle { cancelled })
        compose.onAllNodesWithText(text(R.string.discard_drawing_q)).assertCountEquals(0)

        compose.runOnIdle { cancelled = false }
        Espresso.pressBack()
        assertTrue(compose.runOnIdle { cancelled })
        compose.onAllNodesWithText(text(R.string.discard_drawing_q)).assertCountEquals(0)
    }

    @Test
    fun нарисованное_выбрасывается_только_после_вопроса() {
        draw()
        tap()

        tool(R.string.cancel).performClick()
        compose.onNodeWithText(text(R.string.discard_drawing_q)).assertExists()
        compose.onNodeWithText(text(R.string.cancel)).performClick()
        compose.onAllNodesWithText(text(R.string.discard_drawing_q)).assertCountEquals(0)
        assertFalse(compose.runOnIdle { cancelled })
        tool(R.string.done).assertIsEnabled()

        // «Назад» спрашивает так же, как крестик.
        Espresso.pressBack()
        compose.onNodeWithText(text(R.string.discard_drawing_q)).assertExists()
        compose.onNodeWithText(text(R.string.delete)).performClick()
        assertTrue(compose.runOnIdle { cancelled })
    }

    @Test
    fun рисунок_с_большого_экрана_ужимается_под_холст() {
        val stroke = Stroke(width = 30f, points = listOf(0f, 0f, 20000f, 20000f))
        draw(Sketch(20000f, 20000f, strokes = listOf(stroke)))

        val sketch = done()

        assertTrue("${sketch.width}", sketch.width < 20000f)
        val fitted = sketch.strokes.single()
        assertTrue("${fitted.points}", fitted.points.max() <= maxOf(sketch.width, sketch.height) + 1f)
        assertTrue("${fitted.width}", fitted.width < 30f)
    }

    @Test
    fun цвет_пера_и_фона_берутся_из_круга() {
        draw()

        tool(R.string.pen_colour).performClick()
        compose.onNode(preset(3)).performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.done)).performClick()
        tool(R.string.background_colour).performClick()
        compose.onNode(preset(2)).performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.done)).performClick()
        tap()
        val sketch = done()

        assertColour(0xFF3DCB7A.toInt(), sketch.strokes.single().color)
        assertColour(0xFFFF5C7A.toInt(), sketch.background)
    }

    // ------------------------------------------------------------------ круг цветов

    private val picks = mutableListOf<Color?>()

    private fun picker(initial: Color?, allowTransparent: Boolean = true, opaque: Boolean = false, onReset: (() -> Unit)? = null) {
        compose.setContent {
            NotesTheme {
                ColourPicker(
                    initial = initial,
                    title = "Цвет",
                    allowTransparent = allowTransparent,
                    opaque = opaque,
                    onPick = { picks += it },
                    onReset = onReset,
                    onDismiss = {},
                )
            }
        }
    }

    private fun confirm(): Color? {
        compose.onNodeWithText(text(R.string.done)).performClick()
        return compose.runOnIdle { picks.single() }
    }

    @Test
    fun без_цвета_круг_открывается_прозрачным_и_отдаёт_null() {
        picker(initial = null)

        compose.onNode(isToggleable()).assertIsOn()
        assertNull(confirm())
    }

    @Test
    fun галочка_прозрачности_снимает_выбранный_цвет() {
        picker(initial = Color(0xFF4C8DFF))

        compose.onNode(isToggleable()).assertIsOff()
        compose.onNodeWithText(text(R.string.transparent)).performClick()

        assertNull(confirm())
    }

    @Test
    fun цвет_без_правки_возвращается_тем_же_вместе_с_прозрачностью() {
        picker(initial = Color(0x804C8DFF))

        assertColour(0x804C8DFF.toInt(), checkNotNull(confirm()).toArgb())
    }

    @Test
    fun готовый_цвет_снимает_прозрачность() {
        picker(initial = null)

        compose.onNode(preset(2)).performScrollTo().performClick()
        compose.onNode(isToggleable()).assertIsOff()

        assertColour(0xFFFF5C7A.toInt(), checkNotNull(confirm()).toArgb())
    }

    @Test
    fun яркость_в_ноль_даёт_чёрный() {
        picker(initial = Color(0xFF4C8DFF))

        // Первый ползунок — яркость, второй — прозрачность.
        compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo))[0]
            .performSemanticsAction(SemanticsActions.SetProgress) { it(0f) }

        assertEquals(0xFF000000.toInt(), checkNotNull(confirm()).toArgb())
    }

    @Test
    fun лишних_настроек_круг_не_показывает() {
        picker(initial = Color(0xFF4C8DFF), allowTransparent = false, opaque = true)

        compose.onNodeWithText(text(R.string.brightness)).assertExists()
        compose.onNodeWithText(text(R.string.transparent)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.opacity)).assertDoesNotExist()
        compose.onNodeWithText(text(R.string.colour_default)).assertDoesNotExist()
    }

    @Test
    fun сброс_к_цвету_темы_не_выбирает_цвет() {
        var reset = false
        picker(initial = Color(0xFF4C8DFF), onReset = { reset = true })

        compose.onNodeWithText(text(R.string.colour_default)).performClick()

        assertTrue(compose.runOnIdle { reset })
        assertTrue(compose.runOnIdle { picks.isEmpty() })
    }

    // ------------------------------------------------------------------ картинка

    private fun raster(sketch: Sketch): Bitmap {
        val png = checkNotNull(rasterizeSketch(sketch))
        return BitmapFactory.decodeByteArray(png, 0, png.size)
    }

    private val black = 0xFF000000.toInt()
    private val red = 0xFFFF0000.toInt()

    @Test
    fun без_краски_картинки_нет() {
        assertNull(rasterizeSketch(Sketch()))
        assertNull(rasterizeSketch(Sketch(strokes = listOf(Stroke(eraser = true, points = listOf(0f, 0f, 10f, 10f))))))
    }

    @Test
    fun картинка_обрезается_по_штрихам_с_полями() {
        // Поле — 24 и толщина самого толстого штриха: (200 - 100 + 2 · 28) × (0 + 2 · 28).
        val bitmap = raster(Sketch(strokes = listOf(Stroke(color = black, width = 4f, points = listOf(100f, 100f, 200f, 100f)))))

        assertEquals(156, bitmap.width)
        assertEquals(56, bitmap.height)
    }

    @Test
    fun фон_заливает_картинку_а_без_него_она_прозрачна() {
        val line = Stroke(color = black, width = 4f, points = listOf(100f, 100f, 200f, 100f))

        assertEquals(red, raster(Sketch(strokes = listOf(line), background = red)).getPixel(0, 0))
        assertEquals(0, raster(Sketch(strokes = listOf(line))).getPixel(0, 0) ushr 24)
    }

    @Test
    fun ластик_стирает_краску_но_не_фон() {
        val line = Stroke(color = black, width = 10f, points = listOf(0f, 50f, 100f, 50f))
        val eraser = Stroke(width = 20f, points = listOf(0f, 50f, 100f, 50f), eraser = true)
        // Поле 34: середина линии (50, 50) на картинке стоит в (84, 34).
        assertEquals(black, raster(Sketch(strokes = listOf(line), background = red)).getPixel(84, 34))

        assertEquals(red, raster(Sketch(strokes = listOf(line, eraser), background = red)).getPixel(84, 34))
    }

    @Test
    fun длинный_штрих_ужимается_до_предельной_стороны() {
        val bitmap = raster(Sketch(strokes = listOf(Stroke(color = black, points = listOf(0f, 0f, 10000f, 0f)))))

        assertTrue("${bitmap.width}×${bitmap.height}", maxOf(bitmap.width, bitmap.height) <= 2048)
        assertTrue(bitmap.height >= 1)
    }

    /** Есть ли краска в квадрате ±3 пикселя вокруг середины. */
    private fun paintedMiddle(bitmap: Bitmap): Boolean {
        val x = bitmap.width / 2
        val y = bitmap.height / 2
        return (x - 3..x + 3).any { i -> (y - 3..y + 3).any { j -> bitmap.getPixel(i, j) ushr 24 > 0 } }
    }

    @Test
    fun точка_от_касания_видна_на_картинке() {
        // Касание в редакторе хранится двумя одинаковыми точками.
        val dot = Stroke(color = black, width = 10f, points = listOf(50f, 50f, 50f, 50f))

        assertTrue(paintedMiddle(raster(Sketch(strokes = listOf(dot)))))
    }

    @Test
    fun точка_из_одной_пары_координат_видна_на_картинке() {
        // На холсте такой штрих рисуется кружком, и в картинке он должен остаться.
        val dot = Stroke(color = black, width = 10f, points = listOf(50f, 50f))

        assertTrue(paintedMiddle(raster(Sketch(strokes = listOf(dot)))))
    }
}
