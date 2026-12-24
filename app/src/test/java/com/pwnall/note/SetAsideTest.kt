package com.pwnall.note

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Хранилище, отложенное прерванным переносом: о нём спрашивают, пока человек не решил, и ни с чем другим не путают. */
class SetAsideTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun `о каждом отложенном хранилище спрашивают, пока его не решили оставить`() {
        listOf("vault", "vault.creating", "vault.migrating", "notes.db").forEach { folder.newFile(it) }
        fun asked(kept: String?) = setAside(folder.root, kept).map { it.name }
        assertEquals(emptyList<String>(), asked(null))

        folder.newFile("vault.set-aside-1700000000000")
        assertEquals(listOf("vault.set-aside-1700000000000"), asked(null))
        assertEquals(emptyList<String>(), asked("vault.set-aside-1700000000000"))

        // Отложилось ещё одно — о прежнем решении оно ничего не знает.
        folder.newFile("vault.set-aside-1800000000000")
        assertEquals(2, asked("vault.set-aside-1700000000000").size)
    }

    /** Уборка стирает из notes.xml всё, чего нет в списке: забытый в нём ключ — стёртое решение или стёртый секрет. */
    @Test fun `уборка прежних настроек знает каждый общий ключ новых`() {
        // Рабочий каталог юнит-тестов — модуль `app`. Общие ключи — те, что Prefs читает прямо из notes.xml.
        val source = File("src/main/java/com/pwnall/note/Security.kt").readText()
        val keys = Regex("""\bsp\.get\w+\("([^"]+)"""").findAll(source).map { it.groupValues[1] }.toSet()
        val attempts = "attempts_\$kind"
        assertEquals(keys - attempts + setOf("attempts_vault", "attempts_note"), Migration.KEPT)
    }
}
