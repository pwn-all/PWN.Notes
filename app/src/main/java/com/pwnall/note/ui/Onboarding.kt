package com.pwnall.note.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.StatFs
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RichTooltip
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isSensitiveData
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.pwnall.note.Prefs
import com.pwnall.note.R
import com.pwnall.note.Vault
import com.pwnall.note.vault.Container
import com.pwnall.note.vault.PlainSecret
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Стартовый размер хранилища — гигабайт (1,1 ГБ в десятичных), без вопроса человеку: кончится — вырастет сам
 * (RFC 7.5). Тот же — у переноса с 3.x.
 */
internal const val START_RESERVE = 1L shl 30

/** Старт, когда гигабайта на телефоне нет: хранилище всё равно растёт само, пока есть место. */
internal const val SMALL_RESERVE = 256L shl 20

/** Гигабайт — только если после него телефону останется место: файл хранилища не сжимается. [free] — свободно на диске. */
internal fun startReserve(free: Long): Long =
    if (Container.HEADER_BYTES + START_RESERVE + (64L shl 20) <= free) START_RESERVE else SMALL_RESERVE

private enum class SetupStep { Welcome, Mode, Recovery, Secret }

/** Доля хода ползунка, за которую гаснут подписи сторон; выбранная проявляется только после неё. */
private const val LABELS_SWAP = 0.25f

/**
 * Первый запуск: приветствие, разрешение на уведомления, выбор режима ползунком. Обычный — хранилище
 * без пароля ([PlainSecret]) с резервом в гигабайт; защищённый — ПИН или пароль, затем резерв.
 * Резерв в обоих растёт сам ([com.pwnall.note.vault.Space.diskRoom]).
 */
