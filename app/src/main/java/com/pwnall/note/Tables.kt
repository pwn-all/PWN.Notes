package com.pwnall.note

import kotlinx.serialization.Serializable
import java.math.BigDecimal
import java.text.Collator
import java.text.DecimalFormatSymbols
import java.time.LocalDate
import java.util.Locale

/** Тип столбца таблицы: как ячейка вводится, сортируется и подводится итог. [key] — как он лежит в заметке. */
enum class ColumnType(val key: String) {
    TEXT("text"),
    NUMBER("number"),
    CHECK("check"),
    DATE("date"),
    SELECT("select"),
}

/**
 * Таблица как база: типы столбцов и то, как её показывать. Строки в [Block.rows] лежат как введены — сортировка
 * и фильтр только вид, и их снятие ничего не теряет. Смена типа значений не переписывает: текст в столбце-флажке
 * остаётся текстом, пока флажок не тронут, и вернётся, если вернуть тип.
 *
 * Типы лежат строками, а не enum: тип из более новой версии не должен ронять разбор всей заметки — он станет текстом.
 */
@Serializable
data class TableMeta(
    /** Типы по порядку столбцов ([ColumnType.key]); не указанный и незнакомый — текст. */
    val columns: List<String> = emptyList(),
    /** Столбец сортировки; -1 — порядок ввода. */
    val sort: Int = -1,
    val descending: Boolean = false,
    /** Столбец фильтра; -1 — показывать все строки. */
    val filter: Int = -1,
    /** Что ищет фильтр: подстроку у текста и числа, значение у выбора, [CHECKED] или пусто у флажка. */
    val filterValue: String = "",
) {
    fun type(column: Int): ColumnType =
        ColumnType.entries.firstOrNull { it.key == columns.getOrNull(column) } ?: ColumnType.TEXT

    fun withType(column: Int, type: ColumnType): TableMeta {
        val keys = columns + List((column + 1 - columns.size).coerceAtLeast(0)) { ColumnType.TEXT.key }
        // Фильтр по прежнему типу на новом не значит ничего: «отмечено» у текста, подстрока у флажка.
        val keepFilter = filter != column || type(column) == type
        return copy(
            columns = keys.toMutableList().also { it[column] = type.key },
            filter = if (keepFilter) filter else -1,
            filterValue = if (keepFilter) filterValue else "",
        )
    }

    /** Столбец [column] удалён: его тип уходит, сортировка и фильтр по нему снимаются, по правым — сдвигаются. */
    fun withoutColumn(column: Int): TableMeta {
        fun shift(at: Int) = when {
            at == column -> -1
            at > column -> at - 1
            else -> at
        }
        val sortAt = shift(sort)
        val filterAt = shift(filter)
        return copy(
            columns = columns.filterIndexed { index, _ -> index != column },
            sort = sortAt,
            descending = descending && sortAt >= 0,
            filter = filterAt,
            filterValue = if (filterAt >= 0) filterValue else "",
        )
    }

    companion object {
        /** Значение отмеченного флажка — и в ячейке, и в фильтре. */
        const val CHECKED = "x"
    }
}

/** Отмечен ли флажок. Принимает и то, что набрали руками до смены типа. */
fun checkedValue(value: String): Boolean =
    value.trim().lowercase() in setOf(TableMeta.CHECKED, "✓", "✔", "☑", "true", "1", "+", "да", "yes")

/**
 * Число из ячейки так, как его набирают: пробелы и апострофы между разрядами, запятая или точка; арабские `٬` и `٫` и
 * типографский минус — тоже, как и невидимый знак направления перед ним: ими пишет суммы и само приложение. Есть и запятая, и
 * точка — дробная та, что последняя; знак повторяется — это разряды (`1,000,000`). Один знак решает язык [locale]:
 * в английском `1,000` — тысяча, в русском — единица, а `0,125` — дробь в любом. Без экспоненты и не длиннее
 * [NUMBER_CHARS]: `1e999999999` сумма строила бы миллиард цифр. null — не число.
 */
fun numberValue(value: String, locale: Locale = Locale.getDefault()): BigDecimal? {
    val compact = value.filterNot { it.isWhitespace() || it in "'’\u066C\u061C\u200E\u200F" }.replace('\u2212', '-')
    if (compact.isEmpty() || compact.length > NUMBER_CHARS) return null
    val commas = compact.count { it == ',' }
    val dots = compact.count { it == '.' }
    val decimal: Char? = when {
        '\u066B' in compact -> '\u066B'
        commas > 0 && dots > 0 -> compact[compact.lastIndexOfAny(charArrayOf(',', '.'))]
        commas + dots == 0 || commas > 1 || dots > 1 -> null
        else -> {
            val mark = if (commas == 1) ',' else '.'
            val symbols = DecimalFormatSymbols.getInstance(locale)
            val grouping = mark != symbols.decimalSeparator && mark == symbols.groupingSeparator &&
                compact.length - compact.indexOf(mark) - 1 == 3 &&
                // Разряды с нуля не начинают.
                !compact.trimStart('+', '-').startsWith('0')
            mark.takeUnless { grouping }
        }
    }
    val normal = buildString {
        compact.forEach { c ->
            when (c) {
                decimal -> append('.')
                ',', '.' -> Unit
                else -> append(c)
            }
        }
    }
    return if (PLAIN_NUMBER.matches(normal)) BigDecimal(normal) else null
}

