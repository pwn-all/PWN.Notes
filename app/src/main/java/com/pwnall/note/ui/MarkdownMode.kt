package com.pwnall.note.ui

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.text.drawText
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CollectionInfo
import androidx.compose.ui.semantics.CollectionItemInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.collectionInfo
import androidx.compose.ui.semantics.collectionItemInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.fromHtml
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.toSize
import androidx.core.net.toUri
import com.pwnall.note.Block
import com.pwnall.note.BlockType
import com.pwnall.note.Diagram
import com.pwnall.note.DiagramEdge
import com.pwnall.note.Footnote
import com.pwnall.note.InlineKind
import com.pwnall.note.MATH_LANG
import com.pwnall.note.MERMAID_LANG
import com.pwnall.note.MathLevel
import com.pwnall.note.NodeShape
import com.pwnall.note.R
import com.pwnall.note.blocksToMarkdown
import com.pwnall.note.escapeHtmlText
import com.pwnall.note.formulaParts
import com.pwnall.note.htmlToPlainText
import com.pwnall.note.inlineMarks
import com.pwnall.note.markdownToNoteBlocks
import com.pwnall.note.webLinks
import com.pwnall.note.parseDiagram
import com.pwnall.note.PreviewBody
import com.pwnall.note.preparePreview
import com.pwnall.note.MarkedBlock
import javax.crypto.SecretKey
import kotlin.math.abs

/**
 * Три способа смотреть на одну заметку: собранной, разметкой и снова собранной, но без правки.
 *
 * Кнопка в нижнем углу переключает правку: визуально ↔ разметка, и показывает, где мы сейчас.
 * Просмотр стоит отдельно — глазом наверху, рядом с «закрепить»: он появляется только в
 * разметке, потому что смотреть готовый вид имеет смысл именно оттуда.
 */
enum class EditMode { VISUAL, MARKDOWN, PREVIEW }

/**
 * Заметка одним текстом разметки. Правда — в [blocks], а текст — производное от них. Блоки поменялись мимо текста —
 * запись или снимок легли в просмотре, откат к версии, правка грамматики, другой ключ, — и [value] собирается заново:
 * отставший текст первой же буквой стёр бы из заметки то, чего в нём нет. Поэтому и собирать его руками никому не надо.
 * Пока блоки — из набранного, текст остаётся таким, каким его набрали.
 */
internal class MarkdownText(private val blocks: SnapshotStateList<Block>) {
    /** Последняя правка текста и блоки, что из неё вышли. */
    private var edited by mutableStateOf<Pair<TextFieldValue, List<Block>>?>(null)

    /** Вложения и точки, что были в заметке, пока её правят разметкой: вырезанную строку вставят обратно. */
    private val seen = mutableListOf<Block>()

    /** Текст, который отдало само поле. */
    private var typed = ""

    /** Текст с выделением: тулбар ставит метки вокруг выделенного. Собранный заново — с курсором в конце. */
    val value: TextFieldValue by derivedStateOf {
        edited?.takeIf { (_, parsed) -> same(parsed) }?.first
            ?: blocksToMarkdown(blocks).trimEnd('\n').let { TextFieldValue(it, TextRange(it.length)) }
    }

    /**
     * Текст блоков [parsed] ещё верен. Пришедшая расшифровка записи — не повод собирать его заново: курсор прыгнул бы
     * посреди набора, а запись узнаётся в тексте и без неё.
     */
    private fun same(parsed: List<Block>): Boolean {
        if (parsed == blocks.toList()) return true
        val silent = parsed.filter { it.transcript.isBlank() }.mapTo(HashSet()) { it.id }
        return blocksToMarkdown(parsed) == blocksToMarkdown(blocks.map { if (it.id in silent) it.copy(transcript = "") else it })
    }

    /** Собрать заново и то, чего мимо не меняли: так текст открывают после визуального режима. */
    fun rebuild() {
        edited = null
    }

    /** Блок, чья строка сейчас ляжет в текст: по нему разбор и узнаёт её. */
    fun expect(block: Block) {
        seen += block
    }

    /**
     * Правка из поля, в котором стоял текст [shown]. Текст с тех пор сменили мимо поля (снимок лёг в этом же кадре) —
     * правка стёрла бы его: её не берём, а поле перечитает текст с ближайшим кадром.
     */
    fun type(next: TextFieldValue, shown: TextFieldValue) {
        if (value.text != shown.text && value.text != typed) return
        typed = next.text
        edit(next)
    }

