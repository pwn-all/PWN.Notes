package com.pwnall.note.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.times
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.pwnall.note.Block
import com.pwnall.note.CONTEXT
import com.pwnall.note.DiffKind
import com.pwnall.note.DiffLine
import com.pwnall.note.FileStat
import com.pwnall.note.GitCommit
import com.pwnall.note.HASH_MIN
import com.pwnall.note.MarkedBlock
import com.pwnall.note.PatchKind
import com.pwnall.note.PatchLine
import com.pwnall.note.R
import com.pwnall.note.RENAME_MIN
import com.pwnall.note.REVISIONS
import com.pwnall.note.TITLE_MAX
import com.pwnall.note.abbrev
import com.pwnall.note.asListDate
import com.pwnall.note.commitChain
import com.pwnall.note.diffLines
import com.pwnall.note.markBlocks
import com.pwnall.note.emphasise
import com.pwnall.note.patch
import com.pwnall.note.quotePath
import com.pwnall.note.renamePath
import com.pwnall.note.similarity
import com.pwnall.note.statBar
import com.pwnall.note.statGraphWidth
import com.pwnall.note.statNumberWidth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import javax.crypto.SecretKey

/** Идентификатор нынешнего состояния заметки: отдельной записи в истории у него нет. */
const val CURRENT_VERSION = 0L

/**
 * Версия заметки, готовая к показу: заголовок, тело построчно — для сравнения — и теми же
 * блоками — для вида «как заметка».
 * Расшифровкой занимается тот, кто открывает окно, — ключ живёт в редакторе, а не здесь.
 */
@Immutable
data class HistoryVersion(
    val id: Long,
    val at: Long,
    val title: String,
    val lines: List<String>,
    val blocks: List<Block> = emptyList(),
    /** Черновик: несохранённое с прошлого захода, а не сохранённая версия. */
    val draft: Boolean = false,
)

// ── Сетка ────────────────────────────────────────────────────────────────────────────────────
//
// Весь экран лежит на одной измеренной клетке моноширинного шрифта: и номера строк, и полоска
// правок, и рельс графа. Поэтому размеры здесь в dp и sp, а не в пикселях: прежний рельс был
// набран сырыми пикселями и превращался в точку на плотном экране и в кляксу на редком.

private val MONO = 13.sp
private val LINE = 18.sp
private val GRAPH_WIDTH = 28.dp
private val GRAPH_RAIL = 1.5.dp
private val GRAPH_GAP = 7.dp
private val ROW_PAD = 6.dp
private val GUTTER_PAD = 4.dp
private val RULE = 1.dp

/** Хэши всех версий и общая длина сокращения — то, чем версия представляется человеку. */
@Immutable
private data class Names(val commits: List<String>, val short: Int) {
    fun commit(index: Int): String = commits.getOrNull(index)?.take(short).orEmpty()
}

/**
 * История заметки так, как её печатает git: слева граф коммитов, у каждой версии свой хэш,
 * строка `--stat` и полоска правок; внутри — настоящий патч с заголовками `@@ -a,b +c,d @@`
 * и двумя колонками номеров строк.
 *
 * Хэши не декоративные: это SHA-1 над теми же байтами, что взял бы `git hash-object`, поэтому
 * `e69de29…` у пустой версии — та же известная константа, что и в любом репозитории.
 *
 * Сравнение всегда идёт от нынешней заметки к выбранной версии, а не между соседними: вопрос,
 * на который отвечает это окно, ровно один — «что изменится, если вернуть вот эту». Строка
 * команды над патчем называет ровно то, что показано ниже, и не обещает лишнего.
 *
 * Открытая версия смотрится двумя способами, переключатель — в верхней строке: патчем и
 * просто заметкой, ровно как её показывает предпросмотр разметки. [key] нужен только второму
 * виду — им открываются вложения.
 *
 * [versions] идут от свежих к старым, и первая — нынешнее состояние заметки.
 *
 * Корзина в верхней строке стирает то, что на экране: открытую версию ([onDelete] получает её
 * id) или, в списке, всю историю ([onClear]). Иначе вставленный по ошибке и тут же убранный
 * пароль жил бы ещё до [REVISIONS] версий, и стереть его можно было бы только вместе с заметкой.
 */
