package com.pwnall.note.ui

import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Spacer
import androidx.compose.ui.draw.rotate
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.RowScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.ui.platform.LocalContext
import android.text.format.DateUtils
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pwnall.note.Folder
import com.pwnall.note.Graph
import com.pwnall.note.Note
import com.pwnall.note.NoteTitle
import com.pwnall.note.NotesVm
import com.pwnall.note.TITLE_MAX
import com.pwnall.note.R
import com.pwnall.note.allLinks
import com.pwnall.note.asListDate
import com.pwnall.note.cut
import com.pwnall.note.layoutGraph
import java.util.Calendar

/**
 * Верхняя панель экрана: «назад», заголовок у начала строки и действия в конце — малая панель
 * Material 3 (64dp, titleLarge). Одна на все экраны, чтобы шапки не расходились размерами и выравниванием.
 */
@Composable
internal fun ScreenBar(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) {
            Icon(
                painterResource(R.drawable.ic_back),
                contentDescription = stringResource(R.string.back),
                tint = MaterialTheme.colorScheme.onBackground,
            )
        }
        Text(
            title,
            modifier = Modifier.weight(1f).padding(start = 4.dp).headingText(),
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        actions()
    }
}

/**
 * Экран из шапки [head], середины [body] и низа [foot]. Середине достаётся всё, что от окна осталось, но не меньше
 * [least]: в низком окне (телефон боком, клавиатура, крупный шрифт) не осталось бы ничего. Тогда экран выше окна и
 * листается — сначала он сам, потом то, что в середине. Где над списком одна [ScreenBar], хватает и столбца.
 *
 * Шапка и низ получают, листается ли экран: их собственные жесты по вертикали тогда отняли бы прокрутку у него.
 */
@Composable
internal fun TallScreen(
    modifier: Modifier = Modifier,
    least: Dp = 240.dp,
    foot: @Composable (tall: Boolean) -> Unit = {},
    head: @Composable (tall: Boolean) -> Unit,
    body: @Composable () -> Unit,
) {
    val scroll = rememberScrollState()
    val screenFirst = remember(scroll) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset =
                if (available.y < 0f) Offset(0f, -scroll.dispatchRawDelta(-available.y)) else Offset.Zero
        }
    }
    // Прокрутка — только у экрана, который не поместился: с ней он для TalkBack отдельная группа, и «+» поверх списка
    // шёл бы после всех заметок.
    var tall by remember { mutableStateOf(false) }
    Layout(
        listOf({ Column { head(tall) } }, { Box { body() } }, { Box { foot(tall) } }),
        modifier.fillMaxSize().then(if (tall) Modifier.nestedScroll(screenFirst).verticalScroll(scroll) else Modifier),
    ) { (top, middle, bottom), constraints ->
        val window = constraints.minHeight
        val loose = constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity)
        val above = top.single().measure(loose)
        val below = bottom.single().measure(loose)
        val left = window - above.height - below.height
        val rest = maxOf(left, minOf(window, least.roundToPx()))
        tall = rest > left
        val between = middle.single().measure(loose.copy(maxHeight = rest))
        layout(constraints.maxWidth, above.height + rest + below.height) {
            above.place(0, 0)
            between.place(0, above.height)
            below.place(0, above.height + rest)
        }
    }
}

@Composable
private fun EmptyText(text: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(
            text,
            fontSize = 14.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            // «В этот день пусто» появляется в ответ на выбор дня — TalkBack скажет об этом сам.
            modifier = Modifier.padding(32.dp).liveStatus(),
        )
    }
}

// ------------------------------------------------------------------ папки

/**
 * Плоский список папок с отступом по глубине. Дерево собирается здесь, а не в базе. Папка, чей родитель не прочёлся
 * (запись повреждена) или лежит в ней самой, стоит на верхнем уровне: иначе до неё было бы не добраться.
 *
 * Без рекурсии: папки приходят и из чужой копии, вложенные друг в друга сколько угодно раз.
 */
internal fun folderTree(all: List<Folder>): List<Pair<Folder, Int>> {
    val known = all.mapTo(HashSet()) { it.id }
    val sorted = all.sortedBy { it.name.lowercase() }
    val children = sorted.groupBy { it.parentId }
    val tree = LinkedHashMap<Folder, Int>()
    for (top in sorted.filter { it.parentId !in known } + sorted) {
        val left = ArrayDeque(listOf(top to 0))
        while (left.isNotEmpty()) {
            val (folder, depth) = left.removeLast()
            if (tree.putIfAbsent(folder, depth) != null) continue
            children[folder.id].orEmpty().asReversed().forEach { left += it to depth + 1 }
        }
    }
    return tree.toList()
}

