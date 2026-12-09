package com.pwnall.note

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Черновики от 2.10.0: когда о несохранённом надо сказать в редакторе. */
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
}