    /** Правка разметки: текст сразу разбирается в блоки, вложения при этом остаются прежними. */
    fun edit(next: TextFieldValue) {
        // Поле разметки сообщает и о движении курсора. Разбирать текст заново на каждый тап
        // нельзя: у блоков сменились бы идентификаторы, заметка «сохранилась» бы без единой
        // правки, уехала наверх списка и вытеснила бы настоящие версии из истории.
        if (next.text != value.text) {
            val attached = blocks.filter { it.type in ATTACHMENT_BLOCKS }
            seen.removeAll { old -> attached.any { it.id == old.id } }
            seen += attached
            val parsed = markdownToNoteBlocks(next.text, seen + blocks).ifEmpty { listOf(Block()) }
            blocks.clear()
            blocks.addAll(parsed)
        }
        edited = next to blocks.toList()
    }
}

/** Кнопка в углу: значок и название текущего режима, нажатие — другой режим правки. */
@Composable
fun ModeSwitch(mode: EditMode, onSwitch: () -> Unit) {
    val icon = when (mode) {
        EditMode.VISUAL -> R.drawable.ic_text
        EditMode.MARKDOWN -> R.drawable.ic_code
        EditMode.PREVIEW -> R.drawable.ic_eye
    }
    val label = stringResource(
        when (mode) {
            EditMode.VISUAL -> R.string.mode_visual
            EditMode.MARKDOWN -> R.string.mode_markdown
            EditMode.PREVIEW -> R.string.mode_preview
        }
    )
    Row(
        Modifier
            .height(TOUCH_TARGET)
            .clip(RoundedCornerShape(10.dp))
            .clickable(role = Role.Button) { onSwitch() }
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painterResource(icon),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            label,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

/**
 * Заметка целиком одним полем с разметкой. Моноширинный шрифт: разметку видно по колонкам.
 *
 * Поле работает с выделением, а не с голым текстом: кнопки тулбара ставят метки вокруг
 * выделенного куска, и без выделения им не за что взяться.
 */
@Composable
@Suppress("DEPRECATION")
fun MarkdownEditor(
    value: TextFieldValue,
    focus: FocusRequester,
    hint: Color,
    onChange: (TextFieldValue) -> Unit,
) {
    BasicTextField(
        value = value,
        onValueChange = onChange,
        textStyle = TextStyle(
            fontFamily = FontFamily.Monospace,
            fontSize = 14.sp,
            lineHeight = 21.sp,
            color = MaterialTheme.colorScheme.onBackground,
        ),
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        decorationBox = { field ->
            if (value.text.isEmpty()) {
                Text(
                    stringResource(R.string.write_placeholder),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 14.sp,
                    color = hint,
                )
            }
            field()
        },
        // Фокус запрашивают снаружи: тап по пустому месту заметки продолжает набор здесь.
        modifier = Modifier.fillMaxWidth().heightIn(min = 320.dp).focusRequester(focus),
    )
}

/**
 * Готовый вид разметки. Правки здесь нет вовсе — это просмотр, а не третий редактор:
 * блоки те же самые, что покажет визуальный режим, поэтому и вид совпадает с ним, а не
 * с чужим движком Markdown.
 *
 * Здесь же рисуется то, чего в блочном редакторе нет и быть не может: формулы `$…$`,
 * схемы mermaid и сноски. Разметка — их родной вид, и просмотр — единственное место,
 * где их честно показывать.
 */
/**
 * Правки, размеченные по блокам заметки. Отдельный держатель, а не карта и не лямбда:
 * предпросмотр обязан оставаться пропускаемым, а карта для Compose нестабильна.
 */
@Immutable
class BlockMarks(private val byId: Map<String, MarkedBlock>) {
    operator fun get(id: String): MarkedBlock? = byId[id]?.takeIf { it.changed }
}

/**
 * Предпросмотр разметки.
 *
 * [marks] размечает правки прямо в тексте блока — этим история показывает, что в версии
 * пришло, а что уйдёт. Слитые блоки (многострочная формула) получают новый идентификатор
 * и пометок не имеют: они и в патче не строка, а несколько.
 *
 * [faded] — цвет отмеченных пунктов и сносок; на своём фоне заметки его подбирает редактор ([hintInk]).
 */
@Composable
fun MarkdownPreview(
    blocks: List<Block>,
    key: SecretKey?,
    marks: BlockMarks? = null,
    faded: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    LinkGuard { PreviewContent(blocks, key, marks, faded) }
}

/** Схемы, что открываются по нажатию сразу, как и раньше: сайт, письмо, звонок. */
private val OPEN_SCHEMES = setOf("http", "https", "mailto", "tel")

/** Сколько знаков адреса показываем в вопросе: длиннее — кнопки уехали бы за край окна. */
private const val LINK_SHOWN = 200

/** Сколько сносок показываем сразу, остальные — по «Ещё», как и строки ([visibleCount]). */
private const val FOOTNOTES_AT_ONCE = 200

/**
 * Ссылки просмотра и истории. Сам Compose открывает любой `href` одним нажатием: из
 * импортированной заметки это чужой deep link с параметрами автора, а file:// и вовсе роняет
 * приложение. Сайт, письмо и звонок открываются как раньше, остальное — после вопроса с адресом.
 */
@Composable
private fun LinkGuard(content: @Composable () -> Unit) {
    val context = LocalContext.current
    var asked by remember { mutableStateOf<String?>(null) }
    val handler = remember(context) {
        object : UriHandler {
            override fun openUri(uri: String) {
                if (uri.toUri().scheme.orEmpty().lowercase() in OPEN_SCHEMES) openLink(context, uri) else asked = uri
            }
        }
    }
    CompositionLocalProvider(LocalUriHandler provides handler, content = content)
    asked?.let { uri ->
        ConfirmDialog(
            icon = R.drawable.ic_link,
            title = stringResource(
                R.string.open_link_ask,
                if (uri.length > LINK_SHOWN) uri.take(LINK_SHOWN) + "…" else uri,
            ),
            confirmLabel = stringResource(R.string.open_note_action),
            onDismiss = { asked = null },
        ) {
            asked = null
            openLink(context, uri)
        }
    }
}

/**
 * Как браузер: только в то, что согласно открываться по ссылке. file:// — это
 * FileUriExposedException, чужое под разрешением — SecurityException, некому открыть —
 * ActivityNotFoundException; всё это просто «не открылось», а не падение. Адрес с `www.` — сайт и без схемы, а
 * `Https://`, набранное с большой буквы, система не узнаёт.
 */
internal fun openLink(context: Context, uri: String) {
    val address = if (uri.startsWith("www.", ignoreCase = true)) "https://$uri" else uri
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, address.toUri().normalizeScheme()).addCategory(Intent.CATEGORY_BROWSABLE))
    }
}

