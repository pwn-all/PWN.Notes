package com.pwnall.note

import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.location.LocationManager
import android.os.StatFs
import android.security.keystore.KeyPermanentlyInvalidatedException
import androidx.annotation.VisibleForTesting
import androidx.core.content.edit
import androidx.core.content.getSystemService
import androidx.lifecycle.Lifecycle
import com.pwnall.note.vault.Container
import com.pwnall.note.vault.LowerRef
import com.pwnall.note.vault.SlotPayload
import com.pwnall.note.vault.Slots
import com.pwnall.note.vault.Space
import com.pwnall.note.vault.VaultCrypto
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.security.InvalidAlgorithmParameterException
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.BadPaddingException
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Перенос прежней `notes.db` и папки вложений в зашифрованное хранилище (RFC 9). Обычные заметки —
 * в первое пространство; скрытые (и, по выбору, защищённые) — во второе, более секретное, если для
 * него придумали пароль. Три шага: построить, сверить, стереть.
 *
 * Между сверкой и стиранием — точка невозврата: отметка `data_version` ([Prefs.dataVersion]). Сбой или
 * смерть процесса до неё — безопасный откат: контейнер удаляется и перенос идёт с начала, исходник не
 * тронут. После неё данные — уже контейнер, и никакой сбой его не удаляет, а оборванное стирание
 * доделывает следующий запуск ([resumeWipe]). Курсора нет нарочно: повтор проще и надёжнее
 * возобновления, а на телефоне перенос идёт секунды.
 *
 * Прежняя база читается голым SQLite: схема бывает любой версии, и недостающие колонки — просто
 * значения по умолчанию, а длинные поля читаются кусками, как это делала [Db.note].
 */
object Migration {
    /**
     * [duress] — в 3.x был ПИН принуждения: он прятал и скрытые, и защищённые заметки, поэтому по умолчанию обе идут
     * во второе пространство.
     */
    class Legacy(val notes: Int, val hidden: Int, val offerSecond: Boolean, val bytes: Long, val duress: Boolean = false)

    sealed interface State {
        data object Idle : State
        data class Running(val done: Int, val total: Int) : State
        data class Failed(val reason: Int, val cause: Throwable? = null) : State
    }

    class NoSpaceException : IOException("не хватает места для переноса")

    /**
     * Координаты места у защищённой заметки 3.x не распечатались (ключ телефона `notes_place` пропал или Keystore
     * отказал). Молча их не снимаем: перенос откатывается, и человек выбирает — повторить или перенести без них.
     */
    class PlaceUnreadableException(cause: Throwable? = null) : IOException("координаты не распечатались", cause)
    private class VerifyException : IOException("перенос не сошёлся")