/** Длиннее числа руками не набирают; дальше — текст. */
private const val NUMBER_CHARS = 40

private val PLAIN_NUMBER = Regex("""[+-]?\d+(\.\d+)?""")

/** Дата из ячейки: хранится ISO, `2026-12-09`. null — не дата (например, набрана текстом до смены типа). */
fun dateValue(value: String): LocalDate? = runCatching { LocalDate.parse(value.trim()) }.getOrNull()

/**
 * Какие строки данных показать и в каком порядке: индексы в [rows], заголовок (строка 0) не входит. Пустые
 * и нечитаемые для типа ячейки при сортировке всегда внизу — и по возрастанию, и по убыванию; равные идут
 * в порядке ввода.
 */
fun tableView(rows: List<List<String>>, meta: TableMeta?, collator: Collator = Collator.getInstance()): List<Int> {
    val data = (1 until rows.size).toList()
    if (meta == null) return data
    fun cell(row: Int, column: Int) = rows[row].getOrElse(column) { "" }
    val shown = if (meta.filter < 0) data else data.filter { matches(meta.type(meta.filter), cell(it, meta.filter), meta.filterValue) }
    if (meta.sort < 0) return shown
    val type = meta.type(meta.sort)
    collator.strength = Collator.SECONDARY
    val (keyed, empty) = shown.partition {
        val value = cell(it, meta.sort)
        when (type) {
            ColumnType.NUMBER -> numberValue(value) != null
            ColumnType.DATE -> dateValue(value) != null
            ColumnType.CHECK -> true
            ColumnType.TEXT, ColumnType.SELECT -> value.isNotBlank()
        }
    }
    val order: Comparator<Int> = when (type) {
        ColumnType.NUMBER -> compareBy { numberValue(cell(it, meta.sort)) }
        ColumnType.DATE -> compareBy { dateValue(cell(it, meta.sort)) }
        // Неотмеченные раньше отмеченных, как false раньше true.
        ColumnType.CHECK -> compareBy { checkedValue(cell(it, meta.sort)) }
        ColumnType.TEXT, ColumnType.SELECT -> Comparator { a, b -> collator.compare(cell(a, meta.sort).trim(), cell(b, meta.sort).trim()) }
    }
    return keyed.sortedWith(if (meta.descending) order.reversed() else order) + empty
}

private fun matches(type: ColumnType, value: String, wanted: String): Boolean = when (type) {
    ColumnType.CHECK -> checkedValue(value) == (wanted == TableMeta.CHECKED)
    ColumnType.SELECT -> value.trim().equals(wanted.trim(), ignoreCase = true)
    ColumnType.TEXT, ColumnType.NUMBER, ColumnType.DATE -> value.contains(wanted.trim(), ignoreCase = true)
}

/** Итог столбца по показанным строкам: сумма чисел, у флажков — сколько отмечено. null — у типа итога нет. */
sealed interface ColumnSummary {
    data class Sum(val total: BigDecimal) : ColumnSummary
    data class Checked(val checked: Int, val of: Int) : ColumnSummary
}

fun columnSummary(rows: List<List<String>>, shown: List<Int>, meta: TableMeta?, column: Int): ColumnSummary? {
    val values = shown.map { rows[it].getOrElse(column) { "" } }
    return when (meta?.type(column) ?: ColumnType.TEXT) {
        ColumnType.NUMBER -> ColumnSummary.Sum(values.mapNotNull(::numberValue).fold(BigDecimal.ZERO, BigDecimal::add))
        ColumnType.CHECK -> ColumnSummary.Checked(values.count(::checkedValue), values.size)
        ColumnType.TEXT, ColumnType.DATE, ColumnType.SELECT -> null
    }
}

/** Больше в окне выбора не показываем: пункты рисуются все разом, а тысячу значений и не пролистать. */
internal const val CHOICES_MAX = 300

/** Значения столбца для выбора: что уже встречается, без пустых и повторов, по алфавиту, первые [CHOICES_MAX]. */
fun columnChoices(rows: List<List<String>>, column: Int, collator: Collator = Collator.getInstance()): List<String> =
    (1 until rows.size).map { rows[it].getOrElse(column) { "" }.trim() }
        .filter { it.isNotEmpty() }
        .distinctBy { it.lowercase() }
        .take(CHOICES_MAX)
        .sortedWith(collator)