@Composable
private fun PreviewContent(blocks: List<Block>, key: SecretKey?, marks: BlockMarks?, faded: Color) {
    val outline = MaterialTheme.colorScheme.outlineVariant
    val accent = LocalNoteInk.current(MaterialTheme.colorScheme.primary)
    val body = remember(blocks.toList()) { preparePreview(blocks) }
    var pages by remember { mutableIntStateOf(1) }
    val shown = visibleCount(body.blocks, pages) { it }
    Column(Modifier.fillMaxWidth()) {
        body.blocks.take(shown).forEachIndexed { index, block ->
            val mark = marks?.get(block.id)
            // Текст размечается внутри строки, а картинку или таблицу — только полосой сбоку:
            // внутри них размечать нечего.
            if (mark != null && !block.isText) {
                MarkedBlockView(LocalGitColors.current.added) {
                    PreviewBlock(block, index, body, key, accent, faded, null)
                }
            } else {
                PreviewBlock(block, index, body, key, accent, faded, mark)
            }
        }

        ShowMore(shown, body.blocks.size) { pages++ }

        // Сноски — под всем текстом: пока он показан не весь, их черёд не пришёл.
        if (shown == body.blocks.size && body.footnotes.isNotEmpty()) {
            HorizontalDivider(Modifier.padding(top = 18.dp, bottom = 8.dp), color = outline)
            var notes by remember { mutableIntStateOf(FOOTNOTES_AT_ONCE) }
            body.footnotes.take(notes).forEach { footnote ->
                FootnoteRow(footnote, body.numbers, accent, faded)
            }
            ShowMore(notes, body.footnotes.size) { notes += FOOTNOTES_AT_ONCE }
        }
    }
}

/**
 * Строка с правкой: ушедшее вычеркнуто и залито красным, пришедшее залито зелёным. Обе части
 * стоят в одной строке, на своих местах, — правка читается как правка, а не как две непохожие
 * строки подряд.
 */
@Composable
private fun markedText(mark: MarkedBlock): AnnotatedString {
    val git = LocalGitColors.current
    val alpha = LocalTagColors.current.containerAlpha
    return remember(mark, git, alpha) {
        buildAnnotatedString {
            append(mark.text)
            for (range in mark.gone) {
                addStyle(
                    SpanStyle(
                        background = git.removed.copy(alpha = alpha),
                        textDecoration = TextDecoration.LineThrough,
                    ),
                    range.first,
                    range.last + 1,
                )
            }
            for (range in mark.came) {
                addStyle(SpanStyle(background = git.added.copy(alpha = alpha)), range.first, range.last + 1)
            }
        }
    }
}

