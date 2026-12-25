package com.pwnall.note

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Приёмка синхронизации на настоящем устройстве: пакет проходит через кадры, ложится в Room и в
 * `filesDir/media`, а потом перечитывается оттуда и сверяется по хэшу.
 */
@RunWith(AndroidJUnit4::class)
class SyncApplyTest {

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext

    private val photo = ByteArray(30_000) { (it * 7 % 251).toByte() }

    private val vault get() = Vault.current!!

    @Before
    fun startClean() {
        Db.get(context).clearAllTables()
        vault.deleteAttachments(vault.attachmentNames())
    }

    @Test
    fun заметка_с_вложением_доезжает_до_базы_и_диска() = runBlocking {
        // Отправитель: заметка с фотографией, вложение лежит у него в хранилище.
        val outgoing = "outgoing.jpg"
        val note = Note(title = "С фото", preview = "снимок", media = outgoing)
        val receiver = newSessionKeys()
        val blob = sealPackage(packageOf(listOf(note), "отправитель", listOf(outgoing)) { photo }, receiver.public)

        // Канал: кадры собираются в обратном порядке, как это бывает с камерой.
        val frames = FrameStream(blob)
        val collector = FrameCollector()
        (0 until frames.total).reversed().forEach { collector.accept(parseFrame(frames.frame(it))!!) }
        val received = readPackage(openPackage(collector.blob()!!, receiver)!!)!!
        assertTrue(verifyPackage(received))

        // Получатель: план, запись и финальная сверка — тем же кодом, что и в приложении.
        val vm = NotesVm(ApplicationProvider.getApplicationContext<Application>())
        val plan = planApply(emptyList(), received.payload, MergeMode.NEWER) { it }
        assertEquals(1, plan.added.size)
        assertTrue(vm.applySync(plan, received))

        val stored = Db.get(context).notes().byId(note.id)
        assertEquals(note.contentHash(), stored?.contentHash())
        assertArrayEquals(photo, com.pwnall.note.ui.readMedia(context, outgoing, null))
    }

    @Test
    fun вложения_с_именами_прежних_выпусков_доезжают_все() = runBlocking {
        val names = legacyNames() + legacyNames(1, enc = true)
        names.forEach { vault.putAttachment(it, it.toByteArray().size.toLong(), it.byteInputStream()) }
        val note = Note(title = "Прежняя", media = names.joinToString(" "))
        val theirs = manifestOf(emptyList(), "получатель", newSessionKeys().public, emptyList())
        val plan = planSend(listOf(note), theirs, vault.attachmentSizes())
        assertEquals(emptyList<String>(), plan.lost)
        val received = readPackage(
            packageOf(plan.notes, "отправитель", plan.files.map { it.name }) { name -> vault.openAttachment(name)!!.use { it.readBytes() } }
        )!!
        assertTrue(verifyPackage(received))
        vault.deleteAttachments(names)

        val vm = NotesVm(ApplicationProvider.getApplicationContext<Application>())
        assertTrue(vm.applySync(planApply(emptyList(), received.payload, MergeMode.NEWER) { it }, received))

        assertEquals(names.toSet(), vault.attachmentNames().toSet())
        names.forEach { name -> assertArrayEquals(name, name.toByteArray(), vault.openAttachment(name)!!.use { it.readBytes() }) }
    }

    @Test
    fun закрепление_доезжает_и_версии_не_стоит() = runBlocking {
        val db = Db.get(context)
        val vm = NotesVm(ApplicationProvider.getApplicationContext<Application>())
        vm.startup.join()
        val note = Note(title = "Планы", body = listOf(Block(html = "текст")).encode(), updatedAt = 1_000)
        db.notes().put(note)
        vm.togglePin(note).join()
        val pinned = db.notes().byId(note.id)!!

        // Другой телефон: та же заметка до закрепления.
        db.notes().put(note)
        val received = readPackage(packageOf(listOf(pinned), "отправитель", emptyList()) { error(it) })!!
        val plan = planApply(listOf(note), received.payload, MergeMode.NEWER) { it }
        assertTrue(vm.applySync(plan, received))

        val stored = db.notes().byId(note.id)!!
        assertEquals(pinned, stored.copy(past = pinned.past))
        assertEquals(listOf(note.version(), pinned.version()), stored.versions())
        assertEquals(emptyList<Revision>(), db.revisions().byNote(note.id))

        // Присланное ложится со своей датой, пусть она и старше нашей: на том телефоне лежит такая же.
        val older = readPackage(packageOf(listOf(note), "отправитель", emptyList()) { error(it) })!!
        assertTrue(vm.applySync(planApply(listOf(stored), older.payload, MergeMode.INCOMING) { it }, older))
        assertEquals(note, db.notes().byId(note.id)!!.copy(past = ""))
    }

