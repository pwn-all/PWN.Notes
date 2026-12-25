package com.pwnall.note.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import com.pwnall.note.ColumnSummary
import com.pwnall.note.ColumnType
import com.pwnall.note.TableMeta
import com.pwnall.note.checkedValue
import com.pwnall.note.columnChoices
import com.pwnall.note.columnSummary
import com.pwnall.note.dateValue
import com.pwnall.note.tableView
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.semantics.CollectionInfo
import androidx.compose.ui.semantics.CollectionItemInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.collectionInfo
import androidx.compose.ui.semantics.collectionItemInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pwnall.note.Block
import com.pwnall.note.BlockType
import com.pwnall.note.CHOICES_MAX
import com.pwnall.note.LANGS
import com.pwnall.note.R
import com.pwnall.note.Token
import com.pwnall.note.escapeHtmlText
import com.pwnall.note.htmlToPlainText
import com.pwnall.note.highlight
import com.pwnall.note.langByKey

/**
 * Блок кода: моноширинный текст с подсветкой и выбором языка.
 *
 * Код лежит в [Block.html] экранированным, как и любой другой текст блока, — так он переживает
 * и выгрузку, и синхронизацию, не требуя отдельного поля в формате.
 */
@Composable
@Suppress("DEPRECATION")
fun CodeBlockView(
    block: Block,
    onChange: (Block) -> Unit,
    onDelete: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    val colors = codeColors()
    val label = langByKey(block.lang)?.label ?: stringResource(R.string.code_language_none)
    // Именно htmlToPlainText, а не htmlToPlain: второй разбирает строку через android.text.Html,
    // который схлопывает переводы строк и обрезает хвост — для кода это смерть. Здесь нужен
    // ровно обратный [escapeHtmlText] разбор, без вмешательства разметки.
    val text = remember(block.html) { block.html.htmlToPlainText() }

    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box {
                Text(
                    label,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(6.dp))
                        // Ярлык раскрывает список языков — так его TalkBack и называет.
                        .clickableRow(Role.DropdownList) { menu = true }
                        // Ярлык языка — это кнопка, и попасть в неё надо пальцем, а не курсором.
                        .padding(horizontal = 10.dp, vertical = 10.dp),
                )
                // Меню выбора: значков нет, выбранный язык — с галочкой, как в Material 3.
                AppMenu(menu, { menu = false }) {
                    (listOf("" to stringResource(R.string.code_language_none)) + LANGS.map { it.key to it.label }).forEach { (key, label) ->
                        DropdownMenuItem(
                            text = { Text(label, style = MaterialTheme.typography.bodyLarge) },
                            trailingIcon = if (key == block.lang) {
                                { Icon(painterResource(R.drawable.ic_check), contentDescription = null, modifier = Modifier.size(20.dp)) }
                            } else {
                                null
                            },
                            modifier = Modifier.semantics { selected = key == block.lang },
                            onClick = { menu = false; onChange(block.copy(lang = key)) },
                        )
                    }
                }
            }
            Box(Modifier.weight(1f))
            IconButton(onClick = onDelete, modifier = Modifier.size(TOUCH_TARGET)) {
                Icon(
                    painterResource(R.drawable.ic_close),
                    contentDescription = stringResource(R.string.delete),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
        // shortcut: длинные строки переносятся, а не уезжают вбок. Горизонтальная прокрутка
        // внутри вертикально прокручиваемого редактора и дерётся за жест, и — главное —
        // оставляет пустому блоку нулевую ширину, то есть в него нечем попасть пальцем.
        BasicTextField(
            value = text,
            onValueChange = { onChange(block.copy(html = escapeHtmlText(it))) },
            textStyle = TextStyle(
                fontFamily = FontFamily.Monospace,
                fontSize = 13.sp,
                color = colors.plain,
            ),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            visualTransformation = remember(block.lang, colors) {
                CodeHighlight(block.lang, colors)
            },
            decorationBox = { field ->
                if (text.isEmpty()) {
                    Text(
                        stringResource(R.string.block_code),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                field()
            },
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 40.dp)
                .padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
        )
    }
}

/** Цвета подсветки, снятые с темы. Лексер о цветах ничего не знает и знать не должен. */
internal data class CodeColors(
    val plain: Color,
    val keyword: Color,
    val type: Color,
    val string: Color,
    val comment: Color,
    val number: Color,
    val meta: Color,
)

@Composable
internal fun codeColors(): CodeColors {
    val syntax = LocalCodeColors.current
    return CodeColors(
        plain = MaterialTheme.colorScheme.onSurface,
        keyword = syntax.keyword,
        type = syntax.type,
        string = syntax.string,
        comment = syntax.comment,
        number = syntax.number,
        meta = syntax.meta,
    )
}

/** Нажатие без ряби: цветной ярлык языка и текстовые кнопки таблицы её не требуют. */
private fun Modifier.clickableRow(role: Role = Role.Button, onClick: () -> Unit): Modifier = composed {
    clickable(
        interactionSource = remember { MutableInteractionSource() },
        indication = null,
        role = role,
        onClick = onClick,
    )
}

/** Раскрашивает уже набранный текст, не меняя его длину, — смещения курсора остаются прежними. */
@Suppress("DEPRECATION")
internal class CodeHighlight(private val lang: String, private val colors: CodeColors) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        if (lang.isEmpty()) return TransformedText(text, OffsetMapping.Identity)
        val spans = highlight(text.text, lang)
        val annotated = buildAnnotatedString {
            append(text.text)
            spans.forEach { span ->
                val color = when (span.token) {
                    Token.KEYWORD -> colors.keyword
                    Token.TYPE -> colors.type
                    Token.STRING -> colors.string
                    Token.COMMENT -> colors.comment
                    Token.NUMBER -> colors.number
                    Token.META -> colors.meta
                    Token.PLAIN -> colors.plain
                }
                addStyle(SpanStyle(color = color), span.start, span.end)
            }
        }
        return TransformedText(annotated, OffsetMapping.Identity)
    }
}

