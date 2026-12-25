package com.pwnall.note

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaRecorder
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineDolphinModelConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineMoonshineModelConfig
import com.k2fsa.sherpa.onnx.OfflineNemoEncDecCtcModelConfig
import com.k2fsa.sherpa.onnx.OfflineOmnilingualAsrCtcModelConfig
import com.k2fsa.sherpa.onnx.OfflineParaformerModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineNeMoCtcModelConfig
import com.k2fsa.sherpa.onnx.OnlineParaformerModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineToneCtcModelConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import com.k2fsa.sherpa.onnx.OnlineZipformer2CtcModelConfig
import org.apache.commons.compress.archivers.ArchiveInputStream
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.zip.ZipArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.io.InterruptedIOException
import java.nio.ByteBuffer
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Распознавание речи своей моделью, движком sherpa-onnx. Веса приложение не везёт: папку с
 * моделью выбирают в настройках, и файлы копируются внутрь — движок открывает обычные пути,
 * а не `content://`.
 *
 * Всё локально: ни диктовка, ни расшифровка записи никуда не ходят и разрешения на сеть у
 * приложения нет.
 */

/** Частота, на которой работают все модели sherpa-onnx: другого звука они не принимают. */
const val MODEL_RATE = 16_000

/** Потоков на разбор. Два — компромисс: четыре греют телефон, а быстрее почти не становится. */
private const val THREADS = 2

/** Через сколько секунд речи непотоковая модель показывает предпросмотр надиктованного. */
private const val PREVIEW_SECONDS = 3

/** Докуда растёт окно предпросмотра. Дальше разобранное начало закрепляем и окно начинаем заново. */
private const val WINDOW_SECONDS = 12

/**
 * Whisper слышит полминуты: остальное sherpa-onnx отбрасывает молча, и расшифровка выглядела бы целой. Длиннее —
 * по кускам ([speechPieces]), с запасом до его предела в 29,5 секунды.
 */
private const val WHISPER_SECONDS = 28

/** Языки многоязычных моделей Whisper. Кантонский (yue) знает только третья большая — его определит сама. */
private val WHISPER_LANGUAGES = (
    "en zh de es ru ko fr ja pt tr pl ca nl ar sv it id hi fi vi he uk el ms cs ro da hu ta no th ur hr bg lt la mi ml cy sk te fa lv " +
        "bn sr az sl kn et mk br eu is hy ne mn bs kk sq sw gl mr pa si km sn yo so af oc ka be tg sd gu am yi lo uz fo ht ps tk nn mt " +
        "sa lb my bo tl mg as tt haw ln ha ba jw su"
    ).split(' ').toSet()

/** Те же языки под именами Android: прежние коды Java и свои у норвежского, филиппинского и яванского. */
private val WHISPER_NAMES = mapOf("in" to "id", "iw" to "he", "ji" to "yi", "nb" to "no", "fil" to "tl", "jv" to "jw")

/**
 * Язык диктовки [code] для Whisper; не знает такого — пусто, определит сам. Незнакомый код sherpa-onnx принимает за
 * ошибку программы и закрывает весь процесс (`exit`), мимо любого `catch`.
 */
internal fun whisperLanguage(code: String?): String {
    val base = code.orEmpty().substringBefore('-').lowercase()
    return (WHISPER_NAMES[base] ?: base).takeIf { it in WHISPER_LANGUAGES }.orEmpty()
}

/** Куда кладём выбранную модель. Она одна: вторую держать негде и незачем. */
fun modelDir(context: Context): File = File(context.filesDir, "stt-model")

/** Имя установленной модели диктовки: [modelName]. */
fun sttName(context: Context, prefs: Prefs): String? = modelName(modelDir(context), prefs.sttModel)

/**
 * Имя модели, что лежит в [dir]; null — в этом пространстве её не выбирали ([chosen]) или стёрли из другого. Файлы у всех
 * пространств одни, а настройка у каждого своя: модель, сменённую в другом пространстве, называет её папка. У поставленной
 * прежним выпуском имени в папке нет — тогда настройка.
 */
internal fun modelName(dir: File, chosen: String?): String? = when {
    chosen == null || dir.list().isNullOrEmpty() -> null
    else -> runCatching { File(dir, MODEL_NAME).readText() }.getOrNull()?.ifEmpty { null } ?: chosen
}

/** Стоит ли модель на месте: выбор в настройках мог пережить и очистку данных. */
fun modelInstalled(context: Context, prefs: Prefs): Boolean =
    !prefs.sttModel.isNullOrEmpty() && File(modelDir(context), TOKENS).isFile

private const val TOKENS = "tokens.txt"

/** Имя модели рядом с её файлами. */
internal const val MODEL_NAME = "name"

/**
 * Роль файла модели по имени. У моделей k2-fsa имена одинаковые во всех репозиториях, на этом
 * же соглашении стоит и `scripts/sherpa-catalog.py`.
 */
internal fun modelRole(file: String): String? {
    val name = file.lowercase()
    if (name.endsWith(".txt")) return if ("tokens" in name) "tokens" else null
    if (!name.endsWith(".onnx")) return null
    return when {
        "preprocess" in name -> "preprocessor"
        "uncached_decode" in name -> "uncached_decoder"
        "cached_decode" in name -> "cached_decoder"
        "joiner" in name -> "joiner"
        "decode" in name -> "decoder"
        "encode" in name -> "encoder"
        // Единственный файл модели зовут либо «model», либо «ctc» — второе у потоковых CTC.
        name.startsWith("model") || name.startsWith("ctc") -> "model"
        else -> null
    }
}

/** Семейства моделей: у каждого свои поля в настройках движка. */
internal enum class ModelKind { ONLINE, TRANSDUCER, WHISPER, MOONSHINE, SENSE_VOICE, NEMO, DOLPHIN, OMNI, PARAFORMER }

