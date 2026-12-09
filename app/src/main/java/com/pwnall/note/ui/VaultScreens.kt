package com.pwnall.note.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.ui.draw.clip
import com.pwnall.note.vault.PlainSecret
import android.os.StatFs
import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.painterResource
import androidx.compose.material3.IconButton
import androidx.compose.material3.Icon
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDataType
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isSensitiveData
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.fragment.app.FragmentActivity
import com.pwnall.note.Alarms
import com.pwnall.note.Attempts
import com.pwnall.note.Migration
import com.pwnall.note.NotesVm
import com.pwnall.note.PasswordInUseException
import com.pwnall.note.Prefs
import com.pwnall.note.QuickAccessUnavailableException
import com.pwnall.note.R
import com.pwnall.note.Remind
import com.pwnall.note.Strength
import com.pwnall.note.Vault
import com.pwnall.note.VaultAlreadyOpenException
import com.pwnall.note.Widget
import com.pwnall.note.WrongPasswordException
import com.pwnall.note.strongBiometricsAvailable
import com.pwnall.note.vault.Container
import com.pwnall.note.vault.Slots
import kotlinx.coroutines.CancellationException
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

/**
 * Черновик нового секрета — ПИН из цифр или пароль, с повтором: один на все экраны, где его
 * придумывают (создание хранилища, перенос, новое пространство, смена пароля, защищённая заметка).
 * Без [pinAllowed] — только пароль: у заметки ПИНа нет ([MIN_NEW_PASSWORD]).
 */
class SecretDraft(val pinAllowed: Boolean = true) {
    var pinMode by mutableStateOf(false)
    var secret by mutableStateOf("")
    var repeat by mutableStateOf("")
    var error by mutableStateOf<Int?>(null)

    /**
     * ПИН — только цифры, и любые цифры — латинские: персидская или арабская клавиатура даёт свои, а ключ
     * выводится из латинских ([Slots.foldDigits]). Пароль — как набран: его цифры сворачивает сам ключ, а
     * шкала и проверка мерят уже свёрнутое ([Strength]).
     */
    fun filtered(text: String): String = if (pinMode) Slots.foldDigits(text).filter { it in '0'..'9' } else text

    /** Строка ошибки или null — секрет годится. */
    fun validate(): Int? = when {
        !Strength.acceptable(secret, pinAllowed) ->
            if (pinAllowed && Strength.isPin(secret)) R.string.vault_pin_too_short else R.string.auth_password_too_short
        secret != repeat -> if (pinMode) R.string.pins_differ else R.string.passwords_differ
        else -> null
    }

    fun clear() {
        secret = ""
        repeat = ""
        error = null
    }
}

/**
 * Поле секрета: ПИН (цифровая клавиатура) или пароль — одно и то же поле. [onKind] задан — замочек в поле
 * переключает вид; что он сделает, говорит его описание (и подсказка под полем, где секрет придумывают).
 */
@Composable
fun SecretInput(
    pin: Boolean,
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    error: String? = null,
    matched: Boolean = false,
    onDone: (() -> Unit)? = null,
    onKind: (() -> Unit)? = null,
) {
    PasswordField(
        value,
        onValueChange,
        label,
        modifier,
        isError = error != null,
        errorText = error,
        keyboardType = if (pin) KeyboardType.NumberPassword else KeyboardType.Password,
        onDone = onDone,
        matched = matched,
        onLock = onKind,
        lockLabel = stringResource(if (pin) R.string.secret_use_password else R.string.secret_use_pin),
    )
}

/**
 * Поля нового секрета: выбор вида, само поле со шкалой стойкости и повтор. Повтор появляется с первым
 * знаком, шкала — когда набран самый короткий годный секрет. [modifier] — у первого поля (фокус).
 */
@Composable
fun SecretFields(draft: SecretDraft, modifier: Modifier = Modifier, onDone: (() -> Unit)? = null) {
    val error = draft.error?.let { stringResource(it) }
    SecretInput(
        draft.pinMode,
        draft.secret,
        {
            draft.secret = draft.filtered(it)
            if (draft.secret.isEmpty()) draft.repeat = ""
            draft.error = null
        },
        stringResource(if (draft.pinMode) R.string.enter_pin else R.string.new_password),
        modifier,
        error = error,
        onKind = if (draft.pinAllowed) ({ draft.pinMode = !draft.pinMode; draft.clear() }) else null,
    )
    // Вид секрета меняется замочком в поле — говорим это там, где секрет придумывают.
    if (draft.pinAllowed) {
        Text(
            stringResource(if (draft.pinMode) R.string.secret_use_password else R.string.secret_use_pin),
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth().padding(start = 4.dp, top = 6.dp),
        )
    }
    SecretStrength(draft.secret, draft.pinAllowed)
    AnimatedVisibility(draft.secret.isNotEmpty(), enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
        Column {
            Spacer(Modifier.height(16.dp))
            SecretInput(
                draft.pinMode,
                draft.repeat,
                { draft.repeat = draft.filtered(it); draft.error = null },
                stringResource(if (draft.pinMode) R.string.repeat_pin else R.string.confirm_password),
                error = error,
                matched = draft.repeat.isNotEmpty() && draft.repeat == draft.secret,
                onDone = onDone,
            )
        }
    }
    error?.let {
        Text(
            it,
            color = MaterialTheme.colorScheme.error,
            fontSize = 13.sp,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp).liveStatus(),
        )
    }
}

