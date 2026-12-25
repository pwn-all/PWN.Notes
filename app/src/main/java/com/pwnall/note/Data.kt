package com.pwnall.note

import androidx.compose.runtime.Immutable
import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Update
import androidx.room.Upsert
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import android.text.format.DateUtils
import android.text.format.Formatter
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

enum class BlockType { TEXT, HEAD, BULLET, NUMBER, CHECK, QUOTE, IMAGE, AUDIO, LOCATION, FILE, CODE, TABLE }

/** Выравнивание строки. START/END, а не LEFT/RIGHT: платформа сама развернёт их в RTL-языках. */
enum class Align { START, CENTER, END }

/**
 * Один штрих рисунка: цвет, толщина и точки подряд как `x, y, x, y…`.
 *
 * [widths] — толщина в каждой точке: перо сообщает нажим, и линия под нажимом толще. Пусто —
 * вся линия одной толщины [width], так рисуют пальцем и так лежат все старые рисунки.
 * [eraser] — штрих не кладёт краску, а стирает уже нарисованное: рисунок остаётся набором
 * штрихов, поэтому стёртое всегда можно вернуть отменой.
 */
@Immutable
@Serializable
data class Stroke(
    val color: Int = 0,
    val width: Float = 3f,
    val points: List<Float> = emptyList(),
    val widths: List<Float> = emptyList(),
    val eraser: Boolean = false,
)

/**
 * Рисунок от руки. Лежит прямо в блоке, рядом со ссылкой на его же PNG: картинка нужна,
 * чтобы вложение открывалось где угодно и попадало в выгрузку, а штрихи — чтобы рисунок
 * можно было открыть и дорисовать.
 *
 * shortcut: штрихи едут в теле заметки, поэтому очень длинный рисунок её утяжеляет. Станет
 * заметно — класть их отдельным файлом в `media` рядом с картинкой.
 */
@Immutable
@Serializable
data class Sketch(
    val width: Float = 0f,
    val height: Float = 0f,
    val strokes: List<Stroke> = emptyList(),
    /** Цвет подложки ARGB. 0 — подложки нет вовсе, и картинка остаётся прозрачной. */
    val background: Int = 0,
)

/** One line / attachment of a note. Flat on purpose: one class serialises without polymorphism setup. */
@Immutable
@Serializable
data class Block(
    val id: String = UUID.randomUUID().toString(),
    val type: BlockType = BlockType.TEXT,
    /** Inline HTML (`<b>`, `<i>`) produced by [android.text.Html]. Empty for media blocks. */
    val html: String = "",
    /**
     * Уровень заголовка, 1..6 — столько же решёток в разметке. 0 — уровень не задан:
     * так лежат все заголовки, набранные кнопкой в тексте, и пишутся они как `##`.
     */
    val level: Int = 0,
    val align: Align = Align.START,
    val done: Boolean = false,
    /** File name inside `filesDir/media`. Suffixed `.enc` when the note is encrypted. */
    val file: String = "",
    val durationMs: Long = 0,
    val amps: List<Int> = emptyList(),
    val sizeBytes: Long = 0,
    val createdAt: Long = 0,
    /**
     * Распознанный текст вложения: расшифровка голосовой записи или текст на снимке и в файле (картинка, PDF).
     * Участвует в поиске; для защищённой заметки шифруется вместе со всем body.
     */
    val transcript: String = "",
    /** Определённый движком язык, BCP-47. Пусто — движок язык не сообщил. */
    val transcriptLanguage: String = "",
    /**
     * Геометка: координаты, высота над уровнем моря и заявленная точность в метрах.
     * Высота и точность — nullable, а не NaN и не -1: JSON не умеет специальные значения с плавающей точкой,
     * и такой блок ломал бы сохранение всей заметки.
     */
    val latitude: Double = 0.0,
    val longitude: Double = 0.0,
    val altitude: Double? = null,
    val accuracy: Float? = null,
    /**
     * Язык блока кода — ключ из [com.pwnall.note.Lang]. У остальных блоков пусто.
     * Сам код лежит в [html] экранированным, как и любой другой текст блока.
     */
    val lang: String = "",
    /** Строки таблицы, первая — заголовок. У остальных блоков пусто. */
    val rows: List<List<String>> = emptyList(),
    /** Таблица как база: типы столбцов, сортировка, фильтр ([TableMeta]). null — простая таблица. */
    val table: TableMeta? = null,
    /** Штрихи рисунка, если картинку нарисовали в самом приложении. У остальных блоков пусто. */
    val sketch: Sketch? = null,
) {
    val isText get() = type == BlockType.TEXT || type == BlockType.HEAD ||
        type == BlockType.BULLET || type == BlockType.NUMBER || type == BlockType.CHECK ||
        type == BlockType.QUOTE

    /** Текст блока для поиска и превью: у таблицы это все ячейки подряд. Ячейка и расшифровка — не HTML: «<5» в них буквы. */
    fun searchText(): String = when (type) {
        BlockType.TABLE -> escapeHtmlText(rows.joinToString(" ") { it.joinToString(" ") })
        BlockType.AUDIO -> escapeHtmlText(transcript)
        else -> html
    }
}

@Immutable
@Serializable
// Индекс по файлам — покрывающий: ссылки на вложения считаются без чтения тел заметок.
@Entity(tableName = "notes", indices = [Index(value = ["media", "bgPhoto"])])
data class Note(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val title: String = "",
    /** Blocks as JSON, or Base64(iv|ciphertext) when [encrypted]. */
    val body: String = "",
    /** Plain text for list preview + search. Always empty for encrypted notes. */
    val preview: String = "",
    val tag: String = "",
    val encrypted: Boolean = false,
    val pinned: Boolean = false,
    val hint: String = "",
    val bioUnlock: Boolean = false,
    /**
     * PBKDF2 salt, encrypted notes only: `итерации:base64`, у переведённых с прежнего формата —
     * `итерации:base64:конверт`, у не переведённых — голый base64 ([Crypto.noteKey]).
     */
    val salt: String = "",
    /** Space separated media file names — lets us clean up files of notes we cannot decrypt. */
    val media: String = "",
    val updatedAt: Long = System.currentTimeMillis(),
    /** Когда заметку выбросили в корзину. 0 — она жива. */
    val deletedAt: Long = 0,
    /** Когда напомнить. 0 — напоминания нет. */
    val remindAt: Long = 0,
    /** Папка заметки. Пусто — заметка лежит в корне. */
    val folderId: String = "",
    /** В архиве: из основного списка убрана, но не удалена. */
    val archived: Boolean = false,
    /** В избранном. Отдельно от [pinned]: закрепление двигает заметку вверх, избранное — нет. */
    val favorite: Boolean = false,
    /** Шаблон: в общем списке не показывается, из него создают новые заметки. */
    val template: Boolean = false,
    /**
     * Весь текст заметки одной строкой — по нему идёт полнотекстовый поиск.
     * У защищённых заметок всегда пусто: их содержимое не индексируется (решение осознанное,
     * см. отчёт по конкурентам). [preview] остаётся коротким — он только для карточки в списке.
     */
    val plain: String = "",
    /**
     * Текст вложений одной строкой — распознанный на снимках и в файлах ([attachedOf]). Отдельно от [plain]: в превью
     * его нет, а поиск смотрит сюда, только когда в нём включён значок вложений. У защищённых заметок пусто.
     */
    val attached: String = "",
    /**
     * Напоминание по месту: широта, долгота и радиус в метрах. Радиус 0 — напоминания нет.
     * Координаты дублируются здесь, а не читаются из блока-геометки: геозону надо заводить
     * заново после перезагрузки, и разбирать ради этого тело каждой заметки незачем.
     */
    val placeLat: Double = 0.0,
    val placeLon: Double = 0.0,
    val placeRadius: Float = 0f,
    /**
     * Ручная связь с соседними заметками: что идёт перед этой и что за ней. Это метка, а не
     * текст: писателю нужно помнить, что глава 1 стоит перед главой 2, и к похожим заметкам
     * или ссылкам `[[…]]` внутри текста это отношения не имеет. Пусто — связи нет;
     * идентификатор удалённой заметки просто перестаёт находиться.
     */
    val prevId: String = "",
    val nextId: String = "",
    /**
     * Свой фон заметки. [bgColour] — цвет ARGB, 0 — фона нет, заметка на фоне темы. [bgPhoto] —
     * снимок, лежащий вложением, как картинка: у защищённой заметки он зашифрован её ключом и
     * стоит в [media], поэтому едет с заметкой в копии и при синхронизации. Со снимком цвет не
     * действует. Непрозрачность общая, размытие (dp) — только у снимка.
     */
    val bgColour: Int = 0,
    val bgPhoto: String = "",
    val bgOpacity: Float = 1f,
    val bgBlur: Float = 0f,
    /**
     * Ключ заметки под ключом Keystore для входа по отпечатку ([BioKey]): `iv:шифротекст`. Пусто — входа
     * по отпечатку нет. Ключ из телефона не выходит, поэтому в копию и синхронизацию поле не едет вовсе:
     * там оно было бы мусором. Лежит в самой заметке, под ключами пространства, а не в настройках.
     */
    @kotlinx.serialization.Transient
    val bioWrapped: String = "",
    /**
     * Версии этой заметки, которые могли уйти на другой телефон: их [version] через пробел, старые раньше. По ним
     * синхронизация отличает прежний текст от правки, не веря часам ([planApply]). Ведёт поле [Db.write].
     */
    val past: String = "",
)

