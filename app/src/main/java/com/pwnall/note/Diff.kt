package com.pwnall.note

import java.security.MessageDigest

/** Что стало со строкой при переходе от одной версии заметки к другой. */
enum class DiffKind { SAME, ADDED, REMOVED }

/** Одна строка сравнения версий. */
data class DiffLine(val kind: DiffKind, val text: String)

/**
 * Потолок таблицы сравнения. Заметка в него не упирается никогда: это обещание не уронить
 * приложение по памяти, а не рабочий режим.
 */
private const val LCS_CELLS = 4_000_000

/**
 * Построчное сравнение двух версий заметки — то же, что показывает `git diff`.
 * Чистая логика без Android: её проверяют юнит-тесты.
 *
 * Общее начало и общий хвост отрезаются до таблицы. Правка обычно в одном месте, и на заметке
 * в пятьсот строк это меняет таблицу 500×500 (миллион ячеек) на два десятка на два десятка.
 *
 * shortcut: дальше — обычная таблица наибольшей общей подпоследовательности, O(n·m) по времени
 * и памяти. Отрезание краёв — дешёвая половина того, что делает любое настоящее сравнение;
 * дорогая половина — алгоритм Майерса, и упрёмся — начинать надо с него, а не с урезания истории.
 */
fun diffLines(old: List<String>, new: List<String>): List<DiffLine> {
    val out = mutableListOf<DiffLine>()
    // Общее начало.
    var head = 0
    while (head < minOf(old.size, new.size) && old[head] == new[head]) head++
    // Общий хвост — не залезая в уже отрезанное начало.
    var tail = 0
    while (tail < minOf(old.size, new.size) - head && old[old.size - 1 - tail] == new[new.size - 1 - tail]) tail++

    for (i in 0 until head) out += DiffLine(DiffKind.SAME, old[i])
    out += middle(old.subList(head, old.size - tail), new.subList(head, new.size - tail))
    for (i in new.size - tail until new.size) out += DiffLine(DiffKind.SAME, new[i])
    return out
}

/** Середина сравнения — то, что осталось после отрезания общего начала и хвоста. */
private fun middle(old: List<String>, new: List<String>): List<DiffLine> {
    val rows = old.size
    val columns = new.size
    if (rows == 0 || columns == 0) {
        return old.map { DiffLine(DiffKind.REMOVED, it) } + new.map { DiffLine(DiffKind.ADDED, it) }
    }
    // Таблица не помещается — отдаём «всё убрали, всё добавили». Сравнение остаётся верным,
    // просто перестаёт быть кратчайшим.
    if (rows.toLong() * columns > LCS_CELLS) {
        return old.map { DiffLine(DiffKind.REMOVED, it) } + new.map { DiffLine(DiffKind.ADDED, it) }
    }

    // common[i][j] — длина общей подпоследовательности хвостов old[i..] и new[j..].
    val common = Array(rows + 1) { IntArray(columns + 1) }
    for (i in rows - 1 downTo 0) {
        for (j in columns - 1 downTo 0) {
            common[i][j] = if (old[i] == new[j]) {
                common[i + 1][j + 1] + 1
            } else {
                maxOf(common[i + 1][j], common[i][j + 1])
            }
        }
    }
    val out = mutableListOf<DiffLine>()
    var i = 0
    var j = 0
    while (i < rows && j < columns) {
        when {
            old[i] == new[j] -> {
                out += DiffLine(DiffKind.SAME, old[i])
                i++
                j++
            }
            // При равенстве идём в удаление: тогда изменённая строка показывается как
            // «было — стало», а не наоборот, и читается в том же порядке, что в git.
            common[i + 1][j] >= common[i][j + 1] -> {
                out += DiffLine(DiffKind.REMOVED, old[i])
                i++
            }
            else -> {
                out += DiffLine(DiffKind.ADDED, new[j])
                j++
            }
        }
    }
    while (i < rows) out += DiffLine(DiffKind.REMOVED, old[i++])
    while (j < columns) out += DiffLine(DiffKind.ADDED, new[j++])
    return out
}

