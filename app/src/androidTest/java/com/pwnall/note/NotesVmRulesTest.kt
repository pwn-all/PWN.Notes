package com.pwnall.note

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Правила вьюмодели под экранами: папки, признаки заметок и тихий режим — без интерфейса. */
@RunWith(AndroidJUnit4::class)
class NotesVmRulesTest {

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val db = Db.get(context)
    private lateinit var vm: NotesVm

    @Before
    fun startClean() = runBlocking {
        db.clearAllTables()
        vm = NotesVm(ApplicationProvider.getApplicationContext())
        vm.startup.join()
    }

    @After
    fun cleanup() = runBlocking { db.clearAllTables() }

    @Test
    fun имя_папки_обрезается_по_краям_и_по_длине() = runBlocking {
        vm.createFolder("  " + "x".repeat(70), "p").join()
        val folder = db.folders().list().single()
        assertEquals("x".repeat(60), folder.name)
        assertEquals("p", folder.parentId)

        vm.renameFolder(folder, "  Работа  ").join()

        assertEquals(folder.copy(name = "Работа"), db.folders().list().single())
    }

    @Test
    fun удалённая_папка_отдаёт_содержимое_родителю() = runBlocking {
        val a = Folder(name = "A")
        val b = Folder(name = "B", parentId = a.id)
        val c = Folder(name = "C", parentId = b.id)
        listOf(a, b, c).forEach { db.folders().put(it) }
        val note = Note(title = "в B", folderId = b.id)
        db.notes().put(note)
        vm.filter = Filter(folderId = b.id)

        vm.deleteFolder(b).join()

        assertEquals(mapOf(a.id to "", c.id to a.id), db.folders().list().associate { it.id to it.parentId })
        assertEquals("", db.notes().byId(note.id)!!.folderId)
        // Список, отфильтрованный по исчезнувшей папке, был бы пуст без объяснений.
        assertNull(vm.filter.folderId)

        vm.deleteFolder(a).join()

        assertEquals(listOf(c.id to ""), db.folders().list().map { it.id to it.parentId })
    }

    @Test
    fun признаки_не_двигают_дату_и_не_пишут_историю() = runBlocking {
        val note = Note(title = "Заметка", body = listOf(Block(html = "текст")).encode(), updatedAt = 1_000)
        db.notes().put(note)
        val stored = suspend { db.notes().byId(note.id)!! }

        vm.toggleFavorite(stored()).join()
        vm.togglePin(stored()).join()
        vm.toggleArchived(stored()).join()

        assertEquals(
            note.copy(favorite = true, pinned = true, archived = true),
            stored(),
        )
        assertTrue(db.revisions().byNote(note.id).isEmpty())
    }
}
