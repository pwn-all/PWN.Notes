package com.pwnall.note

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.util.Base64
import javax.crypto.SecretKey

/**
 * Договор [Crypto] на краях: хэш ПИНа не меняется от выпуска к выпуску, а битые соль и шифротекст
 * из чужой копии дают «не тот пароль», а не падение или часы работы процессора.
 */
class CryptoContractTest {

    private val salt = ByteArray(16) { it.toByte() }

    @Test
    fun `ключ не выводится из пустого пароля и из числа итераций вне пределов`() {
        for (iterations in listOf(0, -1, 10_000_001)) {
            assertThrows("итераций: $iterations", IllegalArgumentException::class.java) {
                Crypto.deriveKey("pw", salt, iterations)
            }
        }
        assertThrows(IllegalArgumentException::class.java) { Crypto.deriveKey("", salt, 1000) }
    }

    /** Число итераций приезжает в чужой копии: огромное или отрицательное отсекается до PBKDF2. */
    @Test
    fun `число итераций из соли проходит через потолок`() {
        for (stored in listOf("20000000:AAAA", "-5:AAAA")) {
            val (iterations, _) = Crypto.kdfOf(stored)
            assertThrows(stored, IllegalArgumentException::class.java) {
                Crypto.deriveKey("pw", salt, iterations)
            }
        }
        assertEquals(20_000_000, Crypto.kdfOf("20000000:AAAA").first)
    }

    /** Нечисло впереди — исключение, которое вызывающий заворачивает в runCatching. */
    @Test
    fun `соль с нечислом впереди не разбирается`() {
        for (stored in listOf("abc:AAAA", "99999999999:AAAA", ":AAAA")) {
            assertThrows(stored, NumberFormatException::class.java) { Crypto.kdfOf(stored) }
        }
    }

    @Test
    fun `соль делится по первому двоеточию, без двоеточия — прежнее число`() {
        assertEquals(1 to "2:3", Crypto.kdfOf("1:2:3"))
        assertEquals(OLD_PBKDF2_ITERATIONS to "", Crypto.kdfOf(""))
    }

    @Test
    fun `обрезанный шифротекст не расшифровывается`() {
        val key = Crypto.deriveKey("pw", salt, 1000)
        val blob = Crypto.encrypt(key, "текст".toByteArray())

        assertNull(Crypto.decrypt(key, ByteArray(0)))
        assertNull(Crypto.decrypt(key, ByteArray(11)))
        assertNull(Crypto.decrypt(key, blob.copyOf(12)))
        assertNull(Crypto.decrypt(key, blob.copyOf(blob.size - 1)))
    }

    @Test
    fun `подмена одного байта в iv или в метке отвергается`() {
        val key = Crypto.deriveKey("pw", salt, 1000)
        val blob = Crypto.encrypt(key, "текст".toByteArray())

        for (i in listOf(0, blob.lastIndex)) {
            val tampered = blob.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() }
            assertNull("байт $i", Crypto.decrypt(key, tampered))
        }
        assertEquals("текст", Crypto.decrypt(key, blob)?.decodeToString())
    }

    /** Ответ «чужой ключ» оставил бы файл под прежним паролем: после его смены открыть было бы нечем. */
    @Test
    fun `нехватка памяти при расшифровке — не чужой ключ`() {
        val starved = object : SecretKey {
            override fun getAlgorithm() = "AES"
            override fun getFormat() = "RAW"
            override fun getEncoded() = throw OutOfMemoryError()
        }
        val blob = Crypto.encrypt(Crypto.deriveKey("pw", salt, 1000), "текст".toByteArray())

        assertThrows(OutOfMemoryError::class.java) { Crypto.decrypt(starved, blob) }
    }
}
