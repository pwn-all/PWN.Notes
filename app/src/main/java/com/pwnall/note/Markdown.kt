package com.pwnall.note

/**
 * Заметка в Markdown. Чистая логика без Android — её проверяют юнит-тесты.
 *
 * Формат выбран так, чтобы файл читался и нашим ввозом, и Obsidian, и любым текстовым
 * редактором: заголовок первой строкой, ссылки между заметками в виде `[[Заголовок]]`,
 * таблицы обычным конвейером с разделителем, код в ограде с языком.
 */

/** Имя файла для заметки: без запрещённых знаков и не длиннее разумного. */
fun markdownFileName(note: Note, taken: Set<String>): String {
    val base = note.title.ifBlank { "Без заголовка" }
        .replace(Regex("""[\\/:*?"<>|\r\n\t]"""), " ")
        .replace(Regex("\\s+"), " ")
        .trim()
        .take(80)
        .ifBlank { "Заметка" }
    var name = "$base.md"
    var n = 2
    // Заголовки повторяются чаще, чем кажется: без счётчика файлы затирали бы друг друга.
    while (name in taken) {
        name = "$base ($n).md"
        n++
    }
    return name
}

/**
 * Самый внутренний `<span style=…>` — тот, внутри которого другого span уже нет.
 * Так вложенные пометки разбираются изнутри наружу и не путают свои границы.
 */
private val INNER_SPAN = Regex(
    """<span style="([^"]*)">((?:(?!<span)[\s\S])*?)</span>""",
    RegexOption.IGNORE_CASE,
)

/**
 * Зачёркивание и выделение [android.text.Html] пишет как `<span style=…>`, а цвет букв поверх
 * выделения — отдельным вложенным span. Разбираем изнутри наружу: иначе у пары «выделено и
 * зачёркнуто» перепутались бы концы меток.
 */
private fun spansToMarkdown(html: String): String {
    var out = html
    while (true) {
        val next = INNER_SPAN.replace(out) { match ->
            val style = match.groupValues[1].lowercase()
            val inner = match.groupValues[2]
            when {
                "background-color" in style -> "==$inner=="
                "line-through" in style -> "~~$inner~~"
                // Часть прошивок пишет моноширинный шрифт стилем, а не тегом `tt`.
                "monospace" in style -> "`$inner`"
                // Цвет букв — наш же служебный span поверх выделения: в Markdown его нет.
                else -> inner
            }
        }
        if (next == out) return out
        out = next
    }
}

/**
 * Ссылка `<a href="адрес" …>` — адрес в первой группе — и её конец. Пары ищет [tagPairs]:
 * регулярка на всю ссылку (`…([\s\S]*?)</a>`) на тысячах незакрытых `<a>` шла бы квадратом.
 */
private val LINK_OPEN = tagRegex("""<a\s+href="([^"]*)"[^>]*>""")
private val LINK_CLOSE = tagRegex("</a>")

/** Инлайновая разметка блока: наш HTML обратно в звёздочки Markdown. */
internal fun inlineToMarkdown(html: String): String = spansToMarkdown(html)
    // Ссылка с текстом: адрес живёт в теге, и в разметке его надо вернуть на глаза.
    .replaceTagPairs(LINK_OPEN, LINK_CLOSE) { link ->
        val address = link.open.groupValues[1]
        val label = link.inner
        // Текст совпал с адресом — скобки только мешают: адрес и так кликается.
        if (label.isBlank() || label == address) address else "[$label]($address)"
    }
    // Верхний и нижний индекс: `x^2^` и `H~2~O` — та же расширенная разметка.
    .replaceTagPairs(tagRegex("<sup>"), tagRegex("</sup>")) { "^${it.inner}^" }
    .replaceTagPairs(tagRegex("<sub>"), tagRegex("</sub>")) { "~${it.inner}~" }
    .replace(Regex("</?(?:b|strong)>", RegexOption.IGNORE_CASE), "**")
    .replace(Regex("</?(?:i|em)>", RegexOption.IGNORE_CASE), "*")
    .replace(Regex("</?(?:s|strike|del)>", RegexOption.IGNORE_CASE), "~~")
    // Моноширинный кусок — это код в обратных кавычках; `Html` пишет его тегом `tt`.
    .replaceTagPairs(tagRegex("<tt>"), tagRegex("</tt>")) { "`${it.inner}`" }
    // Своей записи у подчёркивания в Markdown нет — пишется тегом. Сущностью он переживает снятие
    // тегов и раскрывается вместе с остальным текстом; знаки-заполнители спутались бы с набранными.
    .replace(Regex("<(/?)u>", RegexOption.IGNORE_CASE), "&lt;$1u&gt;")
    .htmlToPlainText()

