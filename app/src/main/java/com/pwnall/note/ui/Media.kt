package com.pwnall.note.ui

import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import androidx.core.graphics.createBitmap
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.Alignment
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.pwnall.note.Block
import com.pwnall.note.BlockType
import com.pwnall.note.Prefs
import com.pwnall.note.OcrEngine
import com.pwnall.note.openOcr
import com.pwnall.note.Crypto
import com.pwnall.note.IMAGE_EXTENSIONS
import com.pwnall.note.MAX_ENTRY_BYTES
import com.pwnall.note.R
import com.pwnall.note.UnpackBudget
import com.pwnall.note.asDuration
import com.pwnall.note.asListDate
import com.pwnall.note.asSize
import com.pwnall.note.ArchiveTooBig
import com.pwnall.note.BytesSource
import com.pwnall.note.EphemeralFile
import com.pwnall.note.LockedException
import com.pwnall.note.NotesVm
import com.pwnall.note.ProxyFd
import com.pwnall.note.RandomSource
import com.pwnall.note.RecordSource
import com.pwnall.note.Vault
import com.pwnall.note.VaultProvider
import com.pwnall.note.validMediaName
import com.pwnall.note.mediaExtension
import com.pwnall.note.vault.Space
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import javax.crypto.SecretKey
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

// ---------------------------------------------------------------- storage

/**
 * Вложения, записанные этим процессом, и когда: по ним уборка даёт час на то, чтобы заметка успела
 * сослаться на файл ([com.pwnall.note.sweepMedia]). Вложение, убранное из заметки раньше, чем его
 * запомнила хоть одна версия, не держит никто; при защите заметки такое надо стереть сразу.
 */
internal val savedHere: ConcurrentHashMap<String, Long> = ConcurrentHashMap()

/**
 * Кладёт вложение в хранилище открытого пространства. Attachments of an encrypted note are encrypted
 * with the same key and get a `.enc` suffix. На диске ни открытого, ни даже шифротекста заметки
 * отдельным файлом нет: байты лежат блоками контейнера под ключом пространства.
 */
fun saveMedia(context: Context, bytes: ByteArray, extension: String, key: SecretKey?): String {
    val stored = if (key != null) sealing { Crypto.encrypt(key, bytes) } else bytes
    return saveMediaStream(context, ByteArrayInputStream(stored), stored.size.toLong(), extension, null, key != null)
}

/**
 * То же потоком: [length] байт из [source] блоками по 4 КиБ, без копии в памяти. С ключом — целиком в памяти и не
 * больше [sealedLimit]; [sealed] — байты уже под ключом заметки, только имя получает `.enc`.
 */
@Suppress("UNUSED_PARAMETER")
fun saveMediaStream(context: Context, source: InputStream, length: Long, extension: String, key: SecretKey?, sealed: Boolean = false): String {
    if (key != null) return saveMedia(context, sealing(length) { source.exactly(length) }, extension, key)
    val vault = Vault.current ?: throw LockedException()
    val name = UUID.randomUUID().toString() + "." + mediaExtension(extension) + if (sealed) ".enc" else ""
    vault.putAttachment(name, length, source)
    savedHere[name] = System.currentTimeMillis()
    return name
}

/**
 * Наибольшее вложение, которое на этом телефоне берёт защищённая заметка. AES-GCM на Android держит файл в памяти
 * целиком, рядом — буфер шифра вдвое больше файла и шифротекст: всё вместе — две трети кучи.
 *
 * shortcut: новый Conscrypt обходится без буфера, но какой стоит на телефоне, версия Android не говорит (модуль
 * обновляется отдельно). Предел окажется мал — шифровать кусками, как копию ([com.pwnall.note.exportNotes]).
 */
internal fun sealedLimit(heap: Long = Runtime.getRuntime().maxMemory()): Long = heap / 6

/** Вложению не хватает памяти, чтобы лежать под ключом заметки. Предел человеку называет [saveFailed]. */
internal class TooBigToSeal : IOException("too big to seal")

/**
 * Работа с вложением целиком в памяти: не хватило её или [length] больше [limit] — [TooBigToSeal]. Без [length] — для
 * уже защищённого: прежние выпуски брали и больше предела, и такое пробуем открыть и переложить как есть.
 */
internal inline fun <T> sealing(length: Long = 0, limit: Long = sealedLimit(), work: () -> T): T {
    if (length > limit) throw TooBigToSeal()
    return try {
        work()
    } catch (_: OutOfMemoryError) {
        throw TooBigToSeal()
    }
}

/** Ровно [length] байт одним массивом: `readBytes` растит буфер вдвое и держит до трёх копий. */
private fun InputStream.exactly(length: Long): ByteArray =
    ByteArray(length.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()).also { DataInputStream(this).readFully(it) }

/**
 * [saveMedia] для вложений из редактора: не легло — null, и человеку сказано почему. Кончился резерв
 * хранилища ([Space.NoSpaceException]) — так и сказано; хранилище заперли посреди записи
 * ([LockedException]) или пространство уже закрыто — общей строкой. Исключение из области экрана
 * поймать некому: приложение упало бы, унося и несохранённые правки. Отмену не глотает; поток любой.
 *
 * shortcut: тост, а не окно — двух строк хватает. Понадобится кнопка «Увеличить резерв» — окно.
 */
internal fun saveMediaOrToast(context: Context, bytes: ByteArray, extension: String, key: SecretKey?): String? = try {
    saveMedia(context, bytes, extension, key)
} catch (e: CancellationException) {
    throw e
} catch (e: IOException) {
    saveFailed(context, e)
} catch (e: IllegalStateException) {
    saveFailed(context, e)
}

/** Почему вложение не легло или не открылось — тостом на главном потоке: работа идёт из IO. Всегда null. */
internal fun saveFailed(context: Context, error: Throwable): String? {
    val message = when (error) {
        is Space.NoSpaceException -> context.getString(R.string.vault_reserve_full)
        is TooBigToSeal -> context.getString(R.string.sealed_file_limit, sealedLimit().asSize(context))
        else -> context.getString(R.string.export_failed)
    }
    tell(context, message)
    return null
}