/** Отступ папки на глубине [depth] в строке: дальше [DEEPEST] от имени на экране ничего бы не осталось. */
internal fun folderIndent(depth: Int): Dp = (minOf(depth, DEEPEST) * 16).dp

private const val DEEPEST = 12

/**
 * Что из дерева [tree] видно, когда раскрыты только папки [expanded]: как в Finder, свёрнутая
 * прячет всё, что лежит глубже неё, а соседок и всё после них — нет.
 */
internal fun visibleFolders(tree: List<Pair<Folder, Int>>, expanded: Set<String>): List<Pair<Folder, Int>> {
    var hiddenBelow = Int.MAX_VALUE
    return tree.filter { (folder, depth) ->
        if (depth > hiddenBelow) return@filter false
        hiddenBelow = if (folder.id in expanded) Int.MAX_VALUE else depth
        true
    }
}

/**
 * Папки. Вложенность настоящая: подпапка создаётся внутри выбранной, а удаление папки
 * не уносит с собой ни заметки, ни подпапки — они поднимаются на уровень выше.
 */
@Composable
fun FoldersScreen(vm: NotesVm, onPick: (String?) -> Unit, onBack: () -> Unit) {
    val folders by vm.folders.collectAsStateWithLifecycle()
    val all by vm.notes.collectAsStateWithLifecycle()
    val notes = all
    val tree = remember(folders) { folderTree(folders) }
    val parents = remember(folders) { folders.map { it.parentId }.toSet() }
    // Раскрытые папки. Сначала всё свёрнуто, как в Finder: видно верхний уровень, а глубже —
    // по шеврону.
    var expanded by remember { mutableStateOf(emptySet<String>()) }
    var creatingIn by remember { mutableStateOf<String?>(null) }
    var renaming by remember { mutableStateOf<Folder?>(null) }
    var deleting by remember { mutableStateOf<Folder?>(null) }

    Scaffold(containerColor = MaterialTheme.colorScheme.background) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            ScreenBar(stringResource(R.string.folders), onBack) {
                IconButton(onClick = { creatingIn = "" }) {
                    Icon(
                        painterResource(R.drawable.ic_add),
                        contentDescription = stringResource(R.string.folder_new),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            LazyColumn(
                contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp, 4.dp, 12.dp, 32.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                item {
                    FolderRow(
                        name = stringResource(R.string.folder_root),
                        count = notes.count { !it.archived && !it.template },
                        depth = 0,
                        onClick = { onPick(null) },
                        menu = null,
                    )
                }
                items(visibleFolders(tree, expanded), key = { it.first.id }) { (folder, depth) ->
                    FolderRow(
                        name = folder.name,
                        count = notes.count { it.folderId == folder.id && !it.archived && !it.template },
                        depth = depth,
                        // Подпапки выезжают и уходят плавно, а соседи внизу сдвигаются за ними.
                        modifier = Modifier.animateItem(),
                        expanded = if (folder.id in parents) folder.id in expanded else null,
                        onToggle = { expanded = if (folder.id in expanded) expanded - folder.id else expanded + folder.id },
                        onClick = { onPick(folder.id) },
                        menu = listOf(
                            MenuAction(R.drawable.ic_folder_add, stringResource(R.string.folder_new)) { creatingIn = folder.id },
                            MenuAction(R.drawable.ic_edit, stringResource(R.string.rename)) { renaming = folder },
                            MenuAction(R.drawable.ic_trash, stringResource(R.string.delete), danger = true) { deleting = folder },
                        ),
                    )
                }
            }
        }
    }

    creatingIn?.let { parent ->
        NameDialog(
            title = stringResource(R.string.folder_new),
            initial = "",
            onDismiss = { creatingIn = null },
            onDone = {
                vm.createFolder(it, parent)
                // Новая подпапка должна быть видна сразу — раскрываем ту, куда её положили.
                if (parent.isNotEmpty()) expanded = expanded + parent
                creatingIn = null
            },
        )
    }
    renaming?.let { folder ->
        NameDialog(
            title = stringResource(R.string.rename),
            initial = folder.name,
            onDismiss = { renaming = null },
            onDone = { vm.renameFolder(folder, it); renaming = null },
        )
    }
    deleting?.let { folder ->
        DeleteConfirm(
            title = folder.name,
            message = stringResource(R.string.folder_delete_hint),
            onDismiss = { deleting = null },
        ) { vm.deleteFolder(folder); deleting = null }
    }
}

/** Кнопка «Ещё» в конце строки и её меню. */
@Composable
private fun MoreMenu(actions: List<MenuAction>) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }, modifier = Modifier.size(TOUCH_TARGET)) {
            Icon(
                painterResource(R.drawable.ic_more),
                contentDescription = stringResource(R.string.more),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
        ActionMenu(open, { open = false }, actions)
    }
}

