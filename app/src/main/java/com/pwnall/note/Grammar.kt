package com.pwnall.note

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.Closeable
import java.io.File
import java.text.BreakIterator
import java.text.Normalizer
import java.util.Locale

/**
 * Проверка текста своей моделью — так же, как диктовка: веса приложение не везёт и не качает.
 * Файлы модели человек скачивает браузером и выбирает в настройках, они копируются внутрь —
 * ORT открывает обычные пути, а не `content://`.
 *
 * Всё локально: текст заметки никуда не уходит, разрешения на сеть у приложения нет.
 *
 * Моделей два рода. Seq2seq (T5, BART) переписывает предложение целиком, и правки находятся
 * сравнением с исходным. Символьная (MacBERT) угадывает каждый иероглиф на его же месте —
 * китайские опечатки это замена знака, а не слова.
 */

/** Потоков на разбор — как у диктовки: больше греет телефон, а быстрее почти не становится. */
private const val THREADS = 2

/** Длиннее — не предложение, а абзац без точек. Модели на таком не учили, и ждать его долго. */
private const val MAX_TOKENS = 256

/** Куда кладём выбранную модель. Она одна, как и у диктовки. */
fun grammarDir(context: Context): File = File(context.filesDir, "grammar-model")

/** Имя установленной модели проверки: [modelName]. */
fun grammarName(context: Context, prefs: Prefs): String? = modelName(grammarDir(context), prefs.grammarModel)

private fun grammarStaged(context: Context): File = File(context.filesDir, "grammar-model.new")

/** Стоит ли модель на месте: выбор в настройках мог пережить очистку данных. */
fun grammarInstalled(context: Context, prefs: Prefs): Boolean =
    !prefs.grammarModel.isNullOrEmpty() && grammarDir(context).list()?.isNotEmpty() == true

/**
 * Роль файла по имени: так он и ляжет внутри. null — файл модели не нужен.
 *
 * Браузер, скачивая второй `encoder_model.onnx`, называет его «encoder_model (1).onnx» — номер
 * в скобках не мешает. Объединённый декодер (`decoder_model_merged`) не берём: у каждой модели
 * каталога есть обычный, а объединённому нужны пустые кэши своей формы на первом шаге.
 */
internal fun grammarRole(file: String): String? {
    val name = file.lowercase().replace(COPY_NUMBER, "")
    return when {
        name in listOf(
            "tokenizer.json", "vocab.json", "merges.txt", "vocab.txt", "config.json",
            "generation_config.json", "dict.txt",
        ) -> name
        name.endsWith(".model") -> "spm.model"
        !name.endsWith(".onnx") -> null
        "merged" in name -> null
        "encoder" in name -> "encoder.onnx"
        "decoder" in name && "past" in name -> "decoder_past.onnx"
        "decoder" in name -> "decoder.onnx"
        else -> "model.onnx"
    }
}

private val COPY_NUMBER = Regex("(?<!\\s)\\s*\\(\\d+\\)")

/** Сжатый вариант файла: из пары fp32/int8 берём int8 — вчетверо меньше и быстрее. */
private fun quantized(name: String): Boolean = QUANTIZED.any { it in name.lowercase() }

private val QUANTIZED = listOf("int8", "quant", "q8", "uint8")

/** Хватает ли файлов, чтобы модель заработала. */
internal fun grammarComplete(roles: Set<String>): Boolean {
    val tokenizer = "tokenizer.json" in roles || ("vocab.json" in roles && "merges.txt" in roles) ||
        "spm.model" in roles
    val seq2seq = "encoder.onnx" in roles && "decoder.onnx" in roles && tokenizer
    val chars = "model.onnx" in roles && ("vocab.txt" in roles || "tokenizer.json" in roles)
    return seq2seq || chars
}

/**
 * Копирует выбранные файлы модели внутрь и возвращает её имя: репозиторий из каталога, если
 * модель оттуда, иначе имя главного файла. null — среди файлов нет целой модели.
 *
 * Каталог узнаётся по SHA-256, посчитанному по ходу копирования ([catalogGrammar]). Узнать
 * важно — у части моделей своя затравка перед текстом, без неё они молчат.
 */
