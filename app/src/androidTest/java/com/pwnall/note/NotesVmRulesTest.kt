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

    @Test
    fun сохранение_открытой_заметки_не_отменяет_того_что_сделал_список() = runBlocking {
        val opened = Note(title = "Заметка", body = listOf(Block(html = "текст")).encode(), updatedAt = 1_000)
        db.notes().put(opened)
        val typed = opened.copy(title = "Правка", updatedAt = 2_000)

        vm.toggleArchived(opened).join()
        vm.moveToFolder(opened, "f").join()
        assertTrue(vm.put(typed))
        assertEquals(typed.copy(archived = true, folderId = "f"), db.notes().byId(opened.id))

        vm.delete(opened).join()
        assertTrue(vm.put(typed.copy(title = "Ещё", updatedAt = 3_000)))
        val trashed = db.notes().byId(opened.id)!!
        assertEquals("Ещё", trashed.title)
        assertTrue(trashed.deletedAt > 0)
    }

    @Test
    fun признак_по_старой_копии_не_возвращает_старый_текст() = runBlocking {
        val seen = Note(title = "Было", body = listOf(Block(html = "текст")).encode(), updatedAt = 1_000)
        db.notes().put(seen.copy(title = "Стало", updatedAt = 2_000))

        vm.togglePin(seen).join()
        assertEquals("Стало", db.notes().byId(seen.id)!!.title)
        vm.delete(seen).join()
        assertEquals("Стало", db.notes().byId(seen.id)!!.title)
        vm.restore(seen).join()
        assertEquals(seen.copy(title = "Стало", updatedAt = 2_000, pinned = true), db.notes().byId(seen.id))
    }

    @Test
    fun из_двух_версий_одной_миллисекунды_стирается_выбранная() = runBlocking {
        val note = Note(title = "Заметка", body = "[]")
        db.notes().put(note)
        val first = db.revisions().put(Revision(noteId = note.id, title = "первая", body = "[]", at = 5, media = ""))
        db.revisions().put(Revision(noteId = note.id, title = "вторая", body = "[]", at = 5, media = ""))

        vm.deleteRevision(first)

        assertEquals(listOf("вторая"), db.revisions().byNote(note.id).map { it.title })
    }

    @Test
    fun пустышка_уходит_без_следа_а_заметка_с_прошлым_в_корзину() = runBlocking {
        val blank = Note(body = listOf(Block()).encode())
        db.notes().put(blank)
        vm.discard(blank).join()
        assertNull(db.notes().byId(blank.id))
        // Заметку с ярлыка ещё не записывали вовсе: в корзине ей взяться неоткуда.
        val unsaved = Note()
        vm.discard(unsaved).join()
        assertNull(db.notes().byId(unsaved.id))

        // Опустошённая раньше: её текст ещё в истории.
        val emptied = Note(body = listOf(Block()).encode())
        db.notes().put(emptied)
        db.revisions().put(Revision(noteId = emptied.id, title = "было", body = "[]", at = 5, media = ""))
        vm.discard(emptied).join()
        assertTrue(db.notes().byId(emptied.id)!!.deletedAt > 0)
    }

    /** Два окна с одной заметкой: последнее сохранение побеждает, но текст другого окна остаётся в истории. */
    @Test
    fun текст_другого_окна_остаётся_версией() = runBlocking {
        fun text(value: String) = listOf(Block(html = value)).encode()
        suspend fun history() = db.revisions().byNote("n").map { it.body }.toSet()
        val opened = Note(id = "n", body = text("было"), updatedAt = 1_000)
        db.notes().put(opened)

        assertTrue(vm.put(opened.copy(body = text("первое окно"), updatedAt = 2_000), revision = true, over = 1_000))
        assertTrue(vm.put(opened.copy(body = text("второе окно"), updatedAt = 3_000), revision = true, over = 1_000))
        // Первое окно уже сохраняло и версии не просит; о записи второго оно не знает.
        assertTrue(vm.put(opened.copy(body = text("первое окно!"), updatedAt = 4_000), revision = false, over = 2_000))
        assertEquals(setOf(text("было"), text("первое окно"), text("второе окно")), history())

        // Дальше пишет одно окно: автосохранение историю не заполняет.
        vm.save(opened.copy(body = text("первое окно!!"), updatedAt = 5_000), revision = false, over = 4_000).join()
        assertEquals(3, history().size)
        vm.save(opened.copy(body = text("второе окно!"), updatedAt = 6_000), revision = false, over = 3_000).join()
        assertTrue(text("первое окно!!") in history())
    }

    @Test
    fun пустышка_в_которую_писало_другое_окно_уходит_в_корзину() = runBlocking {
        val blank = Note(body = listOf(Block()).encode(), updatedAt = 1_000)
        db.notes().put(blank.copy(title = "другое окно", updatedAt = 2_000))
        vm.discard(blank, over = 1_000).join()
        val trashed = db.notes().byId(blank.id)!!
        assertEquals("другое окно", trashed.title)
        assertTrue(trashed.deletedAt > 0)
    }

    @Test
    fun виджет_не_показывает_архив_и_шаблоны() = runBlocking {
        val shown = Note(title = "обычная")
        listOf(shown, Note(title = "архив", archived = true), Note(title = "шаблон", template = true)).forEach { db.notes().put(it) }

        assertEquals(listOf(shown.id), db.notes().recent(10).map { it.id })
    }
}
