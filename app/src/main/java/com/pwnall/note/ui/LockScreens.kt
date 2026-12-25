package com.pwnall.note.ui

import androidx.compose.foundation.text.BasicSecureTextField
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.placeCursorAtEnd
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextRange
import com.pwnall.note.vault.Slots
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.width
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.autofill.ContentDataType
import androidx.compose.ui.semantics.contentDataType
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.isSensitiveData
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import com.pwnall.note.Strength
import com.pwnall.note.TITLE_MAX
import android.text.format.DateUtils
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import com.pwnall.note.Attempts
import com.pwnall.note.PasswordInUseException
import com.pwnall.note.Prefs
import com.pwnall.note.WrongPasswordException
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalContext
import com.pwnall.note.Note
import com.pwnall.note.R
import com.pwnall.note.strongBiometricsAvailable
import kotlinx.coroutines.launch

@Composable
internal fun LockBadge(size: Int = 72) {
    Box(
        Modifier
            .size(size.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.primaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painterResource(R.drawable.ic_lock),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.size((size * 0.45f).dp),
        )
    }
}

/**
 * Поле на [TextFieldState], а наружу — строка: [value] — источник правды. Набранное уходит в
 * [onValueChange] как есть (фильтр, если нужен, — inputTransformation самого поля), а значение,
 * сменённое снаружи (сброс после промаха, смена вида секрета), возвращается в поле.
 */
@Composable
internal fun rememberSyncedState(value: String, onValueChange: (String) -> Unit): TextFieldState {
    // Не rememberTextFieldState: тот кладёт текст в сохранённое состояние окна, а здесь он — секрет.
    val state = remember { TextFieldState(value) }
    val current by rememberUpdatedState(value)
    val change by rememberUpdatedState(onValueChange)
    LaunchedEffect(value) { if (state.text.toString() != value) state.setTextAndPlaceCursorAtEnd(value) }
    LaunchedEffect(state) {
        snapshotFlow { state.text.toString() }.collect { if (it != current) change(it) }
    }
    return state
}

/**
 * Поле секрета. [onLock] задан — замочек в поле становится кнопкой (вид секрета: ПИН или пароль), [lockLabel] — что
 * она сделает. [matched] — повтор совпал: рамка зелёная. [errorText] — что не так при [isError]: TalkBack читает его
 * в самом поле вместо общего «Неверные данные».
 */
