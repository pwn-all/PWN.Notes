package com.pwnall.note

import android.content.Context
import android.os.storage.StorageManager
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.room.InvalidationTracker
import androidx.room.withTransaction
import com.pwnall.note.ui.savedHere
import com.pwnall.note.vault.Container
import com.pwnall.note.vault.LowerRef
import com.pwnall.note.vault.PlainSecret
import com.pwnall.note.vault.QuickAccess
import com.pwnall.note.vault.SlotPayload
import com.pwnall.note.vault.Slots
import com.pwnall.note.vault.Space
import com.pwnall.note.vault.VaultCrypto
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet

/** Хранилище закрыто: ключей нет, базы нет. Фоновые компоненты ловят это и молчат. */
class LockedException : IllegalStateException("хранилище закрыто")

/** Новый пароль уже открывает какое-то пространство: выбрать другой. */
class PasswordInUseException : IllegalStateException("пароль уже используется")

/** Введённый пароль не открывает ни одного пространства. */
class WrongPasswordException : IllegalStateException("неверный пароль")

/** Быстрый вход не открыть ничем: область не привязана или ключа Keystore больше нет. Остаётся пароль. */
class QuickAccessUnavailableException : IllegalStateException("быстрый вход недоступен")

/**
 * Вход опоздал: пока он ждал очереди, сеанс открыло другое окно ([Vault.unlock] с `onlyIfLocked`). Тот
 * сеанс не закрыт, а пароль не проверялся — ни удачи, ни промаха.
 */
class VaultAlreadyOpenException : IllegalStateException("хранилище уже открыто")

/**
 * Типы и имена записей хранилища. Тип и имя лежат в индексе под ключом карты, содержимое —
 * под ключом данных. Имя — с префиксом по типу: так одно пространство имён на всё.
 */
object Records {
    const val NOTE = 1
    const val REVISIONS = 2
    const val FOLDER = 3
    const val ATTACHMENT = 4
    const val PREFS = 5

    fun note(id: String) = "n:$id"
    fun revisions(noteId: String) = "r:$noteId"

    /** Все места истории заметки: своя запись и запасные рядом — `r+:`, `r++:` и дальше. */
    fun histories(noteId: String): Sequence<String> = generateSequence(revisions(noteId)) { "r+" + it.drop(1) }

    /**
     * Куда пишется история заметки: в свою запись, а не прочлась та ([unreadable]) — в запасную. Поверх непрочитанной
     * не пишут: в ней то, что ещё можно спасти. Загрузка берёт все записи истории подряд, по типу.
     */
    fun revisions(noteId: String, unreadable: Set<String>): String = histories(noteId).first { it !in unreadable }

    /** Чья это история; null — запись не об истории. */
    fun historyOf(record: String): String? = record.takeIf { it.startsWith("r") }?.substringAfter(':')

    fun folder(id: String) = "f:$id"
    fun attachment(name: String) = "a:$name"
    const val PREFS_ID = "prefs"

    fun isAttachment(id: String) = id.startsWith("a:")
    fun attachmentName(id: String) = id.removePrefix("a:")
}

/**
 * Заметка в хранилище: сама строка, её исходящие связи, то, что в [Note] помечено `@Transient`
 * ради выгрузки и синхронизации, а здесь, под ключом пространства, должно остаться, и флажок
 * сработавшего напоминания ([Alert]; [alertAt] 0 — флажка нет).
 */
@Serializable
class NoteRecord(
    val note: Note,
    val links: List<String> = emptyList(),
    val bioWrapped: String = "",
    val alertAt: Long = 0,
    val alertPlace: Boolean = false,
)

/**
 * Открытое пространство: контейнер, ключи, база в памяти и запись изменений обратно. Одно на
 * процесс; [lock] закрывает всё и обнуляет ключи. Экраны живут, пока [flow] не null.
 */
