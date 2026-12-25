package com.pwnall.note

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * Ввоз чужих файлов: адреса ссылок, код, таблицы, текст с угловыми скобками и JSON не того вида
 * доходят до заметки целыми, а разбор не падает на том, чего не ждал.
 */
class ImportRobustnessTest {

    private fun List<Block>.sansIds() = map { it.copy(id = "") }

    // ------------------------------------------------------------------ ссылки

    @Test
    fun `адрес ссылки не трогают звёздочки, подчёркивания и тильды`() {
        val python = "https://docs.python.org/3/reference/datamodel.html#object.__init__"
        val cases = listOf(
            "[doc]($python)" to """<a href="$python">doc</a>""",
            "[a](https://x.com/*foo*/bar)" to """<a href="https://x.com/*foo*/bar">a</a>""",
            "[home](https://example.com/~user/file~1)" to """<a href="https://example.com/~user/file~1">home</a>""",
            "<$python>" to """<a href="$python">$python</a>""",
        )
        assertEquals(cases.map { it.second }, cases.map { inlineToHtml(it.first) })
    }

    @Test
    fun `чужая ссылка со скобками в адресе и с названием не режется`() {
        val planet = "https://en.wikipedia.org/wiki/Mercury_(planet)"
        val cases = listOf(
            "см. [Меркурий]($planet), дальше" to """см. <a href="$planet">Меркурий</a>, дальше""",
            "(и [Меркурий]($planet))" to """(и <a href="$planet">Меркурий</a>)""",
            "[Меркурий]($planet \"Планета\")" to """<a href="$planet">Меркурий</a>""",
            "[x](https://e.org \"Название\") и [y](https://i.ru)" to
                """<a href="https://e.org">x</a> и <a href="https://i.ru">y</a>""",
            "[x](<https://e.org/a (b>)" to """<a href="https://e.org/a (b">x</a>""",
            // Текст с разметкой внутри ссылки разметкой и остаётся.
            "[**x** & y](https://e.org/?a=1&b=2)" to """<a href="https://e.org/?a=1&amp;b=2"><b>x</b> &amp; y</a>""",
            "[x](a`b`)" to "[x](a<tt>b</tt>)",
            "[]($planet)" to """<a href="$planet">$planet</a>""",
        )
        assertEquals(cases.map { it.second }, cases.map { inlineToHtml(it.first) })
        // То же через метку: адрес с такими скобками, каких голым не записать, — тоже целиком.
        for (address in listOf(planet, "https://e.org/F((x))", "https://e.org/?q[t]=1")) {
            assertEquals(
                """<a href="$address">текст</a> и <a href="https://t.org">t</a>""",
                markdownToBlocks("[текст][m] и [t]\n\n[m]: $address\n[t]: https://t.org").first().html,
            )
        }
    }

    /** Длинный адрес встаёт у каждой ссылки на него и у каждой её строки — но текст в сотню килобайт не вырастает в гигабайт. */
    @Test
    fun `повтор длинного адреса не умножает текст`() {
        val address = "https://e.org/" + "x".repeat(100_000)
        val inCell = "https://e.org/" + "x".repeat(2_300)
        fun blocks(html: String) = htmlToBlocks(html).first
        val files = listOf(
            Triple("Markdown", "[a]: $address\n\n" + "[a] ".repeat(2_000)) { text: String -> markdownToBlocks(text) },
            Triple("HTML", "<a href=\"$address\">" + "строка<br>".repeat(2_000) + "</a>", ::blocks),
            Triple("таблица", "<table><tr>" + "<td><a href=\"$inCell\">${"a<br>".repeat(450)}</a></td>".repeat(20) + "</tr></table>", ::blocks),
        )
        for ((name, text, parse) in files) {
            val blocks = parse(text)
            val out = blocks.encode()
            // Пустой блок сам весит три сотни знаков.
            assertTrue("$name: ${text.length} -> ${out.length}", out.length < 20 * text.length + 400 * blocks.size)
            assertTrue(name, out.split(if (name == "таблица") inCell else address).size > 2)
        }
        // Обычному файлу предела не видно.
        val table = markdownToBlocks("[да]: https://e.org/yes.png\n\n" + "[да] ".repeat(5_000)).joinToString("") { it.html }
        assertEquals(5_000, table.split("<a href").size - 1)
    }

