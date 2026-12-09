package com.pwnall.note

import android.content.Context
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.core.content.edit
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ActivityScenario.launch
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assume
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream

/**
 * Снимает витринные скриншоты для Google Play в том же наборе, что и на телефоне.
 * Это не проверка, а генератор, поэтому в обычном прогоне он пропускается — запуск
 * только с `-e screenshots true`.
 */
@RunWith(AndroidJUnit4::class)
class PlayScreenshots {

    @get:Rule
    val compose = createEmptyComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val outDir = File(context.getExternalFilesDir(null), "play").apply { mkdirs() }

    @Before
    fun onlyOnDemand() {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("screenshots") == "true")
    }

    private fun text(id: Int) = context.getString(id)

    private lateinit var scenario: ActivityScenario<MainActivity>

    /** Клавиатура на витрине не нужна: она закрывает половину экрана. */
    private fun hideKeyboard() = scenario.onActivity {
        WindowCompat.getInsetsController(it.window, it.window.decorView)
            .hide(WindowInsetsCompat.Type.ime())
    }

    private fun shoot(name: String) {
        compose.waitForIdle()
        hideKeyboard()
        Thread.sleep(500) // даём догнать анимациям входа и уходу клавиатуры
        val bitmap = instrumentation.uiAutomation.takeScreenshot()
        FileOutputStream(File(outDir, "$name.png")).use {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    private fun prefs(onboarded: Boolean) =
        context.getSharedPreferences("notes", Context.MODE_PRIVATE).edit {
            clear()
            putBoolean("onboarded", onboarded)
            // Эмулятор без блокировки экрана: иначе в настройках на витрине висело бы предупреждение о нём.
            putBoolean("device_warning_seen", true)
        }

    private fun seedNotes() = runBlocking {
        val dao = Db.get(context).notes()
        Db.get(context).clearAllTables()
        dao.put(
            Note(
                title = "Ideas",
                body = listOf(
                    Block(type = BlockType.BULLET, html = "Smart search across notes"),
                    Block(type = BlockType.BULLET, html = "Widgets for the home screen"),
                    Block(type = BlockType.BULLET, html = "Password and fingerprint lock"),
                ).encode(),
                preview = "Smart search across notes Widgets for the home screen Password and fingerprint lock",
                updatedAt = System.currentTimeMillis(),
            )
        )
        dao.put(
            Note(
                title = "Team sync",
                body = listOf(
                    Block(type = BlockType.TEXT, html = "Discussed the roadmap and next steps."),
                    Block(type = BlockType.CHECK, html = "Send the summary", done = true),
                    Block(type = BlockType.CHECK, html = "Book a room for Friday", done = true),
                    Block(type = BlockType.CHECK, html = "Review the budget"),
                ).encode(),
                preview = "Discussed the roadmap and next steps. Send the summary Book a room for Friday Review the budget",
                updatedAt = System.currentTimeMillis() - 5_000,
            )
        )
    }

    @Test
    fun снимки_для_витрины() {
        prefs(onboarded = false)
        seedNotes()
        scenario = launch(MainActivity::class.java)
        shoot("00-start")

        compose.onNodeWithText(text(R.string.start_button)).performClick()
        shoot("01-list")

        compose.onNodeWithContentDescription("Team sync", substring = true).performClick()
        shoot("02-checklist")
        compose.onNodeWithContentDescription(text(R.string.back)).performClick()
        compose.waitForIdle()

        compose.onNodeWithContentDescription(text(R.string.new_note)).performClick()
        compose.onNodeWithText(text(R.string.secure_note)).performClick()
        compose.onNodeWithText(text(R.string.note_title_field)).performTextInput("Personal data")
        shoot("03-protected")
        compose.onNodeWithContentDescription(text(R.string.back)).performClick()
        compose.waitForIdle()

        compose.onNodeWithContentDescription(text(R.string.settings)).performClick()
        shoot("04-settings")
    }
}