/**
 * Сколько полей заметки, ячеек и столбцов одной таблицы рисуется сразу; дальше — по «Ещё» ([ShowMore]). Экран строится
 * за один кадр, и чужая заметка со списком или таблицей на десятки тысяч строк вешала бы приложение при каждом открытии.
 */
private const val FIELDS_AT_ONCE = 600
private const val CELLS_AT_ONCE = 400
private const val COLUMNS_AT_ONCE = 50

/** Сколько строк и столбцов таблицы [rows]×[columns] видно в [pages] порциях. */
internal fun visibleCells(rows: Int, columns: Int, pages: Int): Pair<Int, Int> {
    val wide = minOf(columns, COLUMNS_AT_ONCE * pages).coerceAtLeast(1)
    return minOf(rows, CELLS_AT_ONCE * pages / wide) to wide
}

/** Сколько первых из [items] помещается в [pages] порций: таблица занимает столько полей, сколько в ней видно ячеек. */
internal fun <T> visibleCount(items: List<T>, pages: Int, block: (T) -> Block): Int {
    var left = FIELDS_AT_ONCE * pages
    items.forEachIndexed { at, item ->
        val rows = block(item).takeIf { it.type == BlockType.TABLE }?.rows.orEmpty()
        val (high, wide) = visibleCells(rows.size, rows.maxOfOrNull { it.size } ?: 0, 1)
        left -= (high * wide).coerceAtLeast(1)
        if (left < 0) return at
    }
    return items.size
}

/** Под тем, что показано не целиком: сколько видно и кнопка следующей порции. */
@Composable
internal fun ShowMore(shown: Int, total: Int, onMore: () -> Unit) {
    if (shown >= total) return
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            stringResource(R.string.table_shown, shown, total),
            fontSize = 12.sp,
            color = LocalNoteInk.current(MaterialTheme.colorScheme.onSurfaceVariant),
            modifier = Modifier.padding(start = 4.dp),
        )
        TableTextAction(R.string.more, onMore)
    }
}