/** Единственную копию под ключ заметки не закрыть: она остаётся открытой внутри хранилища, и человек об этом знает. */
internal fun keptOpen(context: Context) = tell(context, context.getString(R.string.sealed_file_open))

private fun tell(context: Context, message: String) =
    ContextCompat.getMainExecutor(context).execute { Toast.makeText(context, message, Toast.LENGTH_LONG).show() }

@Suppress("UNUSED_PARAMETER")
fun readMedia(context: Context, name: String, key: SecretKey?): ByteArray? = unlessStarved { mediaBytes(name, key) }

/**
 * Файл или картинка целиком в памяти: не поместились — null, как и нечитаемые. Без них экран, ввоз и чтение текста
 * обходятся, а [OutOfMemoryError] мимо `catch (e: Exception)` ронял бы приложение.
 */
private inline fun <T> unlessStarved(work: () -> T?): T? = try {
    work()
} catch (_: OutOfMemoryError) {
    null
}

/** [readMedia], но нехватка памяти — [OutOfMemoryError], а не «вложения нет». */
internal fun mediaBytes(name: String, key: SecretKey?): ByteArray? {
    val vault = Vault.current ?: return null
    // Имя приходит из тела заметки, а заметка могла приехать из чужой выгрузки: как имя записи оно
    // безобидно, но и искать по нему что-то, кроме вложения, незачем.
    if (!validMediaName(name)) return null
    val raw = readable { vault.openAttachment(name)?.use { it.exactly(it.length) } } ?: return null
    return if (name.endsWith(".enc")) key?.let { Crypto.decrypt(it, raw) } else raw
}

/**
 * Вложение для дескриптора ([ProxyFd]): открытое читается прямо из блоков контейнера, защищённое —
 * из расшифрованных байтов в памяти (GCM не читается с середины). Null — нет вложения, ключа, запись уже не
 * прочесть или в памяти ей не поместиться (заметка приехала с телефона побольше): о последнем человеку сказано.
 */
fun mediaSource(context: Context, name: String, key: SecretKey?): RandomSource? {
    val vault = Vault.current ?: return null
    if (!validMediaName(name)) return null
    if (!name.endsWith(".enc")) return readable { vault.openAttachment(name) }?.let { RecordSource(it) }
    return try {
        mediaBytes(name, key)?.let { BytesSource(it, vault) }
    } catch (_: OutOfMemoryError) {
        saveFailed(context, TooBigToSeal())
        null
    }
}

/**
 * Запись, которой уже не прочесть, — как отсутствующая: все копии её блока затёрло нижнее пространство
 * (RFC 7.3, [Space.LostRecordException]) или пространство закрыли посреди чтения. Исключение из эффекта
 * экрана роняет приложение, и заметка с таким вложением падала бы при каждом открытии. Отмену не глотает.
 */
private inline fun <T> readable(read: () -> T?): T? = try {
    read()
} catch (e: CancellationException) {
    throw e
} catch (_: IOException) {
    null
} catch (_: IllegalStateException) {
    null
}

@Suppress("UNUSED_PARAMETER")
fun mediaExists(context: Context, name: String): Boolean = Vault.current?.hasAttachment(name) == true

/** Столько точек остаётся у снимка заметки: 16 МБ в памяти, и текст на длинном скриншоте ещё читается. */
internal const val PHOTO_PIXELS = 2048 * 2048

/** Как разобрать картинку: читать каждую [sample]-ю точку, а прочитанное ужать до [width]×[height]. */
internal data class Fit(val sample: Int, val width: Int, val height: Int)

/**
 * Картинка [width]×[height], ужатая ровно до пределов: [maxPixels] точек, [maxWidth] в ширину, [maxSide] по большей
 * стороне. Меньшая остаётся как есть. Главный предел — на точки: по одной большей стороне длинный скриншот стал бы
 * полоской. Читается она с запасом меньше чем вдвое по стороне, а не влезает и это в [room] точек — реже: прочитанное
 * лежит в памяти рядом с итогом.
 */
internal fun fit(
    width: Int,
    height: Int,
    maxPixels: Int,
    maxWidth: Int = Int.MAX_VALUE,
    maxSide: Int = Int.MAX_VALUE,
    room: Long = Runtime.getRuntime().maxMemory() / 16,
): Fit {
    val pixels = width.toLong() * height
    val scale = minOf(1.0, maxWidth / width.toDouble(), maxSide / max(width, height).toDouble(), sqrt(maxPixels / pixels.toDouble()))
    val w = (width * scale).roundToInt().coerceAtLeast(1)
    val h = (height * scale).roundToInt().coerceAtLeast(1)
    var sample = 1
    while (width / (sample * 2) >= w && height / (sample * 2) >= h || pixels / sample / sample > room) sample *= 2
    return Fit(sample, min(w, max(1, width / sample)), min(h, max(1, height / sample)))
}

/** Картинка из байтов, ужатая до пределов ([fit]) и уже повёрнутая и отражённая по EXIF. */
internal fun decodeFitted(bytes: ByteArray, maxPixels: Int, maxWidth: Int = Int.MAX_VALUE, maxSide: Int = Int.MAX_VALUE): Bitmap? = unlessStarved {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0) return null
    val exif = runCatching { ExifInterface(ByteArrayInputStream(bytes)) }.getOrNull()
    val degrees = exif?.rotationDegrees ?: 0
    // Пределы — для картинки, какой её увидят: у лежащей на боку стороны меняются местами.
    val aside = degrees % 180 != 0
    val fit = with(bounds) {
        fit(if (aside) outHeight else outWidth, if (aside) outWidth else outHeight, maxPixels, maxWidth, maxSide)
    }
    val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
        inSampleSize = fit.sample
    }) ?: return null
    val upright = Matrix().apply {
        // EXIF: сначала отражение, потом поворот.
        if (exif?.isFlipped == true) postScale(-1f, 1f)
        postRotate(degrees.toFloat())
        postScale(
            min(1f, fit.width / (if (aside) bitmap.height else bitmap.width).toFloat()),
            min(1f, fit.height / (if (aside) bitmap.width else bitmap.height).toFloat()),
        )
    }
    val fitted = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, upright, true)
    // Прочитанный снимок больше не нужен: держать в памяти два кадра по десятку мегабайт незачем.
    if (fitted !== bitmap) bitmap.recycle()
    fitted
}

