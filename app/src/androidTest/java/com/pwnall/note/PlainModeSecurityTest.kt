package com.pwnall.note

import android.content.Context
import android.os.Bundle
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.pwnall.note.vault.PlainSecret
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.KeyStore

/**
 * Обычный режим (секрет под ключом Keystore) и поля ввода секрета: что где лежит, что бывает, когда
 * Keystore сбоит или ключа нет, и что попадает в сохранённое состояние окна.
 */
@RunWith(AndroidJUnit4::class)
class PlainModeSecurityTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private var scenario: ActivityScenario<MainActivity>? = null
    private val realLookup = PlainSecret.lookup
    private fun text(id: Int) = context.getString(id)
    private fun has(text: String) = compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
    private val passwordField get() = compose.onNode(hasText(text(R.string.password)) and hasSetTextAction())

    @Before fun plainVault() {
        runBlocking { Vault.lock() }
        wipe()
        val secret = PlainSecret.generate()
        Prefs(context).plainSecret = PlainSecret.seal(secret)
        // 32 МиБ, как у TestVault: случайное заполнение — доли секунды.
        runBlocking { Vault.create(context, secret, 8192) }
        secret.fill('\u0000')
        runBlocking { Vault.lock() }
        notes().edit().putBoolean("onboarded", true).commit()
    }

    @After fun restore() {
        scenario?.close()
        PlainSecret.lookup = realLookup
        TestVault.lock(compose)
        wipe()
        TestVault.ensure(context)
        notes().edit().putBoolean("onboarded", true).commit()
    }

    private fun notes() = context.getSharedPreferences("notes", Context.MODE_PRIVATE)

    private fun wipe() {
        Vault.file(context).delete()
        PlainSecret.drop()
        notes().edit().clear().commit()
    }

    private fun sealed() = requireNotNull(Prefs(context).plainSecret)

    @Test fun секрет_лежит_только_запечатанным_а_ключ_keystore_не_выгружается() {
        val secret = String(requireNotNull(PlainSecret.open(sealed())))
        val xml = File(context.applicationInfo.dataDir, "shared_prefs/notes.xml").readText()
        assertFalse("секрет в настройках открытым текстом", xml.contains(secret))
        assertFalse(sealed().contains(secret))
        val key = (KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.getEntry("vault_plain", null) as KeyStore.SecretKeyEntry).secretKey
        assertNull("ключ Keystore не отдаёт своих байт", key.encoded)
        // Тот же секрет открывает хранилище — то есть запечатано именно то, что нужно.
        assertNotNull(runBlocking { Vault.unlock(context, secret.toCharArray()) })
    }

    @Test fun испорченная_запись_секрета_не_открывает_и_не_роняет() {
        assertNull(PlainSecret.open("не base64"))
        assertNull(PlainSecret.open("AAAA"))
        val bytes = android.util.Base64.decode(sealed(), android.util.Base64.NO_WRAP)
        bytes[bytes.size - 1] = (bytes[bytes.size - 1].toInt() xor 1).toByte()
        assertNull("подмена байта ловится тегом GCM", PlainSecret.open(android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)))
    }

    @Test fun мгновенный_промах_keystore_не_выглядит_потерей_ключа() {
        var misses = 2
        PlainSecret.lookup = { if (misses-- > 0) null else realLookup() }
        assertNotNull(PlainSecret.open(sealed()))
    }

    @Test fun стёртый_ключ_больше_ничего_не_открывает() {
        val sealed = sealed()
        PlainSecret.drop()
        assertNull(PlainSecret.lookup())
        assertNull(PlainSecret.open(sealed))
    }

    @Test fun обычный_режим_открывается_сам() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitUntil(30_000) { compose.onAllNodes(hasContentDescription(text(R.string.new_note))).fetchSemanticsNodes().isNotEmpty() }
        assertFalse(has(text(R.string.unlock)))
    }

    private fun openSettings(page: Int) {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitUntil(30_000) { compose.onAllNodes(hasContentDescription(text(R.string.settings))).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription(text(R.string.settings)).performClick()
        compose.waitUntil(15_000) { has(text(page)) }
        compose.onNodeWithText(text(page)).performClick()
    }

    private fun setPassword() {
        compose.waitUntil(15_000) { has(text(R.string.setup_secret_title)) }
        compose.onNode(hasText(text(R.string.new_password)) and hasSetTextAction()).performTextInput(NEW_SECRET)
        compose.onNode(hasText(text(R.string.confirm_password)) and hasSetTextAction()).performTextInput(NEW_SECRET)
        compose.onNodeWithText(text(R.string.save)).performClick()
    }

    /** Запирать нечем, пока вход сам: переключатель сначала ведёт к паролю и включается только вместе с ним. */
    @Test fun замок_при_уходе_сначала_просит_пароль() {
        openSettings(R.string.security)
        compose.onNodeWithText(text(R.string.app_lock)).performClick()
        compose.waitUntil(15_000) { has(text(R.string.setup_secret_title)) }
        assertFalse("замок включился без пароля", Prefs(context).appLock)
        compose.onNodeWithText(text(R.string.cancel)).performClick()
        assertFalse(Prefs(context).appLock)

        compose.onNodeWithText(text(R.string.app_lock)).performClick()
        setPassword()
        compose.waitUntil(30_000) { Prefs(context).plainSecret == null && Prefs(context).appLock }
    }

    /** Включённый замок приезжает и с копией: запирать всё равно нечем, а уход оборвал бы работу и бросил бы набранное. */
    @Test fun записанный_замок_без_пароля_не_запирает_при_уходе() {
        runBlocking { Vault.unlock(context, requireNotNull(PlainSecret.open(sealed()))) }
        Prefs(context).appLock = true
        assertFalse(Prefs(context).appLock)
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitUntil(30_000) { compose.onAllNodes(hasContentDescription(text(R.string.new_note))).fetchSemanticsNodes().isNotEmpty() }
        val session = Vault.current
        scenario!!.moveToState(Lifecycle.State.CREATED)
        // Замок шёл бы своей корутиной: ждём дольше, чем он длится.
        Thread.sleep(3_000)
        assertSame("хранилище без пароля заперлось при уходе", session, Vault.current)
    }

    /** Второе пространство из обычного режима не открыть — сначала пароль первому, потом окно второго. */
    @Test fun новое_пространство_сначала_просит_пароль_первому() {
        openSettings(R.string.spaces)
        compose.waitUntil(15_000) { has(text(R.string.space_add)) }
        compose.onNodeWithText(text(R.string.space_add)).performClick()
        setPassword()
        compose.waitUntil(30_000) { has(text(R.string.other_spaces_all_entered)) }
        assertNull(Prefs(context).plainSecret)
        assertTrue(Prefs(context).appLock)
    }

    /** Секрет уходит вместе со сменой пароля, а не вслед за ней: окно, начавшее смену, могло уже закрыться. */
    @Test fun смена_пароля_сама_забирает_секрет_и_включает_замок() {
        val old = requireNotNull(PlainSecret.open(sealed()))
        runBlocking {
            Vault.unlock(context, old)
            Prefs(context).appLock = false
            Vault.changePassword(context, old, NEW_SECRET.toCharArray())
        }
        assertNull(Prefs(context).plainSecret)
        assertNull(PlainSecret.lookup())
        assertTrue(Prefs(context).appLock)
    }

    /** До первого пароля замка при уходе нет: ушедших, пока выводились ключи, запирает сама смена. */
    @Test fun ушли_посреди_смены_на_первый_пароль_хранилище_заперто() {
        val old = requireNotNull(PlainSecret.open(sealed()))
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitUntil(30_000) { Vault.current != null }
        var window: Lifecycle? = null
        scenario!!.onActivity { window = it.lifecycle }
        scenario!!.moveToState(Lifecycle.State.CREATED)
        assertNotNull("обычный режим при уходе не запирается", Vault.current)
        TestVault.act(compose) { Vault.changePassword(context, old, NEW_SECRET.toCharArray(), window) }
        assertNull("хранилище под паролем осталось открытым в фоне", Vault.current)
    }

    /** Смена, оборванная раньше: пароль уже новый, а секрет прежний. Выход — пароль, а не сброс. */
    @Test fun устаревший_секрет_не_выдаётся_за_сбой_ключа_и_уходит_сразу() {
        val sealed = sealed()
        val old = requireNotNull(PlainSecret.open(sealed))
        // Сменить пароль и вернуть прежнюю запись: так её оставляла оборванная смена.
        runBlocking {
            Vault.unlock(context, old)
            Vault.changePassword(context, old, NEW_SECRET.toCharArray())
            // Замка оборванная смена включить не успела.
            Prefs(context).appLock = false
            Vault.lock()
        }
        Prefs(context).plainSecret = PlainSecret.seal(old)

        scenario = ActivityScenario.launch(MainActivity::class.java)
        val ended = context.getString(R.string.vault_plain_ended, text(R.string.vault_forgot))
        compose.waitUntil(30_000) { has(ended) }
        assertFalse(has(text(R.string.vault_plain_failed)))
        // До всякого пароля: пароль оставшегося секретного пространства этого следа не снял бы.
        assertNull(Prefs(context).plainSecret)
        assertNull(PlainSecret.lookup())
        passwordField.performTextInput(NEW_SECRET)
        compose.onNodeWithText(text(R.string.unlock)).performClick()
        compose.waitUntil(30_000) { compose.onAllNodes(hasContentDescription(text(R.string.new_note))).fetchSemanticsNodes().isNotEmpty() }
        assertTrue("замок при уходе снова включён", Prefs(context).appLock)
    }

    /** Удалили пространство обычного режима: открывать нечего, и винить Android или пугать сбросом нельзя. */
    @Test fun удаление_пространства_забирает_его_секрет() {
        val code = requireNotNull(PlainSecret.open(sealed()))
        runBlocking {
            Vault.unlock(context, code)
            Vault.deleteSpace(context)
            assertNull(Vault.unlock(context, code))
        }
        assertNull(Prefs(context).plainSecret)
        assertNull(PlainSecret.lookup())

        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitUntil(30_000) { has(context.getString(R.string.vault_plain_ended, text(R.string.vault_forgot))) }
        assertFalse(has(text(R.string.vault_plain_failed)))
    }

    /** Ключ не отдаётся: хранилище не трогается, человек видит, что делать, и «Повторить» открывает, когда ключ вернулся. */
    @Test fun ключ_не_отдаётся_хранилище_цело_и_повтор_открывает() {
        PlainSecret.lookup = { null }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitUntil(30_000) { has(text(R.string.vault_plain_failed)) }
        assertTrue("хранилище не стёрто", Vault.file(context).exists())
        assertNull(Vault.current)
        assertNotNull("запечатанный секрет на месте", Prefs(context).plainSecret)

        PlainSecret.lookup = realLookup
        compose.onNodeWithText(text(R.string.upgrade_retry)).performClick()
        compose.waitUntil(30_000) { compose.onAllNodes(hasContentDescription(text(R.string.new_note))).fetchSemanticsNodes().isNotEmpty() }
    }

    /** Удаление не вышло: экран не входит сам, пока человек о нём не прочёл, а «Повторить» открывает уцелевшее. */
    @Test fun несостоявшееся_удаление_видно_и_в_режиме_без_пароля() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitUntil(30_000) { compose.onAllNodes(hasContentDescription(text(R.string.new_note))).fetchSemanticsNodes().isNotEmpty() }
        // Тем же путём, что сбой записи на диск: файл закрыт под открытым сеансом.
        Vault.current!!.container.close()
        runBlocking { assertTrue(runCatching { Vault.deleteSpace(context) }.isFailure) }
        compose.waitUntil(30_000) { has(text(R.string.space_delete_failed)) && has(text(R.string.upgrade_retry)) }
        assertNull(Vault.current)
        assertFalse("режим без пароля не кончился", has(context.getString(R.string.vault_plain_ended, text(R.string.vault_forgot))))
        assertFalse(has(text(R.string.vault_plain_failed)))

        compose.onNodeWithText(text(R.string.upgrade_retry)).performClick()
        compose.waitUntil(30_000) { compose.onAllNodes(hasContentDescription(text(R.string.new_note))).fetchSemanticsNodes().isNotEmpty() }
        assertFalse(Vault.deleteFailed.value)
    }

    /** Набранный пароль и ПИН не уходят в сохранённое состояние окна: его хранит система, а не приложение. */
    @Test fun сохранённое_состояние_окна_не_несёт_набранного_секрета() {
        PlainSecret.lookup = { null }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitUntil(30_000) { has(text(R.string.vault_plain_failed)) }

        passwordField.performTextInput("S3cret-typed-9")
        // Набранное дошло до поля — иначе отсутствие в состоянии ничего бы не значило.
        passwordField.assert(hasText("S3cret-typed-9"))
        assertFalse(savedState().contains("S3cret-typed-9"))

        compose.onNodeWithContentDescription(text(R.string.secret_use_pin)).performClick()
        val pin = compose.onNode(hasText(text(R.string.enter_pin)) and hasSetTextAction())
        pin.performTextInput("975318")
        pin.assert(hasText("975318"))
        assertFalse(savedState().contains("975318"))
    }

    /** Всё, что окно отдало бы системе при уходе в фон, одной строкой. */
    private fun savedState(): String {
        compose.waitForIdle()
        val saved = Bundle()
        scenario!!.onActivity {
            InstrumentationRegistry.getInstrumentation().callActivityOnSaveInstanceState(it, saved)
            // Сохранение опускает окно до CREATED, а Compose показывает тесту только экран в RESUMED.
            (it.lifecycle as LifecycleRegistry).currentState = Lifecycle.State.RESUMED
        }
        return saved.toString()
    }

    /** Замка нет, и экран переживает уход: открытый код восстановления — нет. */
    @Test fun код_восстановления_не_остаётся_на_экране_после_ухода() {
        openSettings(R.string.spaces)
        compose.waitUntil(15_000) { has(text(R.string.setup_recovery_title)) }
        compose.onNodeWithText(text(R.string.setup_recovery_title)).performClick()
        compose.waitUntil(15_000) { has(text(R.string.setup_recovery_desc)) }

        scenario!!.moveToState(Lifecycle.State.CREATED)
        scenario!!.moveToState(Lifecycle.State.RESUMED)

        compose.waitUntil(15_000) { has(text(R.string.space_add)) }
        assertFalse("код восстановления дождался следующего", has(text(R.string.setup_recovery_desc)))
    }

    private companion object {
        const val NEW_SECRET = "S3cret-new-pass"
    }
}