/**
 * Строка папки. [expanded] — null, если внутри нет подпапок: тогда вместо шеврона пустое место
 * той же ширины, чтобы значки папок одного уровня стояли ровно друг под другом.
 */
@Composable
private fun FolderRow(
    name: String,
    count: Int,
    depth: Int,
    onClick: () -> Unit,
    menu: List<MenuAction>?,
    modifier: Modifier = Modifier,
    expanded: Boolean? = null,
    onToggle: () -> Unit = {},
) {
    // Шеврон смотрит вперёд (вправо, а справа налево — влево) и поворачивается вниз, когда папку раскрывают.
    val forward = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -90f else 90f
    val turn by animateFloatAsState(if (expanded == true) 180f else forward, label = "chevron")
    Row(
        modifier
            .fillMaxWidth()
            .padding(start = folderIndent(depth))
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surface)
            .clickable(role = Role.Button, onClick = onClick)
            // Раскрыть и свернуть — и из «Действий» самой строки, а TalkBack узнаёт, раскрыта ли она.
            .semantics {
                when (expanded) {
                    true -> collapse { onToggle(); true }
                    false -> expand { onToggle(); true }
                    null -> {}
                }
            }
            .padding(start = 2.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (expanded != null) {
            IconButton(onClick = onToggle, modifier = Modifier.size(CHEVRON_SLOT)) {
                Icon(
                    painterResource(R.drawable.ic_chevron_up),
                    contentDescription = stringResource(if (expanded) R.string.collapse else R.string.expand),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp).rotate(turn),
                )
            }
        } else {
            Spacer(Modifier.size(CHEVRON_SLOT))
        }
        Icon(
            painterResource(R.drawable.ic_folder),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(18.dp),
        )
        Text(
            name,
            modifier = Modifier.weight(1f).padding(start = 10.dp),
            fontSize = 15.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = MaterialTheme.colorScheme.onSurface,
        )
        val countLabel = stringResource(R.string.notes_count, count)
        Text(
            count.toString(),
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            // Голое «5» после имени папки непонятно на слух.
            modifier = Modifier
                .padding(start = 8.dp, end = if (menu == null) 10.dp else 0.dp)
                .semantics { contentDescription = countLabel },
        )
        menu?.let { MoreMenu(it) }
    }
}

/** Место под шеврон — и у папок без подпапок тоже, чтобы строки не прыгали. */
private val CHEVRON_SLOT = TOUCH_TARGET

@Composable
private fun NameDialog(title: String, initial: String, onDismiss: () -> Unit, onDone: (String) -> Unit) {
    var value by remember { mutableStateOf(initial) }
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = value,
                onValueChange = { value = it.cut(60) },
                singleLine = true,
                placeholder = { Text(stringResource(R.string.folder_name), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            )
        },
        confirmButton = {
            TextButton(
                onClick = { if (value.isNotBlank()) onDone(value) },
                enabled = value.isNotBlank(),
            ) { Text(stringResource(R.string.done)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

// ------------------------------------------------------------------ шаблоны

/**
 * Шаблоны. Обычные заметки с пометкой: из них создают новые, а в общий список они не идут. Поэтому снять пометку и
 * удалить шаблон можно только здесь.
 */
@Composable
fun TemplatesScreen(vm: NotesVm, onUse: (Note) -> Unit, onBack: () -> Unit) {
    val templates by vm.templates.collectAsStateWithLifecycle()
    var deleting by remember { mutableStateOf<Note?>(null) }
    Scaffold(containerColor = MaterialTheme.colorScheme.background) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            ScreenBar(stringResource(R.string.templates), onBack)
            if (templates.isEmpty()) {
                EmptyText(stringResource(R.string.templates_empty))
            } else {
                LazyColumn(
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp, 4.dp, 16.dp, 32.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(templates, key = { it.id }) { template ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(MaterialTheme.colorScheme.surface)
                                .clickable(role = Role.Button) { onUse(template) }
                                .padding(start = 16.dp, end = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f).padding(vertical = 16.dp)) {
                                Text(
                                    template.title.take(TITLE_MAX).ifBlank { stringResource(R.string.untitled) },
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    template.preview.ifBlank { stringResource(R.string.empty_note) },
                                    fontSize = 14.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(top = 4.dp),
                                )
                            }
                            MoreMenu(
                                listOf(
                                    MenuAction(R.drawable.ic_template, stringResource(R.string.template_remove)) { vm.toggleTemplate(template) },
                                    MenuAction(R.drawable.ic_trash, stringResource(R.string.delete), danger = true) { deleting = template },
                                )
                            )
                        }
                    }
                }
            }
        }
    }
    deleting?.let { template ->
        DeleteConfirm(
            title = stringResource(R.string.delete_note_q),
            message = stringResource(R.string.trash_hint),
            onDismiss = { deleting = null },
        ) { vm.delete(template); deleting = null }
    }
}