    private val mutable = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = mutable
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Что лежит в прежней базе: сколько заметок, сколько скрытых, предлагать ли второе пространство. */
    suspend fun inspect(context: Context): Legacy = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val file = app.getDatabasePath("notes.db")
        val media = File(app.filesDir, "media")
        val bytes = file.length() + media.listFiles().orEmpty().sumOf { it.length() }
        val sp = app.getSharedPreferences("notes", Context.MODE_PRIVATE)
        runCatching {
            openLegacy(file).use { db ->
                val legacy = LegacyDb(db)
                val hidden = if ("hidden" in legacy.columns("notes")) legacy.count("SELECT COUNT(*) FROM notes WHERE hidden = 1") else 0
                val duress = sp.contains("duress_pin")
                Legacy(legacy.count("SELECT COUNT(*) FROM notes"), hidden, hidden > 0 || duress || sp.contains("reveal"), bytes, duress)
            }
            // Не прочлось — не «скрытых нет»: второе пространство предлагается и включено, скрытое не уедет в обычное молча.
        }.getOrElse { Legacy(0, 0, offerSecond = true, bytes = bytes, duress = true) }
    }

    /**
     * Прежняя база — с обработчиком порчи, который ничего не делает. Обработчик по умолчанию на порче (и на
     * файле, который вовсе не база) удаляет её вместе с журналами, а это единственная копия заметок. Так порча —
     * просто исключение: осмотр покажет пустую базу, перенос откатится до отметки, а notes.db и media/ целы.
     */
    private fun openLegacy(file: File): SQLiteDatabase =
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE) { }

    /** Запускает перенос; за ходом следят через [state], а итог — открытое пространство в [Vault.flow]. [window] — как у [Vault.unlock]. */
    @Synchronized
    fun start(
        context: Context,
        secret: CharArray,
        second: CharArray?,
        encryptedToSecond: Boolean,
        blocks: Int,
        dropPlaces: Boolean = false,
        window: Lifecycle? = null,
    ) {
        if (mutable.value is State.Running) return
        mutable.value = State.Running(0, 0)
        val app = context.applicationContext
        scope.launch {
            val result = runCatching { run(app, secret, second, encryptedToSecond, blocks, dropPlaces, window) }
            secret.fill('\u0000')
            second?.fill('\u0000')
            mutable.value = result.fold(
                onSuccess = { State.Idle },
                onFailure = {
                    // Стирается только своя недоделанная копия; хранилище под рабочим именем — никогда.
                    staging(app).delete()
                    State.Failed(
                        when (it) {
                            is NoSpaceException -> R.string.migration_no_space
                            // Места на телефоне хватило, а резерв мал: блоки заняты на три четверти — нужен больший.
                            is Space.NoSpaceException -> R.string.migration_reserve_small
                            is PasswordInUseException -> R.string.password_in_use
                            is PlaceUnreadableException -> R.string.migration_places_unreadable
                            else -> R.string.migration_failed
                        },
                        it,
                    )
                },
            )
        }
    }

    private suspend fun run(
        app: Context,
        secret: CharArray,
        second: CharArray?,
        encryptedToSecond: Boolean,
        blocks: Int,
        dropPlaces: Boolean,
        window: Lifecycle?,
    ) {
        require(Strength.acceptable(String(secret)))
        if (second != null) {
            require(Strength.acceptable(String(second)))
            // После той же нормализации, что и ключ: «é» одним знаком и «e» со штрихом дали бы обеим ячейкам один
            // ключ, и вход открывал бы только одну из них — другое пространство стало бы недостижимым.
            if (Slots.normalizeSecret(second) == Slots.normalizeSecret(secret)) throw PasswordInUseException()
        }
        val dbFile = app.getDatabasePath("notes.db")
        val mediaDir = File(app.filesDir, "media")
        // Папка есть, а список не прочёлся — это сбой, а не «вложений нет»: иначе стирание после отметки унесло бы их.
        val files = if (mediaDir.exists()) mediaDir.listFiles()?.filter { it.isFile } ?: throw IOException("media не читается") else emptyList()
        // Отметка уже стоит (экран устарел): контейнер и есть данные, начать заново — значит стереть их.
        val version = Prefs(app).dataVersion
        check(version < DATA_VERSION) { "перенос уже зафиксирован" }
        // Хранилище под рабочим именем при незафиксированном переносе — неоднозначное состояние (отметка потерялась,
        // notes.db не достёрта): в нём могут быть заметки, написанные после переноса. Не стираем — откладываем.
        val existing = Vault.file(app)
        if (existing.exists() && !existing.renameTo(File(app.filesDir, "$SET_ASIDE${System.currentTimeMillis()}"))) {
            throw IOException("хранилище не отложилось")
        }
        val build = staging(app)
        build.delete()
        // Место: контейнер целиком плюс запас на копирование — иначе остановимся посреди.
        val source = dbFile.length() + files.sumOf { it.length() }
        val needed = Container.HEADER_BYTES + blocks.toLong() * Container.BLOCK + source / 5 + (16L shl 20)
        if (StatFs(app.filesDir.path).availableBytes < needed) throw NoSpaceException()
        val sp = app.getSharedPreferences("notes", Context.MODE_PRIVATE)
        val expected = HashMap<String, ByteArray>()
        // Что записано в каждое пространство: при сверке набор записей должен совпасть один в один.
        val written = listOf(HashSet<String>(), HashSet<String>())
        var done = 0
        val total: Int
        val ids: List<String>
        openLegacy(dbFile).use { db ->
            val legacy = LegacyDb(db, dropPlaces)
            ids = legacy.ids("notes")
            total = ids.size + files.size + 1
            mutable.value = State.Running(0, total)
            val container = Container.create(build, blocks)
            try {
                val slot0 = Slots.pickFree(emptySet()) ?: error("нет ячейки")
                val area0 = VaultCrypto.randomInt(Container.ROOT_AREAS)
                val p0 = SlotPayload(slot0, 0, area0, 1, 0, VaultCrypto.random(16), VaultCrypto.random(VaultCrypto.KEY), VaultCrypto.random(VaultCrypto.KEY), emptyList())
                val s0 = Space.create(container, p0)
                // Растёт сам, как в сеансе: скрытым в размеченном контейнере достаётся четверть файла ([Reserve]), и
                // выбранного резерва может не хватить — «мало места» тогда только у самого телефона.
                val room = Vault.diskRoom(app, build)
                s0.diskRoom = room
                val kpw0 = Slots.deriveKey(container, secret)
                try { Slots.write(container, slot0, kpw0, p0) } finally { kpw0.fill(0) }
                var s1: Space? = null
                if (second != null) {
                    val slot1 = Slots.pickFree(setOf(slot0)) ?: error("нет ячейки")
                    val areas = (0 until Container.ROOT_AREAS).filter { it != area0 }
                    val p1 = SlotPayload(
                        slot1, 1, areas[VaultCrypto.randomInt(areas.size)], 2, 0, VaultCrypto.random(16),
                        VaultCrypto.random(VaultCrypto.KEY), VaultCrypto.random(VaultCrypto.KEY),
                        listOf(LowerRef(slot0, area0, p0.kMap.copyOf())),
                    )
                    s1 = Space.create(container, p1).also { it.diskRoom = room }
                    val kpw1 = Slots.deriveKey(container, second)
                    try { Slots.write(container, slot1, kpw1, p1) } finally { kpw1.fill(0) }
                    p1.wipe()
                }
                p0.wipe()
                try {
                    // ---- построить. Сначала всё обычное пространство, потом секретное: обычное о секретном не
                    // знает и затёрло бы его блоки, а секретное знает карту обычного и его не трогает (RFC 7.3).
                    val spaces = listOfNotNull(s0, s1)
                    val links = legacy.links()
                    val folders = legacy.folders()
                    // Ни одной заметки молча: не нашлась строка — перенос откатывается, исходник цел.
                    val routes = ids.map { id -> id to (legacy.route(id) ?: throw VerifyException()) }
                    val targets = routes.associate { (id, route) ->
                        id to if (s1 != null && (route.hidden || (encryptedToSecond && route.encrypted))) 1 else 0
                    }
                    val refs = Array(spaces.size) { HashSet<String>() }
                    val joined = Array(spaces.size) { StringBuilder(" ") }
                    routes.forEach { (id, route) ->
                        val target = targets.getValue(id)
                        (namesOf(route.media) + route.bgPhoto + route.revisionMedia.flatMap { namesOf(it) })
                            .filter { it.isNotBlank() }.forEach { refs[target] += it }
                        joined[target].append(route.media).append(' ').append(route.bgPhoto).append(' ')
                        route.revisionMedia.forEach { joined[target].append(it.orEmpty()).append(' ') }
                    }
                    // Ничьё вложение: на него может ссылаться версия с неизвестными вложениями (media = NULL), а чья она —
                    // по именам не узнать. Открытое — только в самое секретное пространство: сохранить, не раскрыв
                    // (оно могло быть скрытой заметки). Зашифрованное (.enc) без пароля своей заметки не читается — во
                    // все, иначе защищённая заметка обычного пространства лишилась бы его. Лишнюю копию стирает уборка
                    // вложений при первом открытии пространства, если ссылок на неё там нет ([sweepMedia]).
                    val owners = files.associate { file ->
                        file.name to spaces.indices.filter { refs[it].contains(file.name) || (' ' in file.name && " ${file.name} " in joined[it]) }
                            .ifEmpty { if (file.name.endsWith(".enc")) spaces.indices.toList() else listOf(spaces.lastIndex) }
                    }
                    for ((target, space) in spaces.withIndex()) {
                        val own = written[target]
                        foldersFor(folders, routes.associate { (id, route) -> id to route.folderId }, targets, target, spaces.lastIndex).forEach { folder ->
                            put(space, Records.folder(folder.id), Records.FOLDER, json.encodeToString(folder).toByteArray(), expected, own)
                        }
                        routes.filter { targets[it.first] == target }.forEach { (id, _) ->
                            val (note, _) = legacy.note(id) ?: throw VerifyException()
                            // Ссылка на заметку другого пространства выдала бы его (M-08): остаются только свои.
                            val ownLinks = links[id].orEmpty().filter { targets[it] == target }
                            val record = NoteRecord(note.amongOwn(targets), ownLinks, sp.getString("bio_$id", null).orEmpty())
                            put(space, Records.note(id), Records.NOTE, json.encodeToString(record).toByteArray(), expected, own)
                            val revisions = legacy.revisions(id)
                            if (revisions.isNotEmpty()) put(space, Records.revisions(id), Records.REVISIONS, json.encodeToString(revisions).toByteArray(), expected, own)
                            mutable.value = State.Running(++done, total)
                        }
                        files.forEach { file ->
                            // Без оглядки на [validMediaName]: имя настоящего файла годится в имя записи всегда, а
                            // пропущенный здесь файл стёрло бы вместе с исходником — молча.
                            val name = file.name
                            if (target !in owners.getValue(name)) return@forEach
                            file.inputStream().use { space.put(Records.attachment(name), Records.ATTACHMENT, file.length(), it) }
                            own += Records.attachment(name)
                            if (!expected.containsKey(Records.attachment(name))) {
                                file.inputStream().use { expected[Records.attachment(name)] = sha256(it) }
                                mutable.value = State.Running(++done, total)
                            }
                        }
                        if (target == 0) {
                            // Фон списка 3.x — снимком первого пространства (зашифрованным); открытый файл стирается после отметки.
                            val background = File(app.filesDir, BACKGROUND)
                            val bgPhoto = if (sp.getBoolean("bg_on", false) && sp.getBoolean("bg_photo", false) && background.isFile) {
                                val name = java.util.UUID.randomUUID().toString() + ".jpg"
                                background.inputStream().use { s0.put(Records.attachment(name), Records.ATTACHMENT, background.length(), it) }
                                own += Records.attachment(name)
                                background.inputStream().use { expected[Records.attachment(name)] = sha256(it) }
                                name
                            } else {
                                null
                            }
                            put(s0, Records.PREFS_ID, Records.PREFS, json.encodeToString(legacyPrefs(sp, bgPhoto)).toByteArray(), expected, own)
                            mutable.value = State.Running(++done, total)
                        }
                    }
                    // ---- сверить: в каждом пространстве ровно то, что в него писали, и каждая запись, прочитанная
                    // обычным путём, совпадает с исходником по SHA-256. Заметок — столько, сколько их в исходнике по
                    // отдельному счёту, а не по тому, что удалось прочесть.
                    if (ids.size != legacy.count("SELECT COUNT(*) FROM notes")) throw VerifyException()
                    for ((target, space) in spaces.withIndex()) verify(space, written[target], expected)
                } finally {
                    s1?.close()
                    s0.close()
                }
                container.force(true)
            } finally {
                container.close()
            }
        }
        // ---- открыть заново с диска так, как откроет вход: каждым паролем — его ячейка, пространство и все записи.
        reopen(build, listOfNotNull(secret, second), written, expected)
        if (!build.renameTo(Vault.file(app))) throw IOException("хранилище не переименовалось")
        try {
            syncDir(app.filesDir)
        } catch (e: ErrnoException) {
            // Переименование могло не дойти до диска: стирать прежнюю базу рано. Копия не нужна — исходник цел.
            Vault.file(app).renameTo(build)
            throw IOException("каталог не записался", e)
        }
        // ---- точка невозврата: сверено и закрыто, дальше данные — контейнер. Отметка — на диск до первого стёртого байта.
        val mark = sp.edit().putInt("data_version", DATA_VERSION)
        if (!mark.commit()) {
            // Диск отказал, а в памяти настроек отметка уже стоит: вернуть прежнюю, иначе откат счёл бы контейнер
            // данными, а этот процесс — перенос сделанным, хотя следующий запуск начнёт его заново. Важна память:
            // на диске и так прежняя, поэтому apply.
            sp.edit { putInt("data_version", version) }
            // Сверенная копия не нужна: исходник цел, и следующий запуск начнёт перенос с него.
            Vault.file(app).renameTo(build)
            throw IOException("отметка не записалась")
        }
        runCatching { forgetLegacyRegistrations(app, ids) }
        // ---- стереть.
        wipeLegacy(app)
        Vault.unlock(app, secret, window = window) ?: throw IOException("не открылось")
    }

    /** Перенос строится здесь и встаёт под рабочее имя только сверенным: своё недоделанное стирать можно. */
    private fun staging(app: Context) = File(app.filesDir, "vault.migrating")

    /** В пространстве ровно [written], и каждая запись, прочитанная обычным путём, совпадает с [expected]. */
    private fun verify(space: Space, written: Set<String>, expected: Map<String, ByteArray>) {
        val entries = space.entries()
        if (entries.map { it.id }.toSet() != written) throw VerifyException()
        entries.forEach { entry ->
            val hash = space.openRead(entry.id)?.use { sha256(it) } ?: throw VerifyException()
            if (!hash.contentEquals(expected[entry.id])) throw VerifyException()
        }
    }

    /**
     * Сверка с диска до отметки: файл открывается заново, каждый пароль — через Argon2id и ячейку, как при входе, и
     * пространство с ним — то, куда писали ([secrets] по порядку пространств). Без скраба: сверка ничего не пишет.
     */
    private fun reopen(file: File, secrets: List<CharArray>, written: List<Set<String>>, expected: Map<String, ByteArray>) {
        val container = Container.open(file) ?: throw VerifyException()
        container.use {
            secrets.forEachIndexed { target, secret ->
                val kpw = Slots.deriveKey(container, secret)
                val payload = try { Slots.unlock(container, kpw) } finally { kpw.fill(0) }?.second ?: throw VerifyException()
                try {
                    if (payload.level != target) throw VerifyException()
                    val space = Space.open(container, payload, scrubBytes = 0) ?: throw VerifyException()
                    space.use { verify(it, written[target], expected) }
                } finally {
                    payload.wipe()
                }
            }
        }
    }

    /** Переименование — в каталоге: на ext4 и F2FS запись каталога долговечна только после его fsync. */
    internal fun syncDir(dir: File) {
        val fd = Os.open(dir.path, OsConstants.O_RDONLY, 0)
        try { Os.fsync(fd) } finally { Os.close(fd) }
    }

    /**
     * Доделывает стирание прежних данных, если перенос зафиксирован, а стирание оборвалось.
     * Блокирующая, идемпотентная.
     */
    fun resumeWipe(context: Context) {
        val app = context.applicationContext
        if (Prefs(app).dataVersion >= DATA_VERSION) wipeLegacy(app)
    }

    private val wiping = Any()

    /**
     * Стирает прежние данные — только после отметки. Сначала мелочь — ключи notes.xml и Keystore, затем
     * вложения, временные копии и журналы, notes.db — последней: оборванное на любом шаге стирание оставляет
     * её или media/, и по ним [resumeWipe] его доделывает. Уже стёртое каждый шаг пропускает. Замок — от
     * [resumeWipe] из окна, пока хвост переноса ещё стирает. Перезапись случайными байтами перед удалением —
     * лучшее из возможного, не гарантия (RFC 9.3).
     *
     * Ключи notes.xml уходят первыми и только с подтверждением диска: файл настроек пишется целиком, вместе с
     * отметкой. Не записался — не стирается ничего: отметка, может быть, есть лишь в памяти процесса, и тогда
     * следующий запуск начнёт перенос заново — из исходника. Повторит [resumeWipe].
     */
    private fun wipeLegacy(app: Context) {
        synchronized(wiping) {
            val db = app.getDatabasePath("notes.db")
            val journals = listOf("-wal", "-shm", "-journal").map { File(db.path + it) }
            val media = File(app.filesDir, "media")
            // Новая версия таких файлов не заводит: нет ни одного — стирание закончено.
            if (!db.exists() && journals.none { it.exists() } && !media.exists()) return
            val sp = app.getSharedPreferences("notes", Context.MODE_PRIVATE)
            val editor = sp.edit()
            sp.all.keys.filter { it !in KEPT }.forEach { editor.remove(it) }
            if (!editor.commit()) return
            runCatching {
                KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.run {
                    listOf("notes_verifier", "notes_place").forEach { if (containsAlias(it)) deleteEntry(it) }
                }
            }
            media.listFiles().orEmpty().forEach { wipe(it) }
            media.deleteRecursively()
            File(app.cacheDir, "plain").deleteRecursively()
            File(app.cacheDir, "camera").deleteRecursively()
            // Снимок фона 3.x: показанный уже в хранилище, а невыключенный остаток — копия, которую 3.x сам пережал из
            // галереи и нигде не показывал. Открытым не остаётся ни тот ни другой. До базы — оборванное доделает resumeWipe.
            File(app.filesDir, BACKGROUND).takeIf { it.exists() }?.let { wipe(it) }
            (journals + db).forEach { wipe(it) }
        }
    }

    /** Общие ключи новой версии ([Prefs]): стирание, доделанное уже при открытом хранилище, не тронет и счёт промахов. */
    // Все глобальные ключи Prefs (notes.xml), а не только те, что были при переносе: уборка идёт на каждом старте,
    // пока лежит хоть один старый файл, и стёрла бы, например, запечатанный секрет обычного режима — а с ним заметки.
    internal val KEPT = setOf(
        "onboarded", "data_version", "set_aside_kept", "quick_access", "attempts_vault", "attempts_note", "plain_secret", "pin_lock",
    )

    /** Настройки из notes.xml — в запись PREFS первого пространства. */
    private fun legacyPrefs(sp: android.content.SharedPreferences, bgPhoto: String?): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        fun copy(from: String, to: String = from) { sp.all[from]?.let { out[to] = if (it is Set<*>) it.joinToString(",") else it.toString() } }
        listOf("tool_rows", "recognizer", "stt_model", "grammar_model", "dictation_language", "hide_recents", "speech_warned", "device_warning_seen", "grid_view").forEach { copy(it) }
        lockAfter(plain = sp.contains("plain_secret"), old = sp.all["app_lock"] as? Boolean)?.let { out["app_lock"] = it }
        // Фон списка 3.x ([Prefs.listBackground]): снимок, если он был и перенёсся, иначе цвет (в 3.x — без альфы).
        if (sp.getBoolean("bg_on", false)) {
            if (bgPhoto != null) out[LIST_BG_PHOTO] = bgPhoto
            else out["list_bg_colour"] = (sp.getInt("bg_colour", 0xB9C8FF) or 0xFF000000.toInt()).toString()
            out["list_bg_opacity"] = sp.getFloat("bg_opacity", 1f).toString()
            out["list_bg_blur"] = sp.getFloat("bg_blur", 0f).toString()
        }
        return out
    }

    /** Снимок фона списка 3.x — открытый файл вне хранилища. */
    private const val BACKGROUND = "background.jpg"

    /**
     * Будильники, геозоны и карточки прежней версии: в системе они записаны по id заметки и живут до перезагрузки.
     * Новые приёмники их не узнают и не снимают, а геозона скрытой заметки держала бы её место в системе, пока
     * пространство закрыто (RFC 8.5). Намерения — точь-в-точь прежние: изменяемость входит в ключ PendingIntent
     * наравне с действием, получателем и кодом запроса.
     *
     * shortcut: смерть процесса между отметкой и этим вызовом оставит их до перезагрузки — [resumeWipe] id заметок
     * не знает, а читать ради них прежнюю базу перед стиранием не стоит одной перезагрузки.
     */
    private fun forgetLegacyRegistrations(app: Context, ids: List<String>) {
        val alarms = app.getSystemService<AlarmManager>()
        val location = app.getSystemService<LocationManager>()
        val notifications = app.getSystemService<NotificationManager>()
        ids.forEach { id ->
            PendingIntent.getBroadcast(
                app, id.hashCode(), Intent(app, Remind.Alarm::class.java).setAction(id),
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
            )?.let { alarm ->
                runCatching { alarms?.cancel(alarm) }
                alarm.cancel()
            }
            PendingIntent.getBroadcast(
                app, id.hashCode(), Intent(app, Place.Entered::class.java).setAction("place-$id"),
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_MUTABLE,
            )?.let { place ->
                runCatching { location?.removeProximityAlert(place) }
                place.cancel()
            }
            notifications?.cancel(id.hashCode())
        }
    }

    private fun put(space: Space, id: String, type: Int, bytes: ByteArray, expected: MutableMap<String, ByteArray>, own: MutableSet<String>) {
        space.put(id, type, bytes)
        expected[id] = MessageDigest.getInstance("SHA-256").digest(bytes)
        own += id
    }

    private fun sha256(source: InputStream): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = source.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
        }
        return digest.digest()
    }

    private fun wipe(file: File) {
        if (!file.isFile) return
        runCatching {
            RandomAccessFile(file, "rw").use { raf ->
                val filler = VaultCrypto.Filler()
                val chunk = ByteArray(1 shl 20)
                var left = raf.length()
                raf.seek(0)
                while (left > 0) {
                    val take = minOf(left, chunk.size.toLong()).toInt()
                    filler.fill(chunk, 0, take)
                    raf.write(chunk, 0, take)
                    left -= take
                }
                raf.fd.sync()
            }
        }
        file.delete()
    }
}