/** Помеченный блок: полоса своей краски слева и её же лёгкая заливка под содержимым. */
@Composable
private fun MarkedBlockView(tint: Color, content: @Composable () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            // Полоса слева должна быть ростом с блок, а рост блока известен только по его
            // содержимому — отсюда и собственная высота строки.
            .height(IntrinsicSize.Min)
            .background(tint.copy(alpha = LocalTagColors.current.containerAlpha)),
    ) {
        Box(Modifier.width(3.dp).fillMaxHeight().background(tint))
        Box(Modifier.weight(1f).padding(start = 8.dp)) { content() }
    }
}

@Composable
private fun PreviewBlock(
    block: Block,
    index: Int,
    body: PreviewBody,
    key: SecretKey?,
    accent: Color,
    faded: Color,
    mark: MarkedBlock?,
) {
    val outline = MaterialTheme.colorScheme.outlineVariant
    Column(Modifier.fillMaxWidth()) {
            val code = if (block.type == BlockType.CODE) block.html.htmlToPlainText() else ""
            when {
                block.type == BlockType.CODE && block.lang == MERMAID_LANG -> DiagramView(code)
                block.type == BlockType.CODE && block.lang == MATH_LANG -> FormulaBlock(code)
                block.type == BlockType.CODE -> CodeText(code, block.lang)
                block.type == BlockType.IMAGE -> ImageBlockView(block, key, onDelete = null)
                block.type == BlockType.AUDIO -> AudioBlockView(
                    block = block,
                    key = key,
                    transcribing = false,
                    transcriptionFailed = false,
                    onTranscribe = {},
                    onDelete = null,
                )
                block.type == BlockType.FILE -> FileBlockView(block, key, onDelete = null)
                block.type == BlockType.LOCATION -> LocationBlockView(block, null) {}
                block.type == BlockType.TABLE -> TablePreview(block.rows, outline)
                // Строка с галочкой читается одним узлом: «отмечено» вместе со своим текстом.
                else -> Row(
                    Modifier.fillMaxWidth().padding(vertical = 1.dp).then(
                        if (block.type != BlockType.CHECK) Modifier
                        else Modifier.semantics(mergeDescendants = true) { toggleableState = ToggleableState(block.done) }
                    ),
                ) {
                    val marker = when (block.type) {
                        BlockType.BULLET -> "•"
                        BlockType.NUMBER -> "${numberOf(body.blocks, index)}."
                        BlockType.CHECK -> if (block.done) "☑" else "☐"
                        BlockType.QUOTE -> "│"
                        else -> ""
                    }
                    if (marker.isNotEmpty()) {
                        Text(
                            marker,
                            fontSize = 16.sp,
                            color = MaterialTheme.colorScheme.onBackground,
                            // «☑» и «│» TalkBack читает названиями знаков: галочку уже сказало состояние строки.
                            modifier = Modifier.width(28.dp).then(
                                if (block.type == BlockType.CHECK || block.type == BlockType.QUOTE) {
                                    Modifier.clearAndSetSemantics { }
                                } else {
                                    Modifier
                                }
                            ),
                        )
                    }
                    // Уровень заголовка виден размером: `#` крупнее, чем `###`.
                    val size = if (block.type != BlockType.HEAD) 16.sp else when (
                        if (block.level in 1..6) block.level else 2
                    ) {
                        1 -> 22.sp
                        2 -> 19.sp
                        3 -> 17.sp
                        else -> 16.sp
                    }
                    Text(
                        if (mark == null) {
                            inlineAnnotated(block.html, body.numbers, accent, size)
                        } else {
                            markedText(mark)
                        },
                        fontSize = size,
                        fontWeight = if (block.type == BlockType.HEAD) FontWeight.Bold else FontWeight.Normal,
                        color = if (block.done) faded else MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.weight(1f).then(
                            if (block.type == BlockType.HEAD) Modifier.headingText() else Modifier
                        ),
                    )
                }
            }
    }
}

/** Столько столбцов таблицы делят ширину экрана в просмотре. */
private const val FITTING_COLUMNS = 4