// ------------------------------------------------------------------ граф

/**
 * Граф связей. Раскладка считается один раз при открытии и не пересчитывается на каждый кадр:
 * прыгающий под пальцем граф читать невозможно. Считается не на главном потоке, прежняя пока остаётся на экране.
 */
@Composable
fun GraphScreen(vm: NotesVm, onOpen: (String) -> Unit, onBack: () -> Unit) {
    val notes by vm.notes.collectAsStateWithLifecycle()
    val links by vm.links.collectAsStateWithLifecycle()
    // В граф идут только те заметки, у которых есть хоть одна связь: остальные превратили бы
    // его в облако точек без смысла.
    val laid by produceState<Graph?>(null, notes, links) {
        value = withContext(Dispatchers.Default) {
            // Защищённые в граф не идут — и связи с ними тоже, до подсчёта связности.
            val open = notes.filter { !it.encrypted }
            val ids = open.mapTo(HashSet()) { it.id }
            // Связей у заметки два вида, и в графе они равноправны: `[[Заголовок]]` в тексте
            // и выбранные руками «предыдущая» и «следующая». Раньше сюда шли только первые,
            // и выбранная в панели заметка в графе не появлялась вовсе.
            val all = allLinks(open, links.filter { it.fromId in ids && it.toId in ids })
            val connected = all.flatMap { listOf(it.fromId, it.toId) }.toSet()
            val titles = open.filter { it.id in connected }.map { NoteTitle(it.id, it.title.take(TITLE_MAX).ifBlank { "…" }) }
            layoutGraph(titles, all) { ensureActive() }
        }
    }
    val edgeColor = MaterialTheme.colorScheme.outlineVariant
    val nodeColor = MaterialTheme.colorScheme.primary
    val labelColor = MaterialTheme.colorScheme.onBackground
    var picked by remember(laid) { mutableStateOf<Int?>(null) }

    Scaffold(containerColor = MaterialTheme.colorScheme.background) { padding ->
        TallScreen(Modifier.padding(padding), head = { ScreenBar(stringResource(R.string.graph), onBack) }) {
            val graph = laid ?: return@TallScreen
            if (graph.nodes.isEmpty()) {
                EmptyText(stringResource(R.string.graph_empty))
                return@TallScreen
            }
            val openLabel = stringResource(R.string.open_note_action)
            // Квадрат — по меньшей стороне: под ним остаётся место карточке, из которой заметку и открывают.
            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                BoxWithConstraints(
                    Modifier
                        .weight(1f, fill = false)
                        .aspectRatio(1f)
                        .padding(12.dp)
                        .pointerInput(graph) {
                            detectTapGestures { tap ->
                                // Ближайший узел в пределах пальца — иначе промах по пустому месту
                                // открывал бы случайную заметку.
                                val hit = graph.nodes.withIndex().minByOrNull { (_, node) ->
                                    val dx = node.x * size.width - tap.x
                                    val dy = node.y * size.height - tap.y
                                    dx * dx + dy * dy
                                }
                                if (hit != null) {
                                    val dx = hit.value.x * size.width - tap.x
                                    val dy = hit.value.y * size.height - tap.y
                                    val reach = TAP_RADIUS.toPx()
                                    if (dx * dx + dy * dy < reach * reach) picked = hit.index
                                }
                            }
                        },
                    // Холст и касания считают слева и справа налево: кнопки TalkBack обязаны стоять там же.
                    contentAlignment = AbsoluteAlignment.TopLeft,
                ) {
                    Canvas(Modifier.fillMaxSize()) {
                        graph.edges.forEach { (a, b) ->
                            val from = graph.nodes[a]
                            val to = graph.nodes[b]
                            drawLine(
                                color = edgeColor,
                                start = Offset(from.x * size.width, from.y * size.height),
                                end = Offset(to.x * size.width, to.y * size.height),
                                strokeWidth = 1.dp.toPx(),
                            )
                        }
                        graph.nodes.forEach { node ->
                            // Радиус растёт от числа связей: узловые заметки видно сразу.
                            val radius = (2f + minOf(node.degree, 6) * 0.85f).dp.toPx()
                            drawCircle(
                                color = nodeColor,
                                radius = radius,
                                center = Offset(node.x * size.width, node.y * size.height),
                            )
                        }
                    }
                    // Холст для TalkBack пуст: на месте каждого узла — невидимая кнопка с заголовком заметки,
                    // её находят касанием и листанием. Касания пальцем по-прежнему ловит pointerInput выше.
                    graph.nodes.forEach { node ->
                        Box(
                            Modifier
                                .absoluteOffset(maxWidth * node.x - TAP_RADIUS, maxHeight * node.y - TAP_RADIUS)
                                .size(TOUCH_TARGET)
                                .semantics {
                                    contentDescription = node.title
                                    role = Role.Button
                                    onClick(openLabel) { onOpen(node.id); true }
                                },
                        )
                    }
                }
                picked?.let { index ->
                    val node = graph.nodes[index]
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(MaterialTheme.colorScheme.surface)
                            .clickable(role = Role.Button) { onOpen(node.id) }
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_link),
                            contentDescription = null,
                            tint = nodeColor,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            node.title,
                            modifier = Modifier.weight(1f).padding(start = 10.dp),
                            fontSize = 15.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            color = labelColor,
                        )
                    }
                }
            }
        }
    }
}

