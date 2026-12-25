package com.pwnall.note

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.Locale
import kotlin.coroutines.resume

/** Выбор «распознавать прямо на устройстве» — не служба, а особый режим системного API. */
const val ON_DEVICE = "ondevice"

/**
 * Выбор «каким движком система распознаёт по умолчанию». Это именно выбор: пока человек его
 * не сделал, диктовка молчит. Звук уходит чужому приложению, и решать, какому, должен он сам.
 */
const val SYSTEM = "system"

/**
 * Выбор «своя модель на устройстве»: слушает и разбирает сама программа движком sherpa-onnx.
 * Файлы модели выбираются отдельным полем в настройках — см. [Prefs.sttModel].
 */
const val MODEL = "model"

/** Пакет локального STT, который умеет принимать не только микрофон, но и готовый файл. */
const val FILE_STT_PACKAGE = "com.pwnall.recognizer"

/**
 * Движки распознавания, установленные на устройстве: имя службы и её название.
 * Пустой список — распознавать нечем, и диктовку показывать не стоит.
 */
fun recognizers(context: Context): List<Pair<String, String>> {
    val manager = context.packageManager
    return manager.queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0).map { found ->
        val service = found.serviceInfo
        ComponentName(service.packageName, service.name).flattenToString() to
            service.loadLabel(manager).toString()
    }
}

/** Умеет ли устройство распознавать речь, не выходя в сеть. */
fun onDeviceReady(context: Context): Boolean = when {
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
    else -> false
}

/**
 * Есть ли на устройстве тот движок, который выбран в настройках.
 *
 * Выбор хранится строкой и переживает удаление приложения-движка. Без этой проверки диктовка
 * заводилась «вхолостую»: окно писало, что ждёт слов, а слушать их было некому — [SpeechRecognizer]
 * создаётся и для несуществующей службы, а о том, что связаться с ней не вышло, сообщает
 * только ошибкой, и то не сразу.
 */
fun recognizerReady(context: Context, prefs: Prefs): Boolean = when (val choice = prefs.recognizer) {
    null, "" -> false
    MODEL -> modelInstalled(context, prefs)
    ON_DEVICE -> onDeviceReady(context)
    SYSTEM -> SpeechRecognizer.isRecognitionAvailable(context)
    else -> recognizers(context).any { it.first == choice }
}

/**
 * Слушает ли выбранный движок только на этом телефоне: своя модель или распознавание «на устройстве»
 * (системное API само не пускает сеанс в сеть). Любой другой, и отдельный распознаватель тоже, — чужое
 * приложение с доступом к сети: про него этого знать нельзя, и в защищённой заметке о нём предупреждают.
 */
fun recognizerOffline(prefs: Prefs): Boolean = prefs.recognizer == MODEL || prefs.recognizer == ON_DEVICE

/** Итог разбора готовой голосовой записи внешним STT. */
sealed interface AudioTranscription {
    data class Done(val text: String, val language: String = "") : AudioTranscription
    data class Failed(val error: Int) : AudioTranscription
    data object NoEngine : AudioTranscription
}

/**
 * Готовый файл отдаём только явно выбранному локальному STT. Обычный системный движок вправе
 * проигнорировать EXTRA_AUDIO_SOURCE и открыть микрофон, поэтому подменять им файловый движок
 * нельзя. Выбор остаётся за человеком в Настройки -> Речь.
 */
fun fileSttChosen(prefs: Prefs): Boolean =
    (prefs.recognizer == MODEL && !prefs.sttModel.isNullOrEmpty()) || fileSttComponent(prefs) != null

private fun fileSttComponent(prefs: Prefs): ComponentName? {
    val component = prefs.recognizer?.let(ComponentName::unflattenFromString) ?: return null
    return component.takeIf { it.packageName == FILE_STT_PACKAGE }
}

/**
 * Расшифровывает запись через службу STT. [open] отдаёт дескриптор записи — proxy над хранилищем,
 * открытого файла на диске нет.
 *
 * Язык намеренно не передаётся: выбранная в STT многоязычная Whisper/SenseVoice-модель сама
 * определяет его. Дескриптор держим до финального callback — SpeechRecognizer связывается со
 * службой асинхронно, и закрыть файл сразу после startListening было бы гонкой. Служба, которая так и не ответила,
 * держала бы очередь расшифровок вечно: ждём её не дольше [answerLimit] для записи длиной [durationMs].
 */
