package com.pwnall.note

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Грамматика вывода git: по ней история печатает хэши, заголовки кусков и полоску правок.
 *
 * Эталоны сняты с настоящего git 2.50, а не выведены из головы: `git hash-object` и
 * `git diff -U0` на тех же входных данных дают ровно то, что здесь записано.
 */
class GitFormatTest {

    // ── Объекты ──────────────────────────────────────────────────────────────────────────────

    @Test
    fun `пустой блоб даёт известный хэш git`() {
        assertEquals(EMPTY_BLOB, blobId(emptyList()))
    }

    @Test
    fun `непустой блоб заканчивается переводом строки`() {
        // `printf 'a\n' | git hash-object --stdin`
        assertEquals("78981922613b2afb6025042ff6bd878ac1994e85", blobId(listOf("a")))
        assertEquals("a\n", blobText(listOf("a")))
    }

    @Test
    fun `хэш версии не меняется от запуска к запуску`() {
        val versions = listOf(
            GitCommit(2_000_000L, "Список", listOf("молоко", "хлеб")),
            GitCommit(1_000_000L, "Список", listOf("молоко")),
        )

        assertEquals(commitChain(versions), commitChain(versions))
    }

    @Test
    fun `коммит зависит от родителя, а не только от тела`() {
        val body = listOf("молоко")
        val alone = commitChain(listOf(GitCommit(1_000L, "Список", body)))
        val child = commitChain(
            listOf(GitCommit(2_000L, "Список", body), GitCommit(1_000L, "Список", body)),
        )

        // Тело одно и то же, а коммиты разные: у второго есть родитель.
        assertTrue(alone[0] != child[0])
    }

    @Test
    fun `сокращение хэша не короче семи знаков`() {
        assertEquals(HASH_MIN, abbrev(listOf("0123456789abcdef", "fedcba9876543210")))
    }

    @Test
    fun `сокращение растёт, пока префиксы не разойдутся`() {
        assertEquals(8, abbrev(listOf("abcdef01", "abcdef02")))
        assertEquals(9, abbrev(listOf("abcdef011", "abcdef012")))
    }

    @Test
    fun `повторённый хэш не удлиняет сокращение`() {
        // Две версии с одинаковым телом делят один блоб. Считай мы их разными — сокращение
        // не разошлось бы никогда, и в колонке стояли бы все сорок знаков.
        assertEquals(HASH_MIN, abbrev(listOf("abcdef0123", "abcdef0123")))
    }

