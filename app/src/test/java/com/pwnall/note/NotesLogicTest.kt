package com.pwnall.note

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import com.pwnall.note.ui.formatCoordinates
import com.pwnall.note.ui.mapsAddress
import com.pwnall.note.vault.Space
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.Base64
import java.util.Locale
import java.util.zip.ZipInputStream

/** The parts that must not silently break: encryption, block storage, and the search rules. */
class NotesLogicTest {

    @Test
    fun `note body round trips through aes and rejects a wrong password`() {
        val salt = Crypto.newSalt()
        val key = Crypto.deriveKey("correct horse", salt, PBKDF2_ITERATIONS)
        val blob = Crypto.encrypt(key, "секретный текст".toByteArray())

        assertEquals("секретный текст", Crypto.decrypt(key, blob)?.decodeToString())
        assertNull(Crypto.decrypt(Crypto.deriveKey("wrong horse", salt, PBKDF2_ITERATIONS), blob))
        assertNull(Crypto.decrypt(Crypto.deriveKey("correct horse", Crypto.newSalt(), PBKDF2_ITERATIONS), blob))
    }

    @Test
    fun `пересохранение без правок — не сохранение`() {
        val stored = Note(id = "1", title = "раз", body = "тело", updatedAt = 100)
        // Отличается только дата — значит, на диске уже лежит ровно эта заметка.
        assertTrue(stored.copy(updatedAt = 500).sameAs(stored))
        assertFalse(stored.copy(title = "два", updatedAt = 500).sameAs(stored))
        assertFalse(stored.copy(pinned = true).sameAs(stored))
        // Новой заметке совпадать не с чем: её надо записать.
        assertFalse(stored.sameAs(null))
    }

    /** Правка другого окна при отставших часах — тоже ровно на миллисекунду позже виденной: по одной новой дате её не узнать. */
    @Test
    fun `виденная дата идёт только за сдвигом с неё самой`() {
        val mine = Note(id = "1", body = "здесь", updatedAt = 100)
        val seen = Seen().apply { read(mine) }
        fun step(from: Note, to: Long) = seen.moved(Redated(from, from.copy(body = "дочитано", updatedAt = to)))
        step(mine.copy(updatedAt = 101), 102)
        step(mine.copy(updatedAt = 99), 101)
        step(mine.copy(body = "там"), 101)
        assertEquals(100L, seen.at)
        step(mine, 5_000)
        // Прочитанное с картинки приложение дописало само: лишней версии это не стоит.
        assertTrue(seen.knows(mine.copy(body = "дочитано", updatedAt = 5_000)))
    }

    @Test
    fun `виденной строку делают и дата, и текст`() {
        val mine = Note(id = "1", title = "раз", body = "здесь", updatedAt = 100)
        val seen = Seen().apply { read(mine) }
        assertTrue(seen.knows(mine.copy(pinned = true)))
        assertFalse(seen.knows(mine.copy(updatedAt = 101)))
        assertFalse("та же дата с другого телефона", seen.knows(mine.copy(body = "там")))
        assertFalse(seen.knows(mine.copy(title = "два")))
        // Помнят только дату — ей и верят.
        assertTrue(Seen(100).knows(mine))
        assertFalse(Seen().knows(mine))
    }

    @Test
    fun `сохранение редактора не возвращает заметку из корзины и архива`() {
        // Заметку открыли, а потом список выбросил её, убрал в архив и переложил — в редакторе она прежняя.
        val opened = Note(id = "1", title = "раз", body = "тело", updatedAt = 100)
        val stored = opened.copy(pinned = true, favorite = true, archived = true, template = true, folderId = "f", deletedAt = 200)
        val saved = opened.copy(title = "два", body = "новое тело", updatedAt = 300).withMarksOf(stored)

        assertEquals(stored.copy(title = "два", body = "новое тело", updatedAt = 300), saved)
    }

    @Test
    fun `encryption is randomised per save`() {
        val key = Crypto.deriveKey("pw", Crypto.newSalt(), PBKDF2_ITERATIONS)
        assertTrue(!Crypto.encrypt(key, "x".toByteArray()).contentEquals(Crypto.encrypt(key, "x".toByteArray())))
    }