// ── Объекты git ──────────────────────────────────────────────────────────────────────────────
//
// История заметки печатается как настоящий вывод git, поэтому и личность у версии настоящая:
// `git hash-object` над тем же содержимым выдаёт ровно эти байты. Хэш здесь — то, что видно,
// а не то, на что полагаются: проверять им нечего, он показан человеку.

/** Короче семи знаков git хэш не сокращает никогда. */
const val HASH_MIN = 7

/** Пустой блоб. Известная в git константа — по ней и проверяется, что хэши настоящие. */
const val EMPTY_BLOB = "e69de29bb2d1d6434b8b29ae775ad8c2e48c5391"

/** Имя файла в дереве. Намеренно постоянное: иначе хэш версии менялся бы вместе с языком. */
private const val TREE_NAME = "note.md"

/** Версия заметки в терминах git: содержимое, время и сообщение. */
data class GitCommit(val at: Long, val title: String, val lines: List<String>)

/** Заголовок объекта — «<тип> <длина> NUL» — часть формата git, а не наша выдумка. */
private fun digest(type: String, body: ByteArray): ByteArray =
    MessageDigest.getInstance("SHA-1").digest("$type ${body.size}".toByteArray() + 0 + body)

private fun ByteArray.hex(): String =
    joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

/** Тело блоба: строки через перевод строки, и он же в конце — как у файла на диске. */
fun blobText(lines: List<String>): String =
    if (lines.isEmpty()) "" else lines.joinToString("\n") + "\n"

/** Хэш блоба — тела версии. Пустая заметка даёт [EMPTY_BLOB]. */
fun blobId(lines: List<String>): String = digest("blob", blobText(lines).toByteArray()).hex()

/**
 * Идентификаторы коммитов: каждая версия получает блоб, дерево и коммит, а коммит — родителя.
 * Считается от старых к свежим, потому что родитель должен быть готов раньше ребёнка.
 *
 * [versions] идут от свежих к старым, и результат возвращается в том же порядке.
 */
fun commitChain(versions: List<GitCommit>): List<String> {
    var parent = ""
    val out = ArrayList<String>(versions.size)
    for (version in versions.asReversed()) {
        val blob = blobId(version.lines)
        val entry = "100644 $TREE_NAME".toByteArray() + 0 +
            blob.chunked(2).map { it.toInt(16).toByte() }
        val tree = digest("tree", entry).hex()
        val seconds = version.at / 1000
        val body = buildString {
            append("tree ").append(tree).append('\n')
            if (parent.isNotEmpty()) append("parent ").append(parent).append('\n')
            append("author note <note@localhost> ").append(seconds).append(" +0000\n")
            append("committer note <note@localhost> ").append(seconds).append(" +0000\n")
            append('\n').append(version.title).append('\n')
        }
        val commit = digest("commit", body.toByteArray()).hex()
        out += commit
        parent = commit
    }
    return out.asReversed()
}

/**
 * Насколько коротко можно сокращать хэши, чтобы они всё ещё различались, — как `core.abbrev=auto`.
 *
 * Длина берётся одна на весь набор, а не своя каждому объекту: колонка должна быть ровной.
 * Одинаковые идентификаторы — это один и тот же объект, а не столкновение: у двух версий с
 * одинаковым телом блоб буквально один. Считать их разными значило бы никогда не разойтись
 * и всегда печатать все сорок знаков.
 */
fun abbrev(ids: Collection<String>): Int {
    val unique = ids.toSet()
    return (HASH_MIN..40).firstOrNull { n ->
        unique.mapTo(HashSet()) { it.take(n) }.size == unique.size
    } ?: 40
}

/**
 * Путь в заголовке патча.
 *
 * Настоящий git при `core.quotepath=true` (по умолчанию) экранирует не-ASCII восьмеричными
 * кодами, и русский заголовок превратился бы в нечитаемую череду цифр. Мы всегда ведём себя
 * как `core.quotepath=false` — это штатный режим git, а не наша вольность. Кавычку, обратную
 * косую и управляющие символы экранируем, как он: без этого ломается разбор самого патча.
 */