/**
 * Вход в хранилище: пароль или, если включён, быстрый вход по биометрии. Один экран на все
 * пространства — какое откроется, решает пароль, и больше ничего на экране об этом не говорит.
 * [onReset] — хранилище стёрто по просьбе человека (пароль забыт): показать создание заново.
 */
@Composable
fun VaultLockScreen(activity: FragmentActivity, prefs: Prefs, onReset: () -> Unit = {}) {
    GuardScreen(secure = true, noOverlay = true)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Обычный режим: секрет под ключом Keystore — входим сами. Не вышло — экран входа с «Повторить»: сбой
    // Keystore бывает и на время, а пароля, которым войти вместо него, человек не знает.
    var auto by remember { mutableStateOf(prefs.plainSecret != null) }
    var plainFailed by remember { mutableStateOf(false) }
    if (auto) {
        LaunchedEffect(Unit) {
            val plain = withContext(Dispatchers.IO) { prefs.plainSecret?.let(PlainSecret::open) }
            val opened = plain != null &&
                runCatching { Vault.unlock(context, plain, onlyIfLocked = true) != null }.getOrElse { it is VaultAlreadyOpenException }
            plain?.fill('\u0000')
            if (!opened) {
                plainFailed = true
                auto = false
            }
        }
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        return
    }
    var pin by remember { mutableStateOf(prefs.pinLock) }
    var secret by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<Int?>(null) }
    var busy by remember { mutableStateOf(false) }
    var tries by remember { mutableIntStateOf(0) }
    var quick by remember { mutableStateOf(prefs.quickAccess && strongBiometricsAvailable(context)) }
    var resetAsk by remember { mutableStateOf(false) }
    val wait = rememberWait(prefs, "vault", tries)
    val saveFailure by Vault.lastFailure.collectAsState()

    fun submit() {
        if (secret.isEmpty() || busy || wait > 0) return
        val typed = secret.toCharArray()
        busy = true
        error = null
        scope.launch {
            // Только в закрытое хранилище: сеанс, открытый тем временем другим окном, этот вход не закрывает.
            // Не подошло как набрано, а похоже на код восстановления, переписанный от руки, — им же, но в точном виде.
            val result = runCatching {
                counted(prefs, "vault") {
                    Vault.unlock(context, typed, onlyIfLocked = true) != null ||
                        PlainSecret.canonical(typed)?.let { code ->
                            try {
                                Vault.unlock(context, code, onlyIfLocked = true) != null
                            } finally {
                                code.fill('\u0000')
                            }
                        } == true
                }
            }
            typed.fill('\u0000')
            busy = false
            when (val failure = result.exceptionOrNull()) {
                null -> if (result.getOrNull() != true) {
                    error = R.string.wrong_password
                    secret = ""
                    tries++
                }
                // Пароль не проверялся — ни промаха, ни удачи; экран уходит вслед за открытым сеансом, сказать нечего.
                is VaultAlreadyOpenException -> Unit
                is CancellationException -> throw failure
                // Контейнер не открылся как контейнер — это поломка, а не «неверный пароль».
                else -> error = R.string.vault_damaged
            }
        }
    }

    fun quickUnlock() {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            // Null — отпечаток не приложили, отменили: остаётся пароль, ошибки нет.
            val failure = runCatching { Vault.unlockQuick(context, activity) }.exceptionOrNull()
            busy = false
            when (failure) {
                null -> Unit
                // Привязки нет или ключ Keystore пропал (новый отпечаток): флаг Vault уже снял — кнопку убираем.
                is QuickAccessUnavailableException -> {
                    error = R.string.vault_quick_not_set
                    quick = false
                }
                // Контейнер не открылся как контейнер — поломка, как и у входа паролем.
                else -> error = R.string.vault_damaged
            }
        }
    }

    LaunchedEffect(Unit) { if (quick) quickUnlock() }

    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).imePadding()
            .verticalScroll(rememberScrollState()).padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Spacer(Modifier.height(48.dp))
        LockBadge(84)
        Spacer(Modifier.height(20.dp))
        Text(
            stringResource(R.string.locked_title),
            fontSize = 20.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.headingText(),
        )
        Spacer(Modifier.height(24.dp))
        if (saveFailure != null) {
            Text(stringResource(R.string.vault_save_failed), color = MaterialTheme.colorScheme.error, fontSize = 13.sp, modifier = Modifier.liveStatus())
            Spacer(Modifier.height(12.dp))
        }
        if (plainFailed) {
            Text(
                stringResource(R.string.vault_plain_failed),
                color = MaterialTheme.colorScheme.error,
                fontSize = 14.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.liveStatus(),
            )
            // Ключ Keystore пропал насовсем — остаётся код восстановления: он входит в поле пароля ниже.
            Text(
                stringResource(R.string.vault_plain_failed_code),
                fontSize = 14.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 8.dp),
            )
            Button(
                onClick = { plainFailed = false; auto = true },
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 24.dp).heightIn(min = BUTTON_HEIGHT),
            ) { Text(stringResource(R.string.upgrade_retry)) }
        }
        SecretInput(
            pin,
            secret,
            { secret = if (pin) Slots.foldDigits(it).filter { c -> c in '0'..'9' } else it; error = null },
            stringResource(if (pin) R.string.enter_pin else R.string.password),
            error = error?.let { stringResource(it) },
            onDone = ::submit,
            onKind = { pin = !pin; secret = ""; error = null },
        )
        if (wait > 0) {
            WaitText(wait)
        } else {
            error?.let {
                Text(
                    stringResource(it),
                    color = MaterialTheme.colorScheme.error,
                    fontSize = 13.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp).liveStatus(),
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        Button(
            onClick = ::submit,
            enabled = !busy && secret.isNotEmpty() && wait == 0L,
            modifier = Modifier.fillMaxWidth().heightIn(min = BUTTON_HEIGHT),
        ) {
            val label = stringResource(R.string.unlock)
            if (busy) {
                // Кнопка без текста осталась бы безымянной: имя ей даёт кружок.
                CircularProgressIndicator(
                    Modifier.size(18.dp).semantics { contentDescription = label },
                    color = MaterialTheme.colorScheme.onPrimary,
                    strokeWidth = 2.dp,
                )
            } else {
                Text(label)
            }
        }
        if (quick) {
            TextButton(onClick = ::quickUnlock, enabled = !busy) { Text(stringResource(R.string.bio_unlock)) }
        }
        if (prefs.quickAccess) {
            // Отключение не требует ни пароля, ни отпечатка: перед тем как отдать телефон, человек
            // убирает единственный способ открыть пространство без пароля.
            TextButton(onClick = {
                scope.launch {
                    busy = true
                    runCatching { Vault.disableQuick(context) }
                        .onSuccess { quick = false }
                        .onFailure { error = R.string.vault_damaged }
                    busy = false
                }
            }, enabled = !busy) { Text(stringResource(R.string.vault_quick_off)) }
        }
        Spacer(Modifier.height(24.dp))
        // Восстановить пароль нечем — он нигде не записан. Единственный выход — стереть всё и начать заново.
        TextButton(onClick = { resetAsk = true }, enabled = !busy) {
            Text(stringResource(R.string.vault_forgot), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }

    if (resetAsk) {
        // Стирает все заметки всех пространств — окно опасного действия, цветом ошибки.
        DeleteConfirm(
            title = stringResource(R.string.vault_forgot),
            message = stringResource(R.string.vault_reset_msg),
            confirmLabel = stringResource(R.string.delete_forever),
            onDismiss = { resetAsk = false },
        ) {
            resetAsk = false
            scope.launch {
                withContext(Dispatchers.IO) {
                    runCatching { Vault.disableQuick(context) }
                    // Обычный режим, чей секрет не открыл хранилище: новое заведёт свой.
                    prefs.plainSecret = null
                    PlainSecret.drop()
                    // Будильники, геозоны и карточки стираемого — раньше файла: потом их уже ничто не назовёт.
                    runCatching { Remind.wipe(context) }
                    Vault.file(context).delete()
                    // На повреждённом контейнере disableQuick может упасть, не сняв флага, — и экран входа
                    // нового хранилища сразу звал бы отпечаток к области, которой больше нет.
                    prefs.quickAccess = false
                    // Промахи считались против стёртого хранилища и паролей его заметок: новое не наследует ни
                    // пауз, ни счёта. Файл не удалился — счёт остаётся: иначе сброс снимал бы паузу, ничего не стерев.
                    if (!Vault.file(context).exists()) {
                        Attempts.succeeded(prefs, "vault")
                        Attempts.succeeded(prefs, "note")
                    }
                }
                onReset()
            }
        }
    }
}

/**
 * Под полем: пока секрет короче годного — сколько нужно, дальше шкала стойкости из трёх делений.
 * Подробности — в [Strength].
 */
@Composable
fun SecretStrength(secret: String, pinAllowed: Boolean = true) {
    if (secret.isEmpty()) return
    val colors = MaterialTheme.colorScheme
    if (!Strength.acceptable(secret, pinAllowed)) {
        Text(
            stringResource(if (pinAllowed && Strength.isPin(secret)) R.string.vault_pin_too_short else R.string.auth_password_too_short),
            color = colors.onSurfaceVariant,
            fontSize = 12.sp,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        )
        return
    }
    val estimate = Strength.of(secret)
    val color = when (estimate.level) {
        Strength.Level.WEAK -> colors.error
        Strength.Level.FAIR -> fairColor
        Strength.Level.STRONG -> strongColor
    }
    val label = when (estimate.level) {
        Strength.Level.WEAK -> R.string.vault_strength_weak
        Strength.Level.FAIR -> R.string.vault_strength_fair
        Strength.Level.STRONG -> R.string.vault_strength_strong
    }
    Column(Modifier.fillMaxWidth().padding(top = 10.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            repeat(Strength.Level.entries.size) { i ->
                val segment by animateColorAsState(if (i <= estimate.level.ordinal) color else colors.surfaceVariant, label = "strength")
                Spacer(Modifier.weight(1f).height(4.dp).clip(RoundedCornerShape(2.dp)).background(segment))
            }
        }
        Text(
            stringResource(label),
            color = color,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            // Оценка меняется по ходу набора: вслух — когда сменилась, не перебивая эхо клавиш.
            modifier = Modifier.padding(top = 4.dp).liveStatus(),
        )
        if (!estimate.pin || !pinAllowed) return@Column
        Text(
            stringResource(R.string.vault_secret_rule),
            color = colors.onSurfaceVariant,
            fontSize = 12.sp,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}

/**
 * Раздел «Пространства» в настройках (RFC 7.2): одинаковый в каждом пространстве, без счётчиков и
 * списка. Что здесь есть: быстрый вход, смена пароля, новое пространство, удаление этого, резерв
 * хранилища и то, что пространство разрешает снаружи — напоминания при закрытом приложении,
 * заголовок в уведомлении, окно на рабочем столе.
 */
@Composable
fun SpacesSection(vm: NotesVm, activity: FragmentActivity) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = vm.prefs
    val session = Vault.current ?: return
    var quick by remember { mutableStateOf(prefs.quickAccess) }
    var quickAsk by remember { mutableStateOf(false) }
    var changePassword by remember { mutableStateOf(false) }
    var addSpace by remember { mutableStateOf(false) }
    var deleteAsk by remember { mutableStateOf(false) }
    var growAsk by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<Int?>(null) }
    var background by remember { mutableStateOf(prefs.backgroundReminders) }
    var title by remember { mutableStateOf(prefs.reminderTitle) }
    var widget by remember { mutableStateOf(prefs.widget) }
    // Обычный режим, и открыто первое пространство: его код восстановления можно посмотреть.
    var plainMode by remember { mutableStateOf(session.level == 0 && prefs.plainSecret != null) }
    // null — окно закрыто; пусто — Keystore секрета сейчас не отдал.
    var recoveryShown by remember { mutableStateOf<String?>(null) }
    var usageTick by remember { mutableIntStateOf(0) }
    // Занятость считается по картам на диске — не на главном потоке.
    val usage by produceState<com.pwnall.note.vault.Space.Usage?>(null, usageTick) {
        value = withContext(Dispatchers.IO) { runCatching { session.usage() }.getOrNull() }
    }

    // Работа сеанса: замок дожидается её, прежде чем снять геозоны пространства (Remind.suspend), —
    // иначе её хвост завёл бы их заново, уже для закрытого пространства.
    fun resync() = scope.launch {
        withContext(Dispatchers.IO) {
            runCatching { Remind.sync(context, session) }.onFailure { if (it is CancellationException) throw it }
        }
    }.also { session.attach(it) }

    Spacer(Modifier.height(8.dp))
    Card {
        if (strongBiometricsAvailable(context)) {
            SettingSwitch(
                title = stringResource(R.string.space_quick_access),
                help = stringResource(R.string.space_quick_access_desc),
                checked = quick,
                enabled = !busy,
                onChange = { on ->
                    if (on) quickAsk = true else scope.launch {
                        busy = true
                        runCatching { Vault.disableQuick(context) }
                        quick = prefs.quickAccess
                        busy = false
                    }
                },
            )
            Divider()
        }
        SettingRow(
            title = stringResource(R.string.space_change_password),
            subtitle = stringResource(R.string.space_change_password_desc),
            onClick = { changePassword = true },
        )
        Divider()
        if (plainMode) {
            SettingRow(
                title = stringResource(R.string.setup_recovery_title),
                subtitle = stringResource(R.string.space_recovery_code_desc),
                onClick = {
                    scope.launch {
                        val sealed = prefs.plainSecret ?: return@launch
                        val code = withContext(Dispatchers.IO) { PlainSecret.open(sealed) }
                        recoveryShown = code?.let { String(it).also { _ -> it.fill('\u0000') } } ?: ""
                    }
                },
            )
            Divider()
        }
        SettingRow(
            title = stringResource(R.string.space_add),
            // Что такое пространство и где в них работать — одним окном за «?».
            help = stringResource(R.string.space_add_desc) + "\n\n" + stringResource(R.string.space_hint),
            onClick = { addSpace = true },
        )
        Divider()
        SettingRow(
            title = stringResource(R.string.vault_reserve),
            subtitle = usage?.let {
                stringResource(
                    R.string.space_reserve_usage,
                    Formatter.formatShortFileSize(context, it.occupied.toLong() * Container.BLOCK),
                    Formatter.formatShortFileSize(context, it.total.toLong() * Container.BLOCK),
                )
            } ?: "",
            onClick = { growAsk = true },
        )
        Divider()
        SettingSwitch(
            title = stringResource(R.string.space_background_reminders),
            help = stringResource(R.string.space_background_reminders_desc),
            checked = background,
            onChange = {
                background = it
                prefs.backgroundReminders = it
                resync()
            },
        )
        Divider()
        SettingSwitch(
            title = stringResource(R.string.space_reminder_title),
            help = stringResource(R.string.space_reminder_title_desc),
            checked = title,
            onChange = {
                title = it
                prefs.reminderTitle = it
                resync()
            },
        )
        Divider()
        SettingSwitch(
            title = stringResource(R.string.space_widget),
            help = stringResource(R.string.space_widget_desc),
            checked = widget,
            onChange = {
                widget = it
                prefs.widget = it
                Widget.refresh(context)
            },
        )
    }
    // Опасное — отдельной группой, цветом ошибки: не рядом с переключателями, по которым водят пальцем.
    Spacer(Modifier.height(12.dp))
    Card {
        SettingRow(
            title = stringResource(R.string.space_delete),
            icon = R.drawable.ic_trash,
            destructive = true,
            onClick = { if (!busy) deleteAsk = true },
        )
    }

    if (quickAsk) {
        ConfirmDialog(
            icon = R.drawable.ic_lock,
            title = stringResource(R.string.space_quick_access),
            message = stringResource(R.string.space_quick_warning),
            confirmLabel = stringResource(R.string.permission_continue),
            onDismiss = { quickAsk = false },
        ) {
            quickAsk = false
            scope.launch {
                busy = true
                runCatching { Vault.enableQuick(context, activity) }
                quick = prefs.quickAccess
                busy = false
            }
        }
    }

    if (changePassword) ChangePasswordDialog(onProtected = { vm.appLock = true; plainMode = false }) { changePassword = false }

    recoveryShown?.let { code -> RecoveryCodeDialog(code) { recoveryShown = null } }

    if (addSpace) CreateSpaceDialog(
        prefs = prefs,
        onDone = {
            addSpace = false
            notice = R.string.space_added_msg
        },
        onDismiss = { addSpace = false },
    )

    if (deleteAsk) {
        ConfirmDialog(
            icon = R.drawable.ic_trash,
            title = stringResource(R.string.space_delete_q),
            message = stringResource(R.string.space_delete_msg),
            confirmLabel = stringResource(R.string.delete_forever),
            onDismiss = { deleteAsk = false },
        ) {
            deleteAsk = false
            scope.launch {
                busy = true
                runCatching { Vault.deleteSpace(context) }
                busy = false
            }
        }
    }

    if (growAsk) {
        val total = usage?.total ?: 0
        ConfirmDialog(
            icon = R.drawable.ic_archive,
            title = stringResource(R.string.space_grow_q),
            message = stringResource(
                R.string.space_grow_msg,
                Formatter.formatShortFileSize(context, total.toLong() * Container.BLOCK * 2),
            ),
            confirmLabel = stringResource(R.string.space_grow),
            onDismiss = { growAsk = false },
        ) {
            growAsk = false
            scope.launch {
                busy = true
                val grown = runCatching { Vault.grow(context) }.isSuccess
                busy = false
                usageTick++
                if (!grown) notice = R.string.vault_create_failed
            }
        }
    }

    notice?.let { message ->
        NoticeDialog(
            title = stringResource(R.string.spaces),
            message = stringResource(message),
            onDismiss = { notice = null },
        )
    }
}

/** Код восстановления обычного режима; [code] пустой — Keystore секрета сейчас не отдал. */
@Composable
private fun RecoveryCodeDialog(code: String, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text(stringResource(R.string.setup_recovery_title)) },
        text = {
            GuardScreen(secure = true)
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (code.isEmpty()) {
                    Text(stringResource(R.string.recovery_unavailable))
                } else {
                    Text(stringResource(R.string.setup_recovery_desc), fontSize = 14.sp, modifier = Modifier.padding(bottom = 16.dp))
                    RecoveryCode(code)
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.got_it)) } },
    )
}

