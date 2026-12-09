package com.pwnall.note.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle
import android.view.MotionEvent
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.foundation.text.contextmenu.builder.item
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuKeys
import androidx.compose.foundation.text.contextmenu.modifier.appendTextContextMenuComponents
import androidx.compose.foundation.text.contextmenu.modifier.filterTextContextMenuComponents
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.platform.toClipEntry
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.DialogWindowProvider
import com.pwnall.note.R
import kotlinx.coroutines.launch

/**
 * Защита окна, пока на экране секрет: расшифрованная защищённая заметка, ввод ПИНа или пароля.
 * Экран заявляет о себе через [GuardScreen], окно приложения (MainActivity) складывает заявки с
 * настройкой «Скрывать в недавних». Счётчики, а не флажки: экраны сменяют друг друга внахлёст,
 * и уходящий не должен снять защиту с пришедшего.
 *
 * shortcut: счётчики одни на процесс. Второе окно приложения («Поделиться» открывает его в чужой
 * задаче) тоже закрыто от снимков, пока в первом открыта защищённая заметка, — лишняя защита, не дыра.
 */
object Guard {
    /** Сколько экранов просят FLAG_SECURE и пустую миниатюру в «Недавних» — какой бы ни была настройка. */
    val secure = mutableIntStateOf(0)

    /** Сколько экранов ввода секрета не принимают касаний сквозь чужие окна поверх ([blocks]). */
    val noOverlay = mutableIntStateOf(0)

    /** Подсказку про чужие окна на этом экране уже показали. Новый экран ввода её сбрасывает. */
    internal var hinted = false

    /**
     * Касание прошло сквозь чужое окно поверх нашего, а на экране ввод секрета: не пропускаем — так
     * подсовывают ПИН-клавиатуре чужие нажатия. Почему экран не отвечает, говорим раз на экран.
     *
     * shortcut: подсказка — Toast; поверх клавиатуры ПИНа он сам может заслонить пару клавиш на
     * несколько секунд. Случается только при уже найденном чужом окне, поэтому без своего баннера.
     */
    fun blocks(context: Context, event: MotionEvent): Boolean {
        if (noOverlay.intValue == 0 || event.flags and MotionEvent.FLAG_WINDOW_IS_OBSCURED == 0) return false
        if (!hinted) {
            hinted = true
            Toast.makeText(context, R.string.guard_overlay_hint, Toast.LENGTH_LONG).show()
        }
        return true
    }
}

/**
 * Экран с секретом. [secure] — ни снимков и записи экрана, ни миниатюры в «Недавних»; [noOverlay] —
 * ввод секрета: касания сквозь чужие окна поверх не проходят, а на Android 12+ чужие окна поверх
 * приложения не рисуются вовсе.
 *
 * Окно приложения по [Guard] настраивает MainActivity. У диалога окно своё, флаги окна приложения до
 * него не доходят — на него ставим прямо отсюда. Снимать незачем: окно уходит вместе с диалогом.
 */
