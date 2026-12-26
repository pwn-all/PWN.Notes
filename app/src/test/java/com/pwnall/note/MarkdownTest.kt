package com.pwnall.note

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownTest {

    @Test
    fun `списки, чек-боксы и нумерация`() {
        val blocks = listOf(
            Block(type = BlockType.HEAD, html = "Заголовок"),
            Block(type = BlockType.BULLET, html = "раз"),
            Block(type = BlockType.NUMBER, html = "первый"),
            Block(type = BlockType.NUMBER, html = "второй"),
            Block(type = BlockType.CHECK, html = "сделано", done = true),
            Block(type = BlockType.CHECK, html = "нет"),
        )
        assertEquals(
            """
            ## Заголовок

            - раз
            1. первый
            2. второй
            - [x] сделано
            - [ ] нет
            """.trimIndent() + "\n",
            blocksToMarkdown(blocks),
        )
    }

    /** Без пустой строки абзац под цитатой или пунктом — их продолжение, и чужая программа показала бы его внутри них. */
    @Test
    fun `абзац под списком и цитатой отделён от них`() {
        val quote = Block(type = BlockType.QUOTE, html = "цитата")
        val item = Block(type = BlockType.BULLET, html = "пункт")
        assertEquals("> цитата\n- пункт\n- пункт\n\nсвоё\n", blocksToMarkdown(listOf(quote, item, item, Block(html = "своё"))))
        // Пустая строка между ними остаётся в заметке и после правки разметкой.
        for (blocks in listOf(listOf(item, Block(), Block(html = "своё")), listOf(quote, Block(html = "своё")))) {
            assertEquals(blocks.map { it.type to it.html }, markdownToBlocks(blocksToMarkdown(blocks)).map { it.type to it.html })
        }
    }

    /** Правка разметкой заменяет все блоки разобранными: пустая строка над таблицей и кодом терялась от одной буквы. */
    @Test
    fun `пустая строка над таблицей и кодом остаётся в заметке`() {
        val text = Block(html = "текст")
        val item = Block(type = BlockType.BULLET, html = "пункт")
        val table = Block(type = BlockType.TABLE, rows = listOf(listOf("а", "б"), listOf("1", "2")))
        val code = Block(type = BlockType.CODE, lang = "kotlin", html = "val a = 1")
        for (above in listOf(text, item, table, code)) for (block in listOf(table, code)) {
            for (blocks in listOf(listOf(above, block), listOf(above, Block(), block, Block(), text))) {
                val back = markdownToBlocks(blocksToMarkdown(blocks))
                assertEquals(blocks.map { Triple(it.type, it.html, it.rows) }, back.map { Triple(it.type, it.html, it.rows) })
            }
        }
        // Сверху заметки пустых строк нет, как и раньше.
        assertEquals(listOf(BlockType.TABLE), markdownToBlocks("\n\n\n| а |\n|---|\n").map { it.type })
        assertEquals(listOf(BlockType.CODE), markdownToBlocks("\n\n\n```\nа\n```\n").map { it.type })
    }

    @Test
    fun `нумерация начинается заново после другого блока`() {
        val blocks = listOf(
            Block(type = BlockType.NUMBER, html = "а"),
            Block(html = "разрыв"),
            Block(type = BlockType.NUMBER, html = "б"),
        )
        val md = blocksToMarkdown(blocks)
        assertTrue(md, md.contains("1. а"))
        assertTrue(md, md.contains("1. б"))
    }

    @Test
    fun `жирный и курсив возвращаются в звёздочки`() {
        assertEquals("**ж** и *к*", inlineToMarkdown("<b>ж</b> и <i>к</i>"))
        assertEquals("**ж**", inlineToMarkdown("<strong>ж</strong>"))
    }

    @Test
    fun `подчёркивание, зачёркивание и выделение переживают круг через markdown`() {
        val html = "<u>под</u> <s>за</s> " + highlightHtml("вы")
        val md = inlineToMarkdown(html)
        assertEquals("<u>под</u> ~~за~~ ==вы==", md)

        val back = inlineToHtml(md)
        assertEquals("<u>под</u> <s>за</s> " + highlightHtml("вы"), back)
    }

    @Test
    fun `выделение и зачёркивание вместе не путают свои метки`() {
        val html = highlightHtml("<s>оба</s>")
        assertEquals("==~~оба~~==", inlineToMarkdown(html))
    }

    @Test
    fun `равенство в коде выделением не становится`() {
        assertEquals("if (a == b) {", inlineToHtml("if (a == b) {"))
    }

    @Test
    fun `цитата едет уголком и возвращается цитатой`() {
        val md = blocksToMarkdown(listOf(Block(type = BlockType.QUOTE, html = "слова")))
        assertEquals("> слова\n", md)
        assertEquals(BlockType.QUOTE, markdownToBlocks(md).single().type)
    }

    @Test
    fun `блок кода едет с языком`() {
        val md = blocksToMarkdown(listOf(Block(type = BlockType.CODE, lang = "kotlin", html = "fun a() = 1")))
        assertEquals("```kotlin\nfun a() = 1\n```\n", md)
    }

    @Test
    fun `таблица получает строку-разделитель`() {
        val rows = listOf(listOf("Имя", "Возраст"), listOf("Аня", "30"))
        val md = blocksToMarkdown(listOf(Block(type = BlockType.TABLE, rows = rows)))
        assertEquals("| Имя | Возраст |\n| --- | --- |\n| Аня | 30 |\n", md)
    }

    @Test
    fun `выгрузка и ввоз таблицы совпадают`() {
        val rows = listOf(listOf("a", "b"), listOf("1", "2"))
        val md = blocksToMarkdown(listOf(Block(type = BlockType.TABLE, rows = rows)))
        assertEquals(rows, markdownToBlocks(md).single().rows)
    }

    @Test
    fun `выгрузка и ввоз блока кода совпадают`() {
        val code = "fun main() {\n    println(\"привет\")\n}"
        val md = blocksToMarkdown(listOf(Block(type = BlockType.CODE, lang = "kotlin", html = inlineToHtml(code))))
        val back = markdownToBlocks(md).single()
        assertEquals(BlockType.CODE, back.type)
        assertEquals("kotlin", back.lang)
        assertEquals(code, back.html.htmlToPlainText())
    }

    @Test
    fun `ссылки между заметками переживают круг`() {
        val blocks = listOf(Block(html = "см. [[Другая заметка]]"))
        val md = blocksToMarkdown(blocks)
        assertEquals(listOf("Другая заметка"), wikiTargets(markdownToBlocks(md)))
    }

    @Test
    fun `вложение становится ссылкой на папку media`() {
        val md = blocksToMarkdown(listOf(Block(type = BlockType.IMAGE, file = "a.jpg")))
        assertEquals("![](media/a.jpg)\n", md)
    }

    @Test
    fun `расшифровка аудио попадает в markdown`() {
        val block = Block(type = BlockType.AUDIO, file = "voice.m4a", transcript = "Текст записи")
        assertEquals("[voice.m4a](media/voice.m4a)\n\nТекст записи\n", blocksToMarkdown(listOf(block)))
    }

    /** Два договора в выгрузке различаются именами, а не случайными знаками, под которыми лежат. */
    @Test
    fun `вложенный файл выгружается под своим именем и находится обратно`() {
        mapOf(
            "Договор.pdf" to "Договор.pdf", "" to "x.pdf.enc", "Счёт [копия]\n2 \\.pdf" to "Счёт копия 2 .pdf", "[]" to "x.pdf.enc",
            "план *важно*.pdf" to "план \\*важно\\*.pdf",
        ).forEach { (name, label) ->
            val block = Block(type = BlockType.FILE, file = "x.pdf.enc", html = name)
            val md = blocksToMarkdown(listOf(block))
            assertEquals("[$label](media/x.pdf.enc)\n", md)
            assertEquals(name, listOf(block), markdownToNoteBlocks(md, listOf(block)))
        }
        val named = Note(body = listOf(Block(type = BlockType.FILE, file = "x.pdf.enc", html = "A<b>.pdf"), Block(type = BlockType.FILE, file = "y.bin.enc")).encode())
        val html = notesToPrintHtml(listOf(named), {}) { null }
        assertTrue(html, "<p>A&lt;b&gt;.pdf</p><p>y.bin</p>" in html)
    }

    @Test
    fun `имя файла чистится и не повторяется`() {
        val taken = mutableSetOf<String>()
        val a = markdownFileName(Note(title = "План/на: год?"), taken, "Untitled")
        taken += a
        val b = markdownFileName(Note(title = "План/на: год?"), taken, "Untitled")
        assertEquals("План на год.md", a)
        assertEquals("План на год (2).md", b)
    }

    /** Имя с половиной эмодзи запись zip не принимает: из-за одной заметки не вышла бы вся выгрузка. */
    @Test
    fun `имя файла не кончается половиной эмодзи`() {
        val long = "a".repeat(79)
        assertEquals("$long.md", markdownFileName(Note(title = "$long😀"), emptySet(), "Untitled"))
        assertEquals("План 😀.md", markdownFileName(Note(title = "План 😀" + "😀".take(1)), emptySet(), "Untitled"))
    }

    @Test
    fun `заметка без заголовка получает запасное имя`() {
        assertEquals("Ohne Titel.md", markdownFileName(Note(), emptySet(), "Ohne Titel"))
        // Заголовок из одних запрещённых знаков — тоже не имя.
        assertEquals("Ohne Titel (2).md", markdownFileName(Note(title = "?/"), setOf("Ohne Titel.md"), "Ohne Titel"))
    }

    @Test
    fun `файл заметки начинается с заголовка`() {
        val note = Note(title = "Тема")
        val md = noteToMarkdown(note, listOf(Block(html = "тело")))
        assertTrue(md.startsWith("# Тема\n\n"))
    }

    @Test
    fun `текст для передачи не тянет вложения`() {
        val note = Note(title = "Тема")
        val blocks = listOf(Block(html = "тело"), Block(type = BlockType.IMAGE, file = "a.jpg"))
        assertEquals("Тема\n\nтело", noteToShareText(note, blocks))
    }

    @Test
    fun `текст для передачи идёт без разметки`() {
        val blocks = listOf(
            Block(type = BlockType.HEAD, html = "Глава"),
            Block(html = "<b>жирно</b> и <a href=\"https://a.b\">ссылка</a>"),
            Block(html = "см. [[Другая заметка]]"),
            Block(type = BlockType.BULLET, html = "пункт"),
            Block(type = BlockType.CHECK, html = "сделано", done = true),
        )

        assertEquals(
            "Глава\n\nжирно и ссылка (https://a.b)\n\nсм. Другая заметка\n\n• пункт\n☑ сделано",
            noteToShareText(Note(), blocks),
        )
    }

    @Test
    fun `код в разметке возвращается обратными кавычками`() {
        assertEquals("вызов `run()`\n", blocksToMarkdown(listOf(Block(html = "вызов <tt>run()</tt>"))))
    }

    @Test
    fun `строки заметки для сравнения версий несут вид строки`() {
        val blocks = listOf(
            Block(type = BlockType.HEAD, html = "Тема"),
            Block(type = BlockType.CHECK, html = "дело"),
            Block(type = BlockType.TABLE, rows = listOf(listOf("a", "b"))),
        )

        assertEquals(listOf("# Тема", "☐ дело", "a | b"), blockLines(blocks))
    }

    @Test
    fun `неизвестный язык ограды не подсвечивается`() {
        assertEquals("", normaliseLang("cobol"))
        assertEquals("csharp", normaliseLang("C#"))
        assertEquals("python", normaliseLang("py"))
    }

    @Test
    fun `ограда с цифрой и пометками за языком остаётся кодом и не меняется местами с текстом`() {
        val langs = mapOf(
            "python3" to "python", "js {1,2}" to "", "rust,ignore" to "rust", "kotlin:Main.kt" to "kotlin", "{.python .n}" to "",
            "objective-c" to "", "json title=\"a b\"" to "json", " c#" to "csharp", "" to "",
        )
        langs.forEach { (info, lang) ->
            val blocks = markdownToBlocks("```$info\n# не заголовок\n__init__\n```\nПосле *кода*")
            assertEquals(info, listOf(BlockType.CODE to "# не заголовок\n__init__", BlockType.TEXT to "После <i>кода</i>"), blocks.map { it.type to it.html })
            assertEquals(info, lang, blocks[0].lang)
        }
        // Ограда из тильд — такая же, и закрывает её только свой знак не короче.
        assertEquals(
            listOf(Triple(BlockType.CODE, "kotlin", "# раз\n```\n~~\n~~~\n[a]: http://x"), Triple(BlockType.TEXT, "", "После <i>кода</i>")),
            markdownToBlocks("~~~~ kt title=`a`\n# раз\n```\n~~\n~~~\n[a]: http://x\n~~~~~\nПосле *кода*").map { Triple(it.type, it.lang, it.html) },
        )
        assertEquals(listOf("а\n~~~", "б"), markdownToBlocks("```\nа\n~~~\n```\nб").map { it.html })
        // Закрытый в той же строке — не ограда.
        assertEquals(listOf(BlockType.TEXT, BlockType.TEXT), markdownToBlocks("~~~снято~~~ и\nдальше").map { it.type })
        assertEquals(listOf("<tt>код</tt> и слова", "дальше"), markdownToBlocks("```код``` и слова\nдальше").map { it.html })
    }

    @Test
    fun `шапка YAML не попадает в текст, но метка из неё берётся`() {
        val text = "---\ntags: [дом, дела]\n---\n\nТело заметки"
        assertEquals("Тело заметки", stripFrontMatter(text).trim())
        // Метки берутся все: раньше выживала только первая.
        assertEquals("дом, дела", frontMatterTag(text))
    }

    @Test
    fun `файл, который только начинается с черты, текста не теряет`() {
        val texts = listOf(
            "-----------\nСписок дел\n-----------\nмолоко", "---\nПервая часть\n\n---\nвторая", "---\nИтог: всё сошлось\nи поехали\n---\nтекст",
            "---\ntags: [a]\nбез конца", "---\n---\nтекст", "--- \n- пункт\n---\nтекст", "---tags: [a]\n---\nтекст", "", "---",
        )
        texts.forEach {
            assertEquals(it, stripFrontMatter(it))
            assertEquals(it, "", frontMatterTag(it))
        }
        // Настоящая шапка: концом бывает и `...`, а внутри — примечания, списки, продолжения и ключи с пробелом.
        listOf(
            "---\ntags: [a]\n...\nтекст", "---\r\ntags: [a]\r\nдата сдачи: 2024-01-01\r\n---\r\nтекст",
            "---\n# свойства\nо чём: >-\n  длинная: строка\n  и ещё\n\npusto:\ntags:\n- a\n--- \nтекст",
        ).forEach {
            assertEquals(it, "текст", stripFrontMatter(it))
            assertEquals(it, "a", frontMatterTag(it))
        }
    }

    @Test
    fun `шапка файла, пришедшего без архива, - метки, а не заголовок`() {
        val note = parseMarkdownFile("---\ntags: [дом]\n---\n# Тема\nтекст", "Файл.md")!!
        assertEquals(listOf("Тема", "дом", "текст"), listOf(note.title, note.tag) + note.blocks.map { it.html })
        assertEquals("Файл" to "дом", parseMarkdownFile("---\ntags: [дом]\n---\nтекст", "Файл.md")!!.let { it.title to it.tag })
        assertNull(parseMarkdownFile("---\ntags: [дом]\n---\n", "Файл.md"))
    }

    /** Свойство, которого у нас нет, терялось молча: ввоз Obsidian выглядел полным. */
    @Test
    fun `потерянные свойства шапки названы, а метки и пустые - нет`() {
        val head = "aliases: [другое]\nTags: [дом]\ncreated: 2024-01-01 # дата\n\"о чём\": >-\n  длинная: строка\n" +
            "status:\nurl: \"\"\nrelated:\n- \"[[A]]\"\nempty: []\nобъект: {\n  a: 1\n}\nrating: null"
        assertEquals(listOf("aliases", "created", "о чём", "related", "объект"), droppedProperties("---\r\n${head.replace("\n", "\r\n")}\r\n---\r\nтекст"))
        // Черта в начале обычного текста — не шапка, и терять нечего.
        assertEquals(emptyList<String>(), droppedProperties("---\nИтог: всё сошлось\nи поехали\n---\nтекст"))
        assertEquals(LINK_NAMED, droppedProperties("---\n${"я".repeat(1_000)}: 1\n---\n").single().length)
    }

    @Test
    fun `шапка списком тоже читается`() {
        val text = "---\ntitle: X\ntags:\n  - работа\n  - дом\n---\nтело"
        assertEquals("работа, дом", frontMatterTag(text))
    }

    /** Все записи меток, которые принимает Obsidian: непонятая терялась молча, а то и вся шапка ложилась в текст. */
    @Test
    fun `метки шапки читаются в любой записи`() {
        mapOf(
            "tags: работа" to "работа",
            "tags: работа, дом" to "работа, дом",
            "tags: \"работа\", 'дом'" to "работа, дом",
            "tags: \"работа, дом\"" to "работа, дом",
            "tags: #работа #дом" to "работа, дом",
            "tags: \"#работа\", #дом" to "работа, дом",
            "tags: работа, дом # обе нужны" to "работа, дом",
            "Tag: работа\r" to "работа",
            "tags: [\n  работа,\n  \"дом\",\n]" to "работа, дом",
            "tags: [\n  работа, # первая\n  дом\n]\naliases: [другое]" to "работа, дом",
            "tags:\n  [работа, дом]" to "работа, дом",
            "свойства: {\n  a: 1\n}\ntags:\n- \"#работа\"\n- 'дом' # вторая\n\nдата: 1" to "работа, дом",
            "tags:\naliases: другое" to "", "tags: []" to "", "tags: null" to "", "tags: ~" to "", "tags:" to "",
            "tags: |\n  текст" to "", "теги: tags: работа" to "", "название: x" to "",
        ).forEach { (head, tags) ->
            val source = "---\n$head\n---\nтекст"
            assertEquals(head, tags, frontMatterTag(source))
            assertEquals(head, "текст", stripFrontMatter(source))
        }
        // Конец списка без единого ключа — ещё не шапка.
        assertEquals("---\n]\n---\nтекст", stripFrontMatter("---\n]\n---\nтекст"))
    }

    @Test
    fun `кириллица из Html-toHtml не остаётся сущностями`() {
        // Так android.text.Html.toHtml пишет любой не-ASCII: превью и экспорт должны это разобрать.
        val block = Block(html = "&#1057;&#1082;&#1086;&#1088;&#1086; &#128512;")
        assertEquals("Скоро \uD83D\uDE00\n", blocksToMarkdown(listOf(block)))
        assertEquals("Скоро \uD83D\uDE00", plainOf(listOf(block)))
    }

    @Test
    fun `правка разметкой возвращает те же вложения`() {
        val blocks = listOf(
            Block(type = BlockType.HEAD, html = "Заголовок"),
            Block(html = "<b>жирный</b> текст"),
            Block(type = BlockType.IMAGE, file = "a.jpg", sizeBytes = 42),
            Block(type = BlockType.AUDIO, file = "voice.m4a", durationMs = 5000, transcript = "Текст записи"),
            Block(type = BlockType.LOCATION, latitude = 55.75, longitude = 37.61, altitude = 150.0),
            Block(type = BlockType.CHECK, html = "сделано", done = true),
        )
        val back = markdownToNoteBlocks(blocksToMarkdown(blocks), blocks)
        assertEquals(blocks.map { it.type }, back.map { it.type })
        // Вложения — те же объекты: ни длительность, ни расшифровка, ни высота не пересобираются.
        assertEquals(blocks[2], back[2])
        assertEquals(blocks[3], back[3])
        assertEquals(blocks[4], back[4])
        assertEquals("<b>жирный</b> текст", back[1].html)
        assertTrue(back[5].done)
    }

    @Test
    fun `вложение, вставленное дважды, - два разных блока`() {
        val photo = Block(type = BlockType.IMAGE, file = "a.jpg", sizeBytes = 42)
        val place = Block(type = BlockType.LOCATION, latitude = 55.75, longitude = 37.61, altitude = 150.0)
        val back = markdownToNoteBlocks(blocksToMarkdown(listOf(photo, place, photo, place)), listOf(photo, place))
        assertEquals(listOf(photo, place), back.take(2))
        assertEquals(4, back.map { it.id }.distinct().size)
        assertEquals(listOf(photo, place), back.drop(2).zip(back) { copy, first -> copy.copy(id = first.id) })
    }

    @Test
    fun `вложенные span закрываются каждый своим`() {
        fun span(style: String, inner: String) = "<span style=\"$style\">$inner</span>"
        assertEquals("==а ~~б~~== в", inlineToMarkdown(span("background-color:#FFF176;", "а " + span("text-decoration:line-through;", "б")) + " в"))
        assertEquals("==а== б", inlineToMarkdown(span("background-color:#FFF176;", span("color:#1B1B1B;", "а")) + "</span> б"))
        assertEquals("~~а~~", inlineToMarkdown("<span style=\"color:red\">" + span("text-decoration:line-through;", "а")).substringAfterLast('>'))
    }

    @Test
    fun `убранная строка вложения убирает и вложение`() {
        val blocks = listOf(
            Block(html = "текст"),
            Block(type = BlockType.IMAGE, file = "a.jpg"),
        )
        val back = markdownToNoteBlocks("текст", blocks)
        assertEquals(listOf(BlockType.TEXT), back.map { it.type })
    }

    @Test
    fun `расшифровка не превращается во второй блок текста`() {
        val blocks = listOf(Block(type = BlockType.AUDIO, file = "voice.m4a", transcript = "Текст записи"))
        assertEquals(1, markdownToNoteBlocks(blocksToMarkdown(blocks), blocks).size)
    }

    /** Курсор после вставки стоит вплотную за ссылкой: подпись, надиктованное и вставленное ложатся в ту же строку. */
    @Test
    fun `набранное в одной строке с вложением не забирает его из заметки`() {
        val photo = Block(type = BlockType.IMAGE, file = "a.jpg")
        val voice = Block(type = BlockType.AUDIO, file = "v.m4a", html = "Запись *1*", transcript = "о чём говорили")
        val place = Block(type = BlockType.LOCATION, latitude = 55.75, longitude = 37.61)
        for (own in listOf(photo, voice, place)) {
            val link = blocksToMarkdown(listOf(own)).lineSequence().first()
            fun read(text: String) = markdownToNoteBlocks(text, listOf(own)).map { if (it == own) "■" else "${it.type} ${it.html}" }
            val edit = mdInsert("до\nпосле", 2, link)
            assertEquals(listOf("TEXT до", "■", "TEXT и", "TEXT после"), read(edit.text.replaceRange(edit.start, edit.end, "и")))
            assertEquals(listOf("■", "TEXT <b>подпись</b>"), read("$link **подпись**"))
            assertEquals(listOf("TEXT слева справа"), read("слева $link справа").filter { it != "■" }.map { it.replace(Regex(" +"), " ") })
            assertEquals(listOf("TEXT слева", "■"), read("слева $link"))
            assertEquals(listOf("■", "HEAD Тема"), read("# $link Тема"))
            assertEquals(listOf("BULLET дело", "■"), read("- дело $link"))
            // В коде ссылка — код, а чужая ссылка остаётся текстом.
            assertEquals(listOf("CODE $link"), read("```\n$link\n```"))
            assertEquals(listOf("TEXT <tt>${escapeHtmlText(link)}</tt> код", "■"), read("`$link` код $link"))
            assertEquals(listOf("TEXT ![](media/чужой.jpg) текст"), read("![](media/чужой.jpg) текст"))
        }
        val both = markdownToNoteBlocks("![](media/a.jpg)![](media/a.jpg) два", listOf(photo))
        assertEquals(listOf("a.jpg", "a.jpg", ""), both.map { it.file })
        assertEquals(3, both.map { it.id }.distinct().size)
        // Из ячейки таблицы вложение выходит под неё.
        val table = markdownToNoteBlocks("| а |\n| --- |\n| ![](media/a.jpg) б |", listOf(photo))
        assertEquals(listOf(listOf("а"), listOf("б")), table[0].rows)
        assertEquals(photo, table[1])
    }

    @Test
    fun `вставленное между записью и расшифровкой не удваивает её`() {
        val photo = Block(type = BlockType.IMAGE, file = "a.jpg")
        val (one, two) = listOf("первая", "вторая").map { Block(type = BlockType.AUDIO, file = "$it.m4a", transcript = "Речь $it") }
        val text = blocksToMarkdown(listOf(one))
        for (between in listOf(photo, two, Block(html = "подпись"))) {
            val edit = mdInsert(text, text.indexOf('\n'), blocksToMarkdown(listOf(between)).trim())
            assertEquals(listOf(one, between).map { it.type to it.file }, markdownToNoteBlocks(edit.text, listOf(one, two, photo)).filter { it.html.isNotBlank() || it.file.isNotBlank() }.map { it.type to it.file })
        }
        // Тот же абзац второй раз — уже свой.
        assertEquals(listOf("Речь первая"), markdownToNoteBlocks(text + "\nРечь первая", listOf(one)).filter { it.type == BlockType.TEXT }.map { it.html }.filter { it.isNotBlank() })
    }

    @Test
    fun `сноски уходят вниз и получают номера по первой ссылке`() {
        val body = preparePreview(
            listOf(
                Block(html = "Второе[^b] и первое[^a]"),
                Block(html = "[^a]: про а"),
                Block(html = "[^b]: про б"),
            )
        )
        // Определения из текста ушли: остался один абзац.
        assertEquals(1, body.blocks.size)
        assertEquals(listOf(1 to "про б", 2 to "про а"), body.footnotes.map { it.number to it.text })
        assertEquals(mapOf("b" to 1, "a" to 2), body.numbers)
    }

    @Test
    fun `выключная формула на несколько строк собирается в один блок`() {
        val body = preparePreview(
            listOf(
                Block(html = "текст"),
                Block(html = "$$"),
                Block(html = "a^2 + b^2"),
                Block(html = "= c^2"),
                Block(html = "$$"),
            )
        )
        assertEquals(2, body.blocks.size)
        val formula = body.blocks[1]
        assertEquals(MATH_LANG, formula.lang)
        assertEquals("a^2 + b^2\n= c^2", formula.html.htmlToPlainText())
    }

    @Test
    fun `незакрытая формула остаётся текстом и не забирает блоки ниже`() {
        val table = Block(type = BlockType.TABLE, rows = listOf(listOf("ячейка")))
        val blocks = listOf(Block(html = "$$"), Block(html = "x"), table, Block(html = "$$"))
        assertEquals(blocks, preparePreview(blocks).blocks)
    }

    @Test
    fun `формула в одну строку тоже становится блоком`() {
        val body = preparePreview(listOf(Block(html = "\$\$E = mc^2\$\$")))
        assertEquals(MATH_LANG, body.blocks.single().lang)
    }

    @Test
    fun `схема и формула переживают правку разметкой`() {
        val blocks = listOf(
            Block(type = BlockType.CODE, lang = MERMAID_LANG, html = "graph TD\n  A --&gt; B"),
            Block(type = BlockType.CODE, lang = MATH_LANG, html = "E = mc^2"),
        )
        val back = markdownToNoteBlocks(blocksToMarkdown(blocks), blocks)
        assertEquals(listOf(MERMAID_LANG, MATH_LANG), back.map { it.lang })
        assertEquals("graph TD\n  A --> B", back[0].html.htmlToPlainText())
    }

    @Test
    fun `рисунок переживает и хранение, и правку разметкой`() {
        val sketch = Sketch(300f, 200f, listOf(Stroke(color = -1, width = 4f, points = listOf(1f, 2f, 3f, 4f))))
        val blocks = listOf(Block(type = BlockType.IMAGE, file = "a.png", sketch = sketch))
        assertEquals(blocks, decodeBlocks(blocks.encode()))
        assertEquals(sketch, markdownToNoteBlocks(blocksToMarkdown(blocks), blocks).single().sketch)
    }

    @Test
    fun `кнопка тулбара обёртывает выделенное и снимает свою же метку`() {
        val on = mdWrap("любовь", 0, 6, "**")
        assertEquals("**любовь**", on.text)
        assertEquals(2 to 8, on.start to on.end)

        val off = mdWrap(on.text, on.start, on.end, "**")
        assertEquals("любовь", off.text)
        assertEquals(0 to 6, off.start to off.end)

        // Ничего не выделено — метки ставятся пустой парой, курсор встаёт между ними.
        val empty = mdWrap("", 0, 0, "==")
        assertEquals("====", empty.text)
        assertEquals(2, empty.start)
    }

    @Test
    fun `метка строки меняет чужую и снимает свою`() {
        val list = mdLinePrefix("первая\nвторая", 8, "- ")
        assertEquals("первая\n- вторая", list.text)

        // Заголовок поверх списка: строка знает только одну метку.
        val head = mdLinePrefix(list.text, list.start, "## ")
        assertEquals("первая\n## вторая", head.text)

        // Тот же заголовок второй раз — строка возвращается в обычный текст.
        assertEquals("первая\nвторая", mdLinePrefix(head.text, head.start, "## ").text)
    }

    @Test
    fun `ссылка с текстом переживает круг через разметку`() {
        val html = """<a href="https://pwn-all.com">сайт</a>"""
        assertEquals("[сайт](https://pwn-all.com)", inlineToMarkdown(html))
        assertEquals(html, inlineToHtml("[сайт](https://pwn-all.com)"))

        // Голый адрес скобками не обрастает: он и так ссылка.
        assertEquals("https://pwn-all.com", inlineToMarkdown("""<a href="https://pwn-all.com">https://pwn-all.com</a>"""))
    }

    @Test
    fun `вложение ссылкой не становится`() {
        // По строке `[имя](media/имя)` заметка находит свой блок обратно: превратить её
        // в тег значило бы потерять и запись, и фото при первой же правке разметкой.
        val blocks = listOf(Block(type = BlockType.AUDIO, file = "a.m4a", transcript = ""))
        assertEquals(blocks, markdownToNoteBlocks(blocksToMarkdown(blocks), blocks))
        assertEquals("[a.m4a](media/a.m4a)", inlineToHtml("[a.m4a](media/a.m4a)"))
    }

    @Test
    fun `отступ строки ставится и снимается`() {
        val deeper = mdIndent("раз\nдва", 5, deeper = true)
        assertEquals("раз\n" + MD_INDENT + "два", deeper.text)

        val back = mdIndent(deeper.text, deeper.start, deeper = false)
        assertEquals("раз\nдва", back.text)

        // Снимать нечего — строка не двигается и текст не портится.
        assertEquals("раз\nдва", mdIndent(back.text, back.start, deeper = false).text)
    }

    @Test
    fun `вложение посреди кода ложится за ограду, а не внутрь`() {
        val code = "до\n```kotlin\nраз\nдва\n```\nпосле"
        fun put(text: String, cursor: Int) = mdInsert(text, cursor, "![](media/a.jpg)").text
        val beyond = "до\n```kotlin\nраз\nдва\n```\n![](media/a.jpg)\nпосле"
        // С любого места между оградами, и с самих оград тоже.
        for (cursor in code.indexOf("```") + 1..code.lastIndexOf("```") + 3) assertEquals("$cursor", beyond, put(code, cursor))
        assertEquals("до\n![](media/a.jpg)\n" + code.removePrefix("до\n"), put(code, code.indexOf("```")))
        assertEquals("$code\n![](media/a.jpg)", put(code, code.length))
        // Ограда не закрыта: за ней кода нет конца, и ложится перед ней.
        assertEquals("до\n![](media/a.jpg)\n```\nраз", put("до\n```\nраз", 9))
        val edit = mdInsert("аб", 1, "X")
        assertEquals("а\nX\nб", edit.text)
        assertEquals(3, edit.start)
        assertEquals("X", mdInsert("", 5, "X").text)
    }

    /** Заголовок с чертой снизу держится на соседстве двух строк: вставка между ними разжаловала бы его в абзац. */
    @Test
    fun `вставка у подчёркнутого заголовка ложится за черту`() {
        val photo = "![](media/a.jpg)"
        for (line in listOf("===", "---")) {
            val text = "до\n\nТема\n$line\nпосле"
            val from = text.indexOf("Тема")
            for (cursor in from + 1..from + "Тема\n$line".length) {
                assertEquals("$cursor", "до\n\nТема\n$line\n$photo\nпосле", mdInsert(text, cursor, photo).text)
            }
            assertEquals("до\n\n$photo\nТема\n$line\nпосле", mdInsert(text, from, photo).text)
            assertEquals("Тема\n$line\n$photo", mdInsert("Тема\n$line", 4, photo).text)
        }
        // Черта сама по себе — не заголовок, и место у обычного прежнее.
        assertEquals("# Тема\n$photo\n---", mdInsert("# Тема\n---", 6, photo).text)
        assertEquals("# Тема\n$photo\n\nпосле", mdInsert("# Тема\n\nпосле", 6, photo).text)
    }

    @Test
    fun `вставка посреди таблицы ложится за неё и не рвёт её`() {
        val table = "| а | б |\n| --- | --- |\n| 1 | 2 |\n| 3 | 4 |"
        val text = "до\n$table\nпосле"
        val photo = "![](media/a.jpg)"
        val from = text.indexOf('|')
        for (cursor in from + 1..from + table.length) {
            assertEquals("$cursor", "до\n$table\n$photo\nпосле", mdInsert(text, cursor, photo).text)
            assertEquals("$cursor", "до\n$table\n\n${markdownTable()}\nпосле", mdInsert(text, cursor, markdownTable()).text)
        }
        assertEquals("$table\n$photo", mdInsert(table, 20, photo).text)
        // Перед таблицей место есть, но и там новая от неё отделена.
        assertEquals("до\n$photo\n$table\nпосле", mdInsert(text, from, photo).text)
        assertEquals("до\n${markdownTable()}\n\n$table\nпосле", mdInsert(text, from, markdownTable()).text)
        assertEquals("до\n$table\n\n${markdownTable()}\nпосле", mdInsert(text, text.indexOf("после"), markdownTable()).text)
        val tables = markdownToBlocks(mdInsert(text, from + 30, markdownTable()).text).filter { it.type == BlockType.TABLE }
        assertEquals(listOf(3, 2), tables.map { it.rows.size })
    }

    @Test
    fun `таблица из тулбара разметки читается таблицей`() {
        val block = markdownToBlocks(markdownTable()).single()
        assertEquals(BlockType.TABLE, block.type)
        assertEquals(listOf(listOf("", ""), listOf("", "")), block.rows)
    }

    @Test
    fun `подчёркивание, индексы и зачёркивание не путают свои знаки`() {
        assertEquals("x<sup>2</sup>", inlineToHtml("x^2^"))
        assertEquals("H<sub>2</sub>O", inlineToHtml("H~2~O"))
        // Двойная тильда осталась зачёркиванием, а не двумя нижними индексами.
        assertEquals("<s>нет</s>", inlineToHtml("~~нет~~"))
        assertEquals("<u>под</u>", inlineToHtml("<u>под</u>"))

        assertEquals("x^2^", inlineToMarkdown("x<sup>2</sup>"))
        assertEquals("H~2~O", inlineToMarkdown("H<sub>2</sub>O"))
        assertEquals("<u>под</u>", inlineToMarkdown("<u>под</u>"))
    }

    @Test
    fun `о потере выравнивания известно до переключения на разметку`() {
        val plain = listOf(Block(html = "раз"), Block(type = BlockType.HEAD, html = "два"))
        assertFalse(markdownLosesAlign(plain))
        assertTrue(markdownLosesAlign(plain + Block(html = "три", align = Align.CENTER)))
        // Терять у вложения нечего: выравнивания у него нет и в визуальном режиме.
        assertFalse(markdownLosesAlign(listOf(Block(type = BlockType.IMAGE, file = "a.png", align = Align.END))))
    }

    @Test
    fun `о потере своих цветов известно до переключения на разметку`() {
        fun loses(html: String) = markdownLosesColour(listOf(Block(html = html)))
        assertTrue(loses("раз <span style=\"color:#FF0000;\">два</span>"))
        assertTrue(loses("<span style=\"background-color:#80DEEA;\"><span style=\"color:#1B1B1B;\">два</span></span>"))
        assertTrue(loses("<span style=\"background-color:#FFF176;\"><span style=\"color:#FF0000;\">два</span></span>"))
        // Обычное выделение разметка умеет, а цвет, о котором написано словами, — просто текст.
        assertFalse(loses("раз " + highlightHtml("два") + " <b>три</b>"))
        assertFalse(loses("&lt;span style=\"color:#FF0000;\"&gt;"))
    }
}