/** Смена пароля пространства: нынешний, новый с повтором и шкалой. */
@Composable
private fun ChangePasswordDialog(onProtected: () -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { Prefs(context) }
    // Обычный режим: нынешний секрет знает телефон, а не человек — его не спрашиваем, новый делает хранилище защищённым.
    // Только в первом пространстве: секрет обычного режима — его, у остальных пароль свой.
    val plain = remember { prefs.plainSecret.takeIf { Vault.current?.level == 0 } }
    // Keystore секрета не отдал: нынешний — код восстановления, его набирают в поле нынешнего пароля.
    var plainLost by remember { mutableStateOf(false) }
    var current by remember { mutableStateOf("") }
    val draft = remember { SecretDraft() }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Int?>(null) }

    fun confirm() {
        draft.error = draft.validate()
        val asked = plain == null || plainLost
        if (draft.error != null || busy || (asked && current.isEmpty())) return
        busy = true
        val new = draft.secret.toCharArray()
        val pinMode = draft.pinMode
        scope.launch {
            val old = if (asked) current.toCharArray() else withContext(Dispatchers.IO) { PlainSecret.open(plain) }
            if (old == null) {
                // Не «неверный пароль»: Keystore не отдал секрет — спросим код восстановления.
                busy = false
                plainLost = true
                error = R.string.vault_recovery_needed
                new.fill('\u0000')
                return@launch
            }
            val result = runCatching {
                try {
                    Vault.changePassword(context, old, new)
                } catch (e: WrongPasswordException) {
                    val code = PlainSecret.canonical(old) ?: throw e
                    try { Vault.changePassword(context, code, new) } finally { code.fill('\u0000') }
                }
            }
            old.fill('\u0000')
            new.fill('\u0000')
            busy = false
            if (result.isSuccess && plain != null) {
                withContext(Dispatchers.IO) {
                    prefs.plainSecret = null
                    PlainSecret.drop()
                }
                prefs.pinLock = pinMode
                // С паролем хранилище снова запирается, когда приложение уходит в фон.
                onProtected()
            }
            when (result.exceptionOrNull()) {
                null -> onDismiss()
                is WrongPasswordException -> error = R.string.wrong_password
                is PasswordInUseException -> error = R.string.password_in_use
                else -> error = R.string.vault_damaged
            }
        }
    }

    AlertDialog(
        // Пока пароль меняется, окно не закрыть ни тапом мимо, ни «Назад»: смена дойдёт до конца, и
        // итог — ошибку или успех — человек должен увидеть.
        onDismissRequest = { if (!busy) onDismiss() },
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text(stringResource(R.string.space_change_password)) },
        text = {
            GuardScreen(secure = true, noOverlay = true)
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (plain == null || plainLost) {
                    PasswordField(
                        current,
                        { current = it; error = null },
                        stringResource(R.string.current_password),
                        isError = error != null,
                        errorText = error?.let { stringResource(it) },
                    )
                    Spacer(Modifier.height(12.dp))
                }
                error?.let {
                    Text(stringResource(it), color = MaterialTheme.colorScheme.error, fontSize = 13.sp, modifier = Modifier.padding(bottom = 12.dp).liveStatus())
                }
                SecretFields(draft, onDone = ::confirm)
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && (plain != null && !plainLost || current.isNotEmpty()) && draft.secret.isNotEmpty(), onClick = ::confirm) {
                Text(stringResource(R.string.save))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text(stringResource(R.string.cancel)) } },
    )
}