suspend fun installGrammar(
    context: Context,
    files: List<Uri>,
    onProgress: (Float) -> Unit = {},
): String? = installing { installGrammarFrom(context, picked(context, files), onProgress) }

/** То же из файлов, которые уже под рукой: выбранных человеком или распакованных из архива модели. */
internal suspend fun installGrammarFrom(
    context: Context,
    sources: List<Picked>,
    onProgress: (Float) -> Unit = {},
): String? = withContext(Dispatchers.IO) {
    val staging = grammarStaged(context).apply {
        deleteRecursively()
        mkdirs()
    }
    val picked = HashMap<String, Picked>()
    for (source in sources) {
        val role = grammarRole(source.name) ?: continue
        val known = picked[role]
        if (known == null || (quantized(source.name) && !quantized(known.name))) picked[role] = source
    }
    if (!grammarComplete(picked.keys)) {
        staging.deleteRecursively()
        return@withContext null
    }
    val total = picked.values.sumOf { it.size }
    var done = 0L
    val hashes = HashMap<String, String>()
    val main = picked.getValue(if ("encoder.onnx" in picked) "encoder.onnx" else "model.onnx")
    var name = ""
    val copied = runCatching {
        for ((role, file) in picked) {
            file.open()?.use { source ->
                val hashing = Hashing(source)
                // Токенизатор и настройки потом разбираются целиком в памяти: больше записи архива не берём.
                val capped = if (role.endsWith(".onnx")) hashing else UnpackBudget(MAX_ENTRY_BYTES).counted(hashing)
                File(staging, role).outputStream().use {
                    counting(capped, done, total, { isActive }, onProgress).copyTo(it, CHUNK)
                }
                hashes[role] = hashing.hex()
            } ?: return@runCatching false
            done += file.size
        }
        writeHashes(staging, hashes)
        name = catalogGrammar(hashes)?.repo ?: main.name.substringBeforeLast('.')
        File(staging, MODEL_NAME).writeText(name)
        true
    }.getOrDefault(false)
    val dir = grammarDir(context)
    if (!copied || !isActive || !replaceModel(dir, staging)) {
        staging.deleteRecursively()
        return@withContext null
    }
    // Имя — вместе с заменой, без точки отмены между ними: иначе новая модель числилась бы прежней.
    name.also { Prefs(context).grammarModel = it }
}

/**
 * Строка каталога, если модель оттуда: набор ролей совпадает со строкой ровно и каждый файл — по SHA-256.
 * Лишний файл не прощается (F-24): движок его откроет (свой `decoder_past.onnx`, свой `spm.model`), а модель
 * получила бы доверие и затравку каталога. По весу не узнаём: подогнать его ничего не стоит.
 */
internal fun catalogGrammar(hashes: Map<String, String>): GrammarModelInfo? = GRAMMAR_MODELS.firstOrNull { model ->
    val known = model.files.mapNotNull { file -> grammarRole(file.path.substringAfterLast('/'))?.let { it to file.sha256 } }.toMap()
    known.isNotEmpty() && hashes == known
}

/**
 * Хэши установленной модели. У поставленной раньше, чем их начали записывать, они считаются
 * здесь — один раз, и ложатся рядом: узнавать её по весу больше нельзя.
 */
private fun grammarHashes(dir: File): Map<String, String> = readHashes(dir)
    ?: dir.listFiles().orEmpty()
        .filter { it.isFile && grammarRole(it.name) == it.name }
        .associate { file -> file.name to Hashing(file.inputStream()).use { drain(it); it.hex() } }
        .also { runCatching { writeHashes(dir, it) } }

/** Убирает недособранную модель: установку могли оборвать вместе с процессом. */
fun dropStagedGrammar(context: Context) {
    grammarStaged(context).deleteRecursively()
    dropReplaced(grammarDir(context))
}

/** Убирает модель с диска — сотни мегабайт, которые незачем хранить после отказа от неё. */
fun removeGrammar(context: Context) {
    dropStagedModels(context)
    grammarDir(context).deleteRecursively()
}

/** Одна правка: кусок `[start, end)` исходной строки заменить на [text]. */
data class Fix(val start: Int, val end: Int, val text: String)

/** Открытая модель проверки. Держит в памяти столько, сколько весит, — закрывать после проверки. */
interface Corrector : Closeable {
    /** Исправленное предложение. null — модель его не осилила, и трогать его не надо. */
    fun correct(sentence: String): String?
}