suspend fun importImage(context: Context, uri: Uri, key: SecretKey?): Block? = withContext(Dispatchers.IO) {
    // Не одни исключения: снимок в десятки мегабайт кончается и нехваткой памяти.
    val raw = runCatching { picked(context, uri).use { UnpackBudget(MAX_ENTRY_BYTES).counted(it).readBytes() } }.getOrElse {
        saveFailed(context, it)
        return@withContext null
    }
    importImage(context, raw, key)
}

/**
 * Любой файл вложением: потоком через зашифрованный временный файл — длина заранее неизвестна, а большой
 * файл в память не поместился бы. В защищённую заметку больше [sealedLimit] не берём и до конца не читаем.
 * null — не легло, и человеку сказано почему.
 */
internal suspend fun importFile(context: Context, uri: Uri, key: SecretKey?): Block? = withContext(Dispatchers.IO) {
    try {
        val name = fileLabel(context, uri)
        EphemeralFile(context).use { buffer ->
            picked(context, uri).use { from ->
                val budget = if (key != null) UnpackBudget(sealedLimit()) else UnpackBudget()
                val counted = budget.counted(from)
                val chunk = ByteArray(1 shl 16)
                buffer.outputStream().use { out ->
                    while (true) {
                        // Из заметки ушли — качать гигабайты дальше незачем.
                        ensureActive()
                        val read = counted.read(chunk)
                        if (read < 0) break
                        out.write(chunk, 0, read)
                    }
                }
            }
            Block(
                type = BlockType.FILE,
                html = name,
                file = saveMediaStream(context, buffer.inputStream(), buffer.size, name.substringAfterLast('.', "bin"), key),
                sizeBytes = buffer.size,
                createdAt = System.currentTimeMillis(),
            )
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        saveFailed(context, if (key != null && e is ArchiveTooBig) TooBigToSeal() else e)
        null
    }
}

private fun picked(context: Context, uri: Uri): InputStream =
    context.contentResolver.openInputStream(uri) ?: throw IOException("no stream")

/** Снимок из зашифрованного временного файла — камеры своей или чужой. */
suspend fun importImage(context: Context, shot: EphemeralFile, key: SecretKey?): Block? = withContext(Dispatchers.IO) {
    val raw = runCatching { shot.inputStream().use { it.readBytes() } }.getOrNull()?.takeIf { it.isNotEmpty() }
        ?: return@withContext null
    importImage(context, raw, key)
}

/**
 * Снимок заново, до [PHOTO_PIXELS] точек: заметке хватает, а метаданные (и место съёмки) не переходят. Расширение и
 * байты: JPEG, а у картинки с прозрачными точками — PNG, в JPEG они стали бы чёрными. null — это не картинка.
 */
internal fun reencoded(raw: ByteArray): Pair<String, ByteArray>? = unlessStarved {
    val bitmap = decodeFitted(raw, PHOTO_PIXELS) ?: return null
    val clear = bitmap.hasClearPixels()
    val out = ByteArrayOutputStream()
    val written = bitmap.compress(if (clear) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 88, out)
    bitmap.recycle()
    // Сторон длиннее 65500 точек JPEG не вмещает: пустой файл вместо снимка не нужен.
    if (written) (if (clear) "png" else "jpg") to out.toByteArray() else null
}

/** [Bitmap.hasAlpha] — о формате, а не о точках: у обычного скриншота в PNG он тоже true, а PNG в разы больше JPEG. */
internal fun Bitmap.hasClearPixels(): Boolean {
    if (!hasAlpha()) return false
    val row = IntArray(width)
    return (0 until height).any { y ->
        getPixels(row, 0, width, 0, y, width, 1)
        clear(row)
    }
}

/** Есть ли среди точек ARGB не вполне плотные. */
internal fun clear(pixels: IntArray): Boolean = pixels.any { it ushr 24 != 0xFF }

private fun importImage(context: Context, raw: ByteArray, key: SecretKey?): Block? {
    val (extension, bytes) = reencoded(raw) ?: run {
        saveFailed(context, IOException("not an image"))
        return null
    }
    return Block(
        type = BlockType.IMAGE,
        file = saveMediaOrToast(context, bytes, extension, key) ?: return null,
        sizeBytes = bytes.size.toLong(),
        createdAt = System.currentTimeMillis(),
    )
}

// ---------------------------------------------------------------- image block

/** Ниже этого не опускаемся, каким бы узким ни оказалось окно: это уже мыло, а не фотография. */
private const val MIN_IMAGE_WIDTH = 720

/** Сколько картинок сложено на экране: заметка складывается целиком, и в памяти они все, а не только видимые. */
private var shownImages by mutableIntStateOf(0)

/**
 * Точек на одну картинку, когда на экране их [count]: на все вместе — половина кучи, а на одну не больше шестнадцатой её
 * части (и не больше 100 МБ — такую система не рисует вовсе). Делим на число, кратное восьми: иначе каждая добавленная
 * картинка перечитывала бы все прежние.
 */
internal fun shownPixels(count: Int, heap: Long = Runtime.getRuntime().maxMemory()): Int =
    min(heap / 8 / ((count + 7) / 8 * 8).coerceAtLeast(8), 4L * PHOTO_PIXELS).toInt()

/** До Android 9 картинка со стороной длиннее текстуры не рисуется, а у слабых телефонов текстура — 4096. */
private val SHOWN_SIDE = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) 4096 else Int.MAX_VALUE

/** Картинки заметки разбираются по две: прочитанное бывает вчетверо больше показанного, и у всех сразу не поместилось бы. */
private val ImageThreads = Dispatchers.IO.limitedParallelism(2)

