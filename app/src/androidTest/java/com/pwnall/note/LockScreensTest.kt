package com.pwnall.note

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import org.junit.Assert.assertNotEquals
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyChild
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.pwnall.note.ui.CreateSecureNoteScreen
import com.pwnall.note.ui.NotesTheme
import com.pwnall.note.ui.PasswordField
import com.pwnall.note.ui.UnlockNoteScreen
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * Экраны замка по отдельности, без базы и криптографии: какие ПИН и пароль они пропускают,
 * что показывают при ошибке и почему второй раз не срабатывают, пока считается первый.
 */
@RunWith(AndroidJUnit4::class)
class LockScreensTest {

    @get:Rule
    val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun text(id: Int) = context.getString(id)

    private fun exists(label: String) = compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()

    // ------------------------------------------------------------------ PasswordField

    @Test
    fun глазик_показывает_и_прячет_пароль() {
        compose.setContent { NotesTheme { PasswordField("abc", {}, "Pw") } }
        val field = compose.onNodeWithText("Pw")
        // Нарисованный текст, а не введённый: введённый в семантике есть всегда, от читалки его прячет password().
        fun drawn(): String {
            val layout = mutableListOf<TextLayoutResult>()
            field.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(layout)
            return layout.first().layoutInput.text.text
        }

        assertNotEquals("abc", drawn())
        field.assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))
        compose.onNodeWithContentDescription(text(R.string.show_password)).performClick()
        compose.onNodeWithContentDescription(text(R.string.show_password)).assertDoesNotExist()
        compose.waitForIdle()
        assertEquals("abc", drawn())
        compose.onNodeWithContentDescription(text(R.string.hide_password)).performClick()
        compose.waitForIdle()
        assertNotEquals("abc", drawn())
    }

    // ------------------------------------------------------------------ CreateSecureNoteScreen

    private data class Created(val title: String, val password: String, val hint: String, val bio: Boolean)

    private val created = CopyOnWriteArrayList<Created>()

    private fun showCreate(onCreate: suspend (String, String, String, Boolean) -> Unit = { t, p, h, b -> created += Created(t, p, h, b) }) =
        compose.setContent { NotesTheme { CreateSecureNoteScreen(onBack = {}, onCreate = onCreate) } }

    private fun passwords(password: String, confirm: String) {
        compose.onNodeWithText(text(R.string.new_password)).performTextReplacement(password)
        // Повтор появляется с первым знаком пароля.
        compose.onNodeWithText(text(R.string.confirm_password)).performTextReplacement(confirm)
    }

    /** По семантике: выехавшая клавиатура двигает кнопку, и касание по координатам промахивается. */
    private fun create() = compose.onNodeWithText(text(R.string.create_secure_note)).performSemanticsAction(SemanticsActions.OnClick)

    @Test
    fun короткий_или_несовпадающий_пароль_не_создаёт_заметку() {
        showCreate()

        // Восемь цифр — пароль, а четыре — не ПИН: у заметки ПИНа нет.
        passwords("1234", "1234")
        create()
        assertTrue(exists(text(R.string.auth_password_too_short)))
        // Ошибка видна и TalkBack: поле помечено, а не только покраснело.
        compose.onNodeWithText(text(R.string.new_password)).assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Error))
        // Сначала длина: несовпадение короткого пароля ничего бы не объяснило.
        passwords("abc", "xyz")
        create()
        assertTrue(exists(text(R.string.auth_password_too_short)))
        compose.onNodeWithText(text(R.string.passwords_differ)).assertDoesNotExist()
        passwords("abcdefgh", "abcdefgi")
        create()
        compose.onNodeWithText(text(R.string.passwords_differ)).assertExists()
        compose.onNodeWithText(text(R.string.confirm_password)).performTextInput("x")
        compose.onNodeWithText(text(R.string.passwords_differ)).assertDoesNotExist()

        compose.runOnIdle { assertTrue(created.toString(), created.isEmpty()) }
    }

    @Test
    fun заголовок_и_подсказка_обрезаются_а_пароль_нет() {
        showCreate()

        compose.onNodeWithText(text(R.string.note_title_field)).performTextInput("  Личное  ")
        passwords("12 34 56", "12 34 56")
        // Подсказка спрятана за кнопкой; убранная крестиком — пустая.
        compose.onNodeWithText(text(R.string.hint_add)).performClick()
        compose.onNodeWithText(text(R.string.hint_optional)).performTextInput("пёс")
        compose.onNodeWithContentDescription(text(R.string.delete)).performClick()
        compose.onNodeWithText(text(R.string.hint_add)).performClick()
        compose.onNodeWithText(text(R.string.hint_optional)).performTextInput("  кот  ")
        create()

        compose.waitUntil(15_000) { created.isNotEmpty() }
        val bio = strongBiometricsAvailable(context)
        assertEquals(listOf(Created("Личное", "12 34 56", "кот", bio)), created.toList())
        // Переключатель биометрии есть, только если её можно включить.
        assertEquals(bio, exists(text(R.string.bio_unlock)))
    }

    /** Второе нажатие, пока ключ выводится, завело бы вторую заметку. */
    @Test
    fun пока_заметка_создаётся_повторное_нажатие_не_срабатывает() {
        val gate = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        showCreate { _, _, _, _ -> calls.incrementAndGet(); gate.await() }

        passwords("12345678", "12345678")
        create()
        compose.waitUntil(15_000) { calls.get() == 1 }
        // Пока ключ выводится, на кнопке крутится индикатор, а сама она выключена.
        compose.onNode(hasAnyChild(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)))
            // Касанием: действие семантики выполняется и у выключенной кнопки.
            .assertIsNotEnabled().performClick()
        compose.onNodeWithText(text(R.string.create_secure_note)).assertDoesNotExist()

        gate.complete(Unit)
        compose.waitUntil(15_000) { exists(text(R.string.create_secure_note)) }
        compose.onNodeWithText(text(R.string.create_secure_note)).assertIsEnabled()
        assertEquals(1, calls.get())
    }

    // ------------------------------------------------------------------ UnlockNoteScreen

    private var note by mutableStateOf(Note(title = "Личное"))
    private var canUseBio by mutableStateOf(false)
    private val tried = CopyOnWriteArrayList<String>()

    private fun showUnlock(onBio: suspend () -> Boolean = { false }, onPassword: suspend (String) -> Boolean) =
        compose.setContent { NotesTheme { UnlockNoteScreen(note, canUseBio, {}, onPassword, onBio) } }

    private val passwordField get() = compose.onNodeWithText(text(R.string.password))

    private fun open() = compose.onNodeWithText(text(R.string.open_note_action)).performSemanticsAction(SemanticsActions.OnClick)

    @Test
    fun заметка_без_заголовка_и_пустое_поле_не_открывают() {
        note = Note(title = "")
        showUnlock { true }

        compose.onNodeWithText(text(R.string.untitled)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.open_note_action)).assertIsNotEnabled()
    }

    /** В отличие от ПИНа, пароль после ошибки остаётся в поле: опечатку проще поправить. */
    @Test
    fun неверный_пароль_показывает_ошибку_и_остаётся_в_поле() {
        showUnlock { tried += it; it == "secret" }

        passwordField.performTextInput("nope")
        open()
        compose.waitUntil(15_000) { exists(text(R.string.wrong_password)) }
        assertEquals(listOf("nope"), tried.toList())

        compose.onNode(hasText("nope") and hasSetTextAction()).assertExists()
        passwordField.performTextInput("!")
        compose.onNodeWithText(text(R.string.wrong_password)).assertDoesNotExist()
    }

    /** Верный пароль заметку не открыл: из приложения уходили, пока он проверялся. Вернувшемуся его не показываем. */
    @Test
    fun верный_пароль_в_поле_не_остаётся() {
        showUnlock { tried += it; true }

        passwordField.performTextInput("secret")
        open()
        compose.waitUntil(15_000) { tried.size == 1 && !exists("secret") && exists(text(R.string.open_note_action)) }
        compose.onNode(hasText("secret") and hasSetTextAction()).assertDoesNotExist()
    }

    @Test
    fun пока_пароль_проверяется_кнопка_занята() {
        val answer = CompletableDeferred<Boolean>()
        showUnlock { tried += it; answer.await() }

        passwordField.performTextInput("secret")
        open()
        compose.waitUntil(15_000) { tried.size == 1 }
        compose.onNodeWithText(text(R.string.open_note_action)).assertDoesNotExist()
        // Вместо надписи — индикатор; сама кнопка на второе нажатие не отвечает.
        compose.onNode(hasAnyChild(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)))
            .assertIsNotEnabled()
            .performClick()

        answer.complete(false)
        compose.waitUntil(15_000) { exists(text(R.string.wrong_password)) }
        compose.onNodeWithText(text(R.string.open_note_action)).assertIsEnabled()
        assertEquals(1, tried.size)
    }

    @Test
    fun кнопка_биометрии_только_когда_она_доступна() {
        val bio = AtomicInteger()
        showUnlock(onBio = { bio.incrementAndGet(); false }) { false }

        compose.onNodeWithText(text(R.string.open_with_bio)).assertDoesNotExist()
        canUseBio = true
        compose.onNodeWithText(text(R.string.open_with_bio)).performClick()

        compose.waitUntil(15_000) { bio.get() == 1 }
    }

    @Test
    fun подсказка_открывается_по_нажатию_и_только_если_задана() {
        showUnlock { false }
        compose.onNodeWithText(text(R.string.forgot_password)).assertDoesNotExist()

        note = Note(title = "Личное", hint = "кот")
        compose.onNodeWithText(text(R.string.forgot_password)).performClick()
        compose.onNodeWithText(context.getString(R.string.hint_is, "кот")).assertIsDisplayed().performClick()
        compose.onNodeWithText(text(R.string.forgot_password)).assertIsDisplayed()
    }
}
