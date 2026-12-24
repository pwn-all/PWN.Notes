package com.pwnall.note

import com.pwnall.note.vault.Container
import com.pwnall.note.vault.QuickAccess
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.KeyStoreException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** F-29: мгновенный промах Keystore не должен заводить ключ заново — он заменил бы прежний. */
class QuickAccessKeyTest {
    @get:Rule val temp = TemporaryFolder()
    private val original = QuickAccess.present
    private val originalLookup = BioKey.lookup

    @After fun restore() {
        QuickAccess.present = original
        BioKey.lookup = originalLookup
    }

    @Test fun `ключ отпечатка заметок, нашедшийся на повторе, не заменяется новым`() {
        val key = SecretKeySpec(ByteArray(32) { it.toByte() }, "AES")
        var calls = 0
        BioKey.lookup = { if (++calls >= 2) key else null }
        val cipher = BioKey.encryptCipher()!!
        val sealed = cipher.doFinal("ключ заметки".toByteArray())
        val plain = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, cipher.iv)) }.doFinal(sealed)
        assertEquals("ключ заметки", plain.decodeToString())
    }

    /** Null означает «привязки больше нет», и быстрый вход по нему выключают насовсем. */
    @Test fun `сбой Keystore при входе — исключение, а не пропавший ключ`() {
        Container.create(File(temp.root, "vault"), 16).use { container ->
            // На JVM Keystore нет вовсе: любое обращение к нему — сбой.
            assertThrows(KeyStoreException::class.java) { QuickAccess.decryptCipher(container) }
            val secret = SecretKeySpec(ByteArray(32), "AES")
            fun cipher() = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, secret, GCMParameterSpec(128, ByteArray(12))) }
            assertNull(QuickAccess.unwrap(container, cipher()))
        }
    }

    @Test fun `ключ, нашедшийся на повторе, не заводится заново`() {
        var calls = 0
        QuickAccess.present = { ++calls >= 2 }
        assertTrue(QuickAccess.ensureKey())
        assertEquals(2, calls)
    }

    @Test fun `сбой проверки — ничего не заводить`() {
        QuickAccess.present = { throw IllegalStateException("keystore2") }
        assertFalse(QuickAccess.ensureKey())
    }

    @Test fun `заводит только после всех повторов`() {
        var calls = 0
        QuickAccess.present = { calls++; false }
        // На JVM Keystore нет: создание падает, но до него доходит только после трёх «нет».
        assertFalse(QuickAccess.ensureKey())
        assertEquals(3, calls)
    }
}
