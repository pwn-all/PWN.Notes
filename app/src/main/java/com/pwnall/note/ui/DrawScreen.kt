package com.pwnall.note.ui

import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import androidx.core.graphics.createBitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke as StrokeStyle
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.pwnall.note.R
import com.pwnall.note.Sketch
import com.pwnall.note.Stroke
import java.io.ByteArrayOutputStream
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Рисование пальцем или пером.
 *
 * Готовые цвета взяты яркие и с запасом по контрасту: рисунок по умолчанию ложится в заметку
 * прозрачным PNG и должен читаться и на светлой, и на тёмной теме — «чёрным по белому» здесь
 * нельзя. Захотелось непрозрачную подложку — её выбирают сами, вторым кружком в панели.
 *
 * Ластик стирает не целые штрихи, а пиксели: штрих-ластик рисуется тем же жестом, но поверх
 * рисунка в режиме [BlendMode.Clear]. Поэтому стирание переживает и отмену, и повторное
 * открытие рисунка — оно такой же штрих, как и все остальные.
 */
private val INK = listOf(
    Color(0xFF4C8DFF),
    Color(0xFFFF5C7A),
    Color(0xFF3DCB7A),
    Color(0xFFFFC93D),
    Color(0xFFC55CFF),
    Color(0xFFFF8A3D),
)

private val WIDTHS = listOf(3f, 7f, 14f)

/** Сколько пустого места остаётся вокруг рисунка при переводе в картинку. */
private const val SKETCH_PADDING = 24f

/** Дальше этого картинка не растёт: рисунок на весь экран телефона и так укладывается. */
private const val SKETCH_MAX_SIDE = 2048f

/** Клетка «прозрачного» фона — та же примета, что и в любом графическом редакторе. */
private val CHECKER = 10.dp

/** Что сейчас выбирают в круге цветов. */
private enum class Picking { NONE, PEN, BACKGROUND }

/**
 * Толщина линии в точке по нажиму. Нажим 1.0 — обычная толщина, слабое касание вдвое тоньше:
 * экран без датчика силы всегда отдаёт 1.0, и для него ничего не меняется.
 */
internal fun pressureWidth(base: Float, pressure: Float): Float {
    val force = if (pressure.isNaN() || pressure <= 0f) 1f else pressure.coerceAtMost(1f)
    return base * (0.5f + 0.5f * force)
}

