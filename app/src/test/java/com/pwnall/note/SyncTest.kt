package com.pwnall.note

import com.google.zxing.BinaryBitmap
import com.google.zxing.LuminanceSource
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.BitMatrix
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.pwnall.note.ui.lumaBytes
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import kotlin.random.Random

/** Сверка хэшей и план миграции: что уходит, что перезаписывается, что остаётся. */
class SyncTest {

    private val mine = Note(id = "a", title = "Планы", preview = "созвон", updatedAt = 1_000)
    private val theirs = mine.copy(preview = "созвон и обед", updatedAt = 2_000)

    private fun manifest(vararg notes: Note) =
        manifestOf(notes.toList(), device = "их телефон", key = newSessionKeys().public, files = emptyList())

    private fun received(notes: List<Note>) = readPackage(packageOf(notes, "их телефон", emptyList()) { error(it) })!!

    @Test
    fun `хэш смотрит на содержимое, а не на время правки и не на отпечаток`() {
        assertEquals(mine.contentHash(), mine.copy(updatedAt = 9_000).contentHash())
        assertEquals(mine.contentHash(), mine.copy(bioUnlock = true).contentHash())
        assertNotEquals(mine.contentHash(), theirs.contentHash())
        assertNotEquals(mine.contentHash(), mine.copy(id = "b").contentHash())
    }

    @Test
    fun `совпавшие заметки не отправляются, расходящиеся отправляются все`() {
        val same = Note(id = "b", title = "Совпало")
        val fresh = Note(id = "c", title = "Только у нас")
        val older = Note(id = "d", title = "Старая наша", updatedAt = 1_000)
        val plan = planSend(
            mine = listOf(theirs, same, fresh, older),
            theirs = manifest(mine, same, older.copy(title = "Свежая их", updatedAt = 5_000)),
            stored = emptyMap(),
        )

        assertEquals(1, plan.fresh)
        assertEquals(1, plan.newer)
        assertEquals(1, plan.older)
        assertEquals(1, plan.same)
        assertEquals(listOf("a", "c", "d"), plan.notes.map { it.id }.sorted())
    }

    @Test
    fun `слияние по времени берёт свежую версию и не трогает свою, если она новее`() {
        val plan = planApply(
            mine = listOf(mine, Note(id = "z", title = "Своя")),
            payload = received(listOf(theirs, Note(id = "n", title = "Новая"))).payload,
            mode = MergeMode.NEWER,
            copyTitle = { "$it (копия)" },
        )

        assertEquals(listOf("n"), plan.added.map { it.id })
        assertEquals(listOf("a"), plan.updated.map { it.id })
        assertEquals(0, plan.copies.size)

        val backwards = planApply(
            mine = listOf(theirs),
            payload = received(listOf(mine)).payload,
            mode = MergeMode.NEWER,
            copyTitle = { it },
        )
        assertEquals(1, backwards.kept)
        assertEquals(0, backwards.changes)
    }

    @Test
    fun `закреплённая и прочитанная поиском заметка доезжает до другого телефона`() {
        listOf(
            mine.copy(pinned = true),
            mine.copy(body = listOf(Block(type = BlockType.IMAGE, file = "a.jpg", transcript = "чек")).encode()),
        ).forEach { edited ->
            val here = edited.datedOver(mine)
            assertEquals(mine.updatedAt + 1, here.updatedAt)
            assertEquals(1, planSend(listOf(here), manifest(mine), emptyMap()).newer)
            assertEquals(listOf(here), planApply(listOf(mine), received(listOf(here)).payload, MergeMode.NEWER) { it }.updated)
            assertEquals(1, planApply(listOf(here), received(listOf(mine)).payload, MergeMode.NEWER) { it }.kept)
        }
        // Чего синхронизация не сверяет, то дату не двигает — и правка в редакторе (фон, напоминание) тоже: на другом
        // телефоне лежит та же версия, и под новой датой эта вытеснила бы сделанную там правку.
        assertEquals(mine.updatedAt, mine.copy(favorite = true, archived = true, bioUnlock = true).datedOver(mine).updatedAt)
        assertEquals(mine.updatedAt, mine.copy(remindAt = 1, placeRadius = 100f, bgColour = 7, updatedAt = 9_000).datedOver(mine).updatedAt)
    }