/**
 * Таблица. Ячейки лежат в [Block.rows]; первая строка — заголовок и рисуется полужирным.
 *
 * Таблица — простая база ([TableMeta]): у столбца есть тип (текст, число, флажок, дата, выбор), по столбцу можно
 * отсортировать и отфильтровать, у чисел и флажков внизу итог. Меню столбца — кнопка в его заголовке. Сортировка
 * и фильтр — только вид: строки лежат как введены, и «Удалить строку» убирает нижнюю из показанных. Большая таблица
 * видна порциями ([visibleCells]), а считается и сохраняется вся.
 *
 * shortcut: ширина колонок одинаковая и фиксированная, таблица прокручивается вбок.
 * Автоподбор ширины под содержимое потребовал бы измерения текста и двух проходов вёрстки —
 * если понадобится, начинать надо с SubcomposeLayout, а не с подкручивания этой константы.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TableBlockView(
    block: Block,
    onChange: (Block) -> Unit,
    onDelete: () -> Unit,
) {
    // Строки без единой ячейки бывают в чужой копии: писать в них некуда, это та же пустая таблица.
    val rows = block.rows.takeIf { stored -> stored.any { it.isNotEmpty() } } ?: listOf(listOf("", ""), listOf("", ""))
    val columns = rows.maxOf { it.size }
    val meta = block.table
    val shown = remember(rows, meta) { tableView(rows, meta) }
    var pages by remember { mutableIntStateOf(1) }
    val (high, wide) = visibleCells(shown.size, columns, pages)
    // Добавленное, пока видна порция, видно всё: пустую строку сортировка держит в самом низу. С какой строки оно и сколько
    // строк тогда стало: таблицу сменили целиком (откат к версии) — добавленного в ней нет.
    var added by remember { mutableStateOf(0 to 0) }
    val fresh = if (added.second == rows.size) added.first else rows.size
    val visible = shown.take(high) + shown.drop(high).filter { it >= fresh }
    val border = MaterialTheme.colorScheme.outlineVariant
    var menuFor by remember { mutableStateOf<Int?>(null) }
    var filtering by remember { mutableStateOf<Int?>(null) }
    var dating by remember { mutableStateOf<Pair<Int, Int>?>(null) }

    fun type(column: Int) = meta?.type(column) ?: ColumnType.TEXT
    fun name(column: Int) = rows[0].getOrElse(column) { "" }.ifBlank { (column + 1).toString() }

    fun edit(row: Int, column: Int, value: String) {
        // Дополняется только своя строка: одна длинная среди тысяч коротких раздула бы таблицу в сотни миллионов ячеек.
        val cells = rows[row] + List((column + 1 - rows[row].size).coerceAtLeast(0)) { "" }
        onChange(block.copy(rows = rows.toMutableList().also { it[row] = cells.toMutableList().also { own -> own[column] = value } }))
    }

    fun view(change: TableMeta.() -> TableMeta) = onChange(block.copy(rows = rows, table = (meta ?: TableMeta()).change()))

    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.block_table),
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = LocalNoteInk.current(MaterialTheme.colorScheme.onSurfaceVariant),
                modifier = Modifier.padding(start = 4.dp),
            )
            Box(Modifier.weight(1f))
            TableAction(R.drawable.ic_add, R.string.table_add_row) {
                // Новая строка под фильтром сразу видна: в его столбце уже то, что он ищет.
                val row = MutableList(columns) { "" }
                if (meta != null && meta.filter in 0 until columns) row[meta.filter] = meta.filterValue
                added = fresh to rows.size + 1
                onChange(block.copy(rows = rows + listOf(row)))
            }
            TableAction(R.drawable.ic_table, R.string.table_add_column) {
                // Видны были все столбцы — виден и новый.
                if (wide == columns && visibleCells(rows.size, columns + 1, pages).second == wide) pages++
                onChange(block.copy(rows = rows.map { it + "" }))
            }
            TableAction(R.drawable.ic_close, R.string.delete, onDelete)
        }
        if (meta != null && meta.filter in 0 until columns) {
            val wanted = when (type(meta.filter)) {
                ColumnType.CHECK -> stringResource(
                    if (meta.filterValue == TableMeta.CHECKED) R.string.table_checked else R.string.table_unchecked
                )
                else -> meta.filterValue
            }
            Row(Modifier.padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    painterResource(R.drawable.ic_filter),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    "${name(meta.filter)}: $wanted · " +
                        stringResource(R.string.table_shown, shown.size, rows.size - 1),
                    fontSize = 12.sp,
                    color = LocalNoteInk.current(MaterialTheme.colorScheme.onSurfaceVariant),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false).padding(start = 4.dp),
                )
                TableTextAction(R.string.table_filter_off) { view { copy(filter = -1, filterValue = "") } }
            }
        }
        Box(Modifier.horizontalScroll(rememberScrollState())) {
            Column(
                Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .border(1.dp, border, RoundedCornerShape(10.dp))
                    // Пустая ячейка — безымянное поле: TalkBack называет хотя бы её строку и столбец.
                    .semantics { collectionInfo = CollectionInfo(shown.size + 1, columns) },
            ) {
                Row {
                    repeat(wide) { c ->
                        Row(
                            Modifier
                                .width(TABLE_COLUMN_WIDTH)
                                .border(0.5.dp, border)
                                .padding(start = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CellField(
                                value = rows[0].getOrElse(c) { "" },
                                onValue = { edit(0, c, it) },
                                style = TextStyle(
                                    fontSize = 14.sp,
                                    color = MaterialTheme.colorScheme.onBackground,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .semantics { collectionItemInfo = CollectionItemInfo(0, 1, c, 1) },
                            )
                            if (meta?.sort == c) {
                                Icon(
                                    painterResource(if (meta.descending) R.drawable.ic_move_down else R.drawable.ic_move_up),
                                    contentDescription = stringResource(
                                        if (meta.descending) R.string.table_sort_down else R.string.table_sort_up
                                    ),
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(14.dp),
                                )
                            }
                            Box {
                                IconButton(onClick = { menuFor = c }, modifier = Modifier.size(TOUCH_TARGET)) {
                                    Icon(
                                        painterResource(columnIcon(type(c))),
                                        contentDescription = stringResource(R.string.table_column_menu, name(c)),
                                        tint = if (meta?.filter == c) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                                ColumnMenu(
                                    expanded = menuFor == c,
                                    onDismiss = { menuFor = null },
                                    type = type(c),
                                    sorted = if (meta?.sort == c) meta.descending else null,
                                    filtered = meta?.filter == c,
                                    canFilter = type(c) != ColumnType.DATE,
                                    canDelete = columns > 1,
                                    onType = { view { withType(c, it) } },
                                    onSort = { descending ->
                                        view { if (descending == null) copy(sort = -1, descending = false) else copy(sort = c, descending = descending) }
                                    },
                                    onFilter = { filtering = c },
                                    onUnfilter = { view { copy(filter = -1, filterValue = "") } },
                                    onDelete = {
                                        onChange(
                                            block.copy(
                                                rows = rows.map { cells -> cells.filterIndexed { index, _ -> index != c } },
                                                table = meta?.withoutColumn(c),
                                            )
                                        )
                                    },
                                )
                            }
                        }
                    }
                }
                visible.forEachIndexed { at, r ->
                    // По ключу строки: сортировка переставляет строки, и поле с набранным текстом едет вместе со своей.
                    key(r) {
                        Row {
                            repeat(wide) { c ->
                                Box(
                                    Modifier
                                        .width(TABLE_COLUMN_WIDTH)
                                        .heightIn(min = TOUCH_TARGET)
                                        .border(0.5.dp, border)
                                        .padding(horizontal = 8.dp)
                                        .semantics { collectionItemInfo = CollectionItemInfo(at + 1, 1, c, 1) },
                                    contentAlignment = Alignment.CenterStart,
                                ) {
                                    TableCell(
                                        type = type(c),
                                        value = rows[r].getOrElse(c) { "" },
                                        choices = { columnChoices(rows, c) },
                                        onValue = { edit(r, c, it) },
                                        onPickDate = { dating = r to c },
                                    )
                                }
                            }
                        }
                    }
                }
                if ((0 until wide).any { type(it) == ColumnType.NUMBER || type(it) == ColumnType.CHECK }) {
                    Row {
                        repeat(wide) { c ->
                            Box(
                                Modifier
                                    .width(TABLE_COLUMN_WIDTH)
                                    .border(0.5.dp, border)
                                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
                                    .padding(horizontal = 8.dp, vertical = 8.dp),
                            ) {
                                Text(
                                    when (val summary = remember(rows, shown, meta, c) { columnSummary(rows, shown, meta, c) }) {
                                        // Знаков после запятой — сколько набрали: 12 300,50 + 650 = 12 950,50, а не 12 950,5.
                                        is ColumnSummary.Sum -> "Σ " + NumberFormat.getNumberInstance().apply {
                                            minimumFractionDigits = summary.total.scale().coerceIn(0, SUM_FRACTION_DIGITS)
                                            maximumFractionDigits = SUM_FRACTION_DIGITS
                                        }.format(summary.total)
                                        is ColumnSummary.Checked -> "✓ ${summary.checked}/${summary.of}"
                                        null -> ""
                                    },
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = if (type(c) == ColumnType.NUMBER) TextAlign.End else TextAlign.Start,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }
                }
            }
        }
        if (visible.size < shown.size) ShowMore(visible.size, shown.size) { pages++ } else ShowMore(wide, columns) { pages++ }
        // Удалять последнюю строку и последний столбец нечем — таблица из нуля ячеек не таблица.
        if (shown.isNotEmpty() || columns > 1) {
            Row(Modifier.padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (shown.isNotEmpty()) {
                    TableTextAction(R.string.table_delete_row) {
                        val gone = visible.last()
                        added = (if (gone < fresh) fresh - 1 else fresh) to rows.size - 1
                        onChange(block.copy(rows = rows.filterIndexed { index, _ -> index != gone }))
                    }
                }
                if (columns > 1) {
                    TableTextAction(R.string.table_delete_column) {
                        onChange(
                            block.copy(
                                rows = rows.map { cells -> cells.filterIndexed { index, _ -> index != wide - 1 } },
                                table = meta?.withoutColumn(wide - 1),
                            )
                        )
                    }
                }
            }
        }
    }

    filtering?.let { c ->
        FilterDialog(
            column = name(c),
            type = type(c),
            current = meta?.takeIf { it.filter == c }?.filterValue,
            choices = columnChoices(rows, c),
            onDismiss = { filtering = null },
        ) { value ->
            filtering = null
            view { copy(filter = c, filterValue = value) }
        }
    }

    dating?.let { (r, c) ->
        val value = rows.getOrNull(r)?.getOrElse(c) { "" }.orEmpty()
        val state = rememberDatePickerState(
            // Год вне календаря (`1815-06-18`) тот не показывает, а отвергает исключением: открывается без даты.
            initialSelectedDateMillis = dateValue(value)?.takeIf { it.year in DatePickerDefaults.YearRange }
                ?.atStartOfDay(ZoneOffset.UTC)?.toInstant()?.toEpochMilli()
        )
        DatePickerDialog(
            onDismissRequest = { dating = null },
            confirmButton = {
                TextButton(onClick = {
                    dating = null
                    // Дата приходит UTC-полуночью: день берём в UTC, иначе он уехал бы на часовой пояс.
                    state.selectedDateMillis?.let {
                        edit(r, c, Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate().toString())
                    }
                }) { Text(stringResource(R.string.done)) }
            },
            dismissButton = {
                Row {
                    if (value.isNotBlank()) {
                        TextButton(onClick = { dating = null; edit(r, c, "") }) { Text(stringResource(R.string.clear)) }
                    }
                    TextButton(onClick = { dating = null }) { Text(stringResource(R.string.cancel)) }
                }
            },
        ) { DatePicker(state, Modifier.verticalScroll(rememberScrollState())) }
    }
}

internal val TABLE_COLUMN_WIDTH = 144.dp

/** Предел знаков после запятой в сумме: больше, чем набирают руками. */
private const val SUM_FRACTION_DIGITS = 10

