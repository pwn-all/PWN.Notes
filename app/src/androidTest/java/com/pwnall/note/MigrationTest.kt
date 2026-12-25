package com.pwnall.note

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.system.Os
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.pwnall.note.vault.Container
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import com.pwnall.note.ui.MigrationScreen
import com.pwnall.note.ui.NotesTheme
import com.pwnall.note.ui.readMedia
import com.pwnall.note.vault.PlainSecret
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.security.KeyStore
import java.security.ProviderException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator

/**
 * Перенос прежней `notes.db` (схема 3.1.1) в хранилище: обычные заметки — в первое пространство, скрытые и
 * защищённые — во второе; вложения — к своим заметкам, ничьи — во все; история, папки, связи и ключ отпечатка
 * на месте; исходник, настройки, временные копии и прежние будильники с геозонами стёрты. Отметка `data_version` —
 * точка невозврата: после неё контейнер не удаляется и перенос заново не начинается, а оборванное стирание
 * доделывает [Migration.resumeWipe]. До неё исходник не трогают ни порча прежней базы, ни отказ диска. Место
 * защищённой заметки распечатывает прежний ключ телефона: мимолётный сбой Keystore перепроверяется, затяжной
 * откатывает перенос один раз, пропавший ключ снимает напоминание.
 */
@RunWith(AndroidJUnit4::class)
class MigrationTest {
    @get:Rule val compose = createComposeRule()

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val sp = context.getSharedPreferences("notes", Context.MODE_PRIVATE)
    private val dbFile get() = context.getDatabasePath("notes.db")
    private val mediaDir get() = File(context.filesDir, "media")
    private val photo = ByteArray(5_000) { (it * 3).toByte() }
    private val sealed = ByteArray(2_000) { (it * 5).toByte() }

    /** Прежние намерения держит тест: без ссылки на них система могла бы забыть их и сама. */
    private val held = mutableListOf<PendingIntent>()