    /** Часы на том телефоне спешили — на час или на годы: правка здесь всё равно новее того, поверх чего легла. */
    @Test
    fun `правка поверх даты из будущего доезжает в обе стороны`() {
        fun arrives(from: Note, to: Note?): Note {
            val plan = planApply(listOfNotNull(to), received(listOf(from)).payload, MergeMode.NEWER) { it }
            // И обратно: прежняя версия нынешнюю не вытеснит.
            if (to != null) assertEquals(1, planApply(listOf(from), received(listOf(to)).payload, MergeMode.NEWER) { it }.kept)
            return plan.writes.single()
        }
        val now = System.currentTimeMillis()
        for (ahead in listOf(60 * 60 * 1000L, 5 * 365L * 24 * 60 * 60 * 1000)) {
            val there = mine.copy(updatedAt = now + ahead)
            val here = arrives(there, null)
            assertEquals(there.updatedAt, here.updatedAt)

            val sealed = here.copy(encrypted = true, salt = "c29sdA==", body = "шифр", preview = "", updatedAt = now).datedOver(here)
            assertEquals(sealed, arrives(sealed, there))
            val edited = sealed.copy(title = "Правка там", updatedAt = now + 1).datedOver(sealed)
            assertEquals(edited, arrives(edited, sealed))
        }
        // Часы идут верно — дата по ним; мелочь, которой синхронизация не сверяет, назад дату тоже не ведёт.
        assertEquals(9_000, mine.copy(title = "Правка", updatedAt = 9_000).datedOver(mine).updatedAt)
        assertEquals(mine.updatedAt, mine.copy(favorite = true, updatedAt = 500).datedOver(mine).updatedAt)
    }

    /** Осталось от 4.0.4 и часов, которые спешили: текст один, а даты разные. Пока они не сошлись, решать им нельзя. */
    @Test
    fun `правка поверх одинаковой заметки доезжает, какими бы ни были даты у обеих`() {
        val now = 1_800_000_000_000
        val ahead = now + 5 * 365L * 24 * 60 * 60 * 1000
        for ((here, there) in listOf(mine.copy(updatedAt = now) to mine.copy(updatedAt = ahead), mine.copy(updatedAt = ahead) to mine.copy(updatedAt = now))) {
            listOf(
                here.copy(title = "Правка", updatedAt = now + 1_000),
                here.copy(encrypted = true, salt = "c29sdA==", body = "шифр", preview = "", updatedAt = now + 1_000),
            ).forEach { edited ->
                val newer = edited.laidOver(here, foreign = false)
                assertEquals(listOf(newer), planApply(listOf(there), received(listOf(newer)).payload, MergeMode.NEWER) { it }.updated)
                assertEquals(1, planApply(listOf(newer), received(listOf(there)).payload, MergeMode.NEWER) { it }.kept)
            }
        }
        // Сверка дату выравнивает по поздней; дата за последней из возможных — не дата.
        fun entry(note: Note) = manifest(note).entries.single()
        assertEquals(listOf(5_000L, 1_000L), listOf(mine.publishedTo(entry(mine.copy(updatedAt = 5_000))), mine.publishedTo(entry(theirs))).map { it.updatedAt })
        assertEquals(9_000L, mine.copy(updatedAt = 9_000).publishedTo(entry(mine)).updatedAt)
        assertEquals(mine, mine.publishedTo(entry(mine.copy(updatedAt = Long.MAX_VALUE))))
        assertEquals(mine, mine.publishedTo(null))
    }

    /** Пароль поставили на одном телефоне, правили на другом: защиту человек не снимал, а правку приёмка отложит версией. */
    @Test
    fun `защита не уступает правке открытой, о которой там не знали`() {
        val sealed = mine.copy(encrypted = true, salt = "c29sdA==", body = "шифр", preview = "", updatedAt = 1_500).laidOver(mine, foreign = false)
        val edited = theirs.copy(body = "[правка").laidOver(mine, foreign = false)
        val plan = planApply(listOf(edited), received(listOf(sealed)).payload, MergeMode.NEWER) { it }
        assertEquals(listOf(sealed), plan.updated)
        assertEquals(setOf(mine.id), plan.unseen)
        assertEquals(1, planApply(listOf(sealed), received(listOf(edited)).payload, MergeMode.NEWER) { it }.kept)
        // Знали и сняли сами — открытая ложится; а версию, из которой защищённая сделана, откладывать незачем.
        val opened = mine.copy(title = "Снята", updatedAt = 1_600).laidOver(sealed, foreign = false).copy(past = pastOf(listOf(mine.version(), sealed.version())))
        assertEquals(listOf(opened), planApply(listOf(sealed), received(listOf(opened)).payload, MergeMode.NEWER) { it }.updated)
        assertEquals(emptySet<String>(), planApply(listOf(mine), received(listOf(sealed)).payload, MergeMode.NEWER) { it }.unseen)
    }

