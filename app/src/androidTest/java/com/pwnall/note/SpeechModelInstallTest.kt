package com.pwnall.note

import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream

/**
 * Модель речи из архива копируется на своё место вторым проходом — сотни мегабайт. Отменили посреди него или сразу
 * после — прежняя модель остаётся на месте. Папка у теста своя: модель, поставленную в приложении, он не трогает.
 */
class SpeechModelInstallTest {
    private val target = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(target.cacheDir, "speech-model-test")
    private val context = object : ContextWrapper(target) {
        override fun getFilesDir(): File = root
    }
    private var alive = true

    @Before fun previous() {
        root.deleteRecursively()
        root.mkdirs()
        assertEquals("прежняя", install("прежняя") { it.byteInputStream() })
    }

    @After fun erase() {
        root.deleteRecursively()
    }

    /** Модель из двух файлов с текстом [name] внутри; [weights] — чем читается второй. */
    private fun install(name: String, weights: (String) -> InputStream): String? = installSttFiles(
        context,
        listOf(
            Picked("tokens.txt", 0) { name.byteInputStream() },
            Picked("model.int8.onnx", 0) { weights(name) },
        ),
        name,
        "",
    ) { alive }

    private fun assertPreviousStays() {
        assertEquals("прежняя", File(modelDir(context), "tokens.txt").readText())
        assertEquals("прежняя", File(modelDir(context), "model.onnx").readText())
        assertFalse("недособранное осталось на диске", File(root, "stt-model.new").exists())
    }

    @Test fun cancel_in_the_middle_of_the_copy_keeps_the_previous_model() {
        assertNull(install("новая") { name -> name.byteInputStream().also { alive = false } })
        assertPreviousStays()
    }

    @Test fun cancel_after_the_last_byte_keeps_the_previous_model() {
        assertNull(
            install("новая") { name ->
                object : ByteArrayInputStream(name.toByteArray()) {
                    override fun close() {
                        alive = false
                    }
                }
            },
        )
        assertPreviousStays()
    }

    /** Файлы у пространств общие, а настройка своя: по ней одной движок получил бы веса чужого семейства. */
    @Test fun model_replaced_in_another_space_goes_by_its_own_name() {
        val prefs = Prefs(context)
        val before = prefs.sttModel to prefs.recognizer
        try {
            install("новая") { it.byteInputStream() }
            prefs.sttModel = "прежняя"
            assertEquals("новая", sttName(context, prefs))
            // Модель прежнего выпуска имени при себе не держит.
            assertTrue(File(modelDir(context), "name").delete())
            assertEquals("прежняя", sttName(context, prefs))
            prefs.sttModel = null
            assertNull(sttName(context, prefs))
            // Стёрта из другого пространства: называть больше нечего.
            prefs.sttModel = "прежняя"
            modelDir(context).deleteRecursively()
            assertNull(sttName(context, prefs))
        } finally {
            prefs.sttModel = before.first
            prefs.recognizer = before.second
        }
    }

    @Test fun finished_copy_replaces_the_previous_model() {
        assertEquals("новая", install("новая") { it.byteInputStream() })
        assertEquals("новая", File(modelDir(context), "model.onnx").readText())
    }
}