    /**
     * Заметки, защищённые до 600 000 итераций, обязаны открываться всегда. Вектор снят со старого
     * кода: PBKDF2-HMAC-SHA256 на 210 000, соль 00..0f, IV 10..1b.
     */
    @Test
    fun `старая заметка открывается своим числом итераций, новая соль несёт своё`() {
        val (iterations, salt) = Crypto.kdfOf("AAECAwQFBgcICQoLDA0ODw==")
        val blob = Base64.getDecoder()
            .decode("EBESExQVFhcYGRobva7504udM28aC4Fhzk+riUXDZkuqFpPUrtvp2pEuTWwmRT7EVSnw2mQSvQ==")
        val key = Crypto.deriveKey("correct horse", Base64.getDecoder().decode(salt), iterations)

        assertEquals(OLD_PBKDF2_ITERATIONS, iterations)
        assertEquals("старая заметка", Crypto.decrypt(key, blob)?.decodeToString())
        assertEquals(PBKDF2_ITERATIONS to "AAECAwQFBgcICQoLDA0ODw==", Crypto.kdfOf("600000:AAECAwQFBgcICQoLDA0ODw=="))
    }

    /** Переводить при открытии паролем надо только заметку, чей ключ выведен на меньшем числе итераций. */
    @Test
    fun `прежняя соль считается старой, нынешняя и конверт — нет`() {
        assertTrue(Crypto.isOldSalt("AAECAwQFBgcICQoLDA0ODw=="))
        assertTrue(Crypto.isOldSalt("210000:AAECAwQFBgcICQoLDA0ODw=="))
        assertFalse(Crypto.isOldSalt("600000:AAECAwQFBgcICQoLDA0ODw=="))
        assertFalse(Crypto.isOldSalt("600000:AAECAwQFBgcICQoLDA0ODw==:EBESExQV"))
        // Битая соль — не повод что-то переписывать.
        assertFalse(Crypto.isOldSalt("abc:AAAA"))
    }

    @Test
    fun `blocks survive the json round trip`() {
        val blocks = listOf(
            Block(type = BlockType.HEAD, html = "Идеи"),
            Block(type = BlockType.CHECK, html = "Купить <b>хлеб</b>", done = true),
            Block(
                type = BlockType.AUDIO,
                file = "a.m4a.enc",
                durationMs = 4_000,
                amps = listOf(1, 2, 3),
                transcript = "встретимся завтра",
                transcriptLanguage = "ru",
            ),
        )
        assertEquals(blocks, decodeBlocks(blocks.encode()))
        assertEquals(emptyList<Block>(), decodeBlocks("not json"))
    }

    /** Экран списком держит блоки по id: на двух одинаковых он падает при каждом открытии заметки. */
    @Test
    fun `у подделанных блоков с одним id он становится своим у каждого`() {
        val twins = listOf(Block(id = "x", html = "раз"), Block(id = "x", html = "два"), Block(id = "y", html = "три"))
        val read = decodeBlocks(twins.encode())
        assertEquals(twins.map { it.html }, read.map { it.html })
        assertEquals(listOf("x", "y"), listOf(read[0].id, read[2].id))
        assertEquals(3, read.map { it.id }.toSet().size)
    }

    /** Чужой заголовок на мегабайты поле ввода не покажет, а потерять его нельзя. */
    @Test
    fun `длинный заголовок целиком уходит в текст кусками`() {
        val text = listOf(Block(html = "текст"))
        assertEquals("План" to text, shortTitle("План", text))
        val long = "а".repeat(TITLE_MAX - 1) + "😀" + "<b>".repeat(TITLE_MAX)
        val (title, blocks) = shortTitle(long, text)
        assertEquals("а".repeat(TITLE_MAX - 1), title)
        assertEquals(text.single(), blocks.last())
        assertTrue(blocks.dropLast(1).all { it.html.htmlToPlainText().length <= TITLE_MAX })
        assertEquals(long, blocks.dropLast(1).joinToString("") { it.html.htmlToPlainText() })
    }