    /**
     * Пароль сменили на одном телефоне, текст правили на другом: соль у заметки одна, и проигравшая версия без своей не
     * открылась бы уже никаким паролем. Она остаётся отдельной заметкой — одной и той же, где бы ни проиграла.
     */
    @Test
    fun `проигравший текст под другим паролем остаётся своей заметкой`() {
        val base = mine.copy(encrypted = true, salt = "c29sdA==", hint = "прежний", body = "шифр", preview = "").laidOver(null, foreign = true)
        val rekeyed = base.copy(salt = "0YHQvtC70Yw=", hint = "новый", body = "другим ключом", updatedAt = 3_000).laidOver(base, foreign = false)
        val edited = base.copy(body = "правка", media = "a.jpg.enc", updatedAt = 2_000).laidOver(base, foreign = false)
        fun plan(mine: Note, theirs: Note, mode: MergeMode = MergeMode.NEWER, more: List<Note> = emptyList()) =
            planApply(listOf(mine) + more, received(listOf(theirs)).payload, mode) { "$it (копия)" }

        val here = edited.copy(pinned = true, remindAt = 5, bioUnlock = true, bioWrapped = "ключ", folderId = "папка", favorite = true)
        val won = plan(here, rekeyed)
        val own = won.copies.single()
        assertEquals(mapOf("a" to own.id), won.aside)
        assertEquals(here.copy(id = own.id, title = "Планы (копия)", pinned = false, remindAt = 0, past = ""), own)
        assertEquals("новый", won.updated.single().hint)
        // На другом телефоне — та же заметка; и своей она второй раз не станет, ни рядом с собой, ни в одном пакете с ней.
        assertEquals(own.id, plan(edited, rekeyed).copies.single().id)
        assertEquals(emptyList<Note>(), plan(here, rekeyed, more = listOf(own)).copies)
        val both = planApply(listOf(here), received(listOf(rekeyed, own)).payload, MergeMode.NEWER) { it }
        assertEquals(listOf(own.id) to emptyList<Note>(), both.added.map { it.id } to both.copies)

        // Правка позже — ложится она, а под новым паролем остаётся своя.
        val later = edited.copy(updatedAt = 4_000)
        assertEquals("другим ключом", plan(rekeyed, later).copies.single().body)
        // Взяли присланную открытую, которая о нашей не знает, — то же самое. Предков не пишет 4.0.4: знала ли она, неизвестно.
        assertEquals("правка", plan(edited, mine.copy(body = "[открыта"), MergeMode.INCOMING).copies.single().body)
        assertEquals("правка", plan(edited, rekeyed.copy(past = "")).copies.single().body)
    }

    @Test
    fun `текст, который знали, второй заметкой не ложится`() {
        val base = mine.copy(encrypted = true, salt = "c29sdA==", body = "шифр", preview = "").laidOver(null, foreign = true)
        fun Note.next(edit: Note.() -> Note) = edit().run { laidOver(base, foreign = false) }
        val rekeyed = base.next { copy(salt = "0YHQvtC70Yw=", body = "другим ключом", updatedAt = 3_000) }
        val opened = base.next { copy(encrypted = false, salt = "", body = "[открыта", updatedAt = 3_000) }
        // Сама заметка, она же закреплённая, с меткой и с солью, переведённой на новый формат, — и позже, чем сменили пароль.
        val same = listOf(base, base.next { copy(pinned = true) }, base.next { copy(tag = "дом", updatedAt = 9_000) }, base.next { copy(salt = "60:c29sdA==:0LrQvtC90LLQtdGA0YI=", updatedAt = 9_000) })
        for (there in listOf(rekeyed, opened)) for (here in same) {
            val plan = planApply(listOf(here), received(listOf(there)).payload, MergeMode.NEWER) { it }
            assertEquals(here.toString(), listOf(there.body) to emptyList<Note>(), plan.updated.map { it.body } to plan.copies)
            assertEquals(1, planApply(listOf(there), received(listOf(here)).payload, MergeMode.NEWER) { it }.kept)
        }
        // Соль одна — ключ один: проигравшая ложится версией в историю.
        val edits = listOf("раз", "два").mapIndexed { n, body -> base.next { copy(body = body, updatedAt = 5_000L + n) } }
        assertEquals(emptyList<Note>(), planApply(listOf(edits[0]), received(listOf(edits[1])).payload, MergeMode.NEWER) { it }.copies)
    }

