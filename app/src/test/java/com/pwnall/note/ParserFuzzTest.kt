package com.pwnall.note

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.random.Random

/**
 * Разбор того, что набрал человек или привёз чужой файл, не падает, не зависает и не портит знаки
 * ни на каком вводе. Случайный ввод идёт под постоянным зерном, поэтому любая находка повторяется.
 */
class ParserFuzzTest {

    // ------------------------------------------------------------------ случайный ввод

    /**
     * Кирпичики случайной строки: разметка всех разбираемых форматов и неудобные знаки Unicode.
     * U+E020/U+E021 здесь нет — по ним на выходе узнаётся невернувшийся кусок кода; сами такие
     * знаки в тексте проверяет тест про метки кода. Формулы проверяет свой разбор со своим набором.
     */
    private val atoms = listOf(
        "a", "я", "1", " ", "\t", "\n", "\r\n", "\r", "\u0000", "\uFEFF", "\u200D", "\u200F", "\u00A0",
        "\u0301", "İ", "😀", "\uD83D", "\uDE00", "\uE000", "\uE001", "\uE002", "\uE003", "\uE004", "\uE010",
        "\uE011", "\uE12A", "*", "**", "***", "_", "__", "~", "~~", "~~~", "==", "^", "`", "```", "```kotlin", "#",
        "## ", "- ", "+ ", "- [ ] ", "- [x] ", "1. ", "> ", "|", "| a | b |", "|---|", "---", "===", "\\",
        "\\*", "$", "$$", "[", "]", "(", ")", "[[", "]]", "[^1]", "[^1]: ", "[a]", "[a]: http://x.y",
        "<https://x.y>", "https://x.y/a_b", "www.x.y", "![](media/f.png)", "[1, 2](geo:1.00000,2.00000)",
        "<", ">", "&", "&amp;", "&lt;", "&#x1F600;", "&#0;", "&#99999999;", "<b>", "</b>", "<i>", "<u>",
        "</u>", "<tt>", "</tt>", "<span style=\"background-color:#FFF176;\">", "<span style=\"x\">", "</span>",
        "<a href=\"", "\">", "</a>", "<div>", "</div>", "<br>", "<li>", "<ul>", "</ul>", "<ol>", "<h1>", "<table>", "<tr>", "<td>",
        "</td>", "</tr>", "</table>", "<pre>", "</pre>", "<en-todo checked=\"true\"/>", "<en-media hash=\"ab\"/>",
        "<img src=\"a/b.png\">", "<title>", "</title>", "]]>", "<!--", "-->", "graph TD", "A[x]", "B(y)",
        "C{z}", "-->", "-.->", "==>", "|t|", "%%", ";", ":", ",", ".", "#тег", "#[", "#![", "@", "//", "/*",
        "*/", "\"", "'", "\"\"\"", "{", "}", "\\frac", "\\alpha", "tags: [a, b]", "tags:\n  - a", "type_: 1",
    )

    private fun Random.text(from: List<String>, most: Int = 30) =
        buildString { repeat(nextInt(most + 1)) { append(from[nextInt(from.size)]) } }

    /** Строка для сообщения об ошибке: невидимые и служебные знаки — кодами. */
    private fun shown(s: String) = s.map { if (it.code < 32 || it.code >= 0x7F) "\\u%04X".format(it.code) else "$it" }
        .joinToString("")

    /** Каждая строка из [SEEDS] × [texts] прогоняется через [check]; падение называет зерно и ввод. */
    private fun forEachText(from: List<String>, texts: Int = TEXTS, check: (String, Random) -> Unit) {
        for (seed in SEEDS) {
            val random = Random(seed)
            repeat(texts) {
                val s = random.text(from)
                try {
                    check(s, random)
                } catch (e: Throwable) {
                    throw AssertionError("зерно $seed, ввод «${shown(s)}»", e)
                }
            }
        }
    }

