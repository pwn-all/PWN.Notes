package com.pwnall.note

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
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

        assertEquals(pinned, db.notes().byId(note.id))
        assertEquals(emptyList<Revision>(), db.revisions().byNote(note.id))

        // Присланное ложится со своей датой, пусть она и старше нашей: на том телефоне лежит такая же.
        val older = readPackage(packageOf(listOf(note), "отправитель", emptyList()) { error(it) })!!
        assertTrue(vm.applySync(planApply(listOf(pinned), older.payload, MergeMode.INCOMING) { it }, older))
        assertEquals(note, db.notes().byId(note.id))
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