    /**
     * Телефон с 4.0.4 вернул заметку к прежнему состоянию (снял галочку): предков он не пишет, и такая не отличается от
     * давней версии, у которой спешили часы. Здесь остаётся своя, пока не выберут «Взять присланную».
     */
    @Test
    fun `возврат к прежнему на телефоне с 4_0_4 сам не доезжает`() {
        val first = mine.copy(body = "[не сделано").laidOver(null, foreign = true)
        val second = first.copy(body = "[сделано", updatedAt = 2_000).laidOver(first, foreign = false)
        val back = first.copy(updatedAt = 3_000, past = "")
        assertEquals(1, planApply(listOf(second), received(listOf(back)).payload, MergeMode.NEWER) { it }.kept)
        assertEquals(listOf("[не сделано"), planApply(listOf(second), received(listOf(back)).payload, MergeMode.INCOMING) { it }.updated.map { it.body })
        // Там решают даты — поздняя остаётся. А новую правку оттуда берём.
        assertEquals(1, planApply(listOf(second), received(listOf(back.copy(body = "[иначе"))).payload, MergeMode.NEWER) { it }.updated.size)
    }

    @Test
    fun `предки заметки в хэш не входят, а чужой мусор в них отсеивается`() {
        assertEquals(mine.contentHash(), mine.copy(past = "что угодно").contentHash())
        val lines = List(40) { mine.copy(updatedAt = it.toLong()).version() }
        val crafted = mine.copy(past = "мусор " + "a".repeat(5_000) + " " + lines.joinToString(" "))
        assertEquals(lines, crafted.versions())
        val stored = planApply(emptyList(), received(listOf(crafted)).payload, MergeMode.NEWER) { it }.added.single().laidOver(null, foreign = true)
        assertEquals(lines.takeLast(15) + mine.version(), stored.versions())
        // Копия — другая заметка: предков у неё нет.
        assertEquals("", planApply(listOf(theirs), received(listOf(crafted)).payload, MergeMode.BOTH) { it }.copies.single().past)
    }

    @Test
    fun `при одной дате телефоны сходятся на одной версии`() {
        val image = Block(type = BlockType.IMAGE, file = "a.jpg")
        listOf(
            // Закреплена в 4.0.4 и раньше: дату закрепление не двигало.
            mine to mine.copy(pinned = true),
            // Поиск прочёл один снимок на обоих телефонах, и по-разному.
            mine.copy(body = listOf(image.copy(transcript = "чек")).encode()) to
                mine.copy(body = listOf(image.copy(transcript = "чек на молоко")).encode()),
        ).forEach { (loses, wins) ->
            assertEquals(listOf(wins), planApply(listOf(loses), received(listOf(wins)).payload, MergeMode.NEWER) { it }.updated)
            assertEquals(1, planApply(listOf(wins), received(listOf(loses)).payload, MergeMode.NEWER) { it }.kept)
        }
    }

    @Test
    fun `обе версии сохраняются отдельными заметками, ничего не переписывая`() {
        val plan = planApply(
            mine = listOf(mine),
            payload = received(listOf(theirs)).payload,
            mode = MergeMode.BOTH,
            copyTitle = { "$it (копия)" },
        )

        assertEquals(0, plan.updated.size)
        assertEquals(1, plan.copies.size)
        assertEquals("Планы (копия)", plan.copies[0].title)
        assertNotEquals(mine.id, plan.copies[0].id)
        assertEquals(theirs.preview, plan.copies[0].preview)
    }

    @Test
    fun `перезапись берёт присланную версию даже если она старее`() {
        val plan = planApply(
            mine = listOf(theirs),
            payload = received(listOf(mine)).payload,
            mode = MergeMode.INCOMING,
            copyTitle = { it },
        )

        assertEquals(listOf("a"), plan.updated.map { it.id })
        assertEquals(mine.preview, plan.updated[0].preview)
    }

    @Test
    fun `совпавшая заметка не переписывается ни при какой стратегии`() {
        for (mode in MergeMode.entries) {
            val plan = planApply(listOf(mine), received(listOf(mine)).payload, mode) { it }
            assertEquals(mode.name, 0, plan.changes)
            assertEquals(mode.name, 1, plan.same)
        }
    }

    @Test
    fun `ключ под отпечаток не переезжает на чужой телефон`() {
        val plan = planApply(
            mine = emptyList(),
            payload = received(listOf(Note(id = "s", encrypted = true, bioUnlock = true))).payload,
            mode = MergeMode.NEWER,
            copyTitle = { it },
        )

        assertFalse(plan.added[0].bioUnlock)
        assertTrue(plan.added[0].encrypted)
    }

    @Test
    fun `финальная сверка ловит недописанную заметку`() {
        assertTrue(verifyWritten(listOf(mine), listOf(mine)))
        assertFalse(verifyWritten(listOf(mine), listOf(mine.copy(title = "обрезалось"))))
        assertFalse(verifyWritten(listOf(mine), listOf(null)))
    }