/**
 * Открывает установленную модель. null — модели нет или мост к ORT недоступен; модель, которую
 * движок не принял, — [IllegalStateException] с его объяснением, незнакомый токенизатор —
 * [IllegalArgumentException].
 */
fun openCorrector(context: Context, prefs: Prefs): Corrector? {
    if (!grammarInstalled(context, prefs)) return null
    // Затравка и служебное слово каталога — только файлам, чьи хэши с ним сошлись, а не по имени.
    val dir = grammarDir(context)
    return openCorrector(dir, catalogGrammar(grammarHashes(dir)))
}

/** Модель из папки с файлами под именами ролей. [info] — её строка каталога, если она оттуда. */
internal fun openCorrector(dir: File, info: GrammarModelInfo?): Corrector? {
    if (!Ort.ready) return null
    if (!File(dir, "encoder.onnx").isFile) return CharCorrector.open(dir)
    val tokenizer = Tokenizer.load(dir) ?: return null
    return Seq2Seq.open(dir, tokenizer, info?.prefix.orEmpty(), info?.bos)
}

/** Сессия ORT с именами её входов и выходов. */
private class Session(file: File) : Closeable {
    val handle = Ort.open(file.absolutePath, THREADS)
    val inputs: List<String>
    val outputs: List<String>

    init {
        // Конструктор, упавший на именах, не вернёт объект — и закрыть сессию было бы некому (F-22).
        try {
            inputs = Ort.inputs(handle).toList()
            outputs = Ort.outputs(handle).toList()
        } catch (e: Throwable) {
            Ort.close(handle)
            throw e
        }
    }

    fun run(feeds: Map<String, Long>, wanted: List<String>): LongArray =
        Ort.run(handle, feeds.keys.toTypedArray(), feeds.values.toLongArray(), wanted.toTypedArray())

    override fun close() = Ort.close(handle)
}

private fun tensor(ids: List<Int>): Long =
    Ort.tensor(LongArray(ids.size) { ids[it].toLong() }, longArrayOf(1, ids.size.toLong()))

/**
 * Seq2seq в выгрузке Optimum: кодировщик, декодер и, если выложен, декодер с кэшем.
 * Разбор жадный — лучевой поиск впятеро дороже, а на предложениях заметок разница мала.
 * С кэшем каждый шаг считает одно новое слово, без него — всё сказанное заново.
 */
