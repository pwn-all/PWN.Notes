package com.pwnall.note

import androidx.compose.ui.geometry.Offset
import com.pwnall.note.ui.BOLD
import com.pwnall.note.ui.Backspace
import com.pwnall.note.ui.COLOURED
import com.pwnall.note.ui.HIGHLIGHT
import com.pwnall.note.ui.ITALIC
import com.pwnall.note.ui.Painted
import com.pwnall.note.ui.STRIKE
import com.pwnall.note.ui.UNDERLINE
import com.pwnall.note.ui.applyParagraphs
import com.pwnall.note.ui.backspaceAtStart
import com.pwnall.note.ui.fitTo
import com.pwnall.note.ui.highlightInk
import com.pwnall.note.ui.highlightRgb
import com.pwnall.note.ui.highlighted
import com.pwnall.note.ui.inkRgb
import com.pwnall.note.ui.inked
import com.pwnall.note.ui.inside
import com.pwnall.note.ui.moveBlock
import com.pwnall.note.ui.newTableRows
import com.pwnall.note.ui.offsets
import com.pwnall.note.ui.textRuns
import com.pwnall.note.ui.toggleMark
import com.pwnall.note.ui.typedRuns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * Что одно нажатие делает с заметкой: пометки набранного при переписывании слова клавиатурой,
 * упаковка цветов в пометку, backspace и перенос строк, прогоны прозы, подгонка рисунка под холст.
 */
class EditorInputLogicTest {

    private fun text(html: String) = Block(type = BlockType.TEXT, html = html)

    @Test
    fun `повторная отправка того же слова не трогает пометки`() {
        // Клавиатура в конце набора отдаёт слово ещё раз целиком: пометки остаются по буквам,
        // а выбранное в тулбаре подчёркивание не ложится ни на одну.
        val runs = typedRuns("abcd", "abcd", longArrayOf(BOLD, BOLD, 0, ITALIC), UNDERLINE)

        assertEquals(listOf(Painted(0, 2, BOLD), Painted(2, 3, 0), Painted(3, 4, ITALIC)), runs)
    }

    @Test
    fun `стёртая буква не сбивает пометку остатка`() {
        assertEquals(listOf(Painted(0, 5, BOLD)), typedRuns("любовь", "любов", LongArray(6) { BOLD }, 0))
        assertEquals(emptyList<Painted>(), typedRuns("abc", "", LongArray(3), BOLD))
    }

    @Test
    fun `автозамена меняет букву, а пометка остального слова остаётся`() {
        val bold = LongArray(5) { BOLD }
        assertEquals(listOf(Painted(0, 5, BOLD)), typedRuns("hello", "Hello", bold, BOLD))
        // Жирный уже сняли: заглавная — новый знак и берёт тулбар, хвост слова — свои пометки.
        assertEquals(listOf(Painted(0, 1, 0), Painted(1, 5, BOLD)), typedRuns("hello", "Hello", bold, 0))
        assertEquals(listOf(Painted(0, 3, ITALIC)), typedRuns("teh", "the", LongArray(3) { ITALIC }, ITALIC))
    }

    @Test
    fun `совпавший только хвост сохраняет свои пометки`() {
        val runs = typedRuns("bc", "abc", longArrayOf(ITALIC, ITALIC), BOLD)

        assertEquals(listOf(Painted(0, 1, BOLD), Painted(1, 3, ITALIC)), runs)
    }

    @Test
    fun `пометок меньше, чем букв, — недостающее берётся из тулбара`() {
        val runs = typedRuns("abc", "abcd", longArrayOf(BOLD), ITALIC)

        assertEquals(listOf(Painted(0, 1, BOLD), Painted(1, 4, ITALIC)), runs)
    }

    @Test
    fun `граница пометки не режет эмодзи пополам`() {
        // У 😀 и 😁 общая старшая половина пары, у 😀 и 🨀 — младшая. Кусок, оборванный посреди
        // пары, Html.toHtml молча выбрасывает — и эмодзи пропадает из сохранённой заметки.
        val swaps = listOf("😀" to "😁", "😀" to "🨀")
        for ((old, new) in swaps) {
            val runs = typedRuns(old, new, LongArray(old.length) { BOLD }, 0)
            val cuts = runs.map { it.to }.dropLast(1)
            assertTrue("$old -> $new: $runs", cuts.none { Character.isSurrogatePair(new[it - 1], new[it]) })
        }
    }

    @Test
    fun `цвет с альфой из Compose не протекает в соседние биты`() {
        // Color.toArgb() отдаёт отрицательный Int: альфа не должна попасть ни в цвет, ни во флаги.
        val lit = highlighted(0xFFFF8A80.toInt())
        // Тот же цвет без альфы (из html) обязан дать ту же пометку: иначе куски не склеятся.
        assertEquals(highlighted(0xFF8A80), lit)
        assertEquals(0xFF8A80, highlightRgb(lit))
        assertEquals(HIGHLIGHT, lit and 0xFF)
        assertNull(inkRgb(lit))

        val red = inked(0, 0xFFE53935.toInt())
        assertEquals(inked(0, 0xE53935), red)
        assertEquals(0xE53935, inkRgb(red))
        assertEquals(COLOURED, red and 0xFF)
        assertEquals(0, highlightRgb(red))
    }