fun quotePath(title: String): String {
    val name = "$title.md"
    if (name.none { it == '"' || it == '\\' || it.code < 0x20 }) return name
    val body = buildString {
        for (c in name) when {
            c == '"' -> append("\\\"")
            c == '\\' -> append("\\\\")
            c == '\t' -> append("\\t")
            c == '\n' -> append("\\n")
            c.code < 0x20 -> append('\\').append(c.code.toString(8).padStart(3, '0'))
            else -> append(c)
        }
    }
    return "\"$body\""
}

// ── Куски патча ──────────────────────────────────────────────────────────────────────────────

/** Строка патча: заголовок куска или строка сравнения с номерами по обе стороны. */
enum class PatchKind { HUNK, CONTEXT, ADDED, REMOVED }

/**
 * Строка готового патча.
 *
 * [old] и [new] — номера строки в старой и новой версии; ноль значит, что с этой стороны
 * строки нет, и в гуттере остаётся пустая клетка. У заголовка куска в них лежит начало
 * диапазона, а сам заголовок — в [text].
 *
 * [emphasis] — куски [text], которые изменились внутри строки; пусто, если пары не нашлось.
 */
data class PatchLine(
    val kind: PatchKind,
    val old: Int,
    val new: Int,
    val text: String,
    val heading: String = "",
    val emphasis: List<IntRange> = emptyList(),
)

/** Сколько строк вокруг правки показываем — ровно как `-U3` у git. */
const val CONTEXT = 3

/**
 * Сравнение, разложенное на куски, — то, что печатает `git diff`.
 *
 * Номера строк git не показывает: их читают из заголовка `@@ -a,b +c,d @@`. Мы разворачиваем
 * этот же счёт в две колонки, как это делают `delta` и GitHub, — сам заголовок остаётся на месте.
 *
 * Два соседних изменения попадают в один кусок, если между ними не больше `2 * context`
 * неизменных строк: при `-U3` пять строк сливаются, шесть сливаются, семь разводят куски.
 */
fun patch(diff: List<DiffLine>, context: Int = CONTEXT): List<PatchLine> {
    // Полный контекст приходит как Int.MAX_VALUE; без этого сложение ниже переполнится.
    val around = context.coerceIn(0, diff.size)
    val rows = ArrayList<PatchLine>(diff.size)
    var old = 0
    var new = 0
    for (line in diff) {
        when (line.kind) {
            DiffKind.SAME -> rows += PatchLine(PatchKind.CONTEXT, ++old, ++new, line.text)
            DiffKind.REMOVED -> rows += PatchLine(PatchKind.REMOVED, ++old, 0, line.text)
            DiffKind.ADDED -> rows += PatchLine(PatchKind.ADDED, 0, ++new, line.text)
        }
    }

    val changes = rows.indices.filter { rows[it].kind != PatchKind.CONTEXT }
    if (changes.isEmpty()) return emptyList()

    val out = mutableListOf<PatchLine>()
    var group = 0
    while (group < changes.size) {
        var last = group
        while (last + 1 < changes.size && changes[last + 1] - changes[last] - 1 <= 2 * around) last++
        val from = (changes[group] - around).coerceAtLeast(0)
        val to = (changes[last] + around).coerceAtMost(rows.size - 1)
        out += hunk(rows, from, to)
        for (i in from..to) out += rows[i]
        group = last + 1
    }
    return out
}

