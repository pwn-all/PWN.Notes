// SPDX-License-Identifier: Apache-2.0
package com.pwnall.note.vault

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption

/**
 * Один файл: заголовок фиксированного размера и область блоков по 4 КиБ.
 *
 * Открыто в нём только начало заголовка: сигнатура, версия, соль и параметры Argon2id. Всё
 * остальное — либо шифротекст AES-GCM, либо случайные байты, и снаружи одно от другого не
 * отличить. Файл никогда не усекается: блоки за краем известной карты могут быть чьими-то.
 *
 * ```
 * 0        4 KiB   сигнатура, версия, флаги, соль, параметры KDF, остальное случайно
 * 4 KiB    4 KiB   ячейки ключей, поколение A: 8 × 512 Б
 * 8 KiB    4 KiB   ячейки ключей, поколение B
 * 12 KiB   4 KiB   область быстрого входа: два поколения по 512 Б, остальное случайно
 * 16 KiB   256 KiB корни: 8 областей × 2 поколения × 16 КиБ
 * 272 KiB  240 KiB случайные байты
 * 512 KiB  …       блоки
 * ```
 */
class Container internal constructor(
    private val channel: FileChannel,
    val salt: ByteArray,
    val kdf: KdfParams,
    /**
     * Блоки размечены ([Reserve]): обычное пространство пишет только вне резерва, секретные — только в него.
     * Флаг в открытом заголовке, у всех новых контейнеров один и тот же и о пространствах не говорит ничего.
     * Контейнеры сборок до выпуска 4.0 его не несут и выделяют по-старому, по всему файлу.
     */
    val partitioned: Boolean = false,
) : Closeable {

    /**
     * Сколько блоков в области блоков — только по размеру файла, нигде не записано. Считается при
     * открытии и после [grow]: файл не усекается, а растёт только через этот объект.
     */
    var blocks: Int = sizeInBlocks()
        private set

    /** Сколько раз этот объект писал корни: сеанс по нему видит, что его корень никто не сменил. */
    var rootWrites = 0L
        private set

    /**
     * Идёт транзакция одного из пространств ([Space]). Вторая внутри неё — из потока, который первая читает, — не видит
     * ни её блоков, ни её карты и затёрла бы их.
     */
    internal var busy = false

    fun readBlock(index: Int, into: ByteArray = ByteArray(BLOCK)): ByteArray {
        require(index in 0 until blocks) { "блок $index" }
        readFully(into, HEADER_BYTES + index.toLong() * BLOCK)
        return into
    }

    fun writeBlock(index: Int, bytes: ByteArray) {
        require(index in 0 until blocks && bytes.size == BLOCK) { "блок $index" }
        writeFully(bytes, HEADER_BYTES + index.toLong() * BLOCK)
    }

    /** Блок — случайные байты: освобождён или стёрт. Снаружи это неотличимо от незанятого. */
    fun randomizeBlock(index: Int) = writeBlock(index, VaultCrypto.random(BLOCK))

    /** То же для многих блоков: один поток AES-CTR на одноразовом ключе и один буфер на все. */
    fun randomizeBlocks(indices: Collection<Int>) {
        if (indices.isEmpty()) return
        val filler = VaultCrypto.Filler()
        val buffer = ByteArray(BLOCK)
        for (index in indices) {
            filler.fill(buffer)
            writeBlock(index, buffer)
        }
    }

    fun readSlot(index: Int, generation: Int): ByteArray = ByteArray(SLOT_BYTES).also { readFully(it, slotAt(index, generation)) }

    fun writeSlot(index: Int, generation: Int, bytes: ByteArray) {
        require(bytes.size == SLOT_BYTES)
        writeFully(bytes, slotAt(index, generation))
    }

    fun readQuick(generation: Int): ByteArray = ByteArray(SLOT_BYTES).also { readFully(it, quickAt(generation)) }

    fun writeQuick(generation: Int, bytes: ByteArray) {
        require(bytes.size == SLOT_BYTES)
        writeFully(bytes, quickAt(generation))
    }

    fun readRoot(area: Int, generation: Int): ByteArray = ByteArray(ROOT_BYTES).also { readFully(it, rootAt(area, generation)) }

    fun writeRoot(area: Int, generation: Int, bytes: ByteArray) {
        require(bytes.size == ROOT_BYTES)
        // До записи: оборванная запись тоже могла сменить корень.
        rootWrites++
        writeFully(bytes, rootAt(area, generation))
    }

    /**
     * Дописывает [count] случайных блоков в конец. Усечения нет и не будет. На диск — через каждые [TAIL_CHECK] блоков:
     * дальше от конца [healTail] нулей не ищет, а в резерве секретных пространств они остались бы навсегда.
     */
    fun grow(count: Int) {
        require(count > 0)
        val filler = VaultCrypto.Filler()
        val chunk = ByteArray(1 shl 20)
        var left = count.toLong() * BLOCK
        // Не с конца файла: рост, оборванный посреди блока, сдвинул бы все следующие.
        val from = HEADER_BYTES + blocks.toLong() * BLOCK
        var at = from
        while (left > 0) {
            val take = minOf(left, chunk.size.toLong()).toInt()
            filler.fill(chunk, 0, take)
            writeFully(chunk, at, take)
            at += take
            left -= take
            if (left == 0L || (at - from) % (TAIL_CHECK.toLong() * BLOCK) == 0L) force(true)
        }
        blocks = sizeInBlocks()
    }

    /**
     * Крах посреди [grow] оставляет нулевой хвост: нули — не случайные байты, и их видно. Проверяем
     * последние [TAIL_CHECK] блоков при каждом открытии и дозаполняем.
     */
    private fun healTail() {
        val total = blocks
        val buffer = ByteArray(BLOCK)
        var healed = false
        for (index in maxOf(0, total - TAIL_CHECK) until total) {
            readBlock(index, buffer)
            if (buffer.all { it == 0.toByte() }) {
                randomizeBlock(index)
                healed = true
            }
        }
        if (healed) force()
    }

    fun force(metadata: Boolean = false) = channel.force(metadata)

    private fun sizeInBlocks(): Int = ((channel.size() - HEADER_BYTES) / BLOCK).toInt()

    override fun close() = channel.close()

    private fun readFully(into: ByteArray, position: Long) {
        val buffer = ByteBuffer.wrap(into)
        var at = position
        while (buffer.hasRemaining()) {
            val read = channel.read(buffer, at)
            if (read < 0) throw IOException("контейнер короче, чем должен быть")
            at += read
        }
    }

    private fun writeFully(bytes: ByteArray, position: Long, length: Int = bytes.size) {
        val buffer = ByteBuffer.wrap(bytes, 0, length)
        var at = position
        while (buffer.hasRemaining()) at += channel.write(buffer, at)
    }

    companion object {
        const val BLOCK = 4096
        const val SLOT_BYTES = 512
        const val SLOTS = 8
        const val ROOT_BYTES = 16 * 1024
        const val ROOT_AREAS = 8
        const val GENERATIONS = 2
        const val HEADER_BYTES = 512L * 1024
        private const val SLOTS_AT = 4096L
        private const val QUICK_AT = 12288L
        private const val ROOTS_AT = 16384L
        private const val TAIL_CHECK = 4096
        private val MAGIC = "PWNV".toByteArray()
        private const val VERSION = 1
        private const val SALT_BYTES = 32
        private const val FLAG_PARTITIONED: Byte = 1

        private fun slotAt(index: Int, generation: Int): Long {
            require(index in 0 until SLOTS && generation in 0 until GENERATIONS)
            return SLOTS_AT + generation * (SLOTS * SLOT_BYTES).toLong() + index * SLOT_BYTES.toLong()
        }

        private fun quickAt(generation: Int): Long {
            require(generation in 0 until GENERATIONS)
            return QUICK_AT + generation * SLOT_BYTES.toLong()
        }

        private fun rootAt(area: Int, generation: Int): Long {
            require(area in 0 until ROOT_AREAS && generation in 0 until GENERATIONS)
            return ROOTS_AT + (area * GENERATIONS + generation) * ROOT_BYTES.toLong()
        }

        /**
         * Новый контейнер на [blocks] блоков: заголовок и всё остальное — случайные байты. Файл
         * пишется целиком; оборванное создание оставляет файл, который [open] не примет (нет сигнатуры
         * — она пишется последней), и его можно просто удалить.
         */
        fun create(file: File, blocks: Int, kdf: KdfParams = KdfParams.DEFAULT, partitioned: Boolean = true): Container {
            require(blocks > 0)
            val channel = FileChannel.open(
                file.toPath(),
                StandardOpenOption.CREATE_NEW,
                StandardOpenOption.READ,
                StandardOpenOption.WRITE,
            )
            val salt = VaultCrypto.random(SALT_BYTES)
            val container = Container(channel, salt, kdf, partitioned)
            try {
                val filler = VaultCrypto.Filler()
                val chunk = ByteArray(1 shl 20)
                var left = HEADER_BYTES + blocks.toLong() * BLOCK
                var at = 0L
                while (left > 0) {
                    val take = minOf(left, chunk.size.toLong()).toInt()
                    filler.fill(chunk, 0, take)
                    container.writeFully(chunk, at, take)
                    at += take
                    left -= take
                }
                container.blocks = container.sizeInBlocks()
                val header = ByteBuffer.allocate(4 + 2 + 1 + 1 + SALT_BYTES + 12)
                    .put(MAGIC).putShort(VERSION.toShort()).put(12).put(if (partitioned) FLAG_PARTITIONED else 0).put(salt)
                    .putInt(kdf.memoryKb).putInt(kdf.iterations).putInt(kdf.parallelism)
                container.writeFully(header.array(), 0)
                container.force(true)
            } catch (e: Throwable) {
                channel.close()
                throw e
            }
            return container
        }

        /**
         * Argon2id не дешевле, чем в Notes 4.0. Заголовок открыт: подменивший его (RFC 2.2, A6) не откроет старые ячейки,
         * но быстрый вход Argon2 не зовёт, и новое пространство или новый пароль легли бы под его дешёвые параметры.
         * Литерал, а не [KdfParams.DEFAULT]: поднятый DEFAULT не должен запереть контейнеры, созданные раньше.
         */
        private val KDF_FLOOR = KdfParams(memoryKb = 64 * 1024, iterations = 3, parallelism = 1)

        /**
         * Argon2id не дороже: из открытого заголовка нельзя заказать память, которой у телефона нет, — вход падал бы,
         * не проверив пароля. Вчетверо выше всего, что приложение когда-либо писало (64 МиБ, 3 прохода, 1 поток).
         */
        private val KDF_CEILING = KdfParams(memoryKb = 256 * 1024, iterations = 12, parallelism = 4)

        /**
         * Null — это не контейнер (нет сигнатуры или чужая версия). Файл короче заголовка — тоже null, и параметры
         * Argon2id ниже [floor] или выше [KDF_CEILING] — тоже. [floor] занижают только тесты.
         */
        fun open(file: File, floor: KdfParams = KDF_FLOOR): Container? {
            val channel = FileChannel.open(file.toPath(), StandardOpenOption.READ, StandardOpenOption.WRITE)
            // Канал закрывается на любом выходе, кроме готового контейнера: и при null, и при исключении.
            var opened = false
            try {
                if (channel.size() < HEADER_BYTES) return null
                val header = ByteBuffer.allocate(4 + 2 + 1 + 1 + SALT_BYTES + 12)
                var at = 0L
                while (header.hasRemaining()) at += channel.read(header, at)
                header.flip()
                val magic = ByteArray(4).also { header.get(it) }
                if (!magic.contentEquals(MAGIC) || header.getShort().toInt() != VERSION || header.get().toInt() != 12) return null
                // Байт флагов: сборки до выпуска 4.0 писали 0.
                val flags = header.get().toInt()
                val salt = ByteArray(SALT_BYTES).also { header.get(it) }
                val kdf = runCatching { KdfParams(header.getInt(), header.getInt(), header.getInt()) }.getOrElse { return null }
                if (kdf.memoryKb < floor.memoryKb || kdf.iterations < floor.iterations) return null
                if (kdf.memoryKb > KDF_CEILING.memoryKb || kdf.iterations > KDF_CEILING.iterations ||
                    kdf.parallelism > KDF_CEILING.parallelism) return null
                return Container(channel, salt, kdf, (flags and FLAG_PARTITIONED.toInt()) != 0).also {
                    it.healTail()
                    opened = true
                }
            } finally {
                if (!opened) channel.close()
            }
        }
    }
}

/**
 * Резерв секретных пространств (RFC 7.3): каждый [EVERY]-й блок. Обычное пространство о секретных не знает
 * и затёрло бы их блоки, поэтому в резерв не пишет никогда; секретные пишут только в него. Правило — по номеру
 * блока, без карты: оно одинаково у всех контейнеров и переживает рост. Секретные пространства разных уровней
 * делят резерв: нижнее не знает верхнего — между ними прежний вероятностный риск.
 */
internal object Reserve {
    const val EVERY = 4

    fun isReserve(block: Int): Boolean = block % EVERY == EVERY - 1

    /** Сколько блоков из [blocks] — в области пространства: секретного ([secret]) или обычного. */
    fun size(blocks: Int, secret: Boolean): Int = if (secret) blocks / EVERY else blocks - blocks / EVERY
}
