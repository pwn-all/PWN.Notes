package com.pwnall.note

import android.app.Application
import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ProviderInfo
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.pwnall.note.ui.TooBigToSeal
import com.pwnall.note.ui.importFile
import com.pwnall.note.ui.mediaSource
import com.pwnall.note.ui.readMedia
import com.pwnall.note.ui.saveMedia
import com.pwnall.note.ui.saveMediaStream
import com.pwnall.note.ui.savedHere
import com.pwnall.note.ui.sealedLimit
import com.pwnall.note.vault.Space
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.crypto.SecretKey

/**
 * Жизнь вложений: смена защиты, история, общие файлы, стирание, обрезка, данные прежних выпусков.
 *
 * Что проверяется всегда:
 * - у защищённой заметки каждый файл — и нынешний, и из истории — `.enc` и открывается её ключом,
 *   а открытой копии его содержимого на диске нет;
 * - файл, на который ссылается хоть кто-то (заметка, чужая копия, шаблон, версия), не стирается;
 * - файл, на который не ссылается никто, не остаётся лежать.
 *
 * Ключи выводятся с одной итерацией (соль `1:…` — законный формат): проверяется здесь не PBKDF2.
 */
@RunWith(AndroidJUnit4::class)
class MediaLifecycleTest {

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val db = Db.get(context)
    private val vault get() = Vault.current!!
    private lateinit var vm: NotesVm

    private val photo = byteArrayOf(1, 2, 3)
    private val other = byteArrayOf(4, 5, 6)
    private val third = byteArrayOf(7, 8, 9)

    @Before
    fun startClean() = runBlocking {
        db.clearAllTables()
        vault.deleteAttachments(vault.attachmentNames())
        File(context.cacheDir, "plain").deleteRecursively()
        savedHere.clear()
        vm = NotesVm(app)
        vm.startup.join()
    }

    /** Хранилище, выросшее под большие вложения, следующему тесту не достаётся: заводится заново. */
    @After
    fun shrink() = runBlocking {
        if (Vault.file(context).length() < 64 shl 20) return@runBlocking
        Vault.lock()
        Vault.file(context).delete()
        TestVault.ensure(context)
    }

    // ------------------------------------------------------------------ помощники

    private fun image(file: String) = Block(type = BlockType.IMAGE, file = file)

    private fun text(html: String) = Block(html = html)

    private fun file(bytes: ByteArray, key: SecretKey? = null): String = saveMedia(context, bytes, "jpg", key)

    private fun exists(name: String) = vault.hasAttachment(name)

    /** Вложение «записано давно»: уборка меряет возраст по времени записи этим процессом. */
    private fun age(name: String, ms: Long) { savedHere[name] = System.currentTimeMillis() - ms }

    /** Все имена вложений хранилища. */
    private fun names() = vault.attachmentNames()

    /** Сырые байты вложения — как лежат (у `.enc` это шифротекст). */
    private fun raw(name: String) = vault.openAttachment(name)!!.use { it.readBytes() }

    /** Открытые копии этих байтов среди вложений. */
    private fun plainCopies(bytes: ByteArray) =
        names().filter { !it.endsWith(".enc") && raw(it).contentEquals(bytes) }

    private fun newSalt() = "1:" + Crypto.newSalt().b64()

    private fun open(body: String, key: SecretKey?): List<Block> =
        decodeBlocks(if (body.startsWith("[")) body else Crypto.decrypt(key!!, body.unb64())!!.decodeToString())

    private suspend fun note(id: String) = db.notes().byId(id)!!

    private suspend fun history(id: String) = db.revisions().byNote(id)

    /** Сохраняет заметку так, как её сохранил бы редактор: тело под ключом, `media` по блокам. */
    private suspend fun save(id: String, key: SecretKey?, vararg blocks: Block, bg: String = "", revision: Boolean = true) {
        val list = blocks.toList()
        val text = list.encode()
        val stored = db.notes().byId(id) ?: Note(id = id, encrypted = key != null)
        vm.put(
            stored.copy(
                body = key?.let { Crypto.encrypt(it, text.toByteArray()).b64() } ?: text,
                media = mediaOf(list, bg),
                bgPhoto = bg,
                updatedAt = stored.updatedAt + 1,
            ),
            revision,
        )
    }

    private suspend fun protect(id: String, from: SecretKey? = null): SecretKey {
        val salt = newSalt()
        val key = Crypto.noteKey("пароль", salt)
        val target = note(id)
        vm.rekey(target, target.title, open(target.body, from), from, key, salt, "")
        return key
    }

    private suspend fun unprotect(id: String, key: SecretKey) {
        val target = note(id)
        vm.rekey(target, target.title, open(target.body, key), key, null, "", "")
    }

    /** Заметка насовсем — тем же путём, что вычистка корзины через [TRASH_DAYS] дней. */
    private suspend fun purge(id: String) {
        db.notes().put(note(id).copy(deletedAt = 1))
        NotesVm(app).startup.join()
    }

    private fun namesOf(media: String?) = namesOf(listOf(media), names())

    /** Все файлы заметки: нынешние и из истории. */
    private suspend fun filesOf(id: String) = namesOf(note(id).media) + history(id).flatMap { namesOf(it.media) }

    /** Защищённая заметка целиком под ключом: тело, история, файлы; открытых копий [contents] нет. */
    private suspend fun assertSealed(id: String, key: SecretKey, vararg contents: ByteArray) {
        assertNotNull(open(note(id).body, key))
        history(id).forEach { assertFalse("версия открытым текстом", it.body.startsWith("[")) }
        filesOf(id).forEach { name ->
            assertTrue("$name не .enc", name.endsWith(".enc"))
            assertNotNull("$name не открывается ключом заметки", readMedia(context, name, key))
        }
        contents.forEach { assertEquals("открытая копия", emptyList<String>(), plainCopies(it)) }
    }

    /** Версия истории, в которой есть файл, — её блоки, открытые ключом. */
    private suspend fun versionWithFile(id: String, key: SecretKey?): List<Block> =
        history(id).map { open(it.body, key) }.first { blocks -> blocks.any { it.file.isNotBlank() } }

    // ------------------------------------------------------------------ установка защиты

    /** Та самая ошибка: картинку убрали, потом защитили — она оставалась открытой навсегда. */
    @Test
    fun картинка_убранная_до_защиты_закрывается_и_остаётся_в_истории() = runBlocking {
        val a = file(photo)
        save("n", null, image(a))
        save("n", null, text("без картинки"))
        assertEquals(listOf(a), namesOf(history("n").single().media))

        val key = protect("n")

        assertFalse(exists(a))
        assertSealed("n", key, photo)
        val old = versionWithFile("n", key).single { it.file.isNotBlank() }
        assertArrayEquals(photo, readMedia(context, old.file, key))
    }

    /** Файл в заметке и в её версиях переезжает один раз и под одно имя: история не ломается. */
    @Test
    fun вложение_из_заметки_и_истории_переезжает_под_одно_имя() = runBlocking {
        val a = file(photo)
        save("n", null, image(a))
        save("n", null, image(a), text("подпись"))

        val key = protect("n")

        val current = namesOf(note("n").media).single()
        history("n").forEach { assertEquals(listOf(current), namesOf(it.media)) }
        history("n").forEach { revision ->
            assertEquals(listOf(current), open(revision.body, key).map { it.file }.filter { it.isNotBlank() })
        }
        assertFalse(exists(a))
        assertSealed("n", key, photo)
    }

    /** Файл, вставленный и убранный между двумя версиями, не держит никто — при защите он стирается сразу. */
    @Test
    fun вставленное_и_убранное_между_версиями_стирается_при_защите_сразу() = runBlocking {
        save("n", null, text("начало"))
        save("n", null, text("начало"), text("ещё"))
        val a = file(photo)
        save("n", null, text("начало"), text("ещё"), image(a), revision = false)
        save("n", null, text("начало"), text("ещё"), revision = false)
        assertTrue(exists(a))

        val key = protect("n")

        assertFalse("открытая копия пережила защиту", exists(a))
        assertSealed("n", key, photo)
    }

    /** Старый снимок фона держит версия; при защите он закрывается вместе с ней. */
    @Test
    fun прежний_снимок_фона_закрывается_вместе_с_историей() = runBlocking {
        val bg1 = file(photo)
        val bg2 = file(other)
        save("n", null, text("фон"), bg = bg1)
        save("n", null, text("фон"), bg = bg2)
        assertTrue(bg1 in namesOf(history("n").single().media))

        val key = protect("n")

        assertFalse(exists(bg1))
        assertFalse(exists(bg2))
        assertTrue(note("n").bgPhoto.endsWith(".enc"))
        assertArrayEquals(other, readMedia(context, note("n").bgPhoto, key))
        val old = history("n").flatMap { namesOf(it.media) }.map { readMedia(context, it, key) }
        assertTrue(old.any { it.contentEquals(photo) })
        assertSealed("n", key, photo, other)
    }

    /**
     * Запись остановили или картинка догрузилась, пока заметка переходила под новый ключ: файл лёг
     * под старым ключом (открытым) и переходит под новый, а открытая копия стирается.
     */
    @Test
    fun вложение_доехавшее_посреди_смены_защиты_переходит_под_новый_ключ() = runBlocking {
        save("n", null, text("x"))
        val key = protect("n")
        val arrived = file(photo)

        val adopted = vm.adopt(listOf(image(arrived)), null, key).single()

        assertFalse(exists(arrived))
        assertTrue(adopted.file.endsWith(".enc"))
        assertArrayEquals(photo, readMedia(context, adopted.file, key))
    }

    /** Файла нет на диске (не доехал с синхронизации) — защита не падает и имя не теряет. */
    @Test
    fun отсутствующий_файл_не_роняет_защиту() = runBlocking {
        val a = file(photo)
        save("n", null, image("missing.jpg"), image(a))

        val key = protect("n")

        val names = namesOf(note("n").media)
        assertTrue("missing.jpg" in names)
        assertArrayEquals(photo, readMedia(context, names.single { it != "missing.jpg" }, key))
    }