@Composable
fun HistoryDialog(
    versions: List<HistoryVersion>,
    key: SecretKey?,
    onDismiss: () -> Unit,
    onDelete: (id: Long) -> Unit,
    onClear: () -> Unit,
    onRestore: (Long) -> Unit,
) {
    val current = versions.firstOrNull()
    var opened by remember { mutableStateOf<Long?>(null) }
    // Стирание насовсем — только после вопроса: что спрашиваем, версию или всю историю.
    var deleting by remember { mutableStateOf<HistoryVersion?>(null) }
    var clearing by remember { mutableStateOf(false) }
    var full by remember(opened) { mutableStateOf(false) }
    // По умолчанию версия показывается самой заметкой: так её читают, а не разбирают.
    // Патч с номерами строк — рядом, по переключателю.
    var visual by remember { mutableStateOf(true) }
    val shownIndex = versions.indexOfFirst { it.id == opened }
    val shown = versions.getOrNull(shownIndex)

    // Хэши считаются первыми и разом: три SHA-1 на версию — это микросекунды, зато строки
    // получают свою личность раньше, чем досчитается хоть одно сравнение.
    var names by remember(versions) { mutableStateOf(Names(emptyList(), HASH_MIN)) }
    LaunchedEffect(versions) {
        names = withContext(Dispatchers.Default) {
            val commits = commitChain(versions.map { GitCommit(it.at, it.title, it.lines) })
            // Длина одна на весь набор: колонка хэшей должна быть ровной.
            Names(commits, abbrev(commits))
        }
    }

    // Сравнение — таблица наибольшей общей подпоследовательности, O(n·m) на версию, а версий
    // два десятка: в композиции это заметная пауза. Публикуем по одной, сверху вниз, чтобы
    // видимые строки заполнялись первыми.
    var diffs by remember(versions) { mutableStateOf<Map<Long, List<DiffLine>>>(emptyMap()) }
    LaunchedEffect(versions) {
        val built = LinkedHashMap<Long, List<DiffLine>>(versions.size)
        for (version in versions) {
            built[version.id] = withContext(Dispatchers.Default) {
                diffLines(current?.lines.orEmpty(), version.lines)
            }
            diffs = LinkedHashMap(built)
            yield()
        }
    }

    // Куски и подсветка слов считаются для одной открытой версии, а не для всех сразу.
    var rows by remember { mutableStateOf<List<PatchLine>>(emptyList()) }
    LaunchedEffect(opened, full, diffs) {
        val diff = diffs[opened]
        rows = if (diff == null) {
            emptyList()
        } else {
            withContext(Dispatchers.Default) {
                emphasise(patch(diff, if (full) Int.MAX_VALUE else CONTEXT))
            }
        }
    }

    // «Назад» достаётся окну диалога, а не экрану под ним: BackHandler снаружи его не увидел бы.
    fun back() {
        if (shown == null) onDismiss() else opened = null
    }

    Dialog(
        onDismissRequest = ::back,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        // Во весь экран, а не карточкой посреди него: патч — это широкие строки с номерами,
        // и каждый отданный полям пиксель уезжает в перенос. Цвет — background, тот же, что
        // под самой заметкой: на нём проверен контраст и на нём же рисует предпросмотр.
        val pane = stringResource(R.string.history)
        // Окно собрано руками: без paneTitle TalkBack не скажет, что открылась история.
        Surface(Modifier.fillMaxSize().semantics { paneTitle = pane }, color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                HistoryBar(
                    sha = if (shown != null) names.commit(shownIndex) else "",
                    date = when {
                        shown == null -> ""
                        shown.id == CURRENT_VERSION -> stringResource(R.string.history_now)
                        else -> shown.at.asListDate()
                    },
                    restorable = shown != null && shown.id != CURRENT_VERSION,
                    visual = visual,
                    switchable = shown != null,
                    trash = when {
                        shown == null && versions.size > 1 -> stringResource(R.string.history_clear)
                        shown != null && shown.id != CURRENT_VERSION -> stringResource(R.string.history_delete_version)
                        else -> null
                    },
                    onBack = ::back,
                    onSwitch = { visual = !visual },
                    onTrash = { if (shown == null) clearing = true else deleting = shown },
                    onRestore = { shown?.let { onRestore(it.id) } },
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                when {
                    shown != null && visual ->
                        NotePane(shown, key, diffs[shown.id].orEmpty())
                    shown != null -> DiffPane(
                        rows = rows,
                        loaded = diffs.containsKey(shown.id),
                        onToggleContext = { full = !full },
                    )
                    versions.size <= 1 -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            stringResource(R.string.history_empty),
                            fontSize = 14.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(32.dp),
                        )
                    }
                    else -> GitLog(
                        versions = versions,
                        names = names,
                        diffs = diffs,
                        selected = opened,
                        onOpen = { opened = it },
                    )
                }
            }
        }
    }

    deleting?.let { version ->
        DeleteConfirm(
            title = stringResource(R.string.history_delete_version_ask),
            onDismiss = { deleting = null },
        ) {
            deleting = null
            opened = null
            onDelete(version.id)
        }
    }
    if (clearing) {
        DeleteConfirm(
            title = stringResource(R.string.history_clear_ask),
            message = stringResource(R.string.history_clear_msg),
            confirmLabel = stringResource(R.string.clear),
            onDismiss = { clearing = false },
        ) {
            clearing = false
            onClear()
        }
    }
}

