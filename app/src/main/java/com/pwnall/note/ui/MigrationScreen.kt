package com.pwnall.note.ui

import android.os.StatFs
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.pwnall.note.Alarms
import com.pwnall.note.Migration
import com.pwnall.note.Prefs
import com.pwnall.note.R
import com.pwnall.note.vault.Container
import com.pwnall.note.vault.PlainSecret
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Сколько свободного места [Migration] требует под резерв [reserve]: та же сумма, что в его проверке перед стройкой.
 *
 * shortcut: сумма повторена здесь, а не взята у [Migration] — меняя одну, поменять и другую.
 */
private fun migrationDisk(legacy: Migration.Legacy, reserve: Long): Long =
    Container.HEADER_BYTES + reserve + legacy.bytes / 5 + (16L shl 20)

/**
 * Резерв переноса — тот же стартовый, что у нового хранилища ([START_RESERVE]), без вопроса человеку; не помещается
 * на телефоне — меньший. Данным больше места — перенос растит хранилище сам ([Vault.diskRoom]).
 */
private fun migrationReserve(legacy: Migration.Legacy, free: Long): Long =
    START_RESERVE.takeIf { migrationDisk(legacy, it) <= free } ?: SMALL_RESERVE

private enum class MigrationStep { Intro, Mode, Recovery, Secret }

/**
 * Перенос прежних заметок в зашифрованное хранилище (RFC 9.2) — тем же путём, что первый запуск: сначала что это за
 * обновление, потом режим ползунком. Обычный — код восстановления, и хранилище открывается само ([PlainSecret]);
 * защищённый — ПИН или пароль и, по желанию, второе пространство для скрытых (и защищённых) заметок. Перенос идёт в
 * своей области: поворот и уход с экрана его не прерывают, только смерть процесса — и тогда он начнётся заново.
 */
