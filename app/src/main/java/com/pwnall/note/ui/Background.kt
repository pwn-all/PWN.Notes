package com.pwnall.note.ui

import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.material3.SliderState
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import java.text.NumberFormat
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pwnall.note.Note
import com.pwnall.note.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.crypto.SecretKey

/** Цвет, с которого фон начинается, когда его только включили. */
private const val BG_START = 0xFFB9C8FF.toInt()

/** Самое сильное размытие фона, dp: дальше снимок превращается в ровное пятно. */
private const val BG_BLUR_MAX = 30f

/** Есть ли у заметки свой фон. */
val Note.hasBackground: Boolean get() = bgColour != 0 || bgPhoto.isNotBlank()

/** Наименьший контраст текста с фоном (WCAG 1.4.3). */
private const val READABLE = 4.5f

/** Каким выйдет цветной фон заметки на [background]. null — фона нет или это снимок: он пёстрый, одного цвета под него нет. */
private fun Note.ground(background: Color): Color? =
    if (bgColour == 0 || bgPhoto.isNotBlank()) null
    else Color(bgColour).let { it.copy(alpha = it.alpha * bgOpacity.coerceIn(0.1f, 1f)) }.compositeOver(background)

private fun contrast(a: Color, b: Color): Float {
    val la = a.luminance() + 0.05f
    val lb = b.luminance() + 0.05f
    return maxOf(la, lb) / minOf(la, lb)
}

/** Чёрный или белый — то, что на [ground] видно лучше: один из них читается на любом цвете. */
private fun strongest(ground: Color): Color =
    if (contrast(Color.Black, ground) > contrast(Color.White, ground)) Color.Black else Color.White

/** Цвет текста прямо на фоне заметки: цвет темы, пока он читается. */
internal fun Note?.textInk(scheme: ColorScheme): Color {
    val ground = this?.ground(scheme.background) ?: return scheme.onBackground
    return if (contrast(scheme.onBackground, ground) >= READABLE) scheme.onBackground else strongest(ground)
}

/** Цвет [wanted] прямо на фоне заметки: сам он, пока читается, а иначе сдвинутый ровно до читаемого. */
internal fun Note?.ink(wanted: Color, scheme: ColorScheme): Color {
    val ground = this?.ground(scheme.background) ?: return wanted
    return (0..10).map { lerp(wanted, strongest(ground), it / 10f) }.first { contrast(it, ground) >= READABLE }
}

/** Цвет подсказок и отмеченных пунктов: слабее текста он остаётся. */
internal fun Note?.hintInk(scheme: ColorScheme): Color = ink(scheme.onSurfaceVariant, scheme)

/**
 * [ink] для блоков, которые не знают, на чём стоят: через него идёт цвет любого текста без своей подложки, кроме
 * `onBackground`, — подписи, действия, ссылки. На карточках, в меню и окнах фон свой, и цвета там прямо из темы.
 */
internal val LocalNoteInk = compositionLocalOf<(Color) -> Color> { { it } }

/**
 * Экран заметки поверх её фона. Отдельной функцией, а не `Box` прямо в редакторе: `Box` встроен
 * (inline), и весь экран редактора оказался бы в одном методе — ART на таком размере отказывает
 * классу в проверке (VerifyError), а здесь экран уходит в собственную лямбду.
 */
@Composable
fun NoteBackdrop(note: Note?, key: SecretKey?, content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        note?.let { NoteBackground(it, key) }
        // Тёмная тема на светлом фоне заметки (и наоборот) писала бы светлым по светлому.
        val scheme = MaterialTheme.colorScheme
        val ink: (Color) -> Color = remember(note?.ground(scheme.background)) { { note.ink(it, scheme) } }
        MaterialTheme(colorScheme = scheme.copy(onBackground = note.textInk(scheme))) {
            CompositionLocalProvider(
                LocalNoteInk provides ink,
                LocalContentColor provides note.textInk(scheme),
                content = content,
            )
        }
    }
}

/**
 * Свой фон заметки: цвет или снимок, с общей непрозрачностью и размытием снимка. Снимок
 * защищённой заметки читается её ключом — без ключа фона нет.
 */