/**
 * Версия как заметка: то же, что показывает предпросмотр разметки, только из истории — и с
 * пометками, что в этой версии придёт, а что с ней уйдёт. Без них предпросмотр честно показывал
 * бы одно её содержимое и умалчивал ровно о том, ради чего историю открывают.
 */
@Composable
private fun NotePane(version: HistoryVersion, key: SecretKey?, diff: List<DiffLine>) {
    // Сравнение слов — в фоне, как у патча: на длинной заметке оно держало бы экран. До него версия видна без пометок.
    val marked by produceState(version.blocks.map { MarkedBlock(it) }, version.blocks, diff) {
        value = withContext(Dispatchers.Default) { markBlocks(version.blocks, diff) }
    }
    val marks = remember(marked) { BlockMarks(marked.associateBy { it.block.id }) }
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        if (version.title.isNotBlank()) {
            Text(
                version.title.take(TITLE_MAX),
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.padding(bottom = 10.dp).headingText(),
            )
        }
        MarkdownPreview(marked.map { it.block }, key, marks)
    }
}

/**
 * Верхняя строка окна: назад, кто показан, стирание и возврат версии.
 * [trash] — подпись корзины; null — корзины нет.
 */
@Composable
private fun HistoryBar(
    sha: String,
    date: String,
    restorable: Boolean,
    visual: Boolean,
    switchable: Boolean,
    trash: String?,
    onBack: () -> Unit,
    onSwitch: () -> Unit,
    onTrash: () -> Unit,
    onRestore: () -> Unit,
) {
    val git = LocalGitColors.current
    Row(
        Modifier.fillMaxWidth().padding(start = 8.dp, end = 12.dp, top = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) {
            Icon(
                painterResource(R.drawable.ic_back),
                contentDescription = stringResource(R.string.back),
                tint = MaterialTheme.colorScheme.onBackground,
            )
        }
        val title = stringResource(R.string.history)
        Text(
            if (sha.isEmpty()) {
                AnnotatedString(title)
            } else {
                buildAnnotatedString {
                    withStyle(SpanStyle(color = git.commit, fontFamily = FontFamily.Monospace)) {
                        append(sha)
                    }
                    append("  ")
                    withStyle(SpanStyle(color = git.muted)) { append(date) }
                }
            },
            fontSize = if (sha.isEmpty()) 17.sp else 15.sp,
            fontWeight = if (sha.isEmpty()) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f).headingText(),
        )
        // Значок показывает не нынешний вид, а тот, куда ведёт нажатие: подписи рядом нет,
        // а место в строке делится с «Восстановить», которое в иных языках длиной в экран.
        if (switchable) {
            IconButton(onClick = onSwitch) {
                Icon(
                    painterResource(if (visual) R.drawable.ic_code else R.drawable.ic_eye),
                    contentDescription = if (visual) "Git" else stringResource(R.string.mode_preview),
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        if (trash != null) {
            IconButton(onClick = onTrash) {
                Icon(
                    painterResource(R.drawable.ic_trash),
                    contentDescription = trash,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        // Возвращать нынешнее состояние в нынешнее состояние незачем.
        if (restorable) {
            TextButton(onClick = onRestore) { Text(stringResource(R.string.restore)) }
        }
    }
}

// ── Граф коммитов ────────────────────────────────────────────────────────────────────────────

/** Клетка моноширинного шрифта. По ней размечены и полоска правок, и гуттер номеров. */
@Composable
private fun monoCell(): Dp {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val style = remember { TextStyle(fontFamily = FontFamily.Monospace, fontSize = MONO, lineHeight = LINE) }
    // Шестьдесят четыре знака вместо одного — чтобы округление ширины не копилось по колонке.
    return remember(style, density) {
        with(density) { (measurer.measure("0".repeat(64), style).size.width / 64f).toDp() }
    }
}

/** Список версий веткой — `git log --graph --stat` над одним файлом. */
@Composable
private fun GitLog(
    versions: List<HistoryVersion>,
    names: Names,
    diffs: Map<Long, List<DiffLine>>,
    selected: Long?,
    onOpen: (Long) -> Unit,
) {
    val cell = monoCell()
    val untitled = stringResource(R.string.untitled)
    val now = stringResource(R.string.history_now)
    val stats = versions.map { version ->
        val diff = diffs[version.id].orEmpty()
        FileStat(
            added = diff.count { it.kind == DiffKind.ADDED },
            removed = diff.count { it.kind == DiffKind.REMOVED },
        )
    }
    // Не меньше двух знаков: иначе колонка дёргалась бы, пока сравнения досчитываются.
    val numberWidth = maxOf(2, statNumberWidth(stats))
    val maxChange = stats.maxOf { it.added + it.removed }
    val headPath = quotePath(versions.first().title.take(TITLE_MAX).ifBlank { untitled })
    // Черновики нумеруются как у git в `stash list`: самый свежий — stash@{0}.
    val stashes = versions.filter { it.draft }.map { it.id }
    // Двадцать первая настоящая запись значит, что историю обрезали. Черновики в этот счёт
    // не идут, иначе три отложенных состояния рисовали бы границу там, где её нет.
    val real = versions.count { !it.draft }
    val lastReal = versions.indexOfLast { !it.draft }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val graphWidth = statGraphWidth((maxWidth / cell).toInt(), numberWidth)
        LazyColumn(Modifier.fillMaxSize()) {
            itemsIndexed(versions, key = { _, version -> version.id }) { index, version ->
                val path = quotePath(version.title.take(TITLE_MAX).ifBlank { untitled })
                // Переименование считаем по тем же правилам, что git: пути сравниваем уже
                // подставленные (два пустых заголовка — это один и тот же «Untitled.md»),
                // и ниже порога похожести git переименования не видит вовсе.
                val renamed = path != headPath &&
                    similarity(diffs[version.id].orEmpty()) >= RENAME_MIN
                LogRow(
                    sha = names.commit(index),
                    subject = version.title.take(TITLE_MAX).ifBlank { untitled },
                    date = if (version.id == CURRENT_VERSION) now else version.at.asListDate(),
                    // Для git переименование — и в `--stat` он печатает обе стороны стрелкой.
                    path = if (renamed) renamePath(headPath, path) else path,
                    head = version.id == CURRENT_VERSION,
                    last = index == versions.lastIndex,
                    // Двадцать первая запись значит, что за ней историю обрезали: у git такой
                    // коммит зовётся граничным и печатается «o», а рельс под ним продолжается.
                    stash = stashes.indexOf(version.id).takeIf { it >= 0 },
                    boundary = index == lastReal && real > REVISIONS,
                    selected = version.id == selected,
                    loaded = diffs.containsKey(version.id),
                    added = stats[index].added,
                    removed = stats[index].removed,
                    maxChange = maxChange,
                    numberWidth = numberWidth,
                    graphWidth = graphWidth,
                    cell = cell,
                ) { onOpen(version.id) }
            }
        }
    }
}

/** Одна запись графа: узел на рельсе, строка `--oneline` и под ней строка `--stat`. */
@Composable
private fun LogRow(
    sha: String,
    subject: String,
    date: String,
    path: String,
    head: Boolean,
    stash: Int?,
    last: Boolean,
    boundary: Boolean,
    selected: Boolean,
    loaded: Boolean,
    added: Int,
    removed: Int,
    maxChange: Int,
    numberWidth: Int,
    graphWidth: Int,
    cell: Dp,
    onClick: () -> Unit,
) {
    val git = LocalGitColors.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = TOUCH_TARGET)
            .background(if (selected) git.commit.copy(alpha = 0.08f) else Color.Transparent)
            .drawBehind {
                // Узел стоит на первой строке записи, как «*» у git, и считается от кегля,
                // а не от высоты: иначе рисунок разъедется при системном увеличении шрифта.
                val x = if (rtl) size.width - GRAPH_WIDTH.toPx() / 2 else GRAPH_WIDTH.toPx() / 2
                val y = ROW_PAD.toPx() + LINE.toPx() / 2
                val gap = GRAPH_GAP.toPx()
                val width = GRAPH_RAIL.toPx()
                if (!head) {
                    drawLine(git.rail, Offset(x, 0f), Offset(x, y - gap), width, StrokeCap.Round)
                }
                if (!last || boundary) {
                    drawLine(git.rail, Offset(x, y + gap), Offset(x, size.height), width, StrokeCap.Round)
                }
            }
            .clickable(role = Role.Button, onClick = onClick),
    ) {
        // Узел графа — рисунок, а не слово: «звёздочка» перед каждой версией ничего не говорит.
        Box(Modifier.width(GRAPH_WIDTH).clearAndSetSemantics {}) {
            Text(
                if (boundary) "o" else "*",
                fontFamily = FontFamily.Monospace,
                fontSize = MONO,
                lineHeight = LINE,
                color = git.node,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = ROW_PAD),
            )
        }
        Column(Modifier.weight(1f).padding(top = ROW_PAD, bottom = ROW_PAD, end = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    buildAnnotatedString {
                        withStyle(SpanStyle(color = git.commit)) { append(sha.ifEmpty { " ".repeat(7) }) }
                        if (head) {
                            // Скобки и стрелку git красит цветом хэша, а не цветом ссылок.
                            withStyle(SpanStyle(color = git.commit)) { append(" (") }
                            withStyle(SpanStyle(color = git.head, fontWeight = FontWeight.Bold)) {
                                append("HEAD")
                            }
                            withStyle(SpanStyle(color = git.commit)) { append(" -> ") }
                            withStyle(SpanStyle(color = git.branch, fontWeight = FontWeight.Bold)) {
                                append("main")
                            }
                            withStyle(SpanStyle(color = git.commit)) { append(")") }
                        } else if (stash != null) {
                            // Отложенное git показывает своей ссылкой — `stash@{0}`,
                            // и переводить её незачем ровно так же, как HEAD и main.
                            withStyle(SpanStyle(color = git.commit)) { append(" (") }
                            withStyle(SpanStyle(color = git.branch, fontWeight = FontWeight.Bold)) {
                                append("stash@{" + stash + "}")
                            }
                            withStyle(SpanStyle(color = git.commit)) { append(")") }
                        }
                        append(" ")
                        withStyle(
                            SpanStyle(
                                color = MaterialTheme.colorScheme.onSurface,
                                fontWeight = if (head) FontWeight.Medium else FontWeight.Normal,
                            ),
                        ) { append(subject) }
                    },
                    fontFamily = FontFamily.Monospace,
                    fontSize = MONO,
                    lineHeight = LINE,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(cell))
                Text(
                    date,
                    fontFamily = FontFamily.Monospace,
                    fontSize = MONO,
                    lineHeight = LINE,
                    color = git.muted,
                    maxLines = 1,
                )
            }
            StatLine(
                path = path,
                loaded = loaded,
                added = added,
                removed = removed,
                maxChange = maxChange,
                numberWidth = numberWidth,
                graphWidth = graphWidth,
                cell = cell,
            )
        }
    }
}