    /** Одинаковые заметки с разными датами — одна версия: после описи обе даты в предках, а своя — поздняя. */
    @Test
    fun опись_другого_телефона_сводит_даты_одинаковых_заметок() = runBlocking {
        val db = Db.get(context)
        val note = Note(title = "Планы", body = listOf(Block(html = "текст")).encode(), updatedAt = 1_000)
        val other = Note(title = "Здесь иначе", updatedAt = 1_000)
        listOf(note, other).forEach { db.notes().put(it) }

        assertEquals(listOf(listOf(note.version()), listOf(other.version())), db.publish(listOf(note, other)).map { it.after.versions() })
        val there = listOf(note.copy(updatedAt = 5_000), other.copy(title = "Там", updatedAt = 5_000))
        val shown = db.publish(listOf(note, other), there.map { SyncEntry(it.id, it.contentHash(), it.updatedAt) }).map { it.after }

        assertEquals(listOf(5_000L, 1_000L), shown.map { it.updatedAt })
        assertEquals(listOf(listOf(note.version(), there[0].version()), listOf(other.version())), shown.map { it.versions() })
        assertEquals(shown, listOf(note, other).map { db.notes().byId(it.id) })
        assertEquals(emptyList<Revision>(), db.revisions().byNote(note.id))
    }

    /** На том телефоне поставили пароль, а здесь тем временем правили открытую: защита ложится, но правка — в истории. */
    @Test
    fun защита_с_другого_телефона_не_стирает_здешнюю_правку() = runBlocking {
        val db = Db.get(context)
        val vm = NotesVm(ApplicationProvider.getApplicationContext<Application>())
        vm.startup.join()
        fun text(value: String) = listOf(Block(id = "b", html = value)).encode()
        val synced = Note(id = "n", title = "Планы", body = text("было"), updatedAt = 1_000)
        val salt = Crypto.newNoteSalt()
        val key = Crypto.noteKey("пароль", salt)
        val there = synced.copy(encrypted = true, salt = salt, body = Crypto.encrypt(key, text("было").toByteArray()).b64(), updatedAt = 1_500)
            .laidOver(synced, foreign = false)

        for ((mine, history) in listOf("правка здесь" to listOf(text("правка здесь")), "было" to emptyList())) {
            db.clearAllTables()
            db.notes().put(synced)
            if (mine != "было") assertTrue(vm.put(synced.copy(body = text(mine), updatedAt = 2_000), revision = true, seen = Seen(1_000)))
            val received = readPackage(packageOf(listOf(there), "отправитель", emptyList()) { error(it) })!!
            val plan = planApply(listOf(db.notes().byId("n")!!), received.payload, MergeMode.NEWER) { it }
            assertTrue(vm.applySync(plan, received))
            assertEquals(there.body, db.notes().byId("n")!!.body)
            assertEquals(history, db.revisions().byNote("n").map { it.body })
        }
    }

    /** Места нет и отдельной заметке: пока она не легла, прежняя запись — единственная, и «удалить навсегда» её не уносит. */
    @Test
    fun прежний_текст_лежит_пока_не_записана_его_отдельная_заметка() = runBlocking {
        val db = Db.get(context)
        val vm = NotesVm(ApplicationProvider.getApplicationContext<Application>())
        vm.startup.join()
        val synced = Note(id = "n", encrypted = true, salt = Crypto.newNoteSalt(), body = "было", updatedAt = 1_000)
        val there = synced.copy(salt = Crypto.newNoteSalt(), body = "там", updatedAt = 3_000).laidOver(synced, foreign = false)
        val mine = synced.copy(body = "з".repeat(50_000), updatedAt = 2_000)
        db.notes().put(mine)
        checkpoint(context)
        val received = readPackage(packageOf(listOf(there), "отправитель", emptyList()) { error(it) })!!
        val plan = planApply(listOf(mine), received.payload, MergeMode.NEWER) { it }
        val own = plan.copies.single().id
        TestVault.full {
            runBlocking {
                db.notes().put(Note(id = "waiting", body = "п".repeat(150_000)))
                assertFalse("синхронизация без места удалась", vm.applySync(plan, received))
                db.notes().put(db.notes().byId("n")!!.copy(deletedAt = 1))
                vm.purge(db.notes().byId("n")!!).join()

                assertNull(db.notes().byId("n"))
                assertNull(vault.space.entry(Records.note(own)))
                assertNotNull("текст не лежит нигде", vault.space.entry(Records.note("n")))
            }
        }
        checkpoint(context)
        assertNotNull(vault.space.entry(Records.note(own)))
        assertNull(vault.space.entry(Records.note("n")))
    }