@Composable
fun ImageBlockView(
    block: Block,
    key: SecretKey?,
    /** Дорисовать: есть только у рисунков, сделанных в самом приложении. */
    onEdit: (() -> Unit)? = null,
    /** Текст на снимке: включить — прочесть и показать под ним, выключить — убрать. null — без кнопки. */
    ocr: Ocr? = null,
    onDelete: (() -> Unit)?,
) = Column(Modifier.fillMaxWidth()) {
    val context = LocalContext.current
    var bitmap by remember(block.file) { mutableStateOf<ImageBitmap?>(null) }
    var menu by remember { mutableStateOf(false) }
    // Картинка рисуется во всю ширину и не крупнее, поэтому и разбирать её шире окна незачем.
    val maxWidth = LocalWindowInfo.current.containerSize.width.coerceAtLeast(MIN_IMAGE_WIDTH)

    DisposableEffect(Unit) {
        shownImages++
        onDispose { shownImages-- }
    }
    LaunchedEffect(block.file, maxWidth) {
        // Картинок прибавилось — доля каждой меньше: перечитываем. Не вышло — остаётся прежняя.
        snapshotFlow { shownPixels(shownImages) }.collectLatest { pixels ->
            withContext(ImageThreads) {
                readMedia(context, block.file, key)?.let { decodeFitted(it, pixels, maxWidth, SHOWN_SIDE)?.asImageBitmap() }
            }?.let { bitmap = it }
        }
    }

    Box(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        val shape = RoundedCornerShape(14.dp)
        val image = bitmap
        if (image == null) {
            Box(
                Modifier.fillMaxWidth().height(160.dp).clip(shape)
                    .background(MaterialTheme.colorScheme.surfaceVariant)
            )
        } else {
            androidx.compose.foundation.Image(
                bitmap = image,
                contentDescription = stringResource(R.string.photo),
                contentScale = ContentScale.FillWidth,
                modifier = Modifier.fillMaxWidth().clip(shape),
            )
        }
        if (onDelete != null) Row(Modifier.align(Alignment.TopEnd).padding(6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (ocr != null) OcrButton(block, ocr, onPhoto = true)
            Box {
            IconButton(
                onClick = { menu = true },
                // Кнопка лежит поверх произвольного фото, поэтому носит свою подложку:
                // без неё контраст иконки не гарантирован.
                modifier = Modifier.size(TOUCH_TARGET).clip(CircleShape).background(Color.Black.copy(alpha = 0.55f)),
            ) {
                Icon(
                    painterResource(R.drawable.ic_more),
                    contentDescription = stringResource(R.string.menu),
                    tint = Color.White,
                )
            }
            ActionMenu(
                menu,
                { menu = false },
                listOfNotNull(
                    onEdit?.let { MenuAction(R.drawable.ic_edit, stringResource(R.string.edit_drawing), onClick = it) },
                    MenuAction(R.drawable.ic_trash, stringResource(R.string.delete_photo), danger = true, onClick = onDelete),
                ),
            )
            }
        }
    }
    if (ocr != null) OcrText(block, ocr)
}

// ---------------------------------------------------------------- text on attachments

/** Чтение текста на вложении: идёт ли, не вышло ли и что нажали. */
class Ocr(val running: Boolean, val failed: Boolean, val onToggle: () -> Unit)

/** Можно ли прочесть текст во вложении: снимок, картинка файлом или PDF. */
fun ocrReadable(block: Block): Boolean = when (block.type) {
    BlockType.IMAGE -> true
    BlockType.FILE -> ocrPdf(block) || block.html.ifBlank { block.file }.substringAfterLast('.', "").lowercase() in IMAGE_EXTENSIONS
    else -> false
}

fun ocrPdf(block: Block): Boolean = block.html.ifBlank { block.file }.substringAfterLast('.', "").lowercase() == "pdf"

/** Большая сторона страницы PDF для чтения; снимок читается таким, до какого ужимаются снимки заметок ([PHOTO_PIXELS]). */
private const val OCR_SIDE = 2048

/** shortcut: читаются первые страницы PDF — минуты работы процессора и память на большее; нужно — читать в фоне. */
private const val OCR_MAX_PAGES = 30

/**
 * Текст вложения своей моделью: снимок — целиком, PDF — по странице, отрисованной системой. Расшифрованное лежит
 * только в памяти. null — модель не открылась или файл не прочесть. [alive] — бросить на полпути.
 */
internal fun ocrAttachment(context: Context, prefs: Prefs, block: Block, key: SecretKey?, alive: () -> Boolean): String? =
    openOcr(context, prefs)?.use { readAttachment(context, it, block, key, alive) }

/** То же уже открытой моделью — когда вложений много, модель открывается один раз. */
internal fun readAttachment(context: Context, ocr: OcrEngine, block: Block, key: SecretKey?, alive: () -> Boolean): String? =
    if (ocrPdf(block)) {
        val source = mediaSource(context, block.file, key) ?: return null
        val fd = ProxyFd.read(context, source)
        val pdf = try {
            PdfRenderer(fd)
        } catch (e: Throwable) {
            fd.close()
            throw e
        }
        pdf.use {
            (0 until min(pdf.pageCount, OCR_MAX_PAGES)).asSequence().takeWhile { alive() }.map { index ->
                pdf.openPage(index).use { page ->
                    val scale = OCR_SIDE / max(page.width, page.height).coerceAtLeast(1).toFloat()
                    val bitmap = createBitmap(
                        (page.width * scale).toInt().coerceAtLeast(1),
                        (page.height * scale).toInt().coerceAtLeast(1),
                    )
                    // Страница рисуется прозрачной: без белого под ней чёрный текст лёг бы на чёрное.
                    bitmap.eraseColor(android.graphics.Color.WHITE)
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    try {
                        ocr.read(bitmap, alive)
                    } finally {
                        bitmap.recycle()
                    }
                }
            }.filter { it.isNotBlank() }.joinToString("\n\n")
        }
    } else {
        val bitmap = readMedia(context, block.file, key)?.let { decodeFitted(it, PHOTO_PIXELS) } ?: return null
        try {
            ocr.read(bitmap, alive)
        } finally {
            bitmap.recycle()
        }
    }

/** Значок «текст на снимке»: включён, когда текст уже прочтён и лежит под вложением. */
@Composable
private fun OcrButton(block: Block, ocr: Ocr, onPhoto: Boolean) {
    val on = block.transcript.isNotBlank()
    val colors = MaterialTheme.colorScheme
    // На фото кнопка носит свою подложку, как и меню рядом: контраст поверх снимка иначе не гарантирован.
    val background = when {
        on -> colors.primary
        onPhoto -> Color.Black.copy(alpha = 0.55f)
        else -> Color.Transparent
    }
    val tint = when {
        on -> colors.onPrimary
        onPhoto -> Color.White
        else -> colors.onSurfaceVariant
    }
    // Переключатель, а не кнопка: TalkBack говорит «Текст на снимке, вкл» — включено ли, слышно без цвета.
    IconToggleButton(
        checked = on,
        onCheckedChange = { ocr.onToggle() },
        enabled = !ocr.running,
        modifier = Modifier.size(TOUCH_TARGET).clip(CircleShape).background(background),
    ) {
        Icon(painterResource(R.drawable.ic_text_scan), contentDescription = stringResource(R.string.ocr_label), tint = tint)
    }
}

/** Под вложением: ход чтения, неудача или прочтённый текст — его можно выделить и скопировать. */
@Composable
private fun OcrText(block: Block, ocr: Ocr) {
    when {
        ocr.running -> Row(
            Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            LinearProgressIndicator(Modifier.weight(1f))
            Text(
                stringResource(R.string.ocr_running),
                fontSize = 12.sp,
                color = LocalNoteInk.current(MaterialTheme.colorScheme.onSurfaceVariant),
                modifier = Modifier.liveStatus(),
            )
        }
        ocr.failed -> Text(
            stringResource(R.string.ocr_failed),
            color = LocalNoteInk.current(MaterialTheme.colorScheme.error),
            fontSize = 13.sp,
            modifier = Modifier.padding(top = 4.dp, bottom = 6.dp).liveStatus(),
        )
        block.transcript.isNotBlank() -> SelectionContainer {
            Text(
                block.transcript,
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 15.sp,
                modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .padding(12.dp),
            )
        }
    }
}

// ---------------------------------------------------------------- audio block

/**
 * Столбиков в волне. Ровно столько и рисуется, поэтому в заметке хранится тоже столько:
 * час записи — это 36 000 замеров громкости, и все они ездили бы в JSON заметки, в базу,
 * в синхронизацию и обратно при каждом автосохранении.
 */
private const val WAVE_BARS = 48

private fun List<Int>.resample(count: Int): List<Int> {
    if (isEmpty()) return List(count) { 6 }
    if (size <= count) return this
    val step = size.toFloat() / count
    return List(count) { i ->
        val from = (i * step).toInt()
        val to = ((i + 1) * step).toInt().coerceIn(from + 1, size)
        subList(from, to).average().toInt()
    }
}

/**
 * Вложенный файл: имя, размер и открытие тем, чем его умеет открывать система. Чужому приложению
 * вложение отдаётся по временной ссылке [VaultProvider] — расшифрованным на лету, без копии на диске.
 */
@Composable
fun FileBlockView(block: Block, key: SecretKey?, ocr: Ocr? = null, onDelete: (() -> Unit)?) = Column(Modifier.fillMaxWidth()) {
    val context = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    var shared by remember { mutableStateOf<Uri?>(null) }
    var noApp by remember { mutableStateOf(false) }

    DisposableEffect(block.file) {
        onDispose { VaultProvider.revoke(shared) }
    }

    fun open() {
        VaultProvider.revoke(shared)
        // Имя показывается человеку и приходит из тела заметки: в ссылке оно только подпись.
        val uri = VaultProvider.share(context, block.file, key, block.html).also { shared = it }
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, context.contentResolver.getType(uri) ?: "*/*")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (runCatching { context.startActivity(intent) }.isFailure) noApp = true
    }

    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(role = Role.Button) { open() }
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painterResource(R.drawable.ic_text),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(24.dp),
        )
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(
                block.html.ifBlank { stringResource(R.string.attach_file) },
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
            )
            Text(
                block.sizeBytes.asSize(context),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (ocr != null && onDelete != null) OcrButton(block, ocr, onPhoto = false)
        if (onDelete != null) Box {
            IconButton(onClick = { menu = true }) {
                Icon(
                    painterResource(R.drawable.ic_more),
                    contentDescription = stringResource(R.string.menu),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            ActionMenu(
                menu,
                { menu = false },
                listOf(MenuAction(R.drawable.ic_trash, stringResource(R.string.delete), danger = true, onClick = onDelete)),
            )
        }
    }

    if (ocr != null) OcrText(block, ocr)

    if (noApp) {
        NoticeDialog(
            title = stringResource(R.string.no_file_app),
            message = stringResource(R.string.no_file_app_msg),
            icon = R.drawable.ic_export,
            tint = MaterialTheme.colorScheme.error,
            onDismiss = { noApp = false },
        )
    }
}

/** Готовый проигрыватель и дескриптор под ним; null — вложения не прочесть. */
private fun preparePlayer(context: Context, file: String, key: SecretKey?): Pair<MediaPlayer, ParcelFileDescriptor>? {
    val source = mediaSource(context, file, key) ?: return null
    val fd = runCatching { ProxyFd.read(context, source) }.getOrElse {
        source.close()
        return null
    }
    val player = MediaPlayer()
    return runCatching {
        player.setDataSource(fd.fileDescriptor)
        player.prepare()
        player to fd
    }.getOrElse {
        player.release()
        runCatching { fd.close() }
        null
    }
}

@Composable
fun AudioBlockView(
    block: Block,
    key: SecretKey?,
    transcribing: Boolean,
    transcriptionFailed: Boolean,
    onTranscribe: () -> Unit,
    /** Просмотр разметки показывает те же вложения, но убирать их оттуда нечему: там null. */
    onDelete: (() -> Unit)?,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    // Дескриптор живёт, пока играет проигрыватель: за ним — блоки контейнера, а не файл на диске.
    var descriptor by remember { mutableStateOf<ParcelFileDescriptor?>(null) }
    var preparing by remember { mutableStateOf(false) }
    var playing by remember { mutableStateOf(false) }
    var position by remember { mutableIntStateOf(0) }
    var menu by remember { mutableStateOf(false) }

    DisposableEffect(block.file) {
        onDispose {
            // Файл сменил имя (сменили защиту) — проигрыватель освобождён, и держать его здесь
            // нельзя: следующее «Играть» обратилось бы к уже освобождённому.
            player?.release()
            player = null
            playing = false
            runCatching { descriptor?.close() }
            descriptor = null
        }
    }

    // Ушли из приложения — пауза. Звук идёт дескриптором через наш же поток, а без службы и медиасессии процесс
    // в фоне через минуту-другую замораживают: проигрывание застряло бы посреди записи.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && player?.isPlaying == true) {
                player?.pause()
                playing = false
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    /** Тап по полоске — перемотка: полоска знает, какой миллисекунде соответствует место. */
    fun tap(ms: Int) {
        player?.seekTo(ms)
        position = ms
    }

    LaunchedEffect(playing) {
        while (playing) {
            position = player?.currentPosition ?: 0
            delay(60)
        }
    }

    fun toggle() {
        val existing = player
        if (existing != null) {
            if (existing.isPlaying) {
                existing.pause()
                playing = false
            } else {
                existing.start()
                playing = true
            }
            return
        }
        // Второе касание, пока готовится первый проигрыватель, завело бы ещё один: играли бы оба, а остановить
        // можно было бы только последний.
        if (preparing) return
        preparing = true
        scope.launch {
            // Экран могли закрыть, пока готовился проигрыватель: onDispose освобождает то, что лежит в player, а туда
            // он попадает только ниже. Поэтому присваиваем внутри: отмена на выходе из withContext его потеряла бы.
            var made: Pair<MediaPlayer, ParcelFileDescriptor>? = null
            try {
                withContext(Dispatchers.IO) { made = preparePlayer(context, block.file, key) }
                val (fresh, fd) = made ?: return@launch
                made = null
                fresh.setOnCompletionListener {
                    playing = false
                    position = 0
                    it.seekTo(0)
                }
                player = fresh
                descriptor = fd
                // Ушли из приложения, пока он готовился: в фоне не начинаем.
                if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                    fresh.start()
                    playing = true
                }
            } finally {
                preparing = false
                made?.let { (fresh, fd) ->
                    fresh.release()
                    runCatching { fd.close() }
                }
            }
        }
    }

    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(12.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = { toggle() },
                modifier = Modifier.size(TOUCH_TARGET).clip(CircleShape).background(MaterialTheme.colorScheme.primary),
            ) {
                Icon(
                    painterResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play),
                    contentDescription = stringResource(if (playing) R.string.pause else R.string.play),
                    tint = MaterialTheme.colorScheme.onPrimary,
                )
            }
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                val duration = block.durationMs.coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
                val seekLabel = stringResource(R.string.audio_position)
                val seekState = stringResource(R.string.of_total, position.toLong().asDuration(), block.durationMs.asDuration())
                Waveform(
                    amps = block.amps,
                    // Тап по полоске TalkBack не сделает: та же перемотка — действием ползунка, место — словами.
                    modifier = Modifier.fillMaxWidth().height(28.dp).clearAndSetSemantics {
                        if (duration > 0) {
                            contentDescription = seekLabel
                            stateDescription = seekState
                            progressBarRangeInfo = ProgressBarRangeInfo(position.toFloat(), 0f..duration.toFloat())
                            setProgress { tap(it.toInt().coerceIn(0, duration)); true }
                        }
                    },
                    positionMs = position,
                    durationMs = duration,
                    onTap = ::tap,
                )
                Text(
                    "${block.createdAt.asListDate()} · ${block.sizeBytes.asSize(context)}",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            Text(
                (if (playing || position > 0) position.toLong() else block.durationMs).asDuration(),
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (onDelete != null) Box {
                IconButton(onClick = { menu = true }) {
                    Icon(
                        painterResource(R.drawable.ic_more),
                        contentDescription = stringResource(R.string.menu),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                ActionMenu(
                    menu,
                    { menu = false },
                    listOf(
                        MenuAction(
                            R.drawable.ic_text,
                            stringResource(if (block.transcript.isBlank()) R.string.transcribe else R.string.transcribe_again),
                            enabled = !transcribing,
                            onClick = onTranscribe,
                        ),
                        MenuAction(R.drawable.ic_trash, stringResource(R.string.delete_recording), danger = true, onClick = onDelete),
                    ),
                )
            }
        }
        if (transcribing) {
            Row(
                Modifier.fillMaxWidth().padding(top = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                LinearProgressIndicator(Modifier.weight(1f))
                Text(
                    stringResource(R.string.transcribing_audio),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.liveStatus(),
                )
            }
        } else if (transcriptionFailed) {
            Text(
                stringResource(R.string.transcription_failed),
                color = MaterialTheme.colorScheme.error,
                fontSize = 13.sp,
                modifier = Modifier.padding(top = 10.dp).liveStatus(),
            )
        }
        if (block.transcript.isNotBlank()) {
            if (block.transcriptLanguage.isNotBlank()) {
                Text(
                    block.transcriptLanguage.uppercase(),
                    color = MaterialTheme.colorScheme.primary,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(top = 10.dp),
                )
            }
            Text(
                block.transcript,
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 15.sp,
                modifier = Modifier.padding(top = if (block.transcriptLanguage.isBlank()) 10.dp else 2.dp),
            )
        }
    }
}

/**
 * Полоска записи. Тап отдаёт миллисекунду, на которую пришлось касание, — по ней перематывают.
 */
@Composable
private fun Waveform(
    amps: List<Int>,
    modifier: Modifier,
    positionMs: Int = 0,
    durationMs: Int = 0,
    onTap: ((Int) -> Unit)? = null,
) {
    val played = MaterialTheme.colorScheme.primary
    val rest = MaterialTheme.colorScheme.outline
    val touch = if (onTap == null) modifier else modifier.pointerInput(durationMs) {
        detectTapGestures { onTap((it.x / size.width * durationMs).toInt().coerceIn(0, durationMs)) }
    }
    Canvas(touch) {
        val bars = amps.resample(WAVE_BARS)
        val gap = size.width / bars.size
        val width = (gap * 0.45f).coerceAtLeast(1.5f)
        // Без длительности это индикатор уровня при записи: он закрашен целиком.
        val progress = if (durationMs <= 0) 1f else positionMs.toFloat() / durationMs
        bars.forEachIndexed { index, amp ->
            val height = (size.height * (0.12f + 0.88f * (amp / 100f).coerceIn(0f, 1f)))
            val x = index * gap + gap / 2
            drawLine(
                color = if (index.toFloat() / bars.size <= progress) played else rest,
                start = androidx.compose.ui.geometry.Offset(x, (size.height - height) / 2),
                end = androidx.compose.ui.geometry.Offset(x, (size.height + height) / 2),
                strokeWidth = width,
                cap = androidx.compose.ui.graphics.StrokeCap.Round,
            )
        }
    }
}

// ---------------------------------------------------------------- recorder

/** Запас до предела: столько звука ещё дойдёт, пока запись останавливается (48 кбит/с). */
private const val RECORD_TAIL = 64L * 1024

/**
 * Inline recording bar. The mic permission is checked by the caller before this is shown.
 * Запись идёт в [EphemeralFile] через pipe: открытого звука на диске нет ни секунды.
 *
 * Записанное пропадает только по крестику, и тот переспрашивает. Любой другой уход — из заметки, по ссылке,
 * из приложения, замок — останавливает запись и сохраняет её в заметку через [onDone]: он может прийти,
 * когда полосы уже нет. [stop] — то же по просьбе редактора. Не легло (кончилось место) — [onStuck]: полоса остаётся,
 * и «Сохранить» пробует снова.
 */
@Composable
fun AudioRecorderBar(
    vm: NotesVm,
    key: SecretKey?,
    stop: Boolean = false,
    onDone: (Block) -> Unit,
    onStuck: () -> Unit = {},
    onCancel: () -> Unit,
) {
    val context = LocalContext.current
    val amps = remember { mutableListOf<Int>() }
    var elapsed by remember { mutableIntStateOf(0) }
    var level by remember { mutableIntStateOf(0) }
    val recorder = remember {
        @Suppress("DEPRECATION")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(context) else MediaRecorder()
    }
    val target = remember { EphemeralFile(context) }
    // Перекладывает звук из pipe в target; finish() ждёт, пока он дочитает.
    val copier = remember { AtomicReference<Thread>() }
    // Звук перестал ложиться (кончилось место): записанное до того сохраняется, но не молча.
    val broken = remember { AtomicReference<Exception>() }
    var failed by remember { mutableStateOf(false) }
    // Запись уже сохраняется или выброшена: второй раз её не трогают ни кнопки, ни уход с экрана.
    val settled = remember { AtomicBoolean(false) }
    // Полосы больше нет: пробовать сохранить ещё раз будет некому.
    val gone = remember { AtomicBoolean(false) }
    var stopped by remember { mutableStateOf(false) }
    // Сохраняют эффекты, запомнившие первый finish(), а защиту заметки могли сменить посреди записи: ключ и ответы —
    // нынешние, иначе запись легла бы под старым ключом и потерялась, если редактора уже нет.
    val currentKey by rememberUpdatedState(key)
    val done by rememberUpdatedState(onDone)
    val stuck by rememberUpdatedState(onStuck)
    val cancel by rememberUpdatedState(onCancel)
    var confirmDiscard by remember { mutableStateOf(false) }

    fun release() {
        runCatching { recorder.release() }
        target.close()
    }

    /**
     * Остановить и сохранить. Мимо области экрана и под воротами сеанса ([NotesVm.hold]): уход из заметки и
     * из приложения и замок дожидаются сохранения, а не обрывают его.
     */
    fun finish() {
        if (failed || !settled.compareAndSet(false, true)) return
        stopped = true
        val duration = elapsed.toLong()
        val captured = if (amps.isEmpty()) emptyList() else amps.toList().resample(WAVE_BARS)
        val job = vm.hold {
            var lost = false
            val block = try {
                withContext(Dispatchers.IO) {
                    runCatching { recorder.stop() }
                    // stop() закрывает копии pipe у медиасервера — поток дочитывает остаток и выходит.
                    copier.get()?.join()
                    broken.get()?.let { saveFailed(context, it) }
                    val size = target.size
                    if (size <= 0) return@withContext null
                    val saved = try {
                        try {
                            saveMediaStream(context, target.inputStream(), size, "aac", currentKey)
                        } catch (_: TooBigToSeal) {
                            // Второй копии нет: пусть лежит открытой, под ключ её переложит [NotesVm.seal].
                            saveMediaStream(context, target.inputStream(), size, "aac", null).also { keptOpen(context) }
                        }
                    } catch (e: Exception) {
                        // Приложение не падает, и человеку сказано почему, как в [saveMediaOrToast].
                        saveFailed(context, e)
                        lost = true
                        return@withContext null
                    }
                    Block(
                        type = BlockType.AUDIO,
                        file = saved,
                        durationMs = duration,
                        amps = captured,
                        sizeBytes = size,
                        createdAt = System.currentTimeMillis(),
                    )
                }
            } finally {
                if (!lost || gone.get()) release()
            }
            when {
                block != null -> vm.held { done(block) }
                lost && !gone.get() -> {
                    settled.set(false)
                    stuck()
                }
                else -> cancel()
            }
        }
        // Ворота закрыты — замок уже пишет последнее, сохранять некуда.
        if (job == null) {
            release()
            cancel()
        }
    }

    fun discard() {
        if (!settled.compareAndSet(false, true)) return
        release()
        cancel()
    }

    DisposableEffect(Unit) {
        var sink: ParcelFileDescriptor? = null
        val started = runCatching {
            // Пишет медиасервер, а в файлы appfuse ([EphemeralFile.fd]) SELinux пускает его только читать
            // (`allow mediaserver app_fuse_file:file { read getattr }`) — запись не начиналась вовсе. Pipe
            // приложения ему писать можно, но перемотки в pipe нет, поэтому формат — AAC в ADTS: MPEG-4
            // в конце дописывает заголовок в начало файла.
            val (source, write) = ParcelFileDescriptor.createPipe()
            sink = write
            copier.set(thread(name = "recorder") {
                try {
                    ParcelFileDescriptor.AutoCloseInputStream(source).use { it.copyTo(target.outputStream()) }
                } catch (e: Exception) {
                    // Запись выбросили посреди — тоже сюда: файл уже стёрт, и спрашивать о сбое некому.
                    broken.set(e)
                }
            })
            // Источник для распознавания, а не «микрофон вообще»: система сама включает на нём
            // подавление шума и автоусиление, настроенные под речь, — своего кода и своих
            // библиотек под это не нужно.
            recorder.setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
            recorder.setOutputFormat(MediaRecorder.OutputFormat.AAC_ADTS)
            recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            // Пишем сразу в том виде, в каком звук нужен модели: моно 16 кГц. Пересчёт при
            // разборе становится ничем, а запись худеет вдвое. Речи этого хватает с запасом,
            // сорок четыре килогерца в голосовой заметке не слышны никому.
            recorder.setAudioChannels(1)
            recorder.setAudioEncodingBitRate(48_000)
            recorder.setAudioSamplingRate(16_000)
            recorder.setOutputFile(write.fileDescriptor)
            recorder.prepare()
            // У медиасервера своя копия; наша не дала бы потоку увидеть конец записи после stop().
            write.close()
            recorder.start()
        }.onFailure { saveFailed(context, it) }.isSuccess
        if (!started) failed = true
        onDispose {
            runCatching { sink?.close() }
            gone.set(true)
            // Ушли из заметки (назад, ссылка, другая заметка на планшете) — запись сохраняется, а не пропадает.
            if (started) finish() else release()
        }
    }

    // Уход из приложения — домой, кнопка питания, звонок. В фоне Android всё равно глушит микрофон, а замок
    // закрывает заметку, и полоса может уйти уже после него: сохраняем сейчас, пока хранилище открыто.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_PAUSE) finish() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(stop) { if (stop) finish() }

    LaunchedEffect(failed) {
        if (failed) {
            cancel()
            return@LaunchedEffect
        }
        val startedAt = SystemClock.elapsedRealtime()
        while (!stopped) {
            delay(100)
            // Дальше предела защищённая заметка запись не примет — сохраняем, пока помещается, и говорим почему.
            val full = currentKey != null && target.size > sealedLimit() - RECORD_TAIL
            if (full) saveFailed(context, TooBigToSeal())
            if (full || broken.get() != null) {
                finish()
                break
            }
            elapsed = (SystemClock.elapsedRealtime() - startedAt).toInt()
            level = runCatching { recorder.maxAmplitude * 100 / 32767 }.getOrDefault(0)
            amps += level
        }
    }

    // Крестик стоит рядом с «сохранить», а записанное уходит без возврата: спрашиваем, как при удалении записи.
    if (confirmDiscard) {
        DeleteConfirm(title = stringResource(R.string.delete_recording), onDismiss = { confirmDiscard = false }) {
            confirmDiscard = false
            discard()
        }
    }

    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surface)
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(16.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            Modifier.size(10.dp).clip(CircleShape).background(MaterialTheme.colorScheme.error)
        )
        // Объявляется начало записи, а не каждая секунда счётчика рядом.
        Text(stringResource(R.string.recording), color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.liveStatus())
        Waveform(amps.takeLast(WAVE_BARS), Modifier.weight(1f).height(24.dp).clearAndSetSemantics { })
        Text(
            elapsed.toLong().asDuration(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 13.sp,
        )
        IconButton(onClick = { confirmDiscard = true }) {
            Icon(painterResource(R.drawable.ic_close), contentDescription = stringResource(R.string.cancel))
        }
        IconButton(
            onClick = { finish() },
            modifier = Modifier.size(TOUCH_TARGET).clip(CircleShape).background(MaterialTheme.colorScheme.primary),
        ) {
            Icon(
                painterResource(R.drawable.ic_check),
                contentDescription = stringResource(R.string.save),
                tint = MaterialTheme.colorScheme.onPrimary,
            )
        }
    }
}

// ---------------------------------------------------------------- dictation

/** Как часто полоска диктовки сдвигается на палку. Десять с небольшим кадров в секунду — глазу хватает. */
private const val DICTATION_TICK_MS = 60L

/** Ширина полоски. Постоянная нарочно: диктовка бывает долгой, а панель прыгать не должна. */
private val DICTATION_WAVE = 150.dp

/**
 * Полоска диктовки. Пока движок заводится (своя модель поднимает веса секунды) — кружок
 * ожидания; отозвался — живой звук с микрофона.
 *
 * Длина полоски постоянная, сменяются только палки: новый уровень вытесняет самый старый.
 * Поэтому молчание видно ровной чертой — там, где ничего не сказано, в заметку ничего и не
 * пишется, и полоска не замирает на последнем слове, делая вид, что человек ещё говорит.
 *
 * Текста здесь нет: разобранное уходит в заметку сразу, куском за куском, и читать его надо
 * там, а не в панели.
 */
@Composable
fun DictationBar(hearing: Boolean, finishing: Boolean, level: Int, onStop: () -> Unit) {
    val bars = remember { mutableStateListOf<Int>().apply { repeat(WAVE_BARS) { add(0) } } }
    // Громкость читаем ту, что сейчас, а не ту, что была при заводе цикла: цикл живёт весь
    // сеанс диктовки, а уровень меняется по десять раз в секунду.
    val loud by rememberUpdatedState(level)
    LaunchedEffect(hearing) {
        if (!hearing) return@LaunchedEffect
        while (true) {
            delay(DICTATION_TICK_MS)
            bars.removeAt(0)
            bars.add(loud)
        }
    }

    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surface)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
                .padding(start = 18.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val label = stringResource(
                when {
                    finishing -> R.string.transcribing_audio
                    hearing -> R.string.listening
                    else -> R.string.connecting
                }
            )
            if (hearing && !finishing) {
                Waveform(
                    bars,
                    Modifier
                        .width(DICTATION_WAVE)
                        .height(26.dp)
                        // Полоска — картинка звука: проводнику по экрану читаем состояние,
                        // а не полсотни палок.
                        .semantics { contentDescription = label },
                )
            } else {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Text(
                    label,
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            IconButton(onClick = onStop) {
                Icon(
                    painterResource(R.drawable.ic_close),
                    contentDescription = stringResource(R.string.done),
                )
            }
        }
    }
}