/**
 * Тип модели по имени папки. Взять его больше неоткуда: `model.onnx` + `tokens.txt` лежат
 * и у SenseVoice, и у Dolphin, и у NeMo, а внутрь весов мы не заглядываем.
 *
 * shortcut: имя папки у k2-fsa всегда говорит тип; переименовали — честно скажем, что не узнали.
 */
internal fun modelKind(folder: String): ModelKind? {
    val name = folder.lowercase()
    // Потоковую отделяем первой: только она пишет по ходу речи, и внутри неё бывают те же
    // семейства (paraformer, nemo), что и среди обычных. Какое именно — разбирает onlineConfig.
    if ("streaming" in name) return ModelKind.ONLINE
    return when {
        "whisper" in name -> ModelKind.WHISPER
        "moonshine" in name -> ModelKind.MOONSHINE
        "sense-voice" in name || "sense_voice" in name -> ModelKind.SENSE_VOICE
        "dolphin" in name -> ModelKind.DOLPHIN
        "omnilingual" in name -> ModelKind.OMNI
        "paraformer" in name -> ModelKind.PARAFORMER
        "nemo" in name -> ModelKind.NEMO
        "transducer" in name || "zipformer" in name || "conformer" in name -> ModelKind.TRANSDUCER
        else -> null
    }
}

/**
 * Копирует модель из выбранной папки внутрь приложения и возвращает имя папки. null — там
 * не модель: без `tokens.txt` ни одна из них не работает.
 *
 * Из пары fp32/int8 берём int8: вдвое меньше и на телефоне заметно быстрее. Файлы кладём под
 * именами ролей — тогда дальше не нужно помнить, как они назывались в репозитории. По ходу
 * копирования считаем SHA-256 каждого: рекомендованной модель узнаётся по ним ([installedStt]).
 */
suspend fun installModel(
    context: Context,
    tree: Uri,
    onProgress: (Float) -> Unit = {},
): String? = installing {
    val treeId = DocumentsContract.getTreeDocumentId(tree)
    val staging = stagingDir(context)
    val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, treeId)
    val columns = arrayOf(
        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        DocumentsContract.Document.COLUMN_SIZE,
    )
    val picked = HashMap<String, Triple<Uri, String, Long>>()
    runCatching {
        context.contentResolver.query(children, columns, null, null, null)?.use { row ->
            while (row.moveToNext()) {
                val name = row.getString(1) ?: continue
                val role = modelRole(name) ?: continue
                val known = picked[role]
                if (known == null || (".int8." in name && ".int8." !in known.second)) {
                    val id = row.getString(0) ?: continue
                    val uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)
                    picked[role] = Triple(uri, name, row.getLong(2))
                }
            }
        }
    }
    if ("tokens" !in picked) return@installing null
    dropExtraHead(picked)

    val total = picked.values.sumOf { it.third }
    var done = 0L
    val hashes = HashMap<String, String>()
    val copied = runCatching {
        for ((role, file) in picked) {
            context.contentResolver.openInputStream(file.first)?.use { source ->
                val hashing = Hashing(source)
                roleFile(staging, role).outputStream().use {
                    counting(hashing, done, total, { isActive }, onProgress).copyTo(it, CHUNK)
                }
                hashes[role] = hashing.hex()
            } ?: return@runCatching false
            done += file.third
        }
        writeHashes(staging, hashes)
        true
    }.getOrDefault(false)
    // «primary:Download/sherpa-onnx-whisper-base» — нас интересует последний кусок.
    val name = treeId.substringAfterLast('/').substringAfterLast(':').ifEmpty { "model" }
    if (!copied || !isActive || !swapIn(context, staging, name)) {
        staging.deleteRecursively()
        return@installing null
    }
    name
}

/**
 * Установка модели из одного файла — так её и отдают: `.tar.bz2` в релизах k2-fsa. Это проще
 * для человека (одно нажатие вместо четырёх) и честнее к трафику: сжатый архив int8-модели
 * весит меньше, чем те же файлы по отдельности.
 */
suspend fun installModelArchive(
    context: Context,
    file: Uri,
    onProgress: (Float) -> Unit = {},
): String? = withContext(Dispatchers.IO) {
    val (name, size) = archiveInfo(context, file) ?: return@withContext null
    val staging = stagingDir(context)
    val unpacked = runCatching {
        context.contentResolver.openInputStream(file)?.use {
            // Хэш — всего архива, как его отдаёт релиз k2-fsa: распаковка дочитывает файл до конца.
            val hashing = Hashing(it)
            unpackModel(counting(hashing, 0, size, { isActive }, onProgress), name, staging)
                ?.also { writeHashes(staging, mapOf(ARCHIVE to hashing.hex())) }
        }
    }
    val model = unpacked.getOrNull()
    if (model == null || !isActive || !swapIn(context, staging, model)) {
        staging.deleteRecursively()
        // Предел распаковки — не «в архиве нет модели»: пусть вызывающий скажет это прямо.
        (unpacked.exceptionOrNull() as? ArchiveTooBig)?.let { throw it }
        return@withContext null
    }
    model
}

/**
 * Достаёт модель из архива. Внутри лежит папка с именем модели — её имя и возвращаем: по нему
 * определяется семейство, и терять его нельзя. null — в архиве не модель.
 *
 * Имена файлов из архива наружу не идут: всё раскладывается по ролям, поэтому «../» в записи
 * архива никуда не уводит.
 */
