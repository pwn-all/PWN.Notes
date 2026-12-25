package com.pwnall.note

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.pwnall.note.ui.readMedia
import com.pwnall.note.ui.saveMedia
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import javax.crypto.SecretKey

/**
 * Защищённая заметка прежнего формата (ключ на 210 000 итераций) при открытии паролем переходит на
 * нынешний: ключ ложится в конверт под паролем на 600 000 итераций, а всё, что им зашифровано, остаётся
 * как было.
 */
@RunWith(AndroidJUnit4::class)
class NoteUpgradeTest {

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val db = Db.get(context)
    private val vault get() = Vault.current!!
    private lateinit var vm: NotesVm

    private fun exists(name: String) = vault.hasAttachment(name)

    private val photo = byteArrayOf(1, 2, 3)
    private val password = "старый пароль"

    @Before
    fun startClean() = runBlocking {
        db.clearAllTables()
        vault.deleteAttachments(vault.attachmentNames())
        vm = NotesVm(app)
        vm.startup.join()
    }

    private fun image(file: String) = Block(type = BlockType.IMAGE, file = file)

    private fun sealed(key: SecretKey, vararg blocks: Block) = Crypto.encrypt(key, blocks.toList().encode().toByteArray()).b64()

    /** Заметка, какой её оставил прежний выпуск: голая соль, ключ на 210 000, вложение и версия в истории. */
    private suspend fun legacy(id: String = "n"): Pair<Note, SecretKey> {
        val salt = Crypto.newSalt()
        val key = Crypto.deriveKey(password, salt, OLD_PBKDF2_ITERATIONS)
        val current = saveMedia(context, photo, "jpg", key)
        val old = saveMedia(context, byteArrayOf(4), "jpg", key)
        val note = Note(
            id = id, encrypted = true, salt = salt.b64(), body = sealed(key, image(current)), media = current, updatedAt = 100,
        )
        db.notes().put(note)
        db.revisions().put(Revision(noteId = id, title = "", body = sealed(key, image(old)), at = 50, media = old))
        return note to key
    }

    @Test
    fun прежняя_заметка_при_открытии_паролем_переходит_на_нынешний_формат() = runBlocking {
        val (note, key) = legacy()
        val files = vault.attachmentNames().toSet()
        val history = vm.history("n")
        assertTrue(Crypto.isOldSalt(note.salt))

        vm.upgradeSalt(note, password, key)

        val upgraded = db.notes().byId("n")!!
        assertFalse(Crypto.isOldSalt(upgraded.salt))
        assertEquals(PBKDF2_ITERATIONS, Crypto.kdfOf(upgraded.salt).first)
        assertEquals(3, upgraded.salt.split(':').size)
        // Ключ тот же: тело, файлы, история — нетронуты, и вход по отпечатку (тот же ключ) работает.
        assertArrayEquals(key.encoded, Crypto.noteKey(password, upgraded.salt).encoded)
        assertEquals(note.body, upgraded.body)
        assertEquals(note.media, upgraded.media)
        assertEquals(history, vm.history("n"))
        assertEquals(files, vault.attachmentNames().toSet())
        assertArrayEquals(photo, readMedia(context, upgraded.media, Crypto.noteKey(password, upgraded.salt)))
        // На миллисекунду свежее — чтобы синхронизация увезла новый формат.
        assertEquals(101L, upgraded.updatedAt)
        // Чужой пароль к конверту — «не тот пароль», а не чужой ключ.
        assertTrue(runCatching { Crypto.noteKey("чужой", upgraded.salt) }.isFailure)
    }

    @Test
    fun нынешняя_заметка_не_переводится_и_перевод_не_повторяется() = runBlocking {
        val (note, key) = legacy()
        vm.upgradeSalt(note, password, key)
        val once = db.notes().byId("n")!!

        vm.upgradeSalt(once, password, key)
        assertEquals(once, db.notes().byId("n"))

        val salt = Crypto.newNoteSalt()
        val fresh = Crypto.noteKey(password, salt)
        val modern = Note(id = "m", encrypted = true, salt = salt, body = sealed(fresh, image("x.jpg.enc")), updatedAt = 7)
        db.notes().put(modern)
        vm.upgradeSalt(modern, password, fresh)
        assertEquals(modern, db.notes().byId("m"))
    }

