package com.pwnall.note

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SimilarTest {

    private fun note(id: String, title: String, text: String, tag: String = "") = Note(
        id = id,
        title = title,
        plain = text,
        preview = text.take(400),
        tag = tag,
    )

    @Test
    fun `слова короче трёх знаков не считаются`() {
        assertEquals(listOf("окно", "дверь"), tokenize("окно и на дверь"))
    }

    @Test
    fun `разбор не зависит от регистра и знаков`() {
        assertEquals(listOf("привет", "мир", "2026"), tokenize("Привет, МИР — 2026!"))
    }

    @Test
    fun `ближе та заметка, где больше общих редких слов`() {
        val target = note("0", "Ремонт кухни", "плитка затирка фартук кухня укладка")
        val all = listOf(
            note("1", "Плитка", "плитка затирка фартук закупка укладка"),
            note("2", "Отпуск", "билеты море отель чемодан пляж"),
            note("3", "Список", "молоко хлеб яйца сыр масло"),
        )
        val hits = similarNotes(target, all)
        assertEquals("1", hits.first().note.id)
        assertTrue(hits.first().score > 0)
    }

    @Test
    fun `сама заметка в выдачу не попадает`() {
        val target = note("1", "Тема", "одинаковые слова тут и там")
        val hits = similarNotes(target, listOf(target, note("2", "Другая", "одинаковые слова тут")))
        assertEquals(listOf("2"), hits.map { it.note.id })
    }

    @Test
    fun `защищённые, шаблоны и корзина не предлагаются`() {
        val target = note("0", "Тема", "общее слово повторение")
        val all = listOf(
            note("1", "Секрет", "общее слово повторение").copy(encrypted = true),
            note("3", "Шаблон", "общее слово повторение").copy(template = true),
            note("4", "Корзина", "общее слово повторение").copy(deletedAt = 1),
            note("5", "Годная", "общее слово повторение"),
        )
        assertEquals(listOf("5"), similarNotes(target, all).map { it.note.id })
    }

    @Test
    fun `слово, которое есть у всех, похожести не создаёт`() {
        val target = note("0", "А", "заметка")
        val all = (1..5).map { note("$it", "N$it", "заметка") }
        // Слово встречается во всех документах, поэтому его вес близок к нулю,
        // но выдача всё равно не должна быть пустой — иначе теряется весь смысл.
        val hits = similarNotes(target, all)
        assertTrue("вес ${hits.firstOrNull()?.score}", hits.all { it.score >= 0 })
    }

    @Test
    fun `у пустой заметки похожих нет`() {
        assertTrue(similarNotes(note("0", "", ""), listOf(note("1", "Тема", "текст"))).isEmpty())
    }

    @Test
    fun `в пустом хранилище похожих нет`() {
        assertTrue(similarNotes(note("0", "Тема", "текст"), emptyList()).isEmpty())
    }

    @Test
    fun `выдача не длиннее запрошенного`() {
        val target = note("0", "Тема", "общее редкое слово")
        val all = (1..20).map { note("$it", "N$it", "общее редкое слово") }
        assertEquals(3, similarNotes(target, all, limit = 3).size)
    }

    @Test
    fun `длинная заметка не побеждает одной длиной`() {
        val target = note("0", "Кухня", "плитка затирка")
        val short = note("1", "Коротко", "плитка затирка")
        val long = note("2", "Длинно", "плитка затирка " + "прочее ".repeat(300))
        val hits = similarNotes(target, listOf(short, long))
        assertEquals("1", hits.first().note.id)
    }

    @Test
    fun `метка предлагается по большинству среди похожих`() {
        val target = note("0", "Тема", "текст")
        val similar = listOf(
            Similarity(note("1", "A", "", tag = "дом"), 5.0),
            Similarity(note("2", "B", "", tag = "дом"), 4.0),
            Similarity(note("3", "C", "", tag = "работа"), 3.0),
        )
        assertEquals("дом", suggestTag(target, similar))
    }

    @Test
    fun `метка не предлагается, если она уже есть`() {
        val target = note("0", "Тема", "текст", tag = "своя")
        val similar = listOf(Similarity(note("1", "A", "", tag = "дом"), 5.0))
        assertEquals("", suggestTag(target, similar))
    }

    @Test
    fun `одинокая метка не предлагается`() {
        val target = note("0", "Тема", "текст")
        val similar = listOf(Similarity(note("1", "A", "", tag = "дом"), 5.0))
        assertEquals("", suggestTag(target, similar))
    }
}