/** Таблицей, а не россыпью ячеек: TalkBack называет строку и столбец каждой. */
@Composable
private fun TablePreview(rows: List<List<String>>, outline: Color) {
    val columns = rows.maxOfOrNull { it.size } ?: 0
    var pages by remember { mutableIntStateOf(1) }
    val (high, wide) = visibleCells(rows.size, columns, pages)
    // Больше столбцов на ширину экрана не ложится: такая таблица прокручивается вбок, как и в правке.
    val scrolls = wide > FITTING_COLUMNS
    val scroll = rememberScrollState()
    Column(
        Modifier.fillMaxWidth().padding(vertical = 6.dp)
            .then(if (scrolls) Modifier.horizontalScroll(scroll) else Modifier)
            .semantics { collectionInfo = CollectionInfo(rows.size, columns) },
    ) {
        rows.take(high).forEachIndexed { row, cells ->
            Row(if (scrolls) Modifier else Modifier.fillMaxWidth()) {
                // Недостающие ячейки короткой строки — пустыми: иначе остальные встали бы не под свои заголовки.
                repeat(wide) { column ->
                    Text(
                        cells.getOrElse(column) { "" },
                        fontSize = 14.sp,
                        fontWeight = if (row == 0) FontWeight.SemiBold else FontWeight.Normal,
                        color = MaterialTheme.colorScheme.onBackground,
                        modifier = (if (scrolls) Modifier.width(TABLE_COLUMN_WIDTH) else Modifier.weight(1f))
                            .border(1.dp, outline)
                            .padding(horizontal = 8.dp, vertical = 6.dp)
                            .semantics { collectionItemInfo = CollectionItemInfo(row, 1, column, 1) },
                    )
                }
            }
        }
    }
    if (high < rows.size) ShowMore(high, rows.size) { pages++ } else ShowMore(wide, columns) { pages++ }
}

@Composable
private fun FootnoteRow(footnote: Footnote, numbers: Map<String, Int>, accent: Color, faded: Color) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text(
            "${footnote.number}.",
            fontSize = 13.sp,
            color = accent,
            modifier = Modifier.width(24.dp),
        )
        Text(
            inlineAnnotated(escapeHtmlText(footnote.text), numbers, accent, 13.sp),
            fontSize = 13.sp,
            color = faded,
            modifier = Modifier.weight(1f),
        )
    }
}

/** Блок кода с подсветкой — он же запасной вид для схемы, которую мы не поняли. */
@Composable
private fun CodeText(code: String, lang: String) {
    val colors = codeColors()
    val painted = remember(code, lang, colors) {
        CodeHighlight(lang, colors).filter(AnnotatedString(code)).text
    }
    Text(
        painted,
        fontFamily = FontFamily.Monospace,
        fontSize = 13.sp,
        color = colors.plain,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(12.dp),
    )
}

/** Выключная формула: отдельной строкой, по центру и крупнее текста. */
@Composable
private fun FormulaBlock(tex: String) {
    val size = 19.sp
    val text = remember(tex) { buildAnnotatedString { appendFormula(tex, size) } }
    Text(
        text,
        fontFamily = FontFamily.Serif,
        fontSize = size,
        textAlign = TextAlign.Center,
        color = MaterialTheme.colorScheme.onBackground,
        modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
    )
}

/** Сайт, набранный просто адресом, нажимается, как и ссылка с текстом: разметка пишет его без скобок. */
private fun AnnotatedString.withWebLinks(): AnnotatedString {
    val sites = webLinks(text).filterNot { (address, at) -> hasLinkAnnotations(at, at + address.length) }
    if (sites.isEmpty()) return this
    val style = TextLinkStyles(SpanStyle(textDecoration = TextDecoration.Underline))
    return buildAnnotatedString {
        append(this@withWebLinks)
        sites.forEach { (address, at) -> addLink(LinkAnnotation.Url(address, style), at, at + address.length) }
    }
}

/** Текст блока: формулы `$…$` собраны, ссылки на сноски стали номерами. */
private fun inlineAnnotated(
    html: String,
    numbers: Map<String, Int>,
    accent: Color,
    size: TextUnit,
): AnnotatedString {
    val base = AnnotatedString.fromHtml(html).withWebLinks()
    val marks = inlineMarks(base.text)
    if (marks.isEmpty()) return base
    return buildAnnotatedString {
        var at = 0
        marks.forEach { mark ->
            if (mark.start > at) append(base.subSequence(at, mark.start))
            val number = numbers[mark.text]
            when {
                mark.kind != InlineKind.FOOTNOTE -> appendFormula(mark.text, size)
                number != null -> withStyle(
                    SpanStyle(
                        baselineShift = BaselineShift.Superscript,
                        fontSize = size * 0.7f,
                        color = accent,
                    )
                ) { append(number.toString()) }
                // Ссылка на сноску, которой нет: показываем как написано, а не глотаем.
                else -> append(base.subSequence(mark.start, mark.end))
            }
            at = mark.end
        }
        if (at < base.length) append(base.subSequence(at, base.length))
    }
}