    @Test
    fun `выделение и цвет букв лежат каждый в своих битах`() {
        val both = inked(highlighted(0x123456), 0xABCDEF)
        assertEquals(0x123456, highlightRgb(both))
        assertEquals(0xABCDEF, inkRgb(both))
        assertEquals(HIGHLIGHT or COLOURED, both and 0xFF)

        assertNull(inkRgb(highlighted(0xFFFFFF)))
        assertEquals(0, highlightRgb(inked(0, 0xFFFFFF)))
        // Новый цвет букв заменяет прежний, а не смешивается с ним.
        assertEquals(0x0000FF, inkRgb(inked(inked(0, 0xFF0000), 0x0000FF)))
    }

    @Test
    fun `подчёркивание и зачёркивание переключаются, не задевая цветов`() {
        val marked = inked(highlighted(0xFF8A80) or BOLD, 0x00FF00)
        for (style in listOf(UNDERLINE, STRIKE)) {
            val on = toggleMark(marked, style)
            assertNotEquals(marked, on)
            assertEquals(0xFF8A80, highlightRgb(on))
            assertEquals(0x00FF00, inkRgb(on))
            assertEquals(marked, toggleMark(on, style))
        }
    }

    @Test
    fun `буквы читаются на чёрном и на белом выделении`() {
        assertEquals(0xFFFFFF, highlightInk(0x000000))
        assertEquals(HIGHLIGHT_FG, highlightInk(0xFFFFFF))
    }

    @Test
    fun `backspace склеивает прозу с заголовком и цитатой`() {
        assertEquals(
            Backspace.Merge(into = 0, from = 1, html = "Шапкахвост", caret = 5),
            backspaceAtStart(listOf(Block(type = BlockType.HEAD, html = "Шапка"), text("хвост")), 1),
        )
        assertEquals(
            Backspace.Merge(into = 0, from = 1, html = "qx", caret = 1),
            backspaceAtStart(listOf(Block(type = BlockType.QUOTE, html = "q"), text("x")), 1),
        )
    }

    @Test
    fun `backspace в начале заголовка, цитаты и нумерации сперва снимает тип`() {
        for (type in listOf(BlockType.HEAD, BlockType.QUOTE, BlockType.NUMBER)) {
            assertEquals(type.name, Backspace.Demote(1), backspaceAtStart(listOf(text("a"), Block(type = type, html = "b")), 1))
        }
    }

    @Test
    fun `под таблицей и кодом склейки нет, строка из пробелов убирает сам блок`() {
        // Пробелы на экране не видны: для человека это та же пустая строка.
        val table = Block(type = BlockType.TABLE, rows = newTableRows())
        assertEquals(Backspace.DropPrevious(0), backspaceAtStart(listOf(table, text("  ")), 1))
        assertEquals(Backspace.None, backspaceAtStart(listOf(Block(type = BlockType.CODE, html = "x"), text("y")), 1))
    }

    @Test
    fun `шов склейки считается в буквах поля, а не в сущностях разметки`() {
        // Html.toHtml хранит всё не-ASCII числовыми сущностями, а поле ввода меряет UTF-16.
        assertEquals(
            Backspace.Merge(into = 0, from = 1, html = "&#1087;&#1077;&#1088;x", caret = 3),
            backspaceAtStart(listOf(text("&#1087;&#1077;&#1088;"), text("x")), 1),
        )
        fun caretAfter(previous: String) =
            (backspaceAtStart(listOf(text(previous), text("x")), 1) as Backspace.Merge).caret
        assertEquals(2, caretAfter("&#128512;"))
        assertEquals(2, caretAfter("😀"))
        assertEquals(4, caretAfter("a&nbsp; b"))
        assertEquals(2, caretAfter("<b>a</b>&amp;"))
        assertEquals(3, caretAfter("a&amp;b"))
        assertEquals(2, caretAfter("<a href=\"u\">ab</a>"))
    }

    @Test
    fun `строка едет вниз, а за пределы списка её не сдвинуть`() {
        val (a, b, c) = listOf(text("a"), text("b"), text("c"))
        val blocks = mutableListOf(a, b, c)
        assertTrue(moveBlock(blocks, 0, down = true))
        assertEquals(listOf(b, a, c), blocks)

        assertFalse(moveBlock(blocks, -1, down = true))
        assertFalse(moveBlock(blocks, 3, down = false))
        assertEquals(listOf(b, a, c), blocks)
    }

    @Test
    fun `отмеченная прозаическая строка живёт отдельным прогоном`() {
        assertEquals(emptyList<IntRange>(), textRuns(emptyList()))
        val blocks = listOf(text("a"), text("b").copy(done = true), text("c"))

        assertEquals(listOf(0..0, 1..1, 2..2), textRuns(blocks))
    }

