// SPDX-License-Identifier: Apache-2.0
package com.pwnall.note.vault

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption

class SpaceTest {
    @get:Rule val temp = TemporaryFolder()
    private val fast = KdfParams(1024, 1, 1)
    private fun payload(area: Int = 0, lower: List<LowerRef> = emptyList()) = SlotPayload(
        slot = 0,
        if (lower.isEmpty()) 0 else 1, area, 2, 0,
        VaultCrypto.random(16), VaultCrypto.random(32), VaultCrypto.random(32), lower,
    )
    private fun container(blocks: Int = 256): Container = Container.create(File(temp.root, "vault"), blocks, fast)
    private fun bytes(size: Int = 12_000) = ByteArray(size) { (it * 31).toByte() }

    @Test fun `пакетный коммит переживает открытие, удаление очищает блоки, версия растёт`() {
        container().use { c ->
            val p = payload()
            Space.create(c, p).use { s ->
                s.commit(listOf(Space.Change.Put("note", 1, bytes()), Space.Change.Put("empty", 2, byteArrayOf())))
                val old = s.entry("note")!!
                s.put("note", 1, bytes(200))
                assertTrue(s.entry("note")!!.version > old.version)
                old.blocks.forEach { assertFalse(readData(c, p, old, it)) }
            }
            Space.open(c, p)!!.use { s ->
                assertArrayEquals(bytes(200), s.get("note"))
                assertArrayEquals(byteArrayOf(), s.get("empty"))
                val old = s.entry("note")!!
                s.del("note")
                old.blocks.forEach { assertFalse(readData(c, p, old, it)) }
            }
            Space.open(c, p)!!.use { s ->
                assertNull(s.get("note"))
                assertEquals(listOf("empty"), s.entries().map { it.id })
            }
        }
    }

    @Test fun `реплика чинится при чтении и после повторного открытия`() {
        container().use { c ->
            val p = payload()
            Space.create(c, p).use { s ->
                s.put("x", 1, bytes())
                val old = s.entry("x")!!
                c.randomizeBlock(old.block(0, 0))
                assertArrayEquals(bytes(), s.get("x"))
                assertNotEquals(old.block(0, 0), s.entry("x")!!.block(0, 0))
                // Исправная первая копия не прячет порчу второй.
                c.randomizeBlock(s.entry("x")!!.block(1, 1))
            }
            Space.open(c, p)!!.use { s ->
                assertEquals(1, s.openingScrub.repairedBlocks)
                assertArrayEquals(bytes(), s.get("x"))
                assertEquals(0, s.scrub().repairedBlocks)
            }
        }
    }

    @Test fun `уцелевшие блоки повреждённой записи читаются, потерянные — нули`() {
        container().use { c ->
            val p = payload()
            Space.create(c, p).use { s ->
                s.put("torn", 1, bytes())
                s.entry("torn")!!.let { entry -> repeat(entry.replicas) { c.randomizeBlock(entry.block(1, it)) } }
                assertThrows(Space.LostRecordException::class.java) { s.get("torn") }
                val lost = RecordBlocks.DATA until minOf(2 * RecordBlocks.DATA, bytes().size)
                assertArrayEquals(bytes().also { it.fill(0, lost.first, lost.last + 1) }, s.remains("torn"))
                assertNull(s.remains("нет такой"))
            }
        }
    }

    @Test fun `чтение остатков чинит каждый кусок, а не только первый`() {
        container().use { c ->
            val p = payload()
            Space.create(c, p).use { s ->
                s.put("x", 1, bytes())
                s.entry("x")!!.let { entry -> repeat(2) { c.randomizeBlock(entry.block(it, 0)) } }
                assertArrayEquals(bytes(), s.remains("x"))
                val entry = s.entry("x")!!
                entry.blocks.forEach { assertTrue(readData(c, p, entry, it)) }
            }
        }
    }

    @Test fun `потеря всех копий сообщается без удаления записи и не мешает другим`() {
        container().use { c ->
            val p = payload()
            Space.create(c, p).use { s ->
                s.put("lost", 1, bytes(20))
                s.put("good", 1, bytes(30))
                s.entry("lost")!!.blocks.forEach { c.randomizeBlock(it) }
            }
            Space.open(c, p)!!.use { s ->
                assertEquals(setOf("lost"), s.openingScrub.lostRecords)
                assertNotNull(s.entry("lost"))
                assertThrows(Space.LostRecordException::class.java) { s.get("lost") }
                assertTrue(s.knownLost("lost"))
                assertArrayEquals(bytes(30), s.get("good"))
                assertFalse(s.knownLost("good"))
                // Целое содержимое — из копии или с другого телефона — встаёт на место потерянного.
                s.put("lost", 1, bytes(20))
            }
            Space.open(c, p)!!.use { s ->
                assertTrue(s.openingScrub.lostRecords.isEmpty())
                assertArrayEquals(bytes(20), s.get("lost"))
            }
        }
    }

    @Test fun `скраб ограничен бюджетом и продолжает с последнего куска`() {
        container().use { c ->
            val p = payload()
            Space.create(c, p).use { s ->
                s.put("x", 1, bytes())
                val entry = s.entry("x")!!
                for (chunk in 0 until entry.chunks) c.randomizeBlock(entry.block(chunk, 1))
                repeat(entry.chunks) { step ->
                    val result = s.scrub(2L * Container.BLOCK)
                    assertEquals(2L * Container.BLOCK, result.checkedBytes)
                    assertEquals(1, result.repairedBlocks)
                    assertEquals(step == entry.chunks - 1, result.complete)
                }
                assertArrayEquals(bytes(), s.get("x"))
            }
        }
    }

    @Test fun `сворачивание журнала сохраняет данные и чинит реплику карты`() {
        container(2048).use { c ->
            val p = payload()
            Space.create(c, p).use { s ->
                repeat(520) { s.put("x", 1, bytes(100)) }
                assertTrue(root(c, p).deltas.size < 512)
                s.compact()
                // После снимка допускается одна служебная дельта, ограничивающая очищенный пул.
                assertTrue(root(c, p).deltas.size <= 1)
                val snapshot = root(c, p).snapshot!!
                c.randomizeBlock(snapshot.blocks[0])
            }
            Space.open(c, p)!!.use { s ->
                assertArrayEquals(bytes(100), s.get("x"))
                assertTrue(root(c, p).deltas.size <= 1)
                val ref = root(c, p).snapshot!!
                val into = ByteArray(RecordBlocks.DATA)
                ref.blocks.forEachIndexed { i, block ->
                    assertTrue(RecordBlocks.read(c, p.kMap, RecordBlocks.idHash("index:${ref.blocks[0]}"), i / ref.replicas,
                        ref.blocks.size / ref.replicas, block, into))
                }
            }
        }
    }