    @Test
    fun `случайная разметка не роняет ни один разбор`() = forEachText(atoms) { s, _ ->
        val blocks = markdownToBlocks(s)
        // Меток кода во вводе нет: метка на выходе — это кусок кода, который не вернулся на место.
        val html = inlineToHtml(s)
        assertTrue(html, html.none { it == '\uE020' || it == '\uE021' })
        inlineToMarkdown(s)
        stripFrontMatter(s)
        frontMatterTag(s)
        markdownToNoteBlocks(s, blocks)
        importedMarkdown(s) { "imp-1.png" }
        val everyType = BlockType.entries.map {
            Block(type = it, html = s, file = s, lang = s, transcript = s, rows = listOf(listOf(s, s)))
        }
        for (list in listOf(blocks, everyType)) {
            blocksToMarkdown(list)
            blockLines(list)
            preparePreview(list)
            noteToShareText(Note(title = s), list)
        }
        // Формулы и сноски лежат внутри текста по порядку и не заходят друг на друга.
        val marks = inlineMarks(s)
        assertTrue("$marks", marks.all { it.start in 0 until it.end && it.end <= s.length })
        assertTrue("$marks", marks.all { it.text in s.substring(it.start, it.end) })
        assertTrue("$marks", marks.zipWithNext().all { (a, b) -> a.end <= b.start })
        parseDiagram(s)
        parseDiagram("graph TD\n$s")
        LANGS.forEach { highlight(s, it.key) }
        htmlToBlocks(s)
        keepInline(s)
        parseJoplinItem(s)
        parseJoplinItem("$s\n\nid: 1\ntype_: 1")
        parseJoplinItem("a\n\n$s\n\nid: 1\nmarkup_language: 2\ntype_: 1") { "imp-1.png" }
        parseNotionPage(s, "Страница $s") { null }
        bearToMarkdown(s)
        bearTags(s)
        tokenize(s)
        parseEnex("<en-export><note><title>т</title><content><![CDATA[$s]]></content></note></en-export>".toByteArray())
    }

    @Test
    fun `ссылка под курсором - всегда кусок самого текста`() {
        var found = 0
        forEachText(atoms) { s, random ->
            val link = linkAt(s, random.nextInt(-1, s.length + 2)) ?: return@forEachText
            found++
            assertTrue(link.text, s.contains(link.text))
        }
        assertTrue("ссылок под курсором: $found", found > 100)
    }

    /** Текст без знаков разметки: метки в нём ставит только сама [mdWrap]. */
    private val plainAtoms = listOf("a", "я", " ", "\n", "1", "😀", "\u00A0", ".")

    @Test
    fun `вторая обёртка тем же знаком возвращает текст как был`() = forEachText(plainAtoms) { s, random ->
        val (open, close) = listOf("**" to "**", "*" to "*", "~~" to "~~", "==" to "==", "^" to "^", "<u>" to "</u>")
            .random(random)
        val from = random.nextInt(-2, s.length + 3)
        val to = random.nextInt(-2, s.length + 3)
        val once = mdWrap(s, from, to, open, close)
        // Выделение остаётся на том же куске текста, уже внутри меток.
        val start = from.coerceIn(0, s.length)
        assertEquals(s.substring(start, to.coerceIn(start, s.length)), once.text.substring(once.start, once.end))
        assertEquals(s, mdWrap(once.text, once.start, once.end, open, close).text)
    }

    @Test
    fun `отступ туда и обратно возвращает текст как был`() = forEachText(atoms) { s, random ->
        val cursor = random.nextInt(-2, s.length + 3)
        val deeper = mdIndent(s, cursor, deeper = true)
        // Курсор уезжает вместе со строкой и стоит перед тем же знаком.
        assertEquals(s.substring(cursor.coerceIn(0, s.length)), deeper.text.substring(deeper.start))
        assertEquals(s, mdIndent(deeper.text, deeper.start, deeper = false).text)
    }

