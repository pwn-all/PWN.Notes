package com.pwnall.note

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Разбор Markdown при ввозе: в блоки попадает то, что редактор умеет показать. */
class ImportTest {

    @Test
    fun `заголовки, списки и чек-листы становятся своими блоками`() {
        val blocks = markdownToBlocks(
            """
            # Заголовок
            обычная строка
            - пункт
            1. первый
            - [x] сделано
            - [ ] не сделано
            """.trimIndent()
        )

        assertEquals(
            listOf(
                BlockType.HEAD, BlockType.TEXT, BlockType.BULLET,
                BlockType.NUMBER, BlockType.CHECK, BlockType.CHECK,
            ),
            blocks.map { it.type },
        )
        assertTrue("галочка не отмечена", blocks[4].done)
        assertTrue("галочка отмечена зря", !blocks[5].done)
    }

    @Test
    fun `код в кавычках не разбирается как разметка`() {
        val blocks = markdownToBlocks("вот `a * b` и `**не жирный**`")

        assertEquals("вот <tt>a * b</tt> и <tt>**не жирный**</tt>", blocks.single().html)
    }

    @Test
    fun `обратная черта снимает разметку со знака`() {
        assertEquals("*не курсив*", markdownToBlocks("""\*не курсив\*""").single().html)
        assertEquals("&lt;тег&gt;", markdownToBlocks("""\<тег\>""").single().html)
    }

    @Test
    fun `тройная метка это жирный курсив`() {
        assertEquals("<b><i>оба</i></b>", markdownToBlocks("***оба***").single().html)
    }

    @Test
    fun `адрес в угловых скобках становится ссылкой`() {
        assertEquals(
            """<a href="https://a.b">https://a.b</a>""",
            markdownToBlocks("<https://a.b>").single().html,
        )
    }

    @Test
    fun `ссылка через метку берёт адрес снизу`() {
        val blocks = markdownToBlocks(
            """
            вот [текст][метка] и [сама]

            [метка]: https://a.b
            [сама]: https://c.d
            """.trimIndent()
        )

        assertEquals(
            """вот <a href="https://a.b">текст</a> и <a href="https://c.d">сама</a>""",
            blocks.first().html,
        )
        assertTrue("определения ссылок остались текстом", blocks.size == 1)
    }

    @Test
    fun `строка вида метка и слово, на которую никто не ссылается, остаётся текстом`() {
        val chat = "[Анна]: привет\n[Борис]: здравствуй\nвсё"
        assertEquals(chat.lines(), markdownToBlocks(chat).map { it.html })
        // Убирается только то определение, чей адрес взяла ссылка, — и метка в чужом определении ссылкой не считается.
        assertEquals(
            listOf("""<a href="https://c.d">текст</a>""", "[метка]: первое", "[запас]: слово"),
            markdownToBlocks("[текст][метка]\n\n[метка]: первое\n[метка]: https://c.d\n[запас]: слово").map { it.html },
        )
    }

    @Test
    fun `галочка и ссылка между заметками не путаются с меткой`() {
        val blocks = markdownToBlocks(
            """
            - [ ] дело
            [[Другая заметка]]

            [метка]: https://a.b
            """.trimIndent()
        )

        assertEquals(BlockType.CHECK, blocks[0].type)
        assertEquals("[[Другая заметка]]", blocks[1].html)
    }

    @Test
    fun `уровень заголовка не теряется`() {
        val blocks = markdownToBlocks("# первый\n### третий")

        assertEquals(listOf(1, 3), blocks.map { it.level })
        assertEquals("# первый\n\n### третий\n", blocksToMarkdown(blocks))
    }

    @Test
    fun `заголовок чертой снизу тоже заголовок`() {
        val blocks = markdownToBlocks("Тема\n===\nВторая\n---")

        assertEquals(listOf(BlockType.HEAD, BlockType.HEAD), blocks.map { it.type })
        assertEquals(listOf(1, 2), blocks.map { it.level })
    }

    @Test
    fun `внутри ограды кода разметки нет`() {
        val block = markdownToBlocks("```\n**не жирный** и `не код`\n```").single()

        assertEquals(BlockType.CODE, block.type)
        assertEquals("**не жирный** и `не код`", block.html)
    }

    @Test
    fun `жирный и курсив переезжают в разметку`() {
        val blocks = markdownToBlocks("**важно** и *косо*")

        assertEquals("<b>важно</b> и <i>косо</i>", blocks.single().html)
    }

    /** Чужие теги — это текст, а не разметка: иначе ввоз становится дырой в редакторе. */
    @Test
    fun `теги из файла остаются текстом`() {
        assertEquals("&lt;b&gt;не тег&lt;/b&gt;", inlineToHtml("<b>не тег</b>"))
    }

    @Test
    fun `подчёркивание внутри слова курсивом не делает`() {
        assertEquals("имя_файла_тут", inlineToHtml("имя_файла_тут"))
    }

    @Test
    fun `пустые строки не плодят пустых блоков`() {
        val blocks = markdownToBlocks("первая\n\nвторая")

        assertEquals(2, blocks.size)
    }

    /** Повтор — заголовок и текст вместе: одноимённая заметка с другим текстом ввозится, без заголовка — узнаётся. */
    @Test
    fun `повтор ввоза узнаётся по заголовку и тексту`() = runBlocking {
        val texts = mapOf("a" to "молоко", "b" to "хлеб", "c" to "без заголовка", "d" to "чужой текст")
        val read = mutableListOf<String>()
        val notes = listOf(NoteTitle("a", "Покупки"), NoteTitle("b", " покупки"), NoteTitle("c", ""), NoteTitle("d", "Другая"))
        val repeats = Repeats(notes) { read += it; texts[it] }

        assertEquals(listOf("a"), repeats.of("Покупки ", "молоко"))
        assertEquals(listOf("b"), repeats.of("Покупки", "хлеб"))
        assertEquals(emptyList<String>(), repeats.of("Покупки", "сыр"))
        assertEquals(listOf("c"), repeats.of("", "без заголовка"))
        assertEquals(emptyList<String>(), repeats.of("", "молоко"))
        assertEquals(emptyList<String>(), repeats.of("Новая", "молоко"))
        // Тексты — только у одноимённых и по одному разу.
        assertEquals(listOf("a", "b", "c"), read)
    }

    @Test
    fun `пустой файл не даёт блоков`() {
        assertEquals(emptyList<Block>(), markdownToBlocks("\n\n   \n"))
    }
}
