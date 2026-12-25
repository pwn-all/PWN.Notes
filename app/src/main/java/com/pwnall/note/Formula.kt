package com.pwnall.note

/**
 * Формулы TeX без TeX.
 *
 * KaTeX — это мегабайт скриптов, шрифтов и WebView под каждую формулу. Для приложения в три
 * мегабайта без разрешения `INTERNET` это не вариант, поэтому здесь свой разбор: команды TeX
 * превращаются в готовые знаки Unicode, а `^` и `_` — в надстрочный и подстрочный уровень,
 * который Compose умеет рисовать сам ([androidx.compose.ui.text.style.BaselineShift]).
 *
 * shortcut: это подстановка, а не вёрстка. Дроби идут в строку через косую черту, матрицы,
 * интегралы с пределами по краям знака и растянутые скобки — за пределом. Понадобится
 * настоящая вёрстка — начинать надо с разбора в дерево и раскладки боксов, как в самом TeX,
 * а не с расширения этой таблицы.
 */

/** Уровень строки: обычный, надстрочный, подстрочный. */
enum class MathLevel { BASE, SUP, SUB }

/** Кусок формулы: текст и его уровень. */
data class MathPart(val text: String, val level: MathLevel = MathLevel.BASE)

/** Что нашли внутри строки текста: формулу или ссылку на сноску. */
enum class InlineKind { MATH, DISPLAY_MATH, FOOTNOTE }

/** Разметка внутри строки: `[start, end)` в тексте и то, что внутри. */
data class InlineMark(val start: Int, val end: Int, val kind: InlineKind, val text: String)

/** Знаки TeX, у которых есть готовый Unicode. Всё, чего здесь нет, остаётся как написано. */
private val SYMBOLS = mapOf(
    // греческие
    "alpha" to "α", "beta" to "β", "gamma" to "γ", "delta" to "δ", "epsilon" to "ε",
    "varepsilon" to "ε", "zeta" to "ζ", "eta" to "η", "theta" to "θ", "vartheta" to "ϑ",
    "iota" to "ι", "kappa" to "κ", "lambda" to "λ", "mu" to "μ", "nu" to "ν", "xi" to "ξ",
    "pi" to "π", "rho" to "ρ", "sigma" to "σ", "tau" to "τ", "upsilon" to "υ", "phi" to "φ",
    "varphi" to "φ", "chi" to "χ", "psi" to "ψ", "omega" to "ω",
    "Gamma" to "Γ", "Delta" to "Δ", "Theta" to "Θ", "Lambda" to "Λ", "Xi" to "Ξ", "Pi" to "Π",
    "Sigma" to "Σ", "Upsilon" to "Υ", "Phi" to "Φ", "Psi" to "Ψ", "Omega" to "Ω",
    // действия и отношения
    "times" to "×", "div" to "÷", "pm" to "±", "mp" to "∓", "cdot" to "·", "ast" to "∗",
    "star" to "⋆", "circ" to "∘", "bullet" to "•", "le" to "≤", "leq" to "≤", "ge" to "≥",
    "geq" to "≥", "ne" to "≠", "neq" to "≠", "approx" to "≈", "equiv" to "≡", "sim" to "∼",
    "simeq" to "≃", "cong" to "≅", "propto" to "∝", "ll" to "≪", "gg" to "≫",
    // множества и логика
    "in" to "∈", "notin" to "∉", "ni" to "∋", "subset" to "⊂", "subseteq" to "⊆",
    "supset" to "⊃", "supseteq" to "⊇", "cup" to "∪", "cap" to "∩", "setminus" to "∖",
    "emptyset" to "∅", "varnothing" to "∅", "forall" to "∀", "exists" to "∃", "nexists" to "∄",
    "neg" to "¬", "lnot" to "¬", "land" to "∧", "lor" to "∨", "oplus" to "⊕", "otimes" to "⊗",
    "models" to "⊨", "vdash" to "⊢", "top" to "⊤", "bot" to "⊥",
    // большие знаки
    "sum" to "∑", "prod" to "∏", "coprod" to "∐", "int" to "∫", "iint" to "∬", "oint" to "∮",
    "infty" to "∞", "partial" to "∂", "nabla" to "∇", "hbar" to "ℏ", "ell" to "ℓ",
    "Re" to "ℜ", "Im" to "ℑ", "aleph" to "ℵ", "surd" to "√",
    // стрелки
    "to" to "→", "gets" to "←", "rightarrow" to "→", "leftarrow" to "←",
    "leftrightarrow" to "↔", "Rightarrow" to "⇒", "Leftarrow" to "⇐", "Leftrightarrow" to "⇔",
    "mapsto" to "↦", "uparrow" to "↑", "downarrow" to "↓", "implies" to "⇒", "iff" to "⇔",
    // прочее
    "perp" to "⊥", "parallel" to "∥", "angle" to "∠", "degree" to "°", "prime" to "′",
    "therefore" to "∴", "because" to "∵", "ldots" to "…", "dots" to "…", "cdots" to "⋯",
    "vdots" to "⋮", "ddots" to "⋱", "lfloor" to "⌊", "rfloor" to "⌋", "lceil" to "⌈",
    "rceil" to "⌉", "langle" to "⟨", "rangle" to "⟩", "checkmark" to "✓",
)

