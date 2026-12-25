package com.pwnall.note

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.management.ManagementFactory

/**
 * Чужой текст разбирается за время, растущее вместе с длиной, а не с её квадратом: иначе строка в сотню килобайт
 * вешает просмотр, а ввоз с нею держит хранилище открытым. Первый тест берёт все регулярки из исходников, второй —
 * сами разборы: квадрат бывает и в цикле вокруг простой регулярки.
 */
class LinearParsingTest {

    @Test
    fun `ни одна регулярка не перечитывает длинный текст заново`() {
        val patterns = sourcePatterns()
        assertTrue("исходники не найдены из ${File("").absolutePath}", patterns.size > 100)
        val slow = patterns.mapNotNull { (where, pattern) ->
            val regex = Regex(pattern, RegexOption.IGNORE_CASE)
            attacks(pattern).firstOrNull { text ->
                val counted = Counted(text)
                try {
                    regex.findAll(counted).count()
                    false
                } catch (_: TooManySteps) {
                    true
                }
            }?.let { "$where $pattern\n    на «${it.take(24).replace("\n", "\\n").replace("\t", "\\t")}…${it.takeLast(3)}»" }
        }
        assertEquals("", slow.joinToString("\n"))
    }

    /**
     * Каждый круг повтора группы лежит в стеке разбора, а на Android он конечен: сотни тысяч кругов — исключение.
     * Повтор одного знака или набора стека не занимает, ленивый — тоже.
     */
    @Test
    fun `повтор группы в регулярке ограничен числом`() {
        val endless = Regex("""(?<!\\)\)(?:[*+](?!\?)|\{\d+,})""")
        assertEquals(emptyList<String>(), sourcePatterns().filter { endless.containsMatchIn(it.second) }.map { it.toString() })
    }

    /**
     * `findAll`, `find` с места и `replace` с вычислением заводят Matcher на каждое совпадение, а в Android он всякий раз
     * копирует весь текст — квадрат, которого на JVM не увидеть. Ищем через `eachMatch`.
     */
    @Test
    fun `ни один разбор не заводит Matcher на каждое совпадение`() {
        val costly = Regex("""\.findAll\(|\.find\([^()]*, |[A-Z]\.replace\(.*\) ?\{|\.replace\((?:[A-Z_]+|(?:Regex|tagRegex)\([^\n]*"\))\) ?\{""")
        val found = sources().flatMap { file ->
            file.readLines().mapIndexedNotNull { at, line -> "${file.name}:${at + 1} ${line.trim()}".takeIf { costly.containsMatchIn(line) } }
        }
        assertEquals("", found.joinToString("\n"))
    }

    /**
     * А за каждым совпадением искать можно только в его куске: `find(line)` и `indexOf` по всей строке — та же копия и тот
     * же квадрат. Здесь — всё, что ищут внутри `eachMatch` и прочих; новое дописывают, убедившись, что ищут в куске.
     */
    @Test
    fun `за каждым совпадением ищут только в его куске`() {
        val each = Regex("""\b(?:eachMatch|replaceEach|replaceTagPairs|replaceElements|eachHtml|eachText|tagPairs)(?=\(| \{)""")
        val search = Regex("""[\w)]+\.(?:find|containsMatchIn|matchEntire|matches|indexOf|lastIndexOf)\((?=[^)])[^,()\n]*""")
        val found = sources().flatMap { file ->
            // Скобки в строках и пояснениях — не скобки кода.
            val code = NOT_CODE.replace(file.readText(), "\"\"")
            assertEquals("${file.name}: скобки не сошлись", code.count { it == '{' }, code.count { it == '}' })
            each.findAll(code).flatMap { call ->
                val called = call.range.last + 1
                val from = if (code[called] == '(') closing(code, called, '(', ')') else called
                val open = code.indexOf('{', from)
                if (open < 0 || '\n' in code.substring(from, open)) emptySequence()
                else search.findAll(code.substring(open, closing(code, open, '{', '}'))).map { "${file.name} ${it.value}" }
            }
        }
        assertEquals(
            listOf(
                "Import.kt BAR.containsMatchIn(label",
                "Import.kt BREAK.matches(found",
                // Начало строки, два десятка знаков.
                "Import.kt QUOTED.find(line.take",
                "ImportFormats.kt CODE_LANG.find(m.tag + m.inner.tagHead",
                // Каждый конец ищут за прошлым, а не нашедшийся — один раз.
                "ImportFormats.kt html.indexOf(close",
                "Markdown.kt MARK_TAG.matchEntire(piece.value",
            ),
            found.distinct().sorted(),
        )
    }