/** Прежняя база: что в ней есть, читаем по именам колонок — схема бывает любой версии. */
/** [dropPlaces] — человек согласился перенести без мест, которые не распечатались ([Migration.PlaceUnreadableException]). */
private class LegacyDb(private val db: SQLiteDatabase, private val dropPlaces: Boolean = false) {
    private val known = HashMap<String, Set<String>>()

    /** Пусто — таблицы нет в этой версии схемы. Сбой чтения — исключение, а не «таблицы нет»: иначе пропали бы заметки. */
    fun columns(table: String): Set<String> = known.getOrPut(table) {
        db.rawQuery("PRAGMA table_info($table)", null).use { c ->
            buildSet { while (c.moveToNext()) add(c.getString(c.getColumnIndexOrThrow("name"))) }
        }
    }

    fun count(sql: String): Int = db.rawQuery(sql, null).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }

    fun ids(table: String): List<String> = if (columns(table).isEmpty()) emptyList() else
        db.rawQuery("SELECT id FROM $table", null).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }

    /** Короткие колонки одной строкой: только те, что есть в этой версии схемы. */
    private fun row(table: String, id: String, wanted: List<String>): Map<String, Any?> {
        val present = wanted.filter { it in columns(table) }
        if (present.isEmpty()) return emptyMap()
        return db.rawQuery("SELECT ${present.joinToString()} FROM $table WHERE id = ?", arrayOf(id)).use { c ->
            if (!c.moveToFirst()) return emptyMap()
            present.withIndex().associate { (i, name) ->
                name to when (c.getType(i)) {
                    android.database.Cursor.FIELD_TYPE_INTEGER -> c.getLong(i)
                    android.database.Cursor.FIELD_TYPE_FLOAT -> c.getDouble(i)
                    android.database.Cursor.FIELD_TYPE_STRING -> c.getString(i)
                    else -> null
                }
            }
        }
    }

    /** Длинная колонка кусками по мегабайту: строку больше окна курсора Android целиком не прочтёт. */
    fun text(table: String, column: String, id: String): String? {
        if (column !in columns(table)) return null
        val out = ByteArrayOutputStream()
        var from = 1
        while (true) {
            val part = db.rawQuery(
                "SELECT substr(CAST($column AS BLOB), ?, ?) FROM $table WHERE id = ?",
                arrayOf(from.toString(), PART.toString(), id),
            ).use { c -> if (!c.moveToFirst() || c.isNull(0)) null else c.getBlob(0) }
            if (part == null) return if (from == 1) null else out.toByteArray().decodeToString()
            if (part.isEmpty()) break
            out.write(part)
            from += PART
        }
        return out.toByteArray().decodeToString()
    }

    /** Куда и с какими файлами едет заметка — без чтения её тела. */
    class Route(
        val hidden: Boolean,
        val encrypted: Boolean,
        val media: String,
        val bgPhoto: String,
        val revisionMedia: List<String?>,
        val folderId: String = "",
    )

    fun route(id: String): Route? {
        val short = row("notes", id, listOf("hidden", "encrypted", "folderId"))
        if (short.isEmpty()) return null
        val revisionMedia = if ("media" in columns("revisions")) {
            db.rawQuery("SELECT id, media FROM revisions WHERE noteId = ?", arrayOf(id)).use { c ->
                buildList { while (c.moveToNext()) add(c.getLong(0) to if (c.isNull(1)) null else c.getString(1)) }
            }
        } else {
            // 3.0 (схема 7) списка файлов у версий не держит.
            db.rawQuery("SELECT id FROM revisions WHERE noteId = ?", arrayOf(id)).use { c ->
                buildList { while (c.moveToNext()) add(c.getLong(0) to null) }
            }
        }.map { (revision, media) ->
            // Список неизвестен (у 3.x он бывает и NULL) — он в самом теле. Иначе файл, оставшийся только в истории,
            // выглядел бы ничьим: у обычной заметки он уехал бы от неё в секретное пространство. В зашифрованном
            // теле имён не видно, и такой файл остаётся ничьим.
            media ?: text("revisions", "body", revision.toString())?.let { filesIn(it).joinToString(" ") }
        }
        return Route(
            hidden = (short["hidden"] as? Long ?: 0L) != 0L,
            encrypted = (short["encrypted"] as? Long ?: 0L) != 0L,
            media = text("notes", "media", id).orEmpty(),
            bgPhoto = text("notes", "bgPhoto", id).orEmpty(),
            revisionMedia = revisionMedia,
            folderId = short["folderId"] as? String ?: "",
        )
    }

    /**
     * Заметка и была ли она скрытой. Координаты защищённой под прежним ключом телефона распечатываются здесь. Не
     * распечатались — [Migration.PlaceUnreadableException], перенос откатывается; снимается место только с согласия
     * ([dropPlaces]): после переноса ключ стирается, и вернуть его будет нечем.
     */
    fun note(id: String): Pair<Note, Boolean>? {
        val short = row("notes", id, listOf("encrypted", "hidden", "pinned", "bioUnlock", "updatedAt", "deletedAt", "remindAt", "archived", "favorite", "template", "placeLat", "placeLon", "placeRadius", "bgColour", "bgOpacity", "bgBlur"))
        if (short.isEmpty()) return null
        fun bool(name: String) = (short[name] as? Long ?: 0L) != 0L
        fun long(name: String, default: Long = 0L) = short[name] as? Long ?: default
        fun double(name: String) = (short[name] as? Double) ?: (short[name] as? Long)?.toDouble() ?: 0.0
        var lat = double("placeLat")
        var lon = double("placeLon")
        var radius = double("placeRadius").toFloat()
        val sealed = text("notes", "placeSealed", id)
        if (sealed != null) {
            val point = try {
                LegacyPlaceKey.unseal(id, sealed)
            } catch (e: Exception) {
                if (!dropPlaces) throw Migration.PlaceUnreadableException(e)
                null
            }
            when {
                point != null -> { lat = point.first; lon = point.second }
                dropPlaces -> radius = 0f
                else -> throw Migration.PlaceUnreadableException()
            }
        }
        val note = Note(
            id = id,
            title = text("notes", "title", id).orEmpty(),
            body = text("notes", "body", id).orEmpty(),
            preview = text("notes", "preview", id).orEmpty(),
            tag = text("notes", "tag", id).orEmpty(),
            encrypted = bool("encrypted"),
            pinned = bool("pinned"),
            hint = text("notes", "hint", id).orEmpty(),
            bioUnlock = bool("bioUnlock"),
            salt = text("notes", "salt", id).orEmpty(),
            media = text("notes", "media", id).orEmpty(),
            updatedAt = long("updatedAt", System.currentTimeMillis()),
            deletedAt = long("deletedAt"),
            remindAt = long("remindAt"),
            folderId = text("notes", "folderId", id).orEmpty(),
            archived = bool("archived"),
            favorite = bool("favorite"),
            template = bool("template"),
            plain = text("notes", "plain", id).orEmpty(),
            placeLat = lat,
            placeLon = lon,
            placeRadius = radius,
            prevId = text("notes", "prevId", id).orEmpty(),
            nextId = text("notes", "nextId", id).orEmpty(),
            bgColour = long("bgColour").toInt(),
            bgPhoto = text("notes", "bgPhoto", id).orEmpty(),
            bgOpacity = (short["bgOpacity"] as? Double)?.toFloat() ?: 1f,
            bgBlur = (short["bgBlur"] as? Double)?.toFloat() ?: 0f,
        )
        return note to bool("hidden")
    }

    fun revisions(noteId: String): List<Revision> {
        if (columns("revisions").isEmpty()) return emptyList()
        val ids = db.rawQuery("SELECT id FROM revisions WHERE noteId = ? ORDER BY at, id", arrayOf(noteId)).use { c ->
            buildList { while (c.moveToNext()) add(c.getLong(0)) }
        }
        return ids.map { id ->
            val short = row("revisions", id.toString(), listOf("at", "draft"))
            Revision(
                id = id,
                noteId = noteId,
                title = text("revisions", "title", id.toString()).orEmpty(),
                body = text("revisions", "body", id.toString()).orEmpty(),
                at = short["at"] as? Long ?: 0L,
                draft = (short["draft"] as? Long ?: 0L) != 0L,
                media = text("revisions", "media", id.toString()),
            )
        }
    }

    fun folders(): List<Folder> = if (columns("folders").isEmpty()) emptyList() else
        db.rawQuery("SELECT id, name, parentId, createdAt FROM folders", null).use { c ->
            buildList { while (c.moveToNext()) add(Folder(c.getString(0), c.getString(1).orEmpty(), c.getString(2).orEmpty(), c.getLong(3))) }
        }

    fun links(): Map<String, List<String>> = if (columns("links").isEmpty()) emptyMap() else
        db.rawQuery("SELECT fromId, toId FROM links", null).use { c ->
            val out = HashMap<String, MutableList<String>>()
            while (c.moveToNext()) out.getOrPut(c.getString(0)) { mutableListOf() } += c.getString(1)
            out
        }

    private companion object {
        const val PART = 1 shl 20
    }
}

