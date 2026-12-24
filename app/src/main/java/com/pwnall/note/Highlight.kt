package com.pwnall.note

/**
 * Подсветка синтаксиса без единой зависимости.
 *
 * shortcut: это лексер, а не парсер. Он различает комментарии, строки, числа, ключевые слова
 * и подписи — то есть ровно то, что видно глазом в блоке кода на телефоне. Он не строит дерево,
 * не знает про области видимости и не отличит переменную от типа. Если когда-нибудь понадобится
 * настоящая подсветка, начинать надо с готовой грамматики (tree-sitter), а не с расширения
 * этих правил: они специально держатся простыми и предсказуемыми.
 */

/** Что именно нашли в тексте. Цвета живут в теме, а не здесь. */
enum class Token { PLAIN, KEYWORD, TYPE, STRING, COMMENT, NUMBER, META }

/** Кусок кода с одной ролью: `[start, end)` в исходной строке. */
data class Span(val start: Int, val end: Int, val token: Token)

/** Описание языка: ключевые слова, типы и то, чем в нём пишут комментарии и строки. */
data class Lang(
    val key: String,
    val label: String,
    val keywords: Set<String>,
    val types: Set<String> = emptySet(),
    val lineComments: List<String> = listOf("//"),
    val blockComment: Pair<String, String>? = "/*" to "*/",
    val quotes: String = "\"'",
    /** Слова со «служебным» префиксом: `@` в Kotlin и C#, `#[` в Rust, `$` в PHP. */
    val metaPrefixes: List<String> = emptyList(),
)

private val KOTLIN = Lang(
    key = "kotlin",
    label = "Kotlin",
    keywords = setOf(
        "as", "break", "class", "continue", "do", "else", "false", "for", "fun", "if", "in",
        "interface", "is", "null", "object", "package", "return", "super", "this", "throw",
        "true", "try", "typealias", "typeof", "val", "var", "when", "while", "by", "catch",
        "constructor", "delegate", "dynamic", "field", "file", "finally", "get", "import",
        "init", "param", "property", "receiver", "set", "setparam", "value", "where", "actual",
        "abstract", "annotation", "companion", "const", "crossinline", "data", "enum", "expect",
        "external", "final", "infix", "inline", "inner", "internal", "lateinit", "noinline",
        "open", "operator", "out", "override", "private", "protected", "public", "reified",
        "sealed", "suspend", "tailrec", "vararg", "it",
    ),
    types = setOf(
        "Int", "Long", "Short", "Byte", "Float", "Double", "Boolean", "Char", "String", "Unit",
        "Any", "Nothing", "List", "MutableList", "Map", "MutableMap", "Set", "MutableSet",
        "Array", "Pair", "Triple", "Sequence", "Result",
    ),
    metaPrefixes = listOf("@"),
)

private val RUST = Lang(
    key = "rust",
    label = "Rust",
    keywords = setOf(
        "as", "async", "await", "break", "const", "continue", "crate", "dyn", "else", "enum",
        "extern", "false", "fn", "for", "if", "impl", "in", "let", "loop", "match", "mod",
        "move", "mut", "pub", "ref", "return", "self", "Self", "static", "struct", "super",
        "trait", "true", "type", "union", "unsafe", "use", "where", "while",
    ),
    types = setOf(
        "i8", "i16", "i32", "i64", "i128", "isize", "u8", "u16", "u32", "u64", "u128", "usize",
        "f32", "f64", "bool", "char", "str", "String", "Vec", "Option", "Result", "Box", "Rc",
        "Arc", "HashMap", "HashSet", "BTreeMap",
    ),
    metaPrefixes = listOf("#!", "#"),
)

private val PYTHON = Lang(
    key = "python",
    label = "Python",
    keywords = setOf(
        "and", "as", "assert", "async", "await", "break", "class", "continue", "def", "del",
        "elif", "else", "except", "finally", "for", "from", "global", "if", "import", "in",
        "is", "lambda", "match", "case", "nonlocal", "not", "or", "pass", "raise", "return",
        "try", "while", "with", "yield", "True", "False", "None", "self",
    ),
    types = setOf(
        "int", "float", "str", "bool", "bytes", "list", "dict", "set", "tuple", "frozenset",
        "complex", "object", "type", "range",
    ),
    lineComments = listOf("#"),
    blockComment = null,
    metaPrefixes = listOf("@"),
)

