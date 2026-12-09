// SPDX-License-Identifier: Apache-2.0
package com.pwnall.note.vault

import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Параметры Argon2id. Лежат в заголовке контейнера: подобранные при создании, они переживают обновления. */
class KdfParams(val memoryKb: Int, val iterations: Int, val parallelism: Int) {
    init {
        require(memoryKb in 1024..4_194_304 && iterations in 1..64 && parallelism in 1..16) { "параметры KDF" }
    }

    companion object {
        /** RFC 9106 §4, второй вариант, с одним потоком: телефону хватает, а памяти не жалко. */
        val DEFAULT = KdfParams(memoryKb = 64 * 1024, iterations = 3, parallelism = 1)
    }
}

/**
 * Примитивы хранилища: только то, что есть в JCE и в BouncyCastle (Argon2id). Ключи — голые
 * массивы: их можно обнулить, в отличие от [SecretKeySpec], который копирует ключ внутрь себя.
 */
object VaultCrypto {
    const val NONCE = 12
    const val TAG = 16
    const val KEY = 32

    private val random = SecureRandom()

    fun random(count: Int): ByteArray = ByteArray(count).also { random.nextBytes(it) }

    fun randomInt(bound: Int): Int = random.nextInt(bound)

    /**
     * `nonce ‖ шифротекст ‖ тег`. Nonce — случайный на каждый вызов: блок никогда не переписывается
     * под тем же ключом с тем же nonce, а предел случайных nonce (2³² на ключ) здесь недостижим.
     */
    internal fun seal(key: ByteArray, aad: ByteArray, plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val nonce = random(NONCE)
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG * 8, nonce))
        cipher.updateAAD(aad)
        val out = ByteArray(NONCE + plain.size + TAG)
        nonce.copyInto(out)
        cipher.doFinal(plain, 0, plain.size, out, NONCE)
        return out
    }

    /**
     * Null — не тот ключ, не те AAD или подменённые байты. Error (нехватка памяти) не глотается: иначе
     * новейшее поколение корня молча не открылось бы и пространство откатилось к старому.
     */
    internal fun open(key: ByteArray, aad: ByteArray, blob: ByteArray): ByteArray? = try {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG * 8, blob, 0, NONCE))
        cipher.updateAAD(aad)
        cipher.doFinal(blob, NONCE, blob.size - NONCE)
    } catch (_: Exception) {
        null
    }

    /** HKDF-SHA256 (RFC 5869): extract по соли, expand по info. */
    internal fun hkdf(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int = KEY): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(salt, "HmacSHA256"))
        val prk = mac.doFinal(ikm)
        mac.init(SecretKeySpec(prk, "HmacSHA256"))
        val out = ByteArray(length)
        var previous = ByteArray(0)
        var filled = 0
        var counter = 1
        while (filled < length) {
            mac.update(previous)
            mac.update(info)
            mac.update(counter.toByte())
            previous = mac.doFinal()
            val take = minOf(previous.size, length - filled)
            previous.copyInto(out, filled, 0, take)
            filled += take
            counter++
        }
        prk.fill(0)
        previous.fill(0)
        return out
    }

    internal fun argon2id(secret: ByteArray, salt: ByteArray, params: KdfParams): ByteArray {
        val generator = Argon2BytesGenerator()
        generator.init(
            Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
                .withVersion(Argon2Parameters.ARGON2_VERSION_13)
                .withMemoryAsKB(params.memoryKb)
                .withIterations(params.iterations)
                .withParallelism(params.parallelism)
                .withSalt(salt)
                .build(),
        )
        val out = ByteArray(KEY)
        generator.generateBytes(secret, out)
        return out
    }

    /**
     * Поток байт, неотличимый от случайного: AES-CTR на одноразовом ключе из [random]. Нужен там,
     * где случайных байт нужны гигабайты (создание и рост контейнера) или много блоков сразу:
     * `SecureRandom` в десять раз медленнее, а по качеству для заполнителя разницы нет — ключ
     * забывается тут же.
     */
    class Filler {
        private val cipher = Cipher.getInstance("AES/CTR/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(random(KEY), "AES"), IvParameterSpec(random(16)))
        }

        /** CTR над нулями — сам ключевой поток: шифруем обнулённый участок на месте, без буфера нулей. */
        fun fill(buffer: ByteArray, offset: Int = 0, length: Int = buffer.size - offset) {
            if (length <= 0) return
            buffer.fill(0, offset, offset + length)
            cipher.update(buffer, offset, length, buffer, offset)
        }
    }
}

fun ByteArray.wipe() = fill(0)

internal fun Int.be(): ByteArray = byteArrayOf((this ushr 24).toByte(), (this ushr 16).toByte(), (this ushr 8).toByte(), toByte())