    /** Заметку, которую успели изменить в другом окне, перевод не затирает прежней версией. */
    @Test
    fun перевод_не_затирает_заметку_изменённую_тем_временем() = runBlocking {
        val (note, key) = legacy()
        val changed = note.copy(body = sealed(key, image(note.media)), updatedAt = 200)
        db.notes().put(changed)

        vm.upgradeSalt(note, password, key)

        val stored = db.notes().byId("n")!!
        assertEquals(changed.body, stored.body)
        assertFalse(Crypto.isOldSalt(stored.salt))
    }

    /** После перевода смена пароля, снятие и новая защита работают как у любой заметки. */
    @Test
    fun после_перевода_снятие_и_новая_защита_работают() = runBlocking {
        val (note, key) = legacy()
        vm.upgradeSalt(note, password, key)
        val upgraded = db.notes().byId("n")!!
        val opened = Crypto.noteKey(password, upgraded.salt)
        val blocks = decodeBlocks(Crypto.decrypt(opened, upgraded.body.unb64())!!.decodeToString())

        val (plain, plainBlocks) = vm.rekey(upgraded, "", blocks, opened, null, "", "")
        assertFalse(plain.encrypted)
        assertArrayEquals(photo, readMedia(context, plainBlocks.single().file, null))

        val salt = Crypto.newNoteSalt()
        val fresh = Crypto.noteKey("новый пароль", salt)
        val (protected, protectedBlocks) = vm.rekey(plain, "", plainBlocks, null, fresh, salt, "")
        assertEquals(2, protected.salt.split(':').size)
        assertArrayEquals(photo, readMedia(context, protectedBlocks.single().file, fresh))
    }

    /**
     * Перевод приехал синхронизацией на телефон, где заметка ещё в прежнем формате: соль другая, ключ тот
     * же. История этого телефона не хоронится — открытие ключом возвращает версиям их файлы.
     */
    @Test
    fun синхронизация_перевода_не_губит_историю_на_другом_телефоне() = runBlocking {
        val (note, key) = legacy()
        val old = vm.history("n").single().media!!
        val upgraded = note.copy(salt = Crypto.envelopeSalt(password, key), updatedAt = 101)
        val pkg = readPackage(packageOf(listOf(upgraded), "другой телефон", emptyList()) { error(it) })!!
        val plan = planApply(listOf(note), pkg.payload, MergeMode.NEWER) { it }

        assertTrue(vm.applySync(plan, pkg))
        vm.tidyMedia()
        assertTrue("пока ключа нет, .enc истории не трогают", exists(old))

        vm.seal("n", Crypto.noteKey(password, db.notes().byId("n")!!.salt))

        val history = vm.history("n")
        assertTrue(history.all { it.media != null && it.media != "" })
        assertTrue(old in namesOf(history.map { it.media }, emptyList()))
        vm.tidyMedia()
        assertTrue(exists(old))
        assertArrayEquals(byteArrayOf(4), readMedia(context, old, key))
    }

    /** А если на другом телефоне сменили пароль, версии под прежним ключом при открытии отпускают файлы. */
    @Test
    fun синхронизация_смены_пароля_отпускает_историю_под_старым_ключом() = runBlocking {
        val (note, _) = legacy()
        val old = vm.history("n").single().media!!
        com.pwnall.note.ui.savedHere[old] = System.currentTimeMillis() - 2 * MEDIA_GRACE_MS
        val salt = Crypto.newNoteSalt()
        val other = Crypto.noteKey("новый пароль", salt)
        val incoming = note.copy(salt = salt, body = sealed(other, Block(html = "там")), media = "", updatedAt = 300)
            .laidOver(note, foreign = false)
        val pkg = readPackage(packageOf(listOf(incoming), "другой телефон", emptyList()) { error(it) })!!
        val plan = planApply(listOf(note), pkg.payload, MergeMode.NEWER) { it }

        assertTrue(vm.applySync(plan, pkg))
        vm.seal("n", other)

        assertTrue(vm.history("n").all { it.media == "" })
        vm.tidyMedia()
        assertFalse(exists(old))
    }
}
