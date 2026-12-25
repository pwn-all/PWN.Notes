package com.pwnall.note

import com.pwnall.note.ui.visibleCells
import com.pwnall.note.ui.visibleCount
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import java.text.Collator
import java.util.Locale

/**
 * Таблица как база ([TableMeta]): разбор значений по типу, порядок и отбор строк, итоги, правка столбцов
 * и то, что типы переживают формат заметки и правку разметкой.
 */
class TablesTest {

    private val root: Collator get() = Collator.getInstance(Locale.ROOT)

    private fun table(vararg data: String) = listOf(listOf("h")) + data.map { listOf(it) }

    private fun meta(type: ColumnType, sort: Int = -1, descending: Boolean = false, filter: Int = -1, value: String = "") =
        TableMeta(columns = listOf(type.key), sort = sort, descending = descending, filter = filter, filterValue = value)

    @Test fun numbers_are_read_as_people_type_them() {
        val ru = Locale.forLanguageTag("ru")
        val en = Locale.US
        val de = Locale.GERMANY
        assertEquals(BigDecimal("1234.5"), numberValue("1 234,5", ru))
        assertEquals(BigDecimal("1234.5"), numberValue("1,234.5", ru))
        assertEquals(BigDecimal("1234.5"), numberValue("1.234,5", en))
        assertEquals(BigDecimal("-3"), numberValue(" -3 ", ru))
        assertEquals(BigDecimal("1234"), numberValue("1 234", ru))
        assertEquals(BigDecimal("1000000"), numberValue("1,000,000", ru))
        assertEquals(BigDecimal("1000000"), numberValue("1.000.000", en))
        assertEquals(BigDecimal("1234.5"), numberValue("1\u066C234\u066B5", en))
        assertEquals(BigDecimal("1234.5"), numberValue("1’234.5", Locale.forLanguageTag("de-CH")))
        assertEquals(BigDecimal("-5"), numberValue("\u22125", ru))
        assertEquals(BigDecimal("-5"), numberValue("\u061C-5", en))
        assertEquals(BigDecimal("-5"), numberValue("\u200E\u22125", en))
        assertNull(numberValue("1\u066B2\u066B3", en))
        assertNull(numberValue(""))
        assertNull(numberValue("около десяти"))
    }

    @Test fun one_separator_is_read_by_the_phone_language() {
        assertEquals(BigDecimal("1000"), numberValue("1,000", Locale.US))
        assertEquals(BigDecimal("1.000"), numberValue("1,000", Locale.forLanguageTag("ru")))
        assertEquals(BigDecimal("1000"), numberValue("1.000", Locale.GERMANY))
        assertEquals(BigDecimal("1.5"), numberValue("1,5", Locale.US))
        assertEquals(BigDecimal("1.5"), numberValue("1.5", Locale.GERMANY))
        // Тысяч с нуля не пишут: это дробь на любом языке.
        assertEquals(BigDecimal("0.125"), numberValue("0,125", Locale.US))
        assertEquals(BigDecimal("-0.125"), numberValue("-0.125", Locale.GERMANY))
        assertEquals(BigDecimal("-100000"), numberValue("-100.000", Locale.GERMANY))
    }

    @Test fun exponents_and_endless_digits_are_text_not_numbers() {
        // Сумма по такой ячейке строила бы число из миллиарда цифр — заметка бы не открылась.
        assertNull(numberValue("1e999999999", Locale.US))
        assertNull(numberValue("1E5", Locale.US))
        assertNull(numberValue("9".repeat(41), Locale.US))
        assertEquals(BigDecimal("9".repeat(40)), numberValue("9".repeat(40), Locale.US))
    }

    @Test fun checkbox_accepts_what_was_typed_before_the_type_changed() {
        assertTrue(checkedValue(TableMeta.CHECKED))
        assertTrue(checkedValue(" ✓ "))
        assertTrue(checkedValue("Да"))
        assertFalse(checkedValue(""))
        assertFalse(checkedValue("Купить молоко"))
    }

    @Test fun plain_table_shows_rows_as_entered() {
        assertEquals(listOf(1, 2, 3), tableView(table("b", "a", "c"), null))
    }

    @Test fun numbers_sort_by_value_and_blanks_stay_at_the_bottom_both_ways() {
        val rows = table("10", "2", "", "не число", "1,5")
        assertEquals(listOf(5, 2, 1, 3, 4), tableView(rows, meta(ColumnType.NUMBER, sort = 0), root))
        assertEquals(listOf(1, 2, 5, 3, 4), tableView(rows, meta(ColumnType.NUMBER, sort = 0, descending = true), root))
    }

    @Test fun text_sorts_alphabetically_ignoring_case_and_ties_keep_entry_order() {
        val rows = listOf(listOf("h", "n"), listOf("b", "1"), listOf("A", "2"), listOf("a", "3"), listOf("", "4"))
        val view = tableView(rows, TableMeta(sort = 0), root)
        assertEquals(listOf(2, 3, 1, 4), view)
    }

