package com.pwnall.note

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class SpacePrefsTest {
    @Test
    fun `новые версии не пишутся поверх непрочитанной истории и не пропадают`() {
        assertEquals("r:1", Records.revisions("1", emptySet()))
        assertEquals("r:1", Records.revisions("1", setOf("n:1", "r:2")))
        assertEquals("r+:1", Records.revisions("1", setOf("r:1")))
        assertEquals("r++:1", Records.revisions("1", setOf("r:1", "r+:1")))
    }

    @Test fun `несохранённая настройка ждёт следующей записи`() {
        var woken = 0
        val prefs = SpacePrefs(mapOf("grid_view" to "true")).apply { onChange = { woken++ } }
        assertNull("менять было нечего", prefs.take())
        prefs["app_lock"] = "true"
        assertEquals(1, woken)
        assertNotNull(prefs.take())
        assertNull("второй раз то же не пишется", prefs.take())
        prefs.restore()
        assertNotNull("сбой записи правку не теряет", prefs.take())
        assertEquals("true", prefs["app_lock"])
    }

    @Test fun `после переноса под пароль замок включён, а обычный режим держит прежний выбор`() {
        assertEquals(listOf("true", "true", "true"), listOf(null, false, true).map { lockAfter(plain = false, old = it) })
        assertEquals(listOf(null, "false", "true"), listOf(null, false, true).map { lockAfter(plain = true, old = it) })
    }

    @Test fun `поверх непрочитанной записи настройки не ложатся`() {
        val prefs = SpacePrefs(emptyMap(), readOnly = true)
        prefs["app_lock"] = "true"
        assertNull(prefs.take())
    }
}
