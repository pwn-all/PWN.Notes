package com.pwnall.note

import org.junit.Assert.assertEquals
import org.junit.Test

/** Сравнение версий заметки: по нему история рисует «что придёт и что уйдёт». */
class DiffTest {

    @Test
    fun `одинаковые версии не показывают правок`() {
        val lines = listOf("раз", "два")
        val diff = diffLines(lines, lines)

        assertEquals(lines, diff.map { it.text })
        assertEquals(0, diff.count { it.kind != DiffKind.SAME })
    }

    @Test
    fun `вставленная строка помечается добавлением`() {
        val diff = diffLines(listOf("раз", "три"), listOf("раз", "два", "три"))

        assertEquals(
            listOf(DiffKind.SAME, DiffKind.ADDED, DiffKind.SAME),
            diff.map { it.kind },
        )
        assertEquals("два", diff[1].text)
    }

    @Test
    fun `изменённая строка читается как было и стало`() {
        val diff = diffLines(listOf("раз", "было"), listOf("раз", "стало"))

        assertEquals(
            listOf(DiffKind.SAME, DiffKind.REMOVED, DiffKind.ADDED),
            diff.map { it.kind },
        )
        assertEquals(listOf("раз", "было", "стало"), diff.map { it.text })
    }

    @Test
    fun `общая голова и хвост не строят таблицу`() {
        val old = (1..200).map { "L$it" }
        val new = old.toMutableList().also { it[100] = "правка" }

        val diff = diffLines(old, new)

        assertEquals(1, diff.count { it.kind == DiffKind.REMOVED })
        assertEquals(1, diff.count { it.kind == DiffKind.ADDED })
        assertEquals(old.size + 1, diff.size)
    }

    @Test
    fun `совпадение в хвосте отдаёт удаление перед добавлением`() {
        // Отрезание общего хвоста меняет порядок против прежнего «удалили, совпало, добавили».
        // Порядок закреплён здесь: на него опирается разбор пар при подсветке слов.
        val diff = diffLines(listOf("x", "a"), listOf("a", "a"))

        assertEquals(
            listOf(DiffKind.REMOVED, DiffKind.ADDED, DiffKind.SAME),
            diff.map { it.kind },
        )
        assertEquals(listOf("x", "a", "a"), diff.map { it.text })
    }

    @Test
    fun `пустая версия целиком добавление`() {
        val diff = diffLines(emptyList(), listOf("а", "б"))

        assertEquals(listOf(DiffKind.ADDED, DiffKind.ADDED), diff.map { it.kind })
        assertEquals(listOf("а", "б"), diffLines(listOf("а", "б"), emptyList()).map { it.text })
        assertEquals(DiffKind.REMOVED, diffLines(listOf("а"), emptyList()).single().kind)
    }
}