class Vault private constructor(
    internal val context: Context,
    val container: Container,
    private var payload: SlotPayload,
    val space: Space,
    val db: Db,
    unreadable: Set<String>,
    prefsLoaded: Map<String, String>,
) {
    private val unread: MutableSet<String> = ConcurrentHashMap.newKeySet<String>().also { it += unreadable }

    /** Записи, не прочитанные при открытии. Стёртая с тех пор или записанная заново уходит и отсюда ([Persist]). */
    val unreadableRecords: Set<String> get() = unread

    /** Вложения, которых до этого сеанса не было: ни одна из непрочитанных при открытии записей на них не ссылается. */
    private val added: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Есть записи, которых уже не прочесть: заметки не загрузились или скраб при открытии нашёл пропавшее вложение. */
    val damaged: Boolean = unreadableRecords.isNotEmpty() || space.openingScrub.lostRecords.isNotEmpty()

    /** Каждое открытие получает новый ключ композиции, даже для того же пространства. */
    val id: String = java.util.UUID.randomUUID().toString()

    val level: Int get() = payload.level

    val slot: Int get() = payload.slot

    private val spaceId = payload.spaceId.copyOf()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Настройки этого пространства: запись PREFS, а не общий notes.xml. */
    val prefs = SpacePrefs(prefsLoaded)

    val persist = Persist(db, space, scope, prefs, unread)

    /** Работа клиентов сеанса ([attach]); после начала [stop] новая отменяется сразу. */
    private val clients = mutableSetOf<Job>()
    private var closing = false

    /** Окно уже решило запереть: ответы, пришедшие вместе с возвращением, — файл для выгрузки — опоздали ([writeDocument]). */
    @Volatile var leaving = false

    /** Записи мимо клиентов, вошедшие в ворота ([enter]) и ещё не вышедшие; после закрытия ворот новых нет. */
    private val writers = MutableStateFlow(0)
    private var writable = true

    /**
     * Последнее сохранение открытых редакторов — всех окон: [stop] зовёт их на главном потоке, пока ворота записей
     * ещё открыты. Окно, которое замок закрывает со стороны, само узнало бы о нём уже после ворот.
     */
    val editors = CopyOnWriteArraySet<() -> Unit>()

    /**
     * Текст вложений, только что прочитанный поиском ([NotesVm.fillTranscripts]): имя файла → текст. Редакторам всех окон:
     * иначе следующее сохранение открытого редактора легло бы поверх без этого текста.
     */
    val readTexts = MutableSharedFlow<Map<String, String>>()

    /**
     * Дату заметки сдвинуло закрепление или чтение вложений ([Db.change]). Редакторам всех окон: дату, которой они не
     * видели, следующее сохранение сочло бы чужой правкой — лишней версией, а смену пароля — отказом.
     * С запасом: закрепление экрана не ждёт — замок ждёт его самого.
     */
    val redated = MutableSharedFlow<Redated>(extraBufferCapacity = 64)

    /** Напоминания, пока сеанс открыт ([Remind.watch]): [stop] останавливает их до последнего flush. */
    private var watcher: Job? = null

    /**
     * Привязывает работу клиента — вьюмодели окна, ввоза — к сеансу: замок отменяет её и дожидается,
     * прежде чем записать последнее и закрыть базу. Защищённая от отмены запись, начатая до замка, доходит
     * до контейнера; прочая работа останавливается в ближайшей точке приостановки, и в закрытую базу не
     * пишет никто. Пока клиентов ждут, сеанс ещё опубликован: [current], база и токены напоминаний живы и
     * для их уборки. Сеанс уже закрывается — работа отменяется сразу.
     *
     * Работа клиента не должна ждать [lock], [unlock], [create] и прочих смен сеанса: замок держит
     * их мьютекс, пока ждёт клиентов, и они ждали бы друг друга вечно.
     */
    fun attach(job: Job) {
        val late = synchronized(clients) {
            if (!closing) clients += job
            closing
        }
        if (late) job.cancel() else job.invokeOnCompletion { synchronized(clients) { clients -= job } }
    }

    /**
     * Ворота записи мимо [attach] — [NotesVm.save]: она начинается и в уже отменённой вьюмодели, и замок
     * иначе о ней не знал бы. Ворота закрываются, когда клиенты уже остановлены ([stop]): вошедшую раньше
     * запись замок дожидается до последнего flush; позже — false, писать некуда: последнее вот-вот
     * запишется, база закроется. На каждый true — ровно один [leave].
     */
    fun enter(): Boolean = synchronized(clients) {
        if (writable) writers.value++
        writable
    }

    fun leave() {
        synchronized(clients) { writers.value-- }
    }

    /** Payload для быстрого входа: ровно то, что открывает пароль. Копия — вызывающий её стирает. */
    fun payloadCopy(): SlotPayload = payload.copy()

    private fun flag(key: String, default: Boolean): Boolean = prefs[key]?.toBooleanStrictOrNull() ?: default

    /** Что пространство разрешает снаружи (RFC 8.5, 8.8); у секретных по умолчанию — ничего. */
    val backgroundReminders: Boolean get() = flag("background_reminders", level == 0)

    val reminderTitle: Boolean get() = flag("reminder_title", level == 0)

    val widgetAllowed: Boolean get() = flag("widget", level == 0)

    /** Токен напоминания по времени: снаружи это случайная строка, здесь — ровно эта заметка. */
    fun token(noteId: String): String = Alarms.token(spaceId, "t:$noteId")

    fun placeToken(noteId: String): String = Alarms.token(spaceId, "p:$noteId")

    /** Заметка по токену будильника, геозоны или виджета; null — не из этого пространства. */
    suspend fun noteIdOf(token: String): String? =
        db.notes().allIds().firstOrNull { token(it) == token || placeToken(it) == token }

    // ------------------------------------------------------------------ вложения

    /** Потоком, блоками по 4 КиБ: файл любого размера, без копии в памяти и на диске. */
    fun putAttachment(name: String, length: Long, source: InputStream) {
        val new = !hasAttachment(name)
        space.put(Records.attachment(name), Records.ATTACHMENT, length, source)
        if (new) added += name
    }

    fun openAttachment(name: String): Space.RecordStream? = space.openRead(Records.attachment(name))

    fun attachmentLength(name: String): Long? = space.entry(Records.attachment(name))?.length

    /** Имя есть в индексе. Прочтётся ли вложение, это не обещает: блоки бывают потеряны (RFC 7.3) — [attachmentReads]. */
    fun hasAttachment(name: String): Boolean = space.entry(Records.attachment(name)) != null

    /** Вложение есть и читается до конца. Читает его целиком: зовут там, где потерянное надо заменить или не обещать. */
    fun attachmentReads(name: String): Boolean = readable(name, ::openAttachment)

    /** Среди потерь, найденных при открытии или чтением. Большие вложения скраб проверяет не за один раз, зато ответ — сразу. */
    fun attachmentKnownLost(name: String): Boolean = space.knownLost(Records.attachment(name))

    fun attachmentNames(): List<String> =
        space.entries().filter { it.type == Records.ATTACHMENT }.map { Records.attachmentName(it.id) }

    /** Имена всех вложений и их длина. */
    fun attachmentSizes(): Map<String, Long> =
        space.entries().filter { it.type == Records.ATTACHMENT }.associate { Records.attachmentName(it.id) to it.length }

    /** Какие из [names] не нужны непрочитанным записям ([spared]). Папка вложений не держит и уборке не мешает. */
    fun free(names: Collection<String>, own: Boolean = false): List<String> =
        spared(names, own, added, unreadableRecords.filterNot { it.startsWith(Records.folder("")) }) { id ->
            space.remains(id)?.decodeToString().orEmpty()
        }

    fun deleteAttachments(names: Collection<String>) {
        val changes = names.distinct().filter { hasAttachment(it) }.map { Space.Change.Del(Records.attachment(it)) }
        if (changes.isNotEmpty()) space.commit(changes)
        added -= names.toSet()
        names.forEach(savedHere::remove)
    }

    fun usage(): Space.Usage = space.usage()

    /**
     * Первая половина закрытия, пока сеанс ещё опубликован: клиенты ([attach]) — вьюмодели всех окон, ввоз —
     * и напоминания отменены и дождались, затем закрыты ворота записей ([enter]) и дописано вошедшее.
     * Записи ложатся до последнего flush, а после закрытия базы не случается ни одной; защищённое от отмены
     * (save, синхронизация) доходит до конца, прочее останавливается в ближайшей точке приостановки.
     * Отметка напоминания «показано» после последнего flush пропала бы. Пока ждут, [current], база и
     * токены живы: без них уборка клиентов молча ничего не делала бы, а запись падала бы [LockedException].
     */
    private suspend fun stop() {
        withContext(Dispatchers.Main) { editors.forEach { runCatching(it) } }
        val running = synchronized(clients) {
            closing = true
            clients.toList()
        } + listOfNotNull(watcher)
        running.forEach { it.cancel() }
        running.joinAll()
        synchronized(clients) { writable = false }
        writers.first { it <= 0 }
    }

    /**
     * Вторая половина, уже снятая с публикации ([stop] — до неё): последнее — в контейнер, ключи — в ноль. Возвращает,
     * почему пространство не стёрлось до конца ([destroy]).
     */
    private suspend fun close(destroy: Boolean = false): Throwable? {
        var undestroyed: Throwable? = null
        try {
            runCatching { Remind.suspend(context, this) }
            // Удачная последняя запись снимает и прежнюю ошибку: экран входа не пугает тем, что уже
            // записано, и не выдаёт сбой другого сеанса. Стёртому пространству доносить нечего.
            failure.value = if (destroy || persist.stop()) null else persist.error.value
            if (destroy) persist.stopQuietly()
        } catch (e: Exception) {
            failure.value = e
        } finally {
            scope.cancel()
            runCatching { db.close() }
            if (destroy) undestroyed = runCatching { space.destroy() }.exceptionOrNull() else space.close()
            runCatching { container.close() }
            payload.wipe()
            spaceId.fill(0)
            runCatching { Widget.refresh(context) }
        }
        return undestroyed
    }

    companion object {
        private val state = MutableStateFlow<Vault?>(null)
        private val lifecycle = Mutex()
        private val failure = MutableStateFlow<Throwable?>(null)
        private val undeleted = MutableStateFlow(false)

        /** Очередь напоминаний уже заведена в системе этим процессом ([open]). Только под [lifecycle]. */
        private var restored = false

        /** Ошибка последнего сохранения остаётся видимой и после закрытия базы — до закрытия без неё. */
        val lastFailure: StateFlow<Throwable?> get() = failure

        /**
         * Пространство стёрлось не до конца, и его пароль, может быть, ещё открывает его: экран входа говорит об этом до
         * следующего открытого сеанса. Только в памяти, как и [plainEnded].
         */
        val deleteFailed: StateFlow<Boolean> get() = undeleted

        val flow: StateFlow<Vault?> get() = state

        val current: Vault? get() = state.value

        /**
         * Обычный режим кончился, а человек об этом не знает: его пространство удалили, и других могло не остаться, или
         * смена пароля оборвалась на полпути. Экран входа объясняет, откуда взялся пароль. Только в памяти — на диске
         * это был бы след удалённого.
         */
        @Volatile var plainEnded = false
            private set

        fun db(): Db = current?.db ?: throw LockedException()

        fun dbOrNull(): Db? = current?.db

        fun file(context: Context): File = File(context.filesDir, "vault")

        /** Прежняя база есть, а перенос не доведён до конца: контейнер, если он есть, — недоделанный. */
        fun needsMigration(context: Context): Boolean =
            context.getDatabasePath("notes.db").exists() && Prefs(context).dataVersion < DATA_VERSION

        fun exists(context: Context): Boolean = file(context).exists() && !needsMigration(context)

        /**
         * Новый контейнер и первое пространство под [secret]. Файл с таким именем уже есть — ошибка. [window] — как
         * у [unlock].
         */
        suspend fun create(context: Context, secret: CharArray, blocks: Int, window: Lifecycle? = null): Vault = exclusive {
            require(Strength.acceptable(String(secret))) { "секрет короче восьми знаков" }
            check(!needsMigration(context)) { "сначала нужен перенос прежней базы" }
            closeCurrent()
            val file = file(context)
            // Под рабочим именем хранилище появляется только целым: оборванное создание вело бы на экран входа, а
            // открыть там нечего. Своё недоделанное под черновым именем стирать можно.
            check(!file.exists()) { "хранилище уже есть" }
            val build = File(context.filesDir, "vault.creating")
            build.delete()
            val container = try {
                Container.create(build, blocks)
            } catch (e: Throwable) {
                build.delete()
                throw e
            }
            var createdPayload: SlotPayload? = null
            var createdSpace: Space? = null
            try {
                val slot = Slots.pickFree(emptySet()) ?: error("нет свободной ячейки")
                val payload = SlotPayload(
                    slot = slot,
                    level = 0,
                    rootArea = VaultCrypto.randomInt(Container.ROOT_AREAS),
                    replicas = 1,
                    seq = 0,
                    spaceId = VaultCrypto.random(16),
                    kData = VaultCrypto.random(VaultCrypto.KEY),
                    kMap = VaultCrypto.random(VaultCrypto.KEY),
                    lower = emptyList(),
                )
                createdPayload = payload
                val space = Space.create(container, payload)
                createdSpace = space
                val kpw = Slots.deriveKey(container, secret)
                try {
                    Slots.write(container, slot, kpw, payload)
                } finally {
                    kpw.fill(0)
                }
                if (!build.renameTo(file)) throw IOException("хранилище не переименовалось")
                Migration.syncDir(context.filesDir)
                open(context, container, payload, space)
            } catch (e: Throwable) {
                createdSpace?.close()
                createdPayload?.wipe()
                container.close()
                build.delete()
                file.delete()
                throw e
            }.also { closeIfLeft(context, window) }
        }

        /**
         * Новое, более секретное пространство из открытого сеанса (RFC 6.7). [others] — пароли других
         * пространств, чьи блоки новое должно знать, чтобы не портить их. Пароль, открывающий уже
         * существующую ячейку, — [PasswordInUseException]; чужой пароль, не открывающий ничего, —
         * [WrongPasswordException]. Новый проверяется последним: пока [others] неверны, о нём не сказано ничего.
         */
        suspend fun createSpace(context: Context, secret: CharArray, others: List<CharArray>): Unit = exclusive {
            val session = current ?: throw LockedException()
            require(Strength.acceptable(String(secret))) { "секрет короче восьми знаков" }
            val container = session.container
            val known = mutableListOf<SlotPayload>()
            val kpw = Slots.deriveKey(container, secret)
            try {
                for (other in others) {
                    val otherKpw = Slots.deriveKey(container, other)
                    val found = try { Slots.unlock(container, otherKpw) } finally { otherKpw.fill(0) }
                    known += found?.second ?: throw WrongPasswordException()
                }
                val all = listOf(session.payload) + known
                // Карты: своя, введённых и всех их нижних — без повторов, по ячейке. Удалённые нижние не в счёт: их
                // ссылки занимали бы ячейки, и «больше не завести» приходило бы раньше времени.
                val lower = LinkedHashMap<Int, LowerRef>()
                all.forEach { p -> lower[p.slot] = LowerRef(p.slot, p.rootArea, p.kMap.copyOf()) }
                all.flatMap { it.lower }.filter { Space.exists(container, it) }.forEach { l ->
                    lower.putIfAbsent(l.slot, LowerRef(l.slot, l.rootArea, l.kMap.copyOf()))
                }
                check(lower.size < Container.SLOTS) { "больше пространств не завести" }
                Slots.unlock(container, kpw)?.let {
                    it.second.wipe()
                    throw PasswordInUseException()
                }
                val slot = Slots.pickFree(lower.keys) ?: error("нет свободной ячейки")
                val busyAreas = lower.values.map { it.rootArea }.toSet()
                val freeAreas = (0 until Container.ROOT_AREAS).filter { it !in busyAreas }
                val payload = SlotPayload(
                    slot = slot,
                    level = SlotPayload.levelAbove(all),
                    rootArea = freeAreas[VaultCrypto.randomInt(freeAreas.size)],
                    replicas = 2,
                    seq = 0,
                    spaceId = VaultCrypto.random(16),
                    kData = VaultCrypto.random(VaultCrypto.KEY),
                    kMap = VaultCrypto.random(VaultCrypto.KEY),
                    lower = lower.values.toList(),
                )
                try {
                    Space.create(container, payload).close()
                    Slots.replace(container, slot, kpw, payload)
                } finally {
                    payload.wipe()
                }
            } finally {
                kpw.fill(0)
                known.forEach { it.wipe() }
            }
        }

        /** Открывает ли [secret] какое-нибудь пространство этого хранилища: проверка поля в окне [createSpace]. */
        suspend fun opensSpace(secret: CharArray): Boolean = exclusive {
            val session = current ?: throw LockedException()
            val kpw = Slots.deriveKey(session.container, secret)
            try {
                Slots.unlock(session.container, kpw)?.second?.let { it.wipe(); true } ?: false
            } finally {
                kpw.fill(0)
            }
        }

        /**
         * Смена пароля открытого пространства (RFC 6.6). [current] должен открывать именно это
         * пространство, иначе [WrongPasswordException]; новый не должен открывать никакое —
         * [PasswordInUseException]. [window] — как у [unlock]: до первого пароля замка при уходе нет, и ушедших, пока
         * выводились ключи, запирать некому.
         */
        suspend fun changePassword(
            context: Context,
            current: CharArray,
            new: CharArray,
            window: Lifecycle? = null,
        ): Unit = exclusive {
            val session = this.current ?: throw LockedException()
            require(Strength.acceptable(String(new))) { "секрет короче восьми знаков" }
            val container = session.container
            val kpw = Slots.deriveKey(container, current)
            val found = try { Slots.unlock(container, kpw) } finally { kpw.fill(0) }
            if (found == null || found.first != session.slot) {
                found?.second?.wipe()
                throw WrongPasswordException()
            }
            // Основа — свежее поколение из самой ячейки, а не payload сеанса: после быстрого входа у того seq
            // дня, когда вход включали. Сменили пароль с тех пор — его seq + 1 пришёлся бы на живое поколение,
            // и оборванная запись не оставила бы ни одного читаемого.
            val fresh = found.second
            val newKpw = Slots.deriveKey(container, new)
            try {
                Slots.unlock(container, newKpw)?.let {
                    it.second.wipe()
                    throw PasswordInUseException()
                }
                val old = session.payload
                session.payload = Slots.changePassword(container, session.slot, fresh, newKpw)
                old.wipe()
                if (session.level == 0) endPlain(context)
            } finally {
                newKpw.fill(0)
                fresh.wipe()
            }
            closeIfLeft(context, window)
        }

        /**
         * Обычный режим кончился: первому пространству задали пароль или его стёрли, и запечатанный секрет не открывает
         * ничего. Уходит тем же действием, что сделало его негодным, а не у вызвавшего: тот мог уйти раньше, и секрет
         * каждый запуск выдавал бы себя за сбой Keystore, а смену пароля — за неверный пароль.
         */
        private fun endPlain(context: Context) {
            val prefs = Prefs(context)
            if (prefs.plainSecret == null) return
            forgetPlain(prefs)
            // С паролем хранилище снова запирается, когда приложение уходит в фон.
            prefs.appLock = true
        }

        /**
         * Запечатанный секрет уходит вместе с ключом. Сначала запись: пока она есть, замок при уходе по умолчанию
         * выключен ([Prefs.appLock]). Забывают секрет только здесь — и всякий раз, когда хранилище не его.
         */
        fun forgetPlain(prefs: Prefs) {
            prefs.plainSecret = null
            PlainSecret.drop()
        }

        /**
         * Секрет прочитан, а не открывает ничего: стирание пространства или смена пароля оборвались раньше [endPlain].
         * След удалённого уходит сразу, не дожидаясь пароля: оставшиеся пространства его не сняли бы.
         */
        fun dropStalePlain(context: Context) {
            plainEnded = true
            forgetPlain(Prefs(context))
        }

        /**
         * Стирает открытое пространство (RFC 6.8): ячейка, блоки, корень — случайные байты; сеанс закрыт. Оборвалось
         * до ячейки ([Space.destroy]) — пространство цело и удаляется снова, после — его пароль не открывает ничего.
         */
        suspend fun deleteSpace(context: Context): Unit = exclusive {
            val session = state.value ?: throw LockedException()
            // Сначала клиенты: посреди уборки они завели бы будильник или карточку снова, и те пережили бы пространство.
            session.stop()
            // До снятия с публикации: экран входа появляется сразу за ним.
            if (session.level == 0) plainEnded = Prefs(context).plainSecret != null
            // И флаг: иначе экран тут же попросил бы отпечаток к пространству, которое стирается.
            val quick = Prefs(context).quickAccess
            Prefs(context).quickAccess = false
            state.value = null
            // Быстрый вход тоже открывает пространство — снимаем раньше ячейки. Привязан ли он к этому, без отпечатка
            // не узнать: снимаем в любом случае, в оставшемся включат заново. Не снялся — пространство не трогаем.
            val unbound = runCatching { QuickAccess.disable(session.container) }
            // Напоминания — пока база открыта и токены ещё вычисляются. Оставшемуся пространству они нужны.
            if (unbound.isSuccess) runCatching { Remind.forget(context, session) }
            val failed = session.close(destroy = unbound.isSuccess)
            try {
                unbound.getOrThrow()
                if (failed != null) throw failed
            } catch (e: Throwable) {
                // Сеанса уже нет, на экране — вход, как после удачного удаления: сказать о сбое может только он.
                undeleted.value = true
                plainEnded = false
                // Отпечаток ещё открывает пространство, но сам экран входа его не просит: сначала — сообщение о сбое.
                if (quick && unbound.isFailure) Prefs(context).quickAccess = true
                throw e
            }
            if (session.level == 0) endPlain(context)
        }

        /**
         * Место под рост файла [disk] ([Space.diskRoom]): система освобождает что может (кэши других приложений) и
         * говорит, сколько можно занять. Общее для сеанса и переноса.
         */
        internal fun diskRoom(context: Context, disk: File): (Long) -> Long {
            val storage = context.getSystemService(StorageManager::class.java)
            return { wanted ->
                runCatching {
                    val uuid = storage.getUuidForPath(disk)
                    val room = storage.getAllocatableBytes(uuid)
                    storage.allocateBytes(uuid, minOf(wanted, room))
                    room
                }.getOrDefault(0L)
            }
        }

        /**
         * Удваивает контейнер заранее (RFC 7.5). Кончится место — запись и так растит его сама ([Space.diskRoom]).
         * Телефон не отдаёт удвоения с тем же запасом — [Space.NoSpaceException], файл не тронут.
         */
        suspend fun grow(context: Context): Unit = exclusive {
            val session = current ?: throw LockedException()
            session.space.grow()
        }

        /**
         * Null — не тот секрет. Повреждённый контейнер — [IOException]. [onlyIfLocked] — вход с экрана входа:
         * сеанс, который другое окно открыло, пока этот вход ждал мьютекса, не закрывается —
         * [VaultAlreadyOpenException] раньше вывода ключа. [window] — окно, для которого открывают: ушли из него, пока
         * выводился ключ, — открытое тут же запирается ([closeIfLeft]). [auto] — вход сам, без человека: после
         * несостоявшегося удаления — [IOException], иначе о нём ([deleteFailed]) никто не узнал бы.
         */
        suspend fun unlock(
            context: Context,
            secret: CharArray,
            onlyIfLocked: Boolean = false,
            window: Lifecycle? = null,
            auto: Boolean = false,
        ): Vault? = exclusive {
            // Внутри мьютекса: между проверкой снаружи и closeCurrent сеанс успел бы открыться, а удаление — не выйти.
            if (onlyIfLocked && state.value != null) throw VaultAlreadyOpenException()
            if (auto && undeleted.value) throw IOException("пространство не удалено")
            closeCurrent()
            val container = Container.open(file(context)) ?: throw IOException("не контейнер")
            try {
                val kpw = Slots.deriveKey(container, secret)
                val found = try { Slots.unlock(container, kpw) } finally { kpw.fill(0) }
                if (found == null) {
                    container.close()
                    return@exclusive null
                }
                openFound(context, container, found.second).also {
                    // Первое пространство открыл пароль, а не код — значит, запечатанный секрет устарел: смена пароля
                    // когда-то оборвалась между ячейкой и настройками.
                    if (it.level == 0 && !PlainSecret.isCode(secret)) endPlain(context)
                    closeIfLeft(context, window)
                }
            } catch (e: Throwable) {
                container.close()
                throw e
            }
        }

        /**
         * Быстрый вход: биометрия отпирает ключ Keystore, тот — область с payload пространства.
         * Запрос показывается до мьютекса сеансов: пока человек смотрит на него, замок и смена
         * сеанса в другом окне никого не ждут. Null — запрос отменили или, пока он шёл, сеанс открыло
         * другое окно: тот не закрывается, как и у [unlock] с `onlyIfLocked`. Область не привязана или
         * ключа Keystore больше нет (новый отпечаток) — [QuickAccessUnavailableException], и флаг
         * [Prefs.quickAccess] снят: экран входа больше не предлагает отпечаток сам. Файл не
         * открылся, это не контейнер или пространство повреждено — [IOException]; Keystore не ответил —
         * его исключение, а флаг остаётся.
         */
        suspend fun unlockQuick(context: Context, activity: FragmentActivity): Vault? {
            var opened: Container? = null
            var payload: SlotPayload? = null
            var transferred = false
            try {
                // Запоминается внутри, как и ключи ниже: отмена на возврате из withContext выбросила бы
                // открытый файл, не закрыв его.
                withContext(Dispatchers.IO) { opened = Container.open(file(context)) }
                val container = opened ?: throw IOException("не контейнер")
                val cipher = withContext(Dispatchers.IO) { QuickAccess.decryptCipher(container) ?: unavailable(context) }
                val authed = bioCipher(activity, context.getString(R.string.locked_title), cipher) ?: return null
                // Запоминается внутри: отмена на возврате из withContext выбросила бы ключи, не стерев их.
                val found = withContext(Dispatchers.IO) {
                    (QuickAccess.unwrap(container, authed) ?: unavailable(context)).also { payload = it }
                }
                return exclusive {
                    // Сеанс, открытый за время запроса другим окном, не закрываем: зовут только с экрана входа.
                    if (state.value != null) return@exclusive null
                    // Дальше контейнер и ключи — у openFound: при сбое он стирает и закрывает их сам.
                    transferred = true
                    openFound(context, container, found).also { closeIfLeft(context, activity.lifecycle) }
                }
            } finally {
                // В том числе отмена в ожидании мьютекса и чужой сеанс: до openFound дело не дошло.
                if (!transferred) {
                    payload?.wipe()
                    opened?.close()
                }
            }
        }

        /**
         * Ушли, пока хранилище открывалось: событие ухода застало его ещё закрытым, и с замком при уходе оно осталось
         * бы открытым без присмотра. Здесь, а не у вызвавшего: его корутина уходит вместе с окном, а открытие — нет.
         */
        private suspend fun closeIfLeft(context: Context, window: Lifecycle?) {
            if (window == null || !Prefs(context).appLock) return
            // На главном потоке: уход, случившийся позже этой проверки, видит сеанс уже открытым.
            if (withContext(Dispatchers.Main) { !window.currentState.isAtLeast(Lifecycle.State.STARTED) }) closeCurrent()
        }

        /** Быстрый вход не открыть: флаг снимается, чтобы экран входа не предлагал отпечаток впустую. */
        private fun unavailable(context: Context): Nothing {
            Prefs(context).quickAccess = false
            throw QuickAccessUnavailableException()
        }

        /**
         * Привязывает открытое пространство к биометрии. Запрос — тоже до мьютекса, как у
         * [unlockQuick]; сеанс, который за это время закрыли или сменили, не привязывается. false —
         * отменили, Keystore не отвечает или сеанс уже другой.
         */
        suspend fun enableQuick(context: Context, activity: FragmentActivity): Boolean {
            val session = current ?: return false
            val cipher = withContext(Dispatchers.IO) { QuickAccess.encryptCipher() } ?: return false
            val authed = bioCipher(activity, context.getString(R.string.confirm_identity), cipher) ?: return false
            return exclusive {
                if (current !== session) return@exclusive false
                val payload = session.payloadCopy()
                try {
                    QuickAccess.wrap(session.container, authed, payload).also { if (it) Prefs(context).quickAccess = true }
                } finally {
                    payload.wipe()
                }
            }
        }

        /**
         * Отключает быстрый вход без пароля, в том числе при закрытом сеансе. Отключать нечего — файла
         * нет или это не контейнер, — флаг снимается всё равно: иначе экран входа на каждом запуске
         * предлагал бы отпечаток впустую. Область не стёрлась — флаг остаётся, отключение повторяют.
         */
        suspend fun disableQuick(context: Context): Unit = exclusive {
            val own = current?.container
            val container = own ?: file(context).takeIf { it.exists() }?.let { Container.open(it) }
            if (container == null) {
                Prefs(context).quickAccess = false
                return@exclusive
            }
            try {
                QuickAccess.disable(container)
                Prefs(context).quickAccess = false
            } finally {
                if (own == null) container.close()
            }
        }

        private suspend fun openFound(context: Context, container: Container, payload: SlotPayload): Vault = try {
            val space = Space.open(container, payload, diskRoom = diskRoom(context, file(context))) ?: throw IOException("хранилище повреждено")
            // Смена пароля, оборванная раньше [endPlain], замка при уходе не включила, а секрет экран входа уже забыл.
            val lock = plainEnded && payload.level == 0
            open(context, container, payload, space).also { if (lock) Prefs(context).appLock = true }
        } catch (e: Throwable) {
            payload.wipe()
            container.close()
            throw e
        }

        private suspend fun open(context: Context, container: Container, payload: SlotPayload, space: Space): Vault {
            // Резерв кончился — растёт сам, пока есть место на телефоне (RFC 7.5). allocateBytes чистит
            // под рост кэши других приложений: иначе запись упёрлась бы в ENOSPC при «свободном» месте.
            space.diskRoom = diskRoom(context, file(context))
            val db = Db.inMemory(context)
            try {
                val (unreadable, prefs) = load(space, db)
                val app = context.applicationContext
                plainEnded = false
                undeleted.value = false
                return Vault(app, container, payload, space, db, unreadable, prefs).also {
                    it.persist.start()
                    state.value = it
                    runCatching { Alarms.ensure(app) }
                    runCatching { Remind.sync(app, it) }
                    runCatching { Remind.noticed(app, it) }
                    // Будильники и геозоны всех пространств, которые не завёл [Remind.Boot]: телефон после
                    // перезагрузки был заперт или приложение останавливали принудительно. Очередь читается только
                    // при разблокированном, а вход — как раз он. Раз на процесс; не прочлась — попробует следующий.
                    if (!restored) restored = runCatching { Remind.restoreAll(app) }.getOrDefault(false)
                    it.watcher = it.scope.launch { Remind.watch(app, it) }
                    runCatching { Widget.refresh(app) }
                }
            } catch (e: Throwable) {
                db.close()
                space.close()
                container.close()
                payload.wipe()
                throw e
            }
        }

        /** Все записи пространства — в базу в памяти. Повреждённая запись пропускается, остальные живут. */
        private suspend fun load(space: Space, db: Db): Pair<Set<String>, Map<String, String>> = db.withTransaction {
            val unreadable = linkedSetOf<String>()
            var prefs: Map<String, String> = emptyMap()
            val versions = HashSet<Long>()
            for (entry in space.entries()) {
                if (entry.type !in LOADED) continue
                val bytes = try { space.get(entry.id) } catch (_: Space.LostRecordException) {
                    unreadable += entry.id
                    continue
                } ?: continue
                try {
                    val text = bytes.decodeToString()
                    when (entry.type) {
                        Records.NOTE -> {
                            val record = json.decodeFromString<NoteRecord>(text)
                            db.notes().put(record.note.copy(bioWrapped = record.bioWrapped).readable())
                            if (record.links.isNotEmpty()) db.links().put(record.links.map { NoteLink(record.note.id, it) })
                            if (record.alertAt > 0) db.alerts().put(Alert(record.note.id, record.alertAt, record.alertPlace))
                        }
                        // Номер версии из непрочитанной когда-то записи мог достаться другой: повтор не вправе запереть хранилище.
                        Records.REVISIONS -> json.decodeFromString<List<Revision>>(text)
                            .forEach { versions += db.revisions().put(it.copy(id = if (it.id in versions) 0 else it.id, media = it.media?.let(::readableFiles))) }
                        Records.FOLDER -> db.folders().put(json.decodeFromString<Folder>(text).readable())
                        Records.PREFS -> prefs = json.decodeFromString<Map<String, String>>(text)
                    }
                } catch (_: SerializationException) {
                    unreadable += entry.id
                } finally {
                    bytes.fill(0)
                }
            }
            if (Records.PREFS_ID in unreadable) prefs = SpacePrefs.STRICT
            db.clearDirty()
            // Стирание заметки оборвалось раньше, чем ушла её непрочитанная история: самой заметки нет, беречь нечего.
            val orphans = unreadable.filter { record -> Records.historyOf(record)?.let { space.entry(Records.note(it)) == null } == true }
            if (orphans.isNotEmpty() && runCatching { space.commit(orphans.map { Space.Change.Del(it) }) }.isSuccess) unreadable -= orphans.toSet()
            unreadable.toSet() to prefs
        }

        private val LOADED = setOf(Records.NOTE, Records.REVISIONS, Records.FOLDER, Records.PREFS)

        /**
         * Закрывает сеанс: останавливает и дожидается клиентов ([attach]) — вьюмоделей всех окон — и
         * начатых записей ([enter]), пока сеанс ещё опубликован; затем снимает его с публикации,
         * записывает недописанное, обнуляет ключи, закрывает базу и файл.
         */
        suspend fun lock(expected: Vault? = null) = exclusive {
            if (expected == null || current === expected) closeCurrent()
        }

        private suspend fun closeCurrent() {
            val open = state.value ?: return
            // С публикации — только после клиентов: их защищённая от отмены работа и уборка видят сеанс живым.
            open.stop()
            state.value = null
            open.close()
        }

        private suspend fun <T> exclusive(block: suspend () -> T): T = lifecycle.withLock {
            withContext(NonCancellable + Dispatchers.IO) { block() }
        }
    }
}