    @Test fun dates_sort_by_day_and_text_in_a_date_column_goes_last() {
        val rows = table("2026-12-09", "завтра", "2025-01-31", "2026-02-01")
        assertEquals(listOf(3, 4, 1, 2), tableView(rows, meta(ColumnType.DATE, sort = 0), root))
    }

    @Test fun unchecked_go_first_when_ascending() {
        val rows = table("x", "", "x", "")
        assertEquals(listOf(2, 4, 1, 3), tableView(rows, meta(ColumnType.CHECK, sort = 0), root))
    }

    @Test fun filter_by_text_is_a_substring_by_choice_an_exact_value_by_checkbox_its_state() {
        val text = table("Купить молоко", "позвонить", "МОЛОКО и хлеб")
        assertEquals(listOf(1, 3), tableView(text, meta(ColumnType.TEXT, filter = 0, value = "молоко"), root))

        val choice = table("Готово", "Готово позже", "готово")
        assertEquals(listOf(1, 3), tableView(choice, meta(ColumnType.SELECT, filter = 0, value = "Готово"), root))

        val check = table("x", "", "✓")
        assertEquals(listOf(1, 3), tableView(check, meta(ColumnType.CHECK, filter = 0, value = TableMeta.CHECKED), root))
        assertEquals(listOf(2), tableView(check, meta(ColumnType.CHECK, filter = 0, value = ""), root))
    }

    @Test fun summary_counts_only_shown_rows() {
        val rows = listOf(listOf("сумма", "оплачено"), listOf("100", "x"), listOf("2,5", ""), listOf("abc", "x"))
        val meta = TableMeta(columns = listOf(ColumnType.NUMBER.key, ColumnType.CHECK.key))
        val all = tableView(rows, meta, root)
        assertEquals(ColumnSummary.Sum(BigDecimal("102.5")), columnSummary(rows, all, meta, 0))
        assertEquals(ColumnSummary.Checked(2, 3), columnSummary(rows, all, meta, 1))

        val paid = meta.copy(filter = 1, filterValue = TableMeta.CHECKED)
        assertEquals(ColumnSummary.Sum(BigDecimal("100")), columnSummary(rows, tableView(rows, paid, root), paid, 0))
        assertNull(columnSummary(rows, all, TableMeta(), 0))
    }

    @Test fun changing_the_type_of_the_filtered_column_drops_the_filter_others_keep_it() {
        val filtered = TableMeta(filter = 1, filterValue = "молоко")
        assertEquals(-1, filtered.withType(1, ColumnType.CHECK).filter)
        assertEquals("", filtered.withType(1, ColumnType.CHECK).filterValue)
        assertEquals(1, filtered.withType(0, ColumnType.NUMBER).filter)
        assertEquals(listOf("number"), filtered.withType(0, ColumnType.NUMBER).columns)
        assertEquals(ColumnType.DATE, TableMeta().withType(3, ColumnType.DATE).type(3))
        assertEquals(ColumnType.TEXT, TableMeta().withType(3, ColumnType.DATE).type(2))
    }

    @Test fun deleting_a_column_shifts_types_sort_and_filter() {
        val meta = TableMeta(columns = listOf("number", "check", "date"), sort = 2, descending = true, filter = 1, filterValue = "x")
        val withoutMiddle = meta.withoutColumn(1)
        assertEquals(listOf("number", "date"), withoutMiddle.columns)
        assertEquals(1, withoutMiddle.sort)
        assertTrue(withoutMiddle.descending)
        assertEquals(-1, withoutMiddle.filter)
        assertEquals("", withoutMiddle.filterValue)

        val withoutSorted = meta.withoutColumn(2)
        assertEquals(-1, withoutSorted.sort)
        assertFalse(withoutSorted.descending)
        assertEquals(1, withoutSorted.filter)
    }

    @Test fun choices_are_distinct_non_blank_and_sorted() {
        val rows = table("Позже", "готово", "", "Готово", "В работе")
        // Collator JVM для корня кириллицы не знает (на Android — ICU, знает): алфавит берём русский.
        assertEquals(listOf("В работе", "готово", "Позже"), columnChoices(rows, 0, Collator.getInstance(Locale.forLanguageTag("ru"))))
        assertEquals(CHOICES_MAX, columnChoices(table(*Array(5_000) { "$it" }), 0, root).size)
    }

