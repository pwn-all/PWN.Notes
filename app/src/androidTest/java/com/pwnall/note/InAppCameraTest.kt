package com.pwnall.note

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.FileObserver
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.exifinterface.media.ExifInterface
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.pwnall.note.ui.InAppCamera
import com.pwnall.note.ui.NotesTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.util.Collections
import java.util.concurrent.atomic.AtomicReference

/**
 * Своя камера защищённой заметки ([InAppCamera]): кадр из памяти CameraX уходит прямо в зашифрованный временный файл.
 * Ни открытой копии, ни временного файла в кэше — того, что путь «в поток» у CameraX пишет ради правки EXIF и потом
 * стирает. Поворот — в EXIF. Камеры нет или она не поднялась — тест пропускается.
 */
@RunWith(AndroidJUnit4::class)
class InAppCameraTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private var scenario: ActivityScenario<ComponentActivity>? = null

    @After fun cleanup() {
        scenario?.close()
    }

    @Test fun shot_goes_straight_into_the_encrypted_file() {
        assumeTrue("камеры нет", context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY))
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.CAMERA)
        val target = EphemeralFile(context)
        // Временный файл CameraX стирает сразу после копии: после съёмки его уже не найти, видно только появление.
        val created = Collections.synchronizedList(mutableListOf<String>())
        val observer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            object : FileObserver(context.cacheDir, CREATE or MOVED_TO) {
                override fun onEvent(event: Int, path: String?) {
                    // Служебные события (снятие наблюдения и прочие) приходят и без пути, и мимо маски.
                    if (path != null && (event and (CREATE or MOVED_TO)) != 0) created += path
                }
            }
        } else {
            null
        }
        val saved = AtomicReference<Boolean?>(null)
        try {
            scenario = ActivityScenario.launch(ComponentActivity::class.java).also {
                it.onActivity { activity -> activity.setContent { NotesTheme { InAppCamera(target) { ok -> saved.set(ok) } } } }
            }
            val shutter = hasContentDescription(context.getString(R.string.take_photo)) and isEnabled()
            val ready = runCatching {
                compose.waitUntil(20_000) { compose.onAllNodes(shutter).fetchSemanticsNodes().isNotEmpty() }
            }.isSuccess
            assumeTrue("камера не поднялась", ready)
            observer?.startWatching()
            compose.onNode(shutter).performClick()
            compose.waitUntil(20_000) { saved.get() != null }
            observer?.stopWatching()
            assertEquals(true, saved.get())

            val jpeg = target.inputStream().use { it.readBytes() }
            assertTrue("не JPEG", jpeg.size > 1_000 && jpeg[0] == 0xFF.toByte() && jpeg[1] == 0xD8.toByte())
            val orientation = ExifInterface(ByteArrayInputStream(jpeg)).getAttributeInt(ExifInterface.TAG_ORIENTATION, 0)
            assertTrue("поворота нет в EXIF: $orientation", orientation in setOf(1, 3, 6, 8))
            // Ни одного нового файла в кэше мимо зашифрованной папки — и нигде в нём открытых байтов кадра.
            assertEquals(emptyList<String>(), created.filter { it != "ephemeral" })
            val needle = String(jpeg.copyOfRange(jpeg.size / 2, jpeg.size / 2 + 64), Charsets.ISO_8859_1)
            val leaked = context.cacheDir.walkTopDown().filter { it.isFile }.any { file ->
                runCatching { String(file.readBytes(), Charsets.ISO_8859_1).contains(needle) }.getOrDefault(false)
            }
            assertFalse("открытые байты кадра лежат в кэше", leaked)
        } finally {
            observer?.stopWatching()
            target.close()
        }
    }
}
