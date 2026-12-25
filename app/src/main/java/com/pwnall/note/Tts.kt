package com.pwnall.note

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.Locale

/** Готовность чтения вслух. Движок системный, свой синтез приложение не везёт. */
enum class VoiceState { LOADING, READY, NO_ENGINE, NO_VOICE }

/** Кусок текста и язык, которым его читать. */
internal data class Spoken(val text: String, val language: String)

/** Письменности без своего языка: цифры, знаки, пробелы. Они прилипают к соседнему куску. */
private val NEUTRAL = setOf(
    Character.UnicodeScript.COMMON,
    Character.UnicodeScript.INHERITED,
    Character.UnicodeScript.UNKNOWN,
)

/**
 * Язык по письменности. Точнее по одним буквам не скажешь: кириллица бывает русской и
 * украинской, латиница — какой угодно. Спорные случаи разрешает язык интерфейса.
 */
private val BY_SCRIPT = mapOf(
    Character.UnicodeScript.CYRILLIC to "ru",
    Character.UnicodeScript.LATIN to "en",
    Character.UnicodeScript.HAN to "zh",
    Character.UnicodeScript.HANGUL to "ko",
    Character.UnicodeScript.HIRAGANA to "ja",
    Character.UnicodeScript.KATAKANA to "ja",
    Character.UnicodeScript.ARABIC to "ar",
    Character.UnicodeScript.HEBREW to "he",
    Character.UnicodeScript.GREEK to "el",
    Character.UnicodeScript.DEVANAGARI to "hi",
    Character.UnicodeScript.BENGALI to "bn",
    Character.UnicodeScript.TAMIL to "ta",
    Character.UnicodeScript.TELUGU to "te",
    Character.UnicodeScript.THAI to "th",
)

/** Меньше трёх букв — не повод менять голос: «ОК» посреди русской фразы не английский. */
private const val MIN_LETTERS = 3

/** Письменность строки: первая буква, у которой она вообще определена. */
private fun scriptOf(text: String): Character.UnicodeScript? = text.firstOrNull { char ->
    char.isLetter() && Character.UnicodeScript.of(char.code) !in NEUTRAL
}?.let { Character.UnicodeScript.of(it.code) }

/**
 * Режет текст на куски по письменности и подбирает каждому язык.
 *
 * Цифры, знаки и пробелы своей письменности не имеют и прилипают к текущему куску — иначе
 * «123» посреди русской фразы уводил бы чтение в чужой голос. Короткие вкрапления
 * приклеиваются к соседям: ради одного слова голос менять не стоит.
 */
internal fun byScript(text: String, fallback: String): List<Spoken> {
    // Письменность языка интерфейса — по его самоназванию: «русский» кириллица, «English» латиница.
    // Так не нужен список из двадцати пяти языков, который всё равно разойдётся с ресурсами.
    val own = Locale.forLanguageTag(fallback).let { scriptOf(it.getDisplayLanguage(it)) }

    fun language(script: Character.UnicodeScript) =
        if (script == own) fallback else BY_SCRIPT[script] ?: fallback

    val parts = mutableListOf<Spoken>()
    val current = StringBuilder()
    var spoken: String? = null
    for (char in text) {
        val script = Character.UnicodeScript.of(char.code)
        val here = if (char.isLetter() && script !in NEUTRAL) language(script) else spoken
        if (spoken != null && here != null && here != spoken) {
            parts += Spoken(current.toString(), spoken)
            current.setLength(0)
        }
        if (here != null) spoken = here
        current.append(char)
    }
    if (current.isNotEmpty()) parts += Spoken(current.toString(), spoken ?: fallback)
    return glue(parts)
}

/** Склеивает соседей на одном языке и слишком короткие вкрапления. */
private fun glue(parts: List<Spoken>): List<Spoken> {
    val out = mutableListOf<Spoken>()
    // Кусок копится, а не склеивается заново на каждой смене письменности: иначе цена — квадрат длины.
    val text = StringBuilder()
    var language: String? = null
    fun close() {
        language?.takeIf { text.isNotBlank() }?.let { out += Spoken(text.toString(), it) }
        text.setLength(0)
    }
    for (part in parts) {
        val short = part.text.count(Char::isLetter) < MIN_LETTERS
        if (language == null || language != part.language && !short) {
            close()
            language = part.language
        }
        text.append(part.text)
    }
    close()
    return out
}

