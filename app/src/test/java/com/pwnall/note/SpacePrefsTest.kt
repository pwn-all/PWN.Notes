package com.pwnall.note

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class SpacePrefsTest {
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

    @Test fun `поверх непрочитанной записи настройки не ложатся`() {
        val prefs = SpacePrefs(emptyMap(), readOnly = true)
        prefs["app_lock"] = "true"
        assertNull(prefs.take())
    }
}