/** Заголовок куска: диапазоны по обе стороны и ближайший заголовок раздела над ним. */
private fun hunk(rows: List<PatchLine>, from: Int, to: Int): PatchLine {
    val body = rows.subList(from, to + 1)
    val oldCount = body.count { it.old != 0 }
    val newCount = body.count { it.new != 0 }
    // Если своей стороны у куска нет, git печатает строку, ПОСЛЕ которой правка, — то есть
    // на единицу меньше той, где кусок начался бы.
    val oldStart = body.firstOrNull { it.old != 0 }?.old
        ?: (rows.take(from).count { it.old != 0 } + 1)
    val newStart = body.firstOrNull { it.new != 0 }?.new
        ?: (rows.take(from).count { it.new != 0 } + 1)

    // Заголовок раздела — то же, что `xfuncname` у git для markdown: ближайшая строка «# …»
    // ВЫШЕ куска. Попал заголовок внутрь куска — git не печатает ничего, и мы тоже.
    // Добавленные строки не смотрим: git ищет заголовок только в старой версии, и заголовок,
    // который в ней ещё не появился, попасть в шапку куска не может.
    val heading = (from - 1 downTo 0)
        .firstOrNull { rows[it].kind != PatchKind.ADDED && rows[it].text.startsWith("# ") }
        ?.let { rows[it].text.trimEnd().take(80) }
        .orEmpty()

    val text = "@@ -${side(oldStart, oldCount)} +${side(newStart, newCount)} @@"
    return PatchLine(PatchKind.HUNK, oldStart, newStart, text, heading)
}

/** Одна сторона заголовка куска. Единичный счёт git опускает, пустой — сдвигает начало назад. */
private fun side(start: Int, count: Int): String = when (count) {
    1 -> "$start"
    0 -> "${start - 1},0"
    else -> "$start,$count"
}

// ── Полоска правок ───────────────────────────────────────────────────────────────────────────

/** Сколько строк пришло и ушло — счёт одной версии для строки `--stat`. */
data class FileStat(val added: Int, val removed: Int)

/** Самая узкая полоска, которую git ещё печатает. */
private const val BAR_MIN = 6

/** Ширина колонки со счётом: по самой большой правке в списке, как это делает git. */
fun statNumberWidth(stats: Collection<FileStat>): Int =
    stats.maxOfOrNull { (it.added + it.removed).toString().length } ?: 1

/** Ширина полоски: git отдаёт ей примерно три восьмых терминала за вычетом счёта и рамки. */
fun statGraphWidth(columns: Int, numberWidth: Int): Int =
    maxOf(BAR_MIN, columns * 3 / 8 - numberWidth - 6)

/**
 * Плюсы и минусы полоски `--stat`.
 *
 * [maxChange] — самая большая правка в том же блоке: полоски сравнимы между собой только
 * потому, что нормируются на одну величину. Пока правки влезают в полоску целиком, git их
 * не растягивает — правка «два и два» печатается как `++--`, а не во всю ширину.
 */
fun statBar(added: Int, removed: Int, maxChange: Int, width: Int): Pair<Int, Int> {
    if (maxChange <= 0) return 0 to 0
    if (maxChange <= width) return added to removed
    fun scale(x: Int) = if (x == 0) 0 else 1 + x * (width - 1) / maxChange
    var total = scale(added + removed)
    // Правка есть с обеих сторон — значит, видно должно быть обе.
    if (total < 2 && added > 0 && removed > 0) total = 2
    return if (added < removed) {
        val plus = scale(added)
        plus to (total - plus)
    } else {
        val minus = scale(removed)
        (total - minus) to minus
    }
}

/**
 * Путь переименования. Только стрелка: фигурные скобки git выносит общие каталоги, а у заметки
 * каталогов нет, и скобочная форма недостижима.
 */
fun renamePath(old: String, new: String): String = "$old => $new"

/**
 * Порог, ниже которого git переименование не признаёт (`-M` по умолчанию). Ниже него он
 * печатает не «переименовали», а «одно удалили, другое создали», и `similarity index 0%`
 * в его выводе не встречается никогда.
 */
const val RENAME_MIN = 50

/**
 * Насколько версии похожи — то же число, что git печатает как `similarity index`.
 *
 * shortcut: считаем по строкам, а git — по общим кускам содержимого. На заметке разница
 * невелика, а точная мера — это его же индекс похожести на скользящем хэше.
 */
