package com.pwnall.note

import com.pwnall.note.ui.LocalNoImeLearning
import android.os.SystemClock
import android.app.ActivityManager
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.system.Os
import android.content.BroadcastReceiver
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.view.MotionEvent
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.pwnall.note.ui.CreateSecureNoteScreen
import com.pwnall.note.ui.CalendarScreen
import com.pwnall.note.ui.EditorScreen
import com.pwnall.note.ui.FoldersScreen
import com.pwnall.note.ui.GraphScreen
import com.pwnall.note.ui.Guard
import com.pwnall.note.ui.GuardScreen
import com.pwnall.note.ui.TemplatesScreen
import com.pwnall.note.ui.ListScreen
import com.pwnall.note.ui.NoImeLearning
import com.pwnall.note.ui.Outside
import com.pwnall.note.ui.MigrationScreen
import com.pwnall.note.ui.NotesTheme
import com.pwnall.note.ui.PopupButton
import com.pwnall.note.ui.PopupCancel
import com.pwnall.note.ui.PopupDialog
import com.pwnall.note.ui.SetAsideNotice
import com.pwnall.note.ui.UnsavedDialog
import com.pwnall.note.ui.SettingsScreen
import com.pwnall.note.ui.StartScreen
import com.pwnall.note.ui.SyncScreen
import com.pwnall.note.ui.TrashScreen
import com.pwnall.note.ui.UnlockNoteScreen
import com.pwnall.note.ui.VaultLockScreen
import com.pwnall.note.ui.VaultSetupScreen
import com.pwnall.note.ui.headingText
import com.pwnall.note.ui.liveStatus
import com.pwnall.note.vault.QuickAccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat

/** Сколько можно провести в своей же камере или диалоге разрешений, не переспрашивая вход. */
private const val CHILD_ACTIVITY_GRACE_MS = 5 * 60 * 1000L

internal sealed interface Screen {
    data object Start : Screen
    data object Notes : Screen
    data object Settings : Screen
    data object Trash : Screen
    data object Sync : Screen
    data object NewSecure : Screen
    data object Folders : Screen
    data object Graph : Screen
    data object Calendar : Screen
    data object Templates : Screen
    /** [start] — новая заметка из ярлыка: с чего начать; снимается, как только редактор это сделал. */
    data class Editor(val noteId: String, val key: SecretKey?, val start: QuickStart? = null) : Screen
    data class Unlock(val noteId: String) : Screen
}

/**
 * Заметка, о которой просят снаружи, по токену ([Remind.TOKEN]): с рабочего стола — открыть её, из уведомления о
 * напоминании ([reminder]) — показать наверху списка.
 */
internal data class Opened(val token: String, val reminder: Boolean)

/** Новая заметка снаружи — с виджета, плитки в шторке или ярлыка на значке — и с чего её начать. */
enum class QuickStart { NOTE, CHECKLIST, DICTATE }

/** Действия ярлыков на значке (res/xml/shortcuts.xml); новая заметка — [Widget.NEW_NOTE], как у виджета. */
internal const val NEW_CHECKLIST = "com.pwnall.note.NEW_CHECKLIST"
internal const val DICTATE = "com.pwnall.note.DICTATE"

/**
 * Намерение шлёт кто угодно, и от этого здесь ничего не зависит: заметка новая и пустая, отпирать хранилище всё равно
 * человеку, а диктовка начинается только с его касания в нашем окне и идёт через те же выбор движка, разрешение и
 * предупреждения, что и с кнопки. Фоновое приложение вывести наше окно не может (Android 10+), а продиктованное ложится
 * в нашу же заметку.
 */
private fun quickFrom(intent: Intent?): QuickStart? = when (intent?.action) {
    Widget.NEW_NOTE -> QuickStart.NOTE
    NEW_CHECKLIST -> QuickStart.CHECKLIST
    DICTATE -> QuickStart.DICTATE
    else -> null
}

/** Чужие extras — как в onCreate: нечитаемое намерение ничего не просит. */
private fun openedFrom(intent: Intent?): Opened? = runCatching {
    intent?.getStringExtra(Remind.TOKEN)?.let { Opened(it, reminder = intent.action == Remind.ACTION) }
}.getOrNull()

class MainActivity : FragmentActivity() {
    /** Заметка, которую просили открыть или показать снаружи: из уведомления или с рабочего стола. */
    private val opened = mutableStateOf<Opened?>(null)

    /** Нажали «новая заметка» на рабочем столе, в шторке или на значке. */
    private val fresh = mutableStateOf<QuickStart?>(null)

    /** Текст, присланный из другого приложения через системное «Поделиться». Тесты подкладывают сюда оборванное. */
    internal val shared = mutableStateOf<SharedContent?>(null)

    /** Присланное со снимками, где записано место съёмки: ждёт ответа человека. Рядом с [shared]: вопрос переживает замок. */
    internal val locationAsk = mutableStateOf<SharedContent?>(null)

    /** Настройки прочитаны с диска. До этого показывать нечего — см. [Prefs.warm]. */
    private val prefsReady = mutableStateOf(false)