    // ------------------------------------------------------------------ снятие и смена защиты

    @Test
    fun снятие_защиты_открывает_и_заметку_и_историю_и_их_файлы() = runBlocking {
        val a = file(photo)
        val h = file(other)
        save("n", null, image(a), image(h))
        save("n", null, image(a))
        val key = protect("n")

        unprotect("n", key)

        val stored = note("n")
        assertFalse(stored.encrypted)
        assertEquals("", stored.salt)
        assertTrue(stored.body.startsWith("["))
        history("n").forEach { assertTrue(it.body.startsWith("[")) }
        filesOf("n").forEach { name ->
            assertFalse("$name всё ещё .enc", name.endsWith(".enc"))
            assertNotNull(readMedia(context, name, null))
        }
        assertEquals(emptyList<String>(), names().filter { it.endsWith(".enc") })
        // Самая старая версия — та, где были обе картинки.
        val old = open(history("n").last().body, null).map { it.file }.filter { it.isNotBlank() }
        assertEquals(setOf(photo.toList(), other.toList()), old.map { readMedia(context, it, null)!!.toList() }.toSet())
    }

    /** Смена пароля — это снятие и новая защита: вся история открывается новым ключом. */
    @Test
    fun смена_пароля_переводит_историю_на_новый_ключ() = runBlocking {
        save("n", null, text("начало"))
        val k1 = protect("n")
        // Уже под защитой: картинку добавили, версию сохранили, картинку убрали.
        val h = file(photo, k1)
        save("n", k1, image(h))
        save("n", k1, text("без картинки"))

        // Обе смены говорят хранилищу, что заметка с историей теперь неразделимы ([Db.REKEYED]).
        val sql = db.openHelper.writableDatabase
        sql.execSQL("CREATE TEMP TABLE seen_marks (id TEXT)")
        sql.execSQL("CREATE TEMP TRIGGER seen_marks_ai AFTER INSERT ON _dirty WHEN NEW.tbl = '${Db.REKEYED}' BEGIN INSERT INTO seen_marks VALUES (NEW.id); END")
        val k2 = try {
            unprotect("n", k1)
            protect("n")
        } finally {
            sql.execSQL("DROP TRIGGER seen_marks_ai")
        }
        assertEquals(2, sql.query("SELECT COUNT(*) FROM seen_marks WHERE id = 'n'").use { it.moveToFirst(); it.getInt(0) })
        sql.execSQL("DROP TABLE seen_marks")

        assertSealed("n", k2, photo)
        names().filter { it.endsWith(".enc") }.forEach { name ->
            assertNotNull("$name остался под старым ключом", readMedia(context, name, k2))
        }
        val old = versionWithFile("n", k2).single { it.file.isNotBlank() }
        assertArrayEquals(photo, readMedia(context, old.file, k2))
    }

    // ------------------------------------------------------------------ общие файлы

    /** Заметка из шаблона делит с ним файл: её защита не трогает шаблон. */
    @Test
    fun общий_с_шаблоном_файл_переживает_защиту_копии() = runBlocking {
        val t = file(photo)
        db.notes().put(Note(id = "template", template = true, body = listOf(image(t)).encode(), media = t))
        val copy = vm.newFromTemplate(note("template"))

        val key = protect(copy.id)

        assertTrue(exists(t))
        assertArrayEquals(photo, readMedia(context, t, null))
        assertSealed(copy.id, key)

        // Шаблон стёрт — открытый файл больше не держит никто.
        purge("template")
        assertFalse(exists(t))
        assertSealed(copy.id, key)
    }

    /** Версия копии держит общий файл: стирание шаблона его не уносит. */
    @Test
    fun версия_копии_держит_общий_файл_после_стирания_шаблона() = runBlocking {
        val t = file(photo)
        db.notes().put(Note(id = "template", template = true, body = listOf(image(t)).encode(), media = t))
        val copy = vm.newFromTemplate(note("template"))
        save(copy.id, null, text("картинку убрали"))

        purge("template")

        assertTrue(exists(t))
        assertEquals(listOf(t), history(copy.id).flatMap { namesOf(it.media) })
    }

    /** Копия синхронизации «обе версии» делит `.enc` с оригиналом: снятие защиты с одной не портит другую. */
    @Test
    fun снятие_защиты_с_одной_из_копий_не_трогает_общий_файл() = runBlocking {
        val salt = newSalt()
        val key = Crypto.noteKey("пароль", salt)
        val a = file(photo, key)
        val body = Crypto.encrypt(key, listOf(image(a)).encode().toByteArray()).b64()
        db.notes().put(Note(id = "a", encrypted = true, salt = salt, body = body, media = a))
        db.notes().put(Note(id = "b", encrypted = true, salt = salt, body = body, media = a))

        unprotect("a", key)

        assertTrue(exists(a))
        assertArrayEquals(photo, readMedia(context, a, key))
        assertEquals(a, note("b").media)
    }

    // ------------------------------------------------------------------ стирание и обрезка

    @Test
    fun стирание_уносит_файлы_истории_но_не_чужие() = runBlocking {
        val current = file(photo)
        val historyOnly = file(other)
        val shared = file(third)
        save("n", null, image(historyOnly), image(shared))
        save("n", null, image(current))
        save("keeper", null, image(shared))

        purge("n")

        assertFalse(exists(current))
        assertFalse(exists(historyOnly))
        assertTrue(exists(shared))
        assertEquals(emptyList<Revision>(), history("n"))
    }

    /** Правка, которой в полном хранилище не хватило места, стёртых заметок не держит: место освобождают они. */
    @Test
    fun стирание_освобождает_полное_хранилище_и_при_несохранённой_правке() {
        val big = file(ByteArray(3_000_000) { it.toByte() })
        val kept = file(photo)
        val versions = listOf("cleared" to file(other), "single" to file(third))
        runBlocking {
            save("gone", null, image(big))
            save("edited", null, image(kept))
            versions.forEach { (id, file) ->
                save(id, null, image(file))
                save(id, null, text("картинку убрали"))
            }
            repeat(3) { save("moved", null, text("текст $it")) }
            checkpoint(context)
        }
        TestVault.full {
            runBlocking {
                db.notes().put(note("edited").copy(body = listOf(text("п".repeat(150_000))).encode(), media = ""))
                assertFalse(vault.persist.flush())
                assertTrue("${vault.persist.error.value}", vault.persist.error.value is Space.NoSpaceException)
                // На диске — прежняя заметка, и её картинка ещё нужна.
                assertEquals(emptyList<String>(), dropFiles(context, listOf(kept)))
                assertTrue(exists(kept))

                vm.clearHistory("cleared")
                vm.deleteRevision(history("single").single().id)
                versions.forEach { (id, file) ->
                    assertNull("стёртая история $id вернулась бы после замка", vault.space.entry(Records.revisions(id)))
                    assertFalse(exists(file))
                    assertNotNull(vault.space.entry(Records.note(id)))
                }
                // Стёрли одну из версий, а прочие забрала синхронизация: у новой хозяйки они ещё не записаны.
                vm.deleteRevision(history("moved").first().id)
                db.revisions().move("moved", "edited")
                assertFalse("правка легла раньше, чем освободили место", vault.persist.flush())
                assertNotNull("переехавшие версии не лежат нигде", vault.space.entry(Records.revisions("moved")))

                purge("gone")

                assertNull("стёртая вернулась бы после замка", vault.space.entry(Records.note("gone")))
                assertFalse(exists(big))
                assertTrue(vault.persist.flush())
                assertEquals(listOf(kept), dropFiles(context, listOf(kept)))
            }
        }
    }

    @Test
    fun стирание_защищённой_заметки_уносит_её_файлы_целиком() = runBlocking {
        val a = file(photo)
        save("n", null, image(a))
        save("n", null, text("убрали"))
        protect("n")
        val files = names()
        assertTrue(files.isNotEmpty())

        purge("n")

        assertEquals(emptyList<String>(), names())
    }

    /** Файл держит только самая старая версия: обрезка истории её выбрасывает — и файл с ней. */
    @Test
    fun обрезка_истории_стирает_файлы_выброшенных_версий() = runBlocking {
        val old = file(photo)
        val kept = file(other)
        save("n", null, image(old))
        save("n", null, image(kept))
        repeat(REVISIONS) { save("n", null, image(kept), text("правка $it")) }

        assertEquals(REVISIONS, history("n").size)
        assertFalse(exists(old))
        assertTrue(exists(kept))
    }

    // ------------------------------------------------------------------ данные прежних выпусков

    /**
     * Версии прежних выпусков без списка файлов. Открытые разбираются при запуске; зашифрованные
     * держат `.enc` до открытия заметки; открытая копия в истории защищённой заметки закрывается,
     * как только заметку открывают ключом.
     */
    @Test
    fun версии_прежних_выпусков_разбираются_при_запуске_и_при_открытии() = runBlocking {
        val threeDays = 3L * 24 * 60 * 60 * 1000
        val salt = newSalt()
        val key = Crypto.noteKey("пароль", salt)
        val current = file(photo, key)
        val leak = file(other)
        val orphan = file(third)
        val orphanEnc = file(third, key)
        val fresh = file(byteArrayOf(0))
        listOf(current, leak, orphan, orphanEnc).forEach { age(it, threeDays) }
        db.notes().put(
            Note(
                id = "s", encrypted = true, salt = salt, media = current,
                body = Crypto.encrypt(key, listOf(image(current)).encode().toByteArray()).b64(),
            )
        )
        db.revisions().put(Revision(noteId = "s", title = "до защиты", body = listOf(image(leak)).encode(), at = 1))
        db.revisions().put(
            Revision(
                noteId = "s", title = "после защиты", at = 2,
                body = Crypto.encrypt(key, listOf(image(current)).encode().toByteArray()).b64(),
            )
        )

        Upgrade.migrate(context)

        val byTitle = history("s").associateBy { it.title }
        assertEquals(leak, byTitle.getValue("до защиты").media)
        assertNull(byTitle.getValue("после защиты").media)
        assertFalse("открытая сирота", exists(orphan))
        assertTrue("неоткрытая версия может держать .enc", exists(orphanEnc))
        assertTrue("без ключа утечку не закрыть, а стереть — потерять историю", exists(leak))
        assertTrue("свежий файл ещё пишется", exists(fresh))

        vm.seal("s", key)

        assertFalse(exists(leak))
        assertSealed("s", key, other)
        assertEquals(current, history("s").associateBy { it.title }.getValue("после защиты").media)

        vm.tidyMedia()
        assertFalse("неизвестных версий не осталось", exists(orphanEnc))
        assertTrue(exists(current))
    }

