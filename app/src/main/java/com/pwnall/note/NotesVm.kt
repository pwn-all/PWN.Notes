package com.pwnall.note

import android.app.Application
import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import androidx.exifinterface.media.ExifInterface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.withTransaction
import com.pwnall.note.ui.fileLabel
import com.pwnall.note.ui.mediaBytes
import com.pwnall.note.ui.ocrReadable
import com.pwnall.note.ui.readAttachment
import com.pwnall.note.ui.reencoded
import com.pwnall.note.ui.saveFailed
import com.pwnall.note.ui.saveMedia
import com.pwnall.note.ui.saveMediaStream
import com.pwnall.note.ui.savedHere
import com.pwnall.note.ui.sealedLimit
import com.pwnall.note.ui.sealing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.isActive
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import javax.crypto.SecretKey
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.EmptyCoroutineContext

class NotesVm(app: Application) : AndroidViewModel(app) {
    internal val session = Vault.current ?: throw LockedException()

    init {
        // Вся работа вьюмодели — работа сеанса: замок отменяет и дожидается её до последней записи
        // ([Vault.attach]). Окон бывает два (launchMode standard), у каждого своя вьюмодель — ждут обе.
        session.attach(viewModelScope.coroutineContext.job)
    }

    private val db = session.db
    private val pendingSaves = java.util.Collections.synchronizedSet(mutableSetOf<Job>())
    private val dao = db.notes()
    val prefs = Prefs(app)