/** Формула кусками: надстрочное и подстрочное умеет сам Compose, шрифт с засечками — вид TeX. */
private fun AnnotatedString.Builder.appendFormula(tex: String, size: TextUnit) {
    withStyle(SpanStyle(fontFamily = FontFamily.Serif)) {
        formulaParts(tex).forEach { part ->
            when (part.level) {
                MathLevel.BASE -> append(part.text)
                MathLevel.SUP -> withStyle(
                    SpanStyle(baselineShift = BaselineShift.Superscript, fontSize = size * 0.72f)
                ) { append(part.text) }
                MathLevel.SUB -> withStyle(
                    SpanStyle(baselineShift = BaselineShift.Subscript, fontSize = size * 0.72f)
                ) { append(part.text) }
            }
        }
    }
}

// ---------------------------------------------------------------- схемы mermaid

private val BOX_WIDTH = 116.dp
private val BOX_HEIGHT = 46.dp
private val BOX_GAP_X = 14.dp
private val BOX_GAP_Y = 34.dp
private val LABEL_GAP = 96.dp
private val TRACK_STEP = 6.dp
private val LABEL_LINE = 16.sp
private const val DETOURS_MAX = 8
/** Больше строк подписям промежутка не нужно: дальние стрелки веера и так расходятся вбок. */
private const val LINES_MAX = 8

/**
 * Где на холсте рамки и какой дорогой идёт стрелка, чтобы ни под одной чужой не пройти: скрытая рамкой, она пропала бы или
 * вышла бы не из того узла. В соседний ряд — прямая. Через ряд и назад — обход по промежуткам, и у каждого своя дорожка
 * через [step]: на общей не видно, какая стрелка куда свернула. Под дорожки промежутки шире [gap].
 */
internal class DiagramLayout(private val diagram: Diagram, val box: Size, gap: Size, private val step: Float, margin: Float = 0f) {
    private val track = HashMap<Int, Int>().apply {
        diagram.edges.forEachIndexed { index, edge -> if (level(edge.to) - level(edge.from) != 1) put(index, size) }
    }
    val detours = track.size

    // Сверху вниз подписи прямых в одном промежутке встают друг под другом: строка — каждой, и ещё одну заденут обходы.
    private val lines = if (!diagram.vertical) 0 else diagram.edges.indices
        .filter { it !in track && diagram.edges[it].label.isNotBlank() }
        .groupingBy { level(diagram.edges[it].from) }.eachCount().values.maxOrNull()?.coerceAtMost(LINES_MAX) ?: 0
    private val base = Size(gap.width, maxOf(gap.height, (if (detours > 0) lines + 1 else lines) * step))
    val gap = Size(base.width + detours * step, base.height + detours * step)

    // Дальше — вдоль рядов и поперёк: у схемы слева направо это x и y, у схемы сверху вниз — наоборот.
    private val boxAlong = if (diagram.vertical) box.height else box.width
    private val boxAcross = if (diagram.vertical) box.width else box.height
    private val halfAlong = (if (diagram.vertical) base.height else base.width) / 2
    private val halfAcross = (if (diagram.vertical) base.width else base.height) / 2
    private val cellAlong = boxAlong + (if (diagram.vertical) this.gap.height else this.gap.width)
    private val cellAcross = boxAcross + (if (diagram.vertical) this.gap.width else this.gap.height)

    // Дорожкам за последним столбцом половины промежутка мало.
    val size = spot(diagram.levels * cellAlong, diagram.widest * cellAcross + detours * step + margin).let { Size(it.x, it.y) }

    private fun level(node: Int) = diagram.nodes[node].level
    private fun spot(along: Float, across: Float) = if (diagram.vertical) Offset(across, along) else Offset(along, across)
    private fun slant(edge: DiagramEdge) = abs(diagram.nodes[edge.to].slot - diagram.nodes[edge.from].slot)
    private fun along(node: Int) = (level(node) + 0.5f) * cellAlong
    private fun across(node: Int) = (diagram.nodes[node].slot + 0.5f) * cellAcross

    fun centre(node: Int) = spot(along(node), across(node))

    /** Ломаная стрелки [index]: у прямой две точки, у обхода вторая и третья — первый поворот. Начало бывает под своей рамкой. */
    fun route(index: Int): List<Offset> {
        val (from, to) = diagram.edges[index]
        val n = track[index] ?: return listOf(spot(along(from) + boxAlong / 2, across(from)), spot(along(to) - boxAlong / 2, across(to)))
        /** Дорожка в промежутке перед рядом [level]. */
        fun before(level: Int) = (level - 0.5f) * cellAlong + boxAlong / 2 + halfAlong + n * step
        val lane = across(to) + boxAcross / 2 + halfAcross + n * step
        // Не из середины: там уже идёт прямая.
        val out = across(from) + boxAcross / 4
        val back = level(to) < level(from)
        val turn = before(if (back) level(from) else level(from) + 1)
        val start = listOf(spot(along(from), out), spot(turn, out), spot(turn, lane))
        return start + if (back) listOf(spot(along(to), lane), spot(along(to), across(to) + boxAcross / 2))
        else listOf(spot(before(level(to)), lane), spot(before(level(to)), across(to)), spot(along(to) - boxAlong / 2, across(to)))
    }