internal fun unpackModel(input: InputStream, fileName: String, dir: File): String? {
    // shortcut: bzip2 в commons-compress тянет поток по байту — без буфера это syscall на байт.
    val headers = HeaderCap()
    val archive = open(input.buffered(CHUNK), fileName, headers) ?: return null
    // Мегабайт bzip2 разворачивается в десятки гигабайт: считается всё, что вышло из архива.
    val budget = UnpackBudget(MODEL_UNPACK_MAX_BYTES)
    val data = budget.counted(archive)
    val taken = HashMap<String, String>()
    var folder = ""
    archive.use {
        while (true) {
            val entry = headers.capped { archive.nextEntry } ?: break
            budget.entry()
            val path = entry.name.removePrefix("./")
            if (folder.isEmpty() && path.contains('/')) folder = path.substringBefore('/')
            val role = if (entry.isDirectory || "test_wav" in path) null else modelRole(path.substringAfterLast('/'))
            val known = role?.let { taken[it] }
            // Из пары fp32/int8 нужен int8, а какой встретится первым — как повезёт.
            if (role != null && (known == null || ".int8." in path && ".int8." !in known)) {
                taken[role] = path
                roleFile(dir, role).outputStream().use { data.copyTo(it, CHUNK) }
            }
            // Ненужное дочитывается вхолостую, но со счётом: иначе архив промотал бы его сам — мимо счёта.
            // Запись, которую архив не распакует (чужое сжатие в zip), он и проматывает не распаковывая.
            if (archive.canReadEntryData(entry)) data.skip(Long.MAX_VALUE)
        }
        // tar останавливается на своей метке конца, а за ней бывают нули и прочий хвост.
        // Дочитываем файл целиком: иначе SHA-256 поверх потока посчитан не по всему архиву.
        drain(input)
    }
    if ("tokens" !in taken) return null
    dropExtraHead(taken).forEach { roleFile(dir, it).delete() }
    return folder.ifEmpty { fileName.substringBefore(".tar").substringBeforeLast('.') }
}

private fun open(input: InputStream, fileName: String, headers: HeaderCap): ArchiveInputStream<*>? {
    val name = fileName.lowercase()
    return when {
        name.endsWith(".tar.bz2") || name.endsWith(".tbz2") ->
            TarArchiveInputStream(headers.over(BZip2CompressorInputStream(input)))
        name.endsWith(".tar.gz") || name.endsWith(".tgz") ->
            TarArchiveInputStream(headers.over(GzipCompressorInputStream(input)))
        name.endsWith(".tar") -> TarArchiveInputStream(headers.over(input))
        name.endsWith(".zip") -> ZipArchiveInputStream(input)
        else -> null
    }
}

/**
 * Длинные имена GNU (`././@LongLink`) и заголовки PAX commons-compress собирает в память сам, внутри
 * nextEntry и мимо [UnpackBudget]: запись в гигабайт съела бы кучу. На время nextEntry ([capped]) из tar
 * читается не больше [HEADER_MAX_BYTES]; у zip длины заголовков 16-битные, ему предел не нужен.
 */
private class HeaderCap : FilterInputStream(null) {
    private var left = Long.MAX_VALUE

    fun over(input: InputStream): InputStream = apply { `in` = input }

    fun <T> capped(next: () -> T): T {
        left = HEADER_MAX_BYTES
        try {
            return next()
        } finally {
            left = Long.MAX_VALUE
        }
    }

    override fun read(): Int = super.read().also { if (it >= 0) take(1) }

    override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) take(it.toLong()) }

    private fun take(count: Long) {
        left -= count
        if (left < 0) throw ArchiveTooBig()
    }
}

/** Заголовки одной записи tar: имя и PAX у настоящих моделей — сотни байт. */
private const val HEADER_MAX_BYTES = 1L shl 20

/**
 * Оборачивает поток счётчиком. Нулевой размер — считать нечего, но обрывать по отмене всё
 * равно нужно, поэтому обёртка стоит всегда.
 */
internal fun counting(
    input: InputStream,
    done: Long,
    total: Long,
    alive: () -> Boolean = { true },
    report: (Float) -> Unit = {},
): InputStream = Progress(input, done, total, alive, report)
    .also { if (total > 0) report(done / total.toFloat()) }

/**
 * Считает прочитанное и двигает полоску шагом в процент: чаще — тысячи перерисовок впустую.
 * Здесь же установка обрывается: остальное время уходит внутрь bzip2, где нас не спросят.
 *
 * shortcut: считает только чтения пачкой — побайтовые идут через буфер выше и сюда не доходят.
 */
private class Progress(
    input: InputStream,
    private val done: Long,
    private val total: Long,
    private val alive: () -> Boolean,
    private val report: (Float) -> Unit,
) : FilterInputStream(input) {
    private var read = 0L
    private var shown = -1

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (!alive()) throw InterruptedIOException()
        val got = super.read(b, off, len)
        if (got <= 0 || total <= 0) return got
        read += got
        val step = ((done + read) * 100 / total).toInt()
        if (step != shown) {
            shown = step
            report(step / 100f)
        }
        return got
    }
}

/** Кусок, которым ходим по диску: 8 КиБ по умолчанию — это лишние тысячи обращений на модель. */
internal const val CHUNK = 1 shl 16

/**
 * SHA-256 по ходу копирования: второй раз читать сотни мегабайт незачем. [hex] — когда поток
 * дочитан, и один раз: после него счёт начинается заново.
 */
internal class Hashing(input: InputStream) : DigestInputStream(input, MessageDigest.getInstance("SHA-256")) {
    fun hex(): String = messageDigest.digest().joinToString("") { "%02x".format(it) }
}

/** Дочитывает поток впустую — ради счётчика и хэша поверх него. */
internal fun drain(input: InputStream) {
    val sink = ByteArray(CHUNK)
    do {
        val read = input.read(sink)
    } while (read >= 0)
}

/** Хэши установленной модели лежат рядом с ней, по строке «роль хэш». */
private const val HASHES = "sha256"

/** Роль хэша модели, поставленной архивом: считался архив целиком, а не файлы по отдельности. */
private const val ARCHIVE = "archive"

