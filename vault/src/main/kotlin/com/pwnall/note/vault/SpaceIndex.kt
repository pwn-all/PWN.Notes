// SPDX-License-Identifier: Apache-2.0
package com.pwnall.note.vault

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.BitSet

/**
 * Запись пространства в индексе: что это, какой длины и в каких блоках лежит. Блоки — куском за
 * куском, внутри куска реплики подряд: `blocks[chunk * replicas + replica]`.
 */
class Entry(
    val id: String,
    val type: Int,
    val length: Long,
    val version: Long,
    val replicas: Int,
    val blocks: IntArray,
) {
    val chunks: Int get() = blocks.size / replicas

    fun block(chunk: Int, replica: Int): Int = blocks[chunk * replicas + replica]
}

/**
 * Указатель на запись самого индекса (снимок или дельта): длина и блоки с репликами. При [indirect] > 0
 * [blocks] — блоки записи-указателя: в ней по u32 лежат [indirect] блоков самой записи.
 */
internal class Ref(val length: Int, val replicas: Int, val blocks: IntArray, val indirect: Int = 0)

/** Корень пространства: последний снимок индекса и дельты после него, по порядку. */
internal class Root(val seq: Long, val snapshot: Ref?, val deltas: List<Ref>, val writes: Long) {
    /** Указатели в самом корне: блоки за записями-указателями сюда не входят. */
    val pointers: Int get() = (snapshot?.blocks?.size ?: 0) + deltas.sumOf { it.blocks.size }

    /** Блоки, перечисленные в корне; все блоки карты знает только её загрузка. */
    val blocks: List<Int> get() = (snapshot?.blocks?.toList().orEmpty()) + deltas.flatMap { it.blocks.toList() }

    fun encode(): ByteArray {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).apply {
            writeShort(VERSION)
            writeLong(seq)
            writeLong(writes)
            writeBoolean(snapshot != null)
            snapshot?.let { writeRef(it) }
            writeShort(deltas.size)
            deltas.forEach { writeRef(it) }
            flush()
        }
        val body = out.toByteArray()
        require(body.size <= PLAIN) { "корень не умещается" }
        val plain = VaultCrypto.random(PLAIN)
        body.copyInto(plain)
        return plain
    }

    companion object {
        const val PLAIN = Container.ROOT_BYTES - VaultCrypto.NONCE - VaultCrypto.TAG
        private const val VERSION = 2

        /** Сколько указателей корень держит с запасом: дальше индекс пора сворачивать в новый снимок. */
        const val POINTER_LIMIT = 3500

        /**
         * Null — не корень. Error (нехватка памяти) не глотается: иначе новейший корень молча отпал бы и
         * пространство откатилось к старому, а следующий коммит переписал бы потерянный.
         */
        fun decode(plain: ByteArray): Root? = try {
            DataInputStream(ByteArrayInputStream(plain)).run {
                if (readShort().toInt() != VERSION) return null
                val seq = readLong()
                val writes = readLong()
                val snapshot = if (readBoolean()) readRef() else null
                val deltas = List(readShort().toInt()) { readRef() }
                Root(seq, snapshot, deltas, writes)
            }
        } catch (_: Exception) {
            null
        }

        private fun DataOutputStream.writeRef(ref: Ref) {
            writeInt(ref.length)
            writeByte(ref.replicas)
            writeInt(ref.indirect)
            writeInt(ref.blocks.size)
            ref.blocks.forEach { writeInt(it) }
        }

        private fun DataInputStream.readRef(): Ref {
            val length = readInt()
            val replicas = readByte().toInt()
            val indirect = readInt()
            val blocks = IntArray(readCount(4)) { readInt() }
            return Ref(length, replicas, blocks, indirect)
        }
    }
}

/** Операция над индексом. Дельта — список операций; снимок — результат их применения. */
internal sealed class Op {
    class Put(val entry: Entry) : Op()
    class Del(val id: String) : Op()

    /** Блоки больше не наши: их занял кто-то ниже по цепочке или пул переполнен. */
    class Release(val blocks: IntArray) : Op()

    /** Блоки снова наши и свободны: прежний снимок и дельты после сворачивания. */
    class Reserve(val blocks: IntArray) : Op()

    /** Что коммит этой записи стирает после фиксации: после краха open повторяет только этот список. */
    class Scrub(val blocks: IntArray) : Op()
}

/**
 * Индекс пространства в памяти: записи и пул своих свободных блоков. Пул — блоки, которые уже были
 * нашими и больше никому не нужны: брать их безопасно, в отличие от случайных блоков контейнера,
 * за которыми может стоять более секретное пространство.
 */
internal class SpaceIndex {
    val entries = HashMap<String, Entry>()

    /** Порядок вставки = порядок выдачи: старые освобождённые блоки уходят в дело первыми. */
    val reserve = LinkedHashSet<Int>()

