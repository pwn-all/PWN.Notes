package com.pwnall.note.ui

import kotlinx.coroutines.delay
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.Lifecycle
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.draw.alpha
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.res.stringResource
import android.Manifest
import android.os.Build
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.layout.Layout
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.core.content.ContextCompat
import com.pwnall.note.Align
import com.pwnall.note.AudioTranscription
import com.pwnall.note.Block
import com.pwnall.note.BlockType
import com.pwnall.note.Crypto
import com.pwnall.note.LinkTarget
import com.pwnall.note.Redated
import com.pwnall.note.Seen
import com.pwnall.note.Sketch
import com.pwnall.note.Note
import com.pwnall.note.EphemeralFile
import com.pwnall.note.Place
import com.pwnall.note.PlaceResult
import com.pwnall.note.ProxyFd
import com.pwnall.note.VaultProvider
import com.pwnall.note.Prefs
import com.pwnall.note.NotesVm
import com.pwnall.note.R
import com.pwnall.note.Dictation
import com.pwnall.note.Speaker
import com.pwnall.note.QuickStart
import com.pwnall.note.attachedOf
import com.pwnall.note.grammarName
import com.pwnall.note.ocrInstalled
import com.pwnall.note.Remind
import com.pwnall.note.asListDate
import com.pwnall.note.Revision
import com.pwnall.note.VoiceState
import com.pwnall.note.asNoteDate
import com.pwnall.note.b64
import com.pwnall.note.blockLines
import com.pwnall.note.blocksToMarkdown
import com.pwnall.note.MdEdit
import com.pwnall.note.mdInsert
import com.pwnall.note.inlineToMarkdown
import com.pwnall.note.markdownLosesAlign
import com.pwnall.note.markdownLosesColour
import com.pwnall.note.markdownTable
import com.pwnall.note.mdIndent
import com.pwnall.note.mdLinePrefix
import com.pwnall.note.mdWrap
import com.pwnall.note.cut
import com.pwnall.note.decodeBlocks
import com.pwnall.note.dropEmpty
import com.pwnall.note.plainOf
import com.pwnall.note.encode
import com.pwnall.note.noteFileName
import com.pwnall.note.exportPdf
import com.pwnall.note.exportNoteMarkdown
import com.pwnall.note.exportNoteZip
import com.pwnall.note.noteToShareText
import com.pwnall.note.MODEL
import com.pwnall.note.recognizerOffline
import com.pwnall.note.escapeHtmlText
import com.pwnall.note.htmlToPlainText
import com.pwnall.note.fileSttChosen
import com.pwnall.note.LiveMedia
import com.pwnall.note.TITLE_MAX
import com.pwnall.note.shortTitle
import com.pwnall.note.Vault
import com.pwnall.note.mediaOf
import com.pwnall.note.transcribeAudio
import com.pwnall.note.tags
import com.pwnall.note.toTagField
import com.pwnall.note.toTagList
import com.pwnall.note.typedLink
import com.pwnall.note.unb64
import com.pwnall.note.unsavedDraft
import com.pwnall.note.withRead
import com.pwnall.note.writeDocument
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import javax.crypto.SecretKey
import java.util.Calendar
import java.util.TimeZone
import java.util.UUID

/** Курсор в самый конец строки: длину этой строки просящий заранее не знает. */
private const val CARET_END = -1

/** Насколько надо потянуть заголовок вниз, чтобы открылось меню заметки. */
private val SWIPE_TO_MENU = 24.dp

/** Сколько надо протянуть панель инструментов, чтобы у неё прибавился или убавился ряд. */
private val SWIPE_TO_ROW = 32.dp

/** Рядов больше не нужно: в пять на телефоне помещаются все инструменты разом. */
private const val TOOL_ROWS_MAX = 5

/** Как часто дописывается черновик, если человек печатает без пауз. */
/** Пауза в наборе, после которой заметка сохраняется сама. */
private const val AUTOSAVE_PAUSE_MS = 3_000L

private const val DRAFT_INTERVAL_MS = 30_000L

