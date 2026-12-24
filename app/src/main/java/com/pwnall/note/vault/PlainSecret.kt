package com.pwnall.note.vault

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.annotation.VisibleForTesting
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Обычный режим: у первого пространства не пароль, а случайный секрет, запечатанный ключом Keystore без
 * биометрии и без подтверждения. Хранилище открывается само; файлы, унесённые с телефона, без его
 * Keystore не открываются. Человек задал пароль — секрет и ключ стираются ([drop]).
 *
 * Тот же секрет — код восстановления: его показывают при создании и в настройках, и он входит в поле пароля.
 * Без него ключ Keystore был бы единственным путём к заметкам, и сбой Keystore стоил бы их все.
 */
object PlainSecret {
    private const val ALIAS = "vault_plain"
    private const val TAG_BITS = VaultCrypto.TAG * 8
    private const val RECHECKS = 3
    private const val RECHECK_MS = 100L
    private const val ALPHABET = "0123456789abcdefghjkmnpqrstvwxyz"
    private const val CODE_CHARS = 32
    private const val GROUP = 4

    /**
     * Код восстановления: 32 знака по 5 бит (160 бит) группами по четыре через дефис — «k3m9-…». Строчные и
     * цифры без похожих (Crockford: нет i, l, o, u) — его переписывают на бумагу и набирают с телефонной
     * клавиатуры. Проходит [com.pwnall.note.Strength.acceptable] как пароль.
     */
    fun generate(): CharArray {
        val bytes = VaultCrypto.random(CODE_CHARS)
        // 256 делится на 32 нацело: младшие пять бит байта равновероятны.
        val symbols = CharArray(CODE_CHARS) { ALPHABET[bytes[it].toInt() and 31] }
        bytes.wipe()
        return grouped(symbols).also { symbols.fill('\u0000') }
    }

    /**
     * Код так, как его переписали: заглавными, с пробелами, без дефисов, с I, L и O вместо 1 и 0 (Crockford).
     * null — на код не похоже или это уже в точности он: второй попытки входа не нужно. Вход пробует сначала
     * набранное как есть — пароль, случайно похожий на код, так и открывает своё пространство.
     */
    fun canonical(typed: CharArray): CharArray? {
        val code = read(typed) ?: return null
        if (!code.contentEquals(typed)) return code
        code.fill('\u0000')
        return null
    }

    /** В точности ли это код восстановления — каким бывает секрет обычного режима. */
    fun isCode(secret: CharArray): Boolean {
        val code = read(secret) ?: return false
        return code.contentEquals(secret).also { code.fill('\u0000') }
    }

    /** Код, как его ни набрали, — в точном виде; null — не код. */
    private fun read(typed: CharArray): CharArray? {
        val symbols = CharArray(CODE_CHARS)
        try {
            var count = 0
            for (c in typed) {
                val symbol = when (val low = c.lowercaseChar()) {
                    ' ', '-' -> continue
                    'i', 'l' -> '1'
                    'o' -> '0'
                    else -> low.takeIf { it in ALPHABET } ?: return null
                }
                if (count == CODE_CHARS) return null
                symbols[count++] = symbol
            }
            return if (count == CODE_CHARS) grouped(symbols) else null
        } finally {
            symbols.fill('\u0000')
        }
    }

    private fun grouped(symbols: CharArray): CharArray {
        val out = CharArray(CODE_CHARS + CODE_CHARS / GROUP - 1)
        var at = 0
        for (i in 0 until CODE_CHARS) {
            if (i > 0 && i % GROUP == 0) out[at++] = '-'
            out[at++] = symbols[i]
        }
        return out
    }

    /** Запечатывает секрет для настроек: nonce и шифротекст в base64. */
    fun seal(secret: CharArray): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key(create = true)) }
        check(cipher.iv.size == VaultCrypto.NONCE)
        val plain = ByteArray(secret.size) { secret[it].code.toByte() }
        try {
            return Base64.encodeToString(cipher.iv + cipher.doFinal(plain), Base64.NO_WRAP)
        } finally {
            plain.wipe()
        }
    }

    /**
     * Null — ключа нет и на повторах или запечатанное не им. keystore2 на своём сбое отвечает «такого нет»,
     * поэтому промах перепроверяется ещё [RECHECKS] раза, как у [com.pwnall.note.Alarms]: мгновенный сбой
     * не должен выглядеть потерей ключа. Блокирует до 0,3 с — звать не с главного потока.
     */
    fun open(sealed: String): CharArray? {
        repeat(RECHECKS) { attempt ->
            openOnce(sealed)?.let { return it }
            if (attempt < RECHECKS - 1) Thread.sleep(RECHECK_MS)
        }
        return null
    }

    /** Ключ, если он есть; не заводит. Подменяют только тесты: промах Keystore иначе не воспроизвести. */
    @VisibleForTesting
    internal var lookup: () -> SecretKey? = { key(create = false) }

    private fun openOnce(sealed: String): CharArray? = runCatching {
        val key = lookup() ?: return null
        val bytes = Base64.decode(sealed, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, bytes, 0, VaultCrypto.NONCE))
        }
        val plain = cipher.doFinal(bytes, VaultCrypto.NONCE, bytes.size - VaultCrypto.NONCE)
        CharArray(plain.size) { plain[it].toInt().toChar() }.also { plain.wipe() }
    }.getOrNull()

    fun drop() {
        runCatching { KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(ALIAS) }
    }

    @Synchronized
    private fun key(create: Boolean): SecretKey? {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        if (!create) return null
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }
}