/** Строка `--stat`: путь, отвес, счёт правок и полоска из плюсов и минусов. */
@Composable
private fun StatLine(
    path: String,
    loaded: Boolean,
    added: Int,
    removed: Int,
    maxChange: Int,
    numberWidth: Int,
    graphWidth: Int,
    cell: Dp,
) {
    val git = LocalGitColors.current
    Row(Modifier.padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Spacer(Modifier.width(cell))
        Text(
            path,
            fontFamily = FontFamily.Monospace,
            fontSize = MONO,
            lineHeight = LINE,
            color = git.muted,
            maxLines = 1,
            // Хвост пути важнее начала — так же обрезает и сам git.
            overflow = TextOverflow.StartEllipsis,
            modifier = Modifier.weight(1f),
        )
        Text(
            " | ",
            fontFamily = FontFamily.Monospace,
            fontSize = MONO,
            lineHeight = LINE,
            color = git.muted,
            modifier = Modifier.clearAndSetSemantics {},
        )
        val bar = if (loaded) {
            val (plus, minus) = statBar(added, removed, maxChange, graphWidth)
            buildAnnotatedString {
                withStyle(SpanStyle(color = MaterialTheme.colorScheme.onSurface)) {
                    append((added + removed).toString().padStart(numberWidth))
                }
                append(" ")
                withStyle(SpanStyle(color = git.added)) { append("+".repeat(plus)) }
                withStyle(SpanStyle(color = git.removed)) { append("-".repeat(minus)) }
            }
        } else {
            // Сравнение ещё считается. Точки держат ту же сетку, поэтому ничего не прыгает.
            buildAnnotatedString {
                withStyle(SpanStyle(color = git.rail.copy(alpha = 0.40f))) {
                    append("·".repeat(numberWidth) + " " + "·".repeat(graphWidth))
                }
            }
        }
        // Плюсы и минусы различимы только цветом и числом знаков — вслух читаются счётом; точки ожидания не читаются.
        val spoken = if (loaded) {
            stringResource(R.string.diff_added) + " " + added + ", " + stringResource(R.string.diff_removed) + " " + removed
        } else {
            ""
        }
        Text(
            bar,
            fontFamily = FontFamily.Monospace,
            fontSize = MONO,
            lineHeight = LINE,
            maxLines = 1,
            modifier = Modifier.width((numberWidth + 1 + graphWidth) * cell)
                .clearAndSetSemantics { if (spoken.isNotEmpty()) contentDescription = spoken },
        )
    }
}

