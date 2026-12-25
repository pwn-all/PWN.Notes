// SPDX-License-Identifier: Apache-2.0
package com.pwnall.note.vault

import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.BitSet

/**
 * Транзакции над одним пространством (RFC 6.4–6.5, 7.3–7.4). Все сеансы одного файла должны
 * использовать один Container: его монитор защищает выделение блоков и смену корня, а пока его
 * счётчик записей корней не изменился, сеанс не перечитывает свой корень на каждом чтении.
 * Ключи копируются и стираются при close; контейнер и переданные потоки принадлежат вызывающему.
 * Ошибка до записи корня отменяет транзакцию: написанные ею блоки снова случайны, сеанс работает
 * дальше. Ошибка с начала записи корня, включая очистку после фиксации, требует открыть сеанс
 * заново: исход коммита или очистки неизвестен, а open доделает очистку. Нечитаемая карта нижнего
 * пространства сеанс не запирает: вся область нижнего считается занятой ([lowerOwned]).
 */
class Space private constructor(
    private val container: Container,
    payload: SlotPayload,
    private var root: Root,
    private var index: SpaceIndex,
    /** Все блоки карты текущего корня: перечисленные в нём и те, что за записями-указателями. */
    private var mapBlocks: Set<Int>,
    /** Копии карты, не прочитавшиеся при открытии: возможно, их уже занял другой, поэтому не стираем и себе не берём. */
    private val lostMap: Set<Int> = emptySet(),
) : Closeable {
    private val area = payload.rootArea
    private val slot = payload.slot
    private val replicas = payload.replicas
    private val secret = payload.level > 0
    private val kData = payload.kData.copyOf()
    private val kMap = payload.kMap.copyOf()
    private val lower = payload.lower.map { LowerRef(it.slot, it.rootArea, it.kMap.copyOf()) }
    private var closed = false
    private var failed = false
    private var scrubAfter: Pair<String, Int>? = null
    private val streams = mutableSetOf<RecordStream>()

    /**
     * Блоки записей, где в этом сеансе лежала не наша копия: порча или уже запись пространства, о котором мы не
     * знаем. Ни починка, ни замена, ни удаление записи или всего пространства их не стирает.
     * shortcut: непрочитанное не проверяется — читать каждый освобождаемый блок стоило бы десятков секунд на
     * вложение в 100 МБ.
     */
    private val lostData = mutableSetOf<Int>()

    /** Длина списка очистки последней записи карты: длинный снимается пустой дельтой. */
    private var pendingScrub = 0

    /** Счётчик записей корней при последней сверке: пока он прежний, корень наш. */
    private var verified = container.rootWrites

    /** Размер при открытии: дописанное позже нижнее с нечитаемой картой занять не могло — его не открыть. */
    private val openedBlocks = container.blocks

    /**
     * Место на диске под рост: получает, сколько байт нужно, освобождает что может (кэши других
     * приложений) и отвечает, сколько можно занять. Задано — запись, упёршаяся в потолок 3/4, растит
     * контейнер сама ([grow]) и идёт дальше: человек не должен застрять, пока у телефона есть место.
     * Не задано — [NoSpaceException], как прежде.
     */
    var diskRoom: ((wanted: Long) -> Long)? = null

    sealed class Change {
        /** Поток читается ровно на length байт, одним буфером блока; закрывает его вызывающий. */
        class Put(val id: String, val type: Int, val length: Long, val source: InputStream) : Change() {
            constructor(id: String, type: Int, bytes: ByteArray) : this(id, type, bytes.size.toLong(), ByteArrayInputStream(bytes))
        }
        class Del(val id: String) : Change()
    }

    class NoSpaceException : IOException("нужен больший резерв хранилища")
    class LostRecordException(val recordId: String) : IOException("все копии блока записи повреждены: $recordId")
    class StaleStreamException : IOException("запись изменилась во время чтения")
    data class ScrubResult(val checkedBytes: Long, val repairedBlocks: Int, val lostRecords: Set<String>, val complete: Boolean)

    val sequence: Long get() = synchronized(container) { usable(); root.seq }
    val writes: Long get() = synchronized(container) { usable(); root.writes }

    fun entries(): List<Entry> = synchronized(container) { usable(); index.entries.values.map { it.detached() } }
    fun entry(id: String): Entry? = synchronized(container) { usable(); index.entries[id]?.detached() }

    fun put(id: String, type: Int, bytes: ByteArray) = commit(listOf(Change.Put(id, type, bytes)))
    fun put(id: String, type: Int, length: Long, source: InputStream) = commit(listOf(Change.Put(id, type, length, source)))
    fun del(id: String) = commit(listOf(Change.Del(id)))

    /** Несколько изменений становятся видимыми одним корнем. Один id встречается не более раза. */
    fun commit(changes: List<Change>) = synchronized(container) {
        usable()
        if (changes.isEmpty()) return@synchronized
        val ids = changes.map { if (it is Change.Put) it.id else (it as Change.Del).id }
        require(ids.toSet().size == ids.size) { "повтор записи в транзакции" }
        changes.filterIsInstance<Change.Put>().forEach {
            require(it.type in 0..127 && it.length in 0..MAX_RECORD_BYTES)
            require(it.id.toByteArray(Charsets.UTF_8).size <= 20_000) { "слишком длинный id" }
        }
        transaction(freeing = changes.all { it is Change.Del }) { tx ->
            changes.forEach { change ->
                when (change) {
                    is Change.Del -> tx.next.apply(Op.Del(change.id)).also { tx.ops += Op.Del(change.id) }
                    is Change.Put -> {
                        val version = Math.addExact(root.seq, 1)
                        val blocks = tx.write(kData, RecordBlocks.idHash(change.id), change.length, change.source)
                        val op = Op.Put(Entry(change.id, change.type, change.length, version, replicas, blocks))
                        tx.next.apply(op)
                        tx.ops += op
                    }
                }
            }
        }
    }

    /** Для небольших записей; вложения читаются через openRead без сборки в RAM. */
    fun get(id: String): ByteArray? = synchronized(container) {
        usable()
        val entry = index.entries[id] ?: return@synchronized null
        require(entry.length <= Int.MAX_VALUE) { "используйте openRead" }
        openRead(id)!!.use { it.readBytes() }
    }

    /**
     * Что ещё читается в повреждённой записи: на месте потерянных блоков — нули. Искать в ней чужие имена, а не
     * показывать её; null — записи нет.
     */
    fun remains(id: String): ByteArray? = synchronized(container) {
        usable()
        val entry = index.entries[id] ?: return@synchronized null
        require(entry.length <= Int.MAX_VALUE) { "используйте openRead" }
        val whole = ByteArray(entry.length.toInt())
        val chunk = ByteArray(RecordBlocks.DATA)
        for (at in 0 until entry.chunks) {
            try {
                // Починка предыдущего куска меняет запись: по прежней копия второго осталась бы непочиненной.
                readChunk(index.entries.getValue(id), at, chunk)
            } catch (_: LostRecordException) {
                continue
            }
            val start = at * RecordBlocks.DATA
            chunk.copyInto(whole, start, 0, minOf(RecordBlocks.DATA, whole.size - start))
        }
        chunk.wipe()
        whole
    }

    /** Поток откажет при замене/удалении записи. После закрытия пространства он тоже закрыт. */
    fun openRead(id: String): RecordStream? = synchronized(container) {
        usable()
        index.entries[id]?.let { RecordStream(it.id, it.version, it.length).also { stream -> streams += stream } }
    }

    /** Занятость, известная этому сеансу: свои блоки, все известные (свои и нижних) и размер контейнера. */
    data class Usage(val own: Int, val occupied: Int, val total: Int)

    /** В размеченном контейнере — по своей области ([Reserve]): чужая ему недоступна, и считать её незачем. */
    fun usage(): Usage = synchronized(container) {
        usable()
        val own = index.owned().also { bits -> mapBlocks.forEach { bits.set(it) } }
        val all = lowerOwned().also { it.or(own) }
        Usage(own.cardinality(), countMine(all), regionSize())
    }

    /** Блок в области этого пространства: в резерве у секретного, вне его у обычного; без разметки — любой. */
    private fun mine(block: Int): Boolean = !container.partitioned || Reserve.isReserve(block) == secret

    private fun regionSize(): Int = if (container.partitioned) Reserve.size(container.blocks, secret) else container.blocks

    private fun countMine(bits: BitSet): Int {
        if (!container.partitioned) return bits.cardinality()
        var count = 0
        var at = bits.nextSetBit(0)
        while (at >= 0) {
            if (mine(at)) count++
            at = bits.nextSetBit(at + 1)
        }
        return count
    }

    /** Случайный блок своей области; занят он или нет, решает вызывающий. Область не пуста — это проверил потолок 3/4. */
    private fun randomMine(): Int {
        if (!container.partitioned) return RANDOM.nextInt(container.blocks)
        if (secret) {
            val count = Reserve.size(container.blocks, secret = true)
            check(count > 0) { "резерв пуст" }
            return RANDOM.nextInt(count) * Reserve.EVERY + Reserve.EVERY - 1
        }
        var candidate: Int
        do { candidate = RANDOM.nextInt(container.blocks) } while (Reserve.isReserve(candidate))
        return candidate
    }

    /** Снимок вместо журнала; старые блоки карты очищаются только после фиксации нового корня. */
    fun compact() = synchronized(container) { usable(); transaction(compact = true) {} }

    /** Продолжается по кругу; бюджет считает все проверяемые физические реплики, включая исправные. */
    fun scrub(maxBytes: Long = OPEN_SCRUB_BYTES): ScrubResult = synchronized(container) {
        usable()
        require(maxBytes >= 0)
        var checked = 0L
        var repaired = 0
        val lost = linkedSetOf<String>()
        val buffer = ByteArray(RecordBlocks.DATA)
        try {
            for (id in index.entries.keys.sorted()) {
                val initial = index.entries.getValue(id)
                for (chunk in 0 until initial.chunks) {
                    val after = scrubAfter
                    if (after != null && (id < after.first || (id == after.first && chunk <= after.second))) continue
                    val cost = initial.replicas.toLong() * Container.BLOCK
                    if (cost > maxBytes - checked) return@synchronized ScrubResult(checked, repaired, lost, false)
                    try {
                        repaired += readChunk(index.entries.getValue(id), chunk, buffer)
                    } catch (_: LostRecordException) {
                        lost += id
                    }
                    checked += cost
                    scrubAfter = id to chunk
                }
            }
            scrubAfter = null
            ScrubResult(checked, repaired, lost, true)
        } finally {
            buffer.wipe()
        }
    }

    /**
     * Скраб при открытии. Курсор между открытиями не хранится: начинаем со случайного куска,
     * равновероятного среди всех, и обходим круг не дальше начала. Так бюджет за много открытий доходит
     * и до хвостов больших вложений, а не проверяет всякий раз одни и те же первые записи.
     */
    private fun openScrub(maxBytes: Long): ScrubResult {
        val entries = index.entries.values.sortedBy { it.id }
        if (entries.isEmpty()) return scrub(maxBytes)
        var at = RANDOM.nextInt(entries.sumOf { it.chunks })
        for (entry in entries) {
            if (at < entry.chunks) {
                scrubAfter = entry.id to at - 1
                break
            }
            at -= entry.chunks
        }
        val first = scrub(maxBytes)
        if (!first.complete) return first
        // Дошли до конца: остаток бюджета — от начала до точки старта.
        val total = entries.sumOf { it.chunks.toLong() * it.replicas * Container.BLOCK }
        val second = scrub(minOf(maxBytes, total) - first.checkedBytes)
        val checked = first.checkedBytes + second.checkedBytes
        return ScrubResult(checked, first.repairedBlocks + second.repairedBlocks, first.lostRecords + second.lostRecords, checked == total)
    }

    /** Записи, чей кусок этот сеанс уже не смог прочесть ни из одной копии: [knownLost]. */
    private val lostIds = hashSetOf<String>()

    /** Потеря записи [id] уже замечена — скрабом или чтением. Замену, положенную позже, видит только новое чтение. */
    fun knownLost(id: String): Boolean = synchronized(container) { id in lostIds }

    /** Итог ограниченного скраба при open; потери остаются записями и сообщаются вызывающему. */
    var openingScrub: ScrubResult = ScrubResult(0, 0, emptySet(), true)
        private set

    /**
     * Пространство стирается: ячейка, свои блоки и оба поколения корня — случайные байты. Точка невозврата —
     * ячейка, и она первая: оборванное до неё удаление оставляет пространство целым, его удаляют снова; после —
     * пароль не открывает ничего. Ячейка без корня, которую ни открыть, ни удалить, так не возникает.
     * Эту карту знают более секретные пространства (RFC 6.8): пока цел новейший корень, должна быть цела
     * и его карта, а без читаемого корня они пространство пропускают. Поэтому дальше порядок такой: данные,
     * старое поколение корня (его карту снимок мог уже стереть), новейшее, карта — с force после каждого
     * шага. Сеанс закрывается и тогда, когда стереть не удалось: ключи в памяти не остаются.
     * shortcut: уборка, оборванная после ячейки, оставляет блоки, которые более секретные считают занятыми,
     * пока цел корень, — место, а не данные; дочистить некому: удалённое не открыть, а живым оно для них неотличимо.
     */
    fun destroy() = synchronized(container) {
        check(!container.busy) { NESTED }
        try {
            usable()
            // Второй сеанс того же файла: область могла давно достаться другому пространству.
            current()
            // Свой блок, который заняло другое пространство, теперь его: такой не трогаем.
            val foreign = foreign()
            val data = index.owned().also { it.andNot(foreign) }.stream().toArray().asList()
            val map = mapBlocks.filter { !foreign[it] }
            Slots.erase(container, slot)
            container.randomizeBlocks(data)
            container.force()
            val newest = generation(root)
            for (gen in listOf(1 - newest, newest)) {
                container.writeRoot(area, gen, VaultCrypto.random(Container.ROOT_BYTES))
                container.force()
            }
            container.randomizeBlocks(map)
            container.force()
        } finally {
            close()
        }
    }

    override fun close() = synchronized(container) {
        if (!closed) {
            streams.toList().forEach { it.close() }
            kData.wipe()
            kMap.wipe()
            lower.forEach { it.kMap.wipe() }
            index.entries.clear()
            index.reserve.clear()
            mapBlocks = emptySet()
            closed = true
        }
    }

    private fun usable() {
        check(!closed) { "пространство закрыто" }
        check(!failed) { "после ошибки записи откройте пространство заново" }
    }

    /** Корни пишет только общий Container: если он не писал их с нашей сверки, перечитывать нечего. */
    private fun current() {
        val rootWrites = container.rootWrites
        if (rootWrites == verified) return
        if (readRoots(container, area, kMap).maxOfOrNull { it.seq } != root.seq) {
            throw IOException("пространство изменено другим сеансом; откройте его заново")
        }
        verified = rootWrites
    }

    /** Чужое: блоки нижних и те, что могли достаться неизвестному пространству. Не стираем и в пул не берём. */
    private fun foreign(): BitSet = lowerOwned().also { bits -> (lostMap + lostData).forEach { bits.set(it) } }

    private fun lowerOwned(): BitSet = BitSet().also { occupied ->
        lower.forEach { ref ->
            val roots = readRoots(container, ref.rootArea, ref.kMap)
            if (roots.isEmpty()) return@forEach
            val loaded = load(container, roots, ref.kMap)
            if (loaded == null) {
                occupied.or(lowerRegion(roots.first()))
            } else {
                occupied.or(loaded.index.owned())
                loaded.map.forEach { occupied.set(it) }
            }
        }
    }

    /**
     * Корень нижнего читается, а карта — нет: это не удаление (RFC 6.8), и чьи блоки свободны, не узнать. Занятой
     * считаем всю его область, какой она была при открытии, кроме своих блоков. В размеченном контейнере область
     * видна по блокам его корня ([Reserve]): нечитаемая карта обычного секретному не мешает вовсе, а нижнего
     * секретного — заставляет расти. Метки на диске нет: это знает только держатель его `K_map`.
     * shortcut: «при открытии» — значит, каждый сеанс считает занятым и дописанное прошлым и растёт снова (RFC 6.8);
     * прежний размер негде помнить без новой операции в карте. Надоест — вместе со следующей версией формата.
     * shortcut: свои блоки (пул, прежние версии) остаются своими — нижний мог занять блок пула после нашего
     * последнего коммита и до порчи своей карты; его данные без карты и так не прочесть.
     */
    private fun lowerRegion(root: Root): BitSet {
        val reserve = root.blocks.map { Reserve.isReserve(it) }.toSet().singleOrNull()?.takeIf { container.partitioned }
        val own = index.owned().also { bits -> mapBlocks.forEach { bits.set(it) } }
        return BitSet().also { bits ->
            for (block in 0 until openedBlocks) {
                if ((reserve == null || Reserve.isReserve(block) == reserve) && !own[block]) bits.set(block)
            }
        }
    }

    private fun transaction(compact: Boolean = false, freeing: Boolean = false, body: (Transaction) -> Unit) {
        current()
        guarded(freeing) { tx ->
            body(tx)
            tx.publish(compact)
        }
        trimReserve()
    }

    /**
     * Правило отказа для любой транзакции. До записи корня прежний коммит цел и на диске, и в памяти:
     * блоки, куда писала транзакция, снова случайны, сеанс живёт. С начала записи корня исход коммита
     * или очистки неизвестен: сеанс сломан до повторного открытия, а open повторит очистку.
     * Вторая транзакция внутри первой ([Container.busy]) — отказ обеим, а не пропавшая запись.
     */
    private fun guarded(freeing: Boolean = false, body: (Transaction) -> Unit) {
        check(!container.busy) { NESTED }
        container.busy = true
        try {
            val tx = Transaction(freeing)
            try {
                body(tx)
            } catch (e: Throwable) {
                if (tx.committing) {
                    failed = true
                } else {
                    try {
                        tx.discard()
                    } catch (d: Throwable) {
                        failed = true
                        e.addSuppressed(d)
                    }
                }
                throw e
            }
        } finally {
            container.busy = false
        }
    }

    /**
     * Сначала чистим и force, затем убираем лишний пул из карты. При крахе очистка повторяется.
     * Длинный список очистки последней записи снимает пустая дельта: иначе open повторял бы его всякий раз.
     * Это уборка после зафиксированного коммита: без места её повторят следующий коммит или open, а сам
     * коммит из-за неё не отказывает.
     */
    private fun trimReserve() {
        try {
            val limit = maxOf(index.liveBlocks().toLong() * 2, container.blocks / 10L)
            while (index.reserve.size > limit) {
                guarded { tx ->
                    val excess = index.reserve.drop(limit.toInt()).toIntArray()
                    tx.next.apply(Op.Release(excess))
                    tx.ops += Op.Release(excess)
                    tx.publish(false)
                }
            }
            if (pendingScrub > SETTLE_BLOCKS) guarded { it.publish(false) }
        } catch (e: IOException) {
            if (failed || e !is NoSpaceException) throw e
        }
    }

    /**
     * Доделываем secure delete, если процесс умер после фиксации, но до очистки: недочищенными могут
     * быть только блоки из списка последней записи карты. Живые и нижние блоки не трогаем — список
     * лишь страховка.
     *
     * shortcut: смерть процесса посреди транзакции, до записи корня, оставляет шифротекст несостоявшейся
     * записи в блоках пула, которые она заняла, пока их не выдадут снова (пул — FIFO), и в неизвестных
     * блоках, как и прежде; исключение внутри процесса стирает его сразу (discard).
     */
    private fun finishScrub(blocks: IntArray) {
        if (blocks.isEmpty()) return
        val skip = lowerOwned()
        index.entries.values.forEach { entry -> entry.blocks.forEach { skip.set(it) } }
        mapBlocks.forEach { skip.set(it) }
        val stale = blocks.filter { it in 0 until container.blocks && !skip[it] }
        container.randomizeBlocks(stale)
        if (stale.isNotEmpty()) container.force()
        pendingScrub = blocks.size
    }

    /**
     * Удвоение заранее, вручную (7.5) — с тем же запасом на диске, что и рост посреди записи. Диск не отдаёт
     * удвоения целиком или [diskRoom] не задан — [NoSpaceException], файл не тронут.
     */
    fun grow() = synchronized(container) {
        usable()
        if (!grow(container.blocks)) throw NoSpaceException()
    }

    /**
     * Удвоение контейнера (7.5), но не больше, чем есть на диске за вычетом [DISK_MARGIN], и не меньше [least]
     * блоков. Новые блоки — случайные байты в конце файла: чужих блоков там нет, и транзакция продолжает
     * выделять из них. False — расти некуда.
     */
    private fun grow(least: Int): Boolean {
        val room = diskRoom?.invoke(container.blocks.toLong() * Container.BLOCK + DISK_MARGIN) ?: return false
        val count = minOf(container.blocks.toLong(), (room - DISK_MARGIN) / Container.BLOCK).toInt()
        if (count < least) return false
        container.grow(count)
        return true
    }

    /** Сколько блоков перечислит корень для записи карты длиной [length]. */
    private fun listedFor(length: Long): Int {
        val count = RecordBlocks.chunksFor(length) * replicas
        return if (count <= directLimit) count else RecordBlocks.chunksFor(count * 4L) * replicas
    }

    /**
     * [freeing] — одни удаления: место нужно им лишь под карту, и потолок для них 7/8, а не 3/4. Иначе из полного
     * хранилища нельзя было бы стереть ничего, а место освобождает как раз стирание (7.5).
     */
    private inner class Transaction(private val freeing: Boolean) {
        private val protected = foreign()
        val next = SpaceIndex().also { copy ->
            copy.entries.putAll(index.entries)
            copy.reserve.addAll(index.reserve)
        }
        val ops = mutableListOf<Op>()
        private val occupied = index.owned().also { bits ->
            mapBlocks.forEach { bits.set(it) }
            bits.or(protected)
        }

        /** Занято в своей области — потолок считается по ней, а не по всему файлу. */
        private var occupiedMine = countMine(occupied)
        // Только старый пул: освобождаемые этой транзакцией блоки ещё нужны старому корню.
        private val available = index.reserve.filter { !protected[it] }.iterator()
        private val allocated = linkedSetOf<Int>()
        private val written = mutableListOf<Int>()
        private var encryptionCount = root.writes

        /** Запись корня началась: отменять поздно, исход коммита неизвестен. */
        var committing = false
            private set

        init {
            val stolen = index.reserve.filter { protected[it] }.toIntArray()
            if (stolen.isNotEmpty()) {
                next.apply(Op.Release(stolen))
                ops += Op.Release(stolen)
            }
        }

        private fun allocate(): Int {
            val block = if (available.hasNext()) {
                available.next()
            } else {
                // Рост сам (7.5), пока диск позволяет; иначе явный отказ, без цикла на полном файле.
                while (occupiedMine.toLong() + 1 > regionSize() * (if (freeing) 7L else 6L) / 8) {
                    if (!grow(MIN_GROW)) throw NoSpaceException()
                }
                var candidate: Int
                do { candidate = randomMine() } while (occupied[candidate])
                candidate
            }
            allocated += block
            if (!occupied[block] && mine(block)) occupiedMine++
            occupied.set(block)
            next.reserve.remove(block)
            return block
        }

        fun write(key: ByteArray, hash: ByteArray?, length: Long, source: InputStream): IntArray {
            val chunks = RecordBlocks.chunksFor(length)
            val blocks = IntArray(Math.multiplyExact(chunks, replicas)) { allocate() }
            val id = hash ?: mapHash(blocks)
            val buffer = ByteArray(RecordBlocks.DATA)
            try {
                var left = length
                for (chunk in 0 until chunks) {
                    val count = minOf(left, buffer.size.toLong()).toInt()
                    readFully(source, buffer, count)
                    repeat(replicas) { replica ->
                        writeBlock(key, id, chunk, chunks, buffer, count, blocks[chunk * replicas + replica])
                    }
                    left -= count
                }
            } finally {
                buffer.wipe()
            }
            return blocks
        }

        private fun writeBlock(key: ByteArray, hash: ByteArray, chunk: Int, chunks: Int, bytes: ByteArray, count: Int, block: Int) {
            check(encryptionCount < MAX_WRITES) { "необходимо перешифрование пространства" }
            encryptionCount++
            // До записи: и оборванная запись оставляет в блоке шифротекст.
            written += block
            RecordBlocks.write(container, key, hash, chunk, chunks, bytes, 0, count, block)
        }

        fun repair(entry: Entry, chunk: Int, bad: List<Int>, bytes: ByteArray) {
            val blocks = entry.blocks.copyOf()
            bad.forEach { replica ->
                val block = allocate()
                writeBlock(kData, RecordBlocks.idHash(entry.id), chunk, entry.chunks, bytes, RecordBlocks.DATA, block)
                blocks[chunk * entry.replicas + replica] = block
            }
            val op = Op.Put(Entry(entry.id, entry.type, entry.length, entry.version, entry.replicas, blocks))
            next.apply(op)
            ops += op
        }

        /**
         * Отказ до корня: на диске и в памяти прежний коммит, а блоки, куда писала транзакция, взяты из
         * старого пула или неизвестных и никем не заняты — снова делаем их случайными.
         * shortcut: шифрования отменённой транзакции, как и умершей, в writes не попадают; недосчёт
         * ограничен блоками таких транзакций при пределе 2³².
         */
        fun discard() {
            if (written.isEmpty()) return
            container.randomizeBlocks(written)
            container.force()
        }

        fun publish(forceSnapshot: Boolean) {
            // Освобождённые чужие блоки не стираем и не считаем своим пулом.
            val stolen = next.reserve.filter { protected[it] }.toIntArray()
            next.apply(Op.Release(stolen))
            if (stolen.isNotEmpty()) ops += Op.Release(stolen)
            // Release всех блоков карты, включая её собственные: при загрузке root исключает их из reserve.
            if (allocated.isNotEmpty()) ops += Op.Release(allocated.toIntArray())
            // Что коммит сотрёт после фиксации. Новые блоки берутся только из старого пула и неизвестных
            // и с прежними живыми не пересекаются, поэтому список готов до записи самой карты.
            val retired = index.entries.values.filter { next.entries[it.id] !== it }.flatMap { old ->
                val kept = next.entries[old.id]?.blocks?.toHashSet().orEmpty()
                old.blocks.filter { it !in kept && !protected[it] }
            }
            if (retired.isNotEmpty()) ops += Op.Scrub(retired.toIntArray())
            val delta = SpaceIndex.encodeDelta(ops)
            var bytes = delta
            val listed = listedFor(delta.size.toLong())
            val snapshot = forceSnapshot || root.deltas.size >= MAX_DELTAS ||
                root.pointers + listed > Root.POINTER_LIMIT ||
                rootSize(root) + REF_BYTES + listed * 4 > Root.PLAIN
            var scrub = retired
            if (snapshot) {
                val oldMap = mapBlocks.filter { !protected[it] }
                next.reserve.addAll(oldMap)
                scrub = retired + oldMap
                bytes = next.encodeSnapshot(scrub = scrub)
            }
            try {
                val (ref, newMap) = writeMap(bytes)
                val newRoot = Root(Math.addExact(root.seq, 1), if (snapshot) ref else root.snapshot,
                    if (snapshot) emptyList() else root.deltas + ref, Math.addExact(encryptionCount, 1))
                check(newRoot.writes <= MAX_WRITES) { "необходимо перешифрование пространства" }
                // Проверяем вместимость до первой записи корня; старые блоки пока целы.
                val plain = newRoot.encode()
                try {
                    val sealed = VaultCrypto.seal(kMap, rootAad(area, generation(newRoot)), plain)
                    container.force()
                    committing = true
                    container.writeRoot(area, generation(newRoot), sealed)
                    container.force() // Точка фиксации.
                } finally {
                    plain.wipe()
                }
                verified = container.rootWrites
                newMap.forEach { next.reserve.remove(it) }
                val map = if (snapshot) newMap.toHashSet() else mapBlocks + newMap.asList()
                root = newRoot
                index = next
                mapBlocks = map
                pendingScrub = scrub.size
                container.randomizeBlocks(scrub)
                // До следующего коммита: его запись карты сменит список, который open доделывает после краха.
                if (scrub.isNotEmpty()) container.force()
            } finally {
                bytes.wipe()
                if (bytes !== delta) delta.wipe()
            }
        }

        /**
         * Пишет запись карты. Список её блоков длиннее [directLimit] уходит отдельной записью-указателем
         * с теми же репликами, и корень перечисляет только её блоки. Возвращает указатель и все блоки.
         */
        private fun writeMap(bytes: ByteArray): Pair<Ref, IntArray> {
            val blocks = write(kMap, null, bytes.size.toLong(), ByteArrayInputStream(bytes))
            if (blocks.size <= directLimit) return Ref(bytes.size, replicas, blocks) to blocks
            val list = ByteBuffer.allocate(blocks.size * 4).apply { blocks.forEach { putInt(it) } }.array()
            try {
                val pointers = write(kMap, null, list.size.toLong(), ByteArrayInputStream(list))
                return Ref(bytes.size, replicas, pointers, blocks.size) to (blocks + pointers)
            } finally {
                list.wipe()
            }
        }
    }

    /** Проверяем и вторую/третью копии: успешная первая не должна скрывать повреждение остальных. */
    private fun readChunk(entry: Entry, chunk: Int, into: ByteArray): Int {
        current()
        val candidate = ByteArray(RecordBlocks.DATA)
        val bad = mutableListOf<Int>()
        var found = false
        try {
            repeat(entry.replicas) { replica ->
                if (RecordBlocks.read(container, kData, RecordBlocks.idHash(entry.id), chunk, entry.chunks, entry.block(chunk, replica), candidate)) {
                    if (!found) candidate.copyInto(into)
                    found = true
                } else {
                    bad += replica
                    lostData += entry.block(chunk, replica)
                }
            }
            if (!found) {
                lostIds += entry.id
                throw LostRecordException(entry.id)
            }
            // Читают посреди записи ([Container.busy]): починка ждёт следующего чтения или скраба.
            if (bad.isEmpty() || container.busy) return 0
            try {
                transaction { it.repair(entry, chunk, bad, into) }
            } catch (e: Exception) {
                // Целая копия уже в into; починку (нет места, сбой записи) повторят следующее чтение или скраб.
                // Сломанный сеанс сообщает о себе сразу.
                if (failed) throw e
                return 0
            }
            return bad.size
        } finally {
            candidate.wipe()
        }
    }

    /** Чтение записи кусками по блоку; [seek] даёт произвольный доступ для proxy-дескрипторов. */
    inner class RecordStream internal constructor(val id: String, val version: Long, val length: Long) : InputStream() {
        private val buffer = ByteArray(RecordBlocks.DATA)
        private var position = 0L
        private var bufferedChunk = -1
        private var done = false

        fun seek(to: Long) = synchronized(container) {
            require(to in 0..length) { "позиция $to вне записи" }
            position = to
        }

        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 255
        }

        override fun read(bytes: ByteArray, offset: Int, length: Int): Int = synchronized(container) {
            require(offset >= 0 && length >= 0 && offset <= bytes.size - length)
            usable()
            check(!done) { "поток закрыт" }
            current()
            val entry = index.entries[id]
            if (entry == null || entry.version != version || entry.length != this.length) {
                buffer.wipe()
                throw StaleStreamException()
            }
            if (length == 0) return@synchronized 0
            if (position == this.length) return@synchronized -1
            val chunk = (position / RecordBlocks.DATA).toInt()
            if (bufferedChunk != chunk) {
                // Сбой внутри readChunk может оставить в буфере уже новый кусок: до возврата буфер ничей.
                bufferedChunk = -1
                readChunk(entry, chunk, buffer)
                bufferedChunk = chunk
            }
            val start = (position % RecordBlocks.DATA).toInt()
            val count = minOf(length.toLong(), (RecordBlocks.DATA - start).toLong(), this.length - position).toInt()
            buffer.copyInto(bytes, offset, start, start + count)
            position += count
            count
        }

        override fun close() = synchronized(container) {
            buffer.wipe()
            done = true
            streams -= this
            Unit
        }
    }

    companion object {
        const val OPEN_SCRUB_BYTES = 64L * 1024 * 1024
        private const val MAX_DELTAS = 512
        private const val MAX_WRITES = 1L shl 32
        private const val MAX_RECORD_BYTES = Int.MAX_VALUE.toLong() / 3 * RecordBlocks.DATA

        /** Столько оставляем на диске свободным после роста: телефону и другим приложениям тоже надо писать. */
        internal const val DISK_MARGIN = 64L shl 20

        /** Меньше 1 МиБ не растём: каждый рост — force файла, а крохи место всё равно не спасут. */
        private const val MIN_GROW = 256

        /** Список очистки длиннее (1 МиБ) снимает пустая дельта, чтобы open не переписывал его каждый раз. */
        private const val SETTLE_BLOCKS = 256

        /** Указатель в корне без самих блоков: длина, реплики, косвенность и число блоков. */
        private const val REF_BYTES = 13
        private const val NESTED = "запись внутри записи"
        private val RANDOM = SecureRandom()

        /** Запись карты длиннее стольких блоков (куски × реплики) корень держит через запись-указатель. */
        internal var directLimit = 64

        /**
         * Создаёт только корень. Выбор свободной области и запись парольной ячейки — задача Slots. Второе поколение области
         * — случайные байты: область могла принадлежать неизвестному пространству (RFC 6.7), и его следующий корень лёг бы
         * поверх этого, единственного.
         */
        fun create(container: Container, payload: SlotPayload): Space = synchronized(container) {
            validatePayload(payload)
            require(readRoots(container, payload.rootArea, payload.kMap).isEmpty()) { "пространство уже существует" }
            val root = Root(0, null, emptyList(), 1)
            val plain = root.encode()
            try {
                container.writeRoot(payload.rootArea, 0, VaultCrypto.seal(payload.kMap, rootAad(payload.rootArea, 0), plain))
                container.force()
                container.writeRoot(payload.rootArea, 1, VaultCrypto.random(Container.ROOT_BYTES))
                container.force()
            } finally {
                plain.wipe()
            }
            Space(container, payload, root, SpaceIndex(), emptySet())
        }

        /** Есть ли у нижнего пространства читаемый корень. Нет — его стёрли ([destroy]), и беречь за ним нечего. */
        fun exists(container: Container, ref: LowerRef): Boolean =
            synchronized(container) { readRoots(container, ref.rootArea, ref.kMap).isNotEmpty() }

        /**
         * Null — нет читаемого корня/карты. Потеря записи не скрывает остальные записи пространства. [diskRoom] — как
         * [Space.diskRoom]: починке при открытии тоже бывает нужен рост файла.
         */
        fun open(
            container: Container,
            payload: SlotPayload,
            scrubBytes: Long = OPEN_SCRUB_BYTES,
            diskRoom: ((Long) -> Long)? = null,
        ): Space? = synchronized(container) {
            validatePayload(payload)
            require(scrubBytes >= 0)
            val loaded = load(container, readRoots(container, payload.rootArea, payload.kMap), payload.kMap)
                ?: return@synchronized null
            val space = Space(container, payload, loaded.root, loaded.index, loaded.map.toHashSet(), loaded.lost)
            space.diskRoom = diskRoom
            try {
                space.finishScrub(loaded.scrub)
                // Без места починка карты и сжатие пула ждут следующего открытия: данные читаются и так.
                if (loaded.lost.isNotEmpty()) {
                    try { space.compact() } catch (_: NoSpaceException) {}
                }
                space.trimReserve()
                space.openingScrub = space.openScrub(scrubBytes)
                space
            } catch (e: Throwable) {
                // И при Error: копии ключей в сеансе стираются.
                space.close()
                throw e
            }
        }

        private fun validatePayload(payload: SlotPayload) {
            require(payload.rootArea in 0 until Container.ROOT_AREAS && payload.replicas in 1..3)
            require(payload.level in 0 until Container.SLOTS && (payload.level == 0 || payload.replicas >= 2))
            require(payload.kData.size == VaultCrypto.KEY && payload.kMap.size == VaultCrypto.KEY)
            require(payload.lower.all { it.rootArea in 0 until Container.ROOT_AREAS && it.rootArea != payload.rootArea && it.kMap.size == VaultCrypto.KEY })
        }

        /**
         * [map] — все блоки карты по порядку, с повторами, если они есть; [scrub] — список очистки последней записи;
         * [lost] — блоки карты, чьи копии не прочлись.
         */
        private class Loaded(val root: Root, val index: SpaceIndex, val map: List<Int>, val scrub: IntArray, val lost: Set<Int>)

        private fun readRoots(container: Container, area: Int, key: ByteArray): List<Root> =
            (0 until Container.GENERATIONS).mapNotNull { gen ->
                val plain = VaultCrypto.open(key, rootAad(area, gen), container.readRoot(area, gen)) ?: return@mapNotNull null
                try { Root.decode(plain)?.takeIf { it.seq >= 0 && it.writes >= 0 && generation(it) == gen } }
                finally { plain.wipe() }
            }.sortedByDescending { it.seq }

        private fun load(container: Container, roots: List<Root>, key: ByteArray): Loaded? {
            // Откат допустим при порванном корне (его уже отсеял readRoots), но не при потере
            // карты подтверждённого коммита: старый корень может ссылаться на уже стёртые данные.
            val root = roots.firstOrNull() ?: return null
            val total = container.blocks
            val refs = listOfNotNull(root.snapshot) + root.deltas
            if (refs.any { !validRef(it, total) }) return null
            val lost = hashSetOf<Int>()

            // Запись карты из первой целой копии каждого куска; null — кусок потерян во всех копиях.
            fun record(blocks: IntArray, replicas: Int, length: Int): ByteArray? {
                val bytes = ByteArray(length)
                val buffer = ByteArray(RecordBlocks.DATA)
                val hash = mapHash(blocks)
                val chunks = blocks.size / replicas
                try {
                    for (chunk in 0 until chunks) {
                        var found = false
                        repeat(replicas) { replica ->
                            val block = blocks[chunk * replicas + replica]
                            if (RecordBlocks.read(container, key, hash, chunk, chunks, block, buffer)) {
                                if (!found) buffer.copyInto(bytes, chunk * RecordBlocks.DATA, 0, minOf(RecordBlocks.DATA, length - chunk * RecordBlocks.DATA))
                                found = true
                            } else lost += block
                        }
                        if (!found) {
                            bytes.wipe()
                            return null
                        }
                    }
                    return bytes
                } finally {
                    buffer.wipe()
                }
            }

            val index = SpaceIndex()
            val map = ArrayList<Int>()
            var scrub = IntArray(0)
            for ((position, ref) in refs.withIndex()) {
                map += ref.blocks.asList()
                val blocks = if (ref.indirect == 0) ref.blocks else {
                    val list = record(ref.blocks, ref.replicas, ref.indirect * 4) ?: return null
                    val targets = ByteBuffer.wrap(list).let { buffer -> IntArray(ref.indirect) { buffer.int } }
                    list.wipe()
                    if (!targets.all { it in 0 until total }) return null
                    map += targets.asList()
                    targets
                }
                val bytes = record(blocks, ref.replicas, ref.length) ?: return null
                try {
                    scrub = if (position == 0 && root.snapshot != null) {
                        index.loadSnapshot(bytes) ?: return null
                    } else {
                        val ops = SpaceIndex.decodeDelta(bytes) ?: return null
                        ops.forEach { index.apply(it) }
                        ops.filterIsInstance<Op.Scrub>().flatMap { it.blocks.asList() }.toIntArray()
                    }
                } finally {
                    bytes.wipe()
                }
            }
            // Снимок мог включить свой блок из старого reserve: блоки карты всегда имеют приоритет.
            map.forEach { index.reserve.remove(it) }
            return if (validIndex(index, map, total)) Loaded(root, index, map, scrub, lost) else null
        }

        /** Прямой указатель — блоки самой записи; косвенный — блоки записи-указателя на все её блоки. */
        private fun validRef(ref: Ref, total: Int): Boolean {
            if (ref.length < 0 || ref.replicas !in 1..3 || ref.length.toLong() > total.toLong() * RecordBlocks.DATA) return false
            val count = RecordBlocks.chunksFor(ref.length.toLong()).toLong() * ref.replicas
            val listed = if (ref.indirect == 0) count else RecordBlocks.chunksFor(ref.indirect * 4L).toLong() * ref.replicas
            return (ref.indirect == 0 || ref.indirect.toLong() == count) && ref.blocks.size.toLong() == listed &&
                ref.blocks.all { it in 0 until total }
        }

        private fun validIndex(index: SpaceIndex, map: List<Int>, total: Int): Boolean {
            val occupied = HashSet<Int>()
            if (!map.all { occupied.add(it) }) return false
            for (entry in index.entries.values) {
                if (entry.length !in 0..MAX_RECORD_BYTES || entry.version < 1 || entry.replicas !in 1..3 ||
                    entry.blocks.size.toLong() != RecordBlocks.chunksFor(entry.length).toLong() * entry.replicas ||
                    !entry.blocks.all { it in 0 until total && occupied.add(it) }) return false
            }
            return index.reserve.all { it in 0 until total && occupied.add(it) }
        }

        private fun generation(root: Root): Int = (root.seq % Container.GENERATIONS).toInt()
        private fun rootAad(area: Int, gen: Int): ByteArray = "root".toByteArray() + area.toByte() + gen.toByte()
        private fun mapHash(blocks: IntArray): ByteArray = RecordBlocks.idHash("index:${blocks.first()}")
        private fun rootSize(root: Root): Int =
            21 + (root.snapshot?.let { REF_BYTES + it.blocks.size * 4 } ?: 0) + root.deltas.sumOf { REF_BYTES + it.blocks.size * 4 }
        private fun Entry.detached() = Entry(id, type, length, version, replicas, blocks.copyOf())

        private fun readFully(source: InputStream, buffer: ByteArray, count: Int) {
            var at = 0
            while (at < count) {
                val read = source.read(buffer, at, count - at)
                if (read < 0) throw EOFException("поток короче объявленной длины")
                if (read == 0) {
                    val byte = source.read()
                    if (byte < 0) throw EOFException("поток короче объявленной длины")
                    buffer[at++] = byte.toByte()
                } else at += read
            }
        }
    }
}
