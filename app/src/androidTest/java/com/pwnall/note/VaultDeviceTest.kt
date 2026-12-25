package com.pwnall.note

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.location.LocationManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.text.format.DateUtils
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.pwnall.note.vault.Space
import java.io.File
import java.io.FileInputStream
import java.security.KeyStore
import java.security.ProviderException
import java.util.Calendar
import java.util.UUID
import javax.crypto.KeyGenerator
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Проверки реальных SQLite TEMP-триггеров и сохранения на границе сеанса. */
@RunWith(AndroidJUnit4::class)
class VaultDeviceTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val db get() = Vault.db()

    @Before fun clean() = runBlocking {
        TestVault.ensure(context)
        db.clearAllTables()
        assertTrue(Vault.current!!.persist.flush())
    }

    @After fun restore() {
        TestVault.ensure(context)
    }

    @Test fun notes_history_folders_and_links_survive_reopening() = runBlocking {
        val note = Note(id = "roundtrip", title = "private title", body = "private body", bioWrapped = "iv:wrapped-key", folderId = "folder", past = "0123456789abcdef@1")
        val folder = Folder(id = "folder", name = "private folder")
        db.withTransaction {
            db.notes().put(note)
            db.folders().put(folder)
            db.links().put(listOf(NoteLink(note.id, "target")))
            db.revisions().put(Revision(noteId = note.id, title = "old", body = "previous body", at = 1))
        }
        TestVault.reopen(context)
        assertEquals(note, db.note(note.id))
        assertEquals(folder, db.folders().byId(folder.id))
        assertEquals(listOf("target"), db.links().from(note.id))
        assertEquals("previous body", db.history(note.id).single().body)
        assertTrue(db.dirty().isEmpty())
    }

    /** Запись с полем в мегабайты уже лежит в хранилище: список папок и карточка заметки читают её короткой. */
    @Test fun stored_megabyte_fields_are_loaded_short() = runBlocking {
        val long = "а".repeat(1_500_000)
        val files = List(60_000) { "0f8a4c1e-$it-снимок.jpg" }
        db.notes().put(Note(id = "long", title = "kept", preview = long, tag = long))
        db.revisions().put(Revision(noteId = "long", title = "old", body = "previous", at = 1, media = files.joinToString(" ")))
        val folder = Json.encodeToString(Folder(id = "long", name = long)).toByteArray()
        assertTrue(Vault.current!!.persist.flush())
        Vault.current!!.space.commit(listOf(Space.Change.Put(Records.folder("long"), Records.FOLDER, folder)))
        TestVault.reopen(context)
        assertEquals(NAME_MAX, db.folders().list().single { it.id == "long" }.name.length)
        val note = db.notes().fitting("long")!!
        assertEquals("kept", note.title)
        assertEquals(TITLE_MAX, note.preview.length)
        // Имена остаются целыми: обрезанное сочли бы ничьим файлом.
        val named = db.revisions().allMedia().single().orEmpty().split(' ')
        assertTrue(named.size in 1 until files.size)
        assertEquals(files.take(named.size), named)
    }

    /** Заметку длиннее окна курсора читают кусками, и её метки — тоже целиком. */
    @Test fun tags_of_a_long_note_are_read_whole() = runBlocking {
        val tags = List(1_000) { "метка$it" }.joinToString(" ")
        db.notes().put(Note(id = "long", tag = tags, body = listOf(Block(html = "а".repeat(1_500_000))).encode()))
        assertEquals(tags, db.note("long")!!.tag)
        db.change("long") { it.copy(pinned = true) }
        assertEquals(tags, db.note("long")!!.tag)
    }

    @Test fun observer_saves_without_explicit_flush() = runBlocking {
        db.notes().put(Note(id = "automatic", title = "saved by observer"))
        withTimeout(10_000) {
            while (Vault.current!!.space.entry(Records.note("automatic")) == null) delay(50)
        }
        TestVault.reopen(context)
        assertEquals("saved by observer", db.note("automatic")!!.title)
    }

    @Test fun transaction_rollback_does_not_leave_dirty_marks() = runBlocking {
        try {
            db.withTransaction {
                db.notes().put(Note(id = "rollback"))
                throw IllegalArgumentException("rollback")
            }
        } catch (_: IllegalArgumentException) { /* ожидаемый откат SQLite */ }
        assertNull(db.note("rollback"))
        assertTrue(db.dirty().isEmpty())
        assertTrue(Vault.current!!.persist.flush())
        TestVault.reopen(context)
        assertNull(db.note("rollback"))
    }

    @Test fun deletion_and_link_only_changes_survive_reopening() = runBlocking {
        val note = Note(id = "delete")
        db.notes().put(note)
        db.notes().put(Note(id = "keep"))
        db.links().put(listOf(NoteLink("keep", "delete")))
        assertTrue(Vault.current!!.persist.flush())
        db.links().clearFrom("keep")
        db.notes().delete(note)
        TestVault.reopen(context)
        assertNull(db.note("delete"))
        assertTrue(db.links().from("keep").isEmpty())
        assertNotNull(db.note("keep"))
    }

    @Test fun moving_history_marks_both_record_owners() = runBlocking {
        db.notes().put(Note(id = "from"))
        db.notes().put(Note(id = "to"))
        db.revisions().put(Revision(noteId = "from", title = "moved", body = "old body", at = 1))
        assertTrue(Vault.current!!.persist.flush())
        db.revisions().update(db.history("from").single().copy(noteId = "to"))
        TestVault.reopen(context)
        assertTrue(db.history("from").isEmpty())
        assertEquals("moved", db.history("to").single().title)
        assertNull(Vault.current!!.space.entry(Records.revisions("from")))
    }

    @Test fun locked_database_is_unavailable_and_wrong_password_does_not_open_it() = runBlocking {
        db.notes().put(Note(id = "closed", title = "still saved"))
        val oldSession = Vault.current!!
        Vault.lock()
        assertNull(Vault.current)
        // Без сеанса настройки приватности не разрешают ничего: ни фоновых напоминаний, ни заголовков в них.
        assertFalse(Prefs(context).backgroundReminders)
        assertFalse(Prefs(context).reminderTitle)
        assertThrows(LockedException::class.java) { Vault.db() }
        assertFalse(oldSession.db.isOpen)
        assertNull(Vault.unlock(context, "wrong-secret".toCharArray()))
        assertNull(Vault.current)
        assertNotNull(Vault.unlock(context, TestVault.SECRET.toCharArray()))
        assertEquals("still saved", db.note("closed")!!.title)
        assertNotEquals(oldSession.id, Vault.current!!.id)
    }

    @Test fun wiping_payload_copy_does_not_destroy_the_live_session_keys() = runBlocking {
        val session = Vault.current!!
        val first = session.payloadCopy()
        val expected = first.kData.copyOf()
        first.wipe()
        val second = session.payloadCopy()
        try { assertArrayEquals(expected, second.kData) } finally { second.wipe(); expected.fill(0) }
        db.notes().put(Note(id = "copy"))
        TestVault.reopen(context)
        assertNotNull(db.note("copy"))
    }

    @Test fun write_failure_restores_dirty_marks_and_remains_visible_after_lock() = runBlocking {
        val session = Vault.current!!
        db.notes().put(Note(id = "durable"))
        assertTrue(session.persist.flush())
        db.notes().put(Note(id = "not-durable"))
        session.container.close()
        assertFalse(session.persist.flush())
        assertNotNull(session.persist.error.value)
        // Несохранённая настройка — такой же сбой, даже когда заметки записаны.
        db.clearDirty()
        session.persist.error.value = null
        session.prefs["hide_recents"] = "true"
        assertFalse(session.persist.flush())
        assertNotNull(session.persist.error.value)
        db.markDirty(listOf("notes" to "not-durable"))
        assertTrue(db.dirty().contains("notes" to "not-durable"))
        Vault.lock()
        assertNotNull(Vault.lastFailure.value)
        assertNull(Vault.current)
        TestVault.ensure(context)
        assertNotNull(db.note("durable"))
        assertNull(db.note("not-durable"))
    }

    @Test fun interrupted_creation_is_started_over_and_never_takes_the_place_of_a_vault() = runBlocking {
        // Процесс умер посреди создания: под рабочим именем ничего нет, и экран создания покажется снова.
        val half = File(context.filesDir, "vault.creating").apply { writeText("обрывок") }
        val existing = Vault.file(context).length()
        assertTrue(runCatching { Vault.create(context, "another-secret-1".toCharArray(), 64) }.isFailure)
        assertEquals("готовое хранилище не тронуто", existing, Vault.file(context).length())
        assertTrue(Vault.file(context).delete())
        TestVault.ensure(context)
        assertFalse(half.exists())
        assertTrue(Vault.exists(context))
    }

    @Test fun legacy_database_is_not_replaced_by_an_empty_vault() = runBlocking {
        val legacy = context.getDatabasePath("notes.db")
        check(!legacy.exists())
        legacy.parentFile!!.mkdirs()
        legacy.writeText("legacy fixture")
        val prefs = Prefs(context)
        val version = prefs.dataVersion
        prefs.dataVersion = 0
        val session = Vault.current
        try {
            assertTrue(Vault.needsMigration(context))
            assertFalse(Vault.exists(context))
            val result = runCatching { Vault.create(context, TestVault.SECRET.toCharArray(), 64) }
            assertTrue(result.exceptionOrNull() is IllegalStateException)
            assertSame(session, Vault.current)
            assertEquals("legacy fixture", legacy.readText())
        } finally {
            legacy.delete()
            prefs.dataVersion = version
        }
    }

    @Test fun damaged_record_is_reported_and_its_attachment_is_kept() = runBlocking {
        val attachment = "damaged-record.bin"
        Vault.current!!.putAttachment(attachment, 7, "fixture".byteInputStream())
        db.notes().put(Note(id = "damaged", media = attachment))
        db.notes().put(Note(id = "healthy"))
        assertTrue(Vault.current!!.persist.flush())
        val session = Vault.current!!
        session.space.entry(Records.note("damaged"))!!.blocks.forEach { session.container.randomizeBlock(it) }
        TestVault.reopen(context)
        try {
            assertEquals(setOf(Records.note("damaged")), Vault.current!!.unreadableRecords)
            assertNull(db.note("damaged"))
            assertNotNull(db.note("healthy"))
            assertNotNull(Vault.current!!.space.entry(Records.note("damaged")))
            assertTrue(dropFiles(context, listOf(attachment)).isEmpty())
            assertTrue(Vault.current!!.hasAttachment(attachment))
        } finally {
            Vault.current!!.space.del(Records.note("damaged"))
            Vault.current!!.deleteAttachments(listOf(attachment))
            TestVault.reopen(context)
        }
    }

    /** Имя лежащего вложения в чужой копии повторено тысячи раз без данных: оно читается один раз, а не на каждую запись. */
    @Test(timeout = 60_000) fun repeated_attachment_name_in_a_backup_is_read_once() {
        val vault = Vault.current!!
        val name = "repeated.bin"
        val size = 8 shl 20
        vault.putAttachment(name, size.toLong(), ByteArray(size).inputStream())
        try {
            val copy = java.io.ByteArrayOutputStream()
            // Своими руками: ZipOutputStream одного имени дважды не пишет, а разборщик читает.
            repeat(20_000) {
                val path = "media/$name".toByteArray()
                val header = java.nio.ByteBuffer.allocate(30 + path.size).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                header.putInt(0x04034B50).putShort(10).putShort(0).putShort(0).putInt(0).putInt(0).putInt(0).putInt(0)
                header.putShort(path.size.toShort()).putShort(0).put(path)
                copy.write(header.array())
            }
            // Описи заметок нет — это не копия, но прочитана она до конца.
            assertNull(runBlocking { importBackup(context, copy.toByteArray().inputStream(), null) })
            assertTrue(vault.attachmentReads(name))
        } finally {
            vault.deleteAttachments(listOf(name))
        }
    }

    /** Папка, чья запись не прочлась, не «восстанавливается» в базу, из которой её никто не запишет: об этом говорится. */
    @Test fun folder_with_a_damaged_record_is_not_restored_but_named() = runBlocking {
        db.folders().put(Folder(id = "damaged-folder", name = "Работа"))
        assertTrue(Vault.current!!.persist.flush())
        val copy = java.io.ByteArrayOutputStream()
        backupOf(Vault.current!!).use { content -> exportNotes(copy, content, password = null) { Vault.current!!.openAttachment(it) } }
        val session = Vault.current!!
        session.space.entry(Records.folder("damaged-folder"))!!.blocks.forEach { session.container.randomizeBlock(it) }
        TestVault.reopen(context)
        try {
            assertEquals(setOf(Records.folder("damaged-folder")), Vault.current!!.unreadableRecords)
            val left = mutableListOf<String>()
            assertNotNull(importBackup(context, copy.toByteArray().inputStream(), null, onFolders = { left += it }))
            assertEquals(listOf("Работа"), left)
            assertNull(db.folders().byId("damaged-folder"))
        } finally {
            Vault.current!!.space.del(Records.folder("damaged-folder"))
            TestVault.reopen(context)
        }
    }

    /** Заметка, чья запись здесь не прочлась, тоже не восстанавливается — и об этом говорится: в копии она есть. */
    @Test fun note_with_a_damaged_record_is_not_restored_but_counted() = runBlocking {
        db.notes().put(Note(id = "damaged-note", title = "Lost here"))
        db.notes().put(Note(id = "kept-note", title = "Still here"))
        assertTrue(Vault.current!!.persist.flush())
        val copy = java.io.ByteArrayOutputStream()
        backupOf(Vault.current!!).use { content -> exportNotes(copy, content, password = null) { Vault.current!!.openAttachment(it) } }
        val session = Vault.current!!
        session.space.entry(Records.note("damaged-note"))!!.blocks.forEach { session.container.randomizeBlock(it) }
        TestVault.reopen(context)
        try {
            assertEquals(setOf(Records.note("damaged-note")), Vault.current!!.unreadableRecords)
            var left = 0
            assertEquals(0, importBackup(context, copy.toByteArray().inputStream(), null, onNotes = { left = it }))
            // Целая здесь пропущена как известная — в число повреждённых она не входит.
            assertEquals(1, left)
            assertNull(db.note("damaged-note"))
        } finally {
            Vault.current!!.space.del(Records.note("damaged-note"))
            TestVault.reopen(context)
        }
    }

    /** История не прочлась, а заметка цела: новые версии ложатся рядом с ней и переживают замок, а копия напоминает о прежних. */
    @Test fun new_versions_beside_a_damaged_history_are_kept() = runBlocking {
        val id = "damaged-history"
        suspend fun save(text: String) = db.write(id, Seen(db.note(id)?.updatedAt ?: 0), revision = true) { old ->
            (old ?: Note(id = id)).copy(title = text, updatedAt = System.currentTimeMillis())
        }
        fun damage(record: String) = Vault.current!!.run { space.entry(record)!!.blocks.forEach { container.randomizeBlock(it) } }
        suspend fun titles() = db.history(id).map { it.title }.sorted()
        val own = Records.revisions(id)
        val spare = Records.revisions(id, setOf(own))
        try {
            save("a"); save("b")
            assertTrue(Vault.current!!.persist.flush())
            val copy = java.io.ByteArrayOutputStream()
            backupOf(Vault.current!!).use { content -> exportNotes(copy, content, password = null) { Vault.current!!.openAttachment(it) } }
            damage(own)
            TestVault.reopen(context)
            assertEquals(setOf(own), Vault.current!!.unreadableRecords)
            save("c")
            TestVault.reopen(context)
            assertEquals(listOf("b"), titles())
            assertNotNull("непрочитанная запись цела", Vault.current!!.space.entry(own))
            // Заметка здесь и не восстанавливается, а её прежние версии — только в копии.
            var left = 0
            assertEquals(0, importBackup(context, copy.toByteArray().inputStream(), null, onNotes = { left = it }))
            assertEquals(1, left)
            // Не прочлась и запасная.
            damage(spare)
            TestVault.reopen(context)
            save("d")
            TestVault.reopen(context)
            assertEquals(listOf("c"), titles())
            // Стёртая история не возвращается.
            db.revisions().forget(id)
            TestVault.reopen(context)
            assertEquals(emptyList<String>(), titles())
        } finally {
            db.revisions().forget(id)
            db.note(id)?.let { db.notes().delete(it) }
            Vault.current!!.persist.flush()
            listOf(own, spare).forEach { Vault.current!!.space.del(it) }
            TestVault.reopen(context)
        }
    }

    /** Запись, которая не прочлась и снова читается, могла отдать номер своей версии другой: хранилище всё равно открывается. */
    @Test fun repeated_version_number_does_not_lock_the_vault() = runBlocking {
        val id = "twice"
        val records = listOf(Records.revisions(id), Records.revisions(id, setOf(Records.revisions(id))))
        db.notes().put(Note(id = id))
        assertTrue(Vault.current!!.persist.flush())
        records.forEachIndexed { index, record ->
            val versions = listOf(Revision(id = 1, noteId = id, title = "v$index", body = "", at = 1L + index))
            Vault.current!!.space.put(record, Records.REVISIONS, json.encodeToString(versions).toByteArray())
        }
        try {
            TestVault.reopen(context)
            assertEquals(listOf("v0", "v1"), db.history(id).map { it.title }.sorted())
        } finally {
            records.forEach { Vault.current!!.space.del(it) }
            Vault.current!!.space.del(Records.note(id))
            TestVault.reopen(context)
        }
    }

    @Test fun lost_attachment_is_reported_at_opening() = runBlocking {
        val session = Vault.current!!
        assertFalse(session.damaged)
        session.putAttachment("lost.bin", 7, "fixture".byteInputStream())
        session.space.entry(Records.attachment("lost.bin"))!!.blocks.forEach { session.container.randomizeBlock(it) }
        TestVault.reopen(context)
        try {
            // Заметки целы, а вложения не прочесть: узнать об этом можно только из скраба при открытии.
            assertTrue(Vault.current!!.unreadableRecords.isEmpty())
            assertTrue(Vault.current!!.damaged)
        } finally {
            Vault.current!!.deleteAttachments(listOf("lost.bin"))
            TestVault.reopen(context)
        }
        assertFalse(Vault.current!!.damaged)
    }

    /** Ищет [needle] в содержимом всех файлов под [root]; контейнер и зашифрованные временные файлы его содержать не должны. */
    private fun anyFileContains(root: File, needle: ByteArray): Boolean = root.walkTopDown().filter { it.isFile }.any { file ->
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return@any false
        (0..bytes.size - needle.size).any { at -> needle.indices.all { bytes[at + it] == needle[it] } }
    }

    @Test fun attachment_streams_through_the_container_and_a_proxy_descriptor() = runBlocking {
        val session = Vault.current!!
        val bytes = ByteArray(300_000) { (it * 13 + it / 7).toByte() }
        session.putAttachment("big.bin", bytes.size.toLong(), bytes.inputStream())
        assertEquals(bytes.size.toLong(), session.attachmentLength("big.bin"))
        assertArrayEquals(bytes, session.openAttachment("big.bin")!!.use { it.readBytes() })
        // Произвольный доступ через proxy-дескриптор — так читают проигрыватель и чужой просмотрщик.
        val fd = ProxyFd.read(context, RecordSource(session.openAttachment("big.bin")!!))
        FileInputStream(fd.fileDescriptor).use { input ->
            input.channel.position(100_000)
            val part = ByteArray(1000)
            var read = 0
            while (read < part.size) read += input.read(part, read, part.size - read).also { assertTrue(it > 0) }
            assertArrayEquals(bytes.copyOfRange(100_000, 101_000), part)
        }
        fd.close()
        // Открытого текста на диске нет: ни в files/, ни в cache/.
        val needle = bytes.copyOfRange(2_000, 2_064)
        assertFalse(anyFileContains(context.filesDir, needle))
        assertFalse(anyFileContains(context.cacheDir, needle))
        TestVault.reopen(context)
        assertArrayEquals(bytes, Vault.current!!.openAttachment("big.bin")!!.use { it.readBytes() })
        Vault.current!!.deleteAttachments(listOf("big.bin"))
        assertFalse(Vault.current!!.hasAttachment("big.bin"))
    }

    @Test fun ephemeral_file_gives_random_access_without_plaintext_on_disk() {
        val data = ByteArray(70_000) { (it * 7).toByte() }
        val before = EphemeralFile.dir(context).list().orEmpty().toSet()
        val file = EphemeralFile(context)
        try {
            file.write(0, data, 0, data.size)
            // Дописывание в середину — так запись MPEG-4 правит заголовок.
            val patch = ByteArray(16) { 0x5A }
            file.write(100, patch, 0, patch.size)
            val expected = data.copyOf().also { patch.copyInto(it, 100) }
            val out = ByteArray(data.size)
            assertEquals(data.size, file.read(0, out, 0, out.size))
            assertArrayEquals(expected, out)
            val fd = file.fd(context)
            assertArrayEquals(expected, FileInputStream(fd.fileDescriptor).use { it.readBytes() })
            fd.close()
            assertFalse(anyFileContains(context.cacheDir, data.copyOfRange(1_000, 1_064)))
            // Запись дальше конца: пропущенное читается нулями, как в обычном файле.
            file.write(data.size + 100_000L, patch, 0, patch.size)
            val gap = ByteArray(100_000)
            assertEquals(gap.size, file.read(data.size.toLong(), gap, 0, gap.size))
            assertArrayEquals(ByteArray(gap.size), gap)
        } finally {
            file.close()
        }
        assertEquals(before, EphemeralFile.dir(context).list().orEmpty().toSet())
    }

    /** Очередь и подписи — пустыми: записей тест не оставляет ни следующему, ни открытию хранилища. */
    private fun clearAlarms(): Boolean = Alarms.save(context, emptyList()) and Alarms.titles(context) { it.clear() }

    /** Токен не из открытого пространства — путь закрытого хранилища; случайный — системе он незнаком. */
    private fun foreignToken() = UUID.randomUUID().toString().replace("-", "")

    @Test fun alarm_queue_and_titles_are_written_apart_and_keep_page_size() {
        val queue = File(context.filesDir, "alarms")
        val titles = File(context.filesDir, "alarm_titles")
        try {
            assertTrue(clearAlarms())
            val empty = queue.length()
            assertEquals(0L, (empty - 12 - 16) % 4096)
            assertEquals(0L, (titles.length() - 12 - 16) % 4096)
            assertTrue(Alarms.put(context, Alarms.Entry("t1", at = 5)))
            assertTrue(Alarms.put(context, Alarms.Entry("p1", lat = 1.0, lon = 2.0, radius = 10f)))
            assertEquals(empty, queue.length())
            assertEquals(setOf("t1", "p1"), Alarms.load(context)!!.map { it.token }.toSet())
            // Заголовка в очереди не бывает, даже если его принесли: save его срезает, а подписей сам не пишет.
            assertTrue(
                Alarms.save(
                    context,
                    listOf(
                        Alarms.Entry("t1", at = 5, title = "Call"),
                        Alarms.Entry("p1", lat = 1.0, lon = 2.0, radius = 10f, title = "Shop"),
                    ),
                )
            )
            assertTrue(Alarms.load(context)!!.all { it.title == null })
            assertNull(Alarms.title(context, "t1"))
            assertNull(Alarms.title(context, "p1"))
            // Подписи пишутся сами по себе: токен, время и заголовок, без координат, тем же размером страниц.
            assertTrue(Alarms.putTitle(context, "t1", 5, "Call"))
            assertTrue(Alarms.putTitle(context, "p1", 0, "Shop"))
            assertEquals(5L, Alarms.title(context, "t1")!!.at)
            Alarms.title(context, "p1")!!.let {
                assertEquals("Shop", it.title)
                assertEquals(0L, it.at)
                assertEquals(0f, it.radius, 0f)
                assertEquals(0.0, it.lat, 0.0)
            }
            assertEquals(0L, (titles.length() - 12 - 16) % 4096)
            assertNull(Alarms.get(context, "p1")!!.title)
            // null снимает подпись, а напоминание остаётся.
            assertTrue(Alarms.putTitle(context, "t1", 5, null))
            assertNull(Alarms.title(context, "t1"))
            assertNotNull(Alarms.get(context, "t1"))
            // ensure заводит пропавший файл, а живую очередь только читает. Подписи из очереди не выводятся:
            // пропавшие начинаются пустыми.
            val sealed = queue.readBytes()
            assertTrue(titles.delete())
            Alarms.ensure(context)
            assertArrayEquals(sealed, queue.readBytes())
            assertTrue(titles.exists())
            assertEquals(0L, (titles.length() - 12 - 16) % 4096)
            assertNull(Alarms.title(context, "p1"))
            assertTrue(queue.delete())
            Alarms.ensure(context)
            assertEquals(empty, queue.length())
            assertEquals(emptyList<Alarms.Entry>(), Alarms.load(context))
            // remove снимает и подпись, и запись очереди.
            assertTrue(Alarms.put(context, Alarms.Entry("t2", at = 7)))
            assertTrue(Alarms.putTitle(context, "t2", 7, "Later"))
            // Сработавшее снимает себя, а не то, на что его тем временем переставили.
            assertTrue(Alarms.remove(context, "t2", until = 6))
            assertNotNull(Alarms.get(context, "t2"))
            assertEquals("Later", Alarms.title(context, "t2")?.title)
            assertTrue(Alarms.remove(context, "t2", until = 7))
            assertNull(Alarms.get(context, "t2"))
            assertNull(Alarms.title(context, "t2"))
        } finally {
            clearAlarms()
        }
    }

    @Test fun alarm_queue_and_titles_start_over_when_the_key_is_gone_or_the_file_is_damaged() {
        val file = File(context.filesDir, "alarms")
        val titles = File(context.filesDir, "alarm_titles")
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        try {
            assertTrue(Alarms.put(context, Alarms.Entry("before", at = 5)))
            store.deleteEntry("vault_alarms")
            // Ключа нет и на повторных проверках — файл не откроет ничто: пустая очередь под новым ключом, а не null навсегда.
            assertEquals(emptyList<Alarms.Entry>(), Alarms.load(context))
            assertTrue(Alarms.put(context, Alarms.Entry("after", at = 6)))
            assertEquals(6L, Alarms.get(context, "after")!!.at)
            assertNull(Alarms.get(context, "before"))
            // Испорченный файл заменяет и ensure — так мёртвая очередь оживает при открытии хранилища.
            val garbage = ByteArray(file.length().toInt()) { 7 }
            file.writeBytes(garbage)
            Alarms.ensure(context)
            assertFalse(garbage.contentEquals(file.readBytes()))
            assertEquals(emptyList<Alarms.Entry>(), Alarms.load(context))
            // Обрывок короче nonce и тега — тоже, и размер снова кратен странице.
            file.writeBytes(ByteArray(10))
            assertEquals(emptyList<Alarms.Entry>(), Alarms.load(context))
            assertEquals(0L, (file.length() - 12 - 16) % 4096)
            // Подписи — так же. Ключа нет: title отвечает null и сам ничего не заводит, а следующая запись начинает
            // подписи заново под новым ключом — прежние потеряны, новые читаются.
            assertTrue(Alarms.putTitle(context, "before", 5, "Old"))
            store.deleteEntry("vault_alarm_titles")
            assertNull(Alarms.title(context, "before"))
            assertFalse(store.containsAlias("vault_alarm_titles"))
            assertTrue(Alarms.putTitle(context, "after", 6, "New"))
            assertEquals("New", Alarms.title(context, "after")?.title)
            assertNull(Alarms.title(context, "before"))
            // Испорченные подписи не открыть ничем — тоже заново; обрывок заменяет и ensure.
            titles.writeBytes(ByteArray(titles.length().toInt()) { 7 })
            assertNull(Alarms.title(context, "after"))
            assertTrue(Alarms.putTitle(context, "again", 7, "Again"))
            assertEquals("Again", Alarms.title(context, "again")?.title)
            assertNull(Alarms.title(context, "after"))
            titles.writeBytes(ByteArray(10))
            Alarms.ensure(context)
            assertEquals(0L, (titles.length() - 12 - 16) % 4096)
            assertNull(Alarms.title(context, "again"))
        } finally {
            clearAlarms()
        }
    }

    @Test fun alarm_queue_survives_a_key_lookup_that_misses_for_a_moment() {
        val file = File(context.filesDir, "alarms")
        assertTrue(Alarms.save(context, listOf(Alarms.Entry("kept", at = 5))))
        val sealed = file.readBytes()
        val real = Alarms.lookup
        var calls = 0
        try {
            // keystore2 на своём сбое отвечает «ключа нет»: первый поиск промахивается, повторный находит ключ — им
            // очередь и читается: иначе один сбой давал бы «не прочесть» каждому, кому она нужна…
            Alarms.lookup = { if (calls++ == 0) null else real() }
            assertEquals(5L, Alarms.load(context)!!.single { it.token == "kept" }.at)
            // …или Keystore падает сам. Ни то, ни другое не повод заводить новый ключ и обнулять очередь.
            calls = 0
            Alarms.lookup = { if (calls++ == 0) null else throw ProviderException("keystore2 перезапускается") }
            assertNull(Alarms.load(context))
            // …или ожил ровно к записи пустой очереди — после первого поиска и трёх перепроверок. Пустая под
            // найденным ключом стёрла бы живую очередь.
            calls = 0
            Alarms.lookup = { if (calls++ < 4) null else real() }
            assertNull(Alarms.load(context))
            assertArrayEquals(sealed, file.readBytes())
            // Запись повторяет чтение: ключ ожил ко второй попытке — и правка ложится в живую очередь, а не в пустую.
            calls = 0
            Alarms.lookup = { if (calls++ < 4) null else real() }
            assertTrue(Alarms.put(context, Alarms.Entry("added", at = 6)))
        } finally {
            Alarms.lookup = real
        }
        // Чтение ключа не заменило: прежняя очередь цела и открывается, а правка в неё легла.
        assertEquals(5L, Alarms.get(context, "kept")!!.at)
        assertEquals(6L, Alarms.get(context, "added")!!.at)
        assertTrue(Alarms.save(context, emptyList()))
    }

    @Test fun erased_notes_leave_the_queue_and_the_titles_under_both_tokens() {
        val session = Vault.current!!
        val time = session.token("erased")
        val place = session.placeToken("erased")
        val kept = session.token("kept")
        val at = System.currentTimeMillis() + 600_000
        try {
            assertTrue(Alarms.put(context, Alarms.Entry(time, at = at)))
            assertTrue(Alarms.put(context, Alarms.Entry(place, lat = 1.0, lon = 2.0, radius = 10f)))
            assertTrue(Alarms.put(context, Alarms.Entry(kept, at = at)))
            assertTrue(Alarms.putTitle(context, time, at, "Erased"))
            assertTrue(Alarms.putTitle(context, place, 0, "Erased"))
            assertTrue(Alarms.putTitle(context, kept, at, "Kept"))
            Remind.cancelNotes(context, listOf("erased"))
            assertNull(Alarms.get(context, time))
            assertNull(Alarms.get(context, place))
            assertNull(Alarms.title(context, time))
            assertNull(Alarms.title(context, place))
            assertNotNull(Alarms.get(context, kept))
            assertEquals("Kept", Alarms.title(context, kept)?.title)
        } finally {
            clearAlarms()
        }
    }

    @Test fun protected_note_loses_its_titles_and_keeps_its_reminders() = runBlocking {
        val session = Vault.current!!
        val time = session.token("guarded")
        val place = session.placeToken("guarded")
        val other = session.token("open")
        val file = File(context.filesDir, "alarms")
        try {
            assertTrue(
                Alarms.save(
                    context,
                    listOf(
                        Alarms.Entry(time, at = 1_000),
                        Alarms.Entry(place, lat = 1.0, lon = 2.0, radius = 10f),
                        Alarms.Entry(other, at = 2_000),
                    ),
                )
            )
            assertTrue(Alarms.putTitle(context, time, 1_000, "Meet lawyer"))
            assertTrue(Alarms.putTitle(context, place, 0, "Meet lawyer"))
            assertTrue(Alarms.putTitle(context, other, 2_000, "Open"))
            val sealed = file.readBytes()
            // Заметку защитили: обе её подписи уходят, чужая не тронута. Очереди заголовок не нужен, и она та же
            // до байта: время и место на месте.
            Remind.retitle(context, "guarded")
            assertNull(Alarms.title(context, time))
            assertNull(Alarms.title(context, place))
            assertEquals("Open", Alarms.title(context, other)?.title)
            assertArrayEquals(sealed, file.readBytes())
            val queue = Alarms.load(context)!!.associateBy { it.token }
            assertEquals(1_000L, queue.getValue(time).at)
            assertEquals(10f, queue.getValue(place).radius, 0f)
            assertEquals(2.0, queue.getValue(place).lon, 0.0)
        } finally {
            clearAlarms()
        }
    }

    /**
     * Телефон заперт: ключ очереди — только для разблокированного, и Cipher.init падает. Здесь то же даёт ключ под тем
     * же именем, которым GCM не расшифровать: очередь не прочесть, хотя записи в ней есть.
     */
    private fun breakQueueKey() {
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry("vault_alarms")
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder("vault_alarms", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_CBC)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_PKCS7)
                    .build(),
            )
            generateKey()
        }
    }

    /** Телефон снова разблокирован: подменный ключ — прочь, пустая очередь заводит настоящий. */
    private fun restoreQueueKey(): Boolean {
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry("vault_alarms")
        return Alarms.save(context, emptyList())
    }

    @Test fun protected_note_loses_its_titles_even_while_the_queue_is_unreadable() = runBlocking {
        val session = Vault.current!!
        val time = session.token("guarded")
        val place = session.placeToken("guarded")
        val other = session.token("open")
        val file = File(context.filesDir, "alarms")
        assertTrue(Alarms.save(context, listOf(Alarms.Entry(time, at = 1_000), Alarms.Entry(place, lat = 1.0, lon = 2.0, radius = 10f))))
        assertTrue(Alarms.putTitle(context, time, 1_000, "Meet lawyer"))
        assertTrue(Alarms.putTitle(context, place, 0, "Meet lawyer"))
        assertTrue(Alarms.putTitle(context, other, 2_000, "Open"))
        val sealed = file.readBytes()
        breakQueueKey()
        try {
            assertNull(Alarms.load(context))
            // Защитили, пока телефон заперт: подписи под своим ключом пишутся и тогда — обе её уходят сразу, а не с
            // разблокировкой, — а очередь, которую не прочесть, не тронута.
            Remind.retitle(context, "guarded")
            assertNull(Alarms.title(context, time))
            assertNull(Alarms.title(context, place))
            assertEquals("Open", Alarms.title(context, other)?.title)
            assertArrayEquals(sealed, file.readBytes())
        } finally {
            restoreQueueKey()
            clearAlarms()
        }
    }

    /** Шторка обновляется не сразу: условие ждём до пяти секунд. */
    private suspend fun eventually(condition: () -> Boolean): Boolean =
        withTimeoutOrNull(5_000) { while (!condition()) delay(50); true } ?: false

    private val notifications get() = context.getSystemService(NotificationManager::class.java)

    private fun allowNotifications() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            InstrumentationRegistry.getInstrumentation().uiAutomation
                .grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun shown(token: String) = notifications.activeNotifications.any { it.id == token.hashCode() }

    /** Заголовок показанной карточки: у нейтральной — только «Напоминание». */
    private fun titleOf(token: String): String? = notifications.activeNotifications.firstOrNull { it.id == token.hashCode() }
        ?.notification?.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()

    /**
     * Есть ли PendingIntent геозоны с этим токеном. Его заводит и [Place.unregister]: для токена, которого система
     * не знала, по нему видно, снимали ли геозону.
     */
    private fun watched(token: String) = PendingIntent.getBroadcast(
        context,
        token.hashCode(),
        Intent(context, Place.Entered::class.java).setAction("place-$token"),
        PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_MUTABLE,
    ) != null

    /** То же для будильника: его PendingIntent заводит и снятие будильника, которого система не знала. */
    private fun alarmed(token: String) = PendingIntent.getBroadcast(
        context,
        token.hashCode(),
        Intent(context, Remind.Alarm::class.java).setAction(token),
        PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
    ) != null

    @Test fun place_card_shown_while_closed_goes_away_with_the_reminder() = runBlocking {
        val session = Vault.current!!
        allowNotifications()
        val time = session.token("gone")
        val place = session.placeToken("gone")
        // Геозона при закрытом хранилище заметки не знает и показывает карточку под токеном места.
        Remind.show(context, place, null)
        assumeTrue("уведомления здесь не показываются", eventually { shown(place) })
        Place.cancel(context, "gone")
        assertTrue(eventually { !shown(place) })
        // Стёртая насовсем — обе карточки, и по времени, и по месту.
        Remind.show(context, time, null)
        Remind.show(context, place, null)
        assertTrue(eventually { shown(time) && shown(place) })
        Remind.cancelNotes(context, listOf("gone"))
        assertTrue(eventually { !shown(time) && !shown(place) })
        // Защищённая: прежние карточки называют её в шторке — уходят обе.
        Remind.show(context, time, "Title")
        Remind.show(context, place, "Title")
        assertTrue(eventually { shown(time) && shown(place) })
        Remind.dismiss(context, "gone")
        assertTrue(eventually { !shown(time) && !shown(place) })
        // Стираемое пространство уносит карточки всех своих заметок — и той, чьё напоминание уже снялось.
        db.notes().put(Note(id = "gone"))
        Remind.show(context, time, "Title")
        Remind.show(context, place, null)
        assertTrue(eventually { shown(time) && shown(place) })
        Remind.forget(context, session)
        assertTrue(eventually { !shown(time) && !shown(place) })
    }

    /**
     * Очередь не прочесть, как на запертом телефоне ([breakQueueKey]), а подписи под своим ключом читаются: запись
     * с подписью называет заметку, без неё — нейтральное «Напоминание». Очередь прочлась, а записи нет (её сбросили) —
     * тоже нейтральное, а не тишина (F-30).
     */
    @Test fun unreadable_queue_shows_cards_by_titles_and_keeps_the_reminder() = runBlocking {
        allowNotifications()
        val neutral = context.getString(R.string.reminder_neutral)
        val time = foreignToken()
        val place = foreignToken()
        val file = File(context.filesDir, "alarms")
        val at = System.currentTimeMillis() + 600_000
        assertTrue(Alarms.save(context, listOf(Alarms.Entry(time, at = at), Alarms.Entry(place, lat = 1.0, lon = 2.0, radius = 10f))))
        assertTrue(Alarms.putTitle(context, time, at, "Meet lawyer"))
        val sealed = file.readBytes()
        breakQueueKey()
        try {
            assertNull(Alarms.load(context))
            Remind.fire(context, time, now = at)
            Place.entered(context, place)
            // Очередь как была: будильник своё отработал, запись дождётся открытия пространства. Подпись — тоже.
            assertArrayEquals(sealed, file.readBytes())
            assertFalse("геозону сняли, не прочтя очереди", watched(place))
            assertEquals("Meet lawyer", Alarms.title(context, time)?.title)
            if (eventually { shown(time) && shown(place) }) {
                assertEquals(Remind.label(context, at, "Meet lawyer"), titleOf(time))
                assertEquals(neutral, titleOf(place))
            }
            // Обрывок, который не откроет ничто, а пустая очередь на его место не записалась: тоже «неизвестно».
            file.writeBytes(ByteArray(10))
            assertNull(Alarms.load(context))
            assertEquals(10L, file.length())
        } finally {
            assertTrue(restoreQueueKey())
        }
        try {
            // Прочтённая очередь без такой записи — другое дело: геозона пережила своё и снимается, а будильник после
            // сброса очереди (пространство закрыто) — нейтральная карточка вместо тишины, без заголовка и текста, и
            // подпись ему больше не нужна.
            Place.entered(context, place)
            assertTrue(watched(place))
            Remind.fire(context, time, now = at)
            assertNull(Alarms.title(context, time))
            assumeTrue("уведомления здесь не показываются", eventually { shown(time) && shown(place) })
            assertTrue(eventually { titleOf(time) == neutral })
            assertNull(notifications.activeNotifications.first { it.id == time.hashCode() }.notification.extras.getCharSequence(Notification.EXTRA_TEXT))
        } finally {
            notifications.cancel(time.hashCode())
            notifications.cancel(place.hashCode())
            clearAlarms()
        }
    }

    /** Время прошло на выключенном телефоне: загрузка показывает карточку и снимает запись, а будущее заводит заново. */
    @Test fun reminder_due_while_the_phone_was_off_is_shown_after_boot() = runBlocking {
        allowNotifications()
        val past = foreignToken()
        val next = foreignToken()
        val at = System.currentTimeMillis() - 60_000
        try {
            assertTrue(Alarms.save(context, listOf(Alarms.Entry(past, at = at), Alarms.Entry(next, at = at + 660_000))))
            assertTrue(Alarms.putTitle(context, past, at, "Meet lawyer"))
            assertTrue(Remind.restoreAll(context))
            assertEquals(listOf(next), Alarms.load(context)!!.map { it.token })
            assertNull(Alarms.title(context, past))
            assertTrue(alarmed(next))
            assumeTrue("уведомления здесь не показываются", eventually { shown(past) })
            assertEquals(Remind.label(context, at, "Meet lawyer"), titleOf(past))
            assertFalse("будущее показано раньше времени", shown(next))
            // Снятая карточка второй раз не приходит.
            notifications.cancel(past.hashCode())
            assertTrue(eventually { !shown(past) })
            assertTrue(Remind.restoreAll(context))
            delay(500)
            assertFalse(shown(past))
        } finally {
            notifications.cancel(past.hashCode())
            Remind.wipe(context)
            Alarms.ensure(context)
        }
    }

    /** «Забыли пароль»: стёртое хранилище не оставляет ни очереди, ни подписей, ни карточек, ни будильников. */
    @Test fun vault_reset_wipes_the_queue_the_titles_the_cards_and_the_registrations() = runBlocking {
        allowNotifications()
        val queue = File(context.filesDir, "alarms")
        val titles = File(context.filesDir, "alarm_titles")
        val time = foreignToken()
        val place = foreignToken()
        val at = System.currentTimeMillis() + 600_000
        try {
            assertTrue(Alarms.save(context, listOf(Alarms.Entry(time, at = at), Alarms.Entry(place, lat = 1.0, lon = 2.0, radius = 10f))))
            assertTrue(Alarms.putTitle(context, time, at, "Meet lawyer"))
            assertTrue(Alarms.putTitle(context, place, 0, "Clinic"))
            Remind.show(context, time, Remind.label(context, at, "Meet lawyer"))
            val carded = eventually { shown(time) }
            assertFalse(alarmed(time))
            assertFalse(watched(place))
            // Keystore не ответил на первое чтение очереди.
            val real = Alarms.lookup
            var calls = 0
            Alarms.lookup = { if (calls++ < 4) null else real() }
            try {
                Remind.wipe(context)
            } finally {
                Alarms.lookup = real
            }
            assertFalse(queue.exists())
            assertFalse(titles.exists())
            // Геозону без разрешения на местоположение не завести, но снимают её по токену из очереди, как и будильник.
            assertTrue(watched(place))
            assertTrue(alarmed(time))
            if (carded) assertTrue(eventually { !shown(time) })
        } finally {
            notifications.cancel(time.hashCode())
            Alarms.ensure(context)
        }
        // Новое хранилище начинает с пустых файлов того же размера.
        assertEquals(emptyList<Alarms.Entry>(), Alarms.load(context))
        assertNull(Alarms.title(context, time))
        assertEquals(0L, (queue.length() - 12 - 16) % 4096)
        assertEquals(0L, (titles.length() - 12 - 16) % 4096)
    }

    @Test fun card_of_an_open_note_goes_under_the_token_of_what_went_off() = runBlocking {
        allowNotifications()
        val session = Vault.current!!
        val titled = session.prefs["reminder_title"]
        session.prefs["reminder_title"] = null
        val at = System.currentTimeMillis() + 600_000
        val note = Note(id = "card", title = "Shop", preview = "milk", remindAt = at, placeLat = 1.0, placeLon = 2.0, placeRadius = 150f)
        val time = session.token(note.id)
        val place = session.placeToken(note.id)
        try {
            // Место — под токеном места, как карточка геозоны при закрытом хранилище.
            Remind.showNote(context, session, note, place = true)
            assumeTrue("уведомления здесь не показываются", eventually { shown(place) })
            assertFalse(shown(time))
            assertEquals(Remind.label(context, 0, "Shop"), titleOf(place))
            // Время — под своим.
            Remind.showNote(context, session, note)
            assertTrue(eventually { shown(time) })
            assertEquals(Remind.label(context, at, "Shop"), titleOf(time))
            // Настройка обещает время и заголовок — текста заметки в карточке нет.
            assertNull(notifications.activeNotifications.first { it.id == time.hashCode() }.notification.extras.getCharSequence(Notification.EXTRA_TEXT))
            // Снятое место гасит свою карточку, а не карточку времени.
            Place.cancel(context, note.id)
            assertTrue(eventually { !shown(place) })
            assertTrue(shown(time))
        } finally {
            notifications.cancel(time.hashCode())
            notifications.cancel(place.hashCode())
            session.prefs["reminder_title"] = titled
        }
    }

    @Test fun detailed_label_names_the_time_or_the_place() {
        val noon = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, 12); set(Calendar.MINUTE, 0) }.timeInMillis
        val today = context.getString(R.string.reminder_at, DateUtils.formatDateTime(context, noon, DateUtils.FORMAT_SHOW_TIME), "Call")
        assertEquals(today, Remind.label(context, noon, "Call"))
        assertEquals(context.getString(R.string.reminder_place, "Shop"), Remind.label(context, 0, "Shop"))
        // Вчерашнее — с датой: пропущенное не выдаёт себя за сегодняшнее.
        assertNotEquals(today, Remind.label(context, noon - DateUtils.DAY_IN_MILLIS, "Call"))
        assertNull(Remind.label(context, Alarms.Entry("t", at = noon)))
    }

    @Test fun legacy_geofence_goes_away_on_its_first_delivery() = runBlocking {
        val id = UUID.randomUUID().toString()
        // Так заводил геозону Place.pending прежней версии: действие и код запроса — по идентификатору заметки.
        val legacy = PendingIntent.getBroadcast(
            context,
            id.hashCode(),
            Intent(context, Place.Entered::class.java).setAction("place-$id").putExtra("note", id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
        )
        fun alive() = PendingIntent.getBroadcast(
            context,
            id.hashCode(),
            Intent(context, Place.Entered::class.java).setAction("place-$id"),
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_MUTABLE,
        ) != null
        assertTrue(alive())
        try {
            // Система доставляет его с признаком входа и без токена: приёмник снимает его и ничего не показывает.
            legacy.send(context, 0, Intent().putExtra(LocationManager.KEY_PROXIMITY_ENTERING, true))
            assertTrue(eventually { !alive() })
        } finally {
            legacy.cancel()
        }
    }

    @Test fun deleted_space_takes_along_the_reminders_of_its_damaged_notes() = runBlocking {
        val session = Vault.current!!
        // Пространство нулевого уровня разрешает всё: записи повреждённой заметки открытие не трогает.
        session.prefs["background_reminders"] = null
        session.prefs["reminder_title"] = null
        db.notes().put(Note(id = "damaged-place"))
        assertTrue(session.persist.flush())
        val time = session.token("damaged-place")
        val place = session.placeToken("damaged-place")
        // Записи очереди и подпись с прошлого открытия, когда запись заметки ещё читалась.
        assertTrue(Alarms.put(context, Alarms.Entry(time, at = System.currentTimeMillis() + 600_000)))
        assertTrue(Alarms.put(context, Alarms.Entry(place, lat = 1.0, lon = 2.0, radius = 10f)))
        assertTrue(Alarms.putTitle(context, place, 0, "Clinic"))
        session.space.entry(Records.note("damaged-place"))!!.blocks.forEach { session.container.randomizeBlock(it) }
        TestVault.reopen(context)
        try {
            assertTrue(Records.note("damaged-place") in Vault.current!!.unreadableRecords)
            assertNotNull(Alarms.get(context, place))
            assertEquals("Clinic", Alarms.title(context, place)?.title)
            // В базе заметки нет, а её токены пространство ещё вычисляет; после стирания — уже ничто.
            Remind.forget(context, Vault.current!!)
            assertNull(Alarms.get(context, time))
            assertNull(Alarms.get(context, place))
            assertNull(Alarms.title(context, place))
        } finally {
            Vault.current!!.space.del(Records.note("damaged-place"))
            clearAlarms()
            TestVault.reopen(context)
        }
    }

    @Test fun sync_drops_entries_of_damaged_notes_once_the_space_forbids_them() = runBlocking {
        val session = Vault.current!!
        // Пространство нулевого уровня разрешает всё: пересобрать записи не из чего, и открытие их не трогает.
        session.prefs["background_reminders"] = null
        session.prefs["reminder_title"] = null
        // Своё имя на каждый прогон: будильника и геозоны с такими токенами система не знала, и их PendingIntent
        // заводит только снятие.
        val id = "damaged-${UUID.randomUUID()}"
        db.notes().put(Note(id = id))
        assertTrue(session.persist.flush())
        val time = session.token(id)
        val place = session.placeToken(id)
        val at = System.currentTimeMillis() + 600_000
        // Записи и подписи с прошлого открытия, когда запись заметки ещё читалась.
        assertTrue(Alarms.put(context, Alarms.Entry(time, at = at)))
        assertTrue(Alarms.put(context, Alarms.Entry(place, lat = 1.0, lon = 2.0, radius = 10f)))
        assertTrue(Alarms.putTitle(context, time, at, "Clinic"))
        assertTrue(Alarms.putTitle(context, place, 0, "Clinic"))
        session.space.entry(Records.note(id))!!.blocks.forEach { session.container.randomizeBlock(it) }
        TestVault.reopen(context)
        try {
            val vault = Vault.current!!
            assertTrue(Records.note(id) in vault.unreadableRecords)
            assertEquals("Clinic", Alarms.title(context, time)?.title)
            assertEquals("Clinic", Alarms.title(context, place)?.title)
            // Детализированные выключили: подписи уходят — их читают и с запертого телефона, — а очередь остаётся.
            vault.prefs["reminder_title"] = "false"
            Remind.sync(context, vault)
            assertNull(Alarms.title(context, time))
            assertNull(Alarms.title(context, place))
            assertEquals(at, Alarms.get(context, time)?.at)
            assertNotNull(Alarms.get(context, place))
            assertFalse("будильник сняли, хотя фоновые напоминания разрешены", alarmed(time))
            assertFalse("геозону сняли, хотя фоновые напоминания разрешены", watched(place))
            // Выключили и фоновые: уходят и записи очереди, а будильник и геозона снимаются по токенам.
            vault.prefs["background_reminders"] = "false"
            Remind.sync(context, vault)
            assertNull(Alarms.get(context, time))
            assertNull(Alarms.get(context, place))
            assertTrue(alarmed(time))
            assertTrue(watched(place))
        } finally {
            Vault.current!!.prefs["reminder_title"] = null
            Vault.current!!.prefs["background_reminders"] = null
            Vault.current!!.space.del(Records.note(id))
            clearAlarms()
            TestVault.reopen(context)
        }
    }

    @Test fun reminders_of_the_open_space_are_registered_by_token() = runBlocking {
        val session = Vault.current!!
        Prefs(context).backgroundReminders = true
        Prefs(context).reminderTitle = true
        val now = System.currentTimeMillis()
        val note = Note(id = "soon", title = "Call", remindAt = now + 60_000)
        db.notes().put(note)
        Remind.set(context, note)
        val token = session.token("soon")
        // В очереди — токен и время; заголовок — только в подписях.
        assertEquals(now + 60_000, Alarms.get(context, token)!!.at)
        assertNull(Alarms.get(context, token)!!.title)
        assertEquals("Call", Alarms.title(context, token)?.title)
        assertEquals(now + 60_000, Alarms.title(context, token)?.at)
        // Детализированные напоминания выключены: подписи нет, а напоминание в очереди осталось.
        Prefs(context).reminderTitle = false
        Remind.set(context, note)
        assertNotNull(Alarms.get(context, token))
        assertNull(Alarms.title(context, token))
        Prefs(context).reminderTitle = true
        assertEquals("soon", session.noteIdOf(token))
        assertNull(session.noteIdOf("0123456789abcdef0123456789abcdef"))
        Remind.cancel(context, "soon")
        assertNull(Alarms.get(context, token))
        assertNull(Alarms.title(context, token))
        // У пространства с фоновыми напоминаниями прошедшее при открытии считается сработавшим (его показал
        // будильник) и ждёт наверху списка, а будущее — снова в очереди и в подписях.
        db.notes().put(note.copy(remindAt = now - 1_000))
        db.notes().put(Note(id = "later", title = "Later", remindAt = now + 600_000))
        assertTrue(session.persist.flush())
        TestVault.reopen(context)
        try {
            assertEquals(0L, db.note("soon")!!.remindAt)
            assertEquals(now - 1_000, db.alerts().of("soon")?.at)
            val later = Vault.current!!.token("later")
            assertEquals(now + 600_000, Alarms.get(context, later)!!.at)
            assertNull(Alarms.get(context, later)!!.title)
            assertEquals("Later", Alarms.title(context, later)?.title)
        } finally {
            Remind.cancel(context, "later")
            db.note("later")?.let { db.notes().delete(it) }
            Vault.current!!.persist.flush()
            clearAlarms()
        }
    }

    /** Восстановленные заметки напоминают сразу, а не со следующего открытия; заметка в корзине — нет. */
    @Test fun restored_notes_get_their_reminders_without_reopening() = runBlocking {
        val session = Vault.current!!
        // Пространство нулевого уровня: фоновые напоминания по умолчанию разрешены.
        session.prefs["background_reminders"] = null
        val id = "restored-${UUID.randomUUID()}"
        val binned = "binned-${UUID.randomUUID()}"
        val at = System.currentTimeMillis() + 600_000
        val backup = java.io.ByteArrayOutputStream()
        exportNotes(
            backup,
            listOf(
                Note(id = id, title = "Dentist", remindAt = at, placeLat = 1.0, placeLon = 2.0, placeRadius = 150f),
                Note(id = binned, remindAt = at, deletedAt = 1),
            ),
            password = null,
        ) { null }
        try {
            assertEquals(2, importBackup(context, backup.toByteArray().inputStream(), null))
            assertEquals(at, Alarms.get(context, session.token(id))?.at)
            assertTrue("будильник не заведён", alarmed(session.token(id)))
            // Геозону без разрешения на местоположение не завести, но перед постановкой её снимают по токену.
            assertTrue(watched(session.placeToken(id)))
            assertNull(Alarms.get(context, session.token(binned)))
            assertFalse(alarmed(session.token(binned)))
        } finally {
            Remind.cancelNotes(context, listOf(id, binned))
            clearAlarms()
        }
    }

    @Test fun sync_drops_leftovers_of_its_own_notes_and_keeps_foreign_entries() = runBlocking {
        val session = Vault.current!!
        // Напоминание сняли, а его записи остались — снятие не легло, сеанс закрылся посреди: у живой заметки и у той,
        // что в корзине. Своё для sync — записи всех заметок пространства, а не только с напоминанием.
        db.notes().put(Note(id = "unset", title = "Unset"))
        db.notes().put(Note(id = "binned", title = "Binned", deletedAt = System.currentTimeMillis()))
        val at = System.currentTimeMillis() + 600_000
        val times = listOf(session.token("unset"), session.token("binned"))
        val places = listOf(session.placeToken("unset"), session.placeToken("binned"))
        // Запись другого пространства: её токен отсюда не вычислить, и она остаётся.
        val foreign = foreignToken()
        try {
            times.forEach {
                assertTrue(Alarms.put(context, Alarms.Entry(it, at = at)))
                assertTrue(Alarms.putTitle(context, it, at, "Stale"))
            }
            places.forEach {
                assertTrue(Alarms.put(context, Alarms.Entry(it, lat = 1.0, lon = 2.0, radius = 10f)))
                assertTrue(Alarms.putTitle(context, it, 0, "Stale"))
            }
            assertTrue(Alarms.put(context, Alarms.Entry(foreign, at = at)))
            assertTrue(Alarms.putTitle(context, foreign, at, "Foreign"))
            Remind.sync(context, session)
            (times + places).forEach {
                assertNull(Alarms.get(context, it))
                assertNull(Alarms.title(context, it))
            }
            assertEquals(at, Alarms.get(context, foreign)!!.at)
            assertEquals("Foreign", Alarms.title(context, foreign)?.title)
        } finally {
            clearAlarms()
        }
    }

    @Test fun missed_reminder_is_shown_after_opening_a_space_without_background_reminders() = runBlocking {
        allowNotifications()
        val session = Vault.current!!
        val token = session.token("missed")
        // Показываются ли здесь уведомления вообще: пробная карточка под тем же токеном — и прочь.
        Remind.show(context, token, null)
        assumeTrue("уведомления здесь не показываются", eventually { shown(token) })
        notifications.cancel(token.hashCode())
        assertTrue(eventually { !shown(token) })
        Prefs(context).backgroundReminders = false
        db.notes().put(Note(id = "missed", title = "Missed", remindAt = System.currentTimeMillis() - 60_000))
        assertTrue(session.persist.flush())
        try {
            TestVault.reopen(context)
            // Будильника у такого пространства не было, и sync прошедшее не гасит: его показывает первый fireDue.
            assertTrue(eventually { shown(token) })
            withTimeout(5_000) { while (db.note("missed")!!.remindAt != 0L) delay(50) }
            // Показанное ждёт человека наверху списка.
            assertNotNull(db.alerts().of("missed"))
        } finally {
            notifications.cancel(token.hashCode())
            Vault.current?.prefs?.set("background_reminders", null)
        }
    }

    @Test fun second_space_is_independent_and_passwords_are_managed() = runBlocking {
        val second = "second-space-secret"
        db.notes().put(Note(id = "a-note", title = "ordinary"))
        assertTrue(Vault.current!!.persist.flush())
        Vault.createSpace(context, second.toCharArray(), emptyList())
        assertThrows(PasswordInUseException::class.java) {
            runBlocking { Vault.createSpace(context, TestVault.SECRET.toCharArray(), emptyList()) }
        }
        assertThrows(WrongPasswordException::class.java) {
            runBlocking { Vault.createSpace(context, "third-space-secret".toCharArray(), listOf("not-a-password-1".toCharArray())) }
        }
        // Неверный «пароль другого пространства» не выдаёт, открывает ли что-нибудь новый.
        assertThrows(WrongPasswordException::class.java) {
            runBlocking { Vault.createSpace(context, TestVault.SECRET.toCharArray(), listOf("not-a-password-1".toCharArray())) }
        }
        Vault.lock()
        assertNotNull(Vault.unlock(context, second.toCharArray()))
        assertEquals(1, Vault.current!!.level)
        assertNull(db.note("a-note"))
        db.notes().put(Note(id = "b-note", title = "secret"))
        assertTrue(Vault.current!!.persist.flush())
        // Умолчания секретного пространства: не светиться.
        assertTrue(Prefs(context).hideInRecents)
        assertFalse(Prefs(context).backgroundReminders)
        assertFalse(Prefs(context).widget)
        Vault.lock()
        assertNotNull(Vault.unlock(context, TestVault.SECRET.toCharArray()))
        assertNull(db.note("b-note"))
        assertNotNull(db.note("a-note"))
        assertFalse(Prefs(context).hideInRecents)
        // Смена пароля: старый не открывает, новый открывает, данные на месте.
        Vault.changePassword(context, TestVault.SECRET.toCharArray(), "changed-secret-1".toCharArray())
        Vault.lock()
        assertNull(Vault.unlock(context, TestVault.SECRET.toCharArray()))
        assertNotNull(Vault.unlock(context, "changed-secret-1".toCharArray()))
        assertNotNull(db.note("a-note"))
        assertThrows(WrongPasswordException::class.java) {
            runBlocking { Vault.changePassword(context, "nope-nope-1".toCharArray(), "whatever-123".toCharArray()) }
        }
        assertThrows(PasswordInUseException::class.java) {
            runBlocking { Vault.changePassword(context, "changed-secret-1".toCharArray(), second.toCharArray()) }
        }
        Vault.changePassword(context, "changed-secret-1".toCharArray(), TestVault.SECRET.toCharArray())
        // Удаление второго пространства: его пароль больше ничего не открывает, первое цело.
        Vault.lock()
        assertNotNull(Vault.unlock(context, second.toCharArray()))
        Vault.deleteSpace(context)
        assertNull(Vault.current)
        assertNull(Vault.unlock(context, second.toCharArray()))
        TestVault.ensure(context)
        assertEquals("ordinary", db.note("a-note")!!.title)
        db.notes().delete(db.note("a-note")!!)
        Unit
    }

    @Test fun growing_doubles_the_container() = runBlocking {
        val before = Vault.current!!.usage().total
        Vault.grow(context)
        assertEquals(before * 2, Vault.current!!.usage().total)
        db.notes().put(Note(id = "after-grow", title = "still works"))
        TestVault.reopen(context)
        assertEquals("still works", db.note("after-grow")!!.title)
        // Выросший файл не копится от прогона к прогону: тестовое хранилище заводится заново.
        Vault.lock()
        Vault.file(context).delete()
        TestVault.ensure(context)
    }

    /**
     * Копия переносима (GATE-08, REC-002/003): на «новом телефоне» — без прежнего хранилища, настроек и единого ключа
     * Keystore — зашифрованная копия возвращает заметку, историю, папку и вложение байт в байт.
     */
    @Test fun encrypted_backup_restores_on_a_phone_without_the_old_keystore() = runBlocking {
        val photo = ByteArray(20_000) { (it * 7).toByte() }
        val name = com.pwnall.note.ui.saveMedia(context, photo, "jpg", null)
        db.withTransaction {
            db.folders().put(Folder(id = "pf", name = "portable folder"))
            db.notes().put(Note(id = "portable", title = "portable title", body = "portable body", folderId = "pf", media = name))
            db.revisions().put(Revision(noteId = "portable", title = "old", body = "before", at = 1))
        }
        val vault = Vault.current!!
        assertTrue(vault.persist.flush())
        val copy = java.io.ByteArrayOutputStream()
        backupOf(vault).use { content -> exportNotes(copy, content, "backup-pass-42") { vault.openAttachment(it) } }

        // Новый телефон: ни хранилища, ни настроек, ни ключей Keystore прежнего.
        Vault.lock()
        Vault.file(context).delete()
        context.getSharedPreferences("notes", Context.MODE_PRIVATE).edit().clear().commit()
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.let { store -> store.aliases().toList().forEach(store::deleteEntry) }
        TestVault.ensure(context)

        assertEquals(1, importBackup(context, copy.toByteArray().inputStream(), "backup-pass-42"))
        val note = db.note("portable")!!
        assertEquals("portable title", note.title)
        assertEquals("portable body", note.body)
        assertEquals("portable folder", db.folders().byId("pf")!!.name)
        assertEquals("before", db.history("portable").single().body)
        assertArrayEquals(photo, Vault.current!!.openAttachment(name)!!.use { it.readBytes() })
    }
}
