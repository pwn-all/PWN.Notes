package com.pwnall.note

import android.speech.tts.TextToSpeech
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertFalse
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Подбор голоса под язык куска. Заметка на нескольких языках должна читаться каждым своим
 * голосом, а не одним на всё: раньше язык брался из системной локали один раз на всю заметку.
 */
class TtsVoiceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun everyLanguageGetsItsOwnLocalVoice() {
        val speaker = onMain { Speaker(instrumentation.targetContext) }
        assumeTrue("движка синтеза нет", waitReady(speaker))

        val voices = listOf("ru", "en", "zh").associateWith { onMain { speaker.voiceFor(it) } }
        voices.forEach { (language, voice) -> Log.i(TAG, "$language -> ${voice?.name}") }

        // Голоса движок скачивает по требованию, и какие из них лежат на устройстве — дело
        // его владельца, а не приложения. Раньше тест требовал голос на каждый из трёх языков
        // и на голом устройстве падал из-за неустановленного русского, хотя приложение вело
        // себя ровно как задумано: язык без голоса оно пропускает и говорит об этом.
        // Проверяем то, за что отвечаем: каким голосом читается язык, для которого голос есть.
        val installed = voices.filterValues { it != null }.mapValues { it.value!! }
        assumeTrue("голоса не установлены", installed.isNotEmpty())

        installed.forEach { (language, voice) ->
            // Синтез должен остаться локальным: сетевой голос увёз бы текст заметки на сервер.
            assertFalse("голос $language просит сеть", voice.isNetworkConnectionRequired)
            // Движок перечисляет и не скачанные голоса: на таком реплика срывается ошибкой,
            // и раньше вместе с ней обрывалось чтение всей заметки.
            assertFalse(
                "голос $language не установлен",
                TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED in voice.features.orEmpty(),
            )
        }
        // Разные языки — разные голоса, но спросить об этом можно, только если нашлись оба.
        val ru = installed["ru"]
        val en = installed["en"]
        if (ru != null && en != null) {
            assertNotEquals("русский и английский читает один голос", ru, en)
        }
        onMain { speaker.release() }
    }

    private fun waitReady(speaker: Speaker): Boolean {
        repeat(60) {
            if (onMain { speaker.state } == VoiceState.READY) return true
            if (onMain { speaker.state } == VoiceState.NO_ENGINE) return false
            Thread.sleep(500)
        }
        return false
    }

    /** Speaker живёт состоянием Compose и заводится на главном потоке — как в приложении. */
    private fun <T> onMain(block: () -> T): T {
        var result: T? = null
        instrumentation.runOnMainSync { result = block() }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    private companion object {
        const val TAG = "TtsVoices"
    }
}