@Composable
fun PasswordField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    isError: Boolean = false,
    keyboardType: KeyboardType = KeyboardType.Password,
    onDone: (() -> Unit)? = null,
    matched: Boolean = false,
    onLock: (() -> Unit)? = null,
    lockLabel: String? = null,
    errorText: String? = null,
) {
    val state = rememberSyncedState(value, onValueChange)
    var visible by remember { mutableStateOf(false) }
    OutlinedSecureTextField(
        state = state,
        // Подпись — в одну строку: в незаполненном поле она стоит внутри, и перенос раздувал поле в высоту.
        label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        isError = isError,
        shape = RoundedCornerShape(16.dp),
        textObfuscationMode = if (visible) TextObfuscationMode.Visible else TextObfuscationMode.Hidden,
        keyboardOptions = KeyboardOptions(
            keyboardType = keyboardType,
            imeAction = if (onDone != null) ImeAction.Done else ImeAction.Default,
            autoCorrectEnabled = false,
        ),
        // Без onDone — обработчик по умолчанию: «Готово» тогда прячет клавиатуру.
        onKeyboardAction = onDone?.let { done -> KeyboardActionHandler { done() } },
        leadingIcon = {
            if (onLock == null) {
                Icon(painterResource(R.drawable.ic_lock), contentDescription = null, modifier = Modifier.size(20.dp))
            } else {
                // Замочек — переключатель вида: цвет темы говорит, что его можно нажать.
                IconButton(onClick = onLock) {
                    Icon(
                        painterResource(R.drawable.ic_lock),
                        contentDescription = lockLabel,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
        },
        trailingIcon = { EyeToggle(visible, { visible = !visible }) },
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.surface,
            unfocusedContainerColor = MaterialTheme.colorScheme.surface,
            errorContainerColor = MaterialTheme.colorScheme.surface,
        ).let { if (matched) it.copy(focusedIndicatorColor = strongColor, unfocusedIndicatorColor = strongColor) else it },
        modifier = modifier.fillMaxWidth().semantics {
            contentDataType = NoAutofill
            isSensitiveData = true
            if (isError && errorText != null) error(errorText)
        },
    )
}

/**
 * Секрет хранилища или заметки — не для менеджера паролей: «Сохранить пароль?» записал бы пароль скрытого
 * пространства в чужую (и часто облачную) базу, и отрицать его стало бы нечем. Compose такие узлы пропускает.
 * Рядом с ним на полях секрета — isSensitiveData: на Android 14+ их не читает служба спецвозможностей, если она
 * не настоящая (TalkBack — да, троян, ловящий ПИН через спецвозможности, — нет).
 */
internal val NoAutofill = ContentDataType.None

/** Цвет «сильного», «совпало» и «найдено»: зелёный из палитры меток — его контраст в обеих темах проверяет ContrastTest. */
internal val strongColor: Color
    @Composable @ReadOnlyComposable get() = LocalTagColors.current.palette[1]

/** Цвет «среднего» пароля: янтарный из той же палитры. */
internal val fairColor: Color
    @Composable @ReadOnlyComposable get() = LocalTagColors.current.palette[5]

@Composable
fun EyeToggle(visible: Boolean, onToggle: () -> Unit, modifier: Modifier = Modifier) {
    IconButton(onClick = onToggle, modifier = modifier) {
        Icon(
            painterResource(if (visible) R.drawable.ic_eye_off else R.drawable.ic_eye),
            contentDescription = stringResource(if (visible) R.string.hide_password else R.string.show_password),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * Самый короткий новый пароль защищённой заметки и зашифрованной копии. Шифротекст уходит в копии и
 * синхронизацию и перебирается там без счёта попыток, а тег GCM сам подтверждает верный пароль:
 * четыре знака сдаются за секунды. Заданные раньше, короче, открываются как прежде.
 */
const val MIN_NEW_PASSWORD = 8

@Composable
internal fun LockBar(title: String, onBack: () -> Unit) = ScreenBar(title, onBack, Modifier.statusBarsPadding())

/**
 * Note protection — the screen behind + → protected note. Устроен как шаг пароля при первом запуске: заголовок,
 * пароль со шкалой стойкости, повтор появляется с первым знаком. Подсказка — по кнопке: она нужна не всем, а
 * открытая видна каждому, кто возьмёт телефон, — раскрытое поле об этом и предупреждает.
 */
@Composable
fun CreateSecureNoteScreen(
    onBack: () -> Unit,
    onCreate: suspend (title: String, password: String, hint: String, bio: Boolean) -> Unit,
) {
    // Здесь набирают новый пароль: чужое окно поверх не должно ни ловить его, ни подставлять нажатия.
    GuardScreen(secure = true, noOverlay = true)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val draft = remember { SecretDraft(pinAllowed = false) }
    var title by remember { mutableStateOf("") }
    var hint by remember { mutableStateOf("") }
    var hinted by remember { mutableStateOf(false) }
    val canBio = remember { strongBiometricsAvailable(context) }
    var bio by remember { mutableStateOf(canBio) }
    var busy by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedContainerColor = colors.surface,
        unfocusedContainerColor = colors.surface,
    )

    fun submit() {
        // «Готово» на клавиатуре зовёт и второй раз, пока выводится ключ: вышло бы две заметки.
        if (busy) return
        draft.error = draft.validate()
        if (draft.error != null) return
        busy = true
        scope.launch {
            onCreate(title.trim(), draft.secret, hint.trim(), bio)
            busy = false
        }
    }

    SetupPage(
        title = stringResource(R.string.secure_screen_title),
        onBack = onBack,
        action = stringResource(R.string.create_secure_note),
        actionEnabled = draft.secret.isNotEmpty() && draft.repeat.isNotEmpty(),
        busy = busy,
        onAction = ::submit,
    ) {
        Text(
            stringResource(R.string.aes_notice),
            fontSize = 14.sp,
            color = colors.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp, bottom = 24.dp),
        )
        OutlinedTextField(
            value = title,
            onValueChange = { title = it },
            label = { Text(stringResource(R.string.note_title_field), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            singleLine = true,
            shape = RoundedCornerShape(16.dp),
            colors = fieldColors,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(16.dp))
        SecretFields(draft, onDone = ::submit)
        AnimatedContent(hinted, label = "hint") { open ->
            if (open) {
                val focus = remember { FocusRequester() }
                LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
                OutlinedTextField(
                    value = hint,
                    onValueChange = { hint = it },
                    label = { Text(stringResource(R.string.hint_optional), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingIcon = { Icon(painterResource(R.drawable.ic_hint), contentDescription = null, modifier = Modifier.size(20.dp)) },
                    // Убрать подсказку — то же, что не добавлять: поле снова прячется за кнопку.
                    trailingIcon = {
                        IconButton(onClick = { hint = ""; hinted = false }) {
                            Icon(painterResource(R.drawable.ic_close), contentDescription = stringResource(R.string.delete))
                        }
                    },
                    supportingText = { Text(stringResource(R.string.hint_warning)) },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth().padding(top = 16.dp).focusRequester(focus),
                )
            } else {
                // Значок — под замочком полей пароля: те же 14 dp от края.
                TextButton(
                    onClick = { hinted = true },
                    contentPadding = PaddingValues(start = 14.dp, top = 8.dp, end = 16.dp, bottom = 8.dp),
                    modifier = Modifier.padding(top = 8.dp),
                ) {
                    Icon(painterResource(R.drawable.ic_hint), contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(14.dp))
                    Text(stringResource(R.string.hint_add))
                }
            }
        }
        if (canBio) {
            // Подпись и переключатель — один узел: TalkBack читает их вместе, нажимается вся карточка.
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 16.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(colors.surface)
                    .border(1.dp, colors.outlineVariant, RoundedCornerShape(16.dp))
                    .toggleable(value = bio, role = Role.Switch) { bio = it }
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(40.dp).clip(CircleShape).background(colors.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painterResource(R.drawable.ic_fingerprint),
                        contentDescription = null,
                        tint = colors.onPrimaryContainer,
                        modifier = Modifier.size(22.dp),
                    )
                }
                Text(
                    stringResource(R.string.bio_unlock),
                    color = colors.onSurface,
                    modifier = Modifier.weight(1f).padding(horizontal = 16.dp),
                )
                Switch(checked = bio, onCheckedChange = null)
            }
        }
    }
}

/**
 * Password (or biometric) gate in front of one note. [prefs] — где считать промахи ([Attempts], общий
 * счёт на все защищённые заметки); без него экран пауз не делает.
 */
@Composable
fun UnlockNoteScreen(
    note: Note,
    canUseBio: Boolean,
    onBack: () -> Unit,
    onPassword: suspend (String) -> Boolean,
    onBio: suspend () -> Boolean,
    prefs: Prefs? = null,
) {
    GuardScreen(secure = true, noOverlay = true)
    val scope = rememberCoroutineScope()
    var password by remember { mutableStateOf("") }
    var error by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var showHint by remember { mutableStateOf(false) }
    var tries by remember { mutableIntStateOf(0) }
    val wait = rememberWait(prefs, "note", tries)

    fun tryPassword() {
        if (password.isEmpty() || busy || wait > 0) return
        busy = true
        val typed = password
        scope.launch {
            val ok = counted(prefs, "note") { onPassword(typed) }
            error = ok == false
            // Верный пароль сделал своё: не открыл заметку — значит, уходили, и вернуться мог другой.
            if (ok == true) password = "" else tries++
            busy = false
        }
    }

    TallScreen(
        Modifier
            .background(MaterialTheme.colorScheme.background)
            .imePadding()
            .navigationBarsPadding(),
        least = LEAST_FORM,
        head = { LockBar(stringResource(R.string.protected_note), onBack) },
    ) {
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(24.dp))
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(24.dp))
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                LockBadge()
                Spacer(Modifier.height(16.dp))
                Text(
                    note.title.take(TITLE_MAX).ifBlank { stringResource(R.string.untitled) },
                    fontSize = 20.sp,
                    fontWeight = FontWeight.SemiBold,
                    // Поле пароля под заголовком остаётся на экране и у самого длинного.
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.headingText(),
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    stringResource(R.string.enter_password),
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(18.dp))
                PasswordField(
                    password,
                    { password = it; error = false },
                    stringResource(R.string.password),
                    isError = error,
                    errorText = stringResource(R.string.wrong_password),
                )
                if (wait > 0) {
                    WaitText(wait)
                } else if (error) {
                    Text(
                        stringResource(R.string.wrong_password),
                        color = MaterialTheme.colorScheme.error,
                        fontSize = 13.sp,
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp).liveStatus(),
                    )
                }
                Spacer(Modifier.height(14.dp))
                Button(
                    onClick = { tryPassword() },
                    enabled = !busy && password.isNotEmpty() && wait == 0L,
                    modifier = Modifier.fillMaxWidth().heightIn(min = BUTTON_HEIGHT),
                ) {
                    val label = stringResource(R.string.open_note_action)
                    if (busy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp).semantics { contentDescription = label },
                            color = MaterialTheme.colorScheme.onPrimary,
                            strokeWidth = 2.dp,
                        )
                    } else {
                        Text(label)
                    }
                }
                if (canUseBio) {
                    Spacer(Modifier.height(10.dp))
                    OutlinedButton(
                        onClick = {
                            if (!busy) {
                                busy = true
                                scope.launch { try { onBio() } finally { busy = false } }
                            }
                        },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth().heightIn(min = BUTTON_HEIGHT),
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_lock),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(stringResource(R.string.open_with_bio), modifier = Modifier.padding(start = 8.dp))
                    }
                }
                if (note.hint.isNotBlank()) {
                    // Подсказка открывается в той же кнопке: живой узел, чтобы TalkBack прочёл её сразу.
                    TextButton(onClick = { showHint = !showHint }, modifier = Modifier.liveStatus()) {
                        Text(if (showHint) stringResource(R.string.hint_is, note.hint) else stringResource(R.string.forgot_password))
                    }
                }
            }
        }
    }
}

