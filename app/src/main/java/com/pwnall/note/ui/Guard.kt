package com.pwnall.note.ui

import android.content.ClipData
import android.content.Context
import android.os.PersistableBundle
import android.view.MotionEvent
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.window.DialogWindowProvider
import com.pwnall.note.R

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
 * Compose флаг ставит перехват запуска ввода, полям-вьюхам — [LocalNoImeLearning]. Копия из полей
 * внутри уходит в буфер с пометкой [markSensitive]: полям Compose — через [LocalClipboard], вьюхам — сами.
 *
 * Обёртка стоит всегда, а [on] читается при каждом запуске ввода: иначе смена защиты пересоздала бы
 * всё, что внутри, вместе с его состоянием.
 */
@Composable
fun NoImeLearning(on: Boolean, content: @Composable () -> Unit) {
    val active by rememberUpdatedState(on)
    val interceptor = remember {
        PlatformTextInputInterceptor { request, next ->
            val asked = if (!active) request else PlatformTextInputMethodRequest { attrs ->
                request.createInputConnection(attrs).also {
                    attrs.imeOptions = attrs.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                }
            }
            next.startInputMethod(asked)
        }
    }
    val base = LocalClipboard.current
    val clipboard = remember(base) {
        object : Clipboard by base {
            override suspend fun setClipEntry(clipEntry: ClipEntry?) =
                base.setClipEntry(clipEntry?.also { if (active) it.clipData.markSensitive() })
        }
    }
    InterceptPlatformTextInput(interceptor) {
        CompositionLocalProvider(LocalNoImeLearning provides on, LocalClipboard provides clipboard, content = content)
    }
}
