package com.pwnall.note

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Подсветка изменившихся слов: по ней патч отличает правку слова от переписанной строки. */
class WordDiffTest {

    /** Подсвеченные куски одной строки патча, как их увидит глаз. */
    private fun marks(was: String, now: String, kind: PatchKind): List<String> {
        val rows = emphasise(patch(diffLines(listOf(was), listOf(now))))
        val row = rows.first { it.kind == kind }
        return row.emphasis.map { row.text.substring(it.first, it.last + 1) }
    }

    @Test
    fun `подсветка находит только изменившееся слово`() {
        assertEquals(listOf("birthday "), marks("• buy a cake", "• buy a birthday cake", PatchKind.ADDED))
        assertEquals(emptyList<String>(), marks("• buy a cake", "• buy a birthday cake", PatchKind.REMOVED))
    }

    @Test
    fun `подсветка показывает и ушедшее, и пришедшее слово`() {
        assertEquals(listOf("хлеб"), marks("• хлеб", "• масло", PatchKind.REMOVED))
        assertEquals(listOf("масло"), marks("• хлеб", "• масло", PatchKind.ADDED))
    }

    @Test
    fun `эмодзи меняется целиком`() {
        assertEquals(listOf("😀"), marks("• рад 😀", "• рад 😁", PatchKind.REMOVED))
        assertEquals(listOf("😁"), marks("• рад 😀", "• рад 😁", PatchKind.ADDED))
    }

    @Test
    fun `непохожие строки не подсвечиваются по словам`() {
        assertEquals(
            emptyList<String>(),
            marks("молоко хлеб масло яйца", "совсем другая строка тут", PatchKind.ADDED),
        )
    }

    @Test
    fun `правка одних пробелов видна`() {
        // Пробелы — такое же слово, иначе правка отступа осталась бы невидимой.
        assertTrue(marks("а  б", "а б", PatchKind.ADDED).isNotEmpty())
    }

    @Test
    fun `прогоны разной длины не разбираются парами`() {
        val rows = emphasise(
            patch(diffLines(listOf("а", "б"), listOf("а изменилось"))),
        )

        assertTrue(rows.all { it.emphasis.isEmpty() })
    }
}