    /** Шире подпись стрелки [index] не бывает: ушла бы под рамку или за край. */
    fun labelWidth(index: Int): Float = if (index !in track && !diagram.vertical) gap.width else box.width + gap.width

    /**
     * Где подписи стрелок размером [texts] (null — подписи нет): каждая у своей линии и не на другой. Обходы — первыми: у
     * них место одно, за ними — прямые от менее наклонных: наклонная находит место и дальше. Все строки у прямой заняты —
     * первая из них.
     */
    fun labels(texts: List<Size?>): List<Offset?> {
        val placed = mutableMapOf<Int, Rect>()
        for (index in texts.indices.sortedWith(compareBy({ it !in track }, { slant(diagram.edges[it]) }))) {
            val spots = spots(index, texts[index] ?: continue)
            placed[index] = spots.firstOrNull { spot -> placed.values.none(spot::overlaps) } ?: spots.first()
        }
        return texts.indices.map { placed[it]?.topLeft }
    }

    private fun spots(index: Int, text: Size): List<Rect> {
        val way = route(index)
        if (way.size > 2) {
            // Сверху вниз — у своей рамки, под своей дорожкой: дальше обход в щели между столбцами, подписи там не поместиться.
            val spot = if (diagram.vertical) Offset(way[1].x + 4f, way[1].y)
            else ((way[2] + way[3]) / 2f).let { Offset(it.x - text.width / 2, it.y - text.height) }
            return listOf(Rect(spot, text))
        }
        val (start, end) = way
        // От начала стрелки: у развилки подписи — о том, куда свернуть.
        if (diagram.vertical) {
            val lines = ((end.y - start.y) / text.height).toInt().coerceAtLeast(1)
            return List(lines) { start + (end - start) * ((it + 0.5f) / lines) }.map { Rect(Offset(it.x + 4f, it.y - text.height / 2), text) }
        }
        return listOf(0.25f, 0.75f, 0.5f).map { start + (end - start) * it }.flatMap { spot ->
            val left = maxOf(start.x, minOf(spot.x - text.width / 2, end.x - text.width))
            listOf(Rect(Offset(left, spot.y - text.height), text), Rect(Offset(left, spot.y), text))
        }
    }
}

/**
 * Блок-схема mermaid. Узлы стоят рядами по длине пути от начала, ряд не влезает в ширину
 * экрана — схема прокручивается вбок, а не сжимается в нечитаемое.
 */
