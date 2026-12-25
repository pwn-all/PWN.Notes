package com.pwnall.note

import androidx.compose.ui.test.hasSetTextAction
import android.content.Context
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.pwnall.note.vault.PlainSecret
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Первый запуск: приветствие → режим ползунком → (ПИН → резерв) → список; второй запуск. */
@RunWith(AndroidJUnit4::class)
class OnboardingTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private var scenario: ActivityScenario<MainActivity>? = null
    private fun text(id: Int) = context.getString(id)
    private fun has(matcher: androidx.compose.ui.test.SemanticsMatcher) = compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
    private val list = hasContentDescription(text(R.string.new_note))

    /** Как после установки: ни хранилища, ни настроек. */
    @Before fun fresh() {
        runBlocking { Vault.lock() }
        wipe()
    }

    @After fun restore() {
        scenario?.close()
        TestVault.lock(compose)
        wipe()
        TestVault.ensure(context)
        context.getSharedPreferences("notes", Context.MODE_PRIVATE).edit().putBoolean("onboarded", true).commit()
    }

    private fun wipe() {
        Vault.file(context).delete()
        PlainSecret.drop()
        context.getSharedPreferences("notes", Context.MODE_PRIVATE).edit().clear().commit()
    }

    /** Приветствие и, если Android спросит, уведомления: «Не сейчас». */
    private fun passWelcome() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitUntil(15_000) { has(hasText(text(R.string.start_button))) }
        compose.onNodeWithText(text(R.string.start_button)).performClick()
        val mode = hasText(text(R.string.setup_mode_title))
        val notNow = hasText(text(R.string.not_now))
        compose.waitUntil(15_000) { has(mode) || has(notNow) }
        if (has(notNow)) compose.onNode(notNow).performClick()
        compose.waitUntil(15_000) { has(mode) }
    }

    private fun pick(mode: Int) {
        compose.onNode(hasText(text(mode)) and isSelectable()).performClick()
        compose.onNodeWithText(text(R.string.permission_continue)).performClick()
    }

    @Test fun обычный_режим_открывается_без_пароля_и_после_перезапуска() {
        passWelcome()
        pick(R.string.setup_mode_plain)
        // Код восстановления показывают раньше, чем хранилище создано: без Keystore его откроет только он.
        compose.waitUntil(15_000) { has(hasText(text(R.string.setup_recovery_title))) }
        compose.onNodeWithText(text(R.string.create)).performClick()
        // Резерв в гигабайт заполняется случайными байтами — это время.
        compose.waitUntil(120_000) { has(list) }
        assertNotNull(Prefs(context).plainSecret)
        assertFalse("обычный режим не запирается при уходе в фон", Prefs(context).appLock)

        scenario?.close()
        runBlocking { Vault.lock() }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitUntil(30_000) { has(list) }
        assertFalse(has(hasText(text(R.string.unlock))))
    }

    @Test fun защищённый_режим_с_пином_из_восьми_цифр_и_вход_им() {
        // Обычный режим начали и бросили: приложение убили, пока создавалось хранилище. Его секрет ещё лежит.
        Prefs(context).plainSecret = PlainSecret.seal(PlainSecret.generate())
        passWelcome()
        pick(R.string.setup_mode_secure)
        compose.waitUntil(15_000) { has(hasText(text(R.string.setup_secret_title))) }
        // Вид секрета — замочком в поле: подсказка под полем о нём и говорит.
        assertTrue(has(hasText(text(R.string.secret_use_pin))))
        compose.onNodeWithContentDescription(text(R.string.secret_use_pin)).performClick()
        field(R.string.enter_pin).performTextInput("24681357")
        // Повтор появляется с первой цифрой.
        compose.waitUntil(5_000) { has(hasText(text(R.string.repeat_pin)) and hasSetTextAction()) }
        field(R.string.repeat_pin).performTextInput("24681357")
        // Размер не спрашивается: «Создать» — сразу хранилище на стартовом гигабайте.
        compose.onNodeWithText(text(R.string.create)).performClick()
        compose.waitUntil(120_000) { has(list) }
        assertNull(Prefs(context).plainSecret)
        assertNull(PlainSecret.lookup())
        assertTrue("под паролем хранилище запирается при уходе", Prefs(context).appLock)
        assertTrue(Prefs(context).pinLock)

        runBlocking { Vault.lock() }
        compose.waitUntil(15_000) { has(hasText(text(R.string.enter_pin)) and hasSetTextAction()) }
        field(R.string.enter_pin).performTextInput("24681357")
        compose.onNodeWithText(text(R.string.unlock)).performClick()
        compose.waitUntil(30_000) { has(list) }
    }

    /** Поле секрета по его подписи: подпись есть ещё и у описаний, поэтому — только узел, в который можно писать. */
    private fun field(label: Int) = compose.onNode(hasText(text(label)) and hasSetTextAction())
}
