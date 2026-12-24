package com.pwnall.note

import com.pwnall.note.ui.passwordKnown
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.io.IOException

/** Кто угадывает пароль хранилища, платит паузами в любом окне, которое о паролях отвечает (RFC 6.3). */
class PasswordCounterTest {

    @Test
    fun `догадка без названного пароля — промах и тогда, когда она верна`() {
        assertEquals(false, passwordKnown(PasswordInUseException(), named = false))
        // Назвал верный пароль — занятый новый он просто выбрал неудачно.
        assertEquals(true, passwordKnown(PasswordInUseException(), named = true))
        assertEquals(false, passwordKnown(WrongPasswordException(), named = true))
        // Не подошёл секрет самого телефона: человек ничего не угадывал.
        assertNull(passwordKnown(WrongPasswordException(), named = false))
    }

    @Test
    fun `удача снимает счёт, только если пароль назван, а поломка — не ответ`() {
        assertEquals(true, passwordKnown(null, named = true))
        assertNull(passwordKnown(null, named = false))
        assertNull(passwordKnown(IOException(), named = true))
        assertNull(passwordKnown(IOException(), named = false))
    }

    @Test
    fun `о пароле хранилища отвечают только со счётом промахов`() {
        val asks = Regex("""\bVault\.(?:unlock|opensSpace|createSpace|changePassword)\(""")
        val counter = Regex("""\bcounted(?:Action)?\(prefs, .+?\) \{""")
        // Рабочий каталог юнит-тестов — модуль `app`.
        val uncounted = File("src/main/java").walkTopDown().filter { it.extension == "kt" }.flatMap { file ->
            val text = file.readText()
            val counted = counter.findAll(text).map { it.range.last..closing(text, it.range.last) }.toList()
            asks.findAll(text).filter { ask -> counted.none { ask.range.first in it } }
                .map { file.name to text.substring(it.range.first, text.indexOf('\n', it.range.first)) }
        }.toList()
        assertEquals(
            listOf(
                // Перенос открывает то, что сам только что записал.
                "Migration.kt" to """Vault.unlock(app, secret, window = window) ?: throw IOException("не открылось")""",
                // Обычный режим: секрет хранит телефон, человек ничего не набирал.
                "VaultScreens.kt" to "Vault.unlock(context, it, onlyIfLocked = true, auto = !retried) != null }",
            ),
            uncounted.sortedBy { it.first },
        )
    }

    /** Место скобки, закрывающей ту, что стоит в [open]. */
    private fun closing(text: String, open: Int): Int {
        var depth = 0
        for (i in open until text.length) {
            if (text[i] == '{') depth++
            if (text[i] == '}' && --depth == 0) return i
        }
        error("скобка не закрыта")
    }
}