/** Прежний ключ телефона для координат защищённых заметок: нужен только переносу, чтобы их распечатать. */
internal object LegacyPlaceKey {
    private const val ALIAS = "notes_place"

    /** Промах ключа и отказ Keystore перепроверяются столько раз с такой паузой, как ключ очереди в [Alarms]. */
    private const val RECHECKS = 3
    private const val RECHECK_MS = 100L

    /**
     * Ключ, если он есть. getKey, а не getEntry: keystore2 отвечает null только на «такого нет», а свой сбой
     * бросает, getEntry же глотает его в «нет». Прежний Keystore (до Android 12) глотает и здесь — потому промах
     * перепроверяется. Подменяют только тесты: сбой Keystore иначе не воспроизвести.
     */
    @VisibleForTesting
    internal var lookup: () -> SecretKey? = {
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.getKey(ALIAS, null) as? SecretKey
    }

    /**
     * Null — координат, судя по всему, уже не распечатать: ключа нет, он аннулирован, значение испорчено или запечатано
     * другим ключом. Остальные отказы — временные: телефон заперт (ключ заводился «только при разблокированном»),
     * служба Keystore сбоит. Они, как и промах ключа, перепроверяются [RECHECKS] раза, каждый раз с новым KeyStore, а
     * не прошли — исключение. Ни то ни другое место не снимает: решает человек ([Migration.PlaceUnreadableException]) —
     * до Android 12 «ключа нет» бывает и мгновенным сбоем, а ключ, испорченный обновлением системы, отказывал бы
     * всегда, и перенос без выбора не кончился бы никогда.
     */
    fun unseal(noteId: String, sealed: String): Pair<Double, Double>? {
        var failure: Exception? = null
        repeat(1 + RECHECKS) { attempt ->
            if (attempt > 0) Thread.sleep(RECHECK_MS)
            try {
                val key = lookup() ?: return@repeat
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, sealed.substringBefore(':').unb64()))
                cipher.updateAAD(noteId.toByteArray())
                val plain = ByteBuffer.wrap(cipher.doFinal(sealed.substringAfter(':').unb64()))
                return plain.double to plain.double
            } catch (e: Exception) {
                // AEADBadTagException — не тот ключ или испорченный шифротекст, негодные IV и base64 — испорченное
                // значение, аннулированный ключ не откроет ничего: ни замок, ни повтор этого не изменят.
                if (e is BadPaddingException || e is KeyPermanentlyInvalidatedException ||
                    e is InvalidAlgorithmParameterException || e is IllegalArgumentException
                ) return null
                failure = e
            }
        }
        // Ни разу не нашёлся — ключа, похоже, нет.
        throw failure ?: return null
    }
}

