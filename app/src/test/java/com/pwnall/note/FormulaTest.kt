package com.pwnall.note

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FormulaTest {

    @Test
    fun `команды становятся знаками`() {
        assertEquals("α + β ≤ γ", formulaText("""\alpha + \beta \le \gamma"""))
        assertEquals("∑ ∫ ∞ ≠ ×", formulaText("""\sum \int \infty \neq \times"""))
    }

    @Test
    fun `степень и индекс попадают на свои уровни`() {
        assertEquals(
            listOf(
                MathPart("x", MathLevel.BASE),
                MathPart("2", MathLevel.SUP),
                MathPart(" + y", MathLevel.BASE),
                MathPart("i", MathLevel.SUB),
            ),
            formulaParts("x^2 + y_i"),
        )
    }

    @Test
    fun `фигурные скобки группируют, но не печатаются`() {
        assertEquals("x", formulaParts("x^{10}")[0].text)
        assertEquals(MathPart("10", MathLevel.SUP), formulaParts("x^{10}")[1])
    }

    @Test
    fun `дробь идёт в строку, скобки — только когда нужны`() {
        assertEquals("a/b", formulaText("""\frac{a}{b}"""))
        assertEquals("(a+1)/2", formulaText("""\frac{a+1}{2}"""))
    }

    @Test
    fun `корень получает скобки по тому же правилу`() {
        assertEquals("√2", formulaText("""\sqrt{2}"""))
        assertEquals("√(x+1)", formulaText("""\sqrt{x+1}"""))
        assertEquals("∛8", formulaText("""\sqrt[3]{8}"""))
        assertEquals("√x", formulaText("""\sqrt[n]{x}"""))
        assertEquals("√[38", formulaText("""\sqrt[3{8}"""))
    }

    @Test
    fun `функции и текст остаются словами`() {
        assertEquals("sin(x) + ln(y)", formulaText("""\sin(x) + \ln(y)"""))
        assertEquals("скорость", formulaText("""\text{скорость}"""))
    }

    @Test
    fun `незнакомая команда остаётся видна`() {
        // Молча съесть её — соврать про формулу: человек должен заметить, что она не разобрана.
        assertTrue(formulaText("""\begin{matrix}""").contains("""\begin"""))
    }

    @Test
    fun `формула находится внутри строки`() {
        val marks = inlineMarks("Отсюда \$E = mc^2\$ и дальше")
        assertEquals(1, marks.size)
        assertEquals(InlineKind.MATH, marks[0].kind)
        assertEquals("E = mc^2", marks[0].text)
    }

    @Test
    fun `выключная формула отличается от строчной`() {
        val marks = inlineMarks("\$\$a^2 + b^2 = c^2\$\$")
        assertEquals(InlineKind.DISPLAY_MATH, marks.single().kind)
    }

    @Test
    fun `цены не превращаются в формулы`() {
        assertEquals(emptyList<InlineMark>(), inlineMarks("Билет $5 и кофе $3 сверху"))
        assertEquals(emptyList<InlineMark>(), inlineMarks("Цена $ 10 $ за штуку"))
    }

    @Test
    fun `ссылка на сноску тоже находится`() {
        val marks = inlineMarks("Утверждение[^1] и ещё одно[^два]")
        assertEquals(listOf("1", "два"), marks.map { it.text })
        assertTrue(marks.all { it.kind == InlineKind.FOOTNOTE })
    }
}