/** Поле «пароль другого пространства»: найдено ли по нему пространство. null — ещё не проверяли. */
private class OtherSpace {
    var password by mutableStateOf("")
    var found by mutableStateOf<Boolean?>(null)
    var checking by mutableStateOf(false)
}

/**
 * Новое, более секретное пространство (RFC 6.7). Пароли других пространств — по полю на каждый, «+»
 * добавляет поле; каждое проверяется, когда его дописали: новое пространство должно знать их блоки,
 * чтобы ничего не испортить, и пароль, не открывающий ничего, лучше увидеть до создания.
 */
@Composable
private fun CreateSpaceDialog(prefs: Prefs, onDone: () -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val draft = remember { SecretDraft() }
    val others = remember { mutableStateListOf<OtherSpace>() }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Int?>(null) }
    var help by remember { mutableStateOf<Int?>(null) }
    var tries by remember { mutableIntStateOf(0) }
    // Проверка поля — тот же оракул паролей, что и экран входа: промахи считаются вместе с ним.
    val wait = rememberWait(prefs, "vault", tries)

    fun check(other: OtherSpace) {
        // Убранное поле теряет фокус — но проверять его уже незачем, а промах засчитался бы.
        if (other !in others || other.password.isEmpty() || other.found != null || other.checking || busy || wait > 0) return
        other.checking = true
        val typed = other.password
        val secret = typed.toCharArray()
        scope.launch {
            val ok = runCatching { counted(prefs, "vault") { Vault.opensSpace(secret) } }.getOrNull()
            secret.fill('\u0000')
            other.checking = false
            // Пока проверяли, пароль могли поправить: итог тогда о другом пароле.
            if (ok != null && other.password == typed) other.found = ok
            if (ok == false) tries++
        }
    }

    fun confirm() {
        draft.error = draft.validate()
        if (draft.error != null || busy) return
        if (others.any { it.found == false }) {
            error = R.string.space_add_wrong_other
            return
        }
        busy = true
        val secret = draft.secret.toCharArray()
        // Пробелы по краям — часть пароля: ни вход, ни смена пароля их не срезают.
        val list = others.filter { it.password.isNotEmpty() }.map { it.password.toCharArray() }
        scope.launch {
            val result = runCatching { Vault.createSpace(context, secret, list) }
            secret.fill('\u0000')
            list.forEach { it.fill('\u0000') }
            busy = false
            when (result.exceptionOrNull()) {
                null -> onDone()
                is PasswordInUseException -> error = R.string.password_in_use
                is WrongPasswordException -> error = R.string.space_add_wrong_other
                else -> error = R.string.vault_create_failed
            }
        }
    }

    AlertDialog(
        // Пока пространство создаётся, окно не закрыть: создание дойдёт до конца, и без окна человек не
        // узнал бы об этом, а повтор услышал бы «пароль уже используется».
        onDismissRequest = { if (!busy) onDismiss() },
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.space_add), modifier = Modifier.weight(1f))
                HelpButton(stringResource(R.string.space_add)) { help = R.string.space_add_msg }
            }
        },
        text = {
            GuardScreen(secure = true, noOverlay = true)
            Column(Modifier.verticalScroll(rememberScrollState())) {
                SecretFields(draft)
                Spacer(Modifier.height(16.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.other_spaces),
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.weight(1f).headingText(),
                    )
                    // Без их паролей новое пространство может затереть их данные — знак ошибки, не «?».
                    IconButton(onClick = { help = R.string.space_add_others_desc }) {
                        Icon(
                            painterResource(R.drawable.ic_warning),
                            contentDescription = stringResource(R.string.warning_about, stringResource(R.string.other_spaces)),
                            tint = MaterialTheme.colorScheme.error,
                        )
                    }
                }
                others.forEachIndexed { index, other ->
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                        PasswordField(
                            value = other.password,
                            onValueChange = {
                                other.password = it
                                other.found = null
                                error = null
                            },
                            // Коротко и с номером: длинная подпись в узком поле переносилась и раздувала его на три строки.
                            label = stringResource(R.string.other_space_password, index + 1),
                            isError = other.found == false,
                            errorText = stringResource(R.string.other_space_unknown),
                            matched = other.found == true,
                            onDone = { check(other) },
                            // Дописали и ушли из поля — проверяем; пустое и уже проверенное check пропустит.
                            modifier = Modifier.weight(1f).onFocusChanged { if (!it.isFocused) check(other) },
                        )
                        IconButton(onClick = { others.remove(other); error = null }, enabled = !busy) {
                            Icon(
                                painterResource(R.drawable.ic_close),
                                // Полей несколько и подписаны они одинаково: «Удалить» не сказало бы, какое.
                                contentDescription = stringResource(R.string.other_space_remove, index + 1),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    when {
                        other.checking -> LinearProgressIndicator(Modifier.fillMaxWidth().padding(start = 4.dp, end = 52.dp, top = 6.dp))
                        other.found != null -> Text(
                            stringResource(if (other.found == true) R.string.other_space_found else R.string.other_space_unknown),
                            color = if (other.found == true) strongColor else MaterialTheme.colorScheme.error,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(start = 4.dp, top = 4.dp).liveStatus(),
                        )
                    }
                }
                TextButton(
                    onClick = { others += OtherSpace() },
                    enabled = !busy && others.size < Container.SLOTS - 1,
                    modifier = Modifier.padding(top = 4.dp),
                ) {
                    Icon(painterResource(R.drawable.ic_add), contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(stringResource(R.string.add_other_space), modifier = Modifier.padding(start = 8.dp))
                }
                if (wait > 0) WaitText(wait)
                error?.let {
                    Text(stringResource(it), color = MaterialTheme.colorScheme.error, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp).liveStatus())
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && draft.secret.isNotEmpty() && others.none { it.checking }, onClick = ::confirm) {
                val label = stringResource(R.string.create)
                if (busy) {
                    CircularProgressIndicator(Modifier.size(18.dp).semantics { contentDescription = label }, strokeWidth = 2.dp)
                } else {
                    Text(label)
                }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text(stringResource(R.string.cancel)) } },
    )

    help?.let { text ->
        NoticeDialog(
            title = stringResource(if (text == R.string.space_add_msg) R.string.space_add else R.string.other_spaces),
            message = stringResource(text),
            icon = if (text == R.string.space_add_msg) R.drawable.ic_help else R.drawable.ic_warning,
            tint = if (text == R.string.space_add_msg) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
        ) { help = null }
    }
}