    /** Все живые заметки пространства. Тайное живёт в своём пространстве, фильтров поверх больше нет. */
    val notes = dao.all()
        .withLong(trashed = false, compareByDescending<Note> { it.pinned }.thenByDescending { it.updatedAt })
        .shareIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), replay = 1)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Сработавшие напоминания, которых ещё не видели ([Alert]): эти заметки стоят наверху списка, свежие первыми. */
    val alerts = db.alerts().all()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Папки. Дерево собирается в интерфейсе — здесь плоский список. */
    val folders = db.folders().all()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Заметки-шаблоны, свежие сверху: в обычный список не попадают, из них создают новые. */
    val templates = notes.map { list -> list.filter { it.template }.sortedByDescending { it.updatedAt } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Все связи между заметками — для графа. */
    val links = db.links().all()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Текущий фильтр списка: папка, архив, избранное, наличие вложений и прочее. */
    var filter by mutableStateOf(Filter())

    /**
     * Стопка открытых экранов. Держим здесь, потому что вьюмодель переживает пересоздание activity,
     * а композиция — нет: без этого любой поворот экрана выбрасывал бы человека из заметки обратно в список.
     */
    internal val stack = mutableStateOf<List<Screen>>(listOf(if (prefs.onboarded) Screen.Notes else Screen.Start))

    init {
        // Заметка открыта на экране — откуда угодно: из списка, календаря, по ссылке, после пароля защищённой. Её
        // сработавшее напоминание увидено: флажок наверху снимается, а карточки в шторке больше не нужны. И флажок,
        // поставленный, пока она открыта (вход в зону сразу после «Напомнить здесь», будильник при открытии): иначе
        // заметка, которую человек как раз читает, ждала бы его наверху. Только пока окно на экране — открытая в
        // свёрнутом приложении заметка не увидена, и её напоминание должно дождаться человека.
        viewModelScope.launch {
            combine(
                snapshotFlow { (stack.value.lastOrNull() as? Screen.Editor)?.noteId },
                Remind.windows,
                db.alerts().all(),
            ) { id, windows, alerts -> if (id != null && windows > 0) id to alerts.any { it.noteId == id } else null }
                .filterNotNull()
                .distinctUntilChanged()
                .collect { (id, alerted) ->
                    if (alerted) db.alerts().drop(id)
                    withContext(Dispatchers.IO) { Remind.dismiss(getApplication(), id) }
                }
        }
    }

    /** Касание уведомления о напоминании: заметка — наверх списка, пока её не откроют ([Alert]). */
    fun attend(noteId: String, place: Boolean) {
        viewModelScope.launch { db.alerts().put(Alert(noteId, System.currentTimeMillis(), place)) }
    }

    /** О ком этот сеанс уже дал знать вибрацией: возвращение к списку не вибрирует снова. Только главный поток. */
    private val buzzed = mutableSetOf<String>()

    /** True — среди [ids] есть те, о ком ещё не вибрировали; теперь — обо всех. */
    fun buzz(ids: Collection<String>): Boolean = buzzed.addAll(ids)

    /** Корзина. Заметки лежат в ней [TRASH_DAYS] дней, потом исчезают сами. */
    val trash = dao.trashed().withLong(trashed = true, compareByDescending<Note> { it.deletedAt })
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /**
     * К строкам, которые окно курсора читает целиком, — длинные, дочитанные кусками ([note]): одна огромная
     * заметка иначе роняла бы список при каждом запуске, а обрезанная теряла бы текст при первой же записи.
     */
    private fun Flow<List<Note>>.withLong(trashed: Boolean, order: Comparator<Note>): Flow<List<Note>> = map { fitting ->
        val long = dao.longIds(trashed).mapNotNull { db.note(it) }
        if (long.isEmpty()) fitting else (fitting + long).distinctBy { it.id }.sortedWith(order)
    }

    /** Работа при запуске: вычистка корзины, починка превью, уборка вложений. Тесты ждут её через `join`. */
    internal val startup = viewModelScope.launch {
        // Сначала перенос данных новой версии: пока ссылки старых версий на файлы не прочитаны,
        // вычистка корзины сочла бы ничьим файл, который держит только старая версия другой заметки.
        Upgrade.ready(app)
        // Координаты без напоминания (прежнее «Убрать напоминание» снимало только радиус) — в ноль.
        withContext(Dispatchers.IO) { dao.clearDeadPlaces() }
        // Уборка — по возможности: полное или сломанное хранилище иначе роняло бы приложение на каждом входе.
        bestEffort { tidyMedia() }
        val edge = System.currentTimeMillis() - TRASH_DAYS * 24L * 60 * 60 * 1_000
        bestEffort { erase(dao.expired(edge)) { it.deletedAt in 1 until edge } }
        // Починка старых превью: тело заметки не трогаем, только сплющенный из него текст. Набранное человеком `&#169;`
        // и после неё то же самое — такая заметка не переписывается.
        dao.withEntities().forEach { id ->
            db.change(id) { note ->
                // Тело не читается — сплющенный текст остаётся: другого у заметки нет.
                val plain = plainOf(decodeBlocks(note.body).ifEmpty { return@change null })
                note.copy(preview = plain.take(400), plain = plain).takeIf { it != note }
            }
        }
    }

    var query by mutableStateOf("")
        private set

    /** Отлучка за ответом в заметку: камера, выбор фото, запрос разрешения ([ResultTrip]). */
    val trip = ResultTrip()

    /**
     * Сколько раз решали закрыть защищённое. Редактор, открытый до этого, живёт ещё кадр, и ответ «Сохранить как» успевал
     * бы выгрузить расшифрованную заметку ([writeDocument]).
     */
    @Volatile var closings = 0

    /**
     * True пока открыт системный экран, который запустили мы сами (камера, выбор фото, запрос
     * разрешения). ON_STOP от него не должен закрывать заметку и включать блокировку.
     * shortcut: если уйти с открытой камерой на рабочий стол, блокировка сработает при следующем
     * возврате, а не сразу.
     */
    var awaitingResult: Boolean
        get() = trip.awaiting
        set(value) {
            trip.awaiting = value
        }

    private var appLockState by mutableStateOf(prefs.appLock)
    private var hideInRecentsState by mutableStateOf(prefs.hideInRecents)
    private var gridViewState by mutableStateOf(prefs.gridView)

    /** Запирать хранилище при уходе в фон. Настройка пространства. */
    var appLock: Boolean
        get() = appLockState
        set(value) {
            appLockState = value
            prefs.appLock = value
        }

    var hideInRecents: Boolean
        get() = hideInRecentsState
        set(value) {
            hideInRecentsState = value
            prefs.hideInRecents = value
        }

    /** Вид списка: строки или плитка. */
    var gridView: Boolean
        get() = gridViewState
        set(value) {
            gridViewState = value
            prefs.gridView = value
        }

    fun onQuery(text: String) {
        query = text
    }

    fun visible(all: List<Note>): List<Note> = filterNotes(all, query, filter, searchAttachments)

    private var searchAttachmentsState by mutableStateOf(prefs.searchAttachments)

    /** Поиск смотрит и в текст вложений ([Note.attached]) — значок в строке поиска. */
    var searchAttachments: Boolean
        get() = searchAttachmentsState
        set(value) {
            searchAttachmentsState = value
            prefs.searchAttachments = value
        }

    /** Чтение текста во всех вложениях: сколько прочитано и сколько всего. null — не идёт. */
    var reading by mutableStateOf<Pair<Int, Int>?>(null)
        private set

    /**
     * Текст во всех вложениях, где его ещё нет, — своей моделью на телефоне, одной открытой моделью на всё. Защищённые
     * заметки не трогаем: их ключа здесь нет, и их содержимое не ищется вовсе. В заметку ложится только прочитанное, и
     * поверх её свежей версии, по блоку: правка, сделанная пока шло чтение, не теряется. Заодно поле [Note.attached]
     * догоняет текст, прочитанный раньше значком на самом снимке.
     */
    fun readAttachments() {
        if (reading != null) return
        reading = 0 to 0
        viewModelScope.launch {
            try {
                val app = getApplication<Application>()
                val todo = notes.value.filter { !it.encrypted && it.media.isNotBlank() }.map { note ->
                    note.id to decodeBlocks(note.body).filter { ocrReadable(it) && it.transcript.isBlank() }
                }
                val total = todo.sumOf { it.second.size }
                reading = 0 to total
                if (total == 0) return@launch
                // Присваиваем внутри: отмена на выходе из withContext потеряла бы уже открытую модель.
                var ocr: OcrEngine? = null
                try {
                    withContext(Dispatchers.IO) { ocr = openOcr(app, prefs) }
                    var done = 0
                    for ((id, blocks) in todo) {
                        val read = HashMap<String, String>()
                        for (block in blocks) {
                            val engine = ocr ?: break
                            val text = withContext(Dispatchers.Default) {
                                runCatching { readAttachment(app, engine, block, null) { isActive } }.getOrNull()
                            }
                            if (!text.isNullOrBlank()) read[block.file] = text
                            reading = ++done to total
                        }
                        fillTranscripts(id, read)
                    }
                } finally {
                    withContext(NonCancellable + Dispatchers.IO) { ocr?.close() }
                }
            } finally {
                reading = null
            }
        }
    }

    /** Прочитанное — в блоки свежей версии заметки. Чтение — не правка: место в списке и история прежние. */
    internal suspend fun fillTranscripts(id: String, read: Map<String, String>) {
        val filled = db.change(id) { fresh ->
            if (fresh.encrypted) return@change null
            val blocks = decodeBlocks(fresh.body)
            val updated = blocks.map { it.withRead(read) }
            val attached = attachedOf(updated)
            if (updated == blocks && attached == fresh.attached) null else fresh.copy(body = updated.encode(), attached = attached)
        }
        session.readTexts.emit(read)
        redated(filled)
    }

    /** Токен заметки для уведомления и виджета ([Remind.TOKEN]). */
    fun token(noteId: String): String = session.token(noteId)

    /** Заметка по токену из уведомления или с рабочего стола; null — не из этого пространства. */
    suspend fun noteIdOf(token: String): String? = session.noteIdOf(token)

    /** Похожие заметки: BM25 без единой модели. Считается по требованию, не на каждый кадр. */
    fun similar(target: Note): List<Similarity> =
        if (target.encrypted) emptyList() else similarNotes(target, notes.value)

    suspend fun byId(id: String): Note? = db.note(id)

    /**
     * Запись, которую зовут из областей экранов, идёт дочерней работой вьюмодели: замок ([Vault.attach])
     * отменяет и дожидается её, прежде чем записать последнее и закрыть базу. Диспетчер — вызывающего.
     * Вьюмодель уже отменена — блок не начинается вовсе, и вызывающий получает CancellationException, а
     * не падение записи в закрытую базу. Сбой блока приходит только через await: SupervisorJob
     * вьюмодели его дальше не несёт. Уход вызывающего запись не обрывает — она доходит до конца.
     */
    private suspend fun <T> inVm(block: suspend CoroutineScope.() -> T): T =
        viewModelScope.async(currentCoroutineContext()[ContinuationInterceptor] ?: EmptyCoroutineContext, block = block).await()

    /**
     * Шаг после уже записанного — уборка файлов, запись в контейнер: по возможности. Его сбой (полное
     * хранилище, сломанный корень) — не сбой записи и не повод уронить приложение со всем, что ещё не
     * дошло до диска: Persist держит пометки и показывает предупреждение. Отмена идёт дальше.
     */
    private inline fun bestEffort(block: () -> Unit) {
        runCatching(block).onFailure { if (it is CancellationException) throw it }
    }

    /**
     * Сохраняет заметку и перестраивает её связи. [revision] — отложить прошлую версию в
     * историю; автосохранение этого не делает, иначе двадцать мест истории заполнялись бы
     * паузами в наборе и вытесняли настоящие версии.
     *
     * [seen] — что о лежащей строке знает редактор. Лежит другая — заметку тем временем сохранило другое окно, и его
     * текст откладывается версией при любом [revision] ([Db.write]): иначе он пропал бы и из заметки, и из истории.
     *
     * false — запись устарела и не легла: защиту заметки с тех пор сменили (другое окно, «Поделиться»
     * из галереи). Записанная, она сняла бы защиту или вернула прежний пароль. Защиту меняют только
     * [rekey], [seal] и [upgradeSalt] — мимо этой проверки. Набранное вызывающий откладывает сам: [setAside].
     */
    suspend fun put(note: Note, revision: Boolean = true, seen: Seen = Seen()): Boolean = inVm { write(note, revision, seen) }

    /**
     * Набранное, которого заметка не приняла ([put]), — в её историю: больше его нет нигде. Открытым текстом, раз под каким
     * ключом заметка теперь, здесь неизвестно, — как правка с другого телефона ([ApplyPlan.unseen]): защищённая закроет
     * версию при первом открытии ([seal]). [key] открывает саму [typed].
     */
    suspend fun setAside(typed: Note, key: SecretKey?): Unit = inVm { keepAside(typed, key) }

    /** Тело [setAside] — и для записей, что идут в уже отменённой вьюмодели ([hold]). */
    private suspend fun keepAside(typed: Note, key: SecretKey?) = mediaLock.withLock {
        val blocks = withContext(Dispatchers.Default) { blocksOf(typed.body, key) } ?: return@withLock
        val moved = mutableMapOf<String, String>()
        // Файл не переложить (кончилось место, не хватило памяти) — он остаётся под прежним ключом, а текст и прочие файлы важнее.
        if (key != null) (blocks.map { it.file } + typed.bgPhoto).forEach { name ->
            bestEffort { withContext(Dispatchers.IO) { moveFiles(listOf(name), key, null, moved) } }
        }
        val list = blocks.renamed(moved)
        val files = mediaOf(list, moved[typed.bgPhoto] ?: typed.bgPhoto)
        val trimmed = db.withTransaction {
            db.keep(Revision(noteId = typed.id, title = typed.title, body = list.encode(), at = typed.updatedAt, media = files))
            db.trimHistory(typed.id)
        }
        bestEffort { dropFiles(getApplication(), moved.keys + trimmed) }
    }

    /**
     * Время напоминания для записи поверх [old]. Сработавшее напоминание снимается отметкой прямо в базе ([Db.fired]),
     * а копия заметки у редактора, перекладки ключа или плана синхронизации несёт прежнее время — уже прошедшее.
     * Записанное, оно сработало бы снова и снова подняло бы заметку наверх.
     */
    private fun remindAtOver(old: Note?, at: Long): Long =
        if (old != null && old.remindAt == 0L && at in 1..System.currentTimeMillis()) 0L else at

    /**
     * Тело [put] — для [save] и записей, которые уже идут внутри вьюмодели. Чтение прежней строки, версия и новая
     * строка — одной транзакцией ([Db.write]): между ними не вклинятся ни другое сохранение, ни смена защиты.
     */
    private suspend fun write(incoming: Note, revision: Boolean = true, seen: Seen = Seen()): Boolean {
        val written = db.withTransaction {
            db.write(incoming.id, seen, revision) { stored ->
                when {
                    stored == null -> incoming
                    stored.stale(incoming) -> null
                    // Обёртка ключа под отпечаток живёт в строке и правкой не меняется: редактор о ней не знает.
                    else -> incoming.withMarksOf(stored).withOthers(stored, seen.held).let {
                        it.copy(remindAt = remindAtOver(stored, it.remindAt), bioUnlock = stored.bioUnlock, bioWrapped = stored.bioWrapped)
                        // Пересохранение без единой правки — не сохранение: остаётся прежняя запись вместе
                        // с её датой. Иначе заметка меняла бы дату от одного открытия и лезла вверх списка.
                    }.let { if (it.sameAs(stored)) stored else it }
                }
            }?.also {
                // Связи — по тексту этой заметки. Если заметку с таким заголовком только что создали, ссылки на неё из
                // других начнут находиться лишь после их сохранения: полный пересчёт при каждом переименовании обошёлся
                // бы дороже, чем стоит эта точность.
                if (it.before?.body != it.after.body || it.before.title != it.after.title) db.relink(listOf(it.after))
                // В одной транзакции с датой ([Db.write]): следующее сохранение того же окна иначе сочло бы это чужим. Но
                // последним: отменённая транзакция откатится, и правка, которую сочли бы уже лежащей, пропала бы.
                seen.held = incoming
            }
        } ?: return false
        val before = written.before
        val note = written.after
        if (note == before) return true
        Widget.refresh(getApplication())
        // Переименовали заметку с напоминанием: подпись для запертого телефона — с новым заголовком. Старый могли
        // сменить как раз затем, чтобы его не было видно на экране блокировки.
        if (before != null && before.title != note.title && !note.encrypted && (note.remindAt > 0 || note.placeRadius > 0f)) {
            withContext(NonCancellable + Dispatchers.IO) { Remind.rename(getApplication(), session, note) }
        }
        // Заметку только что защитили: уведомление о ней, показанное раньше, называет её в шторке, а очередь
        // напоминаний — при закрытом хранилище. Очередь — Keystore и перезапись файла, не для главного потока;
        // без отмены — замок посреди оставил бы заголовок в очереди до следующего входа.
        if (note.encrypted && before?.encrypted == false) withContext(NonCancellable + Dispatchers.IO) {
            Remind.dismiss(getApplication(), note.id)
            Remind.retitle(getApplication(), note.id)
        }
        // Уже после записи заметки: её нынешние файлы тоже считаются, иначе ушли бы вместе с версией.
        if (written.trimmed.isNotEmpty()) bestEffort { mediaLock.withLock { dropFiles(getApplication(), written.trimmed) } }
        return true
    }

    /** Кто ссылается на эту заметку. */
    suspend fun backlinks(noteId: String): List<Note> = db.links().backlinks(noteId).mapNotNull { db.note(it) }

    /** Заголовки для подсказки при вставке ссылки. */
    suspend fun suggestTitles(): List<NoteTitle> = dao.titles()

    /** Ключ под отпечаток у заметки: `iv:шифротекст` или null. */
    suspend fun wrappedKey(noteId: String): String? = db.note(noteId)?.bioWrapped?.ifEmpty { null }

    /** Записывает (или снимает — null) ключ под отпечаток. Мимо [put]: это не правка заметки. */
    suspend fun setWrappedKey(noteId: String, blob: String?): Unit = inVm {
        db.change(noteId) { it.copy(bioUnlock = blob != null, bioWrapped = blob.orEmpty()) }
    }

    /** Говорит открытым редакторам о новой дате заметки, если [written] её сдвинула ([Vault.redated]). */
    private fun redated(written: Written?) {
        val before = written?.before ?: return
        if (before.updatedAt != written.after.updatedAt) session.redated.tryEmit(Redated(before, written.after))
    }

    /** Признак из списка ([Db.change]): доходит и под замком, как всякое сохранение. */
    private fun mark(note: Note, edit: (Note) -> Note): Job = hold {
        redated(db.change(note.id, edit))
        Widget.refresh(getApplication())
        session.persist.flush()
    } ?: Job().apply { complete() }

    // ------------------------------------------------------------------ папки

    fun createFolder(name: String, parentId: String = "") = viewModelScope.launch {
        db.folders().put(Folder(name = name.trim().cut(60), parentId = parentId))
    }

    fun renameFolder(folder: Folder, name: String) = viewModelScope.launch {
        // Поверх лежащей: в другом окне папку могли удалить или, вместе с её родителем, переставить.
        db.withTransaction { db.folders().byId(folder.id)?.let { db.folders().put(it.copy(name = name.trim().cut(60))) } }
    }

    /**
     * Удаляет папку. Заметки и подпапки не исчезают вместе с ней: заметки уезжают в корень,
     * подпапки — к родителю удаляемой. Удаление папки не должно быть удалением содержимого.
     */
    fun deleteFolder(folder: Folder) = viewModelScope.launch {
        db.withTransaction {
            db.folders().reparent(folder.id, db.folders().byId(folder.id)?.parentId.orEmpty())
            dao.detachFolder(folder.id)
            db.folders().delete(folder)
        }
        if (filter.folderId == folder.id) filter = filter.copy(folderId = null)
    }

    fun moveToFolder(note: Note, folderId: String) = mark(note) { it.copy(folderId = folderId) }

    // ------------------------------------------------------------------ признаки

    fun toggleArchived(note: Note) = mark(note) { it.copy(archived = !note.archived) }

    fun toggleFavorite(note: Note) = mark(note) { it.copy(favorite = !note.favorite) }

    fun toggleTemplate(note: Note) = mark(note) { it.copy(template = !note.template) }

    /**
     * Новая заметка из шаблона: копируется тело и фон, но не признак шаблона и не история.
     * Файлы общие с шаблоном — удаление заметки уносит только те, на которые никто не ссылается. Защищённый шаблон
     * даёт защищённую копию под тем же паролем; вход по отпечатку включают заново.
     */
    suspend fun newFromTemplate(template: Note): Note = inVm {
        val copy = Note(
            title = template.title,
            body = template.body,
            encrypted = template.encrypted,
            hint = template.hint,
            salt = template.salt,
            preview = template.preview,
            plain = template.plain,
            attached = template.attached,
            tag = template.tag,
            folderId = filter.folderId.orEmpty(),
            media = template.media,
            bgColour = template.bgColour,
            bgPhoto = template.bgPhoto,
            bgOpacity = template.bgOpacity,
            bgBlur = template.bgBlur,
        )
        write(copy)
        copy
    }

    /**
     * Заметка из того, что прислали через системное «Поделиться».
     *
     * Вложения копируются к нам сразу: ссылка на чужой `content://` живёт до конца намерения,
     * и заметка, которая ссылается на исчезнувший файл, хуже отсутствующей заметки.
     */
    /**
     * Есть ли в присланных снимках место съёмки: тогда человек решает, убрать ли его ([noteFromShared]). Читаются только
     * метаданные, с тем же пределом, что и сам снимок.
     */
    suspend fun sharedHasLocation(streams: List<Uri>): Boolean = withContext(Dispatchers.IO) {
        val app = getApplication<Application>()
        streams.any { uri ->
            val image = runCatching { app.contentResolver.getType(uri) }.getOrNull().orEmpty().startsWith("image/")
            image && runCatching {
                openShared(app, uri)?.use { raw -> ExifInterface(UnpackBudget(MAX_ENTRY_BYTES).counted(raw)).latLong != null }
            }.getOrNull() == true
        }
    }

    /** [stripLocation] — убрать место съёмки из снимков: у JPEG вырезается GPS, прочие пережимаются ([reencoded]). */
    suspend fun noteFromShared(subject: String, text: String, streams: List<Uri>, stripLocation: Boolean = true): Note = inVm {
        val app = getApplication<Application>()
        val blocks = mutableListOf<Block>()
        // Файлы ложатся раньше заметки: пока её нет, их держим сами, иначе импорт или смена защиты
        // в другом окне сочли бы их брошенными.
        val owner = Any()
        val held = mutableSetOf<String>()
        var lost: Throwable? = null
        text.split('\n').forEach { line -> blocks += Block(html = escapeHtmlText(line)) }
        try {
            withContext(Dispatchers.IO) { streams.forEach { uri ->
                // Замок ждёт отменённую запись ([Vault.attach]): копии, которые всё равно пропадут, его не держат.
                ensureActive()
                val alive = { ensureActive() }
                val input = runCatching { openShared(app, uri) ?: throw IOException("nothing to read") }
                    .onFailure { lost = it }.getOrNull() ?: return@forEach
                val mime = runCatching { app.contentResolver.getType(uri) }.getOrNull().orEmpty()
                val image = mime.startsWith("image/")
                val extension = mediaExtension(mime.substringAfterLast('/', "bin"))
                // Геометка снимка — место человека. У своих снимков её снимает пережатие ([importImage]),
                // у присланных — здесь, иначе она уехала бы в копию, выгрузку и синхронизацию. Снимок для
                // этого читается в память; прочее — потоком через зашифрованный временный файл: большое
                // вложение иначе уронило бы приложение нехваткой памяти.
                val saved = runCatching {
                    // Присылает кто угодно и без спроса: бесконечный поток иначе съел бы память или диск.
                    input.use { raw ->
                        val from = UnpackBudget(if (image) MAX_ENTRY_BYTES else UNPACK_MAX_BYTES, alive = alive).counted(raw)
                        if (image) {
                            val bytes = from.readBytes()
                            val jpeg = bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()
                            when {
                                !stripLocation -> saveMedia(app, bytes, extension, null) to bytes.size.toLong()
                                jpeg -> stripExifLocation(bytes).let { saveMedia(app, it, extension, null) to it.size.toLong() }
                                // Не JPEG — GPS в нём не вырезать: пережимаем. Не вышло (SVG, TIFF) — не кладём вовсе, раз
                                // просили убрать, но и не молчим.
                                else -> reencoded(bytes)?.let { (type, data) -> saveMedia(app, data, type, null) to data.size.toLong() }
                                    ?: throw IOException("not an image")
                            }
                        } else {
                            EphemeralFile(app).use { buffer ->
                                buffer.outputStream().use { from.copyTo(it) }
                                saveMediaStream(app, buffer.inputStream().whileAlive(alive), buffer.size, extension, null) to buffer.size
                            }
                        }
                    }
                }.onFailure { lost = it }.getOrNull() ?: return@forEach
                // Оборвалось посреди (кончилось место, чужой поток сломался) — обрезок не нужен никому.
                val (name, size) = saved
                held += name
                LiveMedia.hold(owner, held.toSet())
                blocks += Block(
                    type = if (image) BlockType.IMAGE else BlockType.FILE,
                    file = name,
                    html = if (image) "" else fileLabel(app, uri),
                    sizeBytes = size,
                    createdAt = System.currentTimeMillis(),
                )
            } }
            // Из присланного дошло не всё: молчать нельзя — человек стёр бы исходник.
            lost?.let { saveFailed(app, it) }
            val (title, body) = shortTitle(subject, blocks.ifEmpty { listOf(Block()) })
            val note = Note(
                title = title,
                body = body.encode(),
                preview = plainOf(body).take(400),
                plain = plainOf(body),
                folderId = filter.folderId.orEmpty(),
                media = body.mapNotNull { it.file.ifBlank { null } }.joinToString(" "),
            )
            write(note)
            note
        } finally {
            LiveMedia.release(owner)
        }
    }

    /**
     * Присланное — на чтение. `file://` открывается дескриптором, и владелец сверяется по уже открытому файлу:
     * проверка по пути (MainActivity.ownFile) оставляет миг, в который ссылку подменяют на нашу же базу. Свои
     * файлы не берём, как и не обычные — /dev/zero читался бы бесконечно. null — брать нечего.
     */
    private fun openShared(context: Context, uri: Uri): InputStream? {
        if (uri.scheme != ContentResolver.SCHEME_FILE) {
            // Свой провайдер пропускаем сознательно (решение владельца): вложение, открытое во внешнем
            // просмотрщике, должно возвращаться сюда через «Поделиться». Ссылка живёт, пока открыт блок.
            return context.contentResolver.openInputStream(uri)
        }
        val fd = ParcelFileDescriptor.open(File(uri.path ?: return null), ParcelFileDescriptor.MODE_READ_ONLY)
        val stat = runCatching { Os.fstat(fd.fileDescriptor) }.getOrNull()
        if (stat == null || stat.st_uid == android.os.Process.myUid() || !OsConstants.S_ISREG(stat.st_mode)) {
            fd.close()
            return null
        }
        return ParcelFileDescriptor.AutoCloseInputStream(fd)
    }

    /**
     * [note] устарела и не легла ([put]) — набранное уходит в историю ([setAside]; [key] открывает [note]), а рядом ложится
     * [instead].
     */
    fun save(note: Note, revision: Boolean = true, seen: Seen = Seen(), key: SecretKey? = null, instead: Note? = null): Job {
        val write = suspend {
            if (!write(note, revision, seen)) {
                if (instead != null) write(instead)
                keepAside(note, key)
            }
        }
        heldWrites?.let {
            it += { write() }
            return Job().apply { complete() }
        }
        return hold {
            write()
            session.persist.flush()
        } ?: Job().apply { complete() }
    }

    /** Сохранения, начатые изнутри [held]: пишутся под его входом в ворота. Только главный поток. */
    private var heldWrites: MutableList<suspend () -> Unit>? = null

    /**
     * Изнутри [hold]: [block] — вставка записи звука в заметку — сохраняет её через [save], и эта запись идёт под уже
     * открытым входом. Новый вход ворота, закрытые замком другого окна, не дали бы: звук лёг бы, а заметка — нет.
     */
    suspend fun held(block: () -> Unit) {
        val writes = mutableListOf<suspend () -> Unit>()
        heldWrites = writes
        try {
            block()
        } finally {
            heldWrites = null
        }
        writes.forEach { it() }
        if (writes.isNotEmpty()) session.persist.flush()
    }

    /**
     * Запись, которую не обрывают ни уход с экрана, ни замок: последний текст редактора ([save]) и звук,
     * остановленный уходом из заметки. null — ворота уже закрыты, писать некуда: работа не начиналась.
     */
    fun hold(work: suspend () -> Unit): Job? {
        // finish() очищает ViewModelStore сразу после ON_STOP. Войти в защищённую от отмены
        // запись нужно до возврата из flush редактора, иначе последний текст не попадёт в Room.
        // Поэтому мимо [inVm]: в уже отменённой вьюмодели тот не начал бы её вовсе. Замок узнаёт о
        // такой записи по воротам сеанса ([Vault.enter]) и дожидается её до последнего flush; закрытые
        // ворота — клиенты остановлены, последнее вот-вот запишется — её не пускают: писать некуда.
        if (!session.enter()) return null
        val job = viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                withContext(NonCancellable) { work() }
            } finally {
                session.leave()
            }
        }
        pendingSaves += job
        job.invokeOnCompletion { pendingSaves -= job }
        return job
    }

    /** Сначала заканчиваются сохранения редактора, затем фиксируется контейнер. */
    /** Пароль выгрузки до выбора файла: переживает пересоздание окна, пока открыт системный выбор. */
    var exportPassword: String? = null

    /** false — до диска не дошло: ошибка уже в полосе сеанса, а «сохранено» показывать нельзя. */
    suspend fun flushSaves(): Boolean {
        awaitSaves()
        return session.persist.flush()
    }

    /**
     * Дождаться записей, начатых экранами, которых уже нет ([save], [hold]) — и тех, что они начнут сами: запись звука,
     * остановленная уходом из заметки, следом пишет и заметку.
     */
    suspend fun awaitSaves() {
        while (true) {
            val jobs = synchronized(pendingSaves) { pendingSaves.toList() }
            if (jobs.isEmpty()) break
            jobs.joinAll()
        }
    }

    /** Вся история заметки, свежее сверху — и с версиями больше окна курсора. */
    suspend fun history(noteId: String): List<Revision> = db.history(noteId)

    /** Стирает версию из истории насовсем — вместе с файлами, которые держала только она. */
    suspend fun deleteRevision(id: Long): Unit = inVm { mediaLock.withLock {
        val files = db.withTransaction {
            val noteId = db.revisions().noteOf(id)
            val files = listOfNotNull(db.revisions().mediaById(id))
            db.revisions().drop(id)
            // Только последняя: из истории, где версии остались, их ещё может забрать синхронизация ([Db.HISTORY_CLEARED]).
            if (noteId != null && db.history(noteId).isEmpty()) db.markDirty(listOf(Db.HISTORY_CLEARED to noteId))
            files
        }
        // Версия уже стёрта: файлы и контейнер — по возможности ([bestEffort]).
        bestEffort { dropFiles(getApplication(), files, own = true) }
        // Стёртая версия — часто ровно то, что хотели убрать с телефона: из журнала тоже.
        bestEffort { checkpoint(getApplication()) }
    } }

    /** Стирает всю историю заметки — и черновики — вместе с файлами, которые держала только она. */
    suspend fun clearHistory(noteId: String): Unit = inVm { mediaLock.withLock {
        val files = db.revisions().mediaOf(noteId).filterNotNull()
        val damaged = db.withTransaction {
            db.revisions().forget(noteId)
            db.markDirty(listOf(Db.HISTORY_CLEARED to noteId))
            forgetDamaged(listOf(noteId))
        }
        bestEffort { dropErased(files, damaged) }
        bestEffort { checkpoint(getApplication()) }
    } }

    /**
     * Историю этих заметок стёрли или закрывают паролем: уходит и та, что не прочлась ([Vault.unreadableRecords]), —
     * иначе в ней остался бы прежний текст. false — такой нет. В одной транзакции со стиранием.
     */
    private fun forgetDamaged(ids: List<String>): Boolean {
        val damaged = session.unreadableRecords.mapNotNullTo(HashSet(), Records::historyOf)
        val gone = ids.filter { it in damaged }
        db.markDirty(gone.map { Db.HISTORY_GONE to it })
        return gone.isNotEmpty()
    }

    /** Файлы стёртого. Имена тех, что держала только непрочитанная история ([damaged]), неизвестны: их находит уборка. */
    private suspend fun dropErased(files: Collection<String>, damaged: Boolean) {
        dropFiles(getApplication(), files, own = true)
        if (damaged) sweepMedia(getApplication(), System.currentTimeMillis())
    }

    /**
     * Ставит, снимает или меняет защиту заметки: тело, вложения и вся история переходят с ключа
     * [from] на [to] (null — открытый текст). [blocks] и [title] — то, что сейчас в редакторе.
     * Возвращает записанную заметку и её блоки с новыми именами файлов.
     *
     * Вложения перекладываются все — и нынешние, и те, что держит только история: картинка,
     * убранная до защиты, иначе так и лежала бы открытой, а версия ссылалась бы на стёртый файл.
     *
     * Порядок — ради обрыва на середине: сначала новые файлы, потом одной транзакцией заметка и
     * история, и только потом стираются старые файлы. Оборвалось до транзакции — заметка цела,
     * а новые файлы ни на что не ссылаются; после — ни на что не ссылаются старые. И то и другое
     * подберёт [tidyMedia]. Старый файл стирается, только если на него не ссылается никто другой:
     * его может делить шаблон или копия синхронизации.
     */
    suspend fun rekey(
        target: Note,
        title: String,
        blocks: List<Block>,
        from: SecretKey?,
        to: SecretKey?,
        salt: String,
        hint: String,
    ): Pair<Note, List<Block>> = inVm {
        // Последнее сохранение редактора начато до смены ключа и должно лечь раньше неё.
        awaitSaves()
        mediaLock.withLock { withContext(Dispatchers.Default) {
        // Файлы, записанные уже во время перекладки, — вложения, доехавшие в редактор посреди неё:
        // их ещё никто не держит, но они нужны ([adopt]).
        val earlier = savedHere.keys.toSet()
        // То, что лежало до смены ключа, остаётся версией — как при любом сохранении — и переходит
        // под новый ключ вместе с остальной историей. В базу она ляжет вместе со всем остальным:
        // сорвись перекладка раньше, в истории не должно ни прибавиться, ни убавиться.
        val stored = db.note(target.id)
        // Защиту тем временем сменило другое окно: под здешним ключом его текст и история — мусор, и закрывать их им нельзя.
        check(stored?.stale(target) != true) { "защиту сменили" }
        val pushed = stored?.revision()
        val history = (db.history(target.id) + listOfNotNull(pushed)).map { it to blocksOf(it.body, from) }
        val names = blocks.map { it.file } + target.bgPhoto + history.flatMap { (revision, old) -> filesOf(revision, old) }
        val moved = mutableMapOf<String, String>()
        moveOrUndo(names, from, to, moved)

        val list = blocks.renamed(moved)
        val bgPhoto = moved[target.bgPhoto] ?: target.bgPhoto
        val text = list.encode()
        // Метка, соседи и напоминание — с лежащей строки: редактор их только что сохранил, а его копия бывает старше.
        var updated = target.withOthers(stored ?: target, target).copy(
            title = title,
            encrypted = to != null,
            salt = salt,
            hint = if (to != null) hint else "",
            bioUnlock = false,
            bioWrapped = "",
            body = to?.let { Crypto.encrypt(it, text.toByteArray()).b64() } ?: text,
            // Содержимое защищённой заметки не индексируется — ни в превью, ни в поиске.
            preview = if (to != null) "" else plainOf(list).take(400),
            plain = if (to != null) "" else plainOf(list),
            attached = if (to != null) "" else attachedOf(list),
            bgPhoto = bgPhoto,
            media = mediaOf(list, bgPhoto),
            updatedAt = System.currentTimeMillis(),
        )
        var trimmed = emptyList<String>()
        try {
            // Без отмены: замок отменяет вьюмодель, а отмена на возврате из уже зафиксированной
            // транзакции выглядела бы её сбоем — и ниже стёрлись бы новые файлы записанной заметки.
            withContext(NonCancellable) {
                db.withTransaction {
                    // Пока шла перекладка, список менял признаки — они в силе. А правка текста или другая защита из
                    // второго окна в [stored] не попала, и записать поверх значило бы её потерять: смена не удалась.
                    val seen = Seen(stored?.updatedAt)
                    val written = db.write(target.id, seen) { now ->
                        when {
                            now == null -> updated.takeIf { stored == null }
                            now.title != stored?.title || now.body != stored.body || now.stale(stored) -> null
                            // Закрепление сдвинуло и дату: текст под ней тот же.
                            else -> updated.withMarksOf(now).also { seen.at = now.updatedAt }
                        }
                    }
                    updated = checkNotNull(written) { "заметку изменили" }.after
                    history.forEach { (revision, old) ->
                        val rewritten = rewrite(revision, old, from, to, moved)
                        if (revision === pushed) db.keep(rewritten ?: revision)
                        else if (rewritten != null) db.revisions().update(rewritten)
                    }
                    trimmed = db.trimHistory(target.id)
                    db.markDirty(listOf(Db.REKEYED to target.id))
                    // Непрочитанную под новый ключ не переложить: остался бы прежний текст или шифр под сменённым ключом.
                    if (to != null) forgetDamaged(listOf(target.id))
                }
            }
        } catch (e: Throwable) {
            // База не записалась (кончилось место) — заметка под прежним ключом, новые копии лишние.
            withContext(NonCancellable + Dispatchers.IO) { runCatching { session.deleteAttachments(moved.values) } }
            throw e
        }
        // Защищённая не называет себя ни в шторке, ни в очереди напоминаний, а показанное раньше
        // уведомление и заголовок в очереди — называют. Сразу после записи и без отмены: замок, оборвавший
        // уборку ниже, оставил бы заголовок в очереди до следующего входа.
        if (to != null) withContext(NonCancellable + Dispatchers.IO) {
            runCatching {
                Remind.dismiss(getApplication(), target.id)
                Remind.retitle(getApplication(), target.id)
            }
        }
        // Заметка уже под новым ключом. Дальше — уборка: её сбой (полный диск) не должен выглядеть
        // для редактора неудачей смены ключа, иначе он продолжил бы писать под старым.
        bestEffort {
            db.relink(listOf(updated))
            Widget.refresh(getApplication())
            // Вместе со старыми именами — всё, что этот процесс записал и что никто не держит:
            // картинку, вставленную и убранную между двумя версиями, иначе не нашёл бы никто, и после
            // защиты она так и лежала бы открытой до следующего запуска. Мёртвые версии — под давно
            // сменённым ключом. Чьё записано этим процессом, неизвестно, и повреждённая рядом заметка своё сохранит.
            val dropped = dropFiles(getApplication(), moved.keys + trimmed + deadFiles(history), own = true) +
                dropFiles(getApplication(), earlier)
            dropped.forEach { savedHere.remove(it) }
            sweepMedia(getApplication(), System.currentTimeMillis())
            // Прежние блоки — открытое тело, прежняя соль — должны уйти из контейнера.
            checkpoint(getApplication())
        }
        updated to list
    } } }

    /**
     * Вложения, доехавшие в редактор посреди смены ключа (запись остановили, картинка догрузилась):
     * их файлы легли под старым ключом [from] и переходят под новый [to]. Возвращает блоки с новыми
     * именами.
     */
    suspend fun adopt(blocks: List<Block>, from: SecretKey?, to: SecretKey?): List<Block> = inVm { mediaLock.withLock {
        val moved = mutableMapOf<String, String>()
        moveOrUndo(blocks.map { it.file }, from, to, moved)
        dropFiles(getApplication(), moved.keys, own = true)
        blocks.renamed(moved)
    } }

    /**
     * Переводит защищённую заметку прежнего формата (ключ выведен на 210 000 итераций) на нынешний, пока
     * пароль в руках: её ключ ложится в конверт под паролем на [PBKDF2_ITERATIONS] ([Crypto.envelopeSalt]).
     * Ключ остаётся тем же, поэтому тело, вложения и история не перешифровываются, вход по отпечатку
     * работает как работал, а история заметки на другом телефоне после синхронизации открывается прежним
     * ключом. Меняется одна строка — прерванный перевод ничего не портит и просто повторится при
     * следующем открытии паролем.
     */
    suspend fun upgradeSalt(note: Note, password: String, key: SecretKey): Unit = inVm {
        if (!note.encrypted || !Crypto.isOldSalt(note.salt)) return@inVm
        val salt = withContext(Dispatchers.Default) { Crypto.envelopeSalt(password, key) }
        // Пока выводился ключ, заметку могли изменить в другом окне — переводим то, что лежит сейчас.
        // Мимо [put]: соль с другой он счёл бы устаревшей записью, а здесь она меняется намеренно.
        db.change(note.id) { if (it.salt == note.salt) it.copy(salt = salt) else it }
        // Прежняя соль на 210 000 итераций осталась бы в контейнере — и перебор снова стоил бы 210 000.
        checkpoint(getApplication())
    }

    /**
     * Догоняет защищённую заметку, открытую ключом [key]. Прежние выпуски оставляли в её истории
     * версии открытым текстом, открытыми — файлы, убранные до защиты, а файлы старых версий не
     * записывали вовсе; откат к такой версии приносил открытый файл и в саму заметку. Зовётся до
     * того, как заметку откроет редактор: он получит уже переложенные имена. Повторный вызов
     * ничего не переписывает.
     */
    suspend fun seal(noteId: String, key: SecretKey): Unit = inVm { mediaLock.withLock {
        // Не отменяется: уйти с экрана посреди — значит бросить готовые копии, так и не записав их в
        // базу, и при следующем открытии копировать всё заново.
        withContext(NonCancellable + Dispatchers.Default) {
        // Обычно догонять нечего — и расшифровывать всю историю при каждом открытии незачем.
        if (!needsSeal(noteId)) return@withContext
        // Защиту сняли или сменили, пока заметка лежала в стопке экранов: этим ключом её историю закрывать нельзя.
        val stored = db.note(noteId)?.takeIf { it.encrypted } ?: return@withContext
        val current = blocksOf(stored.body, key) ?: return@withContext
        val history = db.history(noteId).map { it to blocksOf(it.body, key) }
        val names = current.map { it.file } + stored.bgPhoto +
            history.flatMap { (revision, old) -> filesOf(revision, old) }
        // `.enc` уже под этим ключом: перешифровывать большие файлы при каждом открытии незачем.
        // Файл больше предела закрыть нечем, и остальные из-за него открытыми не остаются.
        val open = names.filterNot { it.endsWith(".enc") || (session.attachmentLength(it) ?: 0) > sealedLimit() }
        val moved = mutableMapOf<String, String>()
        moveOrUndo(open, key, key, moved)
        val rewritten = history.mapNotNull { (revision, old) -> rewrite(revision, old, key, key, moved) }
        val note = if (moved.isEmpty()) null else {
            val list = current.renamed(moved)
            val bgPhoto = moved[stored.bgPhoto] ?: stored.bgPhoto
            stored.copy(
                body = if (list == current) stored.body else Crypto.encrypt(key, list.encode().toByteArray()).b64(),
                bgPhoto = bgPhoto,
                media = mediaOf(list, bgPhoto),
            ).takeUnless { it == stored }
        }
        if (note != null || rewritten.isNotEmpty()) {
            val kept = db.withTransaction {
                // Защиту сменили, пока перекладывали файлы (синхронизация): история уже под другим ключом.
                if (db.note(noteId)?.stale(stored) != false) return@withTransaction false
                // Правленную тем временем в другом окне не трогаем: её файлы закроет следующее открытие.
                if (note != null) db.change(noteId) { now -> note.takeIf { now == stored } }
                rewritten.forEach { db.revisions().update(it) }
                true
            }
            if (!kept) return@withContext session.deleteAttachments(moved.values)
            // Открытые тела прежних версий, только что закрытые ключом, должны уйти из контейнера.
            checkpoint(getApplication())
        }
        dropFiles(getApplication(), moved.keys + deadFiles(history), own = true)
        }
    } }

    /**
     * Есть ли что догонять у заметки: открытый файл у неё самой или в истории, открытое тело версии
     * или версия, чьи файлы неизвестны. Без расшифровки: только имена и первый знак тел.
     */
    private suspend fun needsSeal(noteId: String): Boolean {
        val note = db.note(noteId) ?: return false
        val heads = db.revisions().heads(noteId)
        return heads.any { it.media == null || it.head == "[" } ||
            namesOf(heads.map { it.media } + note.media + note.bgPhoto, session.attachmentNames()).any { !it.endsWith(".enc") }
    }

    /**
     * Блоки тела [body], открытого ключом [key]. Открытый текст узнаётся по `[` — так начинается JSON блоков, а в base64
     * этого знака нет. null — не открыть ничем: ключ другой. Нехватка памяти — не этот ответ, а исключение, как у
     * [Crypto.decrypt]: иначе смена защиты оставила бы версию под прежним ключом и стёрла её файлы.
     */
    private fun blocksOf(body: String, key: SecretKey?): List<Block>? = try {
        (if (body.startsWith("[")) body else key?.let { Crypto.decrypt(it, body.unb64()) }?.decodeToString())
            ?.let { json.decodeFromString<List<Block>>(it) }
    } catch (_: Exception) {
        null
    }

    /** Файлы открытой версии: вложения блоков и то, что записано у неё в `media` (там и снимок фона). */
    private fun filesOf(revision: Revision, blocks: List<Block>?): List<String> =
        if (blocks == null) emptyList() else blocks.map { it.file } + namesOf(listOf(revision.media), session.attachmentNames())

    /** Файлы версий, которые не открыть ничем: показать их уже нельзя, держать незачем. */
    private fun deadFiles(history: List<Pair<Revision, List<Block>?>>): List<String> =
        history.filter { it.second == null }.mapNotNull { it.first.media }

    /**
     * [moveFiles], а при сбое (кончилось место) — стирает уже написанные копии: до базы дело не
     * дошло, заметка цела под прежним ключом, и новые файлы не нужны никому.
     */
    private suspend fun moveOrUndo(names: List<String>, from: SecretKey?, to: SecretKey?, into: MutableMap<String, String>) {
        try {
            withContext(Dispatchers.IO) { moveFiles(names, from, to, into) }
        } catch (e: Throwable) {
            withContext(NonCancellable + Dispatchers.IO) { runCatching { session.deleteAttachments(into.values) } }
            into.clear()
            throw e
        }
    }

    /** Перекладывает каждый файл из [names] под ключ [to] и записывает в [into]: старое имя → новое. */
    private suspend fun moveFiles(
        names: List<String>,
        from: SecretKey?,
        to: SecretKey?,
        into: MutableMap<String, String> = mutableMapOf(),
    ): Map<String, String> {
        names.filter { it.isNotBlank() }.distinct().forEach { name ->
            // Замок ждёт отменённую перекладку ([Vault.attach]), а сеанс при этом ещё открыт: копии, которые
            // всё равно сотрёт [moveOrUndo], его не держат. Без отмены ([seal]) — доходит до конца.
            currentCoroutineContext().ensureActive()
            moveFile(name, from, to)?.let { into[name] = it }
        }
        return into
    }

    /**
     * Файл под ключом [to] (null — открытым): новое имя, или null, если перекладывать нечего (он
     * уже такой), не из чего (файла нет) или нечем (он под чужим ключом). Больше памяти телефона — [TooBigToSeal].
     */
    private fun moveFile(name: String, from: SecretKey?, to: SecretKey?): String? {
        val sealed = name.endsWith(".enc")
        if (if (to == null) !sealed else sealed && from == to) return null
        // Не поместился в память — отказ, а не «перекладывать не из чего»: файл остался бы под ключом, которого у
        // заметки уже нет, или открытым в защищённой.
        val bytes = sealing(if (sealed) 0 else session.attachmentLength(name) ?: 0) { mediaBytes(name, from) } ?: return null
        return saveMedia(getApplication(), bytes, name.removeSuffix(".enc").substringAfterLast('.', "bin"), to)
    }

    /**
     * Версия под ключом [to] с новыми именами файлов; null — менять в ней нечего. Версия, которую не
     * открыть ([blocks] null), остаётся как есть, но перестаёт держать файлы; открытым текстом
     * рядом с защищённой заметкой она всё равно не останется — такое тело просто закрывается ключом.
     */
    private fun rewrite(
        revision: Revision,
        blocks: List<Block>?,
        from: SecretKey?,
        to: SecretKey?,
        moved: Map<String, String>,
    ): Revision? {
        val plain = revision.body.startsWith("[")
        if (blocks == null) {
            val body = if (plain && to != null) Crypto.encrypt(to, revision.body.toByteArray()).b64() else revision.body
            return if (body == revision.body && revision.media == "") null else revision.copy(body = body, media = "")
        }
        val list = blocks.renamed(moved)
        val media = filesOf(revision, blocks).filter { it.isNotBlank() }.distinct()
            .joinToString(" ") { moved[it] ?: it }
        // Тело не переписываем, если оно уже в нужном виде: при каждом открытии заметки иначе
        // перешифровывалась бы вся история.
        val same = list == blocks && if (to == null) plain else !plain && from == to
        val body = if (same) revision.body else list.encode().let { text ->
            to?.let { Crypto.encrypt(it, text.toByteArray()).b64() } ?: text
        }
        return if (body == revision.body && media == revision.media) null else revision.copy(body = body, media = media)
    }

    /**
     * Уборка при запуске: вложения, на которые никто не ссылается ([sweepMedia]) — брошенные посреди
     * записи, убранные из заметок без версии, — и временные файлы, пережившие свой процесс.
     */
    suspend fun tidyMedia(now: Long = System.currentTimeMillis()): Unit = mediaLock.withLock {
        // Перенос 3.x кладёт версии как есть, а зашифрованная с неизвестными файлами держит в хранилище все .enc.
        db.revisions().releaseUnreadable()
        // Версии, которые перенос не дочитал (сбой посреди него), — пробуем ещё раз.
        if (db.revisions().anyUnknownPlain()) runCatching { Upgrade.readHistory(getApplication()) }
        sweepMedia(getApplication(), now)
        withContext(Dispatchers.IO) { sweepScratch(getApplication(), now) }
    }

    /**
     * В корзину, а не насовсем: и текст, и вложения остаются на месте до вычистки. Туда уходит лежащая строка, а не
     * копия на руках: та бывает старше. [typed] — набранное в редакторе: оно ложится раньше отметки обычным сохранением,
     * а прежний текст, кто бы его ни написал, остаётся версией. Защиту тем временем сменили — в корзину уйдёт как лежит, а
     * набранное — в её истории ([setAside]; [key] открывает [typed]). [seen] — как у [put].
     */
    fun delete(note: Note, typed: Note? = null, key: SecretKey? = null, seen: Seen = Seen()) = viewModelScope.launch {
        // Отметка корзины и снятие напоминаний — одно целое, без отмены: замок между ними оставил бы
        // будильник заметке в корзине, а синхронизация напоминаний её строку уже не видит.
        withContext(NonCancellable) {
            if (typed != null && !write(typed, seen = seen)) keepAside(typed, key)
            db.change(note.id) { it.copy(deletedAt = System.currentTimeMillis()) }
            // Сработавшее напоминание заметки в корзине уже не ждёт человека наверху списка.
            db.alerts().drop(note.id)
            Widget.refresh(getApplication())
            // Будильник, уведомление и геозону — она заводится без срока годности, и снимать её надо руками:
            // иначе система до конца установки следит за местом ради заметки, которой уже нет. Очередь
            // напоминаний — это Keystore и перезапись файла, не для главного потока.
            withContext(Dispatchers.IO) { Remind.cancelNotes(getApplication(), listOf(note.id)) }
        }
    }

    /**
     * Пустышка от случайного «+»: ничего, кроме неё самой, нет — стираем без следа. Есть что вернуть — в корзину. А
     * заметку, в которую успело написать другое окно ([seen] — как у [put]), не трогаем вовсе: уход из пустого окна —
     * отказ от пустышки, а не от чужого текста.
     */
    fun discard(note: Note, seen: Seen) = viewModelScope.launch {
        val erased = erase(listOf(note.id)) { stored ->
            seen.knows(stored) && db.history(note.id).isEmpty() && listOf(note, stored).all {
                it.media.isBlank() && it.tag.isBlank() && it.prevId.isBlank() && it.nextId.isBlank() &&
                    it.remindAt == 0L && it.placeRadius <= 0f
            }
        }
        if (!erased && db.note(note.id)?.let(seen::knows) == true) delete(note, typed = note, seen = seen).join()
    }

    fun restore(note: Note) = viewModelScope.launch {
        // Дальше — уже живая заметка: с отметкой корзины Remind.set и Place.set напоминание не ставят, а снимают.
        val restored = db.change(note.id) { it.copy(deletedAt = 0) }?.after ?: return@launch
        Widget.refresh(getApplication())
        withContext(Dispatchers.IO) { rearm(restored) }
    }

    /** Снятые при удалении напоминание и геозону возвращаем вместе с заметкой. */
    private suspend fun rearm(restored: Note) {
        if (restored.remindAt > System.currentTimeMillis()) Remind.set(getApplication(), restored)
        if (restored.placeRadius > 0f) Place.set(getApplication(), restored)
    }

    /** Стирает ту заметку, что показана в корзине: другое окно могло её вернуть, а то и выбросить снова — уже с новым текстом. */
    fun purge(note: Note) = viewModelScope.launch { erase(listOf(note.id)) { it.deletedAt == note.deletedAt } }

    /** Очищает корзину целиком. */
    fun emptyTrash() = viewModelScope.launch { erase(dao.trashedIds()) { it.deletedAt > 0 } }

    /**
     * Насовсем: заметки, их история, ключи и файлы, на которые больше никто не ссылается. Одной транзакцией:
     * версии стёртой заметки, пережившие её, держали бы её файлы вечно. [still] смотрит на лежащую строку в той же
     * транзакции: та ли это ещё заметка, которую решили стереть. false — не стёрто ничего.
     */
    private suspend fun erase(candidates: List<String>, still: suspend (Note) -> Boolean): Boolean = mediaLock.withLock {
        var ids = emptyList<String>()
        var damaged = false
        // Стирание и снятие напоминаний — одно целое, без отмены: замок между ними оставил бы будильник
        // стёртой заметке, и он сработал бы из очереди с её заголовком.
        val files = withContext(NonCancellable) {
            db.withTransaction {
                ids = candidates.filter { id -> db.note(id)?.let { still(it) } == true }
                damaged = forgetDamaged(ids)
                ids.flatMap { id ->
                    // Файлы истории — тоже файлы заметки: картинку, убранную когда-то, держит только версия.
                    val own = listOfNotNull(dao.filesOf(id)) + db.revisions().mediaOf(id).filterNotNull()
                    dao.drop(id)
                    db.revisions().forget(id)
                    db.alerts().drop(id)
                    own
                }
            }.also {
                if (ids.isEmpty()) return@also
                Widget.refresh(getApplication())
                // Одним проходом очереди и не на главном потоке: по отдельности это было бы по две записи
                // очереди под ключом Keystore на каждую заметку.
                withContext(Dispatchers.IO) { Remind.cancelNotes(getApplication(), ids) }
            }
        }
        if (ids.isEmpty()) return@withLock false
        // Дальше — по возможности ([bestEffort]): полное хранилище не должно ронять приложение как раз тогда,
        // когда человек освобождает место. Копия синхронизации «обе версии» делит вложения с оригиналом,
        // заметка из шаблона — с шаблоном, поэтому стираются только файлы, на которые больше никто не ссылается.
        bestEffort { dropErased(files, damaged) }
        // Стёртые записи должны уйти из контейнера, а не ждать следующего коммита.
        bestEffort { checkpoint(getApplication()) }
        true
    }

    /** Перед синхронизацией: [shown] увидит другой телефон, чья опись — [theirs] ([Db.publish]). */
    suspend fun publish(shown: List<Note>, theirs: List<SyncEntry> = emptyList()): List<Note> =
        inVm { db.publish(shown, theirs).onEach(::redated).map { it.after } }

    /**
     * Записывает план синхронизации и перечитывает записанное: сверка хэшей — последнее слово,
     * после неё видно, что в хранилище лежит ровно то, что приехало. В [skipped] — id присланных заметок,
     * которые план записал бы, а приёмка не взяла: отчёт должен считать их оставшимися как есть.
     */
    suspend fun applySync(plan: ApplyPlan, received: SyncPackage, skipped: MutableCollection<String>? = null): Boolean = inVm {
        // Присланные файлы ложатся раньше заметок: пока те не записаны, файлы держим сами — уборка или
        // импорт в другом окне иначе сочли бы их брошенными.
        val owner = Any()
        LiveMedia.hold(owner, received.files.keys)
        try {
            applyHeld(plan, received, owner, skipped)
        } finally {
            LiveMedia.release(owner)
        }
    }

    private suspend fun applyHeld(
        plan: ApplyPlan,
        received: SyncPackage,
        owner: Any,
        skipped: MutableCollection<String>?,
    ): Boolean = runCatching {
        val damaged = session.unreadableRecords
        val seen = plan.replaced.associateBy { it.id }
        val writes = mutableListOf<Note>()
        val left = skipped ?: HashSet()
        // Наши версии, которые лягут отдельными заметками ([ApplyPlan.aside]), — и чьи они.
        val versionOf = plan.aside.entries.associate { (id, own) -> own to id } - (plan.added + plan.updated).map { it.id }.toSet()
        // Файлы, которые после записи, возможно, никто не держит: присланные для непринятых заметок и
        // файлы версий, которые сменили защиту и уже не открываются.
        val dropped = received.files.keys.toMutableList()
        // Файлы наших версий, которые присланная закрыла паролем или открыла: они уходят наверняка ([Vault.free]).
        val replaced = mutableListOf<String>()
        // Отдельные заметки наших версий, которые ждали в корзине: текст снова нужен, и они возвращаются.
        val revived = mutableListOf<Note>()
        // Наши версии, которым своя строка из [ApplyPlan.copies] уже не нужна: их текст лёг иначе.
        val settled = HashSet<String>()
        // Геозоны, которые присланная версия сняла (сменилась защита): система иначе стерегла бы место до
        // конца установки.
        val unwatch = mutableListOf<String>()
        // Заметки, которые присланная версия защитила: их прежние уведомления называют их в шторке.
        val quiet = mutableListOf<String>()
        // Заметки, которые присланная версия переименовала: подписи их напоминаний — с новым заголовком.
        val renamed = mutableListOf<Note>()
        // Запись идёт целиком или не идёт вовсе. Экран синхронизации живёт областью композиции:
        // уйти с него посреди слияния — значит оборвать цикл на середине и оставить половину
        // заметок присланными, половину своими, и ни строчки об этом в отчёте.
        withContext(NonCancellable) {
            // Вложения ложатся в хранилище раньше заметок: заметка не должна ни секунды ссылаться
            // в пустоту.
            withContext(Dispatchers.IO) {
                // Имя вложения приезжает из чужого пакета: сверка пакета уже отбросила пути в нём.
                // Имя вложения однозначно задаёт его байты, поэтому то, что уже лежит, не
                // переписываем: чужой пакет не должен подменять наши файлы, а разошлось — сверка
                // ниже это заметит. Кроме потерявшего здесь свои блоки: заменять нечего, присланное его возвращает.
                received.files.forEach { (name, bytes) ->
                    if (!validMediaName(name) || session.attachmentReads(name)) return@forEach
                    session.putAttachment(name, bytes.size.toLong(), bytes.inputStream())
                    savedHere[name] = System.currentTimeMillis()
                }
            }
            db.withTransaction {
                plan.writes.forEach { note ->
                    if (note.id in settled) return@forEach
                    val old = db.note(note.id)
                    // Решение принималось по нашей версии, какой её видел план. Строки, которой он не видел (она в
                    // корзине), и строки, которую с тех пор правили в другом окне, не касаемся: присланная версия
                    // остаётся непринятой, как когда наша свежее. Не прочитавшаяся при открытии запись тоже есть:
                    // поверх неё [Persist] ничего не запишет, и «принятая» заметка исчезла бы с замком. Нашей версии
                    // отдельной заметкой это касается так же: не легла бы она — не ложится и присланная, и наоборот.
                    val own = plan.aside[note.id]
                    if (old != seen[note.id] || versionOf[note.id] in left ||
                        listOfNotNull(note.id, own).any { Records.note(it) in damaged }
                    ) {
                        left += note.id
                        return@forEach
                    }
                    writes += note
                    when {
                        old == null -> Unit
                        // История — под тем же ключом: она уходит со своей версией, та — в [ApplyPlan.copies].
                        own != null -> {
                            val there = db.note(own)
                            // У отдельной уже другой пароль — или станет другим этой же синхронизацией: в её истории эту
                            // версию не открыло бы ничто. Ещё одна заметка.
                            val soon = plan.updated.firstOrNull { it.id == own } ?: there
                            val apart = if (soon?.stale(old) == true) old.asOwnNote { it }.copy(id = UUID.randomUUID().toString()) else null
                            db.revisions().move(note.id, apart?.id ?: own)
                            db.markDirty(listOf(Db.MOVED to note.id))
                            if (apart != null) {
                                db.write(apart.id, Seen()) { apart }
                                writes += apart
                            } else if (there != null) {
                                // Отдельную правили: здешний текст — версией.
                                if (there.body != old.body) db.keep(old.revision().copy(noteId = own))
                                dropped += db.trimHistory(own)
                                // Она в корзине (плану её не видно): текст, живой до этой минуты, через месяц стёрся бы.
                                if (there.deletedAt != 0L) db.change(own) { it.copy(deletedAt = 0) }?.let { revived += it.after }
                            }
                            if (there != null && own in versionOf) settled += own
                        }
                        old.salt == note.salt || old.encrypted && note.encrypted -> {
                            // Наша версия уходит в историю, как при любой правке: присланная могла её
                            // затереть, а откатиться к ней должно быть можно — вместе с её файлами. Тот же текст
                            // (на том телефоне её лишь закрепили) версии не стоит.
                            if (old.keptUnder(note, seen = null, revision = true)) {
                                db.keep(old.revision())
                                dropped += db.trimHistory(old.id)
                            }
                            // Соль сменилась, а защита осталась: пароль сменили — или заметку всего лишь
                            // перевели на новый формат, и в конверте тот же ключ ([Crypto.envelopeSalt]).
                            // Различить это может только ключ. Поэтому версии не хороним, а помечаем их файлы
                            // неизвестными: при первом открытии [seal] вернёт файлы живым и отпустит мёртвые,
                            // а до тех пор их `.enc` не тронет никто.
                            if (old.salt != note.salt) db.revisions().forgetMedia(note.id)
                        }
                        note.encrypted -> {
                            // Защиту поставили на другом телефоне. Открытые версии без ключа не закрыть, а
                            // оставить — значит держать текст и файлы открытыми рядом с защищённой заметкой,
                            // пока её здесь не откроют (а могут не открыть никогда): их убираем. Кроме правки,
                            // которой там не видели: больше её нет нигде, и до первого открытия ([seal]) она ждёт в истории.
                            val unseen = note.id in plan.unseen
                            if (!unseen) replaced += listOf(old.media, old.bgPhoto)
                            db.history(note.id).filter { it.body.startsWith("[") }.forEach {
                                replaced += it.media.orEmpty()
                                db.revisions().drop(it.id)
                            }
                            forgetDamaged(listOf(note.id))
                            if (unseen) db.keep(old.revision())
                        }
                        else -> {
                            // Защиту сняли на другом телефоне: версии под прежним ключом здесь не откроет уже
                            // ничто (соли больше нет), их файлы не нужны.
                            replaced += listOf(old.media, old.bgPhoto)
                            db.history(note.id).filter { !it.body.startsWith("[") && it.media != "" }.forEach {
                                replaced += it.media.orEmpty()
                                db.revisions().update(it.copy(media = ""))
                            }
                        }
                    }
                    if (old != null && old.placeRadius > 0f && note.placeRadius == 0f) unwatch += note.id
                    if (note.encrypted && old?.encrypted == false) quiet += note.id
                    if (old != null && old.title != note.title && !note.encrypted) renamed += note
                    db.write(note.id, Seen(old?.updatedAt), foreign = true) { note.copy(remindAt = remindAtOver(old, note.remindAt)) }
                }
                db.relink(writes)
            }
            // Геозоны и очередь — вместе с записью, тоже без отмены: замок посреди оставил бы геозону и её
            // запись в очереди, а синхронизация напоминаний у заметки без места их уже не видит. У защищённой
            // заголовок уходит и из очереди: при закрытом хранилище карточка иначе назвала бы её.
            withContext(Dispatchers.IO) {
                unwatch.forEach { Place.cancel(getApplication(), it) }
                quiet.forEach {
                    Remind.dismiss(getApplication(), it)
                    Remind.retitle(getApplication(), it)
                }
                renamed.forEach { Remind.rename(getApplication(), session, it) }
                revived.forEach { rearm(it) }
            }
        }
        // Прежний открытый текст заметки, которую защитили на другом телефоне, не должен дожидаться
        // следующего коммита в памяти.
        checkpoint(getApplication())
        val verified = verifyWritten(writes, writes.map { db.note(it.id) }) &&
            withContext(Dispatchers.IO) {
                verifyFiles(received.payload.files) { name -> session.openAttachment(name)?.use { it.readBytes() } }
            }
        LiveMedia.release(owner)
        withContext(NonCancellable) {
            mediaLock.withLock {
                dropFiles(getApplication(), dropped)
                dropFiles(getApplication(), replaced, own = true)
            }
        }
        // Присланная версия могла защитить заметку: окно на рабочем столе не должно
        // показывать её прежний заголовок.
        Widget.refresh(getApplication())
        verified
    // Полный диск или нечитаемое имя в пакете — это «не сошлось», а не повод уронить
    // приложение посреди синхронизации: экран уже умеет показать неудачу.
    }.getOrDefault(false)

    fun togglePin(note: Note) = mark(note) { it.copy(pinned = !note.pinned) }

    /** Заметка ушла в корзину: редактор, в котором она открыта, закрывается. */
    fun trashed(noteId: String): Flow<Boolean> = dao.trashed(noteId).map { it > 0 }
}