/**
 * Настройки пространства: запись PREFS под его ключами. В памяти — карта строк; каждое изменение
 * уходит в хранилище вместе с заметками ([Persist.flush]): его сбой виден и повторяется, как у них. Настройка, изменённая в одном
 * пространстве, из другого не видна — иначе она была бы необъяснимым изменением (RFC 8.6).
 */
class SpacePrefs internal constructor(initial: Map<String, String>) {
    private val state = MutableStateFlow(initial)
    @Volatile private var dirty = false

    /** Будит запись ([Persist]). */
    internal var onChange: () -> Unit = {}

    val flow: StateFlow<Map<String, String>> get() = state

    operator fun get(key: String): String? = state.value[key]

    operator fun set(key: String, value: String?) {
        state.update { if (value == null) it - key else it + (key to value) }
        dirty = true
        onChange()
    }

    /** Несохранённое — для коммита; null — писать нечего. Не записалось — [restore]. */
    internal fun take(): Space.Change? {
        if (!dirty) return null
        dirty = false
        return Space.Change.Put(Records.PREFS_ID, Records.PREFS, json.encodeToString(state.value).toByteArray())
    }

    internal fun restore() {
        dirty = true
    }

    companion object {
        /**
         * Настройки, которые не прочлись: что человек запретил, неизвестно, а умолчания первого пространства разрешают.
         * Поэтому запрещено всё, что выносит заметки за пределы приложения. Первая же правка ложится вместе с этим
         * поверх повреждённой записи: беречь в ней нечего, а настройка, которая не пережила бы замок, — обман.
         */
        internal val STRICT = mapOf(
            "background_reminders" to "false", "reminder_title" to "false", "widget" to "false", "hide_recents" to "true",
        )
    }
}