/** Блоки, чьи файлы переехали под новые имена, — после перешифровки вложений. */
fun List<Block>.renamed(names: Map<String, String>): List<Block> =
    map { block -> names[block.file]?.let { block.copy(file = it) } ?: block }

/**
 * Какие из [candidates] можно стереть: на них не ссылается ни одна заметка ([notes] — их `media`,
 * вместе с корзиной, архивом и шаблонами) и ни одна версия истории ([revisions] — их `media`).
 * Считать надо по всей базе: файлы делят шаблон и заметки из него, копии синхронизации «обе версии».
 *
 * null среди версий — версия прежнего выпуска, зашифрованная и ещё не открытая: её файлы
 * неизвестны. Сослаться она может только на `.enc` — открытыми файлы у защищённой заметки
 * оставались лишь в версиях до защиты, а те и сами открыты и разобраны. Поэтому, пока такие
 * версии есть, `.enc` не трогаем.
 */
fun unreferenced(
    candidates: Collection<String>,
    notes: List<String>,
    revisions: List<String?>,
    blind: Boolean = revisions.any { it == null },
): List<String> {
    val used = namedIn(notes + revisions.filterNotNull(), candidates)
    return candidates.filter { it.isNotBlank() && it !in used && !(blind && it.endsWith(".enc")) }.distinct()
}

/**
 * Сколько файл без ссылок законно лежит, прежде чем уборка сочтёт его мусором: вложение пишется
 * на диск раньше заметки, и между этими шагами на него ещё никто не ссылается.
 */
const val MEDIA_GRACE_MS = 60 * 60 * 1_000L

/**
 * Когда запущен этот процесс — с запасом на грубые часы файловой системы. Файл, изменённый раньше,
 * писал уже мёртвый процесс: «ещё пишется» он быть не может, и ждать ему нечего.
 */
val processStart = System.currentTimeMillis() - 2_000

/**
 * Файлы папки вложений (имя → время изменения), которые уборка стирает: [unreferenced] и либо старше
 * [MEDIA_GRACE_MS], либо оставлены процессом, умершим до [since].
 */
fun sweepable(
    files: Map<String, Long>,
    notes: List<String>,
    revisions: List<String?>,
    now: Long,
    since: Long = Long.MIN_VALUE,
): List<String> = unreferenced(files.filterValues { now - it > MEDIA_GRACE_MS || it < since }.keys, notes, revisions)

/**
 * Стирает вложения хранилища, на которые никто не ссылается ([sweepable]). Только под [mediaLock].
 * Вместо времени изменения файла — время записи этим процессом ([com.pwnall.note.ui.savedHere]):
 * вложение чужого, уже умершего процесса ждать нечего.
 */
suspend fun sweepMedia(context: Context, now: Long) = withContext(Dispatchers.IO) {
    val vault = Vault.current ?: return@withContext
    val db = vault.db
    if (db.revisions().anyUnknownPlain()) return@withContext
    val notes = db.notes().allMedia() + LiveMedia.media() + listOfNotNull(vault.prefs[LIST_BG_PHOTO])
    val revisions = db.revisions().allMedia()
    val files = vault.attachmentNames().associateWith { com.pwnall.note.ui.savedHere[it] ?: Long.MIN_VALUE }
    // Ссылки считались по базе в памяти: на диске они должны быть такими же, прежде чем файл исчезнет. Не записалось —
    // уходят только те, что не нужны и там.
    val saved = vault.persist.flush()
    val dead = vault.free(sweepable(files, notes, revisions, now, processStart))
    vault.deleteAttachments(if (saved) dead else vault.persist.unstored(dead))
}

/**
 * Какие из вложений [names] — именами или строками вида [Note.media] — не держит никто: ни заметка, ни версия, ни открытый редактор, ни фон списка, ни — насколько
 * это видно — непрочитанная запись ([Vault.free]). Ссылки считаются по всей базе. [open] — что держат редакторы.
 */
suspend fun strays(vault: Vault, names: Collection<String>, own: Boolean = false, open: String = LiveMedia.media()): List<String> {
    val revisions = vault.db.revisions()
    // Перенос первого запуска не закончен: у каких-то версий ещё не прочитаны ссылки на файлы.
    // Любой файл может оказаться их — ничьих нет, доделает следующий запуск ([Upgrade]).
    if (revisions.anyUnknownPlain()) return emptyList()
    val held = vault.db.notes().allMedia() + open + listOfNotNull(vault.prefs[LIST_BG_PHOTO])
    return vault.free(unreferenced(namesOf(names, vault.attachmentNames()), held, revisions.allMedia()), own)
}

/**
 * Временные файлы, пережившие свой процесс: зашифрованные [EphemeralFile] и открытые копии прежних
 * выпусков в `plain/`, `camera/` и корне кэша — всё, что в кэше, приложение и так вправе потерять.
 * Копию, оставленную умершим процессом, не использует уже никто — ждать час ей незачем.
 */
fun sweepScratch(context: Context, now: Long) {
    val stale = { file: File -> file.lastModified().let { now - it > MEDIA_GRACE_MS || it < processStart } }
    listOf(EphemeralFile.dir(context), File(context.cacheDir, "plain"), File(context.cacheDir, "camera")).forEach { dir ->
        dir.listFiles().orEmpty().filter(stale).forEach { it.deleteRecursively() }
    }
    context.cacheDir.listFiles().orEmpty().filter { it.isFile && stale(it) }.forEach { it.delete() }
}

/**
 * [sweepScratch] только для копий умерших процессов: зовётся откуда угодно — будильник, геозона, виджет, уход
 * в фон, — а копию, которую живой экран этого процесса показывает или пишет, трогать нельзя. Своё процесс
 * пишет не раньше [processStart], поэтому «старше начала процесса» и значит «ничьё». Пара папок кэша — хоть
 * на главном потоке.
 */
fun sweepScratchIfIdle(context: Context) {
    runCatching { sweepScratch(context, processStart) }
}

/**
 * Граница долговечности после защиты/удаления: изменения базы в памяти должны дойти до
 * контейнера, где освобождённые блоки очищает [com.pwnall.note.vault.Space].
 */
@Suppress("UNUSED_PARAMETER")
suspend fun checkpoint(context: Context) {
    val session = Vault.current ?: throw LockedException()
    if (!session.persist.flush()) throw java.io.IOException("изменения не сохранены", session.persist.error.value)
}

/**
 * Перекладка и удаление вложений идут по одной на весь процесс: иначе одна операция стёрла бы
 * файл, который другая как раз переписывает или считает своим. Держат его смена защиты, уборка,
 * стирание заметки, синхронизация, восстановление из копии и импорт.
 */
val mediaLock = Mutex()

/**
 * Файлы, которые держат открытые редакторы, — и ещё не записанные в заметку: вставленная картинка
 * попадает в базу только с автосохранением. Окон у приложения бывает два (разделённый экран,
 * «Поделиться» из галереи), и стирание в одном не должно трогать то, что держит другое.
 */
object LiveMedia {
    private val held = ConcurrentHashMap<Any, Set<String>>()

    fun hold(owner: Any, names: Set<String>) {
        held[owner] = names
    }

    fun release(owner: Any) {
        held.remove(owner)
    }

    /** Одной строкой вида [Note.media] — чтобы считаться ссылкой наравне с заметками. */
    fun media(): String = held.values.flatten().joinToString(" ")
}

/**
 * Стирает из [names] то, на что уже никто не ссылается ([strays]); возвращает стёртое. Только
 * под [mediaLock]. [own] — это файлы заметки, которую стёрли или закрыли паролем ([Vault.free]).
 *
 * Пока где-нибудь есть неоткрытая версия прежнего выпуска, `.enc` не стирается ничей. Сузить это до
 * заметок с той же солью нельзя: перевод на конверт ([NotesVm.upgradeSalt]) и принятая синхронизацией
 * смена соли оставляют прежний ключ и прежние имена файлов при новой соли, и копия «обе версии» с
 * соседней солью лишилась бы файла, который держит только её неоткрытая версия.
 * shortcut: одна давно не открытая защищённая заметка держит все `.enc` до своего открытия — это место,
 * а не открытый текст, и `.enc` под прежним паролем после его смены лежат до того же открытия; отпустит
 * первое же открытие её ключом ([NotesVm.seal]).
 */
@Suppress("UNUSED_PARAMETER")
suspend fun dropFiles(context: Context, names: Collection<String>, own: Boolean = false): List<String> {
    val vault = Vault.current ?: return emptyList()
    if (names.isEmpty()) return emptyList()
    // Ссылки считаются по всей базе — на тысячах заметок это уже не для главного потока.
    return withContext(Dispatchers.IO) {
        // Стёртая вместе с заметкой непрочитанная история ещё лежит и держала бы её файлы: сначала уходит она.
        // Не ушла — держит и дальше ([Vault.free]).
        if (own && vault.unreadableRecords.isNotEmpty()) vault.persist.flush()
        var dead = strays(vault, names, own)
        // Заметка, которая перестала ссылаться на файл (сменила защиту, потеряла версию), сначала на диск: иначе
        // смерть процесса или сбой записи оставили бы на диске ссылку на уже стёртое вложение. Не записалось —
        // уходят только те, на которые ссылок на диске нет: без этого полное хранилище не освободить.
        if (dead.isNotEmpty() && !vault.persist.flush()) dead = vault.persist.unstored(dead)
        vault.deleteAttachments(dead)
        dead
    }
}