    /**
     * Копия из синхронизации ссылается на те же файлы, что и оригинал: удаление одной заметки
     * не должно уносить вложения другой.
     */
    @Test
    fun `удаление уносит только те вложения, на которые больше никто не ссылается`() {
        val files = listOf("shared.jpg", "only.m4a")

        assertEquals(listOf("only.m4a"), unreferenced(files, listOf("shared.jpg", ""), emptyList()))
        assertEquals(listOf("shared.jpg", "only.m4a"), unreferenced(files, listOf("", "other.jpg"), emptyList()))
        assertEquals(emptyList<String>(), unreferenced(files, listOf("shared.jpg only.m4a"), emptyList()))
        // Версия истории держит файл так же, как заметка.
        assertEquals(listOf("shared.jpg"), unreferenced(files, emptyList(), listOf("only.m4a")))
    }

    /**
     * Заявленная длина вложения под два миллиарда: `at + size` переполняет Int и уходит в минус,
     * поэтому проверка границ на сложении такой пакет пропускала, а copyOfRange потом падал.
     * Пакет должен быть отвергнут, а не уронить разбор.
     */
    @Test
    fun `пакет с невозможной длиной вложения отвергается, а не роняет разбор`() {
        val head = json.encodeToString(
            SyncPayload(files = listOf(SyncFile("a.jpg", Int.MAX_VALUE, "0")))
        ).toByteArray()
        val raw = ByteArray(4 + head.size)
        intArrayOf(24, 16, 8, 0).forEachIndexed { index, shift ->
            raw[index] = (head.size ushr shift and 0xFF).toByte()
        }
        head.copyInto(raw, 4)

        assertNull(readPackage(raw))
    }
}

/** Вложения: они едут вместе с заметками и сверяются по хэшу отдельно от них. */
class SyncMediaTest {

    private val photo = Random(1).nextBytes(50_000)
    private val audio = Random(2).nextBytes(12_000)

    private val note = Note(id = "m", title = "С фото", media = "photo.jpg audio.m4a.enc")

    /** Вложения хранилища: имя → байты; здесь их заменяет карта. */
    private val stored = mapOf("photo.jpg" to photo, "audio.m4a.enc" to audio)
    private val sizes = stored.mapValues { it.value.size.toLong() }
    private val read: (String) -> ByteArray = { stored.getValue(it) }

    private fun manifest(files: List<String> = emptyList()) =
        manifestOf(emptyList(), device = "их", key = newSessionKeys().public, files = files)

    @Test
    fun `заметка с вложениями уходит вместе со своими файлами`() {
        val plan = planSend(listOf(note), manifest(), sizes)

        assertEquals(listOf("m"), plan.notes.map { it.id })
        assertEquals(listOf("photo.jpg", "audio.m4a.enc"), plan.files.map { it.name })
        assertEquals(listOf(photo.size.toLong(), audio.size.toLong()), plan.files.map { it.size })

        val pkg = readPackage(packageOf(plan.notes, "мой телефон", plan.files.map { it.name }, read))!!
        assertTrue(verifyPackage(pkg))
        assertArrayEquals(photo, pkg.files["photo.jpg"])
        assertArrayEquals(audio, pkg.files["audio.m4a.enc"])
    }

    @Test
    fun `файл, который у получателя уже есть, второй раз не едет`() {
        val plan = planSend(listOf(note), manifest(files = listOf("photo.jpg")), sizes)

        assertEquals(listOf("audio.m4a.enc"), plan.files.map { it.name })
    }

    /** Телефоны сверены, и один потерял блоки фотографии: заметка совпала, а вернуть файл может только второй. */
    @Test
    fun `вложение совпавшей заметки едет, если у получателя его нет`() {
        val theirs = manifestOf(listOf(note), "их", newSessionKeys().public, files = listOf("audio.m4a.enc"))
        val plan = planSend(listOf(note), theirs, sizes)

        assertEquals(emptyList<Note>(), plan.notes)
        assertEquals(1, plan.same)
        assertEquals(listOf("photo.jpg"), plan.files.map { it.name })
        assertFalse(plan.empty)

        // Пакет без заметок — тот же пакет: его читает и сверяет и прежняя приёмка.
        val pkg = readPackage(packageOf(plan.notes, "мой телефон", plan.files.map { it.name }, read))!!
        assertTrue(verifyPackage(pkg))
        assertArrayEquals(photo, pkg.files["photo.jpg"])
        assertEquals(0, planApply(listOf(note), pkg.payload, MergeMode.NEWER) { it }.changes)

        val whole = manifestOf(listOf(note), "их", newSessionKeys().public, files = listOf("photo.jpg", "audio.m4a.enc"))
        assertTrue(planSend(listOf(note), whole, sizes).empty)
    }