    /** Пароль сменили на том телефоне, а здесь правили под прежним: каждый текст открывается своим паролем, второй — один раз. */
    @Test
    fun текст_под_прежним_паролем_остаётся_своей_заметкой() = runBlocking {
        val db = Db.get(context)
        val vm = NotesVm(ApplicationProvider.getApplicationContext<Application>())
        vm.startup.join()
        fun sealed(password: String, salt: String, value: String) =
            Crypto.encrypt(Crypto.noteKey(password, salt), listOf(Block(html = value)).encode().toByteArray()).b64()
        fun read(note: Note, password: String, body: String = note.body) =
            decodeBlocks(Crypto.decrypt(Crypto.noteKey(password, note.salt), body.unb64())!!.decodeToString()).single().html
        val salt = Crypto.newNoteSalt()
        val fresh = Crypto.newNoteSalt()
        val file = "mine.jpg.enc"
        vault.putAttachment(file, photo.size.toLong(), photo.inputStream())
        val synced = Note(id = "n", title = "Планы", encrypted = true, salt = salt, body = sealed("прежний", salt, "было"), updatedAt = 1_000)
        val there = synced.copy(salt = fresh, body = sealed("новый", fresh, "там"), updatedAt = 3_000).laidOver(synced, foreign = false)
        db.notes().put(synced.copy(remindAt = 9_000, bioUnlock = true, bioWrapped = "обёртка", folderId = "папка"))
        assertTrue(vm.put(db.notes().byId("n")!!.copy(body = sealed("прежний", salt, "здесь"), media = file, updatedAt = 2_000), revision = true, seen = Seen(1_000)))

        val mine = db.notes().byId("n")!!
        val received = readPackage(packageOf(listOf(there), "отправитель", emptyList()) { error(it) })!!
        val plan = planApply(listOf(mine), received.payload, MergeMode.NEWER) { "$it (копия)" }
        assertEquals(1, plan.copies.size)
        assertTrue(vm.applySync(plan, received))

        val (taken, own) = db.notes().allIds().map { db.notes().byId(it)!! }.partition { it.id == "n" }.toList().map { it.single() }
        assertEquals("там", read(taken, "новый"))
        assertEquals(listOf(9_000L, false, 0), listOf(taken.remindAt, taken.bioUnlock, db.revisions().byNote("n").size))
        assertEquals("здесь", read(own, "прежний"))
        assertEquals(listOf("было"), db.revisions().byNote(own.id).map { read(own, "прежний", it.body) })
        assertEquals(listOf("Планы (копия)", 0L, "обёртка", "папка", file), listOf(own.title, own.remindAt, own.bioWrapped, own.folderId, own.media))
        vm.tidyMedia(System.currentTimeMillis() + 2 * MEDIA_GRACE_MS)
        assertArrayEquals(photo, vault.openAttachment(file)!!.use { it.readBytes() })
        // Ещё раз — ничего нового.
        assertEquals(0, planApply(listOf(taken, own), received.payload, MergeMode.NEWER) { it }.changes)

        // Её правили и выбросили, а прежний текст вернули из копии: он не остаётся в корзине один.
        db.notes().put(own.copy(body = sealed("прежний", salt, "правка"), deletedAt = 5_000))
        db.notes().put(mine)
        val skipped = HashSet<String>()
        assertTrue(vm.applySync(planApply(listOf(mine), received.payload, MergeMode.NEWER) { it }, received, skipped))
        val back = db.notes().byId(own.id)!!
        assertEquals("правка" to 0L, read(back, "прежний") to back.deletedAt)
        assertEquals(listOf("здесь", "было"), db.revisions().byNote(own.id).map { read(back, "прежний", it.body) })
        assertEquals(emptySet<String>(), skipped)

        // Ей сменили пароль, а прежний текст снова вернули: в её истории он не открылся бы — ложится ещё одной заметкой.
        val other = Crypto.newNoteSalt()
        db.revisions().forget(own.id)
        val locked = own.copy(salt = other, body = sealed("другой", other, "правка"))
        db.notes().put(locked)
        db.notes().put(mine)
        // Та же отдельная с того телефона: здесь лежит другая, которой план не видел, и отчёт о ней не врёт.
        val both = readPackage(packageOf(listOf(own.copy(title = "Там"), there), "отправитель", emptyList()) { error(it) })!!
        assertTrue(vm.applySync(planApply(listOf(mine), both.payload, MergeMode.NEWER) { it }, both, skipped))
        val apart = db.notes().allIds().map { db.notes().byId(it)!! }.single { it.id != "n" && it.id != own.id }
        assertEquals("здесь", read(apart, "прежний"))
        assertEquals(locked, db.notes().byId(own.id))
        assertEquals(emptyList<Revision>(), db.revisions().byNote(own.id))
        assertEquals(setOf(own.id), skipped)

        // Другой пароль у отдельной приехал этой же синхронизацией — порядок заметок в пакете ничего не решает.
        val rekeyed = locked.copy(updatedAt = own.updatedAt + 1, past = own.version())
        for (order in listOf(listOf(there, rekeyed), listOf(rekeyed, there))) {
            db.clearAllTables()
            listOf(mine, own).forEach { db.notes().put(it) }
            val pack = readPackage(packageOf(order, "отправитель", emptyList()) { error(it) })!!
            assertTrue(vm.applySync(planApply(listOf(mine, own), pack.payload, MergeMode.NEWER) { it }, pack))
            val texts = db.notes().allIds().map { db.notes().byId(it)!! }.filter { it.salt == salt }.map { read(it, "прежний") }
            assertEquals(listOf("здесь"), texts)
        }
    }

