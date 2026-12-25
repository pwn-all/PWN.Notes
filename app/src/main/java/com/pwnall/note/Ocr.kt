package com.pwnall.note

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.net.Uri
import androidx.core.graphics.scale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * Текст на снимке своей моделью: PP-OCRv5 через тот же ONNX Runtime, что привезло распознавание речи ([Ort]).
 * Два шага, как у PaddleOCR: поиск строк (DB — карта вероятности «здесь текст») и чтение каждой строки (CTC).
 * Всё считает процессор телефона; снимок никуда не уходит.
 */

private const val DET = "det.onnx"
private const val DET_YML = "det.yml"
private const val REC = "rec.onnx"
private const val REC_YML = "rec.yml"

/** Больше `inference.yml` у моделей каталога не бывает: самый длинный словарь — 150 КБ. */
private const val MAX_YML_BYTES = 4L * 1024 * 1024

/** Сторона снимка для поиска строк. 960 PaddleOCR берёт для обучения; мелкий текст документа на нём теряется. */
private const val DET_MAX_SIDE = 1600

/** Строка уходит в чтение этой высоты, шириной по пропорции — так модель учили. */
private const val REC_HEIGHT = 48
private const val REC_MIN_WIDTH = 320
private const val REC_MAX_WIDTH = 3200

/** Меньше — это не строка, а соринка на карте вероятностей. */
private const val MIN_BOX = 3

private val DET_MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
private val DET_STD = floatArrayOf(0.229f, 0.224f, 0.225f)
private val REC_MEAN = floatArrayOf(0.5f, 0.5f, 0.5f)
private val REC_STD = floatArrayOf(0.5f, 0.5f, 0.5f)

/** Куда кладём модель чтения текста. Она одна, как и у диктовки. */
fun ocrDir(context: Context): File = File(context.filesDir, "ocr-model")

/** Имя установленной модели чтения: [modelName]. */
fun ocrName(context: Context, prefs: Prefs): String? = modelName(ocrDir(context), prefs.ocrModel)

private fun ocrStaged(context: Context): File = File(context.filesDir, "ocr-model.new")

/** Стоит ли модель на месте: выбор в настройках мог пережить очистку данных. */
fun ocrInstalled(context: Context, prefs: Prefs): Boolean =
    !prefs.ocrModel.isNullOrEmpty() && listOf(DET, REC, REC_YML).all { File(ocrDir(context), it).isFile }

/** Убирает недособранную модель: установку могли оборвать вместе с процессом. */
fun dropStagedOcr(context: Context) {
    ocrStaged(context).deleteRecursively()
    dropReplaced(ocrDir(context))
}

/** Убирает модель с диска. */
fun removeOcr(context: Context) {
    dropStagedModels(context)
    ocrDir(context).deleteRecursively()
}

/** Пороги поиска строк из `inference.yml` (DBPostProcess). Чего там нет — как у PP-OCRv5. */
internal data class DetParams(
    val thresh: Float = 0.3f,
    val boxThresh: Float = 0.6f,
    val unclip: Float = 1.5f,
    val maxCandidates: Int = 1000,
)

internal fun ocrDetParams(yml: String?): DetParams {
    fun number(key: String) = yml?.let { Regex("""(?m)^[ \t]*$key:\s*([0-9.]+)[ \t]*$""").find(it) }
        ?.groupValues?.get(1)?.toFloatOrNull()
    // Файл приносит человек: число мимо разумного — значение по умолчанию, а не пустой результат.
    val base = DetParams()
    return DetParams(
        thresh = number("thresh")?.takeIf { it > 0f && it < 1f } ?: base.thresh,
        boxThresh = number("box_thresh")?.takeIf { it > 0f && it < 1f } ?: base.boxThresh,
        unclip = number("unclip_ratio")?.takeIf { it in 1f..4f } ?: base.unclip,
        maxCandidates = number("max_candidates")?.toInt()?.takeIf { it in 1..5000 } ?: base.maxCandidates,
    )
}

/** `model_name` из `inference.yml`. */
internal fun ocrModelName(yml: String): String? = Regex("""(?m)^[ \t]*model_name:\s*(\S+)""").find(yml)?.groupValues?.get(1)

