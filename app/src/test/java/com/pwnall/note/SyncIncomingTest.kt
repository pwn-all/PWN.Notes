package com.pwnall.note

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Приёмка не верит присланным полям: корзина, скрытие, защита и дата идут в план явно или не идут вовсе. */
class SyncIncomingTest {

    // Соли строками: android.util.Base64 в тестах на JVM не работает.
    private val newSalt = "$PBKDF2_ITERATIONS:AAECAwQFBgcICQoLDA0ODw=="

    private val mine = Note(id = "a", title = "Планы", preview = "созвон", updatedAt = 1_000, remindAt = 5_000)

    private fun planOf(current: List<Note>, vararg incoming: Note, mode: MergeMode = MergeMode.NEWER): ApplyPlan {
        val payload = readPackage(packageOf(incoming.toList(), "их", emptyList()) { error(it) })!!.payload
        return planApply(current, payload, mode) { "$it (копия)" }
    }

    @Test
    fun `повтор id в пакете пишется один раз`() {
        val plan = planOf(listOf(mine), *Array(21) { mine.copy(preview = "подмена $it", updatedAt = 2_000L + it) })

        assertEquals(1, plan.updated.size)
        assertEquals(1, planOf(emptyList(), Note(id = "n"), Note(id = "n", title = "дубль")).added.size)
    }

    @Test
    fun `присланная корзина не принимается`() {
        for (mode in MergeMode.entries) {
            val plan = planOf(listOf(mine), mine.copy(preview = "другое", deletedAt = 1, updatedAt = 2_000), mode = mode)
            assertEquals(mode.name, 0, plan.changes)
            assertEquals(mode.name, 1, plan.kept)
        }
        val fresh = planOf(emptyList(), Note(id = "n", deletedAt = 1))
        assertEquals(0, fresh.changes)
        assertEquals(1, fresh.kept)
    }

    @Test
    fun `смена защиты видна в плане`() {
        val plan = planOf(
            listOf(mine, Note(id = "b", updatedAt = 1_000)),
            Note(id = "b", encrypted = true, salt = newSalt, hint = "кот", updatedAt = 2_000),
        )

        assertEquals(1, plan.protection)
    }

    @Test
    fun `своя соль открытой заметки остаётся, и правка идёт мимо смены защиты`() {
        val leftover = mine.copy(salt = "c2FsdA==", hint = "старая")
        val plan = planOf(listOf(leftover), mine.copy(preview = "правка", updatedAt = 2_000))

        assertEquals("c2FsdA==", plan.updated.single().salt)
        assertEquals(0, plan.protection)
    }

    /** Старое приложение принимает опись только с `v` = 1; версия протокола едет отдельным полем. */
    @Test
    fun `опись понятна старому приложению, а версия протокола едет рядом`() {
        val manifest = manifestOf(emptyList(), "", newSessionKeys().public, emptyList())

        assertEquals(1, manifest.version)
        assertEquals(SYNC_VERSION, manifest.protocol)
        assertEquals(1, json.decodeFromString<SyncManifest>("{\"v\":1}").protocol)
    }

    @Test
    fun `дата из будущего остаётся как есть, а не дата становится сегодняшней`() {
        fun dated(at: Long) = planOf(listOf(mine), mine.copy(preview = "из будущего", updatedAt = at)).updated.single().updatedAt
        val far = System.currentTimeMillis() + 365L * 24 * 60 * 60 * 1000

        assertEquals(far, dated(far))
        assertTrue(dated(Long.MAX_VALUE) <= System.currentTimeMillis())
    }

    @Test
    fun `прежний формат соли не ложится на место нынешнего`() {
        val current = Note(id = "p", encrypted = true, salt = newSalt, updatedAt = 1_000)
        val legacy = current.copy(salt = "c2FsdA==", preview = "", title = "старая", updatedAt = 2_000)

        for (mode in listOf(MergeMode.NEWER, MergeMode.INCOMING)) {
            val plan = planOf(listOf(current), legacy, mode = mode)
            assertEquals(mode.name, 0, plan.changes)
            assertEquals(mode.name, 1, plan.kept)
        }
        // В обратную сторону — перевод на нынешний формат — принимается.
        assertEquals(1, planOf(listOf(legacy), current.copy(updatedAt = 3_000)).updated.size)
    }

