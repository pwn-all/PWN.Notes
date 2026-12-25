package com.pwnall.note

import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Связи между заметками. Ссылка пишется прямо в тексте как `[[Заголовок]]` — так же, как
 * в Obsidian и Logseq, поэтому текст остаётся понятным и после выгрузки в Markdown.
 *
 * Связи не хранятся руками: при каждом сохранении заметки они строятся заново из её же текста.
 * Значит, они всегда согласованы с содержимым и не требуют отдельной синхронизации —
 * приехавшая с другого телефона заметка получает свои связи при первом же разборе.
 *
 * Двусторонность получается сама: `A → B` в таблице связей одновременно означает, что у B
 * есть обратная ссылка на A. Отдельной записи для обратного направления нет.
 */

/** `[[Заголовок]]`. Внутри скобок запрещены `[` и `]`, поэтому вложенных ссылок не бывает. */
internal val WIKI_LINK = Regex("""\[\[([^\[\]]{1,200})]]""")

/** Заголовки, на которые ссылается набор блоков. Порядок сохраняется, повторы схлопываются. */
fun wikiTargets(blocks: List<Block>): List<String> = blocks
    .filter { it.isText }
    .flatMap { block -> buildList { block.html.htmlToPlainText().eachMatch(WIKI_LINK) { add(it.groupValues[1].trim()) } } }
    .filter { it.isNotBlank() }
    .distinct()

/** Заголовок — id заметки. Заголовок ищется без учёта регистра; если одинаковых несколько, побеждает первый — гадать, какой имелся в виду, не будем. */
fun titleIndex(titles: List<NoteTitle>): Map<String, String> {
    val index = HashMap<String, String>(titles.size)
    titles.forEach { index.putIfAbsent(it.title.trim().lowercase(), it.id) }
    return index
}

/**
 * Заголовки в связи по списку [titleIndex].
 *
 * Ссылка на несуществующий заголовок связью не становится: в тексте она остаётся, но в графе
 * висячих узлов не появляется.
 */
fun resolveLinks(fromId: String, targets: List<String>, byTitle: Map<String, String>): List<NoteLink> =
    targets.mapNotNull { byTitle[it.lowercase()] }
        .filter { it != fromId }
        .distinct()
        .map { NoteLink(fromId, it) }

/**
 * Все связи заметок разом: и `[[Заголовок]]` из текста, и выбранные руками «предыдущая»
 * и «следующая». В графе они равноправны — это одна и та же мысль «эти две заметки связаны»,
 * и без ручных в графе не появлялась бы только что выбранная заметка.
 *
 * Ссылка на исчезнувшую заметку связью не становится: висячих узлов в графе не бывает.
 */
fun allLinks(notes: List<Note>, wiki: List<NoteLink>): List<NoteLink> {
    val alive = notes.mapTo(HashSet()) { it.id }
    val chosen = notes.flatMap { note ->
        listOf(note.prevId, note.nextId)
            .filter { it.isNotBlank() && it != note.id && it in alive }
            .map { NoteLink(note.id, it) }
    }
    return (wiki + chosen).distinct()
}

/** Внешний адрес прямо в тексте. Без схемы принимаем только `www.` — иначе им станет любая точка. */
private val WEB_LINK = Regex("""(?:https?://|www\.)[^\s<>"]+""", RegexOption.IGNORE_CASE)

/** Адреса сайтов в тексте и где они стоят — чтобы нажимались и в просмотре. */
internal fun webLinks(text: String): List<Pair<String, Int>> = buildList {
    text.eachMatch(WEB_LINK) { add(it.value.withoutTrailingMarks() to it.range.first) }
}

/** Начало адреса со схемой. Точка до двоеточия — не схема, а сайт с портом: `example.com:8080`. */
private val SCHEME = Regex("""^[a-z][a-z0-9+-]*:""", RegexOption.IGNORE_CASE)

/**
 * Адрес и подпись из окна ссылки. Адрес без схемы не открыл бы никто: сайту дописывается `https://`, почте — `mailto:`.
 * Почта и телефон без подписи подписаны собой: голый адрес нажимается в тексте, только если это сайт ([WEB_LINK]).
 */
internal fun typedLink(address: String, label: String): Pair<String, String> {
    val target = when {
        SCHEME.containsMatchIn(address) || '.' !in address -> address
        '@' in address && '/' !in address -> "mailto:$address"
        else -> "https://$address"
    }
    val silent = linkAt(target, 0) == null && LINK_SCHEMES.any { target.startsWith(it, ignoreCase = true) }
    return target to if (label.isBlank() && silent) address else label
}

/** Что нашлось под пальцем: заголовок соседней заметки или адрес наружу. */
data class LinkTarget(val text: String, val external: Boolean)

/**
 * Ссылка, накрывающая позицию [offset] в тексте строки. Отдельно от редактора и без Android:
 * попасть пальцем ровно в скобки `[[…]]` трудно, и границы этого попадания стоит проверять
 * тестом, а не на телефоне.
 */