@Composable
fun GuardScreen(secure: Boolean = true, noOverlay: Boolean = false) {
    val view = LocalView.current
    DisposableEffect(secure, noOverlay) {
        val dialog = view.dialogWindow()
        if (secure) {
            Guard.secure.intValue++
            dialog?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        if (noOverlay) {
            Guard.noOverlay.intValue++
            Guard.hinted = false
            val base = dialog?.callback
            if (base != null && base !is GuardedTouches) dialog.callback = GuardedTouches(base, view.context)
        }
        onDispose {
            if (secure) Guard.secure.intValue--
            if (noOverlay) Guard.noOverlay.intValue--
        }
    }
}

/** Окно диалога пропускает касания через [Guard.blocks] — так же, как окно приложения в MainActivity. */
private class GuardedTouches(private val base: Window.Callback, private val context: Context) : Window.Callback by base {
    override fun dispatchTouchEvent(event: MotionEvent): Boolean =
        Guard.blocks(context, event) || base.dispatchTouchEvent(event)
}

/** Окно диалога, в котором стоит вьюха. null — это окно самого приложения. */
private fun View.dialogWindow(): Window? =
    generateSequence<Any>(this) { (it as? View)?.parent }.firstNotNullOfOrNull { (it as? DialogWindowProvider)?.window }

/** Текст внутри — из защищённой заметки, клавиатура на нём не учится. Читают поля-вьюхи ([RichEditor]). */
val LocalNoImeLearning = compositionLocalOf { false }

/**
 * Скопированное из секрета — с пометкой «секрет»: Android 13+ не показывает его в превью буфера, клавиатуры
 * не кладут в свою историю. Строкой, а не ClipDescription.EXTRA_IS_SENSITIVE: константа есть только с
 * Android 13, а более ранние лишний ключ просто не читают.
 */
fun ClipData.markSensitive(): ClipData = apply {
    description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
}

/**
 * Пока [on], клавиатура не учится на том, что набирают внутри: не пополняет личный словарь и не
 * запоминает слов для подсказок в других приложениях. Подсказки из общего словаря остаются. Полям
 * Compose флаг ставит перехват запуска ввода, полям-вьюхам — [LocalNoImeLearning]. Копия из полей внутри уходит в
 * буфер с пометкой [markSensitive]: по просьбе клавиатуры — через [MarkingConnection], из меню полей на TextFieldState
 * — через [GuardedField], вьюхи метят сами.
 *
 * Буфер ([LocalClipboard]) не подменяется: поля Compose 1.13 по долгому нажатию спрашивают у него системный
 * ClipboardManager, а это умеет только AndroidClipboard — интерфейс для тестов. Обёртка роняла любое поле.
 *
 * shortcut: «Копировать» из меню и Ctrl+C в полях на строке (заголовок, код, разметка) идут без пометки — копию там
 * делает само поле. Закрывается переводом этих полей на TextFieldState и [GuardedField].
 *
 * Обёртка стоит всегда, а [on] читается при каждом запуске ввода: иначе смена защиты пересоздала бы
 * всё, что внутри, вместе с его состоянием.
 */
@Composable
fun NoImeLearning(on: Boolean, content: @Composable () -> Unit) {
    val active by rememberUpdatedState(on)
    val system = LocalContext.current.getSystemService(ClipboardManager::class.java)
    val interceptor = remember(system) {
        PlatformTextInputInterceptor { request, next ->
            val asked = if (!active) request else PlatformTextInputMethodRequest { attrs ->
                val connection = request.createInputConnection(attrs)
                attrs.imeOptions = attrs.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                if (attrs.isPassword()) connection else MarkingConnection(connection, system)
            }
            next.startInputMethod(asked)
        }
    }
    InterceptPlatformTextInput(interceptor) {
        CompositionLocalProvider(LocalNoImeLearning provides on, content = content)
    }
}

/**
 * «Копировать» и «Вырезать», которые просит сама клавиатура (её панель буфера), — с пометкой «секрет», в любом поле
 * Compose: само поле кладёт копию в буфер без неё. Ничего не выделено — решает поле. Полей пароля не касается
 * ([isPassword]): копировать из них нельзя вовсе.
 */
internal class MarkingConnection(target: InputConnection, private val clipboard: ClipboardManager) :
    InputConnectionWrapper(target, false) {
    override fun performContextMenuAction(id: Int): Boolean {
        if (id != android.R.id.copy && id != android.R.id.cut) return super.performContextMenuAction(id)
        val text = getSelectedText(0)?.takeIf { it.isNotEmpty() } ?: return super.performContextMenuAction(id)
        clipboard.setPrimaryClip(ClipData.newPlainText("", text).markSensitive())
        if (id == android.R.id.cut) commitText("", 1)
        return true
    }
}

private fun EditorInfo.isPassword(): Boolean {
    val variation = inputType and InputType.TYPE_MASK_VARIATION
    return when (inputType and InputType.TYPE_MASK_CLASS) {
        InputType.TYPE_CLASS_TEXT -> variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
            variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
            variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
        InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
        else -> false
    }
}

/** Ключи своих «Вырезать» и «Копировать» в [GuardedField]: системные по своим ключам убирает фильтр — и свои убрал бы. */
internal object MarkedCutKey
internal object MarkedCopyKey

/**
 * Поле на TextFieldState под защитой ([NoImeLearning] on): «Вырезать» и «Копировать» в меню, Ctrl+C и Ctrl+X — свои,
 * копия с пометкой «секрет» ([markSensitive]). Вне защиты ничего не меняет. [field] получает модификатор для поля.
 *
 * shortcut: копия действием TalkBack идёт путём самого поля, без пометки — своё действие поверх поля Compose не
 * даёт; закрывать, когда появится перехват копии в поле.
 */
@Composable
fun GuardedField(state: TextFieldState, field: @Composable (Modifier) -> Unit) {
    if (!LocalNoImeLearning.current) {
        field(Modifier)
        return
    }
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val cutLabel = stringResource(android.R.string.cut)
    val copyLabel = stringResource(android.R.string.copy)

    fun copyOut(cut: Boolean): Boolean {
        val selection = state.selection
        if (selection.collapsed) return false
        val text = state.text.subSequence(selection.min, selection.max).toString()
        scope.launch { clipboard.setClipEntry(ClipData.newPlainText("", text).markSensitive().toClipEntry()) }
        if (cut) state.edit { replace(selection.min, selection.max, "") }
        return true
    }

    field(
        Modifier
            .onPreviewKeyEvent { event ->
                event.type == KeyEventType.KeyDown && when {
                    event.key == Key.Copy || event.isCtrlPressed && (event.key == Key.C || event.key == Key.Insert) ->
                        copyOut(cut = false)
                    event.key == Key.Cut || event.isCtrlPressed && event.key == Key.X ||
                        event.isShiftPressed && event.key == Key.Delete -> copyOut(cut = true)
                    else -> false
                }
            }
            .filterTextContextMenuComponents { it.key != TextContextMenuKeys.CutKey && it.key != TextContextMenuKeys.CopyKey }
            .appendTextContextMenuComponents {
                if (!state.selection.collapsed) {
                    item(MarkedCutKey, cutLabel) { copyOut(cut = true); close() }
                    item(MarkedCopyKey, copyLabel) { copyOut(cut = false); close() }
                }
            }
    )
}