    /** Открытые версии обычной заметки прежнего выпуска: файлы держатся, пока жива версия. */
    @Test
    fun открытая_версия_прежнего_выпуска_держит_свои_файлы() = runBlocking {
        val h = file(photo)
        age(h, 3L * 24 * 60 * 60 * 1000)
        db.notes().put(Note(id = "p", body = listOf(text("x")).encode()))
        db.revisions().put(Revision(noteId = "p", title = "", body = listOf(image(h)).encode(), at = 1))

        Upgrade.migrate(context)

        assertTrue(exists(h))
        assertEquals(h, history("p").single().media)
    }

    /** Зашифрованная версия у заметки без защиты: соль стёрта, открыть её нечем — файлов у неё нет. */
    @Test
    fun зашифрованная_версия_открытой_заметки_считается_без_файлов() = runBlocking {
        val dead = Crypto.encrypt(Crypto.noteKey("старый", newSalt()), listOf(text("x")).encode().toByteArray()).b64()
        db.notes().put(Note(id = "p", body = listOf(text("x")).encode()))
        db.revisions().put(Revision(noteId = "p", title = "", body = dead, at = 1))

        Upgrade.migrate(context)

        assertEquals("", history("p").single().media)
    }

    /**
     * Такую версию приносит и перенос 3.x, а с ним — ничьи `.enc`: первая же уборка отпускает и их. Но не когда не прочлась
     * сама заметка: была ли она защищена, неизвестно, и файлы её версий ещё могут понадобиться.
     */
    @Test
    fun ничьё_зашифрованное_вложение_после_переноса_уходит_с_уборкой() = runBlocking {
        val key = Crypto.noteKey("старый", newSalt())
        val dead = Crypto.encrypt(key, listOf(text("x")).encode().toByteArray()).b64()
        val orphan = file(photo, key)
        age(orphan, 2 * MEDIA_GRACE_MS)
        db.notes().put(Note(id = "p", body = listOf(text("x")).encode()))
        db.revisions().put(Revision(noteId = "p", title = "", body = dead, at = 1))
        db.revisions().put(Revision(noteId = "lost", title = "", body = dead, at = 1))

        vm.tidyMedia()
        assertNull(history("lost").single().media)
        assertTrue("версия непрочитанной заметки держит .enc", exists(orphan))

        db.revisions().forget("lost")
        vm.tidyMedia()
        assertEquals("", history("p").single().media)
        assertFalse(exists(orphan))
    }

    /**
     * Версия прежнего выпуска под давно сменённым ключом (защиту снимали и ставили заново): открыть её
     * нечем. После открытия заметки она больше ничего не держит — тело остаётся, файл уходит с уборкой.
     */
    @Test
    fun версия_под_чужим_ключом_отпускает_свои_файлы() = runBlocking {
        save("n", null, text("x"))
        val key = protect("n")
        val foreign = Crypto.noteKey("старый", newSalt())
        val deadFile = file(photo, foreign)
        age(deadFile, 2 * MEDIA_GRACE_MS)
        val body = Crypto.encrypt(foreign, listOf(image(deadFile)).encode().toByteArray()).b64()
        db.revisions().put(Revision(noteId = "n", title = "чужая", body = body, at = 0))

        vm.tidyMedia()
        assertTrue("пока версия не открыта, её .enc не трогаем", exists(deadFile))

        vm.seal("n", key)

        val dead = history("n").single { it.title == "чужая" }
        assertEquals("", dead.media)
        assertEquals(body, dead.body)
        vm.tidyMedia()
        assertFalse(exists(deadFile))
    }

    @Test
    fun повторное_открытие_ничего_не_переписывает() = runBlocking {
        val a = file(photo)
        save("n", null, image(a))
        save("n", null, text("убрали"))
        val key = protect("n")
        vm.seal("n", key)
        val before = history("n")
        val files = names().toSet()

        vm.seal("n", key)

        assertEquals(before, history("n"))
        assertEquals(files, names().toSet())
    }

    /**
     * Прежний выпуск вернул в защищённую заметку открытый файл (откат к версии до защиты, синхронизация
     * со старым телефоном). Открытие ключом закрывает и его — до того, как заметку получит редактор.
     */
    @Test
    fun открытый_файл_в_самой_защищённой_заметке_закрывается_при_открытии() = runBlocking {
        val salt = newSalt()
        val key = Crypto.noteKey("пароль", salt)
        val plain = file(photo)
        val body = Crypto.encrypt(key, listOf(image(plain)).encode().toByteArray()).b64()
        db.notes().put(Note(id = "s", encrypted = true, salt = salt, body = body, media = plain, updatedAt = 42))

        vm.seal("s", key)

        val sealed = note("s")
        // На миллисекунду свежее: синхронизация должна увидеть закрытую версию новее, а список — почти не заметить.
        assertEquals(43L, sealed.updatedAt)
        assertFalse(exists(plain))
        assertSealed("s", key, photo)
        assertEquals(sealed.media, open(sealed.body, key).single().file)
    }

    // ------------------------------------------------------------------ уборка

    /**
     * Первый запуск после обновления: копия шаблона держит общий файл только старой версией, а шаблон
     * как раз пора вычистить из корзины. Пока перенос не прочитал старые версии, не стирается ничего —
     * даже если вычистка успела раньше него (перенос оборвался, и приложение открыли без него).
     */
    @Test
    fun пока_перенос_не_закончен_не_стирается_ничего() = runBlocking {
        val t = file(photo)
        val orphan = file(other)
        listOf(t, orphan).forEach { age(it, 2 * MEDIA_GRACE_MS) }
        db.notes().put(Note(id = "template", template = true, body = listOf(image(t)).encode(), media = t, deletedAt = 1))
        db.notes().put(Note(id = "copy", body = listOf(text("картинку убрали")).encode()))
        db.revisions().put(Revision(noteId = "copy", title = "", body = listOf(image(t)).encode(), at = 1))

        NotesVm(app).startup.join()
        vm.tidyMedia()
        assertNull(db.notes().byId("template"))
        assertTrue("вычистка корзины до переноса", exists(t))

        Upgrade.migrate(context)

        assertTrue(exists(t))
        assertEquals(t, history("copy").single().media)
        assertFalse("после переноса уборка снова работает", exists(orphan))
    }

    /** Пока хоть одна старая версия не прочитана, её файлом может оказаться любой — не стирается ничего. */
    @Test
    fun пока_старая_версия_не_прочитана_файлы_не_стираются() = runBlocking {
        val held = file(photo)
        val orphan = file(other)
        listOf(held, orphan).forEach { age(it, 2 * MEDIA_GRACE_MS) }
        db.notes().put(Note(id = "p", body = listOf(text("x")).encode()))
        db.revisions().put(Revision(noteId = "p", title = "", body = listOf(image(held)).encode(), at = 1))

        mediaLock.withLock {
            assertEquals(emptyList<String>(), dropFiles(context, listOf(held, orphan)))
            sweepMedia(context, System.currentTimeMillis())
        }
        assertTrue(exists(held))
        assertTrue(exists(orphan))

        Upgrade.readHistory(context)
        mediaLock.withLock { sweepMedia(context, System.currentTimeMillis()) }
        assertTrue(exists(held))
        assertFalse(exists(orphan))
    }

    /** Версия с рисунками больше окна курсора Android (2 МБ): целиком её не прочесть, но перенос на ней не встаёт. */
    @Test
    fun перенос_разбирает_версию_больше_окна_курсора() = runBlocking {
        val a = file(photo)
        val huge = listOf(text("я".repeat(3_000_000)), image(a)).encode()
        db.notes().put(Note(id = "big", body = listOf(text("x")).encode()))
        db.revisions().put(Revision(noteId = "big", title = "", body = huge, at = 1))

        Upgrade.migrate(context)

        assertEquals(listOf<String?>(a), db.revisions().allMedia())
        assertTrue(exists(a))
    }

    /**
     * Процесс убили посреди переноса: часть версий прочитана и записана, часть — нет. Следующий запуск
     * продолжает с того же места, прочитанное не трогает, и ни один файл по дороге не теряется.
     */
    @Test
    fun перенос_продолжается_после_обрыва_и_не_повторяет_сделанное() = runBlocking {
        db.notes().put(Note(id = "p", body = listOf(text("x")).encode()))
        val names = (0 until 100).map { file(byteArrayOf(it.toByte())).also { name -> age(name, 2 * MEDIA_GRACE_MS) } }
        names.forEachIndexed { i, name ->
            db.revisions().put(Revision(noteId = "p", title = "$i", body = listOf(image(name)).encode(), at = i.toLong()))
        }
        // Первые сорок прочитаны до обрыва — с пометкой, чтобы было видно, что второй раз их не читают.
        history("p").filter { it.title.toInt() < 40 }.forEach { db.revisions().setMedia(it.id, "${it.title}-done ${names[it.title.toInt()]}") }

        Upgrade.migrate(context)
        Upgrade.migrate(context)

        val media = history("p").associate { it.title.toInt() to it.media }
        (0 until 40).forEach { assertEquals("$it-done ${names[it]}", media[it]) }
        (40 until 100).forEach { assertEquals(names[it], media[it]) }
        assertFalse(db.revisions().anyUnknownPlain())
        names.forEach { assertTrue(it, exists(it)) }
    }