    /** Скобка, которая закрывает стоящую в [at]. */
    private fun closing(code: String, at: Int, open: Char, close: Char): Int {
        var depth = 0
        for (i in at until code.length) {
            if (code[i] == open) depth++
            if (code[i] == close && --depth == 0) return i
        }
        error("не закрыта скобка: ${code.substring(at).take(80)}")
    }

    /** `indexOf` быстр: на [LONG] знаках его квадрата не видно, и на миллионе ещё нет. Кириллица — чтобы знак занимал два байта. */
    @Test(timeout = 60_000)
    fun `незакрытая степень корня не ищет скобку до конца формулы`() {
        val cpu = ManagementFactory.getThreadMXBean()
        val started = cpu.currentThreadCpuTime
        formulaText("ж" + "\\sqrt[".repeat(4_000_000 / 6))
        val ms = (cpu.currentThreadCpuTime - started) / 1_000_000
        assertTrue("$ms мс", ms < 3_000)
    }

    @Test(timeout = 180_000)
    fun `разбор чужого текста не уходит в квадрат`() {
        val cpu = ManagementFactory.getThreadMXBean()
        val slow = PARSERS.mapNotNull { (name, parse) ->
            OPENERS.asSequence()
                .flatMap { sequenceOf(it.repeat(LONG / it.length), it + " ".repeat(LONG), it + "a ".repeat(LONG / 2)) }
                .firstNotNullOfOrNull { text ->
                    // Время процессора, а не часов: соседняя сборка тест не роняет.
                    fun measure(): Long {
                        val started = cpu.currentThreadCpuTime
                        try {
                            parse("$text!")
                        } catch (_: StackOverflowError) {
                            return Long.MAX_VALUE
                        }
                        return (cpu.currentThreadCpuTime - started) / 1_000_000
                    }
                    // Второй замер — из-за разогрева JVM: он достаётся первому же разбору.
                    val ms = if (measure() > LIMIT_MS) measure() else 0
                    "$name на «${text.take(16)}…»: $ms мс".takeIf { ms > LIMIT_MS }
                }
        }
        assertEquals("", slow.joinToString("\n"))
    }

    /** Теги друг в друге, и каждый закрыт: проход по тексту на каждый уровень вложенности — тоже квадрат. */
    @Test(timeout = 180_000)
    fun `вложенные теги не стоят по проходу на уровень`() {
        val cpu = ManagementFactory.getThreadMXBean()
        val tag = Regex("""<([a-z][a-z0-9-]*)[^<>]*>""")
        val slow = OPENERS.mapNotNull { opener -> tag.matchEntire(opener)?.let { opener to "</${it.groupValues[1]}>" } }.flatMap { (open, close) ->
            val text = open.repeat(DEPTH) + "a" + close.repeat(DEPTH)
            PARSERS.filter { it.first in OF_BLOCK }.mapNotNull { (name, parse) ->
                val started = cpu.currentThreadCpuTime
                parse(text)
                val ms = (cpu.currentThreadCpuTime - started) / 1_000_000
                "$name на «$open»: $ms мс".takeIf { ms > 3_000 }
            }
        }
        assertEquals("", slow.joinToString("\n"))
    }

    /** Все регулярки исходников: где стоит и сама запись; подставленное в неё — просто знаком. */
    private fun sourcePatterns(): List<Pair<String, String>> {
        val call = Regex("""\b(?:Regex|tagRegex)\(\s*(?=")""")
        val inserted = Regex("""\$\{[^}]*}|\$[A-Za-z_]\w*""")
        return sources().flatMap { file ->
            val source = file.readText()
            call.findAll(source).map { found ->
                val pattern = StringBuilder()
                var at = found.range.last + 1
                while (true) {
                    val raw = source.startsWith(RAW, at)
                    val literal = (if (raw) RAW_LITERAL else LITERAL).matchAt(source, at)!!
                    val text = inserted.replace(literal.groupValues[1], "9")
                    pattern.append(if (raw) text else ESCAPE.replace(text) { unescaped(it.groupValues[1]) })
                    at = PLUS.matchAt(source, literal.range.last + 1)?.let { it.range.last + 1 } ?: break
                }
                "${file.name}:${source.take(found.range.first).count { it == '\n' } + 1}" to pattern.toString()
            }
        }
    }