/**
 * Вложение из потока неизвестной длины (запись архива): сначала в зашифрованный временный файл,
 * чтобы узнать длину, потом в хранилище блоками. Открытой копии на диске нет. Возвращает длину. [alive] — как у
 * [whileAlive].
 */
fun putAttachmentStreamed(context: Context, vault: Vault, name: String, source: java.io.InputStream, alive: () -> Unit): Long {
    return EphemeralFile(context).use { buffer ->
        buffer.outputStream().use { source.whileAlive(alive).copyTo(it) }
        putAttachment(vault, name, buffer, alive)
        buffer.size
    }
}

/** Вложение из готового временного файла: в хранилище — целиком или никак. */
internal fun putAttachment(vault: Vault, name: String, buffer: EphemeralFile, alive: () -> Unit) {
    vault.putAttachment(name, buffer.size, buffer.inputStream().whileAlive(alive))
    com.pwnall.note.ui.savedHere[name] = System.currentTimeMillis()
}

/**
 * Та же самая заметка, отличается только временем сохранения. Записывать такую незачем:
 * на диске уже лежит ровно она, а новая дата подняла бы её в списке ни за что.
 */
fun Note.sameAs(old: Note?): Boolean = old != null && old == copy(updatedAt = old.updatedAt)

/**
 * Что пишущий знает о лежащей строке заметки: дата той, что он прочитал или записал последней; null — не видел
 * никакой. После каждой записи её ведёт сама [Db.write]: дата, забытая или устаревшая, стоит лишней версии, а не текста.
 */
class Seen(@Volatile var at: Long? = null) {
    /** Виденную строку сдвинула мелочь мимо пишущего ([Vault.redated]): новая дата и дочитанный в неё текст — тоже виденные. */
    fun moved(step: Redated) {
        if (!knows(step.before)) return
        held = held?.copy(title = step.after.title, body = step.after.body)
        at = step.after.updatedAt
    }

    /** Заметка в руках пишущего: по ней видно, что из мелочей поменял он сам, а что — другое окно ([Note.withOthers]). */
    @Volatile var held: Note? = null

    /** Пишущий прочитал эту строку. */
    fun read(note: Note) {
        at = note.updatedAt
        held = note
    }

    /**
     * Видел ли пишущий лежащую [stored]. Одной даты мало: от даты из будущего правка на каждом телефоне отходит ровно на
     * миллисекунду ([datedOver]), и присланный текст ложится с той же датой, что и свой.
     */
    fun knows(stored: Note): Boolean =
        at == stored.updatedAt && held.let { it == null || it.title == stored.title && it.body == stored.body }
}

/**
 * Метка, соседи и напоминание, которых пишущий не менял с [held], — из лежащей строки [stored]: его копия бывает старше,
 * и сохранение текста вернуло бы напоминание, переставленное в другом окне. Правил сам — остаётся его.
 */
internal fun Note.withOthers(stored: Note, held: Note?): Note {
    if (held == null) return this
    val place = listOf(placeLat, placeLon, placeRadius) == listOf(held.placeLat, held.placeLon, held.placeRadius)
    return copy(
        tag = if (tag == held.tag) stored.tag else tag,
        prevId = if (prevId == held.prevId) stored.prevId else prevId,
        nextId = if (nextId == held.nextId) stored.nextId else nextId,
        remindAt = if (remindAt == held.remindAt) stored.remindAt else remindAt,
        placeLat = if (place) stored.placeLat else placeLat,
        placeLon = if (place) stored.placeLon else placeLon,
        placeRadius = if (place) stored.placeRadius else placeRadius,
    )
}

/** Мелочь мимо редактора сдвинула дату заметки: была [before], стала [after]. */
class Redated(val before: Note, val after: Note)

/** Уйдёт ли эта, лежащая, в версии, когда поверх ложится [next]: просят ([revision]) или её текста пишущий не видел. */
internal fun Note.keptUnder(next: Note, seen: Long?, revision: Boolean): Boolean =
    (body != next.body || title != next.title) && (revision || seen != updatedAt)

/** Меняет ли [next] защиту строки, которой пишущий не видел: её текст под другим ключом версией не станет. */
internal fun Note.shieldedFrom(next: Note, seen: Long?): Boolean = stale(next) && seen != updatedAt

/** Лежащая заметка под другой защитой, чем [written]: запись собрана со старого состояния. */
internal fun Note.stale(written: Note): Boolean = encrypted != written.encrypted || salt != written.salt

/**
 * Признаки, которые меняют список и корзина, а не редактор, — из лежащей строки [stored]: у редактора они такие,
 * какими были при открытии, и его сохранение вернуло бы заметку из корзины или из архива.
 */
internal fun Note.withMarksOf(stored: Note): Note = copy(
    pinned = stored.pinned,
    favorite = stored.favorite,
    archived = stored.archived,
    template = stored.template,
    folderId = stored.folderId,
    deletedAt = stored.deletedAt,
    past = stored.past,
)

/**
 * Папка. Вложенность — через [parentId]; корневые папки держат его пустым.
 * shortcut: дерево собирается в памяти рекурсией, без вычисляемых путей и триггеров.
 * Если папок станет тысячи, начинать надо с материализованного пути, а не с индексов.
 */
@Immutable
@Serializable
@Entity(tableName = "folders")
data class Folder(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val parentId: String = "",
    val createdAt: Long = System.currentTimeMillis(),
)

/**
 * Связь между заметками: из [fromId] в [toId]. Строится заново при каждом сохранении заметки
 * из её же текста, поэтому отдельной синхронизации не требует — она производная от содержимого.
 */
@Entity(tableName = "links", primaryKeys = ["fromId", "toId"])
data class NoteLink(val fromId: String, val toId: String)

/**
 * Сработавшее напоминание, которого человек ещё не видел: заметка стоит наверху списка, пока её не откроют.
 * [at] — когда сработало (у напоминания по времени — на какое время стояло): по нему порядок наверху.
 *
 * Живёт в записи самой заметки ([NoteRecord]) — внутри контейнера, в своём пространстве. Отдельной таблицей,
 * а не полем [Note]: строку заметки целиком переписывают редактор, переключатели списка и синхронизация, и
 * каждый вернул бы снятый флажок или снял поставленный; а [Note] уходит в выгрузку и синхронизацию.
 */
@Entity(tableName = "alerts")
data class Alert(@PrimaryKey val noteId: String, val at: Long, val place: Boolean)

/**
 * Прошлая версия заметки: какой она была до первой правки за заход и на момент нажатия
 * «Сохранить». Версий помним по [REVISIONS] на заметку. Тело защищённой заметки лежит здесь
 * так же зашифрованным, как и в самой заметке.
 */
@Serializable
@Entity(tableName = "revisions", indices = [Index("noteId"), Index("media")])
data class Revision(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val noteId: String,
    val title: String,
    val body: String,
    val at: Long,
    /**
     * Черновик: несохранённое состояние с ухода из заметки. Их заводила только 2.10.0 — с 3.0
     * заметка сохраняется сама, новых нет, а оставшиеся видны в истории как `stash@{n}`.
     */
    val draft: Boolean = false,
    /**
     * Файлы этой версии — как [Note.media] у заметки: вложения блоков и снимок фона на тот момент.
     * Открытым текстом и у защищённой заметки: без ключа только по ним и видно, какие файлы
     * история ещё держит. null — неизвестно: версия записана прежним выпуском, а тело зашифровано
     * и с тех пор не открывалось.
     */
    val media: String? = null,
)

/**
 * Заметка в том виде, в каком она вправе покинуть телефон. Место напоминания защищённой заметки видно без её
 * пароля, а человеку обещано, что в копии и синхронизацию оно не попадёт.
 */
fun Note.portable(): Note = if (encrypted) copy(placeLat = 0.0, placeLon = 0.0, placeRadius = 0f) else this

/** Версия с началом тела: id, длина тела в знаках и первые знаки. */
data class RevisionPrefix(val id: Long, val size: Int, val head: String)

/** Эта заметка версией для истории. */
fun Note.revision() = Revision(noteId = id, title = title, body = body, at = updatedAt, media = media)

/** Файлы версии и первый знак её тела: `[` — открытый текст. */
data class RevisionHead(val media: String?, val head: String)

/** Сколько версий заметки помним. Дальше — не история, а свалка. */
const val REVISIONS = 20

/**
 * Есть ли у заметки отложенное: черновик от 2.10.0 свежее её самой. По нему в редакторе стоит
 * отметка — иначе текст, не сохранённый до обновления, не было бы видно нигде, кроме истории.
 */
fun unsavedDraft(revisions: List<Revision>, updatedAt: Long): Boolean =
    revisions.any { it.draft && it.at > updatedAt }

/** Сколько дней заметка лежит в корзине, прежде чем исчезнуть насовсем. */
const val TRASH_DAYS = 30

@Dao
interface RevisionDao {
    /**
     * Вся история заметки, свежее сверху: и сохранённые версии, и черновики. По одному `at`
     * порядок не полный — черновик и версия могут лечь в одну миллисекунду, и тогда «нынешняя»
     * и «прошлая» в сравнении менялись бы местами от открытия к открытию.
     */
    @Query("SELECT * FROM revisions WHERE noteId = :noteId ORDER BY at DESC, id DESC")
    suspend fun byNote(noteId: String): List<Revision>