@Composable
fun MigrationScreen() {
    GuardScreen(secure = true, noOverlay = true)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { Prefs(context) }
    val legacy by produceState<Migration.Legacy?>(null) { value = Migration.inspect(context) }
    val state by Migration.state.collectAsState()
    var step by remember { mutableStateOf(MigrationStep.Intro) }
    var secure by remember { mutableStateOf<Boolean?>(null) }
    val draft = remember { SecretDraft() }
    val second = remember { SecretDraft() }
    var recovery by remember { mutableStateOf<CharArray?>(null) }
    var separate by remember { mutableStateOf(false) }
    var encryptedToo by remember { mutableStateOf(false) }
    // Перед переносом — работа с Keystore (секрет обычного режима): пока она идёт, кнопка занята.
    var preparing by remember { mutableStateOf(false) }
    var sealFailed by remember { mutableStateOf(false) }
    // Режим последней попытки: её ошибка не показывается на шаге другого режима.
    var tried by remember { mutableStateOf<Boolean?>(null) }
    val free = remember { runCatching { StatFs(context.filesDir.path).availableBytes }.getOrDefault(0L) }
    LaunchedEffect(legacy) {
        legacy?.let {
            separate = it.hidden > 0 || it.duress
            encryptedToo = it.duress || (it.offerSecond && it.hidden == 0)
        }
    }
    val reserve = legacy?.let { migrationReserve(it, free) } ?: SMALL_RESERVE
    val running = state is Migration.State.Running
    val busy = running || preparing
    // Перенос идёт десятки секунд: резерв пишется целиком, Argon2id — дважды. Погасший экран запер бы
    // телефон посреди него, а прежний ключ Keystore для мест защищённых заметок открывается только на отпертом.
    val view = LocalView.current
    val window = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(view, running) {
        view.keepScreenOn = running
        onDispose { view.keepScreenOn = false }
    }

    /**
     * Обычный режим: секрет — раньше хранилища, как при первом запуске: умри приложение после точки невозврата,
     * хранилище уже откроется само. [dropPlaces] — только по кнопке под ошибкой: человек согласился потерять места.
     */
    fun startPlain(dropPlaces: Boolean) {
        val code = recovery ?: return
        if (busy) return
        preparing = true
        sealFailed = false
        tried = false
        scope.launch {
            val sealed = withContext(Dispatchers.IO) { runCatching { prefs.plainSecret = PlainSecret.seal(code) }.isSuccess }
            preparing = false
            if (!sealed) {
                sealFailed = true
                return@launch
            }
            prefs.pinLock = false
            Migration.start(context, code.copyOf(), null, false, (reserve / Container.BLOCK).toInt(), dropPlaces, window)
        }
    }

    fun startSecure(dropPlaces: Boolean) {
        draft.error = draft.validate()
        if (separate) second.error = second.validate()
        if (draft.error != null || (separate && second.error != null) || busy) return
        val secret = draft.secret.toCharArray()
        val other = if (separate) second.secret.toCharArray() else null
        val pin = draft.pinMode
        val toSecond = separate && encryptedToo
        preparing = true
        tried = true
        scope.launch {
            // Секрет обычного режима от брошенной попытки открыл бы хранилище без пароля: он уходит до переноса.
            withContext(Dispatchers.IO) {
                if (prefs.plainSecret != null) {
                    prefs.plainSecret = null
                    PlainSecret.drop()
                }
            }
            prefs.pinLock = pin
            preparing = false
            Migration.start(context, secret, other, toSecond, (reserve / Container.BLOCK).toInt(), dropPlaces, window)
        }
    }

    // Ошибка прошлой попытки — только на шаге её режима; ход переноса — всегда.
    val shownState = if (state is Migration.State.Failed && tried != secure) Migration.State.Idle else state

    fun start(dropPlaces: Boolean = false) = if (secure == true) startSecure(dropPlaces) else startPlain(dropPlaces)

    fun back() {
        if (busy) return
        step = when (step) {
            MigrationStep.Recovery -> {
                recovery?.fill('\u0000')
                recovery = null
                MigrationStep.Mode
            }
            MigrationStep.Secret -> MigrationStep.Mode
            else -> MigrationStep.Intro
        }
    }
    BackHandler(enabled = step != MigrationStep.Intro, onBack = ::back)

    AnimatedContent(
        step,
        transitionSpec = {
            val forward = targetState > initialState
            (slideInHorizontally { if (forward) it else -it } + fadeIn()) togetherWith
                (slideOutHorizontally { if (forward) -it / 3 else it / 3 } + fadeOut())
        },
        label = "migration",
    ) { shown ->
        when (shown) {
            MigrationStep.Intro -> SetupPage(
                title = stringResource(R.string.migration_title),
                onBack = null,
                action = stringResource(R.string.permission_continue),
                actionEnabled = true,
                onAction = { step = MigrationStep.Mode },
            ) {
                Text(
                    stringResource(R.string.migration_intro_desc),
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp, bottom = 16.dp),
                )
                IntroPoint(R.drawable.ic_lock, R.string.migration_point_vault, R.string.migration_point_vault_desc)
                IntroPoint(R.drawable.ic_check, R.string.migration_point_notes, R.string.migration_note)
                IntroPoint(R.drawable.ic_feather, R.string.migration_point_mode, R.string.migration_point_mode_desc)
            }
            MigrationStep.Mode -> SetupPage(
                title = stringResource(R.string.setup_mode_title),
                onBack = ::back,
                action = stringResource(R.string.permission_continue),
                actionEnabled = secure != null,
                onAction = {
                    if (secure == true) {
                        step = MigrationStep.Secret
                    } else {
                        if (recovery == null) recovery = PlainSecret.generate()
                        step = MigrationStep.Recovery
                    }
                },
            ) {
                Spacer(Modifier.height(32.dp))
                ModeSlider(secure) { secure = it }
                Spacer(Modifier.height(24.dp))
                AnimatedContent(secure, label = "mode") { mode ->
                    if (mode == null) {
                        Text(
                            stringResource(R.string.setup_slide_hint),
                            fontSize = 14.sp,
                            textAlign = TextAlign.Center,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        Column {
                            ModeCard(mode)
                            // В обычном режиме второго пространства нет: хранилище открывается само, и войти в
                            // пространство под паролем было бы неоткуда. Скрытые заметки становятся обычными.
                            val hidden = legacy?.hidden ?: 0
                            if (!mode && hidden > 0) Warning(stringResource(R.string.migration_plain_hidden, hidden))
                        }
                    }
                }
            }
            MigrationStep.Recovery -> SetupPage(
                title = stringResource(R.string.setup_recovery_title),
                onBack = ::back,
                action = stringResource(R.string.migration_start),
                actionEnabled = recovery != null && legacy != null,
                busy = busy,
                onAction = { start() },
            ) {
                Text(
                    stringResource(R.string.setup_recovery_desc),
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp, bottom = 24.dp),
                )
                recovery?.let { RecoveryCode(String(it)) }
                if (sealFailed) Failure(R.string.migration_failed)
                Progress(shownState) { start(dropPlaces = true) }
            }
            MigrationStep.Secret -> SetupPage(
                title = stringResource(R.string.setup_secret_title),
                onBack = ::back,
                action = stringResource(R.string.migration_start),
                actionEnabled = legacy != null && draft.secret.isNotEmpty() && draft.repeat.isNotEmpty() &&
                    (!separate || (second.secret.isNotEmpty() && second.repeat.isNotEmpty())),
                busy = busy,
                onAction = { start() },
            ) {
                Text(
                    stringResource(R.string.vault_create_desc),
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp, bottom = 24.dp),
                )
                SecretFields(draft)
                if (legacy?.offerSecond == true) {
                    SecondSpace(legacy?.hidden ?: 0, separate, { separate = it }) {
                        SecretFields(second)
                        Row(
                            Modifier.fillMaxWidth().padding(top = 8.dp)
                                .toggleable(value = encryptedToo, role = Role.Checkbox) { encryptedToo = it }
                                .heightIn(min = 48.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = encryptedToo, onCheckedChange = null)
                            Text(
                                stringResource(R.string.migration_second_encrypted),
                                fontSize = 14.sp,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.padding(start = 8.dp),
                            )
                        }
                    }
                }
                Progress(shownState) { start(dropPlaces = true) }
            }
        }
    }
    // Очередь напоминаний должна существовать с первого запуска — заводим её здесь, до переноса.
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { runCatching { Alarms.ensure(context) } } }
}