/**
 * Перенос прежних заметок в зашифрованное хранилище (RFC 9.2): пароль для обычного пространства,
 * по желанию — второе для скрытых (и защищённых) заметок, резерв хранилища. Идёт в своей области:
 * поворот и уход с экрана его не прерывают, только смерть процесса — и тогда он начнётся заново.
 */
@Composable
fun MigrationScreen() {
    GuardScreen(secure = true, noOverlay = true)
    val context = LocalContext.current
    val legacy by produceState<Migration.Legacy?>(null) { value = Migration.inspect(context) }
    val state by Migration.state.collectAsState()
    val draft = remember { SecretDraft() }
    val second = remember { SecretDraft() }
    var separate by remember { mutableStateOf(false) }
    var encryptedToo by remember { mutableStateOf(false) }
    val free = remember { runCatching { StatFs(context.filesDir.path).availableBytes }.getOrDefault(0L) }
    LaunchedEffect(legacy) {
        legacy?.let {
            separate = it.hidden > 0 || it.duress
            encryptedToo = it.duress || (it.offerSecond && it.hidden == 0)
        }
    }
    val reserve = legacy?.let { migrationReserve(it, free) } ?: SMALL_RESERVE
    val running = state is Migration.State.Running
    // Перенос идёт десятки секунд: резерв пишется целиком, Argon2id — дважды. Погасший экран запер бы
    // телефон посреди него, а прежний ключ Keystore для мест защищённых заметок открывается только на отпертом.
    val view = LocalView.current
    DisposableEffect(view, running) {
        view.keepScreenOn = running
        onDispose { view.keepScreenOn = false }
    }

    /** [dropPlaces] — только по кнопке под ошибкой: человек согласился потерять места, которые не распечатались. */
    fun start(dropPlaces: Boolean = false) {
        draft.error = draft.validate()
        if (separate) second.error = second.validate()
        if (draft.error != null || (separate && second.error != null) || running) return
        Migration.start(
            context,
            draft.secret.toCharArray(),
            if (separate) second.secret.toCharArray() else null,
            separate && encryptedToo,
            (reserve / Container.BLOCK).toInt(),
            dropPlaces,
        )
    }

    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).imePadding()
            .verticalScroll(rememberScrollState()).padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(24.dp))
        Text(
            stringResource(R.string.migration_title),
            fontSize = 20.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.headingText(),
        )
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(R.string.migration_desc, legacy?.notes ?: 0),
            fontSize = 14.sp,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(20.dp))
        SecretFields(draft)
        if (legacy?.offerSecond == true) {
            Spacer(Modifier.height(20.dp))
            Row(
                Modifier.fillMaxWidth().toggleable(value = separate, role = Role.Switch) { separate = it },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(stringResource(R.string.migration_second), fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onBackground)
                    Text(
                        stringResource(R.string.migration_second_desc, legacy?.hidden ?: 0),
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                Switch(checked = separate, onCheckedChange = null)
            }
            if (separate) {
                Spacer(Modifier.height(12.dp))
                SecretFields(second)
                Row(
                    Modifier.fillMaxWidth().padding(top = 10.dp).toggleable(value = encryptedToo, role = Role.Checkbox) { encryptedToo = it }
                        .heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = encryptedToo, onCheckedChange = null)
                    Text(stringResource(R.string.migration_second_encrypted), fontSize = 13.sp, modifier = Modifier.padding(start = 8.dp))
                }
            }
        }
        Spacer(Modifier.height(24.dp))
        (state as? Migration.State.Failed)?.let {
            Text(
                stringResource(it.reason),
                color = MaterialTheme.colorScheme.error,
                fontSize = 13.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp).liveStatus(),
            )
            // Повтор — основной кнопкой ниже; отказ от мест — отдельно и явно: ключ после переноса стирается.
            if (it.reason == R.string.migration_places_unreadable) {
                TextButton(onClick = { start(dropPlaces = true) }, modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                    Text(stringResource(R.string.migration_without_places))
                }
            }
        }
        (state as? Migration.State.Running)?.let {
            if (it.total > 0) LinearProgressIndicator(progress = { it.done.toFloat() / it.total }, Modifier.fillMaxWidth())
            else LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(
                stringResource(R.string.migration_running),
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp, bottom = 12.dp).liveStatus(),
            )
        }
        Button(
            onClick = ::start,
            enabled = !running && legacy != null && draft.secret.isNotEmpty() && draft.repeat.isNotEmpty(),
            modifier = Modifier.fillMaxWidth().heightIn(min = BUTTON_HEIGHT),
        ) { Text(stringResource(R.string.migration_start)) }
        Spacer(Modifier.height(12.dp))
        Text(
            stringResource(R.string.migration_note),
            fontSize = 12.sp,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    // Очередь напоминаний должна существовать с первого запуска — заводим её здесь, до переноса.
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { runCatching { Alarms.ensure(context) } } }
}