@Composable
fun VaultSetupScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { Prefs(context) }
    val window = LocalLifecycleOwner.current.lifecycle
    var step by remember { mutableStateOf(SetupStep.Welcome) }
    var secure by remember { mutableStateOf<Boolean?>(null) }
    val draft = remember { SecretDraft() }
    // Обычный режим: секрет пространства, он же код восстановления. Заводится, когда его показывают, а не при создании.
    var recovery by remember { mutableStateOf<CharArray?>(null) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var disclose by remember { mutableStateOf(false) }
    val free = remember { runCatching { StatFs(context.filesDir.path).availableBytes }.getOrDefault(0L) }
    val reserve = startReserve(free)
    val askNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { step = SetupStep.Mode }

    fun create() {
        if (busy) return
        val plain = secure == false
        busy = true
        failed = false
        val secret = if (plain) recovery?.copyOf() ?: return else draft.secret.toCharArray()
        val pin = !plain && draft.pinMode
        val blocks = (reserve / Container.BLOCK).toInt()
        scope.launch {
            // Целиком, даже если экран ушёл: хранилище без записанного секрета обычного режима не открыть ничем.
            val ok = withContext(NonCancellable + Dispatchers.IO) {
                var sealed = false
                val result = runCatching {
                    // Хранилище уже есть — экран создания показан по ошибке: секрет того хранилища не трогаем.
                    check(!Vault.file(context).exists()) { "хранилище уже есть" }
                    // Секрет — раньше хранилища: умри приложение посреди создания, он уже на месте. А под паролем секрет
                    // такой брошенной попытки — чужой: он оставил бы хранилище без замка при уходе.
                    if (plain) {
                        prefs.plainSecret = PlainSecret.seal(secret)
                        sealed = true
                    } else {
                        Vault.forgetPlain(prefs)
                    }
                    prefs.pinLock = pin
                    // Дальше сразу список заметок, без второго приветствия.
                    prefs.onboarded = true
                    Vault.create(context, secret, blocks, window)
                }
                secret.fill('\u0000')
                // Убираем только запечатанное этим вызовом.
                if (result.isFailure && sealed) Vault.forgetPlain(prefs)
                result.isSuccess
            }
            busy = false
            failed = !ok
        }
    }

    fun back() {
        step = when (step) {
            SetupStep.Secret -> SetupStep.Mode
            SetupStep.Recovery -> {
                recovery?.fill('\u0000')
                recovery = null
                SetupStep.Mode
            }
            else -> SetupStep.Welcome
        }
    }
    BackHandler(enabled = step != SetupStep.Welcome && !busy, onBack = ::back)

    AnimatedContent(
        step,
        transitionSpec = {
            val forward = targetState > initialState
            (slideInHorizontally { if (forward) it else -it } + fadeIn()) togetherWith
                (slideOutHorizontally { if (forward) -it / 3 else it / 3 } + fadeOut())
        },
        label = "onboarding",
    ) { shown ->
        when (shown) {
            SetupStep.Welcome -> StartScreen {
                val asked = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                if (asked) disclose = true else step = SetupStep.Mode
            }
            SetupStep.Mode -> SetupPage(
                title = stringResource(R.string.setup_mode_title),
                onBack = ::back,
                action = stringResource(R.string.permission_continue),
                actionEnabled = secure != null,
                busy = busy,
                onAction = {
                    if (secure == true) {
                        step = SetupStep.Secret
                    } else {
                        if (recovery == null) recovery = PlainSecret.generate()
                        step = SetupStep.Recovery
                    }
                },
            ) {
                Spacer(Modifier.height(32.dp))
                ModeSlider(secure) { secure = it; failed = false }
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
                        ModeCard(mode)
                    }
                }
                if (failed) FailedText()
            }
            SetupStep.Recovery -> {
                GuardScreen(secure = true)
                SetupPage(
                    title = stringResource(R.string.setup_recovery_title),
                    onBack = ::back,
                    action = stringResource(R.string.create),
                    actionEnabled = recovery != null,
                    busy = busy,
                    onAction = ::create,
                ) {
                    Text(
                        stringResource(R.string.setup_recovery_desc),
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp, bottom = 24.dp),
                    )
                    recovery?.let { RecoveryCode(String(it)) }
                    if (failed) FailedText()
                }
            }
            SetupStep.Secret -> {
                GuardScreen(secure = true, noOverlay = true)
                val focus = remember { FocusRequester() }
                LaunchedEffect(draft.pinMode) { runCatching { focus.requestFocus() } }
                // Размер не спрашиваем: секрет годен — хранилище создаётся сразу, на стартовом размере.
                fun next() {
                    draft.error = draft.validate()
                    if (draft.error == null) create()
                }
                SetupPage(
                    title = stringResource(R.string.setup_secret_title),
                    onBack = ::back,
                    action = stringResource(R.string.create),
                    actionEnabled = draft.secret.isNotEmpty() && draft.repeat.isNotEmpty(),
                    busy = busy,
                    onAction = ::next,
                ) {
                    Text(
                        stringResource(R.string.vault_create_desc),
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp, bottom = 24.dp),
                    )
                    SecretFields(draft, onDone = ::next, modifier = Modifier.focusRequester(focus))
                    if (failed) FailedText()
                }
            }
        }
    }

    if (disclose) {
        PermissionDisclosure(
            icon = R.drawable.ic_clock,
            title = stringResource(R.string.reminders),
            message = stringResource(R.string.disclose_notify),
            onDismiss = { disclose = false; step = SetupStep.Mode },
        ) {
            disclose = false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) askNotify.launch(Manifest.permission.POST_NOTIFICATIONS) else step = SetupStep.Mode
        }
    }
}

/** Код восстановления крупно и моноширинно, по группе на ячейку: его переписывают на бумагу. */
@Composable
internal fun RecoveryCode(code: String) {
    // TalkBack читает код по знаку и с паузой между группами, а не одним длинным словом.
    val spoken = code.split('-').joinToString(", ") { it.toList().joinToString(" ") }
    Text(
        code.chunked(10).joinToString("\n"),
        fontFamily = FontFamily.Monospace,
        fontSize = 22.sp,
        lineHeight = 32.sp,
        textAlign = TextAlign.Center,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(vertical = 20.dp, horizontal = 12.dp)
            .semantics {
                isSensitiveData = true
                contentDescription = spoken
            },
    )
}