    /** Большой пропавший файл не держит правку в две строки: сперва заметки, а о нём сказано. */
    @Test
    fun `вложение совпавшей заметки не едет вместе с новыми`() {
        val theirs = manifestOf(listOf(note), "их", newSessionKeys().public, files = listOf("audio.m4a.enc"))
        val fresh = Note(id = "new", title = "Новая")
        val plan = planSend(listOf(note, fresh), theirs, sizes)

        assertEquals(listOf("new"), plan.notes.map { it.id })
        assertEquals(emptyList<String>(), plan.files.map { it.name })
        assertEquals(1, plan.later)
    }

    @Test
    fun `потерянное вложение не отменяет отправку самой заметки`() {
        val broken = Note(id = "b", title = "Ссылка в пустоту", media = "missing.jpg")
        val plan = planSend(listOf(broken), manifest(), sizes)

        assertEquals(listOf("b"), plan.notes.map { it.id })
        assertEquals(emptyList<String>(), plan.files.map { it.name })
        assertEquals(listOf("missing.jpg"), plan.lost)
    }

    /** Имя в индексе есть, а блоки потеряны: размер известен, байт нет — и весь проход из-за него срываться не должен. */
    @Test
    fun `вложение с потерянными блоками остаётся, остальное едет`() {
        val plan = planSend(listOf(note), manifest(), sizes).withoutLost { it != "photo.jpg" }

        assertEquals(listOf("photo.jpg"), plan.lost)
        assertEquals(listOf("audio.m4a.enc"), plan.files.map { it.name })
        val sent = packageOf(plan.notes, "мой телефон", plan.files.map { it.name }) { name ->
            if (name == "photo.jpg") throw com.pwnall.note.vault.Space.LostRecordException("a:$name") else read(name)
        }
        assertEquals(listOf("m"), readPackage(sent)!!.payload.notes.map { it.id })
    }

    @Test
    fun `подмена байта во вложении не проходит сверку`() {
        val raw = packageOf(listOf(note), "мой телефон", listOf("photo.jpg"), read)
        val spoiled = raw.copyOf().also { it[it.size - 100] = (it[it.size - 100] + 1).toByte() }

        assertTrue(verifyPackage(readPackage(raw)!!))
        assertFalse(verifyPackage(readPackage(spoiled)!!))
        assertNull(readPackage(raw.copyOfRange(0, raw.size - 10)))
        assertNull(readPackage(byteArrayOf(0, 0, 0, 9)))
    }

    @Test
    fun `финальная сверка вложений видит и обрезанный, и подменённый файл`() {
        val pkg = readPackage(packageOf(listOf(note), "мой", listOf("photo.jpg"), read))!!
        val target = mutableMapOf<String, ByteArray>()

        assertFalse(verifyFiles(pkg.payload.files) { target[it] })
        target["photo.jpg"] = photo.copyOf(photo.size - 1)
        assertFalse(verifyFiles(pkg.payload.files) { target[it] })
        target["photo.jpg"] = photo
        assertTrue(verifyFiles(pkg.payload.files) { target[it] })
    }

    @Test
    fun `вложение переживает весь путь до кадров и обратно`() {
        val receiver = newSessionKeys()
        val blob = sealPackage(packageOf(listOf(note), "мой", listOf("photo.jpg"), read), receiver.public)
        val frames = FrameStream(blob)
        val collector = FrameCollector()

        assertTrue(frames.total > 40) // фотография — это десятки кадров, и это видно в плане
        (0 until frames.total).reversed().forEach { collector.accept(parseFrame(frames.frame(it))!!) }

        val pkg = readPackage(openPackage(collector.blob()!!, receiver)!!)!!
        assertTrue(verifyPackage(pkg))
        assertArrayEquals(photo, pkg.files["photo.jpg"])
    }

    @Test
    fun `пакет открывает только пара получателя, а в описи нет ничего, кроме открытого ключа`() {
        val receiver = newSessionKeys()
        val shown = manifestOf(emptyList(), "их", receiver.public, emptyList())
        val theirs = shown.key.decodePublicKey()!!
        val blob = sealPackage("секрет".toByteArray(), theirs)

        assertArrayEquals("секрет".toByteArray(), openPackage(blob, receiver))
        // Снявший оба экрана знает оба открытых ключа — и только их.
        assertNull(openPackage(blob, newSessionKeys()))
        // Подменённый ключ отправителя даёт другой общий ключ — GCM не сходится.
        assertNull(openPackage(blob.copyOf().also { it[40] = (it[40] + 1).toByte() }, receiver))
        assertNull(openPackage(byteArrayOf(0x7F, 0x7F, 1), receiver))
        assertNull(openPackage(ByteArray(0), receiver))
    }

