package com.pwnall.note

import androidx.annotation.StringRes
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.ByteArrayInputStream
import java.net.URLDecoder
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.regex.Matcher
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler

/**
 * Разбор чужих форматов. Здесь только чистая логика без Android — её целиком проверяют
 * юнит-тесты; работа с файлами и архивами лежит в [Import].
 *
 * Общее правило: мы честно записываем, чего не смогли перенести. Импорт, который молча
 * теряет напоминания и вложенность списков, хуже импорта, который об этом говорит.
 */

/** Чужая заметка, разобранная до записи в базу. */
data class ImportedNote(
    val title: String,
    val blocks: List<Block>,
    val tag: String = "",
    val createdAt: Long = 0,
    val updatedAt: Long = 0,
    val pinned: Boolean = false,
    val archived: Boolean = false,
    val favorite: Boolean = false,
    /** Лежала в корзине исходного приложения: не ввозится, а называется в отчёте. */
    val trashed: Boolean = false,
    /** Зашифрована исходным приложением: текста её у нас нет — тоже только называется. */
    val encrypted: Boolean = false,
    /** Имя папки в исходном приложении: блокнот Evernote или Joplin, папка архива. */
    val folder: String = "",
    /** Папки над ней, от верхней: блокноты Joplin вложены друг в друга. */
    val parents: List<String> = emptyList(),
    /** Идентификатор в исходном приложении — по нему повторный ввоз не плодит дублей. */
    val sourceId: String = "",
    /** Вложения: имя файла внутри архива или хэш — и байты. */
    val attachments: Map<String, ByteArray> = emptyMap(),
    /** Что не перенеслось. Попадает в ведомость потерь. */
    val lost: List<Loss> = emptyList(),
)

/** Что не перенеслось: строка приложения и имя для неё. Готового текста здесь нет: отчёт говорит на языке человека. */
data class Loss(@StringRes val text: Int, val name: String = "")

/** Строка ведомости: у какой заметки, файла или архива что потерялось. У [note] без заголовка — пусто. */
data class LostItem(val note: String, val what: Loss)

/** Итог ввоза: сколько добавлено, сколько пропущено и что именно потерялось. */
data class ImportReport(
    val added: Int = 0,
    val skipped: Int = 0,
    val failed: Int = 0,
    val attachments: Int = 0,
    val lost: List<LostItem> = emptyList(),
    /** Свойства шапок Markdown, которых у нас нет, — из каждого файла свои. Их и [textless] отчёт называет одной строкой на весь ввоз. */
    val properties: List<String> = emptyList(),
    /** Файлы без текста: пустые или из одних свойств. */
    val textless: List<String> = emptyList(),
) {
    operator fun plus(other: ImportReport) = ImportReport(
        added + other.added,
        skipped + other.skipped,
        failed + other.failed,
        attachments + other.attachments,
        lost + other.lost,
        properties + other.properties,
        textless + other.textless,
    )

    val clean: Boolean get() = skipped == 0 && failed == 0 && lost.isEmpty() && properties.isEmpty()
}

/** Ведомость, в которую дописывают: сложение отчётов копирует списки, и на сотне тысяч заметок это квадрат. */
internal class Tally {
    private var sum = ImportReport()
    private val lost = mutableListOf<LostItem>()
    private val properties = mutableListOf<String>()
    private val textless = mutableListOf<String>()

    operator fun plusAssign(more: ImportReport) {
        sum = ImportReport(sum.added + more.added, sum.skipped + more.skipped, sum.failed + more.failed, sum.attachments + more.attachments)
        lost += more.lost
        properties += more.properties
        textless += more.textless
    }

    fun report() = sum.copy(lost = lost.toList(), properties = properties.toList(), textless = textless.toList())
}

/**
 * Вложение архива по ссылке [ref] из файла [from]: путь считается от самого файла, от корня архива, а не нашлось —
 * берётся одно имя. [stored] — путь в архиве и наше имя.
 */
internal fun attachmentFor(stored: Map<String, String>, from: String, ref: String): String? {
    // Имя файла в чужом архиве бывает в 64 КБ, и собирать путь пришлось бы у каждой ссылки: такого файла не бывает.
    if ("://" in ref || from.length > MAX_PATH) return null
    val path = unquoted(ref)
    val here = ArrayDeque<String>()
    (from.substringBeforeLast('/', "") + "/" + path).split('/').forEach { part ->
        when (part) {
            "", "." -> Unit
            ".." -> here.removeLastOrNull()
            else -> here += part
        }
    }
    return stored[here.joinToString("/")] ?: stored[path.removePrefix("/")] ?: stored[path.substringAfterLast('/')]
}

/** Длиннее пути не бывает и в Linux. */
private const val MAX_PATH = 4_096

/** Имя блокнота или метки длиннее обрезается: оно повторяется у каждой заметки. */
internal const val NAME_MAX = 255

/** Путь из ссылки без процентов: `%20` — пробел, а плюс — это плюс. */
private fun unquoted(ref: String): String =
    runCatching { URLDecoder.decode(ref.replace("+", "%2B"), "UTF-8") }.getOrDefault(ref)

/** Расширения, которые телефон показывает картинкой. */
internal val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "heic", "heif", "bmp", "gif")

/** Вложение по расширению: картинка — картинкой, прочее — файлом под именем [label]. */
internal fun attachmentBlock(file: String, label: String): Block =
    if (file.substringAfterLast('.') in IMAGE_EXTENSIONS) Block(type = BlockType.IMAGE, file = file)
    else Block(type = BlockType.FILE, file = file, html = label.ifBlank { file })

// ---------------------------------------------------------------- HTML → блоки

/** Блочные теги, после которых начинается новая строка заметки; имя — в первой группе. */
private val BLOCK_SPLIT = tagRegex(
    "</?(div|p|br|li|ul|ol|tr|h[1-6]|blockquote|pre|hr|address|article|aside|center|dd|details|dl|dt|figcaption|figure|" +
        "footer|header|main|nav|section|summary)\\b[^>]*>",
)

private val TAG = Regex("<[^>]*>")

/** Ячейка таблицы — и обычной, и таблицы свойств Notion. */
private val CELL_OPEN = tagRegex("<t[dh][^>]*>")
private val CELL_CLOSE = tagRegex("</t[dh]>")

/**
 * Строка до последней «>» включительно. Тег кончается «>», и за ней тегов нет: регулярки тегов
 * ищут только здесь — иначе хвост без «>» они пробегали бы заново от каждой «<», квадратом.
 */
private fun String.tagHead() = substring(0, lastIndexOf('>') + 1)

/** Снимает теги — за один проход, см. [tagHead]. */
private fun stripTags(html: String): String {
    val head = html.tagHead()
    return TAG.replace(head, "") + html.substring(head.length)
}

/** Начало невидимого в странице: примечание, `<head>`, а без его тега — заголовок; стили и скрипты бывают и в тексте. */
private val UNSEEN = tagRegex("<!--|<(head|title|style|script)\\b[^>]*>")

/**
 * Страница без невидимого. Одним проходом: `<script>` в примечании — не скрипт, а `<!--` в скрипте — не примечание.
 * Незакрытое остаётся как было.
 */
private fun seenHtml(html: String): String {
    val out = StringBuilder()
    var at = 0
    val unclosed = HashSet<String>()
    html.tagHead().eachMatch(UNSEEN) { open ->
        if (open.range.first < at) return@eachMatch
        val name = open.groupValues[1].lowercase()
        val close = if (name.isEmpty()) "-->" else "</$name>"
        if (close in unclosed) return@eachMatch
        // Черты начала годятся и для конца: `<!-->` — целое примечание.
        val end = html.indexOf(close, if (name.isEmpty()) open.range.first + 2 else open.range.last + 1, ignoreCase = true)
        if (end < 0) {
            unclosed += close
        } else {
            out.append(html, at, open.range.first)
            at = end + close.length
        }
    }
    return out.append(html, at, html.length).toString()
}

/**
 * Метки-заполнители из области частного использования Unicode. Ими помечаются куски, вынутые
 * из HTML до общей нарезки по блочным тегам. Такие же знаки в самом HTML на входе становятся
 * сущностями и раскрываются уже в готовом тексте: иначе кусок между двумя U+E000 из чужого
 * текста приняли бы за таблицу.
 */
private const val MARK_TABLE = '\uE000'
private const val MARK_CODE = '\uE001'
private const val MARK_NEWLINE = '\uE002'

/** Вынутый кусок — отдельной строкой: рядом с текстом или тегом `<en-note>` он остался бы внутри чужой строки. */
private fun ownBlock(marked: String) = "<div>$marked</div>"

/** Наш inline-набор в чужом HTML; `span` — тоже: Keep, Google Docs и Evernote пишут оформление одним стилем. */
private val KEPT_TAG = tagRegex("<(/?)(a|b|strong|i|em|u|ins|s|strike|del|sub|sup|mark|code|tt|span)\\b[^>]*>")

/** Значение атрибута [name] в его теге: в кавычках любого вида или без них — в одной из трёх групп. */
internal fun attribute(name: String) = tagRegex("""\s$name\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'<>]+))""")

/** Что прочла [attribute]: из трёх групп заполнена одна. */
internal val MatchResult.attributeValue get() = groupValues.drop(1).joinToString("")

private val STYLE = attribute("style")