/**
 * Пауза после череды промахов ([Attempts]): сколько ещё ждать, мс. Пока идёт, пересчитывается раз в
 * секунду. [tries] меняют после каждой попытки — промах мог начать новую паузу. Без [prefs] пауз нет.
 */
@Composable
internal fun rememberWait(prefs: Prefs?, kind: String, tries: Int): Long {
    var left by remember { mutableLongStateOf(0L) }
    LaunchedEffect(prefs, kind, tries) {
        if (prefs == null) return@LaunchedEffect
        do {
            left = Attempts.waitMs(prefs, kind)
            if (left > 0) delay(left.coerceAtMost(1_000L))
        } while (left > 0)
    }
    return left
}

/** «Слишком много попыток» с обратным отсчётом до следующей. */
@Composable
internal fun WaitText(ms: Long) {
    val seconds = (ms + 999) / 1_000
    // Вслух — только в первую секунду паузы, с её длиной: живой отсчёт TalkBack читал бы каждую секунду.
    val start = remember { seconds }
    Text(
        stringResource(R.string.auth_attempts_wait, DateUtils.formatElapsedTime(seconds)),
        color = MaterialTheme.colorScheme.error,
        fontSize = 13.sp,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp).then(if (seconds == start) Modifier.liveStatus() else Modifier),
    )
}