    fun apply(op: Op) {
        when (op) {
            is Op.Put -> {
                val fresh = op.entry.blocks.toHashSet()
                entries.put(op.entry.id, op.entry)?.blocks?.forEach { if (it !in fresh) reserve += it }
                reserve.removeAll(fresh)
            }
            is Op.Del -> entries.remove(op.id)?.blocks?.forEach { reserve += it }
            is Op.Release -> op.blocks.forEach { reserve -= it }
            is Op.Reserve -> op.blocks.forEach { reserve += it }
            is Op.Scrub -> Unit
        }
    }

    /** Блоки живых записей: без пула и без блоков самого индекса. */
    fun liveBlocks(): Int = entries.values.sumOf { it.blocks.size }

    fun owned(): BitSet = BitSet().also { set ->
        entries.values.forEach { entry -> entry.blocks.forEach { set.set(it) } }
        reserve.forEach { set.set(it) }
    }

    /** Хвост снимка — список очистки его коммита, как [Op.Scrub] у дельты. */
    fun encodeSnapshot(extraReserve: Collection<Int> = emptyList(), scrub: Collection<Int> = emptyList()): ByteArray {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).apply {
            writeShort(VERSION)
            writeInt(entries.size)
            entries.values.forEach { writeEntry(it) }
            val pool = LinkedHashSet(reserve).also { it += extraReserve }
            writeInt(pool.size)
            pool.forEach { writeInt(it) }
            writeInt(scrub.size)
            scrub.forEach { writeInt(it) }
            flush()
        }
        return out.toByteArray()
    }

    /** Null — не снимок; иначе список очистки его коммита. */
    fun loadSnapshot(bytes: ByteArray): IntArray? = try {
        DataInputStream(ByteArrayInputStream(bytes)).run {
            if (readShort().toInt() != VERSION) return null
            entries.clear()
            reserve.clear()
            repeat(readInt()) { readEntry().let { entries[it.id] = it } }
            repeat(readInt()) { reserve += readInt() }
            readBlocks()
        }
    } catch (_: Exception) {
        null
    }

    companion object {
        private const val VERSION = 2
        private const val OP_PUT = 1
        private const val OP_DEL = 2
        private const val OP_RELEASE = 3
        private const val OP_RESERVE = 4
        private const val OP_SCRUB = 5

        fun encodeDelta(ops: List<Op>): ByteArray {
            val out = ByteArrayOutputStream()
            DataOutputStream(out).apply {
                writeShort(VERSION)
                writeInt(ops.size)
                ops.forEach { op ->
                    when (op) {
                        is Op.Put -> {
                            writeByte(OP_PUT)
                            writeEntry(op.entry)
                        }
                        is Op.Del -> {
                            writeByte(OP_DEL)
                            writeUTF(op.id)
                        }
                        is Op.Release -> {
                            writeByte(OP_RELEASE)
                            writeBlocks(op.blocks)
                        }
                        is Op.Reserve -> {
                            writeByte(OP_RESERVE)
                            writeBlocks(op.blocks)
                        }
                        is Op.Scrub -> {
                            writeByte(OP_SCRUB)
                            writeBlocks(op.blocks)
                        }
                    }
                }
                flush()
            }
            return out.toByteArray()
        }

        fun decodeDelta(bytes: ByteArray): List<Op>? = try {
            DataInputStream(ByteArrayInputStream(bytes)).run {
                if (readShort().toInt() != VERSION) return null
                List(readCount(1)) {
                    when (readByte().toInt()) {
                        OP_PUT -> Op.Put(readEntry())
                        OP_DEL -> Op.Del(readUTF())
                        OP_RELEASE -> Op.Release(readBlocks())
                        OP_RESERVE -> Op.Reserve(readBlocks())
                        OP_SCRUB -> Op.Scrub(readBlocks())
                        else -> return null
                    }
                }
            }
        } catch (_: Exception) {
            null
        }

        private fun DataOutputStream.writeEntry(entry: Entry) {
            writeUTF(entry.id)
            writeByte(entry.type)
            writeLong(entry.length)
            writeLong(entry.version)
            writeByte(entry.replicas)
            writeBlocks(entry.blocks)
        }

        private fun DataInputStream.readEntry(): Entry =
            Entry(readUTF(), readByte().toInt(), readLong(), readLong(), readByte().toInt(), readBlocks())

        private fun DataOutputStream.writeBlocks(blocks: IntArray) {
            writeInt(blocks.size)
            blocks.forEach { writeInt(it) }
        }

        private fun DataInputStream.readBlocks(): IntArray = IntArray(readCount(4)) { readInt() }
    }
}

/**
 * Счётчик элементов по [bytesEach] байт — не больше, чем их осталось: иначе мусор просил бы гигабайты,
 * и разбор вместо null бросал бы OutOfMemoryError, который здесь не ловится.
 */
private fun DataInputStream.readCount(bytesEach: Int): Int = readInt().also { require(it in 0..available() / bytesEach) }

