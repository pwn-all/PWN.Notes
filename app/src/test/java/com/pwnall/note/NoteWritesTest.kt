package com.pwnall.note

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Строку заметки пишет одна функция — [write]: в ней правило двух окон, и о нём не забыть. Прямая запись в таблицу или
 * стирание мимо неё — это снова текст другого окна, пропавший без версии.
 */
class NoteWritesTest {

    @Test
    fun `заметки пишет и стирает одно место`() {
        val direct = Regex("""(?:\bdao|\bnotes\(\))\s*\.(?:put|delete|drop)\(""")
        // Рабочий каталог юнит-тестов — модуль `app`.
        val found = File("src/main/java").walkTopDown().filter { it.extension == "kt" }
            .flatMap { file -> file.readLines().filter { direct.containsMatchIn(it) }.map { file.name to it.trim() } }
            .toList()
        assertTrue("исходники не найдены из ${File("").absolutePath}", found.isNotEmpty())
        assertEquals(
            listOf(
                "Data.kt" to "if (next != stored) notes().put(next)",
                // Насовсем — после сверки лежащей строки с той, что решили стереть (erase).
                "NotesVm.kt" to "dao.drop(id)",
                // Чтение хранилища в пустую базу.
                "Vault.kt" to "db.notes().put(record.note.copy(bioWrapped = record.bioWrapped).readable())",
            ),
            found.sortedBy { it.first },
        )
    }

    /** Мимо [datedOver] ложится только присланная версия: часы, отставшие на любом другом пути, вернули бы прежний текст. */
    @Test
    fun `свою дату приносит только синхронизация`() {
        val found = File("src/main/java").walkTopDown().filter { it.extension == "kt" }
            .flatMap { file -> file.readLines().filter { "foreign = true" in it }.map { file.name to it.trim().substringBefore(" {") } }
            .toList()
        assertEquals(
            listOf(
                // Дату такой же заметки из описи другого телефона ([publish]).
                "Data.kt" to "write(note.id, Seen(), foreign = true)",
                "NotesVm.kt" to "db.write(note.id, Seen(old?.updatedAt), foreign = true)",
            ),
            found.sortedBy { it.first },
        )
    }
}