private fun columnIcon(type: ColumnType): Int = when (type) {
    ColumnType.TEXT -> R.drawable.ic_text
    ColumnType.NUMBER -> R.drawable.ic_numbers
    ColumnType.CHECK -> R.drawable.ic_checklist
    ColumnType.DATE -> R.drawable.ic_calendar
    ColumnType.SELECT -> R.drawable.ic_bullets
}

private fun columnLabel(type: ColumnType): Int = when (type) {
    ColumnType.TEXT -> R.string.table_type_text
    ColumnType.NUMBER -> R.string.table_type_number
    ColumnType.CHECK -> R.string.table_type_check
    ColumnType.DATE -> R.string.table_type_date
    ColumnType.SELECT -> R.string.table_type_select
}

/** Ячейка данных: как её вводят, зависит от типа столбца. Значение, не подходящее типу, видно как есть. */
@Composable
private fun TableCell(
    type: ColumnType,
    value: String,
    choices: () -> List<String>,
    onValue: (String) -> Unit,
    onPickDate: () -> Unit,
) {
    val style = TextStyle(
        fontSize = 14.sp,
        color = MaterialTheme.colorScheme.onBackground,
        textAlign = if (type == ColumnType.NUMBER) TextAlign.End else TextAlign.Start,
    )
    when (type) {
        ColumnType.CHECK -> Checkbox(checked = checkedValue(value), onCheckedChange = { onValue(if (it) TableMeta.CHECKED else "") })
        ColumnType.DATE -> {
            val date = dateValue(value)
            val shown = date?.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)) ?: value
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = TOUCH_TARGET)
                    .clickableRow(onClick = onPickDate)
                    .semantics { contentDescription = shown },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(shown, style = style, modifier = Modifier.weight(1f))
                if (value.isBlank()) {
                    Icon(
                        painterResource(R.drawable.ic_calendar),
                        contentDescription = stringResource(R.string.table_pick_date),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
        ColumnType.SELECT -> Row(verticalAlignment = Alignment.CenterVertically) {
            CellField(value, onValue, style, Modifier.weight(1f), singleLine = true)
            var open by remember { mutableStateOf(false) }
            Box {
                IconButton(onClick = { open = true }, modifier = Modifier.size(TOUCH_TARGET)) {
                    Icon(
                        painterResource(R.drawable.ic_chevron_up),
                        contentDescription = stringResource(R.string.table_pick),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp).rotate(180f),
                    )
                }
                AppMenu(expanded = open, onDismiss = { open = false }) {
                    choices().forEach { choice ->
                        DropdownMenuItem(
                            text = { Text(choice) },
                            trailingIcon = if (choice.equals(value.trim(), ignoreCase = true)) {
                                { Icon(painterResource(R.drawable.ic_check), contentDescription = null, modifier = Modifier.size(18.dp)) }
                            } else {
                                null
                            },
                            onClick = {
                                open = false
                                onValue(choice)
                            },
                        )
                    }
                }
            }
        }
        ColumnType.NUMBER, ColumnType.TEXT -> CellField(
            value,
            onValue,
            style,
            Modifier.fillMaxWidth(),
            keyboard = if (type == ColumnType.NUMBER) KeyboardOptions(keyboardType = KeyboardType.Decimal) else KeyboardOptions.Default,
        )
    }
}