    @Before fun legacy() = runBlocking {
        Vault.lock()
        Vault.file(context).delete()
        listOf("", "-wal", "-shm", "-journal").forEach { File(dbFile.path + it).delete() }
        dbFile.parentFile!!.mkdirs()
        mediaDir.mkdirs()
        File(mediaDir, "open.jpg").writeBytes(photo)
        File(mediaDir, "hidden.jpg").writeBytes(photo)
        File(mediaDir, "secret.enc").writeBytes(sealed)
        File(mediaDir, "orphan.bin").writeBytes(sealed)
        File(context.cacheDir, "plain").apply { mkdirs() }.let { File(it, "copy.m4a").writeBytes(photo) }
        SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { db ->
            db.execSQL(
                "CREATE TABLE notes (id TEXT PRIMARY KEY NOT NULL, title TEXT NOT NULL, body TEXT NOT NULL, preview TEXT NOT NULL, " +
                    "tag TEXT NOT NULL, encrypted INTEGER NOT NULL, hidden INTEGER NOT NULL, pinned INTEGER NOT NULL, hint TEXT NOT NULL, " +
                    "bioUnlock INTEGER NOT NULL, salt TEXT NOT NULL, media TEXT NOT NULL, updatedAt INTEGER NOT NULL, deletedAt INTEGER NOT NULL, " +
                    "remindAt INTEGER NOT NULL, folderId TEXT NOT NULL, archived INTEGER NOT NULL, favorite INTEGER NOT NULL, template INTEGER NOT NULL, " +
                    "plain TEXT NOT NULL, placeLat REAL NOT NULL, placeLon REAL NOT NULL, placeRadius REAL NOT NULL, prevId TEXT NOT NULL, " +
                    "nextId TEXT NOT NULL, bgColour INTEGER NOT NULL, bgPhoto TEXT NOT NULL, bgOpacity REAL NOT NULL, bgBlur REAL NOT NULL, placeSealed TEXT)"
            )
            db.execSQL(
                "CREATE TABLE revisions (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, noteId TEXT NOT NULL, title TEXT NOT NULL, " +
                    "body TEXT NOT NULL, at INTEGER NOT NULL, draft INTEGER NOT NULL, media TEXT)"
            )
            db.execSQL("CREATE TABLE folders (id TEXT PRIMARY KEY NOT NULL, name TEXT NOT NULL, parentId TEXT NOT NULL, createdAt INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE links (fromId TEXT NOT NULL, toId TEXT NOT NULL, PRIMARY KEY(fromId, toId))")
            fun note(id: String, title: String, hidden: Int, encrypted: Int, media: String, body: String) = db.execSQL(
                "INSERT INTO notes VALUES (?, ?, ?, ?, '', ?, ?, 0, '', ?, '', ?, 100, 0, 0, 'f', 0, 0, 0, '', 0, 0, 0, '', '', 0, '', 1, 0, NULL)",
                arrayOf<Any>(id, title, body, title, encrypted, hidden, encrypted, media),
            )
            note("p", "plain", 0, 0, "open.jpg", listOf(Block(html = "x".repeat(3_000_000))).encode())
            note("h", "hidden", 1, 0, "hidden.jpg", listOf(Block(html = "h")).encode())
            note("e", "encrypted", 0, 1, "secret.enc", "AAAA")
            db.execSQL("INSERT INTO revisions (noteId, title, body, at, draft, media) VALUES ('p', 'old', '[]', 1, 0, 'open.jpg')")
            db.execSQL("INSERT INTO revisions (noteId, title, body, at, draft, media) VALUES ('h', 'old', '[]', 1, 0, NULL)")
            db.execSQL("INSERT INTO folders VALUES ('f', 'Folder', '', 1)")
            db.execSQL("INSERT INTO folders VALUES ('g', 'Hidden folder', '', 1)")
            db.execSQL("INSERT INTO folders VALUES ('o', 'Empty folder', '', 1)")
            db.execSQL("UPDATE notes SET folderId = 'g' WHERE id = 'h'")
            db.execSQL("UPDATE notes SET nextId = 'h' WHERE id = 'p'")
            db.execSQL("UPDATE notes SET prevId = 'p', nextId = 'e' WHERE id = 'h'")
            db.execSQL("INSERT INTO links VALUES ('p', 'h')")
            db.execSQL("INSERT INTO links VALUES ('h', 'e')")
        }
        sp.edit(commit = true) {
            clear()
            putBoolean("onboarded", true)
            putInt("data_version", 1)
            // Замок 3.x выключен: обычный режим его таким и берёт, а под паролем хранилище запирается всё равно.
            putBoolean("app_lock", false)
            putString("duress_pin", "v2:x:y")
            putString("bio_e", "iv:ct")
            putInt("tool_rows", 2)
        }
    }

    @After fun restore() = runBlocking {
        held.forEach { it.cancel() }
        TestVault.lock(compose)
        // Ключ мест стирает только удачный перенос.
        runCatching { keyStore().deleteEntry("notes_place") }
        File(context.filesDir, "background.jpg").delete()
        Vault.file(context).delete()
        listOf("", "-wal", "-shm", "-journal").forEach { File(dbFile.path + it).delete() }
        mediaDir.deleteRecursively()
        File(context.cacheDir, "plain").deleteRecursively()
        sp.edit(commit = true) { clear(); putBoolean("onboarded", true) }
        TestVault.ensure(context)
    }