internal fun writeHashes(dir: File, hashes: Map<String, String>) {
    // Через временный файл: обрыв посреди записи не должен оставить полсписка — его уже не пересчитают.
    val temp = File(dir, "$HASHES.tmp")
    temp.writeText(hashes.entries.joinToString("") { "${it.key} ${it.value}\n" })
    check(temp.renameTo(File(dir, HASHES)))
}

/** Хэши, записанные при установке. null — модель ставили раньше, чем их начали записывать. */
internal fun readHashes(dir: File): Map<String, String>? = runCatching {
    File(dir, HASHES).readLines().filter { ' ' in it }.associate { it.substringBefore(' ') to it.substringAfter(' ') }
}.getOrNull()

/**
 * Строка каталога для установленной модели — только если сошлось всё скачанное: архив целиком
 * или каждый файл. Имя папки подделать ничего не стоит, поэтому по одному имени модель своя.
 */
internal fun catalogStt(folder: String?, hashes: Map<String, String>?): SttModelInfo? =
    STT_MODELS.firstOrNull { model ->
        model.folder == folder && !hashes.isNullOrEmpty() &&
            hashes.values.all { it in model.sha256 || it == model.zip?.sha256 }
    }

/** То же для модели на диске. Модель, поставленная до хэшей, рекомендованной не считается. */
fun installedStt(context: Context, folder: String?): SttModelInfo? =
    catalogStt(folder, readHashes(modelDir(context)))

/** Файл модели под именем роли: как её ни звали в архиве, дальше она зовётся одинаково. */
private fun roleFile(dir: File, role: String): File =
    File(dir, if (role == "tokens") TOKENS else "$role.onnx")

/**
 * У части моделей рядом лежат обе головы — трансдьюсерная и CTC. Берём трансдьюсерную:
 * вторая была бы лишними мегабайтами, которые движок всё равно не откроет.
 * Возвращает роли, которые оказались лишними.
 */
private fun dropExtraHead(taken: MutableMap<String, *>): List<String> =
    if ("joiner" in taken && taken.remove("model") != null) listOf("model") else emptyList()

/** Куда собираем модель до того, как она станет установленной. */
private fun stagedDir(context: Context): File = File(context.filesDir, "stt-model.new")

private fun stagingDir(context: Context): File = stagedDir(context).apply {
    deleteRecursively()
    mkdirs()
}

/**
 * Убирает недособранную модель. Отменённая установка подчищает за собой сама, но процесс
 * могли убить на середине — тогда сотни мегабайт лежали бы до следующей установки.
 */
fun dropStagedModel(context: Context) {
    stagedDir(context).deleteRecursively()
    dropReplaced(modelDir(context))
    // И распакованный архив модели ([installModelPack]): его тоже могли оборвать вместе с процессом.
    packDir(context).deleteRecursively()
}

/**
 * Модель речи из файлов, уже распакованных из архива модели: по файлу на роль, из пары fp32/int8 — int8, как и при
 * распаковке архива ([unpackModel]). [folder] — имя модели k2-fsa: по нему движок узнаёт её семейство. Хэш — всего
 * архива: по нему модель узнаётся рекомендованной ([catalogStt]). [alive] — установку ещё не отменили: копируются
 * сотни мегабайт, и отменённая модель не должна сменить прежнюю.
 */
internal fun installSttFiles(
    context: Context,
    sources: List<Picked>,
    folder: String,
    archiveSha: String,
    alive: () -> Boolean,
): String? {
    val staging = stagingDir(context)
    val taken = HashMap<String, String>()
    val copied = runCatching {
        for (source in sources) {
            val role = modelRole(source.name) ?: continue
            val known = taken[role]
            if (known != null && (".int8." !in source.name || ".int8." in known)) continue
            taken[role] = source.name
            source.open()?.use { input ->
                roleFile(staging, role).outputStream().use { counting(input, 0, 0, alive).copyTo(it, CHUNK) }
            }
                ?: return@runCatching false
        }
        "tokens" in taken
    }.getOrDefault(false)
    if (!copied) {
        staging.deleteRecursively()
        return null
    }
    dropExtraHead(taken).forEach { roleFile(staging, it).delete() }
    writeHashes(staging, mapOf(ARCHIVE to archiveSha))
    if (!alive() || !swapIn(context, staging, folder)) {
        staging.deleteRecursively()
        return null
    }
    return folder
}

/**
 * Меняет установленную модель на собранную. Отдельным шагом: обрыв на середине распаковки
 * не должен оставлять половину модели там, где приложение ищет целую. Имя [name] — тут же, без точки отмены между ними:
 * по нему узнаётся семейство, и новая модель под прежним именем не открылась бы. Выбор модели — это и выбор движка: иначе
 * поле заполнено, а слушает чужой.
 */
private fun swapIn(context: Context, staging: File, name: String): Boolean {
    val roles = staging.list().orEmpty().mapNotNull { modelRole(it) }.toSet()
    val placed = sttComplete(roles) && runCatching { File(staging, MODEL_NAME).writeText(name) }.isSuccess &&
        replaceModel(modelDir(context), staging)
    if (placed) Prefs(context).run {
        sttModel = name
        recognizer = MODEL
    }
    return placed
}

/** Хватает ли файлов хоть одному семейству: один `tokens.txt` без весов рабочую модель не сменит. */
internal fun sttComplete(roles: Set<String>): Boolean = "tokens" in roles && when {
    "joiner" in roles -> "encoder" in roles && "decoder" in roles
    "model" in roles -> true
    else -> "encoder" in roles && ("decoder" in roles || ("uncached_decoder" in roles && "cached_decoder" in roles))
}

/**
 * Имя и размер выбранного файла: по имени выбирается распаковщик, а иногда и имя модели,
 * по размеру — полоска. Размера может не быть, тогда ноль: полоска покажет «идёт».
 */