/**
 * Проверка секрета со счётом промахов. null — идёт пауза, и проверки не было. Итог пишется до того,
 * как его увидит человек, и мимо области экрана. Проверка и запись итога — одно целое без отмены:
 * верный пароль сам уводит с экрана (хранилище публикует сеанс ещё посреди [check], заметка открывается
 * изнутри него), и отмена на возврате выбросила бы итог вместе с записью удачи — промахи копились бы
 * до пауз. [check] бросил — ответа нет, и не пишется ни удача, ни промах: поломка или вход, опоздавший к
 * сеансу другого окна ([com.pwnall.note.VaultAlreadyOpenException]). Без [prefs] — просто [check].
 */
internal suspend fun counted(prefs: Prefs?, kind: String, check: suspend () -> Boolean): Boolean? {
    if (prefs == null) return check()
    if (Attempts.waitMs(prefs, kind) > 0) return null
    // Тот же диспетчер: на выходе из такого withContext итог не выбрасывается и у отменённого вызывающего.
    return withContext(NonCancellable) {
        val ok = check()
        withContext(Dispatchers.IO) { if (ok) Attempts.succeeded(prefs, kind) else Attempts.failed(prefs, kind) }
        ok
    }
}

/**
 * То же для окон, где о пароле хранилища отвечает само действие: новое пространство и смена пароля. [named] —
 * человек назвал в окне пароль, который действие проверяет раньше нового ([passwordKnown]). null — идёт пауза, и
 * действия не было.
 */
internal suspend fun countedAction(prefs: Prefs, named: Boolean, action: suspend () -> Unit): Result<Unit>? {
    if (Attempts.waitMs(prefs, "vault") > 0) return null
    return withContext(NonCancellable) {
        val result = runCatching { action() }
        withContext(Dispatchers.IO) {
            when (passwordKnown(result.exceptionOrNull(), named)) {
                true -> Attempts.succeeded(prefs, "vault")
                false -> Attempts.failed(prefs, "vault")
                null -> Unit
            }
        }
        result
    }
}

/**
 * Что исход действия говорит о человеке: true — назвал верный пароль, false — промах, null — ничего. «Такой пароль
 * уже открывает пространство» без названного пароля — ответ на догадку и тоже промах: иначе угадывали бы без пауз.
 */
internal fun passwordKnown(failure: Throwable?, named: Boolean): Boolean? = when (failure) {
    null -> true.takeIf { named }
    is PasswordInUseException -> named
    // Не назвал — не подошёл секрет, который хранит сам телефон.
    is WrongPasswordException -> false.takeIf { named }
    else -> null
}
