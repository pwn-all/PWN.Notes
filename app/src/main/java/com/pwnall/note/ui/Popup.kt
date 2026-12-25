package com.pwnall.note.ui

import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TimeInput
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TimePickerLayoutType
import androidx.compose.material3.TimePickerState
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.Role
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import kotlinx.coroutines.launch
import com.pwnall.note.R

/** Скругления окна и его кнопок — те же, что были у подтверждения удаления. */
private val POPUP_SHAPE = RoundedCornerShape(28.dp)
private val POPUP_BUTTON_SHAPE = RoundedCornerShape(14.dp)

/**
 * Одно всплывающее окно на все случаи: значок, заголовок, пояснение и кнопки в ряд.
 *
 * Раньше подтверждение удаления было нарисовано вручную и выглядело своим, а всё остальное —
 * «Готово», «Не вышло», «Тут карт нет» — доставалось системному окну и выглядело чужим.
 * Теперь вид один, а разными остаются только значок, цвет и кнопки.
 *
 * Появляется окно не рывком: карточка подрастает и проявляется. Закрывается оно сразу —
 * уводить анимацией нечего: [Dialog] уносит с собой всё окно, включая затемнение.
 */
@Composable
fun PopupDialog(
    @DrawableRes icon: Int,
    title: String,
    message: String? = null,
    tint: Color = MaterialTheme.colorScheme.primary,
    onDismiss: () -> Unit,
    buttons: @Composable RowScope.() -> Unit,
) {
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { shown = true }
    Dialog(
        onDismissRequest = onDismiss,
        // Ширину считаем сами: у системного окна она фиксирована, а карточке нужно место
        // под анимацию — иначе рост упирается в края и читается как подёргивание.
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        AnimatedVisibility(
            visible = shown,
            enter = fadeIn(tween(120)) +
                scaleIn(tween(220, easing = FastOutSlowInEasing), initialScale = 0.88f),
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 28.dp)
                    .widthIn(max = 360.dp)
                    .clip(POPUP_SHAPE)
                    .background(AlertDialogDefaults.containerColor)
                    // Окно своё, не AlertDialog: заголовок для TalkBack при появлении задаём сами.
                    .semantics { paneTitle = title }
                    .padding(24.dp),
            ) {
                // Листается всё, кроме кнопок: крупным шрифтом и на лежачем экране один заголовок занимает его весь.
                Column(
                    Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(
                        painterResource(icon),
                        contentDescription = null,
                        tint = tint,
                        modifier = Modifier.size(36.dp),
                    )
                    Spacer(Modifier.height(16.dp))
                    // Как у окна Material 3 со значком: заголовок headlineSmall по центру под значком, пояснение —
                    // от начала строки (абзацы по центру читаются тяжело).
                    Text(
                        title,
                        style = MaterialTheme.typography.headlineSmall,
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (!message.isNullOrBlank()) {
                        Spacer(Modifier.height(16.dp))
                        Text(
                            message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                Spacer(Modifier.height(24.dp))
                // Кнопки одной ширины и рядом: в таком окне отказ равноправен согласию.
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    content = buttons,
                )
            }
        }
    }
}

/** Кнопка окна: заливка выводится из своего же цвета, поэтому остаётся собой и в тёмной теме. */
@Composable
fun RowScope.PopupButton(text: String, tint: Color, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = Modifier.weight(1f),
        shape = POPUP_BUTTON_SHAPE,
        colors = ButtonDefaults.buttonColors(
            containerColor = tint.copy(alpha = 0.12f),
            contentColor = tint,
        ),
    ) { Text(text) }
}

/** Отказ: контур, а не заливка — соглашаются в этом окне заметнее, чем отказываются. */
@Composable
fun RowScope.PopupCancel(text: String, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        modifier = Modifier.weight(1f),
        shape = POPUP_BUTTON_SHAPE,
        colors = ButtonDefaults.outlinedButtonColors(
            contentColor = MaterialTheme.colorScheme.onSurface,
        ),
    ) { Text(text) }
}

/**
 * Окно, которое просто сообщает: «Готово», «Не вышло», «Такого приложения нет».
 * Одна кнопка, и она же закрывает окно — отвечать тут не на что.
 */
@Composable
fun NoticeDialog(
    title: String,
    message: String? = null,
    @DrawableRes icon: Int = R.drawable.ic_check,
    tint: Color = MaterialTheme.colorScheme.primary,
    label: String? = null,
    onDismiss: () -> Unit,
) {
    PopupDialog(icon = icon, title = title, message = message, tint = tint, onDismiss = onDismiss) {
        PopupButton(label ?: stringResource(R.string.got_it), tint, onDismiss)
    }
}