/**
 * Словарь чтения: список `character_dict` из `inference.yml`, по знаку в строке. Кавычки — одинарные YAML, как
 * их пишет PaddleX (`''''` — это `'`).
 *
 * shortcut: двойные кавычки с экранированием (`"　"`) не разбираются — в моделях каталога их нет; появятся у
 * своей модели — разбирать полноценным YAML.
 */
internal fun ocrDictionary(yml: String): List<String> = yml.lineSequence()
    .dropWhile { it.trim() != "character_dict:" }
    .drop(1)
    .map { ENTRY.matchEntire(it)?.groupValues?.get(1) }
    .takeWhile { it != null }
    .map { value ->
        value!!
        if (value.length >= 2 && value.first() == '\'' && value.last() == '\'') {
            value.substring(1, value.length - 1).replace("''", "'")
        } else {
            value
        }
    }
    .toList()

private val ENTRY = Regex("""^\s*- (.*)""")

/**
 * Номера лучших знаков по шагам — в текст (CTC): ноль — пропуск, повтор подряд — один знак. Классов на два больше
 * словаря — последний из них пробел (`use_space_char`), на один — пробела нет.
 */
internal fun ctcText(best: IntArray, classes: Int, chars: List<String>): String {
    val table = if (classes == chars.size + 2) chars + " " else chars
    val out = StringBuilder()
    var previous = 0
    for (k in best) {
        if (k != 0 && k != previous && k - 1 < table.size) out.append(table[k - 1])
        previous = k
    }
    return out.toString().trim()
}

/** Прямоугольник строки в точках той картинки, по которой искали. */
internal data class TextBox(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val centerY: Float get() = (top + bottom) / 2
    val height: Float get() = bottom - top
}

/**
 * Строки на карте вероятностей [prob] (`width × height`, построчно): связные пятна выше порога, их средняя
 * вероятность не ниже [DetParams.boxThresh], и каждое раздвинуто на `площадь × unclip / периметр`, как в DB —
 * модель учили на ужатых строках.
 *
 * shortcut: прямоугольник по осям, а не повёрнутый (`minAreaRect` PaddleOCR): строка, наклонённая сильнее
 * нескольких градусов, читается с лишним фоном и хуже. Понадобится — повёрнутый прямоугольник по выпуклой оболочке.
 */
internal fun textBoxes(prob: FloatArray, width: Int, height: Int, params: DetParams): List<TextBox> {
    require(width > 0 && height > 0 && prob.size >= width * height)
    val seen = BooleanArray(width * height)
    val queue = IntArray(width * height)
    val boxes = ArrayList<TextBox>()
    for (start in 0 until width * height) {
        if (seen[start] || prob[start] <= params.thresh) continue
        var head = 0
        var tail = 0
        fun visit(i: Int) {
            if (!seen[i] && prob[i] > params.thresh) {
                seen[i] = true
                queue[tail++] = i
            }
        }
        visit(start)
        var minX = width
        var minY = height
        var maxX = -1
        var maxY = -1
        var sum = 0.0
        while (head < tail) {
            val i = queue[head++]
            val x = i % width
            val y = i / width
            sum += prob[i]
            minX = min(minX, x)
            maxX = max(maxX, x)
            minY = min(minY, y)
            maxY = max(maxY, y)
            if (x > 0) visit(i - 1)
            if (x < width - 1) visit(i + 1)
            if (y > 0) visit(i - width)
            if (y < height - 1) visit(i + width)
        }
        val w = maxX - minX + 1
        val h = maxY - minY + 1
        if (min(w, h) < MIN_BOX || sum / tail < params.boxThresh) continue
        val grow = w * h * params.unclip / (2f * (w + h))
        boxes += TextBox(
            (minX - grow).coerceAtLeast(0f),
            (minY - grow).coerceAtLeast(0f),
            (maxX + 1 + grow).coerceAtMost(width.toFloat()),
            (maxY + 1 + grow).coerceAtMost(height.toFloat()),
        )
        if (boxes.size >= params.maxCandidates) break
    }
    return boxes
}