@SuppressLint("InlinedApi")
suspend fun transcribeAudio(
    context: Context,
    prefs: Prefs,
    durationMs: Long,
    open: () -> ParcelFileDescriptor,
): AudioTranscription =
    if (prefs.recognizer == MODEL) transcribeWithModel(context, prefs, open)
    else withTimeoutOrNull(answerLimit(durationMs)) { transcribeWithService(context, prefs, open) }
        ?: AudioTranscription.Failed(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)

/** Десять минут на любую запись и вдесятеро дольше её самой: медленному телефону с большой моделью хватает. */
internal fun answerLimit(durationMs: Long): Long = maxOf(10 * 60_000L, durationMs * 10)

@SuppressLint("InlinedApi")
private suspend fun transcribeWithService(
    context: Context,
    prefs: Prefs,
    open: () -> ParcelFileDescriptor,
): AudioTranscription = withContext<AudioTranscription>(Dispatchers.Main.immediate) {
    val component = fileSttComponent(prefs) ?: return@withContext AudioTranscription.NoEngine
    suspendCancellableCoroutine { continuation ->
        val main = Handler(Looper.getMainLooper())
        var recognizer: SpeechRecognizer? = null
        var descriptor: ParcelFileDescriptor? = null
        var detectedLanguage = ""
        var finished = false

        fun close(cancel: Boolean) {
            if (finished) return
            finished = true
            if (cancel) runCatching { recognizer?.cancel() }
            runCatching { recognizer?.destroy() }
            runCatching { descriptor?.close() }
            recognizer = null
            descriptor = null
        }

        fun complete(result: AudioTranscription) {
            close(cancel = false)
            if (continuation.isActive) continuation.resume(result)
        }

        val listener = object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onPartialResults(partialResults: Bundle?) = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit

            // Android 14+ вызывает этот callback, если движок поддержал запрос определения языка.
            // Метод безопасно остаётся обычным лишним методом интерфейса на старых Android.
            override fun onLanguageDetection(results: Bundle) {
                detectedLanguage = results.getString(DETECTED_LANGUAGE).orEmpty()
            }

            override fun onResults(results: Bundle?) {
                val text = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                    .orEmpty()
                val language = results?.getString(DETECTED_LANGUAGE)
                    ?: results?.getString(STT_DETECTED_LANGUAGE)
                    ?: detectedLanguage
                if (text.isEmpty()) complete(AudioTranscription.Failed(SpeechRecognizer.ERROR_NO_MATCH))
                else complete(AudioTranscription.Done(text, language))
            }

            override fun onError(error: Int) {
                complete(AudioTranscription.Failed(error))
            }
        }

        try {
            descriptor = open()
            recognizer = SpeechRecognizer.createSpeechRecognizer(context, component).also {
                it.setRecognitionListener(listener)
            }
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, descriptor)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
                // Константа появилась в API 34, но ключ — часть пересылаемого Intent и безопасен
                // на старых версиях: там служба просто его не использует.
                putExtra(ENABLE_LANGUAGE_DETECTION, true)
            }
            recognizer?.startListening(intent)
        } catch (_: Exception) {
            complete(AudioTranscription.Failed(SpeechRecognizer.ERROR_CLIENT))
        }

        continuation.invokeOnCancellation {
            main.post { close(cancel = true) }
        }
    }
}

/**
 * Расшифровка своей моделью. Запись сначала превращается в тот звук, который модель понимает
 * (моно 16 кГц), — этим занимается [decodeAudio]; ни формат записи, ни её возраст роли не
 * играют. Дескриптор отдаёт уже расшифрованный звук: временного файла нет.
 */