// ── Патч ─────────────────────────────────────────────────────────────────────────────────────

/**
 * Сам патч: куски `@@ -a,b +c,d @@` и строки с номерами по обе стороны.
 *
 * Длинная строка переносится вниз, а не уезжает вбок. В терминале она уехала бы, но на телефоне
 * горизонтальная прокрутка внутри вертикального списка дерётся за жест и прячет полстроки за
 * краем. Продолжение при этом встаёт под текст, а не под номера: колонка номеров своей ширины
 * не отдаёт, поэтому у перенесённой части ни номера, ни знака нет и спутать её со своей строкой
 * нечем.
 */
@Composable
private fun DiffPane(rows: List<PatchLine>, loaded: Boolean, onToggleContext: () -> Unit) {
    val cell = monoCell()
    if (!loaded || rows.isEmpty()) {
        // У одинаковых версий git не печатает ничего — и здесь печатать нечего.
        Spacer(Modifier.fillMaxSize())
        return
    }

    val numberWidth = maxOf(2, rows.maxOf { maxOf(it.old, it.new) }.toString().length)
    val gutter = GUTTER_PAD + numberWidth * cell + cell + numberWidth * cell +
        GUTTER_PAD + RULE + GUTTER_PAD + cell + cell

    // Направление письма в патче всегда слева направо: колонка номеров принадлежит патчу,
    // а не языку заметки, и зеркалить её незачем — GitHub на арабском файле делает так же.
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        LazyColumn(Modifier.fillMaxSize()) {
            itemsIndexed(rows) { index, line ->
                if (line.kind == PatchKind.HUNK) {
                    HunkRow(line, first = index == 0, onClick = onToggleContext)
                } else {
                    PatchRow(line, gutter, numberWidth, cell)
                }
            }
        }
    }
}