fun similarity(diff: List<DiffLine>): Int {
    val same = diff.count { it.kind == DiffKind.SAME }
    val total = diff.count { it.kind != DiffKind.ADDED } + diff.count { it.kind != DiffKind.REMOVED }
    return if (total == 0) 100 else 2 * same * 100 / total
}

// ── Подсветка изменившихся слов ──────────────────────────────────────────────────────────────

/** Доля общих слов, ниже которой строки считаются разными, а не правленными. */
private const val PAIR_MIN = 0.5f

/** Слово строки вместе с его местом в ней. */
private data class Word(val text: String, val at: Int)

/**
 * Отмечает, что именно изменилось внутри строки.
 *
 * Прогон удалённых строк, за которым идёт прогон добавленных той же длины, разбирается парами:
 * правка одного слова перестаёт читаться как переписанная строка. Пробелы — такое же слово,
 * как и остальные, иначе правка одних отступов оставалась бы невидимой.
 *
 * shortcut: пары ищем только среди соседних прогонов равной длины и сверяем одной долей общих
 * слов. Порог держится сам собой: пробелы — тоже слова, и у переписанной строки общими остаются
 * только они, а это меньше половины. Понадобится точнее — брать расстояние между строками и
 * паросочетание, а не подкручивать порог.
 */
fun emphasise(rows: List<PatchLine>): List<PatchLine> {
    val out = rows.toMutableList()
    var i = 0
    while (i < out.size) {
        if (out[i].kind != PatchKind.REMOVED) {
            i++
            continue
        }
        var removedEnd = i
        while (removedEnd + 1 < out.size && out[removedEnd + 1].kind == PatchKind.REMOVED) removedEnd++
        var addedEnd = removedEnd
        while (addedEnd + 1 < out.size && out[addedEnd + 1].kind == PatchKind.ADDED) addedEnd++
        val removed = removedEnd - i + 1
        val added = addedEnd - removedEnd
        if (added == removed) {
            for (k in 0 until removed) {
                val was = out[i + k]
                val now = out[removedEnd + 1 + k]
                val (left, right) = wordRanges(was.text, now.text)
                out[i + k] = was.copy(emphasis = left)
                out[removedEnd + 1 + k] = now.copy(emphasis = right)
            }
        }
        i = addedEnd + 1
    }
    return out
}

/** Слова строки: буквы и цифры подряд, пробелы подряд, всё остальное поодиночке — целым знаком, а не половиной эмодзи. */
private fun words(text: String): List<Word> {
    val out = mutableListOf<Word>()
    var i = 0
    while (i < text.length) {
        val start = i
        when {
            text[i].isLetterOrDigit() -> while (i < text.length && text[i].isLetterOrDigit()) i++
            text[i].isWhitespace() -> while (i < text.length && text[i].isWhitespace()) i++
            else -> i += Character.charCount(text.codePointAt(i))
        }
        out += Word(text.substring(start, i), start)
    }
    return out
}

/** Что изменилось в паре строк: куски слева — ушедшие, справа — пришедшие. */
private fun wordRanges(was: String, now: String): Pair<List<IntRange>, List<IntRange>> {
    val none = emptyList<IntRange>() to emptyList<IntRange>()
    val left = words(was)
    val right = words(now)
    if (left.isEmpty() || right.isEmpty()) return none

    val diff = diffLines(left.map { it.text }, right.map { it.text })
    val same = diff.count { it.kind == DiffKind.SAME }
    // Строки просто разные — подсвечивать в них нечего, полосы уже всё сказали.
    if (2f * same / (left.size + right.size) < PAIR_MIN) return none

    val lost = mutableListOf<IntRange>()
    val gained = mutableListOf<IntRange>()
    var l = 0
    var r = 0
    for (line in diff) {
        when (line.kind) {
            DiffKind.SAME -> {
                l++
                r++
            }
            DiffKind.REMOVED -> {
                lost += left[l].at until left[l].at + left[l].text.length
                l++
            }
            DiffKind.ADDED -> {
                gained += right[r].at until right[r].at + right[r].text.length
                r++
            }
        }
    }
    return merge(lost) to merge(gained)
}