    /** Ни одна правка чужой разметки в адрес не заходит: ни в ссылке, ни в картинке, ни прямо в тексте. */
    @Test
    fun `знаки разметки в адресе остаются адресом`() {
        val init = "https://e.org/pkg/__init__.py"
        val same = listOf(
            "$init и https://e.org/_a_/_b_.", "https://e.org/~bob/~al/", "![кот](https://e.org/_a_/*b*.png)",
            "[x.pdf](media/~a~*b*.pdf)",
        )
        assertEquals(same, same.map(::inlineToHtml))
        assertEquals("<b>https://e.org/a</b>, <i>$init</i> и <b>да</b>", inlineToHtml("**https://e.org/a**, _${init}_ и __да__"))
        // Метка с таким именем есть, но в адресе это не метка.
        assertEquals(
            """<a href="https://e.org/a [b] c">x</a>""",
            markdownToBlocks("[x](<https://e.org/a [b] c>)\n\n[b]: https://b.org").first().html,
        )
    }

    @Test
    fun `тильды Bear в адресах и перед числами остаются тильдами`() {
        fun html(line: String) = markdownToBlocks(bearToMarkdown(line).first).single().html
        val same = listOf("около ~100 МБ, потом ~200 МБ", "~100 МБ (потом ~200 МБ)", "~5-~10 минут", "https://e.org/~bob/ и https://e.org/~al/")
        assertEquals(same, same.map(::html))
        assertEquals(
            """<a href="https://e.org/~bob/">a</a> и <u>важный <a href="https://e.org/~al/">b</a></u>""",
            html("[a](https://e.org/~bob/) и ~важный [b](https://e.org/~al/)~"),
        )
        assertEquals("<u>https://e.org/~a</u> <s>нет</s> ~x~", html("~https://e.org/~a~ ~~нет~~ \\~x\\~"))
        // Ячейка таблицы — текст: ни тега, ни черты в ней не появляется.
        assertEquals(listOf(listOf("~раз~", "~5-~10")), markdownToBlocks(bearToMarkdown("| ~раз~ | ~5-~10 |").first).single().rows)
        // Файл с тильдой в имени находится.
        val files = mapOf("assets/a~1.pdf" to "imp-1.pdf", "assets/b~2.pdf" to "imp-2.pdf")
        val placed = markdownToBlocks(bearToMarkdown("[a](assets/a~1.pdf) и [b](assets/b~2.pdf)").first) { files[it] }
        assertEquals(listOf("imp-1.pdf", "imp-2.pdf", ""), placed.map { it.file })
        assertEquals("todo", bearTags("#todo см. https://e.org/#/путь"))
        assertEquals("см https://e.org/a и", bearTags("#см https://e.org/a и#"))
    }

    @Test
    fun `начало цитаты не повторяется целиком за каждым br`() {
        val blocks = importedMarkdown(">".repeat(20_000) + "а<br>".repeat(20_000) + "б")
        assertEquals(20_001, blocks.size)
        assertEquals(true, blocks.drop(1).sumOf { it.html.length } < 2_000_000)
    }

    // Было квадратично: 80 КБ — секунды на ПК, на телефоне минуты, и всё это время ввоз держал хранилище открытым.
    @Test(timeout = 2_000)
    fun `незакрытые ссылки и картинки разбираются за линейное время`() {
        val line = "[a](".repeat(40_000)
        assertEquals(true, inlineToHtml(line).isNotEmpty())
        bearToMarkdown("![".repeat(40_000) + "](x")
    }

    @Test
    fun `кавычка в адресе не ломает ссылку`() {
        val md = """[x](a"b)"""
        assertEquals(md, inlineToMarkdown(inlineToHtml(md)))
    }

    @Test
    fun `подчёркивания внутри слова в адресе переживают круг через разметку`() {
        listOf("[t](https://a.b/x__y__z)", "[t](https://a.b/snake_case_name)").forEach { md ->
            assertEquals(md, inlineToMarkdown(inlineToHtml(md)))
        }
    }

    @Test
    fun `адрес со скобками в конце не теряет закрывающую скобку`() {
        val url = "https://en.wikipedia.org/wiki/Mercury_(planet)"
        assertEquals(LinkTarget(url, external = true), linkAt(url, 5))
    }