/** Заголовок куска. Он же переключатель: тремя строками контекста или всей версией целиком. */
@Composable
private fun HunkRow(line: PatchLine, first: Boolean, onClick: () -> Unit) {
    val git = LocalGitColors.current
    Column {
        if (!first) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Box(
            Modifier
                .fillMaxWidth()
                .background(git.frag.copy(alpha = 0.08f))
                // shortcut: 28dp в высоту — это WCAG 2.5.8 (24×24, AA), а не 2.5.5 (48×48, AAA).
                // Заголовок куска идёт во всю ширину и промахнуться по нему вбок нечем, а полсотни
                // точек на каждый кусок растянули бы патч вдвое.
                .clickable(
                    role = Role.Button,
                    onClickLabel = stringResource(R.string.more),
                    onClick = onClick,
                ),
        ) {
            Text(
                buildAnnotatedString {
                    withStyle(SpanStyle(color = git.frag)) { append(line.text) }
                    if (line.heading.isNotEmpty()) {
                        withStyle(SpanStyle(color = MaterialTheme.colorScheme.onSurface)) {
                            append(" ")
                            append(line.heading)
                        }
                    }
                },
                fontFamily = FontFamily.Monospace,
                fontSize = MONO,
                lineHeight = LINE,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 5.dp),
            )
        }
    }
}

