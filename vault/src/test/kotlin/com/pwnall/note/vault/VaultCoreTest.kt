// SPDX-License-Identifier: Apache-2.0
package com.pwnall.note.vault

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile
import java.util.zip.Deflater

/**
 * Ядро хранилища на JVM: формат контейнера, ячейки ключей, блоки записей и индекс. Argon2id — на
 * минимальных параметрах: здесь проверяется договор, а не стойкость.
 */
class VaultCoreTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val fast = KdfParams(memoryKb = 1024, iterations = 1, parallelism = 1)

    private fun create(blocks: Int = 64): Pair<File, Container> {
        val file = File(temp.root, "vault")
        return file to Container.create(file, blocks, fast)
    }

    private fun payload(level: Int = 0, lower: List<LowerRef> = emptyList(), seq: Long = 0, slot: Int = 0) = SlotPayload(
        slot = slot,
        level = level,
        rootArea = 3,
        replicas = 2,
        seq = seq,
        spaceId = VaultCrypto.random(16),
        kData = VaultCrypto.random(32),
        kMap = VaultCrypto.random(32),
        lower = lower,
    )

    // ------------------------------------------------------------------ контейнер

    @Test
    fun `контейнер открывается с теми же солью и параметрами, размер — по файлу`() {
        val (file, created) = create(blocks = 10)
        created.close()

        val opened = Container.open(file, fast)!!
        assertArrayEquals(created.salt, opened.salt)
        assertEquals(fast.memoryKb, opened.kdf.memoryKb)
        assertEquals(10, opened.blocks)
        assertEquals(Container.HEADER_BYTES + 10L * Container.BLOCK, file.length())
        opened.close()
    }

    @Test
    fun `не контейнер и обрезанный файл не открываются`() {
        val junk = File(temp.root, "junk").apply { writeBytes(ByteArray(Container.BLOCK)) }
        assertNull(Container.open(junk))
        val short = File(temp.root, "short").apply { writeBytes(VaultCrypto.random(Container.HEADER_BYTES.toInt())) }
        assertNull(Container.open(short))
    }

    @Test
    fun `разметка резерва — флаг заголовка, контейнер версии 4 без него выделяет по-старому`() {
        val (file, created) = create()
        assertTrue(created.partitioned)
        created.close()
        assertTrue(Container.open(file, fast)!!.use { it.partitioned })
        val old = File(temp.root, "old")
        Container.create(old, 16, fast, partitioned = false).close()
        assertFalse(Container.open(old, fast)!!.use { it.partitioned })
        // Правило — по номеру блока: каждый четвёртый, и счёт сходится при любом размере.
        assertEquals(listOf(3, 7, 11), (0 until 12).filter(Reserve::isReserve))
        (1..40).forEach { n -> assertEquals(n, Reserve.size(n, secret = true) + Reserve.size(n, secret = false)) }
    }

    @Test
    fun `заголовок с Argon2id дешевле рабочего не открывается`() {
        val (file, created) = create()
        created.close()
        // Подменённый заголовок (A6): быстрый вход открыл бы пространство, а новое легло бы под дешёвый KDF.
        assertNull(Container.open(file))
    }

    @Test
    fun `заголовок, который просит больше памяти или работы, чем писало приложение, не открывается`() {
        fun opens(memoryKb: Int, iterations: Int, parallelism: Int): Boolean {
            val file = File(temp.root, "costly")
            Container.create(file, 16, KdfParams(memoryKb, iterations, parallelism)).close()
            return (Container.open(file)?.also { it.close() } != null).also { file.delete() }
        }
        assertTrue(opens(64 * 1024, 3, 1))
        assertTrue(opens(256 * 1024, 12, 4))
        assertFalse(opens(256 * 1024 + 1, 3, 1))
        assertFalse(opens(64 * 1024, 13, 1))
        assertFalse(opens(64 * 1024, 3, 5))
    }

    @Test
    fun `блок читается тем, чем записан, а рост дописывает случайные блоки`() {
        val (_, c) = create(blocks = 4)
        val bytes = VaultCrypto.random(Container.BLOCK)
        c.writeBlock(3, bytes)
        assertArrayEquals(bytes, c.readBlock(3))

        c.grow(5)
        assertEquals(9, c.blocks)
        assertArrayEquals(bytes, c.readBlock(3))
        assertFalse(c.readBlock(8).all { it == 0.toByte() })
        c.close()
    }

    @Test
    fun `рост, оборванный посреди блока, не сдвигает следующий`() {
        val (file, c) = create(blocks = 4)
        c.close()
        RandomAccessFile(file, "rw").use { it.setLength(file.length() + Container.BLOCK / 2) }

        val bytes = VaultCrypto.random(Container.BLOCK)
        Container.open(file, fast)!!.use {
            it.grow(2)
            assertEquals(6, it.blocks)
            it.writeBlock(5, bytes)
        }
        assertEquals(0L, (file.length() - Container.HEADER_BYTES) % Container.BLOCK)
        Container.open(file, fast)!!.use { assertArrayEquals(bytes, it.readBlock(5)) }
    }

    @Test
    fun `нулевой хвост после сорванного роста заполняется при открытии`() {
        val (file, c) = create(blocks = 4)
        c.close()
        RandomAccessFile(file, "rw").use {
            it.seek(file.length())
            it.write(ByteArray(2 * Container.BLOCK))
        }

        val opened = Container.open(file, fast)!!
        assertEquals(6, opened.blocks)
        assertFalse(opened.readBlock(4).all { it == 0.toByte() })
        assertFalse(opened.readBlock(5).all { it == 0.toByte() })
        opened.close()
    }

    @Test
    fun `весь файл, кроме открытого заголовка, несжимаем и без нулевых блоков`() {
        val (file, c) = create(blocks = 32)
        val kpw = Slots.deriveKey(c, "пароль".toCharArray())
        Slots.write(c, 2, kpw, payload(slot = 2))
        // Стирание пачкой — тоже поток без повторов: блоки не совпадают ни с прежними, ни друг с другом.
        val before = c.readBlock(5)
        c.randomizeBlocks(listOf(5, 6, 31))
        assertFalse(before.contentEquals(c.readBlock(5)))
        assertFalse(c.readBlock(5).contentEquals(c.readBlock(6)))
        c.close()

        val bytes = file.readBytes()
        val body = bytes.copyOfRange(64, bytes.size)
        val deflater = Deflater(Deflater.BEST_COMPRESSION).apply { setInput(body); finish() }
        val out = ByteArray(body.size + 1024)
        val compressed = deflater.deflate(out)
        assertTrue("сжалось до $compressed из ${body.size}", compressed > body.size * 0.995)
        for (at in 64 until bytes.size step 64) {
            assertFalse("нули на $at", (at until at + 64).all { bytes[it] == 0.toByte() })
        }
    }

    // ------------------------------------------------------------------ ячейки

    @Test
    fun `ячейка открывается своим паролем и не открывается чужим`() {
        val (_, c) = create()
        val own = payload(level = 1, lower = listOf(LowerRef(5, 1, VaultCrypto.random(32))), slot = 6)
        val kpw = Slots.deriveKey(c, "правильный".toCharArray())
        Slots.write(c, 6, kpw, own)

        val (index, found) = Slots.unlock(c, kpw)!!
        assertEquals(6, index)
        assertEquals(1, found.level)
        assertEquals(3, found.rootArea)
        assertEquals(2, found.replicas)
        assertArrayEquals(own.kData, found.kData)
        assertArrayEquals(own.kMap, found.kMap)
        assertEquals(5, found.lower.single().slot)
        assertArrayEquals(own.lower.single().kMap, found.lower.single().kMap)

        assertNull(Slots.unlock(c, Slots.deriveKey(c, "неправильный".toCharArray())))
        c.close()
    }

    @Test
    fun `ПИН цифрами другой письменности открывает ту же ячейку`() {
        val (_, c) = create()
        Slots.write(c, 1, Slots.deriveKey(c, "48151623".toCharArray()), payload(slot = 1))
        // Арабско-индийские, персидские, деванагари и полноширинные цифры: тот же ПИН с другой раскладки.
        for (zero in listOf('٠', '۰', '०', '０')) {
            val pin = "48151623".map { zero + (it - '0') }.toCharArray()
            assertEquals(1, Slots.unlock(c, Slots.deriveKey(c, pin))!!.first)
        }
        // Цифры адлам — за пределами BMP: каждая — пара суррогатов и сворачивается целиком.
        val adlam = buildString { "48151623".forEach { appendCodePoint(0x1E950 + (it - '0')) } }
        assertEquals(1, Slots.unlock(c, Slots.deriveKey(c, adlam.toCharArray()))!!.first)
        assertEquals("12", Slots.normalizeSecret("𞥑𞥒".toCharArray()))
        assertEquals("café 12", Slots.normalizeSecret("café ١٢".toCharArray()))
        c.close()
    }

    @Test
    fun `свёртка цифр не трогает остальное — ни знаки вне BMP, ни одинокий суррогат`() {
        assertEquals("pin 12 😀 𞤀", Slots.foldDigits("pin ١𞥒 😀 𞤀"))
        assertEquals("a\uD800b7", Slots.foldDigits("a\uD800b٧"))
        assertEquals("", Slots.foldDigits(""))
    }

    @Test
    fun `два пространства — две ячейки, каждая со своим ключом`() {
        val (_, c) = create()
        val a = payload(slot = 0)
        val b = payload(level = 1, slot = 7)
        val ka = Slots.deriveKey(c, "aaaaaaaa".toCharArray())
        val kb = Slots.deriveKey(c, "bbbbbbbb".toCharArray())
        Slots.write(c, 0, ka, a)
        Slots.write(c, 7, kb, b)

        assertArrayEquals(a.kData, Slots.unlock(c, ka)!!.second.kData)
        assertArrayEquals(b.kData, Slots.unlock(c, kb)!!.second.kData)
        assertFalse(a.kData.contentEquals(b.kData))
        c.close()
    }

    /** Неизвестное пространство, чья ячейка досталась новому, кончается сразу, а не вместе с новым при смене пароля. */
    @Test
    fun `в ячейке остаётся только новое пространство`() {
        val (_, c) = create()
        val unknown = Slots.deriveKey(c, "aaaaaaaa".toCharArray())
        val own = Slots.deriveKey(c, "bbbbbbbb".toCharArray())
        for (seq in 0L..1L) {
            Slots.write(c, 3, unknown, payload(seq = seq, slot = 3))
            val created = payload(level = 1, seq = 0, slot = 3)
            Slots.replace(c, 3, own, created)
            assertNull("поколение $seq", Slots.unlock(c, unknown))
            assertArrayEquals(created.kData, Slots.unlock(c, own)!!.second.kData)
        }
        c.close()
    }

    @Test
    fun `смена пароля переносит ячейку в другое поколение и гасит прежнее`() {
        val (_, c) = create()
        val own = payload(seq = 4, slot = 1)
        val old = Slots.deriveKey(c, "старый1".toCharArray())
        val new = Slots.deriveKey(c, "новый12".toCharArray())
        Slots.write(c, 1, old, own)

        val next = Slots.changePassword(c, 1, own, new)

        assertEquals(5, next.seq)
        assertNull(Slots.unlock(c, old))
        val (_, found) = Slots.unlock(c, new)!!
        assertEquals(5, found.seq)
        assertArrayEquals(own.kData, found.kData)
        c.close()
    }

    @Test
    fun `при двух читаемых поколениях побеждает большее seq`() {
        val (_, c) = create()
        val kpw = Slots.deriveKey(c, "пароль".toCharArray())
        val older = payload(seq = 2, slot = 4)
        val newer = older.copy(seq = 3)
        Slots.write(c, 4, kpw, newer)
        Slots.write(c, 4, kpw, older)

        assertEquals(3, Slots.unlock(c, kpw)!!.second.seq)
        c.close()
    }

    @Test
    fun `стёртая ячейка не открывается, свободная выбирается не из занятых`() {
        val (_, c) = create()
        val kpw = Slots.deriveKey(c, "пароль".toCharArray())
        Slots.write(c, 2, kpw, payload(slot = 2))
        Slots.erase(c, 2)
        assertNull(Slots.unlock(c, kpw))

        repeat(50) { assertEquals(7, Slots.pickFree((0..6).toSet())) }
        assertNull(Slots.pickFree((0..7).toSet()))
        c.close()
    }

    @Test
    fun `payload постоянного размера и со случайным хвостом`() {
        val one = payload()
        val encoded = one.encode()
        assertEquals(SlotPayload.PLAIN_BYTES, encoded.size)
        assertFalse(encoded.contentEquals(one.encode()))
        val full = payload(level = 7, lower = List(7) { LowerRef(it, it, VaultCrypto.random(32)) })
        assertEquals(SlotPayload.PLAIN_BYTES, full.encode().size)
        assertEquals(7, SlotPayload.decode(full.encode())!!.lower.size)
    }

    // ------------------------------------------------------------------ блоки записей

    @Test
    fun `очистка копии payload не стирает исходные ключи и нижние карты`() {
        val original = payload(lower = listOf(LowerRef(1, 2, VaultCrypto.random(32))))
        val data = original.kData.copyOf()
        val map = original.kMap.copyOf()
        val lower = original.lower.single().kMap.copyOf()
        original.copy().wipe()
        assertArrayEquals(data, original.kData)
        assertArrayEquals(map, original.kMap)
        assertArrayEquals(lower, original.lower.single().kMap)
    }

    @Test
    fun `кусок записи читается только по своему блоку, ключу и имени`() {
        val (_, c) = create(blocks = 8)
        val key = VaultCrypto.random(32)
        val id = RecordBlocks.idHash("note:1")
        val data = VaultCrypto.random(RecordBlocks.DATA)
        RecordBlocks.write(c, key, id, 0, 1, data, 0, data.size, 5)

        val into = ByteArray(RecordBlocks.DATA)
        assertTrue(RecordBlocks.read(c, key, id, 0, 1, 5, into))
        assertArrayEquals(data, into)
        assertFalse(RecordBlocks.read(c, key, RecordBlocks.idHash("note:2"), 0, 1, 5, into))
        assertFalse(RecordBlocks.read(c, key, id, 1, 1, 5, into))
        assertFalse(RecordBlocks.read(c, VaultCrypto.random(32), id, 0, 1, 5, into))
        assertFalse(RecordBlocks.read(c, key, id, 0, 1, 4, into))
        assertFalse(RecordBlocks.read(c, key, id, 0, 1, 99, into))

        // Блок, переложенный на другое место, не открывается: AAD — его номер.
        c.writeBlock(6, c.readBlock(5))
        assertFalse(RecordBlocks.read(c, key, id, 0, 1, 6, into))
        c.close()
    }

    @Test
    fun `число кусков — по длине, не меньше одного`() {
        assertEquals(1, RecordBlocks.chunksFor(0))
        assertEquals(1, RecordBlocks.chunksFor(RecordBlocks.DATA.toLong()))
        assertEquals(2, RecordBlocks.chunksFor(RecordBlocks.DATA + 1L))
        assertEquals(4044, RecordBlocks.DATA)
    }

    // ------------------------------------------------------------------ индекс

    @Test
    fun `корень кодируется в постоянный размер и читается обратно`() {
        val root = Root(
            seq = 42,
            // Косвенный снимок: корень держит блоки записи-указателя, а 300 блоков самой записи — в ней.
            snapshot = Ref(600_000, 2, intArrayOf(1, 2, 3, 4), indirect = 300),
            deltas = listOf(Ref(10, 1, intArrayOf(9)), Ref(20, 2, intArrayOf(7, 8))),
            writes = 7,
        )
        val plain = root.encode()
        assertEquals(Root.PLAIN, plain.size)
        val back = Root.decode(plain)!!
        assertEquals(42, back.seq)
        assertEquals(7, back.writes)
        assertArrayEquals(intArrayOf(1, 2, 3, 4), back.snapshot!!.blocks)
        assertEquals(300, back.snapshot.indirect)
        assertEquals(600_000, back.snapshot.length)
        assertEquals(0, back.deltas[0].indirect)
        assertEquals(2, back.deltas.size)
        assertEquals(20, back.deltas[1].length)
        assertEquals(7, back.pointers)
        assertEquals(listOf(1, 2, 3, 4, 9, 7, 8), back.blocks)
        assertNull(Root.decode(VaultCrypto.random(Root.PLAIN)))
    }

    @Test
    fun `снимок и дельта восстанавливают записи и пул`() {
        val index = SpaceIndex()
        val a = Entry("a", 1, 100, 1, 2, intArrayOf(10, 11))
        val b = Entry("b", 2, 9000, 1, 1, intArrayOf(20, 21, 22))
        index.apply(Op.Put(a))
        index.apply(Op.Put(b))
        index.apply(Op.Put(Entry("a", 1, 50, 2, 2, intArrayOf(10, 30))))
        assertEquals(setOf(11), index.reserve)
        index.apply(Op.Del("b"))
        assertEquals(setOf(11, 20, 21, 22), index.reserve)
        index.apply(Op.Release(intArrayOf(20)))
        index.apply(Op.Reserve(intArrayOf(40)))
        assertEquals(listOf(11, 21, 22, 40), index.reserve.toList())
        assertEquals(2, index.liveBlocks())

        val loaded = SpaceIndex()
        // Хвост снимка — список очистки его коммита; на записи и пул он не влияет.
        assertArrayEquals(intArrayOf(60, 61), loaded.loadSnapshot(index.encodeSnapshot(extraReserve = listOf(50), scrub = listOf(60, 61))))
        assertEquals(listOf("a"), loaded.entries.keys.toList())
        assertArrayEquals(intArrayOf(10, 30), loaded.entries["a"]!!.blocks)
        assertEquals(listOf(11, 21, 22, 40, 50), loaded.reserve.toList())
        assertEquals(setOf(10, 30, 11, 21, 22, 40, 50), loaded.owned().stream().boxed().toList().toSet())

        val ops = listOf(Op.Put(a), Op.Del("x"), Op.Release(intArrayOf(1, 2)), Op.Reserve(intArrayOf(3)), Op.Scrub(intArrayOf(11, 70)))
        val decoded = SpaceIndex.decodeDelta(SpaceIndex.encodeDelta(ops))!!
        assertEquals(5, decoded.size)
        assertEquals("a", (decoded[0] as Op.Put).entry.id)
        assertEquals("x", (decoded[1] as Op.Del).id)
        assertArrayEquals(intArrayOf(1, 2), (decoded[2] as Op.Release).blocks)
        assertArrayEquals(intArrayOf(3), (decoded[3] as Op.Reserve).blocks)
        assertArrayEquals(intArrayOf(11, 70), (decoded[4] as Op.Scrub).blocks)
        loaded.apply(decoded[4])
        assertEquals(listOf(11, 21, 22, 40, 50), loaded.reserve.toList())
        assertEquals(listOf("a"), loaded.entries.keys.toList())
        assertNull(loaded.loadSnapshot(VaultCrypto.random(64)))
        assertNull(SpaceIndex.decodeDelta(VaultCrypto.random(64)))
    }

    // ------------------------------------------------------------------ примитивы

    @Test
    fun `GCM привязан к AAD, HKDF детерминирован, Argon2 зависит от соли`() {
        val key = VaultCrypto.random(32)
        val blob = VaultCrypto.seal(key, "a".toByteArray(), "текст".toByteArray())
        assertEquals("текст", VaultCrypto.open(key, "a".toByteArray(), blob)!!.decodeToString())
        assertNull(VaultCrypto.open(key, "b".toByteArray(), blob))
        assertNotEquals(blob.toList(), VaultCrypto.seal(key, "a".toByteArray(), "текст".toByteArray()).toList())

        val ikm = VaultCrypto.random(32)
        val salt = VaultCrypto.random(32)
        assertArrayEquals(VaultCrypto.hkdf(ikm, salt, "x".toByteArray()), VaultCrypto.hkdf(ikm, salt, "x".toByteArray()))
        assertFalse(VaultCrypto.hkdf(ikm, salt, "x".toByteArray()).contentEquals(VaultCrypto.hkdf(ikm, salt, "y".toByteArray())))
        assertEquals(64, VaultCrypto.hkdf(ikm, salt, "x".toByteArray(), 64).size)

        val one = VaultCrypto.argon2id("pw".toByteArray(), salt, fast)
        assertNotNull(one)
        assertArrayEquals(one, VaultCrypto.argon2id("pw".toByteArray(), salt, fast))
        assertFalse(one.contentEquals(VaultCrypto.argon2id("pw".toByteArray(), VaultCrypto.random(32), fast)))
    }
}