    /**
     * Обычный режим с экрана переноса: вместо пароля — код восстановления под ключом Keystore, хранилище потом
     * открывается им само. Второго пространства нет — скрытая заметка в общем, и экран заранее об этом говорит.
     */
    @Test fun plain_mode_from_the_screen_opens_by_itself() {
        fun text(id: Int, vararg args: Any) = context.getString(id, *args)
        compose.setContent { NotesTheme { MigrationScreen() } }
        compose.onNodeWithText(text(R.string.permission_continue)).performClick()
        compose.onAllNodesWithContentDescription(text(R.string.setup_mode_plain)).onFirst().performClick()
        compose.onNodeWithText(text(R.string.migration_plain_hidden, 1)).assertExists()
        compose.onNodeWithText(text(R.string.permission_continue)).performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription(text(R.string.setup_mode_plain)).fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText(text(R.string.migration_start)).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(120_000) { Vault.current != null || Migration.state.value is Migration.State.Failed }
        (Migration.state.value as? Migration.State.Failed)?.let { throw AssertionError("перенос не удался", it.cause) }

        val space = Vault.current!!
        assertEquals(0, space.level)
        assertEquals("hidden", runBlocking { space.db.note("h") }!!.title)
        val prefs = Prefs(context)
        assertFalse(prefs.pinLock)
        assertFalse("обычный режим не запирается", prefs.appLock)
        val code = PlainSecret.open(prefs.plainSecret!!)!!
        runBlocking {
            Vault.lock()
            assertNotNull(Vault.unlock(context, code))
            // Секрет пропал, а переход на пароль замка не включил (оборвался): выключенный в 3.x замок не возвращается.
            Vault.lock()
            Vault.forgetPlain(prefs)
            assertNotNull(Vault.unlock(context, code))
        }
        code.fill('\u0000')
        assertTrue("без секрета хранилище запирается при уходе", prefs.appLock)
    }

    @Test fun legacy_database_moves_into_two_spaces_and_is_wiped() = runBlocking {
        assertTrue(Vault.needsMigration(context))
        val legacy = Migration.inspect(context)
        assertEquals(3, legacy.notes)
        assertEquals(1, legacy.hidden)
        assertTrue(legacy.offerSecond)
        // Будильник и геозона прежней версии: система помнит их по id заметки до перезагрузки.
        held += legacyAlarm("p", PendingIntent.FLAG_UPDATE_CURRENT)!!
        held += legacyPlace("h", PendingIntent.FLAG_UPDATE_CURRENT)!!

        Migration.start(context, "main-space-pw".toCharArray(), "secret-space-pw".toCharArray(), encryptedToSecond = true, blocks = 2048)
        withTimeout(120_000) {
            while (Migration.state.value is Migration.State.Running || (Migration.state.value is Migration.State.Idle && Vault.current == null)) delay(100)
        }
        (Migration.state.value as? Migration.State.Failed)?.let { throw AssertionError("перенос не удался", it.cause) }
        assertEquals(Migration.State.Idle, Migration.state.value)

        val first = Vault.current!!
        assertEquals(0, first.level)
        val db = first.db
        assertEquals("plain", db.note("p")!!.title)
        assertTrue(db.note("p")!!.body.length > 3_000_000)
        assertNull(db.note("h"))
        assertNull(db.note("e"))
        assertEquals("old", db.history("p").single().title)
        // Ни ссылки на скрытую, ни соседства с ней, ни её папки, ни ничьей папки: обычное не выдаёт секретное (M-08).
        assertEquals("", db.note("p")!!.nextId)
        assertEquals(emptyList<String>(), db.links().from("p"))
        assertEquals("Folder", db.folders().byId("f")!!.name)
        assertNull(db.folders().byId("g"))
        assertNull(db.folders().byId("o"))
        assertTrue(first.hasAttachment("open.jpg"))
        // Ничьё открытое вложение могло быть скрытой заметки: в обычное пространство оно не едет (M-05).
        assertFalse("ничьё открытое — только в самое секретное", first.hasAttachment("orphan.bin"))
        assertFalse(first.hasAttachment("hidden.jpg"))
        assertFalse(first.hasAttachment("secret.enc"))
        assertTrue("под паролем хранилище запирается при уходе", Prefs(context).appLock)
        assertEquals(2, Prefs(context).toolRows)
        assertFalse(dbFile.exists())
        assertFalse(mediaDir.exists())
        assertFalse(File(File(context.cacheDir, "plain"), "copy.m4a").exists())
        assertEquals(DATA_VERSION, Prefs(context).dataVersion)
        assertNull(sp.getString("duress_pin", null))
        assertNull(sp.getString("bio_e", null))
        assertFalse(Vault.needsMigration(context))
        assertNull("прежний будильник снят", legacyAlarm("p", PendingIntent.FLAG_NO_CREATE))
        assertNull("прежняя геозона снята", legacyPlace("h", PendingIntent.FLAG_NO_CREATE))

        Vault.lock()
        assertNull(Vault.unlock(context, "wrong-password-1".toCharArray()))
        val second = Vault.unlock(context, "secret-space-pw".toCharArray())!!
        assertEquals(1, second.level)
        assertEquals("hidden", second.db.note("h")!!.title)
        assertEquals("iv:ct", second.db.note("e")!!.bioWrapped)
        assertTrue(second.db.note("e")!!.encrypted)
        assertNull(second.db.note("p"))
        assertEquals(listOf("e"), second.db.links().from("h"))
        assertEquals("" to "e", second.db.note("h")!!.run { prevId to nextId })
        assertEquals("Hidden folder", second.db.folders().byId("g")!!.name)
        assertEquals("Empty folder", second.db.folders().byId("o")!!.name)
        assertNull(second.db.history("h").single().media)
        assertTrue(second.hasAttachment("hidden.jpg"))
        assertTrue(second.hasAttachment("secret.enc"))
        assertTrue("ничьё открытое — здесь: на него может ссылаться версия с неизвестными вложениями", second.hasAttachment("orphan.bin"))
        assertFalse(second.hasAttachment("open.jpg"))
        assertEquals(1, Prefs(context).toolRows)
    }