    /** Экран заметок ([App]) собран: при уходе запирает он сам — знает про отлучки за ответом и дописывает редактор. */
    private var guarded = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Только при настоящем запуске. После поворота или возвращения из небытия система
        // отдаёт то же самое намерение снова, и «Поделиться» завело бы вторую копию той же
        // заметки, а уведомление — снова открыло бы её поверх того, что человек уже листал.
        // Так же и запуск из «Недавних» (до Android 12 корень задачи при «назад» закрывается): намерение
        // то же, давно отработанное, и напоминание снова подняло бы уже прочитанную заметку.
        val replayed = ((intent?.flags ?: 0) and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0
        if (savedInstanceState == null && !replayed) {
            // Намерение шлёт кто угодно. На Android 8–12 первое же чтение extras разбирает весь Bundle,
            // и незнакомый класс в нём бросил бы исключение прямо здесь: нечитаемое — «ничего не прислали».
            opened.value = openedFrom(intent)
            fresh.value = quickFrom(intent)
            shared.value = runCatching { sharedFrom(intent) }.getOrNull()
        } else if (savedInstanceState?.getBoolean(SHARED_WAITS) == true) {
            // Процесс убили, пока ходили за паролем: присланное заметкой ещё не стало.
            shared.value = runCatching { sharedFrom(intent) }.getOrNull()
        }
        // Процесс могли убить при открытом хранилище: закрыть его было некому, и лончер хранит прежние строки.
        if (Vault.current == null) lifecycleScope.launch(Dispatchers.IO) { runCatching { Widget.refresh(this@MainActivity) } }
        if (savedInstanceState == null) {
            // Установку модели могли прервать так, что подчистить было некому. Убираем в
            // стороне от главного потока: недособранная модель — это сотни мегабайт, а
            // deleteRecursively здесь считался бы до первого кадра. StrictMode ловил это
            // как DiskReadViolation прямо в onCreate.
            lifecycleScope.launch(Dispatchers.IO) {
                dropStagedModels(this@MainActivity)
                // Ключ быстрого входа заводится при первом запуске на телефоне с биометрией, а не при
                // включении: его существование в Keystore тогда говорит о телефоне, не о выборе человека.
                if (strongBiometricsAvailable(this@MainActivity)) QuickAccess.ensureKey()
            }
        }
        // Перенос, оборванный после точки невозврата, достирает прежнюю базу. На каждом создании, а не
        // только при настоящем запуске: после смерти процесса окно восстанавливается с savedInstanceState.
        lifecycleScope.launch(Dispatchers.IO) { runCatching { Migration.resumeWipe(applicationContext) } }
        // Настройки нужны раньше первого кадра: `appLock` и `onboarded` решают, что вообще
        // показать. Угадать их нельзя — «не заперто» на миг это показанные заметки, а
        // «заперто» на миг это замок тому, кто его не ставил. Поэтому кадр ждёт диска.
        // На повороте и при уже прогретых настройках `warm` не приостанавливается, и
        // `prefsReady` встаёт до `setContent` — ждать там нечего.
        lifecycleScope.launch {
            Prefs.warm(this@MainActivity)
            prefsReady.value = true
        }
        setContent {
            NotesTheme {
                // Пока пусто, окно показывает @color/window — тот же фон, что и при запуске,
                // и в тёмной теме тоже. На глаз ожидание неотличимо от обычного старта.
                val session by Vault.flow.collectAsState()
                val upgrade by Upgrade.state.collectAsState()
                // Только «идёт ли перенос»: его ход перерисовывает экран переноса, а не этот уровень.
                val migration = Migration.state.collectAsState()
                val migrating by remember { derivedStateOf { migration.value is Migration.State.Running } }
                // Хранилище стёрли с экрана входа (пароль забыт): экран создания — следующей перерисовкой.
                var resets by remember { mutableIntStateOf(0) }
                if (!prefsReady.value) return@NotesTheme
                // На корне, а не в App: вход, создание хранилища и перенос идут без сеанса, и FLAG_SECURE с защитой
                // от чужих окон поверх иначе не встали бы на самом важном пароле.
                WindowGuard(this@MainActivity, Prefs(this@MainActivity))
                val open = session
                // Боком вырез камеры и кнопки навигации — сбоку. Отступ от них один на все экраны: своего у многих нет.
                Box(
                    Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                ) {
                    when {
                        // Без открытого пространства базы нет: при прежней базе — перенос в хранилище, потом
                        // пароль, на первом запуске — его создание.
                        open == null -> key(resets) {
                            when {
                                // Экран переноса держится, пока перенос идёт: после точки невозврата прежняя база
                                // достирается уже при data_version = 2, когда Vault.exists истинно. Вызов один на оба
                                // условия — введённое на экране переживает неудачную попытку. Перенос, сорвавшийся в
                                // самом конце, перерисовывает этот уровень через migrating, и появляется вход.
                                Vault.needsMigration(this@MainActivity) || migrating -> MigrationScreen()
                                Vault.exists(this@MainActivity) ->
                                    VaultLockScreen(this@MainActivity, Prefs(this@MainActivity)) { resets++ }
                                else -> VaultSetupScreen()
                            }
                        }
                        // Новое пространство — новая вьюмодель и новая композиция: от прежнего не остаётся ничего.
                        else -> key(open.id) {
                            val saveFailure by open.persist.error.collectAsState()
                            // Перенос данных новой версии идёт своей дорогой, не завися от жизни этого окна,
                            // но только с открытой базой. Заметки показываются после него.
                            LaunchedEffect(open.id) { Upgrade.start(this@MainActivity) }
                            when (val step = upgrade) {
                                // Полосы ошибок — под строкой состояния, а не под её значками. Отступ тогда забирает
                                // столбец: экраны ниже его уже не повторят.
                                Upgrade.State.Ready -> Column(
                                    Modifier.fillMaxSize().then(
                                        if (open.damaged || saveFailure != null) Modifier.statusBarsPadding() else Modifier
                                    )
                                ) {
                                    // Не выше трети окна: в низком полосы крупным шрифтом не оставили бы самому экрану ничего.
                                    val third = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() } / 3
                                    if (open.damaged || saveFailure != null) Column(Modifier.heightIn(max = third).verticalScroll(rememberScrollState())) {
                                        if (open.damaged) {
                                            Text(stringResource(R.string.vault_records_damaged), color = MaterialTheme.colorScheme.error,
                                                modifier = Modifier.fillMaxWidth().padding(12.dp).liveStatus())
                                            // Первая же правка чинит запись настроек, а сказать о них надо до конца сеанса.
                                            if (remember { Records.PREFS_ID in open.unreadableRecords }) {
                                                Text(stringResource(R.string.vault_settings_damaged), color = MaterialTheme.colorScheme.error,
                                                    modifier = Modifier.fillMaxWidth().padding(12.dp).liveStatus())
                                            }
                                        }
                                        if (saveFailure != null) {
                                            // Сбой записи всплывает посреди работы — TalkBack скажет о нём, не дожидаясь, пока полосу найдут.
                                            Text(stringResource(R.string.vault_save_failed), color = MaterialTheme.colorScheme.error,
                                                modifier = Modifier.fillMaxWidth().padding(12.dp).liveStatus())
                                        }
                                    }
                                    DisposableEffect(Unit) {
                                        guarded = true
                                        onDispose { guarded = false }
                                    }
                                    App(this@MainActivity, viewModel(key = open.id), open.slot, opened, fresh, shared, locationAsk)
                                }
                                Upgrade.State.Broken -> UpgradeFailed { Upgrade.start(this@MainActivity) }
                                is Upgrade.State.Running -> if (step.migrating) UpgradeProgress(step)
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        Remind.windowShown(true)
    }

    override fun onPause() {
        Remind.windowShown(false)
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        // Хранилище уже открыто, а экрана заметок ещё нет (собирается первый кадр, идёт [Upgrade]): запереть больше
        // некому. Открытие, которое ещё не закончилось, проверяет окно само ([Vault.unlock]).
        val session = Vault.current ?: return
        if (guarded || !Prefs(this).appLock) return
        lifecycleScope.launch { withContext(NonCancellable) { Vault.lock(session) } }
    }

    /** Приложение уже открыто, а нажали на другое уведомление — экран должен переехать. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        opened.value = openedFrom(intent)
        fresh.value = quickFrom(intent)
        // Присланное раньше ещё ждёт входа: напоминание, виджет и плитка его не отменяют — ни здесь, ни в намерении, из
        // которого его прочтёт пересозданное окно.
        // shortcut: ждёт одно — новое присланное заменяет прежнее; понадобится — держать список.
        val sent = runCatching { sharedFrom(intent) }.getOrNull()
        if (sent == null && shared.value != null) return
        setIntent(intent)
        shared.value = sent
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        // Только начатое без пространства: оборванное замком доводится в своём ([SharedContent.space]), а его здесь не помнят.
        outState.putBoolean(SHARED_WAITS, shared.value?.let { it.space == null } == true)
    }

    /** Касание сквозь чужое окно поверх экрана ввода секрета до экрана не доходит ([Guard.blocks]). */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean = Guard.blocks(this, ev) || super.dispatchTouchEvent(ev)
}

private const val SHARED_WAITS = "shared_waits"

/**
 * Что прислали снаружи: текст, ссылка и вложения. Любое поле может быть пустым. [space] — ячейка
 * пространства, где запись началась и где её оборвал замок: доводится она только там. Присланное
 * без открытого хранилища её не имеет и ложится в то пространство, которое откроют (RFC 8.5).
 */
data class SharedContent(
    val subject: String,
    val text: String,
    val streams: List<android.net.Uri>,
    val space: Int? = null,
    /** Убрать ли место съёмки из снимков; null — ещё не спрашивали ([NotesVm.sharedHasLocation]). */
    val stripLocation: Boolean? = null,
)

/**
 * Разбирает намерение системного «Поделиться». Принимаем и текст, и файлы, и то и другое сразу:
 * браузер шлёт заголовок вместе со ссылкой, галерея — одну или несколько картинок.
 */
private fun sharedFrom(intent: Intent?): SharedContent? {
    if (intent == null) return null
    if (intent.action != Intent.ACTION_SEND && intent.action != Intent.ACTION_SEND_MULTIPLE) return null
    val streams = when (intent.action) {
        Intent.ACTION_SEND -> listOfNotNull(intent.getParcelableExtraCompat<android.net.Uri>(Intent.EXTRA_STREAM))
        else -> intent.getParcelableArrayListExtraCompat<android.net.Uri>(Intent.EXTRA_STREAM).orEmpty()
    }
    // Текст с оформлением — CharSequence, а не String: getStringExtra молча отдал бы null.
    val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty()
    val subject = intent.getCharSequenceExtra(Intent.EXTRA_SUBJECT)?.toString().orEmpty()
    if (text.isBlank() && subject.isBlank() && streams.isEmpty()) return null
    return SharedContent(subject, text, streams)
}

private inline fun <reified T : android.os.Parcelable> Intent.getParcelableExtraCompat(name: String): T? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        getParcelableExtra(name, T::class.java)
    } else {
        @Suppress("DEPRECATION")
        getParcelableExtra(name) as? T
    }

private inline fun <reified T : android.os.Parcelable> Intent.getParcelableArrayListExtraCompat(
    name: String,
): List<T>? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
    getParcelableArrayListExtra(name, T::class.java)
} else {
    // Без класса элементы не проверены: чужой объект в списке уронил бы запись заметки.
    @Suppress("DEPRECATION")
    getParcelableArrayListExtra<android.os.Parcelable>(name)?.filterIsInstance<T>()
}

/**
 * «Поделиться» читает ссылку нашими правами: file:// в собственные файлы положил бы во вложение базу,
 * настройки и расшифрованные копии. Свои файлы узнаём по владельцу, а не по пути: путей-синонимов
 * (/data/user/N, /proc/self, символьные ссылки) не перечислить. Не прочли владельца — не берём.
 *
 * Здесь — отказ сразу: приложение с открытой для нас папкой ещё может подменить ссылку до чтения, поэтому владельца
 * уже открытого файла сверяет чтение ([NotesVm.openShared]).
 */
private fun ownFile(uri: android.net.Uri): Boolean = uri.scheme == ContentResolver.SCHEME_FILE &&
    runCatching { Os.stat(uri.path.orEmpty()).st_uid == Process.myUid() }.getOrDefault(true)

@Composable
private fun App(
    activity: FragmentActivity,
    vm: NotesVm,
    space: Int,
    opened: MutableState<Opened?>,
    fresh: MutableState<QuickStart?>,
    shared: MutableState<SharedContent?>,
    locationAsk: MutableState<SharedContent?>,
) {
    val scope = rememberCoroutineScope()
    val prefs = vm.prefs
    // Стопка экранов и замок живут во вьюмодели, а не в композиции: поворот пересоздаёт
    // activity, и `remember` вернул бы человека к списку заметок с любого экрана. Ключи
    // открытых защищённых заметок отсюда по-прежнему снимает наблюдатель ON_STOP ниже,
    // поэтому поворот их не переживают — уходит только лишняя потеря места.
    var stack by vm.stack

    // Заметка из уведомления или с рабочего стола — по токену: он значит что-то только в своём
    // пространстве, чужой просто открывает список. С рабочего стола заметка открывается; защищённую сначала надо
    // отпереть, поэтому она уходит на тот же экран ввода пароля, что и при обычном открытии. Уведомление о
    // напоминании ведёт к списку: заметка там наверху и пульсирует, пока её не откроют, — так же, как после
    // нейтрального «Напоминания», которое её не называет.
    LaunchedEffect(opened.value) {
        val open = opened.value ?: return@LaunchedEffect
        val note = vm.noteIdOf(open.token)?.let { vm.byId(it) }
        // Напоминание не из этого пространства ждёт в окне следующего: открыли сначала другое (при свидетелях,
        // например), а потом своё — заметка будет наверху и там. Здесь токен не значит ничего и не оставляет следа.
        if (note == null && open.reminder) return@LaunchedEffect
        // Ключ эффекта снимаем только после запроса: снятый раньше, он отменял эффект посреди него.
        opened.value = null
        // Уведомление могло пережить удаление заметки: из корзины её не открываем.
        if (note == null || note.deletedAt != 0L) return@LaunchedEffect
        if (open.reminder) {
            vm.attend(note.id, place = open.token != vm.token(note.id))
            // Поиск, оставшийся с прошлого раза, спрятал бы её: наверху она только в обычном списке.
            vm.onQuery("")
            stack = listOf(Screen.Notes)
        } else {
            stack = listOf(Screen.Notes) + if (note.encrypted) Screen.Unlock(note.id) else Screen.Editor(note.id, null)
        }
    }

    LaunchedEffect(fresh.value) {
        val start = fresh.value ?: return@LaunchedEffect
        fresh.value = null
        // Вошли мимо приветствия: в следующий раз оно уже ни к чему.
        prefs.onboarded = true
        stack = listOf(
            Screen.Notes,
            Screen.Editor(java.util.UUID.randomUUID().toString(), null, start.takeIf { it != QuickStart.NOTE }),
        )
    }

    // Как и оборванная запись ниже, вопрос ждёт входа в своё пространство.
    locationAsk.value?.takeIf { it.space == space }?.let { pending ->
        fun answer(strip: Boolean) {
            locationAsk.value = null
            shared.value = pending.copy(stripLocation = strip)
        }
        // Мимо окна или «Назад» — без ответа: убираем, как безопаснее.
        PopupDialog(
            icon = R.drawable.ic_photo,
            title = stringResource(R.string.shared_location_title),
            message = stringResource(R.string.shared_location_msg),
            onDismiss = { answer(true) },
        ) {
            PopupCancel(stringResource(R.string.shared_location_keep)) { answer(false) }
            PopupButton(stringResource(R.string.shared_location_remove), MaterialTheme.colorScheme.primary) { answer(true) }
        }
    }

    // Текст из чужого приложения. Заметка создаётся сразу и открывается — так человек видит,
    // что именно сохранилось, и может дописать своё, не выходя из потока.
    LaunchedEffect(shared.value) {
        val content = shared.value ?: return@LaunchedEffect
        // Вьюмодель уже остановил замок: присланное ждёт следующего входа, а не гоняется по кругу.
        if (!vm.viewModelScope.isActive) return@LaunchedEffect
        // Оборванное замком доводится только в своём пространстве ([space] — ячейка сеанса этого окна): начатое
        // в B не ложится в A и не открывается там. Ждёт входа в своё в этом же окне; закрыли окно — пропало.
        if (content.space != null && content.space != space) return@LaunchedEffect
        // Ключ снимаем сразу — иначе после замка то же «Поделиться» завело бы вторую заметку. Снятый
        // ключ отменит эффект на ближайшем кадре, поэтому запись и переход доводятся до конца сами.
        shared.value = null
        withContext(NonCancellable) {
            val streams = withContext(Dispatchers.IO) { content.streams.filterNot(::ownFile) }
            if (content.text.isBlank() && content.subject.isBlank() && streams.isEmpty()) return@withContext
            // В снимках записано место съёмки — решает человек; ответ вернёт присланное сюда же, уже с решением.
            if (content.stripLocation == null && vm.sharedHasLocation(streams)) {
                locationAsk.value = content.copy(streams = streams, space = space)
                return@withContext
            }
            val note = try {
                vm.noteFromShared(content.subject, content.text, streams, content.stripLocation ?: true)
            } catch (e: CancellationException) {
                // Запись отменил замок вместе с вьюмоделью: присланное ждёт входа в это же пространство, а не
                // пропадает и не уходит в то, которое откроют следующим.
                // shortcut: отмена, пришедшая уже после записи заметки, заведёт после входа вторую копию.
                if (shared.value == null) shared.value = content.copy(space = space)
                throw e
            }
            stack = listOf(Screen.Notes, Screen.Editor(note.id, null))
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        // Keys of open encrypted notes never survive a trip to the background. С замком закрывается
        // и хранилище: ключи пространства обнуляются, база в памяти исчезает, экран входа — следующий кадр.
        fun closeSecrets() {
            vm.closings++
            // Настройка, а не копия этой вьюмодели: замок могли включить в другом окне.
            if (vm.prefs.appLock) {
                stack = listOf(Screen.Notes)
                val session = Vault.current
                session?.leaving = true
                activity.lifecycleScope.launch {
                    withContext(NonCancellable) {
                        vm.flushSaves()
                        // Писатели этого окна останавливаются до последнего flush и закрытия Room.
                        activity.viewModelStore.clear()
                        // Замок и сам отменяет и дожидается всех клиентов сеанса ([Vault.attach]), в том числе
                        // вьюмодели второго окна, и только потом пишет последнее и закрывает Room.
                        if (session != null) Vault.lock(session)
                    }
                }
                return
            }
            stack = stack.filterNot { it is Screen.Editor && it.key != null }.ifEmpty { listOf(Screen.Notes) }
        }
        val observer = LifecycleEventObserver { _, event ->
            // И на ON_START: ответ выбора файла приходит раньше ON_RESUME, и выгрузка, начатая до долгой отлучки,
            // иначе успела бы взять скрытые заметки. На ON_RESUME — для окон разрешений, после которых нет ON_START.
            if (event == Lifecycle.Event.ON_START || event == Lifecycle.Event.ON_RESUME) {
                // Отлучка в камеру или в системный диалог не снимает защиту навсегда: если возвращение
                // затянулось, защищённая заметка закрывается, а с замком закрывается и приложение.
                if (vm.trip.resumed(SystemClock.elapsedRealtime(), CHILD_ACTIVITY_GRACE_MS, SystemClock.uptimeMillis())) closeSecrets()
            }
            // Уход засекаем по паузе, а не по остановке: системный выбор фото — полупрозрачное
            // окно поверх нас, остановки при нём нет, и время тянулось бы с прошлого ухода.
            if (event == Lifecycle.Event.ON_PAUSE) {
                vm.trip.paused(SystemClock.elapsedRealtime(), SystemClock.uptimeMillis())
                activity.lifecycleScope.launch { withContext(NonCancellable) { vm.flushSaves() } }
            }
            // Флаг ставят только походы за ответом в заметку (снимок, файл, разрешение): «Поделиться»,
            // ссылка и «Открыть в…» уводят к чужим, и заметка запирается как при любом уходе.
            if (event == Lifecycle.Event.ON_STOP && !vm.awaitingResult) closeSecrets()
            // Ответа ждёт только верхний экран; расшифрованные заметки под ним запираются как при любом уходе.
            if (event == Lifecycle.Event.ON_STOP && vm.awaitingResult) {
                stack = stack.dropLast(1).filterNot { it is Screen.Editor && it.key != null } + stack.last()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        // Экран погас, пока заметка ждёт ответа (снимок, файл): возвращение — как после долгой отлучки. Иначе
        // пять минут взявший телефон (без блокировки экрана — любой) кнопкой «Назад» видел бы защищённую заметку.
        // SCREEN_ON — о том же: опоздавшие вести Android 14 сводит в последнюю, а загорается только погасший.
        val screenOff = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (vm.trip.screenOff(SystemClock.elapsedRealtime())) closeSecrets()
            }
        }
        val dark = IntentFilter(Intent.ACTION_SCREEN_OFF).apply { addAction(Intent.ACTION_SCREEN_ON) }
        ContextCompat.registerReceiver(activity, screenOff, dark, ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            activity.unregisterReceiver(screenOff)
        }
    }

    fun push(screen: Screen) {
        stack = stack + screen
    }

    fun pop() {
        stack = if (stack.size > 1) stack.dropLast(1) else stack
    }

    fun replace(screen: Screen) {
        stack = stack.dropLast(1) + screen
    }

    BackHandler(enabled = stack.size > 1) { pop() }
    AskBeforeLeaving(activity, atRoot = stack.size == 1)
    SetAsideNotice(prefs)

    // Планшет и раскрытый складной: список слева, заметка справа — канонический list-detail Material 3, с 840dp.
    val twoPane = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() } >= TWO_PANE
    // В списке выбрали другую заметку, пока эта открыта: сначала её закрывает сам редактор — сохраняет, убирает
    // пустую, — и только его «назад» открывает выбранную.
    var switchTo by remember { mutableStateOf<Switch?>(null) }

    fun show(detail: Screen) {
        val next = stackFor(stack, detail, twoPane)
        if (next == null) switchTo = Switch(detail) else stack = next
    }

    @Composable
    fun Pane(screen: Screen) {
        when (screen) {
            Screen.Start -> StartScreen {
                prefs.onboarded = true
                stack = listOf(Screen.Notes)
            }

            Screen.Notes -> ListScreen(
                vm = vm,
                onOpen = { note -> show(if (note.encrypted) Screen.Unlock(note.id) else Screen.Editor(note.id, null)) },
                onCreate = { secure ->
                    if (secure) {
                        push(Screen.NewSecure)
                    } else {
                        scope.launch {
                            val note = Note(folderId = vm.filter.folderId.orEmpty())
                            vm.put(note)
                            show(Screen.Editor(note.id, null))
                        }
                    }
                },
                onSettings = { push(Screen.Settings) },
                onFolders = { push(Screen.Folders) },
                onGraph = { push(Screen.Graph) },
                onCalendar = { push(Screen.Calendar) },
                onTemplates = { push(Screen.Templates) },
            )

            Screen.Folders -> FoldersScreen(
                vm,
                onPick = { folderId ->
                    vm.filter = vm.filter.copy(folderId = folderId)
                    pop()
                },
            ) { pop() }

            Screen.Graph -> GraphScreen(
                vm,
                onOpen = { id ->
                    scope.launch {
                        val note = vm.byId(id) ?: return@launch
                        push(if (note.encrypted) Screen.Unlock(note.id) else Screen.Editor(note.id, null))
                    }
                },
            ) { pop() }

            Screen.Calendar -> CalendarScreen(
                vm,
                onOpen = { note ->
                    push(if (note.encrypted) Screen.Unlock(note.id) else Screen.Editor(note.id, null))
                },
            ) { pop() }

            Screen.Templates -> TemplatesScreen(
                vm,
                onUse = { template ->
                    scope.launch {
                        val note = vm.newFromTemplate(template)
                        replace(if (note.encrypted) Screen.Unlock(note.id) else Screen.Editor(note.id, null))
                    }
                },
            ) { pop() }

            Screen.Settings -> SettingsScreen(
                vm,
                activity,
                onSync = { push(Screen.Sync) },
                onTrash = { push(Screen.Trash) },
            ) { pop() }

            Screen.Trash -> TrashScreen(vm) { pop() }

            Screen.Sync -> SyncScreen(vm, activity) { pop() }

            Screen.NewSecure -> CreateSecureNoteScreen(
                onBack = { pop() },
                onCreate = { title, password, hint, bio ->
                    val before = vm.closings
                    val salt = Crypto.newNoteSalt()
                    val key = withContext(Dispatchers.Default) { Crypto.noteKey(password, salt) }
                    val note = Note(
                        title = title,
                        folderId = vm.filter.folderId.orEmpty(),
                        encrypted = true,
                        hint = hint,
                        salt = salt,
                        body = Crypto.encrypt(key, listOf(Block()).encode().toByteArray()).b64(),
                    )
                    var wrapped: String? = null
                    if (bio) {
                        val cipher = withContext(Dispatchers.IO) { BioKey.encryptCipher() }
                        val authed = cipher?.let { bioCipher(activity, activity.getString(R.string.confirm_identity), it) }
                        // Ключ под отпечаток не завернулся (телефон заперли посреди запроса) — заметка
                        // всё равно создаётся, открывается паролем.
                        wrapped = authed?.let { runCatching { BioKey.wrap(it, key.encoded) }.getOrNull() }
                    }
                    // Обёртка ключа лежит в самой заметке — под ключами пространства, а не в настройках.
                    val saved = note.copy(bioUnlock = wrapped != null, bioWrapped = wrapped.orEmpty())
                    vm.put(saved)
                    // Ушли, пока выводился ключ: открытой защищённая заметка фон не переживает и новой.
                    if (vm.closings == before) replace(Screen.Editor(saved.id, key)) else pop()
                },
            )

            // Ключ по заметке: переход из одной заметки в другую обязан поднять редактор заново.
            // Без него composable остаётся тем же, и заметка приезжает поверх прежней — с её текстом.
            // Смена ключа шифрования заметку не меняет, поэтому экран при ней и не пересоздаётся.
            is Screen.Editor -> key(screen.noteId) {
                // Расшифрованная заметка: ни снимков экрана и миниатюры в «Недавних», ни обучения клавиатуры.
                GuardScreen(secure = screen.key != null)
                NoImeLearning(screen.key != null || LocalNoImeLearning.current) {
                    EditorScreen(
                        vm,
                        screen.noteId,
                        screen.key,
                        // Начали — ярлык исполнен: вернувшись в заметку из настроек, диктовку заново не запускаем.
                        outside = Outside(
                            start = screen.start,
                            onStarted = { if (stack.lastOrNull() == screen) replace(screen.copy(start = null)) },
                            leave = switchTo,
                            onStay = { switchTo = null },
                        ),
                        onSettings = { push(Screen.Settings) },
                        onOpenNote = { id ->
                            // Ссылка заметки на саму себя: она уже на экране, а вторая в стопке лишь просила бы уйти дважды.
                            if (id != screen.noteId) scope.launch {
                                val target = vm.byId(id) ?: return@launch
                                push(if (target.encrypted) Screen.Unlock(target.id) else Screen.Editor(target.id, null))
                            }
                        },
                        // Защиту сняли или поставили: экран тот же, ключ на нём другой. Ушли посреди этого из защищённой
                        // заметки — её в стопке уже нет, и на её месте лежит список.
                        onRekey = { fresh ->
                            if ((stack.lastOrNull() as? Screen.Editor)?.noteId == screen.noteId) replace(Screen.Editor(screen.noteId, fresh))
                        },
                    ) {
                        pop()
                        switchTo?.let { stack = listOf(Screen.Notes, it.target) }
                        switchTo = null
                    }
                }
            }

            is Screen.Unlock -> {
                var note by remember(screen.noteId) { mutableStateOf<Note?>(null) }
                LaunchedEffect(screen.noteId) { note = vm.byId(screen.noteId) }
                note?.let { target ->
                    UnlockNoteScreen(
                        note = target,
                        canUseBio = target.bioUnlock && target.bioWrapped.isNotEmpty() && strongBiometricsAvailable(activity),
                        onBack = { pop() },
                        onPassword = { password ->
                            val before = vm.closings
                            // Соль и тело приезжают и в чужой копии: битые — это «не тот пароль», а не падение.
                            val key = withContext(Dispatchers.Default) {
                                runCatching { Crypto.noteKey(password, target.salt).takeIf { Crypto.decrypt(it, target.body.unb64()) != null } }.getOrNull()
                            }
                            if (key != null) {
                                // Заметка прежнего формата — переводим на нынешний, пока пароль в руках. Не вышло
                                // (кончилось место) — откроется и так, а перевод повторится в следующий раз.
                                runCatching { withContext(NonCancellable) { vm.upgradeSalt(target, password, key) } }
                                // Проверка идёт без отмены ([com.pwnall.note.ui.counted]): ушли с экрана, пока
                                // выводился ключ, — заметку поверх того, что сверху теперь, не открываем.
                                // Уходили из приложения — тоже, даже если уже вернулись: вернуться мог и другой.
                                if (stack.lastOrNull() == screen && vm.closings == before) {
                                    replace(Screen.Editor(target.id, key))
                                }
                            }
                            key != null
                        },
                        onBio = {
                            val before = vm.closings
                            val blob = target.bioWrapped.ifEmpty { null }
                            val raw = blob?.let { BioKey.decryptCipher(it) }
                                ?.let { bioCipher(activity, activity.getString(R.string.open_note), it) }
                                ?.let { BioKey.unwrap(it, blob) }
                            // Ключ из-под отпечатка должен открывать заметку: устаревший (заметку сменили в
                            // другом окне или на другом телефоне) — значит, входить паролем. Битое тело — тоже.
                            val key = raw?.let { SecretKeySpec(it, "AES") }?.takeIf {
                                withContext(Dispatchers.Default) { runCatching { Crypto.decrypt(it, target.body.unb64()) }.getOrNull() } != null
                            }
                            raw?.fill(0)
                            // Уходили, пока система спрашивала отпечаток, — как с паролем: вернуться мог и другой.
                            if (key != null && stack.lastOrNull() == screen && vm.closings == before) replace(Screen.Editor(target.id, key))
                            key != null
                        },
                        prefs = prefs,
                    )
                }
            }
        }
    }

    val top = stack.last()
    val split = twoPane && (top == Screen.Notes || top is Screen.Editor || top is Screen.Unlock)
    // Верхний экран рисуется всегда из одного и того же места — и в одну панель, и в две. Иначе смена ширины
    // (телефон повернули боком, вернувшись из камеры) пересоздавала бы редактор: снимок, которого он ждал,
    // выбрасывался, а ответ камеры приходил новому редактору, который о нём не знает.
    // В секретном пространстве клавиатура не учится нигде (RFC 12.2), а не только в защищённой заметке.
    NoImeLearning(remember(space) { (Vault.current?.level ?: 0) > 0 }) {
        Row(Modifier.fillMaxSize()) {
            if (split) {
                Box(Modifier.weight(LIST_PANE_WEIGHT)) { Pane(Screen.Notes) }
                VerticalDivider()
            }
            Box(Modifier.weight(if (split) 1f - LIST_PANE_WEIGHT else 1f)) {
                if (split && top == Screen.Notes) NoNoteChosen() else Pane(top)
            }
        }
    }
}

/** «Назад» из приложения, пока диск не принимает правки: сначала вопрос ([UnsavedDialog]). */
@Composable
private fun AskBeforeLeaving(activity: FragmentActivity, atRoot: Boolean) {
    val session = Vault.current ?: return
    val scope = rememberCoroutineScope()
    val failure by session.persist.error.collectAsState()
    var asking by remember { mutableStateOf(false) }
    BackHandler(enabled = atRoot && failure != null) {
        // Место могло освободиться: сначала ещё одна попытка, и только потом вопрос.
        scope.launch { if (session.persist.flush()) activity.moveTaskToBack(true) else asking = true }
    }
    if (asking) UnsavedDialog(onStay = { asking = false }) {
        asking = false
        activity.moveTaskToBack(true)
    }
}

/** Ширина окна, с которой список и заметка стоят рядом: «expanded» в классах размеров окна Material 3. */
private val TWO_PANE = 840.dp

/** Доля списка в двух панелях. */
private const val LIST_PANE_WEIGHT = 0.4f

/**
 * Стопка после выбора заметки в списке: на телефоне — поверх, на планшете — вместо той, что справа. null — справа
 * открыт редактор, и сначала заметку закрывает он сам ([Switch]).
 */
internal fun stackFor(stack: List<Screen>, detail: Screen, twoPane: Boolean): List<Screen>? {
    val top = stack.last()
    return when {
        !twoPane -> stack + detail
        top is Screen.Editor && detail is Screen.Editor && top.noteId == detail.noteId -> stack
        top is Screen.Editor -> null
        else -> listOf(Screen.Notes, detail)
    }
}

/** Запрос открыть заметку вместо той, что открыта справа. Не data class: повторный выбор — новый запрос. */
internal class Switch(val target: Screen)

/** Правая панель, пока заметку не выбрали. */
@Composable
private fun NoNoteChosen() = Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface), contentAlignment = Alignment.Center) {
    Text(
        stringResource(R.string.pick_note_hint),
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(24.dp),
    )
}

/**
 * Флаги окна: снимки экрана, миниатюра в «Недавних», чужие окна поверх. Настройка «Скрывать в
 * недавних» решает за всё приложение, а экраны с секретом ([Guard]) закрываются и без неё.
 * Отдельной функцией: смена [Guard] пересобирает только её, а не весь [App].
 */
@Composable
private fun WindowGuard(activity: FragmentActivity, prefs: Prefs) {
    // Настройку могли переключить в другом окне приложения — его открывает «Поделиться», и вьюмодель
    // там своя. Настройки пространства в процессе одни ([SpacePrefs]): читаем их заново на каждое изменение.
    val space = Vault.current
    val spacePrefs = space?.prefs
    val snapshot by (spacePrefs?.flow ?: kotlinx.coroutines.flow.MutableStateFlow(emptyMap())).collectAsState()
    // Умолчание у каждого пространства своё: в секретном скрыто, даже если настройки обоих пусты и равны.
    val hide = remember(space, snapshot) { prefs.hideInRecents }
    val secure = hide || Guard.secure.intValue > 0
    // Не LaunchedEffect: окно должно стать защищённым раньше, чем диалог поверх сверит с ним свой флаг.
    DisposableEffect(secure) {
        if (secure) {
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            activity.setRecentsScreenshotEnabled(!secure)
        }
        onDispose { }
    }
    // Только при открытом сеансе: замок не возвращает в «Недавние» задачу, которую спрятало секретное пространство.
    if (spacePrefs != null) LaunchedEffect(hide) {
        activity.getSystemService(ActivityManager::class.java)?.appTasks?.forEach {
            runCatching { it.setExcludeFromRecents(hide) }
        }
    }
    val noOverlay = Guard.noOverlay.intValue > 0
    LaunchedEffect(noOverlay) {
        // Системный фильтр — за своим (MainActivity.dispatchTouchEvent), который ещё и объясняет, в чём дело.
        activity.window.decorView.filterTouchesWhenObscured = noOverlay
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) activity.window.setHideOverlayWindows(noOverlay)
    }
}

/** Перенос данных при первом запуске новой версии: сколько разобрано и что ждать. */
@Composable
private fun UpgradeProgress(step: Upgrade.State.Running) {
    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding()
            .verticalScroll(rememberScrollState()).padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(stringResource(R.string.upgrading), style = MaterialTheme.typography.titleMedium, modifier = Modifier.headingText())
        Spacer(Modifier.height(16.dp))
        if (step.total > 0) {
            LinearProgressIndicator(progress = { step.done.toFloat() / step.total }, Modifier.fillMaxWidth())
        } else {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
}

/** База не открылась: показать нечего, но и терять нечего — перенос можно повторить. */
@Composable
private fun UpgradeFailed(retry: () -> Unit) {
    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding()
            .verticalScroll(rememberScrollState()).padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(stringResource(R.string.upgrade_failed), textAlign = TextAlign.Center, modifier = Modifier.liveStatus())
        Spacer(Modifier.height(16.dp))
        Button(onClick = retry) { Text(stringResource(R.string.upgrade_retry)) }
    }
}