@Composable
private fun NoteBackground(note: Note, key: SecretKey?) {
    if (!note.hasBackground) return
    val context = LocalContext.current
    val image by produceState<ImageBitmap?>(null, note.bgPhoto, key) {
        value = if (note.bgPhoto.isBlank()) null else withContext(Dispatchers.IO) {
            readMedia(context, note.bgPhoto, key)?.let { decodeFitted(it, PHOTO_PIXELS) }?.asImageBitmap()
        }
    }
    // Числа фона приезжают и из копии или синхронизации, где ползунков нет: радиус 3e38 в пикселях —
    // бесконечность, и RenderEffect роняет приложение на Android 12+. На экран — только диапазон ползунков.
    Box(
        Modifier
            .fillMaxSize()
            .alpha(note.bgOpacity.coerceIn(0.1f, 1f))
            // shortcut: размытие — это Android 12+, на старых снимок остаётся резким.
            .blur(note.bgBlur.coerceIn(0f, BG_BLUR_MAX).dp),
    ) {
        if (note.bgPhoto.isBlank()) {
            Box(Modifier.fillMaxSize().background(Color(note.bgColour)))
        } else {
            image?.let { Image(it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
        }
    }
}

/**
 * Фон заметки: переключатель, цвет или снимок, непрозрачность и размытие снимка. Правки ложатся
 * в заметку сразу — видно, как выходит, — и сохраняются вместе с ней, поэтому кнопка «Готово».
 */
@Composable
fun BackgroundDialog(
    note: Note,
    onChange: (Note) -> Unit,
    onPhoto: () -> Unit,
    onDismiss: () -> Unit,
    // Чей это фон: заметки или списка пространства.
    scope: String = stringResource(R.string.bg_own_desc),
) {
    var colourPick by remember { mutableStateOf(false) }
    val on = note.hasBackground
    val photo = note.bgPhoto.isNotBlank()
    ChoiceDialog(
        icon = R.drawable.ic_photo,
        title = stringResource(R.string.background),
        onDismiss = onDismiss,
        dismissLabel = stringResource(R.string.done),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .toggleable(value = on, role = Role.Switch) { enable ->
                    // Выключенный фон забывает и цвет, и снимок: включат — начнут заново.
                    onChange(if (enable) note.copy(bgColour = BG_START) else note.copy(bgColour = 0, bgPhoto = ""))
                }
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.bg_own), fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
                Text(scope, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked = on, onCheckedChange = null)
        }
        if (on) {
            // Цвет и снимок — два варианта одного фона: действует тот, что выбрали последним.
            Row(
                // Группа: TalkBack читает «1 из 2» у каждого варианта.
                Modifier.fillMaxWidth().selectableGroup().padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                BackgroundChoice(stringResource(R.string.bg_colour), !photo, Modifier.weight(1f), { colourPick = true }) {
                    Box(
                        Modifier
                            .size(20.dp)
                            .clip(CircleShape)
                            .background(Color(if (note.bgColour != 0) note.bgColour else BG_START))
                            .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape),
                    )
                }
                BackgroundChoice(stringResource(R.string.photo), photo, Modifier.weight(1f), onPhoto) {
                    Icon(
                        painterResource(R.drawable.ic_photo),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            BackgroundSlider(stringResource(R.string.opacity), note.bgOpacity, 0.1f..1f) {
                onChange(note.copy(bgOpacity = it))
            }
            // У ровного цвета размывать нечего, а до Android 12 размытия нет вовсе.
            if (photo && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                BackgroundSlider(stringResource(R.string.bg_blur), note.bgBlur, 0f..BG_BLUR_MAX) {
                    onChange(note.copy(bgBlur = it))
                }
            }
        }
    }

    if (colourPick) {
        ColourPicker(
            initial = Color(if (note.bgColour != 0) note.bgColour else BG_START),
            title = stringResource(R.string.bg_colour),
            allowTransparent = false,
            // Прозрачность у фона своя, общая со снимком, — ползунком в самом окне.
            opaque = true,
            onPick = { chosen ->
                chosen?.let { onChange(note.copy(bgColour = it.toArgb() or 0xFF000000.toInt(), bgPhoto = "")) }
                colourPick = false
            },
            onDismiss = { colourPick = false },
        )
    }
}

/** Вариант фона — цвет или снимок. Выбранный обведён цветом темы. */
@Composable
private fun BackgroundChoice(
    label: String,
    selected: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
    preview: @Composable () -> Unit,
) {
    Row(
        modifier
            .clip(RoundedCornerShape(12.dp))
            .border(
                if (selected) 2.dp else 1.dp,
                if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                RoundedCornerShape(12.dp),
            )
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        preview()
        Text(label, modifier = Modifier.padding(start = 10.dp), color = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
private fun BackgroundSlider(
    title: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Text(title, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
        // Значение ведёт заметка: ползунок только предлагает новое, а чужую правку (сброс фона) подхватывает.
        val state = remember(range) { SliderState(value, trackRange = range) }
        LaunchedEffect(value) { if (state.value != value) state.value = value }
        // Название ползунка — его подпись над ним: без этого TalkBack читает только проценты.
        // Проценты — от верхнего края, а не от диапазона: иначе наименьшая непрозрачность 10 % звучала бы как «0 %».
        val percent = NumberFormat.getPercentInstance().format(value / range.endInclusive)
        Slider(
            state,
            onValueChange = { state.value = it; onChange(it) },
            modifier = Modifier.semantics {
                contentDescription = title
                stateDescription = percent
            },
        )
    }
}