private suspend fun transcribeWithModel(
    context: Context,
    prefs: Prefs,
    open: () -> ParcelFileDescriptor,
): AudioTranscription = withContext(Dispatchers.Default) {
    val samples = runCatching { open() }.getOrNull()?.use { fd -> decodeAudio(fd.fileDescriptor) { isActive } }
        ?: return@withContext AudioTranscription.Failed(SpeechRecognizer.ERROR_CLIENT)
    val model = SttModel.open(context, prefs) ?: return@withContext AudioTranscription.NoEngine
    try {
        val heard = model.decode(samples) { isActive }
        if (heard.text.isEmpty()) AudioTranscription.Failed(SpeechRecognizer.ERROR_NO_MATCH)
        else AudioTranscription.Done(heard.text, heard.language)
    } finally {
        model.release()
    }
}

private const val ENABLE_LANGUAGE_DETECTION = "android.speech.extra.ENABLE_LANGUAGE_DETECTION"
private const val DETECTED_LANGUAGE = "detected_language"
private const val STT_DETECTED_LANGUAGE = "com.pwnall.recognizer.extra.DETECTED_LANGUAGE"

/**
 * Громкость от системного движка в 0..100. [android.speech.RecognitionListener.onRmsChanged]
 * отдаёт децибелы примерно от -2 (тишина) до 10 (говорят громко) — так это и задокументировано,
 * и так же ведут себя движки на практике. Свою модель считает [loudness]: там на входе сам звук.
 */
internal fun rmsToLevel(rmsdB: Float): Int =
    ((rmsdB - QUIET_RMS_DB) / (LOUD_RMS_DB - QUIET_RMS_DB) * 100).toInt().coerceIn(0, 100)

private const val QUIET_RMS_DB = -2f
private const val LOUD_RMS_DB = 10f

/**
 * Диктовка через внешний движок распознавания. Своей модели приложение не везёт: какой движок
 * слушает — выбирает человек в настройках, из установленных на устройстве.
 *
 * Движок останавливается на паузе в речи, поэтому после каждого куска мы запускаем его заново:
 * человек диктует заметку, а не одну фразу. Разобранное не копится, а уходит в заметку сразу,
 * куском за куском — см. [begin].
 *
 * Весь системный API распознавания требует главного потока — отсюда и жизнь в состоянии Compose.
 */
class Dictation(private val context: Context, private val prefs: Prefs) {
    /** Кусок, который движок ещё уточняет: в заметку не пишем, пока он не устоялся. */
    var partial by mutableStateOf("")
        private set

    /**
     * Громкость прямо сейчас, 0..100. По ней пляшет полоска диктовки: человек молчит — ровно,
     * заговорил — палки скачут. Ни на распознавание, ни на текст она не влияет.
     */
    var level by mutableIntStateOf(0)
        private set

    var listening by mutableStateOf(false)
        private set

    /**
     * Движок отозвался и действительно слушает. Пока его нет, «Слушаю» — обещание, а не факт:
     * связь со службой распознавания устанавливается не мгновенно, а иногда и вовсе никогда.
     */
    var hearing by mutableStateOf(false)
        private set

    /** Код ошибки движка, если он сорвался не по нашей воле. null — всё в порядке. */
    var failed by mutableStateOf<Int?>(null)
        private set

    /**
     * Диктовка остановлена, но текст ещё не весь. Своя модель дочитывает последнюю фразу уже
     * после остановки, а непотоковая — разбирает всё надиктованное только там; и системный движок
     * отвечает на остановку последней фразой. Пока это true, [text] читать рано.
     */
    var finishing by mutableStateOf(false)
        private set

    /** Жив ли поток своей модели. По нему и только по нему ставится [finishing]. */
    private var working = false

    /** Заход своей модели: поток прежнего захода ни слушать, ни отмечаться за нынешний не должен. */
    @Volatile private var run: Any? = null

    /** Системный движок слушает и своего ответа — фразы или ошибки — ещё не дал. */
    private var awaited = false

    /** Ответ пришёл — или ждать его больше незачем. */
    private val answered = Runnable {
        awaited = false
        if (!working) finishing = false
    }

    /** Куда уходит разобранный кусок. Ставится в [begin] — до него писать некуда. */
    private var onHeard: (String) -> Unit = {}

    private var engine: SpeechRecognizer? = null

    private val main = Handler(Looper.getMainLooper())