    /** Рабочий каталог юнит-тестов — модуль `app`. */
    private fun sources(): List<File> = File("src/main/java").walkTopDown().filter { it.extension == "kt" }.toList()

    private fun unescaped(escape: String): String = when (escape[0]) {
        'n' -> "\n"
        't' -> "\t"
        'r' -> "\r"
        'u' -> escape.drop(1).toInt(16).toChar().toString()
        else -> escape
    }

    /** Длинные ряды знаков, которые в записи [pattern] встречаются, — и сами по себе, и за началом чужой разметки. */
    private fun attacks(pattern: String): Sequence<String> {
        val signs = (pattern.filterNot { it.isLetterOrDigit() } + " \t\n\\a1").toSet()
        return sequence {
            (listOf("") + OPENERS).forEach { opener ->
                signs.forEach { sign ->
                    yield(opener + "$sign".repeat(SHORT))
                    yield((opener + sign).repeat(SHORT / (opener.length + 1)))
                }
            }
        }
            // Теги ищутся только до последней «>» (tagHead в ImportFormats.kt).
            .map { if ("[^>]*>" in pattern) it.substring(0, it.lastIndexOf('>') + 1) else it + END }
    }

    private object TooManySteps : RuntimeException() {
        private fun readResolve(): Any = TooManySteps
    }

    /** Текст, который считает, сколько раз из него прочли: у счёта, в отличие от часов, нет плохих дней. */
    private class Counted(private val text: String) : CharSequence {
        private var steps = 0
        override val length get() = text.length
        override fun get(index: Int): Char {
            if (++steps > STEPS_PER_CHAR * (text.length + 1)) throw TooManySteps
            return text[index]
        }
        override fun subSequence(startIndex: Int, endIndex: Int) = text.substring(startIndex, endIndex)
        override fun toString() = text
    }