@Composable
private fun DiagramView(chart: String) {
    val diagram = remember(chart) { parseDiagram(chart) }
    if (diagram == null) {
        // Не блок-схема: показываем как код. Соврать картинкой было бы хуже.
        CodeText(chart, MERMAID_LANG)
        return
    }
    val density = LocalDensity.current
    val layout = remember(diagram, density) {
        with(density) {
            // Подписи стрелок, что идут вбок, стоят между рамками, а у идущих вниз — справа от линии, и за последним столбцом.
            val labelled = diagram.edges.any { it.label.isNotBlank() }
            val labels = if (labelled) LABEL_GAP else 0.dp
            val gapX = if (diagram.vertical) BOX_GAP_X else maxOf(labels, BOX_GAP_Y)
            // Дорожка с подписью — не уже строки текста, а она растёт вместе с размером шрифта.
            val text = if (labelled) LABEL_LINE.toPx() else 0f
            DiagramLayout(
                diagram, Size(BOX_WIDTH.toPx(), BOX_HEIGHT.toPx()), Size(gapX.toPx(), maxOf(BOX_GAP_Y.toPx(), text * 2)),
                step = maxOf(TRACK_STEP.toPx(), text), margin = if (diagram.vertical) labels.toPx() else 0f,
            )
        }
    }
    // Цепочку в тысячу с лишним узлов холст Compose не вмещает, а из десятка обходов вышел бы клубок — тоже кодом.
    val fits = layout.detours <= DETOURS_MAX &&
        runCatching { Constraints.fixed(layout.size.width.toInt(), layout.size.height.toInt()) }.isSuccess
    if (!fits) {
        CodeText(chart, MERMAID_LANG)
        return
    }
    val measurer = rememberTextMeasurer()
    val fill = MaterialTheme.colorScheme.surfaceVariant
    val line = MaterialTheme.colorScheme.outline
    val ink = MaterialTheme.colorScheme.onSurface
    // Подписи стрелок, в отличие от узлов, лежат прямо на фоне.
    val faded = LocalNoteInk.current(MaterialTheme.colorScheme.onSurfaceVariant)
    val labels = remember(layout, measurer, faded) {
        diagram.edges.mapIndexed { index, edge ->
            if (edge.label.isBlank()) null else measurer.measure(
                AnnotatedString(edge.label),
                TextStyle(fontSize = 11.sp, color = faded),
                overflow = TextOverflow.Ellipsis,
                maxLines = 1,
                constraints = Constraints(maxWidth = layout.labelWidth(index).toInt()),
            )
        }
    }
    val places = remember(labels) { layout.labels(labels.map { it?.size?.toSize() }) }
    // Холст TalkBack не прочтёт — схему ему словами: кто куда ведёт, и узлы без связей.
    val spoken = remember(diagram) {
        val linked = diagram.edges.flatMap { listOf(it.from, it.to) }.toSet()
        val arrows = diagram.edges.map { edge ->
            val way = "${diagram.nodes[edge.from].label} → ${diagram.nodes[edge.to].label}"
            if (edge.label.isBlank()) way else "$way (${edge.label})"
        }
        (arrows + diagram.nodes.filterIndexed { index, _ -> index !in linked }.map { it.label }).joinToString("; ")
    }

    Box(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(vertical = 8.dp),
    ) {
        Canvas(
            Modifier.requiredSize(with(density) { layout.size.toDpSize() }).semantics {
                contentDescription = spoken
                role = Role.Image
            },
        ) {
            val (boxW, boxH) = layout.box
            val dashes = PathEffect.dashPathEffect(floatArrayOf(12f, 10f))

            diagram.edges.forEachIndexed { index, edge ->
                val way = layout.route(index)
                val back = diagram.nodes[edge.to].level < diagram.nodes[edge.from].level
                way.zipWithNext { start, end ->
                    drawLine(color = line, start = start, end = end, strokeWidth = 2f, pathEffect = if (edge.dashed) dashes else null)
                }
                val point = when {
                    back -> if (diagram.vertical) Offset(-1f, 0f) else Offset(0f, -1f)
                    diagram.vertical -> Offset(0f, 1f)
                    else -> Offset(1f, 0f)
                }
                arrowHead(way.last(), point, line)
                labels[index]?.let { drawText(it, topLeft = places[index]!!) }
            }

            diagram.nodes.indices.forEach { index ->
                val node = diagram.nodes[index]
                val middle = layout.centre(index)
                val corner = Offset(middle.x - boxW / 2, middle.y - boxH / 2)
                val size = Size(boxW, boxH)
                when (node.shape) {
                    NodeShape.DIAMOND -> {
                        val path = Path().apply {
                            moveTo(middle.x, middle.y - boxH / 2)
                            lineTo(middle.x + boxW / 2, middle.y)
                            lineTo(middle.x, middle.y + boxH / 2)
                            lineTo(middle.x - boxW / 2, middle.y)
                            close()
                        }
                        drawPath(path, fill)
                        drawPath(path, line, style = Stroke(width = 2f))
                    }
                    else -> {
                        val radius = CornerRadius(if (node.shape == NodeShape.ROUND) boxH / 2 else 10f)
                        drawRoundRect(fill, corner, size, radius)
                        drawRoundRect(line, corner, size, radius, style = Stroke(width = 2f))
                    }
                }
                val layout = measurer.measure(
                    AnnotatedString(node.label),
                    TextStyle(fontSize = 12.sp, color = ink, textAlign = TextAlign.Center),
                    overflow = TextOverflow.Ellipsis,
                    maxLines = 2,
                    constraints = Constraints(maxWidth = (boxW - 16f).toInt()),
                )
                drawText(
                    layout,
                    topLeft = Offset(
                        middle.x - layout.size.width / 2f,
                        middle.y - layout.size.height / 2f,
                    ),
                )
            }
        }
    }
}

/** Наконечник стрелки в конце связи; [way] — куда она смотрит, единичным шагом по оси. */
private fun DrawScope.arrowHead(at: Offset, way: Offset, color: Color) {
    val path = Path().apply {
        moveTo(at.x, at.y)
        lineTo(at.x - 12f * way.x - 7f * way.y, at.y - 12f * way.y - 7f * way.x)
        lineTo(at.x - 12f * way.x + 7f * way.y, at.y - 12f * way.y + 7f * way.x)
        close()
    }
    drawPath(path, color)
}
