package com.pwnall.note.vault

import com.pwnall.note.Strength
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Код восстановления обычного режима: его переписывают на бумагу и набирают обратно с телефонной клавиатуры. */
class RecoveryCodeTest {

    @Test
    fun `код — восемь групп по четыре знака без похожих букв, и годится как пароль`() {
        val code = String(PlainSecret.generate())
        assertTrue(code, Regex("[0-9a-hjkmnp-tv-z]{4}(-[0-9a-hjkmnp-tv-z]{4}){7}").matches(code))
        assertTrue(Strength.acceptable(code))
        assertNotEquals(code, String(PlainSecret.generate()))
    }

    @Test
    fun `переписанный от руки код приводится к точному`() {
        val code = String(PlainSecret.generate())
        val sloppy = code.uppercase().replace('-', ' ').replace('1', 'L').replace('0', 'O')
        assertEquals(code, PlainSecret.canonical(sloppy.toCharArray())?.let(::String))
        assertEquals(code, PlainSecret.canonical(code.replace("-", "").toCharArray())?.let(::String))
    }

    @Test
    fun `точный код и обычный пароль второй попытки не дают`() {
        val code = PlainSecret.generate()
        assertNull(PlainSecret.canonical(code))
        assertNull(PlainSecret.canonical("correct horse battery staple".toCharArray()))
        assertNull(PlainSecret.canonical(CharArray(0)))
        // Знак не из алфавита и лишняя группа — не код.
        assertNull(PlainSecret.canonical((String(code) + "-abcd").toCharArray()))
        assertNull(PlainSecret.canonical(String(code).replaceFirst(String(code)[0], 'u').toCharArray()))
    }
}