/** Окно с вопросом, на который отвечают «да» или «нет». Опасное подтверждение — [DeleteConfirm]. */
@Composable
fun ConfirmDialog(
    @DrawableRes icon: Int,
    title: String,
    message: String? = null,
    confirmLabel: String,
    dismissLabel: String? = null,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val accent = MaterialTheme.colorScheme.primary
    PopupDialog(icon = icon, title = title, message = message, tint = accent, onDismiss = onDismiss) {
        PopupCancel(dismissLabel ?: stringResource(R.string.cancel), onDismiss)
        PopupButton(confirmLabel, accent, onConfirm)
    }
}

/**
 * Уходят, а последние правки до диска не дошли. Остаться — повторить запись следующим «Назад»; уйти можно всегда:
 * место на телефоне может не появиться вовсе. Замок по уходу из приложения и погасшему экрану не ждёт ответа —
 * об этом и говорит текст: открытое хранилище на погасшем телефоне хуже потерянной правки.
 */
@Composable
fun UnsavedDialog(onStay: () -> Unit, onLeave: () -> Unit) {
    val danger = MaterialTheme.colorScheme.error
    PopupDialog(
        icon = R.drawable.ic_close,
        title = stringResource(R.string.unsaved_title),
        message = stringResource(R.string.unsaved_msg),
        tint = danger,
        onDismiss = onStay,
    ) {
        PopupCancel(stringResource(R.string.unsaved_leave), onLeave)
        PopupButton(stringResource(R.string.unsaved_stay), MaterialTheme.colorScheme.primary, onStay)
    }
}

/**
 * Своё объяснение прямо перед системным запросом разрешения: что берём и зачем. Так требует
 * Play (Prominent Disclosure), и система спрашивается только после «Продолжить» —
 * «Не сейчас» просто закрывает окно.
 */
@Composable
fun PermissionDisclosure(
    @DrawableRes icon: Int,
    title: String,
    message: String,
    onDismiss: () -> Unit,
    onContinue: () -> Unit,
) = ConfirmDialog(
    icon = icon,
    title = title,
    message = message,
    confirmLabel = stringResource(R.string.permission_continue),
    dismissLabel = stringResource(R.string.not_now),
    onDismiss = onDismiss,
    onConfirm = onContinue,
)

/**
 * Одно окно подтверждения на все удаления: из списка, из заметки, у вложения и в корзине.
 * Удаление — единственное необратимое действие в приложении; спрашивать про него
 * по-разному в четырёх местах значит рано или поздно где-то не спросить вовсе.
 */
@Composable
fun DeleteConfirm(
    title: String,
    message: String? = null,
    confirmLabel: String? = null,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val danger = MaterialTheme.colorScheme.error
    PopupDialog(
        icon = R.drawable.ic_trash,
        title = title,
        message = message,
        tint = danger,
        onDismiss = onDismiss,
    ) {
        PopupCancel(stringResource(R.string.cancel), onDismiss)
        PopupButton(confirmLabel ?: stringResource(R.string.delete), danger, onConfirm)
    }
}

/** Насколько надо потянуть шторку вверх, чтобы она убралась, а не вернулась на место. */
private val SHEET_DISMISS = 56.dp

/**
 * Шторка сверху — зеркало нижней: выезжает из-под заголовка, ручка у неё внизу, и убирают её
 * движением вверх. Высотой она по содержимому — до низа экрана не доходит.
 *
 * Своё окно, как у нижней шторки: над клавиатурой и заголовком, с системной кнопкой «Назад».
 * Затемнение рисуем сами — тогда оно уходит вместе со шторкой, а не гаснет рывком.
 */
@Composable
fun TopSheet(onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val shown = remember { MutableTransitionState(false).apply { targetState = true } }
    val drag = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val dismiss by rememberUpdatedState(onDismiss)
    val threshold = with(LocalDensity.current) { SHEET_DISMISS.toPx() }
    fun close() {
        shown.targetState = false
    }
    // Окно убираем, только когда шторка уехала совсем: иначе анимация оборвалась бы на середине.
    LaunchedEffect(shown.isIdle, shown.currentState) {
        if (shown.isIdle && !shown.currentState) dismiss()
    }
    Dialog(
        onDismissRequest = ::close,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect { window?.setDimAmount(0f) }
        val closeLabel = stringResource(R.string.cancel)
        val menuLabel = stringResource(R.string.menu)
        Box(Modifier.fillMaxSize()) {
            AnimatedVisibility(shown, enter = fadeIn(), exit = fadeOut()) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.32f))
                        // Как у затемнения нижней шторки Material: TalkBack называет, что сделает нажатие.
                        .clickable(
                            interactionSource = null,
                            indication = null,
                            onClickLabel = closeLabel,
                            onClick = ::close,
                        )
                        .semantics { contentDescription = closeLabel },
                )
            }
            AnimatedVisibility(
                shown,
                enter = slideInVertically { -it },
                exit = slideOutVertically { -it },
            ) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .graphicsLayer { translationY = drag.value }
                        .clip(RoundedCornerShape(bottomStart = 28.dp, bottomEnd = 28.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerLow)
                        .semantics { paneTitle = menuLabel }
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                        .draggable(
                            orientation = Orientation.Vertical,
                            state = rememberDraggableState { delta ->
                                // Вниз шторке ехать некуда — тянется она только вверх.
                                scope.launch { drag.snapTo((drag.value + delta).coerceAtMost(0f)) }
                            },
                            onDragStopped = { velocity ->
                                if (drag.value < -threshold || velocity < -1000f) close() else drag.animateTo(0f)
                            },
                        ),
                ) {
                    // Пунктов бывает больше, чем влезает в лежачий экран, — тогда они листаются.
                    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                        content()
                    }
                    // Ручку тянут вверх — TalkBack так не умеет, поэтому для него она кнопка «закрыть».
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .semantics {
                                contentDescription = closeLabel
                                role = Role.Button
                                onClick { close(); true }
                            }
                            .padding(vertical = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            Modifier
                                .size(width = 32.dp, height = 4.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)),
                        )
                    }
                }
            }
        }
    }
}