    /** Строку заметки успели сменить, пока смотрели на план: не ложится ни присланная, ни наша отдельной. */
    @Test
    fun отдельная_заметка_не_ложится_без_присланной() = runBlocking {
        val db = Db.get(context)
        val vm = NotesVm(ApplicationProvider.getApplicationContext<Application>())
        vm.startup.join()
        val mine = Note(id = "n", title = "Планы", encrypted = true, salt = "c29sdA==", body = "0LrQvtC0", updatedAt = 1_000)
        val received = readPackage(packageOf(listOf(mine.copy(salt = "0YHQvtC70Yw=", body = "0YjQuNGE", updatedAt = 2_000)), "отправитель", emptyList()) { error(it) })!!
        val plan = planApply(listOf(mine), received.payload, MergeMode.NEWER) { it }
        val changed = mine.copy(pinned = true, updatedAt = 1_001)
        db.notes().put(changed)

        val skipped = HashSet<String>()
        vm.applySync(plan, received, skipped)

        assertEquals(setOf("n", plan.copies.single().id), skipped)
        assertEquals(listOf(changed), db.notes().allIds().map { db.notes().byId(it) })
    }

    @Test
    fun вложение_которое_уже_есть_второй_раз_не_передаётся() = runBlocking {
        val existing = "already-here.jpg"
        vault.putAttachment(existing, photo.size.toLong(), photo.inputStream())
        val note = Note(title = "С фото", media = existing)
        Db.get(context).notes().put(note)

        // Опись этого телефона: в ней и заметки, и уже лежащие файлы.
        val manifest = manifestOf(
            notes = listOf(note),
            device = "получатель",
            key = newSessionKeys().public,
            files = vault.attachmentNames(),
        )
        // Тот же файл у отправителя, но заметка изменена — уедет только заметка.
        val changed = note.copy(title = "С фото и подписью", updatedAt = note.updatedAt + 1_000)
        val plan = planSend(listOf(changed), manifest, vault.attachmentSizes())

        assertEquals(listOf(changed.id), plan.notes.map { it.id })
        assertEquals(emptyList<String>(), plan.files.map { it.name })
    }
}
