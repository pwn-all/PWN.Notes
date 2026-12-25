// SPDX-License-Identifier: Apache-2.0
package com.pwnall.note.vault

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.text.Normalizer

/** Менее секретное пространство, чью карту занятых блоков это пространство знает. */
class LowerRef(val slot: Int, val rootArea: Int, val kMap: ByteArray)

/**
 * Что лежит в ячейке под паролем: ключи пространства и карты всех менее секретных. Размер
 * постоянный (хвост случайный), чтобы ячейка с семью нижними не отличалась от ячейки без них.
 */
class SlotPayload(
    /** Индекс своей ячейки: нужен, чтобы сменить пароль после быстрого входа, когда ячейку не искали. */
    val slot: Int,
    val level: Int,
    val rootArea: Int,
    val replicas: Int,
    val seq: Long,
    val spaceId: ByteArray,
    val kData: ByteArray,
    val kMap: ByteArray,
    val lower: List<LowerRef>,
) {
    fun encode(): ByteArray {
        require(lower.size < Container.SLOTS && level in 0 until Container.SLOTS && replicas in 1..3)
        require(slot in 0 until Container.SLOTS)
        val out = ByteBuffer.wrap(VaultCrypto.random(PLAIN_BYTES))
        out.put(VERSION.toByte()).put(slot.toByte()).put(level.toByte()).put(rootArea.toByte()).put(replicas.toByte())
            .put(lower.size.toByte()).putLong(seq).put(spaceId).put(kData).put(kMap)
        lower.forEach { out.put(it.slot.toByte()).put(it.rootArea.toByte()).put(it.kMap) }
        return out.array()
    }

    fun copy(seq: Long = this.seq, lower: List<LowerRef> = this.lower): SlotPayload =
        SlotPayload(slot, level, rootArea, replicas, seq, spaceId.copyOf(), kData.copyOf(), kMap.copyOf(),
            lower.map { LowerRef(it.slot, it.rootArea, it.kMap.copyOf()) })

    fun wipe() {
        kData.wipe()
        kMap.wipe()
        lower.forEach { it.kMap.wipe() }
    }

    companion object {
        const val PLAIN_BYTES = Container.SLOT_BYTES - VaultCrypto.NONCE - VaultCrypto.TAG
        private const val VERSION = 1

        /**
         * Уровень нового пространства над открытыми [below]. Не выше последнего: ядро различает только нулевой и
         * остальные, а цепочка «завёл новое, стёр прежнее» дошла бы до отказа при единственном живом пространстве.
         */
        fun levelAbove(below: List<SlotPayload>): Int = (below.maxOf { it.level } + 1).coerceAtMost(Container.SLOTS - 1)

        fun decode(bytes: ByteArray): SlotPayload? = try {
            val buffer = ByteBuffer.wrap(bytes)
            if (buffer.get().toInt() != VERSION) return null
            val slot = buffer.get().toInt()
            val level = buffer.get().toInt()
            val rootArea = buffer.get().toInt()
            val replicas = buffer.get().toInt()
            val count = buffer.get().toInt()
            val seq = buffer.long
            val spaceId = ByteArray(16).also { buffer.get(it) }
            val kData = ByteArray(VaultCrypto.KEY).also { buffer.get(it) }
            val kMap = ByteArray(VaultCrypto.KEY).also { buffer.get(it) }
            val lower = List(count) {
                LowerRef(buffer.get().toInt(), buffer.get().toInt(), ByteArray(VaultCrypto.KEY).also { k -> buffer.get(k) })
            }
            SlotPayload(slot, level, rootArea, replicas, seq, spaceId, kData, kMap, lower)
        } catch (_: Exception) {
            null
        }
    }
}

/**
 * Ячейки ключей: восемь одинаковых, все — случайные байты для того, у кого нет пароля. Пароль
 * через Argon2id даёт `K_pw`, из него HKDF выводит ключ каждой ячейки; при входе пробуются все
 * восемь в двух поколениях. Какая открылась — не видно ни снаружи, ни по времени: перебор всегда
 * полный.
 */
object Slots {
    private val INFO = "slot".toByteArray()

    /** `K_pw` из секрета, приведённого [normalizeSecret]. */
    fun deriveKey(container: Container, secret: CharArray): ByteArray {
        val normalized = normalizeSecret(secret).toByteArray()
        try {
            return VaultCrypto.argon2id(normalized, container.salt, container.kdf)
        } finally {
            normalized.wipe()
        }
    }

    /**
     * Один и тот же секрет с разных клавиатур должен сходиться: десятичные цифры любой письменности —
     * в ASCII (ПИН с цифровой клавиатуры и тот же ПИН с раскладки, которая печатает ۴, ४ или 𞥔), затем NFC.
     * Цифр NFC не создаёт, не меняет и ни с чем не составляет: свёртка до него даёт то же, что после.
     */
    fun normalizeSecret(secret: CharArray): String {
        val folded = CharArray(secret.size)
        try {
            val length = foldDigits(CharBuffer.wrap(secret), folded)
            return Normalizer.normalize(String(folded, 0, length), Normalizer.Form.NFC)
        } finally {
            folded.fill('\u0000')
        }
    }

