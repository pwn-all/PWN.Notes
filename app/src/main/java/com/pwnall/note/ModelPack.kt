package com.pwnall.note

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/** Вид модели в архиве — куда её ставить. Имя — то, что пишется в `model.json`. */
enum class PackType(val id: String) { DICTATION("dictation"), OCR("ocr"), SPELLCHECK("spellcheck") }

/** Что встало из архива. [known] — архив байт в байт из нашего каталога ([MODEL_ZIPS]). */
class PackInstalled(val type: PackType, val name: String, val known: Boolean)

/** Файл модели в `model.json`: путь в архиве, вес и SHA-256. */
@Serializable
internal data class PackFile(val path: String, val size: Long, val sha256: String)

/**
 * `model.json` в корне архива модели (формат 1): что это за модель и из каких файлов она состоит. Такой архив может
 * собрать и сам человек — своя модель ставится своей, но её файлы сверяются точно так же. Хэш самого архива внутри
 * быть не может (он от этого изменился бы): у моделей из каталога он в [MODEL_ZIPS].
 */
@Serializable
internal data class PackManifest(
    val format: Int,
    val type: String,
    val name: String,
    val languages: List<String> = emptyList(),
    val license: String = "",
    val author: String = "",
    val source: String = "",
    /** Для речи: имя папки модели k2-fsa — по нему движок узнаёт её семейство. */
    val folder: String = "",
    val files: List<PackFile>,
)

private const val MANIFEST = "model.json"
private const val MANIFEST_MAX_BYTES = 1L shl 20
private val packJson = Json { ignoreUnknownKeys = true }

/** Куда распаковывается архив модели на время установки. */
internal fun packDir(context: Context): File = File(context.filesDir, "model-pack")

/**
 * Установка модели — по одной на весь процесс, и уборка недоделанного ([dropStagedModels]) её не трогает: рабочие
 * папки у всех окон общие, и второе стёрло бы то, что распаковывает первое.
 */
private val installLock = Mutex()

internal suspend fun <T> installing(block: suspend CoroutineScope.() -> T): T =
    installLock.withLock { withContext(Dispatchers.IO, block) }

/** Убирает недособранное: установку могли оборвать вместе с процессом. Идёт установка — убирать нечего. */
fun dropStagedModels(context: Context) {
    if (!installLock.tryLock()) return
    try {
        dropStagedModel(context)
        dropStagedGrammar(context)
        dropStagedOcr(context)
    } finally {
        installLock.unlock()
    }
}

/** Ставит собранную модель на место прежней. Прежняя стирается последней: не встала новая — остаётся она. */
internal fun replaceModel(dir: File, staging: File): Boolean {
    val old = replacedDir(dir)
    dropReplaced(dir)
    dir.renameTo(old)
    val placed = staging.renameTo(dir)
    if (placed) old.deleteRecursively() else old.renameTo(dir)
    return placed
}

/** Прежняя модель на время замены ([replaceModel]). */
private fun replacedDir(dir: File): File = File(dir.path + ".old")

/**
 * Убирает прежнюю модель. Замену оборвали между двумя переименованиями — на месте нет никакой, и прежняя возвращается; не
 * вернулась — остаётся до следующего раза: другой целой нет.
 */
internal fun dropReplaced(dir: File) {
    val old = replacedDir(dir)
    if (!dir.exists()) old.renameTo(dir) else old.deleteRecursively()
}

/** Распакованный файл по пути из описания. Одинаковые имена в разных папках различает только полный путь. */
private fun List<Unzipped>.at(path: String): Unzipped? =
    firstOrNull { "/${it.path}".endsWith("/$path") } ?: firstOrNull { it.file.name == path.substringAfterLast('/') }

/**
 * Разбор `model.json` и сверка с распакованным: формат знакомый, вид известный, каждый файл модели на месте, того
 * же веса и того же SHA-256. null — архиву верить нельзя, в том числе когда описание больше разумного.
 */
