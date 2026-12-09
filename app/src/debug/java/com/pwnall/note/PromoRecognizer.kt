package com.pwnall.note

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionService
import android.speech.SpeechRecognizer
import kotlin.math.sin
import kotlin.random.Random

/**
 * Поддельный движок распознавания для витринных снимков: микрофон он не открывает вовсе.
 * Пока [ready] снят — «подключается»; поставили — «слышит»: палки пляшут, а в заметку один
 * раз ложится заранее написанный [text].
 *
 * В манифесте он выключен, чтобы не попадаться в списке движков отладочной сборки;
 * включает его только PromoScreenshots.
 */
class PromoRecognizer : RecognitionService() {
    companion object {
        @Volatile var ready = false
        @Volatile var text = ""
    }

    private val main = Handler(Looper.getMainLooper())
    private var callback: Callback? = null
    private var ticks = 0

    override fun onStartListening(intent: Intent?, listener: Callback) {
        callback = listener
        ticks = 0
        main.post(::tick)
    }

    private fun tick() {
        val listener = callback ?: return
        if (!ready) return run { main.postDelayed(::tick, 100) }
        if (ticks == 0) listener.readyForSpeech(Bundle())
        ticks++
        // Речь, а не шум: огибающая слогов плюс немного случайности, в дБ под rmsToLevel.
        listener.rmsChanged((sin(ticks * 0.9) * 4 + 4 + Random.nextDouble(-1.5, 2.5)).toFloat())
        val said = text
        if (ticks == 15 && said.isNotEmpty()) {
            text = ""
            callback = null
            listener.results(Bundle().apply {
                putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(said))
            })
            return
        }
        main.postDelayed(::tick, 60)
    }

    override fun onStopListening(listener: Callback) = stop()
    override fun onCancel(listener: Callback) = stop()

    private fun stop() {
        callback = null
        main.removeCallbacksAndMessages(null)
    }
}