internal fun archiveInfo(context: Context, file: Uri): Pair<String, Long>? = runCatching {
    val columns = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
    context.contentResolver.query(file, columns, null, null, null)
        ?.use { if (it.moveToFirst()) (it.getString(0) ?: fileName(context, file)) to it.getLong(1) else null }
        ?: file.lastPathSegment?.substringAfterLast('/')?.let { it to 0L }
}.getOrNull()

/** Убирает модель с диска: сотни мегабайт, которые незачем хранить после отказа от неё. */
fun removeModel(context: Context) {
    // Недособранное — первым (рядом может лежать и прежняя модель, [dropReplaced]) и только когда ничего не
    // ставится: рабочие папки общие, и удаление стёрло бы то, что распаковывает установка другой модели.
    dropStagedModels(context)
    modelDir(context).deleteRecursively()
}

/** Разобранная речь. Язык знают только многоязычные модели, у остальных он пустой. */
data class Transcript(val text: String, val language: String)

/**
 * Открытая модель. Занимает столько памяти, сколько весит, поэтому живёт ровно на время
 * диктовки или расшифровки.
 *
 * shortcut: открываем на каждую расшифровку заново — кэш заводить, только если ожидание
 * между записями станет заметным.
 */
class SttModel private constructor(
    internal val online: OnlineRecognizer?,
    internal val offline: OfflineRecognizer?,
    /** Сколько отсчётов непотоковая модель разбирает за раз. */
    private val limit: Int = Int.MAX_VALUE,
) {
    /** Разбирает готовый кусок звука целиком: запись или всё, что надиктовали. [alive] — нужно ли ещё: спрашивается перед каждым куском, а у потоковой — перед каждым шагом. */
    fun decode(samples: FloatArray, alive: () -> Boolean = { true }): Transcript {
        if (samples.isEmpty()) return Transcript("", "")
        online?.let { engine ->
            val stream = engine.createStream()
            return try {
                stream.acceptWaveform(samples, MODEL_RATE)
                stream.inputFinished()
                while (alive() && engine.isReady(stream)) engine.decode(stream)
                Transcript(engine.getResult(stream).text.trim(), "")
            } finally {
                stream.release()
            }
        }
        val engine = offline ?: return Transcript("", "")
        val heard = speechPieces(samples, limit).asSequence().takeWhile { alive() }.map { decode(engine, it) }.toList()
        return Transcript(
            heard.map { it.text }.filter { it.isNotEmpty() }.joinToString(" "),
            heard.firstOrNull { it.language.isNotEmpty() }?.language.orEmpty(),
        )
    }

    private fun decode(engine: OfflineRecognizer, samples: FloatArray): Transcript {
        val stream = engine.createStream()
        return try {
            stream.acceptWaveform(samples, MODEL_RATE)
            engine.decode(stream)
            val result = engine.getResult(stream)
            // SenseVoice и Whisper отдают язык как «<|ru|>» — оставляем сам код.
            Transcript(result.text.trim(), result.lang.trim('<', '>', '|'))
        } finally {
            stream.release()
        }
    }

    fun release() {
        online?.release()
        offline?.release()
    }

    companion object {
        /** null — модели нет, файлы не те или движок её не принял. */
        fun open(context: Context, prefs: Prefs): SttModel? {
            val folder = sttName(context, prefs) ?: return null
            val dir = modelDir(context)
            if (!File(dir, TOKENS).isFile) return null
            val kind = modelKind(folder) ?: return null
            // Движок на плохой настройке бросает IllegalArgumentException — ловим его здесь,
            // чтобы «не та папка» осталась сообщением, а не падением приложения.
            return runCatching {
                if (kind == ModelKind.ONLINE) {
                    SttModel(OnlineRecognizer(config = onlineConfig(dir, folder)), null)
                } else {
                    val limit = if (kind == ModelKind.WHISPER) WHISPER_SECONDS * MODEL_RATE else Int.MAX_VALUE
                    SttModel(null, OfflineRecognizer(config = offlineConfig(dir, folder, kind, prefs)), limit)
                }
            }.getOrNull()
        }
    }
}

/** Путь к файлу модели, если он есть. Пустая строка — «такого файла у этой модели нет». */
private fun path(dir: File, name: String): String =
    File(dir, name).takeIf { it.isFile }?.absolutePath.orEmpty()

private fun onlineConfig(dir: File, folder: String): OnlineRecognizerConfig {
    val name = folder.lowercase()
    val model = OnlineModelConfig(tokens = path(dir, TOKENS), numThreads = THREADS)
    val joiner = path(dir, "joiner.onnx")
    val encoder = path(dir, "encoder.onnx")
    val single = path(dir, "model.onnx")
    when {
        // Три файла — трансдьюсер: так устроены zipformer, Kroko, Vosk, NeMo-transducer.
        joiner.isNotEmpty() -> model.transducer = OnlineTransducerModelConfig(
            encoder = encoder,
            decoder = path(dir, "decoder.onnx"),
            joiner = joiner,
        )
        // Два файла и никакого joiner — потоковый Paraformer.
        encoder.isNotEmpty() ->
            model.paraformer = OnlineParaformerModelConfig(encoder, path(dir, "decoder.onnx"))
        // Один файл: чей он — написано в имени папки, а внутрь весов мы не заглядываем.
        "t-one" in name -> model.toneCtc = OnlineToneCtcModelConfig(model = single)
        "nemo" in name -> model.neMoCtc = OnlineNeMoCtcModelConfig(model = single)
        else -> model.zipformer2Ctc = OnlineZipformer2CtcModelConfig(model = single)
    }
    return OnlineRecognizerConfig(
        featConfig = FeatureConfig(sampleRate = MODEL_RATE, featureDim = 80),
        modelConfig = model,
    )
}