    @Test
    fun `прогоны делят заметку без пропусков и повторов, и проза в них не дробится`() {
        // На этом держится вся вёрстка редактора: каждая строка рисуется ровно один раз.
        val random = Random(7)
        val types = listOf(BlockType.TEXT, BlockType.TEXT, BlockType.TEXT, BlockType.HEAD, BlockType.BULLET, BlockType.IMAGE)
        repeat(500) {
            val blocks = List(random.nextInt(13)) {
                Block(type = types.random(random), align = Align.entries.random(random), done = random.nextInt(5) == 0)
            }
            fun prose(i: Int) = blocks[i].type == BlockType.TEXT && !blocks[i].done
            fun joinable(i: Int, j: Int) = prose(i) && prose(j) && blocks[i].align == blocks[j].align
            val runs = textRuns(blocks)

            assertEquals(blocks.indices.toList(), runs.flatten())
            runs.filter { it.first < it.last }.forEach { run ->
                assertTrue("$run в ${blocks.map { it.type }}", run.all { joinable(run.first, it) })
            }
            runs.zipWithNext { a, b -> assertFalse("$a и $b можно слить", joinable(a.last, b.first)) }
        }
    }

    @Test
    fun `абзацы без прогона заводят блоки, пустое поле оставляет первый id`() {
        val fresh = applyParagraphs(emptyList(), listOf("a", "b"))
        assertEquals(listOf(BlockType.TEXT, BlockType.TEXT), fresh.map { it.type })
        assertEquals(listOf(Align.START, Align.START), fresh.map { it.align })
        assertNotEquals(fresh[0].id, fresh[1].id)

        val run = listOf(text("раз"), text("два"))
        val emptied = applyParagraphs(run, emptyList()).single()
        assertEquals(run[0].id, emptied.id)
        assertEquals("", emptied.html)
    }

    @Test
    fun `точки штриха идут парами, оборванная пара отбрасывается`() {
        assertEquals(emptyList<Offset>(), Stroke(points = emptyList()).offsets())
        assertEquals(listOf(Offset(1f, 2f), Offset(3f, 4f)), Stroke(points = listOf(1f, 2f, 3f, 4f)).offsets())
        // Чужие или битые данные синхронизации: лишний x без пары не должен ронять ни экран, ни PNG.
        assertEquals(listOf(Offset(1f, 2f)), Stroke(points = listOf(1f, 2f, 3f)).offsets())
    }

    @Test
    fun `рисунок без размера или на неизмеренном холсте остаётся как есть`() {
        val strokes = listOf(Stroke(points = listOf(1f, 2f)))
        val legacy = Sketch(width = 0f, height = 0f, strokes = strokes)
        assertSame(legacy, legacy.fitTo(500f, 500f))

        val sized = Sketch(width = 100f, height = 100f, strokes = strokes)
        assertSame(sized, sized.fitTo(0f, 0f))
        // Разница меньше процента — не повод пересчитывать каждую точку.
        val big = Sketch(width = 1000f, height = 1000f, strokes = strokes)
        assertSame(big, big.fitTo(1005f, 2000f))
    }

    @Test
    fun `повёрнутый холст ужимает вышедшее за край один раз`() {
        val tall = listOf(Stroke(width = 4f, points = listOf(100f, 100f, 900f, 1_800f)), Stroke(points = listOf(10f, 20f)))
        val turned = tall.inside(1_800f, 900f)
        assertEquals(listOf(50f, 50f, 450f, 900f), turned.first().points)
        assertEquals(2f, turned.first().width, 0.001f)
        assertEquals(listOf(5f, 10f), turned.last().points)
        // Обратно и снова боком — всё уже внутри: рисунок не мельчает с каждым поворотом.
        assertSame(turned, turned.inside(900f, 1_800f).inside(1_800f, 900f))
        assertSame("холст ещё не измерен", tall, tall.inside(0f, 0f))
        // И на полпроцента: вышедшая за край точка была бы обрезана.
        assertEquals(1_791f, tall.inside(900f, 1_791f).first().points[3], 0.01f)
        assertEquals(emptyList<Stroke>(), emptyList<Stroke>().inside(100f, 100f))
    }

    @Test
    fun `на холсте другой формы рисунок ужимается по тесной стороне`() {
        val sketch = Sketch(
            width = 100f,
            height = 200f,
            strokes = listOf(Stroke(color = 7, eraser = true, width = 4f, points = listOf(100f, 200f))),
        )
        val fitted = sketch.fitTo(50f, 400f)

        val stroke = fitted.strokes.single()
        assertEquals(listOf(50f, 100f), stroke.points)
        assertEquals(2f, stroke.width, 0.001f)
        assertTrue(stroke.eraser)
        assertEquals(7, stroke.color)
        assertEquals(50f, fitted.width, 0.001f)
        assertEquals(400f, fitted.height, 0.001f)
    }
}