    /**
     * То же, но у длинных версий ([REVISION_FITS]) заголовок, тело и файлы пустые: их дочитывают кусками
     * ([history]). Файлы, которых нет (null), так и остаются null.
     */
    @Query(
        "SELECT id, noteId, CASE WHEN $REVISION_FITS THEN title ELSE '' END AS title, " +
            "CASE WHEN $REVISION_FITS THEN body ELSE '' END AS body, at, draft, " +
            "CASE WHEN $REVISION_FITS THEN media ELSE substr(media, 1, 0) END AS media " +
            "FROM revisions WHERE noteId = :noteId ORDER BY at DESC, id DESC"
    )
    suspend fun byNoteFitting(noteId: String): List<Revision>

    /** Версии заметки, чьё тело одним запросом не прочесть. */
    @Query("SELECT id FROM revisions WHERE noteId = :noteId AND NOT ($REVISION_FITS)")
    suspend fun longIn(noteId: String): List<Long>

    /** Файлы версий заметки; null — версия, чьи файлы пока неизвестны. */
    @Query("SELECT media FROM revisions WHERE noteId = :noteId")
    suspend fun mediaOf(noteId: String): List<String?>

    /** Файлы одной версии. По id, а не по времени: в одну миллисекунду ложатся и две версии. */
    @Query("SELECT media FROM revisions WHERE id = :id")
    suspend fun mediaById(id: Long): String?

    @Query("SELECT noteId FROM revisions WHERE id = :id")
    suspend fun noteOf(id: Long): String?

    @Insert
    suspend fun put(revision: Revision): Long

    @Update
    suspend fun update(revision: Revision)

    @Query("DELETE FROM revisions WHERE id = :id")
    suspend fun drop(id: Long)

    /** Файлы зашифрованных версий заметки — снова неизвестны: какие из них живые, решит ключ ([NotesVm.seal]). */
    @Query("UPDATE revisions SET media = NULL WHERE noteId = :noteId AND substr(body, 1, 1) <> '['")
    suspend fun forgetMedia(noteId: String)

    /** Файлы всех версий всех заметок; null — версия, чьи файлы пока неизвестны. */
    @Query("SELECT media FROM revisions")
    suspend fun allMedia(): List<String?>

    /** Версии заметок, которых больше нет: показать их негде, а файлы они держат. */
    @Query("DELETE FROM revisions WHERE noteId NOT IN (SELECT id FROM notes)")
    suspend fun dropOrphans()

    /**
     * Зашифрованные версии с неизвестными файлами у заметок без защиты: соль стёрта вместе с защитой,
     * открыть их нечем — и файлов у них нет. Заметки, чья запись не прочлась, здесь нет: защищена ли она, неизвестно.
     */
    @Query(
        "UPDATE revisions SET media = '' WHERE media IS NULL AND substr(body, 1, 1) <> '[' " +
            "AND noteId IN (SELECT id FROM notes WHERE encrypted = 0)"
    )
    suspend fun releaseUnreadable()

    /**
     * Открытые версии с неизвестными файлами — страницей, по возрастанию id, с началом тела длиной
     * [head]: тело с рисунками бывает больше окна курсора (2 МБ), и строку целиком Android не прочтёт
     * вовсе. Короткое тело приходит целиком, длинное дочитывается кусками ([bodyPart]).
     */
    @Query(
        "SELECT id, length(body) AS size, substr(body, 1, :head) AS head FROM revisions " +
            "WHERE media IS NULL AND substr(body, 1, 1) = '[' AND id > :after ORDER BY id LIMIT :limit"
    )
    suspend fun plainUnknown(after: Long, limit: Int, head: Int): List<RevisionPrefix>

    @Query("SELECT COUNT(*) FROM revisions WHERE media IS NULL AND substr(body, 1, 1) = '['")
    suspend fun plainUnknownCount(): Int

    /** Есть ли открытая версия с неизвестными файлами: пока есть, стирать нельзя ничего. */
    @Query("SELECT EXISTS(SELECT 1 FROM revisions WHERE media IS NULL AND substr(body, 1, 1) = '[')")
    suspend fun anyUnknownPlain(): Boolean

    /** Кусок тела версии: [from] считается с единицы, как в SQL. Знаками — для переноса данных ([Upgrade]). */
    @Query("SELECT substr(body, :from, :count) FROM revisions WHERE id = :id")
    suspend fun bodyPart(id: Long, from: Int, count: Int): String?

    /** Куски длинных полей версии байтами ([readText]): [from] считается с единицы. */
    @Query("SELECT substr(CAST(body AS BLOB), :from, :count) FROM revisions WHERE id = :id")
    suspend fun bodyBytes(id: Long, from: Int, count: Int): ByteArray?

    @Query("SELECT substr(CAST(title AS BLOB), :from, :count) FROM revisions WHERE id = :id")
    suspend fun titlePart(id: Long, from: Int, count: Int): ByteArray?

    @Query("SELECT substr(CAST(media AS BLOB), :from, :count) FROM revisions WHERE id = :id")
    suspend fun mediaPart(id: Long, from: Int, count: Int): ByteArray?

    @Query("UPDATE revisions SET media = :media WHERE id = :id")
    suspend fun setMedia(id: Long, media: String)

    @Query("SELECT MAX(at) FROM revisions WHERE noteId = :noteId AND draft = 0")
    suspend fun latest(noteId: String): Long?

    /** Файлы версий заметки сверх [keep] — тех, что обрезка выбросит; тем же порядком, что и она. */
    @Query(
        "SELECT media FROM revisions WHERE noteId = :noteId AND draft = 0 " +
            "ORDER BY at DESC, id DESC LIMIT -1 OFFSET :keep"
    )
    suspend fun beyond(noteId: String, keep: Int): List<String?>

    /** Файлы и первый знак тела каждой версии заметки: по ним видно, есть ли что догонять ([NotesVm.seal]). */
    @Query("SELECT media, substr(body, 1, 1) AS head FROM revisions WHERE noteId = :noteId")
    suspend fun heads(noteId: String): List<RevisionHead>

    /**
     * Оставляет только последние [keep] сохранённых версий заметки. Черновики и не в счёт,
     * и не под нож: они свежее любой версии и, попади они в это окно, вытеснили бы её,
     * а без внешнего условия их смело бы первым же сохранением.
     */
    @Query(
        "DELETE FROM revisions WHERE noteId = :noteId AND draft = 0 AND id NOT IN " +
            "(SELECT id FROM revisions WHERE noteId = :noteId AND draft = 0 " +
            "ORDER BY at DESC, id DESC LIMIT :keep)"
    )
    suspend fun trim(noteId: String, keep: Int)

    @Query("DELETE FROM revisions WHERE noteId = :noteId")
    suspend fun forget(noteId: String)

    /** История заметки [from] переходит к [to] — вместе с версией, под чьим ключом она лежит ([ApplyPlan.aside]). */
    @Query("UPDATE revisions SET noteId = :to WHERE noteId = :from")
    suspend fun move(from: String, to: String)
}

@Dao
interface NoteDao {
    /** Живые заметки, которые окно курсора читает целиком ([FITS]); длинные дочитываются кусками ([note]). */
    @Query("SELECT * FROM notes WHERE deletedAt = 0 AND $FITS ORDER BY pinned DESC, updatedAt DESC")
    fun all(): Flow<List<Note>>

    /** Лежит ли заметка в корзине: открытый редактор уходит с той, что выбросили мимо него. */
    @Query("SELECT COUNT(*) FROM notes WHERE id = :id AND deletedAt > 0")
    fun trashed(id: String): Flow<Int>

    /** Корзина, свежее сверху. Длинные — как в [all]. */
    @Query("SELECT * FROM notes WHERE deletedAt > 0 AND $FITS ORDER BY deletedAt DESC")
    fun trashed(): Flow<List<Note>>

    /** Заметки, которые одним запросом не прочесть: живые или из корзины ([trashed]). */
    @Query("SELECT id FROM notes WHERE (deletedAt > 0) = :trashed AND NOT ($FITS)")
    suspend fun longIds(trashed: Boolean): List<String>

    /**
     * Заметки с напоминанием на будущее: по ним будильники восстанавливаются после перезагрузки. Только
     * id — сами заметки читаются по одной ([note]): длинная уронила бы весь список.
     */
    @Query("SELECT id FROM notes WHERE remindAt > :after AND deletedAt = 0")
    suspend fun reminderIds(after: Long): List<String>

    /** Заметки с напоминанием по месту: геозоны тоже заводятся заново после перезагрузки. */
    @Query("SELECT id FROM notes WHERE placeRadius > 0 AND deletedAt = 0")
    suspend fun placeReminderIds(): List<String>

    /** Напоминание сработало — только отметка, если его за это время не переставили. Сколько строк сняло. */
    @Query("UPDATE notes SET remindAt = 0 WHERE id = :id AND remindAt = :at")
    suspend fun remindDone(id: String, at: Long): Int

    /** Живые заметки с напоминанием по времени — для очереди при открытии пространства. */
    @Query("SELECT id, remindAt, $SHORT_TITLE, encrypted FROM notes WHERE remindAt > 0 AND deletedAt = 0")
    suspend fun reminderRows(): List<ReminderRow>