/**
 * Запись изменений базы в памяти обратно в хранилище. Что изменилось, говорят временные триггеры
 * SQLite ([Db.DIRTY_SQL]): любой путь записи — редактор, ввоз, синхронизация, тесты — попадает в
 * `_dirty`, и переписывать каждый из них не нужно. Наблюдатель Room будит запись, пакет
 * изменений уходит одним коммитом с задержкой [DELAY_MS]. Новое уведомление не отменяет
 * уже начатую запись; непрерывный ввод тоже не откладывает коммит бесконечно.
 *
 * shortcut: до коммита изменения живут только в памяти — до 0,3 с плюс сама запись. Уход в фон,
 * закрытие сеанса, ввоз и синхронизация зовут [flush] сами.
 */
class Persist(
    private val db: Db,
    private val space: Space,
    private val scope: CoroutineScope,
    private val prefs: SpacePrefs,
    /**
     * Записи, не прочитанные при открытии ([Vault.unreadableRecords]): их не переписываем — в них то, что ещё можно
     * спасти, — пока человек не стёр их сам. Настройки — переписываем ([SpacePrefs.STRICT]). Ушедшая уходит и отсюда.
     */
    private val unreadable: MutableSet<String>,
) {
    /** Последняя ошибка записи: экран предупреждает, что изменения не дошли до диска. */
    val error = MutableStateFlow<Throwable?>(null)

    private val mutex = Mutex()
    private val requests = Channel<Unit>(Channel.CONFLATED)
    private var worker: Job? = null

    private val observer = object : InvalidationTracker.Observer(arrayOf("notes", "revisions", "folders", "links", "alerts")) {
        override fun onInvalidated(tables: Set<String>) { requests.trySend(Unit) }
    }

    fun start() {
        check(worker == null)
        db.invalidationTracker.addObserver(observer)
        prefs.onChange = { requests.trySend(Unit) }
        worker = scope.launch {
            for (request in requests) {
                delay(DELAY_MS)
                flush()
            }
        }
    }

    suspend fun stop(): Boolean {
        db.invalidationTracker.removeObserver(observer)
        requests.close()
        worker?.cancelAndJoin()
        return flush()
    }

    /** Остановка без записи: пространство стирается, доносить до него уже нечего. */
    suspend fun stopQuietly() {
        db.invalidationTracker.removeObserver(observer)
        requests.close()
        worker?.cancelAndJoin()
    }

    /**
     * Пишет всё помеченное. false — не записалось; пометки возвращены, ошибка в [error]. Правка, которой не хватило
     * места, стёртых заметок и историй не держит: они уходят отдельно и сами его освобождают.
     */
    suspend fun flush(): Boolean = mutex.withLock {
        // Отмена экрана/наблюдателя между очисткой _dirty и коммитом не должна терять изменения.
        withContext(NonCancellable + Dispatchers.IO) {
            write() || (error.value is Space.NoSpaceException && write(erased = true) && write())
        }
    }

    /**
     * Один коммит, а восстановленную копию, которая целиком в память не помещается, — несколькими, не больше [PORTION]
     * сверх последней заметки. Не собралась история (больше памяти) — ложатся её заметка (кроме [WHOLE]) и все остальные,
     * а она остаётся помеченной.
     * [erased] — только то, что осталось в хранилище от стёртых заметок и историй; false — и если их нет.
     */
    private suspend fun write(erased: Boolean = false): Boolean {
        val heavy = HashMap<String, OutOfMemoryError>()
        while (true) {
            val more = portion(erased, heavy) ?: return false
            if (more) continue
            error.value = heavy.values.firstOrNull()
            return heavy.isEmpty()
        }
    }

    /** true — осталось ещё, null — не записалось. */
    private suspend fun portion(erased: Boolean, heavy: MutableMap<String, OutOfMemoryError>): Boolean? {
        var marks = emptyList<Pair<String, String>>()
        var settings: Space.Change? = null
        var more = false
        try {
            val changes = db.withTransaction {
                val dirty = db.dirty()
                val moved = dirty.filter { it.first == Db.MOVED }.map { it.second }.toSet()
                val cleared = dirty.filter { it.first == Db.HISTORY_CLEARED && db.history(it.second).isEmpty() }.map { it.second }.toSet()
                val wanted = if (erased) dirty.filter { (table, id) ->
                    table != "folders" && id !in moved && (db.note(id) == null || table != "notes" && id in cleared)
                } else dirty
                val changes = mutableListOf<Space.Change>()
                val taken = mutableListOf<Pair<String, String>>()
                var room = PORTION
                // Заметка — вместе со своей историей. Унесённые ([Db.MOVED]) — после всех и разом: раньше отдельных нельзя.
                for ((id, own) in wanted.groupBy { it.second }.toList().sortedBy { (id, _) -> id in moved }) {
                    if (id in heavy || id in moved && heavy.isNotEmpty()) continue
                    if (room <= 0 && id !in moved) {
                        more = true
                        break
                    }
                    val made = try {
                        changesOf(id, own.map { it.first }).also { taken += own }
                    } catch (e: OutOfMemoryError) {
                        heavy[id] = e
                        // Новый текст ложится и без истории — кроме стёртой, унесённой и переложенной под другой ключ.
                        val row = own.filter { it.first == "notes" && id !in moved && own.none { (mark) -> mark in WHOLE } }
                        runCatching { changesOf(id, row.map { it.first }) }.onSuccess { taken += row }.getOrDefault(emptyList())
                    }
                    changes += made
                    room -= made.sumOf { (it as? Space.Change.Put)?.length ?: 0 }
                }
                marks = taken
                if (marks.isNotEmpty()) {
                    db.clearDirty()
                    db.markDirty(dirty - marks.toSet())
                }
                changes
            }
            if (erased && changes.isEmpty()) return null
            settings = if (erased || more) null else prefs.take()
            val all = changes + listOfNotNull(settings)
            if (all.isNotEmpty()) space.commit(all)
            all.forEach { unreadable -= if (it is Space.Change.Put) it.id else (it as Space.Change.Del).id }
            return more
        } catch (e: Throwable) {
            // Throwable: и после Error пометки должны вернуться, иначе правки молча не дойдут до диска никогда.
            if (settings != null) prefs.restore()
            runCatching { db.withTransaction { db.markDirty(marks) } }
            error.value = e
            return null
        }
    }

    /**
     * Какие из вложений [names], уже не нужных базе, не нужны и тому, что лежит на диске вместо несохранённых правок:
     * без такого файла прежняя заметка, вернувшаяся после замка, осталась бы с дырой. Сбой был не из-за места —
     * хранилище, может быть, и не прочесть: тогда ни одного.
     */
    suspend fun unstored(names: List<String>): List<String> = mutex.withLock {
        if (error.value.let { it != null && it !is Space.NoSpaceException }) return@withLock emptyList()
        withContext(Dispatchers.IO) {
            db.dirty().filter { it.first != "folders" }.map { it.second }.distinct().asSequence()
                .flatMap { id -> sequenceOf(Records.note(id)) + Records.histories(id).takeWhile { space.entry(it) != null } }
                .plus(Records.PREFS_ID)
                .fold(names) { rest, record ->
                    val text = if (rest.isEmpty()) "" else space.remains(record)?.decodeToString().orEmpty()
                    rest.filterNot { text.mentions(it) }
                }
        }
    }

    /** Всё, что помечено у [id]: сама строка и история — её под той же пометкой [Db.HISTORY_GONE] стирают. */
    private suspend fun changesOf(id: String, tables: List<String>): List<Space.Change> {
        val gone = Db.HISTORY_GONE in tables
        return tables.mapNotNull { changeFor(it, id) } + if (gone || "revisions" in tables) historyOf(id, gone) else emptyList()
    }

    private suspend fun changeFor(table: String, id: String): Space.Change? {
        val record = when (table) {
            "notes" -> Records.note(id)
            "folders" -> Records.folder(id)
            // История — отдельно, [historyOf].
            else -> return null
        }
        // Запись не прочлась: записать поверх то, что есть теперь, — стереть прежнее насовсем.
        return if (record in unreadable) null else changeOf(table, id)
    }

    private suspend fun changeOf(table: String, id: String): Space.Change? = when (table) {
        "notes" -> db.note(id)?.let { note ->
            val alert = db.alerts().of(id)
            val record = NoteRecord(note, db.links().from(id), note.bioWrapped, alert?.at ?: 0, alert?.place ?: false)
            Space.Change.Put(Records.note(id), Records.NOTE, json.encodeToString(record).toByteArray())
        } ?: Space.Change.Del(Records.note(id))
        "folders" -> db.folders().byId(id)?.let {
            Space.Change.Put(Records.folder(id), Records.FOLDER, json.encodeToString(it).toByteArray())
        } ?: Space.Change.Del(Records.folder(id))
        else -> null
    }

    /**
     * История заметки — одной записью ([Records.revisions]); прочие прочитанные влиты в базу и уходят. [gone] —
     * непрочитанная больше не нужна: заметку или её историю стёрли, заметку закрыли паролем.
     */
    private suspend fun historyOf(id: String, gone: Boolean): List<Space.Change> {
        val kept = if (gone) emptySet() else unreadable
        val record = Records.revisions(id, kept)
        val history = db.history(id)
        val own = if (history.isEmpty()) Space.Change.Del(record)
            else Space.Change.Put(record, Records.REVISIONS, json.encodeToString(history).toByteArray())
        return Records.histories(id).takeWhile { space.entry(it) != null }.filter { it != record && it !in kept }
            .mapTo(mutableListOf(own)) { Space.Change.Del(it) }
    }

    companion object {
        const val DELAY_MS = 300L

        /** С этими пометками заметка без своей истории не ложится. */
        private val WHOLE = setOf(Db.HISTORY_GONE, Db.REKEYED)

        /** Сколько байт записей собирается в памяти на один коммит. */
        private val PORTION = Runtime.getRuntime().maxMemory() / 16
    }
}

/**
 * Какие из вложений [names] точно не нужны непрочитанным записям [damaged]. Что нужно такой заметке, истории или
 * настройкам, неизвестно: наверняка не их — только [added], положенное уже после открытия. [own] — файлы, которые
 * держала сама стёртая или закрытая паролем заметка: такие уходят и прежние, а остаются, только если их имя ещё видно
 * в уцелевших кусках ([left]) — заметка из шаблона и копия синхронизации делят вложения.
 */
internal fun spared(names: Collection<String>, own: Boolean, added: Set<String>, damaged: List<String>, left: (String) -> String): List<String> =
    damaged.fold(names.toList()) { rest, id ->
        val old = rest.filter { it !in added }
        // Кусок истории бывает в десятки мегабайт: читается по одному и только когда есть что искать.
        val text = if (own && old.isNotEmpty()) left(id) else ""
        rest - old.filter { !own || text.mentions(it) }.toSet()
    }