internal fun offlineFeatureDim(folder: String): Int =
    if (folder.contains("giga-am-v4", ignoreCase = true)) 64 else 80

private fun offlineConfig(dir: File, folder: String, kind: ModelKind, prefs: Prefs): OfflineRecognizerConfig {
    val model = OfflineModelConfig(tokens = path(dir, TOKENS), numThreads = THREADS)
    val joiner = path(dir, "joiner.onnx")
    // Три файла — всегда трансдьюсер, что бы ни было написано в имени папки: у NeMo одно
    // и то же семейство выкладывают и трансдьюсером, и CTC, а имя об этом не говорит.
    if (joiner.isNotEmpty()) {
        val featureDim = offlineFeatureDim(folder)
        if (featureDim == 64) model.modelType = "nemo_transducer"
        model.transducer = OfflineTransducerModelConfig(
            encoder = path(dir, "encoder.onnx"),
            decoder = path(dir, "decoder.onnx"),
            joiner = joiner,
        )
        return OfflineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = MODEL_RATE, featureDim = featureDim),
            modelConfig = model,
        )
    }
    when (kind) {
        ModelKind.WHISPER -> model.whisper = OfflineWhisperModelConfig(
            encoder = path(dir, "encoder.onnx"),
            decoder = path(dir, "decoder.onnx"),
            // Пусто — Whisper определяет язык сам. Выбранный язык диктовки для него подсказка,
            // а не ограничение: с ней он не тратит первые секунды на угадывание.
            language = whisperLanguage(prefs.dictationLanguage),
        )
        ModelKind.MOONSHINE -> model.moonshine = OfflineMoonshineModelConfig(
            preprocessor = path(dir, "preprocessor.onnx"),
            encoder = path(dir, "encoder.onnx"),
            uncachedDecoder = path(dir, "uncached_decoder.onnx"),
            cachedDecoder = path(dir, "cached_decoder.onnx"),
            mergedDecoder = path(dir, "decoder.onnx"),
        )
        ModelKind.SENSE_VOICE ->
            model.senseVoice = OfflineSenseVoiceModelConfig(model = path(dir, "model.onnx"))
        ModelKind.NEMO ->
            model.nemo = OfflineNemoEncDecCtcModelConfig(model = path(dir, "model.onnx"))
        ModelKind.DOLPHIN ->
            model.dolphin = OfflineDolphinModelConfig(model = path(dir, "model.onnx"))
        ModelKind.OMNI ->
            model.omnilingual = OfflineOmnilingualAsrCtcModelConfig(model = path(dir, "model.onnx"))
        ModelKind.PARAFORMER ->
            model.paraformer = OfflineParaformerModelConfig(model = path(dir, "model.onnx"))
        ModelKind.TRANSDUCER, ModelKind.ONLINE -> model.transducer = OfflineTransducerModelConfig(
            encoder = path(dir, "encoder.onnx"),
            decoder = path(dir, "decoder.onnx"),
            joiner = path(dir, "joiner.onnx"),
        )
    }
    return OfflineRecognizerConfig(
        featConfig = FeatureConfig(sampleRate = MODEL_RATE, featureDim = 80),
        modelConfig = model,
    )
}

/**
 * Диктовка своей моделью: слушаем микрофон, пока просят, и отдаём разобранное.
 *
 * Потоковая модель отдаёт текст по ходу речи ([onPartial]) и законченные куски на паузах
 * ([onPhrase]). Непотоковая делает то же самое пореже и в стороне от микрофона: показывает
 * предпросмотр накопленного, а набравшееся окно отдаёт как законченный кусок и начинает
 * слушать заново. Функция блокирующая: вызывать не на главном потоке.
 *
 * Громкость каждого прочитанного куска уходит в [onLevel] — по ней пляшет полоска на экране.
 *
 * Разрешение на микрофон спрашивает экран — сюда попадаем уже с ним.
 */
/**
 * Громкость куска звука в 0..100 — то, что видно на полоске диктовки.
 *
 * Слух логарифмический, поэтому берём не размах, а децибелы от среднеквадратичного: иначе
 * обычная речь жила бы в нижней десятой части шкалы и полоска почти не шевелилась бы.
 * Границы подобраны на голос у телефона: [QUIET_DB] — комната молчит, [LOUD_DB] — говорят
 * в полный голос. Это калибровка, а не физика: микрофоны у телефонов разной чувствительности.
 */
internal fun loudness(samples: FloatArray): Int {
    if (samples.isEmpty()) return 0
    var square = 0.0
    for (sample in samples) square += sample.toDouble() * sample
    val rms = sqrt(square / samples.size)
    // Ноль в логарифм не отдаём: полная тишина бывает и в цифре, на выключенном микрофоне.
    val db = 20 * log10(rms.coerceAtLeast(1e-6))
    return ((db - QUIET_DB) / (LOUD_DB - QUIET_DB) * 100).toInt().coerceIn(0, 100)
}

private const val QUIET_DB = -50.0
private const val LOUD_DB = -12.0