/** Соседние куски склеиваются: два подряд подсвеченных слова — одна заливка, а не две. */
private fun merge(ranges: List<IntRange>): List<IntRange> {
    if (ranges.size < 2) return ranges
    val out = mutableListOf(ranges.first())
    for (range in ranges.drop(1)) {
        val last = out.last()
        if (range.first == last.last + 1) out[out.lastIndex] = last.first..range.last else out += range
    }
    return out
}

// ── Пометки на самой заметке ─────────────────────────────────────────────────────────────────

/**
 * Блок версии и правка внутри него.
 *
 * [text] — слитый текст: и то, что с этой версией уйдёт, и то, что придёт, в одной строке.
 * [gone] и [came] — куски [text], которые надо показать вычерком и вставкой. Пусто у [text] —
 * значит блок не менялся и показывать его надо как есть, своей разметкой.
 */
data class MarkedBlock(
    val block: Block,
    val text: String = "",
    val gone: List<IntRange> = emptyList(),
    val came: List<IntRange> = emptyList(),
) {
    val changed: Boolean get() = gone.isNotEmpty() || came.isNotEmpty()
}

private val NUMBER_MARK = Regex("""^\d+\. """)

/**
 * Версия, разобранная так, чтобы её можно было показать самой заметкой, а не патчем, и всё
 * равно видеть правки: изменившаяся строка показывается одной, а не парой «было — стало», —
 * вычеркнутое и вставленное размечены прямо в ней.
 *
 * Иначе предпросмотр версии честно показывал бы только её содержимое — и умалчивал ровно о том,
 * ради чего историю открывают.
 *
 * shortcut: пару «ушло — пришло» ищем только один к одному, как и подсветка слов в патче.
 * Правка, где двум строкам пришли три, распадётся на отдельные строки; понадобится точнее —
 * это то же паросочетание, что и там.
 */
fun markBlocks(blocks: List<Block>, diff: List<DiffLine>): List<MarkedBlock> {
    // Сколько строк даёт каждый блок: у текста одна, у кода и таблицы — сколько в нём строк.
    val spans = blocks.map { blockLines(listOf(it)).size }
    val (was, paired) = pairLines(diff)
    val out = mutableListOf<MarkedBlock>()
    val lost = mutableListOf<String>()
    var index = 0
    var seen = 0
    var arrived = false
    var lostInside = false
    var line = 0
    var start = 0

    /** Строка, которой в версии нет вовсе: показываем её на своём месте, целиком вычеркнутой. */
    fun flushLost() {
        for (text in lost) {
            out += MarkedBlock(
                block = Block(html = escapeHtmlText(text)),
                text = text,
                gone = listOf(text.indices),
            )
        }
        lost.clear()
    }

    // Блок без единой строки (пустая таблица) не ждёт своей очереди: её не наступит.
    fun drainEmpty() {
        while (index < blocks.size && spans[index] == 0) {
            out += MarkedBlock(blocks[index])
            index++
        }
    }

    /** Изменившийся блок. Нашлась пара — сливаем её с ним в одну размеченную строку. */
    fun emit(current: Block, span: Int) {
        flushLost()
        // Метку строки просмотр рисует сам; другая у прежней (сняли галочку) — тоже правка, она остаётся.
        val marker = when (current.type) {
            BlockType.HEAD, BlockType.BULLET, BlockType.CHECK, BlockType.QUOTE -> blockLines(listOf(current.copy(html = ""))).single()
            else -> ""
        }
        fun bare(line: String) = if (current.type == BlockType.NUMBER) line.replaceFirst(NUMBER_MARK, "") else line.removePrefix(marker)
        val before = if (span == 1) was[start] else null
        val lines = blockLines(listOf(current)).map(::bare)
        if (before != null) {
            // Абзац «2024. Отчёт» стал пунктом списка: число в нём — текст, а не прежний номер.
            val old = if (before == lines.single()) before else bare(before)
            val (gone, came, text) = mergeLine(old, lines.single())
            // Сдвинулся только номер — блок показывается как есть, своей разметкой.
            out += if (gone.isEmpty() && came.isEmpty()) MarkedBlock(current) else MarkedBlock(current, text, gone, came)
            return
        }
        val text = lines.joinToString("\n")
        out += if (arrived || lostInside) {
            MarkedBlock(current, text, came = listOf(text.indices))
        } else {
            MarkedBlock(current)
        }
    }

    drainEmpty()
    diff.forEachIndexed { at, row ->
        if (row.kind == DiffKind.REMOVED) {
            // Парную строку не показываем отдельно: она уйдёт вычерком внутрь своей же.
            if (at !in paired) {
                // Пропажа внутри блока остаётся внутри него: в набранный код или таблицу
                // красную строку не вставить, а сам блок и так будет помечен целиком.
                if (seen == 0) lost += row.text else lostInside = true
            }
            return@forEachIndexed
        }
        if (seen == 0) start = line
        if (row.kind == DiffKind.ADDED) arrived = true
        seen++
        line++
        if (index < blocks.size && seen == spans[index]) {
            emit(blocks[index], spans[index])
            index++
            seen = 0
            arrived = false
            lostInside = false
            drainEmpty()
        }
    }
    flushLost()
    while (index < blocks.size) {
        out += MarkedBlock(blocks[index])
        index++
    }
    return out
}