fun linkAt(text: String, offset: Int): LinkTarget? {
    if (offset < 0) return null
    var found: LinkTarget? = null
    fun covers(match: MatchResult) = found == null && offset in match.range.first..match.range.last + 1
    text.eachMatch(WIKI_LINK) { if (covers(it)) found = LinkTarget(it.groupValues[1].trim(), external = false) }
    text.eachMatch(WEB_LINK) { if (covers(it)) found = LinkTarget(it.value.withoutTrailingMarks(), external = true) }
    return found
}

/**
 * Адрес без знаков препинания в конце предложения. Закрывающая скобка — такой знак, только если её пары
 * в самом адресе нет: в `…/Mercury_(planet)` она часть адреса, а в `(см. https://a.b)` — фразы.
 */
private fun String.withoutTrailingMarks(): String {
    var extra = count { it == ')' } - count { it == '(' }
    return dropLastWhile { it in ".,;:»" || it == ')' && extra-- > 0 }
}

/** Узел графа: заметка и её место на холсте. Координаты в долях от 0 до 1. */
data class GraphNode(val id: String, val title: String, val x: Float, val y: Float, val degree: Int)

/** Готовый к отрисовке граф: узлы с координатами и рёбра как пары индексов в [nodes]. */
data class Graph(val nodes: List<GraphNode>, val edges: List<Pair<Int, Int>>)

/**
 * Раскладка графа связей. Обычная силовая модель: рёбра стягивают, узлы отталкиваются.
 *
 * Стартовые позиции — не случайные, а по окружности с шагом «золотого угла». Это важно:
 * при случайном старте одна и та же заметка прыгала бы по экрану при каждом открытии,
 * а [Math.random] к тому же сделал бы раскладку непроверяемой юнит-тестом.
 *
 * shortcut: O(n²) на каждой итерации. На сотнях заметок это доли секунды — не на главном потоке; если графы
 * вырастут до тысяч узлов, начинать надо с разбиения пространства (Barnes–Hut), а не
 * с уменьшения числа итераций. [onStep] зовётся перед каждой: устаревшую раскладку обрывают исключением.
 */
fun layoutGraph(
    notes: List<NoteTitle>,
    links: List<NoteLink>,
    iterations: Int = 220,
    onStep: () -> Unit = {},
): Graph {
    if (notes.isEmpty()) return Graph(emptyList(), emptyList())
    val index = notes.withIndex().associate { (i, n) -> n.id to i }
    val edges = links.mapNotNull { link ->
        val a = index[link.fromId] ?: return@mapNotNull null
        val b = index[link.toId] ?: return@mapNotNull null
        if (a == b) null else a to b
    }.distinct()

    val size = notes.size
    val xs = FloatArray(size)
    val ys = FloatArray(size)
    // Золотой угол в радианах: точки ложатся по спирали, не сбиваясь в спицы.
    val golden = 2.399963f
    for (i in 0 until size) {
        val radius = sqrt((i + 0.5f) / size)
        xs[i] = 0.5f + radius * 0.45f * cos(golden * i)
        ys[i] = 0.5f + radius * 0.45f * sin(golden * i)
    }

    val degree = IntArray(size)
    edges.forEach { (a, b) -> degree[a]++; degree[b]++ }

    val ideal = 1f / sqrt(size.toFloat())
    var temperature = 0.1f
    val dx = FloatArray(size)
    val dy = FloatArray(size)
    repeat(iterations) {
        onStep()
        java.util.Arrays.fill(dx, 0f)
        java.util.Arrays.fill(dy, 0f)
        for (i in 0 until size) {
            for (j in i + 1 until size) {
                var ox = xs[i] - xs[j]
                var oy = ys[i] - ys[j]
                var dist = hypot(ox, oy)
                if (dist < 1e-4f) {
                    // Слипшиеся узлы разводим детерминированно, а не случайно.
                    ox = ((i - j) % 7 + 1) * 1e-3f
                    oy = ((i + j) % 5 + 1) * 1e-3f
                    dist = hypot(ox, oy)
                }
                val push = ideal * ideal / dist
                val ux = ox / dist * push
                val uy = oy / dist * push
                dx[i] += ux; dy[i] += uy
                dx[j] -= ux; dy[j] -= uy
            }
        }
        edges.forEach { (a, b) ->
            val ox = xs[a] - xs[b]
            val oy = ys[a] - ys[b]
            val dist = hypot(ox, oy).coerceAtLeast(1e-4f)
            val pull = dist * dist / ideal
            val ux = ox / dist * pull
            val uy = oy / dist * pull
            dx[a] -= ux; dy[a] -= uy
            dx[b] += ux; dy[b] += uy
        }
        for (i in 0 until size) {
            val move = hypot(dx[i], dy[i]).coerceAtLeast(1e-6f)
            val step = minOf(move, temperature) / move
            xs[i] = (xs[i] + dx[i] * step).coerceIn(0.04f, 0.96f)
            ys[i] = (ys[i] + dy[i] * step).coerceIn(0.04f, 0.96f)
        }
        // Постепенное охлаждение: сначала крупные перестановки, потом мелкая доводка.
        temperature *= 0.985f
    }

    return Graph(
        notes.mapIndexed { i, note -> GraphNode(note.id, note.title, xs[i], ys[i], degree[i]) },
        edges,
    )
}