/**
 * Тело заметки в Markdown. Заголовок сюда не входит — его добавляет вызывающий,
 * потому что в файле он идёт первой строкой, а в тексте для «Поделиться» — нет.
 */
fun blocksToMarkdown(blocks: List<Block>): String {
    val out = StringBuilder()
    var number = 0
    blocks.forEach { block ->
        if (block.type != BlockType.NUMBER) number = 0
        when (block.type) {
            // Уровень заголовка едет вместе с блоком; 0 — набранный кнопкой, у него всегда `##`.
            BlockType.HEAD -> out.append("#".repeat(if (block.level in 1..6) block.level else 2))
                .append(' ').append(inlineToMarkdown(block.html)).append("\n\n")
            BlockType.BULLET -> out.append("- ").append(inlineToMarkdown(block.html)).append('\n')
            BlockType.NUMBER -> {
                number++
                out.append(number).append(". ").append(inlineToMarkdown(block.html)).append('\n')
            }
            BlockType.CHECK ->
                out.append(if (block.done) "- [x] " else "- [ ] ")
                    .append(inlineToMarkdown(block.html)).append('\n')
            BlockType.QUOTE -> out.append("> ").append(inlineToMarkdown(block.html)).append('\n')
            BlockType.CODE -> {
                out.append("```").append(block.lang).append('\n')
                out.append(block.html.htmlToPlainText()).append("\n```\n\n")
            }
            BlockType.TABLE -> {
                block.rows.forEachIndexed { index, row ->
                    out.append(row.joinToString(" | ", "| ", " |")).append('\n')
                    // Разделитель после первой строки: без него это не таблица, а текст.
                    if (index == 0) out.append(row.joinToString(" | ", "| ", " |") { "---" }).append('\n')
                }
                out.append('\n')
            }
            BlockType.IMAGE -> out.append("![](media/").append(block.file).append(")\n\n")
            BlockType.AUDIO -> {
                out.append("[").append(block.file).append("](media/").append(block.file).append(")\n\n")
                if (block.transcript.isNotBlank()) out.append(block.transcript.trim()).append("\n\n")
            }
            BlockType.FILE ->
                out.append("[").append(block.file).append("](media/").append(block.file).append(")\n\n")
            BlockType.LOCATION ->
                out.append("[").append("%.5f, %.5f".format(block.latitude, block.longitude))
                    .append("](geo:").append("%.5f,%.5f".format(block.latitude, block.longitude))
                    .append(")\n\n")
            BlockType.TEXT ->
                if (block.html.isBlank()) out.append('\n') else out.append(inlineToMarkdown(block.html)).append("\n\n")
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
            BlockType.LOCATION -> listOf("%.5f, %.5f".format(block.latitude, block.longitude))
            BlockType.TEXT -> listOf(block.html.htmlToPlainText())
        }
    }
}

/** Полный файл заметки: заголовок, затем тело. */
fun noteToMarkdown(note: Note, blocks: List<Block>): String {
    val head = note.title.ifBlank { "" }
    val body = blocksToMarkdown(blocks)
    return if (head.isBlank()) body else "# $head\n\n$body"
}

/** Строка блока чистым текстом: теги сняты, ссылка показана адресом, `[[…]]` — заголовком. */
private fun inlineToPlain(html: String): String = html
    // Адрес ссылки рядом с её текстом: в чистом тексте он иначе пропал бы совсем.
    .replaceTagPairs(LINK_OPEN, LINK_CLOSE) { link ->
        val address = link.open.groupValues[1]
        val label = link.inner
        if (label.isBlank() || label == address) address else "$label ($address)"
    }
    .htmlToPlainText()
    .replace(WIKI_LINK, "$1")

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
 * Второе нажатие снимает уже поставленную: кнопка тулбара обязана отменять сама себя.
 * Ничего не выделено — метки ставятся пустой парой, курсор встаёт между ними.
 */