/** Поле ячейки: строка — из блока ([rememberSyncedState]), буфер и «Копировать» — через [GuardedField]. */
@Composable
private fun CellField(
    value: String,
    onValue: (String) -> Unit,
    style: TextStyle,
    modifier: Modifier,
    singleLine: Boolean = false,
    keyboard: KeyboardOptions = KeyboardOptions.Default,
) {
    val state = rememberSyncedState(value, onValue)
    GuardedField(state) { menu ->
        BasicTextField(
            state = state,
            textStyle = style,
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            lineLimits = if (singleLine) TextFieldLineLimits.SingleLine else TextFieldLineLimits.Default,
            keyboardOptions = keyboard,
            modifier = modifier.then(menu),
        )
    }
}

/** Меню столбца: тип, сортировка, фильтр, удаление. [sorted] — направление, если сортировка по этому столбцу. */
@Composable
private fun ColumnMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    type: ColumnType,
    sorted: Boolean?,
    filtered: Boolean,
    canFilter: Boolean,
    canDelete: Boolean,
    onType: (ColumnType) -> Unit,
    onSort: (Boolean?) -> Unit,
    onFilter: () -> Unit,
    onUnfilter: () -> Unit,
    onDelete: () -> Unit,
) = AppMenu(expanded, onDismiss) {
    val colors = MaterialTheme.colorScheme

    @Composable
    fun item(icon: Int, label: Int, checked: Boolean = false, danger: Boolean = false, onClick: () -> Unit) = DropdownMenuItem(
        text = { Text(stringResource(label), style = MaterialTheme.typography.bodyLarge) },
        leadingIcon = {
            Icon(
                painterResource(icon),
                contentDescription = null,
                tint = if (danger) colors.error else colors.onSurfaceVariant,
                modifier = Modifier.size(22.dp),
            )
        },
        trailingIcon = if (checked) {
            { Icon(painterResource(R.drawable.ic_check), contentDescription = null, modifier = Modifier.size(18.dp)) }
        } else {
            null
        },
        colors = MenuDefaults.itemColors(textColor = if (danger) colors.error else colors.onSurface),
        modifier = Modifier.semantics { if (checked) selected = true },
        onClick = {
            onDismiss()
            onClick()
        },
    )

    ColumnType.entries.forEach { option -> item(columnIcon(option), columnLabel(option), checked = option == type) { onType(option) } }
    HorizontalDivider(Modifier.padding(vertical = 4.dp))
    item(R.drawable.ic_move_up, R.string.table_sort_up, checked = sorted == false) { onSort(false) }
    item(R.drawable.ic_move_down, R.string.table_sort_down, checked = sorted == true) { onSort(true) }
    if (sorted != null) item(R.drawable.ic_close, R.string.table_sort_off) { onSort(null) }
    if (canFilter) item(R.drawable.ic_filter, R.string.table_filter, checked = filtered, onClick = onFilter)
    if (filtered) item(R.drawable.ic_close, R.string.table_filter_off, onClick = onUnfilter)
    if (canDelete) {
        HorizontalDivider(Modifier.padding(vertical = 4.dp))
        item(R.drawable.ic_trash, R.string.table_delete_column, danger = true, onClick = onDelete)
    }
}