@OptIn(FlowPreview::class, ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun EditorScreen(
    vm: NotesVm,
    noteId: String,
    key: SecretKey?,
    onSettings: () -> Unit,
    /** Просьбы снаружи: с чего начать новую заметку, уйти к другой. Одним параметром: каждый раздувает метод. */
    outside: Outside = Outside.NONE,
    /** Открыть соседнюю заметку — по ссылке в тексте или из списка похожих. */
    onOpenNote: (String) -> Unit = {},
    /** Защиту сняли или поставили: у экрана теперь другой ключ (или его нет вовсе). */
    onRekey: (SecretKey?) -> Unit = {},
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val rootView = LocalView.current
    val scope = rememberCoroutineScope()

    var note by remember { mutableStateOf<Note?>(null) }
    val blocks = remember { mutableStateListOf<Block>() }
    var title by remember { mutableStateOf("") }
    var loaded by remember { mutableStateOf(false) }
    /** Заметку открыли пустой. Только такую и удаляем при выходе, если пустой она и осталась. */
    var bornEmpty by remember { mutableStateOf(false) }

    val views = remember { mutableMapOf<String, RichEditText>() }
    val markdownFocus = remember { FocusRequester() }
    // Из каких строк собрано каждое поле прозы. Ключ — первая строка прогона.
    val runIdsOf = remember { mutableMapOf<String, List<String>>() }
    // Геометрия для тапа мимо текста: сам столбец редактора и верх пустой зоны под текстом.
    var editorBox by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var emptyZoneTop by remember { mutableStateOf<Float?>(null) }
    var lastFocused by remember { mutableStateOf<RichEditText?>(null) }
    var focusedId by remember { mutableStateOf<String?>(null) }
    // Куда просят курсор: идентификатор строки и смещение в ней, [CARET_END] — в самый конец.
    var focusRequest by remember { mutableStateOf<Pair<String, Int>?>(null) }
    // Набор пометок под курсором целиком — тулбару их подсвечивать шесть штук, не две.
    var styles by remember { mutableLongStateOf(0L) }
    // Рядов у панели инструментов: сколько выбрали свайпом, столько и во всех заметках.
    var toolRows by remember { mutableIntStateOf(vm.prefs.toolRows.coerceIn(1, TOOL_ROWS_MAX)) }
    // Что было выделено, когда открыли выбор цвета букв. Пусто — выбор закрыт. Окно выбора
    // забирает фокус, и система схлопывает выделение в курсор — перекрашивать надо запомненное.
    var inkPick by remember { mutableStateOf<Pair<Int, Int>?>(null) }

    // Режим правки и текст разметки. Блоки остаются единственным источником правды: правка
    // разметки разбирается в них на каждое нажатие, поэтому автосохранение, выход и уход в фон
    // работают одинаково во всех трёх режимах и знать о них не обязаны.
    // shortcut: разбор на каждую букву — заметка это единицы килобайт. Станет тяжело — debounce.
    var mode by remember { mutableStateOf(EditMode.VISUAL) }
    // Сколько порций строк на экране ([visibleCount]).
    var pages by remember { mutableIntStateOf(1) }
    val markdown = remember { MarkdownText(blocks) }
    var modeLosses by remember { mutableStateOf(emptyList<Int>()) }
    // Цвет выделенного, с которого начат выбор нового. Пусто — круг цветов закрыт.
    var highlightPick by remember { mutableStateOf<Int?>(null) }

    // Открытый холст и блок, который он правит. Пусто — рисовать сейчас не просят.
    var drawing by remember { mutableStateOf<Sketch?>(null) }
    var drawingOf by remember { mutableStateOf<String?>(null) }

    var recording by remember { mutableStateOf(false) }
    var noteMenu by remember { mutableStateOf(false) }
    // Панель заметки: метка, связи и режим показа. Меню действий живёт отдельно, на свайпе.
    var infoPanel by remember { mutableStateOf(false) }
    // Список главного экрана: из него берутся и соседние заметки, и выбор любой другой.
    var listed by remember { mutableStateOf<List<Note>>(emptyList()) }
    var photoMenu by remember { mutableStateOf(false) }
    var linkPicker by remember { mutableStateOf(false) }
    // Какую из двух связей сейчас выбирают и на какой заметке остановились.
    var pickFor by remember { mutableStateOf<LinkSlot?>(null) }
    var pickCandidate by remember { mutableStateOf<Note?>(null) }
    // Ссылка, по которой стукнули дважды, и заголовок, которого не нашлось.
    var linkTarget by remember { mutableStateOf<LinkTarget?>(null) }
    var linkMissing by remember { mutableStateOf("") }
    val shareLabel = stringResource(R.string.share_note)
    var placeHint by remember { mutableStateOf(false) }
    var noPlaceBlock by remember { mutableStateOf(false) }
    var placeConfirm by remember { mutableStateOf(false) }
    var exportFormat by remember { mutableStateOf(false) }
    var exportWithFiles by remember { mutableStateOf(false) }
    var exportOutcome by remember { mutableStateOf<ExportOutcome?>(null) }
    var similar by remember(noteId) { mutableStateOf<List<com.pwnall.note.Similarity>>(emptyList()) }
    var allTitles by remember { mutableStateOf<List<com.pwnall.note.NoteTitle>>(emptyList()) }

    LaunchedEffect(noteId) { allTitles = vm.suggestTitles() }
    var tagDialog by remember { mutableStateOf(false) }
    var protectDialog by remember { mutableStateOf(false) }
    var unprotectDialog by remember { mutableStateOf(false) }
    // Пока заметка перешифровывается, автосохранение молчит: ключ уже не тот, что был.
    var converting by remember { mutableStateOf(false) }
    val files = remember { EditorFiles(key, vm) }
    LaunchedEffect(key) { files.keyNow = key }
    fun held(): Set<String> {
        // Посреди смены защиты нынешние файлы держит сама перекладка — иначе она не смогла бы
        // стереть старые имена. Редактор держит только то, что доехало за это время.
        val own = if (converting) emptyList() else blocks.map { it.file } + note?.bgPhoto.orEmpty()
        return (own + files.late.map { it.first.file }).filter { it.isNotBlank() }.toSet()
    }
    HoldFiles(files.holder) { held() }
    var deleteDialog by remember { mutableStateOf(false) }
    var deleteBlock by remember { mutableStateOf<Block?>(null) }
    var micDenied by remember { mutableStateOf(false) }
    var noVoice by remember { mutableStateOf(false) }
    var readDialog by remember { mutableStateOf(false) }
    var dictating by remember { mutableStateOf(false) }
    var noRecognizer by remember { mutableStateOf(false) }
    // Проверка текста своей моделью: окно с правками и подсказка, если модели ещё нет.
    var checking by remember { mutableStateOf(false) }
    var noGrammar by remember { mutableStateOf(false) }
    var chooseEngine by remember { mutableStateOf(false) }
    var fileEngineNeeded by remember { mutableStateOf(false) }
    var remindDate by remember { mutableStateOf(false) }
    var remindTime by remember { mutableStateOf<Long?>(null) }
    var historyDialog by remember { mutableStateOf(false) }
    var history by remember { mutableStateOf<List<Revision>>(emptyList()) }
    var wantDictation by remember { mutableStateOf(false) }
    /** Запись, которую расшифруем, как только дадут микрофон: без него чужой движок звука не примет. */
    var transcribeAfterMic by remember { mutableStateOf<Block?>(null) }
    var readPicking by remember { mutableStateOf(false) }
    var noCameraApp by remember { mutableStateOf(false) }
    var cameraDenied by remember { mutableStateOf(false) }
    var locationDenied by remember { mutableStateOf(false) }
    var noMapApp by remember { mutableStateOf(false) }
    var locating by remember { mutableStateOf(false) }
    var locationFailed by remember { mutableStateOf(false) }
    var disclosure by remember { mutableStateOf<Disclosure?>(null) }
    val transcriptionQueue = remember { mutableStateListOf<String>() }
    val failedTranscriptions = remember { mutableStateListOf<String>() }
    val transcriptionMutex = remember { Mutex() }

    // И синтез, и распознавание — системные: своих моделей приложение не везёт.
    val speaker = remember { Speaker(context) }
    val dictation = remember { Dictation(context, vm.prefs) }
    DisposableEffect(Unit) {
        onDispose {
            speaker.release()
            dictation.release()
        }
    }
    // Экран в фоне с композиции не снимается, и заметка читалась бы вслух на запертом телефоне.
    OnBackground { speaker.stop() }

    /** Заметку удалили — уходя, её не пересохраняем, иначе она вернулась бы из корзины. */
    var deleted by remember { mutableStateOf(false) }

    LaunchedEffect(noteId) {
        // Заметку могли только что покинуть посреди записи звука: запись дописывает её уже без экрана. Читаем после —
        // иначе экран открылся бы без записи, а его первое автосохранение её стёрло бы.
        vm.awaitSaves()
        // Прежние выпуски, ставя защиту, оставляли старые версии и убранные до неё файлы открытыми —
        // закрываем их, раз ключ в руках. До загрузки: редактор получит уже переложенные имена.
        // Не вышло (кончилось место) — заметку всё равно открываем: догонит следующее открытие.
        if (key != null) runCatching { vm.seal(noteId, key) }
        val stored = vm.byId(noteId) ?: Note(id = noteId)
        val raw = if (key != null) {
            runCatching { Crypto.decrypt(key, stored.body.unb64()) }.getOrNull()?.decodeToString()
        } else {
            stored.body
        }
        // Ключ экрана устарел: та же заметка открыта ниже по стопке (переход по ссылкам туда и
        // обратно), а защиту с тех пор сменили. Писать под таким ключом — значит затереть заметку
        // открытым текстом или чужим шифром. Уходим, ничего не сохраняя: откроют заново из списка.
        if (stored.encrypted != (key != null) || raw == null) {
            deleted = true
            onBack()
            return@LaunchedEffect
        }
        note = stored
        files.seen.read(stored)
        val kept = decodeBlocks(raw).ifEmpty { listOf(Block()) }
        val (shownTitle, loadedBlocks) = shortTitle(stored.title, kept)
        title = shownTitle
        blocks.addAll(loadedBlocks)
        files.sealed = Triple(key, kept, stored.body)
        loaded = true
        // Пустая заметка: сразу курсор и клавиатура — её открыли, чтобы писать.
        val only = loadedBlocks.singleOrNull()
        val blank = only != null && only.isText && only.html.isBlank()
        bornEmpty = blank && stored.title.isBlank()
        if (blank) focusRequest = only.id to 0
        if (blank && outside.start == QuickStart.CHECKLIST) {
            blocks[0] = only.copy(type = BlockType.CHECK)
            outside.onStarted()
        }
    }

    // Снимок того, что подлежит сохранению: по нему же понимаем, есть ли несохранённые правки.
    fun snapshot(): List<Any?> = listOf(
        title, blocks.toList(), note?.tag, note?.prevId, note?.nextId,
        note?.remindAt, note?.placeRadius, note?.placeLat, note?.placeLon,
        note?.bgColour, note?.bgPhoto, note?.bgOpacity, note?.bgBlur,
    )
    var savedSnapshot by remember { mutableStateOf<List<Any?>?>(null) }
    // Есть ли что сохранять — по нему видна кнопка «Сохранить». derivedStateOf обязателен:
    // без него чтение snapshot() в шапке пересобирало бы её на каждую букву в теле заметки.
    val dirty by remember {
        derivedStateOf { loaded && !converting && savedSnapshot != null && snapshot() != savedSnapshot }
    }
    // Версия в историю пишется не на каждое сохранение, а один раз за заход в заметку и после
    // каждого явного «Сохранить»: первая запись после них откладывает прежний текст версией.
    var checkpoint by remember { mutableStateOf(true) }

    // Похожие считаются один раз при открытии и после сохранения — не на каждое нажатие клавиши.
    LaunchedEffect(noteId, savedSnapshot) {
        val target = vm.byId(noteId) ?: return@LaunchedEffect
        similar = withContext(Dispatchers.Default) { vm.similar(target) }
    }
    var draftHint by remember { mutableStateOf(false) }

    /**
     * У заметки есть черновик свежее её самой — отложенный ещё в 2.10.0, где без «Сохранить»
     * текст уходил черновиком. Сам он лежит в истории, а здесь вместо даты стоит отметка о нём.
     */
    var unsaved by remember { mutableStateOf(false) }


    fun buildNote(): Note? {
        val stored = note ?: return null
        val list = blocks.toList()
        // Геометки с этим местом не осталось (стёрли меню, backspace или правкой разметки) — напоминание
        // уходит вместе с ней, а не следит за местом, которого в заметке больше нет.
        val current = if (stored.placeRadius > 0f && list.none { stored.remindsAt(it) }) {
            offMain { Place.cancel(context, stored.id) }
            stored.withoutPlace()
        } else {
            stored
        }
        val at = files.keyNow
        return current.copy(
            title = title,
            body = files.bodyOf(list),
            // Превью — короткая строка для карточки, plain — весь текст для поиска.
            // У защищённой заметки пусто и то и другое: её содержимое не индексируется.
            preview = if (at != null) "" else plainOf(list).take(400),
            plain = if (at != null) "" else plainOf(list),
            attached = if (at != null) "" else attachedOf(list),
            media = mediaOf(list, current.bgPhoto),
            updatedAt = System.currentTimeMillis(),
        )
    }

    /**
     * Заметку сменили в другом окне приложения — поставили или сняли защиту, сменили пароль, — и
     * запись этого окна не легла ([NotesVm.put]): иначе она вернула бы прежнюю защиту или сняла новую.
     * Набранное здесь остаётся версией в истории, а заметку перечитываем из базы; нашим ключом она больше не
     * открывается — закрываем экран, как устаревший ключ при открытии. false — экран закрыт.
     */
    suspend fun reload(): Boolean {
        val stored = vm.byId(noteId)
        val at = files.keyNow
        val raw = stored?.takeIf { it.encrypted == (at != null) }?.let {
            if (at == null) it.body
            else runCatching { Crypto.decrypt(at, it.body.unb64()) }.getOrNull()?.decodeToString()
        }
        // Сменилась только соль (конверт в другом окне), ключ тот же — набранное не выбрасываем.
        if (stored != null && raw != null && at != null && stored.salt != note?.salt) {
            note = note?.copy(salt = stored.salt)
            val rebased = buildNote()
            if (rebased != null && vm.put(rebased, checkpoint, files.seen)) {
                note = rebased
                savedSnapshot = snapshot()
                checkpoint = false
                unsaved = false
                return true
            }
        }
        buildNote()?.let { vm.setAside(it, at) }
        Toast.makeText(context, R.string.editor_note_changed_elsewhere, Toast.LENGTH_LONG).show()
        if (stored == null || raw == null) {
            deleted = true
            onBack()
            return false
        }
        note = stored
        files.seen.read(stored)
        val fresh = decodeBlocks(raw).ifEmpty { listOf(Block()) }
        val (shownTitle, shown) = shortTitle(stored.title, fresh)
        title = shownTitle
        blocks.clear()
        blocks.addAll(shown)
        files.sealed = Triple(at, fresh, stored.body)
        savedSnapshot = snapshot()
        return true
    }

    /** false — запись не легла и экран закрылся сам ([reload]): уходить с него уже не нужно. */
    suspend fun persist(): Boolean {
        if (converting || deleted) return true
        val taken = snapshot()
        // Ничего не менялось — и писать нечего: дата сохранения остаётся прежней, а «черновик
        // сохранён» не мигает на ровном месте. Один только выход из заметки её не трогает.
        if (taken == savedSnapshot) return true
        val updated = buildNote() ?: return true
        note = updated
        if (!vm.put(updated, checkpoint, files.seen)) return reload()
        checkpoint = false
        savedSnapshot = taken
        unsaved = false
        // «Черновик сохранён» — когда он на диске, а не только в базе в памяти. Не дошло — полоса ошибки сеанса.
        draftHint = vm.flushSaves()
        return true
    }

    /**
     * Сохранить сразу и мимо области экрана — её уже гасят: уход в фон, переход по ссылке
     * «[[…]]», по цепочке заметок, в настройки. Пишет scope вьюмодели, он переживает экран;
     * без этого отложенное автосохранение отменилось бы вместе с экраном и последние секунды
     * набора пропали бы. Заметка их не приняла ([NotesVm.put]) — они уходят в её историю, а рядом ложится [instead].
     */
    fun flush(instead: Note? = null) {
        if (!loaded || converting || deleted || snapshot() == savedSnapshot) return
        val built = buildNote() ?: return
        savedSnapshot = snapshot()
        vm.save(built, checkpoint, files.seen, files.keyNow, instead)
        checkpoint = false
    }

    LaunchedEffect(loaded) {
        if (!loaded) return@LaunchedEffect
        // То, что уже лежит на диске: с этим и сравниваем, есть ли что сохранять.
        savedSnapshot = snapshot()
        unsaved = unsavedDraft(vm.history(noteId), note?.updatedAt ?: 0L)
        snapshotFlow { snapshot() }.drop(1).debounce(AUTOSAVE_PAUSE_MS).collect { persist() }
    }

    // Debounce молчит, пока человек печатает без пауз. Раз в 30 секунд сохраняем принудительно,
    // иначе долгий текст жил бы только в памяти до первой паузы.
    LaunchedEffect(loaded) {
        if (!loaded) return@LaunchedEffect
        while (true) {
            delay(DRAFT_INTERVAL_MS)
            if (snapshot() != savedSnapshot) persist()
        }
    }

    // Уход в фон: снимок снимается синхронно и пишется через scope вьюмодели — он переживёт
    // и снятие экрана с композиции, и блокировку приложения.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, loaded) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) flush()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Экран снимают, а события жизненного цикла нет: так уходят по ссылке, по цепочке заметок
    // и в настройки.
    FlushOnLeaving(vm.session) { flush() }

    // Короткая отметка «черновик сохранён» вместо даты — видно, что текст уже на диске.
    LaunchedEffect(draftHint) {
        if (draftHint) {
            delay(2_000)
            draftHint = false
        }
    }

    fun exit() {
        // Второй уход поверх первого закрыл бы и экран под заметкой.
        if (files.exiting) return
        files.exiting = true
        // Клавиатура принадлежит окну, а не экрану: без этого она переживает уход из заметки
        // и висит над списком, забирая нажатия.
        (context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(rootView.windowToken, 0)
        scope.launch {
            val current = note
            val empty = title.isBlank() && blocks.none {
                !it.isText || it.html.htmlToPlain().isNotBlank()
            }
            // Удаляется только та пустая заметка, которую пустой и открыли: иначе каждое
            // случайное нажатие «+» оставляло бы пустышку. Заметку, у которой текст стёрли
            // руками, не трогаем — это правка, а не отказ от заметки.
            // Идущая запись, снимок и рисунок — уже содержимое: они дописывают себя сами ([keep]), и заметке есть куда.
            if (current != null && empty && bornEmpty && !recording && files.arriving == 0) {
                deleted = true
                // Нынешнее состояние, а не последнее сохранённое: снимок фона, выбранный только что,
                // иначе не попал бы в `media` и ушёл бы с уборкой, пока заметка лежит в корзине.
                vm.discard(buildNote() ?: current, files.seen)
            } else if (!persist()) {
                return@launch
            } else if (!vm.flushSaves()) {
                // Диск правку не принял: она только в памяти, и молча уйти — всё равно что обещать, что она записана.
                files.leaveUnsaved = true
                return@launch
            }
            onBack()
            // Снимается, чем бы уход ни кончился: экран бывает на месте и после него — заметка лежит в стопке дважды подряд.
        }.invokeOnCompletion { files.exiting = false }
    }

    /**
     * Абзацы поля заменяют ровно те строки, из которых поле было собрано, — их идентификаторы
     * оно и приносит с собой. Считать границы прогона заново нельзя: пока текст шёл от поля,
     * список мог измениться, и правка легла бы на соседнюю строку, стерев её.
     *
     * Между кадрами поле успевает отдать текст дважды (быстрый набор, автозамена), поэтому
     * состав прогона запоминается после каждой правки: второй текст ложится на то, что
     * получилось от первого, а не на состав из композиции.
     *
     * shortcut: на каждую букву прогон целиком пересобирается в html. Заметка — единицы
     * килобайт, и это доли миллисекунды; станет заметно на сплошной прозе в сотни абзацев —
     * сериализовать только тот абзац, где стоял курсор.
     */
    fun applyRun(runKey: String, composed: List<String>, htmls: List<String>) {
        val runIds = runMembers(blocks, runIdsOf[runKey], composed)
        val places = HashMap<String, Int>()
        blocks.forEachIndexed { at, block -> places.putIfAbsent(block.id, at) }
        val alive = runIds.mapNotNull(places::get)
        if (alive.isEmpty()) return
        val from = alive.first()
        val to = alive.last()
        // Строки прогона разъехались по списку — правку применять некуда.
        if (to - from + 1 != alive.size) return
        val run = (from..to).map { blocks[it] }
        val updated = applyParagraphs(run, htmls)
        runIdsOf[runKey] = updated.map { it.id }
        if (updated == run) return
        if (updated.size == run.size) {
            // Обычный набор: меняется один абзац, список не перекладывается.
            updated.forEachIndexed { at, block -> if (block != run[at]) blocks[from + at] = block }
            return
        }
        repeat(run.size) { blocks.removeAt(from) }
        blocks.addAll(from, updated)
    }

    /** Номер абзаца внутри прогона — по этому же смещению блок и находится обратно. */
    fun paragraphOf(blockId: String): Int {
        val at = blocks.indexOfFirst { it.id == blockId }
        if (at < 0) return 0
        val range = textRuns(blocks).firstOrNull { at in it } ?: return 0
        return at - range.first
    }

    /** Сколько первых строк видно: остальные — под «Ещё». Порции просмотра свои, и пришедшее при нём ложится в конец. */
    fun visibleEnd(): Int {
        if (mode != EditMode.VISUAL) return blocks.size
        val runs = textRuns(blocks)
        return runs.getOrNull(visibleCount(runs, pages) { blocks[it.first] } - 1)?.last?.plus(1) ?: 0
    }

    /** Новое ложится на вид: строку [at], ушедшую под «Ещё», показывает следующая порция. */
    fun reveal(at: Int) {
        if (at >= visibleEnd()) pages++
    }

    LaunchedEffect(focusRequest) {
        val (id, caret) = focusRequest ?: return@LaunchedEffect
        reveal(blocks.indexOfFirst { it.id == id })
        var view = views[id]
        var attempts = 0
        while (view == null && attempts < 10) { // the new block's view attaches a frame or two later
            withFrameNanos { }
            view = views[id]
            attempts++
        }
        view?.let {
            it.requestFocus()
            // Поле может держать несколько абзацев: смещение считается от начала своего.
            val paragraph = paragraphOf(id)
            val from = it.paragraphStart(paragraph)
            val to = it.paragraphEnd(paragraph)
            it.setSelection(if (caret == CARET_END) to else (from + caret).coerceIn(from, to))
            (context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                .showSoftInput(it, 0)
        }
        focusRequest = null
    }

    /**
     * Тап мимо текста: продолжаем писать с конца последней строки. Новая строка заводится
     * только если последней строки нет вовсе — после фото или таблицы писать негде.
     */
    fun continueWriting() {
        if (mode == EditMode.MARKDOWN) {
            markdown.edit(markdown.value.copy(selection = TextRange(markdown.value.text.length)))
            runCatching { markdownFocus.requestFocus() }
            return
        }
        if (mode != EditMode.VISUAL) return
        val end = visibleEnd()
        val last = blocks.getOrNull(end - 1)
        if (last != null && last.isText) {
            focusRequest = last.id to CARET_END
        } else {
            val created = Block()
            blocks.add(end, created)
            focusRequest = created.id to 0
        }
    }

    /**
     * Backspace в начале строки. Склейка идёт через само поле ввода: текст в нём живёт своей
     * жизнью с момента создания, и правка блока снаружи до экрана бы не доехала.
     */
    fun applyBackspace(at: Int) {
        when (val action = backspaceAtStart(blocks, at)) {
            is Backspace.Demote -> {
                blocks[action.index] = blocks[action.index].copy(type = BlockType.TEXT, done = false)
                // Строка теряет свой значок и уходит в прогон прозы — поле пересоздаётся,
                // и курсор надо попросить заново, туда же, где он и стоял.
                focusRequest = blocks[action.index].id to 0
            }
            is Backspace.DropPrevious -> {
                val stays = blocks.getOrNull(action.index + 1)?.id
                blocks.removeAt(action.index)
                // Вложение ушло, строка осталась — курсор остаётся в ней.
                stays?.let { focusRequest = it to 0 }
            }
            is Backspace.Merge -> {
                val tail = blocks[action.from].html
                val into = blocks[action.into]
                val view = views[into.id]
                blocks.removeAt(action.from)
                if (view == null) {
                    // Поля ещё нет на экране — правим блок, поле возьмёт готовый html при создании.
                    blocks[action.into] = into.copy(html = action.html)
                    focusRequest = into.id to action.caret
                } else {
                    // Шов поле считает само: сущности и переносы в html до буквы не сводятся.
                    view.appendHtml(tail)
                    view.requestFocus()
                    (context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                        .showSoftInput(view, 0)
                }
            }
            Backspace.None -> Unit
        }
    }

    fun refocus() {
        lastFocused?.let { view ->
            view.requestFocus()
            (context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                .showSoftInput(view, 0)
        }
    }

    /**
     * Сохраняет правки и отдаёт заметку для выгрузки в [uri]. Нетронутой новой в хранилище нет, а заперли, пока был открыт
     * выбор места, — его уже не прочесть: пустой файл ни к чему, а человек ждёт ответа.
     */
    suspend fun forExport(uri: android.net.Uri): Note? {
        val stored = runCatching {
            persist()
            vm.byId(noteId)
        }.getOrNull()
        if (stored == null) {
            dropEmpty(context, uri)
            exportOutcome = ExportOutcome.Failed
        }
        return stored
    }

    val saveNoteMarkdown = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/markdown")
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val target = forExport(uri) ?: return@launch
            val skipped = runCatching {
                writeDocument(context, uri, files::shut) { exportNoteMarkdown(it, target.opened(blocks.toList())) }
            }.getOrNull()
            exportOutcome = when {
                skipped == null -> ExportOutcome.Failed
                skipped > 0 -> ExportOutcome.WithoutAttachments(skipped)
                else -> ExportOutcome.Ok
            }
        }
    }

    val saveNotePdf = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/pdf")
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val target = forExport(uri) ?: return@launch
            var missed = 0
            val ok = runCatching {
                writeDocument(context, uri, files::shut) { out ->
                    exportPdf(context, out, listOf(target.opened(blocks.toList())), files.keyNow) { missed = it.size }
                }
            }.getOrNull()
            exportOutcome = when {
                ok == null -> ExportOutcome.Failed
                missed > 0 -> ExportOutcome.WithoutAttachments(missed)
                else -> ExportOutcome.Ok
            }
        }
    }

    fun saveNoteZip(uri: android.net.Uri?, pdf: Boolean) {
        if (uri == null) return
        scope.launch {
            val target = forExport(uri) ?: return@launch
            val missed = runCatching {
                writeDocument(context, uri, files::shut) { exportNoteZip(context, it, target.opened(blocks.toList()), files.keyNow, pdf) }
            }.getOrNull()
            exportOutcome = when {
                missed == null -> ExportOutcome.Failed
                missed > 0 -> ExportOutcome.WithoutAttachments(missed)
                else -> ExportOutcome.Ok
            }
        }
    }

    // Два запуска, а не один с флагом: пока открыт выбор файла, экран могут пересоздать,
    // и флаг в памяти пропал бы — а какой запуск вернул ответ, система помнит сама.
    val saveNoteMarkdownZip = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { saveNoteZip(it, pdf = false) }

    val saveNotePdfZip = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { saveNoteZip(it, pdf = true) }

    /** Правка из тулбара разметки: текст меняется вместе с выделением, курсор не прыгает. */
    fun applyMd(edit: MdEdit) =
        markdown.edit(TextFieldValue(edit.text, TextRange(edit.start, edit.end)))

    /** Парная метка вокруг выделенного: `**`, `*`, `~~`, `==`, `^`, `~`, `<u>…</u>`. */
    fun mdMark(open: String, close: String = open) {
        val selection = markdown.value.selection
        applyMd(mdWrap(markdown.value.text, selection.min, selection.max, open, close))
    }

    /** Кусок, которому нужна отдельная строка: таблица целиком, а не посреди абзаца. */
    fun mdBlock(piece: String) {
        applyMd(mdInsert(markdown.value.text, markdown.value.selection.max, piece))
    }

    /** Метка целой строки: заголовок, список, галочка, цитата. */
    fun mdLine(prefix: String) = applyMd(mdLinePrefix(markdown.value.text, markdown.value.selection.min, prefix))

    fun setMode(next: EditMode) {
        if (mode == EditMode.VISUAL) markdown.rebuild()
        // Строки визуального режима сейчас снимутся с экрана: держаться за их EditText нельзя,
        // иначе «жирный» из тулбара уедет в невидимое поле.
        lastFocused = null
        focusedId = null
        pages = 1
        mode = next
    }

    /** Кнопка в углу: визуально ↔ разметка. Уходя в разметку, говорим, что она не сохранит. */
    fun switchMode() {
        val target = if (mode == EditMode.VISUAL) EditMode.MARKDOWN else EditMode.VISUAL
        if (target == EditMode.MARKDOWN) modeLosses = markdownLosses(blocks)
        if (modeLosses.isEmpty()) setMode(target)
    }

    /** Глаз наверху: готовый вид и обратно к разметке. */
    fun togglePreview() {
        setMode(if (mode == EditMode.PREVIEW) EditMode.MARKDOWN else EditMode.PREVIEW)
    }

    fun focusedIndex(): Int = blocks.indexOfFirst { it.id == focusedId }

    /**
     * Вставляет блок целиком после текущей строки. В отличие от [applyType] он не превращает
     * строку в другой тип, а добавляет новую: код и таблица занимают собственную строку.
     */
    fun insertBlock(block: Block) {
        val at = focusedIndex()
        val position = if (at < 0) visibleEnd() else at + 1
        blocks.add(position.coerceAtMost(blocks.size), block)
        reveal(position)
        // Следом — пустая строка, иначе после таблицы в конце заметки некуда поставить курсор.
        if (position >= blocks.size - 1) blocks.add(Block())
    }

    /** Дописывает готовый кусок текста туда, где сейчас курсор: и в разметке, и в строке. */
    fun insertPlain(piece: String) {
        if (mode == EditMode.MARKDOWN) {
            val text = markdown.value.text
            val at = markdown.value.selection.max.coerceIn(0, text.length)
            val separator = if (at > 0 && !text[at - 1].isWhitespace()) " " else ""
            val cursor = at + separator.length + piece.length
            applyMd(MdEdit(text.replaceRange(at, at, separator + piece), cursor, cursor))
            return
        }
        val at = focusedIndex()
        val view = lastFocused
        if (at < 0 || !blocks[at].isText) {
            val block = Block(html = escapeHtmlText(piece))
            insertBlock(block)
            // Следующий кусок диктовки продолжает этот.
            focusRequest = block.id to CARET_END
            return
        }
        // Пробел нужен, только если курсор стоит вплотную к слову: конец всего поля тут ни при чём.
        val before = view?.charBeforeCaret()
        val separator = if (before != null && !before.isWhitespace()) " " else ""
        view?.appendPlain(separator + piece)
            ?: run { blocks[at] = blocks[at].copy(html = blocks[at].html + escapeHtmlText(piece)) }
        refocus()
    }

    /**
     * Вставляет внешнюю ссылку. С текстом она и вставляется ссылкой: на экране виден текст,
     * адрес живёт пометкой и в разметке становится `[текст](адрес)`. Текста нет — остаётся
     * сам адрес: он кликается уже тем, что он адрес.
     */
    fun insertLink(typed: String, text: String) {
        val (address, label) = typedLink(typed, text)
        // Кавычка в адресе разломала бы сохранённый тег: адрес живёт в его атрибуте.
        val target = address.replace("\"", "%22")
        // Без подписи вставляется сам адрес — в разметке так пишут все ссылки. Скобки и пробелы — как их пишет разметка.
        if (label.isBlank() || mode == EditMode.MARKDOWN) {
            insertPlain(if (label.isBlank()) target else inlineToMarkdown(linkHtml(target, label)))
            return
        }
        val at = focusedIndex()
        val view = lastFocused
        if (at < 0 || !blocks[at].isText) {
            insertBlock(Block(html = linkHtml(target, label)))
            return
        }
        // Пишем в само поле: блок обновится из него же, а текст на экране не разъедется.
        val before = view?.charBeforeCaret()
        val separator = if (before != null && !before.isWhitespace()) " " else ""
        if (view == null) {
            blocks[at] = blocks[at].copy(html = blocks[at].html + linkHtml(target, label))
        } else {
            if (separator.isNotEmpty()) view.appendPlain(separator)
            view.appendLink(label, target)
        }
        refocus()
    }


    /**
     * Переносит строку на одну позицию. Номер в нумерованном списке считается от места строки,
     * а не хранится в ней, — поэтому после переноса нумерация сходится сама.
     */
    fun moveFocused(down: Boolean) {
        val moved = blocks.getOrNull(focusedIndex())?.id
        if (!moveBlock(blocks, focusedIndex(), down)) return
        // Абзац переехал внутри прогона — поле собирается заново, держаться за прежнее нельзя.
        moved?.let { focusRequest = it to CARET_END } ?: refocus()
    }

    /** Отступ строки: одна ступень за нажатие. */
    fun shiftIndent(deeper: Boolean) {
        lastFocused?.shiftIndent(deeper)
        refocus()
    }

    fun applyType(type: BlockType) {
        val index = focusedIndex()
        if (index < 0) {
            val block = Block(type = type)
            blocks.add(visibleEnd(), block)
            focusRequest = block.id to 0
            return
        }
        val caret = lastFocused?.caretInParagraph() ?: 0
        blocks[index] = blocks[index].withType(type)
        // Абзац выходит из прогона прозы (или возвращается в него) — поле может пересобраться,
        // и держаться за прежнее нельзя. Курсор просим туда же, где он и стоял.
        focusRequest = blocks[index].id to caret
    }

    fun applyAlign(align: Align) {
        val index = focusedIndex()
        if (index < 0) return
        val caret = lastFocused?.caretInParagraph() ?: 0
        blocks[index] = blocks[index].copy(align = align)
        // Выравнивание у поля одно на все абзацы, поэтому строка уходит в свой прогон.
        focusRequest = blocks[index].id to caret
    }

    /**
     * Блок, чей файл сохраняли под ключом [savedWith], — под нынешним ключом заметки. Разойтись они
     * могут, если защиту меняли, пока файл догружался: тогда файл переводится ([NotesVm.adopt]), иначе
     * в защищённой заметке остался бы открытый файл, а в сменившей пароль — нечитаемый. Не вышло
     * (кончилось место, файл больше предела) — открытый файл остаётся как есть: другого может и не быть, а под ключ
     * его догонит [NotesVm.seal]. Файл же под прежним ключом новым не откроет уже ничто: null, и человеку сказано
     * почему.
     */
    suspend fun settle(block: Block, savedWith: SecretKey?): Block? =
        if (block.file.isBlank() || savedWith == files.keyNow) block
        else runCatching { withContext(NonCancellable) { vm.adopt(listOf(block), savedWith, files.keyNow) }.single() }
            .getOrElse {
                if (savedWith == null && it is TooBigToSeal) keptOpen(context) else saveFailed(context, it)
                block.takeIf { savedWith == null }
            }

    /** [savedWith] — ключ, под которым сохранён файл блока; по умолчанию — нынешний. */
    fun insertMedia(block: Block, savedWith: SecretKey? = files.keyNow) {
        if (converting) {
            files.late += block to savedWith
            return
        }
        if (block.file.isNotBlank() && savedWith != files.keyNow) {
            scope.launch { settle(block, savedWith)?.let { insertMedia(it) } }
            return
        }
        // В разметке вложение ложится туда, где стоит курсор, — строкой `media/…` прямо в текст.
        // Сам блок разбор узнаёт обратно со всем, чего в строке нет, — длительностью записи,
        // расшифровкой, штрихами рисунка.
        if (mode == EditMode.MARKDOWN) {
            markdown.expect(block)
            mdBlock(blocksToMarkdown(listOf(block)).trim())
            return
        }
        val focused = focusedIndex()
        val at = if (focused < 0) visibleEnd() else focused + 1
        blocks.add(at, block)
        reveal(at)
        val next = blocks.getOrNull(at + 1)
        if (next == null || !next.isText || next.html.isNotBlank()) {
            val tail = Block()
            blocks.add(at + 1, tail)
            focusRequest = tail.id to 0
        }
    }

    /**
     * Вложение, второй копии которого нет, — запись, снимок, рисунок — в заметку, и сразу в базу: ждать паузы в наборе
     * бывает уже некому, заметку закрыли или заперли.
     */
    fun keep(block: Block, savedWith: SecretKey?) {
        val alone = note?.withOnly(block, savedWith)
        // Защиту сменили в другом окне, и экран уже закрыт ([reload]).
        if (deleted) {
            alone?.let { vm.save(it) }
            return
        }
        insertMedia(block, savedWith)
        flush(alone)
    }

    /**
     * [then] — когда всё, что ещё идёт в заметку, в ней легло: запись звука, последние слова диктовки, снимок, рисунок и
     * выбранный файл. Смена ключа, корзина и уход прошли бы мимо них. Запись или рисунок
     * не легли (кончилось место) — [then] не будет ([stay]). [leaving] — ждём, чтобы уйти.
     */
    fun afterFinishing(leaving: Boolean = false, then: () -> Unit) {
        fun busy() = recording || dictating || files.arriving > 0
        if (!busy()) {
            then()
            return
        }
        files.leaving = leaving
        files.finishing = true
        scope.launch {
            snapshotFlow { files.finishing && busy() }.first { !it }
            if (files.finishing) then()
            files.finishing = false
        }
    }

    /** Запись или рисунок не легли и ждут человека: ни уход, ни смена ключа, ни корзина без него дальше не идут. */
    fun stay() {
        files.finishing = false
        // Планшет: выбор другой заметки в списке отменён, иначе он просил бы уйти снова и снова.
        outside.onStay()
    }

    fun goAway() = afterFinishing(leaving = true) { exit() }

    // Жест «назад» легко сделать нечаянно, а уход останавливает запись: пока она идёт, сначала спрашиваем.
    var askLeave by remember { mutableStateOf(false) }

    fun leave() {
        when {
            // Уйти посреди смены защиты — значит оборвать её, думая, что заметка уже закрыта.
            converting -> Unit
            // Файл из чужого облака бывает и не придёт: второе «назад» уходит без него ([pick] об этом скажет), а
            // начатую защиту или удаление — отменяет.
            files.finishing -> if (files.leaving) exit() else files.finishing = false
            recording -> askLeave = true
            else -> goAway()
        }
    }

    BackHandler { leave() }

    /**
     * Меняет защиту заметки ([NotesVm.rekey]): тело, вложения и история переходят под новый ключ,
     * и редактор продолжает работу уже с ним — заметка не закрывается.
     *
     * [password] null — защиту снимают.
     *
     * shortcut: вход по отпечатку здесь не предлагается, только пароль. Понадобится —
     * это тот же обмен ключа, что и в [CreateSecureNoteScreen], но ему нужна FragmentActivity.
     */
    fun rekey(password: String?, hint: String) {
        // Набранное — в базу, ещё под прежним ключом: дальше сохранения молчат, а замок или обрыв процесса посреди
        // вывода ключа унёс бы последние правки вместе с экраном.
        flush()
        // Координаты напоминания по месту при смене защиты перекладывает сам vm.rekey.
        val target = note ?: return
        converting = true
        // Сразу, а не с ближайшим кадром: перекладка без пароля начинается мгновенно.
        LiveMedia.hold(files.holder, held())
        // Перекрытие ловит касания, но не клавиатуру: набранное в поле посреди перекладки пропало бы.
        rootView.findFocus()?.clearFocus()
        (context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(rootView.windowToken, 0)
        scope.launch {
            val salt = if (password != null) Crypto.newNoteSalt() else ""
            val fresh = password?.let { withContext(Dispatchers.Default) { Crypto.noteKey(it, salt) } }
            // От первого переложенного файла до записи в базу отмены нет: экран закрыть можно,
            // работу — нет. Обрыв процесса посреди неё заметку не портит — см. [NotesVm.rekey].
            val done = runCatching {
                withContext(NonCancellable) {
                    // Ключ из-под отпечатка относился к старому паролю: rekey снимает его вместе с обёрткой.
                    vm.rekey(target, title, blocks.toList(), key, fresh, salt, hint)
                }
            }
            // Экран закрыли, пока шла перекладка: заметка уже записана, а его состояние и навигацию
            // трогать нельзя — сверху теперь другой экран, и замена стопки легла бы на него.
            if (!isActive) return@launch
            val (updated, moved) = done.getOrElse {
                // Хранилище запирают посреди перекладки: вьюмодель отменена, перекладка откатилась сама,
                // заметка цела под прежним ключом. Это не сбой — «не удалось сохранить» было бы неправдой,
                // а экран всё равно уходит.
                if (it is CancellationException) throw it
                // Не хватило места или памяти: заметка осталась какой была, под прежним ключом. Доехавшие
                // вложения — тоже под ним, их можно вставлять как есть.
                converting = false
                files.late.toList().also { files.late.clear() }.forEach { (block, savedWith) -> insertMedia(block, savedWith) }
                saveFailed(context, it)
                return@launch
            }
            files.keyNow = fresh
            note = updated
            files.seen.read(updated)
            files.sealed = Triple(fresh, moved, updated.body)
            blocks.clear()
            blocks.addAll(moved)
            savedSnapshot = snapshot()
            converting = false
            // Ушли из приложения, пока шла перекладка: на экране она была ещё открытой, и уход её не закрыл.
            if (files.shut) onBack() else onRekey(fresh)
            // Их файлы легли под прежним ключом — переводим под новый и вставляем как обычно.
            // Без отмены и с записью: закрытый здесь же экран иначе унёс бы их.
            if (files.late.isNotEmpty()) withContext(NonCancellable) {
                val arrived = files.late.toList()
                files.late.clear()
                // Прежние имена отпускаем сразу: иначе [NotesVm.adopt] не стёр бы старые копии.
                LiveMedia.hold(files.holder, held())
                arrived.forEach { (block, savedWith) -> settle(block, savedWith)?.let { insertMedia(it) } }
                flush()
            }
        }
    }

    /** Расшифровка записи, о которой уже предупредили ([transcribe]): в очередь и к движку. */
    fun transcribeQueued(block: Block) {
        if (block.id in transcriptionQueue) return
        transcriptionQueue += block.id
        scope.launch {
            try {
                transcriptionMutex.withLock {
                    // Пока ждали очереди, заметке могли сменить защиту: и файл, и ключ — нынешние, не те, что при нажатии.
                    snapshotFlow { converting }.first { !it }
                    val current = blocks.firstOrNull { it.id == block.id && it.type == BlockType.AUDIO }
                        ?: return@withLock
                    failedTranscriptions.remove(block.id)

                    // Запись уходит движку дескриптором прямо из хранилища (расшифрованная — из памяти):
                    // открытой копии на диске нет.
                    val source = withContext(Dispatchers.IO) { mediaSource(context, current.file, files.keyNow) }
                    if (source == null) {
                        failedTranscriptions += block.id
                        return@withLock
                    }
                    val result = try {
                        transcribeAudio(context, vm.prefs, current.durationMs) { ProxyFd.read(context, source) }
                    } finally {
                        withContext(NonCancellable + Dispatchers.IO) { runCatching { source.close() } }
                    }
                    // Посреди смены ключа блоки вот-вот заменят переложенными: текст пропал бы.
                    snapshotFlow { converting }.first { !it }
                    when (result) {
                        is AudioTranscription.Done -> {
                            val at = blocks.indexOfFirst { it.id == block.id }
                            if (at >= 0) {
                                blocks[at] = blocks[at].copy(
                                    transcript = result.text,
                                    transcriptLanguage = result.language,
                                )
                            }
                        }
                        is AudioTranscription.Failed -> failedTranscriptions += block.id
                        AudioTranscription.NoEngine -> fileEngineNeeded = true
                    }
                }
            } finally {
                transcriptionQueue.remove(block.id)
            }
        }
    }


    // Текст на вложениях — одним объектом: каждый `remember` здесь раздувает метод (см. [EditorFiles]).
    val ocr = remember { EditorOcr(context, vm.prefs, blocks, scope, { snapshotFlow { converting }.first { !it } }) { files.keyNow } }
    LaunchedEffect(ocr) {
        launch { files.follow(noteId, vm.session.redated) }
        ocr.follow(vm.session.readTexts)
    }


    /**
     * Выбранное в системном окне: [read] копирует к нам, [put] кладёт в заметку. Копирование — в области экрана: гигабайты
     * из чужого облака не должны держать замок, а исходник остаётся у человека. Но оборвалось — говорим, а не молчим.
     */
    fun pick(uri: Uri?, read: suspend (Uri) -> Block?, put: suspend (Block) -> Unit) {
        if (uri != null) scope.launch {
            try {
                files.arrive { read(uri)?.let { put(it) } }
            } catch (e: CancellationException) {
                saveFailed(context, e)
                throw e
            }
        }
    }

    // Любой файл вложением: читаем через системный выбор, кладём рядом с остальными вложениями.
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        // Через insertMedia, а не в конец списка: в разметке вложение живёт строкой
        // `media/…`, и без неё первая же правка текста выбросила бы файл из заметки.
        pick(uri, { importFile(context, it, key) }) { insertMedia(it, key) }
    }
    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        pick(uri, { importImage(context, it, key) }) { insertMedia(it, key) }
    }
    var backgroundDialog by remember { mutableStateOf(false) }
    // Снимок фона ложится вложением, как картинка: у защищённой заметки — зашифрованным. Прежний
    // снимок держит версия истории, пока она жива; потом его стирает обрезка истории или уборка.
    val pickBackground = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        pick(uri, { importImage(context, it, key) }) { saved -> settle(saved, key)?.let { note = note?.copy(bgPhoto = it.file) } }
    }
    /** Снимок камеры лёг в [shot] — у чужой камеры по ссылке [uri]: пережимаем его в заметку. */
    fun adoptShot(ok: Boolean, shot: EphemeralFile?, uri: Uri?) {
        // Мимо области экрана и под воротами сеанса, как рисунок: второй копии у снимка нет, а уйти из заметки или запереть
        // приложение успевают, пока он пережимается.
        val job = vm.hold { files.arrive {
            try {
                if (ok && shot != null) importImage(context, shot, key)?.let { vm.held { keep(it, key) } }
            } finally {
                // Снимок камеры — полный оригинал с геометкой. В заметку он уже лёг пережатым, а в
                // защищённую — ещё и зашифрованным; временный файл был под ключом из памяти и стирается.
                // Ссылка — та, что пришла с ответом камеры, а не из files: пока снимок пережимался, могли
                // снять ещё раз, и там уже ссылка нового снимка.
                VaultProvider.revoke(uri)
                withContext(Dispatchers.IO) { shot?.close() }
            }
        } }
        if (job == null) {
            VaultProvider.revoke(uri)
            shot?.close()
        }
    }
    val takePicture = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val shot = files.cameraShot
        val uri = files.cameraUri
        files.cameraShot = null
        files.cameraUri = null
        adoptShot(ok, shot, uri)
    }
    // Уведомления спрашиваем один раз, перед первым напоминанием: без них оно молча не придёт.
    val askNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val askMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val waiting = transcribeAfterMic
        transcribeAfterMic = null
        when {
            !granted -> micDenied = true
            waiting != null -> transcribeQueued(waiting)
            wantDictation -> dictating = true
            else -> recording = true
        }
    }

    val askLocation = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { granted ->
        if (granted.values.any { it }) locating = true else locationDenied = true
    }

    fun addLocation() {
        if (hasLocationPermission(context)) {
            locating = true
            return
        }
        disclosure = Disclosure(R.drawable.ic_location, R.string.location_needed, R.string.disclose_location) {
            askLocation.launchFor(
                vm,
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
            )
        }
    }

    /** Микрофон нужен и записи, и диктовке — разрешение спрашивается одинаково. */
    fun withMic(dictate: Boolean) {
        wantDictation = dictate
        transcribeAfterMic = null
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) {
            if (dictate) dictating = true else recording = true
            return
        }
        disclosure = Disclosure(R.drawable.ic_mic, R.string.mic_needed, R.string.disclose_mic) {
            askMic.launchFor(vm, Manifest.permission.RECORD_AUDIO)
        }
    }

    /**
     * Диктовка. Разобранное пишется сразу туда, где стоит курсор, — поэтому вся разница между
     * «из меню заметки» и «из меню курсора» в одной строке: [atEnd] сначала ставит курсор в
     * конец заметки, а из текста его двигать нельзя, туда и просили писать.
     *
     * Пока движок не выбран, диктовку не начинаем: звук уходит чужому приложению, и какому —
     * решает человек, а не мы. Выбор мог пережить и удаление самого движка — тогда слушать
     * было бы некому, а полоска честно ждала бы слов до бесконечности.
     */
    fun startDictation(atEnd: Boolean) {
        when {
            !dictation.chosen -> chooseEngine = true
            !dictation.ready -> noRecognizer = true
            // Звук над защищённой заметкой уходит движку: не свой и не «на устройстве» — сначала предупреждаем.
            else -> files.speechGate(
                vm.prefs,
                foreign = key != null && !recognizerOffline(vm.prefs),
                what = "dictate",
                message = R.string.speech_warn_dictate,
            ) {
                if (atEnd) continueWriting()
                withMic(dictate = true)
            }
        }
    }

    fun startRecording() = withMic(dictate = false)

    /**
     * Расшифровка записи. Начинается только по просьбе из меню самой записи: звук уходит
     * чужому движку, и решать, отдавать ли его, — не нам. Сама по себе она не запускается
     * ни при открытии заметки, ни после записи.
     *
     * STT принимает только одну сессию за раз, поэтому две записи подряд идут
     * последовательно. Повторный тап не ставит тот же файл в очередь второй раз.
     */
    fun transcribe(block: Block) {
        if (!fileSttChosen(vm.prefs)) {
            fileEngineNeeded = true
            return
        }
        if (block.file.isBlank() || block.id in transcriptionQueue) return
        // Расшифрованная запись защищённой заметки уходит отдельному приложению распознавания: как и перед
        // диктовкой, сначала предупреждаем. Своя модель слушает на телефоне — ей можно без вопроса.
        files.speechGate(
            vm.prefs,
            foreign = key != null && !recognizerOffline(vm.prefs),
            what = "transcribe",
            message = R.string.speech_warn_transcribe,
        ) {
            // Чужой движок Android пускает к звуку только приложение с доступом к микрофону — даже к звуку из файла
            // (RecognitionService проверяет RECORD_AUDIO у нас). Своей модели микрофон не нужен.
            val needsMic = vm.prefs.recognizer != MODEL &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
            if (!needsMic) {
                transcribeQueued(block)
                return@speechGate
            }
            transcribeAfterMic = block
            disclosure = Disclosure(R.drawable.ic_mic, R.string.mic_needed, R.string.disclose_mic) {
                askMic.launchFor(vm, Manifest.permission.RECORD_AUDIO)
            }
        }
    }

    // Просьбы снаружи — уйти (планшет: выбрали другую заметку) и начать с диктовки (ярлык) — своей функцией: два
    // эффекта прямо здесь раздували бы метод.
    OutsideRequests(
        loaded, converting || files.finishing, outside, vm.trashed(noteId),
        exit = ::goAway,
        onTrashed = {
            if (!deleted) afterFinishing {
                // Последнее набранное доезжает в корзину вместе с заметкой ([NotesVm.put] отметку не снимает).
                flush()
                deleted = true
                onBack()
            }
        },
    ) {
        outside.onStarted()
        startDictation(atEnd = true)
    }

    fun pickFromGallery() {
        pickImage.launchFor(
            vm,
            androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
        )
    }

    fun openCamera() {
        val file = EphemeralFile(context)
        // Снимок в защищённую заметку не проходит через чужое приложение камеры: снимает своя.
        if (key != null) {
            files.inAppShot = file
            return
        }
        // Чужая камера пишет через нашу ссылку прямо в зашифрованный временный файл.
        val uri = VaultProvider.capture(context, file, "shot.jpg")
        files.cameraUri = uri
        files.cameraShot = file
        try {
            takePicture.launchFor(vm, uri)
        } catch (_: ActivityNotFoundException) {
            VaultProvider.revoke(uri)
            files.cameraShot = null
            file.close()
            noCameraApp = true
        }
    }

    val askCamera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) openCamera() else cameraDenied = true
    }

    /**
     * CAMERA объявлена в манифесте, поэтому ACTION_IMAGE_CAPTURE без выданного разрешения не
     * открывает камеру, а роняет приложение SecurityException. Проверяем перед каждым снимком:
     * разрешение могли отозвать в настройках уже после первого раза.
     */
    fun launchCamera() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            openCamera()
            return
        }
        disclosure = Disclosure(R.drawable.ic_photo, R.string.camera_needed, R.string.disclose_camera_photo) {
            askCamera.launchFor(vm, Manifest.permission.CAMERA)
        }
    }

    val current = note
    // Подсказки лежат прямо на фоне заметки; то, что на своих подложках, остаётся цвета темы.
    val faint = current.hintInk(MaterialTheme.colorScheme)
    // Свой фон заметки — под всем экраном, и тогда сам экран прозрачный.
    NoteBackdrop(current, key) {
        TallScreen(
            Modifier.imePadding(),
            least = LEAST_FORM,
            head = { tall ->
                Column(
                    // Меню заметки тянут вниз из-под заголовка — за ручку или за всю полосу.
                    if (tall) Modifier else Modifier.pointerInput(Unit) {
                        var travelled = 0f
                        val threshold = SWIPE_TO_MENU.toPx()
                        detectVerticalDragGestures(
                            onDragStart = { travelled = 0f },
                            onDragEnd = { travelled = 0f },
                            onDragCancel = { travelled = 0f },
                        ) { _, delta ->
                            travelled += delta
                            if (travelled > threshold) {
                                noteMenu = true
                                travelled = 0f
                            }
                        }
                    },
                ) {
                    Row(
                        Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 4.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = { leave() }) {
                            Icon(
                                painterResource(R.drawable.ic_back),
                                contentDescription = stringResource(R.string.back),
                                tint = MaterialTheme.colorScheme.onBackground,
                            )
                        }
                        val titleLabel = stringResource(R.string.note_title_field)
                        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                            if (title.isEmpty()) {
                                Text(
                                    stringResource(R.string.untitled),
                                    fontSize = 18.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = faint,
                                    // Подпись под пустым полем — не отдельная остановка: поле и так названо.
                                    modifier = Modifier.clearAndSetSemantics { },
                                )
                            }
                            @Suppress("DEPRECATION")
                            BasicTextField(
                                value = title,
                                onValueChange = { title = it.replace("\n", "").cut(TITLE_MAX) },
                                singleLine = true,
                                textStyle = TextStyle(
                                    color = MaterialTheme.colorScheme.onBackground,
                                    fontSize = 18.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    textAlign = TextAlign.Center,
                                ),
                                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    // Курсор ушёл в заголовок заметки — строка текста больше не
                                    // «текущая»: иначе «жирный» лёг бы на неё, а не туда, где пишут.
                                    .onFocusChanged { if (it.isFocused) lastFocused = null }
                                    .semantics {
                                        contentDescription = titleLabel
                                        heading()
                                    },
                            )
                        }
                        IconButton(onClick = {
                            // Признак — сразу в строку: сохранение текста его не касается ([NotesVm.put]).
                            current?.let { vm.togglePin(it); note = it.copy(pinned = !it.pinned) }
                        }) {
                            Icon(
                                painterResource(R.drawable.ic_pin),
                                // Закреплена ли — видно только цветом; TalkBack узнаёт это из названия действия.
                                contentDescription = stringResource(if (current?.pinned == true) R.string.unpin else R.string.pin),
                                tint = if (current?.pinned == true) MaterialTheme.colorScheme.primary
                                else faint,
                            )
                        }
                        if (mode != EditMode.VISUAL) IconButton(
                            onClick = { togglePreview() },
                            modifier = Modifier.semantics { selected = mode == EditMode.PREVIEW },
                        ) {
                            Icon(
                                painterResource(R.drawable.ic_eye),
                                contentDescription = stringResource(R.string.mode_preview),
                                tint = if (mode == EditMode.PREVIEW) MaterialTheme.colorScheme.primary
                                else faint,
                            )
                        }
                        // «Сохранить» — только пока есть несохранённое; автосохранение её и гасит.
                        // Место держим всегда: иначе заголовок по центру прыгал бы при наборе.
                        IconButton(
                            onClick = {
                                scope.launch {
                                    persist()
                                    // Сохранённое руками — точка отката: следующая правка отложит
                                    // его в историю.
                                    checkpoint = true
                                }
                            },
                            enabled = dirty,
                            modifier = if (dirty) Modifier else Modifier.alpha(0f).clearAndSetSemantics { },
                        ) {
                            Icon(
                                painterResource(R.drawable.ic_save),
                                contentDescription = stringResource(R.string.save),
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                    // Ручка под заголовком: та же примета, что у нижней шторки, только наоборот.
                    // Нажатие тоже открывает меню — не всем доступен свайп.
                    val menuLabel = stringResource(R.string.menu)
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .clickable(role = Role.Button) { noteMenu = true }
                            .semantics { contentDescription = menuLabel }
                            .padding(top = 2.dp, bottom = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            Modifier
                                .size(width = 36.dp, height = 4.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(MaterialTheme.colorScheme.outlineVariant)
                        )
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            },
            foot = { tall ->
                Column(
                    // Свайп по панели меняет число её рядов: вверх — больше кнопок на виду,
                    // вниз — меньше. Выбор запоминается для всех заметок.
                    Modifier.navigationBarsPadding().then(
                        if (tall) Modifier else Modifier.pointerInput(Unit) {
                            var travelled = 0f
                            val step = SWIPE_TO_ROW.toPx()
                            detectVerticalDragGestures(
                                onDragStart = { travelled = 0f },
                                onDragCancel = { travelled = 0f },
                            ) { _, delta ->
                                travelled += delta
                                if (travelled < -step || travelled > step) {
                                    toolRows = (toolRows + if (travelled < 0) 1 else -1).coerceIn(1, TOOL_ROWS_MAX)
                                    // Сразу: с новым рядом экран мог перестать помещаться, и конца этого жеста не будет.
                                    vm.prefs.toolRows = toolRows
                                    travelled = 0f
                                }
                            }
                        },
                    ),
                ) {
                    if (recording) {
                        // Запись бывает долгой — экран не гасим: погасший уводит приложение в фон и запирает заметку.
                        KeepScreenOn()
                        AudioRecorderBar(
                            vm = vm,
                            key = key,
                            stop = files.finishing,
                            onDone = {
                                recording = false
                                keep(it, key)
                            },
                            onStuck = ::stay,
                            onCancel = { recording = false },
                        )
                    }
                    if (dictating) {
                        // Крестик не выключает диктовку мгновенно: своя модель дочитывает последнюю
                        // фразу уже после того, как микрофон закрыт, а непотоковая только там и
                        // разбирает надиктованное. Полоска висит, пока движок не договорит, —
                        // иначе последняя фраза не доехала бы до заметки.
                        var stopping by remember { mutableStateOf(false) }
                        // Разобранное уходит в заметку сразу, куском за куском, и ровно туда, где
                        // стоит курсор: из меню заметки его перед началом поставили в конец,
                        // из меню курсора — оставили там, куда ткнул человек.
                        LaunchedEffect(Unit) {
                            if (!dictation.begin { piece -> insertPlain(piece) }) {
                                dictating = false
                                noRecognizer = true
                            }
                        }
                        LaunchedEffect(stopping, dictation.finishing) {
                            if (stopping && !dictation.finishing) dictating = false
                        }
                        // Движок сорвался сам — полоску убираем и говорим об этом. Иначе она так и
                        // висит, обещая слушать, хотя слушать уже некому. Терять при этом нечего:
                        // всё разобранное до сбоя уже лежит в заметке.
                        LaunchedEffect(dictation.failed) {
                            if (dictation.failed != null) {
                                dictation.stop()
                                dictating = false
                                noRecognizer = true
                            }
                        }
                        // Диктовка бывает долгой — экран не гасим.
                        KeepScreenOn()
                        // Микрофон не слушает того, кто ушёл из приложения.
                        OnBackground { dictation.stop(); stopping = true }
                        LaunchedEffect(files.finishing) {
                            if (files.finishing) {
                                dictation.stop()
                                stopping = true
                            }
                        }
                        DictationBar(
                            hearing = dictation.hearing,
                            finishing = stopping,
                            level = dictation.level,
                            onStop = { dictation.stop(); stopping = true },
                        )
                    }
                    ToolRowsHandle(toolRows) {
                        toolRows = it
                        vm.prefs.toolRows = it
                    }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surface)
                            .padding(horizontal = 8.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (mode != EditMode.PREVIEW) ToolGrid(
                            rows = toolRows,
                            modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()).animateContentSize(),
                        ) {
                            val visual = mode == EditMode.VISUAL
                            val focused = blocks.getOrNull(focusedIndex())
                            val activeType = focused?.type
                            val activeAlign = focused?.align
                            // Порядок здесь — порядок под пальцем: сначала оформление букв, потом
                            // оформление строки, потом вложения, и в самом конце — отступы.
                            // Цвет букв — первым. В разметке его нет: Markdown цветов не знает.
                            if (visual) {
                                ToolSwatch(
                                    inkRgb(styles)?.let { Color(it or 0xFF000000.toInt()) } ?: MaterialTheme.colorScheme.onSurface,
                                    stringResource(R.string.text_colour),
                                ) { inkPick = lastFocused?.let { it.selectionStart to it.selectionEnd } ?: (0 to 0) }
                            }
                            ToolIcon(R.drawable.ic_heading, R.string.heading, (activeType == BlockType.HEAD).takeIf { visual }) {
                                if (visual) applyType(BlockType.HEAD) else mdLine("## ")
                            }
                            ToolText("B", stringResource(R.string.bold), (styles and BOLD != 0L).takeIf { visual }, FontWeight.Bold) {
                                if (visual) {
                                    lastFocused?.toggleStyle(BOLD)
                                    refocus()
                                } else {
                                    mdMark("**")
                                }
                            }
                            ToolText(
                                "I",
                                stringResource(R.string.italic),
                                (styles and ITALIC != 0L).takeIf { visual },
                                FontWeight.Normal,
                                italic = true,
                            ) {
                                if (visual) {
                                    lastFocused?.toggleStyle(ITALIC)
                                    refocus()
                                } else {
                                    mdMark("*")
                                }
                            }
                            ToolText(
                                "U",
                                stringResource(R.string.underline),
                                (styles and UNDERLINE != 0L).takeIf { visual },
                                FontWeight.Normal,
                                decoration = TextDecoration.Underline,
                            ) {
                                // Своего знака у подчёркивания в Markdown нет, но тег есть —
                                // им его и пишут, и наш ввоз его понимает.
                                if (visual) {
                                    lastFocused?.toggleStyle(UNDERLINE)
                                    refocus()
                                } else {
                                    mdMark("<u>", "</u>")
                                }
                            }
                            ToolText(
                                "S",
                                stringResource(R.string.strikethrough),
                                (styles and STRIKE != 0L).takeIf { visual },
                                FontWeight.Normal,
                                decoration = TextDecoration.LineThrough,
                            ) {
                                if (visual) {
                                    lastFocused?.toggleStyle(STRIKE)
                                    refocus()
                                } else {
                                    mdMark("~~")
                                }
                            }
                            ToolIcon(R.drawable.ic_highlight, R.string.highlight_text, (styles and HIGHLIGHT != 0L).takeIf { visual }) {
                                if (visual) {
                                    lastFocused?.toggleStyle(HIGHLIGHT)
                                    refocus()
                                } else {
                                    mdMark("==")
                                }
                            }
                            // Индексы живут только в разметке: в блочном редакторе пометки для них
                            // нет, а приезжают они из неё уже готовыми надстрочными знаками.
                            if (!visual) {
                                ToolText("x²", stringResource(R.string.superscript), null, FontWeight.Normal) {
                                    mdMark("^")
                                }
                                ToolText("x₂", stringResource(R.string.subscript), null, FontWeight.Normal) {
                                    mdMark("~")
                                }
                            }
                            // Выравнивание стоит рядом с «жирным»: это оформление текста, а не блок.
                            // В разметке его нет вовсе — Markdown выравнивания не знает.
                            if (visual) {
                                ToolIcon(R.drawable.ic_align_left, R.string.align_start, activeAlign == Align.START) {
                                    applyAlign(Align.START)
                                }
                                ToolIcon(R.drawable.ic_align_center, R.string.align_center, activeAlign == Align.CENTER) {
                                    applyAlign(Align.CENTER)
                                }
                                ToolIcon(R.drawable.ic_align_right, R.string.align_end, activeAlign == Align.END) {
                                    applyAlign(Align.END)
                                }
                            }
                            ToolIcon(R.drawable.ic_bullets, R.string.bullet_list, (activeType == BlockType.BULLET).takeIf { visual }) {
                                if (visual) applyType(BlockType.BULLET) else mdLine("- ")
                            }
                            ToolIcon(R.drawable.ic_numbers, R.string.numbered_list, (activeType == BlockType.NUMBER).takeIf { visual }) {
                                if (visual) applyType(BlockType.NUMBER) else mdLine("1. ")
                            }
                            ToolIcon(R.drawable.ic_code, R.string.block_code, null) {
                                // В тексте код — отдельный блок, в разметке — обратные кавычки:
                                // ограда на три строки посреди абзаца мешала бы больше, чем помогала.
                                if (visual) insertBlock(Block(type = BlockType.CODE)) else mdMark("`")
                            }
                            ToolIcon(R.drawable.ic_quote, R.string.block_quote, (activeType == BlockType.QUOTE).takeIf { visual }) {
                                if (visual) applyType(BlockType.QUOTE) else mdLine("> ")
                            }
                            ToolIcon(R.drawable.ic_checklist, R.string.checklist, (activeType == BlockType.CHECK).takeIf { visual }) {
                                if (visual) applyType(BlockType.CHECK) else mdLine("- [ ] ")
                            }
                            ToolIcon(R.drawable.ic_table, R.string.block_table, null) {
                                if (visual) insertBlock(Block(type = BlockType.TABLE, rows = newTableRows()))
                                else mdBlock(markdownTable())
                            }
                            // Вложения одинаковы в обоих режимах: файл ложится в заметку, а в текст
                            // разметки уходит строкой `media/…`, по которой блок и находится обратно.
                            // Это действия, а не переключатели: «выбрано» у них — только пока идёт запись или поиск места.
                            ToolIcon(R.drawable.ic_mic, R.string.add_audio, recording.takeIf { it }) { startRecording() }
                            ToolIcon(R.drawable.ic_location, R.string.add_location, locating.takeIf { it }) { addLocation() }
                            // Рисование — своей кнопкой перед фото, а не пунктом в его меню:
                            // рисуют не «вместо снимка», и прятать это на второй уровень незачем.
                            ToolIcon(R.drawable.ic_draw, R.string.draw, (drawing != null).takeIf { it }) {
                                drawingOf = null
                                drawing = Sketch()
                            }
                            Box {
                                ToolIcon(R.drawable.ic_photo, R.string.add_photo, null) { photoMenu = true }
                                ActionMenu(
                                    photoMenu,
                                    { photoMenu = false },
                                    listOf(
                                        MenuAction(R.drawable.ic_photo, stringResource(R.string.gallery), onClick = ::pickFromGallery),
                                        MenuAction(R.drawable.ic_camera, stringResource(R.string.take_photo), onClick = ::launchCamera),
                                        MenuAction(R.drawable.ic_attach, stringResource(R.string.attach_file)) {
                                            pickFile.launchFor(vm, arrayOf("*/*"))
                                        },
                                    ),
                                )
                            }
                            ToolIcon(R.drawable.ic_link, R.string.insert_link, null) { linkPicker = true }
                            // Строки разметки переставляют правкой самого текста — кнопкам там
                            // нечего двигать: блок и строка в этом режиме уже не одно и то же.
                            if (visual) {
                                ToolIcon(R.drawable.ic_move_up, R.string.move_up, null) { moveFocused(down = false) }
                                ToolIcon(R.drawable.ic_move_down, R.string.move_down, null) { moveFocused(down = true) }
                            }
                            ToolIcon(R.drawable.ic_indent, R.string.indent, null) {
                                if (visual) shiftIndent(deeper = true)
                                else applyMd(mdIndent(markdown.value.text, markdown.value.selection.min, deeper = true))
                            }
                            ToolIcon(R.drawable.ic_outdent, R.string.outdent, null) {
                                if (visual) shiftIndent(deeper = false)
                                else applyMd(mdIndent(markdown.value.text, markdown.value.selection.min, deeper = false))
                            }
                        } else {
                            Box(Modifier.weight(1f))
                        }
                        // Уголок стоит справа и не уезжает вместе с прокруткой тулбара: панель
                        // нужна во всех режимах, в том числе когда тулбара нет вовсе. Открывает он
                        // панель заметки — метку, связи и режим показа; список действий тянут
                        // сверху, из-под заголовка.
                        IconButton(onClick = { infoPanel = !infoPanel }, modifier = Modifier.size(TOUCH_TARGET)) {
                            Icon(
                                painterResource(R.drawable.ic_chevron_up),
                                // «Ещё», а не «Меню»: меню у заметки уже есть — ручка под заголовком.
                                contentDescription = stringResource(if (infoPanel) R.string.hide else R.string.more),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                // Панель открыта — уголок смотрит вниз: тем же движением её и убирают.
                                modifier = if (infoPanel) Modifier.rotate(180f) else Modifier,
                            )
                        }
                    }
                }
            },
        ) {
            Column(
                Modifier
                    .fillMaxSize()
                    .onGloballyPositioned { editorBox = it }
                    // Тап ниже текста продолжает набор. Напротив строки — не трогаем ничего:
                    // там человек метил в саму строку, в её маркер или в поля страницы, и уносить
                    // курсор в конец заметки было бы наглостью.
                    .pointerInput(mode) {
                        detectTapGestures { at ->
                            val box = editorBox
                            val bottom = emptyZoneTop
                            if (box == null || bottom == null || box.localToWindow(at).y >= bottom) {
                                continueWriting()
                            }
                        }
                    }
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp),
            ) {
                // Дата, замок и метки — одна строка сведений о заметке, и TalkBack читает её разом.
                Row(
                    Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 6.dp).semantics(mergeDescendants = true) { },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        if (draftHint || unsaved) stringResource(R.string.draft_saved)
                        else (current?.updatedAt ?: System.currentTimeMillis()).asNoteDate(context),
                        fontSize = 13.sp,
                        color = faint,
                        modifier = Modifier.weight(1f),
                    )
                    if (key != null) {
                        Icon(
                            painterResource(R.drawable.ic_lock),
                            // Замок — единственная примета защищённой заметки на экране.
                            contentDescription = stringResource(R.string.protected_note),
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                    }
                    current?.tags.orEmpty().forEach { tag ->
                        // Краска метки рассчитана на цвет темы, а не на фон заметки.
                        TagChip(tag, Modifier.background(MaterialTheme.colorScheme.background, RoundedCornerShape(8.dp)))
                        Spacer(Modifier.width(6.dp))
                    }
                }

                val textColor = MaterialTheme.colorScheme.onBackground
                val hintColor = faint.toArgb()

                when (mode) {
                    EditMode.MARKDOWN -> {
                        val shown = markdown.value
                        MarkdownEditor(shown, markdownFocus, faint) { markdown.type(it, shown) }
                        // В разметке вложение — строчка `media/…`, и по ней не видно ни фото,
                        // ни записи. Показываем их списком под текстом, иначе в этом режиме
                        // заметка выглядит так, будто вложений в ней и не было.
                        val attachments = blocks.filter { it.type in ATTACHMENT_BLOCKS }
                        if (attachments.isNotEmpty()) {
                            HorizontalDivider(
                                Modifier.padding(top = 18.dp),
                                color = MaterialTheme.colorScheme.outlineVariant,
                            )
                            Text(
                                stringResource(R.string.attachments),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = faint,
                                modifier = Modifier.padding(top = 12.dp, bottom = 4.dp).headingText(),
                            )
                            val shown = visibleCount(attachments, pages) { it }
                            attachments.take(shown).forEach { block ->
                                key(block.id) {
                                    when (block.type) {
                                        BlockType.IMAGE -> ImageBlockView(
                                            block = block,
                                            key = key,
                                            ocr = ocr.of(block),
                                            onDelete = { deleteBlock = block },
                                        )
                                        BlockType.AUDIO -> AudioBlockView(
                                            block = block,
                                            key = key,
                                            transcribing = block.id in transcriptionQueue,
                                            transcriptionFailed = block.id in failedTranscriptions,
                                            onTranscribe = { transcribe(block) },
                                            onDelete = { deleteBlock = block },
                                        )
                                        BlockType.FILE -> FileBlockView(block, key, ocr.of(block).takeIf { ocrReadable(block) }) { deleteBlock = block }
                                        else -> LocationBlockView(
                                            block = block,
                                            onDelete = { deleteBlock = block },
                                            onNoMapApp = { noMapApp = true },
                                        )
                                    }
                                }
                            }
                            ShowMore(shown, attachments.size) { pages++ }
                        }
                    }
                    EditMode.PREVIEW -> MarkdownPreview(blocks, key, faded = faint)
                    EditMode.VISUAL -> Unit
                }

                // Подряд идущая проза рисуется одним полем: границы прогонов считает textRuns,
                // и внутри прогона абзацы разделены переводом строки, а не отдельными вьюхами.
                val runs = if (mode == EditMode.VISUAL) textRuns(blocks) else emptyList()
                val shownRuns = visibleCount(runs, pages) { blocks[it.first] }
                runs.take(shownRuns).forEach { range ->
                    val index = range.first
                    val block = blocks[index]
                    // Строки, из которых собрано поле: с ними же его текст и вернётся обратно.
                    val runIds = range.map { blocks[it].id }
                    key(block.id) {
                        when (block.type) {
                            BlockType.IMAGE -> ImageBlockView(
                                block = block,
                                key = key,
                                // Дорисовать можно только то, что рисовали здесь: у снимка штрихов нет.
                                onEdit = block.sketch?.let { sketch ->
                                    { drawingOf = block.id; drawing = sketch }
                                },
                                ocr = ocr.of(block),
                                onDelete = { deleteBlock = block },
                            )
                            BlockType.AUDIO -> AudioBlockView(
                                block = block,
                                key = key,
                                transcribing = block.id in transcriptionQueue,
                                transcriptionFailed = block.id in failedTranscriptions,
                                onTranscribe = { transcribe(block) },
                                onDelete = { deleteBlock = block },
                            )
                            BlockType.FILE -> FileBlockView(block, key, ocr.of(block).takeIf { ocrReadable(block) }) { deleteBlock = block }

                            BlockType.CODE -> CodeBlockView(
                                block = block,
                                onChange = { changed ->
                                    val at = blocks.indexOfFirst { it.id == block.id }
                                    if (at >= 0) blocks[at] = changed
                                },
                                onDelete = { deleteBlock = block },
                            )

                            BlockType.TABLE -> TableBlockView(
                                block = block,
                                onChange = { changed ->
                                    val at = blocks.indexOfFirst { it.id == block.id }
                                    if (at >= 0) {
                                        blocks[at] = changed
                                        // Выросшая таблица — на виду, а не под «Ещё».
                                        reveal(at)
                                    }
                                },
                                onDelete = { deleteBlock = block },
                            )

                            BlockType.LOCATION -> LocationBlockView(
                                block = block,
                                onDelete = { deleteBlock = block },
                                onNoMapApp = { noMapApp = true },
                            )
                            else -> Row(
                                Modifier.fillMaxWidth().padding(vertical = 1.dp),
                                verticalAlignment = if (block.type == BlockType.CHECK) {
                                    Alignment.CenterVertically
                                } else {
                                    Alignment.Top
                                },
                            ) {
                                when (block.type) {
                                    BlockType.BULLET -> Marker("•", textColor)
                                    BlockType.NUMBER -> Marker("${numberOf(blocks, index)}.", textColor)
                                    BlockType.QUOTE -> Marker("│", MaterialTheme.colorScheme.primary)
                                    BlockType.CHECK -> CheckBox(block.done, block.html) { done ->
                                        val at = blocks.indexOfFirst { it.id == block.id }
                                        if (at >= 0) blocks[at] = blocks[at].copy(done = done)
                                    }
                                    else -> Unit
                                }
                                RichEditor(
                                    block = block,
                                    paragraphs = range.map { blocks[it].html },
                                    hint = if (index == 0 && blocks.size == 1) stringResource(R.string.write_placeholder) else "",
                                    style = TextStyle(
                                        color = if (block.done) faint else textColor,
                                        fontSize = if (block.type == BlockType.HEAD) 19.sp else 16.sp,
                                        fontWeight = if (block.type == BlockType.HEAD) FontWeight.Bold else FontWeight.Normal,
                                    ),
                                    hintColor = hintColor,
                                    modifier = Modifier.weight(1f),
                                    // Прогон ищется заново по id первого блока: между кадром и
                                    // приходом текста список успевает сдвинуться склейкой или
                                    // вложением, и запись по старому индексу ушла бы в чужую строку.
                                    onParagraphs = { htmls -> applyRun(block.id, runIds, htmls) },
                                    onCaretParagraph = { paragraph ->
                                        val from = blocks.indexOfFirst { it.id == block.id }
                                        if (from >= 0) {
                                            focusedId = blocks.getOrNull(from + paragraph)?.id ?: block.id
                                        }
                                    },
                                    onSplit = { pieces ->
                                        val at = blocks.indexOfFirst { it.id == block.id }
                                        if (at >= 0 && pieces.isNotEmpty()) {
                                            val split = splitBlock(blocks[at], pieces)
                                            blocks[at] = split.first()
                                            blocks.addAll(at + 1, split.drop(1))
                                            focusRequest = split[1].id to 0
                                        }
                                    },
                                    onBackspace = {
                                        val at = blocks.indexOfFirst { it.id == block.id }
                                        if (at >= 0) applyBackspace(at)
                                    },
                                    onFocus = { view ->
                                        lastFocused = view
                                        val from = blocks.indexOfFirst { it.id == block.id }
                                        if (from >= 0) {
                                            val paragraph = view.paragraphAt(view.selectionStart)
                                            focusedId = blocks.getOrNull(from + paragraph)?.id ?: block.id
                                        }
                                        styles = view.styles
                                    },
                                    onStyleState = { styles = it },
                                    onHeading = { applyType(BlockType.HEAD) },
                                    onAlign = { applyAlign(it) },
                                    onHighlightColor = { highlightPick = it },
                                    // Курсор уже там, где ткнул человек, — двигать его не надо.
                                    onDictate = { startDictation(atEnd = false) },
                                    onLinkTap = { linkTarget = it },
                                    // На поле прогона показывают все его строки: по любому id
                                    // экран должен находить то самое поле — и для курсора, и для
                                    // склейки, и для вставки.
                                    // Никаких чтений списка внутри update: AndroidView следит за
                                    // ними и перезапускает update на каждую букву, переписывая поле
                                    // абзацами прошлого кадра. Идентификаторы посчитаны в композиции.
                                    bind = { view -> runIds.forEach { views[it] = view } },
                                    unbind = { gone ->
                                        views.entries.removeAll { it.value === gone }
                                        if (lastFocused === gone) lastFocused = null
                                    },
                                )
                            }
                        }
                    }
                }

                ShowMore(shownRuns, runs.size) { pages++ }

                // Похожие заметки. Ни модели, ни сети: BM25 по тексту, как в обычном поиске.
                if (mode == EditMode.VISUAL && similar.isNotEmpty()) {
                    Column(Modifier.fillMaxWidth().padding(top = 20.dp)) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Text(
                            stringResource(R.string.similar_notes),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = faint,
                            modifier = Modifier.padding(top = 12.dp, bottom = 4.dp).headingText(),
                        )
                        val linkInk = LocalNoteInk.current(MaterialTheme.colorScheme.primary)
                        similar.forEach { hit ->
                            Text(
                                hit.note.title.take(TITLE_MAX).ifBlank { stringResource(R.string.untitled) },
                                fontSize = 14.sp,
                                maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                color = linkInk,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .minimumInteractiveComponentSize()
                                    .clickable(role = Role.Button) { onOpenNote(hit.note.id) }
                                    .padding(vertical = 8.dp),
                            )
                        }
                        // Метку предлагаем только если её нет и среди похожих она встречается не раз.
                        val suggested = remember(similar, current?.tag) {
                            current?.let { com.pwnall.note.suggestTag(it, similar) }.orEmpty()
                        }
                        if (suggested.isNotBlank()) {
                            TextButton(onClick = {
                                note = current?.let { it.copy(tag = (it.tags + suggested).toTagField()) }
                                scope.launch { persist() }
                            }) {
                                Text(stringResource(R.string.suggest_tag, suggested), fontSize = 13.sp, color = linkInk)
                            }
                        }
                    }
                }

                // Пустая зона под текстом. Тап по ней ловит и фон всего экрана, но отдельная
                // цель нужна проводнику по экрану: у фона своей подписи нет.
                val continueWriting = stringResource(R.string.continue_writing)
                if (mode != EditMode.PREVIEW) Box(
                    Modifier
                        .fillMaxWidth()
                        .height(180.dp)
                        .onGloballyPositioned { emptyZoneTop = it.positionInWindow().y }
                        .semantics { contentDescription = continueWriting }
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClickLabel = continueWriting,
                            role = Role.Button,
                        ) { continueWriting() }
                )
            }
        }
        // Пока заметка и её файлы переходят под другой ключ, править её нельзя: правка посреди
        // перекладки легла бы под старый ключ. Большие вложения перешифровываются секунды.
        if (converting || files.finishing) Box(
            Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.32f))
                .pointerInput(Unit) {
                    awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } }
                },
            contentAlignment = Alignment.Center,
        ) { CircularProgressIndicator() }
        // Поверх всего экрана: своя камера защищённой заметки и окна, добавленные позже.
        EditorExtras(files, outside.onStay, onBack) { shot, saved -> adoptShot(saved, shot, null) }
    }

    // Меню заметки — шторкой сверху, из-под заголовка: снизу панель тянут за другим,
    // там прибавляют ряды инструментов.
    if (noteMenu) TopSheet(onDismiss = { noteMenu = false }) {
        Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
            // Это меню действий, и только их: чем смотреть на заметку и что у неё за метка,
            // спрашивают у панели на уголке, а не здесь.
            SheetItem(
                icon = R.drawable.ic_lock,
                text = stringResource(if (key != null) R.string.unprotect_note else R.string.protect_note),
            ) {
                noteMenu = false
                if (key != null) unprotectDialog = true else protectDialog = true
            }
            SheetItem(
                icon = R.drawable.ic_volume,
                text = stringResource(if (speaker.speaking) R.string.stop_reading else R.string.read_aloud),
            ) {
                noteMenu = false
                when {
                    speaker.speaking -> speaker.stop()
                    // Синтез речи — всегда чужое приложение, и где он работает, нам не проверить.
                    speaker.state == VoiceState.READY ->
                        files.speechGate(vm.prefs, key != null, "read", R.string.speech_warn_read) { readDialog = true }
                    else -> noVoice = true
                }
            }
            SheetItem(
                icon = R.drawable.ic_clock,
                text = if (current?.remindAt.orZero() > 0) {
                    stringResource(R.string.remind_at, current?.remindAt.orZero().asListDate())
                } else {
                    stringResource(R.string.remind)
                },
            ) {
                noteMenu = false
                // Точный будильник нужен, только если пространство напоминает при закрытом приложении: иначе
                // напоминает само, пока открыто. Отказ — напоминание всё равно ставится, неточным.
                val askExact = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && vm.prefs.backgroundReminders &&
                        !Remind.exact(context)
                    ) {
                        disclosure = Disclosure(
                            R.drawable.ic_clock, R.string.remind_exact, R.string.disclose_exact_alarm,
                            skip = { remindDate = true },
                        ) {
                            runCatching { context.startActivity(Remind.exactSettings(context)) }
                            remindDate = true
                        }
                    } else {
                        remindDate = true
                    }
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                    PackageManager.PERMISSION_GRANTED
                ) {
                    // Отказ от уведомлений не отменяет само напоминание — дату всё равно выбираем.
                    disclosure = Disclosure(
                        R.drawable.ic_clock, R.string.remind, R.string.disclose_notify,
                        skip = askExact,
                    ) {
                        askNotify.launchFor(vm, Manifest.permission.POST_NOTIFICATIONS)
                        askExact()
                    }
                } else {
                    askExact()
                }
            }
            val placed = (current?.placeRadius ?: 0f) > 0f
            SheetItem(
                icon = R.drawable.ic_location,
                text = stringResource(if (placed) R.string.remind_place_off else R.string.remind_place),
            ) {
                noteMenu = false
                val target = current ?: return@SheetItem
                if (target.placeRadius > 0f) {
                    // Убрать — значит забыть и само место: координаты больше ни к чему.
                    note = target.withoutPlace()
                    offMain { Place.cancel(context, target.id) }
                    scope.launch { persist() }
                    return@SheetItem
                }
                when {
                    // Геозона берётся из блока-геометки: своего выбора точки
                    // у нас нет и быть не может — карт в приложении нет.
                    blocks.none { it.type == BlockType.LOCATION } -> noPlaceBlock = true
                    // Спрашиваем: слежение за местом включается не мимоходом из списка действий.
                    else -> placeConfirm = true
                }
            }
            SheetItem(
                icon = R.drawable.ic_export,
                text = stringResource(R.string.export_note),
                // Названия форматов не переводятся ни на один язык.
                hint = "Markdown · PDF",
            ) {
                noteMenu = false
                exportFormat = true
            }
            SheetItem(
                icon = R.drawable.ic_share,
                text = stringResource(R.string.share_note),
                hint = stringResource(R.string.share_note_hint),
            ) {
                noteMenu = false
                // Наружу уходит только текст: путь к нашему вложению
                // за пределами приложения ничего не значит.
                val text = noteToShareText(current?.copy(title = title) ?: return@SheetItem, blocks.toList())
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, text)
                    if (title.isNotBlank()) putExtra(Intent.EXTRA_SUBJECT, title)
                }
                // Без awaitingResult: ответа в заметку отсюда нет, а уход к чужому приложению её запирает.
                runCatching { context.startActivity(Intent.createChooser(send, shareLabel)) }
            }
            SheetItem(
                icon = R.drawable.ic_history,
                text = stringResource(R.string.history),
                hint = stringResource(R.string.history_hint),
            ) {
                noteMenu = false
                scope.launch {
                    history = vm.history(noteId)
                    historyDialog = true
                }
            }
            SheetItem(icon = R.drawable.ic_mic, text = stringResource(R.string.dictate)) {
                noteMenu = false
                startDictation(atEnd = true)
            }
            SheetItem(
                icon = R.drawable.ic_spellcheck,
                text = stringResource(R.string.check_text),
                hint = stringResource(R.string.check_text_hint),
            ) {
                noteMenu = false
                // Модель могли стереть и из другого пространства. Целы ли её файлы, проверит само окно, уже не на
                // главном потоке.
                if (grammarName(context, vm.prefs).isNullOrEmpty()) noGrammar = true else checking = true
            }
            SheetItem(icon = R.drawable.ic_photo, text = stringResource(R.string.background)) {
                noteMenu = false
                backgroundDialog = true
            }
            SheetItem(
                icon = R.drawable.ic_trash,
                text = stringResource(R.string.delete),
                danger = true,
            ) {
                noteMenu = false
                deleteDialog = true
            }
        }
    }

    if (backgroundDialog) current?.let { shown ->
        BackgroundDialog(
            note = shown,
            onChange = { note = it },
            onPhoto = {
                pickBackground.launchFor(
                    vm,
                    androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                )
            },
            onDismiss = { backgroundDialog = false },
        )
    }

    // Панель заметки на уголке: метка, связи и режим показа. Здесь то, что про саму заметку,
    // — действия над ней лежат в меню на свайпе и мешаться тут не должны.
    LaunchedEffect(infoPanel, savedSnapshot) {
        // Порядок тот же, что на главном экране: с его фильтрами, сортировкой и скрытыми.
        if (infoPanel) listed = vm.visible(vm.notes.value)
    }

    if (infoPanel) AppSheet(onDismissRequest = { infoPanel = false }) {
        val untitled = stringResource(R.string.untitled)
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            PanelCard(
                title = stringResource(R.string.label),
                action = {
                    IconButton(
                        onClick = { infoPanel = false; tagDialog = true },
                        modifier = Modifier.size(TOUCH_TARGET),
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_add),
                            contentDescription = stringResource(R.string.label_menu),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                },
            ) {
                val tags = current?.tags.orEmpty()
                if (tags.isEmpty()) {
                    Text(
                        stringResource(R.string.label_hint),
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    FlowRow(
                        Modifier
                            .minimumInteractiveComponentSize()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(role = Role.Button) { infoPanel = false; tagDialog = true },
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) { tags.forEach { TagChip(it) } }
                }
            }

            PanelCard(title = stringResource(R.string.linked_notes), action = {}) {
                // Связи проставляют руками: это пометка «глава 1 идёт перед главой 2», а не
                // соседство по списку и не похожесть текста. По умолчанию тут пусто.
                fun titleOf(id: String): String? = id.takeIf { it.isNotBlank() }?.let { target ->
                    (listed.firstOrNull { it.id == target }?.title
                        ?: allTitles.firstOrNull { it.id == target }?.title)?.take(TITLE_MAX)?.ifBlank { untitled }
                }
                LinkRow(
                    title = stringResource(R.string.previous_note),
                    hint = titleOf(current?.prevId.orEmpty()) ?: stringResource(R.string.no_link),
                    incoming = true,
                    onOpen = current?.prevId?.takeIf { titleOf(it) != null }?.let { target ->
                        { infoPanel = false; onOpenNote(target) }
                    },
                ) {
                    infoPanel = false
                    pickFor = LinkSlot.PREV
                }
                LinkRow(
                    title = stringResource(R.string.next_note),
                    hint = titleOf(current?.nextId.orEmpty()) ?: stringResource(R.string.no_link),
                    incoming = false,
                    onOpen = current?.nextId?.takeIf { titleOf(it) != null }?.let { target ->
                        { infoPanel = false; onOpenNote(target) }
                    },
                ) {
                    infoPanel = false
                    pickFor = LinkSlot.NEXT
                }
            }

            PanelCard(
                title = stringResource(R.string.display_settings),
                action = {
                    ModeSwitch(mode) {
                        infoPanel = false
                        switchMode()
                    }
                    IconButton(onClick = { infoPanel = false }, modifier = Modifier.size(TOUCH_TARGET)) {
                        Icon(
                            painterResource(R.drawable.ic_chevron_up),
                            contentDescription = stringResource(R.string.hide),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.rotate(180f),
                        )
                    }
                },
            ) {}
        }
    }

    // Выбор заметки для связи: список тот же, что на главном экране.
    val picking = pickFor
    if (picking != null) {
        AppDialog(
            onDismissRequest = { pickFor = null },
            title = { Text(stringResource(R.string.choose_note)) },
            text = {
                val others = listed.filter { it.id != noteId }
                if (others.isEmpty()) {
                    Text(stringResource(R.string.empty_search))
                } else {
                    Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                        others.forEach { other ->
                            Text(
                                other.title.take(TITLE_MAX).ifBlank { stringResource(R.string.untitled) },
                                fontSize = 15.sp,
                                maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .minimumInteractiveComponentSize()
                                    .clickable(role = Role.Button) { pickCandidate = other }
                                    .padding(vertical = 10.dp),
                            )
                        }
                    }
                }
            },
            confirmButton = {
                Row {
                    // Связь снимают там же, где ставят: иначе выбранное не отменить.
                    val chosen = if (picking == LinkSlot.PREV) current?.prevId else current?.nextId
                    if (!chosen.isNullOrBlank()) {
                        TextButton(onClick = {
                            note = current?.let {
                                if (picking == LinkSlot.PREV) it.copy(prevId = "") else it.copy(nextId = "")
                            }
                            pickFor = null
                            scope.launch { persist() }
                        }) { Text(stringResource(R.string.clear)) }
                    }
                    TextButton(onClick = { pickFor = null }) { Text(stringResource(R.string.cancel)) }
                }
            },
        )
    }

    // «Выбрать эту?» — промах по списку не должен молча переписывать связь.
    val candidate = pickCandidate
    if (candidate != null && picking != null) {
        AppDialog(
            onDismissRequest = { pickCandidate = null },
            title = { Text(stringResource(R.string.choose_this_q)) },
            text = { Text(candidate.title.take(TITLE_MAX).ifBlank { stringResource(R.string.untitled) }) },
            confirmButton = {
                TextButton(onClick = {
                    note = current?.let {
                        if (picking == LinkSlot.PREV) it.copy(prevId = candidate.id)
                        else it.copy(nextId = candidate.id)
                    }
                    pickCandidate = null
                    pickFor = null
                    scope.launch { persist() }
                }) { Text(stringResource(R.string.yes)) }
            },
            // «Нет» возвращает к списку: человек продолжает выбирать, а не начинает заново.
            dismissButton = {
                TextButton(onClick = { pickCandidate = null }) { Text(stringResource(R.string.no)) }
            },
        )
    }

    // Разметка не хранит выравнивание и своих цветов: говорим об этом до переключения, а не после.
    if (modeLosses.isNotEmpty()) {
        AppDialog(
            onDismissRequest = { modeLosses = emptyList() },
            text = { Text(modeLosses.map { stringResource(it) }.joinToString("\n\n")) },
            confirmButton = {
                TextButton(onClick = {
                    modeLosses = emptyList()
                    setMode(EditMode.MARKDOWN)
                }) { Text(stringResource(R.string.mode_markdown)) }
            },
            dismissButton = {
                TextButton(onClick = { modeLosses = emptyList() }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }

    inkPick?.let { (from, to) ->
        fun paint(rgb: Int?) {
            lastFocused?.run {
                setSelection(from.coerceAtMost(length()), to.coerceAtMost(length()))
                recolorInk(rgb)
            }
            inkPick = null
            refocus()
        }
        ColourPicker(
            initial = inkRgb(styles)?.let { Color(it or 0xFF000000.toInt()) } ?: MaterialTheme.colorScheme.onSurface,
            title = stringResource(R.string.text_colour),
            allowTransparent = false,
            opaque = true,
            onPick = { chosen -> paint(chosen?.let { it.toArgb() and 0xFFFFFF }) },
            onReset = { paint(null) },
            onDismiss = { inkPick = null },
        )
    }

    highlightPick?.let { rgb ->
        ColourPicker(
            initial = Color(rgb or 0xFF000000.toInt()),
            title = stringResource(R.string.highlight_colour),
            allowTransparent = false,
            opaque = true,
            onPick = { chosen ->
                chosen?.let { lastFocused?.recolorHighlight(it.toArgb() and 0xFFFFFF) }
                highlightPick = null
            },
            onDismiss = { highlightPick = null },
        )
    }

    if (tagDialog) {
        // Меток у заметки сколько угодно: набранная добавляется в список, а не заменяет его.
        val chosen = remember { mutableStateListOf<String>().apply { addAll(current?.tags.orEmpty()) } }
        var value by remember { mutableStateOf("") }
        fun addTyped() {
            val added = value.toTagList()
            value = ""
            added.forEach { if (chosen.none { taken -> taken.equals(it, ignoreCase = true) }) chosen += it }
        }
        AppDialog(
            onDismissRequest = { tagDialog = false },
            title = { Text(stringResource(R.string.label)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (chosen.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        chosen.toList().forEach { tag ->
                            Row(
                                Modifier
                                    .minimumInteractiveComponentSize()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable(role = Role.Button) { chosen.remove(tag) },
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                TagChip(tag)
                                Icon(
                                    painterResource(R.drawable.ic_close),
                                    contentDescription = stringResource(R.string.delete),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(14.dp),
                                )
                            }
                        }
                    }
                    OutlinedTextField(
                        value = value,
                        onValueChange = { typed ->
                            // Запятая — знак «метка кончилась»: так список набирается подряд.
                            if (typed.endsWith(',')) {
                                value = typed.dropLast(1)
                                addTyped()
                            } else {
                                value = typed.cut(20)
                            }
                        },
                        singleLine = true,
                        placeholder = { Text(stringResource(R.string.label_hint), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        trailingIcon = {
                            IconButton(onClick = { addTyped() }, enabled = value.isNotBlank()) {
                                Icon(
                                    painterResource(R.drawable.ic_add),
                                    contentDescription = stringResource(R.string.label_menu),
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            }
                        },
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    addTyped()
                    note = current?.copy(tag = chosen.toList().toTagField())
                    tagDialog = false
                    scope.launch { persist() }
                }) { Text(stringResource(R.string.done)) }
            },
            dismissButton = { TextButton(onClick = { tagDialog = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    // Окна и шторки — в своей composable-лямбде: Compose держит её отдельным объектом, и R8 не вклеит её код обратно в
    // метод этой функции. Он у предела, за которым ART отказывает классу в проверке (VerifyError, см. [EditorFiles]).
    Separately {
        disclosure?.let { d ->
            PermissionDisclosure(
                icon = d.icon,
                title = stringResource(d.title),
                message = stringResource(d.message),
                onDismiss = { disclosure = null; d.skip() },
            ) {
                disclosure = null
                d.ask()
            }
        }

        if (micDenied) {
            AppDialog(
                onDismissRequest = { micDenied = false },
                title = { Text(stringResource(R.string.mic_needed)) },
                text = { Text(stringResource(R.string.mic_needed_msg)) },
                confirmButton = {
                    TextButton(onClick = {
                        micDenied = false
                        context.startActivity(
                            Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.fromParts("package", context.packageName, null),
                            )
                        )
                    }) { Text(stringResource(R.string.settings)) }
                },
                dismissButton = { TextButton(onClick = { micDenied = false }) { Text(stringResource(R.string.cancel)) } },
            )
        }

        if (cameraDenied) {
            ConfirmDialog(
                icon = R.drawable.ic_photo,
                title = stringResource(R.string.camera_needed),
                message = stringResource(R.string.camera_needed_photo_msg),
                confirmLabel = stringResource(R.string.settings),
                onDismiss = { cameraDenied = false },
            ) {
                cameraDenied = false
                context.startActivity(
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", context.packageName, null),
                    )
                )
            }
        }

        drawing?.let { sketch ->
            DrawSheet(
                initial = sketch,
                onDone = done@{ drawn ->
                    // «Готово» и уход в фон могут прийти подряд, до того как лист закрылся: рисунок один.
                    if (drawing == null) return@done
                    val target = drawingOf
                    drawing = null
                    drawingOf = null
                    fun reopen() {
                        stay()
                        drawing = drawn
                        drawingOf = target
                    }
                    // Мимо области экрана и под воротами сеанса, как запись с микрофона: лист закрывает и уход из
                    // приложения, а следом за ним — замок.
                    val job = vm.hold { files.arrive {
                        // Картинка и штрихи едут вместе: PNG — чтобы вложение открывалось где угодно,
                        // штрихи — чтобы рисунок можно было открыть и дорисовать.
                        val png = withContext(Dispatchers.IO) { rasterizeSketch(drawn) } ?: return@arrive
                        val saved = withContext(Dispatchers.IO) { saveMediaOrToast(context, png, "png", key) }
                        val file = saved?.let { settle(Block(file = it), key)?.file }
                        // Не легло (хранилище полно или заперто, тост уже показан) — рисунок не пропадает:
                        // лист открывается снова с теми же штрихами.
                        if (file == null) {
                            reopen()
                            return@arrive
                        }
                        vm.held {
                            val at = blocks.indexOfFirst { it.id == target }
                            if (at >= 0 && !deleted) {
                                blocks[at] = blocks[at].copy(file = file, sizeBytes = png.size.toLong(), sketch = drawn, transcript = "")
                                flush()
                            } else {
                                keep(
                                    Block(
                                        type = BlockType.IMAGE,
                                        file = file,
                                        sizeBytes = png.size.toLong(),
                                        createdAt = System.currentTimeMillis(),
                                        sketch = drawn,
                                    ),
                                    files.keyNow,
                                )
                            }
                        }
                    } }
                    if (job == null) reopen()
                },
                onCancel = { drawing = null; drawingOf = null },
            )
        }

        if (locating) {
            LocationPickerSheet(
                onPin = { fix ->
                    locating = false
                    insertMedia(locationBlock(fix))
                },
                onCancel = { locating = false },
            )
        }

        if (locationDenied) {
            ConfirmDialog(
                icon = R.drawable.ic_location,
                title = stringResource(R.string.location_needed),
                message = stringResource(R.string.location_needed_msg),
                confirmLabel = stringResource(R.string.settings),
                onDismiss = { locationDenied = false },
            ) {
                locationDenied = false
                context.startActivity(
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", context.packageName, null),
                    )
                )
            }
        }

        if (locationFailed) {
            NoticeDialog(
                title = stringResource(R.string.location_failed),
                message = stringResource(R.string.location_needed_msg),
                icon = R.drawable.ic_location,
                tint = MaterialTheme.colorScheme.error,
                onDismiss = { locationFailed = false },
            )
        }

        if (protectDialog) {
            var password by remember { mutableStateOf("") }
            var repeat by remember { mutableStateOf("") }
            var hint by remember { mutableStateOf("") }
            var problem by remember { mutableStateOf<String?>(null) }
            // Новый пароль — не короче восьми: шифротекст уходит в копии и синхронизацию, где его перебирают
            // без ограничения попыток. Прежние, более короткие, по-прежнему открывают свои заметки.
            val tooShort = stringResource(R.string.auth_password_too_short)
            val differ = stringResource(R.string.passwords_differ)
            AppDialog(
                onDismissRequest = { protectDialog = false },
                properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
                title = { Text(stringResource(R.string.protect_note)) },
                text = {
                    // Набирают пароль: окно диалога не снимается и не принимает касаний сквозь чужие окна.
                    GuardScreen(noOverlay = true)
                    Column {
                        Text(
                            stringResource(R.string.protect_note_msg),
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(12.dp))
                        PasswordField(
                            password,
                            { password = it; problem = null },
                            stringResource(R.string.password),
                            isError = problem != null,
                        )
                        Spacer(Modifier.height(8.dp))
                        PasswordField(
                            repeat,
                            { repeat = it; problem = null },
                            stringResource(R.string.confirm_password),
                            isError = problem != null,
                        )
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = hint,
                            onValueChange = { hint = it },
                            label = { Text(stringResource(R.string.hint_optional), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        problem?.let {
                            Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.error, modifier = Modifier.liveStatus())
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        problem = when {
                            password.length < MIN_NEW_PASSWORD -> tooShort
                            password != repeat -> differ
                            else -> null
                        }
                        if (problem == null) {
                            protectDialog = false
                            files.closings = vm.closings
                            afterFinishing { rekey(password, hint.trim()) }
                        }
                    }) { Text(stringResource(R.string.protect_action)) }
                },
                dismissButton = {
                    TextButton(onClick = { protectDialog = false }) { Text(stringResource(R.string.cancel)) }
                },
            )
        }

        if (unprotectDialog) {
            AppDialog(
                onDismissRequest = { unprotectDialog = false },
                title = { Text(stringResource(R.string.unprotect_note_q)) },
                text = { Text(stringResource(R.string.unprotect_note_msg)) },
                confirmButton = {
                    TextButton(onClick = {
                        unprotectDialog = false
                        afterFinishing { rekey(null, "") }
                    }) { Text(stringResource(R.string.unprotect_note)) }
                },
                dismissButton = {
                    TextButton(onClick = { unprotectDialog = false }) { Text(stringResource(R.string.cancel)) }
                },
            )
        }

        if (linkPicker) {
            var address by remember { mutableStateOf("") }
            var label by remember { mutableStateOf("") }
            AppDialog(
                onDismissRequest = { linkPicker = false },
                title = { Text(stringResource(R.string.insert_link)) },
                text = {
                    // Адрес и то, чем он подписан. Без подписи вставится сам адрес — так тоже ссылка.
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = address,
                            onValueChange = { address = it },
                            singleLine = true,
                            label = { Text(stringResource(R.string.link_address), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        )
                        OutlinedTextField(
                            value = label,
                            onValueChange = { label = it },
                            singleLine = true,
                            label = { Text(stringResource(R.string.link_text), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        )
                    }
                },
                confirmButton = {
                    TextButton(
                        enabled = address.isNotBlank(),
                        onClick = {
                            linkPicker = false
                            insertLink(address.trim(), label.trim())
                        },
                    ) { Text(stringResource(R.string.save)) }
                },
                dismissButton = {
                    TextButton(onClick = { linkPicker = false }) { Text(stringResource(R.string.cancel)) }
                },
            )
        }

        // Двойное нажатие по ссылке. Спрашиваем, потому что уход из заметки — это уход от текста,
        // который человек прямо сейчас правит, а внешний адрес и вовсе открывает чужое приложение.
        val tapped = linkTarget
        if (tapped != null) {
            AppDialog(
                onDismissRequest = { linkTarget = null },
                text = { Text(stringResource(R.string.open_link_ask, tapped.text)) },
                confirmButton = {
                    TextButton(onClick = {
                        linkTarget = null
                        if (tapped.external) {
                            // Без awaitingResult: ссылка уводит к чужому приложению, и заметка при этом запирается.
                            openLink(context, tapped.text)
                        } else {
                            val found = allTitles.firstOrNull { it.title.trim().equals(tapped.text, ignoreCase = true) }
                            if (found == null) linkMissing = tapped.text else onOpenNote(found.id)
                        }
                    }) { Text(stringResource(R.string.open_note_action)) }
                },
                dismissButton = {
                    TextButton(onClick = { linkTarget = null }) { Text(stringResource(R.string.cancel)) }
                },
            )
        }

        if (linkMissing.isNotBlank()) {
            NoticeDialog(
                title = stringResource(R.string.link_missing, linkMissing),
                icon = R.drawable.ic_link,
                onDismiss = { linkMissing = "" },
            )
        }

        if (exportFormat) {
            val target = current
            ExportFormatDialog(
                onMarkdown = {
                    exportFormat = false
                    val note = target ?: Note()
                    if (exportWithFiles) saveNoteMarkdownZip.launchFor(vm, noteFileName(context, note, ".zip"))
                    else saveNoteMarkdown.launchFor(vm, noteFileName(context, note, ".md"))
                },
                onPdf = {
                    exportFormat = false
                    val note = target ?: Note()
                    if (exportWithFiles) saveNotePdfZip.launchFor(vm, noteFileName(context, note, ".zip"))
                    else saveNotePdf.launchFor(vm, noteFileName(context, note, ".pdf"))
                },
                onDismiss = { exportFormat = false },
                withFiles = exportWithFiles,
                onWithFiles = { exportWithFiles = it },
            )
        }

        exportOutcome?.let { outcome ->
            // Текст собирается здесь, где есть ресурсы: склеивать переведённую строку
            // из кусков нельзя — в разных языках числа и слова стоят в разном порядке.
            val failed = outcome == ExportOutcome.Failed
            NoticeDialog(
                title = stringResource(if (failed) R.string.export_failed else R.string.done),
                message = (outcome as? ExportOutcome.WithoutAttachments)
                    ?.let { stringResource(R.string.export_note_attachments, it.count) },
                icon = if (failed) R.drawable.ic_close else R.drawable.ic_check,
                tint = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                onDismiss = { exportOutcome = null },
            )
        }

        // «Напомнить здесь»: своё окно, потому что это включение слежения за местом, а не пометка.
        if (placeConfirm) {
            val spot = blocks.firstOrNull { it.type == BlockType.LOCATION }
            ConfirmDialog(
                icon = R.drawable.ic_location,
                title = stringResource(R.string.remind_place),
                // У защищённой место не лежит открытым: говорим, где оно и чего в уведомлении не будет.
                message = stringResource(placeQuestion(background = vm.prefs.backgroundReminders, protected = key != null)),
                confirmLabel = stringResource(R.string.remind),
                onDismiss = { placeConfirm = false },
            ) {
                placeConfirm = false
                val target = current ?: return@ConfirmDialog
                if (spot == null) return@ConfirmDialog
                // Ключ телефона недоступен — запечатать нечем, а открытыми координатам защищённой не место.
                val armed = target.withPlace(spot) ?: run {
                    files.placeNotice = R.string.remind_place_failed
                    return@ConfirmDialog
                }
                note = armed
                scope.launch {
                    persist()
                    val result = vm.byId(armed.id)?.let { withContext(Dispatchers.IO) { Place.set(context, it) } }
                        ?: PlaceResult.FAILED
                    files.placeNotice = result.problem()
                    when (result) {
                        PlaceResult.OK -> if (!Place.worksInBackground(context)) placeHint = true
                        // Геозона стоит — не покажется лишь уведомление, это человек поправит сам.
                        PlaceResult.NO_NOTIFICATIONS -> Unit
                        // Геозоны нет: «Убрать напоминание» в меню было бы неправдой.
                        else -> {
                            note = note?.withoutPlace()
                            persist()
                        }
                    }
                }
            }
        }

        if (noPlaceBlock) {
            NoticeDialog(
                title = stringResource(R.string.remind_place),
                message = stringResource(R.string.remind_place_needs_location),
                icon = R.drawable.ic_location,
                onDismiss = { noPlaceBlock = false },
            )
        }

        if (placeHint) {
            ConfirmDialog(
                icon = R.drawable.ic_location,
                title = stringResource(R.string.remind_place),
                message = stringResource(R.string.remind_place_background),
                confirmLabel = stringResource(R.string.settings),
                dismissLabel = stringResource(R.string.got_it),
                onDismiss = { placeHint = false },
            ) {
                placeHint = false
                runCatching {
                    context.startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                            .setData(Uri.fromParts("package", context.packageName, null))
                    )
                }
            }
        }

        if (noMapApp) {
            NoticeDialog(
                title = stringResource(R.string.open_in_maps),
                message = stringResource(R.string.no_map_app_msg),
                icon = R.drawable.ic_location,
                onDismiss = { noMapApp = false },
            )
        }

        // Что читать вслух: заголовок и текстовые блоки, картинки и записи пропускаем.
        fun spokenText() = (listOf(title) + blocks.filter { it.isText }.map { it.html.htmlToPlain() })
            .filter { it.isNotBlank() }
            .joinToString(".\n")

        if (remindDate) {
            val state = rememberDatePickerState()
            DatePickerDialog(
                onDismissRequest = { remindDate = false },
                confirmButton = {
                    TextButton(onClick = {
                        remindDate = false
                        remindTime = state.selectedDateMillis
                    }) { Text(stringResource(R.string.done)) }
                },
                dismissButton = {
                    Row {
                        if (current?.remindAt.orZero() > 0) {
                            TextButton(onClick = {
                                remindDate = false
                                note = current?.copy(remindAt = 0)
                                offMain { Remind.cancel(context, noteId) }
                                scope.launch { persist() }
                            }) { Text(stringResource(R.string.remind_clear)) }
                        }
                        TextButton(onClick = { remindDate = false }) { Text(stringResource(R.string.cancel)) }
                    }
                },
            ) { DatePicker(state, Modifier.verticalScroll(rememberScrollState())) }
        }

        val day = remindTime
        if (day != null) {
            val clock = rememberTimePickerState(is24Hour = true)
            val at = remindTimeOf(day, clock.hour, clock.minute)
            AppDialog(
                onDismissRequest = { remindTime = null },
                title = { Text(stringResource(R.string.remind)) },
                text = { TimePicker(state = clock) },
                confirmButton = {
                    // Прошедшее не выбрать: такой будильник не сработал бы никогда, а метка на заметке обещала бы его.
                    TextButton(enabled = at > System.currentTimeMillis(), onClick = {
                        remindTime = null
                        note = current?.copy(remindAt = at)
                        scope.launch {
                            persist()
                            vm.byId(noteId)?.let { withContext(Dispatchers.IO) { Remind.set(context, it) } }
                        }
                    }) { Text(stringResource(R.string.done)) }
                },
                dismissButton = {
                    TextButton(onClick = { remindTime = null }) { Text(stringResource(R.string.cancel)) }
                },
            )
        }

        if (historyDialog) {
            // Тело защищённой заметки в истории лежит зашифрованным тем же ключом, поэтому
            // открывается ровно так же, как и сама заметка.
            // Версию под давно сменённым ключом — защиту снимали и ставили заново в прежних выпусках —
            // не открыть ничем, а битый base64 роняет `unb64` прямо в композиции. Не прочиталась —
            // пустая версия в списке, а не падение приложения на пункте «История».
            // А отложенная другим окном ([NotesVm.setAside]) лежит открытой, пока заметку не откроют заново.
            fun opened(body: String): String =
                if (key == null || body.startsWith("[")) body
                else runCatching { Crypto.decrypt(key, body.unb64()) }.getOrNull()?.decodeToString().orEmpty()
            val versions = remember(history, blocks.toList(), title) {
                // Время нынешнего состояния нигде не показывается — вместо него стоит «Сейчас»,
                // а текущее время сбрасывало бы пересчёт истории и меняло хэш HEAD на каждом кадре.
                listOf(HistoryVersion(CURRENT_VERSION, 0L, title, blockLines(blocks), blocks.toList())) +
                    history.map { revision ->
                        val body = decodeBlocks(opened(revision.body))
                        HistoryVersion(
                            revision.id, revision.at, revision.title, blockLines(body), body, revision.draft,
                        )
                    }
            }
            // Стёртое перечитываем из базы, а с ним и отметку черновика: её держал стёртый stash.
            suspend fun reread() {
                history = vm.history(noteId)
                unsaved = unsavedDraft(history, note?.updatedAt ?: 0L)
            }
            HistoryDialog(
                versions = versions,
                key = key,
                onDismiss = { historyDialog = false },
                onDelete = { id -> scope.launch { vm.deleteRevision(id); reread() } },
                onClear = { scope.launch { vm.clearHistory(noteId); reread() } },
            ) { id ->
                scope.launch {
                    // Список истории загружен при открытии диалога, а автосохранение с тех пор могло
                    // обрезать историю — и стереть файлы выброшенной версии. Версию берём из базы.
                    val revision = vm.history(noteId).firstOrNull { it.id == id } ?: return@launch
                    // Версию под давно сменённым ключом не открыть: откат к ней заменил бы текст пустым.
                    val version = decodeBlocks(opened(revision.body)).ifEmpty { return@launch }
                    // Файлы версии держим сами: сохранение ниже может обрезать историю как раз на ней.
                    val owner = Any()
                    fun hold(blocks: List<Block>) = LiveMedia.hold(owner, blocks.map { it.file }.filter { it.isNotBlank() }.toSet())
                    hold(version)
                    try {
                        // Откат — явное действие: то, что было до него, должно остаться версией. И набранное за
                        // последние секунды тоже: в базе его ещё нет, а в истории оно стояло как «Сейчас».
                        if (!persist()) return@launch
                        // У версии, отложенной другим окном, и файлы открытые: в защищённую заметку — под её ключом.
                        val restored = mutableListOf<Block>()
                        version.forEach {
                            restored += if (it.file.endsWith(".enc")) it else settle(it, null) ?: it
                            // Сразу за каждым: на новый файл ещё ничто не ссылается, и уборка другого окна его стёрла бы.
                            hold(version + restored)
                        }
                        checkpoint = true
                        historyDialog = false
                        val (shownTitle, shown) = shortTitle(revision.title, restored)
                        title = shownTitle
                        blocks.clear()
                        blocks.addAll(shown)
                        persist()
                    } finally {
                        LiveMedia.release(owner)
                    }
                }
            }
        }

        OcrNeededDialog(ocr, onSettings)

        if (chooseEngine) {
            ConfirmDialog(
                icon = R.drawable.ic_mic,
                title = stringResource(R.string.recognizer_engine),
                message = stringResource(R.string.choose_recognizer_msg),
                confirmLabel = stringResource(R.string.open_settings),
                onDismiss = { chooseEngine = false },
            ) {
                chooseEngine = false
                onSettings()
            }
        }

        if (fileEngineNeeded) {
            ConfirmDialog(
                icon = R.drawable.ic_mic,
                title = stringResource(R.string.recognizer_engine),
                message = stringResource(R.string.file_recognizer_needed_msg),
                confirmLabel = stringResource(R.string.open_settings),
                onDismiss = { fileEngineNeeded = false },
            ) {
                fileEngineNeeded = false
                onSettings()
            }
        }

        if (noGrammar) {
            ConfirmDialog(
                icon = R.drawable.ic_spellcheck,
                title = stringResource(R.string.grammar_model),
                message = stringResource(R.string.grammar_none_msg),
                confirmLabel = stringResource(R.string.open_settings),
                onDismiss = { noGrammar = false },
            ) {
                noGrammar = false
                onSettings()
            }
        }

        if (checking) {
            GrammarSheet(
                prefs = vm.prefs,
                blocks = blocks.toList(),
                onApply = { suggestion ->
                    val at = blocks.indexOfFirst { it.id == suggestion.block }
                    val html = if (at < 0) null else applyFix(blocks[at].html, suggestion.fix, suggestion.was)
                    if (html != null) {
                        blocks[at] = blocks[at].copy(html = html)
                    }
                    html != null
                },
                onDismiss = { checking = false },
            )
        }

        if (noRecognizer) {
            NoticeDialog(
                title = stringResource(R.string.no_recognizer),
                message = stringResource(R.string.no_recognizer_msg),
                icon = R.drawable.ic_mic,
                tint = MaterialTheme.colorScheme.error,
                onDismiss = { noRecognizer = false },
            )
        }

        if (readDialog) {
            AppDialog(
                onDismissRequest = { readDialog = false },
                title = { Text(stringResource(R.string.read_aloud)) },
                text = {
                    Column {
                        // По умолчанию — как написано: каждый кусок своим языком, по письменности.
                        TextButton(onClick = { readDialog = false; speaker.speak(spokenText()) }) {
                            Text(stringResource(R.string.read_as_written))
                        }
                        // Латиницу письменность на языки не делит: английский, немецкий и
                        // французский для неё одно и то же — тут выбирают руками.
                        TextButton(onClick = { readDialog = false; readPicking = true }) {
                            Text(stringResource(R.string.pick_language))
                        }
                    }
                },
                confirmButton = {},
                dismissButton = {
                    TextButton(onClick = { readDialog = false }) { Text(stringResource(R.string.cancel)) }
                },
            )
        }

        if (readPicking) {
            // Только те языки, для которых на устройстве есть локальный голос.
            val voices = remember {
                speaker.languages().map { it.language to languageName(it.language, it.getDisplayLanguage(it)) }
            }
            LanguagePicker(
                title = stringResource(R.string.pick_language),
                languages = voices,
                onPick = { readPicking = false; speaker.speak(spokenText(), it) },
                onDismiss = { readPicking = false },
            )
        }

        // Кусок пропущен за отсутствием голоса — сказать об этом надо, иначе часть заметки
        // просто не прозвучит и непонятно почему.
        LaunchedEffect(speaker.missing) { if (speaker.missing.isNotEmpty()) noVoice = true }

        if (noVoice) {
            NoticeDialog(
                title = stringResource(R.string.no_voice),
                message = stringResource(
                    if (speaker.state == VoiceState.NO_VOICE || speaker.missing.isNotEmpty()) {
                        R.string.no_voice_language
                    } else {
                        R.string.no_voice_msg
                    }
                ),
                icon = R.drawable.ic_volume,
                tint = MaterialTheme.colorScheme.error,
                onDismiss = { noVoice = false },
            )
        }

        if (noCameraApp) {
            NoticeDialog(
                title = stringResource(R.string.no_camera),
                message = stringResource(R.string.no_camera_msg),
                icon = R.drawable.ic_photo,
                onDismiss = { noCameraApp = false },
            )
        }

        // Вложение уносит с собой и файл: спрашиваем, как и про саму заметку.
        deleteBlock?.let { target ->
            DeleteConfirm(
                title = stringResource(
                    when (target.type) {
                        BlockType.IMAGE -> R.string.delete_photo
                        BlockType.AUDIO -> R.string.delete_recording
                        BlockType.LOCATION -> R.string.delete_location
                        else -> R.string.delete
                    }
                ),
                onDismiss = { deleteBlock = null },
            ) {
                deleteBlock = null
                // Геометка уносит с собой и напоминание, стоящее по ней, — вместе с координатами.
                if (current != null && current.remindsAt(target)) {
                    note = current.withoutPlace()
                    offMain { Place.cancel(context, noteId) }
                }
                // По номеру, а не целиком: пока окно спрашивало, блок мог получить расшифровку или прочитанный текст.
                blocks.removeAll { it.id == target.id }
            }
        }

        if (askLeave) {
            ConfirmDialog(
                icon = R.drawable.ic_mic,
                title = stringResource(R.string.recording_stop_q),
                confirmLabel = stringResource(R.string.save),
                onDismiss = { askLeave = false },
            ) {
                askLeave = false
                goAway()
            }
        }

        if (deleteDialog) {
            DeleteConfirm(
                // Заметка уходит в корзину, а не в небытие: обещать необратимость здесь неправда.
                title = stringResource(R.string.delete_note_q),
                message = stringResource(R.string.trash_hint),
                onDismiss = { deleteDialog = false },
            ) {
                deleteDialog = false
                afterFinishing {
                    // Сначала объявляем заметку удалённой, потом удаляем: иначе сохранение при уходе
                    // с экрана вернуло бы её из корзины.
                    deleted = true
                    // В корзину — то, что на экране: правки последних секунд и только что вставленные
                    // вложения, иначе восстановление из корзины вернуло бы заметку без них. А без правок — то, что лежит:
                    // другое окно могло дописать заметку или сменить ей защиту.
                    current?.let { vm.delete(it, typed = buildNote().takeIf { snapshot() != savedSnapshot }, key = files.keyNow, seen = files.seen) }
                    onBack()
                }
            }
        }
    }
}

/** Свой метод для куска экрана: лямбда не встраивается в вызывающую функцию (см. окна в [EditorScreen]). */
@Composable
private fun Separately(content: @Composable () -> Unit) = content()

/** Пока на экране — он не гаснет. */
@Composable
internal fun KeepScreenOn() {
    val screen = LocalView.current
    DisposableEffect(Unit) {
        screen.keepScreenOn = true
        onDispose { screen.keepScreenOn = false }
    }
}

/** Ушли из приложения. Композиция в фоне стоит на месте, поэтому `onDispose` закрытого замком экрана ждать нельзя. */
@Composable
internal fun OnBackground(work: () -> Unit) {
    val now by rememberUpdatedState(work)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) now() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
}

/** Повторное нажатие того же типа возвращает строку в обычный текст. Заголовок — всегда вся строка. */
internal fun Block.withType(type: BlockType): Block =
    copy(type = if (this.type == type) BlockType.TEXT else type, done = false)

/**
 * Переносит строку на одну позицию. За края списка не выходит и об этом сообщает: звать
 * следом перевод фокуса на несдвинутую строку незачем.
 */
internal fun moveBlock(blocks: MutableList<Block>, index: Int, down: Boolean): Boolean {
    val to = if (down) index + 1 else index - 1
    if (index < 0 || index >= blocks.size || to < 0 || to >= blocks.size) return false
    blocks.add(to, blocks.removeAt(index))
    return true
}

/**
 * Как строки ложатся на экран. Подряд идущая проза — один прогон и одно поле ввода на всех:
 * тогда выделение, удаление и ходьба курсором через абзацы достаются от системы, а не пишутся
 * своим слоем. Всё остальное — заголовок, список, галочка, цитата, вложение — остаётся своей
 * строкой: у них либо свой значок сбоку, либо вовсе не текст. Разное выравнивание тоже разводит
 * прогоны: у поля оно одно на всех.
 */
internal fun textRuns(blocks: List<Block>): List<IntRange> {
    val runs = mutableListOf<IntRange>()
    var index = 0
    while (index < blocks.size) {
        val block = blocks[index]
        if (block.type != BlockType.TEXT || block.done) {
            runs += index..index
            index++
            continue
        }
        var end = index
        while (end + 1 < blocks.size) {
            val next = blocks[end + 1]
            if (next.type != BlockType.TEXT || next.done || next.align != block.align) break
            end++
        }
        runs += index..end
        index = end + 1
    }
    return runs
}

/**
 * Дата из выбора приходит в UTC-полуночи, время — часами и минутами: складываем вручную, иначе напоминание уезжает на
 * часовой пояс.
 */
internal fun remindTimeOf(day: Long, hour: Int, minute: Int): Long = Calendar.getInstance().apply {
    val utc = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { timeInMillis = day }
    clear()
    set(utc.get(Calendar.YEAR), utc.get(Calendar.MONTH), utc.get(Calendar.DAY_OF_MONTH), hour, minute)
}.timeInMillis

/**
 * Чей текст пришёл от поля: [remembered] — состав после прошлой правки, [composed] — каким его видела композиция.
 * Запомненное верно, только пока эти строки и есть одно поле: абзац, ставший с тех пор заголовком, живёт уже в
 * своём, и правка соседа стёрла бы его.
 */
internal fun runMembers(blocks: List<Block>, remembered: List<String>?, composed: List<String>): List<String> {
    val run = textRuns(blocks).firstOrNull { blocks[it.first].id == remembered?.firstOrNull() } ?: return composed
    return if (run.map { blocks[it].id } == remembered) remembered else composed
}

/**
 * Абзацы поля обратно в блоки прогона. У прежних абзацев остаются их идентификаторы — по
 * местам, а не по тексту: иначе снимок заметки менялся бы на каждой букве и она пересохранялась
 * бы без нужды. Новые абзацы заводятся с выравниванием прогона.
 */
internal fun applyParagraphs(run: List<Block>, htmls: List<String>): List<Block> {
    val sample = run.firstOrNull() ?: Block()
    if (htmls.isEmpty()) return listOf(sample.copy(html = ""))
    return htmls.mapIndexed { index, html ->
        run.getOrNull(index)?.copy(html = html)
            ?: Block(type = BlockType.TEXT, html = html, align = sample.align)
    }
}

/** Что делает backspace в начале строки. Решение отдельно от правки: его проверяет тест. */
internal sealed interface Backspace {
    /** Сначала строка теряет свой тип: список, галочка, цитата и заголовок становятся текстом. */
    data class Demote(val index: Int) : Backspace

    /**
     * Строка склеивается с предыдущей: [html] — готовый результат склейки, [caret] — шов
     * в буквах, а не в разметке. Обоим полям правка достаётся целиком, пометки остаются при них.
     */
    data class Merge(val into: Int, val from: Int, val html: String, val caret: Int) : Backspace

    /** Над строкой вложение: уходит оно, а не строка. */
    data class DropPrevious(val index: Int) : Backspace

    /** Делать нечего: первая строка или текст под вложением. */
    data object None : Backspace
}

/**
 * Backspace в начале строки. Обычный текст склеивается с предыдущей строкой — так же, как
 * в любом редакторе; курсор встаёт на шов, а не в конец получившейся строки, чтобы следующий
 * backspace продолжил стирать с того же места.
 */
internal fun backspaceAtStart(blocks: List<Block>, index: Int): Backspace {
    val block = blocks.getOrNull(index) ?: return Backspace.None
    if (block.type != BlockType.TEXT) return Backspace.Demote(index)
    if (index == 0) return Backspace.None
    val previous = blocks[index - 1]
    // Над строкой фото, таблица или код: сливать текст с ними некуда. Пустая строка при этом
    // не нужна вовсе — backspace убирает само вложение, как и раньше.
    if (!previous.isText) {
        return if (block.html.isBlank()) Backspace.DropPrevious(index - 1) else Backspace.None
    }
    return Backspace.Merge(
        into = index - 1,
        from = index,
        html = previous.html + block.html,
        caret = previous.html.htmlToPlainText().length,
    )
}

/** Последнее сохранение редактора: его снимают с экрана или хранилище закрывает другое окно ([Vault.editors]). */
@Composable
private fun FlushOnLeaving(session: Vault, flush: () -> Unit) {
    val current by rememberUpdatedState(flush)
    DisposableEffect(session) {
        val last = { current() }
        session.editors += last
        onDispose {
            session.editors -= last
            current()
        }
    }
}

/**
 * Строка [block], у которой Enter отрезал [pieces]: что осталось и что встало под ней. Выравнивание наследуется, а
 * вид — у всех, кроме заголовка: за ним идёт текст. Резали перед первым знаком — вниз ушла вся строка, и вид с
 * отметкой уходят за текстом, а наверху остаётся пустая.
 */
internal fun splitBlock(block: Block, pieces: List<String>): List<Block> {
    val next = if (block.type == BlockType.HEAD) BlockType.TEXT else block.type
    val whole = block.html.isEmpty() && pieces.first().isNotEmpty()
    val below = pieces.map { Block(type = next, html = it, align = block.align) }
    if (!whole) return listOf(block) + below
    return listOf(block.copy(type = next, done = false), below.first().copy(type = block.type, done = block.done)) + below.drop(1)
}

internal fun numberOf(blocks: List<Block>, index: Int): Int {
    var number = 1
    var at = index - 1
    while (at >= 0 && blocks[at].type == BlockType.NUMBER) {
        number++
        at--
    }
    return number
}

@Composable
private fun Marker(text: String, color: Color) {
    Text(
        text,
        fontSize = 16.sp,
        color = color,
        // Маркер дублирует смысл строки: для TalkBack он лишний шум.
        modifier = Modifier.width(30.dp).padding(top = 1.dp).clearAndSetSemantics { },
    )
}

/**
 * Чекбокс списка. Ширина — как у маркера списка с запасом на палец, высота — как у строки
 * текста рядом: иначе чек-лист расползается вдвое против обычного списка (см. [CHECK_TARGET]).
 */
@Composable
private fun CheckBox(checked: Boolean, html: String, onChange: (Boolean) -> Unit) {
    // Поле с текстом — отдельная вьюха, и слить его с галочкой в один узел нельзя: галочка
    // называется текстом своей строки, иначе в списке десяток одинаковых «Отметить выполненным».
    val text = remember(html) { html.htmlToPlain() }
    val label = text.ifBlank { stringResource(R.string.mark_done) }
    Box(
        Modifier
            .width(TOUCH_TARGET)
            .height(CHECK_TARGET)
            .toggleable(value = checked, role = Role.Checkbox, onValueChange = onChange)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            Modifier
                .size(22.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(if (checked) MaterialTheme.colorScheme.primary else Color.Transparent)
                .border(
                    if (checked) 0.dp else 1.5.dp,
                    MaterialTheme.colorScheme.outline,
                    RoundedCornerShape(6.dp),
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (checked) {
                Icon(
                    painterResource(R.drawable.ic_check),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
    }
}

/** Кнопка тулбара. [active] null — это действие, а не переключатель, и состояния «выбрано» у неё нет. */
@Composable
private fun ToolIcon(icon: Int, label: Int, active: Boolean?, onClick: () -> Unit) {
    IconButton(
        onClick = onClick,
        modifier = Modifier
            .size(TOOL_TARGET)
            .semantics { if (active != null) selected = active },
    ) {
        Icon(
            painterResource(icon),
            contentDescription = stringResource(label),
            tint = if (active == true) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(TOOL_ICON),
        )
    }
}

/** Кружок цвета букв: каким цветом пишут под курсором, таким он и залит. */
@Composable
private fun ToolSwatch(colour: Color, label: String, onClick: () -> Unit) {
    Box(
        Modifier
            .size(TOOL_TARGET)
            .clickable(onClick = onClick, role = Role.Button)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(TOOL_ICON)
                .clip(CircleShape)
                .background(colour)
                .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape),
        )
    }
}

/**
 * Инструменты в [rows] рядов поровну, по порядку: слева направо, потом следующий ряд.
 * Ряды листаются вбок все вместе — так кнопка остаётся рядом со своими соседками.
 */
@Composable
private fun ToolGrid(rows: Int, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Layout(content, modifier) { measurables, _ ->
        val gap = TOOL_GAP.roundToPx()
        val items = measurables.map { it.measure(Constraints()) }
        val lines = items.chunked(((items.size + rows - 1) / rows).coerceAtLeast(1))
        val heights = lines.map { line -> line.maxOf { it.height } }
        val width = lines.maxOfOrNull { line -> line.sumOf { it.width } + gap * (line.size - 1) } ?: 0
        val height = heights.sum() + gap * (heights.size - 1).coerceAtLeast(0)
        layout(width, height) {
            var y = 0
            lines.forEachIndexed { row, line ->
                var x = 0
                line.forEach { item ->
                    item.placeRelative(x, y + (heights[row] - item.height) / 2)
                    x += item.width + gap
                }
                y += heights[row] + gap
            }
        }
    }
}

/**
 * Полоса над панелью: за неё панель тянут вверх — прибавить ряд инструментов. Свайпа TalkBack не
 * сделает, поэтому у полосы те же «развернуть» и «свернуть» действиями; [rows] — сколько рядов сейчас.
 */
@Composable
private fun ToolRowsHandle(rows: Int, onRows: (Int) -> Unit) {
    val name = stringResource(R.string.toolbar_rows)
    val expand = stringResource(R.string.expand)
    val collapse = stringResource(R.string.collapse)
    Box(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .padding(vertical = 6.dp)
            .semantics {
                contentDescription = name
                stateDescription = rows.toString()
                customActions = listOfNotNull(
                    CustomAccessibilityAction(expand) { onRows(rows + 1); true }.takeIf { rows < TOOL_ROWS_MAX },
                    CustomAccessibilityAction(collapse) { onRows(rows - 1); true }.takeIf { rows > 1 },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(width = 36.dp, height = 4.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(MaterialTheme.colorScheme.outlineVariant)
        )
    }
}

/** Буква-кнопка тулбара; [active] — как у [ToolIcon]. */
@Composable
private fun ToolText(
    glyph: String,
    label: String,
    active: Boolean?,
    weight: FontWeight,
    italic: Boolean = false,
    decoration: TextDecoration? = null,
    onClick: () -> Unit,
) {
    Box(
        Modifier
            .size(TOOL_TARGET)
            .clickable(onClick = onClick, role = Role.Button)
            .semantics {
                contentDescription = label
                if (active != null) selected = active
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            glyph,
            fontSize = TOOL_GLYPH,
            fontWeight = weight,
            fontStyle = if (italic) FontStyle.Italic else null,
            textDecoration = decoration,
            color = if (active == true) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.clearAndSetSemantics { },
        )
    }
}

/** Что показывать вложением в режиме разметки: всё, чего в тексте не видно. */
internal val ATTACHMENT_BLOCKS =
    setOf(BlockType.IMAGE, BlockType.AUDIO, BlockType.FILE, BlockType.LOCATION)

/** Строка меню заметки: значок, название и при надобности пояснение под ним. */
@Composable
private fun SheetItem(
    icon: Int,
    text: String,
    hint: String? = null,
    danger: Boolean = false,
    onClick: () -> Unit,
) {
    val tint = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = TOUCH_TARGET)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painterResource(icon),
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(22.dp),
        )
        Column(Modifier.padding(start = 20.dp)) {
            Text(
                text,
                fontSize = 16.sp,
                color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            )
            if (hint != null) {
                Text(hint, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** null-длительность как ноль: у заметки, которую ещё не прочитали, напоминания нет. */
private fun Long?.orZero(): Long = this ?: 0

/** Имя файла так, как его показывает система: без него вложение — безымянный набор байтов. */
internal fun fileLabel(context: android.content.Context, uri: android.net.Uri): String {
    val shown = runCatching {
        context.contentResolver.query(uri, null, null, null, null)?.use { row ->
            val column = row.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            if (column >= 0 && row.moveToFirst()) row.getString(column) else null
        }
    }.getOrNull()
    return shown?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment.orEmpty().substringAfterLast('/')
}

/** Карточка панели заметки: заголовок со своей кнопкой и содержимое под ним. */
@Composable
private fun PanelCard(
    title: String,
    action: @Composable RowScope.() -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp))
            .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                title,
                modifier = Modifier.weight(1f).headingText(),
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            action()
        }
        content()
    }
}

/** Какую из двух связей выбирают. */
private enum class LinkSlot { PREV, NEXT }

/**
 * Строка связи: название слота, выбранная заметка и стрелка. Нажатие на строку выбирает
 * заметку, нажатие на стрелку открывает уже выбранную — [onOpen] пусто, открывать нечего.
 */
@Composable
private fun LinkRow(
    title: String,
    hint: String,
    incoming: Boolean,
    onOpen: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 8.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painterResource(R.drawable.ic_text),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                title,
                fontSize = 15.sp,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                hint,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        IconButton(onClick = { onOpen?.invoke() }, enabled = onOpen != null) {
            Icon(
                painterResource(R.drawable.ic_chevron_up),
                // Не название слота: им уже назван весь ряд, а эта стрелка открывает выбранную заметку.
                contentDescription = stringResource(R.string.open_note),
                tint = if (onOpen == null) MaterialTheme.colorScheme.outlineVariant
                else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp).rotate(if (incoming) -90f else 90f),
            )
        }
    }
}

/**
 * Заметка в открытом виде для выгрузки. У защищённой тело — шифротекст, и разбор блоков из
 * него даёт пустоту: файл уходил бы с одним заголовком, а приложение рапортовало «Готово».
 * Ключ здесь не нужен: блоки уже расшифрованы на экране.
 */
private fun Note.opened(blocks: List<Block>): Note =
    if (encrypted) copy(body = blocks.encode(), encrypted = false) else this

/** Ссылка для поля [Block.html]: с текстом — тегом, без текста — самим адресом. */
internal fun linkHtml(address: String, label: String): String =
    if (label.isBlank()) escapeHtmlText(address)
    else "<a href=\"${com.pwnall.note.escapeHtmlAttribute(address)}\">${escapeHtmlText(label)}</a>"

/** Новая таблица: две колонки, строка заголовка и одна строка данных. */
internal fun newTableRows(): List<List<String>> = listOf(listOf("", ""), listOf("", ""))

/** Чем закончилась выгрузка одной заметки. Текст подбирается при отрисовке, а не тут. */
private sealed interface ExportOutcome {
    data object Ok : ExportOutcome
    data object Failed : ExportOutcome

    /** Файл без вложений — Markdown, где им негде лежать, или PDF без картинок: их [count] штук, и молчать об этом нельзя. */
    data class WithoutAttachments(val count: Int) : ExportOutcome
}

/** Окно-объяснение перед системным запросом разрешения: [ask] спрашивает систему, [skip] — «Не сейчас». */
private class Disclosure(
    @DrawableRes val icon: Int,
    @StringRes val title: Int,
    @StringRes val message: Int,
    val skip: () -> Unit = {},
    val ask: () -> Unit,
)

/**
 * Текст на вложениях — значком на снимке или файле. Включили — читаем своей моделью на телефоне (ни снимок, ни текст
 * никуда не уходят) и кладём в [Block.transcript], где он участвует в поиске; выключили — убираем. Читается по одному:
 * модель — десятки мегабайт. Объектом, а не россыпью `remember` в [EditorScreen] (VerifyError, см. [EditorFiles]).
 */
private class EditorOcr(
    private val context: Context,
    private val prefs: Prefs,
    private val blocks: SnapshotStateList<Block>,
    private val scope: CoroutineScope,
    /** Ждёт конца смены ключа: посреди неё блоки вот-вот заменят переложенными. */
    private val settled: suspend () -> Unit,
    private val key: () -> SecretKey?,
) {
    /** Вложения, которые читаются сейчас, и те, что не прочлись. */
    private val queue = mutableStateListOf<String>()
    private val failed = mutableStateListOf<String>()
    private val mutex = Mutex()

    /** Модели нет — просим поставить её в настройках. */
    var needed by mutableStateOf(false)

    fun of(block: Block) = Ocr(block.id in queue, block.id in failed) { toggle(block) }

    /**
     * Прочитанное поиском, пока заметка открыта ([Vault.readTexts]). Именно сюда, а не слиянием при записи: там убранный
     * значком текст не отличить от ещё не виденного, и он возвращался бы.
     */
    suspend fun follow(found: Flow<Map<String, String>>) {
        found.collect { read -> blocks.indices.forEach { blocks[it] = blocks[it].withRead(read) } }
    }

    private fun toggle(block: Block) {
        val at = blocks.indexOfFirst { it.id == block.id }
        if (at < 0 || block.id in queue) return
        failed.remove(block.id)
        if (blocks[at].transcript.isNotBlank()) {
            blocks[at] = blocks[at].copy(transcript = "")
            return
        }
        queue += block.id
        scope.launch {
            try {
                if (!withContext(Dispatchers.IO) { ocrInstalled(context, prefs) }) {
                    needed = true
                    return@launch
                }
                val (read, text) = mutex.withLock {
                    // Пока ждали очереди, заметке могли сменить защиту: файл читаем нынешний и нынешним ключом.
                    settled()
                    val current = blocks.firstOrNull { it.id == block.id } ?: return@launch
                    val keyNow = key()
                    current to withContext(Dispatchers.Default) {
                        runCatching { ocrAttachment(context, prefs, current, keyNow) { isActive } }.getOrNull()
                    }
                }
                settled()
                val now = blocks.indexOfFirst { it.id == block.id }
                when {
                    text.isNullOrBlank() -> failed += block.id
                    // Рисунок за это время могли переделать: на новом другой текст. По штрихам, а не по имени файла:
                    // то меняет и смена ключа.
                    now >= 0 && blocks[now].sketch == read.sketch -> blocks[now] = blocks[now].copy(transcript = text)
                }
            } finally {
                queue.remove(block.id)
            }
        }
    }
}

@Composable
private fun OcrNeededDialog(ocr: EditorOcr, onSettings: () -> Unit) {
    if (!ocr.needed) return
    ConfirmDialog(
        icon = R.drawable.ic_text_scan,
        title = stringResource(R.string.ocr_model),
        message = stringResource(R.string.ocr_needed_msg, stringResource(R.string.grammar), stringResource(R.string.ocr_model)),
        confirmLabel = stringResource(R.string.open_settings),
        onDismiss = { ocr.needed = false },
    ) {
        ocr.needed = false
        onSettings()
    }
}

/**
 * Просьбы к редактору снаружи. [start] — новая заметка из ярлыка: начать с чек-листа или с диктовки; [onStarted] —
 * исполнено, больше не повторять. [leave] — две панели: в списке выбрали другую заметку, уйти так же, как по «назад»,
 * с сохранением и уборкой; [onStay] — остались в этой: выбор в списке отменён.
 */
class Outside(
    val start: QuickStart? = null,
    val onStarted: () -> Unit = {},
    val leave: Any? = null,
    val onStay: () -> Unit = {},
) {
    companion object {
        val NONE = Outside()
    }
}

/**
 * Планшет: выбрали другую заметку — [exit], как по «назад», но не посреди смены защиты ([busy]). Заметку выбросили из
 * списка рядом или в другом окне ([trashed]) — [onTrashed]. Ярлык «Диктовка»: заметка загрузилась — вопрос, и только
 * после согласия [onDictate].
 */
@Composable
private fun OutsideRequests(
    loaded: Boolean,
    busy: Boolean,
    outside: Outside,
    trashed: Flow<Boolean>,
    exit: () -> Unit,
    onTrashed: () -> Unit,
    onDictate: () -> Unit,
) {
    LaunchedEffect(outside.leave, busy) { if (outside.leave != null && !busy) exit() }
    // Ярлык лаунчера не отличить от чужого приложения с тем же действием, а микрофон без касания не включаем.
    if (loaded && outside.start == QuickStart.DICTATE) ConfirmDialog(
        icon = R.drawable.ic_mic,
        title = stringResource(R.string.dictate),
        message = stringResource(R.string.dictate_outside_q),
        confirmLabel = stringResource(R.string.permission_continue),
        onDismiss = outside.onStarted,
        onConfirm = onDictate,
    )
    LaunchedEffect(loaded) { if (loaded && trashed.firstOrNull { it } != null) onTrashed() }
}

/**
 * Файловое хозяйство редактора — одним объектом, а не россыпью `remember`: каждый из них раздувает
 * метод [EditorScreen], и ART на его размере уже отказывает классу в проверке (VerifyError).
 */
private class EditorFiles(key: SecretKey?, private val vm: NotesVm) {
    /** [NotesVm.closings], когда заметку открыли или попросили поставить защиту: сама она ждёт [finishing]. */
    var closings = vm.closings

    /** Защищённую заметку уже закрыли, хотя экран ещё не ушёл: выгружать её нельзя. */
    val shut get() = keyNow != null && vm.closings != closings

    /** Вложения, доехавшие посреди смены защиты, — с ключом, под которым их сохранили. */
    val late = mutableStateListOf<Pair<Block, SecretKey?>>()

    /** Заметка дожидается записи, диктовки и вложений, прежде чем сменить ключ, уйти в корзину или закрыться: микрофон — стоп. */
    var finishing by mutableStateOf(false)

    /** [finishing] — чтобы уйти: второе «назад» уходит, не дожидаясь. */
    var leaving = false

    /** Заметка уже сохраняется, чтобы закрыться. */
    var exiting = false

    /** Сколько снимков, рисунков и выбранных файлов сейчас ложится в заметку. */
    var arriving by mutableIntStateOf(0)
        private set

    suspend fun arrive(work: suspend () -> Unit) {
        arriving++
        try {
            work()
        } finally {
            arriving--
        }
    }

    /**
     * Ключ заметки сейчас. Параметр экрана догоняет смену защиты только с перерисовкой, а в фоне её нет вовсе: сохранение,
     * расшифровка и чтение текста, взявшие ключ оттуда, писали бы и читали заметку прежним — то есть и открытым текстом.
     */
    var keyNow by mutableStateOf(key)

    /** Последний шифр тела: под каким ключом, из каких блоков и он сам. */
    var sealed: Triple<SecretKey?, List<Block>, String>? = null

    /**
     * Тело заметки из [blocks]. Блоки те же — и шифр тот же: заново зашифрованные, они сошли бы за новый текст, и
     * напоминание, фон или метка у защищённой заметки сдвигали бы дату, а на другом телефоне сменяли бы сделанную там правку.
     */
    fun bodyOf(blocks: List<Block>): String {
        val key = keyNow ?: return blocks.encode()
        sealed?.takeIf { it.first == key && it.second == blocks }?.let { return it.third }
        return Crypto.encrypt(key, blocks.encode().toByteArray()).b64().also { sealed = Triple(key, blocks, it) }
    }

    /** Снимок камеры, пока его не пережали в заметку: потом он стирается. */
    var cameraShot: EphemeralFile? = null

    /** Ссылка, по которой чужая камера пишет в [cameraShot]: отзывается вместе с ним. */
    var cameraUri: Uri? = null

    /** Кто держит файлы этого редактора в [LiveMedia]. */
    val holder = Any()

    // Дальше — не файлы, а окна, добавленные позже: по той же причине размера они живут здесь.

    /** Куда снимает своя камера защищённой заметки. Пока не пусто, камера на экране. */
    var inAppShot by mutableStateOf<EphemeralFile?>(null)

    /** Почему напоминание по месту не встало или недоступно — строка для окна «Понятно». */
    var placeNotice by mutableStateOf<Int?>(null)

    /** Уйти просили, а последняя запись до диска не дошла: сначала вопрос. */
    var leaveUnsaved by mutableStateOf(false)

    /** Какую строку заметки этот редактор прочитал или записал последней ([NotesVm.put]). */
    val seen = Seen()

    /** Заметку [id] закрепили или прочли поиском, пока она открыта. */
    suspend fun follow(id: String, dates: Flow<Redated>) = dates.collect { if (it.after.id == id) seen.moved(it) }

    /** Предупреждение о чужом движке речи: что сказать и что сделать после «Продолжить». */
    var speech by mutableStateOf<Pair<Int, () -> Unit>?>(null)
}

/**
 * Чтение вслух и диктовка в защищённой заметке отдают её текст или голос над ней чужому движку
 * речи. Один раз на каждое из них ([what]) говорим об этом прямо и больше не мешаем. [foreign] —
 * движок не обязательно работает на устройстве: у обычной заметки и своей модели предупреждать не о чем.
 */
private fun EditorFiles.speechGate(
    prefs: Prefs,
    foreign: Boolean,
    what: String,
    @StringRes message: Int,
    go: () -> Unit,
) {
    if (!foreign || what in prefs.speechWarned) {
        go()
        return
    }
    speech = message to {
        prefs.speechWarned += what
        go()
    }
}

/**
 * Окна редактора, добавленные позже. Отдельной функцией — ради размера [EditorScreen]. Живёт, пока
 * открыт редактор: зовётся всегда, в конце его экрана.
 */
@Composable
private fun EditorExtras(files: EditorFiles, onStay: () -> Unit, onLeave: () -> Unit, onShot: (EphemeralFile, Boolean) -> Unit) {
    // Редактор ушёл (заперли, закрыли окно), а чужая камера ещё снимает: её ответ сюда не придёт.
    // Ссылку отзываем, временный файл стираем — иначе оба жили бы до конца процесса.
    DisposableEffect(files) {
        onDispose {
            VaultProvider.revoke(files.cameraUri)
            files.cameraUri = null
            files.cameraShot?.close()
            files.cameraShot = null
        }
    }
    files.inAppShot?.let { shot ->
        fun done(saved: Boolean) {
            files.inAppShot = null
            onShot(shot, saved)
        }
        // «Назад» при открытой камере закрывает камеру, а не заметку.
        BackHandler { done(false) }
        InAppCamera(shot) { saved -> done(saved) }
    }
    if (files.leaveUnsaved) {
        UnsavedDialog(onStay = { files.leaveUnsaved = false; onStay() }) { files.leaveUnsaved = false; onLeave() }
    }
    files.placeNotice?.let { message ->
        NoticeDialog(
            title = stringResource(R.string.remind_place),
            message = stringResource(message),
            icon = R.drawable.ic_location,
            onDismiss = { files.placeNotice = null },
        )
    }
    files.speech?.let { (message, go) ->
        ConfirmDialog(
            icon = R.drawable.ic_lock,
            title = stringResource(R.string.protected_note),
            message = stringResource(message),
            confirmLabel = stringResource(R.string.permission_continue),
            onDismiss = { files.speech = null },
        ) {
            files.speech = null
            go()
        }
    }
}

/**
 * Уход за ответом в эту же заметку: снимок, файл, разрешение. Только такая отлучка не запирает
 * открытую защищённую заметку ([NotesVm.awaitingResult]); «Поделиться», ссылки и настройки системы —
 * запирают. Флаг ставится после запуска: не нашлось, чем открыть, — и он не застрянет.
 */
private fun <I> ActivityResultLauncher<I>.launchFor(vm: NotesVm, input: I) {
    launch(input)
    vm.awaitingResult = true
}

/**
 * Очередь напоминаний ([Remind], [Place]) — Keystore и перезапись файла: с главного потока это рывок на
 * каждое действие. Мимо области экрана: сохранение при снятии экрана (flush из onDispose) снимает геозону
 * прямо перед тем, как область гасят, — её работа не началась бы вовсе, и геозона пережила бы убранное
 * напоминание. Область не передаётся и ради размера [EditorScreen]: захваченная локальной функцией, она
 * попала бы в захват каждой лямбды экрана, что эту функцию зовёт.
 */
private fun offMain(work: () -> Unit) {
    CoroutineScope(Dispatchers.IO).launch { work() }
}

/**
 * Запись звука, которую заметка уже не примет — защиту сменили в другом окне, — отдельной заметкой с тем же заголовком
 * и под прежним ключом: второй копии звука нет.
 */
private fun Note.withOnly(block: Block, key: SecretKey?): Note {
    val body = listOf(block).encode()
    return Note(
        title = title,
        body = if (key != null) Crypto.encrypt(key, body.toByteArray()).b64() else body,
        encrypted = encrypted,
        salt = salt,
        hint = hint,
        media = block.file,
        folderId = folderId,
    )
}

/** Напоминания по месту нет — и координат тоже: хранить место, за которым не следят, незачем. */
private fun Note.withoutPlace(): Note = copy(placeLat = 0.0, placeLon = 0.0, placeRadius = 0f)

/** Напоминание у геометки [spot]. Координаты лежат в записи — под ключами пространства, как и всё. */
@Suppress("RedundantNullableReturnType")
private fun Note.withPlace(spot: Block): Note? =
    copy(placeRadius = Place.DEFAULT_RADIUS_METERS, placeLat = spot.latitude, placeLon = spot.longitude)

/** Напоминание стоит по этой геометке. */
private fun Note.remindsAt(spot: Block): Boolean =
    placeRadius > 0f && spot.type == BlockType.LOCATION && placeLat == spot.latitude && placeLon == spot.longitude

/** Что обещать, заводя напоминание по месту: без фоновых напоминаний оно живёт, только пока пространство открыто. */
internal fun placeQuestion(background: Boolean, protected: Boolean): Int = when {
    !background -> R.string.remind_place_q_open
    protected -> R.string.remind_place_q_protected
    else -> R.string.remind_place_q
}

/** Что из заметки не переживёт разметку — строками для вопроса перед переключением. */
private fun markdownLosses(blocks: List<Block>): List<Int> = listOfNotNull(
    R.string.mode_markdown_align_lost.takeIf { markdownLosesAlign(blocks) },
    R.string.mode_markdown_colour_lost.takeIf { markdownLosesColour(blocks) },
)

/** Почему напоминание по месту не встало — строка для окна. null — встало, говорить не о чем. */
private fun PlaceResult.problem(): Int? = when (this) {
    PlaceResult.OK -> null
    PlaceResult.NO_PRECISE -> R.string.remind_place_no_precise
    PlaceResult.NO_NOTIFICATIONS -> R.string.remind_place_no_notifications
    PlaceResult.FAILED -> R.string.remind_place_failed
}

/**
 * Держит в [LiveMedia] файлы редактора, в том числе ещё не сохранённые: стирание и уборка в другом
 * окне приложения их не тронут. Отдельной функцией — ради размера [EditorScreen].
 */
@Composable
private fun HoldFiles(owner: Any, held: () -> Set<String>) {
    LaunchedEffect(owner) { snapshotFlow(held).collect { LiveMedia.hold(owner, it) } }
    DisposableEffect(owner) { onDispose { LiveMedia.release(owner) } }
}