private class Seq2Seq(
    private val tokenizer: Tokenizer,
    private val encoder: Session,
    private val decoder: Session,
    private val past: Session?,
    private val start: Int,
    private val eos: Set<Int>,
    private val forcedBos: Int?,
    private val prefix: String,
    private val bos: Int?,
) : Corrector {
    override fun correct(sentence: String): String? {
        // Предел MAX_TOKENS проверяется после разбора, а BPE на длинном «слове» (base64, адрес
        // на сотни килобайт) квадратичен. shortcut: восемь знаков на токен — с запасом для любого
        // языка; что длиннее, в предел почти наверняка не влезло бы и просто не проверяется.
        if (sentence.length > MAX_TOKENS * 8) return null
        val input = tokenizer.encode(prefix + sentence).toMutableList()
        if (bos != null) input.add(0, bos)
        // Незнакомый модели знак она не повторит, а выбросит: чужой язык, редкий символ.
        if (tokenizer.unk in input || input.size > MAX_TOKENS) return null
        val output = generate(input) ?: return null
        return tokenizer.decode(output.toIntArray()).trim()
    }

    /** Номера ответа без служебных. null — модель не остановилась: значит, зациклилась. */
    private fun generate(input: List<Int>): List<Int>? {
        val owned = ArrayList<Long>()
        val cache = HashMap<String, Long>()
        try {
            val ids = tensor(input).also(owned::add)
            val mask = tensor(List(input.size) { 1 }).also(owned::add)
            val hidden = encoder.run(
                mapOf("input_ids" to ids, "attention_mask" to mask),
                listOf(encoder.outputs.first()),
            )[0].also(owned::add)
            val out = arrayListOf(start)
            repeat(input.size + input.size / 2 + 8) {
                val cached = past != null && cache.isNotEmpty()
                val session = if (cached) past else decoder
                val tokens = tensor(if (cached) listOf(out.last()) else out)
                val feeds = LinkedHashMap<String, Long>()
                val results = try {
                    for (name in session.inputs) {
                        feeds[name] = when {
                            name == "input_ids" || name == "decoder_input_ids" -> tokens
                            name == "encoder_attention_mask" -> mask
                            name == "encoder_hidden_states" -> hidden
                            name.startsWith(PAST) -> cache["present." + name.removePrefix(PAST)]
                                ?: throw IllegalStateException("no $name")
                            else -> throw IllegalStateException("input $name")
                        }
                    }
                    // Без кэша нужен только ответ: остальные выходы ORT тогда и не отдаёт.
                    val wanted = if (past == null) listOf(LOGITS) else session.outputs
                    wanted to session.run(feeds, wanted)
                } finally {
                    Ort.release(tokens)
                }
                val (wanted, values) = results
                var next = -1
                // Каждый выход — либо в кэше, либо освобождён, даже если разбор шага упал на чужой модели (F-22).
                val pending = values.copyOf()
                try {
                    wanted.forEachIndexed { i, name ->
                        if (name == LOGITS) {
                            next = Ort.argmax(values[i]).last()
                        } else {
                            cache.put(name, values[i])?.let(Ort::release)
                            pending[i] = 0L
                        }
                    }
                } finally {
                    pending.forEach { if (it != 0L) Ort.release(it) }
                }
                if (out.size == 1 && forcedBos != null) next = forcedBos
                if (next in eos) return out.drop(1)
                out += next
            }
            return null
        } finally {
            cache.values.forEach(Ort::release)
            owned.forEach(Ort::release)
        }
    }

    override fun close() {
        encoder.close()
        decoder.close()
        past?.close()
    }

    companion object {
        private const val PAST = "past_key_values."
        private const val LOGITS = "logits"

        fun open(dir: File, tokenizer: Tokenizer, prefix: String, bos: Int?): Seq2Seq {
            var start: Int? = null
            var eos: Set<Int>? = null
            var forced: Int? = null
            // generation_config.json идёт вторым: при расхождении прав он.
            for (name in listOf("config.json", "generation_config.json")) {
                val file = File(dir, name)
                if (!file.isFile) continue
                val json = runCatching { Json.parseToJsonElement(file.readText()).jsonObject }.getOrNull() ?: continue
                json["decoder_start_token_id"]?.jsonPrimitive?.intOrNull?.let { start = it }
                json["forced_bos_token_id"]?.jsonPrimitive?.intOrNull?.let { forced = it }
                when (val value = json["eos_token_id"]) {
                    is JsonArray -> eos = value.map { it.jsonPrimitive.int }.toSet()
                    null -> Unit
                    else -> value.jsonPrimitive.intOrNull?.let { eos = setOf(it) }
                }
            }
            val sessions = ArrayList<Session>()
            try {
                val encoder = Session(File(dir, "encoder.onnx")).also(sessions::add)
                val decoder = Session(File(dir, "decoder.onnx")).also(sessions::add)
                val past = File(dir, "decoder_past.onnx").takeIf { it.isFile }?.let { Session(it).also(sessions::add) }
                return Seq2Seq(
                    tokenizer = tokenizer,
                    encoder = encoder,
                    decoder = decoder,
                    past = past,
                    // Без config.json (так выложена SAGE) — по обычаю T5: начинаем с <pad>,
                    // заканчиваем на </s>.
                    start = start ?: tokenizer.id("<pad>") ?: 0,
                    eos = eos ?: setOf(tokenizer.id("</s>") ?: 1),
                    forcedBos = forced,
                    prefix = prefix,
                    bos = bos,
                )
            } catch (e: Throwable) {
                // И на OutOfMemoryError от чужих весов: открытые сессии держат сотни мегабайт.
                sessions.forEach(Session::close)
                throw e
            }
        }
    }
}

/**
 * Символьная модель: BERT, который на месте каждого иероглифа угадывает правильный. Длина не
 * меняется, поэтому правки — это замены знаков, и трогаем только иероглифы: латиницу и цифры
 * такая модель знает плохо.
 */
