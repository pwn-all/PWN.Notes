package com.pwnall.note

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.pwnall.note.ui.AudioRecorderBar
import com.pwnall.note.ui.NotesTheme
import com.pwnall.note.ui.readMedia
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Запись с микрофона ([AudioRecorderBar]) доходит до хранилища и декодируется. С 4.0 по 4.0.3 медиасервер получал
 * дескриптор appfuse, писать в который SELinux ему не даёт: полоса закрывалась сразу, записи не было ни на одном телефоне.
 * Записанное пропадает только по крестику и после вопроса; уход с полосы его сохраняет.
 *
 * Часы Compose крутятся вручную: цикл уровня в полосе бесконечный, и сам по себе он «занятым» её не отпустит.
 */
@RunWith(AndroidJUnit4::class)
class AudioRecorderTest {
    @get:Rule val compose = createComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private lateinit var vm: NotesVm

    private val done = AtomicReference<Block>()
    private val cancelled = AtomicBoolean(false)
    private var shown by mutableStateOf(true)
    private var stop by mutableStateOf(false)
    private val stuck = AtomicBoolean(false)

    @Before fun start() {
        assumeTrue("микрофона нет", context.packageManager.hasSystemFeature(PackageManager.FEATURE_MICROPHONE))
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.RECORD_AUDIO)
        vm = NotesVm(ApplicationProvider.getApplicationContext<Application>())
        runBlocking { vm.startup.join() }
        compose.mainClock.autoAdvance = false
        compose.setContent {
            NotesTheme {
                if (shown) AudioRecorderBar(vm, null, stop, { done.set(it) }, { stuck.set(true) }) { cancelled.set(true) }
            }
        }
        pump(1_500) { cancelled.get() }
        assertFalse("полоса закрылась сама — запись не началась", cancelled.get())
    }

    /** Реальное время для медиасервера и кадры для полосы — пока не выйдет [ms] или не сработает [until]. */
    private fun pump(ms: Long, until: () -> Boolean = { false }) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end && !until()) {
            compose.mainClock.advanceTimeBy(50)
            Thread.sleep(50)
        }
    }

    /** Запись легла в хранилище целиком и декодируется; потом стирается. */
    private fun assertSaved() {
        pump(10_000) { done.get() != null || cancelled.get() }
        val block = done.get()
        assertNotNull("запись не сохранилась", block)
        try {
            assertEquals(BlockType.AUDIO, block.type)
            assertTrue(block.sizeBytes > 0)
            val bytes = readMedia(context, block.file, null)
            assertEquals(block.sizeBytes, bytes?.size?.toLong())
            ProxyFd.read(context, BytesSource(bytes!!)).use { fd ->
                assertNotNull("записанное не декодируется", decodeAudio(fd.fileDescriptor))
            }
        } finally {
            Vault.current?.deleteAttachments(listOf(block.file))
        }
    }

    @Test fun recording_reaches_the_vault_and_decodes() {
        compose.onNodeWithContentDescription(context.getString(R.string.save)).performClick()
        assertSaved()
    }

    @Test fun leaving_mid_recording_saves_it() {
        shown = false
        assertSaved()
    }

    /** Редактор останавливает запись сам: меняется ключ заметки, или она уходит в корзину. */
    @Test fun stopping_by_request_saves_it() {
        stop = true
        assertSaved()
    }

    /** Место на телефоне кончилось: запись остаётся на полосе, и «Сохранить» забирает её, когда место нашлось. */
    @Test fun full_storage_keeps_the_recording_until_there_is_room() {
        val vault = Vault.current!!
        val room = vault.space.diskRoom
        val filler = mutableListOf<String>()
        try {
            vault.space.diskRoom = { 0 }
            var size = 1 shl 20
            while (size >= 4096) {
                val name = "filler-${filler.size}.bin"
                runCatching { vault.putAttachment(name, size.toLong(), ByteArray(size).inputStream()) }
                    .onSuccess { filler += name }
                    .onFailure { size /= 2 }
            }
            stop = true
            pump(10_000) { stuck.get() || done.get() != null || cancelled.get() }
            assertTrue("запись не осталась на полосе", stuck.get())
            assertFalse(cancelled.get())

            vault.space.diskRoom = room
            compose.onNodeWithContentDescription(context.getString(R.string.save)).performClick()
            assertSaved()
        } finally {
            vault.space.diskRoom = room
            vault.deleteAttachments(filler)
        }
    }

    @Test fun cross_asks_before_throwing_the_recording_away() {
        compose.onNodeWithContentDescription(context.getString(R.string.cancel)).performClick()
        pump(500)
        assertFalse("крестик выбросил запись без вопроса", cancelled.get())
        compose.onNodeWithText(context.getString(R.string.delete)).performClick()
        pump(2_000) { cancelled.get() }
        assertTrue(cancelled.get())
        assertNull(done.get())
    }
}