    @Test
    fun `ключ чужой кривой в описи не принимается`() {
        val p384 = java.security.KeyPairGenerator.getInstance("EC").apply { initialize(384) }.generateKeyPair()
        assertNull(decodePublicKey(p384.public.encoded))
        assertNull("не base64".decodePublicKey())
    }
}

/** Канал «экран — камера»: кадры, сборка в любом порядке и настоящий QR через zxing. */
class QrStreamTest {

    private val key = Random(7).nextBytes(32)

    private fun payload(size: Int) = Random(42).nextBytes(size)

    /** Номер кадра — два байта: пакет больше 65 535 кадров отправитель не собирает, а отказывает. */
    @Test
    fun `пакет больше 65 535 кадров не помещается`() {
        assertTrue(fitsFrames(ByteArray(65_535), chunk = 1))
        assertFalse(fitsFrames(ByteArray(65_536), chunk = 1))
        assertFalse(fitsFrames(ByteArray(0)))
    }

    @Test
    fun `пакет собирается из кадров, пришедших вперемешку и с повторами`() {
        val original = packageOf(List(40) { Note(title = "заметка $it") }, "телефон", emptyList()) { error(it) }
        val blob = packStream(original, key)
        val frames = buildFrames(blob)
        val collector = FrameCollector()

        assertTrue(frames.size > 1)
        frames.shuffled(java.util.Random(7)).forEach { raw ->
            val frame = parseFrame(raw) ?: error("кадр не разобрался")
            assertTrue(collector.accept(frame))
            assertFalse(collector.accept(frame)) // повтор не считается новым
        }

        assertTrue(collector.complete)
        assertEquals(frames.size, collector.total)
        assertArrayEquals(original, unpackStream(collector.blob()!!, key))
    }

    @Test
    fun `недостача кадра оставляет сборку незавершённой`() {
        val frames = buildFrames(packStream(payload(3_000), key))
        val collector = FrameCollector()
        frames.drop(1).forEach { collector.accept(parseFrame(it)!!) }

        assertFalse(collector.complete)
        assertNull(collector.blob())
        assertEquals(frames.size - 1, collector.received)
    }

    @Test
    fun `кадр из другой передачи начинает сборку заново, а не подмешивается`() {
        val first = buildFrames(packStream(payload(2_000), key))
        val second = buildFrames(packStream(payload(2_000), key))
        val collector = FrameCollector()

        collector.accept(parseFrame(first[0])!!)
        collector.accept(parseFrame(second[0])!!)

        assertEquals(1, collector.received)
        assertNotEquals(parseFrame(first[0])!!.stream, parseFrame(second[0])!!.stream)
    }

    @Test
    fun `битый кадр отбрасывается, а не портит пакет`() {
        val raw = buildFrames(packStream(payload(900), key))[0]
        val flipped = raw.copyOf().also { it[40] = (it[40] + 1).toByte() }

        assertNull(parseFrame(flipped))
        assertNull(parseFrame(byteArrayOf(1, 2, 3)))
        assertNull(parseFrame(raw.copyOf().also { it[0] = 'X'.code.toByte() }))
    }

    @Test
    fun `чужой ключ не открывает пакет`() {
        val blob = packStream("секрет".toByteArray(), key)

        assertNull(unpackStream(blob, Random(8).nextBytes(32)))
        assertNull(unpackStream(payload(50), key))
        assertArrayEquals("секрет".toByteArray(), unpackStream(blob, key))
    }

    /**
     * Главная проверка канала: кадр целиком проходит через настоящий кодер и декодер zxing.
     * В нём нарочно есть все 256 значений байта — если подсказка про ISO-8859-1 где-то отвалится,
     * zxing начнёт угадывать кодировку и тест это поймает.
     */
    @Test
    fun `кадр переживает настоящий QR со всеми значениями байта`() {
        val blob = ByteArray(1_024) { (it % 256).toByte() }
        val frames = buildFrames(blob, chunk = QR_CHUNK)
        val reader = QRCodeReader()

        val decoded = frames.map { raw ->
            val bitmap = BinaryBitmap(HybridBinarizer(MatrixSource(qrMatrix(raw))))
            decodeQr(bitmap, reader) ?: error("QR не прочитался")
        }

        val collector = FrameCollector()
        decoded.forEach { collector.accept(parseFrame(it) ?: error("кадр не разобрался")) }
        assertArrayEquals(blob, collector.blob())
    }

