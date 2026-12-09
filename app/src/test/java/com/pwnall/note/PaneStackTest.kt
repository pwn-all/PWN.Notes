package com.pwnall.note

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PaneStackTest {
    private val notes = listOf<Screen>(Screen.Notes)
    private fun editor(id: String) = Screen.Editor(id, null)

    @Test
    fun на_телефоне_заметка_ложится_поверх() {
        val stack = notes + editor("a")
        assertEquals(stack + editor("b"), stackFor(stack, editor("b"), twoPane = false))
    }

    @Test
    fun на_планшете_из_пустой_панели_заметка_встаёт_справа() {
        assertEquals(notes + editor("a"), stackFor(notes, editor("a"), twoPane = true))
    }

    @Test
    fun на_планшете_открытый_редактор_сначала_закрывается_сам() {
        assertNull(stackFor(notes + editor("a"), editor("b"), twoPane = true))
        assertNull(stackFor(notes + editor("a"), Screen.Unlock("b"), twoPane = true))
    }

    @Test
    fun на_планшете_та_же_заметка_не_переоткрывается() {
        val stack = notes + editor("a")
        assertEquals(stack, stackFor(stack, editor("a"), twoPane = true))
    }

    @Test
    fun на_планшете_ввод_пароля_заменяется_без_вопросов() {
        assertEquals(notes + editor("b"), stackFor(notes + Screen.Unlock("a"), editor("b"), twoPane = true))
    }
}
