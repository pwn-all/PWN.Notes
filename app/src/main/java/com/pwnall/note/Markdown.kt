package com.pwnall.note

import java.util.Locale

/**
 * Заметка в Markdown. Чистая логика без Android — её проверяют юнит-тесты.
 *
 * Формат выбран так, чтобы файл читался и нашим ввозом, и Obsidian, и любым текстовым
 * редактором: заголовок первой строкой, ссылки между заметками в виде `[[Заголовок]]`,
 * таблицы обычным конвейером с разделителем, код в ограде с языком.
 */

/** Имя файла для заметки: без запрещённых знаков и не длиннее разумного. [untitled] — для заметки без заголовка. */
fun markdownFileName(note: Note, taken: Set<String>, untitled: String): String {
    val base = note.title
        // \p{Cs} — половина эмодзи без пары: с ней имя не приняла бы запись zip, и не вышла бы вся выгрузка.
        .replace(Regex("""[\\/:*?"<>|\r\n\t\p{Cs}]"""), " ")
        .replace(Regex("\\s+"), " ")
        .trim()
        .cut(80)
        .ifBlank { untitled }
    var name = "$base.md"
    var n = 2
    // Заголовки повторяются чаще, чем кажется: без счётчика файлы затирали бы друг друга.
    while (name in taken) {
        name = "$base ($n).md"
        n++
    }
    return name
}

/** Открывающий `<span`, у нашего — и с его стилем, или закрывающий. */
private val SPAN_TAG = Regex("""<span(?: style="([^"]*)">)?|</span>""", RegexOption.IGNORE_CASE)

/**
 * Зачёркивание и выделение [android.text.Html] пишет как `<span style=…>`, а цвет букв поверх
 * выделения — отдельным вложенным span. Здесь они становятся обычными тегами. Пары ищет стопка открытых, одним
 * проходом: проход на каждый уровень вложенности шёл бы на тысячах уровней квадратом.
 */
private fun spansToTags(html: String): String {
    val out = mutableListOf<String>()
    val open = ArrayDeque<Pair<Int, String?>>()
    var at = 0
    html.eachMatch(SPAN_TAG) { tag ->
        out += html.substring(at, tag.range.first)
        out += tag.value
        at = tag.range.last + 1
        if (tag.value[1] != '/') {
            // Чужой `<span class=…>` пару занимает, но остаётся как есть.
            open.addLast(out.lastIndex to tag.groupValues[1].lowercase().takeIf { tag.value.endsWith('>') })
            return@eachMatch
        }
        val (from, style) = open.removeLastOrNull() ?: return@eachMatch
        val name = when {
            style == null -> return@eachMatch
            "background-color" in style -> "mark"
            "line-through" in style -> "s"
            // Часть прошивок пишет моноширинный шрифт стилем, а не тегом `tt`.
            "monospace" in style -> "tt"
            // Цвет букв — наш же служебный span поверх выделения: в Markdown его нет.
            else -> null
        }
        out[from] = name?.let { "<$it>" }.orEmpty()
        out[out.lastIndex] = name?.let { "</$it>" }.orEmpty()
    }
    return if (at == 0) html else out.joinToString("") + html.substring(at)
}

/**
 * Ссылка `<a href="адрес" …>` — адрес в первой группе — и её конец. Пары ищет [tagPairs]:
 * регулярка на всю ссылку (`…([\s\S]*?)</a>`) на тысячах незакрытых `<a>` шла бы квадратом.
 */
private val LINK_OPEN = tagRegex("""<a\s+href="([^"]*)"[^>]*>""")

/** Адреса ссылок куска, по порядку. */
internal fun linkAddresses(html: String): List<String> = buildList { html.eachMatch(LINK_OPEN) { add(it.groupValues[1]) } }
private val LINK_CLOSE = tagRegex("</a>")

private val CODE_OPEN = Regex("<tt>")
private val CODE_CLOSE = Regex("</tt>")

/** Наша пометка в HTML. У жирного, курсива и зачёркивания имён по нескольку — второе имя сводится к первому. */
private val MARK_TAG = tagRegex("""<(/?)(b|strong|i|em|s|strike|del|mark|sup|sub|u|tt)>""")
private val TAG_ALIAS = mapOf("strong" to "b", "em" to "i", "strike" to "s", "del" to "s")

/**
 * Пробелы, попавшие под пометку с краю: `<b>слово </b>`. Метка Markdown обязана прилегать к тексту. Подряд
 * пометок не больше, чем их видов: одинаковые друг в друга не вложены.
 */
private val SPACE_AFTER_OPEN = Regex("""((?:<(?:b|i|s|mark|sup|sub)>){1,6})(\s+)""")
private val SPACE_BEFORE_CLOSE = Regex("""(?<!\s)(\s+)((?:</(?:b|i|s|mark|sup|sub)>){1,6})""")