/** Имена функций: пишутся как есть, без обратной косой черты. */
private val FUNCTIONS = setOf(
    "sin", "cos", "tan", "cot", "sec", "csc", "sinh", "cosh", "tanh", "log", "ln", "lg", "exp",
    "lim", "limsup", "liminf", "max", "min", "sup", "inf", "det", "dim", "deg", "gcd", "arg",
    "arcsin", "arccos", "arctan", "mod", "bmod",
)

/** Команды, у которых содержимое просто печатается как текст. */
private val LITERAL = setOf("text", "mathrm", "mathbf", "mathit", "mathsf", "operatorname", "textrm")

/**
 * Глубже этого вложенные `{…}`, дроби и корни не разбираются, а идут текстом как написаны.
 * В настоящей формуле столько уровней не бывает, а разбор рекурсивен: присланная формула из
 * тысяч `\frac{` переполнила бы стек прямо при показе заметки.
 */
private const val MAX_DEPTH = 32

/** Дальше этого скобку, закрывающую степень корня, не ищем: от каждой незакрытой `\sqrt[` до конца формулы — квадрат. */
private const val ROOT_DEGREE = 200

/** Формула в куски с уровнями. Соседние куски одного уровня склеиваются. */
fun formulaParts(tex: String): List<MathPart> = formulaParts(tex, 0)

private fun formulaParts(tex: String, depth: Int): List<MathPart> {
    val raw = mutableListOf<MathPart>()
    parseInto(tex, MathLevel.BASE, raw, depth)
    // Кусок копится в одном буфере: склейка строк на каждом знаке — квадрат, и формула
    // в сотни тысяч знаков подвешивала бы показ заметки.
    val out = mutableListOf<MathPart>()
    val text = StringBuilder()
    raw.forEachIndexed { index, part ->
        text.append(part.text)
        if (raw.getOrNull(index + 1)?.level != part.level) {
            out += MathPart(text.toString(), part.level)
            text.clear()
        }
    }
    return out.filter { it.text.isNotEmpty() }
}

/** Формула одной строкой — для поиска, «Поделиться» и любого места без разметки. */
fun formulaText(tex: String): String = formulaParts(tex).joinToString("") { it.text }

private fun parseInto(src: String, level: MathLevel, out: MutableList<MathPart>, depth: Int) {
    if (depth > MAX_DEPTH) {
        out += MathPart(src, level)
        return
    }
    var i = 0
    while (i < src.length) {
        when (val c = src[i]) {
            '\\' -> i = command(src, i, level, out, depth)
            '^' -> {
                val (body, next) = group(src, i + 1)
                parseInto(body, MathLevel.SUP, out, depth + 1)
                i = next
            }
            '_' -> {
                val (body, next) = group(src, i + 1)
                parseInto(body, MathLevel.SUB, out, depth + 1)
                i = next
            }
            // Скобки группировки и разделитель ячеек в исходнике есть, а на экране им места нет.
            '{', '}', '&' -> i++
            else -> {
                out += MathPart(c.toString(), level)
                i++
            }
        }
    }
}

/**
 * Аргумент после `^`, `_` или команды: `{…}` целиком, одна команда `\alpha` или один знак.
 * Возвращает содержимое и место, с которого читать дальше.
 */
private fun group(src: String, at: Int): Pair<String, Int> {
    if (at >= src.length) return "" to at
    if (src[at] == '{') {
        var depth = 0
        var i = at
        while (i < src.length) {
            if (src[i] == '{') depth++
            if (src[i] == '}') {
                depth--
                if (depth == 0) return src.substring(at + 1, i) to i + 1
            }
            i++
        }
        // Скобка не закрыта — берём остаток строки, ругаться в заметке некому.
        return src.substring(at + 1) to src.length
    }
    if (src[at] == '\\') {
        var i = at + 1
        while (i < src.length && src[i].isLetter()) i++
        // Одинокая «\» в конце строки — берём только её, за конец не читаем.
        if (i == at + 1 && i < src.length) i++
        return src.substring(at, i) to i
    }
    return src[at].toString() to at + 1
}