    /** Перенос отмечается сделанным только в конце — и второй раз не идёт. */
    @Test
    fun перенос_ставит_отметку_и_не_повторяется() = runBlocking {
        val prefs = Prefs(context)
        prefs.dataVersion = 0
        val a = file(photo)
        db.notes().put(Note(id = "p", body = listOf(text("x")).encode()))
        db.revisions().put(Revision(noteId = "p", title = "первая", body = listOf(image(a)).encode(), at = 1))

        assertEquals(Upgrade.State.Ready, Upgrade.run(context))

        assertEquals(DATA_VERSION, prefs.dataVersion)
        assertEquals(a, history("p").single().media)
        db.revisions().put(Revision(noteId = "p", title = "вторая", body = listOf(image(a)).encode(), at = 2))
        assertEquals(Upgrade.State.Ready, Upgrade.run(context))
        assertNull("перенос не повторился", history("p").single { it.title == "вторая" }.media)
    }

    /** Прежние выпуски брали расширение из имени файла как есть — с пробелами. Такой файл жив, пока на него ссылаются. */
    @Test
    fun имя_с_пробелом_не_считается_ничьим() = runBlocking {
        val spaced = "legacy.03 page 1"
        vault.putAttachment(spaced, photo.size.toLong(), photo.inputStream())
        age(spaced, 2 * MEDIA_GRACE_MS)
        save("n", null, Block(type = BlockType.FILE, file = spaced))

        vm.tidyMedia()
        assertTrue(exists(spaced))

        save("m", null, text("x"))
        protect("m")
        assertTrue(exists(spaced))
    }

    /** Вложения с именами 3.x, только что записанные: уборка их ещё не тронет, стереть может лишь само стирание. */
    private fun legacyFiles(seed: Int): List<String> = legacyNames(seed).onEach {
        vault.putAttachment(it, photo.size.toLong(), photo.inputStream())
        age(it, 0)
    }

    private fun attached(names: List<String>) = names.map { Block(type = BlockType.FILE, file = it) }.toTypedArray()

    @Test
    fun файлы_с_именами_прежних_выпусков_стираются_сразу_с_заметкой_версией_и_историей() = runBlocking {
        val (current, version, older) = List(3) { legacyFiles(it) }
        save("n", null, *attached(older))
        save("n", null, *attached(version))
        save("n", null, *attached(current))

        vm.deleteRevision(history("n").first { it.media == mediaOf(attached(version).toList(), "") }.id)
        assertEquals((current + older).toSet(), names().toSet())
        vm.clearHistory("n")
        assertEquals(current.toSet(), names().toSet())
        db.notes().put(note("n").copy(deletedAt = 1))
        vm.purge(note("n")).join()
        assertEquals(emptyList<String>(), names())
    }

    @Test
    fun защита_и_копия_берут_файлы_с_именами_прежних_выпусков_целиком() = runBlocking {
        val files = legacyFiles(0)
        save("n", null, *attached(files))
        save("n", null, *attached(files), text("правка"))
        val backup = ByteArrayOutputStream()
        val manifest = backupOf(vault).use { content -> exportNotes(backup, content, password = null) { vault.openAttachment(it) } }
        assertEquals(emptyList<String>(), manifest.missing)

        val key = protect("n")
        assertSealed("n", key, photo)
        assertEquals(files.size, names().size)
        assertTrue("в версии остались куски имён", history("n").all { version -> version.media!!.split(' ').all(::exists) })

        // Файл с тем же именем, но другим содержимым, занявший место, назван целиком.
        db.clearAllTables()
        vault.deleteAttachments(names())
        val taken = files.first { ' ' in it }
        vault.putAttachment(taken, other.size.toLong(), other.inputStream())
        val kept = mutableListOf<String>()
        assertEquals(1, importBackup(context, backup.toByteArray().inputStream(), null) { kept += it })
        assertEquals(listOf(taken), kept)
        assertEquals(files.toSet(), names().toSet())
        (files - taken).forEach { assertArrayEquals(it, photo, readMedia(context, it, null)) }
    }

    /** Файл, который держит редактор в другом окне и ещё не сохранил, не трогают ни защита, ни уборка. */
    @Test
    fun файл_открытого_редактора_не_стирается_из_другого_окна() = runBlocking {
        val held = file(photo)
        age(held, 2 * MEDIA_GRACE_MS)
        val owner = Any()
        LiveMedia.hold(owner, setOf(held))
        try {
            save("n", null, text("x"))
            protect("n")
            vm.tidyMedia()
            assertTrue(exists(held))
        } finally {
            LiveMedia.release(owner)
        }
        vm.tidyMedia()
        assertFalse(exists(held))
    }

    /** Заметку удалили сразу после выбора фона: `media` ещё без него, но снимок держит колонка фона. */
    @Test
    fun снимок_фона_держится_и_без_записи_в_media() = runBlocking {
        val bg = file(photo)
        age(bg, 2 * MEDIA_GRACE_MS)
        db.notes().put(Note(id = "n", body = listOf(text("x")).encode(), bgPhoto = bg, deletedAt = System.currentTimeMillis()))

        vm.tidyMedia()

        assertTrue(exists(bg))
    }

    /** «Стереть скрытые» уносит и ту скрытую заметку, что лежит в корзине, — с файлами. */
    /** Файл записан, заметка — нет (процесс убили между шагами): уборка его стирает, но не раньше часа. */
    @Test
    fun брошенные_файлы_стираются_уборкой_не_раньше_часа() = runBlocking {
        val old = file(photo)
        val fresh = file(other)
        val used = file(third)
        age(old, 2 * MEDIA_GRACE_MS)
        age(used, 2 * MEDIA_GRACE_MS)
        save("n", null, image(used))

        vm.tidyMedia()

        assertFalse(exists(old))
        assertTrue(exists(fresh))
        assertTrue(exists(used))
    }

    /** Версии заметки, которой уже нет (её стёрли, а историю — не успели), не держат её файлы вечно. */
    @Test
    fun версии_стёртой_заметки_убираются_при_запуске() = runBlocking {
        val h = file(photo)
        age(h, 2 * MEDIA_GRACE_MS)
        db.revisions().put(Revision(noteId = "ghost", title = "", body = listOf(image(h)).encode(), at = 1, media = h))

        Upgrade.migrate(context)

        assertEquals(emptyList<Revision>(), history("ghost"))
        assertFalse(exists(h))
    }

    /** Файл, брошенный умершим процессом (картинку убрали и приложение закрыли), не ждёт часа. */
    @Test
    fun файл_умершего_процесса_стирается_сразу() = runBlocking {
        val orphan = file(photo)
        // Умерший процесс — это вложение без отметки о записи в этом.
        savedHere.remove(orphan)

        vm.tidyMedia()

        assertFalse(exists(orphan))
    }

    /** Временные файлы, пережившие свой процесс: зашифрованные нынешние и открытые копии прежних выпусков. */
    @Test
    fun уборка_стирает_временные_копии_пережившие_процесс() = runBlocking {
        val hourAgo = System.currentTimeMillis() - 2 * MEDIA_GRACE_MS
        val plainDir = File(context.cacheDir, "plain").apply { mkdirs() }
        val scratch = File(plainDir, "play_x.m4a").apply { writeBytes(photo); setLastModified(hourAgo) }
        val live = File(EphemeralFile.dir(context), "e-live").apply { writeBytes(photo) }
        val shot = File(File(context.cacheDir, "camera").apply { mkdirs() }, "shot_1.jpg")
            .apply { writeBytes(photo); setLastModified(hourAgo) }
        val opened = File(context.cacheDir, "Паспорт.pdf").apply { writeBytes(photo); setLastModified(hourAgo) }

        vm.tidyMedia()

        assertFalse(scratch.exists())
        assertTrue(live.exists())
        assertFalse(shot.exists())
        assertFalse(opened.exists())
    }

    // ------------------------------------------------------------------ большие вложения

    /** Открытое вложение из [length] нулей: хранилище пишет его потоком. */
    private fun big(length: Long): String {
        val zeros = object : InputStream() {
            override fun read() = 0
            override fun read(b: ByteArray, off: Int, len: Int) = len.also { b.fill(0, off, off + len) }
        }
        return saveMediaStream(context, zeros, length, "bin", null)
    }

    /** Версия, на которую не хватило памяти, не мёртвая: защиту не меняют, и ни она, ни её снимок не пропадают. */
    @Test
    fun нехватка_памяти_на_версии_не_стирает_её_снимка() = runBlocking {
        val key = Crypto.noteKey("пароль", newSalt())
        val old = file(photo, key)
        save("n", key, image(old))
        save("n", key, text("без снимка"))
        val before = note("n") to history("n")
        val starved = object : SecretKey by key {
            override fun getEncoded(): ByteArray = throw OutOfMemoryError()
        }
        val salt = newSalt()

        val failure = runCatching { vm.rekey(before.first, "", listOf(text("без снимка")), starved, Crypto.noteKey("новый", salt), salt, "") }

        assertTrue("$failure", failure.exceptionOrNull() is OutOfMemoryError)
        assertEquals(before, note("n") to history("n"))
        assertTrue(exists(old))
    }

    /** Пока заметку закрывали паролем, её закрепили из списка: дата сдвинулась, а текст прежний — защита встаёт. */
    @Test
    fun закрепление_посреди_смены_ключа_её_не_срывает() = runBlocking {
        save("n", null, text("тайна"))
        val salt = newSalt()
        val key = Crypto.noteKey("пароль", salt)
        var pins = 0
        val pinning = object : SecretKey by key {
            override fun getEncoded(): ByteArray {
                if (pins++ == 0) runBlocking { db.change("n") { it.copy(pinned = true) } }
                return key.encoded
            }
        }

        vm.rekey(note("n"), "", open(note("n").body, null), null, pinning, salt, "")

        assertTrue(pins > 0)
        assertTrue(note("n").encrypted)
        assertTrue(note("n").pinned)
        assertEquals("тайна", open(note("n").body, key).single().html)
    }