/** Страница шага: назад, крупный заголовок, содержимое и кнопка внизу. Так же устроены перенос и защита заметки. */
@Composable
internal fun SetupPage(
    title: String,
    onBack: (() -> Unit)?,
    action: String,
    actionEnabled: Boolean,
    onAction: () -> Unit,
    busy: Boolean = false,
    content: @Composable () -> Unit,
) {
    TallScreen(
        Modifier
            .background(MaterialTheme.colorScheme.background)
            .imePadding()
            .navigationBarsPadding(),
        least = LEAST_FORM,
        head = {
            // Без [onBack] — первая страница: вместо стрелки пустая полоса той же высоты.
            if (onBack != null) LockBar("", onBack) else Spacer(Modifier.statusBarsPadding().height(64.dp))
        },
        foot = {
            Button(
                onClick = onAction,
                enabled = actionEnabled && !busy,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp).heightIn(min = BUTTON_HEIGHT),
            ) {
                if (busy) {
                    // Кнопка без текста осталась бы безымянной: имя ей даёт кружок.
                    CircularProgressIndicator(
                        Modifier.size(20.dp).semantics { contentDescription = action },
                        color = MaterialTheme.colorScheme.onPrimary,
                        strokeWidth = 2.dp,
                    )
                } else {
                    Text(action)
                }
            }
        },
    ) {
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp),
        ) {
            Text(
                title,
                fontSize = 26.sp,
                lineHeight = 32.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.headingText(),
            )
            content()
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun FailedText() = Text(
    stringResource(R.string.vault_create_failed),
    color = MaterialTheme.colorScheme.error,
    fontSize = 13.sp,
    modifier = Modifier.fillMaxWidth().padding(top = 16.dp).liveStatus(),
)

/**
 * Выбор режима ползунком: он стоит посередине, влево — обычный, вправо — защищённый. Отпущенный ближе
 * к краю (или брошенный к нему) доезжает до края, иначе возвращается. Касание половины дорожки — то же
 * самое: тянуть не обязательно, и читалка экрана выбирает так же, как радиокнопкой.
 */
@Composable
internal fun ModeSlider(choice: Boolean?, onChoice: (Boolean?) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    var position by remember { mutableFloatStateOf(if (choice == null) 0f else if (choice) 1f else -1f) }
    var travel by remember { mutableFloatStateOf(0f) }
    var width by remember { mutableFloatStateOf(0f) }
    val thumb = 60.dp
    val density = LocalDensity.current
    // Ползунок с полями по 6 dp: столько от края дорожки он не доходит.
    val thumbRoom = with(density) { (thumb + 12.dp).toPx() }
    val thumbPx = with(density) { thumb.toPx() }
    val fadePx = with(density) { 12.dp.toPx() }
    // Края ползунка по ширине дорожки: подписи гаснут, не дожидаясь, пока он на них наедет.
    fun thumbFrom() = width / 2f + position * travel - thumbPx / 2f
    fun thumbTo() = thumbFrom() + thumbPx
    // Подпись шириной [textWidth] с центром в [center]: насколько она свободна от ползунка.
    fun clear(center: Float, textWidth: Float) = clearance(center - textWidth / 2f, center + textWidth / 2f, thumbFrom(), thumbTo(), fadePx)
    // Половины дорожки по бокам от места ползунка в покое: центр каждой — там, где стоит её подпись.
    fun halfCenter(right: Boolean) = ((width - thumbPx) / 4f).let { if (right) width - it else it }
    // Свободная от ползунка часть дорожки: подпись выбранного режима держится посередине неё.
    fun freeCenter() = if (position < 0f) (thumbTo() + width) / 2f else thumbFrom() / 2f
    // Подписи сменяют друг друга, а не наплывают: прежние гаснут за первую четверть хода, выбранная проявляется после.
    fun sideAlpha() = (1f - abs(position) / LABELS_SWAP).coerceAtLeast(0f)
    fun chosenAlpha() = ((abs(position) - LABELS_SWAP) / (1f - LABELS_SWAP)).coerceIn(0f, 1f)

    fun pick(target: Boolean?) {
        if (target != choice) haptic.performHapticFeedback(HapticFeedbackType.Confirm)
        onChoice(target)
        scope.launch {
            val to = if (target == null) 0f else if (target) 1f else -1f
            animate(position, to, animationSpec = spring(dampingRatio = 0.6f, stiffness = Spring.StiffnessMediumLow)) { value, _ ->
                position = value
            }
        }
    }

    val lean = abs(position)
    val track = lerp(colors.surfaceVariant, colors.primaryContainer, lean)
    // Дорожка одинакова во всех письменностях: влево — обычный, вправо — защищённый.
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(72.dp)
                .clip(CircleShape)
                .background(track)
                .border(1.dp, colors.outline, CircleShape)
                .onSizeChanged {
                    width = it.width.toFloat()
                    travel = (it.width - thumbRoom) / 2f
                }
                .draggable(
                    orientation = Orientation.Horizontal,
                    state = rememberDraggableState { delta ->
                        if (travel > 0f) position = (position + delta / travel).coerceIn(-1f, 1f)
                    },
                    onDragStopped = { velocity ->
                        val flung = position + velocity / 4000f
                        pick(if (flung < -0.45f) false else if (flung > 0.45f) true else null)
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            Row(Modifier.fillMaxSize().selectableGroup()) {
                SliderSide(R.string.setup_mode_plain, choice == false, Modifier.weight(1f), { sideAlpha() * clear(halfCenter(false), it) }) { pick(false) }
                Spacer(Modifier.width(thumb))
                SliderSide(R.string.setup_mode_secure, choice == true, Modifier.weight(1f), { sideAlpha() * clear(halfCenter(true), it) }) { pick(true) }
            }
            // Выбранный режим — подписью посередине свободной стороны дорожки: ползунок уходит от неё и не режет.
            var chosenWidth by remember { mutableFloatStateOf(0f) }
            Text(
                stringResource(if (position < 0f) R.string.setup_mode_plain else R.string.setup_mode_secure),
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.onPrimaryContainer,
                // Читалке хватает радиокнопок половин: эта надпись их только повторяет.
                modifier = Modifier
                    .offset { IntOffset((freeCenter() - width / 2f).roundToInt(), 0) }
                    .onSizeChanged { chosenWidth = it.width.toFloat() }
                    .graphicsLayer { alpha = chosenAlpha() * clear(freeCenter(), chosenWidth) }
                    .clearAndSetSemantics { },
            )
            Box(
                Modifier
                    .offset { IntOffset((position * travel).roundToInt(), 0) }
                    .size(thumb)
                    .shadow(8.dp, CircleShape)
                    .clip(CircleShape)
                    .background(colors.primary),
                contentAlignment = Alignment.Center,
            ) {
                Crossfade(if (position < -0.15f) -1 else if (position > 0.15f) 1 else 0, label = "thumb") { side ->
                    when (side) {
                        0 -> Row {
                            Icon(painterResource(R.drawable.ic_back), null, Modifier.size(18.dp), tint = colors.onPrimary)
                            Icon(
                                painterResource(R.drawable.ic_back), null,
                                Modifier.size(18.dp).graphicsLayer { rotationY = 180f },
                                tint = colors.onPrimary,
                            )
                        }
                        else -> Icon(
                            painterResource(if (side < 0) R.drawable.ic_feather else R.drawable.ic_lock),
                            contentDescription = null,
                            tint = colors.onPrimary,
                            modifier = Modifier.size(26.dp),
                        )
                    }
                }
            }
        }
    }
}

/**
 * 0…1: насколько отрезок подписи [from, to] свободен от ползунка [thumbFrom, thumbTo]. Гаснет на последних [fade]
 * перед касанием и ноль, пока ползунок над ней: край ползунка не режет видимый текст.
 */
internal fun clearance(from: Float, to: Float, thumbFrom: Float, thumbTo: Float, fade: Float): Float =
    (maxOf(thumbFrom - to, from - thumbTo) / fade).coerceIn(0f, 1f)

/** Половина дорожки: подпись режима и касание, которое его выбирает. [alpha] — по ширине самой подписи. */
@Composable
private fun SliderSide(label: Int, selected: Boolean, modifier: Modifier, alpha: (textWidth: Float) -> Float, onClick: () -> Unit) {
    var textWidth by remember { mutableFloatStateOf(0f) }
    val text = stringResource(label)
    Box(
        modifier
            .fillMaxSize()
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            // Подпись выбранной стороны погашена (альфа 0), и прозрачный текст TalkBack мог бы не взять: имя — явно.
            .semantics { contentDescription = text },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .padding(horizontal = 8.dp)
                .onSizeChanged { textWidth = it.width.toFloat() }
                .graphicsLayer { this.alpha = alpha(textWidth) },
        )
    }
}

/** Что выбрано и что это значит: значок, название и пара строк. */
@Composable
internal fun ModeCard(secure: Boolean) {
    val colors = MaterialTheme.colorScheme
    // Что значит выбранный режим — одним узлом и вслух сразу после выбора.
    Row(
        Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { }
            .liveStatus()
            .clip(RoundedCornerShape(24.dp))
            .background(colors.surface)
            .border(1.dp, colors.outlineVariant, RoundedCornerShape(24.dp))
            .padding(20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(48.dp).clip(CircleShape).background(colors.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painterResource(if (secure) R.drawable.ic_lock else R.drawable.ic_feather),
                contentDescription = null,
                tint = colors.onPrimaryContainer,
                modifier = Modifier.size(24.dp),
            )
        }
        Column(Modifier.padding(start = 16.dp)) {
            Text(
                stringResource(if (secure) R.string.setup_mode_secure else R.string.setup_mode_plain),
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.onSurface,
            )
            Text(
                stringResource(if (secure) R.string.setup_mode_secure_desc else R.string.setup_mode_plain_desc),
                fontSize = 14.sp,
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