private class CharCorrector(
    private val vocab: Map<String, Int>,
    private val pieces: Array<String?>,
    private val session: Session,
) : Corrector {
    private val unk = vocab["[UNK]"] ?: 0
    private val cls = vocab["[CLS]"] ?: unk
    private val sep = vocab["[SEP]"] ?: unk

    override fun correct(sentence: String): String? {
        val ids = arrayListOf(cls)
        // Где в предложении стоит знак, от которого пришёл номер; -1 — не иероглиф.
        val at = arrayListOf(-1)
        var i = 0
        while (i < sentence.length) {
            val code = sentence.codePointAt(i)
            val step = Character.charCount(code)
            when {
                Character.isWhitespace(code) -> Unit
                ideograph(code) || punctuation(code) -> {
                    ids += vocab[sentence.substring(i, i + step)] ?: unk
                    // Редкий иероглиф из двух знаков UTF-16 одним не заменить.
                    at += if (step == 1 && ideograph(code)) i else -1
                }
                else -> {
                    // Слово латиницей или цифрами — целиком, WordPiece, как у BERT.
                    var end = i
                    while (end < sentence.length) {
                        val c = sentence.codePointAt(end)
                        if (Character.isWhitespace(c) || ideograph(c) || punctuation(c)) break
                        end += Character.charCount(c)
                    }
                    val before = ids.size
                    wordPiece(bert(sentence.substring(i, end)), ids)
                    repeat(ids.size - before) { at += -1 }
                    i = end
                    continue
                }
            }
            i += step
        }
        ids += sep
        at += -1
        if (ids.size > MAX_TOKENS * 2) return null
        val owned = ArrayList<Long>()
        val best = try {
            val feeds = LinkedHashMap<String, Long>()
            for (name in session.inputs) {
                feeds[name] = when (name) {
                    "input_ids" -> tensor(ids)
                    "attention_mask" -> tensor(List(ids.size) { 1 })
                    "token_type_ids" -> tensor(List(ids.size) { 0 })
                    else -> throw IllegalStateException("input $name")
                }.also(owned::add)
            }
            val logits = session.run(feeds, listOf(session.outputs.first()))[0].also(owned::add)
            Ort.argmax(logits)
        } finally {
            owned.forEach(Ort::release)
        }
        val out = StringBuilder(sentence)
        for (k in ids.indices) {
            val position = at[k]
            if (position < 0 || ids[k] == unk) continue
            val guess = pieces.getOrNull(best[k]) ?: continue
            if (guess.length == 1 && ideograph(guess[0].code)) out.setCharAt(position, guess[0])
        }
        return out.toString()
    }

    private fun wordPiece(word: String, out: MutableList<Int>) {
        if (word.length > 100) {
            out += unk
            return
        }
        val found = ArrayList<Int>()
        var start = 0
        while (start < word.length) {
            var end = word.length
            var id: Int? = null
            while (start < end) {
                id = vocab[(if (start > 0) "##" else "") + word.substring(start, end)]
                if (id != null) break
                end--
            }
            if (id == null) {
                out += unk
                return
            }
            found += id
            start = end
        }
        out += found
    }

    override fun close() = session.close()

    companion object {
        fun open(dir: File): CharCorrector? {
            val txt = File(dir, "vocab.txt")
            val vocab: Map<String, Int> = if (txt.isFile) {
                txt.readLines().withIndex().associate { (id, piece) -> piece to id }
            } else {
                val json = File(dir, "tokenizer.json").takeIf { it.isFile } ?: return null
                Json.parseToJsonElement(json.readText()).jsonObject.getValue("model").jsonObject
                    .getValue("vocab").jsonObject.mapValues { it.value.jsonPrimitive.int }
            }
            return CharCorrector(vocab, piecesById(vocab), Session(File(dir, "model.onnx")))
        }

        /** Как BertNormalizer: строчные и без диакритики. */
        private fun bert(word: String): String =
            Normalizer.normalize(word.lowercase(), Normalizer.Form.NFD).replace(MARKS, "")

        private val MARKS = Regex("\\p{Mn}+")
    }
}

/** Слова по номерам. Номера — из чужого файла: один номер в два миллиарда занял бы всю память. */
internal fun piecesById(vocab: Map<String, Int>): Array<String?> {
    require(vocab.values.all { it in 0 until MAX_PIECES }) { "vocab id" }
    val pieces = arrayOfNulls<String>((vocab.values.maxOrNull() ?: 0) + 1)
    vocab.forEach { (piece, id) -> pieces[id] = piece }
    return pieces
}