/**
 * Пометки, которые даёт тег, — по имени и по стилю. Стиль сильнее: вставленное из Google Docs лежит целиком внутри
 * `<b style="font-weight:normal">`. Цвет и шрифт не переносятся: из цветов у нас есть только выделение.
 */
private fun marksOf(name: String, tag: String): Set<String> {
    val marks = mutableSetOf<String>()
    when (name) {
        "b", "strong" -> marks += "b"
        "i", "em" -> marks += "i"
        "u", "ins" -> marks += "u"
        "s", "strike", "del" -> marks += "s"
        "sub", "sup" -> marks += name
        "code", "tt" -> marks += "tt"
        // Цвет букв Notion пишет тем же тегом: `highlight-red` — буквы, `highlight-red_background` — фон.
        "mark" -> if ("highlight-" !in tag || "_background" in tag) marks += "mark"
    }
    STYLE.find(tag)?.attributeValue.orEmpty().lowercase().split(';').forEach { rule ->
        val key = rule.substringBefore(':').trim()
        val value = rule.substringAfter(':', "").trim()
        when {
            key == "font-weight" -> {
                val weight = value.toIntOrNull()
                if (value.startsWith("bold") || weight != null && weight >= 600) marks += "b"
                if (value == "normal" || weight != null && weight < 600) marks -= "b"
            }
            key == "font-style" -> if (value.startsWith("italic")) marks += "i" else if (value == "normal") marks -= "i"
            key.startsWith("text-decoration") -> {
                if ("underline" in value) marks += "u"
                if ("line-through" in value) marks += "s"
            }
            // Подчёркивание в разметке Notion.
            key == "border-bottom" -> if (value.startsWith("0.05em")) marks += "u"
            // Выделение Evernote: старое и новое.
            key == "-evernote-highlight" || key == "--en-highlight" -> marks += "mark"
        }
    }
    return marks
}

/** Порядок, в котором пометки вложены друг в друга, и как каждая открывается и закрывается у нас. */
private val MARK_TAGS = linkedMapOf("mark" to highlightHtml("\n").split('\n').let { it[0] to it[1] }) +
    listOf("b", "i", "u", "s", "sub", "sup", "tt").associateWith { "<$it>" to "</$it>" }

/**
 * Пометки, открытые над текущим местом чужого HTML. Блочный тег их не закрывает — `<b><div>строка</div><div>ещё</div></b>`
 * жирное целиком, — поэтому они общие на всю заметку, а в каждом нашем блоке открываются и закрываются заново.
 */
internal class Marks {
    /** Что принёс каждый открытый тег: закрывающий снимает последний из одноимённых. */
    private val tags = HashMap<String, ArrayDeque<Set<String>>>()
    private val depth = HashMap<String, Int>()

    val now: List<String> get() = MARK_TAGS.keys.filter { (depth[it] ?: 0) > 0 }

    fun open(name: String, tag: String) {
        val marks = marksOf(name, tag)
        tags.getOrPut(name) { ArrayDeque() } += marks
        marks.forEach { depth.merge(it, 1, Int::plus) }
    }

    fun close(name: String) {
        tags[name]?.removeLastOrNull()?.forEach { depth.merge(it, -1, Int::plus) }
    }
}

/** Пробелы вёрстки HTML. */
private val SPACING = Regex("[ \t\r\n]+")

/** Ссылка чужого HTML и её конец. */
private val ANCHOR_OPEN = tagRegex("<a\\s[^>]*>")
private val ANCHOR_CLOSE = tagRegex("</a>")

internal val HREF = attribute("href")

/** Адрес ссылки из её тега, раскрытый; null — его нет (якорь `<a name>`). */
private fun hrefOf(tag: String): String? =
    HREF.find(tag)?.attributeValue?.decodeEntities()?.trim()?.ifEmpty { null }

/** Адрес, который переносится: сеть, почта и телефон. */
private fun carried(address: String) = LINK_SCHEMES.any { address.startsWith(it, ignoreCase = true) }

/**
 * Снимает всё лишнее, оставляя только наш inline-набор. Текст между тегами раскрывается и
 * экранируется заново: `&lt;img&gt;` из чужого файла — это текст, и живым тегом он не станет. Адреса ссылок, которые
 * не переносятся, получает [lost]: `javascript:` и страница чужого приложения здесь никуда не ведут.
 *
 * [marks] — что открыто над этим куском; пометки на выходе вложены правильно и закрыты, как бы ни стояли теги.
 */
internal fun keepInline(html: String, marks: Marks = Marks(), lost: (String) -> Unit = {}): String {
    val out = StringBuilder()
    val written = ArrayDeque<String>()
    fun write(wanted: List<String>) {
        while (!wanted.containsAll(written)) out.append(MARK_TAGS.getValue(written.removeLast()).second)
        wanted.filter { it !in written }.forEach {
            out.append(MARK_TAGS.getValue(it).first)
            written += it
        }
    }
    // Переводы строк и отступы в исходнике — вёрстка: сколько бы их ни было подряд, в том числе по обе стороны тега,
    // это один пробел. `&nbsp;` к ним не относится.
    var spaced = true
    fun add(part: String) {
        val source = stripTags(part).replace(SPACING, " ").let { if (spaced) it.removePrefix(" ") else it }
        if (source.isEmpty()) return
        spaced = source.endsWith(' ')
        val text = escapeHtmlText(source.decodeEntities())
        // Пробел между словами новых пометок не открывает.
        write(if (text.isBlank()) written.filter { it in marks.now } else marks.now)
        out.append(text)
    }
    var at = 0
    // Открытая ссылка: её адрес и место, с которого в [out] идёт её текст.
    var address: String? = null
    var label = 0
    fun closeLink() {
        write(emptyList())
        val target = address ?: return
        address = null
        // Без текста нажать было бы не на что.
        if (stripTags(out.substring(label)).isBlank()) return lost(target)
        out.insert(label, "<a href=\"${escapeHtmlAttribute(target)}\">").append("</a>")
    }
    html.tagHead().eachMatch(KEPT_TAG) { tag ->
        add(html.substring(at, tag.range.first))
        at = tag.range.last + 1
        val name = tag.groupValues[2].lowercase()
        val closing = tag.groupValues[1].isNotEmpty()
        if (name == "a") {
            closeLink()
            val target = if (closing) null else hrefOf(tag.value)
            if (target != null && !carried(target)) lost(target) else address = target
            label = out.length
        } else if (closing) {
            marks.close(name)
        } else if (!tag.value.endsWith("/>")) {
            marks.open(name, tag.value)
        }
    }
    add(html.substring(at))
    closeLink()
    return out.toString().trim()
}

/**
 * Ссылка вокруг нескольких строк (закладка Notion) — ссылкой на каждой из них: нарезка по блочным тегам оставила бы
 * адрес без текста. Вокруг картинки или таблицы текста нет, и адрес встаёт следом сам. Первая строка ссылку получает
 * всегда, повторы — пока их не больше [LINK_REPEATS].
 */
private fun spreadLinks(html: String): String {
    var spare = LINK_REPEATS * html.length
    return html.replaceTagPairs(ANCHOR_OPEN, ANCHOR_CLOSE) { link ->
        val open = link.tag
        val out = StringBuilder()
        var labelled = false
        fun add(part: String) {
            val text = stripTags(part).trim()
            // Вынутая таблица или код — не строка: их метка обязана остаться с краю.
            if (text.isEmpty() || text[0] == MARK_TABLE || text[0] == MARK_CODE || labelled && open.length > spare) {
                out.append(part)
            } else {
                if (labelled) spare -= open.length
                out.append(open).append(part).append("</a>")
                labelled = true
            }
        }
        link.inner.blockChunks().forEach { part ->
            out.append(part.tag)
            add(part.html)
        }
        if (!labelled) {
            val address = hrefOf(open)?.takeIf(::carried).orEmpty()
            out.append(open).append(escapeHtmlText(address)).append("</a>")
        }
        out.toString()
    }
}

/** Кусок HTML между блочными тегами и тег перед ним: [tag] — целиком, [name] — его имя. У первого куска тега нет. */
private class Chunk(val tag: String, val name: String, val html: String)

/**
 * Нарезка по блочным тегам. Режется [tagHead]: хвост без «>» блочных тегов не содержит и едет в последний кусок.
 */
private fun String.blockChunks(): List<Chunk> = buildList {
    var tag = ""
    var name = ""
    var at = 0
    tagHead().eachMatch(BLOCK_SPLIT) { next ->
        add(Chunk(tag, name, substring(at, next.range.first)))
        tag = next.value
        name = next.groupValues[1].lowercase()
        at = next.range.last + 1
    }
    add(Chunk(tag, name, substring(at)))
}

/**
 * Текст блока кода. Строки в нём делят и переводы строк, и `<br>`, и блочные теги — `<div>` на каждую строку. Пробелы и
 * перевод строки между двумя блочными тегами — вёрстка: новую строку там даёт уже сам тег.
 */