    @Test
    fun `скобка, закрывающая фразу, в адрес не входит`() {
        assertEquals(LinkTarget("https://a.b/c", external = true), linkAt("(см. https://a.b/c)", 8))
    }

    // ------------------------------------------------------------------ Markdown

    @Test
    fun `определения ссылок внутри ограды кода остаются кодом`() {
        assertEquals(
            listOf(
                listOf(BlockType.CODE to "[a]: http://x\nsee [a]"),
                // Метка в коде — не ссылка: определение под оградой никому не нужно и остаётся текстом.
                listOf(BlockType.CODE to "[section]\nkey=1", BlockType.TEXT to "[section]: http://evil"),
            ),
            listOf("```\n[a]: http://x\nsee [a]\n```", "```\n[section]\nkey=1\n```\n\n[section]: http://evil")
                .map { md -> markdownToBlocks(md).map { it.type to it.html } },
        )
    }

    @Test
    fun `метка порядка байтов не мешает заголовку и шапке`() {
        val front = "\uFEFF---\ntags: [a]\n---\nx"
        assertEquals(
            listOf("HEAD Заголовок", "TEXT текст", "x", "a"),
            markdownToBlocks("\uFEFF# Заголовок\nтекст").map { "${it.type} ${it.html}" } +
                stripFrontMatter(front) + frontMatterTag(front),
        )
    }

    /** Obsidian, Joplin, Notesnook: пример ссылки в коде — это текст, даже если такой файл или такая метка есть. */
    @Test
    fun `ссылки внутри кода остаются кодом`() {
        val line = "`![x](a.png)`, `![[a.png]]`, `arr[i]` и [`код`][i]"
        val blocks = markdownToBlocks("$line\n\n![x](a.png)\n\n[i]: https://i.ru") { "imp-1.png".takeIf { _ -> it == "a.png" } }
        assertEquals(
            "<tt>![x](a.png)</tt>, <tt>![[a.png]]</tt>, <tt>arr[i]</tt> и <a href=\"https://i.ru\"><tt>код</tt></a>",
            blocks.first().html,
        )
        assertEquals(listOf("", "imp-1.png"), blocks.map { it.file })
        // Метка с кодом внутри по-прежнему находит свой адрес.
        assertEquals("<a href=\"https://k.ru\"><tt>k</tt></a>", markdownToBlocks("[`k`]\n\n[`k`]: https://k.ru").single().html)
    }

    @Test
    fun `зачёркивание Bear двумя тильдами остаётся зачёркиванием`() {
        assertEquals("<s>strike</s>", markdownToBlocks(bearToMarkdown("~~strike~~").first).single().html)
    }

    // ------------------------------------------------------------------ HTML: ENEX и Notion

    @Test
    fun `экранированная разметка в pre и в ячейке не режет блоки`() {
        assertEquals(
            listOf(
                listOf(Block(id = "", type = BlockType.CODE, html = "&lt;div&gt;x&lt;/div&gt;")),
                listOf(Block(id = "", type = BlockType.TABLE, rows = listOf(listOf("a <br> b", "c")))),
            ),
            listOf("<pre>&lt;div&gt;x&lt;/div&gt;</pre>", "<table><tr><td>a &lt;br&gt; b</td><td>c</td></tr></table>")
                .map { htmlToBlocks(it).first.sansIds() },
        )
    }

    @Test
    fun `угловые скобки из текста html не становятся тегами`() {
        assertEquals(
            listOf("1 &lt; 2 &gt; 0", "&lt;b&gt;x&lt;/b&gt;"),
            listOf("<div>1 &lt; 2 &gt; 0</div>", "<div>&lt;b&gt;x&lt;/b&gt;</div>").map { htmlToBlocks(it).first.single().html },
        )
    }