private val PHP = Lang(
    key = "php",
    label = "PHP",
    keywords = setOf(
        "abstract", "and", "array", "as", "break", "callable", "case", "catch", "class",
        "clone", "const", "continue", "declare", "default", "do", "echo", "else", "elseif",
        "empty", "enddeclare", "endfor", "endforeach", "endif", "endswitch", "endwhile", "enum",
        "extends", "final", "finally", "fn", "for", "foreach", "function", "global", "goto",
        "if", "implements", "include", "include_once", "instanceof", "insteadof", "interface",
        "isset", "list", "match", "namespace", "new", "or", "print", "private", "protected",
        "public", "readonly", "require", "require_once", "return", "static", "switch", "throw",
        "trait", "try", "unset", "use", "var", "while", "xor", "yield", "true", "false", "null",
    ),
    types = setOf("int", "float", "string", "bool", "void", "mixed", "never", "object", "iterable", "self"),
    lineComments = listOf("//", "#"),
    metaPrefixes = listOf("$"),
)

private val JSON_LANG = Lang(
    key = "json",
    label = "JSON",
    keywords = setOf("true", "false", "null"),
    lineComments = emptyList(),
    blockComment = null,
    quotes = "\"",
)

private val CSHARP = Lang(
    key = "csharp",
    label = "C#",
    keywords = setOf(
        "abstract", "as", "base", "break", "case", "catch", "checked", "class", "const",
        "continue", "default", "delegate", "do", "else", "enum", "event", "explicit", "extern",
        "false", "finally", "fixed", "for", "foreach", "goto", "if", "implicit", "in",
        "interface", "internal", "is", "lock", "namespace", "new", "null", "operator", "out",
        "override", "params", "private", "protected", "public", "readonly", "ref", "return",
        "sealed", "sizeof", "stackalloc", "static", "struct", "switch", "this", "throw", "true",
        "try", "typeof", "unchecked", "unsafe", "using", "virtual", "volatile", "while",
        "async", "await", "var", "get", "set", "init", "record", "when", "where", "yield",
    ),
    types = setOf(
        "bool", "byte", "sbyte", "char", "decimal", "double", "float", "int", "uint", "long",
        "ulong", "short", "ushort", "object", "string", "void", "dynamic", "List", "Dictionary",
        "Task", "IEnumerable", "Span", "Nullable",
    ),
    metaPrefixes = listOf("["),
)

/** Все поддерживаемые языки в порядке показа в меню. */
/**
 * Схема и формула — не языки программирования, но в заметке живут тем же блоком кода:
 * человек выбирает их в том же меню, а просмотр разметки рисует по ним картинку.
 */
private val MERMAID = Lang(
    key = "mermaid",
    label = "Mermaid",
    keywords = setOf("graph", "flowchart", "subgraph", "end", "click", "style", "classDef"),
    lineComments = listOf("%%"),
    blockComment = null,
    quotes = "\"",
)

private val MATH = Lang(
    key = "math",
    label = "LaTeX",
    keywords = emptySet(),
    lineComments = listOf("%"),
    blockComment = null,
    quotes = "",
    metaPrefixes = listOf("\\"),
)

val LANGS = listOf(KOTLIN, RUST, PYTHON, PHP, JSON_LANG, CSHARP, MERMAID, MATH)

fun langByKey(key: String): Lang? = LANGS.firstOrNull { it.key == key }

/**
 * Разбирает код на куски. Возвращает только непустые области; всё, что не попало в спаны,
 * рисуется обычным цветом.
 */