private fun codeText(html: String): String {
    val out = StringBuilder()
    // Только что был блочный тег: у следующего текста своя строка.
    var edge = true
    fun newLine() {
        if (edge && out.isNotEmpty() && out.last() != '\n') out.append('\n')
        edge = false
    }
    html.blockChunks().forEach { part ->
        if (part.name == "br") {
            newLine()
            out.append('\n')
        } else if (part.tag.isNotEmpty()) {
            edge = true
        }
        val text = stripTags(part.html)
        val margin = text.takeWhile { it in " \t\r\n" }
        val breaks = margin.count { it == '\n' }
        if (!edge || margin.length < text.length) {
            if (breaks > 0) edge = false
            newLine()
            out.append(text)
        } else if (breaks > 1) {
            newLine()
            out.append("\n".repeat(breaks - 1))
            edge = true
        }
    }
    return out.toString()
}

/**
 * Ячейка таблицы, свойство или заголовок страницы: разметки у них нет, и адрес ссылки встаёт рядом с её текстом, а
 * отметка — знаком.
 */
private fun plainLines(html: String, lost: (String) -> Unit = {}): String =
    spreadLinks(html.replaceEach(TICK_BOX) { if (ticked(it.value)) "☑ " else "☐ " })
        .blockChunks().map { linksToPlain(keepInline(it.html, lost = lost)) }.filter { it.isNotBlank() }.joinToString("\n")

/** Несколько имён для отчёта: сколько их и первые [shown]. */
internal fun List<String>.counted(shown: Int = 3): String = "$size (${take(shown).joinToString(", ")}${if (size > shown) "…" else ""})"

/** Ссылки заметки, которые не перенеслись, — одной строкой отчёта: у страницы Notion их бывают десятки. */
private fun lostLinks(targets: List<String>): List<Loss> = targets.distinct().takeIf { it.isNotEmpty() }
    ?.let { listOf(Loss(R.string.import_lost_links, it.map { target -> target.take(LINK_NAMED) }.counted())) }.orEmpty()

/** Сколько знаков адреса или свойства называет отчёт: `data:` и `javascript:` бывают в мегабайты. */
internal const val LINK_NAMED = 80

/**
 * Элементы [name], чей открывающий тег отобрал [wanted], — на то, что вернёт [write] по тегу и содержимому. Конец — свой,
 * а не первый попавшийся: такие же внутри считаются. Всё за один проход; незакрытый остаётся как был.
 */
private fun String.replaceElements(name: String, wanted: (String) -> Boolean, write: (tag: String, inner: String) -> String): String {
    val out = StringBuilder()
    var at = 0
    var open: String? = null
    var start = 0
    var depth = 0
    tagHead().eachMatch(tagRegex("</?$name\\b[^>]*>")) { match ->
        val tag = match.value
        val closing = tag[1] == '/'
        val wrapped = open
        if (tag.endsWith("/>")) return@eachMatch
        if (wrapped == null) {
            if (!closing && wanted(tag)) {
                open = tag
                start = match.range.first
                depth = 1
            }
            return@eachMatch
        }
        depth += if (closing) -1 else 1
        if (depth > 0) return@eachMatch
        out.append(this, at, start).append(write(wrapped, substring(start + wrapped.length, match.range.first)))
        at = match.range.last + 1
        open = null
    }
    return out.append(this, at, length).toString()
}

/** Регулярка тега без учёта регистра: `<TABLE>` и `<table>` в чужом HTML — одно и то же. */
internal fun tagRegex(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)

/** Нынешнее совпадение [found] — годится, пока поиск не пошёл дальше. */
private class Found(private val found: Matcher) : MatchResult {
    override val value: String get() = found.group()
    override val range: IntRange get() = found.start() until found.end()
    override val groupValues: List<String> get() = List(found.groupCount() + 1) { found.group(it).orEmpty() }
    override val groups: MatchGroupCollection get() = throw UnsupportedOperationException()
    override fun next(): MatchResult? = if (found.find()) this else null
}

/**
 * Жив ли ввоз, чей текст разбирается в этом потоке: остановленный бросает CancellationException посреди заметки, а не
 * после неё — его ждёт замок.
 */
internal val importAlive = ThreadLocal<() -> Unit>()

/**
 * Каждое совпадение [pattern] в строке — одним Matcher. `findAll` и `replace` с вычислением заводят новый на каждое, а в
 * Android он всякий раз копирует весь текст: на мегабайтах с тысячами тегов или сущностей это не секунды, а часы.
 */
internal fun String.eachMatch(pattern: Regex, see: (MatchResult) -> Unit) {
    val found = pattern.toPattern().matcher(this)
    val match = Found(found)
    val alive = importAlive.get()
    while (found.find()) {
        alive?.invoke()
        see(match)
    }
}

/** [String.replace] с вычислением замены — одним Matcher, см. [eachMatch]. */
internal fun String.replaceEach(pattern: Regex, write: (MatchResult) -> String): String {
    val out = StringBuilder()
    var at = 0
    eachMatch(pattern) { match ->
        out.append(this, at, match.range.first).append(write(match))
        at = match.range.last + 1
    }
    return if (at == 0) this else out.append(this, at, length).toString()
}

/** Открывающий тег [tag] и его первая группа [name], текст до первого закрывающего после него — [inner], и где весь кусок — [range]. */
internal class TagPair(val tag: String, val name: String, val inner: String, val range: IntRange)

/**
 * Пары тегов по порядку — замена регулярке `<x[^>]*>(.*?)</x>`. Та на тысячах незакрытых `<x>`
 * искала бы закрывающий заново от каждого — квадрат. Здесь поиск идёт только вперёд: после
 * одного тега закрывающего нет — после следующих его нет тоже. Matcher — по одному, см. [eachMatch].
 */
internal fun String.tagPairs(open: Regex, close: Regex): Sequence<TagPair> {
    val head = tagHead()
    return sequence {
        val opens = open.toPattern().matcher(head)
        val closes = close.toPattern().matcher(head)
        var from = 0
        while (true) {
            do {
                if (!opens.find()) return@sequence
            } while (opens.start() < from)
            do {
                if (!closes.find()) return@sequence
            } while (closes.start() < opens.end())
            from = closes.end()
            val name = if (opens.groupCount() > 0) opens.group(1).orEmpty() else ""
            yield(TagPair(opens.group(), name, head.substring(opens.end(), closes.start()), opens.start() until from))
        }
    }
}

/** [tagPairs] с заменой каждой пары на то, что вернёт [write]; остальное — как было. */
internal fun String.replaceTagPairs(open: Regex, close: Regex, write: (TagPair) -> String): String {
    val out = StringBuilder()
    var at = 0
    tagPairs(open, close).forEach { pair ->
        out.append(this, at, pair.range.first).append(write(pair))
        at = pair.range.last + 1
    }
    return out.append(this, at, length).toString()
}

/** Код символа в текст. Пара суррогатов (эмодзи) приходит двумя сущностями — обе валидны. */
private fun Int?.asCodePoint(): String? =
    this?.takeIf { Character.isValidCodePoint(it) }?.let { String(Character.toChars(it)) }

/** Именованные сущности HTML: сначала Latin-1 целиком — имена идут по порядку от U+00A0, — затем прочие, что встречаются в тексте. */
private val ENTITIES = (
    "nbsp iexcl cent pound curren yen brvbar sect uml copy ordf laquo not shy reg macr deg plusmn sup2 sup3 acute micro para " +
        "middot cedil sup1 ordm raquo frac14 frac12 frac34 iquest Agrave Aacute Acirc Atilde Auml Aring AElig Ccedil Egrave " +
        "Eacute Ecirc Euml Igrave Iacute Icirc Iuml ETH Ntilde Ograve Oacute Ocirc Otilde Ouml times Oslash Ugrave Uacute " +
        "Ucirc Uuml Yacute THORN szlig agrave aacute acirc atilde auml aring aelig ccedil egrave eacute ecirc euml igrave " +
        "iacute icirc iuml eth ntilde ograve oacute ocirc otilde ouml divide oslash ugrave uacute ucirc uuml yacute thorn yuml"
    ).split(' ').withIndex().associate { (at, name) -> name to (0xA0 + at).toChar().toString() } + mapOf(
    "nbsp" to " ", "quot" to "\"", "apos" to "'", "lt" to "<", "gt" to ">", "amp" to "&",
    "ndash" to "–", "mdash" to "—", "lsquo" to "‘", "rsquo" to "’", "sbquo" to "‚", "ldquo" to "“", "rdquo" to "”", "bdquo" to "„",
    "hellip" to "…", "bull" to "•", "euro" to "€", "trade" to "™", "larr" to "←", "rarr" to "→", "minus" to "−",
)

internal val ENTITY = Regex("&(?:#[xX]([0-9a-fA-F]+)|#(\\d+)|([a-zA-Z]+\\d{0,2}));")

/** Сущности HTML — знаками. За один проход: `&amp;lt;` — это написанное человеком `&lt;`, а не `<`. Незнакомая остаётся как была. */
internal fun String.decodeEntities(): String = replaceEach(ENTITY) { entity ->
    val (hex, decimal, name) = entity.destructured
    when {
        name.isNotEmpty() -> ENTITIES[name]
        hex.isNotEmpty() -> hex.toIntOrNull(16).asCodePoint()
        else -> decimal.toIntOrNull().asCodePoint()
    } ?: entity.value
}