    @Test fun vault_with_a_password_locks_even_if_3x_never_set_the_lock() = runBlocking {
        sp.edit(commit = true) { remove("app_lock") }
        migrate()
        (Migration.state.value as? Migration.State.Failed)?.let { throw AssertionError("перенос не удался", it.cause) }
        assertTrue(Prefs(context).appLock)
    }

    @Test fun leaving_during_the_migration_closes_the_vault() = runBlocking {
        val left = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry(this)
        }
        InstrumentationRegistry.getInstrumentation().runOnMainSync { left.lifecycle.currentState = Lifecycle.State.CREATED }
        Migration.start(
            context, "main-space-pw".toCharArray(), null, encryptedToSecond = false, blocks = 2048, window = left.lifecycle,
        )
        withTimeout(120_000) { while (Migration.state.value is Migration.State.Running) delay(100) }
        (Migration.state.value as? Migration.State.Failed)?.let { throw AssertionError("перенос не удался", it.cause) }
        assertFalse("перенос доделан", Vault.needsMigration(context))
        assertNull("хранилище осталось открытым в фоне", Vault.current)
        assertNotNull(Vault.unlock(context, "main-space-pw".toCharArray()))
    }

    @Test fun photo_kept_only_by_an_old_version_stays_with_its_note() = runBlocking {
        // Список файлов версии неизвестен (NULL), но тело открыто и называет снимок сам.
        File(mediaDir, "old.jpg").writeBytes(photo)
        SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { db ->
            db.execSQL(
                "INSERT INTO revisions (noteId, title, body, at, draft, media) VALUES ('p', 'older', ?, 0, 0, NULL)",
                arrayOf<Any>(listOf(Block(type = BlockType.IMAGE, file = "old.jpg")).encode()),
            )
        }
        Migration.start(context, "main-space-pw".toCharArray(), "secret-space-pw".toCharArray(), encryptedToSecond = true, blocks = 2048)
        withTimeout(120_000) {
            while (Migration.state.value is Migration.State.Running || (Migration.state.value is Migration.State.Idle && Vault.current == null)) delay(100)
        }
        (Migration.state.value as? Migration.State.Failed)?.let { throw AssertionError("перенос не удался", it.cause) }
        assertTrue("снимок остался у своей заметки", Vault.current!!.hasAttachment("old.jpg"))
        Vault.lock()
        assertFalse("и не попал в секретное", Vault.unlock(context, "secret-space-pw".toCharArray())!!.hasAttachment("old.jpg"))
    }

    /**
     * 3.x брал расширение из чужого имени как есть: в имени вложения бывают пробелы, кавычки, обратная черта. Файл
     * переезжает под своим именем: на него ссылаются тело и история, а тело защищённой заметки без её пароля не переписать.
     */
    @Test fun attachments_with_names_of_3x_are_not_lost() = runBlocking {
        val open = legacyNames(0)
        val locked = legacyNames(1, enc = true)
        open.forEach { File(mediaDir, it).writeBytes(photo) }
        locked.forEach { File(mediaDir, it).writeBytes(sealed) }
        SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { db ->
            db.execSQL(
                "UPDATE notes SET body = ?, media = ? WHERE id = 'p'",
                arrayOf<Any>(open.map { Block(type = BlockType.FILE, file = it) }.encode(), open.joinToString(" ")),
            )
            db.execSQL("UPDATE notes SET media = ? WHERE id = 'e'", arrayOf<Any>(locked.joinToString(" ")))
        }
        migrate()
        (Migration.state.value as? Migration.State.Failed)?.let { throw AssertionError("перенос не удался", it.cause) }

        val vault = Vault.current!!
        assertFalse(mediaDir.exists())
        assertEquals(open, decodeBlocks(vault.db.note("p")!!.body).map { it.file })
        open.forEach { assertArrayEquals(it, photo, readMedia(context, it, null)) }
        assertEquals(locked, namesOf(listOf(vault.db.note("e")!!.media), vault.attachmentNames()))
        locked.forEach { name -> assertArrayEquals(name, sealed, vault.openAttachment(name)!!.use { it.readBytes() }) }
    }

    @Test fun wipe_interrupted_after_the_mark_is_finished_at_next_start() {
        // Процесс умер сразу после отметки: стереть не успели ничего.
        Prefs(context).dataVersion = DATA_VERSION
        sp.edit(commit = true) { putString("attempts_vault", "1:0:0"); putString("attempts_note", "6:0:0") }
        File(dbFile.path + "-wal").writeBytes(sealed)
        File(dbFile.path + "-journal").writeBytes(sealed)

        Migration.resumeWipe(context)

        listOf("", "-wal", "-shm", "-journal").forEach { assertFalse("notes.db$it", File(dbFile.path + it).exists()) }
        assertFalse(mediaDir.exists())
        assertFalse(File(File(context.cacheDir, "plain"), "copy.m4a").exists())
        assertEquals("прежние ключи стёрты, общие на месте", setOf("onboarded", "data_version", "attempts_vault", "attempts_note"), sp.all.keys)
        assertEquals(DATA_VERSION, Prefs(context).dataVersion)
        assertFalse(Vault.needsMigration(context))
    }

    @Test fun committed_migration_is_not_started_over() = runBlocking {
        // Отметка стоит, а экран переноса устарел: контейнер — единственная копия данных.
        Prefs(context).dataVersion = DATA_VERSION
        val container = ByteArray(4096) { it.toByte() }
        Vault.file(context).writeBytes(container)

        Migration.start(context, "main-space-pw".toCharArray(), null, encryptedToSecond = false, blocks = 2048)
        withTimeout(120_000) { while (Migration.state.value is Migration.State.Running) delay(100) }

        val failed = Migration.state.value as? Migration.State.Failed ?: throw AssertionError("перенос начался заново: ${Migration.state.value}")
        assertEquals(R.string.migration_failed, failed.reason)
        assertArrayEquals("контейнер не тронут", container, Vault.file(context).readBytes())
    }

    @Test fun nothing_is_wiped_before_the_mark() {
        Migration.resumeWipe(context)

        assertTrue(dbFile.exists())
        assertArrayEquals(photo, File(mediaDir, "open.jpg").readBytes())
        assertTrue(File(File(context.cacheDir, "plain"), "copy.m4a").exists())
        assertEquals("v2:x:y", sp.getString("duress_pin", null))
        assertTrue(Vault.needsMigration(context))
    }

    @Test fun damaged_legacy_database_is_never_deleted() = runBlocking {
        // Файл, который вовсе не база: обработчик порчи по умолчанию удалил бы его вместе с журналами.
        val damaged = ByteArray(16_384) { (it * 7 + 1).toByte() }
        listOf("-wal", "-shm", "-journal").forEach { File(dbFile.path + it).delete() }
        dbFile.writeBytes(damaged)

        assertEquals(0, Migration.inspect(context).notes)
        assertArrayEquals("осмотр базу не удалил", damaged, dbFile.readBytes())

        Migration.start(context, "main-space-pw".toCharArray(), null, encryptedToSecond = false, blocks = 2048)
        withTimeout(120_000) { while (Migration.state.value is Migration.State.Running) delay(100) }

        val failed = Migration.state.value as? Migration.State.Failed ?: throw AssertionError("перенос прошёл: ${Migration.state.value}")
        assertEquals(R.string.migration_failed, failed.reason)
        assertArrayEquals("перенос базу не удалил", damaged, dbFile.readBytes())
        assertArrayEquals(photo, File(mediaDir, "open.jpg").readBytes())
        assertEquals("откат до отметки", 1, Prefs(context).dataVersion)
        assertFalse(Vault.file(context).exists())
        assertTrue(Vault.needsMigration(context))
    }

    @Test fun small_reserve_grows_during_migration() = runBlocking {
        // 256 блоков — мегабайт, меньше хранилище не растёт; а одна заметка весит три: перенос растит его сам, как сеанс
        // ([Vault.diskRoom]); «мало места» — только когда его нет у телефона.
        Migration.start(context, "main-space-pw".toCharArray(), null, encryptedToSecond = false, blocks = 256)
        withTimeout(120_000) {
            while (Migration.state.value is Migration.State.Running || (Migration.state.value is Migration.State.Idle && Vault.current == null)) delay(100)
        }
        (Migration.state.value as? Migration.State.Failed)?.let { throw AssertionError("перенос не удался", it.cause) }
        assertTrue("хранилище выросло", Vault.file(context).length() > Container.HEADER_BYTES + 256L * Container.BLOCK)
        assertTrue(Vault.current!!.db.note("p")!!.body.length > 3_000_000)
    }

    @Test fun same_password_in_another_unicode_form_is_in_use() = runBlocking {
        // «é» одним знаком и «e» со штрихом: на вид один пароль, и ключ у обеих ячеек вышел бы один.
        Migration.start(context, "café-pass-1".toCharArray(), "café-pass-1".toCharArray(), encryptedToSecond = false, blocks = 2048)
        withTimeout(120_000) { while (Migration.state.value is Migration.State.Running) delay(100) }

        val failed = Migration.state.value as? Migration.State.Failed ?: throw AssertionError("перенос прошёл: ${Migration.state.value}")
        assertEquals(R.string.password_in_use, failed.reason)
        assertTrue(dbFile.exists())
        assertTrue(Vault.needsMigration(context))
    }

    @Test fun mark_that_did_not_reach_the_disk_rolls_back() = runBlocking {
        // Диск не принимает настроек, а единственная запись переноса в них — отметка: она не легла.
        readOnlyPrefs {
            Migration.start(context, "main-space-pw".toCharArray(), null, encryptedToSecond = false, blocks = 2048)
            withTimeout(120_000) { while (Migration.state.value is Migration.State.Running) delay(100) }
        }

        val failed = Migration.state.value as? Migration.State.Failed ?: throw AssertionError("перенос прошёл: ${Migration.state.value}")
        assertEquals(R.string.migration_failed, failed.reason)
        assertEquals("и в памяти отметки нет", 1, Prefs(context).dataVersion)
        assertTrue(Vault.needsMigration(context))
        assertFalse("недоделанный контейнер удалён", Vault.file(context).exists())
        assertTrue(dbFile.exists())
        assertArrayEquals(photo, File(mediaDir, "open.jpg").readBytes())
        assertEquals("v2:x:y", sp.getString("duress_pin", null))
    }

    @Test fun wipe_waits_until_the_prefs_reach_the_disk() {
        Prefs(context).dataVersion = DATA_VERSION
        readOnlyPrefs { Migration.resumeWipe(context) }

        assertTrue("настройки не записались — исходник не тронут", dbFile.exists())
        assertArrayEquals(photo, File(mediaDir, "open.jpg").readBytes())

        Migration.resumeWipe(context)

        assertFalse(dbFile.exists())
        assertFalse(mediaDir.exists())
        assertEquals(DATA_VERSION, Prefs(context).dataVersion)
    }

    @Test fun protected_place_survives_a_keystore_hiccup() = runBlocking {
        sealPlace("e", 55.75, 37.62)
        val real = LegacyPlaceKey.lookup
        var calls = 0
        try {
            // Поиск ключа промахивается, потом Keystore падает сам: перепроверка находит ключ, и место цело.
            LegacyPlaceKey.lookup = {
                when (calls++) {
                    0 -> null
                    1 -> throw ProviderException("keystore2 перезапускается")
                    else -> real()
                }
            }
            migrate()
        } finally {
            LegacyPlaceKey.lookup = real
        }
        (Migration.state.value as? Migration.State.Failed)?.let { throw AssertionError("перенос не удался", it.cause) }
        val note = Vault.current!!.db.note("e")!!
        assertEquals(55.75, note.placeLat, 0.0)
        assertEquals(37.62, note.placeLon, 0.0)
        assertEquals(150f, note.placeRadius, 0f)
        assertFalse("прежний ключ стёрт", keyStore().containsAlias("notes_place"))
    }

    @Test fun lasting_keystore_failure_never_drops_the_place_without_consent() = runBlocking {
        sealPlace("e", 55.75, 37.62)
        val real = LegacyPlaceKey.lookup
        try {
            LegacyPlaceKey.lookup = { throw ProviderException("keystore2 не отвечает") }
            // Сколько ни повторяй, молча место не снимается: перенос откатывается, исходник и ключ целы.
            repeat(2) {
                migrate()
                val failed = Migration.state.value as? Migration.State.Failed ?: throw AssertionError("перенос прошёл: ${Migration.state.value}")
                assertEquals(R.string.migration_places_unreadable, failed.reason)
                assertEquals("откат до отметки", 1, Prefs(context).dataVersion)
                assertFalse(Vault.file(context).exists())
                assertTrue(dbFile.exists())
                assertTrue("ключ на месте", keyStore().containsAlias("notes_place"))
            }
            // Только с согласия — без места.
            migrate(dropPlaces = true)
        } finally {
            LegacyPlaceKey.lookup = real
        }
        (Migration.state.value as? Migration.State.Failed)?.let { throw AssertionError("перенос не удался", it.cause) }
        assertEquals(0f, Vault.current!!.db.note("e")!!.placeRadius, 0f)
        assertEquals(DATA_VERSION, Prefs(context).dataVersion)
    }

    @Test fun missing_place_key_asks_before_dropping_the_place() = runBlocking {
        sealPlace("e", 55.75, 37.62)
        keyStore().deleteEntry("notes_place")
        migrate()
        val failed = Migration.state.value as? Migration.State.Failed ?: throw AssertionError("перенос прошёл: ${Migration.state.value}")
        assertEquals(R.string.migration_places_unreadable, failed.reason)
        assertTrue(dbFile.exists())
        migrate(dropPlaces = true)
        (Migration.state.value as? Migration.State.Failed)?.let { throw AssertionError("перенос не удался", it.cause) }
        assertEquals(0f, Vault.current!!.db.note("e")!!.placeRadius, 0f)
    }

    @Test fun list_background_moves_into_the_vault() = runBlocking {
        // Фон списка 3.x: снимок лежал открытым файлом — переезжает вложением первого пространства.
        val background = File(context.filesDir, "background.jpg").apply { writeBytes(photo) }
        sp.edit(commit = true) { putBoolean("bg_on", true); putBoolean("bg_photo", true); putFloat("bg_opacity", 0.5f) }
        migrate()
        (Migration.state.value as? Migration.State.Failed)?.let { throw AssertionError("перенос не удался", it.cause) }
        val restored = Prefs(context).listBackground
        assertEquals(0.5f, restored.bgOpacity, 0f)
        assertArrayEquals(photo, com.pwnall.note.ui.readMedia(context, restored.bgPhoto, null))
        assertFalse("открытый снимок стёрт", background.exists())
    }

    @Test fun unused_background_copy_does_not_stay_open() = runBlocking {
        // Фон выключен, а пережатая 3.x копия снимка осталась: в хранилище она не нужна, открытой тоже не остаётся.
        val background = File(context.filesDir, "background.jpg").apply { writeBytes(photo) }
        migrate()
        (Migration.state.value as? Migration.State.Failed)?.let { throw AssertionError("перенос не удался", it.cause) }
        assertEquals("", Prefs(context).listBackground.bgPhoto)
        assertFalse("открытая копия стёрта", background.exists())
    }

    /** Перенос в одно пространство — до конца, удачного или нет. */
    private suspend fun migrate(dropPlaces: Boolean = false) {
        Migration.start(context, "main-space-pw".toCharArray(), null, encryptedToSecond = false, blocks = 2048, dropPlaces = dropPlaces)
        withTimeout(120_000) {
            while (Migration.state.value is Migration.State.Running || (Migration.state.value is Migration.State.Idle && Vault.current == null)) delay(100)
        }
    }

    /**
     * Место защищённой заметки, как его хранил 3.1.1: в открытых колонках нули, радиус настоящий, координаты —
     * `iv:шифротекст` под ключом телефона `notes_place`, id заметки — дополнительные данные GCM.
     */
    private fun sealPlace(id: String, lat: Double, lon: Double) {
        val key = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder("notes_place", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            generateKey()
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key) }
        cipher.updateAAD(id.toByteArray())
        val box = cipher.iv.b64() + ":" + cipher.doFinal(ByteBuffer.allocate(16).putDouble(lat).putDouble(lon).array()).b64()
        SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { db ->
            db.execSQL("UPDATE notes SET placeRadius = 150, placeSealed = ? WHERE id = ?", arrayOf<Any>(box, id))
        }
    }

    private fun keyStore(): KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    /** Будильник 3.1.1: действие и код запроса — id заметки, намерение неизменяемое. */
    private fun legacyAlarm(id: String, flags: Int): PendingIntent? = PendingIntent.getBroadcast(
        context, id.hashCode(), Intent(context, Remind.Alarm::class.java).setAction(id).putExtra("note", id),
        flags or PendingIntent.FLAG_IMMUTABLE,
    )

    /** Геозона 3.1.1: действие «place-id», намерение изменяемое — система кладёт в него вход или выход. */
    private fun legacyPlace(id: String, flags: Int): PendingIntent? = PendingIntent.getBroadcast(
        context, id.hashCode(), Intent(context, Place.Entered::class.java).setAction("place-$id").putExtra("note", id),
        flags or PendingIntent.FLAG_MUTABLE,
    )

    /** Папка настроек только для чтения: commit() вернёт false, как при отказе диска. */
    private inline fun <T> readOnlyPrefs(block: () -> T): T {
        val dir = File(context.dataDir, "shared_prefs").path
        val mode = Os.stat(dir).st_mode and "777".toInt(8)
        Os.chmod(dir, mode and "555".toInt(8))
        try {
            return block()
        } finally {
            Os.chmod(dir, mode)
        }
    }
}