    @Test
    fun `метка строки дважды возвращает простую строку как была`() = forEachText(atoms) { s, random ->
        val cursor = random.nextInt(s.length + 1)
        val from = s.lastIndexOf('\n', cursor - 1) + 1
        // Свойство про обычную строку: у строки, которая уже начинается с разметки, метка меняется.
        val first = s.drop(from).firstOrNull { it != ' ' && it != '\t' && it != '\u00A0' }
        if (first == null || !first.isLetter()) return@forEachText
        val prefix = listOf("# ", "### ", "- ", "- [ ] ", "1. ", "> ").random(random)
        val once = mdLinePrefix(s, cursor, prefix)
        assertTrue("$once", once.start in 0..once.text.length)
        assertEquals(s, mdLinePrefix(once.text, once.start, prefix).text)
    }

    @Test
    fun `курсив на жирном слове добавляется, а не снимает жирный`() {
        assertEquals("***x***", mdWrap("**x**", 2, 3, "*").text)
    }

    // ------------------------------------------------------------------ схемы

    /** Кирпичики Mermaid: каждый знак грамматики сам по себе, целые рамки, стрелки и служебные строки. */
    private val mermaid = listOf(
        "A", "B", "(", ")", "[", "]", "{", "}", "|", "\"", "-", ".", "=", ">", "<", "/", "\\", ";", "&", " ", "\n",
        "-->", "-.->", "==>", "|да|", "((x))", "[f(x)]", "{x?}", "[\"(x)\"]", "graph TD", "\nsubgraph", "\nstyle A", "\n%% x", "\r\n",
    )

    /** Схема, где случайны только подписи, рамки и стрелки, — и в каждой второй ещё один лишний кусок. */
    private fun Random.chart(): String {
        val frames = listOf("" to "", "(" to ")", "((" to "))", "[" to "]", "{" to "}", "(" to "))", "((" to ")", "[(" to ")]", "(" to "")
        val lines = List(1 + nextInt(3)) {
            List(1 + nextInt(3)) {
                val (open, close) = frames.random(this)
                val label = if (nextBoolean()) "f x" else text(mermaid, most = 3)
                "ABC".random(this) + open + label.takeIf { open.isNotEmpty() }.orEmpty() + close
            }.joinToString(listOf("-->", " --> ", "-.->|да| ", "==>").random(this))
        }.joinToString("\n")
        val at = nextInt(lines.length + 1)
        return if (nextBoolean()) lines else lines.take(at) + mermaid.random(this) + lines.drop(at)
    }

    @Test(timeout = 60_000)
    fun `случайная схема не роняет разбор, а подписи - куски исходника`() {
        var labelled = 0
        forEachText(mermaid, texts = 20_000) { s, random ->
            for (source in listOf(s, "graph TD\n$s", "graph TD\n${random.chart()}")) try {
                val diagram = parseDiagram(source) ?: continue
                if (diagram.nodes.any { it.label != it.id }) labelled++
                diagram.nodes.forEach { assertTrue("$it", it.id in source && it.label in source) }
                diagram.edges.forEach { assertTrue("$it", it.label in source && it.from in diagram.nodes.indices && it.to in diagram.nodes.indices) }
            } catch (e: Throwable) {
                throw AssertionError("схема «${shown(source)}»", e)
            }
        }
        assertTrue("схем с подписями: $labelled", labelled > 2_000)
    }

    // ------------------------------------------------------------------ ввоз

    private val references = listOf(
        "[a]", "[b]", "[a][b]", "[a][]", "![a][b]", "[нет]", "[a][нет]", "\n[a]: http://x.y\n", "\n[b]: <http://z.w> \"т\"\n",
        "\n[a]: http://second\n", "[a]: http://x.y", "`[a]`", "`[a]: http://x.y`", "\n```\n", "\n~~~\n", "\n````\n", "\n", " ", "слово", "[^1]",
        "\n[^1]: сноска", "[[a]]", "(", ")", "- ", "> ", "|", "*", "\\",
    )

    @Test
    fun `ссылки через метку не теряют адресов и не трогают кода`() = forEachText(references) { s, _ ->
        val blocks = markdownToBlocks(s)
        val out = blocks.joinToString("\n") { it.html + it.rows }
        listOf("http://x.y", "http://z.w", "http://second", "сноска").filter { it in s }.forEach { assertTrue(it, it in out) }
        blocks.filter { it.type == BlockType.CODE }.forEach { assertTrue(it.html, it.html.htmlToPlainText() in s) }
    }