/**
 * HTML чужой заметки в наши блоки. Понимает заголовки, цитаты, списки, чек-боксы Evernote и Notion, таблицы, блоки
 * кода, ссылки и картинки; остальную разметку сплющивает в текст.
 *
 * shortcut: это не парсер HTML, а разметка по блочным тегам. Вложенные списки схлопываются
 * в плоские — у нас всё равно нет вложенности, — и отчёт это называет. Если однажды понадобится настоящее дерево,
 * начинать надо с готового парсера, а не с усложнения этих правил.
 *
 * [attachmentName] — наше имя файла по адресу картинки или хэшу Evernote, [label] — как подписать файл, который не
 * картинка.
 */
internal fun htmlToBlocks(
    html: String,
    label: (String) -> String = { "" },
    attachmentName: (String) -> String? = { null },
): Pair<List<Block>, List<Loss>> {
    val lost = mutableListOf<Loss>()
    val links = mutableListOf<String>()
    val placed = HashSet<String>()
    val blocks = mutableListOf<Block>()
    // Ссылка на файл выгрузки становится вложением, как и в Markdown. Notion оборачивает в такую и саму картинку: та
    // уже на месте.
    fun link(target: String) {
        val file = attachmentName(target)
        if (file == null) links += target
        else if (placed.add(file)) blocks += attachmentBlock(file, label(target).ifBlank { unquoted(target).substringAfterLast('/') })
    }
    fun media(ref: String) {
        val file = attachmentName(ref)
        if (file == null) {
            // Картинка прямо в адресе (`data:image/png;base64,…`) имени не имеет: называется её вид.
            val name = if (ref.startsWith("data:")) ref.substringBefore(',') else ref.substringAfterLast('/')
            lost += Loss(R.string.import_lost_attachment, name.take(LINK_NAMED))
        } else {
            placed += file
            blocks += attachmentBlock(file, label(ref))
        }
    }
    // Картинке и файлу в ячейке таблицы места нет: они встают в конец заметки.
    val inCells = mutableListOf<() -> Unit>()
    var rest = seenHtml(html).replaceEach(Regex("[$MARK_TABLE-$MARK_NEWLINE]")) { "&#${it.value[0].code};" }

    // Таблицы вынимаем целиком: внутри них блочная разметка означает совсем другое.
    rest = rest.replaceTagPairs(tagRegex("<table[^>]*>"), tagRegex("</table>")) { m ->
        val rows = m.inner.tagPairs(tagRegex("<tr[^>]*>"), tagRegex("</tr>")).map { row ->
            row.inner.tagPairs(CELL_OPEN, CELL_CLOSE).map { cell ->
                mediaRefs(cell.inner).forEach { inCells += { media(it) } }
                plainLines(cell.inner) { inCells += { link(it) } }
            }.toList()
        }.filter { it.isNotEmpty() }.toList()
        val caption = m.inner.tagPairs(tagRegex("<caption[^>]*>"), tagRegex("</caption>")).joinToString("") { ownBlock(it.inner) }
        // Ячейка — текст, и `<br>` в нём ещё будет: в JSON он едет как \u003c, иначе нарезка по
        // блочным тегам разрезала бы саму таблицу.
        caption + if (rows.isEmpty()) "" else ownBlock("$MARK_TABLE${json.encodeToString(rows).replace("<", "\\u003c")}$MARK_TABLE")
    }

    // Блоки кода — тоже до общей нарезки: переводы строк внутри них значимы. Сущности раскрываются
    // уже после нарезки: `&lt;div&gt;` в коде — текст, а не блочный тег. Первой строкой едет язык.
    rest = rest.replaceTagPairs(tagRegex("<pre[^>]*>"), tagRegex("</pre>")) { m ->
        val lang = CODE_LANG.find(m.tag + m.inner.tagHead())?.groupValues?.get(1).orEmpty()
        ownBlock("$MARK_CODE${"${normaliseLang(lang)}\n${codeText(m.inner)}".replace("\n", MARK_NEWLINE.toString())}$MARK_CODE")
    }

    // Что открыто над текущим куском: списки от внешнего к внутреннему, заголовок, цитата — и пункт, чьей строки ещё не
    // было. Строка у пункта одна, где бы внутри `<li>` она ни лежала; следующие его абзацы — просто текст.
    val lists = ArrayDeque<BlockType>()
    var heading = 0
    var quoted = false
    var item: BlockType? = null
    var done = false
    val marks = Marks()
    fun enter(tag: String, name: String) {
        val closing = tag.startsWith("</")
        when (name) {
            "ul", "ol" -> if (closing) {
                lists.removeLastOrNull()
                item = null
            } else {
                lists += when {
                    // Списки дел: Evernote помечает их стилем, Notion — классом.
                    "--en-todo:true" in tag || "to-do-list" in tag -> BlockType.CHECK
                    name == "ol" -> BlockType.NUMBER
                    else -> BlockType.BULLET
                }
                if (lists.size > 1) lost += Loss(R.string.import_lost_levels)
            }
            "li" -> {
                item = if (closing) null else lists.lastOrNull() ?: BlockType.BULLET
                done = "--en-checked:true" in tag
            }
            "div" -> if ("checkbox-on" in tag) done = true
            "blockquote" -> quoted = !closing
            // Сворачиваемый заголовок Notion от обычной сворачиваемой строки отличает только размер букв.
            "summary" -> heading = if (closing) 0 else TOGGLE_SIZES.indexOfFirst { it in tag } + 1
            else -> if (name.length == 2 && name[0] == 'h' && name[1].isDigit()) heading = if (closing) 0 else name[1].digitToInt()
        }
    }
    fun addLine(chunk: String) {
        val text = keepInline(chunk, marks, ::link)
        if (text.isBlank()) return
        val marker = item
        item = null
        val box = TICK_BOX.find(chunk)?.value
        blocks += when {
            box != null -> Block(type = BlockType.CHECK, html = text, done = ticked(box))
            heading > 0 -> Block(type = BlockType.HEAD, level = heading, html = text)
            marker != null -> Block(type = marker, html = text, done = done && marker == BlockType.CHECK)
            quoted -> Block(type = BlockType.QUOTE, html = text)
            else -> Block(html = text)
        }
    }

    spreadLinks(rest).blockChunks().forEach { part ->
        enter(part.tag, part.name)
        val chunkRaw = part.html
        val chunk = chunkRaw.trim()
        if (chunk.isEmpty()) return@forEach

        if (chunk.length > 1 && chunk.first() == MARK_TABLE && chunk.last() == MARK_TABLE) {
            val rows = runCatching {
                json.decodeFromString<List<List<String>>>(chunk.trim(MARK_TABLE))
            }.getOrNull()
            if (rows != null) blocks += Block(type = BlockType.TABLE, rows = rows)
            return@forEach
        }
        if (chunk.length > 1 && chunk.first() == MARK_CODE && chunk.last() == MARK_CODE) {
            val (lang, code) = chunk.trim(MARK_CODE).split(MARK_NEWLINE, limit = 2)
            blocks += Block(type = BlockType.CODE, lang = lang, html = escapeHtmlText(code.replace(MARK_NEWLINE, '\n').decodeEntities()))
            return@forEach
        }

        mediaRefs(chunkRaw).forEach(::media)
        addLine(chunkRaw)
    }
    inCells.forEach { it() }
    return blocks to lost + lostLinks(links)
}

/** Размеры букв у сворачиваемых заголовков Notion: первого, второго и третьего уровня. */
private val TOGGLE_SIZES = listOf("font-size:1.875em", "font-size:1.5em", "font-size:1.25em")

/** Отметка прямо в тексте: задача Evernote, флажок HTML и флажок в таблице Notion. */
private val TICK_BOX = tagRegex("""<(?:en-todo|input\b(?=[^<>]*type\s*=\s*["']?checkbox)|div class="checkbox)\b[^<>]*>""")

private fun ticked(box: String): Boolean = "checkbox-on" in box || CHECKED.containsMatchIn(box)

private val CHECKED = tagRegex("""\schecked\b(?!\s*=\s*["']?false)""")

/** Язык блока кода в его теге или в `<code>` внутри. */
private val CODE_LANG = tagRegex("""<[^<>]*?(?:[\s"']|class=)language-([^"'\s<>]+)""")

/**
 * Картинка (`src`) или вложение Evernote (`hash`). Атрибут ищется только внутри своего тега — до следующей «<»: иначе от
 * каждого `<img` поиск шёл бы до конца. `?src=` внутри адреса — не атрибут, а `data-src` ленивой картинки — он.
 */
private val MEDIA_TAG = tagRegex(
    """<en-media[^<>]*hash\s*=\s*["']?([0-9a-f]+)|<img[^<>]*[\s"'-]src\s*=\s*(?:"([^"]+)"|'([^']+)'|([^\s"'<>]+))""",
)

private fun mediaRefs(html: String): List<String> = buildList {
    html.eachMatch(MEDIA_TAG) { tag -> add(tag.groupValues[1].ifEmpty { tag.attributeValue.decodeEntities() }) }
}

// ---------------------------------------------------------------- Evernote ENEX

private val ENEX_DATE = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC)

internal fun parseEnexDate(value: String): Long =
    runCatching { Instant.from(ENEX_DATE.parse(value)).toEpochMilli() }.getOrDefault(0L)

/** Зашифрованный кусок заметки: внутри — шифр в base64, а не текст. */
private val CRYPT_OPEN = tagRegex("<en-crypt\\b[^>]*>")
private val CRYPT_CLOSE = tagRegex("</en-crypt>")