    // ── Пути ─────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `кириллица в пути не экранируется`() {
        assertEquals("Список покупок.md", quotePath("Список покупок"))
    }

    @Test
    fun `кавычка и обратная косая в пути экранируются`() {
        assertEquals("\"a\\\"b\\\\c.md\"", quotePath("a\"b\\c"))
    }

    // ── Заголовки кусков ─────────────────────────────────────────────────────────────────────

    private fun headers(old: List<String>, new: List<String>, context: Int = CONTEXT): List<String> =
        patch(diffLines(old, new), context).filter { it.kind == PatchKind.HUNK }.map { it.text }

    @Test
    fun `заголовок куска опускает единичный счёт`() {
        assertEquals(listOf("@@ -1 +1 @@"), headers(listOf("a"), listOf("b")))
    }

    @Test
    fun `пустая сторона куска показывает строку перед правкой`() {
        // git diff -U0: «@@ -3 +2,0 @@» на удалении и «@@ -2,0 +3 @@» на вставке.
        assertEquals(
            listOf("@@ -3 +2,0 @@"),
            headers(listOf("a", "b", "c", "d"), listOf("a", "b", "d"), context = 0),
        )
        assertEquals(
            listOf("@@ -2,0 +3 @@"),
            headers(listOf("a", "b", "d"), listOf("a", "b", "X", "d"), context = 0),
        )
    }

    @Test
    fun `удаление всего файла даёт минус один плюс ноль ноль`() {
        assertEquals(listOf("@@ -1 +0,0 @@"), headers(listOf("a"), emptyList()))
    }

    @Test
    fun `куски сливаются через шесть неизменных строк и расходятся через семь`() {
        fun twoChanges(gap: Int): Int {
            val old = (1..40).map { "L$it" }
            val new = old.toMutableList()
            new[10] = "A"
            new[10 + gap + 1] = "B"
            return headers(old, new).size
        }

        assertEquals(1, twoChanges(5))
        assertEquals(1, twoChanges(6))
        assertEquals(2, twoChanges(7))
    }

    @Test
    fun `заголовок раздела берётся у ближайшего заголовка выше`() {
        val old = listOf("# Покупки", "молоко", "хлеб", "масло", "яйца", "джем")
        val new = old.toMutableList().also { it[4] = "яйца перепелиные" }

        val hunk = patch(diffLines(old, new)).first { it.kind == PatchKind.HUNK }

        assertEquals("# Покупки", hunk.heading)
    }

    @Test
    fun `заголовок раздела опускается, если он попал внутрь куска`() {
        val old = listOf("# Покупки", "молоко", "хлеб")
        val new = listOf("# Покупки", "молоко", "хлеб ржаной")

        val hunk = patch(diffLines(old, new)).first { it.kind == PatchKind.HUNK }

        // Кусок начинается с первой строки, заголовок внутри него — git не печатает ничего.
        assertEquals("", hunk.heading)
    }

    @Test
    fun `заголовок раздела не берётся из добавленной строки`() {
        // git ищет заголовок только в старой версии: того, что в ней ещё не появилось,
        // в шапке куска быть не может.
        val old = (1..40).map { "L$it" }
        val new = listOf("# Раздел") + old.toMutableList().also { it[29] = "правка" }

        val hunks = patch(diffLines(old, new)).filter { it.kind == PatchKind.HUNK }

        assertEquals(listOf("", ""), hunks.map { it.heading })
    }

    @Test
    fun `нумерация строк идёт по обе стороны и пропускает отсутствующую`() {
        val rows = patch(diffLines(listOf("a", "b", "c"), listOf("a", "B", "c")))
            .filter { it.kind != PatchKind.HUNK }

        assertEquals(
            listOf(
                Triple(PatchKind.CONTEXT, 1, 1),
                Triple(PatchKind.REMOVED, 2, 0),
                Triple(PatchKind.ADDED, 0, 2),
                Triple(PatchKind.CONTEXT, 3, 3),
            ),
            rows.map { Triple(it.kind, it.old, it.new) },
        )
    }

    @Test
    fun `совпавшие версии не дают ни одного куска`() {
        val lines = listOf("молоко", "хлеб")

        assertEquals(emptyList<PatchLine>(), patch(diffLines(lines, lines)))
    }

    // ── Полоска и итог ───────────────────────────────────────────────────────────────────────

    @Test
    fun `полоска правок повторяет арифметику git`() {
        assertEquals(14 to 7, statBar(added = 401, removed = 200, maxChange = 601, width = 21))
    }

    @Test
    fun `малая правка показывает по одному знаку с каждой стороны`() {
        assertEquals(1 to 1, statBar(added = 1, removed = 1, maxChange = 601, width = 21))
    }

    @Test
    fun `узкая правка не растягивается на всю полоску`() {
        // Настоящий git печатает «4 ++--», а не полоску во всю ширину.
        assertEquals(2 to 2, statBar(added = 2, removed = 2, maxChange = 4, width = 7))
    }

    @Test
    fun `переименование печатается стрелкой без фигурных скобок`() {
        assertEquals("Groceries.md => Grocery list.md", renamePath("Groceries.md", "Grocery list.md"))
    }

    @Test
    fun `совпавшие версии похожи на сто процентов`() {
        val lines = listOf("молоко", "хлеб")

        assertEquals(100, similarity(diffLines(lines, lines)))
        assertEquals(0, similarity(diffLines(lines, listOf("совсем", "другое"))))
    }
}
