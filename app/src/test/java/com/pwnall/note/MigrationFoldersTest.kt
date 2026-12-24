package com.pwnall.note

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * M-08: папка уходит только в пространства, чьи заметки в ней лежат; ничья — в самое секретное. Соседи по цепочке — только
 * из своего пространства.
 */
class MigrationFoldersTest {
    private val folders = listOf(
        Folder("work", "Работа", ""),
        Folder("plans", "Планы", "work"),
        Folder("secret", "Тайное", ""),
        Folder("empty", "Пустая", ""),
        Folder("loop-a", "А", "loop-b"),
        Folder("loop-b", "Б", "loop-a"),
    )
    private val noteFolders = mapOf("open" to "plans", "hidden" to "secret", "loose" to "", "looped" to "loop-a")
    private val targets = mapOf("open" to 0, "hidden" to 1, "loose" to 0, "looped" to 1)

    private fun ids(target: Int, last: Int = 1) = foldersFor(folders, noteFolders, targets, target, last).map { it.id }.toSet()

    @Test fun `обычное пространство не видит папок скрытых заметок`() {
        assertEquals(setOf("work", "plans"), ids(0))
    }

    @Test fun `секретное получает свои папки с предками и ничьи, цикл не вешает`() {
        assertEquals(setOf("secret", "empty", "loop-a", "loop-b"), ids(1))
    }

    @Test fun `цепочка не ведёт в другое пространство`() {
        val note = Note(id = "open", prevId = "loose", nextId = "hidden")
        assertEquals(note.copy(nextId = ""), note.amongOwn(targets))
        assertEquals(note.copy(id = "hidden", prevId = "", nextId = "looped"), note.copy(id = "hidden", nextId = "looped").amongOwn(targets))
        assertEquals("второго пространства нет — рвать нечего", note, note.amongOwn(targets.mapValues { 0 }))
        assertEquals("и заметки, которой уже нет, в цепочке нет", "", note.copy(prevId = "gone").amongOwn(targets).prevId)
    }

    @Test fun `одно пространство получает всё`() {
        assertEquals(folders.map { it.id }.toSet(), foldersFor(folders, noteFolders, targets.mapValues { 0 }, 0, 0).map { it.id }.toSet())
    }
}