/** Строка сравнения: два номера, черта, знак и сам текст. */
@Composable
private fun PatchRow(line: PatchLine, gutter: Dp, numberWidth: Int, cell: Dp) {
    val git = LocalGitColors.current
    val alpha = LocalTagColors.current.containerAlpha
    val mark = when (line.kind) {
        PatchKind.ADDED -> git.added
        PatchKind.REMOVED -> git.removed
        else -> Color.Transparent
    }
    val changed = line.kind == PatchKind.ADDED || line.kind == PatchKind.REMOVED
    // Черта гуттера рисуется под строкой, а не ставится в неё отдельной коробкой: у строки
    // с переносом высота заранее не известна, а рисование идёт уже по измеренной.
    val ruleX = GUTTER_PAD + numberWidth * cell + cell + numberWidth * cell + GUTTER_PAD
    val sign = when (line.kind) {
        PatchKind.ADDED -> stringResource(R.string.diff_added)
        PatchKind.REMOVED -> stringResource(R.string.diff_removed)
        else -> ""
    }
    Row(
        Modifier
            .fillMaxWidth()
            // Знак и текст — одна остановка TalkBack: «Добавлено, текст строки».
            .semantics(mergeDescendants = true) {}
            .background(if (changed) mark.copy(alpha = alpha) else Color.Transparent)
            .drawBehind {
                val x = ruleX.toPx()
                drawLine(git.rail, Offset(x, 0f), Offset(x, size.height), RULE.toPx())
            },
        // Номер и знак стоят на первой строке: перенос уводит вниз только текст.
        verticalAlignment = Alignment.Top,
    ) {
        Row(Modifier.width(gutter)) {
            // Номера вслух не читаются: построчно они превращают патч в перечисление цифр.
            // Знак — читается словом, и это не мелочь: без него добавленная и убранная строки
            // различаются только цветом, а «плюс» и «дефис» TalkBack при настройках по умолчанию глотает.
            Row(Modifier.clearAndSetSemantics {}) {
                Spacer(Modifier.width(GUTTER_PAD))
                Number(line.old, changed, numberWidth, cell)
                Spacer(Modifier.width(cell))
                Number(line.new, changed, numberWidth, cell)
                Spacer(Modifier.width(GUTTER_PAD + RULE + GUTTER_PAD))
            }
            Text(
                when (line.kind) {
                    PatchKind.ADDED -> "+"
                    PatchKind.REMOVED -> "-"
                    else -> " "
                },
                fontFamily = FontFamily.Monospace,
                fontSize = MONO,
                lineHeight = LINE,
                color = mark,
                modifier = Modifier.width(cell).clearAndSetSemantics { if (sign.isNotEmpty()) contentDescription = sign },
            )
        }
        val surface = MaterialTheme.colorScheme.surface
        Text(
            buildAnnotatedString {
                append(line.text)
                // Изменившееся слово выделяется инверсией, как в терминале, а не заливкой той же
                // краски: у красного по красному не остаётся контраста — 3:1 вместо нужных 4,5:1.
                for (range in line.emphasis) {
                    addStyle(
                        SpanStyle(color = surface, background = mark),
                        range.first,
                        range.last + 1,
                    )
                }
            },
            fontFamily = FontFamily.Monospace,
            fontSize = MONO,
            lineHeight = LINE,
            // Убранная строка красная целиком, добавленная — зелёная: git красит всю строку,
            // а не один знак впереди.
            color = if (changed) mark else git.muted,
            modifier = Modifier.weight(1f).padding(end = 8.dp),
        )
    }
}

/** Номер строки в гуттере. Пустая клетка значит, что с этой стороны строки нет. */
@Composable
private fun Number(value: Int, changed: Boolean, numberWidth: Int, cell: Dp) {
    val git = LocalGitColors.current
    Text(
        if (value == 0) "" else value.toString().padStart(numberWidth),
        fontFamily = FontFamily.Monospace,
        fontSize = MONO,
        lineHeight = LINE,
        // На полосе правки приглушённый серый не набирает 4.5:1 — там номер идёт основным.
        color = if (changed) MaterialTheme.colorScheme.onSurface else git.muted,
        maxLines = 1,
        softWrap = false,
        modifier = Modifier.width(numberWidth * cell),
    )
}