/** Насколько близко к узлу надо попасть пальцем. Примерно подушечка пальца. */
/** Палец, а не пиксели: узел ловится в круге 48dp на любой плотности экрана. */
private val TAP_RADIUS = TOUCH_TARGET / 2

// ------------------------------------------------------------------ календарь

/** Начало суток для отметки времени — по часовому поясу устройства. */
internal fun startOfDay(millis: Long): Long = Calendar.getInstance().apply {
    timeInMillis = millis
    set(Calendar.HOUR_OF_DAY, 0)
    set(Calendar.MINUTE, 0)
    set(Calendar.SECOND, 0)
    set(Calendar.MILLISECOND, 0)
}.timeInMillis

/**
 * Календарь. Месяц сеткой, под ним — заметки выбранного дня.
 *
 * День заметки — это день её последней правки, а не создания: человек ищет «где я это писал
 * на той неделе», а не «когда завёл файл».
 */
@Composable
fun CalendarScreen(vm: NotesVm, onOpen: (Note) -> Unit, onBack: () -> Unit) {
    val notes by vm.notes.collectAsStateWithLifecycle()
    var month by remember { mutableLongStateOf(startOfMonth(System.currentTimeMillis())) }
    var selected by remember { mutableLongStateOf(startOfDay(System.currentTimeMillis())) }

    val byDay = remember(notes) {
        notes.filter { !it.template }.groupBy { startOfDay(it.updatedAt) }
    }
    val days = remember(month) { monthDays(month) }
    val ofDay = byDay[selected].orEmpty()

    Scaffold(containerColor = MaterialTheme.colorScheme.background) { padding ->
        TallScreen(Modifier.padding(padding), head = {
            ScreenBar(stringResource(R.string.calendar), onBack)
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = { month = shiftMonth(month, -1) }) {
                    Icon(
                        painterResource(R.drawable.ic_back),
                        contentDescription = stringResource(R.string.month_previous),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    monthLabel(month),
                    // Месяц меняют стрелки рядом — новый TalkBack читает сам.
                    modifier = Modifier.weight(1f).headingText().liveStatus(),
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                IconButton(onClick = { month = shiftMonth(month, 1) }) {
                    Icon(
                        painterResource(R.drawable.ic_back),
                        contentDescription = stringResource(R.string.month_next),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.graphicsLayerFlip(),
                    )
                }
            }
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                days.chunked(DAYS_IN_WEEK).forEach { week ->
                    Row(Modifier.fillMaxWidth()) {
                        week.forEach { day ->
                            DayCell(
                                day = day,
                                selected = day.start == selected,
                                count = byDay[day.start]?.size ?: 0,
                                modifier = Modifier.weight(1f),
                            ) { selected = day.start }
                        }
                    }
                }
            }
        }) {
            if (ofDay.isEmpty()) {
                EmptyText(stringResource(R.string.calendar_empty))
            } else {
                LazyColumn(
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp, 4.dp, 16.dp, 32.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(ofDay, key = { it.id }) { note ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(MaterialTheme.colorScheme.surface)
                                .clickable(role = Role.Button) { onOpen(note) }
                                .padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                note.title.take(TITLE_MAX).ifBlank { stringResource(R.string.untitled) },
                                modifier = Modifier.weight(1f),
                                fontSize = 15.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                note.updatedAt.asListDate(),
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

private const val DAYS_IN_WEEK = 7

/** Одна клетка месяца. [inMonth] отличает числа своего месяца от хвостов соседних. */
internal data class Day(val start: Long, val number: Int, val inMonth: Boolean)

@Composable
private fun DayCell(day: Day, selected: Boolean, count: Int, modifier: Modifier, onClick: () -> Unit) {
    val background = if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent
    // На слух «16» — не дата: полностью, с днём недели и числом заметок, если они есть.
    val date = DateUtils.formatDateTime(
        LocalContext.current,
        day.start,
        DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_SHOW_WEEKDAY,
    )
    val label = if (count > 0) "$date, ${stringResource(R.string.notes_count, count)}" else date
    val text = when {
        selected -> MaterialTheme.colorScheme.onPrimaryContainer
        day.inMonth -> MaterialTheme.colorScheme.onBackground
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Column(
        modifier
            .padding(2.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(background)
            // Выбранный день — не только цветом: TalkBack читает «выбрано».
            .selectable(selected = selected, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label }
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(day.number.toString(), fontSize = 14.sp, color = text)
        // Точка вместо числа: сколько именно заметок в этот день, видно списком ниже.
        Box(
            Modifier
                .padding(top = 3.dp)
                .size(5.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(if (count > 0) MaterialTheme.colorScheme.primary else Color.Transparent)
        )
    }
}

internal fun startOfMonth(millis: Long): Long = Calendar.getInstance().apply {
    timeInMillis = millis
    set(Calendar.DAY_OF_MONTH, 1)
    set(Calendar.HOUR_OF_DAY, 0)
    set(Calendar.MINUTE, 0)
    set(Calendar.SECOND, 0)
    set(Calendar.MILLISECOND, 0)
}.timeInMillis

internal fun shiftMonth(millis: Long, by: Int): Long = Calendar.getInstance().apply {
    timeInMillis = millis
    add(Calendar.MONTH, by)
}.timeInMillis

/**
 * Клетки месяца вместе с хвостами соседних, чтобы сетка была полными неделями.
 * Первый день недели берётся у локали: где-то это понедельник, где-то воскресенье.
 */
internal fun monthDays(month: Long): List<Day> {
    val calendar = Calendar.getInstance().apply { timeInMillis = month }
    val monthNumber = calendar.get(Calendar.MONTH)
    val first = calendar.firstDayOfWeek
    // Отступаем назад до начала недели, в которую попало первое число.
    val offset = (calendar.get(Calendar.DAY_OF_WEEK) - first + DAYS_IN_WEEK) % DAYS_IN_WEEK
    calendar.add(Calendar.DAY_OF_MONTH, -offset)
    val days = mutableListOf<Day>()
    // Шесть недель покрывают любой месяц при любом первом дне недели.
    repeat(6 * DAYS_IN_WEEK) {
        days += Day(
            start = startOfDay(calendar.timeInMillis),
            number = calendar.get(Calendar.DAY_OF_MONTH),
            inMonth = calendar.get(Calendar.MONTH) == monthNumber,
        )
        calendar.add(Calendar.DAY_OF_MONTH, 1)
    }
    return days
}

internal fun monthLabel(month: Long): String = android.text.format.DateFormat
    .format("LLLL yyyy", month).toString().replaceFirstChar { it.uppercase() }

/** Зеркалит иконку: стрелка «назад» служит и стрелкой «вперёд». */
private fun Modifier.graphicsLayerFlip(): Modifier = graphicsLayer(scaleX = -1f)
