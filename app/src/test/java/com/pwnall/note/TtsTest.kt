package com.pwnall.note

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Разбор текста для чтения вслух: нарезка по длине и по письменности. */
class TtsTest {


    /** Ни один кусок не должен потеряться: движок обязан прочитать ровно то, что в заметке. */
    private fun spoken(text: String, fallback: String = "ru"): List<Spoken> =
        byScript(text, fallback).also {
            assertEquals("текст изменился", text, it.joinToString("") { part -> part.text })
        }

    @Test
    fun `цифры и знаки не уводят чтение в чужой голос`() {
        val parts = spoken("Встреча в 123 часа, кабинет №7 — не забыть!")

        assertEquals(1, parts.size)
        assertEquals("ru", parts[0].language)
    }

    /** Склейка строк на каждой смене письменности копировала бы прочитанное заново: на мегабайте — минуты. */
    @Test(timeout = 5_000)
    fun `длинный текст вперемешку режется за один проход`() {
        val text = "да ok ".repeat(200_000)
        assertEquals(listOf("ru"), spoken(text).map { it.language })
        assertEquals(text, chunk(text, 4_000).joinToString(""))
    }

    @Test
    fun `русский и английский читаются каждый своим голосом`() {
        val parts = spoken("Привет. Hello world, my friend")

        assertEquals(listOf("ru", "en"), parts.map { it.language })
        assertEquals("Привет. ", parts[0].text)
    }

    @Test
    fun `три письменности в одной заметке дают три языка`() {
        val parts = spoken("Заметка на русском. Some english words. 中文文本内容")

        assertEquals(listOf("ru", "en", "zh"), parts.map { it.language })
    }

    @Test
    fun `короткое вкрапление голос не меняет`() {
        val parts = spoken("Нажми OK и жди ответа")

        assertEquals(1, parts.size)
        assertEquals("ru", parts[0].language)
    }

    @Test
    fun `кириллицу читает язык интерфейса, а не всегда русский`() {
        assertEquals(listOf("uk"), byScript("Зустріч у четвер", "uk").map { it.language })
        assertEquals(listOf("ru"), byScript("Встреча в четверг", "ru").map { it.language })
    }

    @Test
    fun `текст без букв читается языком интерфейса`() {
        assertEquals(listOf("ru"), spoken("123 — 456!").map { it.language })
    }
}