    /** Наибольшее вложение, которое берёт защищённая заметка, проходит всю её жизнь: иначе предел обманывал бы. */
    @Test
    fun вложение_в_самый_предел_закрывается_меняет_пароль_и_открывается_обратно() = runBlocking {
        val length = sealedLimit()
        save("n", null, Block(type = BlockType.FILE, file = big(length)))

        val first = protect("n")
        val second = protect("n", first)
        mediaSource(context, open(note("n").body, second).single().file, second)!!.use { assertEquals(length, it.size) }
        unprotect("n", second)

        val back = open(note("n").body, null).single().file
        assertFalse(back.endsWith(".enc"))
        assertEquals(length, vault.attachmentLength(back))
    }

    /** Раньше приложение падало от нехватки памяти. Теперь защиту не ставят, а заметка и файл целы. */
    @Test
    fun защита_заметки_с_вложением_больше_предела_не_ставится_и_ничего_не_портит() = runBlocking {
        val huge = big(sealedLimit() + 1)
        val small = file(photo)
        save("n", null, Block(type = BlockType.FILE, file = huge), image(small))

        assertTrue(runCatching { protect("n") }.exceptionOrNull() is TooBigToSeal)

        assertFalse(note("n").encrypted)
        assertEquals(setOf(huge, small), names().toSet())
        // И в архив открытое вложение ложится потоком, какого бы размера ни было.
        val sink = object : OutputStream() {
            override fun write(b: Int) = Unit
            override fun write(b: ByteArray, off: Int, len: Int) = Unit
        }
        assertEquals(0, exportNoteZip(context, sink, note("n"), key = null, pdf = false))
    }

    /** Большой открытый файл в защищённой заметке прежнего выпуска не мешает закрыть остальные. */
    @Test
    fun файл_больше_предела_не_оставляет_открытыми_остальные() = runBlocking {
        val key = Crypto.noteKey("пароль", newSalt())
        val huge = big(sealedLimit() + 1)
        save("s", key, image(file(photo)), Block(type = BlockType.FILE, file = huge))

        vm.seal("s", key)

        val (small, left) = open(note("s").body, key).map { it.file }
        assertArrayEquals(photo, readMedia(context, small, key))
        assertTrue("$small не .enc", small.endsWith(".enc"))
        assertEquals(huge, left)
    }

    @Test
    fun файл_больше_предела_в_защищённую_заметку_не_ложится() = runBlocking {
        val source = File(context.cacheDir, "big.bin")
        try {
            RandomAccessFile(source, "rw").use { it.setLength(sealedLimit() + 1) }

            assertNull(importFile(context, Uri.fromFile(source), Crypto.noteKey("пароль", newSalt())))
            assertEquals(emptyList<String>(), names())
        } finally {
            source.delete()
        }
    }

    // ------------------------------------------------------------------ копии и синхронизация

    /**
     * Старая копия восстанавливается после того, как заметку защитили: сама заметка пропускается
     * (её id уже есть), а открытый файл из копии не должен остаться лежать.
     */
    @Test
    fun восстановление_старой_копии_не_возвращает_открытый_файл() = runBlocking {
        val a = file(photo)
        save("n", null, image(a))
        val backup = ByteArrayOutputStream()
        exportNotes(backup, listOf(note("n")), password = null) { vault.openAttachment(it) }
        val key = protect("n")
        assertFalse(exists(a))

        val added = importBackup(context, backup.toByteArray().inputStream(), null)

        assertEquals(0, added)
        assertFalse("открытая копия вернулась из архива", exists(a))
        assertSealed("n", key, photo)
    }

    /** Картинка лежит в архиве, а в PDF рядом её нет: об этом говорится, как и при выгрузке одного PDF. */
    @Test
    fun PDF_в_архиве_сообщает_о_картинках_которых_в_нём_нет() = runBlocking {
        val broken = file(ByteArray(3_000) { 7 })
        save("n", null, text("текст"), image(broken))
        val archive = ByteArrayOutputStream()

        assertEquals(1, exportNoteZip(context, archive, note("n"), key = null, pdf = true))
        assertTrue("media/$broken" in readZip(archive.toByteArray()))
        assertEquals(0, exportNoteZip(context, ByteArrayOutputStream(), note("n"), key = null, pdf = false))
        // Нет и в папке — это та же картинка, а не вторая.
        vault.deleteAttachments(listOf(broken))
        assertEquals(1, exportNoteZip(context, ByteArrayOutputStream(), note("n"), key = null, pdf = true))
    }

    /** Не копия — мусор или чужой zip без описи заметок: ошибка, а не «восстановлено 0», и не меняется ничего. */
    @Test
    fun восстановление_не_копии_ошибка_и_ничего_не_меняет() = runBlocking {
        val before = names().toSet()
        assertNull(importBackup(context, "это не копия".byteInputStream(), null))
        val stray = ByteArrayOutputStream()
        ZipOutputStream(stray).use { zip ->
            zip.putNextEntry(ZipEntry("prefs.json"))
            zip.write("""{"dictation_language":"xx"}""".toByteArray())
            zip.putNextEntry(ZipEntry("media/stray.jpg"))
            zip.write(photo)
        }
        assertNull(importBackup(context, stray.toByteArray().inputStream(), null))
        assertNull(vault.prefs["dictation_language"])
        assertEquals(before, names().toSet())
    }

    /** Место кончилось посреди восстановления: это не «копия не читается», и повтор её вернёт. */
    @Test
    fun восстановление_без_места_называет_место() {
        val backup = ByteArrayOutputStream()
        val a = file(ByteArray(100_000) { it.toByte() })
        runBlocking {
            save("n", null, image(a))
            exportNotes(backup, listOf(note("n")), password = null) { vault.openAttachment(it) }
        }
        db.clearAllTables()
        vault.deleteAttachments(listOf(a))
        fun restore() = runBlocking { runCatching { importBackup(context, backup.toByteArray().inputStream(), null) } }

        val failure = TestVault.full { restore() }.exceptionOrNull()

        assertTrue("$failure", failure is Space.NoSpaceException)
        assertEquals(1, restore().getOrThrow())
        assertTrue(exists(a))
    }

    /** Копия приносит вид, но не правила замка и напоминаний, а связи между её заметками строятся заново. */
    @Test
    fun восстановление_приносит_вид_и_связи_но_не_замок() = runBlocking {
        val keys = listOf("app_lock", "background_reminders", "dictation_language")
        val before = keys.associateWith { vault.prefs[it] }
        keys.forEach { vault.prefs[it] = null }
        val backup = ByteArrayOutputStream()
        exportNotes(
            backup,
            BackupContent(
                notes = listOf(
                    Note(id = "from", title = "Откуда", body = listOf(text("см. [[Куда]]")).encode()),
                    Note(id = "to", title = "Куда"),
                    Note(id = "x".repeat(20_000)),
                ),
                prefs = mapOf("app_lock" to "false", "background_reminders" to "true", "dictation_language" to "xx"),
            ),
            password = null,
        ) { null }
        try {
            assertEquals(2, importBackup(context, backup.toByteArray().inputStream(), null))
            assertEquals(listOf(null, null, "xx"), keys.map { vault.prefs[it] })
            assertEquals(listOf("from"), db.links().backlinks("to"))
            assertTrue(vault.persist.flush())
        } finally {
            before.forEach { (key, value) -> vault.prefs[key] = value }
        }
    }

    /** Открытая копия, оборванная после описи заметок, — ошибка, а не «восстановлено» без истории и вложений. */
    @Test
    fun обрезанная_копия_не_восстанавливается() = runBlocking {
        val backup = ByteArrayOutputStream()
        ZipOutputStream(backup).use { zip ->
            zip.putNextEntry(ZipEntry("notes.json"))
            zip.write(json.encodeToString(listOf(Note(id = "cut"))).toByteArray())
            zip.closeEntry()
            zip.flush()
            val cut = backup.size()
            zip.putNextEntry(ZipEntry("revisions.json"))
            zip.write("[]".toByteArray())
            zip.closeEntry()
            assertNull(importBackup(context, backup.toByteArray().copyOf(cut).inputStream(), null))
        }
        assertNull(db.notes().byId("cut"))
        // Целая копия прежних выпусков описи не имеет — и восстанавливается.
        assertEquals(1, importBackup(context, backup.toByteArray().inputStream(), null))
    }