    /** Знаки, из которых 3.x мог сложить имя вложения. */
    private val nameSigns = listOf(
        "a", "я", "1", " ", "  ", ".", "..", "\\", "(", ")", "[", "]", "%", "%20", "+", "*", "_", "~", "`", "\"", "'", "<", ">", "&", "&amp;",
        "#", "?", "|", "\n", "\t", "漢", "😀", ".enc", "jpg", "!", "$1", "media/".dropLast(1),
    )

    @Test
    fun `вложение с любым именем находится и в строке заметки, и в разметке`() = forEachText(nameSigns) { s, random ->
        val names = List(1 + random.nextInt(4)) { at -> "0000000$at-3d4e-4f50-8a9b-0c1d2e3f4a5b." + random.text(nameSigns, most = 8) }
            .filter(::validMediaName)
        val blocks = names.map { Block(type = BlockType.FILE, file = it, html = s) }
        assertEquals(names, namesOf(listOf(mediaOf(blocks, "")), names))
        assertEquals(names, markdownToNoteBlocks(blocksToMarkdown(blocks), blocks).map { it.file })
        assertEquals(names, filesIn(blocks.encode()))
        names.forEach { assertTrue(it, blocks.encode().mentions(it)) }
        // Чужая строка — какая угодно: всё названное в ней действительно есть.
        namesOf(listOf(s), names + "a").forEach { assertTrue(it, it in s) }
    }

    /** Теги целиком: слова между ними — весь текст страницы. Ссылок и таблиц нет — они добавляют и убирают текст сами. */
    private val page = listOf(
        "<pre>", "</pre>", "<PRE class=\"x\">", "<code>", "</code>", "<div>", "</div>", "<div style=\"x\">", "<br>", "<br/>", "<p>", "</p>",
        "<ul>", "</ul>", "<ol>", "<li>", "</li>", "<h2>", "</h2>", "<blockquote>", "</blockquote>", "<b>", "</b>", "<span>", "</span>",
        "слово", "раз", "два", "x &lt; y", "&lt;div&gt;", "&amp;lt;", "\n", "\n\n", "\r\n", " ", "    ",
    )

    private fun String.solid() = filterNot { it.isWhitespace() }

    @Test
    fun `страница не теряет и не переставляет текста`() = forEachText(page) { s, _ ->
        val (blocks, _) = htmlToBlocks(s)
        assertEquals(s.htmlToPlainText().solid(), blocks.joinToString("") { it.html.htmlToPlainText() }.solid())
    }

    @Test
    fun `строки кода делят и перевод строки, и br, и div`() =
        forEachText(listOf("раз", "два", "x &lt; y", "<b>", "</b>", " ", "\n", "\r\n", "<br>", "<div>", "</div>", "</div><div>")) { s, _ ->
            val expected = s.split(Regex("<br>|</?div>|\n")).map { it.htmlToPlainText().trim() }.filter { it.isNotEmpty() }
            val code = htmlToBlocks("<pre>$s</pre>").first.single()
            assertEquals(BlockType.CODE, code.type)
            assertEquals(expected, code.html.htmlToPlainText().split('\n').map { it.trim() }.filter { it.isNotEmpty() })
        }

    /** Код — только целыми кусками: чем бы ни был сосед, `#код` остаётся внутри. */
    private val bear = listOf(
        " ~чертой~ ", "~~снято~~", "#тег", "#другой тег#", "слово", " ", "\n", "![](a.png)<!-- {\"width\":3} -->", "`#код ~a~`",
        "\n```\n#код ~a~\n~~~\n```\n", "\n~~~\n#код ~a~\n```\n~~~\n", "\n~~~~ js\n~~~\n#код ~a~\n~~~~~\n",
    )