    /** Живые заметки с напоминанием по месту — геозоны заводятся заново при открытии и после перезагрузки. */
    @Query(
        "SELECT id, placeLat AS lat, placeLon AS lon, placeRadius AS radius, $SHORT_TITLE, encrypted FROM notes " +
            "WHERE placeRadius > 0 AND deletedAt = 0"
    )
    suspend fun placeRows(): List<PlaceRow>

    /** Напоминания, которым пора: пространство без фоновых напоминаний показывает их само, пока открыто. */
    @Query("SELECT id FROM notes WHERE remindAt > 0 AND remindAt <= :now AND deletedAt = 0")
    suspend fun dueReminders(now: Long): List<String>

    @Query("SELECT id FROM notes WHERE deletedAt > 0")
    suspend fun trashedIds(): List<String>

    /** Что залежалось в корзине дольше положенного. */
    @Query("SELECT id FROM notes WHERE deletedAt > 0 AND deletedAt < :before")
    suspend fun expired(before: Long): List<String>

    @Query("SELECT * FROM notes WHERE id = :id")
    suspend fun byId(id: String): Note?

    /** Заметка, если окно курсора прочтёт её целиком; иначе null — и тогда [shortRow] и куски. */
    @Query("SELECT * FROM notes WHERE id = :id AND $FITS")
    suspend fun fitting(id: String): Note?

    /** Заметка без длинных полей: их дочитывают кусками ([note]). */
    @Query("SELECT $SHORT FROM notes WHERE id = :id")
    suspend fun shortRow(id: String): Note?

    /** Куски длинных полей байтами ([readText]): [from] считается с единицы, как в SQL. */
    @Query("SELECT substr(CAST(body AS BLOB), :from, :count) FROM notes WHERE id = :id")
    suspend fun bodyPart(id: String, from: Int, count: Int): ByteArray?

    @Query("SELECT substr(CAST(plain AS BLOB), :from, :count) FROM notes WHERE id = :id")
    suspend fun plainPart(id: String, from: Int, count: Int): ByteArray?

    @Query("SELECT substr(CAST(attached AS BLOB), :from, :count) FROM notes WHERE id = :id")
    suspend fun attachedPart(id: String, from: Int, count: Int): ByteArray?

    @Query("SELECT substr(CAST(preview AS BLOB), :from, :count) FROM notes WHERE id = :id")
    suspend fun previewPart(id: String, from: Int, count: Int): ByteArray?

    @Query("SELECT substr(CAST(title AS BLOB), :from, :count) FROM notes WHERE id = :id")
    suspend fun titlePart(id: String, from: Int, count: Int): ByteArray?

    @Query("SELECT substr(CAST(media AS BLOB), :from, :count) FROM notes WHERE id = :id")
    suspend fun mediaPart(id: String, from: Int, count: Int): ByteArray?

    /** Файлы заметки: `media` и снимок фона (см. [allMedia]). */
    @Query("SELECT media || ' ' || bgPhoto FROM notes WHERE id = :id")
    suspend fun filesOf(id: String): String?

    @Query("DELETE FROM notes WHERE id = :id")
    suspend fun drop(id: String)

    /** Координаты без напоминания (прежнее «Убрать напоминание» снимало только радиус) — в ноль. */
    @Query("UPDATE notes SET placeLat = 0, placeLon = 0 WHERE placeRadius <= 0 AND (placeLat != 0 OR placeLon != 0)")
    suspend fun clearDeadPlaces(): Int

    /** Для окна на рабочем столе: без защищённых — их там быть не должно, — архива и шаблонов, как в списке. */
    @Query(
        "SELECT id, $SHORT_TITLE, substr(preview, 1, 80) AS preview FROM notes " +
            "WHERE deletedAt = 0 AND encrypted = 0 AND archived = 0 AND template = 0 " +
            "ORDER BY pinned DESC, updatedAt DESC LIMIT :limit"
    )
    suspend fun recent(limit: Int): List<WidgetRow>

    @Query("SELECT id FROM notes")
    suspend fun allIds(): List<String>

    /**
     * Записи до 2.4.1: превью и текст для поиска сохранены с числовыми сущностями
     * (`&#1057;` вместо «С»). Тело заметки правильное — чинится только то, что уже сплющено
     * в текст. Подходит под запрос и текст, где `&#169;` набрал сам человек: его починка не меняет.
     */
    @Query("SELECT id FROM notes WHERE preview LIKE '%&#%' OR plain LIKE '%&#%'")
    suspend fun withEntities(): List<String>

    /**
     * Файлы всех заметок: по ним видно, ссылается ли на файл ещё кто-нибудь. Снимок фона — и из
     * своей колонки: заметку, удалённую сразу после выбора фона, редактор кладёт в корзину раньше,
     * чем пересчитает `media`.
     */
    @Query("SELECT media || ' ' || bgPhoto FROM notes")
    suspend fun allMedia(): List<String>

    @Upsert
    suspend fun put(note: Note)

    @Delete
    suspend fun delete(note: Note)

    /** Заголовки всех живых заметок: по ним разрешаются ссылки вида `[[заголовок]]`. */
    @Query("SELECT id, $SHORT_TITLE FROM notes WHERE deletedAt = 0 AND title != ''")
    suspend fun titles(): List<NoteTitle>

    /** Живые заметки, чей текст можно сравнить, — и без заголовка: среди них ввоз ищет повторы. */
    @Query("SELECT id, $SHORT_TITLE FROM notes WHERE deletedAt = 0 AND encrypted = 0")
    suspend fun comparable(): List<NoteTitle>

    @Query("UPDATE notes SET folderId = '' WHERE folderId = :folderId")
    suspend fun detachFolder(folderId: String)
}

/** Пара «идентификатор — заголовок» для разрешения ссылок между заметками. */
data class NoteTitle(val id: String, val title: String)

/** Строка окна на рабочем столе ([NoteDao.recent]): заметка любой длины, а читается только показанное. */
data class WidgetRow(val id: String, val title: String, val preview: String)

/** Напоминание по времени: что нужно очереди и будильнику. */
data class ReminderRow(val id: String, val remindAt: Long, val title: String, val encrypted: Boolean)

/** Напоминание по месту: что нужно очереди и геозоне. */
data class PlaceRow(val id: String, val lat: Double, val lon: Double, val radius: Float, val title: String, val encrypted: Boolean)

/**
 * Строка, которую запрос читает разом: до мегабайта во всех текстовых колонках — с запасом в окне курсора
 * (2 МБ). Строку больше окна Android не прочтёт вовсе: запрос падает, а с ним — список заметок при каждом
 * запуске. Такие дочитываются кусками ([note]).
 *
 * Меряем байтами (`CAST … AS BLOB`), а не знаками: `length()` текста считает знаки лишь до первого U+0000,
 * и заголовок «а», U+0000 и мегабайты следом сошёл бы за короткий.
 *
 * В счёт идут все текстовые колонки: длинный заголовок приносит ввоз, длинный список файлов — заметка с
 * тысячами вложений, а прочие длинными бывают только в подделанной копии, но уронили бы список так же.
 */
private const val FITS = "length(CAST(id AS BLOB)) + length(CAST(title AS BLOB)) + length(CAST(body AS BLOB)) + " +
    "length(CAST(preview AS BLOB)) + length(CAST(tag AS BLOB)) + length(CAST(hint AS BLOB)) + " +
    "length(CAST(salt AS BLOB)) + length(CAST(media AS BLOB)) + length(CAST(folderId AS BLOB)) + " +
    "length(CAST(plain AS BLOB)) + length(CAST(prevId AS BLOB)) + length(CAST(nextId AS BLOB)) + " +
    "length(CAST(bgPhoto AS BLOB)) + length(CAST(bioWrapped AS BLOB)) + length(CAST(attached AS BLOB)) + " +
    "length(CAST(past AS BLOB)) <= 1048576"

private const val REVISION_FITS = "length(CAST(body AS BLOB)) + length(CAST(title AS BLOB)) + " +
    "ifnull(length(CAST(media AS BLOB)), 0) <= 1048576"

/**
 * Заметка и папка из копии, пакета и самого хранилища — такими, чтобы их прочёл любой запрос и показал список: строка
 * больше окна курсора и мегабайты в карточке роняли бы приложение при каждом запуске. Настоящие далеко не так длинны,
 * а длинный заголовок бывает и настоящим: его режут там, где показывают ([TITLE_MAX]).
 */
internal fun Note.readable() = copy(
    preview = preview.take(TITLE_MAX),
    tag = tag.take(TAG_MAX),
    hint = hint.take(TITLE_MAX),
    media = readableFiles(media),
    bgPhoto = bgPhoto.take(NAME_MAX),
)

/**
 * Файлы заметки или версии строкой, которую прочтёт запрос. Повторы уходят первыми: один снимок бывает вставлен тысячи раз,
 * а обрезанное имя сочли бы ничьим, и файл стёрла бы уборка. Мегабайт разных имён — это десятки тысяч вложений: больше
 * бывает только в подделке.
 */
internal fun readableFiles(media: String): String {
    if (media.toByteArray().size <= PART_BYTES) return media
    var bytes = 0
    return namesOf(listOf(media), emptyList()).takeWhile { name ->
        bytes += name.toByteArray().size + 1
        bytes <= PART_BYTES
    }.joinToString(" ")
}

internal fun Folder.readable() = copy(name = name.take(NAME_MAX), parentId = parentId.take(NAME_MAX))

/**
 * Самый длинный заголовок, знаков. Ввоз и редактор уносят заголовок длиннее в текст заметки ([shortTitle]), но
 * длинный приходит и с копией, и с другого телефона: списки заголовков читают его началом ([SHORT_TITLE]).
 */