    /** Сбои подряд, между которыми не было ни слова. По ним и только по ним сдаёмся. */
    private var stumbles = 0

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            hearing = true
        }

        override fun onBeginningOfSpeech() = Unit
        override fun onRmsChanged(rmsdB: Float) { level = rmsToLevel(rmsdB) }
        override fun onBufferReceived(buffer: ByteArray?) = Unit

        // Между сеансами движок молчит и о громкости тоже: полоску роняем сами, иначе она
        // застыла бы на последнем сказанном слове и врала бы, что человек ещё говорит.
        override fun onEndOfSpeech() { level = 0 }
        override fun onEvent(eventType: Int, params: Bundle?) = Unit

        override fun onPartialResults(partialResults: Bundle?) {
            partial = first(partialResults).orEmpty()
            if (partial.isNotBlank()) stumbles = 0
        }

        override fun onResults(results: Bundle?) {
            add(first(results))
            partial = ""
            stumbles = 0
            answered.run()
            // Движок замолчал на паузе — для диктовки это не конец, а запятая.
            again(GAP_MS)
        }

        override fun onError(error: Int) {
            partial = ""
            level = 0
            answered.run()
            when {
                !listening -> Unit
                // Отказ по существу: ни разрешения, ни языка перезапуск не добудет.
                error in FATAL -> {
                    failed = error
                    listening = false
                    hearing = false
                }
                // Тишина и «ничего не разобрал» — обычное дело посреди диктовки: человек
                // думает, а не заканчивает. Такое не считаем сбоем вообще.
                error == SpeechRecognizer.ERROR_NO_MATCH ||
                    error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> again(GAP_MS)
                // Остальное — обычно «движок ещё занят прошлым сеансом»: ждём и пробуем снова.
                else -> {
                    stumbles++
                    if (stumbles > STUMBLES) {
                        failed = error
                        listening = false
                        hearing = false
                    } else {
                        again(RETRY_MS)
                    }
                }
            }
        }
    }

    private fun first(results: Bundle?): String? =
        results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()

    private fun add(heard: String?) {
        val piece = heard?.trim().orEmpty()
        if (piece.isEmpty()) return
        onHeard(piece)
    }

    /** Выбран ли движок. Пока не выбран, диктовку начинать не с чем — и не нужно. */
    val chosen: Boolean get() = !prefs.recognizer.isNullOrEmpty()

    /** Стоит ли выбранный движок на устройстве. Выбор мог остаться от удалённого приложения. */
    val ready: Boolean get() = recognizerReady(context, prefs)

    /**
     * Начинает диктовку. [heard] зовётся на главном потоке на каждый законченный кусок речи —
     * туда, куда человек попросил писать. false — распознавать нечем, звать было некому.
     */
    fun begin(heard: (String) -> Unit = {}): Boolean {
        // release, а не stop: stop только обрывает сеанс, а движок остаётся жить. Второй заход
        // в диктовку перезаписывал бы поле новым распознавателем, и прежний — вместе с его
        // подключением к чужой службе — оставался висеть до конца жизни экрана.
        release()
        onHeard = heard
        partial = ""
        level = 0
        failed = null
        if (!ready) return false
        if (prefs.recognizer == MODEL) return beginWithModel()
        engine = open() ?: return false
        engine?.setRecognitionListener(listener)
        stumbles = 0
        listening = true
        start()
        return true
    }

    /**
     * Диктовка своей моделью. Веса загружаются секунды, поэтому «слушаю» зажигается не сразу,
     * а когда микрофон открыт по-настоящему. Поток закрывается сам, увидев снятый флаг
     * [listening], — держать его в поле незачем.
     */
    private fun beginWithModel(): Boolean {
        val mine = Any()
        run = mine
        listening = true
        working = true
        finishing = false
        Thread {
            val worked = dictateWithModel(
                context,
                prefs,
                listening = { listening && run === mine },
                onReady = { main.post { hearing = true } },
                onPartial = { piece -> main.post { partial = piece } },
                onPhrase = { piece -> main.post { add(piece) } },
                onLevel = { loud -> main.post { level = loud } },
            )
            // Последним сообщением в очереди: разобранный текст уже разложен по предыдущим,
            // и тот, кто ждал конца, увидит его целиком.
            main.post {
                if (run !== mine) return@post
                if (!worked && listening) failed = SpeechRecognizer.ERROR_CLIENT
                listening = false
                hearing = false
                working = false
                finishing = false
                level = 0
            }
        }.start()
        return true
    }

    private fun open(): SpeechRecognizer? {
        val choice = prefs.recognizer
        return runCatching {
            when {
                choice.isNullOrEmpty() -> null
                choice == ON_DEVICE && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
                    SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
                choice == SYSTEM && SpeechRecognizer.isRecognitionAvailable(context) ->
                    SpeechRecognizer.createSpeechRecognizer(context)
                choice == SYSTEM -> null
                else -> ComponentName.unflattenFromString(choice)
                    ?.let { SpeechRecognizer.createSpeechRecognizer(context, it) }
            }
        }.getOrNull()
    }

    /** Следующий сеанс. Пауза перед ним нужна: сразу после ответа движок ещё занят собой. */
    private fun again(delay: Long) {
        main.postDelayed({ if (listening) start() }, delay)
    }

    private fun start() {
        val language = prefs.dictationLanguage ?: Locale.getDefault().toLanguageTag()
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            // Просим движок не закругляться на первой же паузе: чем длиннее сеанс, тем реже
            // перезапуск, а на перезапуске микрофон не слушает и слово можно потерять.
            // Просьба необязательная — движки её выполняют по-разному, отсюда и перезапуск.
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, SESSION_MS)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, SILENCE_MS)
            putExtra(
                RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS,
                SILENCE_MS,
            )
            // Просьба, а не гарантия: движок вправе её не выполнить. Твёрдо офлайн — только
            // выбор «на устройстве», там системное API само не пускает сеанс в сеть.
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        }
        awaited = runCatching { engine?.startListening(intent) }.isSuccess
    }

    /** Останавливает диктовку и оставляет разобранное в [text]. Сама она не останавливается. */
    fun stop() {
        listening = false
        hearing = false
        partial = ""
        level = 0
        // Свою модель останавливает сам снятый флаг. Очередь главного потока при этом не трогаем:
        // в ней лежит уже разобранный текст, и стереть её значило бы потерять последнюю фразу.
        // По движку, а не по настройке: её могло сменить другое окно, и микрофон чужого движка остался бы открыт.
        if (engine == null) {
            finishing = working
            return
        }
        // Уже останавливали: последней фразы ещё ждут.
        if (finishing) return
        main.removeCallbacksAndMessages(null)
        runCatching { engine?.stopListening() }
        if (awaited) {
            finishing = true
            main.postDelayed(answered, LAST_MS)
        }
    }

    fun release() {
        stop()
        // Экран закрывается — писать больше некуда. Своя модель ещё может дочитывать фразу в
        // своём потоке, и её хвост ушёл бы в заметку, которую уже закрыли и сохранили.
        onHeard = {}
        run = null
        working = false
        runCatching { engine?.destroy() }
        engine = null
        main.removeCallbacks(answered)
        answered.run()
    }

    private companion object {
        /** Пауза перед следующим сеансом после удачного куска. */
        const val GAP_MS = 150L

        /** То же после сбоя: движку нужно больше времени, чтобы отпустить микрофон. */
        const val RETRY_MS = 600L

        /** Сколько ждать последней фразы после остановки: движок вправе и не ответить. */
        const val LAST_MS = 4_000L

        /** Сколько сбоев подряд терпим, прежде чем признать, что движок не работает. */
        const val STUMBLES = 5

        /** Просьба к движку держать сеанс подольше и не обрывать его на паузе. */
        const val SESSION_MS = 60_000L
        const val SILENCE_MS = 4_000L

        /**
         * Перезапуск такого не лечит: нет разрешения или нет запрошенного языка.
         * Коды языков появились в Android 12, но это обычные константы — компилятор
         * подставляет числа, и на старых версиях такой код просто никогда не придёт.
         */
        @SuppressLint("InlinedApi")
        val FATAL = setOf(
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS,
            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
            SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE,
        )
    }
}