@Composable
fun DrawSheet(initial: Sketch, onDone: (Sketch) -> Unit, onCancel: () -> Unit) {
    val strokes = remember { mutableStateListOf<Stroke>().apply { addAll(initial.strokes) } }
    // Отменённое не выбрасывается, а ждёт «вернуть»: новый штрих эту стопку и закрывает.
    val undone = remember { mutableStateListOf<Stroke>() }
    val live = remember { mutableStateListOf<Offset>() }
    val liveWidths = remember { mutableStateListOf<Float>() }
    var pen by remember { mutableStateOf(INK[0]) }
    var background by remember {
        mutableStateOf(if (initial.background == 0) null else Color(initial.background))
    }
    var width by remember { mutableIntStateOf(0) }
    var eraser by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(Picking.NONE) }
    var confirmCancel by remember { mutableStateOf(false) }
    var canvasWidth by remember { mutableFloatStateOf(initial.width) }
    var canvasHeight by remember { mutableFloatStateOf(initial.height) }
    var fitted by remember { mutableStateOf(false) }

    fun keep() {
        if (live.isEmpty()) return
        // Нажим не менялся (палец, а не перо) — толщины по точкам не храним: линия рисуется
        // одним путём, и полупрозрачная краска не темнеет на стыках отрезков.
        val even = liveWidths.distinct().size <= 1
        strokes += Stroke(
            color = pen.toArgb(),
            width = if (even) liveWidths.firstOrNull() ?: WIDTHS[width] else WIDTHS[width],
            points = live.flatMap { listOf(it.x, it.y) },
            widths = if (even) emptyList() else liveWidths.toList(),
            eraser = eraser,
        )
        undone.clear()
        live.clear()
        liveWidths.clear()
    }

    fun finish() {
        onDone(
            Sketch(
                width = canvasWidth,
                height = canvasHeight,
                strokes = strokes.toList(),
                background = background?.toArgb() ?: 0,
            )
        )
    }

    // Уход из приложения закрывает заметку под замком, и рисунок пропал бы вместе с ней: сохраняем как есть.
    OnBackground {
        keep()
        if (strokes.isEmpty()) onCancel() else finish()
    }

    Dialog(
        onDismissRequest = { if (strokes.isEmpty()) onCancel() else confirmCancel = true },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        val title = stringResource(R.string.draw)
        val canvasLabel = stringResource(R.string.drawing_canvas)
        // Окно собрано руками: без paneTitle TalkBack не скажет, что открылось рисование.
        Surface(Modifier.fillMaxSize().semantics { paneTitle = title }, color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                Text(
                    title,
                    fontSize = 16.sp,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.padding(start = 20.dp, top = 12.dp, bottom = 4.dp).headingText(),
                )

                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(8.dp)
                        .onSizeChanged { measured ->
                            canvasWidth = measured.width.toFloat()
                            canvasHeight = measured.height.toFloat()
                            // Рисунок с другого экрана подгоняется под нынешний холст, а холст, сменившийся посреди
                            // рисования (телефон повернули), ужимает лишь вышедшее за край — и отменённое с ним:
                            // его ещё могут вернуть.
                            val all = strokes + undone
                            val scaled = if (fitted) all.inside(canvasWidth, canvasHeight)
                            else initial.fitTo(canvasWidth, canvasHeight).strokes
                            fitted = true
                            if (scaled !== all) {
                                val drawn = strokes.size
                                strokes.clear()
                                strokes.addAll(scaled.take(drawn))
                                undone.clear()
                                undone.addAll(scaled.drop(drawn))
                            }
                        }
                        .clip(RoundedCornerShape(12.dp))
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp))
                        .semantics { contentDescription = canvasLabel }
                        .pointerInput(Unit) {
                            detectDragGestures(
                                onDragStart = { start ->
                                    live.clear()
                                    liveWidths.clear()
                                    live += start
                                    liveWidths += WIDTHS[width]
                                },
                                onDrag = { change, _ ->
                                    live += change.position
                                    liveWidths += pressureWidth(WIDTHS[width], change.pressure)
                                },
                                onDragEnd = { keep() },
                                onDragCancel = { live.clear(); liveWidths.clear() },
                            )
                        }
                        // Точка — тоже след: без этого не поставить ни точку над «i», ни запятую.
                        .pointerInput(Unit) {
                            detectTapGestures { tap ->
                                live.clear()
                                liveWidths.clear()
                                live += tap
                                live += tap
                                liveWidths += WIDTHS[width]
                                liveWidths += WIDTHS[width]
                                keep()
                            }
                        },
                ) {
                    // Подложка: выбранный цвет или клетка, по которой видно, что фона нет.
                    val bg = background
                    if (bg == null) {
                        Checkerboard(Modifier.matchParentSize())
                    } else {
                        Box(Modifier.matchParentSize().background(bg))
                    }
                    // Краска живёт в своём слое: иначе ластик прорезал бы и подложку, и экран.
                    Canvas(
                        Modifier
                            .fillMaxSize()
                            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                    ) {
                        strokes.forEach { stroke ->
                            paintStroke(
                                points = stroke.offsets(),
                                widths = stroke.widths,
                                colour = Color(stroke.color),
                                base = stroke.width,
                                eraser = stroke.eraser,
                            )
                        }
                        if (live.isNotEmpty()) {
                            paintStroke(
                                points = live.toList(),
                                widths = liveWidths.toList(),
                                colour = pen,
                                base = WIDTHS[width],
                                eraser = eraser,
                            )
                        }
                    }
                }

                // Панель как у редактора: слева отказ, справа принять, посередине инструменты.
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        onClick = { if (strokes.isEmpty()) onCancel() else confirmCancel = true },
                        modifier = Modifier.size(TOUCH_TARGET),
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_close),
                            contentDescription = stringResource(R.string.cancel),
                            tint = MaterialTheme.colorScheme.error,
                        )
                    }
                    // На узком экране шесть кнопок в один ряд не входят: крайним не досталось бы места.
                    FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.Center) {
                        ColourDot(
                            colour = pen,
                            label = stringResource(R.string.pen_colour),
                            selected = !eraser,
                        ) {
                            eraser = false
                            picking = Picking.PEN
                        }
                        ColourDot(
                            colour = background,
                            label = stringResource(R.string.background_colour),
                            selected = null,
                        ) { picking = Picking.BACKGROUND }
                        // Толщина переключается по кругу: три значения не стоят ни меню, ни ползунка.
                        val widthLabel = stringResource(R.string.line_width)
                        val widthState = stringResource(R.string.of_total, "${width + 1}", "${WIDTHS.size}")
                        Box(
                            Modifier
                                .size(TOOL_TARGET)
                                .clip(CircleShape)
                                .clickable(role = Role.Button) { width = (width + 1) % WIDTHS.size }
                                .semantics {
                                    contentDescription = widthLabel
                                    // Толщину видно только по кружку: вслух — какая из трёх.
                                    stateDescription = widthState
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            val dot = if (eraser) MaterialTheme.colorScheme.onSurfaceVariant else pen
                            Canvas(Modifier.size(WIDTHS[width].dp * 2)) {
                                drawCircle(color = dot, radius = size.minDimension / 2)
                            }
                        }
                        DrawTool(R.drawable.ic_eraser, stringResource(R.string.eraser), eraser) {
                            eraser = !eraser
                        }
                        DrawTool(
                            icon = R.drawable.ic_back,
                            label = stringResource(R.string.undo_stroke),
                            enabled = strokes.isNotEmpty(),
                        ) {
                            undone += strokes.removeAt(strokes.size - 1)
                        }
                        DrawTool(
                            icon = R.drawable.ic_back,
                            label = stringResource(R.string.redo),
                            enabled = undone.isNotEmpty(),
                            mirrored = true,
                        ) {
                            strokes += undone.removeAt(undone.size - 1)
                        }
                    }
                    IconButton(
                        onClick = { finish() },
                        enabled = strokes.isNotEmpty(),
                        modifier = Modifier.size(TOUCH_TARGET),
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_check),
                            contentDescription = stringResource(R.string.done),
                            tint = if (strokes.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant
                            else MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
        }
    }

    if (picking != Picking.NONE) {
        val forPen = picking == Picking.PEN
        ColourPicker(
            initial = if (forPen) pen else background,
            title = stringResource(if (forPen) R.string.pen_colour else R.string.background_colour),
            // Прозрачным бывает фон, но не перо: прозрачным пером не рисуют, им стирают.
            allowTransparent = !forPen,
            onPick = { chosen ->
                if (forPen) pen = chosen ?: INK[0] else background = chosen
                picking = Picking.NONE
            },
            onDismiss = { picking = Picking.NONE },
        )
    }

    // Отказ спрашивают так же, как удаление: нарисованное пропадёт целиком и без возврата.
    if (confirmCancel) {
        AppDialog(
            onDismissRequest = { confirmCancel = false },
            title = { Text(stringResource(R.string.discard_drawing_q)) },
            confirmButton = {
                TextButton(onClick = { confirmCancel = false; onCancel() }) {
                    Text(stringResource(R.string.delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmCancel = false }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

/**
 * Кружок цвета в панели. Пустой цвет — это «прозрачно», и рисуется он клеткой.
 * [selected] null — кружок не инструмент (фон), и состояния «выбран» у него нет.
 */
@Composable
private fun ColourDot(colour: Color?, label: String, selected: Boolean?, onClick: () -> Unit) {
    Box(
        Modifier
            .size(TOOL_TARGET)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics {
                contentDescription = label
                if (selected != null) this.selected = selected
            },
        contentAlignment = Alignment.Center,
    ) {
        val ring = if (selected == true) MaterialTheme.colorScheme.primary
        else MaterialTheme.colorScheme.outlineVariant
        Box(
            Modifier
                .size(26.dp)
                .clip(CircleShape)
                .border(2.dp, ring, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (colour == null) {
                Checkerboard(Modifier.matchParentSize().clip(CircleShape))
            } else {
                Box(Modifier.matchParentSize().padding(2.dp).clip(CircleShape).background(colour))
            }
        }
    }
}

/** Кнопка панели рисования: ластик, отмена и возврат. [active] null — не переключатель, а действие. */
@Composable
private fun DrawTool(
    icon: Int,
    label: String,
    active: Boolean? = null,
    enabled: Boolean = true,
    mirrored: Boolean = false,
    onClick: () -> Unit,
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        // Включённый ластик виден только цветом значка — TalkBack говорит это словом.
        modifier = Modifier.size(TOOL_TARGET).semantics { if (active != null) selected = active },
    ) {
        Icon(
            painterResource(icon),
            contentDescription = label,
            tint = when {
                !enabled -> MaterialTheme.colorScheme.outlineVariant
                active == true -> MaterialTheme.colorScheme.primary
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            },
            // «Вернуть» — та же стрелка, только в другую сторону: своей иконки она не стоит.
            modifier = Modifier.size(TOOL_ICON).let { if (mirrored) it.rotate(180f) else it },
        )
    }
}

/** Клетка под прозрачностью. */
@Composable
private fun Checkerboard(modifier: Modifier) {
    val light = MaterialTheme.colorScheme.surface
    val dark = MaterialTheme.colorScheme.surfaceVariant
    Canvas(modifier) {
        drawRect(light)
        val cell = CHECKER.toPx()
        var y = 0f
        var row = 0
        while (y < size.height) {
            var x = if (row % 2 == 0) 0f else cell
            while (x < size.width) {
                drawRect(dark, topLeft = Offset(x, y), size = Size(cell, cell))
                x += cell * 2
            }
            y += cell
            row++
        }
    }
}

/**
 * Круг со всеми цветами: угол — оттенок, расстояние от середины — насыщенность. Отдельными
 * ползунками идут яркость и прозрачность: без первой не набрать ни чёрного, ни серого,
 * без второй — полупрозрачной заливки. [opaque] её убирает: цвет выделения текста едет в html
 * без альфы, и полупрозрачный выбор молча стал бы плотным.
 */
@Composable
@Suppress("DEPRECATION")
internal fun ColourPicker(
    initial: Color?,
    title: String,
    allowTransparent: Boolean,
    opaque: Boolean = false,
    onPick: (Color?) -> Unit,
    /** Кнопка «По умолчанию»: цвет букв сбрасывают к цвету темы, а не выбирают заново. */
    onReset: (() -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    val start = remember(initial) {
        val hsv = FloatArray(3)
        android.graphics.Color.colorToHSV((initial ?: INK[0]).toArgb(), hsv)
        hsv
    }
    var transparent by remember { mutableStateOf(initial == null) }
    var hue by remember { mutableFloatStateOf(start[0]) }
    var saturation by remember { mutableFloatStateOf(start[1]) }
    var value by remember { mutableFloatStateOf(if (initial == null) 1f else start[2]) }
    var opacity by remember { mutableFloatStateOf(initial?.alpha ?: 1f) }
    val chosen = Color.hsv(hue, saturation, value, opacity)

    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                if (allowTransparent) {
                    // Строка с подписью — один переключатель: у флажка своего нажатия нет, иначе он безымянный.
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .toggleable(value = transparent, role = Role.Checkbox) { transparent = it },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = transparent,
                            onCheckedChange = null,
                            modifier = Modifier.minimumInteractiveComponentSize(),
                        )
                        Text(stringResource(R.string.transparent))
                    }
                }
                val wheel = 200.dp
                Box(
                    Modifier
                        .padding(vertical = 8.dp)
                        .size(wheel)
                        .alpha(if (transparent) 0.35f else 1f)
                        .pointerInput(transparent) {
                            if (transparent) return@pointerInput
                            fun aim(at: Offset) {
                                val centre = Offset(size.width / 2f, size.height / 2f)
                                val radius = min(centre.x, centre.y)
                                val dx = at.x - centre.x
                                val dy = at.y - centre.y
                                hue = (Math.toDegrees(atan2(dy, dx).toDouble()).toFloat() + 360f) % 360f
                                saturation = (hypot(dx, dy) / radius).coerceIn(0f, 1f)
                            }
                            detectDragGestures(
                                onDragStart = { aim(it) },
                                onDrag = { change, _ -> aim(change.position) },
                            )
                        }
                        .pointerInput(transparent) {
                            if (transparent) return@pointerInput
                            detectTapGestures { at ->
                                val centre = Offset(size.width / 2f, size.height / 2f)
                                val radius = min(centre.x, centre.y)
                                val dx = at.x - centre.x
                                val dy = at.y - centre.y
                                hue = (Math.toDegrees(atan2(dy, dx).toDouble()).toFloat() + 360f) % 360f
                                saturation = (hypot(dx, dy) / radius).coerceIn(0f, 1f)
                            }
                        },
                ) {
                    Canvas(Modifier.fillMaxSize()) {
                        val radius = size.minDimension / 2
                        val centre = Offset(size.width / 2, size.height / 2)
                        drawCircle(
                            brush = Brush.sweepGradient(
                                listOf(
                                    Color.Red, Color.Yellow, Color.Green,
                                    Color.Cyan, Color.Blue, Color.Magenta, Color.Red,
                                ),
                                center = centre,
                            ),
                            radius = radius,
                            center = centre,
                        )
                        // Белым к середине: там же живёт и ненасыщенный цвет.
                        drawCircle(
                            brush = Brush.radialGradient(
                                listOf(Color.White, Color.Transparent),
                                center = centre,
                                radius = radius,
                            ),
                            radius = radius,
                            center = centre,
                        )
                        // Яркость круг не показывает — затемняем его целиком, чтобы не врал.
                        if (value < 1f) {
                            drawCircle(Color.Black.copy(alpha = 1f - value), radius = radius, center = centre)
                        }
                        val angle = Math.toRadians(hue.toDouble())
                        val marker = Offset(
                            centre.x + (kotlin.math.cos(angle) * saturation * radius).toFloat(),
                            centre.y + (kotlin.math.sin(angle) * saturation * radius).toFloat(),
                        )
                        drawCircle(Color.White, radius = 9f, center = marker, style = StrokeStyle(width = 3f))
                        drawCircle(Color.Black, radius = 12f, center = marker, style = StrokeStyle(width = 1f))
                    }
                }
                val brightness = stringResource(R.string.brightness)
                Text(
                    brightness,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth(),
                )
                Slider(
                    value = value,
                    onValueChange = { value = it },
                    enabled = !transparent,
                    modifier = Modifier.semantics { contentDescription = brightness },
                )
                if (!opaque) {
                    val opacityLabel = stringResource(R.string.opacity)
                    Text(
                        opacityLabel,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Slider(
                        value = opacity,
                        onValueChange = { opacity = it },
                        enabled = !transparent,
                        modifier = Modifier.semantics { contentDescription = opacityLabel },
                    )
                }
                // Готовые цвета: до нужного ими доходят быстрее, чем пальцем по кругу.
                Row(Modifier.padding(top = 4.dp).selectableGroup()) {
                    INK.forEachIndexed { index, colour ->
                        val label = stringResource(R.string.ink_colour, index + 1)
                        val name = stringResource(R.string.ink_colour_of, index + 1, INK.size)
                        Box(
                            Modifier
                                .padding(end = 8.dp)
                                .size(28.dp)
                                .clip(CircleShape)
                                .background(colour)
                                .clickable(role = Role.RadioButton, onClickLabel = label) {
                                    transparent = false
                                    val hsv = FloatArray(3)
                                    android.graphics.Color.colorToHSV(colour.toArgb(), hsv)
                                    hue = hsv[0]
                                    saturation = hsv[1]
                                    value = hsv[2]
                                    opacity = 1f
                                }
                                // Образец — только цвет: имя и «выбран» ему даются словами.
                                .semantics {
                                    contentDescription = name
                                    selected = !transparent && chosen.toArgb() == colour.toArgb()
                                }
                        )
                    }
                }
                // Что получилось — прямо под ползунками, на клетке: видно и полупрозрачное.
                Box(
                    Modifier.padding(top = 10.dp).fillMaxWidth().height(28.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(Modifier.matchParentSize().clip(RoundedCornerShape(8.dp))) {
                        Checkerboard(Modifier.matchParentSize())
                        if (!transparent) Box(Modifier.matchParentSize().background(chosen))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onPick(if (transparent) null else chosen) }) {
                Text(stringResource(R.string.done))
            }
        },
        dismissButton = {
            Row {
                if (onReset != null) TextButton(onClick = onReset) { Text(stringResource(R.string.colour_default)) }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
            }
        },
    )
}

/**
 * Один штрих на холсте. Толщина в каждой точке своя — от нажима, поэтому линия рисуется
 * отрезками. Старые рисунки толщины по точкам не знают и рисуются одним махом, как раньше.
 */
private fun DrawScope.paintStroke(
    points: List<Offset>,
    widths: List<Float>,
    colour: Color,
    base: Float,
    eraser: Boolean,
) {
    if (points.isEmpty()) return
    val blend = if (eraser) BlendMode.Clear else DrawScope.DefaultBlendMode
    // Ластик стирает, а не красит: цвет ему неважен, важна непрозрачность.
    val ink = if (eraser) Color.Black else colour
    if (points.size == 1) {
        drawCircle(ink, radius = (widths.firstOrNull() ?: base) / 2, center = points[0], blendMode = blend)
        return
    }
    if (widths.size < points.size) {
        drawPoints(
            points = points,
            pointMode = PointMode.Polygon,
            color = ink,
            strokeWidth = base,
            cap = StrokeCap.Round,
            blendMode = blend,
        )
        return
    }
    for (i in 1 until points.size) {
        drawLine(
            color = ink,
            start = points[i - 1],
            end = points[i],
            strokeWidth = widths[i],
            cap = StrokeCap.Round,
            blendMode = blend,
        )
    }
}

/** Точки штриха парами как [Offset]. */
internal fun Stroke.offsets(): List<Offset> =
    (points.indices step 2).mapNotNull { i ->
        points.getOrNull(i + 1)?.let { y -> Offset(points[i], y) }
    }

/**
 * Рисунок в PNG. Картинка обрезается по самим штрихам, а не по холсту: иначе в заметку
 * попадала бы страница пустоты вокруг двух линий. Фон — тот, что выбрали; не выбрали —
 * прозрачный, и цвет темы в картинку не запекается.
 *
 * PNG, а не WebP: прозрачность нужна и той и другой, но PNG открывается везде и не требует
 * развилки по версии Android ради `WEBP_LOSSLESS`.
 */
fun rasterizeSketch(sketch: Sketch): ByteArray? {
    // Границы считаются по краске: стёртое место картинку не расширяет.
    val painted = sketch.strokes.filter { !it.eraser }
    val all = painted.flatMap { it.offsets() }
    if (all.isEmpty()) return null
    val pad = SKETCH_PADDING + (painted.maxOfOrNull { it.width } ?: 0f)
    val left = all.minOf { it.x } - pad
    val top = all.minOf { it.y } - pad
    val right = all.maxOf { it.x } + pad
    val bottom = all.maxOf { it.y } + pad
    val scale = min(1f, SKETCH_MAX_SIDE / max(right - left, bottom - top))
    val width = max(1, ((right - left) * scale).toInt())
    val height = max(1, ((bottom - top) * scale).toInt())

    val bitmap = createBitmap(width, height)
    val canvas = android.graphics.Canvas(bitmap)
    if (sketch.background != 0) canvas.drawColor(sketch.background)
    // Краска идёт отдельным слоем: без него ластик прорезал бы и подложку насквозь.
    val layer = canvas.saveLayer(null, null)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    val clear = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
    sketch.strokes.forEach { stroke ->
        // Одна точка — след из двух одинаковых: линию без длины Path и Canvas не рисуют.
        val points = stroke.offsets().let { if (it.size == 1) it + it else it }
        if (points.isEmpty()) return@forEach
        paint.color = stroke.color
        paint.xfermode = if (stroke.eraser) clear else null
        fun at(point: Offset) = Offset((point.x - left) * scale, (point.y - top) * scale)
        if (stroke.widths.size < points.size) {
            paint.strokeWidth = stroke.width * scale
            val path = Path()
            points.forEachIndexed { index, point ->
                val spot = at(point)
                if (index == 0) path.moveTo(spot.x, spot.y) else path.lineTo(spot.x, spot.y)
            }
            canvas.drawPath(path, paint)
        } else {
            // Нажим меняет толщину от точки к точке, поэтому линия идёт отрезками.
            for (i in 1 until points.size) {
                paint.strokeWidth = stroke.widths[i] * scale
                val from = at(points[i - 1])
                val to = at(points[i])
                canvas.drawLine(from.x, from.y, to.x, to.y, paint)
            }
        }
    }
    canvas.restoreToCount(layer)
    val out = ByteArrayOutputStream()
    bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
    bitmap.recycle()
    return out.toByteArray()
}

/**
 * Те же штрихи целиком внутри холста [width]×[height]. Только ужимаются: рост в ответ менял бы рисунок каждым поворотом
 * туда и обратно.
 */
internal fun List<Stroke>.inside(width: Float, height: Float): List<Stroke> {
    fun edge(axis: Int) = maxOfOrNull { stroke -> (axis until stroke.points.size step 2).maxOfOrNull { stroke.points[it] } ?: 1f }
        ?.coerceAtLeast(1f) ?: 1f
    val right = edge(0)
    val bottom = edge(1)
    // И на полпроцента: точка за краем обрезана и на экране, и в снимке.
    return if (right <= width && bottom <= height) this else Sketch(right, bottom, this).fitTo(width, height, exact = true).strokes
}

/** Рисунок с чужого экрана: штрихи ужимаются под нынешний холст, а не уезжают за край. Почти совпавший — как есть, если не [exact]. */
fun Sketch.fitTo(width: Float, height: Float, exact: Boolean = false): Sketch {
    if (this.width <= 0f || this.height <= 0f || width <= 0f || height <= 0f) return this
    val scale = min(width / this.width, height / this.height)
    if (!exact && scale in 0.99f..1.01f) return this
    val fitted = Sketch(
        width = width,
        height = height,
        strokes = strokes.map { stroke ->
            stroke.copy(
                width = stroke.width * scale,
                points = stroke.points.map { it * scale },
                widths = stroke.widths.map { it * scale },
            )
        },
        background = background,
    )
    // Размеры присланного рисунка ничем не ограничены: при ширине 1e-38 масштаб бесконечен, и рисунок
    // с бесконечными точками уже не сохранить — JSON их не пишет. Такой рисунок остаётся как был.
    return if (fitted.strokes.all { (it.points + it.widths + it.width).all(Float::isFinite) }) fitted else this
}