/** Язык в стиле блока кода Evernote. */
private val EN_CODE_LANG = tagRegex("--en-(?:codeblock|syntax)Language:([^;\"']+)")

/** Блок кода Evernote — `div` с пометкой в стиле, со строками-`div` внутри — тем же `pre`, что и у всех. */
private fun codeBlocksToPre(enml: String): String =
    enml.replaceElements("div", { "en-codeblock:true" in it }) { tag, inner ->
        "<pre class=\"language-${EN_CODE_LANG.find(tag)?.groupValues?.get(1).orEmpty()}\">$inner</pre>"
    }

/** Сколько знаков после `<!ENTITY` смотрим, чтобы узнать внешнюю сущность. Дальше — считаем своей. */
private const val ENTITY_DECL_WINDOW = 256

/**
 * Внешняя сущность: `<!ENTITY e SYSTEM "…">`. Expat на Android без своего resolveEntity её не читает.
 * Имя с `%` не начинается: иначе `<!ENTITY % SYSTEM "…">` — своя сущность по имени SYSTEM — сошла бы за внешнюю.
 */
private val EXTERNAL_ENTITY = Regex("""^<!ENTITY\s+(?:%\s+)?[^\s%]\S*\s+(?:SYSTEM|PUBLIC)\s""")

/**
 * Объявлена ли в файле сущность со своим текстом (`<!ENTITY a "…">`). Из десятка таких строк
 * «миллиард смешков» раскрывается в гигабайты, а Expat старше 2.4 (Android 8–9 без обновлений)
 * этого не ограничивает. Выгрузки Evernote сущностей не объявляют. Файл бывает в сотни
 * мегабайт, поэтому UTF-8 читается прямо по байтам, без копии в строку.
 */
private fun declaresEntity(xml: ByteArray): Boolean {
    // UTF-16 Expat узнаёт по первым байтам, и мы по ним же.
    val text: CharSequence = when {
        xml.size > 1 && (xml[0] == 0.toByte() || xml[0] == 0xFE.toByte()) -> String(xml, Charsets.UTF_16BE)
        xml.size > 1 && (xml[1] == 0.toByte() || xml[0] == 0xFF.toByte()) -> String(xml, Charsets.UTF_16LE)
        else -> object : CharSequence {
            override val length = xml.size
            override fun get(index: Int) = (xml[index].toInt() and 0xFF).toChar()
            override fun subSequence(startIndex: Int, endIndex: Int) =
                String(xml, startIndex, endIndex - startIndex, Charsets.ISO_8859_1)
        }
    }
    var at = text.indexOf("<!ENTITY")
    while (at >= 0) {
        if (!EXTERNAL_ENTITY.containsMatchIn(text.subSequence(at, minOf(text.length, at + ENTITY_DECL_WINDOW)))) return true
        at = text.indexOf("<!ENTITY", at + 1)
    }
    return false
}

/**
 * Разбор `.enex`. Формат Evernote: XML по DTD `evernote-export4`, тело в ENML, вложения
 * лежат тут же в base64 и склеиваются с телом по MD5 своих байтов.
 *
 * Что теряется и почему — записывается в [ImportedNote.lost]: задачи и напоминания нам некуда положить (у нас одно
 * напоминание на заметку), а вложенность тегов в самом формате отсутствует — Evernote отдаёт их плоским списком.
 * Место съёмки, автор и программа, которой написана заметка, не переносятся намеренно.
 *
 * [broken] зовётся, если файл не разобрался до конца: заметки до обрыва возвращаются, но ввоз
 * такого файла чистым не считается. [alive] зовётся по ходу разбора и бросает CancellationException, если ввоз остановили:
 * его ждёт замок, а блокнот бывает в сотни мегабайт.
 */
fun parseEnex(xml: ByteArray, notebook: String = "", alive: () -> Unit = {}, broken: () -> Unit = {}): List<ImportedNote> {
    if (declaresEntity(xml)) {
        broken()
        return emptyList()
    }
    val notes = mutableListOf<ImportedNote>()
    val handler = object : DefaultHandler() {
        private val text = StringBuilder()
        private var inNote = false

        /** Глубина внутри `<task>` и `<reminder>`: название и даты там свои, а не заметки. */
        private var inTask = 0

        /** Внутри `<note-attributes>`: `<source-url>` есть и у вложения — адрес картинки на странице. */
        private var inAttributes = false
        private var reminder = false
        private var reminded = false
        private var title = ""
        private var content = ""
        private var created = 0L
        private var updated = 0L
        private val tags = mutableListOf<String>()
        private var lost = mutableListOf<Loss>()
        private var resources = mutableMapOf<String, ByteArray>()
        private var resourceData: String? = null
        private var resourceMime = ""
        private var resourceFile = ""

        override fun startElement(uri: String?, local: String?, qName: String, attrs: Attributes?) {
            alive()
            text.setLength(0)
            when (qName.lowercase()) {
                "note" -> {
                    inNote = true
                    inTask = 0
                    inAttributes = false; reminder = false; reminded = false
                    title = ""; content = ""; created = 0; updated = 0
                    tags.clear(); lost = mutableListOf(); resources = mutableMapOf()
                }
                "note-attributes" -> inAttributes = true
                "resource" -> { resourceData = null; resourceMime = ""; resourceFile = "" }
                "task" -> { inTask++; lost += Loss(R.string.import_lost_task) }
                "reminder" -> { inTask++; lost += Loss(R.string.import_lost_reminder) }
            }
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            text.appendRange(ch, start, start + length)
        }

        override fun endElement(uri: String?, local: String?, qName: String) {
            val value = text.toString()
            when (qName.lowercase()) {
                "task", "reminder" -> inTask--
                "note-attributes" -> inAttributes = false
                "source-url" -> if (inAttributes && value.isNotBlank()) lost += Loss(R.string.import_lost_source)
                // Напоминание бывает и без времени: тогда у него есть только место в списке.
                "reminder-time" -> if (value.isNotBlank()) reminder = true
                "reminder-order" -> if ((value.trim().toLongOrNull() ?: 0) != 0L) reminder = true
                "reminder-done-time" -> reminded = value.isNotBlank()
                "title" -> if (inNote && inTask == 0 && title.isEmpty()) title = value.trim()
                "content" -> if (inNote) content = value
                "created" -> if (inTask == 0) created = parseEnexDate(value.trim())
                "updated" -> if (inTask == 0) updated = parseEnexDate(value.trim())
                "tag" -> if (value.isNotBlank()) tags += value.trim()
                "data" -> resourceData = value
                "mime" -> resourceMime = value.trim()
                // У картинки с веб-страницы имя бывает с хвостом адреса: `a.png?width=120`. Сам по себе `?` — часть имени.
                "file-name" -> resourceFile = value.trim().let { if ('=' in it.substringAfter('?', "")) it.substringBefore('?') else it }
                "resource" -> {
                    val raw = resourceData
                    if (raw != null) {
                        val bytes = runCatching {
                            java.util.Base64.getMimeDecoder().decode(raw.trim())
                        }.getOrNull()
                        if (bytes != null) {
                            val hash = md5Hex(bytes)
                            val ext = mediaExtension(
                                resourceFile.substringAfterLast('.', "").ifBlank { resourceMime.substringAfterLast('/', "bin") }
                            )
                            resources[hash] = bytes
                            names[hash] = "$hash.$ext"
                            labels[hash] = resourceFile
                        } else {
                            lost += Loss(R.string.import_lost_attachment, resourceFile.ifBlank { "?" })
                        }
                    }
                    resourceData = null
                }
                "note" -> {
                    inNote = false
                    if (reminder && !reminded) lost += Loss(R.string.import_lost_reminder)
                    val open = content.replaceTagPairs(CRYPT_OPEN, CRYPT_CLOSE) {
                        lost += Loss(R.string.import_lost_encrypted)
                        ""
                    }
                    val (body, mediaLost) = htmlToBlocks(codeBlocksToPre(open), { ref -> labels[ref].orEmpty() }) { ref -> names[ref] }
                    // Вложение, у которого своей строки в тексте нет — картинка в ячейке таблицы, — встаёт в конец.
                    val placed = body.mapTo(HashSet()) { it.file }
                    val blocks = body + names.filterValues { it !in placed }.map { (hash, name) -> attachmentBlock(name, labels[hash].orEmpty()) }
                    notes += ImportedNote(
                        title = title,
                        blocks = blocks,
                        tag = tags.toTagField(),
                        createdAt = created,
                        updatedAt = if (updated > 0) updated else created,
                        folder = notebook,
                        attachments = resources.mapKeys { names.getValue(it.key) },
                        lost = (lost + mediaLost).distinct(),
                    )
                    names.clear()
                    labels.clear()
                }
            }
            text.setLength(0)
        }

        /** Вложения заметки по хэшу: наше имя и то, под которым файл лежал в Evernote. */
        private val names = mutableMapOf<String, String>()
        private val labels = mutableMapOf<String, String>()
    }
    // DOCTYPE разрешён: он есть в каждой выгрузке Evernote. Внешние сущности не загружаются:
    // на JVM их выключают признаки ниже, а Expat на Android без своего resolveEntity их не читает
    // и признака запрета DOCTYPE не знает — отсюда runCatching. Свои сущности отсекает declaresEntity.
    val factory = SAXParserFactory.newInstance().apply {
        runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", false) }
        runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
        runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
    }
    runCatching { factory.newSAXParser().parse(ByteArrayInputStream(xml), handler) }
        .onFailure { if (it is CancellationException) throw it else broken() }
    return notes
}

