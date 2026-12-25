package com.pwnall.note

import android.content.ClipboardManager
import android.content.Context
import android.view.View
import android.view.inputmethod.BaseInputConnection
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuItem
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuKeys
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuSession
import androidx.compose.foundation.text.contextmenu.provider.LocalTextContextMenuToolbarProvider
import androidx.compose.foundation.text.contextmenu.provider.TextContextMenuDataProvider
import androidx.compose.foundation.text.contextmenu.provider.TextContextMenuProvider
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.text.TextRange
import com.pwnall.note.ui.MarkedCopyKey
import com.pwnall.note.ui.MarkedCutKey
import org.junit.Assert.assertSame
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.pwnall.note.ui.GuardedField
import com.pwnall.note.ui.MarkingConnection
import com.pwnall.note.ui.NoImeLearning
import com.pwnall.note.ui.NotesTheme
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Буфер под [NoImeLearning] — заметка и поиск. Подменённый буфер ронял любое поле Compose 1.13 по долгому нажатию, поэтому
 * он настоящий, а пометку «секрет» ставят свои пути копирования: меню и Ctrl+C полей в [GuardedField] и копия по
 * просьбе клавиатуры ([MarkingConnection]).
 */
@RunWith(AndroidJUnit4::class)
class ClipboardGuardTest {
    @get:Rule val compose = createComposeRule()
    private val system = InstrumentationRegistry.getInstrumentation().targetContext
        .getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    private fun sensitive() = system.primaryClipDescription?.extras?.getBoolean("android.content.extra.IS_SENSITIVE") == true

    /** Меню текста вместо плашки системы: держит источник пунктов, чтобы тест нажал их сам. */
    private var menu: TextContextMenuDataProvider? = null
    private val capture = object : TextContextMenuProvider {
        override suspend fun showTextContextMenu(dataProvider: TextContextMenuDataProvider) {
            menu = dataProvider
            awaitCancellation()
        }
    }

    private fun field(state: TextFieldState) = compose.setContent {
        CompositionLocalProvider(LocalTextContextMenuToolbarProvider provides capture) {
            NotesTheme {
                NoImeLearning(on = true) {
                    GuardedField(state) { guard -> BasicTextField(state, Modifier.testTag("field").then(guard)) }
                }
            }
        }
    }

    /** Пункты такими, какими их показало бы меню сейчас: источник спрашивается заново, как это делает и система. */
    private fun items() = compose.runOnIdle { checkNotNull(menu).data() }.components.filterIsInstance<TextContextMenuItem>()

    private fun click(key: Any) {
        val item = items().single { it.key == key }
        compose.runOnIdle { item.onClick(object : TextContextMenuSession { override fun close() = Unit }) }
        compose.waitForIdle()
    }

    @Test fun long_press_in_a_guarded_field_does_not_crash_and_copy_is_marked() {
        val state = TextFieldState("секрет")
        field(state)

        // Слово одно: долгое нажатие выделяет его целиком и открывает меню. Нажимаем у левого края: поле шире слова,
        // и посередине поля слова уже нет.
        compose.onNodeWithTag("field").performTouchInput { longClick(Offset(10f, centerY)) }
        compose.waitForIdle()

        val items = items()
        // Свои «Вырезать» и «Копировать» вместо системных.
        assertEquals(0, items.count { it.key == TextContextMenuKeys.CopyKey || it.key == TextContextMenuKeys.CutKey })
        assertEquals(1, items.count { it.key == MarkedCopyKey })
        assertEquals(1, items.count { it.key == MarkedCutKey })
        click(MarkedCopyKey)

        assertEquals("секрет", system.primaryClip?.getItemAt(0)?.text?.toString())
        assertTrue(sensitive())
    }

    @Test fun copy_and_cut_asked_by_the_keyboard_are_marked() {
        compose.setContent { }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val field = BaseInputConnection(View(instrumentation.targetContext), true)
            field.commitText("один секрет", 1)
            field.setSelection(5, 11)
            val connection = MarkingConnection(field, system)

            assertTrue(connection.performContextMenuAction(android.R.id.copy))
            assertEquals("секрет", system.primaryClip?.getItemAt(0)?.text?.toString())
            assertTrue(sensitive())

            assertTrue(connection.performContextMenuAction(android.R.id.cut))
            assertEquals("один ", field.editable.toString())
        }
    }

    @Test fun ctrl_c_in_a_guarded_field_is_marked() {
        val state = TextFieldState("секрет")
        field(state)
        // Сначала фокус (касание ставит курсор), потом выделение — иначе касание его бы и сняло.
        compose.onNodeWithTag("field").performClick()
        compose.runOnIdle { state.edit { selection = TextRange(0, length) } }
        compose.onNodeWithTag("field").performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.C) } }
        compose.waitForIdle()

        assertEquals("секрет", system.primaryClip?.getItemAt(0)?.text?.toString())
        assertTrue(sensitive())
    }

    @Test fun ordinary_fields_under_the_guard_keep_the_real_clipboard_and_survive_long_press() {
        var outside: Clipboard? = null
        var inside: Clipboard? = null
        compose.setContent {
            outside = LocalClipboard.current
            NotesTheme {
                NoImeLearning(on = true) {
                    inside = LocalClipboard.current
                    var text by remember { mutableStateOf("заголовок") }
                    OutlinedTextField(text, { text = it }, Modifier.testTag("field"))
                }
            }
        }
        // Подменённый буфер ронял любое поле Compose 1.13 по долгому нажатию: ему нужен AndroidClipboard.
        compose.runOnIdle { assertSame(outside, inside) }
        compose.onNodeWithTag("field").performTouchInput { longClick() }
        compose.waitForIdle()
    }
}
