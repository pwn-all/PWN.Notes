package com.pwnall.note

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnySibling
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.pwnall.note.ui.EditorScreen
import com.pwnall.note.ui.NotesTheme
import com.pwnall.note.ui.readMedia
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import javax.crypto.SecretKey

/**
 * Запись звука, которую застали смена защиты заметки или корзина: она останавливается, ложится в заметку и едет дальше
 * вместе с ней. Второй копии у неё нет: законченная под ключом, которого у заметки уже нет, она пропадала.
 *
 * Часы Compose крутятся вручную — как в [AudioRecorderTest].
 */
@RunWith(AndroidJUnit4::class)
class EditorRecordingTest {
    @get:Rule val compose = createComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val db = Vault.db()

    private var key by mutableStateOf<SecretKey?>(null)
    private var closed by mutableStateOf(false)

    /** Новый ключ до экрана не доходит: так бывает в фоне, где перерисовки, которая его принесёт, нет. */
    private var redrawn = true
    private var rekeyed: SecretKey? = null
    private lateinit var prefs: Prefs
    private var engine: Pair<String?, String?> = null to null

    private fun text(id: Int) = context.getString(id)

    @Before fun record() {
        assumeTrue("микрофона нет", context.packageManager.hasSystemFeature(PackageManager.FEATURE_MICROPHONE))
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.RECORD_AUDIO)
        val vm = NotesVm(ApplicationProvider.getApplicationContext<Application>())
        prefs = vm.prefs
        engine = prefs.recognizer to prefs.sttModel
        runBlocking {
            vm.startup.join()
            db.notes().put(Note(id = "n", title = "Встреча", body = listOf(Block(html = "о чём говорили")).encode()))
        }
        compose.mainClock.autoAdvance = false
        compose.setContent {
            NotesTheme { if (!closed) EditorScreen(vm, "n", key, onSettings = {}, onRekey = ::follow) { closed = true } }
        }
        tap(hasContentDescription(text(R.string.add_audio)))
        pump(1_500)
        compose.onNodeWithText(text(R.string.recording)).assertExists("запись не началась")
    }

    @After fun erase() {
        // Экран дописывает своё, уходя: стирать — после него.
        closed = true
        pump(1_000)
        prefs.recognizer = engine.first
        prefs.sttModel = engine.second
        runBlocking { db.clearAllTables() }
        Vault.current!!.run { deleteAttachments(attachmentNames()) }
    }

    /** Реальное время для медиасервера и кадры для экрана — пока не выйдет [ms] или не сработает [until]. */
    private fun pump(ms: Long, until: () -> Boolean = { false }) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end && !until()) {
            compose.mainClock.advanceTimeBy(50)
            Thread.sleep(50)
        }
    }

    /** Нажатие действием, а не касанием: кнопка бывает за краем ряда инструментов. */
    private fun tap(what: SemanticsMatcher) {
        val button = what and hasClickAction()
        pump(10_000) { compose.onAllNodes(button).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(button).performSemanticsAction(SemanticsActions.OnClick)
        pump(800)
    }

    private fun follow(fresh: SecretKey?) {
        rekeyed = fresh
        if (redrawn) key = fresh
    }

    /** Ставит на заметку пароль: идущая запись перед этим останавливается сама. */
    private fun protect() {
        tap(hasContentDescription(text(R.string.menu)))
        tap(hasText(text(R.string.protect_note)))
        listOf(R.string.password, R.string.confirm_password).forEach {
            compose.onNodeWithText(text(it)).performTextInput("12345678")
            pump(300)
        }
        tap(hasText(text(R.string.protect_action)))
        pump(30_000) { rekeyed != null }
        assertNotNull("защита не поставилась", rekeyed)
    }

    /** Запись лежит в заметке под её ключом и декодируется. */
    private fun assertRecorded(note: Note) {
        val body = key?.let { Crypto.decrypt(it, note.body.unb64())!!.decodeToString() } ?: note.body
        val sound = decodeBlocks(body).singleOrNull { it.type == BlockType.AUDIO }
        assertNotNull("записи в заметке нет", sound)
        val bytes = readMedia(context, sound!!.file, key)
        assertNotNull("запись не открывается ключом заметки", bytes)
        ProxyFd.read(context, BytesSource(bytes!!, Vault.current!!)).use { fd ->
            assertNotNull("записанное не декодируется", decodeAudio(fd.fileDescriptor))
        }
    }

    @Test fun protecting_the_note_mid_recording_keeps_the_recording() {
        protect()

        val note = runBlocking { db.notes().byId("n")!! }
        assertTrue(note.encrypted)
        assertRecorded(note)
    }

    @Test fun text_saved_before_the_redraw_goes_under_the_new_key() {
        redrawn = false
        protect()
        val stored = { runBlocking { db.notes().byId("n")!! } }
        val before = stored().updatedAt
        compose.onNodeWithText("Встреча").performTextInput("в пять ")
        pump(10_000) { stored().updatedAt != before }

        val note = stored()
        assertTrue("правка не сохранилась", note.updatedAt != before)
        assertEquals("", note.plain)
        assertNotNull("текст лёг мимо нового ключа", runCatching { Crypto.decrypt(rekeyed!!, note.body.unb64()) }.getOrNull())
    }

    @Test fun recording_is_transcribed_from_its_present_file_with_the_present_key() {
        redrawn = false
        protect()
        // Модели с таким именем нет: дойти до «поставьте движок» можно, только прочитав запись.
        prefs.recognizer = MODEL
        prefs.sttModel = "нет такой"
        tap(hasContentDescription(text(R.string.menu)) and hasAnySibling(hasContentDescription(text(R.string.play))))
        tap(hasText(text(R.string.transcribe)))
        val engineNeeded = compose.onAllNodes(hasText(text(R.string.file_recognizer_needed_msg)))
        pump(20_000) { engineNeeded.fetchSemanticsNodes().isNotEmpty() }

        assertTrue("запись не прочиталась", engineNeeded.fetchSemanticsNodes().isNotEmpty())
    }

    @Test fun recording_goes_to_the_trash_with_the_note() {
        tap(hasContentDescription(text(R.string.menu)))
        tap(hasText(text(R.string.delete)))
        tap(hasText(text(R.string.delete)))
        val trashed = { runBlocking { db.notes().byId("n") }?.takeIf { it.deletedAt > 0 } }
        pump(10_000) { trashed() != null }

        assertNotNull("заметка не ушла в корзину", trashed())
        assertRecorded(trashed()!!)
    }
}