    @Test fun `нижнее пространство защищено и секретные записи недоступны его ключам`() {
        // Секретному — только резерв, четверть файла ([Reserve]): файл вдвое больше, чем без разметки.
        container(4096).use { c ->
            val a = payload()
            val b = payload(1, listOf(LowerRef(0, 0, a.kMap)))
            Space.create(c, a).use { it.put("ordinary", 1, bytes()) }
            val ownedA = owned(c, a)
            val saved = ownedA.associateWith { c.readBlock(it) }
            Space.create(c, b).use { s ->
                repeat(100) { s.put("secret-$it", 1, bytes(100)) }
                s.compact()
                saved.forEach { (block, data) -> assertArrayEquals(data, c.readBlock(block)) }
                for (entry in s.entries()) {
                    for (block in entry.blocks) {
                        assertNull(VaultCrypto.open(a.kData, block.be(), c.readBlock(block)))
                        assertNull(VaultCrypto.open(a.kMap, block.be(), c.readBlock(block)))
                    }
                }
            }
            Space.open(c, a)!!.use { s ->
                assertEquals(listOf("ordinary"), s.entries().map { it.id })
                assertArrayEquals(bytes(), s.get("ordinary"))
                assertNull(s.get("secret-0"))
            }
        }
    }

    @Test fun `обычное пространство не пишет в резерв, секретное пишет только в него`() {
        container(4096).use { c ->
            assertTrue(c.partitioned)
            val a = payload()
            val b = payload(1, listOf(LowerRef(0, 0, a.kMap)))
            Space.create(c, a).use { s -> repeat(40) { s.put("a-$it", 1, bytes(9_000)) } }
            Space.create(c, b).use { s -> repeat(40) { s.put("b-$it", 1, bytes(9_000)) } }
            Space.open(c, a)!!.use { s -> s.entries().flatMap { it.blocks.asList() }.forEach { assertFalse("блок $it", Reserve.isReserve(it)) } }
            Space.open(c, b)!!.use { s -> s.entries().flatMap { it.blocks.asList() }.forEach { assertTrue("блок $it", Reserve.isReserve(it)) } }
        }
    }

    /**
     * RFC 7.3: обычное пространство о секретном не знает — и всё равно не может его затереть. Не вероятность, а
     * разметка: сколько ни пиши, ни переписывай и ни сжимай в обычном, каждый байт секретного на месте.
     */
    @Test fun `работа в обычном пространстве не трогает секретного`() {
        container(4096).use { c ->
            val a = payload()
            val b = payload(1, listOf(LowerRef(0, 0, a.kMap)))
            Space.create(c, a).use { }
            Space.create(c, b).use { s -> repeat(30) { s.put("secret-$it", 1, bytes(7_000 + it)) } }
            val secretBlocks = Space.open(c, b)!!.use { s -> s.entries().flatMap { it.blocks.asList() } }
            val before = secretBlocks.associateWith { c.readBlock(it) }
            Space.open(c, a)!!.use { s ->
                s.diskRoom = { Long.MAX_VALUE }
                repeat(6) { round ->
                    s.commit((0 until 40).map { Space.Change.Put("note-$it", 1, bytes(5_000 + round * 100 + it)) })
                    s.put("big-$round", 4, 400L * RecordBlocks.DATA, stream(400L * RecordBlocks.DATA, round))
                    if (round % 2 == 1) s.commit((0 until round).map { Space.Change.Del("big-$it") })
                    s.compact()
                }
            }
            before.forEach { (block, data) -> assertArrayEquals("блок $block", data, c.readBlock(block)) }
            Space.open(c, b)!!.use { s -> repeat(30) { assertArrayEquals(bytes(7_000 + it), s.get("secret-$it")) } }
        }
    }

    @Test fun `обновление нижней карты учитывается уже открытым верхним сеансом`() {
        container(1024).use { c ->
            val a = payload()
            val b = payload(1, listOf(LowerRef(0, 0, a.kMap)))
            Space.create(c, a).use { ordinary ->
                Space.create(c, b).use { secret ->
                    ordinary.put("new", 1, bytes())
                    val saved = owned(c, a).associateWith { c.readBlock(it) }
                    secret.put("hidden", 1, bytes())
                    saved.forEach { (block, data) -> assertArrayEquals(data, c.readBlock(block)) }
                    assertArrayEquals(bytes(), ordinary.get("new"))
                }
            }
        }
    }

    @Test fun `пул используется первым и ограничен после удаления`() {
        container(512).use { c ->
            val p = payload()
            Space.create(c, p).use { s ->
                s.put("x", 1, bytes(80_000))
                val old = s.entry("x")!!.blocks.toSet()
                s.put("x", 1, bytes(80_000))
                s.put("x", 1, bytes(80_000))
                assertTrue(s.entry("x")!!.blocks.all { it in old })
                s.del("x")
                val loaded = index(c, p)
                assertTrue(loaded.reserve.size <= c.blocks / 10)
                assertTrue(loaded.entries.isEmpty())
            }
            Space.open(c, p)!!.use { assertTrue(it.entries().isEmpty()) }
        }
    }

    @Test fun `нехватка места не растит контейнер и сохраняет старый коммит`() {
        container(16).use { c ->
            val p = payload()
            Space.create(c, p).use { s ->
                s.put("x", 1, bytes(50))
                assertThrows(Space.NoSpaceException::class.java) { s.put("x", 1, bytes(30_000)) }
                assertEquals(16, c.blocks)
            }
            Space.open(c, p)!!.use { assertArrayEquals(bytes(50), it.get("x")) }
        }
    }

    @Test fun `короткий поток откатывается, повтор id отвергается до записи`() {
        container().use { c ->
            val p = payload()
            Space.create(c, p).use { s ->
                s.put("x", 1, bytes(50))
                assertThrows(IllegalArgumentException::class.java) {
                    s.commit(listOf(Space.Change.Del("x"), Space.Change.Put("x", 1, bytes())))
                }
                assertArrayEquals(bytes(50), s.get("x"))
                assertThrows(IOException::class.java) { s.put("x", 1, 10_000, ByteArrayInputStream(bytes(5000))) }
            }
            Space.open(c, p)!!.use { assertArrayEquals(bytes(50), it.get("x")) }
        }
    }

    @Test fun `поток и второй писатель не читают устаревшие блоки, закрытие стирает свои копии ключей`() {
        container().use { c ->
            val p = payload()
            val key = p.kData.copyOf()
            val s = Space.create(c, p)
            s.put("x", 1, bytes())
            val stream = s.openRead("x")!!
            assertEquals(0, stream.read())
            s.put("x", 1, bytes(20))
            assertThrows(Space.StaleStreamException::class.java) { stream.read() }
            Space.open(c, p)!!.use { other ->
                other.put("y", 1, bytes(10))
                assertThrows(IOException::class.java) { s.put("z", 1, bytes(10)) }
            }
            s.close()
            assertThrows(IllegalStateException::class.java) { stream.read() }
            assertThrows(IllegalStateException::class.java) { s.get("x") }
            assertArrayEquals(key, p.kData)
        }
    }