    @Test
    fun `предел ввода не режет эмодзи пополам`() {
        assertEquals("аб", "аб".cut(2))
        assertEquals("аб", "абв".cut(2))
        assertEquals("а", "а😀".cut(2))
        assertEquals("а😀", "а😀б".cut(3))
        assertEquals("", "😀".cut(1))
    }

    /** Окно редактора держит заметку такой, какой открыло: чего само не меняло, берёт из лежащей. */
    @Test
    fun `сохранение текста не возвращает прежнее напоминание, метку и место`() {
        val held = Note(id = "a", tag = "дом", remindAt = 5, placeLat = 1.0, placeLon = 2.0, placeRadius = 3f, prevId = "п", nextId = "с")
        val stored = held.copy(tag = "дача", remindAt = 9, placeLat = 7.0, placeRadius = 100f, nextId = "д")
        assertEquals(stored.copy(title = "новый"), held.copy(title = "новый").withOthers(stored, held))
        // Место — целиком чьё-то одно: от половины его координат толку нет.
        val mine = held.copy(remindAt = 0, placeLon = 4.0)
        assertEquals(stored.copy(remindAt = 0, placeLat = 1.0, placeLon = 4.0, placeRadius = 3f), mine.withOthers(stored, held))
        assertEquals(mine, mine.withOthers(stored, null))
    }

    /** Обрезанное имя сочли бы ничьим, и файл стёрла бы уборка. */
    @Test
    fun `длинный список файлов теряет повторы, а имена остаются целыми`() {
        assertEquals("a.jpg b.jpg", readableFiles("a.jpg b.jpg"))
        val twice = mediaOf(List(50_000) { Block(type = BlockType.IMAGE, file = "0f8a-${it % 100}-снимок.jpg") }, "фон.jpg")
        assertEquals(101, twice.split(' ').size)
        assertTrue(twice.endsWith("фон.jpg"))
        val names = List(60_000) { "0f8a4c1e-$it-снимок.jpg" }
        val short = readableFiles(names.joinToString(" "))
        assertTrue(short.toByteArray().size <= 1 shl 20)
        val kept = short.split(' ')
        assertTrue(kept.size > 30_000)
        assertEquals(names.take(kept.size), kept)
    }

    @Test
    fun `search skips encrypted notes but the list shows them`() {
        val plain = Note(title = "План", preview = "созвон с командой")
        val secret = Note(title = "План В", encrypted = true)
        val all = listOf(plain, secret)

        assertEquals(all, filterNotes(all, ""))
        assertEquals(listOf(plain), filterNotes(all, "план"))
        assertEquals(listOf(plain), filterNotes(all, "созвон"))
    }
}

/** Экспорт: архив читается обратно, а с чужим паролем — нет. */
class ExportTest {

    private val notes = listOf(
        Note(title = "План", preview = "созвон", media = "a.jpg"),
        Note(title = "Личное", encrypted = true, body = "ciphertext", salt = "c2FsdA=="),
    )

    /** Вложения — по имени из хранилища; здесь их заменяет карта. */
    private val media = mapOf("a.jpg" to byteArrayOf(1, 2, 3, 4))
    private val attachment: (String) -> java.io.InputStream? = { name -> media[name]?.inputStream() }