internal const val TITLE_MAX = 4096

/** Первые [max] знаков, но без половины эмодзи на конце: оборванная, она стала бы нечитаемым знаком. */
internal fun String.cut(max: Int): String = if (length > max && this[max - 1].isHighSurrogate()) take(max - 1) else take(max)

/**
 * Заголовок и текст заметки, чей [title] длиннее [TITLE_MAX]: названием остаётся его начало, а целиком он встаёт перед
 * текстом абзацами той же длины — мегабайты одной строкой не покажет ни одно поле. Ничего не пропадает.
 */
internal fun shortTitle(title: String, blocks: List<Block>): Pair<String, List<Block>> {
    if (title.length <= TITLE_MAX) return title to blocks
    val parts = buildList {
        var at = 0
        while (at < title.length) {
            var end = minOf(at + TITLE_MAX, title.length)
            // Знак из двух половин пополам не режем.
            if (end < title.length && title[end - 1].isHighSurrogate()) end--
            add(title.substring(at, end))
            at = end
        }
    }
    return parts.first() to parts.map { Block(html = escapeHtmlText(it)) } + blocks
}

private const val SHORT_TITLE = "substr(title, 1, $TITLE_MAX) AS title"

/** Метки заметки одной строкой, знаков. */
private const val TAG_MAX = 4 * TITLE_MAX

/**
 * Все колонки заметки: длинные — пустыми (их дочитывают кусками), прочие — не длиннее 4096 знаков.
 * Новую колонку заметки дописывать и сюда.
 *
 * shortcut: подсказка, соль и ссылки на другие заметки и папку длиннее 4096 знаков, а метки длиннее [TAG_MAX] бывают
 * только в подделанной копии — такие читаются обрезанными, и при записи обрезанными и лягут.
 */
private const val SHORT = "id, '' AS title, '' AS body, '' AS preview, substr(tag, 1, $TAG_MAX) AS tag, encrypted, " +
    "pinned, substr(hint, 1, 4096) AS hint, bioUnlock, substr(salt, 1, 4096) AS salt, '' AS media, updatedAt, " +
    "deletedAt, remindAt, substr(folderId, 1, 4096) AS folderId, archived, favorite, template, '' AS plain, " +
    "placeLat, placeLon, placeRadius, substr(prevId, 1, 4096) AS prevId, substr(nextId, 1, 4096) AS nextId, " +
    "bgColour, substr(bgPhoto, 1, 4096) AS bgPhoto, bgOpacity, bgBlur, substr(bioWrapped, 1, 4096) AS bioWrapped, " +
    "'' AS attached, substr(past, 1, 4096) AS past"

/** Сколько байт длинного поля читает один запрос: мегабайт — с запасом в окне курсора. */
private const val PART_BYTES = 1 shl 20

/**
 * Поле, прочитанное кусками по [PART_BYTES] байт через [read] (с какого байта — с единицы, — сколько).
 * Байтами, а не знаками: `substr` текста не видит ничего за первым U+0000, и хвост после него терялся бы при
 * первой же записи. Знак, разрезанный между кусками, склеивается: UTF-8 разбирается один раз, в конце.
 */
private inline fun readText(read: (from: Int, count: Int) -> ByteArray?): String {
    val out = ByteArrayOutputStream()
    var from = 1
    while (true) {
        val part = read(from, PART_BYTES)
        if (part == null || part.isEmpty()) break
        out.write(part)
        from += PART_BYTES
    }
    return out.toByteArray().decodeToString()
}

/**
 * Заметка целиком, какой бы длинной она ни была. Строку больше окна курсора запрос не прочтёт вовсе, поэтому
 * у такой длинные поля дочитываются кусками — одной транзакцией, чтобы куски были от одной и той же записи.
 * Обрезанное тело не уходит никуда: записанное обратно, оно стало бы потерей текста.
 */
suspend fun Db.note(id: String): Note? {
    val dao = notes()
    dao.fitting(id)?.let { return it }
    return withTransaction {
        dao.shortRow(id)?.copy(
            title = readText { from, count -> dao.titlePart(id, from, count) },
            media = readText { from, count -> dao.mediaPart(id, from, count) },
            body = readText { from, count -> dao.bodyPart(id, from, count) },
            preview = readText { from, count -> dao.previewPart(id, from, count) },
            plain = readText { from, count -> dao.plainPart(id, from, count) },
            attached = readText { from, count -> dao.attachedPart(id, from, count) },
        )
    }
}

/**
 * Откладывает [version] последней. Синхронизация приносит и заметку старше всей здешней истории: со своей датой та легла
 * бы среди давних версий, и обрезка тут же стёрла бы её.
 */
suspend fun Db.keep(version: Revision) {
    val latest = revisions().latest(version.noteId) ?: 0
    revisions().put(version.copy(at = maxOf(version.at, latest + 1)))
}

/** Обрезает историю до [REVISIONS] версий; возвращает файлы выброшенных, как у [Note.media], — кандидатов на удаление. */
suspend fun Db.trimHistory(noteId: String): List<String> {
    // Только файлы выбрасываемых версий, без их тел: обрезка идёт на каждом «Сохранить».
    val beyond = revisions().beyond(noteId, REVISIONS)
    if (beyond.isNotEmpty()) revisions().trim(noteId, REVISIONS)
    return beyond.filterNotNull()
}

/** Что сделала [Db.write]: строка до ([before], null — не было) и после, файлы версий, которые вытеснила новая. */
class Written(val before: Note?, val after: Note, val trimmed: List<String>)

/**
 * Единственная запись строки заметки. Мимо неё — только загрузка хранилища в пустую базу; следит NoteWritesTest.
 * [edit] получает лежащую строку (null — её нет) и собирает новую; null от неё — не писать. Всё — одной транзакцией.
 *
 * [seen] — что пишущий о ней знает. Лежит не та, что он видел, — её тем временем сохранил кто-то ещё (второе окно), и
 * молча она не пропадает: её текст откладывается версией при любом [revision], а смена защиты не пишется вовсе.
 *
 * Дату и предков поверх лежащей ставит [laidOver]. [foreign] — версия с другого телефона.
 */
suspend fun Db.write(
    id: String,
    seen: Seen,
    revision: Boolean = false,
    foreign: Boolean = false,
    edit: suspend (Note?) -> Note?,
): Written? = withTransaction {
    val stored = note(id)
    val made = edit(stored)
    val known = seen.at.takeIf { stored == null || seen.knows(stored) }
    if (made == null || stored?.shieldedFrom(made, known) == true) return@withTransaction null
    val next = made.laidOver(stored, foreign)
    var trimmed = emptyList<String>()
    if (stored != null && stored.keptUnder(next, known, revision)) {
        keep(stored.revision())
        trimmed = trimHistory(id)
    }
    if (next != stored) notes().put(next)
    seen.at = next.updatedAt
    Written(stored, next, trimmed)
}

/** Правка поверх лежащей строки: [edit] собирает новую из неё же, поэтому терять нечего. null — строки нет или не писали. */
suspend fun Db.change(id: String, edit: suspend (Note) -> Note?): Written? = withTransaction {
    val stored = note(id) ?: return@withTransaction null
    write(id, Seen(stored.updatedAt)) { edit(stored) }
}

/**
 * Перед синхронизацией: версии [shown] дальше могут лежать и на другом телефоне ([Note.past]). Возвращает их же, какими
 * они стали. [theirs] — опись того телефона, если она уже есть ([publishedTo]).
 */
suspend fun Db.publish(shown: List<Note>, theirs: List<SyncEntry> = emptyList()): List<Written> = withTransaction {
    val known = theirs.associateBy { it.id }
    shown.mapNotNull { note ->
        write(note.id, Seen(), foreign = true) { it?.publishedTo(known[it.id]) }
    }
}

/** Эта заметка, когда на другом телефоне в описи [entry]: такая же там — версия одна, хоть даты и разные; дата — поздняя. */
internal fun Note.publishedTo(entry: SyncEntry?): Note =
    if (entry?.hash != contentHash() || entry.updatedAt > LAST_DATE) this
    else copy(updatedAt = maxOf(updatedAt, entry.updatedAt), past = pastOf(versions() + copy(updatedAt = entry.updatedAt).version()))

/**
 * Эта запись поверх [stored] (null — новая). Своя — с датой [datedOver]. Присланная ([foreign]) — со своей: сдвинутая,
 * она разошлась бы с той, что лежит там. Предки у неё и её собственные, и здешние: выбирали уже между ними.
 */
internal fun Note.laidOver(stored: Note?, foreign: Boolean): Note = when {
    foreign -> copy(past = pastOf(stored?.run { versions() + version() }.orEmpty() + versions() + version()))
    stored == null -> this
    else -> datedOver(stored)
}

/**
 * Правка поверх [stored] не бывает старше неё, что бы ни показывали часы: спешили они там, где писали прежнюю, или
 * отстали здесь. Иначе синхронизация вернула бы прежний текст, а с ним и прежнюю защиту. Сменилось то, что она сверяет
 * ([hashed]), — дата новее хотя бы на миллисекунду: при одной дате разное содержимое не сошлось бы никогда. Ровно на неё
 * и сдвигает дату правка мимо редактора ([Db.change]): прыгать вверх списка заметке незачем. А не сменилось (фон,
 * напоминание) — дата прежняя: это та же версия, что и на другом телефоне ([version]).
 *
 * Заметка без предков могла уйти на другой телефон ещё из 4.0.4: её первая правка помнит, что было до неё.
 */
