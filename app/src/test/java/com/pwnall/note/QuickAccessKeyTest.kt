package com.pwnall.note

import com.pwnall.note.vault.QuickAccess
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** F-29: мгновенный промах Keystore не должен заводить ключ заново — он заменил бы прежний. */
class QuickAccessKeyTest {
    private val original = QuickAccess.present

    @After fun restore() { QuickAccess.present = original }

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