/**
 * Что показывать: у флажка — отмеченные или нет, у выбора — одно из встречающихся значений, у текста и числа —
 * строки, где есть набранное. [current] — нынешнее значение фильтра этого столбца.
 */
@Composable
private fun FilterDialog(
    column: String,
    type: ColumnType,
    current: String?,
    choices: List<String>,
    onDismiss: () -> Unit,
    onApply: (String) -> Unit,
) {
    var value by remember {
        mutableStateOf(current ?: if (type == ColumnType.CHECK) TableMeta.CHECKED else choices.firstOrNull().orEmpty().takeIf { type == ColumnType.SELECT }.orEmpty())
    }
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.table_filter_title, column)) },
        text = {
            when (type) {
                ColumnType.CHECK -> Column(Modifier.selectableGroup()) {
                    FilterOption(stringResource(R.string.table_checked), value == TableMeta.CHECKED) { value = TableMeta.CHECKED }
                    FilterOption(stringResource(R.string.table_unchecked), value != TableMeta.CHECKED) { value = "" }
                }
                ColumnType.SELECT -> Column {
                    // Значений больше, чем показано: недостающее набирают.
                    if (choices.size >= CHOICES_MAX) {
                        OutlinedTextField(
                            value = value,
                            onValueChange = { value = it },
                            label = { Text(stringResource(R.string.table_pick)) },
                            singleLine = true,
                        )
                    }
                    Column(Modifier.selectableGroup()) {
                        choices.forEach { choice -> FilterOption(choice, choice.equals(value, ignoreCase = true)) { value = choice } }
                    }
                }
                ColumnType.TEXT, ColumnType.NUMBER, ColumnType.DATE -> OutlinedTextField(
                    value = value,
                    onValueChange = { value = it },
                    label = { Text(stringResource(R.string.table_filter_contains)) },
                    singleLine = true,
                    keyboardOptions = if (type == ColumnType.NUMBER) KeyboardOptions(keyboardType = KeyboardType.Decimal) else KeyboardOptions.Default,
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = type == ColumnType.CHECK || value.isNotBlank(),
                onClick = { onApply(if (type == ColumnType.CHECK) value else value.trim()) },
            ) { Text(stringResource(R.string.done)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun FilterOption(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = TOUCH_TARGET)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Text(label, modifier = Modifier.padding(start = 12.dp))
    }
}

@Composable
private fun TableAction(icon: Int, label: Int, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(TOUCH_TARGET)) {
        Icon(
            painterResource(icon),
            contentDescription = stringResource(label),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(16.dp),
        )
    }
}

@Composable
private fun TableTextAction(label: Int, onClick: () -> Unit) {
    Text(
        stringResource(label),
        fontSize = 12.sp,
        color = LocalNoteInk.current(MaterialTheme.colorScheme.primary),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(6.dp))
            .clickableRow(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
    )
}