/** Строки сверху вниз, в строке — слева направо: соседи по высоте, чьи середины ближе половины высоты. */
internal fun readingOrder(boxes: List<TextBox>): List<List<TextBox>> {
    val rows = ArrayList<Pair<Float, MutableList<TextBox>>>()
    for (box in boxes.sortedBy { it.centerY }) {
        val last = rows.lastOrNull()
        if (last != null && abs(box.centerY - last.first) < box.height / 2) last.second += box
        else rows += box.centerY to mutableListOf(box)
    }
    return rows.map { (_, row) -> row.sortedBy { it.left } }
}

/** Куски одной строки в текст. Арабский, персидский, урду читаются справа налево — их куски идут в обратном порядке. */
internal fun rowText(parts: List<String>): String {
    val strong = parts.joinToString("").map { Character.getDirectionality(it) }
    val rtl = strong.count { it == Character.DIRECTIONALITY_RIGHT_TO_LEFT || it == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC }
    val ltr = strong.count { it == Character.DIRECTIONALITY_LEFT_TO_RIGHT }
    return (if (rtl > ltr) parts.asReversed() else parts).filter { it.isNotBlank() }.joinToString(" ")
}

/**
 * Пиксели ARGB в тензор 1×3×H×W так, как его готовит PaddleOCR: каналы в порядке BGR, `(x / 255 − mean) / std`,
 * а справа до [outWidth] — нули (строка короче ширины, которую ждёт чтение).
 */
internal fun chw(pixels: IntArray, width: Int, height: Int, mean: FloatArray, std: FloatArray, outWidth: Int = width): FloatArray {
    val plane = outWidth * height
    val out = FloatArray(3 * plane)
    for (y in 0 until height) {
        for (x in 0 until width) {
            val color = pixels[y * width + x]
            val at = y * outWidth + x
            out[at] = ((color and 0xFF) / 255f - mean[0]) / std[0]
            out[plane + at] = ((color shr 8 and 0xFF) / 255f - mean[1]) / std[1]
            out[2 * plane + at] = ((color shr 16 and 0xFF) / 255f - mean[2]) / std[2]
        }
    }
    return out
}

private fun Bitmap.pixels(): IntArray = IntArray(width * height).also { getPixels(it, 0, width, 0, 0, width, height) }

/** Прогон с одним входом и одним выходом; тензоры освобождаются здесь же. */
private inline fun <T> infer(session: Long, data: FloatArray, shape: LongArray, read: (Long) -> T): T {
    val input = Ort.tensorFloat(data, shape)
    try {
        val output = Ort.run(session, Ort.inputs(session).take(1).toTypedArray(), longArrayOf(input), Ort.outputs(session).take(1).toTypedArray()).single()
        try {
            return read(output)
        } finally {
            Ort.release(output)
        }
    } finally {
        Ort.release(input)
    }
}