    @Test
    fun `напоминания остаются своими`() {
        // Прежние выпуски напоминания присылали — пакет собран мимо [packageOf], который их уже не кладёт.
        val payload = SyncPayload(
            notes = listOf(
                mine.copy(preview = "другое", remindAt = 9_999, placeLat = 1.0, placeRadius = 100f, updatedAt = 2_000),
                Note(id = "n", remindAt = 9_999, placeLat = 1.0, placeLon = 2.0, placeRadius = 100f),
            ),
        )
        val plan = planApply(listOf(mine), payload, MergeMode.NEWER) { it }

        assertEquals(5_000L, plan.updated.single().remindAt)
        assertEquals(0f, plan.updated.single().placeRadius)
        assertEquals(0L, plan.added.single().remindAt)
        assertEquals(0.0, plan.added.single().placeLat, 0.0)
        assertEquals(0f, plan.added.single().placeRadius)
    }

    /** Место напоминания обещано не отдавать: в пакете его нет ни у защищённой заметки, ни у открытой. */
    @Test
    fun `напоминания не уходят с телефона`() {
        val note = Note(id = "p", encrypted = true, salt = newSalt, remindAt = 9_999, placeLat = 41.25, placeLon = 44.75, placeRadius = 100f)
        val sent = readPackage(packageOf(listOf(note, note.copy(id = "o", encrypted = false)), "мой", emptyList()) { error(it) })!!

        assertTrue(verifyPackage(sent))
        sent.payload.notes.forEach {
            assertEquals(0L, it.remindAt)
            assertEquals(listOf(0.0, 0.0, 0.0), listOf(it.placeLat, it.placeLon, it.placeRadius.toDouble()))
        }
    }

    /** Папки не едут, а архив и избранное в плане не показать: правка текста с другого телефона их не трогает. */
    @Test
    fun `папка, архив, избранное и шаблон остаются своими`() {
        val here = mine.copy(folderId = "моя", favorite = true)
        val plan = planOf(
            listOf(here),
            mine.copy(preview = "правка", folderId = "чужая", archived = true, template = true, updatedAt = 2_000),
            Note(id = "n", folderId = "чужая"),
        )

        val updated = plan.updated.single()
        assertEquals(here.copy(preview = "правка", updatedAt = 2_000), updated)
        assertEquals("", plan.added.single().folderId)
        assertEquals("", planOf(listOf(here), mine.copy(preview = "правка", folderId = "чужая"), mode = MergeMode.BOTH).copies.single().folderId)
    }

    /** Слишком длинное имя записи хранилище отвергает со всей пачкой: до замка не сохранилось бы больше ничего. */
    @Test
    fun `негодный id не принимается`() {
        val plan = planOf(emptyList(), Note(id = "x".repeat(20_000)), Note(id = ""), Note(id = "n"))

        assertEquals(listOf("n"), plan.added.map { it.id })
        assertEquals(2, plan.kept)
    }

    @Test
    fun `ключ под отпечаток остаётся, пока соль та же`() {
        val here = Note(id = "p", encrypted = true, salt = newSalt, bioUnlock = true, updatedAt = 1_000).copy(bioWrapped = "iv:ключ")
        val same = planOf(listOf(here), here.copy(body = "шифр", bioUnlock = false, bioWrapped = "", updatedAt = 2_000)).updated.single()
        assertEquals(true to "iv:ключ", same.bioUnlock to same.bioWrapped)

        val changed = planOf(listOf(here), here.copy(salt = "$PBKDF2_ITERATIONS:AAAAAAAAAAAAAAAAAAAAAA==", updatedAt = 2_000)).updated.single()
        assertEquals(false to "", changed.bioUnlock to changed.bioWrapped)
    }

    @Test
    fun `gzip-бомба упирается в предел, а честный поток разворачивается`() {
        val zeros = gzip(ByteArray(4 shl 20))

        assertNull(gunzip(zeros, 1 shl 20))
        assertEquals(4 shl 20, gunzip(zeros, 4 shl 20)?.size)
        assertNotNull(unpackStream(packStream("опись".toByteArray(), null), null, MANIFEST_LIMIT))
    }

    /** Старое приложение сверяет байт версии кадра: он прежний, иначе оно искало бы код вечно. */
    @Test
    fun `кадр остаётся в прежнем формате`() {
        assertEquals(1, buildFrames(ByteArray(10))[0][1].toInt())
    }
}