    /** Экран строится за один кадр: сколько бы строк ни принёс чужой файл, полей в нём — порция. */
    @Test fun a_huge_table_or_list_is_shown_in_parts() {
        assertEquals(10 to 5, visibleCells(10, 5, 1))
        for ((rows, columns) in listOf(20_000 to 5, 3 to 40_000, 20_000 to 20_000, 20_000 to 1)) {
            var before = 0 to 0
            for (pages in 1..5) {
                val now = visibleCells(rows, columns, pages)
                assertTrue("$now", now.first * now.second <= 400 * pages)
                assertTrue("$before → $now", now.first >= before.first && now.second >= before.second && now != before || now == rows to columns)
                before = now
            }
        }
        assertEquals(0 to 1, visibleCells(0, 0, 1))

        val item = Block(type = BlockType.BULLET)
        val big = Block(type = BlockType.TABLE, rows = List(20_000) { listOf("a", "b") })
        assertEquals(599, visibleCount(List(599) { item }, 1) { it })
        assertEquals(600, visibleCount(List(50_000) { item }, 1) { it })
        assertEquals(1_200, visibleCount(List(50_000) { item }, 2) { it })
        assertEquals("таблица занимает место своих ячеек", 1, visibleCount(List(500) { big }, 1) { it })
        assertEquals("и пустая — место строки", 600, visibleCount(List(5_000) { Block(type = BlockType.TABLE) }, 1) { it })
    }

    @Test fun unknown_type_from_a_newer_version_reads_as_text_and_old_notes_have_no_meta() {
        val newer = """[{"type":"TABLE","rows":[["a"]],"table":{"columns":["formula"],"sort":0}}]"""
        val block = decodeBlocks(newer).single()
        assertEquals(ColumnType.TEXT, block.table?.type(0))
        assertEquals(0, block.table?.sort)

        val older = """[{"type":"TABLE","rows":[["a"]]}]"""
        assertNull(decodeBlocks(older).single().table)

        val typed = Block(type = BlockType.TABLE, rows = listOf(listOf("a")), table = meta(ColumnType.NUMBER, sort = 0))
        assertEquals(typed.table, decodeBlocks(listOf(typed).encode()).single().table)
    }

    @Test fun markdown_mode_keeps_column_types_while_the_header_is_the_same() {
        val typed = Block(
            type = BlockType.TABLE,
            rows = listOf(listOf("Задача", "Готово"), listOf("Купить", "x")),
            table = TableMeta(columns = listOf("text", "check"), filter = 1, filterValue = "x"),
        )
        val text = blocksToMarkdown(listOf(typed))

        val edited = markdownToNoteBlocks(text.replace("Купить", "Купить хлеб"), listOf(typed)).single { it.type == BlockType.TABLE }
        assertEquals(typed.table, edited.table)
        assertEquals("Купить хлеб", edited.rows[1][0])

        val renamed = markdownToNoteBlocks(text.replace("Готово", "Сделано"), listOf(typed)).single { it.type == BlockType.TABLE }
        assertNull(renamed.table)
    }

    @Test fun markdown_mode_gives_the_types_back_to_the_same_table_when_headers_repeat() {
        fun table(cell: String, meta: TableMeta?) = Block(type = BlockType.TABLE, rows = listOf(listOf("Имя"), listOf(cell)), table = meta)
        val number = TableMeta(columns = listOf("number"))
        val check = TableMeta(columns = listOf("check"))
        val tables = listOf(table("1", null), table("2", number), table("3", check))
        fun read(text: String) = markdownToNoteBlocks(text, tables).filter { it.type == BlockType.TABLE }.map { it.rows[1][0] to it.table }

        val parts = tables.map { blocksToMarkdown(listOf(it)) }
        assertEquals(listOf("1" to null, "2" to number, "3" to check), read(parts.joinToString("\n\n")))
        // Переставлены и одна стёрта: типы едут за своими ячейками.
        assertEquals(listOf("3" to check, "2" to number), read(parts[2] + "\n\n" + parts[1]))
        // Новая с тем же заголовком выше прежней типов у неё не забирает.
        assertEquals(
            listOf("9" to null, "2" to number),
            markdownToNoteBlocks(parts[1].replace("2", "9") + "\n\n" + parts[1], listOf(tables[1]))
                .filter { it.type == BlockType.TABLE }.map { it.rows[1][0] to it.table },
        )
        // Правлена последняя: ей достаётся то, что осталось.
        assertEquals(listOf("1" to null, "2" to number, "4" to check), read((parts[0] + "\n\n" + parts[1] + "\n\n" + parts[2]).replace("3", "4")))
    }

    @Test fun markdown_mode_matches_a_header_with_spaces_at_the_edges() {
        // Разбор разметки обрезает ячейки: заголовок «Цена » после первой же правки был бы уже «Цена».
        val typed = Block(
            type = BlockType.TABLE,
            rows = listOf(listOf("Цена ", " Шт"), listOf("10", "2")),
            table = TableMeta(columns = listOf("number", "number")),
        )
        val edited = markdownToNoteBlocks(blocksToMarkdown(listOf(typed)), listOf(typed)).single { it.type == BlockType.TABLE }
        assertEquals(typed.table, edited.table)
    }
}
