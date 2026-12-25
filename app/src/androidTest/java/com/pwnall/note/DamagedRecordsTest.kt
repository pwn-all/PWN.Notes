package com.pwnall.note

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.pwnall.note.ui.saveMedia
import com.pwnall.note.ui.savedHere
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Рядом с повреждённой записью стёртое и закрытое паролем всё равно уходит — из хранилища и из копии, — а вложения,
 * которые ей ещё могут быть нужны, остаются.
 */
@RunWith(AndroidJUnit4::class)
class DamagedRecordsTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val db get() = Vault.db()
    private val vault get() = Vault.current!!

    @Before
    @After
    fun clean() = runBlocking {
        db.clearAllTables()
        vault.unreadableRecords.toList().forEach { vault.space.del(it) }
        vault.deleteAttachments(vault.attachmentNames())
        savedHere.clear()
        TestVault.reopen(context)
        assertTrue(vault.unreadableRecords.isEmpty())
    }

    private fun photo(seed: Int) = saveMedia(context, ByteArray(500) { (it * seed).toByte() }, "jpg", null)

    /** Заметка с вложениями [files]; прежние остаются в истории. */
    private suspend fun save(id: String, vararg files: String, text: String = "") {
        val blocks = files.map { Block(type = BlockType.IMAGE, file = it) } + Block(html = text)
        db.write(id, Seen(db.note(id)?.updatedAt ?: 0), revision = true) { old ->
            (old ?: Note(id = id)).copy(title = id, body = blocks.encode(), media = files.joinToString(" "), updatedAt = System.currentTimeMillis())
        }
    }

    /**
     * Портит записи целиком или один блок [only] и открывает хранилище заново — как после потери блоков. [restart] —
     * вместе с приложением; без него процесс прежний и помнит, что записал сам ([savedHere]).
     */
    private suspend fun damage(vararg records: String, only: Int? = null, restart: Boolean = true) {
        assertTrue(vault.persist.flush())
        records.forEach { id ->
            val entry = vault.space.entry(id)!!
            val chunks = only?.let { listOf(it) } ?: (0 until entry.chunks)
            chunks.forEach { chunk -> repeat(entry.replicas) { vault.container.randomizeBlock(entry.block(chunk, it)) } }
        }
        if (restart) savedHere.clear()
        TestVault.reopen(context)
        assertEquals(records.toSet(), vault.unreadableRecords)
    }

    private suspend fun vm() = NotesVm(app).also { it.startup.join() }

    private suspend fun erase(id: String) {
        val trashed = db.note(id)!!.copy(deletedAt = System.currentTimeMillis())
        db.notes().put(trashed)
        vm().purge(trashed).join()
    }

    private suspend fun protect(id: String) {
        val note = db.note(id)!!
        val salt = "1:" + Crypto.newSalt().b64()
        vm().rekey(note, note.title, decodeBlocks(note.body), null, Crypto.noteKey("пароль", salt), salt, "")
    }

    private fun left() = vault.attachmentNames().toSet()

    @Test
    fun стёртая_заметка_уносит_и_непрочитанную_историю_со_всеми_файлами() = runBlocking {
        val (old, now) = photo(3) to photo(5)
        save("n", old)
        save("n", now)
        damage(Records.revisions("n"))

        erase("n")

        assertEquals(emptySet<String>(), left())
        assertTrue(vault.unreadableRecords.isEmpty())
        TestVault.reopen(context)
        assertFalse(vault.damaged)
        assertEquals(null, vault.space.entry(Records.revisions("n")))
    }

    @Test
    fun стёртое_уходит_рядом_с_чужой_повреждённой_а_её_вложение_цело() = runBlocking {
        val (hers, mine) = photo(3) to photo(5)
        save("damaged", hers)
        save("n", mine)
        db.folders().put(Folder(id = "f", name = "Работа"))
        db.revisions().forget("damaged")
        damage(Records.note("damaged"), Records.folder("f"))

        erase("n")

        assertEquals(setOf(hers), left())
        assertEquals(setOf(Records.note("damaged"), Records.folder("f")), vault.unreadableRecords)
        // Ничьё, но положенное уже после открытия, — точно не её: в копию не идёт и уборки дожидается.
        val stray = photo(7)
        assertEquals(listOf(hers), backupOf(vault).use { it.attachments })
        savedHere.clear()
        vm().tidyMedia()
        assertFalse(vault.hasAttachment(stray))
        assertEquals(setOf(hers), left())
    }

    /** То же с именами 3.x: в сырой записи кавычка, обратная черта и перевод строки экранированы, у тела — дважды. */
    @Test
    fun стёртое_с_именами_прежних_выпусков_уходит_а_нужное_повреждённой_цело() = runBlocking {
        val (shared, mine) = legacyNames(0) to legacyNames(1)
        (shared + mine).forEach { vault.putAttachment(it, 500, ByteArray(500).inputStream()) }
        // Имена — только в теле: `media` пуст, и целый кусок записи называет их экранированными дважды.
        save("damaged", *shared.toTypedArray(), text = "x".repeat(20_000))
        db.change("damaged") { it.copy(media = "") }
        save("n", *(shared + mine).toTypedArray())
        db.revisions().forget("damaged")
        db.revisions().forget("n")
        assertTrue(vault.persist.flush())
        damage(Records.note("damaged"), only = vault.space.entry(Records.note("damaged"))!!.chunks - 1)

        erase("n")

        assertEquals(shared.toSet(), left())
    }

    /** Запись заметки не прочлась, а история цела: в копию без заметки она не попадает, и число об этом говорит. */
    @Test
    fun копия_считает_и_целую_историю_повреждённой_заметки() = runBlocking {
        save("n", text = "было")
        save("n", text = "стало")
        save("other")
        damage(Records.note("n"))

        backupOf(vault).use { content ->
            assertEquals(listOf("other"), content.notes.map { it.id })
            assertTrue(content.revisions.none { it.noteId == "n" })
            assertEquals(2, content.damaged)
        }
    }

    /** Заметка из шаблона делит с ним снимок: пока её имя видно в уцелевшей части, снимок не стирается. */
    @Test
    fun общий_снимок_остаётся_если_он_назван_в_уцелевшей_части() = runBlocking {
        val shared = photo(3)
        save("template", shared)
        save("copy", shared, text = "длинный текст ".repeat(2_000))
        db.revisions().forget("copy")
        assertTrue(vault.persist.flush())
        // Имя стоит в начале тела и ещё раз в конце записи: портим середину.
        damage(Records.note("copy"), only = vault.space.entry(Records.note("copy"))!!.chunks / 2)

        erase("template")

        assertEquals(setOf(shared), left())
    }

    @Test
    fun защита_заметки_убирает_открытый_снимок_и_непрочитанную_историю() = runBlocking {
        val (old, now) = photo(3) to photo(5)
        save("n", old)
        save("n", now)
        damage(Records.revisions("n"))

        protect("n")

        assertTrue(left().toString(), left().all { it.endsWith(".enc") })
        assertEquals(left(), backupOf(vault).use { it.attachments.toSet() })
        assertTrue(vault.unreadableRecords.isEmpty())
        TestVault.reopen(context)
        assertTrue(db.history("n").none { it.body.startsWith("[") })
    }

    /** Снимок повреждённой положен этим же процессом до замка. Своим для защищаемой заметки он от этого не становится. */
    @Test
    fun защита_соседней_заметки_не_стирает_вложений_повреждённой() = runBlocking {
        val (hers, mine) = photo(3) to photo(5)
        save("damaged", hers)
        save("n", mine)
        db.revisions().forget("damaged")
        damage(Records.note("damaged"), restart = false)
        assertTrue(savedHere.keys.containsAll(listOf(hers, mine)))

        protect("n")

        assertTrue(vault.hasAttachment(hers))
        assertTrue(left().toString(), (left() - hers).single().endsWith(".enc"))
    }

    @Test
    fun непрочитанные_настройки_запрещают_а_новые_переживают_замок() = runBlocking {
        val before = vault.prefs.flow.value
        try {
            vault.prefs["grid_view"] = "false"
            vault.prefs["background_reminders"] = null
            vault.prefs["reminder_title"] = null
            db.notes().put(Note(id = "n", title = "Clinic", remindAt = System.currentTimeMillis() + 600_000))
            TestVault.reopen(context)
            assertEquals("Clinic", Alarms.title(context, vault.token("n"))?.title)

            damage(Records.PREFS_ID)

            assertEquals(null, Alarms.title(context, vault.token("n")))
            assertEquals(null, Alarms.get(context, vault.token("n")))
            Prefs(context).gridView = true
            TestVault.reopen(context)
            assertTrue(vault.unreadableRecords.isEmpty())
            val prefs = Prefs(context)
            assertTrue(prefs.gridView && prefs.hideInRecents)
            assertFalse(prefs.backgroundReminders || prefs.reminderTitle || prefs.widget)
        } finally {
            (vault.prefs.flow.value.keys + before.keys).forEach { vault.prefs[it] = before[it] }
        }
    }

    /** Стирание, оборванное раньше, чем ушла история, доделывает следующее открытие. */
    @Test
    fun непрочитанная_история_без_заметки_уходит_при_открытии() = runBlocking {
        val old = photo(3)
        save("n", old)
        save("n")
        damage(Records.revisions("n"))
        vault.space.del(Records.note("n"))

        TestVault.reopen(context)

        assertTrue(vault.unreadableRecords.isEmpty())
        vm()
        assertEquals(emptySet<String>(), left())
    }
}