    @Test
    fun `кадр с полной начинкой умещается в QR версии 25`() {
        val matrix = qrMatrix(buildFrames(payload(QR_CHUNK))[0])

        // 117 модулей версии 25 плюс поля по 2 модуля с каждой стороны
        assertEquals(121, matrix.width)
    }
}

/**
 * Кадр камеры: плоскость яркости приходит строками, которые часть камер дополняет до кратной
 * длины, а кое-где ещё и раскладывает по два байта на пиксель. Если разобрать её наивно,
 * картинка «съезжает» и не читается ни один код.
 */
class CameraFrameTest {

    private val frame = buildFrames(ByteArray(400) { (it % 251).toByte() })[0]

    /** Кадр камеры из матрицы QR: масштаб, отступ по строке и шаг по пикселю — как у железа. */
    private fun cameraFrame(scale: Int, rowPadding: Int, pixelStride: Int): Triple<ByteBuffer, Int, Int> {
        val matrix = qrMatrix(frame)
        val width = matrix.width * scale
        val height = matrix.height * scale
        val rowStride = width * pixelStride + rowPadding
        val plane = ByteArray(rowStride * height) { 0x7F }
        for (y in 0 until height) {
            for (x in 0 until width) {
                plane[y * rowStride + x * pixelStride] =
                    if (matrix.get(x / scale, y / scale)) 0 else 255.toByte()
            }
        }
        return Triple(ByteBuffer.wrap(plane), rowStride, pixelStride)
    }

    private fun read(scale: Int, rowPadding: Int, pixelStride: Int): ByteArray? {
        val matrix = qrMatrix(frame)
        val width = matrix.width * scale
        val height = matrix.height * scale
        val (buffer, rowStride, stride) = cameraFrame(scale, rowPadding, pixelStride)
        val luma = lumaBytes(buffer, rowStride, stride, width, height)
        val source = PlanarYUVLuminanceSource(luma, width, height, 0, 0, width, height, false)
        return decodeQr(BinaryBitmap(HybridBinarizer(source)), QRCodeReader())
    }

    @Test
    fun `кадр читается и с ровными строками, и с дополненными, и с шагом в два байта`() {
        assertArrayEquals(frame, read(scale = 4, rowPadding = 0, pixelStride = 1))
        assertArrayEquals(frame, read(scale = 4, rowPadding = 48, pixelStride = 1))
        assertArrayEquals(frame, read(scale = 4, rowPadding = 16, pixelStride = 2))
    }

    /**
     * Буфер яркости один на весь сеанс, поэтому в нём не должно оставаться прошлого кадра:
     * иначе короткий или битый кадр читался бы как предыдущий.
     */
    @Test
    fun `переиспользованный буфер не хранит прошлый кадр`() {
        val matrix = qrMatrix(frame)
        val width = matrix.width * 4
        val height = matrix.height * 4
        val reused = ByteArray(width * height) { 0x2A }

        repeat(2) { round ->
            val (buffer, rowStride, stride) = cameraFrame(scale = 4, rowPadding = 16 * round, pixelStride = 1)
            val luma = lumaBytes(buffer, rowStride, stride, width, height, reused)
            val source = PlanarYUVLuminanceSource(luma, width, height, 0, 0, width, height, false)
            assertArrayEquals(frame, decodeQr(BinaryBitmap(HybridBinarizer(source)), QRCodeReader()))
        }

        // Кадр оборвался на первой строке — хвост обязан обнулиться, а не остаться прошлым.
        lumaBytes(ByteBuffer.wrap(ByteArray(width)), width, 1, width, height, reused)
        assertTrue("хвост не обнулён", reused.drop(width).all { it == 0.toByte() })
    }
}

/**
 * Матрица модулей как «снимок камеры»: чёрный модуль — 0, белый — 255. Масштаб как на экране
 * телефона: настоящая камера видит несколько пикселей на модуль, а не один.
 */
private class MatrixSource(private val matrix: BitMatrix, private val scale: Int = 4) :
    LuminanceSource(matrix.width * scale, matrix.height * scale) {

    override fun getRow(y: Int, row: ByteArray?): ByteArray {
        val out = if (row != null && row.size >= width) row else ByteArray(width)
        for (x in 0 until width) out[x] = if (matrix.get(x / scale, y / scale)) 0 else 255.toByte()
        return out
    }

    override fun getMatrix(): ByteArray {
        val out = ByteArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                out[y * width + x] = if (matrix.get(x / scale, y / scale)) 0 else 255.toByte()
            }
        }
        return out
    }
}
