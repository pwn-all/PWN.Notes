package com.pwnall.note.ui

import android.os.Build
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.State
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Dp
import com.pwnall.note.Alert
import com.pwnall.note.attentionFirst
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.material3.TextButton
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import androidx.compose.material3.IconToggleButton
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.focus.onFocusChanged
import com.pwnall.note.ocrInstalled
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.ui.semantics.selected
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pwnall.note.Filter
import com.pwnall.note.Note
import com.pwnall.note.tags
import com.pwnall.note.NotesVm
import com.pwnall.note.R
import com.pwnall.note.asListDate

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ListScreen(
    vm: NotesVm,
    onOpen: (Note) -> Unit,
    onCreate: (secure: Boolean) -> Unit,
    onSettings: () -> Unit,
    onFolders: () -> Unit = {},
    onGraph: () -> Unit = {},
    onCalendar: () -> Unit = {},
    onTemplates: () -> Unit = {},
) {
    val all by vm.notes.collectAsStateWithLifecycle()
    val alerts by vm.alerts.collectAsStateWithLifecycle()
    // Сработавшие напоминания — наверху, пока заметку не откроют ([attentionFirst]); в поиске их нет.
    val notes = remember(all, vm.query, vm.filter, vm.searchAttachments, alerts) {
        attentionFirst(vm.visible(all), all, alerts, vm.query)
    }
    val attention = remember(alerts, vm.query) { if (vm.query.isBlank()) alerts.associateBy { it.noteId } else emptyMap() }
    val raised = remember(notes, attention) { notes.takeWhile { it.id in attention }.map { it.id } }
    // Ключ прокрутки — флажки целиком, с временем: касание уведомления о той же заметке ставит флажок заново,
    // и список, уже пролистанный вниз, должен вернуться к ней.
    val raisedAlerts = remember(raised, attention) { raised.map { attention.getValue(it) } }
    val listState = rememberLazyListState()
    val gridState = rememberLazyGridState()
    val haptic = LocalHapticFeedback.current
    // Заметка встала наверх, когда список уже на экране (сработало, пока смотрят; вход в зону при открытии):
    // ленивый список держит прежнюю первую строку, и новая оказалась бы выше видимого. Вибрация — раз за сеанс
    // о каждой: список строится заново при каждом возвращении к нему.
    LaunchedEffect(raisedAlerts) {
        if (raised.isEmpty()) return@LaunchedEffect
        listState.requestScrollToItem(0)
        gridState.requestScrollToItem(0)
        if (vm.buzz(raised)) {
            haptic.performHapticFeedback(
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) HapticFeedbackType.Confirm else HapticFeedbackType.LongPress
            )
        }
    }
    val folders by vm.folders.collectAsStateWithLifecycle()
    val links by vm.links.collectAsStateWithLifecycle()
    // Какие заметки вообще участвуют в связях — по этому множеству рисуется значок на карточке.
    val linked = remember(links, all) {
        val shown = all.mapTo(HashSet()) { it.id }
        links.filter { it.fromId in shown && it.toId in shown }.flatMap { listOf(it.fromId, it.toId) }.toHashSet()
    }
    var sheet by remember { mutableStateOf(false) }
    // Включили поиск по вложениям, а модели чтения текста нет: зовём в настройки.
    var ocrNeeded by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var filterSheet by remember { mutableStateOf(false) }
    var moving by remember { mutableStateOf<Note?>(null) }
    var deleting by remember { mutableStateOf<Note?>(null) }

    val listBackground = remember { vm.prefs.listBackground }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        floatingActionButton = {
            FloatingActionButton(
                onClick = { sheet = true },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                shape = RoundedCornerShape(20.dp),
            ) {
                Icon(painterResource(R.drawable.ic_add), contentDescription = stringResource(R.string.new_note))
            }
        },
    ) { padding ->
        // Свой фон списка — настройка пространства, как в 3.x ([Prefs.listBackground]); без него — ровный цвет темы.
        NoteBackdrop(listBackground.takeIf { it.hasBackground }, key = null) {
            Column(Modifier.fillMaxSize().padding(padding)) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(R.string.app_name),
                        fontSize = 28.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.weight(1f).headingText(),
                    )
                    // Значок показывает, куда переключит нажатие, а не то, что видно сейчас.
                    IconButton(onClick = { vm.gridView = !vm.gridView }) {
                        Icon(
                            painterResource(
                                if (vm.gridView) R.drawable.ic_view_list else R.drawable.ic_view_grid
                            ),
                            contentDescription = stringResource(
                                if (vm.gridView) R.string.view_list else R.string.view_grid
                            ),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(onClick = onSettings) {
                        Icon(
                            painterResource(R.drawable.ic_settings),
                            contentDescription = stringResource(R.string.settings),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                SearchField(vm.query, vm::onQuery, vm.searchAttachments, vm.reading) { on ->
                    vm.searchAttachments = on
                    if (on) scope.launch {
                        // Модели нет — поиск всё равно смотрит в уже прочитанное, а за моделью — в настройки.
                        if (withContext(Dispatchers.IO) { ocrInstalled(context, vm.prefs) }) vm.readAttachments() else ocrNeeded = true
                    }
                }

                // Полоса быстрых переходов и признаков. Она же показывает, что фильтр включён,
                // — иначе пустой список выглядел бы как потеря заметок.
                Row(
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val filter = vm.filter
                    ListChip(R.drawable.ic_folder, stringResource(R.string.folders), false, onClick = onFolders)
                    ListChip(
                        R.drawable.ic_star,
                        stringResource(R.string.filter_favorites),
                        filter.favorite,
                        Role.Checkbox,
                    ) { vm.filter = filter.copy(favorite = !filter.favorite) }
                    ListChip(
                        R.drawable.ic_archive,
                        stringResource(R.string.filter_archived),
                        filter.archived,
                        Role.Checkbox,
                    ) { vm.filter = filter.copy(archived = !filter.archived) }
                    ListChip(R.drawable.ic_filter, stringResource(R.string.filters), filter.active) {
                        filterSheet = true
                    }
                    ListChip(R.drawable.ic_template, stringResource(R.string.templates), false, onClick = onTemplates)
                    ListChip(R.drawable.ic_graph, stringResource(R.string.graph), false, onClick = onGraph)
                    ListChip(R.drawable.ic_calendar, stringResource(R.string.calendar), false, onClick = onCalendar)
                }

                // Какая папка сейчас открыта. В корне полосу не рисуем — она была бы шумом.
                vm.filter.folderId?.let { id ->
                    val name = folders.firstOrNull { it.id == id }?.name.orEmpty()
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surface)
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_folder),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            name.ifBlank { stringResource(R.string.folder_none) },
                            modifier = Modifier.weight(1f).padding(start = 8.dp),
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        TextButton(onClick = { vm.filter = vm.filter.copy(folderId = null) }) {
                            Text(stringResource(R.string.filter_reset), fontSize = 13.sp)
                        }
                    }
                }

                if (notes.isEmpty()) {
                    EmptyHint(
                        stringResource(
                            when {
                                vm.query.isNotBlank() -> R.string.empty_search
                                vm.filter.archived -> R.string.archive_empty
                                else -> R.string.empty_notes
                            }
                        )
                    )
                } else {
                    // Над первой карточкой — место для её полос, если она ждёт.
                    val padding = PaddingValues(16.dp, if (raised.isEmpty()) 4.dp else 14.dp, 16.dp, 96.dp)
                    val gap = Arrangement.spacedBy(10.dp)
                    // Карточка одна на оба вида: в плитке она просто уже, а не другая.
                    val card: @Composable (Note) -> Unit = { note ->
                        NoteCard(
                            note = note,
                            onClick = { onOpen(note) },
                            onPin = { vm.togglePin(note) },
                            onDelete = { deleting = note },
                            onFavorite = { vm.toggleFavorite(note) },
                            onArchive = { vm.toggleArchived(note) },
                            onTemplate = { vm.toggleTemplate(note) },
                            onMove = { moving = note },
                            hasLinks = note.id in linked,
                            attention = attention[note.id],
                            // В плитке соседняя карточка в 10 dp: полосы шире легли бы на неё.
                            spread = if (vm.gridView) 4.dp else 10.dp,
                        )
                    }
                    // Список — после шапки и «+»: иначе TalkBack дошёл бы до кнопки, только пролистав все заметки.
                    val afterFab = Modifier.semantics { traversalIndex = 1f }
                    if (vm.gridView) {
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(2),
                            modifier = afterFab,
                            state = gridState,
                            contentPadding = padding,
                            verticalArrangement = gap,
                            horizontalArrangement = gap,
                        ) {
                            gridItems(notes, key = { it.id }) { note -> card(note) }
                        }
                    } else {
                        LazyColumn(state = listState, modifier = afterFab, contentPadding = padding, verticalArrangement = gap) {
                            items(notes, key = { it.id }) { note -> card(note) }
                        }
                    }
                }
            }
        }
    }

    if (ocrNeeded) {
        ConfirmDialog(
            icon = R.drawable.ic_text_scan,
            title = stringResource(R.string.ocr_model),
            message = stringResource(R.string.ocr_needed_msg, stringResource(R.string.grammar), stringResource(R.string.ocr_model)),
            confirmLabel = stringResource(R.string.open_settings),
            onDismiss = { ocrNeeded = false },
        ) {
            ocrNeeded = false
            onSettings()
        }
    }

    if (filterSheet) {
        FilterSheet(vm) { filterSheet = false }
    }

    deleting?.let { note ->
        DeleteConfirm(
            title = stringResource(R.string.delete_note_q),
            message = stringResource(R.string.trash_hint),
            onDismiss = { deleting = null },
        ) {
            deleting = null
            vm.delete(note)
        }
    }

    moving?.let { note ->
        val tree = remember(folders) { folderTree(folders) }
        AlertDialog(
            onDismissRequest = { moving = null },
            title = { Text(stringResource(R.string.move_to_folder)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        stringResource(R.string.folder_none),
                        fontSize = 15.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(role = Role.Button) { vm.moveToFolder(note, ""); moving = null }
                            .padding(vertical = 14.dp),
                    )
                    tree.forEach { (folder, depth) ->
                        Text(
                            folder.name,
                            fontSize = 15.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(role = Role.Button) { vm.moveToFolder(note, folder.id); moving = null }
                                .padding(start = (depth * 14).dp, top = 14.dp, bottom = 14.dp),
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { moving = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }

    if (sheet) {
        ModalBottomSheet(
            onDismissRequest = { sheet = false },
            sheetState = rememberBottomSheetState(initialValue = SheetValue.Hidden),
            containerColor = MaterialTheme.colorScheme.surface,
        ) {
            Column(Modifier.padding(bottom = 28.dp)) {
                Text(
                    stringResource(R.string.new_note),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(start = 24.dp, bottom = 8.dp).headingText(),
                )
                SheetRow(R.drawable.ic_text, stringResource(R.string.plain_note), stringResource(R.string.plain_note_desc)) {
                    sheet = false
                    onCreate(false)
                }
                SheetRow(
                    R.drawable.ic_lock,
                    stringResource(R.string.secure_note),
                    stringResource(R.string.secure_note_desc),
                ) {
                    sheet = false
                    onCreate(true)
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SheetRow(icon: Int, title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().combinedClickable(role = Role.Button, onClick = onClick).padding(horizontal = 24.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(42.dp).clip(RoundedCornerShape(14.dp))
                .background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painterResource(icon),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(22.dp),
            )
        }
        Column(Modifier.padding(start = 14.dp)) {
            Text(title, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
            Text(subtitle, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun SearchField(
    query: String,
    onQuery: (String) -> Unit,
    /** Поиск смотрит и в текст вложений. */
    attachments: Boolean,
    /** Сколько вложений прочитано и сколько всего, пока идёт чтение. */
    reading: Pair<Int, Int>?,
    onAttachments: (Boolean) -> Unit,
) = Column {
    var focused by remember { mutableStateOf(false) }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painterResource(R.drawable.ic_search),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
        val hint = stringResource(R.string.search_hint)
        Box(Modifier.weight(1f).padding(start = 10.dp)) {
            if (query.isEmpty()) {
                // Подсказку TalkBack уже читает именем поля — второй узел с тем же текстом лишний.
                Text(hint, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 15.sp, modifier = Modifier.clearAndSetSemantics { })
            }
            // Клавиатура не правит набранное и не учится на нём: поиск по заметкам — не словарь для подсказок.
            NoImeLearning(on = true) {
                val state = rememberSyncedState(query, onQuery)
                GuardedField(state) { menu ->
                    BasicTextField(
                        state = state,
                        lineLimits = TextFieldLineLimits.SingleLine,
                        textStyle = TextStyle(color = MaterialTheme.colorScheme.onSurface, fontSize = 15.sp),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                        modifier = Modifier.fillMaxWidth().semantics { contentDescription = hint }
                            .onFocusChanged { focused = it.isFocused }.then(menu),
                    )
                }
            }
        }
        if (query.isNotEmpty()) {
            IconButton(onClick = { onQuery("") }, modifier = Modifier.size(TOUCH_TARGET)) {
                Icon(
                    painterResource(R.drawable.ic_close),
                    contentDescription = stringResource(R.string.clear),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        // Значок текста вложений — тот же, что на снимке. Виден, когда ищут или когда он включён. Включили — поиск
        // смотрит и в текст снимков и файлов, а вложения без текста читаются своей моделью; выключили — не смотрит,
        // прочитанное остаётся. Переключатель: TalkBack говорит, включён ли он.
        if (focused || query.isNotEmpty() || attachments) {
            IconToggleButton(
                checked = attachments,
                onCheckedChange = onAttachments,
                enabled = reading == null,
                modifier = Modifier.size(TOUCH_TARGET).clip(CircleShape)
                    .background(if (attachments) MaterialTheme.colorScheme.primary else Color.Transparent),
            ) {
                Icon(
                    painterResource(R.drawable.ic_text_scan),
                    contentDescription = stringResource(R.string.ocr_search),
                    tint = if (attachments) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
    reading?.let { (done, total) ->
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            LinearProgressIndicator(
                progress = { if (total > 0) done / total.toFloat() else 0f },
                modifier = Modifier.weight(1f),
            )
            Text(
                stringResource(R.string.ocr_search_progress, done, total),
                fontSize = 12.sp,
                color = LocalNoteInk.current(MaterialTheme.colorScheme.onSurfaceVariant),
                modifier = Modifier.liveStatus(),
            )
        }
    }
}


@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun NoteCard(
    note: Note,
    onClick: () -> Unit,
    onPin: () -> Unit,
    onDelete: () -> Unit,
    onFavorite: () -> Unit,
    onArchive: () -> Unit,
    onTemplate: () -> Unit,
    onMove: () -> Unit,
    hasLinks: Boolean,
    /** Сработавшее напоминание, которого ещё не видели: рамка, полосы и подпись, пока заметку не откроют. */
    attention: Alert? = null,
    spread: Dp = 10.dp,
) {
    var menu by remember { mutableStateOf(false) }
    val pinned = stringResource(R.string.note_pinned)
    val untitled = stringResource(R.string.untitled)
    val encrypted = stringResource(R.string.encrypted_content)
    val fired = stringResource(R.string.reminder_fired)
    val starred = stringResource(R.string.note_favorite)
    val linkedLabel = stringResource(R.string.has_links)
    // Одни и те же пункты в меню по долгому нажатию и в «Действиях» TalkBack: долгое нажатие ему неудобно.
    val actions = listOf(
        MenuAction(R.drawable.ic_pin, stringResource(if (note.pinned) R.string.unpin else R.string.pin), onClick = onPin),
        MenuAction(
            R.drawable.ic_star,
            stringResource(if (note.favorite) R.string.favorite_remove else R.string.favorite_add),
            onClick = onFavorite,
        ),
        MenuAction(
            R.drawable.ic_archive,
            stringResource(if (note.archived) R.string.archive_remove else R.string.archive_add),
            onClick = onArchive,
        ),
        MenuAction(R.drawable.ic_folder, stringResource(R.string.move_to_folder), onClick = onMove),
        MenuAction(
            R.drawable.ic_template,
            stringResource(if (note.template) R.string.template_remove else R.string.template_add),
            onClick = onTemplate,
        ),
        MenuAction(R.drawable.ic_trash, stringResource(R.string.delete), danger = true, onClick = onDelete),
    )
    val accent = MaterialTheme.colorScheme.primary
    val phase = if (attention != null) attentionPhase() else null
    Box(if (phase != null) Modifier.drawBehind { rings(phase.value, accent, spread) } else Modifier) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.surface)
                // Рамка — постоянный знак: полосы без анимаций в системе замирают, а при чтении с экрана их нет вовсе.
                .then(if (attention != null) Modifier.border(2.dp, accent, RoundedCornerShape(16.dp)) else Modifier)
                .combinedClickable(
                    onClickLabel = stringResource(R.string.open_note_action),
                    onLongClickLabel = stringResource(R.string.menu),
                    onLongClick = { menu = true },
                    onClick = onClick,
                )
                .padding(16.dp)
                // Карточка озвучивается одной фразой, а не пятью отдельными узлами. Своё описание заменяет
                // для TalkBack тексты внутри — поэтому в нём всё, что видно: пометки, дата, метки.
                .semantics(mergeDescendants = true) {
                    contentDescription = (
                        listOfNotNull(
                            fired.takeIf { attention != null },
                            note.title.ifBlank { untitled },
                            if (note.encrypted) encrypted else note.preview.ifBlank { null },
                            pinned.takeIf { note.pinned },
                            starred.takeIf { note.favorite },
                            linkedLabel.takeIf { hasLinks },
                            note.updatedAt.asListDate(),
                        ) + note.tags
                    ).joinToString(", ")
                    customActions = actions.map { action -> CustomAccessibilityAction(action.label) { action.onClick(); true } }
                },
        ) {
            Column(Modifier.weight(1f)) {
                if (attention != null) {
                    Row(Modifier.padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            painterResource(if (attention.place) R.drawable.ic_location else R.drawable.ic_clock),
                            contentDescription = null,
                            tint = accent,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(Modifier.size(6.dp))
                        Text(fired, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = accent)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (note.encrypted) {
                        Icon(
                            painterResource(R.drawable.ic_lock),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(15.dp).padding(end = 0.dp),
                        )
                        Spacer(Modifier.size(6.dp))
                    }
                    Text(
                        note.title.ifBlank { stringResource(R.string.untitled) },
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (note.pinned) {
                        Spacer(Modifier.size(6.dp))
                        Icon(
                            painterResource(R.drawable.ic_pin),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                    if (hasLinks) {
                        Spacer(Modifier.size(6.dp))
                        Icon(
                            painterResource(R.drawable.ic_link),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(13.dp),
                        )
                    }
                    if (note.favorite) {
                        Spacer(Modifier.size(6.dp))
                        Icon(
                            painterResource(R.drawable.ic_star),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(13.dp),
                        )
                    }
                }
                Text(
                    if (note.encrypted) stringResource(R.string.encrypted_content)
                    else note.preview.ifBlank { stringResource(R.string.empty_note) },
                    fontSize = 14.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
                Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        note.updatedAt.asListDate(),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    // Меток бывает несколько; в карточке помещаются две, остальные считаем.
                    val tags = note.tags
                    tags.take(2).forEach { tag ->
                        Spacer(Modifier.size(8.dp))
                        TagChip(tag)
                    }
                    if (tags.size > 2) {
                        Spacer(Modifier.size(6.dp))
                        Text(
                            "+${tags.size - 2}",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        ActionMenu(menu, { menu = false }, actions)
    }
}

/**
 * Фаза полос вокруг ждущей карточки, от 0 до 1 по кругу. Бесконечный переход, а не цикл в эффекте: тесты Compose
 * такие останавливают сами и не ждут их вечно, а при выключенных анимациях он замирает.
 */
@Composable
private fun attentionPhase(): State<Float> = rememberInfiniteTransition(label = "attention").animateFloat(
    initialValue = 0f,
    targetValue = 1f,
    animationSpec = infiniteRepeatable(tween(1800, easing = LinearEasing)),
    label = "phase",
)

/**
 * Две полосы расходятся от карточки на [spread] и гаснут. Рисуются по уже посчитанной фазе: карточка не
 * перестраивается каждый кадр, меняется только рисунок.
 */
private fun DrawScope.rings(phase: Float, color: Color, spread: Dp) {
    val reach = spread.toPx()
    val corner = 16.dp.toPx()
    repeat(2) { ring ->
        val p = (phase + ring / 2f) % 1f
        val grow = p * reach
        drawRoundRect(
            color = color.copy(alpha = 0.6f * (1f - p)),
            topLeft = Offset(-grow, -grow),
            size = Size(size.width + 2 * grow, size.height + 2 * grow),
            cornerRadius = CornerRadius(corner + grow),
            style = Stroke(2.dp.toPx()),
        )
    }
}

@Composable
fun TagChip(tag: String, modifier: Modifier = Modifier) {
    val color = tagColor(tag)
    Text(
        tag,
        fontSize = 11.sp,
        fontWeight = FontWeight.Medium,
        color = color,
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(color.copy(alpha = LocalTagColors.current.containerAlpha))
            .padding(horizontal = 8.dp, vertical = 3.dp),
    )
}

/**
 * Кнопка-таблетка в полосе над списком. Включённая подсвечивается, как активный фильтр. [role] — что это
 * для TalkBack: кнопка, переключатель (Checkbox) или один из вариантов (RadioButton); у двух последних
 * читается и состояние. Нажимается вся полоса 48dp, хотя видна таблетка ниже.
 */
@Composable
private fun ListChip(icon: Int, label: String, active: Boolean, role: Role = Role.Button, onClick: () -> Unit) {
    val background = if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface
    val tint = if (active) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(10.dp))
            .background(background)
            .then(
                when (role) {
                    Role.Checkbox -> Modifier.toggleable(value = active, role = role) { onClick() }
                    Role.RadioButton -> Modifier.selectable(selected = active, role = role, onClick = onClick)
                    // Подсветку включённых фильтров TalkBack иначе не узнает.
                    else -> Modifier.clickable(role = role, onClick = onClick).semantics { if (active) selected = true }
                }
            )
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(painterResource(icon), contentDescription = null, tint = tint, modifier = Modifier.size(15.dp))
        Text(label, fontSize = 12.5.sp, color = tint, modifier = Modifier.padding(start = 6.dp))
    }
}

/**
 * Фильтры списка. Отдельным листом, а не в шапке: включать их приходится редко, а место
 * над списком стоит дорого.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun FilterSheet(vm: NotesVm, onDismiss: () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberBottomSheetState(initialValue = SheetValue.Hidden),
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 28.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.filters),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f).headingText(),
                )
                TextButton(onClick = { vm.filter = Filter() }) { Text(stringResource(R.string.filter_reset)) }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            val filter = vm.filter
            FilterRow(R.string.filter_favorites, filter.favorite) {
                vm.filter = vm.filter.copy(favorite = it)
            }
            FilterRow(R.string.filter_archived, filter.archived) {
                vm.filter = vm.filter.copy(archived = it)
            }
            FilterRow(R.string.filter_has_attachment, filter.hasAttachment) {
                vm.filter = vm.filter.copy(hasAttachment = it)
            }
            FilterRow(R.string.filter_has_code, filter.hasCode) {
                vm.filter = vm.filter.copy(hasCode = it)
            }
            FilterRow(R.string.filter_has_table, filter.hasTable) {
                vm.filter = vm.filter.copy(hasTable = it)
            }
            // Метки заметок, какие есть. Своей таблицы у них нет — собираем из самих заметок.
            val all by vm.notes.collectAsStateWithLifecycle()
            val tags = remember(all) { all.flatMap { it.tags }.distinct().sorted() }
            if (tags.isNotEmpty()) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Text(
                    stringResource(R.string.label),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 14.dp, bottom = 6.dp).headingText(),
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    tags.forEach { tag ->
                        val active = filter.tag.equals(tag, ignoreCase = true)
                        Box(
                            Modifier
                                .minimumInteractiveComponentSize()
                                .semantics { selected = active }
                                .clip(RoundedCornerShape(10.dp))
                                .border(
                                    1.dp,
                                    if (active) MaterialTheme.colorScheme.primary else Color.Transparent,
                                    RoundedCornerShape(10.dp),
                                )
                                .clickable(role = Role.Button) {
                                    vm.filter = vm.filter.copy(tag = if (active) "" else tag)
                                }
                        ) { TagChip(tag) }
                    }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Text(
                stringResource(R.string.filter_date),
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 14.dp, bottom = 6.dp).headingText(),
            )
            // Готовые промежутки вместо двух календарей: «за неделю» человек выбирает
            // в сто раз чаще, чем произвольную пару дат.
            // Одной строкой с прокруткой: «за год» длиннее прочих и, если строку не листать,
            // Compose сжимает его в столбик по букве.
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val now = System.currentTimeMillis()
                listOf(
                    R.string.filter_date_any to 0L,
                    R.string.filter_date_week to 7L,
                    R.string.filter_date_month to 30L,
                    R.string.filter_date_year to 365L,
                ).forEach { (label, days) ->
                    val from = if (days == 0L) 0L else now - days * MILLIS_PER_DAY
                    ListChip(
                        icon = R.drawable.ic_calendar,
                        label = stringResource(label),
                        active = if (days == 0L) filter.from == 0L else filter.from in (from - HOUR_SLACK)..(from + HOUR_SLACK),
                        role = Role.RadioButton,
                    ) {
                        vm.filter = vm.filter.copy(from = from)
                    }
                }
            }
        }
    }
}

private const val MILLIS_PER_DAY = 24L * 60 * 60 * 1000

/** Запас при сравнении границы: она пересчитывается от «сейчас» при каждой перерисовке. */
private const val HOUR_SLACK = 60L * 60 * 1000

@Composable
private fun FilterRow(label: Int, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            // Строка и есть переключатель: одна остановка TalkBack с ролью и состоянием.
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
            .padding(vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            stringResource(label),
            modifier = Modifier.weight(1f),
            fontSize = 15.sp,
            color = MaterialTheme.colorScheme.onSurface,
        )
        androidx.compose.material3.Switch(checked = checked, onCheckedChange = null)
    }
}
