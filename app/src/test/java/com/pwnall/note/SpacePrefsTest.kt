package com.pwnall.note

import com.pwnall.note.vault.Space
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

    @Test
    fun `история узнаётся по имени записи, где бы ни лежала`() {
        assertEquals(listOf("r:1", "r+:1", "r++:1"), Records.histories("1").take(3).toList())
        assertEquals(listOf("1", "1", "a:b"), listOf("r:1", "r++:1", "r:a:b").map(Records::historyOf))
        assertEquals(listOf(null, null, null, null), listOf("n:r", "f:r", "a:r.jpg", Records.PREFS_ID).map(Records::historyOf))
    }

    /** Стёртое уходит и рядом с повреждённой записью, а то, что ей ещё может быть нужно, — остаётся. */
    @Test
    fun `повреждённая запись держит только то, что могло быть её`() {
        val names = listOf("before.jpg", "after.jpg", "shared.jpg")
        val left = mapOf("n:1" to "", "r:2" to "\u0000\u0000\"media\":\"shared.jpg\"")
        val damaged = left.keys.toList()
        fun spared(own: Boolean, damaged: List<String>) = spared(names, own, setOf("after.jpg"), damaged, left::getValue)

        assertEquals(names, spared(own = false, emptyList()))
        // Чьё — неизвестно: ничьё наверняка только положенное после открытия.
        assertEquals(listOf("after.jpg"), spared(own = false, damaged))
        // Файлы стёртой заметки: остаётся тот, чьё имя ещё видно в другой.
        assertEquals(listOf("before.jpg", "after.jpg"), spared(own = true, damaged))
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

    @Test fun `непрочитанные настройки запрещают, а первая правка ложится вместе с запретами`() {
        val prefs = SpacePrefs(SpacePrefs.STRICT)
        assertNull("сами по себе поверх записи не ложатся", prefs.take())
        prefs["reminder_title"] = "true"
        val written = json.decodeFromString<Map<String, String>>((prefs.take() as Space.Change.Put).source.readBytes().decodeToString())
        assertEquals(mapOf("background_reminders" to "false", "reminder_title" to "true", "widget" to "false", "hide_recents" to "true"), written)
    }
}