/** Больше слов, чем у любой модели: у многоязычных их четверть миллиона. */
private const val MAX_PIECES = 1 shl 20

/** Иероглиф CJK — те же диапазоны, что у BERT. */
private fun ideograph(code: Int): Boolean =
    code in 0x4E00..0x9FFF || code in 0x3400..0x4DBF || code in 0x20000..0x2A6DF ||
        code in 0x2A700..0x2CEAF || code in 0xF900..0xFAFF || code in 0x2F800..0x2FA1F

/** Знак препинания для BertPreTokenizer: юникодная пунктуация и все печатные не-буквы ASCII. */
private fun punctuation(code: Int): Boolean =
    code in 33..47 || code in 58..64 || code in 91..96 || code in 123..126 ||
        Character.getType(code).let {
            it == Character.CONNECTOR_PUNCTUATION.toInt() || it == Character.DASH_PUNCTUATION.toInt() ||
                it == Character.START_PUNCTUATION.toInt() || it == Character.END_PUNCTUATION.toInt() ||
                it == Character.INITIAL_QUOTE_PUNCTUATION.toInt() || it == Character.FINAL_QUOTE_PUNCTUATION.toInt() ||
                it == Character.OTHER_PUNCTUATION.toInt()
        }

/**
 * Правки для текста одного блока: режем на предложения, каждое отдаём модели, ответ сравниваем
 * с исходным. Смещения — в исходной строке. [alive] спрашивается между предложениями: одно
 * предложение модель считает до секунды, и дольше ждать отмены незачем.
 */
fun fixesOf(text: String, alive: () -> Boolean = { true }, correct: (String) -> String?): List<Fix> {
    val out = ArrayList<Fix>()
    for (range in sentences(text)) {
        if (!alive()) break
        val sentence = text.substring(range)
        val corrected = correct(sentence)?.takeIf { it.isNotBlank() }?.let { keepTail(sentence, it) } ?: continue
        // До сравнения: таблица n×m на ответе в сотни тысяч слов заняла бы всю память.
        if (outgrown(sentence, corrected)) continue
        val fixes = diff(sentence, corrected)
        if (fixes.isEmpty() || rewritten(sentence, fixes)) continue
        for (fix in fixes) {
            val moved = Fix(fix.start + range.first, fix.end + range.first, fix.text)
            if (!noise(text, moved)) out += moved
        }
    }
    return out
}

/**
 * Предложения строки без пробелов по краям. Перевод строки — всегда граница: блок бывает из
 * нескольких строк, а предложение через строку не переносят.
 */
internal fun sentences(text: String): List<IntRange> {
    val out = ArrayList<IntRange>()
    val breaker = BreakIterator.getSentenceInstance(Locale.ROOT)
    var lineStart = 0
    for (line in text.split('\n')) {
        breaker.setText(line)
        var from = breaker.first()
        var to = breaker.next()
        while (to != BreakIterator.DONE) {
            var a = from
            var b = to
            while (a < b && line[a].isWhitespace()) a++
            while (b > a && line[b - 1].isWhitespace()) b--
            if (b > a) out += (lineStart + a) until (lineStart + b)
            from = to
            to = breaker.next()
        }
        lineStart += line.length + 1
    }
    return out
}

/**
 * Чем отличается [corrected] от [original]: наибольшая общая подпоследовательность по словам,
 * а всё, что вне неё, — правки. Словом считается слово, пробел или отдельный знак; иероглифы,
 * кана и тайский идут по одному — пробелов между словами у них нет.
 */
