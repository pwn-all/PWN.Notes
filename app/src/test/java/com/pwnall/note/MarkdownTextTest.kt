package com.pwnall.note

import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import com.pwnall.note.ui.MarkdownText
import org.junit.Assert.assertEquals
import org.junit.Test

/** Поле разметки и блоки заметки: блоки меняют и мимо поля, а правка в поле ничего из этого не стирает. */
class MarkdownTextTest {
    private val sound = Block(type = BlockType.AUDIO, file = "a.m4a", durationMs = 5_000)

    private fun blocksOf(vararg blocks: Block) = SnapshotStateList<Block>().apply { addAll(blocks) }

    /** Дописать [piece] в конец — как это делает поле, в котором стоит нынешний текст. */
    private fun MarkdownText.append(piece: String) {
        val shown = value
        type(TextFieldValue(shown.text + piece, TextRange(shown.text.length + piece.length)), shown)
    }

    @Test
    fun `вложение, что легло мимо текста, переживает следующую букву`() {
        val blocks = blocksOf(Block(html = "первая"))
        val text = MarkdownText(blocks)
        text.append(" строка")

        blocks.add(sound)
        text.append("\nещё")

        assertEquals(listOf("первая строка", "", "ещё"), blocks.map { it.html })
        assertEquals(sound, blocks[1])
    }

    @Test
    fun `откат, правка строки и новое имя файла видны в тексте сразу`() {
        val blocks = blocksOf(Block(html = "сейчас"), sound)
        val text = MarkdownText(blocks)
        text.append("\nхвост")

        blocks[0] = blocks[0].copy(html = "исправлено")
        assertEquals(blocksToMarkdown(blocks).trimEnd('\n'), text.value.text)
        blocks[1] = blocks[1].copy(file = "b.m4a.enc")
        assertEquals(blocksToMarkdown(blocks).trimEnd('\n'), text.value.text)
        assertEquals("курсор — в конце", TextRange(text.value.text.length), text.value.selection)

        blocks.clear()
        blocks.add(Block(html = "прежняя версия"))
        text.append("!")
        assertEquals(listOf("прежняя версия!"), blocks.map { it.html })
    }

    @Test
    fun `набранное остаётся как набрано, а движение курсора блоков не меняет`() {
        val blocks = blocksOf(Block())
        val text = MarkdownText(blocks)
        text.append("* дело")
        val parsed = blocks.toList()

        text.type(text.value.copy(selection = TextRange(2)), text.value)

        assertEquals("* дело", text.value.text)
        assertEquals(TextRange(2), text.value.selection)
        assertEquals(parsed, blocks.toList())
        // После визуального режима текст открывают собранным заново.
        text.rebuild()
        assertEquals("- дело", text.value.text)
    }

    @Test
    fun `расшифровка записи не двигает курсор посреди набора`() {
        val blocks = blocksOf(Block(html = "до"), sound)
        val text = MarkdownText(blocks)
        text.append("\n* после")
        text.type(text.value.copy(selection = TextRange(1)), text.value)
        val typed = text.value

        blocks[1] = blocks[1].copy(transcript = "о чём говорили")

        assertEquals(typed, text.value)
        text.append("!")
        assertEquals("о чём говорили", blocks[1].transcript)
    }

    @Test
    fun `опоздавшая правка поля не стирает лёгшее в том же кадре`() {
        val blocks = blocksOf(Block(html = "текст"))
        val text = MarkdownText(blocks)
        val shown = text.value

        // Две буквы одного кадра: поле ещё не перечитало текст, но обе — его собственные.
        text.type(TextFieldValue("текст1"), shown)
        text.type(TextFieldValue("текст12"), shown)
        assertEquals(listOf("текст12"), blocks.map { it.html })

        blocks.add(sound)
        text.type(TextFieldValue("текст123"), shown)
        assertEquals(sound, blocks.last())
    }

    @Test
    fun `вставленное в текст вложение узнаётся со всем, чего в строке нет`() {
        val blocks = blocksOf(Block(html = "до"), Block(html = "после"))
        val text = MarkdownText(blocks)
        text.expect(sound)
        text.edit(TextFieldValue("до\n" + blocksToMarkdown(listOf(sound)).trim() + "\nпосле"))
        assertEquals(sound, blocks[1])

        // Строку вырезали и вставили в другое место: длительность записи с ней.
        text.edit(TextFieldValue("до\nпосле"))
        text.append("\n" + blocksToMarkdown(listOf(sound)).trim())
        assertEquals(sound, blocks.last())
    }
}