@SuppressLint("MissingPermission")
fun dictateWithModel(
    context: Context,
    prefs: Prefs,
    listening: () -> Boolean,
    onReady: () -> Unit,
    onPartial: (String) -> Unit,
    onPhrase: (String) -> Unit,
    onLevel: (Int) -> Unit = {},
): Boolean {
    val model = SttModel.open(context, prefs) ?: return false
    // Ушли, пока модель грузилась: микрофон уже нужен следующей диктовке.
    if (!listening()) {
        model.release()
        return true
    }
    val size = AudioRecord.getMinBufferSize(
        MODEL_RATE,
        AudioFormat.CHANNEL_IN_MONO,
        AudioFormat.ENCODING_PCM_16BIT,
    )
    if (size <= 0) {
        model.release()
        return false
    }
    val recorder = runCatching {
        AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MODEL_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            size * 2,
        ).takeIf { it.state == AudioRecord.STATE_INITIALIZED }
    }.getOrNull()
    if (recorder == null) {
        model.release()
        return false
    }

    val engine = model.online
    val stream = engine?.createStream()
    // Непотоковой модели копим сказанное: разбирать по кусочку она не умеет.
    val heard = if (stream == null) ArrayList<FloatArray>() else null
    // Предпросмотр для непотоковой: раз в PREVIEW_SECONDS разбираем накопленное — и непременно
    // в стороне от чтения, микрофон ждать разбора не может, иначе речь теряется. Копим не всю
    // диктовку, а окно: доросло до WINDOW_SECONDS — разобранное начало уходит в заметку
    // ([onPhrase]), а его звук выбрасываем и больше к нему не возвращаемся. Иначе каждый
    // предпросмотр перечитывал бы речь с начала и к концу отставал бы всё сильнее. Режем по
    // самой тихой десятой доле секунды: на паузе слово не разорвётся.
    var preview: Thread? = null
    var previewedAt = 0
    var total = 0
    // Сколько кусков с начала окна предпросмотр разобрал и отдал в заметку. Ставит их поток
    // предпросмотра, а выбрасывает — этот: список кусков остаётся за одним хозяином.
    val written = AtomicInteger(0)
    val buffer = ShortArray(MODEL_RATE / 10)
    var broken = false
    try {
        try {
            recorder.startRecording()
            onReady()
            while (listening()) {
                val read = recorder.read(buffer, 0, buffer.size)
                // Отрицательное — отказ микрофона, а не пауза: следующий вызов ответит тем же.
                if (read < 0) {
                    broken = true
                    break
                }
                if (read == 0) continue
                val samples = FloatArray(read) { buffer[it] / 32768f }
                onLevel(loudness(samples))
                if (engine == null || stream == null) {
                    heard?.let { sofar ->
                        sofar.add(samples)
                        total += read
                        val due = total - previewedAt >= MODEL_RATE * PREVIEW_SECONDS
                        if (due && preview?.isAlive != true) {
                            previewedAt = total
                            sofar.subList(0, written.getAndSet(0)).clear()
                            val grown = sofar.sumOf { it.size } >= MODEL_RATE * WINDOW_SECONDS
                            val cut = if (grown) quietCut(sofar) else sofar.size
                            val piece = join(sofar.subList(0, cut))
                            preview = Thread {
                                val text = model.decode(piece).text
                                if (!grown) {
                                    onPartial(text)
                                } else {
                                    if (text.isNotEmpty()) onPhrase(text)
                                    onPartial("")
                                    written.set(cut)
                                }
                            }.apply { start() }
                        }
                    }
                    continue
                }
                stream.acceptWaveform(samples, MODEL_RATE)
                while (engine.isReady(stream)) engine.decode(stream)
                val text = engine.getResult(stream).text.trim()
                // Пауза в речи: движок сам решает, что фраза кончилась, — забираем её и начинаем заново.
                if (engine.isEndpoint(stream)) {
                    engine.reset(stream)
                    if (text.isNotEmpty()) onPhrase(text)
                    onPartial("")
                } else {
                    onPartial(text)
                }
            }
        } finally {
            // Микрофон отпускаем до разбора хвоста: следующая диктовка не должна ждать, пока
            // непотоковая модель дочитает фразу.
            runCatching { recorder.stop() }
            recorder.release()
        }
        // Предпросмотр мог ещё считать: тем же движком сейчас разбирать хвост, а следом его
        // освобождать — два разбора разом ему устраивать незачем.
        preview?.join()
        // Хвост: то, что движок ещё держал в себе, когда диктовку остановили.
        if (engine != null && stream != null) {
            stream.inputFinished()
            while (engine.isReady(stream)) engine.decode(stream)
            engine.getResult(stream).text.trim().takeIf { it.isNotEmpty() }?.let(onPhrase)
        } else if (heard != null) {
            // Только неразобранный хвост: закреплённое уже лежит в заметке.
            heard.subList(0, written.getAndSet(0)).clear()
            model.decode(join(heard)).text.takeIf { it.isNotEmpty() }?.let(onPhrase)
        }
    } catch (_: IllegalStateException) {
        return false
    } finally {
        // Дожидаемся и здесь: сорваться могли и посреди предпросмотра, а release из-под
        // считающего потока — падение в нативном коде, а не исключение.
        preview?.join()
        onPartial("")
        onLevel(0)
        stream?.release()
        model.release()
    }
    return !broken
}

/**
 * Готовая запись — модели. В заметках лежит AAC (старые записи — m4a, новые — ADTS): сжатый, с той частотой и числом каналов,
 * которые выбрал телефон при записи. Модель принимает только моно 16 кГц числами от -1 до 1,
 * поэтому запись сначала декодируется системным кодеком, потом сводится в моно и подгоняется
 * по частоте. Ничего, кроме этого, со звуком делать не нужно: старые записи ничем не отличаются
 * от новых, а зашифрованные экран отдаёт дескриптором из памяти.
 *
 * null — дескриптор не открылся, в нём нет звука или его больше, чем поместится в память, кодек замолчал на битой
 * записи или расшифровку отменили ([alive]).
 *
 * shortcut: запись разбирается целиком, в памяти её две копии — куски и склейка. Долгая запись (на 256 МБ кучи —
 * около двадцати минут) не расшифруется вовсе; понадобится — отдавать модели окнами, как в диктовке.
 */