/** Пустая пометка и стык двух одинаковых: `<b></b>` дал бы `****`, а `<b>а</b><b>б</b>` — `**а****б**`. */
private val TAG_SEAM = Regex("""<(b|i|s|mark|sup|sub|u|tt)></\1>|</(b|i|s|mark|sup|sub|u|tt)><\2>""")

/** Пометки, чью метку разбор узнаёт не в любом окружении. */
private val FRAGILE_TAG = Regex("</?(?:i|sup|sub)>")

/** Верхний и нижний индекс с пробелом внутри: у его метки пробелов не бывает, и каждое слово едет в своей паре. */
private val SPACED_INDEX = Regex("""<(sup|sub)>([^<\s]*\s[^<]*)</\1>""")

/** Тег целиком или текст между тегами. */
private val HTML_PIECE = Regex("""<[^<>]*>|[^<]+""")

/**
 * Знаки текста, которые разбор строки принял бы за разметку. Скобка адреса и `!` перед ссылкой — ещё и на
 * краю куска: вторая половина метки может стоять за тегом.
 */
private val MARK_SIGN = tagRegex("""[\\`*_~^=]|(?<=])\(|^\(|!$|<(?=/?u>|https?:|mailto:)""")

/** Инлайновая разметка блока: наш HTML обратно в звёздочки Markdown. */
internal fun inlineToMarkdown(html: String): String {
    val tags = tidyTags(html)
    val plain = tagsToMarkdown(tags)
    // Знаки, набранные человеком, снимаются чертой, только если разбор и правда принял бы их за разметку:
    // с чертой перед каждым «*» и «_» текст в чужом редакторе было бы не прочесть.
    val text = html.htmlToPlainText()
    if (inlineToHtml(plain).htmlToPlainText() == text) return plain
    fun escaped(tags: String) =
        tagsToMarkdown(tags) { part -> escapeHtmlText(part.decodeEntities().replaceEach(MARK_SIGN) { "\\" + it.value }) }
    // Курсив посреди слова или вплотную к жирному разбор не узнаёт, и его звёздочки остались бы в тексте буквами;
    // у индексов то же с пометкой внутри. Текст дороже оформления — такая строка едет без них, а то и вовсе без пометок.
    val attempts = sequenceOf(tags, tags.replace(FRAGILE_TAG, ""), tags.replace(MARK_TAG, "")).map(::escaped)
    return attempts.firstOrNull { inlineToHtml(it).htmlToPlainText() == text } ?: attempts.last()
}

/**
 * Пометки строки в виде, который Markdown способен записать: каждая открыта и закрыта ровно один раз,
 * не пуста и прилегает к тексту. Иначе её звёздочки при обратном разборе остались бы в тексте буквами.
 */
private fun tidyTags(html: String): String {
    val open = sortedMapOf<String, Int>()
    var tags = spansToTags(html).replaceEach(HTML_PIECE) { piece ->
        // Сущности в тексте — к одному виду: пробел и кириллицу Html тоже пишет сущностями.
        if (piece.value[0] != '<') return@replaceEach escapeHtmlText(piece.value.decodeEntities())
        val (slash, tag) = MARK_TAG.matchEntire(piece.value)?.destructured ?: return@replaceEach piece.value
        val name = TAG_ALIAS[tag.lowercase()] ?: tag.lowercase()
        val depth = (open[name] ?: 0) + if (slash.isEmpty()) 1 else -1
        open[name] = depth.coerceAtLeast(0)
        // Вложенная в такую же и закрытая без открытия ничего к тексту не добавляют.
        if (depth == if (slash.isEmpty()) 1 else 0) "<$slash$name>" else ""
    } + open.filterValues { it > 0 }.keys.joinToString("") { "</$it>" }
    while (true) {
        val next = tags.replace(TAG_SEAM, "").replace(SPACE_AFTER_OPEN, "$2$1").replace(SPACE_BEFORE_CLOSE, "$2$1")
        if (next == tags) break
        tags = next
    }
    return tags.replaceEach(SPACED_INDEX) { index ->
        val (name, words) = index.destructured
        "<$name>" + words.replace(Regex("""\s+"""), "</$name>$0<$name>") + "</$name>"
    }
}

/** Текст между тегами — через [write], сами теги — как есть. */
private fun String.eachText(write: (String) -> String): String =
    replaceEach(HTML_PIECE) { if (it.value[0] == '<') it.value else write(it.value) }

/** Ряд обратных кавычек длиннее любого в [code], но не короче [least]: такая ограда внутри кода не закроется. */
private fun fenceFor(code: String, least: Int): String =
    "`".repeat(maxOf(least, 1 + (code.split(Regex("[^`]+")).maxOf { it.length })))