/** Одна команда TeX. Возвращает место, с которого читать дальше. */
private fun command(src: String, at: Int, level: MathLevel, out: MutableList<MathPart>, depth: Int): Int {
    var i = at + 1
    while (i < src.length && src[i].isLetter()) i++
    if (i == at + 1) {
        // Односимвольные команды: пробелы, перевод строки и экранированные знаки.
        val sign = if (i < src.length) src[i] else ' '
        val text = when (sign) {
            '\\' -> "\n"
            ',', ';', ':', '!', ' ' -> " "
            else -> sign.toString()
        }
        out += MathPart(text, level)
        return i + 1
    }
    val name = src.substring(at + 1, i)
    return when {
        name == "frac" || name == "dfrac" || name == "tfrac" -> {
            val (top, afterTop) = group(src, i)
            val (bottom, afterBottom) = group(src, afterTop)
            parenthesised(top, level, out, depth)
            out += MathPart("/", level)
            parenthesised(bottom, level, out, depth)
            afterBottom
        }
        name == "sqrt" -> {
            // Степень корня показать нечем: `\sqrt[3]{x}` рисуется как ∛ только для куба.
            var next = i
            var sign = "√"
            if (next < src.length && src[next] == '[') {
                val inside = src.substring(next + 1, minOf(src.length, next + 1 + ROOT_DEGREE))
                val close = inside.indexOf(']')
                if (close >= 0) {
                    if (inside.take(close).trim() == "3") sign = "∛"
                    next += close + 2
                }
            }
            val (body, after) = group(src, next)
            out += MathPart(sign, level)
            parenthesised(body, level, out, depth)
            after
        }
        name in LITERAL -> {
            val (body, after) = group(src, i)
            out += MathPart(body, level)
            after
        }
        // Размер скобок нам не важен: сам знак скобки идёт следом обычным символом.
        name == "left" || name == "right" || name == "big" || name == "Big" ||
            name == "bigl" || name == "bigr" -> {
            if (i < src.length && src[i] == '.') i + 1 else i
        }
        name == "quad" || name == "qquad" -> {
            out += MathPart("  ", level)
            i
        }
        SYMBOLS.containsKey(name) -> {
            out += MathPart(SYMBOLS.getValue(name), level)
            i
        }
        name in FUNCTIONS -> {
            out += MathPart(name, level)
            i
        }
        else -> {
            // Незнакомая команда остаётся как написана: молча съесть её — соврать про формулу.
            out += MathPart("\\$name", level)
            i
        }
    }
}

/** Числитель, знаменатель и подкоренное берутся в скобки, если это не один знак. */
private fun parenthesised(body: String, level: MathLevel, out: MutableList<MathPart>, depth: Int) {
    val parts = formulaParts(body, depth + 1)
    val single = parts.size == 1 && parts[0].text.length == 1
    if (!single) out += MathPart("(", level)
    parts.forEach { out += MathPart(it.text, if (it.level == MathLevel.BASE) level else it.level) }
    if (!single) out += MathPart(")", level)
}

/**
 * Формулы и ссылки на сноски внутри строки. Один проход одним выражением — поэтому куски
 * не накладываются друг на друга и порядок сохраняется.
 *
 * `$$…$$` — выключная формула, `$…$` — строчная, `[^метка]` — ссылка на сноску.
 * Экранированный `\$` формулу не открывает, а «$5 и $10» не превращается в формулу «5 и »:
 * после открывающего знака пробела быть не должно, перед закрывающим — тоже, а за ним не должно
 * идти число. Это то же правило, по которому отличает деньги от математики KaTeX.
 */
private val INLINE = Regex(
    """(?<!\\)\$\$(.+?)\$\$""" +                       // выключная формула
        """|(?<!\\)\$(?!\s)([^$\n]+?)(?<!\s)\$(?!\d)""" +  // строчная формула
        """|\[\^([^\[\]\s]+)]"""                          // ссылка на сноску
)

fun inlineMarks(text: String): List<InlineMark> = buildList {
    text.eachMatch(INLINE) { match ->
        val (display, inline, footnote) = match.destructured
        val (kind, inner) = when {
            display.isNotEmpty() -> InlineKind.DISPLAY_MATH to display
            inline.isNotEmpty() -> InlineKind.MATH to inline
            else -> InlineKind.FOOTNOTE to footnote
        }
        add(InlineMark(match.range.first, match.range.last + 1, kind, inner))
    }
}