/** Пункт «что меняется»: значок в кружке, заголовок и пояснение — одним узлом для TalkBack. */
@Composable
private fun IntroPoint(icon: Int, title: Int, desc: Int) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp).semantics(mergeDescendants = true) { }) {
        Box(
            Modifier.size(40.dp).clip(CircleShape).background(colors.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(painterResource(icon), contentDescription = null, tint = colors.onPrimaryContainer, modifier = Modifier.size(20.dp))
        }
        Column(Modifier.padding(start = 16.dp)) {
            Text(stringResource(title), fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = colors.onBackground)
            Text(stringResource(desc), fontSize = 14.sp, color = colors.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
        }
    }
}

/**
 * Второе пространство для скрытых заметок — карточка: шапка с переключателем нажимается целиком, а включённая
 * раскрывает внутри себя [fields] — пароль этого пространства, чтобы его не спутать с паролем основного.
 */
@Composable
private fun SecondSpace(hidden: Int, on: Boolean, onChange: (Boolean) -> Unit, fields: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 24.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(colors.surface)
            .border(1.dp, colors.outlineVariant, RoundedCornerShape(16.dp)),
    ) {
        SecondSpaceHeader(hidden, on, onChange)
        AnimatedVisibility(on, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp)) { fields() }
        }
    }
}

@Composable
private fun SecondSpaceHeader(hidden: Int, on: Boolean, onChange: (Boolean) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(value = on, role = Role.Switch, onValueChange = onChange)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(stringResource(R.string.migration_second), fontWeight = FontWeight.SemiBold, color = colors.onSurface)
            Text(
                stringResource(R.string.migration_second_desc, hidden),
                fontSize = 13.sp,
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        Switch(checked = on, onCheckedChange = null)
    }
}

@Composable
private fun Warning(text: String) {
    Row(Modifier.fillMaxWidth().padding(top = 16.dp), verticalAlignment = Alignment.Top) {
        Icon(painterResource(R.drawable.ic_warning), contentDescription = null, tint = fairColor, modifier = Modifier.size(20.dp))
        Text(
            text,
            fontSize = 14.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 12.dp).liveStatus(),
        )
    }
}

@Composable
private fun Failure(reason: Int) = Text(
    stringResource(reason),
    color = MaterialTheme.colorScheme.error,
    fontSize = 13.sp,
    modifier = Modifier.fillMaxWidth().padding(top = 16.dp).liveStatus(),
)

/** Ход переноса и его ошибка. [onWithoutPlaces] — повтор без мест, которые Keystore не отдал. */
@Composable
private fun Progress(state: Migration.State, onWithoutPlaces: () -> Unit) {
    (state as? Migration.State.Failed)?.let {
        Failure(it.reason)
        // Повтор — основной кнопкой внизу; отказ от мест — отдельно и явно: ключ после переноса стирается.
        if (it.reason == R.string.migration_places_unreadable) {
            TextButton(onClick = onWithoutPlaces, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                Text(stringResource(R.string.migration_without_places))
            }
        }
    }
    (state as? Migration.State.Running)?.let {
        Spacer(Modifier.height(24.dp))
        if (it.total > 0) LinearProgressIndicator(progress = { it.done.toFloat() / it.total }, Modifier.fillMaxWidth())
        else LinearProgressIndicator(Modifier.fillMaxWidth())
        Text(
            stringResource(R.string.migration_running),
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp).liveStatus(),
        )
    }
}