/** Код в кавычках. От кавычки на краю кода ограду отделяет пробел, и свои крайние пробелы — тоже. */
private fun codeSpan(code: String): String {
    val fence = fenceFor(code, 1)
    val edged = code.startsWith(' ') && code.endsWith(' ') && code.isNotBlank()
    val pad = if (edged || code.startsWith('`') || code.endsWith('`')) " " else ""
    return fence + pad + code + pad + fence
}

private fun tagsToMarkdown(tags: String, write: (String) -> String = { it }): String {
    val out = StringBuilder()
    var at = 0
    // Моноширинный кусок — это код в обратных кавычках: ни пометок, ни снятых чертой знаков внутри него нет.
    tags.tagPairs(CODE_OPEN, CODE_CLOSE).forEach { code ->
        out.append(tags.substring(at, code.range.first).eachText(write))
            .append(escapeHtmlText(codeSpan(code.inner.htmlToPlainText())))
        at = code.range.last + 1
    }
    val linked = out.append(tags.substring(at).eachText(write)).toString()
    return linked
        // Ссылка с текстом: адрес живёт в теге, и в разметке его надо вернуть на глаза.
        .replaceTagPairs(LINK_OPEN, LINK_CLOSE) { link ->
            val address = link.name
            val label = link.inner
            // Адрес кончается пробелом: слово вплотную за ссылкой — в китайском так всегда — вошло бы в него.
            fun beyond() = linked.substring(link.range.last + 1, minOf(link.range.last + 201, linked.length)).htmlToPlainText().takeWhile { !it.isWhitespace() }
            when {
                // Текст совпал с адресом сайта — скобки только мешают: адрес и так кликается. Почта и телефон — нет.
                label.isBlank() || label == address && linkAt(address + beyond(), 0)?.text == address -> address
                // Скобки в тексте и в адресе закрыли бы ссылку раньше времени.
                else -> "[${label.replace(Regex("""[\[\]]"""), """\\$0""")}](" +
                    address.replace(Regex("""[\\()\[\]]"""), """\\$0""").replace(Regex("""\s"""), "%20") + ")"
            }
        }
        // Верхний и нижний индекс: `x^2^` и `H~2~O` — та же расширенная разметка.
        .replace(Regex("</?sup>"), "^")
        .replace(Regex("</?sub>"), "~")
        .replace(Regex("</?b>"), "**")
        .replace(Regex("</?i>"), "*")
        .replace(Regex("</?s>"), "~~")
        .replace(Regex("</?mark>"), "==")
        // Своей записи у подчёркивания в Markdown нет — пишется тегом. Сущностью он переживает снятие
        // тегов и раскрывается вместе с остальным текстом; знаки-заполнители спутались бы с набранными.
        .replace(Regex("<(/?)u>"), "&lt;$1u&gt;")
        .htmlToPlainText()
}

/**
 * Строка блока [type] с меткой [prefix]. Текст, который разбор сам принял бы за метку — «- не список»,
 * «1. не нумерация», `---`, — получает обратную черту перед первым знаком: иначе строка вернулась бы
 * другим блоком или пропала.
 */
private fun markdownLine(type: BlockType, prefix: String, html: String): String {
    val text = inlineToMarkdown(html)
    // Определение ссылки само по себе — просто строка, но рядом со ссылкой на ту же метку оно пропало бы.
    if (markdownToBlocks(prefix + text).singleOrNull()?.type == type && linkDefinition(prefix + text) == null) return prefix + text
    return prefix + text.replaceFirst(Regex("""^(\s*\d*)(?=[-+*_#>|`~\[=.)])"""), """$1\\""")
}

/**
 * Расшифровка или имя файла одной строкой: разбор узнаёт расшифровку абзацем сразу за ссылкой на запись, а второй абзац
 * остался бы в тексте.
 */
private fun oneLine(text: String): String = text.trim().replace(Regex("\\s+"), " ")

/**
 * Строка вложения. В тексте ссылки — имя файла, каким его видит человек, а нет его — под которым он лежит. Скобка или
 * черта в нём закрыли бы ссылку раньше времени; обратно блок находится по пути ([BLOCK_LINK]), и потеря знака не мешает.
 */
private fun fileLink(block: Block): String {
    val name = listOf(block.html, block.file).map { oneLine(it.replace(Regex("""[\[\]\\]"""), "")) }.firstOrNull { it.isNotBlank() }.orEmpty()
    return "[" + inlineToMarkdown(escapeHtmlText(name)) + "](" + mediaPath(block.file) + ")"
}

/** Блоки, что стоят в Markdown строка к строке. */
private val LINE_TYPES = setOf(BlockType.BULLET, BlockType.NUMBER, BlockType.CHECK, BlockType.QUOTE)

/**
 * Тело заметки в Markdown. Заголовок сюда не входит — его добавляет вызывающий,
 * потому что в файле он идёт первой строкой, а в тексте для «Поделиться» — нет.
 */
fun blocksToMarkdown(blocks: List<Block>): String {
    val out = StringBuilder()
    var number = 0
    var last: BlockType? = null
    blocks.forEach { block ->
        if (block.type != BlockType.NUMBER) number = 0
        // Строка сразу под пунктом или цитатой — их продолжение: абзац ушёл бы в них.
        if (last in LINE_TYPES && block.type !in LINE_TYPES) out.append('\n')
        last = block.type
        when (block.type) {
            // Уровень заголовка едет вместе с блоком; 0 — набранный кнопкой, у него всегда `##`.
            BlockType.HEAD -> out.append("#".repeat(if (block.level in 1..6) block.level else 2))
                .append(' ').append(inlineToMarkdown(block.html)).append("\n\n")
            BlockType.BULLET -> out.append(markdownLine(block.type, "- ", block.html)).append('\n')
            BlockType.NUMBER -> {
                number++
                out.append(number).append(". ").append(inlineToMarkdown(block.html)).append('\n')
            }
            BlockType.CHECK ->
                out.append(if (block.done) "- [x] " else "- [ ] ")
                    .append(inlineToMarkdown(block.html)).append('\n')
            BlockType.QUOTE -> out.append("> ").append(inlineToMarkdown(block.html)).append('\n')
            BlockType.CODE -> {
                val code = block.html.htmlToPlainText()
                val fence = fenceFor(code, 3)
                out.append(fence).append(block.lang).append('\n').append(code).append('\n').append(fence).append("\n\n")
            }
            BlockType.TABLE -> {
                block.rows.forEachIndexed { index, row ->
                    out.append(row.joinToString(" | ", "| ", " |", transform = ::cellToMarkdown)).append('\n')
                    // Разделитель после первой строки: без него это не таблица, а текст.
                    if (index == 0) out.append(row.joinToString(" | ", "| ", " |") { "---" }).append('\n')
                }
                out.append('\n')
            }
            BlockType.IMAGE -> out.append("![](").append(mediaPath(block.file)).append(")\n\n")
            BlockType.AUDIO -> {
                out.append(fileLink(block)).append("\n\n")
                if (block.transcript.isNotBlank()) {
                    out.append(markdownLine(BlockType.TEXT, "", escapeHtmlText(oneLine(block.transcript)))).append("\n\n")
                }
            }
            BlockType.FILE -> out.append(fileLink(block)).append("\n\n")
            BlockType.LOCATION ->
                out.append("[").append("%.5f, %.5f".format(Locale.US, block.latitude, block.longitude))
                    .append("](geo:").append(geoKey(block)).append(")\n\n")
            BlockType.TEXT ->
                if (block.html.isBlank()) out.append('\n')
                else out.append(markdownLine(block.type, "", block.html)).append("\n\n")
        }
    }
    return out.toString().trimEnd('\n') + "\n"
}

/**
 * Заметка построчно — так, как её видит человек. По этим строкам сравниваются версии
 * в истории: разметка там только мешала бы, а тип строки различать надо.
 */
fun blockLines(blocks: List<Block>): List<String> {
    var number = 0
    return blocks.flatMap { block ->
        if (block.type != BlockType.NUMBER) number = 0
        when (block.type) {
            BlockType.HEAD -> listOf("# " + block.html.htmlToPlainText())
            BlockType.BULLET -> listOf("• " + block.html.htmlToPlainText())
            BlockType.NUMBER -> {
                number++
                listOf("$number. " + block.html.htmlToPlainText())
            }
            BlockType.CHECK -> listOf((if (block.done) "☑ " else "☐ ") + block.html.htmlToPlainText())
            BlockType.QUOTE -> listOf("> " + block.html.htmlToPlainText())
            BlockType.CODE -> block.html.htmlToPlainText().split('\n')
            BlockType.TABLE -> block.rows.map { it.joinToString(" | ") }
            BlockType.IMAGE, BlockType.AUDIO, BlockType.FILE -> listOf("[${block.file}]")
            BlockType.LOCATION -> listOf("%.5f, %.5f".format(Locale.US, block.latitude, block.longitude))
            BlockType.TEXT -> listOf(block.html.htmlToPlainText())
        }
    }
}

/** Полный файл заметки: заголовок, затем тело. Ссылки на вложения — на их имена снаружи ([outsideName]). */
fun noteToMarkdown(note: Note, blocks: List<Block>): String {
    val body = blocksToMarkdown(blocks.map { it.copy(file = outsideName(it.file)) })
    // Заголовок — такой же текст: без снятых чертой знаков «2 * 3» вернулось бы из файла курсивом.
    return htmlAsText(if (note.title.isBlank()) body else "# ${inlineToMarkdown(escapeHtmlText(note.title))}\n\n$body")
}

/** Текст без тегов. Адрес ссылки — рядом с её текстом: в чистом тексте он иначе пропал бы совсем. */
internal fun linksToPlain(html: String): String = html
    .replaceTagPairs(LINK_OPEN, LINK_CLOSE) { link ->
        val address = link.name
        val label = link.inner
        when {
            label.isBlank() || label == address -> address
            // Почта и телефон, подписанные самими собой.
            address == "mailto:$label" || address == "tel:$label" -> label
            else -> "$label ($address)"
        }
    }
    .htmlToPlainText()

/** Строка блока чистым текстом: теги сняты, ссылка показана адресом, `[[…]]` — заголовком. */
private fun inlineToPlain(html: String): String = linksToPlain(html).replace(WIKI_LINK, "$1")

/**
 * Текст заметки для передачи в другое приложение — чистый, без разметки.
 *
 * За «Поделиться» человек ждёт то, что прочтут в чужом мессенджере, а не исходник Markdown:
 * звёздочки и решётки там показывают ровно себя. Кому нужна разметка — у того рядом
 * «Выгрузить заметку». Вложений здесь нет вовсе: путь `media/...` за пределами нашего
 * хранилища ничего не значит.
 */
fun noteToShareText(note: Note, blocks: List<Block>): String {
    val out = StringBuilder()
    if (note.title.isNotBlank()) out.append(note.title).append("\n\n")
    var number = 0
    blocks.forEach { block ->
        if (block.type != BlockType.NUMBER) number = 0
        when (block.type) {
            BlockType.BULLET -> out.append("• ").append(inlineToPlain(block.html)).append('\n')
            BlockType.NUMBER -> {
                number++
                out.append(number).append(". ").append(inlineToPlain(block.html)).append('\n')
            }
            BlockType.CHECK -> out.append(if (block.done) "☑ " else "☐ ")
                .append(inlineToPlain(block.html)).append('\n')
            BlockType.CODE -> out.append(block.html.htmlToPlainText()).append("\n\n")
            BlockType.TABLE -> {
                // Столбцы разделяет табуляция: она и переживает вставку куда угодно, и не
                // притворяется таблицей там, где её нарисовать нечем.
                block.rows.forEach { row -> out.append(row.joinToString("\t")).append('\n') }
                out.append('\n')
            }
            BlockType.HEAD, BlockType.QUOTE, BlockType.TEXT -> {
                val line = inlineToPlain(block.html)
                if (line.isBlank()) out.append('\n') else out.append(line).append("\n\n")
            }
            // Вложения наружу не уходят: за пределами приложения от них остаётся одно имя файла.
            BlockType.IMAGE, BlockType.AUDIO, BlockType.FILE, BlockType.LOCATION -> Unit
        }
    }
    return out.toString().trim()
}

/** Правка в поле разметки: новый текст и куда после неё встаёт выделение. */
data class MdEdit(val text: String, val start: Int, val end: Int)

/**
 * Обёртка выделенного куска метками: `**` у жирного, `*` у курсива, `~~`, `==`, `^`, `~`.
 * Метки в начале и в конце бывают разными — подчёркивание в Markdown пишется тегом `<u>`.
 * Второе нажатие снимает уже поставленную: кнопка тулбара обязана отменять сама себя. Метка из одного
 * знака — своя, только если этих знаков рядом нечётное число: `**` — это жирный, а не курсив дважды.
 * Ничего не выделено — метки ставятся пустой парой, курсор встаёт между ними.
 */
fun mdWrap(text: String, from: Int, to: Int, open: String, close: String = open): MdEdit {
    val start = from.coerceIn(0, text.length)
    val end = to.coerceIn(start, text.length)
    val before = text.substring(0, start)
    val after = text.substring(end)
    val own = open.length != 1 ||
        before.takeLastWhile { it == open[0] }.length % 2 == 1 && after.takeWhile { it == open[0] }.length % 2 == 1
    if (own && before.endsWith(open) && after.startsWith(close)) {
        return MdEdit(
            before.dropLast(open.length) + text.substring(start, end) + after.substring(close.length),
            start - open.length,
            end - open.length,
        )
    }
    return MdEdit(
        before + open + text.substring(start, end) + close + after,
        start + open.length,
        end + open.length,
    )
}

/**
 * Одна ступень отступа строки. Неразрывные пробелы, а не обычные: обычные схлопнутся при
 * разборе HTML, и отступ, набранный в разметке, потерялся бы на первом переключении режима.
 */
const val MD_INDENT = "\u00A0\u00A0\u00A0\u00A0\u00A0"

/** Сдвиг строки на ступень вправо или влево — то же, что кнопка отступа в тексте. */
fun mdIndent(text: String, cursor: Int, deeper: Boolean): MdEdit {
    val at = cursor.coerceIn(0, text.length)
    val from = text.lastIndexOf('\n', at - 1) + 1
    if (deeper) {
        val moved = at + MD_INDENT.length
        return MdEdit(text.replaceRange(from, from, MD_INDENT), moved, moved)
    }
    // Обычный пробел тоже считается: отступ мог приехать из чужого файла, а не отсюда.
    var width = 0
    while (width < MD_INDENT.length && from + width < text.length &&
        (text[from + width] == MD_INDENT[0] || text[from + width] == ' ')
    ) width++
    if (width == 0) return MdEdit(text, at, at)
    val moved = (at - width).coerceAtLeast(from)
    return MdEdit(text.removeRange(from, from + width), moved, moved)
}

/**
 * Кусок, которому нужны свои строки, — вложение или таблица — туда, где курсор. Посреди блока кода он стал бы кодом, а
 * вложение пропало бы из заметки: ложится за ограду, у незакрытой — перед ней. Посреди таблицы — за таблицу: она
 * разорвалась бы надвое. У заголовка с чертой снизу — за черту. А новая таблица отделяется от соседней пустой строкой,
 * иначе они срослись бы.
 */
fun mdInsert(text: String, cursor: Int, piece: String): MdEdit {
    val at = pastUnderline(text, outsideBlock(text, cursor.coerceIn(0, text.length)))
    val before = text.substring(0, at)
    val after = text.substring(at)
    fun gap(beside: String) = if (isTableRow(beside) && isTableRow(piece.lineSequence().first())) "\n" else ""
    val head = (if (before.isEmpty() || before.endsWith("\n")) "" else "\n") + gap(before.removeSuffix("\n").substringAfterLast('\n'))
    val tail = (if (after.isEmpty() || after.startsWith("\n")) "" else "\n") + gap(after.removePrefix("\n").substringBefore('\n'))
    val moved = at + head.length + piece.length
    return MdEdit(before + head + piece + tail + after, moved, moved)
}

/** Место [at], а между строкой и чертой, которая делает её заголовком, — за чертой: иначе заголовок стал бы абзацем. */
private fun pastUnderline(text: String, at: Int): Int {
    fun head(from: Int, to: Int) = markdownToBlocks(text.substring(from, to)).singleOrNull()?.type == BlockType.HEAD
    fun underlined(start: Int): Int? {
        val end = text.indexOf('\n', start).takeIf { it >= 0 } ?: return null
        val next = text.indexOf('\n', end + 1).let { if (it < 0) text.length else it }
        return next.takeIf { SETEXT.matches(text.substring(end + 1, next)) && head(start, next) && !head(start, end) }
    }
    val start = text.lastIndexOf('\n', at - 1) + 1
    return (if (at > start) underlined(start) else null)
        ?: (if (start > 0) underlined(text.lastIndexOf('\n', start - 2) + 1) else null)
        ?: at
}

private fun outsideBlock(text: String, cursor: Int): Int {
    var fence = ""
    var opened = 0
    var from = 0
    // Прошлая строка — таблица; курсор в ней или в строках выше.
    var table = false
    var inTable = false
    text.split('\n').forEach { line ->
        val end = from + line.length
        if (fence.isEmpty()) {
            val row = isTableRow(line)
            if (inTable && !row) return from - 1
            if (cursor <= from && !(table && row)) return cursor
            if (row && cursor <= end) inTable = true
            table = row
            fence = fenceOf(line)
            opened = from
        } else if (closesFence(line, fence)) {
            if (cursor <= end) return end
            fence = ""
        }
        from = end + 1
    }
    return if (inTable) text.length else if (fence.isEmpty()) cursor else opened
}

/** Пустая таблица разметкой: шапка, разделитель и строка данных. */
fun markdownTable(): String = "|  |  |\n| --- | --- |\n|  |  |"

/** Метка в начале строки, которую надо снять, прежде чем ставить свою. */
private val LINE_MARK = Regex("""^(#{1,6} |- \[[ xX]] |[-*+] |\d+[.)] |> )""")

/**
 * Метка целой строки: заголовок, список, галочка, цитата. Строка знает только одну такую
 * метку, поэтому чужая снимается, а своя же — переключается обратно в обычный текст.
 */
fun mdLinePrefix(text: String, cursor: Int, prefix: String): MdEdit {
    val at = cursor.coerceIn(0, text.length)
    val from = text.lastIndexOf('\n', at - 1) + 1
    val end = text.indexOf('\n', from).let { if (it < 0) text.length else it }
    val line = text.substring(from, end)
    val indent = line.takeWhile { it == ' ' || it == '\t' || it == MD_INDENT[0] }
    val body = line.substring(indent.length)
    val had = LINE_MARK.find(body)?.value.orEmpty()
    val next = if (had == prefix) "" else prefix
    val updated = indent + next + body.substring(had.length)
    val moved = (at + updated.length - line.length).coerceIn(from, from + updated.length)
    return MdEdit(text.replaceRange(from, end, updated), moved, moved)
}

/**
 * Ссылка на вложение ([mediaPath]) — `![](media/имя)` у фото, `[имя](media/имя)` у записи или файла — или на точку:
 * `[широта, долгота](geo:широта,долгота)`. Код строки берётся целиком: ссылка в нём — буквы.
 */
private val BLOCK_LINK = Regex("""<tt>[^<]*</tt>|!?\[([^\[\]]*)]\(((?:media/|geo:)[^()\s\[]+)\)""")

/** Адрес точки в ссылке. Всегда через точку: с запятой по языку устройства `geo:` не прочтёт никто. */
internal fun geoKey(block: Block) = "%.5f,%.5f".format(Locale.US, block.latitude, block.longitude)

/**
 * Markdown обратно в блоки — для правки заметки текстом прямо в редакторе.
 *
 * Вложение в Markdown это ссылка `media/<файл>`, и восстановить из неё длительность записи,
 * волну громкости, расшифровку или высоту над уровнем моря нельзя. Поэтому такие ссылки не
 * разбираются заново, а сопоставляются с блоками, которые были в заметке до правки: блок
 * остаётся тем же самым объектом. Убрали ссылку — уйдёт и вложение, это уже осознанный шаг. А набранное в одной
 * строке с ней — подпись, надиктованное следом — ложится своим блоком рядом.
 * В [previous] поэтому входят и вложения, убранные раньше в этой же правке: строку вырезают и вставляют
 * в другое место, а между этими двумя шагами её в заметке нет.
 *
 * shortcut: выравнивание строки Markdown не описывает, и через этот круг оно теряется.
 * Понадобится — придётся хранить его как HTML-атрибут, а это уже другой формат файла.
 */
fun markdownToNoteBlocks(text: String, previous: List<Block>): List<Block> {
    val byAddress = previous.filter { it.file.isNotBlank() }.associateBy { mediaPath(it.file) } +
        previous.filter { it.type == BlockType.LOCATION }.associateBy { "geo:" + geoKey(it) }
    // Типы столбцов, сортировку и фильтр разметка не пишет: таблицу узнаём по строке заголовка, как вложение по имени.
    // Разбор обрезает пробелы в ячейках — сравниваем обрезанные. Сменили заголовок — таблица снова простая, ячейки целы.
    // Заголовок бывает и общим: сперва своё получают неизменённые, где бы ни стояли, — новая таблица выше прежней иначе
    // забрала бы её типы, — потом остальные по порядку. Простые в очереди тоже.
    fun Block.cells() = rows.map { row -> row.map(String::trim) }
    val parsed = markdownToBlocks(text)
    val tables = previous.filter { it.type == BlockType.TABLE }.map { it.cells() to it.table }
        .groupBy { it.first.firstOrNull() }.mapValues { it.value.toMutableList() }
    val metas = HashMap<String, TableMeta?>()
    val written = parsed.filter { it.type == BlockType.TABLE }.map { it.id to it.cells() }
    for (same in listOf(true, false)) written.forEach { (id, cells) ->
        val alike = tables[cells.firstOrNull()].takeIf { id !in metas } ?: return@forEach
        val at = alike.indexOfFirst { !same || it.first == cells }
        if (at >= 0) metas[id] = alike.removeAt(at).second
    }
    val out = mutableListOf<Block>()
    val used = HashSet<String>()
    // Расшифровка записи идёт в тексте за ссылкой на неё — вторым блоком она не нужна. Не обязательно следом: между
    // ними вставляют подпись или снимок.
    val spoken = mutableListOf<String>()
    parsed.forEach { block ->
        if (block.type == BlockType.TEXT && spoken.remove(block.html.htmlToPlainText().trim())) return@forEach
        linksApart(metas[block.id]?.let { block.copy(table = it) } ?: block, BLOCK_LINK) { byAddress[it.groupValues[2]] }.forEach {
            // Ссылку на вложение вставили дважды: у второго блока своё имя, иначе вместе с одним удалились бы оба.
            out += if (used.add(it.id)) it else it.copy(id = Block().id)
            // Только у записи: её расшифровка пишется в разметку. Текст снимка там не пишется, и абзац, совпавший с ним, —
            // настоящий абзац заметки.
            if (it.type == BlockType.AUDIO && it.transcript.isNotBlank()) spoken += oneLine(it.transcript)
        }
    }
    return out
}

/**
 * Что потеряется, если прогнать заметку через разметку. Markdown не описывает выравнивание
 * строки, и обратно оно уже не восстановится, — поэтому о нём предупреждают до переключения.
 */
fun markdownLosesAlign(blocks: List<Block>): Boolean =
    blocks.any { it.isText && it.align != Align.START }

/** Цвет в том виде, в каком его пишет [android.text.Html]: фон выделения или буквы — отдельным `span` каждый. */
private val SPAN_COLOUR = Regex("""<span style="(background-)?color:\s*#([0-9a-f]{6})""", RegexOption.IGNORE_CASE)

/** То же о своём цвете букв и выделения: в разметке есть только обычное выделение, со своим цветом букв ([highlightHtml]). */
fun markdownLosesColour(blocks: List<Block>): Boolean = blocks.any { block ->
    var own = false
    if (block.isText) block.html.eachMatch(SPAN_COLOUR) { span ->
        own = own || span.groupValues[2].toInt(16) != if (span.groupValues[1].isEmpty()) HIGHLIGHT_FG else HIGHLIGHT_BG
    }
    own
}

/** Язык блока кода, которым помечены выключная формула и схема: `$$…$$` и ```mermaid. */
const val MATH_LANG = "math"
const val MERMAID_LANG = "mermaid"

/** Сноска внизу заметки: её метка `[^метка]`, номер по порядку и текст. */
data class Footnote(val mark: String, val number: Int, val text: String)

/**
 * Тело заметки, готовое к показу: многострочные `$$…$$` собраны в блок формулы, определения
 * сносок вынуты из текста вниз, а их метки пронумерованы по порядку первой ссылки.
 */
data class PreviewBody(
    val blocks: List<Block>,
    val footnotes: List<Footnote> = emptyList(),
    val numbers: Map<String, Int> = emptyMap(),
)

/** Определение сноски: строка вида `[^метка]: текст`. */
private val FOOTNOTE_DEF = Regex("""^\[\^([^\[\]\s]+)]:\s*(.*)$""")

/** Выключная формула, целиком уместившаяся в одну строку. */
private val DISPLAY_LINE = Regex("""^\$\$(.+)\$\$$""")

fun preparePreview(blocks: List<Block>): PreviewBody {
    val body = mutableListOf<Block>()
    val definitions = mutableMapOf<String, String>()
    var i = 0
    while (i < blocks.size) {
        val block = blocks[i]
        val plain = if (block.isText) block.html.htmlToPlainText().trim() else ""
        val definition = if (block.isText) FOOTNOTE_DEF.find(plain) else null
        val display = if (block.isText) DISPLAY_LINE.find(plain) else null
        when {
            definition != null -> definitions[definition.groupValues[1]] = definition.groupValues[2]
            display != null -> body += mathBlock(display.groupValues[1])
            // Открылась выключная формула на несколько строк: собираем до закрывающих `$$`.
            // Не нашлось — это просто текст: формула забрала бы с собой всё до конца заметки.
            plain == "$$" -> {
                val close = (i + 1..<blocks.size).firstOrNull { at ->
                    !blocks[at].isText || blocks[at].html.htmlToPlainText().trim() == "$$"
                }
                if (close != null && blocks[close].isText) {
                    body += mathBlock(blocks.subList(i + 1, close).joinToString("\n") { it.html.htmlToPlainText() })
                    i = close
                } else {
                    body += block
                }
            }
            else -> body += block
        }
        i++
    }

    // Номер даётся по первой ссылке в тексте, а не по порядку определений внизу.
    val numbers = linkedMapOf<String, Int>()
    body.forEach { block ->
        inlineMarks(block.html.htmlToPlainText())
            .filter { it.kind == InlineKind.FOOTNOTE }
            .forEach { mark -> numbers.getOrPut(mark.text) { numbers.size + 1 } }
    }
    definitions.keys.forEach { mark -> numbers.getOrPut(mark) { numbers.size + 1 } }
    val footnotes = numbers.entries
        .filter { it.key in definitions }
        .map { (mark, number) -> Footnote(mark, number, definitions.getValue(mark)) }
        .sortedBy { it.number }
    return PreviewBody(body, footnotes, numbers)
}

private fun mathBlock(tex: String) =
    Block(type = BlockType.CODE, lang = MATH_LANG, html = escapeHtmlText(tex.trim()))