internal fun md5Hex(bytes: ByteArray): String =
    java.security.MessageDigest.getInstance("MD5").digest(bytes)
        .joinToString("") { "%02x".format(it) }

// ---------------------------------------------------------------- поля JSON

/** Поле словами; нет его, пусто (`null`) или оно не того вида — пустая строка. */
private fun JsonObject.text(key: String): String = (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()

private fun JsonObject.flag(key: String): Boolean = (this[key] as? JsonPrimitive)?.booleanOrNull ?: false

/** Список объектов. Элемент не того вида пропускается: один битый пункт не должен срывать ввоз остального. */
private fun JsonObject.items(key: String): List<JsonObject> = (this[key] as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()

// ---------------------------------------------------------------- Google Keep

/** Текст без тегов, где любой ряд пробелов — один пробел: так сверяются две записи одной строки. */
private fun sameText(html: String) = html.htmlToPlainText().replace(Regex("\\s+"), " ").trim()

/**
 * Текст заметки Keep. Он лежит дважды: чистым — [plain], с пустыми строками, — и в HTML, с оформлением. Строки берутся
 * из первого, а разметка — из той же строки второго; разошлись — верим второму: в нём то же и ещё оформление. У строки
 * без оформления верим первому: пробелы подряд в HTML не различить.
 */
private fun keepLines(plain: String, html: String): List<Block> {
    val lines = plain.split('\n').map { Block(html = escapeHtmlText(it)) }
    if (html.isBlank()) return lines
    val marked = htmlToBlocks(html).first
    val rest = ArrayDeque(marked)
    // Текст строки, до которой дошли, — один раз: на чужой строке в мегабайты сверка с каждой строкой шла бы часами.
    var next = rest.firstOrNull()?.let { sameText(it.html) }
    val both = lines.map { line ->
        if (line.html.isBlank() || next == null || next != sameText(line.html)) return@map line
        rest.removeFirst().let { if (it.type == BlockType.TEXT && '<' !in it.html) line else it }
            .also { next = rest.firstOrNull()?.let { sameText(it.html) } }
    }
    return if (rest.isEmpty()) both else marked
}

/**
 * Разбор одной заметки из Google Takeout. Что теряется, знает сам формат: вложенности
 * у пунктов списка в нём нет вовсе, а от напоминания остаётся только номер задачи Google.
 */
fun parseKeep(text: String, attachmentName: (String) -> String?): ImportedNote? {
    val root = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return null
    // Заметка Keep — это текст, список или хотя бы заголовок; чужой JSON заметкой не считается.
    if (listOf("title", "textContent", "listContent", "attachments").none { it in root }) return null
    fun micros(key: String) = ((root[key] as? JsonPrimitive)?.longOrNull ?: 0L) / 1000

    val lost = mutableListOf<Loss>()
    val blocks = mutableListOf<Block>()
    blocks += keepLines(root.text("textContent"), root.text("textContentHtml")).dropWhile { it.html.isBlank() }
    root.items("listContent").forEach { item ->
        blocks += Block(
            type = BlockType.CHECK,
            html = keepLines(item.text("text"), item.text("textHtml")).joinToString("\n") { it.html },
            done = item.flag("isChecked"),
        )
    }
    if (root["listContent"] != null) lost += Loss(R.string.import_lost_nesting)
    if (root.items("tasks").isNotEmpty()) lost += Loss(R.string.import_lost_reminder)
    // Страница, сохранённая в Keep целиком, в тексте не названа: её адрес лежит только здесь. Прочие — карточки ссылок
    // из текста.
    val written = root.text("textContent")
    // Поиск стоит до произведения длин: на чужом файле он шёл бы часами. Дальше предела ссылка просто встаёт в конец.
    var search = 1_000_000_000L
    root.items("annotations").forEach { page ->
        val url = page.text("url").trim()
        search -= written.length.toLong() * url.length
        if (url.isEmpty() || search >= 0 && url in written) return@forEach
        if (!carried(url)) {
            lost += lostLinks(listOf(url))
            return@forEach
        }
        val title = page.text("title").trim()
        val about = page.text("description").trim().takeIf { it.isNotEmpty() && it != title }?.let { " — $it" }.orEmpty()
        val label = escapeHtmlText(title.ifEmpty { url })
        blocks += Block(html = "<a href=\"${escapeHtmlAttribute(url)}\">$label</a>${escapeHtmlText(about)}")
    }

    root.items("attachments").forEach { item ->
        val path = item.text("filePath")
        val name = attachmentName(path)
        if (name != null) blocks += attachmentBlock(name, path) else lost += Loss(R.string.import_lost_attachment, path)
    }
    if (root["sharees"] != null) lost += Loss(R.string.import_lost_sharing)
    val color = root.text("color")
    if (color.isNotBlank() && color != "DEFAULT") lost += Loss(R.string.import_lost_colour, color)

    return ImportedNote(
        title = root.text("title"),
        blocks = blocks.dropLastWhile { it.html.isBlank() && it.type == BlockType.TEXT },
        tag = root.items("labels").map { it.text("name") }.toTagField(),
        createdAt = micros("createdTimestampUsec"),
        updatedAt = micros("userEditedTimestampUsec"),
        pinned = root.flag("isPinned"),
        archived = root.flag("isArchived"),
        trashed = root.flag("isTrashed"),
        lost = lost,
    )
}

// ---------------------------------------------------------------- Joplin RAW / JEX

/**
 * Объект выгрузки Joplin — один файл из `.jex`. Формат: заголовок, пустая строка, тело, пустая строка и хвост
 * из пар `ключ: значение`. Тип объекта лежит в `type_`: 1 — заметка, 2 — блокнот, 4 — вложение, 5 — метка, 6 — метка у
 * заметки.
 */
private class JoplinItem(val head: List<String>, private val meta: Map<String, String>) {
    /** Заголовок — в одну строку: перевод строки Joplin пишет в нём как `\n`, а сами эти два знака — с лишней чертой. */
    val title get() = head.firstOrNull().orEmpty().replaceEach(Regex("""\\(\\?[nr])""")) { it.groupValues[1].takeIf { sign -> sign.length > 1 } ?: " " }
    operator fun get(key: String) = meta[key].orEmpty()

    /** Первая заполненная дата из [keys]. В базе Joplin это число, а в выгрузке — `2026-03-12T06:09:12.420Z`. */
    fun time(vararg keys: String): Long =
        keys.firstNotNullOfOrNull { key -> (get(key).toLongOrNull() ?: isoToMillis(get(key))).takeIf { it > 0 } } ?: 0
}

private fun joplinItem(text: String): JoplinItem {
    // Файл, прошедший через чужой редактор, кончается переводом строки — и хвост начинался бы с пустой.
    val lines = text.replace("\r\n", "\n").trimEnd().split('\n')
    // Хвост — последний блок строк вида `ключ: значение` без пустых строк внутри.
    var start = lines.size
    val meta = mutableMapOf<String, String>()
    for (i in lines.indices.reversed()) {
        val line = lines[i]
        if (line.isBlank()) break
        val colon = line.indexOf(": ")
        val key = if (colon > 0) line.take(colon) else line.removeSuffix(":")
        if (!Regex("^[a-z_][a-z0-9_]*$").matches(key)) break
        meta[key] = if (colon > 0) line.substring(colon + 2) else ""
        start = i
    }
    return JoplinItem(lines.take(start).dropLastWhile { it.isBlank() }, meta)
}

/**
 * Блокноты, метки и имена вложений выгрузки Joplin: они лежат отдельными объектами, в любом порядке, и заметка знает только номер
 * своего блокнота. Поэтому сначала собираются они, а заметки разбирает [parseJoplinItem].
 */
class JoplinShelf(items: Sequence<String> = emptySequence()) {
    /** Имя блокнота и номер того, в котором он лежит. */
    private val folders = HashMap<String, Pair<String, String>>()
    private val files = HashMap<String, String>()
    private val tags = HashMap<String, String>()
    private val tagged = HashMap<String, MutableList<String>>()

    init {
        items.map(::joplinItem).forEach { item ->
            when (item["type_"]) {
                "2" -> folders[item["id"]] = item.title.take(NAME_MAX) to item["parent_id"]
                "4" -> files[item["id"]] = item.title
                "5" -> tags[item["id"]] = item.title.take(NAME_MAX)
                "6" -> tagged.getOrPut(item["note_id"]) { mutableListOf() } += item["tag_id"]
            }
        }
    }

    /** Имена блокнотов от верхнего до блокнота [id]. Кольцо и бездонная цепочка из чужого файла обрываются ([MAX_TAG_DEPTH]). */
    internal fun path(id: String): List<String> {
        val seen = HashSet<String>()
        return generateSequence(id) { folders[it]?.second }.takeWhile { it in folders && seen.size < MAX_TAG_DEPTH && seen.add(it) }
            .map { folders.getValue(it).first }.filter { it.isNotBlank() }.toList().asReversed()
    }

    internal fun tagsOf(noteId: String): List<String> = tagged[noteId].orEmpty().mapNotNull { tags[it] }

    /** Имя вложения по ссылке `:/id`. */
    internal fun fileName(ref: String): String = files[ref.removePrefix(":/")].orEmpty()
}

/**
 * Заметка Joplin; null — объект не заметка. [attachment] — наше имя файла по ссылке `:/id`, [shelf] — блокноты и метки.
 * Место съёмки, автор и служебные поля не переносятся намеренно.
 */
fun parseJoplinItem(text: String, shelf: JoplinShelf = JoplinShelf(), attachment: ((String) -> String?)? = null): ImportedNote? {
    val item = joplinItem(text)
    if (item["type_"] != "1") return null
    // Вместо текста — шифр: у заметки под замком в теле, у не расшифрованной при выгрузке — в своём поле.
    val encrypted = item["is_locked"] == "1" || item["encryption_applied"] == "1"
    val body = item.head.drop(1).dropWhile { it.isBlank() }.joinToString("\n")
    val lost = mutableListOf<Loss>()
    if (item.time("todo_due") > 0) lost += Loss(R.string.import_lost_due)
    if (item["source_url"].isNotBlank()) lost += Loss(R.string.import_lost_source)
    // Задача Joplin — вся заметка с одной отметкой. У нас отметки — у пунктов: такой пункт и встаёт первым.
    val todo = Block(
        type = BlockType.CHECK,
        html = escapeHtmlText(item.title),
        done = item.time("todo_completed") > 0,
    )
    val path = shelf.path(item["parent_id"])
    // Заметка из веб-клиппера или письма хранится в HTML (`MarkupLanguage.Html`): её разметка — теги.
    val blocks = if (item["markup_language"] == "2") {
        val (parsed, gone) = htmlToBlocks(body, shelf::fileName) { attachment?.invoke(it) }
        lost += gone
        parsed
    } else {
        importedMarkdown(body, attachment)
    }
    return ImportedNote(
        title = item.title,
        blocks = listOfNotNull(todo.takeIf { item["is_todo"] == "1" }) + blocks,
        tag = shelf.tagsOf(item["id"]).toTagField(),
        // Дата человека — та, что он видит и правит; вторая — служебная.
        createdAt = item.time("user_created_time", "created_time"),
        updatedAt = item.time("user_updated_time", "updated_time"),
        trashed = item.time("deleted_time") > 0,
        encrypted = encrypted,
        folder = path.lastOrNull().orEmpty(),
        parents = path.dropLast(1),
        sourceId = item["id"],
        lost = lost.distinct(),
    )
}

// ---------------------------------------------------------------- Standard Notes

/** Виды заметок Standard Notes, чей текст пишет не человек: таблица, список задач и коды входа лежат в JSON. */
private val STANDARD_DATA = setOf("spreadsheet", "task", "authentication")

/** Глубже метки и блокноты не вкладывает никто, а у цепочки из ста тысяч из чужого файла путь каждой был бы длиной в неё всю. */
private const val MAX_TAG_DEPTH = 32

/** Дата, как её пишет `Date.toString()`: `Sat Mar 02 2024 13:00:00 GMT+0300 (…)`. */
private val JS_DATE = DateTimeFormatter.ofPattern("EEE MMM dd yyyy HH:mm:ss 'GMT'xx", Locale.ENGLISH)

/**
 * Резервная копия Standard Notes: JSON со списком `items`. Заметка в незашифрованной копии несёт `content` объектом, в
 * зашифрованной — строкой `004:…`: такая только называется. Настройки, темы и запрет правки не переносятся намеренно.
 * [alive] — как у [parseEnex].
 */
fun parseStandardNotes(text: String, alive: () -> Unit = {}): List<ImportedNote> {
    val root = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return emptyList()
    val items = root.items("items")
    fun content(item: JsonObject) = item["content"] as? JsonObject ?: JsonObject(emptyMap())
    val tags = items.filter { it.text("content_type") == "Tag" }.associate { it.text("uuid") to content(it) }
    val parents = tags.mapValues { (_, tag) ->
        tag.items("references").firstOrNull { it.text("reference_type") == "TagToParentTag" }?.text("uuid")
    }
    /** Метка вместе с теми, в которые она вложена: `дом/ремонт`. Кольцо из чужого файла обрывается на первом повторе. */
    fun path(tag: String): String {
        val seen = HashSet<String>()
        return generateSequence(tag) { parents[it] }.takeWhile { it in tags && seen.size < MAX_TAG_DEPTH && seen.add(it) }
            .map { tags.getValue(it).text("title").take(NAME_MAX) }.toList().asReversed().joinToString("/")
    }
    val tagsByNote = HashMap<String, MutableList<String>>()
    tags.forEach { (id, tag) ->
        val name = path(id)
        tag.items("references").forEach { tagsByNote.getOrPut(it.text("uuid")) { mutableListOf() } += name }
    }
    // Самих файлов в копии нет — только их имена и ключи.
    val filesByNote = HashMap<String, MutableList<String>>()
    items.filter { it.text("content_type") == "File" }.map(::content).forEach { file ->
        file.items("references").forEach { filesByNote.getOrPut(it.text("uuid")) { mutableListOf() } += file.text("name") }
    }
    val titles = items.filter { it.text("content_type") == "Note" }.associate { it.text("uuid") to content(it).text("title") }
    return items.mapNotNull { item ->
        alive()
        if (item.text("content_type") != "Note") return@mapNotNull null
        val content = item["content"] as? JsonObject
            ?: return@mapNotNull ImportedNote("", emptyList(), encrypted = true).takeIf { item.text("content").isNotEmpty() }
        val uuid = item.text("uuid")
        val body = content.text("text")
        val editor = content.text("noteType")
        val lost = filesByNote[uuid].orEmpty().mapTo(mutableListOf()) { Loss(R.string.import_lost_attachment, it) }
        // Связь с другой заметкой лежит отдельно от текста.
        lost += lostLinks(content.items("references").mapNotNull { titles[it.text("uuid")] })
        // «Закреплено» и «в архиве» лежат не в самой заметке, а в данных приложения (AppDataField); корзина — в ней.
        val marks = (content["appData"] as? JsonObject)?.get("org.standardnotes.sn") as? JsonObject
        if (content.flag("protected")) lost += Loss(R.string.import_lost_protected)
        val blocks = when {
            // Super-заметка держит в поле text дерево блоков в JSON: как текст это мусор.
            editor == "super" || body.trimStart().startsWith("{\"root\"") -> {
                lost += Loss(R.string.import_lost_super)
                listOf(Block(html = escapeHtmlText(body)))
            }
            editor == "rich-text" -> htmlToBlocks(body).let { (parsed, gone) ->
                lost += gone
                parsed
            }
            editor == "code" -> listOf(Block(type = BlockType.CODE, html = escapeHtmlText(body)))
            editor in STANDARD_DATA && body.trimStart().take(1) in listOf("{", "[") ->
                listOf(Block(type = BlockType.CODE, lang = "json", html = escapeHtmlText(body)))
            // Сущности и `<br>` пишет её визуальный редактор разметки; прочий текст набран руками.
            editor == "markdown" -> importedMarkdown(body)
            else -> markdownToBlocks(body)
        }
        // Правку человека время сервера не знает: оно меняется и от синхронизации.
        val edited = marks?.text("client_updated_at").orEmpty()
        ImportedNote(
            title = content.text("title"),
            blocks = blocks,
            tag = tagsByNote[uuid].orEmpty().toTagField(),
            createdAt = isoToMillis(item.text("created_at")),
            updatedAt = listOf(
                isoToMillis(edited),
                runCatching { Instant.from(JS_DATE.parse(edited.substringBefore(" ("))).toEpochMilli() }.getOrDefault(0L),
                isoToMillis(item.text("updated_at")),
            ).firstOrNull { it > 0 } ?: 0,
            pinned = marks?.flag("pinned") == true,
            archived = marks?.flag("archived") == true,
            favorite = content.flag("starred"),
            trashed = content.flag("trashed"),
            sourceId = uuid,
            lost = lost,
        )
    }
}

/** Дата ISO с поясом в любом из видов: `Z`, `+03:00`, `+0300`. */
private val ISO = DateTimeFormatterBuilder().append(DateTimeFormatter.ISO_LOCAL_DATE_TIME)
    .optionalStart().appendOffset("+HH:MM", "Z").optionalEnd()
    .optionalStart().appendOffset("+HHMM", "Z").optionalEnd()
    .toFormatter()

/** Без пояса — UTC: так пишут его все, кто пояс не пишет. */
internal fun isoToMillis(value: String): Long = runCatching {
    when (val at = ISO.parseBest(value.trim(), OffsetDateTime::from, LocalDateTime::from)) {
        is OffsetDateTime -> at.toInstant().toEpochMilli()
        else -> LocalDateTime.from(at).toInstant(ZoneOffset.UTC).toEpochMilli()
    }
}.getOrDefault(0L)

// ---------------------------------------------------------------- Bear / TextBundle

/**
 * Что известно о заметке Bear или другого приложения с TextBundle кроме её текста. У зашифрованной и у запертой
 * ([encrypted]) текста в выгрузке нет.
 */
data class BundleInfo(
    /** Настоящий заголовок: имя папки — он же без косых черт и прочих знаков, которых в пути не бывает. */
    val title: String = "",
    val createdAt: Long = 0,
    val updatedAt: Long = 0,
    val pinned: Boolean = false,
    val archived: Boolean = false,
    val trashed: Boolean = false,
    val encrypted: Boolean = false,
    /** Назван адрес, с которого взят текст. */
    val sourced: Boolean = false,
)

/** `info.json` из `.textbundle`: время и флаги (0 или 1) лежат в словаре под ключом приложения. */
fun parseTextBundleInfo(text: String): BundleInfo {
    val root = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return BundleInfo()
    val sourced = root.text("sourceURL").isNotBlank()
    val bear = (root["net.shinyfrog.bear"] as? JsonObject) ?: return BundleInfo(sourced = sourced)
    // Дата корзины и архива остаётся и у вернувшейся оттуда заметки: верен только флаг.
    return BundleInfo(
        title = bear.text("title"),
        createdAt = isoToMillis(bear.text("creationDate")),
        updatedAt = isoToMillis(bear.text("modificationDate")),
        pinned = bear.text("pinned") == "1",
        archived = bear.text("archived") == "1",
        trashed = bear.text("trashed") == "1",
        encrypted = bear.text("encrypted") == "1" || bear.text("locked") == "1",
        sourced = sourced,
    )
}

/**
 * Тильды Bear. Одиночная — подчёркивание, и в нашей разметке оно пишется тегом: одиночная тильда у нас занята нижним
 * индексом. Она прилегает к тексту и не стоит посреди слова: в «~100 МБ (потом ~200)» тильды значат «около». Такие,
 * если наш разбор счёл бы их индексом, получают черту. Двойная — зачёркивание, как у всех, а снятая чертой — просто знак.
 */
private val BEAR_TILDE =
    Regex("""\\.|~~+|(?<![\p{L}\p{N}])~(?=\S)([^~\n]+)(?<=[^\s\\])~(?![~\p{L}\p{N}])|~(?=[^\s~]+~)""")

/**
 * Разметка Bear («Polar Bear») в наш Markdown. Отличий от CommonMark немного, но они есть:
 * одиночная тильда — подчёркивание, а не зачёркивание, и тег может быть из нескольких слов. Код остаётся как есть:
 * `cp ~/a ~/b` — это пути.
 */
fun bearToMarkdown(text: String): Pair<String, List<Loss>> {
    // Примечание Bear за картинкой или файлом: размер на экране и показан ли файл прямо в тексте.
    val note = Regex("""(\[[^\[\]]*]\([^)\[]*\))<!-- \{([^{}]*)\} -->""")
    var resized = false
    val out = text.split('\n').outsideCode { line, _ ->
        // Ячейка таблицы — текст без разметки: тег в ней так и остался бы тегом.
        val row = line.trim().let { it.startsWith('|') && it.endsWith('|') }
        val marked = if (row) line else line.replaceEach(BEAR_TILDE) { tilde ->
            val underlined = tilde.groupValues[1]
            if (underlined.isNotEmpty()) "<u>$underlined</u>" else if (tilde.value == "~") "\\~" else tilde.value
        }
        marked.replaceEach(note) {
            if ("width" in it.groupValues[2]) resized = true
            it.groupValues[1]
        }
    }
    return out.joinToString("\n") to listOfNotNull(Loss(R.string.import_lost_sizes).takeIf { resized })
}

/**
 * Тег Bear: из нескольких слов — между двумя решётками, `#две решётки#`, из одного — с одной. Дефис, косая черта и
 * огласовки — часть слова; прочие знаки тег кончают.
 */
private val BEAR_TAG = Regex("""(?:^|\s)#(?:([^\s#](?:[^#]*[^\s#])?)#(?![\p{L}\p{N}])|([\p{L}\p{M}\p{N}\p{So}_/-]+))""")

/** Теги Bear из текста — все они станут метками заметки. `#include` в коде — не тег. */
fun bearTags(text: String): String = buildList {
    text.split('\n').outsideCode { line, original ->
        line.eachMatch(BEAR_TAG) { add(original(it.groupValues.drop(1).joinToString("")).trim('/', '-')) }
        line
    }
}.toTagField()

// ---------------------------------------------------------------- Notion

/** Идентификатор Notion — 32 шестнадцатеричных знака в конце имени файла. */
private val NOTION_ID = Regex("([0-9a-f]{32})(?:\\.|$)")

internal fun stripNotionId(name: String): String =
    name.replace(Regex("[ -]?[0-9a-f]{8}(?:-?[0-9a-f]{4}){3}-?[0-9a-f]{12}(\\.|$)"), "$1")

internal fun notionId(path: String): String =
    NOTION_ID.find(path.replace("-", ""))?.groupValues?.get(1).orEmpty()

/** Формула страницы Notion и её исходник. */
private val KATEX = tagRegex("""\sclass\s*=\s*["']?katex""")
private val TEX_OPEN = tagRegex("""<annotation encoding=["']?application/x-tex[^>]*>""")
private val TEX_CLOSE = tagRegex("</annotation>")

/** Значок страницы, выноски или закладки: украшение, а не картинка заметки. */
private val NOTION_ICON = tagRegex("""<img\s(?=[^<>]*class="icon)[^<>]*>""")

/**
 * Формула лежит в странице трижды: знаками MathML, исходником TeX и вёрсткой KaTeX. Остаётся исходник: выключная —
 * блоком формулы, строчная — в знаках `$`, как их пишут у нас.
 */
private fun texOnly(html: String): String =
    html.replaceElements("span", KATEX::containsMatchIn) { tag, inner ->
        // Черта в конце — пробел `\ `, от которого обрезка оставила половину: закрывающий `$` она бы экранировала.
        val tex = inner.tagPairs(TEX_OPEN, TEX_CLOSE).firstOrNull()?.inner?.trim()?.trimEnd('\\', ' ')
        when {
            tex == null -> inner
            "katex-display" in tag -> "<pre class=\"language-math\">$tex</pre>"
            else -> "$" + tex.replace(Regex("\\s+"), " ") + "$"
        }
    }

/**
 * Страница Notion из HTML-выгрузки. Именно HTML, а не Markdown: Markdown-выгрузка Notion
 * беднее — в ней нет таблицы свойств, и по этой же причине её отвергает импортёр Obsidian.
 *
 * Заголовок читается из `<title>`, а не из имени файла: Notion режет имена посреди слова.
 */
fun parseNotionPage(source: String, fallbackTitle: String, attachmentName: (String) -> String?): ImportedNote {
    // Значения списка — в свойстве и в ячейке таблицы — стоят вплотную, каждое в своём теге: без запятой они слились бы.
    // За каждой формулой Notion ставит невидимый U+FEFF.
    val html = texOnly(source.replace("\uFEFF", "").replace(NOTION_ICON, ""))
        .replace(tagRegex("""</span>(?=<span class="selected-value)"""), "</span>, ")
    val title = html.tagPairs(tagRegex("<title>"), tagRegex("</title>"))
        .firstOrNull()?.inner?.let { plainLines(it) }
        ?.ifBlank { null } ?: stripNotionId(fallbackTitle).substringBeforeLast('.')

    val lost = mutableListOf<Loss>()
    val links = mutableListOf<String>()
    val properties = html.tagPairs(
        tagRegex("""<tr class="property-row property-row-([a-z_]+)"[^>]*>"""),
        tagRegex("</tr>"),
    ).toList()
    val blocks = mutableListOf<Block>()
    html.tagPairs(tagRegex("""<p class="page-description"[^>]*>"""), tagRegex("</p>")).firstOrNull()?.let { about ->
        val (text, gone) = htmlToBlocks(about.inner, attachmentName = attachmentName)
        blocks += text
        lost += gone
    }
    var tag = ""
    properties.forEach { row ->
        val kind = row.name
        val files = mutableListOf<Block>()
        // Файл, лежащий в свойстве, — ссылка на него в выгрузке.
        fun link(target: String) {
            val file = attachmentName(target)
            if (file == null) links += target else files += attachmentBlock(file, unquoted(target).substringAfterLast('/'))
        }
        val cells = row.inner.tagPairs(CELL_OPEN, CELL_CLOSE).map { cell -> plainLines(cell.inner, ::link) }.toList()
        if (cells.size < 2 || cells[1].isBlank() && files.isEmpty()) return@forEach
        when (kind) {
            "select", "multi_select", "status" -> if (tag.isBlank()) tag = cells[1].toTagList().toTagField()
            "formula", "rollup" -> lost += Loss(R.string.import_lost_formula, cells[0])
            "relation" -> lost += Loss(R.string.import_lost_relation, cells[0])
        }
        blocks += Block(html = escapeHtmlText("${cells[0]}: ${cells[1]}"))
        blocks += files
    }
    if (properties.isNotEmpty()) blocks += Block()

    val body = html.tagPairs(Regex("""<div class="page-body">"""), Regex("""</div>\s*</article>"""))
        .firstOrNull()?.inner
    val (bodyBlocks, bodyLost) = htmlToBlocks(body ?: html, attachmentName = attachmentName)
    blocks += bodyBlocks
    // Примечания Notion лежат вне тела страницы; у чужой страницы тело — она вся, и они уже в тексте.
    if (body != null && html.contains("class=\"comment", ignoreCase = true)) lost += Loss(R.string.import_lost_comments)

    return ImportedNote(
        title = title,
        blocks = blocks,
        tag = tag,
        sourceId = notionId(fallbackTitle),
        lost = (lost + lostLinks(links) + bodyLost).distinct(),
    )
}
