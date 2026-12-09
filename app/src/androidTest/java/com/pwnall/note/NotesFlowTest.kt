package com.pwnall.note

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.core.content.edit
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Сквозные проверки на устройстве: создание, шифрование и скрытие заметок. */
@RunWith(AndroidJUnit4::class)
class NotesFlowTest {

    @get:Rule
    val compose = createEmptyComposeRule()

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun text(id: Int) = context.getString(id)

    @Before
    fun startClean() {
        context.getSharedPreferences("notes", Context.MODE_PRIVATE).edit {
            clear()
            putBoolean("onboarded", true) // стартовый экран проверяется отдельно
        }
        runBlocking {
            val dao = Db.get(context).notes()
            dao.all().first().forEach { dao.delete(it) }
        }
        File(context.filesDir, "media").deleteRecursively()
        ActivityScenario.launch(MainActivity::class.java)
        compose.waitForIdle()
    }

    private fun createPlainNote(title: String) {
        compose.onNodeWithContentDescription(text(R.string.new_note)).performClick()
        compose.onNodeWithText(text(R.string.plain_note)).performClick()
        compose.onNodeWithContentDescription(text(R.string.note_title_field)).performTextInput(title)
        compose.onNodeWithContentDescription(text(R.string.back)).performClick()
        // Заметка уходит в базу в фоне: сохранение живёт в viewModelScope, а список ждёт
        // не перерисовки, а того, что Room отдаст новую строку в свой Flow. `waitForIdle`
        // знает только про простой Compose и возвращается раньше карточки — ждём карточку,
        // как [awaitEditor] ждёт панель форматирования.
        awaitCard(title)
    }

    /** Карточка заметки в списке. Появляется не раньше, чем запись доедет до базы. */
    private fun awaitCard(title: String) = compose.waitUntil(15_000) {
        compose.onAllNodesWithContentDescription(title, substring = true)
            .fetchSemanticsNodes().isNotEmpty()
    }

    @Test
    fun создание_заметки_кладёт_её_в_список() {
        createPlainNote("Список покупок")

        compose.onNodeWithContentDescription("Список покупок", substring = true).assertIsDisplayed()
    }

    @Test
    fun защищённая_заметка_открывается_только_своим_паролем() {
        compose.onNodeWithContentDescription(text(R.string.new_note)).performClick()
        compose.onNodeWithText(text(R.string.secure_note)).performClick()
        compose.onNodeWithText(text(R.string.note_title_field)).performTextInput("Личное")
        compose.onNodeWithText(text(R.string.new_password)).performTextInput("12345678")
        compose.onNodeWithText(text(R.string.confirm_password)).performTextInput("12345678")
        compose.onNodeWithText(text(R.string.create_secure_note)).performClick()
        // Ключ выводится PBKDF2 в фоне: ждём именно редактор, а не просто «простоя» Compose.
        awaitEditor()
        compose.onNodeWithContentDescription(text(R.string.back)).performClick()
        compose.waitForIdle()

        // В списке — только заголовок, содержимое закрыто
        compose.onNodeWithContentDescription(text(R.string.encrypted_content), substring = true)
            .assertIsDisplayed()
            .performClick()

        compose.onNodeWithText(text(R.string.password)).performTextInput("9999")
        compose.onNodeWithText(text(R.string.open_note_action)).performClick()
        compose.waitUntil(15_000) {
            compose.onAllNodesWithText(text(R.string.wrong_password)).fetchSemanticsNodes().isNotEmpty()
        }

        compose.onNodeWithText(text(R.string.password)).performTextClearance()
        compose.onNodeWithText(text(R.string.password)).performTextInput("12345678")
        compose.onNodeWithText(text(R.string.open_note_action)).performClick()
        awaitEditor()
    }

    /** Редактор узнаётся по панели форматирования — она есть только там. */
    private fun awaitEditor() = compose.waitUntil(15_000) {
        compose.onAllNodesWithContentDescription(text(R.string.bold)).fetchSemanticsNodes().isNotEmpty()
    }
}