    @Test
    fun `enex и notion доносят код с экранированными тегами`() {
        val expected = listOf(
            Block(id = "", html = "до"),
            Block(id = "", type = BlockType.CODE, html = "&lt;div&gt;"),
            Block(id = "", html = "после"),
        )
        val enex = """<en-export><note><title>Код</title>
            <content><![CDATA[<en-note><div>до</div><pre>&lt;div&gt;</pre><div>после</div></en-note>]]></content>
            </note></en-export>"""
        val notion = """<html><head><title>Код</title></head><body><article>
            <div class="page-body"><p>до</p><pre class="code"><code>&lt;div&gt;</code></pre><p>после</p></div>
            </article></body></html>"""
        assertEquals(
            listOf(expected, expected),
            listOf(
                parseEnex(enex.toByteArray()).single().blocks.sansIds(),
                parseNotionPage(notion, "Код.html") { null }.blocks.sansIds(),
            ),
        )
    }

    @Test
    fun `код и таблица у самого края en-note не теряются`() {
        assertEquals(
            listOf(
                listOf(Block(id = "", type = BlockType.CODE, html = "x")),
                listOf(Block(id = "", type = BlockType.TABLE, rows = listOf(listOf("a")))),
            ),
            listOf("<en-note><pre>x</pre></en-note>", "<en-note><table><tr><td>a</td></tr></table></en-note>")
                .map { htmlToBlocks(it).first.sansIds() },
        )
    }

    @Test
    fun `дефис в имени страницы Notion не пропадает`() {
        assertEquals("Re-design", stripNotionId("Re-design 0123456789abcdef0123456789abcdef"))
    }

    // ------------------------------------------------------------------ JSON: Keep и Standard Notes

    @Test
    fun `keep - элементы массивов не того вида не роняют разбор`() {
        val thrown = listOf("""{"listContent":[1]}""", """{"labels":[null]}""", """{"attachments":["x"]}""")
            .mapNotNull { src -> runCatching { parseKeep(src) { null } }.exceptionOrNull()?.let { "$src: $it" } }
        assertEquals(emptyList<String>(), thrown)
    }

    @Test
    fun `standard notes - мусор в items не теряет остальные заметки`() {
        val src = """{"items":[1,null,
            {"uuid":"t1","content_type":"Tag","content":{"title":"мысли","references":[7,{"uuid":"n1"}]}},
            {"uuid":"n1","content_type":"Note","content":{"title":"Идея","text":"x"}}]}"""
        assertEquals(listOf("Идея" to "мысли"), parseStandardNotes(src).map { it.title to it.tag })
    }

    @Test
    fun `keep - json без полей заметки заметкой не считается`() {
        assertEquals(listOf(null, null), listOf("""{"foo":1}""", """{"items":[]}""").map { src -> parseKeep(src) { null } })
    }

    @Test
    fun `случайный json не роняет разбор keep и standard notes`() {
        val random = Random(3)
        val failure = (1..3000).asSequence()
            .map { JsonObject(List(1 + random.nextInt(5)) { JSON_KEYS.random(random) to random.json(1) }.toMap()).toString() }
            .firstNotNullOfOrNull { src ->
                runCatching {
                    val notes = listOfNotNull(parseKeep(src) { null }) + parseStandardNotes(src)
                    // Строки из JSON — текст: тегом в заметке ни одна из них не становится.
                    check(notes.all { note -> note.blocks.none { '<' in it.html } })
                }.exceptionOrNull()?.let { "$src: $it" }
            }
        assertNull(failure)
    }

    /** Дерево JSON глубиной до 4 со всеми видами значений и ключами, которые ищут разборщики. */
    private fun Random.json(depth: Int): JsonElement = when (nextInt(if (depth < 4) 6 else 4)) {
        0 -> JsonNull
        1 -> JsonPrimitive(nextBoolean())
        2 -> JsonPrimitive(nextLong())
        3 -> JsonPrimitive(JSON_WORDS.random(this))
        4 -> JsonArray(List(nextInt(4)) { json(depth + 1) })
        else -> JsonObject(List(nextInt(5)) { JSON_KEYS.random(this) to json(depth + 1) }.toMap())
    }

    private companion object {
        val JSON_KEYS = listOf(
            "title", "textContent", "listContent", "attachments", "labels", "sharees", "color", "text", "isChecked",
            "filePath", "name", "items", "content_type", "content", "references", "uuid", "noteType", "protected",
            "created_at",
        )
        val JSON_WORDS = listOf("", "x", "<b>x</b>", "Note", "Tag", "super", "DEFAULT", "2024-03-01T10:00:00.000Z", "{\"root\":1}")
    }
}