internal fun diff(original: String, corrected: String): List<Fix> {
    val a = pieces(original)
    val b = pieces(corrected)
    val n = a.size
    val m = b.size
    // shortcut: таблица n×m — предложения короткие, сотня слов это десять тысяч клеток.
    val lcs = Array(n + 1) { IntArray(m + 1) }
    for (i in n - 1 downTo 0) {
        for (j in m - 1 downTo 0) {
            lcs[i][j] = if (a[i].text == b[j].text) lcs[i + 1][j + 1] + 1 else maxOf(lcs[i + 1][j], lcs[i][j + 1])
        }
    }
    val out = ArrayList<Fix>()
    var i = 0
    var j = 0
    var fromA = -1
    var fromB = -1
    fun flush(atA: Int, atB: Int) {
        if (fromA < 0) return
        val start = if (fromA < n) a[fromA].start else original.length
        val end = if (atA < n) a[atA].start else original.length
        val replacement = (fromB until atB).joinToString("") { b[it].text }
        out += Fix(start, end, replacement)
        fromA = -1
        fromB = -1
    }
    while (i < n || j < m) {
        if (i < n && j < m && a[i].text == b[j].text) {
            flush(i, j)
            i++
            j++
            continue
        }
        if (fromA < 0) {
            fromA = i
            fromB = j
        }
        if (j < m && (i == n || lcs[i][j + 1] >= lcs[i + 1][j])) j++ else i++
    }
    flush(i, j)
    return out
}

private class Piece(val start: Int, val text: String)

private fun pieces(text: String): List<Piece> {
    val out = ArrayList<Piece>()
    var i = 0
    while (i < text.length) {
        val code = text.codePointAt(i)
        var end = i + Character.charCount(code)
        when {
            solo(code) -> Unit
            Character.isLetterOrDigit(code) || Character.getType(code) == Character.NON_SPACING_MARK.toInt() -> {
                while (end < text.length) {
                    val next = text.codePointAt(end)
                    val word = Character.isLetterOrDigit(next) ||
                        Character.getType(next) == Character.NON_SPACING_MARK.toInt() ||
                        Character.getType(next) == Character.COMBINING_SPACING_MARK.toInt()
                    if (!word || solo(next)) break
                    end += Character.charCount(next)
                }
            }
            Character.isWhitespace(code) -> while (end < text.length && text[end].isWhitespace()) end++
        }
        out += Piece(i, text.substring(i, end))
        i = end
    }
    return out
}

/** Письмо без пробелов между словами: каждый знак — отдельное слово. */
private fun solo(code: Int): Boolean =
    ideograph(code) || code in 0x3040..0x30FF || code in 0x0E00..0x0E7F

/** Ответ намного длиннее или короче предложения: это не правка. */
private fun outgrown(original: String, corrected: String): Boolean =
    corrected.length > original.length * 3 / 2 + 10 || corrected.length < original.length / 2

/**
 * Модель переписала предложение, а не поправила: сменила больше половины текста. Так
 * выглядит галлюцинация, а не опечатки, — и такое предложение лучше не трогать совсем.
 */
private fun rewritten(original: String, fixes: List<Fix>): Boolean {
    if (original.length < 20) return false
    return fixes.sumOf { it.end - it.start } * 5 > original.length * 3
}

/**
 * Конец предложения оставляем за человеком. Модели ставят точку по привычке, а заметки — это
 * списки и черновики, не сочинение: не было знака — не будет и после проверки. Был — модель
 * вправе его сменить («.» на «?»), но не дописать к нему второй («?.»).
 */
internal fun keepTail(original: String, corrected: String): String {
    val was = TAIL.find(original)?.value.orEmpty()
    val now = TAIL.find(corrected)?.value.orEmpty()
    return if (was.isEmpty() || now.isEmpty() || (now.length > was.length && now.startsWith(was))) {
        corrected.removeSuffix(now).trimEnd() + was
    } else {
        corrected
    }
}

private val TAIL = Regex("(?<![.!?…。！？])[.!?…。！？]+$")

/**
 * Правка, которую показывать не стоит, хоть модель её и сделала:
 * - то же самое после NFKC — многоточие «…» против «...», это нормализация токенизатора;
 * - два пробела стали одним — тоже она;
 * - заглавная буква в первом слове блока: заметки — это списки, а не сочинение.
 */
private fun noise(text: String, fix: Fix): Boolean {
    val was = text.substring(fix.start, fix.end)
    if (Normalizer.normalize(was, Normalizer.Form.NFKC) == Normalizer.normalize(fix.text, Normalizer.Form.NFKC)) return true
    if (was.isBlank() && fix.text.isNotEmpty() && fix.text.isBlank()) return true
    val first = text.indexOfFirst { it.isLetter() }
    return fix.start == first && was != fix.text && was.lowercase() == fix.text.lowercase()
}