/**
 * Замок при уходе после переноса. Под паролем включён, каким бы ни был в 3.x: там режима с паролем на всё хранилище
 * не было, а человек только что выбрал пароль при каждом открытии. В обычном режиме — прежний выбор; null — не
 * выбирал, и решает умолчание ([Prefs.appLock]).
 */
internal fun lockAfter(plain: Boolean, old: Boolean?): String? = if (plain) old?.toString() else "true"

/** Соседи по цепочке из другого пространства выдали бы его, как ссылка и папка (M-08): остаются только свои. */
internal fun Note.amongOwn(targets: Map<String, Int>): Note {
    fun own(neighbour: String) = if (targets[neighbour] == targets[id]) neighbour else ""
    return copy(prevId = own(prevId), nextId = own(nextId))
}

/**
 * Папки пространства [target]: те, где лежат его заметки, с предками — иначе обычное пространство показало бы папку
 * одних скрытых заметок (M-08). Ничья папка (ни заметок, ни потомков с заметками) — в самое секретное [last], как
 * ничьё вложение: сохранить, не раскрыв.
 */
internal fun foldersFor(
    folders: List<Folder>,
    noteFolders: Map<String, String>,
    targets: Map<String, Int>,
    target: Int,
    last: Int,
): List<Folder> {
    val byId = folders.associateBy { it.id }
    fun withAncestors(ids: Collection<String>): Set<String> = buildSet {
        ids.forEach { start ->
            var id = start
            // Цикл в прежних данных не вешает перенос: каждая папка входит один раз.
            while (id.isNotEmpty() && id in byId && add(id)) id = byId.getValue(id).parentId
        }
    }
    val used = withAncestors(noteFolders.values)
    val mine = noteFolders.filterKeys { targets[it] == target }.values
    val orphans = if (target == last) folders.map { it.id }.filter { it !in used } else emptyList()
    val keep = withAncestors(mine + orphans)
    return folders.filter { it.id in keep }
}

private const val SET_ASIDE = "vault.set-aside-"

/**
 * Хранилища, отложенные прерванным переносом, о судьбе которых человек ещё не решил: последнее, которое он оставил, —
 * [kept]. Открыть их приложение не умеет, а в них могут быть заметки, поэтому сами они не стираются.
 */
internal fun setAside(dir: File, kept: String?): List<File> =
    dir.listFiles { file -> file.name.startsWith(SET_ASIDE) }.orEmpty().sortedBy { it.name }
        .takeIf { it.lastOrNull()?.name != kept }.orEmpty()
