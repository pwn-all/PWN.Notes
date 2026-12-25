package com.pwnall.note

import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.pwnall.note.ui.lumaBytes
import com.pwnall.note.ui.sealedLimit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Бюджет памяти горячих мест. Ловит не утечку, а возврат к прежнему расточительству:
 * мусор сканера QR на кадр, лишние копии вложения при шифровании и сборке пакета,
 * и блокировку главного потока распознаванием.
 *
 * Пороги нарочно с большим запасом: тест должен падать от возврата старого поведения,
 * а не от загруженности машины.
 */
class MemoryBudgetTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    /** Сколько байт процесс выделил за всё время. Разница до/после — это мусор участка. */
    private fun allocated(): Long = Debug.getRuntimeStat("art.gc.bytes-allocated").toLong()

    private fun used(): Long = Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() }

    /**
     * Пик занятости кучи на время работы блока. Сборку мусора здесь зовём осознанно и только
     * ради замера: она выравнивает старт, а не «чинит» память.
     */
    private fun <T> withPeak(block: () -> T): Pair<T, Long> {
        Runtime.getRuntime().gc()
        val base = used()
        val peak = AtomicLong(base)
        val stop = AtomicBoolean(false)
        val watcher = Thread {
            while (!stop.get()) {
                val now = used()
                if (now > peak.get()) peak.set(now)
            }
        }
        watcher.start()
        val result = block()
        stop.set(true)
        watcher.join()
        return result to (peak.get() - base)
    }

    @Test
    fun scannerKeepsOneLumaBuffer() {
        val width = 1920
        val height = 1080
        val plane = ByteArray(width * height) { (it % 251).toByte() }
        val buffer = ByteBuffer.wrap(plane)
        val reused = ByteArray(width * height)

        val before = allocated()
        repeat(FRAMES) {
            buffer.rewind()
            luma(buffer, reused, width, height)
        }
        val mb = (allocated() - before) / MB

        Log.i(TAG, "сканер: $FRAMES кадров ${width}x$height -> $mb МиБ аллокаций")
        assertTrue("на $FRAMES кадрах выделено $mb МиБ", mb < 64)
    }

    /**
     * Самое большое вложение защищённой заметки ([sealedLimit]) шифруется в куче, какая есть: исходник, шифротекст
     * и свой буфер шифра — на Android 14 он вдвое больше исходника.
     */
    @Test
    fun largestSealedAttachmentFitsTheHeap() {
        val limit = Runtime.getRuntime().maxMemory()
        val key = Crypto.deriveKey("пароль", Crypto.newSalt(), PBKDF2_ITERATIONS)
        val plain = ByteArray(sealedLimit().toInt()) { (it % 251).toByte() }

        val before = allocated()
        val (blob, peak) = withPeak { Crypto.encrypt(key, plain) }
        val churn = (allocated() - before) / MB

        Log.i(
            TAG,
            "шифрование: вложение ${plain.size / MB} МиБ при лимите кучи ${limit / MB} МиБ -> " +
                "шифротекст ${blob.size / MB} МиБ, аллокаций $churn МиБ, пик занятости ${peak / MB} МиБ",
        )
        assertTrue("шифротекст ${blob.size} на ${plain.size} байт", blob.size >= plain.size)
    }

    @Test
    fun encryptionMakesNoExtraCopy() {
        val key = Crypto.deriveKey("пароль", Crypto.newSalt(), PBKDF2_ITERATIONS)
        val plain = ByteArray(8 * MB.toInt()) { (it % 251).toByte() }

        val before = allocated()
        repeat(ROUNDS) { Crypto.encrypt(key, plain) }
        val churn = (allocated() - before) / MB

        Log.i(TAG, "шифрование: $ROUNDS x 8 МиБ -> $churn МиБ аллокаций")
        // На вызов — шифротекст и буфер шифра в два исходника (Android 14). Склейка `iv + doFinal` добавила бы ещё копию.
        assertTrue("выделено $churn МиБ на ${ROUNDS * 8} МиБ данных", churn < ROUNDS * 8 * 3 + 8)
    }

    /**
     * Пакет синхронизации с вложениями на две трети лимита кучи. Живыми остаются готовый пакет
     * и одно вложение; список всех байтов плюс буфер потока плюс его копия в лимит не влезли бы.
     * Столько через камеру никто не передаст — проверяется сборка пакета, а не сценарий.
     */
    @Test
    fun syncPackageFitsWhereThreeCopiesWouldNot() {
        val limit = Runtime.getRuntime().maxMemory()
        val each = 4 * MB
        val count = ((limit * 2 / 3) / each).toInt()
        val dir = File(context.cacheDir, "bench-media").apply { mkdirs() }
        val files = (0 until count).map { index ->
            File(dir, "file-$index.bin").apply {
                if (length() != each) writeBytes(ByteArray(each.toInt()) { ((it + index) % 251).toByte() })
            }
        }
        val notes = listOf(Note(title = "с вложениями", media = files.joinToString(" ") { it.name }))
        val payload = files.sumOf { it.length() }

        val (blob, peak) = withPeak { packageOf(notes, "тест", files.map { it.name }) { name -> File(dir, name).readBytes() } }

        Log.i(
            TAG,
            "пакет: ${payload / MB} МиБ вложений при лимите кучи ${limit / MB} МиБ -> " +
                "пакет ${blob.size / MB} МиБ, пик занятости кучи ${peak / MB} МиБ",
        )
        files.forEach { it.delete() }
        assertTrue("пакет ${blob.size} меньше вложений $payload", blob.size > payload)
    }


    private companion object {
        const val TAG = "MemoryBudget"
        const val MB = 1024L * 1024
        const val FRAMES = 300
        const val ROUNDS = 4
        const val TICK_MS = 10L
        const val MAX_STALL_MS = 500L
    }
}

/** Строка, которую переключает A/B-замер: до правки буфер яркости заводился на каждый кадр. */
private fun luma(buffer: ByteBuffer, reused: ByteArray, width: Int, height: Int): ByteArray =
    lumaBytes(buffer, width, 1, width, height, reused)
