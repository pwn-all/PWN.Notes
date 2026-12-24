package com.pwnall.note

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Имя вложения приезжает снаружи — из чужой выгрузки или пакета синхронизации. Прежде путь в таком
 * имени выводил запись из папки вложений к самой базе заметок; теперь имя — ключ записи хранилища,
 * но чужое имя с путём, пустое или слишком длинное всё равно не принимается.
 */
class MediaPathTest {
    @Test
    fun `обычное имя вложения проходит`() {
        assertTrue(validMediaName("0f8a-1234.jpg"))
        assertTrue(validMediaName("a.bin.enc"))
        assertTrue(validMediaName("Скан 12.03 стр 1.pdf"))
        // 3.x брал расширение из чужого имени как есть: «Отчёт.v2\\итог».
        assertTrue(validMediaName("0f8a-1234.v2\\итог"))
        assertTrue(validMediaName("0f8a-1234.v2\\итог.enc"))
    }

    @Test
    fun `выход из папки вложений не проходит`() {
        listOf(
            "../notes.db",
            "../../databases/notes.db",
            "a/../../b",
            "sub/file.jpg",
            "/etc/passwd",
            "..\\notes.db",
            "a\\..\\..\\notes.db",
            "a\\..",
            "",
            ".",
            "..",
            "x".repeat(300),
            "nul\u0000.jpg",
        ).forEach { name ->
            assertFalse("имя «$name» должно быть отвергнуто", validMediaName(name))
        }
    }

    /** Ровно тот путь, которым чужой архив дотянулся бы до базы заметок. */
    @Test
    fun `имя из архива не уводит запись к базе заметок`() {
        val entry = "media/../../databases/notes.db"
        assertFalse(validMediaName(entry.removePrefix("media/")))
    }
}