fun decodeAudio(source: java.io.FileDescriptor, alive: () -> Boolean = { true }): FloatArray? {
    val extractor = MediaExtractor()
    var codec: MediaCodec? = null
    return try {
        extractor.setDataSource(source)
        val track = (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
        } ?: return null
        extractor.selectTrack(track)
        val format = extractor.getTrackFormat(track)
        val mime = format.getString(MediaFormat.KEY_MIME) ?: return null
        var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        codec = MediaCodec.createDecoderByType(mime)
        codec.configure(format, null, null, 0)
        codec.start()

        val info = MediaCodec.BufferInfo()
        val chunks = ArrayList<FloatArray>()
        // Две копии по четыре байта — не больше двух третей кучи: дальше приложение упало бы нехваткой памяти.
        var room = Runtime.getRuntime().maxMemory() / 12
        var fed = false
        var done = false
        var idle = 0
        while (!done) {
            // На битой записи конца можно и не дождаться, а за ней стоит очередь остальных.
            if (!alive() || ++idle > MAX_IDLE) return null
            if (!fed) {
                val index = codec.dequeueInputBuffer(TIMEOUT_US)
                if (index >= 0) {
                    idle = 0
                    val input = codec.getInputBuffer(index)
                    val read = if (input == null) -1 else extractor.readSampleData(input, 0)
                    if (read < 0) {
                        codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        fed = true
                    } else {
                        codec.queueInputBuffer(index, 0, read, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
            }
            when (val index = codec.dequeueOutputBuffer(info, TIMEOUT_US)) {
                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    // Кодек вправе объявить свой формат: он, а не заголовок контейнера, и верен.
                    rate = codec.outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    channels = codec.outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                }
                MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                else -> if (index >= 0) {
                    idle = 0
                    codec.getOutputBuffer(index)?.let { mono(it, info, channels) }?.let {
                        chunks.add(it)
                        room -= it.size
                    }
                    if (room < 0) return null
                    codec.releaseOutputBuffer(index, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) done = true
                }
            }
        }
        resample(join(chunks), rate, MODEL_RATE).takeIf { it.isNotEmpty() }
    } catch (_: Throwable) {
        // И нехватка памяти: защищённая запись лежит в ней рядом, целиком.
        null
    } finally {
        runCatching { codec?.stop() }
        codec?.release()
        extractor.release()
    }
}

private const val TIMEOUT_US = 10_000L

/** Сколько раз подряд кодек вправе не взять и не отдать ничего: с [TIMEOUT_US] это не меньше десяти секунд. */
private const val MAX_IDLE = 1_000

/** Один буфер кодека в моно float: каналы усредняем, а не берём первый — так тише шум. */
private fun mono(buffer: ByteBuffer, info: MediaCodec.BufferInfo, channels: Int): FloatArray {
    buffer.position(info.offset)
    buffer.limit(info.offset + info.size)
    val shorts = buffer.asShortBuffer()
    val step = channels.coerceAtLeast(1)
    val out = FloatArray(shorts.remaining() / step)
    for (i in out.indices) {
        var sum = 0f
        for (channel in 0 until step) sum += shorts.get(i * step + channel) / 32768f
        out[i] = sum / step
    }
    return out
}

/**
 * Где закрывать окно предпросмотра: сколько кусков от его начала закрепить. Ищем самый тихий
 * кусок во второй половине — на паузе разбор не оборвётся на полуслове, а закрепить успеем
 * побольше. Тишины нет — режем по самому тихому, что есть. Закреплённое уходит в заметку как есть, звук его
 * отпускается: разрезанное здесь слово второй раз не разберут.
 */
internal fun quietCut(window: List<FloatArray>): Int {
    val half = window.size / 2
    if (half == 0) return window.size
    return (half until window.size).minBy { i -> window[i].sumOf { abs(it).toDouble() } }
}

/** Звук кусками не длиннее [limit] отсчётов: режется на паузе, как окно диктовки ([quietCut]), и ничего не теряет. */
internal fun speechPieces(samples: FloatArray, limit: Int): List<FloatArray> = buildList {
    val step = MODEL_RATE / 10
    var from = 0
    while (samples.size - from > limit) {
        val window = List(limit / step) { samples.copyOfRange(from + it * step, from + (it + 1) * step) }
        val to = from + quietCut(window) * step
        add(samples.copyOfRange(from, to))
        from = to
    }
    add(if (from == 0) samples else samples.copyOfRange(from, samples.size))
}

internal fun join(chunks: List<FloatArray>): FloatArray {
    val out = FloatArray(chunks.sumOf { it.size })
    var at = 0
    for (chunk in chunks) {
        chunk.copyInto(out, at)
        at += chunk.size
    }
    return out
}

/**
 * Приводит частоту к нужной. Вниз — средним по окну: это заодно и простейший фильтр, без него
 * лишние частоты сложились бы в свист. Вверх — линейно между соседними отсчётами.
 *
 * shortcut: полноценный ресемплер тут не нужен — записи и так делаются в 16 кГц, а это путь
 * для чужих файлов и телефонов, которые просьбу о частоте не выполнили.
 */
internal fun resample(input: FloatArray, from: Int, to: Int): FloatArray {
    if (from == to || from <= 0 || input.isEmpty()) return input
    // Частота — из чужого файла: 1 Гц растянул бы минуту записи в гигабайты. Отказ ловит decodeAudio.
    require(from >= 4_000) { "частота $from" }
    val out = FloatArray((input.size.toLong() * to / from).toInt())
    if (from > to) {
        for (i in out.indices) {
            val start = (i.toLong() * from / to).toInt()
            val end = (((i + 1).toLong() * from / to).toInt()).coerceAtMost(input.size)
            var sum = 0f
            for (j in start until end) sum += input[j]
            out[i] = if (end > start) sum / (end - start) else input[start.coerceAtMost(input.lastIndex)]
        }
    } else {
        for (i in out.indices) {
            val exact = i.toDouble() * from / to
            val at = exact.toInt()
            val next = (at + 1).coerceAtMost(input.lastIndex)
            out[i] = input[at] + (input[next] - input[at]) * (exact - at).toFloat()
        }
    }
    return out
}