    private fun unzip(bytes: ByteArray): Map<String, ByteArray> {
        val entries = mutableMapOf<String, ByteArray>()
        ZipInputStream(bytes.inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                entries[entry.name] = zip.readBytes()
            }
        }
        return entries
    }

    @Test
    fun `plain export is a readable zip with notes and attachments`() = runBlocking {
        val out = ByteArrayOutputStream()
        exportNotes(out, notes, password = null, attachment = attachment)

        val entries = unzip(out.toByteArray())
        assertEquals(notes, json.decodeFromString<List<Note>>(entries.getValue("notes.json").decodeToString()))
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), entries.getValue("media/a.jpg"))
    }

    @Test
    fun `encrypted export opens only with its password`() = runBlocking {
        val out = ByteArrayOutputStream()
        val manifest = exportNotes(out, notes, password = "archive-pass", attachment = attachment)
        val blob = out.toByteArray()

        assertEquals(EXPORT_MAGIC, blob.copyOfRange(0, 8).decodeToString())
        assertEquals(PBKDF2_ITERATIONS, ByteBuffer.wrap(blob, 8, 4).int)
        fun open(password: String, bytes: ByteArray = blob): ByteArray? = runCatching {
            Sealing.open(bytes.inputStream().also { it.skip(8) }, password).readBytes()
        }.getOrNull()

        assertNull(open("wrong-pass"))
        val entries = unzip(open("archive-pass")!!)
        assertEquals(notes, json.decodeFromString<List<Note>>(entries.getValue("notes.json").decodeToString()))
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), entries.getValue("media/a.jpg"))
        assertTrue(verifyBackup(blob.inputStream(), "archive-pass", manifest))
        assertFalse(verifyBackup(blob.inputStream(), "wrong-pass", manifest))
    }

    /** STREAM: копия больше куска; обрезанная, подменённая, с лишним хвостом или переставленными кусками — не открывается. */
    @Test
    fun `encrypted export catches truncation, tampering and reordering`() = runBlocking {
        // Случайные: zip сжал бы повторяющиеся байты в один кусок, и проверять было бы нечего.
        val big = kotlin.random.Random(1).nextBytes(200_000)
        val out = ByteArrayOutputStream()
        val manifest = exportNotes(out, notes, password = "archive-pass") { if (it == "a.jpg") big.inputStream() else null }
        val blob = out.toByteArray()
        fun opens(bytes: ByteArray) = runCatching {
            Sealing.open(bytes.inputStream().also { it.skip(8) }, "archive-pass").readBytes()
        }.isSuccess
        assertTrue(opens(blob))
        assertTrue(verifyBackup(blob.inputStream(), "archive-pass", manifest))
        val header = 8 + 4 + 16 + 7
        val chunk = 64 * 1024 + 16
        // Обрезана ровно по границе куска: последним оказался «не последний».
        assertFalse(opens(blob.copyOf(header + chunk)))
        assertFalse(opens(blob.copyOf(blob.size - 1)))
        assertFalse(opens(blob + byteArrayOf(0)))
        assertFalse(opens(blob.copyOf().also { it[header + 100] = (it[header + 100] + 1).toByte() }))
        // Первые два куска местами.
        val swapped = blob.copyOf().also {
            blob.copyInto(it, header, header + chunk, header + 2 * chunk)
            blob.copyInto(it, header + chunk, header, header + chunk)
        }
        assertFalse(opens(swapped))
        // Подменённое число итераций — часть AAD.
        assertFalse(opens(blob.copyOf().also { it[11] = (it[11] + 1).toByte() }))
        // Опись не сходится с тем, что лежит в копии.
        assertFalse(verifyBackup(blob.inputStream(), "archive-pass", BackupManifest(notes = manifest.notes + 1, files = manifest.files)))
    }

    @Test
    fun `plain export carries a manifest that verifies`() = runBlocking {
        val out = ByteArrayOutputStream()
        val manifest = exportNotes(out, notes, password = null, attachment = attachment)
        assertEquals(2, manifest.notes)
        assertEquals(listOf("a.jpg"), manifest.files.map { it.name })
        assertTrue(verifyBackup(out.toByteArray().inputStream(), null, manifest))
    }

    /** Два десятка версий на заметку: вся история в память не помещается, а копия нужна и такой книжке. */
    @Test
    fun `история больше памяти уходит в копию и проверяется`() = runBlocking {
        val body = "x".repeat(1 shl 20)
        val count = (Runtime.getRuntime().maxMemory() / 4 shr 20).toInt() + 2
        val content = BackupContent(notes, revisions = object : Iterable<Revision> {
            override fun iterator() = (0 until count).asSequence().map { Revision(noteId = notes[0].id, title = "$it", body = body, at = 1) }.iterator()
        })
        val out = ByteArrayOutputStream()
        val manifest = exportNotes(out, content, password = null) { null }
        assertEquals(count, manifest.revisions)
        assertTrue(verifyBackup(out.toByteArray().inputStream(), null, manifest))
        assertFalse(verifyBackup(out.toByteArray().inputStream(), null, BackupManifest(notes = manifest.notes, revisions = count - 1)))
    }

    /** Текст закрытой паролем заметки в копию без пароля не едет ни с версией, ни с её снимком. */
    @Test
    fun `открытые версии защищённой заметки - только в копию с паролем`() = runBlocking {
        val open = listOf(Block(type = BlockType.IMAGE, file = "b.jpg"), Block(type = BlockType.IMAGE, file = "a.jpg"))
        val content = BackupContent(
            notes,
            revisions = listOf(
                Revision(noteId = notes[1].id, title = "Личное", body = open.encode(), at = 1, media = "b.jpg a.jpg"),
                Revision(noteId = notes[1].id, title = "Личное", body = "Y2lwaGVy", at = 2, media = ""),
                Revision(noteId = notes[0].id, title = "План", body = open.encode(), at = 3, media = ""),
                // Версия прежнего выпуска: её файлы известны только из тела.
                Revision(noteId = notes[1].id, title = "Личное", body = listOf(Block(type = BlockType.IMAGE, file = "c.jpg")).encode(), at = 4),
            ),
            attachments = listOf("a.jpg", "b.jpg", "c.jpg"),
        )
        fun made(password: String?) = runBlocking {
            val out = ByteArrayOutputStream()
            val manifest = exportNotes(out, content, password) { byteArrayOf(1, 2, 3).inputStream() }
            assertTrue(verifyBackup(out.toByteArray().inputStream(), password, manifest))
            manifest to out.toByteArray()
        }
        val (bare, zip) = made(null)
        assertEquals(listOf("Личное"), bare.unsealed)
        assertEquals(emptyList<String>(), bare.missing)
        // Снимок открытой заметки остаётся, хоть его и называла не вошедшая версия.
        assertEquals(listOf("a.jpg"), bare.files.map { it.name })
        assertEquals(
            listOf(2L, 3L),
            json.decodeFromString<List<Revision>>(unzip(zip).getValue("revisions.json").decodeToString()).map { it.at },
        )
        val (sealed, _) = made("archive-pass")
        assertEquals(emptyList<String>(), sealed.unsealed)
        assertEquals(4, sealed.revisions)
        assertEquals(3, sealed.files.size)
    }

    /** Такие имена бывают у вложений из 3.x: в копии им место, а не в списке недостающего. */
    @Test
    fun `вложение с обратной чертой в имени попадает в копию`() = runBlocking {
        val name = "0f8a.v2\\итог"
        val manifest = exportNotes(ByteArrayOutputStream(), listOf(Note(id = "a", media = name)), password = null) {
            byteArrayOf(1, 2, 3).inputStream()
        }
        assertEquals(emptyList<String>(), manifest.missing)
        assertEquals(listOf(name), manifest.files.map { it.name })
    }

    /** Копия бывает чужой: замок, скрытие, напоминания снаружи и движок речи из неё не приходят. */
    @Test
    fun `восстановление берёт из настроек только вид и только незаданное`() {
        val copy = mapOf(
            "app_lock" to "false", "hide_recents" to "false", "background_reminders" to "true",
            "reminder_title" to "true", "widget" to "true", "recognizer" to "com.other/.Speech",
            "speech_warned" to "dictate", "stt_model" to "../../x", "grid_view" to "true", "tool_rows" to "3",
        )
        assertEquals(mapOf("grid_view" to "true"), restorable(copy, mapOf("tool_rows" to "1")))
    }

    /** Снимок показывается поверх цвета: взятый из копии по одному ключу, он сменил бы выбранный здесь фон. */
    @Test
    fun `фон списка из копии приходит целиком или не приходит`() {
        val copy = mapOf("list_bg_photo" to "a.jpg", "list_bg_opacity" to "0.5", "list_bg_blur" to "3.0", "grid_view" to "true")
        assertEquals(mapOf("grid_view" to "true"), restorable(copy, mapOf("list_bg_colour" to "-1")))
        assertEquals(copy, restorable(copy, emptyMap()))
    }

    /** Человеку обещано, что место напоминания защищённой заметки в копию не попадёт. */
    @Test
    fun `место напоминания защищённой заметки в копию не едет, а открытой - едет`() = runBlocking {
        val here = listOf(
            Note(id = "open", placeLat = 25.5, placeLon = 55.5, placeRadius = 150f),
            Note(id = "locked", encrypted = true, salt = "c2FsdA==", placeLat = 41.25, placeLon = 44.75, placeRadius = 150f),
        )
        val out = ByteArrayOutputStream()
        exportNotes(out, here, password = null, attachment = attachment)

        val written = unzip(out.toByteArray()).getValue("notes.json").decodeToString()
        assertEquals(here[0], json.decodeFromString<List<Note>>(written)[0])
        assertFalse(written.contains("41.25") || written.contains("44.75"))
    }

    /** Открытая копия, оборванная ровно между записями, читается без ошибок — но конца архива в ней нет. */
    @Test
    fun `обрезанный zip отличается от целого`() = runBlocking {
        val out = ByteArrayOutputStream()
        exportNotes(out, notes, password = null, attachment = attachment)
        val whole = out.toByteArray()
        fun complete(bytes: ByteArray): Boolean {
            val tail = ZipTail(bytes.inputStream().buffered())
            ZipInputStream(tail).let { zip -> while (zip.nextEntry != null) zip.readBytes() }
            drain(tail)
            return tail.complete
        }
        assertTrue(complete(whole))
        // Начала записей в архиве: обрыв перед любой из них даёт zip, который читается молча.
        val starts = (1 until whole.size - 4).filter { at ->
            whole[at] == 'P'.code.toByte() && whole[at + 1] == 'K'.code.toByte() && whole[at + 2].toInt() in 1..3 && whole[at + 3].toInt() in 2..4
        }
        assertTrue(starts.size >= 5)
        starts.forEach { assertFalse("обрыв на $it принят за целую копию", complete(whole.copyOf(it))) }
    }

    /** Остальное копии нужнее, чем отказ: вложения без блоков в ней нет вовсе — ни обрывка, ни строки в описи, — но оно названо. */
    @Test
    fun `export without an unreadable attachment names it`() = runBlocking {
        val torn = {
            object : java.io.InputStream() {
                private var left = 100_000
                override fun read(): Int = if (left-- > 0) 7 else throw Space.LostRecordException("a:a.jpg")
            }
        }
        for (source in listOf<(String) -> java.io.InputStream?>({ null }, { torn() })) {
            val out = ByteArrayOutputStream()
            val manifest = exportNotes(out, notes, password = null, attachment = source)
            assertEquals(listOf("a.jpg"), manifest.missing)
            assertTrue(manifest.files.isEmpty())
            val entries = unzip(out.toByteArray())
            assertFalse("media/a.jpg" in entries)
            assertFalse("в самой описи пропавшего нет: формат копии прежний", "missing" in entries.getValue("manifest.json").decodeToString())
            assertTrue(verifyBackup(out.toByteArray().inputStream(), null, manifest))
        }
    }

    /** И выгрузка в Markdown: одно потерянное вложение не срывает её, а называется. Имя с пробелами — одно имя. */
    @Test
    fun `markdown export skips a lost attachment and names it`() = runBlocking {
        val files = listOf("lost.jpg", "gone.jpg", "Скан 12.03 стр 1", "whole.jpg")
        val note = Note(title = "Отпуск", body = files.map { Block(type = BlockType.FILE, file = it) }.encode(), media = files.joinToString(" "))
        val out = ByteArrayOutputStream()
        var missing = emptyList<String>()

        val count = exportMarkdown(out, listOf(note), "Untitled", { name ->
            when (name) {
                "lost.jpg" -> object : java.io.InputStream() {
                    private var left = 100_000
                    override fun read(): Int = if (left-- > 0) 7 else throw Space.LostRecordException("a:$name")
                }
                "gone.jpg" -> null
                else -> name.byteInputStream()
            }
        }) { missing = it }

        assertEquals(1, count)
        assertEquals(listOf("lost.jpg", "gone.jpg"), missing)
        assertEquals(setOf("Отпуск.md", "media/Скан 12.03 стр 1", "media/whole.jpg"), unzip(out.toByteArray()).keys)
    }

    /** Windows и macOS регистр имён не различают: распаковка оставила бы от двух заметок одну. */
    @Test
    fun `имена выгруженных заметок различаются не одним регистром`() = runBlocking {
        val out = ByteArrayOutputStream()
        exportMarkdown(out, listOf("План", "план", "ПЛАН", "План (2)").map { Note(title = it) }, "Untitled", { null })
        assertEquals(
            setOf("План.md", "план (2).md", "ПЛАН (3).md", "План (2) (2).md"),
            unzip(out.toByteArray()).keys,
        )
    }

    /** Замок посреди выгрузки — не «вложения пропали»: копия срывается, а не выходит пустой и «удачной». */
    @Test
    fun `export fails when the storage closes meanwhile`() {
        val result = runCatching { runBlocking { exportNotes(ByteArrayOutputStream(), notes, password = null) { error("пространство закрыто") } } }
        assertTrue(result.isFailure)
    }

    /** Ссылка есть, а вложения нет — такая копия с описью сходится, поэтому говорить о нём надо отдельно. */
    @Test
    fun `вложения, на которые лишь ссылаются, названы, а имена с пробелами не рвутся`() {
        val media = listOf("a.jpg Скан 12.03 стр 1 b.jpg", "", "Скан 12.03 стр 1 Скан 12.03 стр 1 a.jpg")
        assertEquals(listOf("a.jpg", "Скан 12.03 стр 1", "b.jpg"), namesOf(media, listOf("a.jpg", "Скан 12.03 стр 1")))
        val manifest = runBlocking {
            exportNotes(
                ByteArrayOutputStream(),
                BackupContent(media.map { Note(media = it) }, attachments = listOf("a.jpg", "Скан 12.03 стр 1")),
                password = null,
            ) { it.byteInputStream() }
        }
        assertEquals(listOf("b.jpg"), manifest.missing)
    }
}

