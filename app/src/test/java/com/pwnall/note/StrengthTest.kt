package com.pwnall.note

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StrengthTest {

    @Test
    fun `ПИН принимается от восьми цифр, пароль — от восьми знаков`() {
        assertFalse(Strength.acceptable("1357924"))
        assertTrue(Strength.acceptable("13579246"))
        assertFalse(Strength.acceptable("abc1234"))
        assertTrue(Strength.acceptable("abc12345"))
        assertFalse(Strength.acceptable(""))
        assertTrue(Strength.isPin("00000000"))
        assertFalse(Strength.isPin("0000000a"))
    }

    @Test
    fun `буква, набранная с отдельным знаком, — та же одна буква`() {
        val (whole, parts) = "йёйёйё1" to "и\u0306е\u0308и\u0306е\u0308и\u0306е\u03081"
        assertFalse(Strength.acceptable(parts))
        assertEquals(Strength.of(whole).bits, Strength.of(parts).bits, 0.0)
    }

    @Test
    fun `без ПИНа цифры — тоже пароль, не короче восьми`() {
        assertFalse(Strength.acceptable("1234", pinAllowed = false))
        assertFalse(Strength.acceptable("۱۲۳۴۵۶۷", pinAllowed = false))
        assertTrue(Strength.acceptable("12345678", pinAllowed = false))
        assertTrue(Strength.acceptable("abc12345", pinAllowed = false))
    }

    @Test
    fun `восемь цифр — слабый, двенадцать случайных знаков — сильный`() {
        val pin = Strength.of("83920174")
        assertEquals(Strength.Level.WEAK, pin.level)
        assertTrue(pin.pin)
        assertEquals(26.6, pin.bits, 0.1)

        val fair = Strength.of("korova2019")
        assertEquals(Strength.Level.FAIR, fair.level)
        assertFalse(fair.pin)

        val strong = Strength.of("Tq7!vR2#pL9m")
        assertEquals(Strength.Level.STRONG, strong.level)
    }

    @Test
    fun `цифры любой письменности оцениваются как латинские — так их видит ключ`() {
        // Персидский «пароль» — тот же ПИН 13579246: слабый, с подсказкой про ПИН, а не средний из редких знаков.
        val persian = Strength.of("۱۳۵۷۹۲۴۶")
        assertEquals(Strength.of("13579246").bits, persian.bits, 0.0)
        assertEquals(Strength.Level.WEAK, persian.level)
        assertTrue(persian.pin)
        assertTrue(Strength.isPin("۱۳۵۷۹۲۴۶"))
        assertFalse(Strength.acceptable("۱۳۵۷۹۲۴"))
        assertTrue(Strength.acceptable("۱۳۵۷۹۲۴۶"))
        // Цифра адлам — два знака UTF-16, но одна цифра ключа: семь таких — ПИН из семи цифр, а не четырнадцать знаков.
        assertFalse(Strength.acceptable("𞥑𞥒𞥓𞥔𞥑𞥒𞥓"))
        assertTrue(Strength.acceptable("𞥑𞥒𞥓𞥔𞥑𞥒𞥓𞥔"))
        assertFalse(Strength.isPin("۱۳۵۷۹۲۴۶x"))
    }

    @Test
    fun `повторы и ряды не считаются за длину`() {
        assertTrue(Strength.of("11111111").bits < Strength.of("83920174").bits)
        assertTrue(Strength.of("12345678").bits < Strength.of("83920174").bits)
        assertTrue(Strength.of("abcdefgh").bits < Strength.of("hgcebafd").bits)
        assertEquals(Strength.Level.WEAK, Strength.of("aaaaaaaaaaaaaaaaaaaaaaaa").level)
    }

    @Test
    fun `время перебора растёт вдвое на бит`() {
        assertEquals(2.0, Strength.crackSeconds(1.0, 1.0), 0.0)
        assertEquals(Strength.crackSeconds(20.0) * 2, Strength.crackSeconds(21.0), 1e-6)
    }
}