/** Пункт меню действий: значок, подпись и само действие. [danger] — необратимое: красным и под разделителем. */
class MenuAction(
    @DrawableRes val icon: Int,
    val label: String,
    val danger: Boolean = false,
    val enabled: Boolean = true,
    val onClick: () -> Unit,
)

/**
 * Меню действий по Material 3 — одно на все меню приложения: у заметки в списке, у папки, у вложений и геометки.
 * Значок перед каждым пунктом, скруглённая поверхность в цветах темы; опасное действие — красным и отделено
 * чертой, чтобы не попасть в него мимоходом. Меню закрывается раньше, чем выполняется действие.
 */
@Composable
fun ActionMenu(expanded: Boolean, onDismiss: () -> Unit, actions: List<MenuAction>) = AppMenu(expanded, onDismiss) {
    actions.forEachIndexed { index, action ->
        if (action.danger && index > 0) HorizontalDivider(Modifier.padding(vertical = 4.dp))
        val colors = MaterialTheme.colorScheme
        DropdownMenuItem(
            text = { Text(action.label, style = MaterialTheme.typography.bodyLarge) },
            leadingIcon = {
                Icon(
                    painterResource(action.icon),
                    contentDescription = null,
                    tint = if (action.danger) colors.error else colors.onSurfaceVariant,
                    modifier = Modifier.size(22.dp),
                )
            },
            colors = MenuDefaults.itemColors(textColor = if (action.danger) colors.error else colors.onSurface),
            enabled = action.enabled,
            onClick = {
                onDismiss()
                action.onClick()
            },
        )
    }
}

/**
 * Окно Material 3, у которого содержимое листается, — вместо самого AlertDialog везде, где он нужен. Тот лишнее молча
 * обрезает: на лежачем экране, крупным шрифтом или с десятками меток до нижнего было не дотянуться. Заголовок и
 * кнопки стоят на месте. Список внутри, который листается сам, обязан иметь предел высоты (heightIn).
 */
@Composable
fun AppDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: @Composable (() -> Unit)? = null,
    title: @Composable (() -> Unit)? = null,
    properties: DialogProperties = DialogProperties(),
    text: @Composable (ColumnScope.() -> Unit)? = null,
) = AlertDialog(
    onDismissRequest = onDismissRequest,
    confirmButton = confirmButton,
    dismissButton = dismissButton,
    title = title,
    text = text?.let { { Column(Modifier.verticalScroll(rememberScrollState()), content = it) } },
    properties = properties,
)

/** Ниже этого окна циферблат с часами над ним в [AppDialog] не помещается. */
private val CLOCK_WINDOW = 600.dp

/**
 * Время в [AppDialog]. В низком окне его набирают: сам TimePicker ставит там часы сбоку от циферблата, а окну хватает
 * ширины только на что-то одно — циферблат накрывал минуты и был обрезан. Листать его нельзя: палец крутит стрелку.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ClockPicker(clock: TimePickerState) {
    val height = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
    if (height < CLOCK_WINDOW) TimeInput(clock) else TimePicker(clock, layoutType = TimePickerLayoutType.Vertical)
}

/** Нижняя шторка, у которой содержимое листается, — вместо самой ModalBottomSheet; см. [AppDialog]. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppSheet(
    onDismissRequest: () -> Unit,
    sheetState: SheetState = rememberBottomSheetState(initialValue = SheetValue.Hidden),
    containerColor: Color = BottomSheetDefaults.ContainerColor,
    content: @Composable ColumnScope.() -> Unit,
) = ModalBottomSheet(onDismissRequest = onDismissRequest, sheetState = sheetState, containerColor = containerColor) {
    Column(Modifier.verticalScroll(rememberScrollState()), content = content)
}

/** Поверхность меню приложения: та же форма и цвет у меню действий и у меню выбора (язык блока кода). */
@Composable
fun AppMenu(expanded: Boolean, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) = DropdownMenu(
    expanded = expanded,
    onDismissRequest = onDismiss,
    shape = MaterialTheme.shapes.large,
    containerColor = MaterialTheme.colorScheme.surfaceContainer,
    content = content,
)
