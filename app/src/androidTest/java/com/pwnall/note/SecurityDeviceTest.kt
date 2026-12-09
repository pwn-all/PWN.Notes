package com.pwnall.note

import android.content.Context
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.core.content.edit
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Битая защищённая заметка (из чужой копии) не роняет приложение: это «не тот пароль». */
@RunWith(AndroidJUnit4::class)
class SecurityDeviceTest {

    @get:Rule
    val compose = createEmptyComposeRule()

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val sp = context.getSharedPreferences("notes", Context.MODE_PRIVATE)
    private val dao = Db.get(context).notes()
    private var scenario: ActivityScenario<MainActivity>? = null

    private fun text(id: Int) = context.getString(id)

    @Before
    fun startClean() {
        sp.edit(commit = true) {
            clear()
            putBoolean("onboarded", true)
        }
        runBlocking { dao.all().first().forEach { dao.delete(it) } }
    }

    @After
    fun cleanUp() {
        scenario?.close()
        runBlocking { dao.all().first().forEach { dao.delete(it) } }
    }

    private fun launch() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    private fun exists(label: String) = compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()

    private fun card(title: String) = compose.onAllNodesWithContentDescription(title, substring = true)

    /** Карточка появляется не раньше, чем Room отдаст строку в свой Flow. */
    private fun awaitCard(title: String) = compose.waitUntil(15_000) { card(title).fetchSemanticsNodes().isNotEmpty() }

    private fun press(label: Int) = compose.onNodeWithText(text(label)).performSemanticsAction(SemanticsActions.OnClick)

    // ------------------------------------------------------------------ открытие заметки

    /** Тело из чужой копии или синхронизации может быть битым: это «не тот пароль», а не падение. */
    @Test
    fun заметка_с_битым_телом_отвечает_неверным_паролем() {
        runBlocking {
            dao.put(Note(title = "Битая", encrypted = true, salt = "1:" + Crypto.newSalt().b64(), body = "%%% not base64 %%%"))
        }
        launch()
        awaitCard("Битая")
        card("Битая").onFirst().performClick()
        compose.waitUntil(15_000) { exists(text(R.string.open_note_action)) }

        compose.onNodeWithText(text(R.string.password)).performTextInput("1234")
        press(R.string.open_note_action)

        compose.waitUntil(15_000) { exists(text(R.string.wrong_password)) }
    }
}
