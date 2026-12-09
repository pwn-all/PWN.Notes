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
 * Таблица. Ячейки лежат в [Block.rows]; первая строка — заголовок и рисуется полужирным.
 *
 * shortcut: ширина колонок одинаковая и фиксированная, таблица прокручивается вбок.
 * Автоподбор ширины под содержимое потребовал бы измерения текста и двух проходов вёрстки —
 * если понадобится, начинать надо с SubcomposeLayout, а не с подкручивания этой константы.
 */
@Composable
@Suppress("DEPRECATION")
fun TableBlockView(
    block: Block,
    onChange: (Block) -> Unit,
    onDelete: () -> Unit,
) {
    val rows = block.rows.ifEmpty { listOf(listOf("", ""), listOf("", "")) }
    val columns = rows.maxOf { it.size }
    val border = MaterialTheme.colorScheme.outlineVariant

    fun edit(row: Int, column: Int, value: String) {
        val next = rows.mapIndexed { r, cells ->
            val padded = cells + List((columns - cells.size).coerceAtLeast(0)) { "" }
            if (r == row) padded.toMutableList().also { it[column] = value } else padded
        }
        onChange(block.copy(rows = next))
    }

    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.block_table),
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp),
            )
            Box(Modifier.weight(1f))
            TableAction(R.drawable.ic_add, R.string.table_add_row) {
                onChange(block.copy(rows = rows + listOf(List(columns) { "" })))
            }
            TableAction(R.drawable.ic_table, R.string.table_add_column) {
                onChange(block.copy(rows = rows.map { it + "" }))
            }
            TableAction(R.drawable.ic_close, R.string.delete, onDelete)
        }
        Box(Modifier.horizontalScroll(rememberScrollState())) {
            Column(
                Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .border(1.dp, border, RoundedCornerShape(10.dp))
                    // Пустая ячейка — безымянное поле: TalkBack называет хотя бы её строку и столбец.
                    .semantics { collectionInfo = CollectionInfo(rows.size, columns) },
            ) {
                rows.forEachIndexed { r, cells ->
                    Row(Modifier.fillMaxWidth()) {
                        repeat(columns) { c ->
                            val value = cells.getOrElse(c) { "" }
                            Box(
                                Modifier
                                    .width(TABLE_COLUMN_WIDTH)
                                    .border(0.5.dp, border)
                                    .padding(horizontal = 8.dp, vertical = 8.dp),
                            ) {
                                BasicTextField(
                                    value = value,
                                    onValueChange = { edit(r, c, it) },
                                    textStyle = TextStyle(
                                        fontSize = 14.sp,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        fontWeight = if (r == 0) FontWeight.SemiBold else FontWeight.Normal,
                                    ),
                                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .semantics { collectionItemInfo = CollectionItemInfo(r, 1, c, 1) },
                                )
                            }
                        }
                    }
                }
            }
        }
        // Удалять последнюю строку и последний столбец нечем — таблица из нуля ячеек не таблица.
        if (rows.size > 1 || columns > 1) {
            Row(Modifier.padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (rows.size > 1) {
                    TableTextAction(R.string.table_delete_row) {
                        onChange(block.copy(rows = rows.dropLast(1)))
                    }
                }
                if (columns > 1) {
                    TableTextAction(R.string.table_delete_column) {
                        onChange(block.copy(rows = rows.map { it.dropLast(1) }))
                    }
                }
            }
        }
    }
}

private val TABLE_COLUMN_WIDTH = 128.dp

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
        color = MaterialTheme.colorScheme.primary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(6.dp))
            .clickableRow(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
    )
}