    @Test
    fun `разбор Bear не правит кода и не берёт из него меток`() = forEachText(bear) { s, _ ->
        val out = bearToMarkdown(s).first
        assertFalse(bearTags(s), "код" in bearTags(s).toTagList())
        assertEquals(Regex("#код ~a~").findAll(s).count(), Regex("#код ~a~").findAll(out).count())
        assertFalse(out, "~чертой~" in out)
        fun code(text: String) = markdownToBlocks(text).filter { it.type == BlockType.CODE }.map { it.html }
        assertEquals(code(s), code(out))
        assertEquals(Regex("(?m)^#код").findAll(s).count(), code(out).size)
    }

    // ------------------------------------------------------------------ формулы

    /** Кирпичики TeX: команды с аргументами, скобки и одинокие обратные черты. */
    private val tex = listOf(
        "\\", "^", "_", "{", "}", "[", "]", "\\frac", "\\sqrt", "\\left", "\\right", "\\text", "\\alpha",
        "\\\\", ".", "a", "1", " ", "&", "$",
    )

    @Test
    fun `обратная черта последним знаком аргумента не роняет формулу`() {
        assertTrue(formulaText("x^\\").contains("x"))
        assertTrue(formulaText("x_\\").contains("x"))
        assertTrue(formulaText("\\frac\\").contains("/"))
        assertTrue(formulaText("\\sqrt\\").contains("√"))
        // Так она попадает в заметку: `\$` закрывает строчную формулу, и просмотр разбирает её.
        inlineMarks("a \$x^\\\$ b").forEach { formulaParts(it.text) }
    }

    @Test
    fun `одинокая обратная черта - пробел`() {
        assertEquals(" ", formulaText("\\"))
        assertEquals("x ", formulaText("x\\"))
    }

    @Test
    fun `случайный TeX не роняет разбор формулы`() = forEachText(tex) { s, _ -> formulaParts(s) }

    @Test
    fun `глубоко вложенные дроби не переполняют стек`() {
        val deep = "\\frac{".repeat(5_000) + "}{1}".repeat(5_000)
        var error: Throwable? = null
        // Стек задан явно: у потока по умолчанию его размер зависит от JVM и платформы.
        val worker = Thread(null, { error = runCatching { formulaParts(deep) }.exceptionOrNull() }, "tex", 1L shl 20)
        worker.start()
        worker.join()
        assertNull(error)
    }

    // ------------------------------------------------------------------ метки-заполнители в тексте

    @Test
    fun `метки кода из области частного использования в тексте не роняют разбор`() {
        val typed = "x \uE0203\uE021 y"
        assertEquals(typed, inlineToHtml(typed))
        assertEquals("<tt>a</tt> \uE0200\uE021", inlineToHtml("`a` \uE0200\uE021"))
        markdownToBlocks(typed)
        parseJoplinItem("Заголовок\n\n$typed\n\nid: 1\ntype_: 1")
    }

    @Test
    fun `знак из области частного использования не становится знаком разметки`() {
        assertEquals("icon \uE12A here", inlineToHtml("icon \uE12A here"))
    }

    @Test
    fun `знаки U+E010 и U+E011 в тексте не становятся угловыми скобками`() {
        assertEquals("a\uE010b\uE011c", inlineToMarkdown("a\uE010b\uE011c"))
    }

    @Test
    fun `текст между знаками U+E000 не пропадает из html`() {
        val (blocks, _) = htmlToBlocks("<div>\uE000x\uE000</div>")
        assertTrue("$blocks", blocks.any { it.html.contains("x") })
    }

    // ------------------------------------------------------------------ патологический размер

    @Test(timeout = 3_000)
    fun `двойные подчёркивания на длинной строке разбираются быстро`() {
        inlineToHtml(" __x".repeat(32_000))
    }

    @Test(timeout = 3_000)
    fun `длинный ряд скобок подсвечивается быстро`() {
        highlight("#[".repeat(100_000), "rust")
        highlight("x" + "[".repeat(200_000), "csharp")
    }

    @Test(timeout = 3_000)
    fun `ряд обратных кавычек разбирается без взрыва`() {
        // Код в кавычках ищется регуляркой с обратной ссылкой: тест держит её от взрывного перебора.
        inlineToHtml("`".repeat(4_000))
    }

    // ------------------------------------------------------------------ байты: архивы, пакеты, кадры

