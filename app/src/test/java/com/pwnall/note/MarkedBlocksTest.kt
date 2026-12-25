package com.pwnall.note

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Пометки на самой заметке: по ним предпросмотр версии показывает правку прямо в строке,
 * а не парой «было — стало», как патч.
 */
class MarkedBlocksTest {

    private fun text(value: String) = Block(html = value)

    private fun marked(old: List<Block>, new: List<Block>): List<MarkedBlock> =
        markBlocks(new, diffLines(blockLines(old), blockLines(new)))

    /** Строка так, как её увидит глаз: вычеркнутое в «[]», вставленное в «{}». */
    private fun shown(row: MarkedBlock): String {
        if (!row.changed) return row.block.html
        val out = StringBuilder()
        for (i in row.text.indices) {
            if (row.gone.any { it.first == i }) out.append('[')
            if (row.came.any { it.first == i }) out.append('{')
            out.append(row.text[i])
            if (row.gone.any { it.last == i }) out.append(']')
            if (row.came.any { it.last == i }) out.append('}')
        }
        return out.toString()
    }

    @Test
    fun `неизменная версия не помечена ничем`() {
        val blocks = listOf(text("молоко"), text("хлеб"))

        assertTrue(marked(blocks, blocks).none { it.changed })
    }

    @Test
    fun `правка строки показывается одной строкой, а не парой`() {
        val rows = marked(
            old = listOf(text("купить торт")),
            new = listOf(text("купить торт на день рождения")),
        )

        // Одна строка, а не «было» и «стало» подряд.
        assertEquals(1, rows.size)
        assertEquals("купить торт{ на день рождения}", shown(rows[0]))
    }

    @Test
    fun `ушедшее и пришедшее слово стоят на своих местах в одной строке`() {
        val rows = marked(old = listOf(text("купить хлеб")), new = listOf(text("купить масло")))

        assertEquals(1, rows.size)
        assertEquals("купить [хлеб]{масло}", shown(rows[0]))
        assertEquals("рад [😀]{😁}", shown(marked(old = listOf(text("рад 😀")), new = listOf(text("рад 😁"))).single()))
    }

    @Test
    fun `появившаяся строка помечена целиком как пришедшая`() {
        val rows = marked(
            old = listOf(text("молоко"), text("хлеб")),
            new = listOf(text("молоко"), text("масло"), text("хлеб")),
        )

        assertEquals(listOf("молоко", "{масло}", "хлеб"), rows.map { shown(it) })
    }

    @Test
    fun `пропавшая строка возвращается на своё место вычеркнутой`() {
        val rows = marked(
            old = listOf(text("молоко"), text("масло"), text("хлеб")),
            new = listOf(text("молоко"), text("хлеб")),
        )

        assertEquals(listOf("молоко", "[масло]", "хлеб"), rows.map { shown(it) })
    }

    @Test
    fun `пропавший хвост возвращается в конец`() {
        val rows = marked(old = listOf(text("молоко"), text("хлеб")), new = listOf(text("молоко")))

        assertEquals(listOf("молоко", "[хлеб]"), rows.map { shown(it) })
    }

    @Test
    fun `две правки подряд разбираются парами, а не сваливаются в кучу`() {
        // Настоящий случай из истории: рядом изменились две строки, LCS отдаёт их прогоном
        // «два удалили, два добавили». Разбирать надо один к одному, иначе каждая строка
        // уезжает на свою и вычерк внутри строки пропадает.
        val rows = marked(
            old = listOf(text("Wef"), text("W wef 234"), text("W 3333 f"), text("We")),
            new = listOf(text("Wef"), text("W wef"), text("Wf"), text("We")),
        )

        assertEquals(
            // У второй пары общих слов нет вовсе, и честный вид один: старое вычеркнуто,
            // новое вставлено — но обе правки всё равно каждая в своей строке, а не вразнос.
            listOf("Wef", "W wef[ 234]", "[W 3333 f]{Wf}", "We"),
            rows.map { shown(it) },
        )
    }

    @Test
    fun `непарный прогон показывает строки по отдельности`() {
        // Двум ушедшим пришла одна: пары нет, и придумывать её нечего.
        val rows = marked(
            old = listOf(text("раз"), text("два"), text("три")),
            new = listOf(text("одна")),
        )

        assertEquals(listOf("[раз]", "[два]", "[три]", "{одна}"), rows.map { shown(it) })
    }

    @Test
    fun `многострочный блок помечается целиком по одной своей правке`() {
        // Внутрь набранного кода правку не вставить, поэтому блок помечается весь.
        val old = listOf(Block(type = BlockType.CODE, html = "раз\nдва"))
        val new = listOf(Block(type = BlockType.CODE, html = "раз\nтри"))

        val rows = marked(old, new)

        assertEquals(1, rows.size)
        assertTrue(rows[0].changed)
        assertTrue(rows[0].gone.isEmpty())
    }

    /** Метку строки рисует просмотр: в самом тексте она стояла бы второй раз, а у нумерованного — ещё и с чужим номером. */
    @Test
    fun `метка строки не входит в правку`() {
        for (type in listOf(BlockType.HEAD, BlockType.BULLET, BlockType.NUMBER, BlockType.CHECK, BlockType.QUOTE)) {
            fun row(value: String) = Block(type = type, html = value)
            val changed = marked(listOf(row("раз"), row("два"), row("три")), listOf(row("раз"), row("два"), row("три четыре")))
            assertEquals("$type", listOf("", "", "три четыре"), changed.map { it.text })
            assertEquals("$type", 1, changed.last().came.size)
            assertEquals("$type", listOf("", "новое"), marked(listOf(row("раз")), listOf(row("раз"), row("новое"))).map { it.text })
        }
        // Номера сдвинулись, а текст прежний — строка не помечена.
        fun item(value: String) = Block(type = BlockType.NUMBER, html = value)
        val shifted = marked(listOf(item("а"), item("б")), listOf(Block(type = BlockType.BULLET, html = "а"), item("б")))
        assertEquals(listOf("[1. ]а", "б"), shifted.map(::shown))
        assertFalse(marked(listOf(text("2024. Отчёт")), listOf(item("2024. Отчёт"))).single().changed)
        // Снятая галочка — правка: прежняя видна вычеркнутой.
        val check = Block(type = BlockType.CHECK, html = "дело")
        assertTrue(marked(listOf(check.copy(done = true)), listOf(check)).single().run { gone.isNotEmpty() && text.startsWith("☑") })
    }

    @Test
    fun `пустая таблица не останавливает разбор`() {
        // Такой блок не даёт ни одной строки, и ждать её очереди бесполезно.
        val new = listOf(Block(type = BlockType.TABLE), text("хлеб"))

        val rows = markBlocks(new, diffLines(listOf("хлеб"), blockLines(new)))

        assertEquals(2, rows.size)
        assertTrue(rows.none { it.changed })
    }
}