internal fun checkedManifest(described: File, files: List<Unzipped>): Pair<PackManifest, PackType>? {
    if (described.length() > MANIFEST_MAX_BYTES) return null
    val manifest = runCatching { packJson.decodeFromString<PackManifest>(described.readText()) }.getOrNull() ?: return null
    val type = PackType.entries.firstOrNull { it.id == manifest.type } ?: return null
    if (manifest.format != 1 || manifest.files.isEmpty()) return null
    val ok = manifest.files.all { file ->
        val got = files.at(file.path) ?: return@all false
        got.file.length() == file.size && got.sha256.equals(file.sha256, ignoreCase = true)
    }
    return if (ok) manifest to type else null
}

/** Вид модели без `model.json` — по файлам: список токенов у речи, словарь CTC у чтения текста, кодировщик у проверки. */
internal fun guessType(names: List<String>, ymlText: (String) -> String): PackType? = when {
    names.any { modelRole(it) == "tokens" } -> PackType.DICTATION
    names.filter { it.endsWith(".yml", ignoreCase = true) }.any { "CTCLabelDecode" in ymlText(it) } -> PackType.OCR
    grammarComplete(names.mapNotNull { grammarRole(it) }.toSet()) -> PackType.SPELLCHECK
    else -> null
}

/**
 * Модель из одного zip — какого бы вида она ни была: человек выбирает файл, дальше всё само. Архив распаковывается
 * один раз, по ходу считаются SHA-256 и всего архива, и каждого файла. Есть `model.json` — вид, имя и файлы берутся
 * из него, и каждый файл обязан с ним сойтись; нет — вид угадывается по файлам. Модель ставится туда же и теми же
 * правилами, что выбранная по файлам. null — модели в архиве нет или он не сошёлся со своим описанием.
 */
suspend fun installModelPack(context: Context, uri: Uri, onProgress: (Float) -> Unit = {}): PackInstalled? =
    installing {
        val (fileName, size) = archiveInfo(context, uri) ?: return@installing null
        // Архив k2-fsa (.tar.bz2 и прочие не-zip) — прежним путём: в нём всегда модель речи.
        if (!fileName.endsWith(".zip", ignoreCase = true)) {
            val folder = installModelArchive(context, uri, onProgress) ?: return@installing null
            return@installing PackInstalled(PackType.DICTATION, folder, known = installedStt(context, folder) != null)
        }
        val dir = packDir(context).apply {
            deleteRecursively()
            mkdirs()
        }
        try {
            val (files, zipSha) = context.contentResolver.openInputStream(uri)?.use { raw ->
                val hashing = Hashing(raw)
                val unpacked = unzipFlat(counting(hashing, 0, size, { isActive }, onProgress), dir)
                // За последней записью — оглавление архива: хэш считается по всему файлу.
                drain(hashing)
                unpacked to hashing.hex()
            } ?: return@installing null
            if (!isActive) return@installing null
            val byName = files.associateBy { it.file.name }
            val described = byName[MANIFEST]?.file?.let { checkedManifest(it, files) ?: return@installing null }
            val manifest = described?.first
            val type = described?.second
                ?: guessType(files.map { it.file.name }) { name ->
                    byName.getValue(name).file.let { if (it.length() <= MANIFEST_MAX_BYTES * 4) it.readText() else "" }
                }
                ?: return@installing null
            val sources = (manifest?.files?.mapNotNull { files.at(it.path) } ?: files)
                .filter { it.file.name != MANIFEST }
                .map { unzipped -> Picked(unzipped.file.name, unzipped.file.length()) { unzipped.file.inputStream() } }
            val name = when (type) {
                PackType.DICTATION -> {
                    // Семейство модели речи — по имени её папки; без описания папку называет сам архив.
                    val folder = manifest?.folder?.ifBlank { null } ?: fileName.substringBeforeLast('.').removePrefix("dictation_")
                    installSttFiles(context, sources, folder, zipSha) { isActive }
                }
                PackType.OCR -> installOcrFrom(context, sources, onProgress)
                PackType.SPELLCHECK -> installGrammarFrom(context, sources, onProgress)
            } ?: return@installing null
            PackInstalled(type, name, known = MODEL_ZIPS.values.any { it.sha256 == zipSha })
        } catch (e: ArchiveTooBig) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Битый zip, отозванный доступ к файлу, кончившееся место: модель не встала, а не «приложение упало».
            null
        } finally {
            dir.deleteRecursively()
        }
    }