    @Test
    fun `случайные байты - не пакет, не кадр и не архив`() {
        val random = Random(3)
        repeat(BYTE_INPUTS) {
            val bytes = random.nextBytes(random.nextInt(2_000))
            assertNull(readPackage(bytes))
            assertNull(parseFrame(bytes))
            var broken = false
            assertTrue(readZip(bytes) { broken = true }.isEmpty())
            assertTrue(broken)
            readTar(bytes)
        }
        // Опись заявляет один байт — обрезанный JSON; и длину, которая переполняет Int.
        assertNull(readPackage(byteArrayOf(0, 0, 0, 1, '{'.code.toByte())))
        assertNull(readPackage(byteArrayOf(0x7F, -1, -1, -1, '{'.code.toByte())))
    }

    private fun tar(files: Map<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        files.forEach { (name, data) ->
            val header = ByteArray(512)
            name.toByteArray().copyInto(header)
            "%011o\u0000".format(data.size).toByteArray().copyInto(header, 124)
            header[156] = '0'.code.toByte()
            out.write(header)
            out.write(data.copyOf((data.size + 511) / 512 * 512))
        }
        out.write(ByteArray(1024))
        return out.toByteArray()
    }

    @Test
    fun `tar читается целиком, а обрезанный не выдаёт чужих байтов`() {
        val files = mapOf("note.md" to "первая".toByteArray(), "resources/0123.png" to ByteArray(700) { it.toByte() })
        val tar = tar(files)
        assertEquals(files.mapValues { it.value.toList() }, readTar(tar).mapValues { it.value.toList() })
        // Последний нулевой блок — запас: конец архива виден и без него.
        val end = tar.size - 512
        for (cut in 0..tar.size) {
            var truncated = false
            readTar(tar.copyOf(cut)) { truncated = true }.forEach { (name, data) ->
                assertEquals("обрезано на $cut", files[name]?.toList(), data.toList())
            }
            // Оборванный файл отдаёт целое до обрыва, но за целый не сходит.
            assertEquals("обрезано на $cut", cut < end, truncated)
        }
    }

    @Test
    fun `zip читается без каталогов и путей наверх, а обрезанный отдаёт целое до обрыва и сообщает о нём`() {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            val entries = listOf("a.md" to "первая", "dir/" to "", "../evil.md" to "x", "b/c.txt" to "вторая".repeat(50))
            entries.forEach { (name, text) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
        }
        val bytes = out.toByteArray()
        val expected = mapOf("a.md" to "первая", "b/c.txt" to "вторая".repeat(50))
        var broken = false
        fun read(zip: ByteArray): Map<String, String> {
            broken = false
            return readZip(zip) { broken = true }.mapValues { it.value.decodeToString() }
        }
        assertEquals(expected, read(bytes))
        assertFalse(broken)
        val headers = (0..bytes.size - 4).filter { bytes.copyOfRange(it, it + 4).contentEquals(byteArrayOf(0x50, 0x4B, 3, 4)) }
        for (cut in bytes.indices) {
            val read = read(bytes.copyOf(cut))
            read.forEach { (name, text) -> assertEquals("обрезано на $cut", expected[name], text) }
            // Первая заметка цела, как только прочитана её контрольная сумма: за ней до второй записи — только два размера.
            // И обрыв ровно между записями — тоже обрыв.
            assertEquals("обрезано на $cut", cut >= headers[1] - 8, "a.md" in read)
            assertTrue("обрезано на $cut", broken)
        }
        // Испорченный заголовок посреди архива: конец на месте, а записей меньше обещанного.
        assertEquals(setOf("a.md"), read(bytes.copyOf().also { it[headers[3]] = 0 }).keys)
        assertTrue(broken)
        // Запись под паролем.
        assertEquals(setOf("a.md"), read(bytes.copyOf().also { it[headers[3] + 6] = 1 }).keys)
        assertTrue(broken)
    }

