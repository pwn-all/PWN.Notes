package com.pwnall.note

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Черновики от 2.10.0: когда о несохранённом надо сказать в редакторе; и какой текст откладывается версией. */
class DraftTest {

    @Test
    fun `черновик свежее заметки значит есть несохранённое`() {
        val saved = Revision(id = 1, noteId = "n", title = "", body = "", at = 100, draft = false)
        val draft = Revision(id = 2, noteId = "n", title = "", body = "", at = 300, draft = true)

        assertTrue(unsavedDraft(listOf(saved, draft), updatedAt = 200))
        // Черновик старше заметки — его уже перекрыли сохранением.
        assertFalse(unsavedDraft(listOf(saved, draft), updatedAt = 400))
        // Сохранённая версия свежее заметки бывает у отката, и отложенным это не считается.
        assertFalse(unsavedDraft(listOf(saved.copy(at = 900)), updatedAt = 200))
    }

    @Test
    fun `текст другого окна откладывается версией и без просьбы`() {
        val stored = Note(id = "n", body = "другое окно", updatedAt = 300)
        // Пишущие собирают запись нынешним временем: по её собственной дате чужую строку не узнать.
        val next = stored.copy(body = "это окно", updatedAt = System.currentTimeMillis())

        assertTrue(stored.keptUnder(next, seen = 300, revision = true))
        // Автосохранение поверх своей же записи версий не заводит.
        assertFalse(stored.keptUnder(next, seen = 300, revision = false))
        assertTrue(stored.keptUnder(next, seen = 200, revision = false))
        // Не сказал, что видел, — не видел ничего.
        assertTrue(stored.keptUnder(next, seen = null, revision = false))
        assertTrue(stored.keptUnder(stored.copy(title = "заголовок"), seen = 200, revision = false))
        // Текст прежний — откладывать нечего.
        assertFalse(stored.keptUnder(stored.copy(archived = true), seen = null, revision = true))
    }

    @Test
    fun `защиту меняют только поверх виденной строки`() {
        val stored = Note(id = "n", body = "другое окно", updatedAt = 300)
        val sealed = stored.copy(encrypted = true, salt = "соль", updatedAt = System.currentTimeMillis())

        assertTrue(stored.shieldedFrom(sealed, seen = 200))
        assertTrue(stored.shieldedFrom(sealed, seen = null))
        assertFalse(stored.shieldedFrom(sealed, seen = 300))
        assertFalse(stored.shieldedFrom(stored.copy(body = "это окно"), seen = 200))
    }
}
