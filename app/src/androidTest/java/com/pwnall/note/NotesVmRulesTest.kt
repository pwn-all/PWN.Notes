package com.pwnall.note

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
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

    /** До 2.4.1 текст для списка и поиска хранил сущности вместо букв; те, что набрал человек, запуск не трогает. */
    @Test
    fun запуск_чинит_старое_превью_но_не_набранное() = runBlocking {
        fun note(id: String, html: String, plain: String) =
            Note(id = id, body = listOf(Block(html = html)).encode(), preview = plain, plain = plain, updatedAt = 5)
        val typed = note("typed", "знак &amp;#169;", "знак &#169;")
        val unreadable = typed.copy(id = "unreadable", body = "?")
        listOf(typed, unreadable, note("old", "&#1057;нег", "&#1057;нег")).forEach { db.notes().put(it) }

        NotesVm(ApplicationProvider.getApplicationContext()).startup.join()

        assertEquals(typed, db.note("typed"))
        assertEquals(unreadable, db.note("unreadable"))
        assertEquals("Снег" to "Снег", db.note("old")!!.let { it.preview to it.plain })
    }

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
    fun признаки_не_поднимают_заметку_и_не_пишут_историю() = runBlocking {
        val note = Note(title = "Заметка", body = listOf(Block(html = "текст")).encode(), updatedAt = 1_000)
        db.notes().put(note)
        val stored = suspend { db.notes().byId(note.id)!! }

        vm.toggleFavorite(stored()).join()
        vm.togglePin(stored()).join()
        vm.toggleArchived(stored()).join()

        // Закрепление сверяет синхронизация: без сдвига даты на другой телефон оно не доехало бы.
        assertEquals(
            note.copy(favorite = true, pinned = true, archived = true, updatedAt = 1_001, past = note.version()),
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
        assertEquals(typed.copy(archived = true, folderId = "f", past = opened.version()), db.notes().byId(opened.id))

        vm.delete(opened).join()
        assertTrue(vm.put(typed.copy(title = "Ещё", updatedAt = 3_000)))
        val trashed = db.notes().byId(opened.id)!!
        assertEquals("Ещё", trashed.title)
        assertTrue(trashed.deletedAt > 0)
    }

    @Test
    fun признак_по_старой_копии_не_возвращает_старый_текст() = runBlocking {
        val seen = Note(title = "Было", body = listOf(Block(html = "текст")).encode(), updatedAt = 1_000)
        val newer = seen.copy(title = "Стало", updatedAt = 2_000)
        db.notes().put(newer)

        vm.togglePin(seen).join()
        assertEquals("Стало", db.notes().byId(seen.id)!!.title)
        vm.delete(seen).join()
        assertEquals("Стало", db.notes().byId(seen.id)!!.title)
        vm.restore(seen).join()
        assertEquals(newer.copy(updatedAt = 2_001, pinned = true, past = newer.version()), db.notes().byId(seen.id))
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
        vm.discard(blank.copy(updatedAt = System.currentTimeMillis()), Seen(blank.updatedAt)).join()
        assertNull(db.notes().byId(blank.id))
        // Заметку с ярлыка ещё не записывали вовсе: в корзине ей взяться неоткуда.
        val unsaved = Note()
        vm.discard(unsaved, Seen(unsaved.updatedAt)).join()
        assertNull(db.notes().byId(unsaved.id))

        // Опустошённая раньше: её текст ещё в истории.
        val emptied = Note(body = listOf(Block()).encode())
        db.notes().put(emptied)
        db.revisions().put(Revision(noteId = emptied.id, title = "было", body = "[]", at = 5, media = ""))
        vm.discard(emptied.copy(updatedAt = System.currentTimeMillis()), Seen(emptied.updatedAt)).join()
        assertTrue(db.notes().byId(emptied.id)!!.deletedAt > 0)
    }

    /** Номер блока один и тот же: с новым на каждый вызов одинаковые тексты не были бы равны. */
    private fun text(value: String) = listOf(Block(id = "b", html = value)).encode()

    private suspend fun history(id: String) = db.revisions().byNote(id).map { it.body }

    /** Запись собирается нынешним временем, как у редактора: по дате самой записи второе окно не узнать. */
    private fun Note.typed(value: String) = copy(body = text(value), updatedAt = System.currentTimeMillis())

    /** Заметка, открытая в двух окнах: у каждого своя копия и свой [Seen]; второе уже дописало [other]. */
    private suspend fun twoWindows(before: String, other: String): Pair<Note, Seen> {
        val opened = Note(body = text(before), updatedAt = System.currentTimeMillis() - 60_000)
        db.notes().put(opened)
        assertTrue(vm.put(opened.typed(other), revision = false, seen = Seen(opened.updatedAt)))
        return opened to Seen(opened.updatedAt)
    }

    /** Последнее сохранение побеждает, но текст другого окна остаётся в истории — кто бы и как его ни заменил. */
    @Test
    fun текст_другого_окна_остаётся_версией() = runBlocking {
        val opened = Note(id = "n", body = text("было"), updatedAt = System.currentTimeMillis() - 60_000)
        db.notes().put(opened)
        val first = Seen(opened.updatedAt)
        val second = Seen(opened.updatedAt)

        assertTrue(vm.put(opened.typed("первое окно"), revision = true, seen = first))
        delay(2)
        assertTrue(vm.put(opened.typed("второе окно"), revision = false, seen = second))
        delay(2)
        // Первое окно уже сохраняло и версии не просит; о записи второго оно не знает.
        assertTrue(vm.put(opened.typed("первое окно!"), revision = false, seen = first))
        assertEquals(setOf(text("было"), text("первое окно"), text("второе окно")), history("n").toSet())

        // Дальше пишет одно окно: автосохранение историю не заполняет.
        delay(2)
        vm.save(opened.typed("первое окно!!"), revision = false, seen = first).join()
        assertEquals(3, history("n").size)
        // Запись, не сказавшая, что она видела, ничего и не видела.
        delay(2)
        vm.save(opened.typed("неизвестно кто"), revision = false).join()
        assertTrue(text("первое окно!!") in history("n"))
    }

    /** Приехавший текст старше всей здешней истории: его дата не должна стоить ему места в ней. */
    @Test
    fun заменённый_текст_остаётся_версией_какой_бы_ни_была_его_дата() = runBlocking {
        repeat(REVISIONS) { db.revisions().put(Revision(noteId = "n", title = "", body = text("версия $it"), at = 5_000L + it)) }
        val received = Note(id = "n", body = text("приехало"), updatedAt = 1_000)
        db.notes().put(received)

        assertTrue(vm.put(received.typed("правка"), seen = Seen(received.updatedAt)))

        assertEquals(text("приехало"), history("n").first())
        assertEquals(REVISIONS, history("n").size)
    }

    /** Заметка приехала с телефона, где часы спешат: правка и новая защита здесь — новее неё, иначе там победила бы старая. */
    @Test
    fun правка_и_защита_поверх_даты_из_будущего_ложатся_позже_неё() = runBlocking {
        val ahead = System.currentTimeMillis() + 3_600_000
        val synced = Note(id = "n", title = "Планы", body = text("было"), updatedAt = ahead)
        db.notes().put(synced)
        val seen = Seen(ahead)
        assertTrue(vm.put(synced.typed("стало"), seen = seen))
        val edited = db.notes().byId("n")!!
        assertEquals(ahead + 1, edited.updatedAt)
        assertEquals(edited.updatedAt, seen.at)

        val salt = Crypto.newNoteSalt()
        val (sealed, _) = vm.rekey(edited, edited.title, decodeBlocks(edited.body), null, Crypto.noteKey("пароль", salt), salt, "")
        assertEquals(sealed, db.notes().byId("n"))
        assertEquals(ahead + 2, sealed.updatedAt)

        val received = SyncPayload(notes = listOf(sealed))
        assertEquals(1, planApply(listOf(synced), received, MergeMode.NEWER) { it }.protection)
    }

    /** От даты из будущего правка отходит на миллисекунду и там, и здесь: присланный текст ложится с датой, которую окно уже видело. */
    @Test
    fun присланный_текст_с_датой_здешней_правки_остаётся_версией() = runBlocking {
        val synced = Note(id = "n", body = text("было"), updatedAt = System.currentTimeMillis() + 3_600_000)
        db.notes().put(synced)
        val seen = Seen().apply { read(synced) }
        assertTrue(vm.put(synced.typed("здесь"), seen = seen))
        val there = synced.copy(body = text("там, где текста больше"), updatedAt = synced.updatedAt + 1)
        assertEquals(there.updatedAt, seen.at)
        db.write("n", Seen(seen.at), foreign = true) { there }

        assertTrue(vm.put(synced.typed("здесь дальше"), revision = false, seen = seen))
        assertTrue(text("там, где текста больше") in history("n"))

        // Дальше пишет одно окно: лишних версий нет.
        val before = history("n")
        assertTrue(vm.put(synced.typed("здесь дальше и дальше"), revision = false, seen = seen))
        assertEquals(before, history("n"))
    }

    /** Автосохранение ещё идёт, а уход с экрана уже сохраняет дальше: своё же чужой правкой не становится. */
    @Test
    fun сохранения_одного_окна_внахлёст_версий_не_оставляют() = runBlocking {
        val opened = Note(id = "n", body = text("0"), updatedAt = 1_000)
        db.notes().put(opened)
        val seen = Seen().apply { read(opened) }
        (1..30).map { vm.save(opened.typed("$it"), revision = false, seen = seen) }.joinAll()
        assertEquals(emptyList<String>(), history("n"))
    }

    /** Запись откатилась целиком: метка, сменённая вместе с текстом, лежащей не считается и ложится со следующей. */
    @Test
    fun откатившееся_сохранение_не_теряет_метки() = runBlocking {
        db.notes().put(Note(id = "there", title = "Дача"))
        val opened = Note(id = "n", body = text("было"), tag = "дом", updatedAt = 1_000)
        db.notes().put(opened)
        val seen = Seen().apply { read(opened) }
        val edited = opened.typed("[[Дача]]").copy(tag = "дача")
        val sql = db.openHelper.writableDatabase
        sql.execSQL("CREATE TEMP TRIGGER broken BEFORE INSERT ON links BEGIN SELECT RAISE(ABORT, 'связи не легли'); END")
        try {
            assertTrue(runCatching { vm.put(edited, seen = seen) }.isFailure)
        } finally {
            sql.execSQL("DROP TRIGGER broken")
        }
        assertEquals(opened, db.notes().byId("n"))

        assertTrue(vm.put(edited, seen = seen))
        assertEquals("дача", db.notes().byId("n")!!.tag)
    }

    @Test
    fun пустышку_в_которую_писало_другое_окно_не_трогают() = runBlocking {
        val (blank, seen) = twoWindows("", "длинный текст")
        vm.discard(blank.copy(updatedAt = System.currentTimeMillis()), seen).join()
        val kept = db.notes().byId(blank.id)!!
        assertEquals(text("длинный текст"), kept.body)
        assertEquals("чужая заметка ушла в корзину", 0L, kept.deletedAt)
    }

    @Test
    fun удаление_из_редактора_не_затирает_текст_другого_окна() = runBlocking {
        val (opened, _) = twoWindows("старое", "новое из второго окна")
        vm.delete(opened, typed = opened.typed("старое с правкой")).join()
        val trashed = db.notes().byId(opened.id)!!
        assertEquals(text("старое с правкой"), trashed.body)
        assertTrue(trashed.deletedAt > 0)
        assertEquals(listOf(text("новое из второго окна")), history(opened.id))
    }

    /** Заметку вернули из корзины и правят во втором окне, а в первом нажали «Удалить навсегда» — в окне, открытом раньше. */
    @Test
    fun насовсем_стирается_только_та_заметка_что_лежала_в_корзине() = runBlocking {
        val note = Note(title = "в корзине", body = text("текст"))
        db.notes().put(note)
        vm.delete(note).join()
        val shown = db.notes().byId(note.id)!!
        vm.restore(shown).join()

        vm.purge(shown).join()
        assertNotNull(db.notes().byId(note.id))
        delay(2)
        vm.delete(note).join()
        vm.purge(shown).join()
        assertNotNull(db.notes().byId(note.id))
        vm.purge(db.notes().byId(note.id)!!).join()
        assertNull(db.notes().byId(note.id))
    }

    /** Запись, которая меняет защиту, — только поверх виденной строки: текст под другим ключом версией не станет. */
    @Test
    fun смена_защиты_не_ложится_поверх_невиденного() = runBlocking {
        val (opened, seen) = twoWindows("было", "другое окно")
        val sealed = opened.copy(encrypted = true, salt = "c29sdA==", body = "шифр")
        assertNull(db.write(opened.id, seen) { sealed })
        assertEquals(text("другое окно"), db.notes().byId(opened.id)!!.body)
        assertNotNull(db.write(opened.id, Seen(db.notes().byId(opened.id)!!.updatedAt)) { sealed })
    }

    /** Защиту сменили в другом окне: сохранение отвергнуто, и вместо него ложится отдельная заметка с записью звука. */
    @Test
    fun отвергнутое_сохранение_уступает_место_запасному() = runBlocking {
        val (opened, seen) = twoWindows("было", "другое окно")
        val spare = Note(id = "spare", body = text("звук"))
        vm.save(opened.typed("легло"), seen = seen, instead = spare).join()
        assertEquals(text("легло"), db.notes().byId(opened.id)!!.body)
        assertNull(db.notes().byId("spare"))

        db.notes().put(db.notes().byId(opened.id)!!.copy(encrypted = true, salt = "c29sdA==", body = "шифр"))
        vm.save(opened.typed("не легло"), seen = seen, instead = spare).join()
        assertEquals("шифр", db.notes().byId(opened.id)!!.body)
        assertEquals(text("звук"), db.notes().byId("spare")!!.body)
        // Набранного больше нет нигде: оно — в истории заметки, и её ключ закроет его при первом открытии.
        assertTrue(text("не легло") in history(opened.id))
    }

    @Test
    fun набранное_при_удалении_не_пропадает_и_под_чужой_защитой() = runBlocking {
        val opened = Note(id = "n", body = text("было"), updatedAt = 1_000)
        db.notes().put(opened.copy(encrypted = true, salt = "c29sdA==", body = "шифр"))
        vm.delete(opened, typed = opened.typed("набрано")).join()
        val trashed = db.notes().byId("n")!!
        assertEquals("шифр", trashed.body)
        assertTrue(trashed.deletedAt > 0)
        assertEquals(listOf(text("набрано")), history("n"))
    }

    /** Одно окно правит текст, другое — метку и напоминание: каждое пишет своё. */
    @Test
    fun сохранение_текста_не_возвращает_напоминание_переставленное_в_другом_окне() = runBlocking {
        val at = System.currentTimeMillis() + 600_000
        val opened = Note(id = "n", body = text("было"), tag = "дом", remindAt = at, updatedAt = 1_000)
        db.notes().put(opened)
        val seen = Seen().apply { read(opened) }
        db.change("n") { it.copy(tag = "дача", remindAt = at + 60_000) }

        assertTrue(vm.put(opened.typed("стало"), seen = seen))
        val stored = db.notes().byId("n")!!
        assertEquals(listOf(text("стало"), "дача", at + 60_000), listOf(stored.body, stored.tag, stored.remindAt))
        // И удаление не возвращает: из корзины заметка вернётся с тем же напоминанием.
        vm.delete(opened, typed = opened.typed("стало!"), seen = Seen().apply { read(opened) }).join()
        assertEquals(at + 60_000, db.notes().byId("n")!!.remindAt)
        // А снятое этим окном — снято.
        assertTrue(vm.put(opened.typed("стало").copy(remindAt = 0), seen = seen))
        assertEquals(0L, db.notes().byId("n")!!.remindAt)
    }

    /** Экран с прежним ключом остался в стопке: ни сменить им защиту, ни закрыть историю нельзя — её не открыл бы никто. */
    @Test
    fun прежним_ключом_защиту_не_меняют_и_историю_не_закрывают() = runBlocking {
        fun key(secret: String, salt: String) = Crypto.noteKey(secret, salt)
        val (first, second) = List(2) { "1:" + Crypto.newSalt().b64() }
        val note = Note(id = "n", body = text("текст"), updatedAt = 1_000)
        db.notes().put(note)
        vm.rekey(note, "", decodeBlocks(note.body), null, key("раз", first), first, "")
        assertTrue(runCatching { vm.rekey(note, "", decodeBlocks(note.body), null, key("два", second), second, "") }.isFailure)
        val stored = db.notes().byId("n")!!
        assertEquals(first, stored.salt)

        db.revisions().put(Revision(noteId = "n", title = "", body = text("открытая"), at = 5, media = ""))
        vm.seal("n", key("два", second))
        assertTrue(text("открытая") in history("n"))
        vm.seal("n", key("раз", first))
        assertEquals(stored, db.notes().byId("n"))
        assertTrue(history("n").isNotEmpty())
        history("n").forEach { assertNotNull(Crypto.decrypt(key("раз", first), it.unb64())) }
    }

    @Test
    fun переименование_папки_по_старой_копии_её_не_возвращает() = runBlocking {
        val parent = Folder(id = "p", name = "Родитель")
        val child = Folder(id = "c", name = "Дочерняя", parentId = "p")
        listOf(parent, child).forEach { db.folders().put(it) }
        vm.deleteFolder(parent).join()
        vm.renameFolder(child, "Иначе").join()
        vm.renameFolder(parent, "Снова").join()
        assertEquals(listOf(child.copy(name = "Иначе", parentId = "")), db.folders().list())
    }

    @Test
    fun виджет_не_показывает_архив_и_шаблоны() = runBlocking {
        val shown = Note(title = "обычная")
        val long = Note(title = "длинная", body = text("а".repeat(1_500_000)), preview = "а".repeat(300), updatedAt = shown.updatedAt - 1)
        listOf(shown, long, Note(title = "архив", archived = true), Note(title = "шаблон", template = true)).forEach { db.notes().put(it) }

        assertEquals(listOf(WidgetRow(shown.id, "обычная", ""), WidgetRow(long.id, "длинная", "а".repeat(80))), db.notes().recent(10))
    }
}
