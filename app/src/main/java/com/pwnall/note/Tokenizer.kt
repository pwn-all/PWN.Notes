package com.pwnall.note

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.float
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.BreakIterator
import java.text.Normalizer
import java.util.Base64
import java.util.Locale

/**
 * Токенизатор модели проверки текста: строка в номера и обратно.
 *
 * Читает `tokenizer.json` HuggingFace — ровно в тех частях, из которых собраны модели каталога:
 * Unigram (T5 и родня), BPE по байтам (GPT-2, BART), их нормализаторы и разбивки. Незнакомая
 * часть — отказ, а не догадка: модель, порезанная не так, как её учили, отвечает уверенной
 * чепухой, и лучше честно сказать «эта модель не подходит».
 *
 * Отдельно умеет пару `vocab.json` + `merges.txt` — так выложена SAGE — и `.model` SentencePiece.
 */
internal class Tokenizer private constructor(
    private val model: Pieces,
    private val normalize: (String) -> String,
    private val preTokenize: (String, Boolean) -> List<String>,
    /** Во что заворачивается текст: номера служебных слов и [TEXT] на месте самого текста. */
    private val template: List<Int>,
    /** Слова, которые режутся из текста до модели, — как их режет HuggingFace. */
    private val added: Map<String, Int>,
    /** Номера, которых нет в выводе: служебные слова. */
    val specials: Set<Int>,
    private val byteLevel: Boolean,
    private val replacement: Char,
) {
    private val longestAdded = added.keys.maxOfOrNull { it.length } ?: 0
    private val addedPieces = added.entries.associate { (text, id) -> id to text }

    /** Номер «не знаю такого». Модель, которой он попался, текст испортит — такие места не трогаем. */
    val unk: Int get() = model.unk

    /** Номер слова словаря, если оно там есть. */
    fun id(piece: String): Int? = added[piece] ?: model.id(piece)

    fun encode(text: String): IntArray {
        val ids = ArrayList<Int>()
        var first = true
        for ((segment, known) in splitAdded(text)) {
            if (known != null) {
                ids += known
            } else {
                for (word in preTokenize(normalize(segment), first)) model.encode(word, ids)
            }
            first = false
        }
        val out = ArrayList<Int>(ids.size + template.size)
        for (item in template) if (item == TEXT) out += ids else out += item
        return out.toIntArray()
    }

    fun decode(ids: IntArray): String {
        val pieces = ids.filter { it !in specials }.mapNotNull { addedPieces[it] ?: model.piece(it) }
        if (byteLevel) {
            val bytes = ByteArrayOutputStream()
            for (piece in pieces) for (c in piece) bytes.write(UNICODE_TO_BYTE[c] ?: continue)
            return bytes.toByteArray().toString(Charsets.UTF_8)
        }
        return pieces.joinToString("").replace(replacement, ' ').removePrefix(" ")
    }

    /**
     * Режет текст по добавленным словам: слева направо, самое длинное совпадение первым —
     * так же, как HuggingFace. Второе в паре — номер слова, null — обычный кусок текста.
     */
    private fun splitAdded(text: String): List<Pair<String, Int?>> {
        if (added.isEmpty()) return listOf(text to null)
        val out = ArrayList<Pair<String, Int?>>()
        var plain = 0
        var at = 0
        while (at < text.length) {
            var hit: String? = null
            for (length in minOf(longestAdded, text.length - at) downTo 1) {
                val candidate = text.substring(at, at + length)
                if (candidate in added) {
                    hit = candidate
                    break
                }
            }
            if (hit == null) {
                at++
                continue
            }
            if (plain < at) out += text.substring(plain, at) to null
            out += hit to added.getValue(hit)
            at += hit.length
            plain = at
        }
        if (plain < text.length) out += text.substring(plain) to null
        return out
    }

    companion object {
        /** Место текста в [template]. */
        private const val TEXT = -1

        /**
         * Токенизатор из папки модели. null — файлов токенизатора нет. Бросает
         * [IllegalArgumentException], если они есть, но устроены незнакомо.
         */
        fun load(dir: File): Tokenizer? {
            val json = File(dir, "tokenizer.json")
            if (json.isFile) return fromJson(json.readText())
            val vocab = File(dir, "vocab.json")
            val merges = File(dir, "merges.txt")
            if (vocab.isFile && merges.isFile) return fromBpeFiles(vocab.readText(), merges.readText())
            val sentencePiece = File(dir, "spm.model")
            val dict = File(dir, "dict.txt")
            if (sentencePiece.isFile) {
                return fromSentencePiece(sentencePiece.readBytes(), dict.takeIf { it.isFile }?.readLines())
            }
            return null
        }

        fun fromJson(text: String): Tokenizer {
            val root = Json.parseToJsonElement(text).jsonObject
            val modelJson = root.getValue("model").jsonObject
            val model = when (val type = modelJson.type()) {
                "Unigram" -> {
                    val vocab = modelJson.getValue("vocab").jsonArray
                    Unigram(
                        Array(vocab.size) { vocab[it].jsonArray[0].jsonPrimitive.content },
                        FloatArray(vocab.size) { vocab[it].jsonArray[1].jsonPrimitive.float },
                        modelJson["unk_id"]?.jsonPrimitive?.intOrNull ?: 0,
                    )
                }
                "BPE" -> {
                    for (key in listOf("continuing_subword_prefix", "end_of_word_suffix")) {
                        val value = modelJson[key]
                        require(value == null || value is JsonNull || value.jsonPrimitive.content.isEmpty()) {
                            "BPE with $key"
                        }
                    }
                    val vocab = modelJson.getValue("vocab").jsonObject.mapValues { it.value.jsonPrimitive.int }
                    // Слияния бывают строкой «a b», а в новых версиях — парой ["a", "b"].
                    val merges = modelJson.getValue("merges").jsonArray.map { merge ->
                        if (merge is JsonArray) merge.joinToString(" ") { it.jsonPrimitive.content }
                        else merge.jsonPrimitive.content
                    }
                    val unk = modelJson["unk_token"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.content
                    Bpe(vocab, merges, unk?.let { vocab[it] } ?: -1)
                }
                else -> throw IllegalArgumentException("model $type")
            }
            val added = HashMap<String, Int>()
            val specials = HashSet<Int>()
            root["added_tokens"]?.jsonArray?.forEach { token ->
                val entry = token.jsonObject
                val id = entry.getValue("id").jsonPrimitive.int
                added[entry.getValue("content").jsonPrimitive.content] = id
                if (entry["special"]?.jsonPrimitive?.booleanOrNull == true) specials += id
            }
            val pre = root["pre_tokenizer"]
            return Tokenizer(
                model = model,
                normalize = normalizer(root["normalizer"]),
                preTokenize = preTokenizer(pre),
                template = template(root["post_processor"], added),
                added = added,
                specials = specials,
                byteLevel = pre.hasType("ByteLevel"),
                replacement = pre.metaspace()?.let { it["replacement"]?.jsonPrimitive?.content?.firstOrNull() }
                    ?: SPACE,
            )
        }

        /** GPT-2 без tokenizer.json: словарь, слияния и ни одной служебной обёртки. */
        fun fromBpeFiles(vocabJson: String, mergesTxt: String): Tokenizer {
            val vocab = Json.parseToJsonElement(vocabJson).jsonObject.mapValues { it.value.jsonPrimitive.int }
            // Первая строка файла — «#version: …», и таких комментариев бывает несколько.
            val merges = mergesTxt.lineSequence().filter { it.isNotBlank() && !it.startsWith("#version") }.toList()
            val specials = SPECIAL_NAMES.mapNotNull { vocab[it] }.toSet()
            return Tokenizer(
                model = Bpe(vocab, merges, vocab["<unk>"] ?: -1),
                normalize = { it },
                preTokenize = byteLevelSplit(prefixSpace = false),
                template = listOf(TEXT),
                added = SPECIAL_NAMES.filter { it in vocab }.associateWith { vocab.getValue(it) },
                specials = specials,
                byteLevel = true,
                replacement = SPACE,
            )
        }

        /**
         * `.model` SentencePiece — protobuf ModelProto. Нужны три поля: куски со своими весами,
         * тип модели и правила нормализации. Разбираем вручную: ради трёх полей тащить protobuf
         * незачем.
         *
         * [dict] — словарь fairseq (`dict.txt`), если модель пронумерована им, а не самой
         * SentencePiece: так устроены BARTpho и родня. Тогда номера берутся из него, а текст
         * заворачивается в `<s> … </s>`, как их учили.
         */
        fun fromSentencePiece(bytes: ByteArray, dict: List<String>? = null): Tokenizer {
            val pieces = ArrayList<String>()
            val scores = ArrayList<Float>()
            val kinds = ArrayList<Int>()
            var type = 1
            var dummyPrefix = true
            var collapse = true
            var charsmap: Charsmap? = null
            Proto(bytes).forEach { field, value ->
                when (field) {
                    // SentencePiece { piece = 1; score = 2; type = 3 }
                    1 -> {
                        var piece = ""
                        var score = 0f
                        var kind = 1
                        Proto(value as ByteArray).forEach { inner, v ->
                            when (inner) {
                                1 -> piece = (v as ByteArray).toString(Charsets.UTF_8)
                                2 -> score = Float.fromBits((v as Long).toInt())
                                3 -> kind = (v as Long).toInt()
                            }
                        }
                        pieces += piece
                        scores += score
                        kinds += kind
                    }
                    // TrainerSpec: model_type = 3 (1 — unigram, 2 — bpe)
                    2 -> Proto(value as ByteArray).forEach { inner, v -> if (inner == 3) type = (v as Long).toInt() }
                    // NormalizerSpec: precompiled_charsmap = 2, add_dummy_prefix = 3,
                    // remove_extra_whitespaces = 4
                    3 -> Proto(value as ByteArray).forEach { inner, v ->
                        if (inner == 2 && (v as ByteArray).isNotEmpty()) charsmap = Charsmap(v)
                        if (inner == 3) dummyPrefix = v as Long != 0L
                        if (inner == 4) collapse = v as Long != 0L
                    }
                }
            }
            require(type == 1) { "sentencepiece type $type" }
            // Служебные куски (UNKNOWN = 2, CONTROL = 3) в разборе не участвуют, как и у самой
            // SentencePiece: «</s>» в тексте — это буквы, а не конец строки.
            val control = kinds.indices.filter { kinds[it] == 2 || kinds[it] == 3 }.toSet()
            val usable = Array(pieces.size) { if (it in control) "" else pieces[it] }
            val unigram = Unigram(usable, scores.toFloatArray(), kinds.indexOf(2).coerceAtLeast(0), pieces.toTypedArray())
            val fairseq = dict?.let { Fairseq(unigram, it) }
            val map = charsmap
            return Tokenizer(
                model = fairseq ?: unigram,
                normalize = { text ->
                    val normal = map?.normalize(text) ?: text
                    if (collapse) normal.trim().replace(SPACES, " ") else normal
                },
                preTokenize = metaspaceSplit(SPACE, if (dummyPrefix) Prepend.ALWAYS else Prepend.NEVER, split = true),
                template = if (fairseq != null) listOf(Fairseq.BOS, TEXT, Fairseq.EOS) else listOf(TEXT),
                added = emptyMap(),
                specials = fairseq?.specials ?: control,
                byteLevel = false,
                replacement = SPACE,
            )
        }

        /** Вставка одной замены: у моделей каталога это один-два знака. */
        private const val MAX_INSERT = 64

        private val SPECIAL_NAMES = listOf("<pad>", "<s>", "</s>", "<unk>", "<mask>")
        private const val SPACE = '▁'
        private val SPACES = Regex(" {2,}")

        private fun JsonElement?.type(): String? =
            (this as? JsonObject)?.get("type")?.jsonPrimitive?.content

        /** Есть ли в разбивке часть такого типа — в том числе внутри Sequence. */
        private fun JsonElement?.hasType(type: String): Boolean {
            val node = this as? JsonObject ?: return false
            if (node.type() == type) return true
            return node["pretokenizers"]?.jsonArray?.any { it.hasType(type) } == true
        }

        private fun JsonElement?.metaspace(): JsonObject? {
            val node = this as? JsonObject ?: return null
            if (node.type() == "Metaspace") return node
            return node["pretokenizers"]?.jsonArray?.firstNotNullOfOrNull { it.metaspace() }
        }

        /** Замены — из чужого файла: десяток «a → aa» подряд раздул бы предложение на всю память. */
        private fun bounded(text: String): String = text.also { require(it.length <= MAX_NORMALIZED) { "normalizer output" } }

        private fun normalizer(json: JsonElement?): (String) -> String {
            if (json == null || json is JsonNull) return { it }
            val node = json.jsonObject
            return when (val type = node.type()) {
                "Sequence" -> {
                    val steps = node.getValue("normalizers").jsonArray.map(::normalizer)
                    return { text -> steps.fold(text) { acc, step -> bounded(step(acc)) } }
                }
                // Таблица замен SentencePiece (nmt_nfkc) — та самая, с которой модель учили.
                // Похожа на NFKC, но не равна ему: табуляцию, например, она делает пробелом.
                "Precompiled" -> {
                    val map = Charsmap(Base64.getDecoder().decode(node.getValue("precompiled_charsmap").jsonPrimitive.content))
                    return map::normalize
                }
                "NFKC" -> { text -> Normalizer.normalize(text, Normalizer.Form.NFKC) }
                "NFC" -> { text -> Normalizer.normalize(text, Normalizer.Form.NFC) }
                "NFD" -> { text -> Normalizer.normalize(text, Normalizer.Form.NFD) }
                "NFKD" -> { text -> Normalizer.normalize(text, Normalizer.Form.NFKD) }
                "Lowercase" -> { text -> text.lowercase() }
                "Strip" -> {
                    val left = node["strip_left"]?.jsonPrimitive?.booleanOrNull ?: true
                    val right = node["strip_right"]?.jsonPrimitive?.booleanOrNull ?: true
                    return { text ->
                        when {
                            left && right -> text.trim()
                            left -> text.trimStart()
                            right -> text.trimEnd()
                            else -> text
                        }
                    }
                }
                // Регулярку из файла не компилируем: у регулярок Android (ICU) нет ни тайм-аута, ни прерывания, и
                // катастрофический шаблон вешал бы проверку текста. У всех моделей каталога она одна — [SPACES]
                // (сверено по их tokenizer.json, 2026-12); любая другая — незнакомая часть, и модель не берём.
                "Replace" -> {
                    val pattern = node.getValue("pattern").jsonObject
                    val content = node.getValue("content").jsonPrimitive.content
                    require(content.length <= MAX_INSERT) { "Replace content" }
                    val regex = pattern["Regex"]?.jsonPrimitive?.content?.let {
                        require(it == SPACES.pattern) { "Replace regex" }
                        SPACES
                    }
                    val literal = pattern["String"]?.jsonPrimitive?.content
                    return { text ->
                        when {
                            regex != null -> regex.replace(text, Regex.escapeReplacement(content))
                            literal != null -> text.replace(literal, content)
                            else -> text
                        }
                    }
                }
                "Prepend" -> {
                    val prefix = node.getValue("prepend").jsonPrimitive.content
                    require(prefix.length <= MAX_INSERT) { "Prepend" }
                    return { text -> if (text.isEmpty()) text else prefix + text }
                }
                else -> throw IllegalArgumentException("normalizer $type")
            }
        }

        private fun preTokenizer(json: JsonElement?): (String, Boolean) -> List<String> {
            if (json == null || json is JsonNull) return { text, _ -> listOf(text) }
            val node = json.jsonObject
            return when (val type = node.type()) {
                "Sequence" -> {
                    val steps = node.getValue("pretokenizers").jsonArray.map(::preTokenizer)
                    return { text, first ->
                        steps.fold(listOf(text)) { words, step ->
                            words.flatMapIndexed { index, word -> step(word, first && index == 0) }
                        }
                    }
                }
                "Metaspace" -> {
                    val replacement = node["replacement"]?.jsonPrimitive?.content?.firstOrNull() ?: SPACE
                    // Старые файлы пишут add_prefix_space, новые — prepend_scheme.
                    val prepend = when (node["prepend_scheme"]?.jsonPrimitive?.content) {
                        "always" -> Prepend.ALWAYS
                        "first" -> Prepend.FIRST
                        "never" -> Prepend.NEVER
                        else -> if (node["add_prefix_space"]?.jsonPrimitive?.booleanOrNull == false) {
                            Prepend.NEVER
                        } else {
                            Prepend.ALWAYS
                        }
                    }
                    metaspaceSplit(replacement, prepend, node["split"]?.jsonPrimitive?.booleanOrNull ?: true)
                }
                "WhitespaceSplit" -> { text, _ -> text.split(WHITESPACE).filter { it.isNotEmpty() } }
                "ByteLevel" -> {
                    require(node["use_regex"]?.jsonPrimitive?.booleanOrNull != false) { "ByteLevel without regex" }
                    byteLevelSplit(node["add_prefix_space"]?.jsonPrimitive?.booleanOrNull ?: false)
                }
                else -> throw IllegalArgumentException("pre_tokenizer $type")
            }
        }

        /** Пробелы — в ▁, и слова режутся перед каждым ▁: так их и учили в SentencePiece. */
        private fun metaspaceSplit(replacement: Char, prepend: Prepend, split: Boolean): (String, Boolean) -> List<String> =
            split@{ text, first ->
                // Пустой кусок (пробел между двумя служебными словами после Strip) — ничего,
                // а не одинокий ▁.
                if (text.isEmpty()) return@split emptyList()
                var spaced = text.replace(' ', replacement)
                val add = prepend == Prepend.ALWAYS || (prepend == Prepend.FIRST && first)
                if (add && !spaced.startsWith(replacement)) spaced = replacement + spaced
                if (!split) {
                    listOf(spaced)
                } else {
                    val words = ArrayList<String>()
                    var from = 0
                    for (i in 1 until spaced.length) {
                        if (spaced[i] == replacement) {
                            words += spaced.substring(from, i)
                            from = i
                        }
                    }
                    if (from < spaced.length) words += spaced.substring(from)
                    words
                }
            }

        /** Разбивка GPT-2: регулярка по словам, потом каждый байт — в свой печатный знак. */
        private fun byteLevelSplit(prefixSpace: Boolean): (String, Boolean) -> List<String> = { text, _ ->
            val spaced = if (prefixSpace && !text.startsWith(' ')) " $text" else text
            buildList {
                spaced.eachMatch(GPT2_SPLIT) { match ->
                    val bytes = match.value.toByteArray(Charsets.UTF_8)
                    add(String(CharArray(bytes.size) { BYTE_TO_UNICODE[bytes[it].toInt() and 0xFF] }))
                }
            }
        }

        /** Обёртка из служебных слов вокруг текста. Пустая — текст идёт как есть. */
        private fun template(json: JsonElement?, added: Map<String, Int>): List<Int> {
            if (json == null || json is JsonNull) return listOf(TEXT)
            val node = json.jsonObject
            return when (val type = node.type()) {
                "TemplateProcessing" -> {
                    val specials = node["special_tokens"]?.jsonObject.orEmpty()
                    node.getValue("single").jsonArray.flatMap { item ->
                        val entry = item.jsonObject
                        val special = entry["SpecialToken"]?.jsonObject
                        if (special == null) {
                            listOf(TEXT)
                        } else {
                            val name = special.getValue("id").jsonPrimitive.content
                            specials[name]?.jsonObject?.get("ids")?.jsonArray?.map { it.jsonPrimitive.int }
                                ?: listOfNotNull(added[name])
                        }
                    }
                }
                "RobertaProcessing", "BertProcessing" -> {
                    val cls = node.getValue("cls").jsonArray[1].jsonPrimitive.int
                    val sep = node.getValue("sep").jsonArray[1].jsonPrimitive.int
                    listOf(cls, TEXT, sep)
                }
                // Эта часть правит только смещения в строке, номеров она не трогает.
                "ByteLevel" -> listOf(TEXT)
                "Sequence" -> node.getValue("processors").jsonArray
                    .map { template(it, added) }
                    .lastOrNull { it != listOf(TEXT) } ?: listOf(TEXT)
                else -> throw IllegalArgumentException("post_processor $type")
            }
        }

        private val WHITESPACE = Regex("\\s+")

        // Пробельный знак — как `\s` в Rust, на котором написан токенизатор HuggingFace: с
        // юникодными пробелами. У `\s` Java их нет, а у Android есть — пишем набор явно.
        private const val WS = "\\t\\n\\x0B\\f\\r\\x85\\p{Z}"
        private val GPT2_SPLIT = Regex(
            "'s|'t|'re|'ve|'m|'ll|'d| ?\\p{L}+| ?\\p{N}+| ?[^$WS\\p{L}\\p{N}]+|[$WS]+(?![^$WS])|[$WS]+",
        )

        /** Байт → печатный знак, как в GPT-2: печатные байты остаются собой, прочие сдвигаются за 255. */
        private val BYTE_TO_UNICODE: CharArray = CharArray(256).also { table ->
            val printable = ('!'.code..'~'.code) + ('¡'.code..'¬'.code) + ('®'.code..'ÿ'.code)
            var shifted = 0
            for (byte in 0..255) {
                table[byte] = if (byte in printable) byte.toChar() else (256 + shifted++).toChar()
            }
        }

        private val UNICODE_TO_BYTE: Map<Char, Int> =
            BYTE_TO_UNICODE.withIndex().associate { (byte, char) -> char to byte }
    }
}

private enum class Prepend { ALWAYS, FIRST, NEVER }

/** Модель токенизатора: одно слово — в номера кусков. */
private interface Pieces {
    val unk: Int
    fun encode(word: String, out: MutableList<Int>)
    fun piece(id: Int): String?
    fun id(piece: String): Int?
}

/**
 * Unigram: из всех способов порезать слово на куски словаря берём самый вероятный (Витерби).
 * Повторяет HuggingFace до мелочей — номера должны совпасть с теми, на которых модель учили:
 * знак без куска длиной в один знак становится «не знаю» со штрафом, подряд идущие «не знаю»
 * склеиваются в одно, при равенстве остаётся найденный раньше, то есть более короткий кусок.
 */
private class Unigram(
    pieces: Array<String>,
    private val scores: FloatArray,
    override val unk: Int,
    /** Куски для вывода; у SentencePiece служебные из разбора убраны, а напечатать их надо. */
    private val shown: Array<String> = pieces,
) : Pieces {
    private val ids = HashMap<String, Int>(pieces.size * 2).apply {
        pieces.forEachIndexed { id, piece -> if (piece.isNotEmpty()) putIfAbsent(piece, id) }
    }
    private val longest = pieces.maxOfOrNull { it.length } ?: 1
    private val unkScore = (scores.minOrNull() ?: 0f) - 10f

    override fun piece(id: Int): String? = shown.getOrNull(id)

    override fun id(piece: String): Int? = ids[piece]

    override fun encode(word: String, out: MutableList<Int>) {
        val n = word.length
        val score = FloatArray(n + 1)
        val from = IntArray(n + 1) { -1 }
        val token = IntArray(n + 1)
        from[0] = 0
        var start = 0
        while (start < n) {
            val step = Character.charCount(word.codePointAt(start))
            if (from[start] >= 0) {
                var single = false
                for (end in start + 1..minOf(n, start + longest)) {
                    val id = ids[word.substring(start, end)] ?: continue
                    val candidate = score[start] + scores[id]
                    if (from[end] < 0 || candidate > score[end]) {
                        score[end] = candidate
                        from[end] = start
                        token[end] = id
                    }
                    if (end - start == step) single = true
                }
                if (!single) {
                    val end = start + step
                    val candidate = score[start] + unkScore
                    if (from[end] < 0 || candidate > score[end]) {
                        score[end] = candidate
                        from[end] = start
                        token[end] = unk
                    }
                }
            }
            start += step
        }
        val path = ArrayList<Int>()
        var at = n
        while (at > 0) {
            val id = token[at]
            if (!(id == unk && path.lastOrNull() == unk)) path += id
            at = from[at]
        }
        for (i in path.indices.reversed()) out += path[i]
    }
}

/**
 * Куски SentencePiece под номерами словаря fairseq: `<s> <pad> </s> <unk>`, за ними строки
 * `dict.txt` по порядку, в конце `<mask>`. Куска нет в словаре — он «не знаю».
 */
private class Fairseq(private val inner: Unigram, dict: List<String>) : Pieces {
    private val pieces: Array<String> = (listOf("<s>", "<pad>", "</s>", "<unk>") +
        dict.mapNotNull { line -> line.substringBefore(' ').takeIf { it.isNotEmpty() } } + "<mask>").toTypedArray()
    private val ids = HashMap<String, Int>(pieces.size * 2).apply {
        pieces.forEachIndexed { id, piece -> putIfAbsent(piece, id) }
    }
    override val unk = UNK
    val specials = setOf(BOS, PAD, EOS, UNK, pieces.lastIndex)

    override fun piece(id: Int): String? = pieces.getOrNull(id)

    override fun id(piece: String): Int? = ids[piece]

    override fun encode(word: String, out: MutableList<Int>) {
        val own = ArrayList<Int>()
        inner.encode(word, own)
        for (id in own) out += inner.piece(id)?.let { ids[it] } ?: UNK
    }

    companion object {
        const val BOS = 0
        const val PAD = 1
        const val EOS = 2
        const val UNK = 3
    }
}

/** BPE: слово по знакам, и пары склеиваются в порядке слияний, пока есть что склеивать. */
private class Bpe(
    private val vocab: Map<String, Int>,
    merges: List<String>,
    override val unk: Int,
) : Pieces {
    private val ranks = HashMap<String, Int>(merges.size * 2).apply {
        merges.forEachIndexed { rank, merge -> putIfAbsent(merge, rank) }
    }
    private val pieces = HashMap<Int, String>(vocab.size * 2).apply {
        vocab.forEach { (piece, id) -> put(id, piece) }
    }
    private val cache = HashMap<String, List<Int>>()

    override fun piece(id: Int): String? = pieces[id]

    override fun id(piece: String): Int? = vocab[piece]

    override fun encode(word: String, out: MutableList<Int>) {
        out += cache.getOrPut(word) {
            var parts = ArrayList<String>()
            var i = 0
            while (i < word.length) {
                val step = Character.charCount(word.codePointAt(i))
                parts += word.substring(i, i + step)
                i += step
            }
            while (parts.size > 1) {
                var best = -1
                var bestRank = Int.MAX_VALUE
                for (j in 0 until parts.size - 1) {
                    val rank = ranks[parts[j] + " " + parts[j + 1]] ?: continue
                    if (rank < bestRank) {
                        bestRank = rank
                        best = j
                    }
                }
                if (best < 0) break
                val left = parts[best]
                val right = parts[best + 1]
                val merged = ArrayList<String>(parts.size)
                var j = 0
                while (j < parts.size) {
                    if (j < parts.size - 1 && parts[j] == left && parts[j + 1] == right) {
                        merged += left + right
                        j += 2
                    } else {
                        merged += parts[j]
                        j++
                    }
                }
                parts = merged
            }
            parts.mapNotNull { vocab[it] ?: unk.takeIf { id -> id >= 0 } }
        }
    }
}

/** Предложение на входе — тысячи знаков ([Corrector]), и нормализация его почти не меняет. */
private const val MAX_NORMALIZED = 1 shl 16

/**
 * Таблица замен SentencePiece: двойной массив-трие по байтам UTF-8 и строки замен за ним.
 * Разбор повторяет HuggingFace (spm_precompiled): сначала пробуем графему целиком — в таблице
 * бывают и сочетания с диакритикой, — потом по одному знаку. Нет замены — знак остаётся собой.
 */
private class Charsmap(blob: ByteArray) {
    private val trie: IntArray
    private val normalized: ByteArray

    init {
        val buffer = java.nio.ByteBuffer.wrap(blob).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        val size = buffer.int
        // Длина трие — из файла модели: заявлено больше, чем в нём есть, — файл битый. Без этой
        // проверки IntArray на 2 ГБ даёт OutOfMemoryError, а его проверка текста не ловит.
        require(size in 0..buffer.remaining()) { "charsmap size $size" }
        trie = IntArray(size / 4) { buffer.int }
        normalized = blob.copyOfRange(4 + size, blob.size)
    }

    fun normalize(text: String): String {
        val out = StringBuilder(text.length)
        val graphemes = BreakIterator.getCharacterInstance(Locale.ROOT).apply { setText(text) }
        var from = graphemes.first()
        var to = graphemes.next()
        while (to != BreakIterator.DONE) {
            val grapheme = text.substring(from, to)
            val bytes = grapheme.toByteArray(Charsets.UTF_8)
            val whole = if (bytes.size < 6) transform(bytes) else null
            if (whole != null) {
                out.append(whole)
            } else {
                var i = 0
                while (i < grapheme.length) {
                    val step = Character.charCount(grapheme.codePointAt(i))
                    val char = grapheme.substring(i, i + step)
                    out.append(transform(char.toByteArray(Charsets.UTF_8)) ?: char)
                    i += step
                }
            }
            require(out.length <= MAX_NORMALIZED) { "charsmap output" }
            from = to
            to = graphemes.next()
        }
        return out.toString()
    }

    /** Замена для куска: первое (кратчайшее) совпадение в трие, как у HuggingFace. */
    private fun transform(key: ByteArray): String? {
        var node = 0
        var unit = trie[node]
        node = node xor offset(unit)
        for (byte in key) {
            val c = byte.toInt() and 0xFF
            if (c == 0) break
            node = node xor c
            if (node !in trie.indices) return null
            unit = trie[node]
            if (label(unit) != c) return null
            node = node xor offset(unit)
            if (unit ushr 8 and 1 == 1) {
                val start = trie[node] and 0x7FFFFFFF
                var end = start
                while (end < normalized.size && normalized[end] != 0.toByte()) end++
                return String(normalized, start, end - start, Charsets.UTF_8)
            }
        }
        return null
    }

    private fun label(unit: Int): Int = unit and (Int.MIN_VALUE or 0xFF)

    private fun offset(unit: Int): Int = (unit ushr 10) shl ((unit and (1 shl 9)) ushr 6)
}

/**
 * Читатель protobuf ровно настолько, насколько нужен `.model`: поля varint, 32-битные и
 * с длиной. Значение varint и 32-битного поля — Long, поля с длиной — ByteArray.
 */
private class Proto(private val bytes: ByteArray) {
    private var at = 0

    fun forEach(action: (Int, Any) -> Unit) {
        while (at < bytes.size) {
            val key = varint()
            val field = (key ushr 3).toInt()
            when ((key and 7).toInt()) {
                0 -> action(field, varint())
                1 -> {
                    var value = 0L
                    for (i in 0 until 8) value = value or ((bytes[at + i].toLong() and 0xFF) shl (8 * i))
                    at += 8
                    action(field, value)
                }
                2 -> {
                    val length = varint().toInt()
                    action(field, bytes.copyOfRange(at, at + length))
                    at += length
                }
                5 -> {
                    var value = 0L
                    for (i in 0 until 4) value = value or ((bytes[at + i].toLong() and 0xFF) shl (8 * i))
                    at += 4
                    action(field, value)
                }
                else -> throw IllegalArgumentException("protobuf wire type")
            }
        }
    }

    private fun varint(): Long {
        var result = 0L
        var shift = 0
        while (true) {
            val byte = bytes[at++].toInt()
            result = result or ((byte and 0x7F).toLong() shl shift)
            if (byte and 0x80 == 0) return result
            shift += 7
        }
    }
}