    /** Бомба в копии отвергается и ничего не оставляет, а честную копию предел не задевает, сколько бы она ни весила. */
    @Test
    fun копия_не_разворачивается_во_много_раз_больше_себя() = runBlocking {
        fun copy(vararg files: ByteArray) = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                zip.putNextEntry(ZipEntry("notes.json"))
                zip.write("[]".toByteArray())
                files.forEachIndexed { i, bytes ->
                    zip.putNextEntry(ZipEntry("media/$i.bin"))
                    zip.write(bytes)
                }
            }
        }.toByteArray().inputStream()
        val before = names().toSet()

        assertThrows(Space.NoSpaceException::class.java) {
            runBlocking { importBackup(context, copy(ByteArray(1 shl 20), ByteArray(1 shl 20)), null, spare = 1L shl 20) }
        }
        // И россыпь пустых вложений: каждое занимает блок.
        assertThrows(Space.NoSpaceException::class.java) {
            runBlocking { importBackup(context, copy(*Array(200) { ByteArray(0) }), null, spare = 100_000) }
        }
        assertEquals(before, names().toSet())
        // Своя копия возвращается, как бы хорошо вложение ни сжималось.
        val own = ByteArrayOutputStream()
        exportNotes(own, BackupContent(listOf(Note(id = "log", media = "log.bin")), attachments = listOf("log.bin")), null) { ByteArray(1 shl 20).inputStream() }
        assertEquals(1, importBackup(context, own.toByteArray().inputStream(), null, spare = 0))
        assertEquals(1 shl 20, vault.openAttachment("log.bin")!!.use { it.readBytes() }.size)
    }

    /** Размер и хэш вложения сверяются с описью: испорченное вложение — не восстановление. */
    @Test
    fun вложение_не_по_описи_не_восстанавливается() = runBlocking {
        val backup = ByteArrayOutputStream()
        ZipOutputStream(backup).use { zip ->
            fun entry(name: String, bytes: ByteArray) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
            entry("notes.json", json.encodeToString(listOf(Note(id = "n", media = "a.jpg"))).toByteArray())
            entry("media/a.jpg", other)
            entry("manifest.json", json.encodeToString(BackupManifest(notes = 1, files = listOf(BackupFile("a.jpg", 3, "00")))).toByteArray())
        }
        assertNull(importBackup(context, backup.toByteArray().inputStream(), null))
        assertNull(db.notes().byId("n"))
        assertFalse(exists("a.jpg"))
        // Своей заметке этого файла как раз недостаёт: чужой за него не выдаётся — целая копия его уже не заменила бы.
        save("here", null, image("a.jpg"))
        assertNull(importBackup(context, backup.toByteArray().inputStream(), null))
        assertFalse(exists("a.jpg"))
    }

    /** Копия оборвалась на вложении, которое здесь повреждено, или уже после него: уцелевшее остаётся, а с ним и замена из целой. */
    @Test
    fun оборванная_копия_не_стирает_повреждённого_вложения() = runBlocking {
        val bytes = ByteArray(100_000) { (it * 31).toByte() }
        val name = file(bytes)
        save("n", null, image(name), image(file(bytes)))
        val backup = ByteArrayOutputStream()
        exportNotes(backup, listOf(note("n")), password = null) { vault.openAttachment(it) }
        val entry = vault.space.entry(Records.attachment(name))!!
        repeat(entry.replicas) { vault.container.randomizeBlock(entry.block(entry.chunks - 1, it)) }
        assertFalse(vault.attachmentReads(name))

        for (cut in listOf(150_000, 50_000)) {
            assertNull(importBackup(context, backup.toByteArray().copyOf(backup.size() - cut).inputStream(), null))
            assertTrue(exists(name))
            assertArrayEquals(bytes.copyOf(4_000), ByteArray(4_000).also { head -> vault.openAttachment(name)!!.use { java.io.DataInputStream(it).readFully(head) } })
        }
        // Целая копия его возвращает.
        assertEquals(0, importBackup(context, backup.toByteArray().inputStream(), null))
        assertArrayEquals(bytes, raw(name))
    }

    /** Большое вложение копии читается минутами: замок останавливает его посреди, а не ждёт конца. */
    @Test
    fun замок_не_ждёт_вложения_которое_ещё_читается_из_копии() {
        val media = ByteArray(4 shl 20).also { java.util.Random(1).nextBytes(it) }
        val backup = ByteArrayOutputStream()
        runBlocking {
            exportNotes(backup, BackupContent(listOf(Note(id = "big", media = "big.bin")), attachments = listOf("big.bin")), null) { media.inputStream() }
        }
        val started = java.util.concurrent.CountDownLatch(1)
        val taken = java.util.concurrent.atomic.AtomicInteger()
        val slow = object : FilterInputStream(backup.toByteArray().inputStream()) {
            override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, minOf(len, 8_192)).also {
                Thread.sleep(20)
                if (taken.addAndGet(maxOf(it, 0)) > 100_000) started.countDown()
            }
        }
        val restoring = kotlin.concurrent.thread { runBlocking { runCatching { importBackup(context, slow, null) } } }
        assertTrue(started.await(60, java.util.concurrent.TimeUnit.SECONDS))
        try {
            runBlocking { Vault.lock() }
            assertTrue("замок дочитал копию: ${taken.get()} из ${backup.size()}", taken.get() < backup.size())
            restoring.join(60_000)
        } finally {
            TestVault.ensure(context)
        }
        assertFalse(exists("big.bin"))
    }

    /** Имя в чужой копии дважды: записано первое, и опись сверяется с ним, а не с тем, что прочитано вторым. */
    @Test
    fun второе_вложение_под_тем_же_именем_не_сходит_за_записанное() {
        val (first, second) = List(2) { n -> ByteArray(5_000) { (it + n).toByte() } }
        val sum = java.security.MessageDigest.getInstance("SHA-256").digest(second).joinToString("") { "%02x".format(it) }
        val backup = ByteArrayOutputStream()
        ZipOutputStream(backup).use { zip ->
            fun put(name: String, bytes: ByteArray) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
            }
            put("notes.json", "[]".toByteArray())
            put("media/one.bin", first)
            put("media/two.bin", second)
            put("manifest.json", json.encodeToString(BackupManifest(files = listOf(BackupFile("one.bin", 5_000, sum)))).toByteArray())
        }
        // ZipOutputStream одного имени дважды не пишет, а разборщик читает.
        val doubled = backup.toString("ISO-8859-1").replace("media/two.bin", "media/one.bin").toByteArray(Charsets.ISO_8859_1)

        assertNull(runBlocking { importBackup(context, doubled.inputStream(), null) })
        assertFalse(exists("one.bin"))
    }

    /** Опись, которая не влезает в память, — отказ, а не падение посреди восстановления или проверки. */
    @Test
    fun опись_больше_памяти_это_отказ() {
        val file = File(context.cacheDir, "bomb.zip")
        try {
            ZipOutputStream(file.outputStream().buffered()).use { zip ->
                zip.putNextEntry(ZipEntry("notes.json"))
                zip.write("""[{"id":"""".toByteArray())
                val long = ByteArray(1 shl 20) { 'x'.code.toByte() }
                repeat((Runtime.getRuntime().maxMemory() / 4 shr 20).toInt() + 2) { zip.write(long) }
            }
            assertThrows(ArchiveTooBig::class.java) { runBlocking { file.inputStream().use { importBackup(context, it, null) } } }
            assertFalse(file.inputStream().use { verifyBackup(it, null, BackupManifest()) })
        } finally {
            file.delete()
        }
    }

    /** Заметки поодиночке невелики, а все вместе в память не помещаются: проверка отвечает то же, что восстановление. */
    @Test
    fun проверка_не_пропускает_копию_которую_не_примет_восстановление() {
        val file = File(context.cacheDir, "many.zip")
        val count = (Runtime.getRuntime().maxMemory() / 2 shr 20).toInt() + 2
        try {
            ZipOutputStream(file.outputStream().buffered()).use { zip ->
                val long = ByteArray(1 shl 20) { 'x'.code.toByte() }
                zip.putNextEntry(ZipEntry("notes.json"))
                repeat(count) {
                    zip.write((if (it == 0) "[" else ",").toByteArray() + "{\"id\":\"many$it\",\"body\":\"".toByteArray())
                    zip.write(long)
                    zip.write("\"}".toByteArray())
                }
                zip.write("]".toByteArray())
                zip.putNextEntry(ZipEntry("revisions.json"))
                zip.write("[]".toByteArray())
                zip.putNextEntry(ZipEntry("folders.json"))
                zip.write("[]".toByteArray())
                zip.putNextEntry(ZipEntry("manifest.json"))
                zip.write(json.encodeToString(BackupManifest(notes = count)).toByteArray())
            }
            assertFalse(file.inputStream().use { verifyBackup(it, null, BackupManifest(notes = count)) })
            assertThrows(ArchiveTooBig::class.java) { runBlocking { file.inputStream().use { importBackup(context, it, null) } } }
        } finally {
            file.delete()
        }
    }

    /** Чужая копия несёт сколько угодно версий: ложится столько, сколько их бывает, а не влезающее в память — отказ. */
    @Test
    fun лишние_версии_чужой_копии_не_приносятся() = runBlocking {
        val versions = (1_000 downTo 1).map { Revision(noteId = "crowded", title = "$it", body = "x".repeat(1_000), at = it.toLong(), media = "") }
        val copy = ByteArrayOutputStream()
            .also { exportNotes(it, BackupContent(listOf(Note(id = "crowded")), versions), password = null) { null } }.toByteArray()

        assertThrows(ArchiveTooBig::class.java) { runBlocking { importBackup(context, copy.inputStream(), null, room = 10_000) } }
        assertNull(db.notes().byId("crowded"))
        // Память занимают и заголовки, и имена файлов.
        for (heavy in listOf(Revision(noteId = "crowded", title = "x".repeat(10_000), body = "", at = 1, media = ""),
            Revision(noteId = "crowded", title = "", body = "", at = 1, media = "x".repeat(10_000)))) {
            val titled = ByteArrayOutputStream()
                .also { exportNotes(it, BackupContent(listOf(Note(id = "crowded")), listOf(heavy)), password = null) { null } }.toByteArray()
            assertThrows(ArchiveTooBig::class.java) { runBlocking { importBackup(context, titled.inputStream(), null, room = 10_000) } }
        }

        assertEquals(1, importBackup(context, copy.inputStream(), null, room = 2L * REVISIONS * 1_010))
        assertEquals(versions.take(REVISIONS).map { it.title }, history("crowded").map { it.title })
    }

    /** История одной заметки больше всей памяти приложения не записывается, но её текст и правки остальных ложатся. */
    @Test
    fun непомерная_история_не_держит_остальных_правок() = runBlocking {
        val body = "x".repeat((Runtime.getRuntime().maxMemory() / REVISIONS).toInt())
        // Одной транзакцией: иначе наблюдатель успел бы записать начало истории.
        db.withTransaction {
            db.notes().put(Note(id = "a-giant", title = "Большая"))
            repeat(REVISIONS) { db.revisions().put(Revision(noteId = "a-giant", title = "$it", body = body, at = it + 1L, media = "")) }
            db.notes().put(Note(id = "small", title = "Мелкая"))
        }
        try {
            assertFalse(vault.persist.flush())
            assertNotNull(vault.space.entry(Records.note("small")))
            assertNotNull(vault.space.entry(Records.note("a-giant")))
            assertNull(vault.space.entry(Records.revisions("a-giant")))

            // Защиту сменили: заметка под новым ключом с историей под прежним осталась бы без неё навсегда.
            db.withTransaction {
                db.notes().put(note("a-giant").copy(title = "Под другим ключом"))
                db.markDirty(listOf(Db.REKEYED to "a-giant"))
            }
            assertFalse(vault.persist.flush())
            assertEquals("Большая", json.decodeFromString<NoteRecord>(vault.space.get(Records.note("a-giant"))!!.decodeToString()).note.title)
        } finally {
            db.revisions().forget("a-giant")
        }
        assertTrue(vault.persist.flush())
    }

    /** Копия не собралась: пустой файл выбора места стирается, а прежняя копия под тем же именем — нет. */
    @Test
    fun несобранная_копия_стирает_только_пустой_файл() = runBlocking {
        for ((size, gone) in listOf(0L to true, 5L to false, null to false)) {
            var deleted = false
            val provider = object : ContentProvider() {
                override fun onCreate() = true
                override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, sort: String?) =
                    MatrixCursor(arrayOf(OpenableColumns.SIZE)).apply { addRow(arrayOf<Any?>(size)) }
                override fun call(method: String, arg: String?, extras: Bundle?): Bundle? = Bundle().also { deleted = true }
                override fun getType(uri: Uri): String? = null
                override fun insert(uri: Uri, values: ContentValues?): Uri? = null
                override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
                override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0
            }
            provider.attachInfo(context, ProviderInfo().apply { authority = "docs" })
            val seen = object : ContextWrapper(context) {
                override fun getContentResolver() = ContentResolver.wrap(provider)
            }
            val uri = Uri.parse("content://docs/document/1")
            dropEmpty(seen, uri)
            assertEquals("размер $size", gone, deleted)
            // То же — выгрузка, которую замок остановил до первой записи.
            deleted = false
            vault.leaving = true
            try {
                assertTrue(runCatching { writeDocument(seen, uri) { } }.exceptionOrNull() is LockedException)
            } finally {
                vault.leaving = false
            }
            assertEquals("размер $size", gone, deleted)
        }
    }

    /** Копию бросили на полпути — ушли с экрана, заперли: файл с историей за собой не оставляет. */
    @Test
    fun брошенная_копия_не_оставляет_временного_файла() = runBlocking {
        fun files() = EphemeralFile.dir(context).list().orEmpty().toSet()
        db.notes().put(Note(id = "left"))
        repeat(REVISIONS) { db.revisions().put(Revision(noteId = "left", title = "$it", body = "x".repeat(1 shl 20), at = it + 1L, media = "")) }
        val before = files()
        val work = launch(Dispatchers.IO) { backupOf(vault).close() }
        while (work.isActive && files() == before) Thread.sleep(1)
        work.cancelAndJoin()
        assertEquals(before, files())
    }

    /** История — до двадцати версий на заметку — целиком в память не помещается, а копия делается и восстанавливается. */
    @Test
    fun история_больше_предела_описи_едет_в_копию_и_обратно() = runBlocking {
        val file = File(context.cacheDir, "long.zip")
        val body = listOf(text("x".repeat(1 shl 18))).encode()
        val count = (Runtime.getRuntime().maxMemory() / 4 shr 18).toInt() / REVISIONS + 1
        try {
            for (n in 1..count) {
                db.notes().put(Note(id = "long$n", title = "Длинная $n", body = body))
                repeat(REVISIONS) { db.revisions().put(Revision(noteId = "long$n", title = "$it", body = body, at = it + 1L, media = "")) }
            }
            val manifest = backupOf(vault).use { content ->
                file.outputStream().use { out -> exportNotes(out, content, password = null) { null } }
            }
            assertEquals(count * REVISIONS, manifest.revisions)
            assertTrue(file.inputStream().use { verifyBackup(it, null, manifest) })
            db.clearAllTables()
            assertTrue(vault.persist.flush())

            assertEquals(count, file.inputStream().use { importBackup(context, it, null) })
            assertEquals(List(REVISIONS) { body }, db.history("long$count").map { it.body })
            // До хранилища она дошла несколькими коммитами: после замка на месте всё, и первое, и последнее.
            TestVault.reopen(context)
            for (n in 1..count) assertEquals(REVISIONS, vault.db.revisions().byNoteFitting("long$n").size)
            assertEquals(body, vault.db.history("long$count").last().body)
        } finally {
            file.delete()
        }
    }

    /** Снимок, который ещё держит редактор другого окна, ни в одной заметке не числится: в копии ему не место. */
    @Test
    fun в_копию_не_едет_то_что_держит_только_открытый_редактор() = runBlocking {
        val shown = file(photo)
        val held = file(other)
        save("n", null, image(shown))
        try {
            LiveMedia.hold(this@MediaLifecycleTest, setOf(shown, held))
            assertEquals(listOf(shown), backupOf(vault).use { it.attachments })
        } finally {
            LiveMedia.release(this@MediaLifecycleTest)
        }
    }

    /**
     * Под именем вложения из копии здесь уже лежит другой файл: он остаётся, но восстановленная заметка покажет не то,
     * что было в копии, — и об этом сказано. Тот же файл под тем же именем — не расхождение.
     */
    @Test
    fun другой_файл_под_тем_же_именем_остаётся_и_назван() = runBlocking {
        val same = file(photo)
        val clash = file(other)
        suspend fun copyWith(vararg files: Pair<String, ByteArray>, id: String) = ByteArrayOutputStream().also { out ->
            exportNotes(out, listOf(Note(id = id, media = files.joinToString(" ") { it.first })), password = null) { name ->
                files.toMap()[name]?.inputStream()
            }
        }.toByteArray().inputStream()
        val kept = mutableListOf<String>()

        assertEquals(1, importBackup(context, copyWith(same to photo, clash to photo, id = "restored"), null) { kept += it })

        assertEquals(listOf(clash), kept)
        assertArrayEquals(other, vault.openAttachment(clash)!!.use { it.readBytes() })
        // Заметка уже есть — её вложения не из копии, и говорить не о чем.
        kept.clear()
        assertEquals(0, importBackup(context, copyWith(clash to photo, id = "restored"), null) { kept += it })
        assertEquals(emptyList<String>(), kept)
    }

    /** Чужая копия: заметка с отрицательной датой удаления видна, а версия без списка файлов не держит чужих вложений. */
    @Test
    fun восстановленное_видно_и_не_останавливает_уборку() = runBlocking {
        val body = listOf(text("x"), image("a.jpg")).encode()
        val backup = ByteArrayOutputStream()
        exportNotes(
            backup,
            BackupContent(
                notes = listOf(Note(id = "minus", deletedAt = -1, body = body, media = "a.jpg")),
                revisions = listOf(Revision(noteId = "minus", title = "", body = body, at = 1)),
            ),
            password = null,
        ) { null }

        assertEquals(1, importBackup(context, backup.toByteArray().inputStream(), null))

        assertEquals(0L, note("minus").deletedAt)
        assertEquals(listOf("a.jpg"), history("minus").map { it.media })
        assertFalse(db.revisions().anyUnknownPlain())
    }

    /** Строку длиннее двух мегабайт запрос не прочтёт: список папок и файлов падал бы при каждом запуске. */
    @Test
    fun подделанная_копия_с_полями_в_мегабайты_не_запирает_пространство() = runBlocking {
        val long = "а".repeat(1_500_000)
        val files = List(60_000) { "аа$it-снимок.jpg" }.joinToString(" ")
        val backup = ByteArrayOutputStream()
        exportNotes(
            backup,
            BackupContent(
                notes = listOf(Note(id = "long", title = long, preview = long, tag = long, media = files, bgPhoto = long, salt = long, hint = long, folderId = long)),
                revisions = listOf(Revision(noteId = "long", title = long, body = "[]", at = 1, media = files)),
                folders = listOf(Folder(id = "f", name = long, parentId = long)),
                prefs = mapOf("list_bg_opacity" to "NaN", "list_bg_blur" to "Infinity"),
                attachments = emptyList(),
            ),
            password = null,
        ) { null }
        assertEquals(1, importBackup(context, backup.toByteArray().inputStream(), null))

        assertEquals(NAME_MAX, db.folders().list().single { it.id == "f" }.name.length)
        assertEquals("long", db.notes().titles().single { it.title.startsWith("аа") }.id)
        assertEquals(1, db.notes().allMedia().count { it.startsWith("аа") })
        assertEquals(1, db.revisions().allMedia().count { it.orEmpty().startsWith("аа") })
        assertEquals(TITLE_MAX, db.note("long")!!.preview.length)
        // «NaN» — тоже число, но ползунок на нём падает.
        vault.prefs["list_bg_opacity"] = "NaN"
        assertEquals(1f to 0f, Prefs(context).listBackground.run { bgOpacity to bgBlur })
        listOf("list_bg_opacity", "list_bg_blur").forEach { vault.prefs[it] = null }
    }

    /** Выгрузка поверх прежнего файла длиннее новой: хвоста от него не остаётся. */
    @Test
    fun выгрузка_поверх_длинного_файла_не_оставляет_его_хвоста() = runBlocking {
        val file = java.io.File(context.cacheDir, "export.md").apply { writeText("прежняя выгрузка ".repeat(100)) }
        try {
            writeDocument(context, android.net.Uri.fromFile(file)) { it.write("новая".toByteArray()) }
            assertEquals("новая", file.readText())
            // Файл выбрали, когда замок уже решён: не пишется ничего, прежнее цело.
            vault.leaving = true
            assertTrue(runCatching { writeDocument(context, android.net.Uri.fromFile(file)) { it.write(1) } }.exceptionOrNull() is LockedException)
            assertEquals("новая", file.readText())
            vault.leaving = false
            // Замок решён, пока писали, — весть о погасшем экране опоздала: дописанное не выдаётся за выгрузку.
            for (shut in listOf(false, true)) {
                var closed = false
                val result = runCatching {
                    writeDocument(context, android.net.Uri.fromFile(file), { closed }) {
                        it.write(1)
                        if (shut) closed = true else vault.leaving = true
                    }
                }
                assertTrue(result.exceptionOrNull() is LockedException)
                vault.leaving = false
            }
        } finally {
            vault.leaving = false
            file.delete()
        }
    }

    /** Вложение числится, а блоки потеряны (RFC 7.3): целая копия его возвращает, есть здесь его заметка или нет. */
    @Test
    fun потерянное_вложение_возвращается_из_копии() = runBlocking {
        val name = file(photo)
        save("n", null, image(name))
        val backup = ByteArrayOutputStream()
        exportNotes(backup, listOf(note("n")), password = null) { vault.openAttachment(it) }
        vault.space.entry(Records.attachment(name))!!.blocks.forEach { vault.container.randomizeBlock(it) }
        assertTrue(vault.hasAttachment(name))
        assertFalse(vault.attachmentReads(name))

        val kept = mutableListOf<String>()
        assertEquals(0, importBackup(context, backup.toByteArray().inputStream(), null) { kept += it })

        assertArrayEquals(photo, vault.openAttachment(name)!!.use { it.readBytes() })
        assertEquals(emptyList<String>(), kept)
    }

    /**
     * Уборка после восстановления стирает только записанное им самим: вложение, которое тем временем положило
     * другое окно (в заметку ещё не попало), остаётся, а ненужное из копии — уходит.
     */
    @Test
    fun уборка_восстановления_не_трогает_чужие_новые_вложения() = runBlocking {
        val a = file(photo)
        save("n", null, image(a))
        val backup = ByteArrayOutputStream()
        exportNotes(backup, listOf(note("n")), password = null) { vault.openAttachment(it) }
        protect("n")
        var meanwhile: String? = null
        val source = object : FilterInputStream(backup.toByteArray().inputStream()) {
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (meanwhile == null) meanwhile = file(other)
                return super.read(b, off, len)
            }
        }

        assertEquals(0, importBackup(context, source, null))

        assertFalse("открытая копия вернулась из архива", exists(a))
        assertTrue("уборка восстановления стёрла чужое вложение", exists(meanwhile!!))
    }

    /**
     * Смена защиты в другом окне стирает всё, что записал этот процесс и на что никто не ссылается, а вложения копии до
     * записи её заметок как раз такие: и только что записанное, и лежавшее здесь ничьим. Их держит восстановление.
     */
    @Test
    fun смена_защиты_посреди_восстановления_не_стирает_его_вложений() = runBlocking {
        val missing = file(photo)
        val present = file(third)
        save("n", null, image(missing), image(present))
        val backup = ByteArrayOutputStream()
        exportNotes(backup, listOf(note("n")), password = null) { vault.openAttachment(it) }
        db.clearAllTables()
        vault.deleteAttachments(listOf(missing))
        save("m", null, text("другая"))
        var changed = false
        val source = object : FilterInputStream(backup.toByteArray().inputStream()) {
            // Архив дочитан: вложения уже легли, заметок ещё нет.
            override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also {
                if (it < 0 && !changed) {
                    changed = true
                    runBlocking { protect("m") }
                }
            }
        }

        assertEquals(1, importBackup(context, source, null))

        assertTrue(changed)
        listOf(missing to photo, present to third).forEach { (name, bytes) ->
            assertTrue("вложение восстановленной заметки стёрто", exists(name))
            assertArrayEquals(bytes, raw(name))
        }
    }

    /** Присланная версия заменила нашу: наша уходит в историю вместе с файлом — к ней можно откатиться. */
    @Test
    fun синхронизация_заменила_версию_и_наша_осталась_в_истории() = runBlocking {
        val old = file(photo)
        save("n", null, image(old), revision = false)
        val incomingFile = "incoming.jpg"
        val incoming = note("n").copy(
            body = listOf(image(incomingFile)).encode(), media = incomingFile, updatedAt = note("n").updatedAt + 10,
        )
        val pkg = readPackage(packageOf(listOf(incoming), "отправитель", listOf(incomingFile)) { other })!!
        val plan = planApply(listOf(note("n")), pkg.payload, MergeMode.INCOMING) { it }

        assertTrue(vm.applySync(plan, pkg))

        assertArrayEquals(other, raw(incomingFile))
        assertEquals(listOf(old), history("n").flatMap { namesOf(it.media) })
        assertTrue(exists(old))
        // Версия ушла из истории — и файл вместе с ней.
        repeat(REVISIONS) { save("n", null, image(incomingFile), text("правка $it")) }
        assertFalse(exists(old))
    }

    /** Защиту сняли на другом телефоне: версии под прежним ключом здесь не откроет уже ничто — их файлы уходят. */
    @Test
    fun синхронизация_сняла_защиту_и_версии_под_старым_ключом_отпускают_файлы() = runBlocking {
        save("n", null, text("x"))
        val key = protect("n")
        val h = file(photo, key)
        save("n", key, image(h))
        save("n", key, text("убрали"))
        assertTrue(exists(h))
        val incoming = note("n").copy(
            encrypted = false, salt = "", body = listOf(text("открыто")).encode(), media = "", updatedAt = note("n").updatedAt + 10,
            past = note("n").version(),
        )
        val pkg = readPackage(packageOf(listOf(incoming), "отправитель", emptyList()) { error(it) })!!
        val plan = planApply(listOf(note("n")), pkg.payload, MergeMode.INCOMING) { it }

        assertTrue(vm.applySync(plan, pkg))

        assertFalse(exists(h))
        history("n").filter { !it.body.startsWith("[") }.forEach { assertEquals("", it.media) }
    }

    /** Заметка лежит в корзине, а на другом телефоне жива: синхронизация не достаёт её из корзины чужой версией. */
    @Test
    fun синхронизация_не_перезаписывает_заметку_из_корзины() = runBlocking {
        val mine = file(photo)
        save("n", null, image(mine), revision = false)
        db.notes().put(note("n").copy(deletedAt = System.currentTimeMillis()))
        val incoming = note("n").copy(deletedAt = 0, body = listOf(text("чужая")).encode(), media = "", updatedAt = note("n").updatedAt + 10)
        val pkg = readPackage(packageOf(listOf(incoming), "отправитель", emptyList()) { error(it) })!!
        // Экран синхронизации видит только живые заметки: для плана этой нет.
        val plan = planApply(emptyList(), pkg.payload, MergeMode.INCOMING) { it }
        assertEquals(1, plan.added.size)

        vm.applySync(plan, pkg)

        assertTrue(note("n").deletedAt > 0)
        assertEquals(mine, note("n").media)
        assertTrue(exists(mine))
    }

    /** Пока человек смотрел на план, заметку правили в другом окне: решение было не о ней — правка остаётся. */
    @Test
    fun синхронизация_не_затирает_правку_сделанную_после_плана() = runBlocking {
        save("n", null, text("было"), revision = false)
        val incoming = note("n").copy(body = listOf(text("чужая")).encode(), updatedAt = note("n").updatedAt + 10)
        val pkg = readPackage(packageOf(listOf(incoming), "отправитель", emptyList()) { error(it) })!!
        val plan = planApply(listOf(note("n")), pkg.payload, MergeMode.INCOMING) { it }
        save("n", null, text("правка в другом окне"), revision = false)

        val skipped = HashSet<String>()
        vm.applySync(plan, pkg, skipped)

        assertEquals("правка в другом окне", open(note("n").body, null).single().html)
        assertEquals(setOf("n"), skipped)
    }

    /** Наша версия новее — присланная не легла, и её файл лежать не остаётся. */
    @Test
    fun синхронизация_оставила_нашу_версию_и_чужой_файл_не_лёг() = runBlocking {
        save("n", null, text("наша"), revision = false)
        val incomingFile = "older.jpg"
        val incoming = note("n").copy(
            body = listOf(image(incomingFile)).encode(), media = incomingFile, updatedAt = 1,
        )
        val pkg = readPackage(packageOf(listOf(incoming), "отправитель", listOf(incomingFile)) { other })!!
        val plan = planApply(listOf(note("n")), pkg.payload, MergeMode.NEWER) { it }
        assertEquals(1, plan.kept)

        vm.applySync(plan, pkg)

        assertFalse(exists(incomingFile))
    }

    /** Чужой пакет с именем, которое у нас уже занято другими байтами, наш файл не подменяет. */
    @Test
    fun пакет_не_подменяет_наш_файл_с_тем_же_именем() = runBlocking {
        val mine = file(photo)
        save("n", null, image(mine), revision = false)
        val incoming = Note(id = "m", body = listOf(image(mine)).encode(), media = mine)
        val pkg = readPackage(packageOf(listOf(incoming), "чужой", listOf(mine)) { other })!!
        val plan = planApply(emptyList(), pkg.payload, MergeMode.NEWER) { it }

        assertFalse("подмена прошла сверку", vm.applySync(plan, pkg))

        assertArrayEquals(photo, raw(mine))
    }

    /** Рабочие папки у установок общие: удаление модели речи стёрло бы то, что распаковывает установка другой. */
    @Test
    fun удаление_модели_не_трогает_идущую_установку() = runBlocking {
        val unpacked = File(packDir(context).apply { mkdirs() }, "det.onnx").apply { writeText("распаковано") }
        try {
            installing { removeModel(context) }
            assertTrue("удаление стёрло файлы идущей установки", unpacked.exists())
            removeModel(context)
            assertFalse("недособранное осталось после удаления", unpacked.exists())
        } finally {
            packDir(context).deleteRecursively()
        }
    }
}