    /** Цифры [text] — такими, какими их видит ключ ([normalizeSecret]): поле ПИН и шкала стойкости мерят то же, что он. */
    fun foldDigits(text: CharSequence): String {
        val out = CharArray(text.length)
        return String(out, 0, foldDigits(text, out))
    }

    /**
     * Свёртка цифр в [out] (не короче [text]), итог — длина. По кодовым точкам, а не по `Char`: цифра за
     * пределами BMP (адлам, чакма, брахми) — пара суррогатов, и половина пары сама по себе не цифра.
     *
     * shortcut: цифру узнаёт ICU телефона ([Character.digit]). Цифры письменностей новее его Юникода (на
     * Android 8 — Юникод 9: ханифи рохинджа, ванчо и другие) свернутся только после обновления системы, и
     * секрет с ними, заданный до обновления, после него не откроется. Своя таблица цифр сняла бы это, но не
     * стоит сопровождения ради клавиатур, которых на таких телефонах нет; да и NFC упирается в тот же потолок
     * со знаками, ещё не назначенными в его Юникоде.
     */
    private fun foldDigits(text: CharSequence, out: CharArray): Int {
        var length = 0
        var i = 0
        while (i < text.length) {
            val cp = Character.codePointAt(text, i)
            val digit = Character.digit(cp, 10)
            if (digit >= 0) out[length++] = '0' + digit else length += Character.toChars(cp, out, length)
            i += Character.charCount(cp)
        }
        return length
    }

    private fun slotKey(kpw: ByteArray, salt: ByteArray, index: Int): ByteArray =
        VaultCrypto.hkdf(kpw, salt, INFO + index.toByte())

    private fun aad(index: Int, generation: Int): ByteArray = INFO + index.toByte() + generation.toByte()

    /** Ячейка, которую открывает `K_pw`, с её индексом; null — ни одна. Поколение — с бóльшим `seq`. */
    fun unlock(container: Container, kpw: ByteArray): Pair<Int, SlotPayload>? {
        var found: Pair<Int, SlotPayload>? = null
        for (index in 0 until Container.SLOTS) {
            val key = slotKey(kpw, container.salt, index)
            for (generation in 0 until Container.GENERATIONS) {
                val plain = VaultCrypto.open(key, aad(index, generation), container.readSlot(index, generation)) ?: continue
                val payload = SlotPayload.decode(plain)
                plain.wipe()
                if (payload != null && payload.slot == index && (found == null || payload.seq > found.second.seq)) {
                    found?.second?.wipe()
                    found = index to payload
                } else payload?.wipe()
            }
            key.wipe()
        }
        return found
    }

    /** Пишет payload в поколение `seq % 2`: прежнее поколение остаётся целым до следующей записи. */
    fun write(container: Container, index: Int, kpw: ByteArray, payload: SlotPayload) {
        require(payload.slot == index) { "ячейка не своя" }
        val key = slotKey(kpw, container.salt, index)
        val generation = (payload.seq % Container.GENERATIONS).toInt()
        val plain = payload.encode()
        try {
            container.writeSlot(index, generation, VaultCrypto.seal(key, aad(index, generation), plain))
        } finally {
            key.wipe()
            plain.wipe()
        }
        container.force()
    }

    /**
     * [write], а второе поколение ячейки — случайные байты: в нём прежний ключ этого пространства, а у нового — может
     * быть, ключ неизвестного, чья ячейка ему досталась (RFC 6.7). Двое в одной ячейке стёрли бы друг друга позже.
     */
    fun replace(container: Container, index: Int, kpw: ByteArray, payload: SlotPayload) {
        write(container, index, kpw, payload)
        container.writeSlot(index, ((payload.seq + 1) % Container.GENERATIONS).toInt(), VaultCrypto.random(Container.SLOT_BYTES))
        container.force()
    }

    /** Оба поколения ячейки — случайные байты. */
    fun erase(container: Container, index: Int) {
        for (generation in 0 until Container.GENERATIONS) {
            container.writeSlot(index, generation, VaultCrypto.random(Container.SLOT_BYTES))
        }
        container.force()
    }

    /**
     * Смена пароля: тот же payload с `seq + 1` в другое поколение, затем прежнее поколение — в случайные
     * байты. Крах между шагами оставляет два читаемых поколения с разными ключами: ячейку открывают оба пароля, каждый —
     * своё поколение, пока смену не повторят (RFC 6.6).
     */
    fun changePassword(container: Container, index: Int, payload: SlotPayload, newKpw: ByteArray): SlotPayload {
        val next = payload.copy(seq = payload.seq + 1)
        replace(container, index, newKpw, next)
        return next
    }

    /** Случайный индекс не из [taken]: ячейки неизвестных пространств неотличимы от свободных. */
    fun pickFree(taken: Set<Int>, count: Int = Container.SLOTS): Int? {
        val free = (0 until count).filter { it !in taken }
        return if (free.isEmpty()) null else free[VaultCrypto.randomInt(free.size)]
    }
}