    @Test fun `вложение 64 МиБ идёт блоками без временного файла и полного массива`() {
        // Обычному — 3/4 файла вне резерва, потолок — 3/4 от них: 32 768 блоков в двух копиях помещаются в 70 000.
        container(70_000).use { c ->
            val p = payload()
            Space.create(c, p).use { s ->
                val length = 64L * 1024 * 1024
                var remaining = length
                val source = object : InputStream() {
                    override fun read(): Int = if (remaining-- > 0) 37 else -1
                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                        assertTrue(len <= RecordBlocks.DATA)
                        if (remaining == 0L) return -1
                        val count = minOf(remaining, len.toLong()).toInt()
                        b.fill(37, off, off + count)
                        remaining -= count
                        return count
                    }
                }
                s.put("attachment", 4, length, source)
                assertEquals(0, remaining)
                s.openRead("attachment")!!.use { stream ->
                    val buffer = ByteArray(8192)
                    var total = 0L
                    while (true) {
                        val read = stream.read(buffer)
                        if (read < 0) break
                        assertTrue((0 until read).all { buffer[it] == 37.toByte() })
                        total += read
                    }
                    assertEquals(length, total)
                }
                assertEquals(listOf("vault"), temp.root.list()!!.toList())
            }
        }
    }

    @Test fun `сбой перед каждой записью и force оставляет целый старый или новый пакет`() {
        val p = payload()
        val base = File(temp.root, "base")
        Container.create(base, 128, fast).use { c ->
            Space.create(c, p).use { s ->
                s.commit(listOf(Space.Change.Put("x", 1, bytes(5000)), Space.Change.Put("remove", 1, bytes(10))))
            }
        }
        val original = base.readBytes()
        var event = 1
        while (true) {
            val file = File(temp.root, "fault").apply { writeBytes(original) }
            val channel = FaultChannel(FileChannel.open(file.toPath(), StandardOpenOption.READ, StandardOpenOption.WRITE))
            val c = Container(channel, ByteArray(32), fast)
            val s = Space.open(c, p, 0)!!
            channel.failAt = event
            val success = try {
                s.commit(listOf(Space.Change.Put("x", 1, bytes(9000)), Space.Change.Del("remove"), Space.Change.Put("new", 1, bytes(20))))
                true
            } catch (_: IOException) { false }
            s.close()
            c.close()
            Container.open(file, fast)!!.use { reopened ->
                Space.open(reopened, p)!!.use { found ->
                    val next = found.entry("new") != null
                    assertArrayEquals("event $event", bytes(if (next) 9000 else 5000), found.get("x"))
                    assertEquals("event $event", !next, found.entry("remove") != null)
                    assertTrue(found.openingScrub.lostRecords.isEmpty())
                    if (next) assertArrayEquals(bytes(20), found.get("new"))
                }
            }
            if (success) break
            event++
            assertTrue("зацикливание инъекции", event < 100)
        }
        assertTrue(event > 10)
    }

    @Test fun `нехватка места отменяет транзакцию — написанное стёрто, сеанс жив, после роста запись проходит`() {
        container(64).use { c ->
            val p = payload()
            Space.create(c, p).use { s ->
                s.put("x", 1, bytes(50))
                // Первая запись пакета успевает лечь на диск, вторая не помещается.
                assertThrows(Space.NoSpaceException::class.java) {
                    s.commit(listOf(Space.Change.Put("a", 1, bytes(3000)), Space.Change.Put("big", 1, bytes(100_000))))
                }
                assertFalse(anyBlockOf(c, p, "a", 1))
                assertArrayEquals(bytes(50), s.get("x"))
                s.del("x")
                c.grow(c.blocks)
                s.put("big", 1, bytes(100_000))
            }
            Space.open(c, p)!!.use { s ->
                assertEquals(listOf("big"), s.entries().map { it.id })
                assertArrayEquals(bytes(100_000), s.get("big"))
            }
        }
    }

    /** Поток из [length] байт одного значения — вложение без массива в памяти. */
    private fun stream(length: Long, value: Int) = object : InputStream() {
        var left = length
        override fun read(): Int = if (left-- > 0) value else -1
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (left == 0L) return -1
            val count = minOf(left, len.toLong()).toInt()
            b.fill(value.toByte(), off, off + count)
            left -= count
            return count
        }
    }

    private fun assertStream(s: Space, id: String, length: Long, value: Int) = s.openRead(id)!!.use { input ->
        val buffer = ByteArray(8192)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            assertTrue((0 until read).all { buffer[it] == value.toByte() })
            total += read
        }
        assertEquals(length, total)
    }

    // Резерв «1,1 ГБ» (1 ГиБ), занят почти до потолка, и добавляют вложение в «500 МБ» и заметки — всё в 256 раз
    // меньше: пропорции те же, ветки кода те же.
    @Test fun `полный резерв растёт сам — большое вложение и заметки сохраняются, прежнее цело`() {
        val scale = 256
        val reserve = (1 shl 30) / scale / Container.BLOCK
        container(reserve).use { c ->
            // Одна копия блока — как у обычного пространства в приложении Notes.
            val p = SlotPayload(0, 0, 0, 1, 0, VaultCrypto.random(16), VaultCrypto.random(32), VaultCrypto.random(32), emptyList())
            // Обычному пространству — 3/4 файла вне резерва секретных ([Reserve]); «почти полон» — по ним.
            val bulk = 650L * (1 shl 20) / scale * 3 / 4
            val big = 500L * 1000 * 1000 / scale
            Space.create(c, p).use { s ->
                s.diskRoom = { Long.MAX_VALUE }
                s.put("bulk", 4, bulk, stream(bulk, 11))
                repeat(20) { s.put("note-$it", 1, bytes(3_000 + it)) }
                val used = s.usage()
                val region = Reserve.size(reserve, secret = false)
                assertEquals(region, used.total)
                // Потолок — 3/4 области (RFC 7.5): почти весь потолок занят.
                assertTrue("резерв почти полон: ${used.occupied} из ${used.total}", used.occupied > region * 3 / 4 * 85 / 100)

                s.put("video", 4, big, stream(big, 22))
                assertEquals("рост — удвоение", reserve * 2, c.blocks)
                s.commit((0 until 5).map { Space.Change.Put("after-$it", 1, bytes(5_000 + it)) })
                s.put("prefs", 3, bytes(700))
            }
            Space.open(c, p)!!.use { s ->
                assertStream(s, "bulk", bulk, 11)
                assertStream(s, "video", big, 22)
                repeat(20) { assertArrayEquals(bytes(3_000 + it), s.get("note-$it")) }
                repeat(5) { assertArrayEquals(bytes(5_000 + it), s.get("after-$it")) }
                assertArrayEquals(bytes(700), s.get("prefs"))
            }
        }
    }

    @Test fun `запись больше удвоения растит контейнер несколько раз подряд`() {
        container(256).use { c ->
            val p = payload()
            Space.create(c, p).use { s ->
                s.diskRoom = { Long.MAX_VALUE }
                val big = 2_000L * RecordBlocks.DATA
                s.put("big", 4, big, stream(big, 5))
                assertTrue("вместил 4000 блоков: ${c.blocks}", c.blocks >= 4096)
                assertStream(s, "big", big, 5)
            }
        }
    }

    /** D-07: ручное удвоение — с тем же запасом, что и рост посреди записи; не помещается целиком — отказ до записи в файл. */
    @Test fun `ручное удвоение проверяет место на диске и без него не трогает файл`() {
        container(256).use { c ->
            val file = File(temp.root, "vault")
            Space.create(c, payload()).use { s ->
                val before = file.readBytes()
                assertThrows(Space.NoSpaceException::class.java) { s.grow() }
                // Сверх запаса на «диске» 255 блоков: удвоение (256) не помещается.
                s.diskRoom = { 255L * Container.BLOCK + Space.DISK_MARGIN }
                assertThrows(Space.NoSpaceException::class.java) { s.grow() }
                assertArrayEquals(before, file.readBytes())
                s.diskRoom = { 256L * Container.BLOCK + Space.DISK_MARGIN }
                s.grow()
                assertEquals(512, c.blocks)
            }
        }
    }

    @Test fun `рост не берёт с диска больше свободного за вычетом запаса, а без места — прежний отказ`() {
        container(256).use { c ->
            val p = payload()
            val file = File(temp.root, "vault")
            // На «диске» помещается ещё 300 блоков сверх запаса: одно удвоение (256), второму уже не хватит.
            val limit = file.length() + 300L * Container.BLOCK
            Space.create(c, p).use { s ->
                s.diskRoom = { limit - file.length() + Space.DISK_MARGIN }
                s.put("x", 1, bytes(50))
                assertThrows(Space.NoSpaceException::class.java) { s.put("big", 4, 400L * RecordBlocks.DATA, stream(400L * RecordBlocks.DATA, 9)) }
                assertEquals("удвоился один раз, на остаток меньше 1 МиБ не растём", 512, c.blocks)
                assertTrue("запас на диске не тронут", file.length() <= limit)
                assertArrayEquals(bytes(50), s.get("x"))
                s.put("y", 1, bytes(60))
            }
            Space.open(c, p)!!.use { s ->
                assertArrayEquals(bytes(50), s.get("x"))
                assertArrayEquals(bytes(60), s.get("y"))
                assertNull(s.entry("big"))
            }
        }
    }

    @Test fun `сбой до записи корня отменяет транзакцию, после — требует переоткрытия, а open доделывает очистку`() {
        val p = payload()
        val base = File(temp.root, "base")
        Container.create(base, 128, fast).use { c -> Space.create(c, p).use { it.put("x", 1, bytes(5000)) } }
        val original = base.readBytes()
        var event = 1
        while (true) {
            val file = File(temp.root, "fault").apply { writeBytes(original) }
            val channel = FaultChannel(FileChannel.open(file.toPath(), StandardOpenOption.READ, StandardOpenOption.WRITE), transient = true)
            val c = Container(channel, ByteArray(32), fast)
            val s = Space.open(c, p, 0)!!
            val old = s.entry("x")!!
            val roots = c.rootWrites
            channel.failAt = channel.events + event
            val success = try {
                s.put("x", 1, bytes(9000))
                true
            } catch (_: IOException) { false }
            if (!success && c.rootWrites > roots) {
                assertThrows("event $event", IllegalStateException::class.java) { s.entries() }
            } else if (!success) {
                // Отменённая версия стёрта, сеанс жив и читает прежнюю.
                assertFalse("event $event", anyBlockOf(c, p, "x", 3))
                assertArrayEquals("event $event", bytes(5000), s.get("x"))
            }
            s.close()
            c.close()
            Container.open(file, fast)!!.use { reopened ->
                Space.open(reopened, p)!!.use { found ->
                    val next = found.entry("x")!!.length == 9000L
                    assertArrayEquals("event $event", bytes(if (next) 9000 else 5000), found.get("x"))
                    // Прежняя версия после фиксации стёрта — в сеансе или при открытии.
                    if (next) old.blocks.forEach { assertFalse("event $event", readData(reopened, p, old, it)) }
                }
            }
            if (success) break
            event++
            assertTrue("зацикливание инъекции", event < 100)
        }
        assertTrue(event > 10)
    }

    @Test fun `полное пространство без пула открывается, хотя починке и сворачиванию нет места`() {
        container(64).use { c ->
            val p = payload()
            Space.create(c, p).use { s ->
                fun fits(change: () -> Unit) = try {
                    change()
                    true
                } catch (_: Space.NoSpaceException) { false }
                var n = 0
                while (fits { s.put("n$n", 1, bytes(100)) }) n++
                // Дельты без записей добивают занятость до предела удалений, 7/8: дальше не встанет и карта.
                var d = 0
                while (fits { s.del("missing-$d") }) d++
                assertTrue(index(c, p).reserve.isEmpty())
                c.randomizeBlock(root(c, p).deltas.first().blocks[0])
                c.randomizeBlock(s.entry("n0")!!.block(0, 1))
            }
            Space.open(c, p)!!.use { s ->
                assertEquals(0, s.openingScrub.repairedBlocks)
                assertTrue(s.openingScrub.lostRecords.isEmpty())
                assertArrayEquals(bytes(100), s.get("n0"))
                c.grow(c.blocks)
                s.put("after", 1, bytes(10))
            }
            Space.open(c, p)!!.use { s ->
                assertEquals(1, s.openingScrub.repairedBlocks)
                assertArrayEquals(bytes(100), s.get("n0"))
                assertArrayEquals(bytes(10), s.get("after"))
            }
        }
    }

    /** Место освобождает только удаление: под его карту полное пространство держит запас. */
    @Test fun `из полного пространства удаляется и большая запись`() {
        container(8192).use { c ->
            val p = payload()
            Space.create(c, p).use { s ->
                val big = 1_900L * RecordBlocks.DATA
                s.put("bulk", 4, big, stream(big, 11))
                var n = 0
                while (runCatching { s.put("n$n", 1, bytes(10)) }.onFailure { assertTrue("$it", it is Space.NoSpaceException) }.isSuccess) n++

                s.del("bulk")

                s.put("after", 1, bytes(100_000))
            }
            Space.open(c, p)!!.use { s ->
                assertNull(s.entry("bulk"))
                assertArrayEquals(bytes(10), s.get("n0"))
                assertArrayEquals(bytes(100_000), s.get("after"))
            }
        }
    }

    @Test fun `починке при открытии хватает места, если диск его даёт`() {
        container(256).use { c ->
            val p = payload()
            Space.create(c, p).use { s ->
                var n = 0
                try { while (true) s.put("n${n++}", 1, bytes(100)) } catch (_: Space.NoSpaceException) {}
                try { while (true) s.del("missing-${n++}") } catch (_: Space.NoSpaceException) {}
                c.randomizeBlock(s.entry("n0")!!.block(0, 1))
            }
            Space.open(c, p, diskRoom = { Long.MAX_VALUE })!!.use { s ->
                assertEquals(1, s.openingScrub.repairedBlocks)
                assertTrue(c.blocks > 256)
                assertArrayEquals(bytes(100), s.get("n0"))
            }
        }
    }

    @Test fun `open стирает только список последнего коммита, а не весь пул`() {
        container().use { c ->
            val p = payload()
            Space.create(c, p).use { s ->
                s.put("x", 1, bytes())
                s.put("x", 1, bytes(100))
                // Этот коммит ничего не стирает и расходует пул лишь частично.
                s.put("y", 1, bytes(10))
            }
            val pool = index(c, p).reserve.toList()
            assertTrue(pool.isNotEmpty())
            val saved = pool.associateWith { c.readBlock(it) }
            Space.open(c, p)!!.close()
            saved.forEach { (block, data) -> assertArrayEquals("блок $block", data, c.readBlock(block)) }
        }
    }

    @Test fun `длинный список очистки снимается пустой дельтой, и open его не повторяет`() {
        container(4096).use { c ->
            val p = payload()
            val old = Space.create(c, p).use { s ->
                s.put("big", 4, bytes(600_000))
                val entry = s.entry("big")!!
                s.del("big")
                entry
            }
            assertTrue(old.blocks.size > 256)
            old.blocks.forEach { assertFalse(readData(c, p, old, it)) }
            // Пул из 298 блоков меньше 10 % контейнера: список снимает пустая дельта, а не сжатие пула.
            val saved = old.blocks.associateWith { c.readBlock(it) }
            Space.open(c, p)!!.close()
            saved.forEach { (block, data) -> assertArrayEquals("блок $block", data, c.readBlock(block)) }
        }
    }

    @Test fun `записи карты длиннее предела идут через указатель и переживают открытие, сворачивание и порчу`() {
        val limit = Space.directLimit
        // С пределом в один блок косвенна любая запись карты при двух репликах.
        Space.directLimit = 1
        try {
            container(1024).use { c ->
                val p = payload()
                Space.create(c, p).use { s ->
                    repeat(30) { s.put("note-$it", 1, bytes(100 + it)) }
                    s.put("big", 1, bytes(20_000))
                    assertTrue(root(c, p).deltas.all { it.indirect > 0 })
                    // Корень перечисляет только блоки указателей, занятость считает и блоки за ними.
                    assertTrue(mapBlocks(c, p).size > root(c, p).blocks.size)
                    assertEquals(owned(c, p).size, s.usage().own)
                }
                Space.open(c, p)!!.use { s ->
                    assertArrayEquals(bytes(20_000), s.get("big"))
                    s.compact()
                    assertTrue(root(c, p).snapshot!!.indirect > 0)
                    assertEquals(owned(c, p).size, s.usage().own)
                    c.randomizeBlock(root(c, p).snapshot!!.blocks[0])
                }
                Space.open(c, p)!!.use { s ->
                    assertEquals(31, s.entries().size)
                    assertArrayEquals(bytes(129), s.get("note-29"))
                    // Сворачивание при открытии переписало снимок: все копии указателя снова целы.
                    val ref = root(c, p).snapshot!!
                    ref.blocks.forEachIndexed { i, block ->
                        assertTrue(RecordBlocks.read(c, p.kMap, RecordBlocks.idHash("index:${ref.blocks[0]}"), i / ref.replicas,
                            ref.blocks.size / ref.replicas, block, ByteArray(RecordBlocks.DATA)))
                    }
                    s.destroy()
                }
                // Стёрты и блоки за указателями: ключами пространства не открывается ни один блок.
                assertTrue((0 until c.blocks).none { block ->
                    VaultCrypto.open(p.kData, block.be(), c.readBlock(block)) != null ||
                        VaultCrypto.open(p.kMap, block.be(), c.readBlock(block)) != null
                })
            }
        } finally {
            Space.directLimit = limit
        }
    }

    @Test fun `чтение многоблочной записи не перечитывает корни и размер файла на каждом куске`() {
        val file = File(temp.root, "vault")
        Container.create(file, 256, fast).close()
        val channel = FaultChannel(FileChannel.open(file.toPath(), StandardOpenOption.READ, StandardOpenOption.WRITE))
        Container(channel, ByteArray(32), fast).use { c ->
            Space.create(c, payload()).use { s ->
                s.put("x", 1, bytes(100_000))
                val roots = channel.rootReads
                val sizes = channel.sizeCalls
                assertArrayEquals(bytes(100_000), s.get("x"))
                assertEquals(roots, channel.rootReads)
                assertEquals(sizes, channel.sizeCalls)
            }
        }
    }

    /**
     * RFC 6.8: B знает карту A. Сбой на любой записи или force посреди удаления A оставляет у A либо
     * новейший корень с целой картой — A открывается и удаляется снова, — либо ни одного читаемого корня,
     * и B его пропускает. Старое поколение не переживает новейшее: после снимка его карта уже стёрта.
     * D-07: ячейка стирается первой — пароль A открывает либо целое A, либо ничего.
     */
    @Test fun `сбой посреди удаления нижнего пространства не запирает верхнее`() {
        for (snapshotLast in listOf(false, true)) {
            val a = payload()
            val b = payload(1, listOf(LowerRef(0, 0, a.kMap)))
            val base = File(temp.root, "base-$snapshotLast")
            val kpw = ByteArray(32)
            val seq = Container.create(base, 512, fast).use { c ->
                Slots.deriveKey(c, "a-secret".toCharArray()).copyInto(kpw)
                Slots.write(c, a.slot, kpw, a)
                val seq = Space.create(c, a).use { s ->
                    repeat(8) { s.put("n$it", 1, bytes(300 + it)) }
                    s.put("big", 4, bytes(20_000))
                    if (snapshotLast) {
                        // Новейший корень — в поколении 0: и порядок «0, затем 1», и «новейшее первым» оставили
                        // бы читаемым старое поколение со стёртой картой.
                        if (s.sequence % 2 == 0L) s.put("pad", 1, bytes(10))
                        s.compact()
                        assertTrue(root(c, a).deltas.isEmpty() && s.sequence % 2 == 0L)
                    } else {
                        s.put("n0", 1, bytes(500))
                    }
                    s.sequence
                }
                Space.create(c, b).use { s -> repeat(5) { s.put("secret-$it", 1, bytes(200 + it)) } }
                seq
            }
            val original = base.readBytes()
            var event = 1
            while (true) {
                val file = File(temp.root, "fault").apply { writeBytes(original) }
                val channel = FaultChannel(FileChannel.open(file.toPath(), StandardOpenOption.READ, StandardOpenOption.WRITE))
                val c = Container(channel, ByteArray(32), fast)
                val s = Space.open(c, a, 0)!!
                channel.failAt = channel.events + event
                val success = try {
                    s.destroy()
                    true
                } catch (_: IOException) { false }
                c.close()
                Container.open(file, fast)!!.use { reopened ->
                    val left = roots(reopened, a)
                    val newest = left.any { it.seq == seq }
                    assertTrue("event $event", newest || left.isEmpty())
                    if (success) {
                        assertTrue(left.isEmpty())
                        assertNull(Slots.unlock(reopened, kpw))
                        assertTrue((0 until reopened.blocks).none { block ->
                            VaultCrypto.open(a.kData, block.be(), reopened.readBlock(block)) != null ||
                                VaultCrypto.open(a.kMap, block.be(), reopened.readBlock(block)) != null
                        })
                    }
                    // Без скраба: починка A писала бы в блоки, о которых A не знает, — и в блоки B.
                    assertEquals("event $event", newest, Space.open(reopened, a, 0)?.use { true } ?: false)
                    Slots.unlock(reopened, kpw)?.let { (_, found) ->
                        Space.open(reopened, found, 0)!!.use { s ->
                            assertEquals("event $event", seq, s.sequence)
                            assertArrayEquals("event $event", bytes(20_000), s.get("big"))
                            repeat(8) { assertNotNull("event $event", s.get("n$it")) }
                        }
                    }
                    Space.open(reopened, b)!!.use { secret ->
                        assertArrayEquals("event $event", bytes(204), secret.get("secret-4"))
                        // Карта A читается или её корня нет: коммиты B не отказывают.
                        secret.put("after", 1, bytes(10))
                    }
                }
                if (success) break
                event++
                assertTrue("зацикливание инъекции", event < 300)
            }
            assertTrue(event > 10)
        }
    }

    /**
     * RFC 6.8, D-06: нечитаемая карта обычного пространства секретному не мешает — в размеченном контейнере обычное
     * лежит только вне резерва. Секретное чинит, пишет и сворачивается без роста и не трогает ни одного блока обычного.
     */
    @Test fun `нечитаемая карта обычного не мешает секретному и не трогает его области`() {
        Container.create(File(temp.root, "vault"), 1024, fast).use { c ->
            val a = payload()
            val b = payload(1, listOf(LowerRef(0, 0, a.kMap)))
            Space.create(c, a).use { s -> repeat(3) { s.put("n$it", 1, bytes(100)) } }
            // Последний коммит B заменяет запись: открытию B есть что доочистить.
            Space.create(c, b).use { s ->
                s.put("x", 1, bytes())
                s.put("x", 1, bytes(500))
            }
            // Обе копии куска карты A затёрты; корень A цел.
            root(c, a).deltas.last().blocks.forEach { c.randomizeBlock(it) }
            assertNull(Space.open(c, a))
            // Одна копия карты B тоже испорчена: открытие B свернёт журнал.
            c.randomizeBlock(root(c, b).deltas.first().blocks[0])
            val ordinary = (0 until c.blocks).filter { !Reserve.isReserve(it) }.associateWith { c.readBlock(it) }
            Space.open(c, b)!!.use { s ->
                c.randomizeBlock(s.entry("x")!!.block(0, 1))
                assertArrayEquals(bytes(500), s.get("x"))
                s.put("y", 1, bytes(10))
                s.compact()
            }
            assertEquals(1024, c.blocks)
            ordinary.forEach { (block, bytes) -> assertArrayEquals("блок $block", bytes, c.readBlock(block)) }
            Space.open(c, b)!!.use { s ->
                assertEquals(setOf("x", "y"), s.entries().map { it.id }.toSet())
                assertArrayEquals(bytes(500), s.get("x"))
                assertEquals(0, s.openingScrub.repairedBlocks)
            }
        }
    }

    /**
     * D-06: нечитаемая карта нижнего секретного — в той же области, что и верхнее. Верхнее считает её занятой целиком,
     * кроме своих блоков, растёт и пишет дальше; ни один блок, при открытии бывший не его, не тронут.
     */
    @Test fun `нечитаемая карта нижнего секретного заставляет верхнее расти, а не писать в её область`() {
        Container.create(File(temp.root, "vault"), 1024, fast).use { c ->
            val a = payload()
            val b = payload(1, listOf(LowerRef(0, 0, a.kMap)))
            val top = payload(2, listOf(LowerRef(0, 0, a.kMap), LowerRef(0, 1, b.kMap)))
            Space.create(c, a).use { s -> s.put("a", 1, bytes(100)) }
            Space.create(c, b).use { s -> repeat(3) { s.put("b$it", 1, bytes(300)) } }
            // Прежняя версия x уходит в пул: им верхнее пользуется и дальше.
            Space.create(c, top).use { s ->
                s.put("x", 1, bytes(5000))
                s.put("x", 1, bytes(500))
            }
            root(c, b).deltas.last().blocks.forEach { c.randomizeBlock(it) }
            assertNull(Space.open(c, b))
            val own = owned(c, top)
            val foreign = (0 until c.blocks).filter { it !in own }.associateWith { c.readBlock(it) }
            Space.open(c, top)!!.use { s ->
                s.diskRoom = { Long.MAX_VALUE }
                s.put("y", 1, bytes(20_000))
                s.put("x", 1, bytes(700))
            }
            assertTrue(c.blocks > 1024)
            foreign.forEach { (block, bytes) -> assertArrayEquals("блок $block", bytes, c.readBlock(block)) }
            Space.open(c, top)!!.use { s ->
                assertArrayEquals(bytes(20_000), s.get("y"))
                assertArrayEquals(bytes(700), s.get("x"))
            }
            Space.open(c, a)!!.use { assertArrayEquals(bytes(100), it.get("a")) }
        }
    }

    @Test fun `сбой посреди куска не оставляет потоку чужие байты под прежним номером`() {
        val file = File(temp.root, "vault")
        Container.create(file, 256, fast).close()
        val channel = FaultChannel(FileChannel.open(file.toPath(), StandardOpenOption.READ, StandardOpenOption.WRITE))
        Container(channel, ByteArray(32), fast).use { c ->
            Space.create(c, payload()).use { s ->
                s.put("x", 1, bytes())
                s.openRead("x")!!.use { stream ->
                    assertEquals(0, stream.read())
                    // Первая копия куска 1 уже в буфере потока, когда чтение второй отказывает.
                    channel.failReadAt = Container.HEADER_BYTES + s.entry("x")!!.block(1, 1).toLong() * Container.BLOCK
                    stream.seek(RecordBlocks.DATA.toLong())
                    assertThrows(IOException::class.java) { stream.read() }
                    stream.seek(1)
                    val again = ByteArray(16)
                    assertEquals(16, stream.read(again))
                    assertArrayEquals(bytes().copyOfRange(1, 17), again)
                }
            }
        }
    }

    @Test fun `сбой починки не роняет чтение, сеанс жив и чинит следующим чтением`() {
        val file = File(temp.root, "vault")
        Container.create(file, 256, fast).close()
        val channel = FaultChannel(FileChannel.open(file.toPath(), StandardOpenOption.READ, StandardOpenOption.WRITE), transient = true)
        Container(channel, ByteArray(32), fast).use { c ->
            Space.create(c, payload()).use { s ->
                s.put("x", 1, bytes())
                val bad = s.entry("x")!!.block(0, 1)
                c.randomizeBlock(bad)
                channel.failAt = channel.events + 1
                assertArrayEquals(bytes(), s.get("x"))
                assertEquals(bad, s.entry("x")!!.block(0, 1))
                assertArrayEquals(bytes(), s.get("x"))
                assertNotEquals(bad, s.entry("x")!!.block(0, 1))
            }
        }
    }

    /** Два секретных пространства, созданные порознь, друг о друге не знают: чужая запись в нашем блоке — живая. */
    @Test fun `починка не трогает блок, который уже занял другой`() {
        container().use { c ->
            val p = payload()
            val foreign = VaultCrypto.random(Container.BLOCK)
            val (data, map) = Space.create(c, p).use { s ->
                s.put("x", 1, bytes())
                // Пул стёртых своих блоков: без него новые брались бы наугад и могли честно попасть в те самые два.
                s.put("z", 1, bytes(60_000))
                s.del("z")
                s.compact()
                s.entry("x")!!.block(0, 1) to root(c, p).snapshot!!.blocks[1]
            }
            listOf(data, map).forEach { c.writeBlock(it, foreign) }
            // Открытие чинит и карту, и запись; дальше — обычная работа со сменой карты.
            Space.open(c, p)!!.use { s ->
                assertEquals(1, s.openingScrub.repairedBlocks)
                assertNotEquals(data, s.entry("x")!!.block(0, 1))
                assertFalse(map in root(c, p).blocks)
                assertTrue(owned(c, p).none { it == data || it == map })
                repeat(3) { s.put("y$it", 1, bytes(100)) }
                s.compact()
            }
            listOf(data, map).forEach { assertArrayEquals(foreign, c.readBlock(it)) }
            Space.open(c, p)!!.use { assertArrayEquals(bytes(), it.get("x")) }
        }
    }

    /** То же для потерянной целиком: её заменяют целым содержимым из копии или удаляют, а блоки — под чужой записью. */
    @Test fun `замена и удаление потерянной записи не трогают блоков, которые уже занял другой`() {
        container().use { c ->
            val p = payload()
            val foreign = VaultCrypto.random(Container.BLOCK)
            Space.create(c, p).use { s ->
                s.put("x", 1, bytes())
                s.put("y", 1, bytes())
                // Пул стёртых своих блоков: без него новые брались бы наугад и могли честно попасть в те самые.
                s.put("z", 1, bytes(60_000))
                s.del("z")
                val taken = listOf("x", "y").flatMap { id -> List(2) { s.entry(id)!!.block(1, it) } }
                taken.forEach { c.writeBlock(it, foreign) }
                assertEquals(setOf("x", "y"), s.scrub().lostRecords)
                s.put("x", 1, bytes(20))
                s.del("y")
                repeat(3) { s.put("w$it", 1, bytes(100)) }
                s.compact()
                assertTrue(owned(c, p).none { it in taken })
                taken.forEach { assertArrayEquals(foreign, c.readBlock(it)) }
                assertArrayEquals(bytes(20), s.get("x"))
            }
        }
    }

    /** То же при удалении всего пространства: и запись, и копия карты, на чьё место лёг неизвестный сосед. */
    @Test fun `устаревший сеанс не стирает пространство, занявшее его место`() {
        container().use { c ->
            val old = Space.create(c, payload())
            old.put("x", 1, bytes(100))
            val p = payload()
            Space.create(c, p).use { it.put("y", 1, bytes(200)) }
            assertThrows(IOException::class.java) { old.destroy() }
            Space.open(c, p)!!.use { assertArrayEquals(bytes(200), it.get("y")) }
        }
    }

    /** Неизвестное пространство, чья область досталась новому, кончается сразу, на каком бы поколении ни стоял его корень. */
    @Test fun `в области корня остаётся только новое пространство`() {
        container().use { c ->
            for (commits in 0..3) {
                val unknown = payload()
                Space.create(c, unknown).use { s -> repeat(commits) { s.put("x$it", 1, bytes()) } }
                val own = payload()
                Space.create(c, own).close()
                assertNull("коммитов $commits", Space.open(c, unknown))
                Space.open(c, own)!!.use { assertTrue(it.entries().isEmpty()) }
            }
        }
    }

    @Test fun `удаление пространства не трогает блоков, которые уже занял другой`() {
        container().use { c ->
            val p = payload()
            val foreign = VaultCrypto.random(Container.BLOCK)
            val (record, own) = Space.create(c, p).use { s ->
                s.put("x", 1, bytes())
                s.put("y", 1, bytes())
                List(2) { s.entry("x")!!.block(1, it) } to List(2) { s.entry("y")!!.block(1, it) }
            }
            val map = mapBlocks(c, p).first()
            (record + map).forEach { c.writeBlock(it, foreign) }
            val before = own.map { c.readBlock(it) }
            Space.open(c, p)!!.use { s ->
                assertEquals(setOf("x"), s.openingScrub.lostRecords)
                s.destroy()
            }
            (record + map).forEach { assertArrayEquals(foreign, c.readBlock(it)) }
            // Своё, целое, стёрто как прежде.
            own.forEachIndexed { i, block -> assertFalse(before[i].contentEquals(c.readBlock(block))) }
        }
    }

    @Test fun `запись из потока, который читает другая запись, — отказ, а не потеря`() {
        container(1024).use { c ->
            val p = payload()
            val q = payload(1)
            Space.create(c, q).use { other ->
                Space.create(c, p).use { s ->
                    s.put("x", 1, bytes(50))
                    // И в своё пространство, и в соседнее: блоков идущей транзакции не видит ни то, ни другое.
                    listOf<(ByteArray) -> Unit>({ s.put("inner", 1, it) }, { other.put("inner", 1, it) }, { s.compact() }, { s.destroy() }).forEach { nested ->
                        val source = object : InputStream() {
                            override fun read(): Int { nested(bytes(10)); return 1 }
                        }
                        assertThrows(IllegalStateException::class.java) { s.put("outer", 1, 10, source) }
                        assertNull(s.entry("outer"))
                    }
                    assertNull(s.entry("inner"))
                    s.put("after", 1, bytes(60))
                    other.put("after", 1, bytes(70))
                }
                assertNull(other.entry("inner"))
            }
            Space.open(c, p)!!.use {
                assertArrayEquals(bytes(50), it.get("x"))
                assertArrayEquals(bytes(60), it.get("after"))
            }
        }
    }

    @Test fun `копия записи с повреждённой репликой цела, а починка ждёт следующего чтения`() {
        container(1024).use { c ->
            val p = payload()
            Space.create(c, p).use { s ->
                s.put("x", 1, bytes())
                // Пул не пуст: обе транзакции брали бы из него одни и те же блоки.
                s.put("old", 1, bytes(20_000))
                s.del("old")
                val bad = s.entry("x")!!.block(1, 0)
                c.randomizeBlock(bad)
                s.put("copy", 1, bytes().size.toLong(), s.openRead("x")!!)
                assertEquals(bad, s.entry("x")!!.block(1, 0))
                assertArrayEquals(bytes(), s.get("x"))
                assertNotEquals(bad, s.entry("x")!!.block(1, 0))
            }
            Space.open(c, p)!!.use { s ->
                assertEquals(setOf("x", "copy"), s.entries().map { it.id }.toSet())
                assertArrayEquals(bytes(), s.get("copy"))
                assertEquals(0, s.openingScrub.repairedBlocks)
            }
        }
    }

    @Test fun `стёртое нижнее пространство больше не числится`() {
        container().use { c ->
            val p = payload()
            val ref = LowerRef(0, 0, p.kMap.copyOf())
            Space.create(c, p).use { s ->
                s.put("x", 1, bytes())
                assertTrue(Space.exists(c, ref))
                s.destroy()
            }
            assertFalse(Space.exists(c, ref))
        }
    }

    @Test fun `новое пространство поверх единственного живого заводится сколько угодно раз`() {
        container().use { c ->
            var top = payload()
            Space.create(c, top).close()
            repeat(Container.SLOTS + 2) { n ->
                val below = LowerRef(top.slot, top.rootArea, top.kMap.copyOf())
                val next = SlotPayload(
                    slot = (n + 1) % 2, SlotPayload.levelAbove(listOf(top)), (n + 1) % 2, 2, 0,
                    VaultCrypto.random(16), VaultCrypto.random(32), VaultCrypto.random(32), listOf(below),
                )
                Space.create(c, next).close()
                assertEquals(next.level, SlotPayload.decode(next.encode())!!.level)
                Space.open(c, top)!!.destroy()
                top = next
            }
            assertEquals(Container.SLOTS - 1, top.level)
        }
    }

    @Test fun `скраб при открытии начинает со случайного куска и обходит круг не больше раза`() {
        container().use { c ->
            val p = payload()
            Space.create(c, p).use { s -> repeat(20) { s.put("n${it + 10}", 1, bytes(100)) } }
            val total = 20L * p.replicas * Container.BLOCK
            // Бюджета хватает на весь круг: каждый кусок проверен ровно раз, откуда бы ни начали.
            repeat(5) { Space.open(c, p)!!.use { assertEquals(Space.ScrubResult(total, 0, emptySet(), true), it.openingScrub) } }
            // Порча в последней записи, бюджет — на половину кусков: прежний скраб с первой записи до неё не доходил.
            c.randomizeBlock(Space.open(c, p, 0)!!.use { it.entry("n29")!! }.block(0, 1))
            var opens = 1
            while (Space.open(c, p, total / 2)!!.use { it.openingScrub.repairedBlocks } == 0) assertTrue(++opens < 100)
        }
    }

    /**
     * RFC 11.1 п. 1–2 и 4 на уровне сеанса: два пароля — два набора данных; ключи A не открывают ни одного
     * блока B; то, что видно с паролем A (записи, их длины, занятые блоки), не зависит от того, есть ли B.
     */
    @Test fun `вид с паролем A не зависит от существования B, а ключи A не открывают B`() {
        fun fill(s: Space) = repeat(50) { s.put("note-$it", 1, bytes(200 + it * 7)) }
        fun viewOf(c: Container, p: SlotPayload): List<Any> = Space.open(c, p)!!.use { s ->
            s.entries().sortedBy { it.id }.map { listOf(it.id, it.type, it.length, it.chunks, it.replicas) } +
                listOf(s.sequence, s.usage().own, s.usage().occupied)
        }
        val a = payload()
        val b = payload(1, listOf(LowerRef(0, 0, a.kMap)))
        val alone = container(4096).use { c ->
            Space.create(c, a).use { fill(it) }
            viewOf(c, a)
        }
        File(temp.root, "vault").delete()
        container(4096).use { c ->
            Space.create(c, a).use { fill(it) }
            Space.create(c, b).use { s -> repeat(50) { s.put("secret-$it", 1, bytes(300)) } }
            assertEquals(alone, viewOf(c, a))
            // Все блоки контейнера ключами A: открывается ровно столько, сколько у A своих блоков с данными и картой.
            val ownA = owned(c, a).size
            val opened = (0 until c.blocks).count { block ->
                VaultCrypto.open(a.kData, block.be(), c.readBlock(block)) != null ||
                    VaultCrypto.open(a.kMap, block.be(), c.readBlock(block)) != null
            }
            assertEquals(ownA, opened)
            Space.open(c, b)!!.use { s ->
                assertEquals(50, s.entries().count { it.id.startsWith("secret-") })
                assertArrayEquals(bytes(300), s.get("secret-7"))
            }
        }
    }

    /**
     * RFC 11.1 п. 12: автосохранение A меняет не больше 2 + 2r блоков и только целиком; изменённые блоки —
     * либо прежние блоки A, либо новые блоки A (о блоках B сеанс A не знает — RFC 7.3). Автосохранение B,
     * которое карту A знает, блоков A не трогает.
     */
    @Test fun `автосохранение меняет мало блоков, целиком и только свои`() {
        container(2048).use { c ->
            val a = payload()
            val b = payload(1, listOf(LowerRef(0, 0, a.kMap)))
            Space.create(c, a).use { s -> repeat(10) { s.put("note-$it", 1, bytes(400)) } }
            val ownedA = owned(c, a)
            Space.create(c, b).use { s ->
                repeat(10) { s.put("secret-$it", 1, bytes(500)) }
                val before = (0 until c.blocks).associateWith { c.readBlock(it) }
                val ownedBefore = owned(c, b)
                s.put("secret-3", 1, bytes(550))
                val ownedAfter = owned(c, b)
                val changed = (0 until c.blocks).filter { !before.getValue(it).contentEquals(c.readBlock(it)) }
                assertTrue("изменено ${changed.size}", changed.size <= 2 + 2 * b.replicas)
                changed.forEach { block ->
                    assertTrue("блок $block не свой", block in ownedBefore || block in ownedAfter)
                    assertFalse("блок $block из нижнего пространства", block in ownedA)
                    val differing = before.getValue(block).zip(c.readBlock(block)).count { (x, y) -> x != y }
                    assertTrue("блок $block изменён частично: $differing", differing > Container.BLOCK * 9 / 10)
                }
            }
        }
    }

    private fun readData(c: Container, p: SlotPayload, entry: Entry, block: Int): Boolean =
        RecordBlocks.read(c, p.kData, RecordBlocks.idHash(entry.id), entry.blocks.indexOf(block) / entry.replicas,
            entry.chunks, block, ByteArray(RecordBlocks.DATA))

    /** Открывается ли хоть один блок контейнера как кусок записи [id] из [chunks] кусков. */
    private fun anyBlockOf(c: Container, p: SlotPayload, id: String, chunks: Int): Boolean {
        val into = ByteArray(RecordBlocks.DATA)
        return (0 until c.blocks).any { block ->
            (0 until chunks).any { RecordBlocks.read(c, p.kData, RecordBlocks.idHash(id), it, chunks, block, into) }
        }
    }

    /** Читаемые корни пространства в обоих поколениях. */
    private fun roots(c: Container, p: SlotPayload): List<Root> = (0..1).mapNotNull { gen ->
        VaultCrypto.open(p.kMap, "root".toByteArray() + p.rootArea.toByte() + gen.toByte(), c.readRoot(p.rootArea, gen))?.let { Root.decode(it) }
    }

    private fun root(c: Container, p: SlotPayload): Root = roots(c, p).maxBy { it.seq }

    /** Запись карты целиком: каждый кусок — из первой открывшейся копии. */
    private fun readRecord(c: Container, p: SlotPayload, blocks: IntArray, replicas: Int, length: Int): ByteArray {
        val bytes = ByteArray(length)
        val buffer = ByteArray(RecordBlocks.DATA)
        val chunks = blocks.size / replicas
        repeat(chunks) { chunk ->
            assertTrue((0 until replicas).any {
                RecordBlocks.read(c, p.kMap, RecordBlocks.idHash("index:${blocks[0]}"), chunk, chunks, blocks[chunk * replicas + it], buffer)
            })
            buffer.copyInto(bytes, chunk * RecordBlocks.DATA, 0, minOf(buffer.size, length - chunk * RecordBlocks.DATA))
        }
        return bytes
    }

    /** Блоки самой записи карты: у косвенного указателя они в записи-указателе. */
    private fun recordBlocks(c: Container, p: SlotPayload, ref: Ref): IntArray =
        if (ref.indirect == 0) ref.blocks
        else ByteBuffer.wrap(readRecord(c, p, ref.blocks, ref.replicas, ref.indirect * 4)).let { list -> IntArray(ref.indirect) { list.int } }

    /** Все блоки карты: перечисленные в корне и те, что за записями-указателями. */
    private fun mapBlocks(c: Container, p: SlotPayload): List<Int> = root(c, p).let { root ->
        (listOfNotNull(root.snapshot) + root.deltas).flatMap { ref ->
            ref.blocks.asList() + (if (ref.indirect == 0) emptyList() else recordBlocks(c, p, ref).asList())
        }
    }

    private fun index(c: Container, p: SlotPayload): SpaceIndex {
        val root = root(c, p)
        val index = SpaceIndex()
        (listOfNotNull(root.snapshot) + root.deltas).forEachIndexed { position, ref ->
            val bytes = readRecord(c, p, recordBlocks(c, p, ref), ref.replicas, ref.length)
            if (position == 0 && root.snapshot != null) assertNotNull(index.loadSnapshot(bytes))
            else SpaceIndex.decodeDelta(bytes)!!.forEach { index.apply(it) }
        }
        mapBlocks(c, p).forEach { index.reserve.remove(it) }
        return index
    }

    private fun owned(c: Container, p: SlotPayload): Set<Int> = index(c, p).owned().stream().boxed().toList().toSet() + mapBlocks(c, p)
}