internal fun Note.datedOver(stored: Note): Note = if (hashed() == stored.hashed()) {
    copy(updatedAt = stored.updatedAt)
} else {
    copy(updatedAt = maxOf(updatedAt, stored.updatedAt + 1), past = past.ifEmpty { stored.version() })
}

/**
 * Напоминание по времени сработало: отметка на заметке и флажок наверху списка ([Alert]) — одной транзакцией, и
 * флажок — только если отметка легла: напоминание, которое за это время переставили, не сработало.
 */
suspend fun Db.fired(id: String, at: Long) = withTransaction {
    if (notes().remindDone(id, at) > 0) alerts().put(Alert(id, at, place = false))
}

/**
 * Перестраивает исходящие связи [notes] по их тексту — когда вся пачка уже записана: ссылки бывают и друг на
 * друга. У защищённой заметки тело зашифровано, поэтому ссылок из неё не бывает — старые связи просто снимаются.
 */
suspend fun Db.relink(notes: List<Note>) {
    // Один список на всю пачку: собранный для каждой заметки, на тысячах он был бы квадратом.
    var titles: Map<String, String>? = null
    for (note in notes) {
        links().clearFrom(note.id)
        if (note.encrypted) continue
        val targets = wikiTargets(decodeBlocks(note.body))
        if (targets.isEmpty()) continue
        val known = titles ?: titleIndex(notes().titles()).also { titles = it }
        val links = resolveLinks(note.id, targets, known)
        if (links.isNotEmpty()) links().put(links)
    }
}

/** История заметки ([RevisionDao.byNote]) — и с версиями больше окна курсора, дочитанными кусками. */
suspend fun Db.history(noteId: String): List<Revision> = withTransaction {
    val revisions = revisions()
    val long = revisions.longIn(noteId).toHashSet()
    revisions.byNoteFitting(noteId).map { revision ->
        if (revision.id !in long) {
            revision
        } else {
            revision.copy(
                title = readText { from, count -> revisions.titlePart(revision.id, from, count) },
                body = readText { from, count -> revisions.bodyBytes(revision.id, from, count) },
                media = revision.media?.let { readText { from, count -> revisions.mediaPart(revision.id, from, count) } },
            )
        }
    }
}

@Dao
interface FolderDao {
    @Query("SELECT * FROM folders ORDER BY name COLLATE NOCASE")
    fun all(): Flow<List<Folder>>

    @Query("SELECT * FROM folders")
    suspend fun list(): List<Folder>

    @Query("SELECT * FROM folders WHERE id = :id")
    suspend fun byId(id: String): Folder?

    @Upsert
    suspend fun put(folder: Folder)

    @Delete
    suspend fun delete(folder: Folder)

    /** Подпапки удаляемой папки переезжают к её родителю, а не исчезают вместе с ней. */
    @Query("UPDATE folders SET parentId = :newParent WHERE parentId = :folderId")
    suspend fun reparent(folderId: String, newParent: String)
}

@Dao
interface LinkDao {
    @Query("SELECT * FROM links")
    fun all(): Flow<List<NoteLink>>

    /** Кто ссылается на эту заметку. */
    @Query("SELECT fromId FROM links WHERE toId = :noteId")
    suspend fun backlinks(noteId: String): List<String>

    /** На кого ссылается эта заметка: уезжает в хранилище вместе с ней ([NoteRecord]). */
    @Query("SELECT toId FROM links WHERE fromId = :noteId")
    suspend fun from(noteId: String): List<String>

    @Query("DELETE FROM links WHERE fromId = :noteId")
    suspend fun clearFrom(noteId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(links: List<NoteLink>)
}

@Dao
interface AlertDao {
    /** Свежие сверху: в этом порядке они встают наверх списка. */
    @Query("SELECT * FROM alerts ORDER BY at DESC")
    fun all(): Flow<List<Alert>>

    @Query("SELECT * FROM alerts WHERE noteId = :noteId")
    suspend fun of(noteId: String): Alert?

    @Upsert
    suspend fun put(alert: Alert)

    /** Сколько снято: 0 — флажка и не было. */
    @Query("DELETE FROM alerts WHERE noteId = :noteId")
    suspend fun drop(noteId: String): Int
}

@Database(
    entities = [Note::class, Revision::class, Folder::class, NoteLink::class, Alert::class],
    version = 13,
    exportSchema = false,
)
abstract class Db : RoomDatabase() {
    abstract fun notes(): NoteDao

    abstract fun revisions(): RevisionDao

    abstract fun folders(): FolderDao

    abstract fun links(): LinkDao

    abstract fun alerts(): AlertDao

    /** Пометки изменений для записи в хранилище: таблица и ключ строки (у версий — заметка). */
    suspend fun dirty(): List<Pair<String, String>> = openHelper.writableDatabase.query("SELECT tbl, id FROM _dirty").use { cursor ->
        buildList { while (cursor.moveToNext()) add(cursor.getString(0) to cursor.getString(1)) }
    }

    fun clearDirty() = openHelper.writableDatabase.execSQL("DELETE FROM _dirty")

    /** Запись в хранилище не удалась: пометки возвращаются, чтобы следующая попытка взяла то же. */
    fun markDirty(marks: List<Pair<String, String>>) {
        val db: SupportSQLiteDatabase = openHelper.writableDatabase
        marks.forEach { (table, id) -> db.execSQL("INSERT OR IGNORE INTO _dirty VALUES (?, ?)", arrayOf(table, id)) }
    }

