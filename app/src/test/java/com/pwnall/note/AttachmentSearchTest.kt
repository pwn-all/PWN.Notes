package com.pwnall.note

import org.junit.Assert.assertEquals
import org.junit.Test

class AttachmentSearchTest {
    @Test
    fun текст_снимков_и_файлов_собирается_отдельно_от_текста_заметки() {
        val blocks = listOf(
            Block(html = "покупки"),
            Block(type = BlockType.IMAGE, file = "a.jpg", transcript = "Чек  №42\nмолоко"),
            Block(type = BlockType.FILE, file = "b.pdf", html = "b.pdf", transcript = "договор"),
            Block(type = BlockType.AUDIO, file = "c.m4a", transcript = "голос"),
        )
        assertEquals("Чек №42 молоко договор", attachedOf(blocks))
        // Превью и обычный поиск текста вложений не видят: он только в attached.
        assertEquals("покупки голос", plainOf(blocks))
    }

    @Test
    fun поиск_смотрит_в_текст_вложений_только_со_значком() {
        val note = Note(id = "n", title = "Покупки", plain = "список", attached = "чек молоко")
        val locked = note.copy(id = "e", encrypted = true, attached = "молоко")
        assertEquals(emptyList<Note>(), filterNotes(listOf(note), "молоко"))
        assertEquals(listOf(note), filterNotes(listOf(note, locked), "молоко", attachments = true))
    }
}
