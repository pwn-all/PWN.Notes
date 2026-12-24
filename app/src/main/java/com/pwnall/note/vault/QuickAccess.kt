package com.pwnall.note.vault

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import androidx.annotation.VisibleForTesting
import java.security.KeyStore
import java.security.KeyStoreException
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Быстрый вход: ключи одного пространства под ключом Keystore, который отдаёт их только после
 * сильной биометрии. Хранится не пароль, а то же, что открывает пароль, — payload ячейки.
 *
 * Область в заголовке контейнера есть всегда: случайные байты, пока быстрый вход не включён. Ключ
 * `vault_quick` заводится при первом запуске на телефоне с биометрией, а не при включении: его
 * существование в Keystore тогда говорит только о телефоне, не о выборе человека.
 *
 * Отключение — стирание области, пароля не требует: это защита перед передачей телефона, а не
 * раскрытие.
 */
object QuickAccess {
    private const val ALIAS = "vault_quick"
    private const val TAG_BITS = VaultCrypto.TAG * 8
    private const val RECHECKS = 3
    private const val RECHECK_MS = 100L

    /**
     * Заводит ключ, если его точно нет. keystore2 на своём сбое отвечает «такого нет», а новый ключ под тем же
     * именем заменил бы прежний — и включённый быстрый вход перестал бы открываться (F-29). Поэтому отсутствие
     * перепроверяется [RECHECKS] раза, как у [PlainSecret]; любой сбой — ничего не заводить. Блокирует до 0,2 с.
     */
    fun ensureKey(): Boolean = runCatching { !absent() || key(create = true) != null }.getOrDefault(false)

    private fun absent(): Boolean {
        repeat(RECHECKS) { attempt ->
            if (present()) return false
            if (attempt < RECHECKS - 1) Thread.sleep(RECHECK_MS)
        }
        return true
    }

    /** Есть ли ключ. Подменяют только тесты: промах Keystore иначе не воспроизвести. */
    @VisibleForTesting
    internal var present: () -> Boolean = { KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.containsAlias(ALIAS) }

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
                .setUserAuthenticationRequired(true)
                .setInvalidatedByBiometricEnrollment(true)
                .apply {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
                    } else {
                        @Suppress("DEPRECATION")
                        setUserAuthenticationValidityDurationSeconds(-1)
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) setUnlockedDeviceRequired(true)
                }
                .build(),
        )
        return generator.generateKey()
    }

    /** Ключ инвалидирован (новый отпечаток) или пропал: заводим заново, прежняя область ничего не откроет. */
    private fun reset() {
        runCatching {
            KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(ALIAS)
        }
    }

    /**
     * Шифр для включения: его отдают в `BiometricPrompt.CryptoObject`. Null — ключа нет и завести нельзя.
     * Ключ, инвалидированный новым отпечатком, заводится заново: иначе быстрый вход не включался бы
     * до очистки данных приложения. Новый ключ ничего сверх прежнего не говорит — ключ и так есть с
     * первого запуска на телефоне с биометрией.
     */
    fun encryptCipher(): Cipher? = runCatching {
        try {
            initEncrypt()
        } catch (_: KeyPermanentlyInvalidatedException) {
            reset()
            initEncrypt()
        }
    }.getOrNull()

    private fun initEncrypt(): Cipher {
        check(ensureKey()) { "ключ не завёлся" }
        return Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key(create = false) ?: throw missed()) }
    }

    /** Ключ есть или мог быть, но сейчас его не отдали: пробуют снова, ничего не сбрасывая. */
    private fun missed() = KeyStoreException("ключ не отдан")

    /**
     * Шифр для входа: его отдают в `BiometricPrompt.CryptoObject`. Null — ключа точно нет или он
     * инвалидирован (новый отпечаток): область уже не открыть ничем, ключ пересоздаётся, остаётся
     * вход паролем. Прочий сбой Keystore — исключение: он проходит сам, и быстрый вход остаётся включён.
     *
     * shortcut: область занимает одно поколение, второе всегда случайное — так биометрию
     * спрашивают один раз. Сорванная запись области стоит лишь быстрого входа, пароль остаётся.
     */
    fun decryptCipher(container: Container): Cipher? {
        val secret = key(create = false) ?: if (absent()) return null else throw missed()
        val area = container.readQuick(0)
        return try {
            Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.DECRYPT_MODE, secret, GCMParameterSpec(TAG_BITS, area, 0, VaultCrypto.NONCE))
            }
        } catch (_: KeyPermanentlyInvalidatedException) {
            reset()
            null
        }
    }

    /** После подтверждения биометрией: payload пространства из области; null — область не привязана. Сбой Keystore — исключение. */
    fun unwrap(container: Container, authed: Cipher): SlotPayload? {
        val area = container.readQuick(0)
        authed.updateAAD(AAD)
        val plain = try {
            authed.doFinal(area, VaultCrypto.NONCE, area.size - VaultCrypto.NONCE)
        } catch (_: AEADBadTagException) {
            return null
        }
        val payload = SlotPayload.decode(plain)
        plain.wipe()
        return payload
    }

    /** Привязывает пространство: payload под ключ Keystore. Шифр — уже подтверждённый биометрией [encryptCipher]. */
    fun wrap(container: Container, authed: Cipher, payload: SlotPayload): Boolean {
        authed.updateAAD(AAD)
        val plain = payload.encode()
        val sealed = runCatching { authed.doFinal(plain) }.getOrNull()
        plain.wipe()
        if (sealed == null || authed.iv.size != VaultCrypto.NONCE) return false
        val area = ByteArray(Container.SLOT_BYTES)
        authed.iv.copyInto(area)
        sealed.copyInto(area, VaultCrypto.NONCE)
        container.writeQuick(0, area)
        container.writeQuick(1, VaultCrypto.random(Container.SLOT_BYTES))
        container.force()
        return true
    }

    /** Оба поколения — случайные байты. Без пароля и без биометрии: отключить может кто угодно, открыть — нет. */
    fun disable(container: Container) {
        for (generation in 0 until Container.GENERATIONS) {
            container.writeQuick(generation, VaultCrypto.random(Container.SLOT_BYTES))
        }
        container.force()
    }

    private val AAD = "quick".toByteArray()
}