fun mdWrap(text: String, from: Int, to: Int, open: String, close: String = open): MdEdit {
    val start = from.coerceIn(0, text.length)
    val end = to.coerceIn(start, text.length)
    val before = text.substring(0, start)
    val after = text.substring(end)
    if (before.endsWith(open) && after.startsWith(close)) {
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

/** Ссылка на вложение: `![](media/имя)` у фото и `[имя](media/имя)` у записи или файла. */
private val MEDIA_LINK = Regex("""^!?\[[^\]]*]\(media/([^)]+)\)$""")

/** Ссылка на точку: `[широта, долгота](geo:широта,долгота)`. */
private val GEO_LINK = Regex("""\(geo:([^)]+)\)$""")

/**
 * Markdown обратно в блоки — для правки заметки текстом прямо в редакторе.
 *
 * Вложение в Markdown это строчка `media/<файл>`, и восстановить из неё длительность записи,
 * волну громкости, расшифровку или высоту над уровнем моря нельзя. Поэтому такие строки не
 * разбираются заново, а сопоставляются с блоками, которые были в заметке до правки: блок
 * остаётся тем же самым объектом. Убрали строку — уйдёт и вложение, это уже осознанный шаг.
 *
 * shortcut: выравнивание строки Markdown не описывает, и через этот круг оно теряется.
 * Понадобится — придётся хранить его как HTML-атрибут, а это уже другой формат файла.
 */
fun markdownToNoteBlocks(text: String, previous: List<Block>): List<Block> {
    val byFile = previous.filter { it.file.isNotBlank() }.associateBy { it.file }
    val byPlace = previous.filter { it.type == BlockType.LOCATION }
        .associateBy { "%.5f,%.5f".format(it.latitude, it.longitude) }
    // Типы столбцов, сортировку и фильтр разметка не пишет: таблицу узнаём по строке заголовка, как вложение по имени.
    // Разбор обрезает пробелы в ячейках — сравниваем обрезанные. Сменили заголовок — таблица снова простая, ячейки целы.
    val tables = previous.filter { it.type == BlockType.TABLE && it.table != null }
        .groupBy { it.rows.firstOrNull()?.map(String::trim) }
        .mapValues { ArrayDeque(it.value) }
    val out = mutableListOf<Block>()
    // Расшифровка записи идёт в файле следом за ссылкой на неё — вторым блоком она не нужна.
    var transcript = ""
    markdownToBlocks(text).forEach { block ->
        val plain = block.html.htmlToPlainText().trim()
        if (transcript.isNotBlank() && plain == transcript) {
            transcript = ""
            return@forEach
        }
        val restored = MEDIA_LINK.find(plain)?.let { byFile[it.groupValues[1]] }
            ?: GEO_LINK.find(plain)?.let { byPlace[it.groupValues[1]] }
            ?: block.takeIf { it.type == BlockType.TABLE }
                ?.let { table ->
                    tables[table.rows.firstOrNull()?.map(String::trim)]?.removeFirstOrNull()?.let { table.copy(table = it.table) }
                }
        out += restored ?: block
        // Только у записи: её расшифровка пишется в разметку следом. Текст снимка там не пишется, и абзац, совпавший с
        // ним, — настоящий абзац заметки.
        transcript = restored?.takeIf { it.type == BlockType.AUDIO }?.transcript?.trim().orEmpty()
    }
    return out
}

/**
 * Что потеряется, если прогнать заметку через разметку. Markdown не описывает выравнивание
 * строки, и обратно оно уже не восстановится, — поэтому о нём предупреждают до переключения.
 *
 * shortcut: одно значение вместо списка потерь. Появится вторая такая пропажа — здесь и
 * начинать список.
 */
fun markdownLosesAlign(blocks: List<Block>): Boolean =
    blocks.any { it.isText && it.align != Align.START }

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
private val FOOTNOTE_DEF = Regex("""^\[\^([^\]\s]+)]:\s*(.*)$""")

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
            plain == "$$" -> {
                val tex = mutableListOf<String>()
                i++
                while (i < blocks.size && blocks[i].html.htmlToPlainText().trim() != "$$") {
                    tex += blocks[i].html.htmlToPlainText()
                    i++
                }
                body += mathBlock(tex.joinToString("\n"))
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