    private companion object {
        const val SHORT = 2_000
        const val LONG = 40_000
        const val STEPS_PER_CHAR = 60
        const val LIMIT_MS = 500
        const val DEPTH = 10_000

        /** Разборы сохранённого HTML блока: он приходит и с чужой копией, как есть. */
        val OF_BLOCK = setOf("HTML блока в Markdown", "ячейка таблицы", "печать", "связи")

        /** Конец, до которого не дотягивается ни `.`, ни `$`, ни один набор знаков. */
        const val END = "\u2028\u0001"

        const val RAW = "\"\"\""
        val RAW_LITERAL = Regex("\"\"\"([\\s\\S]*?\"*)\"\"\"(?!\")")
        val LITERAL = Regex("\"((?:[^\"\\\\]|\\\\.)*)\"")
        val ESCAPE = Regex("""\\(u[0-9A-Fa-f]{4}|.)""")

        /** Строка (и подставленное в неё), знак в апострофах, пояснение. */
        val NOT_CODE = Regex(
            "\"\"\"[\\s\\S]*?\"*\"\"\"(?!\")|\"(?:[^\"\\\\$]|\\\\.|\\$(?!\\{)|\\$\\{(?:[^{}\"]|\"(?:[^\"\\\\]|\\\\.)*\"|\\{[^{}]*})*})*\"|" +
                """'(?:\\u[0-9a-fA-F]{4}|\\.|[^'\\])'|//[^\n]*|/\*[\s\S]*?\*/""",
        )
        val PLUS = Regex("""\s*\+\s*(?://[^\n]*\s*)*(?=")""")

        /** Начала разметки, за которыми разбор ищет конец. Новая разметка — новая строка здесь. */
        val OPENERS = listOf(
            " ", "\n", "\\", "[", "(", "<", "a", ".", "1.", "- ", "- a\n", "#", "|", "| a |\n", "> ", "`", "``\\", "```", "```\n", "```js ", "~~~", "~~~\n", "~~~js ",
            "*a", "**a", "***a", "_a", "__a", " __a", "~a", "~~a", " ~a", "~a ", "==a", "^a", "\$a", "\$\$", "\$\$a", "\$\$\n",
            "[a](", "[a](b", "[a](<", "](<b", "[a](b \"", "[a](b(", "https://e/_", "https://e/~", "[a]: b\n", "[a]: b \"", "[a]", "[a][", "[^", "[^a", "[^a]: b\n", "[[", "![", "![[", "![[a|", "!\\", "[](media/", "![](media/a)",
            "<b>", "</b>", "<b> ", " </b>", "<sub>", "<sub> ", "<tt>", "<a href=\"", "<a href=\"b\">", "<a href=\"https://b\">", "<a href=\"https://b\"><p>", "<a href='", "<span style=\"", "<span style=\"color:red\">",
            "<table>", "<table><tr><td>", "<pre>", "<pre><br>", "<pre><div>", "<pre>\n<div>", "<li>", "<ul>", "<ul><li>", "<ol", "<h1>", "<blockquote>", "<en-media ", "<en-todo ", "<!-- {", "<!--", "<!-- -->", "<script>", "<style><!--", "<img src='", "<img src = ", "<span style='", "<br>", "<br", "| <br>", "<a href=\"b\">x</a>", "| <a href=\"b\">x</a>",
            "<div style=\"--en-codeblock:true\">", "<span class=\"katex\">", "<en-crypt>", "<mark>", "<input ", "<caption>", "<table><caption>", "<summary style=\"font-size:1.5em\">",
            "![a](b)<!-- {", "&", "&lt;", "&lt;http:", "<http:", "&#", "&#1;",
            "https://", "graph ", "graph TD\n", "graph TD\na-->", "tags:", "tags: [", "tags: a, ", "tags: a #", " # ", "tags:\n", "---\ntags:\n", "---\ntags: [", "mean:", "model_name:",
            "a: ", "\"", "\"file\":\"", "'", "/*", "//", "\\frac{", "\\sqrt[", "{", "a\r", "\uE000", "\uE020",
        )

        val PARSERS: List<Pair<String, (String) -> Unit>> = listOf(
            "Markdown" to { text -> markdownToBlocks(text) { "imp-1.png" } },
            "чужой Markdown" to { text -> importedMarkdown(text) { "imp-1.png" } },
            "HTML в своём файле" to { htmlAsText(it) },
            "правка Markdown" to { markdownToNoteBlocks(it, listOf(Block(type = BlockType.IMAGE, file = "a"))) },
            "шапка файла" to { frontMatterTag("---\n$it\n---\n") },
            "свойства файла" to { droppedProperties("---\n$it\n---\n") },
            "HTML" to { text -> htmlToBlocks(text) { "imp-1.png" } },
            "Notion" to { text -> parseNotionPage(text, text.take(200)) { null } },
            "Joplin" to { parseJoplinItem("a\n\n$it\n\nid: 1\ntype_: 1") },
            "Joplin HTML" to { text -> parseJoplinItem("a\n\n$text\n\nid: 1\nmarkup_language: 2\ntype_: 1") { "imp-1.png" } },
            "Bear" to { bearToMarkdown(it) },
            "метки Bear" to { bearTags(it) },
            "HTML блока в Markdown" to { inlineToMarkdown(it) },
            "ячейка таблицы" to { cellToMarkdown(it) },
            "печать" to { printableHtml(it) },
            "просмотр" to { preparePreview(it.split('\n').map { line -> Block(html = escapeHtmlText(line)) }) },
            "формула" to { formulaText(it) },
            "схема" to { parseDiagram(it.take(20_000)) },
            "код" to { text -> LANGS.forEach { highlight(text, it.key) } },
            "ссылка под пальцем" to { linkAt(it, 1) },
            "связи" to { wikiTargets(listOf(Block(html = it))) },
            "имена файлов" to { filesIn(it) },
            "предложения" to { sentences(it) },
            "конец предложения" to { keepTail(it, "a.") },
            "роль модели" to { grammarRole(it) },
            "похожие" to { tokenize(it) },
            "описание модели" to { ocrDetParams(it); ocrModelName(it); ocrDictionary("character_dict:\n$it") },
        )
    }
}
