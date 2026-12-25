package com.pwnall.note

import android.content.Context
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.pwnall.note.ui.RichEditText
import com.pwnall.note.ui.SecretDraft
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import javax.crypto.Cipher

@RunWith(AndroidJUnit4::class)
class VaultScreenTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private var scenario: ActivityScenario<MainActivity>? = null
    private fun text(id: Int) = context.getString(id)

    @Before fun clean() {
        TestVault.ensure(context)
        context.getSharedPreferences("notes", Context.MODE_PRIVATE).edit(commit = true) {
            clear()
            putBoolean("onboarded", true)
        }
        runBlocking { Vault.db().clearAllTables(); Vault.current!!.persist.flush() }
    }

    @After fun cleanup() {
        scenario?.close()
        // ON_STOP закрывает сеанс асинхронно. Дождаться закрытия, прежде чем открывать базу
        // для следующего тестового класса, который берёт её прямо в конструкторе.
        TestVault.lock(compose)
        TestVault.ensure(context)
        Prefs(context).appLock = false
    }

    private fun launch() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitUntil(15_000) {
            compose.onAllNodesWithContentDescription(text(R.string.new_note)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    /** Поле пароля на экране входа: «Пароль» там ещё и у переключателя вида секрета. */
    private val passwordField get() = compose.onNode(hasText(text(R.string.password)) and hasSetTextAction())

    private fun unlock() {
        passwordField.performTextClearance()
        passwordField.performTextInput(TestVault.SECRET)
        compose.onNodeWithText(text(R.string.unlock)).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(15_000) {
            compose.onAllNodesWithContentDescription(text(R.string.new_note)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    /** Какие строки раздела «Пространства» есть на открытом экране настроек: по ним разделы пространств сравниваются. */
    private fun spacesSection(): List<String> {
        compose.waitUntil(15_000) { compose.onAllNodesWithText(text(R.string.spaces)).fetchSemanticsNodes().isNotEmpty() }
        // Раздел — своим экраном настроек: из списка разделов в него заходят строкой «Пространства».
        compose.onNodeWithText(text(R.string.spaces)).performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithText(text(R.string.space_delete)).fetchSemanticsNodes().isNotEmpty() }
        return listOf(
            R.string.spaces, R.string.space_quick_access, R.string.space_change_password, R.string.space_add,
            R.string.vault_reserve, R.string.space_background_reminders, R.string.space_reminder_title,
            R.string.space_widget, R.string.space_delete,
        ).map { text(it) }.filter { compose.onAllNodesWithText(it).fetchSemanticsNodes().isNotEmpty() }
    }

    /** Чей быстрый вход, удаление не знает и снимает любой: кто входит только им, должен узнать об этом заранее. */
    @Test fun deleting_a_space_warns_that_quick_unlock_goes_too() {
        val prefs = Prefs(context)
        prefs.quickAccess = true
        try {
            launch()
            compose.onNodeWithContentDescription(text(R.string.settings)).performClick()
            spacesSection()
            compose.onNodeWithText(text(R.string.space_delete)).performSemanticsAction(SemanticsActions.OnClick)
            compose.waitUntil(15_000) {
                compose.onAllNodesWithText(text(R.string.space_delete_quick), substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText(text(R.string.cancel)).performClick()
        } finally {
            prefs.quickAccess = false
        }
    }

    @Test fun password_screen_rejects_wrong_secret_and_opens_a_fresh_session() {
        runBlocking { Vault.db().notes().put(Note(title = "Saved before lock")) }
        launch()
        runBlocking { Vault.lock() }
        compose.waitUntil(15_000) {
            compose.onAllNodesWithText(text(R.string.password)).fetchSemanticsNodes().isNotEmpty()
        }
        passwordField.performTextInput("wrong-secret")
        compose.onNodeWithText(text(R.string.unlock)).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(15_000) {
            compose.onAllNodesWithText(text(R.string.wrong_password)).fetchSemanticsNodes().isNotEmpty()
        }
        unlock()
        compose.onNodeWithContentDescription("Saved before lock", substring = true).assertIsDisplayed()
    }

    /** Поле заголовка появляется раньше загрузки заметки. Ждём тело, как StateRestorationTest. */
    private fun awaitBody() {
        fun hasBody(view: View): Boolean = view is RichEditText ||
            (view is ViewGroup && (0 until view.childCount).any { hasBody(view.getChildAt(it)) })
        compose.waitUntil(15_000) {
            var ready = false
            scenario!!.onActivity { ready = hasBody(it.window.decorView) }
            ready
        }
    }

    /** Ушли раньше, чем система показала отпечаток: ответ — отказ, а не молчание, под которым экран входа не ожил бы. */
    @Test fun fingerprint_asked_after_leaving_answers_at_once() {
        launch()
        scenario!!.moveToState(Lifecycle.State.CREATED)
        var activity: MainActivity? = null
        scenario!!.onActivity { activity = it }
        val answer = runBlocking(Dispatchers.Main) {
            withTimeoutOrNull(15_000) { listOf(bioCipher(activity!!, "title", Cipher.getInstance("AES/GCM/NoPadding"))) }
        }
        assertEquals(listOf(null), answer)
    }

    /** Диск не принимает правки: «Назад» из заметки и из приложения сначала спрашивает, а уйти всё равно можно. */
    @Test fun failed_save_asks_before_leaving_the_note_and_the_app() {
        fun asked() = compose.onAllNodesWithText(text(R.string.unsaved_title)).fetchSemanticsNodes().isNotEmpty()
        fun back() {
            scenario!!.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            compose.waitUntil(15_000) { asked() }
        }
        launch()
        compose.onNodeWithContentDescription(text(R.string.new_note)).performClick()
        compose.onNodeWithText(text(R.string.plain_note)).performClick()
        awaitBody()
        Vault.current!!.container.close()
        compose.onNodeWithContentDescription(text(R.string.note_title_field)).performTextInput("Only in memory")
        compose.waitForIdle()

        back()
        compose.onNodeWithText(text(R.string.unsaved_stay)).performClick()
        compose.waitUntil(15_000) { !asked() }
        compose.onNodeWithContentDescription(text(R.string.note_title_field)).assertIsDisplayed()

        back()
        compose.onNodeWithText(text(R.string.unsaved_leave)).performClick()
        compose.waitUntil(15_000) {
            compose.onAllNodesWithContentDescription(text(R.string.new_note)).fetchSemanticsNodes().isNotEmpty()
        }
        assertFalse(asked())

        back()
        compose.onNodeWithText(text(R.string.unsaved_stay)).performClick()
        compose.waitUntil(15_000) { !asked() }
        assertEquals(Lifecycle.State.RESUMED, scenario!!.state)
    }

    @Test fun leaving_editor_flushes_before_autolock_closes_room() {
        Prefs(context).appLock = true
        launch()
        compose.onNodeWithContentDescription(text(R.string.new_note)).performClick()
        compose.onNodeWithText(text(R.string.plain_note)).performClick()
        awaitBody()
        compose.onNodeWithContentDescription(text(R.string.note_title_field)).performTextInput("Last edit before stop")
        // Кадр после набора: иначе клавиатура при уходе в фон завершит ввод на устаревшем буфере поля и
        // вернёт пустой заголовок (см. StateRestorationTest.newPlainNote).
        compose.waitForIdle()
        scenario!!.moveToState(Lifecycle.State.CREATED)
        compose.waitUntil(15_000) { Vault.current == null }
        scenario!!.moveToState(Lifecycle.State.RESUMED)
        unlock()
        compose.waitUntil(15_000) {
            compose.onAllNodesWithContentDescription("Last edit before stop", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription("Last edit before stop", substring = true).assertIsDisplayed()
    }

    /** Замок застал вопрос о месте съёмки: присланное ждёт входа в своё пространство, а не пропадает вместе с вопросом. */
    @Test fun question_about_shared_photos_survives_the_lock() {
        fun asked() = compose.onAllNodesWithText(text(R.string.shared_location_title)).fetchSemanticsNodes().isNotEmpty()
        launch()
        val slot = Vault.current!!.slot
        val shared = SharedContent("Holiday", "photos", emptyList(), space = slot + 1)
        scenario!!.onActivity { it.locationAsk.value = shared }
        compose.waitForIdle()
        assertFalse("вопрос другого пространства показан в этом", asked())

        scenario!!.onActivity { it.locationAsk.value = shared.copy(space = slot) }
        compose.waitUntil(15_000) { asked() }
        runBlocking { Vault.lock() }
        compose.waitUntil(15_000) { !asked() }
        unlock()
        compose.waitUntil(15_000) { asked() }
        compose.onNodeWithText(text(R.string.shared_location_remove)).performClick()
        compose.waitUntil(15_000) { runBlocking { Vault.db().notes().all().first() }.any { it.title == "Holiday" } }
    }

    /** RFC 11.2: вход паролем A показывает только заметки A, паролем B — только B; настройки одинаковы. */
    @Test fun each_password_opens_only_its_own_space() {
        val second = "second-space-secret"
        runBlocking {
            Vault.db().notes().put(Note(title = "Ordinary note"))
            Vault.current!!.persist.flush()
            Vault.createSpace(context, second.toCharArray(), emptyList())
            Vault.lock()
            Vault.unlock(context, second.toCharArray())!!
            Prefs(context).appLock = false
            Vault.db().notes().put(Note(title = "Secret note"))
            Vault.current!!.persist.flush()
            Vault.lock()
        }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitUntil(15_000) { compose.onAllNodesWithText(text(R.string.password)).fetchSemanticsNodes().isNotEmpty() }
        unlock()
        compose.onNodeWithContentDescription("Ordinary note", substring = true).assertIsDisplayed()
        compose.onAllNodesWithContentDescription("Secret note", substring = true).assertCountEquals(0)
        // Раздел «Пространства» есть в каждом пространстве и выглядит одинаково.
        compose.onNodeWithContentDescription(text(R.string.settings)).performClick()
        val section = spacesSection()
        assertTrue("нет раздела «Пространства»: $section", text(R.string.space_add) in section)
        // Новое пространство — только с явным «ввёл пароли всех других или их нет»: иначе оно может занять ячейку
        // неизвестного (D-10).
        compose.onNodeWithText(text(R.string.space_add)).performClick()
        compose.onNodeWithText(text(R.string.new_password)).performTextInput("third-space-secret")
        compose.onNodeWithText(text(R.string.create)).assertIsNotEnabled()
        compose.onNodeWithText(text(R.string.other_spaces_all_entered)).performClick()
        compose.onNodeWithText(text(R.string.create)).assertIsEnabled()
        compose.onNodeWithText(text(R.string.cancel)).performClick()
        runBlocking { Vault.lock() }
        compose.waitUntil(15_000) { compose.onAllNodesWithText(text(R.string.password)).fetchSemanticsNodes().isNotEmpty() }
        passwordField.performTextInput(second)
        compose.onNodeWithText(text(R.string.unlock)).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription(text(R.string.new_note)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Secret note", substring = true).assertIsDisplayed()
        compose.onAllNodesWithContentDescription("Ordinary note", substring = true).assertCountEquals(0)
        compose.onNodeWithContentDescription(text(R.string.settings)).performClick()
        assertEquals("раздел «Пространства» во втором пространстве другой", section, spacesSection())
        runBlocking {
            Vault.deleteSpace(context)
            assertNull(Vault.unlock(context, second.toCharArray()))
        }
    }

    /** Окна смены пароля и нового пространства отвечают о паролях: промахи в них — в общий счёт, а пауза закрывает и их. */
    @Test fun password_windows_share_the_attempt_counter_of_the_lock_screen() {
        fun misses() = Prefs(context).attempts("vault")?.substringBefore(':')
        fun open(row: Int) {
            compose.onNodeWithText(text(row)).performSemanticsAction(SemanticsActions.OnClick)
            compose.waitUntil(15_000) { compose.onAllNodesWithText(text(R.string.new_password)).fetchSemanticsNodes().isNotEmpty() }
        }
        fun type(label: Int, value: String) = compose.onNode(hasText(text(label)) and hasSetTextAction()).performTextInput(value)
        fun new(value: String) {
            type(R.string.new_password, value)
            compose.waitUntil(15_000) { compose.onAllNodesWithText(text(R.string.confirm_password)).fetchSemanticsNodes().isNotEmpty() }
            type(R.string.confirm_password, value)
        }
        fun press(button: Int) = compose.onNodeWithText(text(button)).performSemanticsAction(SemanticsActions.OnClick)
        fun refused(error: Int) =
            compose.waitUntil(30_000) { compose.onAllNodesWithText(text(error)).fetchSemanticsNodes().isNotEmpty() }
        launch()
        compose.onNodeWithContentDescription(text(R.string.settings)).performClick()
        spacesSection()

        open(R.string.space_change_password)
        type(R.string.current_password, "wrong-secret-1")
        new("whatever-secret-1")
        press(R.string.save)
        refused(R.string.wrong_password)
        assertEquals("1", misses())
        press(R.string.cancel)

        // Ни одного пароля не названо — «уже открывает пространство» подтвердило бы догадку даром.
        open(R.string.space_add)
        new(TestVault.SECRET)
        press(R.string.other_spaces_all_entered)
        press(R.string.create)
        refused(R.string.password_in_use)
        assertEquals("2", misses())

        // Седьмой промах: пауза идёт и в открытых заново окнах, а нажать нечего. Пять минут, а не первые полминуты:
        // часы у паузы настоящие, и на медленном эмуляторе та кончалась раньше, чем тест доходил до проверки.
        press(R.string.cancel)
        repeat(5) { Attempts.failed(Prefs(context), "vault") }
        open(R.string.space_add)
        new("third-space-secret")
        press(R.string.other_spaces_all_entered)
        compose.onNodeWithText(text(R.string.create)).assertIsNotEnabled()
        press(R.string.cancel)
        open(R.string.space_change_password)
        type(R.string.current_password, TestVault.SECRET)
        new("whatever-secret-1")
        compose.onNodeWithText(text(R.string.save)).assertIsNotEnabled()
        press(R.string.cancel)
        assertEquals("7", misses())

        // Пауза кончилась: верный нынешний пароль снимает счёт, хотя новый и занят.
        Attempts.succeeded(Prefs(context), "vault")
        Attempts.failed(Prefs(context), "vault")
        open(R.string.space_change_password)
        type(R.string.current_password, TestVault.SECRET)
        new(TestVault.SECRET)
        press(R.string.save)
        refused(R.string.password_in_use)
        assertNull(misses())
    }

    /** Диск не принял стирания: на экране входа видно, что пространство не удалено, — и пароль его ещё открывает. */
    @Test fun failed_deletion_of_a_space_is_told_on_the_lock_screen() {
        launch()
        // Тем же путём, что сбой записи на диск: файл закрыт под открытым сеансом.
        Vault.current!!.container.close()
        runBlocking { assertTrue(runCatching { Vault.deleteSpace(context) }.isFailure) }
        compose.waitUntil(15_000) {
            compose.onAllNodesWithText(text(R.string.space_delete_failed)).fetchSemanticsNodes().isNotEmpty()
        }
        unlock()
        assertFalse(Vault.deleteFailed.value)
    }

    /**
     * «Забыли пароль», когда область быстрого входа не снять: файла нет, а флаг быстрого входа и счёт
     * промахов — и хранилища, и паролей его заметок — сняты: их снимает сам сброс, disableQuick до своей
     * правки флага не доходит.
     */
    @Test fun forgotten_password_reset_clears_quick_access_and_attempts() {
        launch()
        runBlocking { Vault.lock() }
        compose.waitUntil(15_000) { compose.onAllNodesWithText(text(R.string.password)).fetchSemanticsNodes().isNotEmpty() }
        val file = Vault.file(context)
        try {
            // Только для чтения: disableQuick падает уже на открытии контейнера для записи, флага не сняв.
            // Удалить файл это не мешает — удаление меняет папку, а не файл.
            assertTrue(file.setWritable(false))
            Prefs(context).quickAccess = true
            // Шесть промахов — идёт пауза: новое хранилище не должно унаследовать ни её, ни счёт.
            repeat(6) { Attempts.failed(Prefs(context), "vault") }
            repeat(6) { Attempts.failed(Prefs(context), "note") }
            compose.onNodeWithText(text(R.string.vault_forgot)).performSemanticsAction(SemanticsActions.OnClick)
            compose.onNodeWithText(text(R.string.delete_forever)).performSemanticsAction(SemanticsActions.OnClick)
            compose.waitUntil(15_000) {
                compose.onAllNodesWithText(text(R.string.start_button)).fetchSemanticsNodes().isNotEmpty()
            }
            assertFalse(file.exists())
            assertFalse(Prefs(context).quickAccess)
            val notes = context.getSharedPreferences("notes", Context.MODE_PRIVATE)
            assertFalse(notes.contains("attempts_vault"))
            assertFalse(notes.contains("attempts_note"))
        } finally {
            // Сброс не дошёл до конца — хранилище цело и тестовое: cleanup откроет его тем же паролем.
            file.setWritable(true)
        }
    }

    /** Поле ПИН берёт цифры любой письменности, и вне BMP тоже; пароль — как набран, а проверка видит его цифры, как ключ. */
    @Test fun secret_draft_folds_digits_like_the_key() {
        val draft = SecretDraft()
        draft.pinMode = true
        assertEquals("1234", draft.filtered("١𞥒a۳४"))
        draft.pinMode = false
        assertEquals("١𞥒a", draft.filtered("١𞥒a"))
        // Три персидские цифры в режиме пароля — для ключа ПИН из трёх цифр: короток, и сказано про ПИН.
        draft.secret = "۱۳۵"
        draft.repeat = draft.secret
        assertEquals(R.string.vault_pin_too_short, draft.validate())
    }
}