fun highlight(code: String, langKey: String): List<Span> {
    val lang = langByKey(langKey) ?: return emptyList()
    val spans = mutableListOf<Span>()
    // Пары скобок — одним проходом на весь код и только если в нём есть подписи в скобках.
    val closes by lazy { closingBrackets(code) }
    var i = 0
    while (i < code.length) {
        val ch = code[i]

        // --- комментарии ---
        val line = lang.lineComments.firstOrNull { code.startsWith(it, i) }
        if (line != null) {
            val end = code.indexOf('\n', i).let { if (it < 0) code.length else it }
            spans += Span(i, end, Token.COMMENT)
            i = end
            continue
        }
        val block = lang.blockComment
        if (block != null && code.startsWith(block.first, i)) {
            val close = code.indexOf(block.second, i + block.first.length)
            val end = if (close < 0) code.length else close + block.second.length
            spans += Span(i, end, Token.COMMENT)
            i = end
            continue
        }

        // --- строки ---
        if (ch in lang.quotes && !(lang === RUST && isLifetime(code, i))) {
            // Тройные кавычки Python и Kotlin закрываются только такими же тройными.
            val triple = code.startsWith("$ch$ch$ch", i)
            val marker = if (triple) "$ch$ch$ch" else ch.toString()
            var j = i + marker.length
            while (j < code.length) {
                if (code[j] == '\\' && j + 1 < code.length) {
                    j += 2
                    continue
                }
                if (code.startsWith(marker, j)) {
                    j += marker.length
                    break
                }
                // Одинарная кавычка не переживает конец строки: чаще это апостроф в тексте,
                // а не незакрытый литерал, и подсвечивать до конца файла было бы хуже.
                if (!triple && code[j] == '\n') break
                j++
            }
            spans += Span(i, minOf(j, code.length), Token.STRING)
            i = maxOf(j, i + 1)
            continue
        }

        // --- служебные подписи: @Composable, #[derive], ${'$'}variable, [Attribute] ---
        val meta = lang.metaPrefixes.firstOrNull { code.startsWith(it, i) }
        if (meta != null) {
            val afterPrefix = i + meta.length
            // Подпись в скобках: `#[derive(Debug)]` в Rust, `[Serializable]` в C#.
            val bracket = when {
                meta == "[" -> i
                afterPrefix < code.length && code[afterPrefix] == '[' -> afterPrefix
                else -> -1
            }
            if (bracket >= 0) {
                // Атрибут C# — только если скобка открывает строку: иначе это индексация массива.
                // Назад смотрим до первого непробельного знака, а не до начала строки: иначе
                // строка из тысяч скобок подсвечивалась бы за квадрат.
                var before = i - 1
                while (before >= 0 && code[before] != '\n' && code[before].isWhitespace()) before--
                val close = if (meta == "[" && before >= 0 && code[before] != '\n') -1 else closes[bracket]
                if (close < 0) {
                    i++
                    continue
                }
                spans += Span(i, close + 1, Token.META)
                i = close + 1
                continue
            }
            var j = afterPrefix
            while (j < code.length && (code[j].isLetterOrDigit() || code[j] == '_')) j++
            if (j > afterPrefix) {
                spans += Span(i, j, Token.META)
                i = j
                continue
            }
            // Знак после «\» в LaTeX — часть команды: `\%` это процент в тексте, а не начало комментария.
            i += if (meta == "\\") 2 else 1
            continue
        }

        // --- числа ---
        if (ch.isDigit()) {
            var j = i
            while (j < code.length && (code[j].isLetterOrDigit() || code[j] == '.' || code[j] == '_')) j++
            spans += Span(i, j, Token.NUMBER)
            i = j
            continue
        }

        // --- слова ---
        if (ch.isLetter() || ch == '_') {
            var j = i
            while (j < code.length && (code[j].isLetterOrDigit() || code[j] == '_')) j++
            val word = code.substring(i, j)
            val token = when {
                word in lang.keywords -> Token.KEYWORD
                word in lang.types -> Token.TYPE
                else -> Token.PLAIN
            }
            if (token != Token.PLAIN) spans += Span(i, j, token)
            i = j
            continue
        }

        i++
    }
    return spans
}

/** Апостроф в [at] открывает время жизни Rust (`'a`), а не символьный литерал (`'a'`). */
private fun isLifetime(code: String, at: Int): Boolean {
    val name = code.getOrNull(at + 1) ?: return false
    return code[at] == '\'' && (name.isLetter() || name == '_') && code.getOrNull(at + 2) != '\''
}

/**
 * Для каждой `[` — индекс закрывающей её `]` с учётом вложенности, -1, если её нет. Одним
 * проходом со стеком: искать закрывающую от каждой скобки заново — квадрат на длинном ряду `#[`.
 */
private fun closingBrackets(code: String): IntArray {
    val close = IntArray(code.length) { -1 }
    val open = ArrayDeque<Int>()
    for (j in code.indices) {
        when (code[j]) {
            '[' -> open.addLast(j)
            ']' -> open.removeLastOrNull()?.let { close[it] = j }
            // Подпись всегда однострочная: перевод строки означает, что скобку не закрыли.
            '\n' -> open.clear()
        }
    }
    return close
}