    @Test
    fun `пометки macOS в архиве - не заметки`() {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            listOf("Папка/a.md", "__MACOSX/Папка/._a.md", "Папка/._b.md", "Папка/.скрытая.md").forEach { name ->
                zip.putNextEntry(ZipEntry(name))
                zip.write("текст".toByteArray())
                zip.closeEntry()
            }
        }
        var broken = false
        assertEquals(setOf("Папка/a.md", "Папка/.скрытая.md"), readZip(out.toByteArray()) { broken = true }.keys)
        assertFalse(broken)
    }

    @Test
    fun `кадр с подменённым битом под контрольной суммой отбрасывается`() {
        val raw = buildFrames(Random(5).nextBytes(300))[0]
        assertNotNull(parseFrame(raw))
        // Номер потока, номер кадра и их число суммой не покрыты: целиком пакет сверяют gzip и GCM.
        val covered = listOf(0, 1) + (8 until raw.size)
        for (at in covered) for (bit in 0 until 8) {
            val bad = raw.copyOf().also { it[at] = (it[at].toInt() xor (1 shl bit)).toByte() }
            assertNull("байт $at, бит $bit", parseFrame(bad))
        }
    }

    @Test
    fun `кадр того же потока, но другой длины начинает сборку заново`() {
        val collector = FrameCollector()
        collector.accept(QrFrame(stream = 7, seq = 0, total = 3, chunk = byteArrayOf(1)))
        collector.accept(QrFrame(stream = 7, seq = 2, total = 3, chunk = byteArrayOf(2)))
        collector.accept(QrFrame(stream = 7, seq = 0, total = 2, chunk = byteArrayOf(3)))
        assertEquals(1, collector.received)
        assertEquals(2, collector.total)
    }

    // ------------------------------------------------------------------ токенизатор

    private fun tokenizer(name: String) = Tokenizer.fromJson(javaClass.getResource("/tokenizer/$name")!!.readText())

    /** Кирпичики текста заметки для токенизатора. Две последние — одинокие половинки суррогатной пары. */
    private val prose = listOf(
        "a", "hello", "there", " ", "  ", "\n", "\r\n", "\t", "\u0000", "\u200F", "\u200D", "\uFEFF", "😀",
        "👩\u200D💻", "привет", "мир", "中文", "日本語", "é", "e\u0301", "ﬁ", "<s>", "</s>", "<unk>", "▁", "Ġ", "!",
        "'s", "123", "\uD83D", "\uDE00",
    )

    @Test
    fun `токенизаторы не падают на любом тексте заметки`() {
        val bpe = tokenizer("bpe.json")
        val unigram = tokenizer("unigram.json")
        forEachText(prose) { s, _ ->
            bpe.encode(s)
            unigram.encode(s)
        }
    }

    @Test
    fun `байтовый BPE возвращает текст ровно тем же`() {
        val bpe = tokenizer("bpe.json")
        forEachText(prose.dropLast(2)) { s, _ -> assertEquals(s, bpe.decode(bpe.encode(s))) }
    }

    @Test
    fun `битый файл SentencePiece - исключение, а не ошибка виртуальной машины`() {
        val random = Random(8)
        val inputs = listOf(ByteArray(10) { 0x0A }) + List(BYTE_INPUTS) { random.nextBytes(random.nextInt(64)) }
        for (bytes in inputs) {
            val error = runCatching { Tokenizer.fromSentencePiece(bytes) }.exceptionOrNull()
            assertTrue("$error", error == null || error is Exception)
        }
    }

    @Test
    fun `таблица нормализации с огромной заявленной длиной не валит память`() {
        // NormalizerSpec (поле 3) с precompiled_charsmap (поле 2), чьё трие заявлено в 2 ГБ:
        // на куче теста это OutOfMemoryError, а его GrammarCheck не ловит.
        val bytes = byteArrayOf(0x1A, 0x06, 0x12, 0x04, -1, -1, -1, 0x7F)
        val error = runCatching { Tokenizer.fromSentencePiece(bytes) }.exceptionOrNull()
        assertTrue("$error", error == null || error is Exception)
    }

    private companion object {
        val SEEDS = listOf(1, 2, 3)
        const val TEXTS = 5_000
        const val BYTE_INPUTS = 2_000
    }
}