/**
 * Чтение заметки вслух. Работает с любым установленным движком — гугловским, RHVoice, eSpeak:
 * приложение обращается только к системному API и само в сеть не ходит.
 *
 * Заметка бывает на нескольких языках сразу, а движку язык нужен на каждую реплику, поэтому
 * текст читается кусками: под каждый подбирается свой голос, следующий уходит по окончании
 * предыдущего.
 */
class Speaker(context: Context) {
    var state by mutableStateOf(VoiceState.LOADING)
        private set

    var speaking by mutableStateOf(false)
        private set

    /** Языки, для которых голоса не нашлось: их куски пропущены, и молчать об этом нельзя. */
    var missing by mutableStateOf<Set<String>>(emptySet())
        private set

    private val main = Handler(Looper.getMainLooper())
    private var engine: TextToSpeech? = null

    /** Что осталось прочитать. Движок берёт по куску: у реплики один язык. */
    private val queue = ArrayDeque<Spoken>()

    /** Найденные голоса по языку: перебирать весь список движка на каждый кусок незачем. */
    private val voices = mutableMapOf<String, Voice?>()

    /** Номер текущей реплики: по нему отсеиваются ответы движка на уже оборванное чтение. */
    private var utterance = 0

    init {
        val installed = context.packageManager
            .queryIntentServices(Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE), 0)
        if (installed.isEmpty()) {
            state = VoiceState.NO_ENGINE
        } else {
            // Движку отдаём контекст приложения: он переживёт поворот экрана и не утянет activity.
            engine = TextToSpeech(context.applicationContext) { status ->
                main.post { state = if (status == TextToSpeech.SUCCESS) prepare() else VoiceState.NO_ENGINE }
            }
        }
    }

    private fun prepare(): VoiceState {
        val tts = engine ?: return VoiceState.NO_ENGINE
        // Голос подбирается под каждый кусок текста, поэтому здесь важно одно: он вообще есть.
        val any = runCatching { tts.voices.orEmpty() }.getOrDefault(emptySet())
        if (any.isEmpty() && tts.setLanguage(Locale.getDefault()) < TextToSpeech.LANG_AVAILABLE) {
            return VoiceState.NO_VOICE
        }
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit

            override fun onDone(utteranceId: String?) = advance(utteranceId)

            // Строковый onError абстрактный: движки старой сборки зовут именно его.
            @Deprecated("Deprecated in Java", ReplaceWith("onError(utteranceId, errorCode)"))
            override fun onError(utteranceId: String?) = advance(utteranceId)

            override fun onError(utteranceId: String?, errorCode: Int) = advance(utteranceId)
        })
        return VoiceState.READY
    }

    /**
     * Реплика кончилась — читаем дальше. Сбой на одном куске остальных не касается: раньше
     * он обрывал всю очередь, и заметка на двух языках замолкала после первого.
     */
    private fun advance(utteranceId: String?) {
        main.post { if (utteranceId == utterance.toString()) next() }
    }

    /**
     * Голос под язык. Гугловский движок отдаёт локаль двухбуквенной («ru»), другие —
     * трёхбуквенной («rus»), поэтому сверяемся с обеими. Из подходящих берём лучший по
     * качеству, которому не нужна сеть: синтез должен остаться локальным, а выбор «первого
     * попавшегося» из неупорядоченного набора (на устройстве их под пятьсот) каждый раз
     * давал разный голос.
     */
    internal fun voiceFor(language: String): Voice? {
        // Не getOrPut: «голоса нет» — тоже ответ, а он перебирал бы весь список заново на каждый кусок.
        if (language !in voices) voices[language] = find(language)
        return voices[language]
    }

    /** Голос на этом телефоне и без сети: синтез остаётся здесь. */
    private fun Voice.local(): Boolean =
        !isNetworkConnectionRequired && TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in features.orEmpty()

    private fun find(language: String): Voice? {
        val tts = engine ?: return null
        val locale = Locale.forLanguageTag(language)
        val names = setOfNotNull(language, runCatching { locale.isO3Language }.getOrNull())
        return runCatching { tts.voices.orEmpty() }.getOrDefault(emptySet())
            .filter { it.locale.language.lowercase(Locale.ROOT) in names }
            // Движок перечисляет и не скачанные голоса: на английском телефоне русский в списке
            // есть, а данных под него нет — реплика на нём срывалась ошибкой.
            .filter { it.local() }
            .maxByOrNull { it.quality }
    }

    /**
     * Читает текст. Без [language] языки берутся по письменности, с ним — весь текст читается
     * одним: латиницу на языки письменность не делит, английский от немецкого ею не отличить.
     */
    fun speak(text: String, language: String? = null) {
        engine ?: return
        val clean = text.trim()
        if (clean.isEmpty() || state != VoiceState.READY) return
        // Прошлое чтение обрываем целиком: ответы движка на его реплики нас уже не касаются.
        stop()
        missing = emptySet()
        // Недостающий голос могли тем временем скачать.
        voices.values.removeAll { it == null }
        // Движок глотает длинные реплики целиком не всегда — режем по предложениям с запасом.
        val limit = TextToSpeech.getMaxSpeechInputLength()
        val parts = if (language == null) byScript(clean, Locale.getDefault().language)
        else listOf(Spoken(clean, language))
        parts.forEach { part ->
            chunk(part.text, limit).forEach { queue += Spoken(it, part.language) }
        }
        speaking = queue.isNotEmpty()
        if (speaking) next()
    }

    /**
     * Языки, которые движок читает без сети — из них и выбирают. Список перебирается
     * по требованию: голосов на устройстве под пятьсот, держать их незачем.
     */
    fun languages(): List<Locale> {
        val tts = engine ?: return emptyList()
        return runCatching { tts.voices.orEmpty() }.getOrDefault(emptySet())
            .filter { it.local() }
            .map { Locale.forLanguageTag(it.locale.language) }
            .distinctBy { it.language }
            .sortedBy { it.getDisplayLanguage(it) }
    }

    /**
     * Следующий кусок. Голос ставится перед самой репликой: у движка язык один на реплику.
     * Кусок, под который голос не встал, пропускаем — движок прочитал бы его прошлым голосом,
     * то есть русский текст английской фонетикой.
     */
    private fun next() {
        val tts = engine ?: return
        while (true) {
            val part = queue.removeFirstOrNull()
            if (part == null) {
                speaking = false
                return
            }
            val voice = voiceFor(part.language)
            // Язык без своего голоса движок вправе отдать сетевому — такой не берём: текст ушёл бы с телефона. И тот, о
            // котором движок ничего не говорит, — тоже.
            val ready = if (voice != null) tts.setVoice(voice) == TextToSpeech.SUCCESS
            else tts.setLanguage(Locale.forLanguageTag(part.language)) >= TextToSpeech.LANG_AVAILABLE &&
                tts.voice?.local() == true
            if (!ready) {
                missing = missing + part.language
                continue
            }
            utterance++
            // Отказал сразу — ответа о конце реплики не будет, и чтение застряло бы на ней навсегда.
            if (tts.speak(part.text, TextToSpeech.QUEUE_ADD, null, utterance.toString()) == TextToSpeech.SUCCESS) return
        }
    }

    fun stop() {
        queue.clear()
        // Номер реплики сдвигаем: ответ на оборванную уже не должен двигать очередь дальше.
        utterance++
        engine?.stop()
        speaking = false
    }

    fun release() {
        queue.clear()
        engine?.stop()
        engine?.shutdown()
        engine = null
    }
}

/** Режет текст на куски не длиннее [limit], предпочитая границу предложения. */
internal fun chunk(text: String, limit: Int): List<String> {
    if (text.length <= limit) return listOf(text)
    val parts = mutableListOf<String>()
    var from = 0
    while (from < text.length) {
        val to = (from + limit).coerceAtMost(text.length)
        if (to == text.length) {
            parts += text.substring(from)
            break
        }
        // Граница предложения звучит естественнее паузы посреди фразы, пробел — уже запасной вариант. Ищем в самом
        // куске: в тексте без точек поиск назад доходил бы каждый раз до его начала.
        val piece = text.substring(from, to)
        val sentence = piece.lastIndexOfAny(charArrayOf('.', '!', '?', '\n'))
        val space = piece.lastIndexOf(' ')
        val end = when {
            sentence > 0 -> sentence + 1
            space > 0 -> space + 1
            else -> piece.length
        }
        parts += piece.take(end)
        from += end
    }
    return parts.filter { it.isNotBlank() }
}