    companion object {
        /** Пометка для [Persist]: непрочитанная история этой заметки больше не нужна и уходит из хранилища. */
        const val HISTORY_GONE = "history_gone"

        /**
         * Пометка для [Persist]: версии этой заметки стёр человек. Опустевшая история уходит из хранилища, не дожидаясь
         * правок, которым не хватило места. По одной пустоте судить нельзя: историю могла забрать синхронизация, и
         * прежняя запись нужна, пока не легла новая.
         */
        const val HISTORY_CLEARED = "history_cleared"

        /**
         * Пометка для [Persist]: здешний текст этой заметки и её историю синхронизация унесла в отдельную. Пока та не легла,
         * прежняя запись — единственная, и раньше прочего она не уходит, даже если заметку уже стёрли.
         */
        const val MOVED = "moved"

        /**
         * Пометка для [Persist]: защиту сменили, и заметка с историей теперь под другим ключом. Поодиночке не ложатся: соль —
         * только в заметке, и прежнюю историю не открыл бы уже ни один пароль.
         */
        const val REKEYED = "rekeyed"

        /**
         * Временные триггеры: любая запись в базу помечает строку в `_dirty`, откуда [Persist] забирает
         * её в хранилище. Временные — живут на соединении, а у базы в памяти оно одно и на весь сеанс.
         * Версии помечаются заметкой: в хранилище они лежат одной записью на заметку; связи — заметкой,
         * из которой идут; флажок сработавшего напоминания — своей заметкой ([Alert]).
         */
        private val DIRTY_SQL = listOf(
            "CREATE TEMP TABLE IF NOT EXISTS _dirty (tbl TEXT NOT NULL, id TEXT NOT NULL, PRIMARY KEY (tbl, id))",
        ) + listOf(
            // Пометка через `WHERE NOT EXISTS`, а не `OR IGNORE`: политику конфликта внутри триггера перекрывает
            // политика внешнего запроса, и обычный `INSERT` (OR ABORT) ронял бы вторую пометку той же строки.
            Triple("notes", "notes", "id"),
            Triple("revisions", "revisions", "noteId"),
            Triple("folders", "folders", "id"),
            Triple("links", "notes", "fromId"),
            Triple("alerts", "notes", "noteId"),
        ).flatMap { (table, marked, column) ->
            fun mark(row: String) = "INSERT INTO _dirty SELECT '$marked', $row.$column " +
                "WHERE NOT EXISTS (SELECT 1 FROM _dirty WHERE tbl = '$marked' AND id = $row.$column);"
            listOf(
                "CREATE TEMP TRIGGER ${table}_ai AFTER INSERT ON $table BEGIN ${mark("NEW")} END",
                "CREATE TEMP TRIGGER ${table}_au AFTER UPDATE ON $table BEGIN ${mark("OLD")} ${mark("NEW")} END",
                "CREATE TEMP TRIGGER ${table}_ad AFTER DELETE ON $table BEGIN ${mark("OLD")} END",
            )
        }

        /**
         * База открытого пространства. Живёт только в памяти: на диск уходит лишь шифротекст
         * хранилища. Схема всегда свежая — миграций Room больше нет, версии есть у записей хранилища.
         */
        fun inMemory(context: Context): Db = Room.inMemoryDatabaseBuilder(context.applicationContext, Db::class.java)
            .addCallback(object : Callback() {
                override fun onOpen(connection: SQLiteConnection) {
                    DIRTY_SQL.forEach { connection.execSQL(it) }
                }
            })
            .build()

        /**
         * База открытого сейчас пространства. Закрыто — [LockedException]: фоновые компоненты ловят его и
         * молчат, экраны до открытия сюда не ходят.
         *
         * shortcut: контекст больше не нужен, но четырнадцать вызовов сохраняют прежний вид.
         */
        @Suppress("UNUSED_PARAMETER")
        fun get(context: Context): Db = Vault.db()
    }
}

val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

fun List<Block>.encode(): String = json.encodeToString(this)

/** Блоки тела [raw]. Один id у двух блоков бывает только в подделке, а экран, где он служит ключом, на этом падает. */
fun decodeBlocks(raw: String): List<Block> {
    val ids = HashSet<String>()
    return runCatching { json.decodeFromString<List<Block>>(raw) }.getOrDefault(emptyList())
        .map { if (ids.add(it.id)) it else it.copy(id = Block().id) }
}

/**
 * Годится ли id заметки или папки из копии или пакета синхронизации как имя записи. Свои id — UUID; длинное имя
 * хранилище отвергает вместе со всей пачкой изменений, и до замка не записалось бы больше ничего.
 */
fun validRecordId(id: String): Boolean = id.isNotEmpty() && id.length <= 255

/**
 * Что показывать в списке. Пустой фильтр — обычный список: корень всех папок, без архива.
 * [folderId] `null` означает «любая папка», пустая строка — «только корень».
 */
@Immutable
data class Filter(
    val folderId: String? = null,
    val archived: Boolean = false,
    val favorite: Boolean = false,
    val hasAttachment: Boolean = false,
    val hasCode: Boolean = false,
    val hasTable: Boolean = false,
    val tag: String = "",
    /** Правки не раньше этого момента. 0 — без нижней границы. */
    val from: Long = 0,
    /** Правки не позже этого момента. 0 — без верхней границы. */
    val to: Long = 0,
) {
    val active: Boolean
        get() = folderId != null || archived || favorite || hasAttachment || hasCode ||
            hasTable || tag.isNotBlank() || from > 0 || to > 0
}

/**
 * Правила списка в одном месте: поиск сознательно не заходит внутрь защищённых — их содержимое не
 * индексируется вовсе. Тайное живёт в своём пространстве, а не фильтром поверх списка.
 *
 * Поиск идёт по [Note.plain] — это весь текст заметки, а не обрезанное превью.
 * shortcut: обычный подстрочный поиск в памяти, без FTS. На тысячах заметок это единицы
 * миллисекунд; если станет заметно, следующий шаг — виртуальная таблица FTS4 и триггеры,
 * а не индексы по LIKE.
 */
fun filterNotes(
    all: List<Note>,
    query: String,
    filter: Filter = Filter(),
    /** Искать и в тексте вложений ([Note.attached]). */
    attachments: Boolean = false,
): List<Note> {
    val q = query.trim()
    val byQuery = if (q.isEmpty()) {
        all
    } else {
        all.filter {
            !it.encrypted &&
                (
                    it.title.contains(q, true) || it.plain.contains(q, true) || it.preview.contains(q, true) ||
                        (attachments && it.attached.contains(q, true))
                    )
        }
    }
    // Шаблоны живут отдельным списком и в обычную выдачу не попадают никогда.
    return byQuery.filter { it.matches(filter) && !it.template }
}

/**
 * Список с заметками, чьё напоминание сработало ([Alert]), наверху — в порядке [alerts], — в обход фильтров:
 * ради них человек и открыл приложение, а папка или архив, оставшиеся с прошлого раза, спрятали бы их. Только
 * не в поиске — там список отвечает на запрос — и без шаблонов: в списке их нет вовсе.
 */
fun attentionFirst(visible: List<Note>, all: List<Note>, alerts: List<Alert>, query: String): List<Note> {
    if (alerts.isEmpty() || query.isNotBlank()) return visible
    val byId = all.associateBy { it.id }
    val top = alerts.mapNotNull { byId[it.noteId] }.filter { !it.template }
    if (top.isEmpty()) return visible
    val ids = top.mapTo(HashSet()) { it.id }
    return top + visible.filter { it.id !in ids }
}

private fun Note.matches(filter: Filter): Boolean {
    if (archived != filter.archived) return false
    if (filter.favorite && !favorite) return false
    if (filter.folderId != null && folderId != filter.folderId) return false
    if (filter.tag.isNotBlank() && tags.none { it.equals(filter.tag, ignoreCase = true) }) return false
    if (filter.from > 0 && updatedAt < filter.from) return false
    if (filter.to > 0 && updatedAt > filter.to) return false
    // У защищённой заметки тело зашифровано, поэтому по содержимому её отфильтровать нечем:
    // вложения видно по колонке media, а блоки кода и таблицы — нет.
    if (filter.hasAttachment && media.isBlank()) return false
    if (filter.hasCode || filter.hasTable) {
        if (encrypted) return false
        val types = decodeBlocks(body).map { it.type }
        if (filter.hasCode && BlockType.CODE !in types) return false
        if (filter.hasTable && BlockType.TABLE !in types) return false
    }
    return true
}

/** Есть ли у заметки вложения — по колонке [Note.media], без разбора тела. */
fun Note.hasAttachments(): Boolean = media.isNotBlank()

/** Текст, прочитанный на снимках и в файлах заметки, одной строкой — для поиска по вложениям. */
fun attachedOf(blocks: List<Block>): String =
    blocks.filter { (it.type == BlockType.IMAGE || it.type == BlockType.FILE) && it.transcript.isNotBlank() }
        .joinToString(" ") { it.transcript }
        .replace(Regex("\\s+"), " ")
        .trim()

/** Вложение с текстом, прочитанным поиском ([read] — по имени файла: рисунок за это время могли переделать), если своего нет. */
fun Block.withRead(read: Map<String, String>): Block =
    read[file]?.takeIf { transcript.isBlank() }?.let { copy(transcript = it) } ?: this

/** Весь текст блоков одной строкой: и для поиска, и для превью. */
fun plainOf(blocks: List<Block>): String =
    blocks.filter {
        it.isText || it.type == BlockType.CODE || it.type == BlockType.TABLE || it.type == BlockType.AUDIO
    }
        .joinToString(" ") { it.searchText().htmlToPlainText() }
        .replace(Regex("\\s+"), " ")
        .trim()

/**
 * Цвет выделения текста и цвет букв поверх него. Заданы числами, а не берутся из темы:
 * они уезжают в html заметки и в выгрузку, где никакой темы уже нет, — и жёлтая подсветка
 * со светлым текстом в тёмной теме была бы нечитаемой.
 */
const val HIGHLIGHT_BG = 0xFFF176
const val HIGHLIGHT_FG = 0x1B1B1B

/**
 * Выделенный кусок ровно в том виде, в каком его пишет [android.text.Html] — двумя вложенными
 * `span`. Один источник правды: и разбор разметки, и редактор говорят про выделение одинаково.
 */
fun highlightHtml(inner: String): String =
    "<span style=\"background-color:#%06X;\"><span style=\"color:#%06X;\">%s</span></span>"
        .format(HIGHLIGHT_BG, HIGHLIGHT_FG, inner)

/**
 * Метки заметки. Все лежат в одном поле [Note.tag] через запятую: список короткий, а фильтр
 * и так идёт по памяти — отдельная таблица дала бы миграцию базы и лишнюю сверку при
 * синхронизации, ничего не дав взамен. Единственная метка старых заметок читается как есть:
 * запятой в ней нет, значит, список из неё одной и получается.
 */
fun String.toTagList(): List<String> =
    split(',').map { it.trim() }.filter { it.isNotBlank() }.distinct()

/** Метки обратно в поле: повторы и пустые уходят, порядок остаётся. */
fun List<String>.toTagField(): String = flatMap { it.toTagList() }.distinct().joinToString(", ")

val Note.tags: List<String> get() = tag.toTagList()

/** Экранирует текст так, чтобы он остался текстом в поле [Block.html]. */
fun escapeHtmlText(text: String): String =
    text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

/**
 * То же для значения атрибута в кавычках (`href="…"`): кавычка из адреса иначе закрыла бы атрибут и дописала
 * свой. В тексте блока кавычка остаётся как есть — так её пишет и разбор разметки, а блоки сверяются строкой.
 */
fun escapeHtmlAttribute(text: String): String = escapeHtmlText(text).replace("\"", "&quot;")

/**
 * Снимает наши inline-теги. Дубль [com.pwnall.note.ui.htmlToPlain] без зависимости от Android:
 * этот вызывается из чистой логики, которую проверяют юнит-тесты на JVM.
 */
internal fun String.htmlToPlainText(): String {
    // Руками, а не `<[^>]*>`: на длинной серии «<» без «>» регулярка пробует каждую до конца строки, и
    // блок кода из чужой копии вешал бы экран. Здесь тег — от «<» до ближайшей «>», как и у регулярки.
    val out = StringBuilder(length)
    var at = 0
    while (at < length) {
        val open = indexOf('<', at)
        val close = if (open < 0) -1 else indexOf('>', open + 1)
        if (close < 0) {
            out.append(this, at, length)
            break
        }
        out.append(this, at, open)
        at = close + 1
    }
    return out.toString().decodeEntities()
}

// Даты и размеры форматирует сама платформа — она уже знает язык и региональные правила.
fun Long.asNoteDate(context: Context): String = DateUtils.formatDateTime(
    context,
    this,
    DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_WEEKDAY,
)

fun Long.asListDate(): String =
    DateUtils.getRelativeTimeSpanString(this, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
        .toString()

fun Long.asSize(context: Context): String = Formatter.formatShortFileSize(context, this)

fun Long.asDuration(): String {
    val total = this / 1000
    return "%02d:%02d".format(total / 60, total % 60)
}