/** Открытая модель: поиск строк и чтение. Память — пока не закрыли. */
internal class OcrEngine private constructor(
    private val det: Long,
    private val rec: Long,
    private val chars: List<String>,
    private val params: DetParams,
) : Closeable {

    /** Весь текст снимка: строки через перевод строки. [alive] — проверка между строками, чтобы бросить на полпути. */
    fun read(bitmap: Bitmap, alive: () -> Boolean = { true }): String {
        val scale = min(1f, DET_MAX_SIDE / max(bitmap.width, bitmap.height).toFloat())
        val w = max(32, (bitmap.width * scale / 32).roundToInt() * 32)
        val h = max(32, (bitmap.height * scale / 32).roundToInt() * 32)
        val small = bitmap.scale(w, h)
        val pixels = small.pixels()
        if (small !== bitmap) small.recycle()
        val prob = infer(det, chw(pixels, w, h, DET_MEAN, DET_STD), longArrayOf(1, 3, h.toLong(), w.toLong())) { Ort.floats(it) }
        val sx = bitmap.width / w.toFloat()
        val sy = bitmap.height / h.toFloat()
        val lines = ArrayList<String>()
        for (row in readingOrder(textBoxes(prob, w, h, params))) {
            val parts = row.map { box ->
                if (!alive()) return lines.joinToString("\n")
                line(bitmap, (box.left * sx).toInt(), (box.top * sy).toInt(), ceil(box.right * sx).toInt(), ceil(box.bottom * sy).toInt())
            }
            rowText(parts).takeIf { it.isNotBlank() }?.let(lines::add)
        }
        return lines.joinToString("\n")
    }

    private fun line(bitmap: Bitmap, left: Int, top: Int, right: Int, bottom: Int): String {
        val l = left.coerceIn(0, bitmap.width - 1)
        val t = top.coerceIn(0, bitmap.height - 1)
        val cw = right.coerceAtMost(bitmap.width) - l
        val ch = bottom.coerceAtMost(bitmap.height) - t
        if (cw < 2 || ch < 2) return ""
        // Строка стоит торчком (подпись на корешке, вертикальный текст) — кладём её, как PaddleOCR: на 90° влево.
        val crop = if (ch >= cw * 1.5f) {
            Bitmap.createBitmap(bitmap, l, t, cw, ch, Matrix().apply { postRotate(-90f) }, true)
        } else {
            Bitmap.createBitmap(bitmap, l, t, cw, ch)
        }
        val width = ceil(REC_HEIGHT * crop.width / crop.height.toFloat()).toInt().coerceIn(1, REC_MAX_WIDTH)
        val scaled = crop.scale(width, REC_HEIGHT)
        if (crop !== bitmap && crop !== scaled) crop.recycle()
        val pixels = scaled.pixels()
        // Строка во весь снимок и уже нужной высоты — система вернула сам снимок: его ещё читать дальше.
        if (scaled !== bitmap) scaled.recycle()
        val padded = max(REC_MIN_WIDTH, width)
        val data = chw(pixels, width, REC_HEIGHT, REC_MEAN, REC_STD, padded)
        val (best, classes) = infer(rec, data, longArrayOf(1, 3, REC_HEIGHT.toLong(), padded.toLong())) {
            Ort.argmax(it) to Ort.shape(it).last().toInt()
        }
        return ctcText(best, classes, chars)
    }

    override fun close() {
        Ort.close(det)
        Ort.close(rec)
    }

    companion object {
        private val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)

        /** null — рантайма нет или словарь пуст. Битая модель — исключение ORT. */
        fun open(dir: File): OcrEngine? {
            if (!Ort.ready) return null
            val chars = ocrDictionary(File(dir, REC_YML).readText()).ifEmpty { return null }
            val params = ocrDetParams(File(dir, DET_YML).takeIf { it.isFile }?.readText())
            val det = Ort.open(File(dir, DET).absolutePath, threads)
            val rec = try {
                Ort.open(File(dir, REC).absolutePath, threads)
            } catch (e: Exception) {
                Ort.close(det)
                throw e
            }
            return OcrEngine(det, rec, chars, params)
        }
    }
}

/** Модель с диска. null — не поставлена или не открылась. Открывается на одно вложение: держать два десятка мегабайт между нажатиями незачем. */
internal fun openOcr(context: Context, prefs: Prefs): OcrEngine? =
    if (!ocrInstalled(context, prefs)) null else runCatching { OcrEngine.open(ocrDir(context)) }.getOrNull()

/**
 * Что делает файл модели: поиск строк выдаёт карту (ранг 4), чтение — шаги со знаками (ранг 3). Так узнаются
 * файлы не из каталога: имена у всех `inference.onnx`. null — не модель PaddleOCR или не открылась.
 */
private fun probe(file: File): Int? = runCatching {
    val session = Ort.open(file.absolutePath, 1)
    try {
        listOf(longArrayOf(1, 3, 64, 64), longArrayOf(1, 3, REC_HEIGHT.toLong(), REC_MIN_WIDTH.toLong())).firstNotNullOfOrNull { shape ->
            runCatching {
                val size = shape.fold(1L) { a, b -> a * b }.toInt()
                infer(session, FloatArray(size), shape) { Ort.shape(it) }
            }.getOrNull()?.size?.takeIf { it == 4 || it == 3 }
        }
    } finally {
        Ort.close(session)
    }
}.getOrNull()

/** Классов у чтения: под словарь их должно быть на один-два больше. */
private fun classes(file: File): Int? = runCatching {
    val session = Ort.open(file.absolutePath, 1)
    try {
        val shape = longArrayOf(1, 3, REC_HEIGHT.toLong(), REC_MIN_WIDTH.toLong())
        infer(session, FloatArray(3 * REC_HEIGHT * REC_MIN_WIDTH), shape) { Ort.shape(it).last().toInt() }
    } finally {
        Ort.close(session)
    }
}.getOrNull()