/** Геометка не должна ломать сериализацию всей заметки — JSON не знает NaN и бесконечностей. */
class LocationBlockTest {

    @Test
    fun `адрес точки на карте пишется обычными цифрами на любом языке`() {
        val default = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("ar-EG"))
            val near = Block(type = BlockType.LOCATION, latitude = 1.0E-5, longitude = -0.00042)
            assertEquals("geo:0.00001,-0.00042?q=0.00001,-0.00042", mapsAddress(near))
        } finally {
            Locale.setDefault(default)
        }
    }

    @Test
    fun `геометка переживает json и остаётся обычным json`() {
        val pinned = Block(
            type = BlockType.LOCATION,
            latitude = 25.204849,
            longitude = 55.270783,
            altitude = 12.5,
            accuracy = 8f,
        )
        val encoded = listOf(pinned).encode()

        assertEquals(listOf(pinned), decodeBlocks(encoded))
        assertTrue(!encoded.contains("NaN") && !encoded.contains("Infinity"))
    }

    @Test
    fun `место без высоты и точности тоже сохраняется`() {
        val bare = Block(type = BlockType.LOCATION, latitude = 55.75, longitude = 37.61)

        assertEquals(listOf(bare), decodeBlocks(listOf(bare).encode()))
        assertNull(bare.altitude)
        assertNull(bare.accuracy)
    }

    @Test
    fun `координаты пишутся точкой независимо от языка`() {
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("ru"))
            assertEquals("25.204849, 55.270783", formatCoordinates(25.204849, 55.270783))
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test
    fun `backup is recognised as encrypted by its magic, a plain zip is not`() {
        assertTrue(isLockedBackup((EXPORT_MAGIC + "salt").byteInputStream()))
        assertTrue(isLockedBackup((OLD_EXPORT_MAGIC + "salt").byteInputStream()))
        assertFalse(isLockedBackup(byteArrayOf(0x50, 0x4B, 3, 4, 0, 0, 0, 0).inputStream()))
        assertFalse(isLockedBackup(ByteArray(0).inputStream()))
    }
}