/**
 * Пары «ушло — пришло»: прогон удалённых строк, за которым идёт прогон добавленных той же
 * длины, разбирается один к одному — те же правила, что и у подсветки слов в патче, чтобы
 * оба вида показывали одну и ту же правку одинаково.
 *
 * Возвращает, чем была строка новой версии (по её номеру), и места удалённых строк, которые
 * уже показаны этой парой и отдельно не нужны.
 */
private fun pairLines(diff: List<DiffLine>): Pair<Map<Int, String>, Set<Int>> {
    val was = HashMap<Int, String>()
    val paired = HashSet<Int>()
    var line = 0
    var at = 0
    while (at < diff.size) {
        if (diff[at].kind != DiffKind.REMOVED) {
            line++
            at++
            continue
        }
        var gone = at
        while (gone < diff.size && diff[gone].kind == DiffKind.REMOVED) gone++
        var came = gone
        while (came < diff.size && diff[came].kind == DiffKind.ADDED) came++
        if (gone - at == came - gone) {
            for (k in 0 until gone - at) {
                was[line + k] = diff[at + k].text
                paired += at + k
            }
        }
        at = gone
    }
    return was to paired
}

/**
 * Две строки, слитые в одну: сперва то, что стояло на этом месте, потом то, что встало вместо
 * него, — и обе размечены. Так правку читают как правку, а не как пару непохожих строк.
 */
private fun mergeLine(was: String, now: String): Triple<List<IntRange>, List<IntRange>, String> {
    val left = words(was)
    val right = words(now)
    if (left.isEmpty() || right.isEmpty()) {
        // Одна из сторон пуста — сливать нечего, показываем обе подряд.
        val text = was + now
        return Triple(listOf(was.indices), (was.length until text.length).toRange(), text)
    }
    val out = StringBuilder()
    val gone = mutableListOf<IntRange>()
    val came = mutableListOf<IntRange>()
    var l = 0
    var r = 0
    for (line in diffLines(left.map { it.text }, right.map { it.text })) {
        val piece = when (line.kind) {
            DiffKind.SAME -> left[l++].text.also { r++ }
            DiffKind.REMOVED -> left[l++].text
            DiffKind.ADDED -> right[r++].text
        }
        val at = out.length
        out.append(piece)
        when (line.kind) {
            DiffKind.REMOVED -> gone += at until out.length
            DiffKind.ADDED -> came += at until out.length
            DiffKind.SAME -> Unit
        }
    }
    return Triple(merge(gone), merge(came), out.toString())
}

/** Пустой диапазон значит «нечего показывать», а не «ноль знаков». */
private fun IntRange.toRange(): List<IntRange> = if (isEmpty()) emptyList() else listOf(this)