/**
 * Копирует выбранные файлы модели внутрь и возвращает её имя: репозиторий чтения из каталога или имя файла. null —
 * среди файлов нет целой модели: поиска строк, чтения и словаря к нему.
 *
 * `inference.onnx` узнаётся по SHA-256 из каталога ([OCR_DETECTOR], [OCR_DETECTOR_TINY], [OCR_READERS]), чужой — пробным прогоном
 * ([probe]); `inference.yml` — по своему содержимому. Словарь обязан подходить к чтению: у модели из каталога —
 * по `model_name`, у любой — по числу классов.
 */
suspend fun installOcr(context: Context, files: List<Uri>, onProgress: (Float) -> Unit = {}): String? =
    installing { installOcrFrom(context, picked(context, files), onProgress) }

/** То же из файлов, которые уже под рукой: выбранных человеком или распакованных из архива модели. */
internal suspend fun installOcrFrom(
    context: Context,
    sources: List<Picked>,
    onProgress: (Float) -> Unit = {},
): String? = withContext(Dispatchers.IO) {
    if (!Ort.ready) return@withContext null
    val staging = ocrStaged(context).apply {
        deleteRecursively()
        mkdirs()
    }
    val result = runCatching {
        val total = sources.sumOf { it.size }
        var done = 0L
        // Скопированный файл, его SHA-256 и имя, под которым его скачали.
        val models = ArrayList<Triple<File, String, String>>()
        var detYml: String? = null
        var recYml: String? = null
        sources.forEachIndexed { index, source ->
            val lower = source.name.lowercase()
            when {
                lower.endsWith(".onnx") -> source.open()?.use { input ->
                    val hashing = Hashing(input)
                    val file = File(staging, "$index.onnx")
                    file.outputStream().use { counting(hashing, done, total, { isActive }, onProgress).copyTo(it, CHUNK) }
                    models += Triple(file, hashing.hex(), source.name)
                }
                lower.endsWith(".yml") || lower.endsWith(".yaml") -> {
                    val text = source.open()?.use {
                        UnpackBudget(MAX_YML_BYTES).counted(it).readBytes().decodeToString()
                    }.orEmpty()
                    when {
                        "DBPostProcess" in text -> detYml = text
                        "CTCLabelDecode" in text -> recYml = text
                    }
                }
            }
            if (!isActive) return@runCatching null
            done += source.size
        }
        val dictionary = recYml ?: return@runCatching null
        val detectors = setOf(OCR_DETECTOR.sha256, OCR_DETECTOR_TINY.sha256)
        val det = models.firstOrNull { it.second in detectors } ?: models.firstOrNull { probe(it.first) == 4 }
        val reader = models.firstNotNullOfOrNull { model -> OCR_READERS.firstOrNull { it.sha256 == model.second }?.let { model to it } }
        val rec = reader?.first ?: models.firstOrNull { it !== det && probe(it.first) == 3 }
        if (det == null || rec == null || det === rec) return@runCatching null
        // Словарь не от этого чтения — номера знаков стали бы чужими буквами.
        if (reader != null && ocrModelName(dictionary) != reader.second.modelName) return@runCatching null
        val chars = ocrDictionary(dictionary)
        if (classes(rec.first) !in setOf(chars.size + 1, chars.size + 2)) return@runCatching null
        check(det.first.renameTo(File(staging, DET)) && rec.first.renameTo(File(staging, REC)))
        File(staging, REC_YML).writeText(dictionary)
        detYml?.let { File(staging, DET_YML).writeText(it) }
        models.forEach { it.first.delete() }
        writeHashes(staging, mapOf(DET to det.second, REC to rec.second))
        // Имя из каталога — только паре из каталога: с чужим поиском строк это уже своя модель.
        (reader?.second?.repo?.takeIf { det.second in detectors } ?: rec.third.substringBeforeLast('.'))
            .also { File(staging, MODEL_NAME).writeText(it) }
    }.getOrNull()
    val dir = ocrDir(context)
    if (result == null || !isActive || !replaceModel(dir, staging)) {
        staging.deleteRecursively()
        return@withContext null
    }
    // Имя — вместе с заменой, без точки отмены между ними: иначе новая модель числилась бы прежней.
    result.also { Prefs(context).ocrModel = it }
}
