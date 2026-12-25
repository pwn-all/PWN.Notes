package com.pwnall.note

/**
 * Схемы Mermaid без Mermaid.
 *
 * Сам mermaid.js — это три мегабайта скриптов и WebView вокруг каждой картинки; в приложении,
 * которое целиком весит три мегабайта и не просит `INTERNET`, ему места нет. Поэтому здесь
 * разбирается тот поддиалект, ради которого схемы в заметках и рисуют: блок-схема
 * `graph`/`flowchart` со стрелками между узлами.
 *
 * shortcut: раскладка «по слоям» — уровень узла это самый длинный путь до него от начала.
 * Ни `sequenceDiagram`, ни `classDiagram`, ни `gantt`, ни `subgraph` не разбираются: такой блок
 * останется кодом, каким и был, — как и блок-схема, в которой непонятна хоть часть строки. Понадобятся —
 * начинать надо с отдельной раскладки под каждый вид схемы, а не с расширения этого разбора.
 */

/** Форма узла: `[текст]`, `(текст)` и `{текст}` у mermaid значат разное. */
enum class NodeShape { RECT, ROUND, DIAMOND }

/** Узел схемы: уровень — это ряд сверху вниз, место — номер в ряду. */
data class DiagramNode(
    val id: String,
    val label: String,
    val shape: NodeShape,
    val level: Int = 0,
    val slot: Int = 0,
)

/** Стрелка между узлами: индексы в [Diagram.nodes]. */
data class DiagramEdge(val from: Int, val to: Int, val label: String = "", val dashed: Boolean = false)

/** Разобранная схема: узлы уже разложены по рядам. */
data class Diagram(
    val nodes: List<DiagramNode>,
    val edges: List<DiagramEdge>,
    /** `TD`, `TB` и `BT` рисуются сверху вниз, `LR` и `RL` — слева направо. */
    val vertical: Boolean,
    /** Сколько рядов и сколько узлов в самом широком из них. */
    val levels: Int,
    val widest: Int,
)

private val HEADER =
    Regex("""^\s*(?:graph|flowchart)\s+(?:(TB|TD|BT|LR|RL)\s*)?(?:;\s*)?$""", RegexOption.IGNORE_CASE)

/** Узел: имя и необязательная подпись в скобках, форма которых задаёт вид рамки. */
private val NODE = Regex("""^([A-Za-z0-9_]+)\s*(\(\([^)]*\)\)|\[[^\]]*]|\([^)]*\)|\{[^}]*\})?""")

/** Связь: стрелка и подпись к ней. Линий без острия (`---`, `===`, `-.-`) здесь нет: стрелкой они бы соврали. */
private val LINK = Regex("""^\s*(-\.-+>|-{2,}>|={2,}>)\s*(?:\|([^|]*)\|\s*)?""")

/** С этих знаков в рамке начинается другая фигура: `[(база)]`, `([этап])`, `[/ввод/]`. Подпись с ними берут в кавычки. */
private const val FRAMES = "([{/\\"

/** Подпись без пробелов по краям и одной пары кавычек. */
private fun labelText(text: String): String = text.trim().removeSurrounding("\"")

private const val DIAGRAM_MAX_CHARS = 20_000

/** Строки, которые мы честно пропускаем: оформление на раскладку не влияет. */
private val IGNORED = Regex("""^\s*(%%|style\s|classDef\s|class\s|click\s|linkStyle\s)""")

/** Группу узлов нарисовать нечем. */
private val SUBGRAPH = Regex("""^\s*subgraph\b""")

/**
 * Разбор блока mermaid. `null` — это не блок-схема или не вся она понятна: картинка без стрелки или узла соврала бы, код
 * не соврёт. Разбор идёт в композиции, на главном потоке, и растёт как узлы × рёбра: схема из ввезённой заметки в сотни
 * килобайт — зависание. Больше [DIAGRAM_MAX_CHARS] знаков на холст всё равно не влезает и показывается кодом.
 */
fun parseDiagram(text: String): Diagram? {
    if (text.length > DIAGRAM_MAX_CHARS) return null
    val lines = text.replace("\r\n", "\n").split('\n')
    val head = lines.firstOrNull { it.isNotBlank() } ?: return null
    val direction = HEADER.find(head)?.groupValues?.get(1)?.uppercase() ?: return null
    val vertical = direction != "LR" && direction != "RL"

    val ids = mutableListOf<String>()
    val labels = mutableMapOf<String, String>()
    val shapes = mutableMapOf<String, NodeShape>()
    val edges = mutableListOf<DiagramEdge>()

    fun index(id: String): Int {
        val at = ids.indexOf(id)
        if (at >= 0) return at
        ids += id
        return ids.size - 1
    }

    lines.drop(lines.indexOf(head) + 1).forEach { line ->
        if (line.isBlank() || IGNORED.containsMatchIn(line)) return@forEach
        if (SUBGRAPH.containsMatchIn(line)) return null
        var rest = line.trim().removeSuffix(";").trimEnd()
        var previous = -1
        var link: MatchResult? = null
        do {
            val node = NODE.find(rest) ?: return null
            val id = node.groupValues[1]
            val at = index(id)
            node.groupValues[2].takeIf { it.isNotBlank() }?.let { decoration ->
                // Двойная рамка — двойная с обеих сторон: у `(()` закрыта одна, и вторая скобка — уже текст.
                val frame = if (decoration.startsWith("((") && decoration.endsWith("))")) 2 else 1
                val inner = decoration.substring(frame, decoration.length - frame)
                if (inner.trim().firstOrNull()?.let { it in FRAMES } == true) return null
                labels[id] = labelText(inner)
                shapes[id] = when (decoration.first()) {
                    '{' -> NodeShape.DIAMOND
                    '(' -> NodeShape.ROUND
                    else -> NodeShape.RECT
                }
            }
            link?.let {
                // Стрелку узла на самого себя нарисовать нечем.
                if (at == previous) return null
                edges += DiagramEdge(previous, at, labelText(it.groupValues[2]), dashed = it.groupValues[1].startsWith("-."))
            }
            previous = at
            rest = rest.removeRange(node.range).trimStart()
            link = LINK.find(rest)?.also { rest = rest.removeRange(it.range).trimStart() }
        } while (link != null)
        if (rest.isNotEmpty()) return null
    }
    if (ids.isEmpty()) return null

    val level = levels(ids.size, edges)
    val slots = IntArray(ids.size)
    val used = mutableMapOf<Int, Int>()
    ids.indices.forEach { i ->
        val row = level[i]
        slots[i] = used.getOrDefault(row, 0)
        used[row] = slots[i] + 1
    }
    val nodes = ids.mapIndexed { i, id ->
        DiagramNode(
            id = id,
            label = labels[id] ?: id,
            shape = shapes[id] ?: NodeShape.RECT,
            level = level[i],
            slot = slots[i],
        )
    }
    return Diagram(
        nodes = nodes,
        edges = edges,
        vertical = vertical,
        levels = (level.maxOrNull() ?: 0) + 1,
        widest = used.values.maxOrNull() ?: 1,
    )
}

/**
 * Уровень узла — самый длинный путь до него от начала. Стрелка назад, к узлу, через который сюда и пришли, в счёт не идёт:
 * с ней всё за циклом уезжало бы в последний ряд. Обход вглубь — без рекурсии: цепочка бывает в тысячи узлов.
 */
private fun levels(nodes: Int, edges: List<DiagramEdge>): IntArray {
    val out = edges.groupBy { it.from }
    val next = IntArray(nodes)
    val entered = BooleanArray(nodes)
    val left = BooleanArray(nodes)
    val forward = mutableListOf<DiagramEdge>()
    // Узел встаёт сюда после всех, кто за ним: с конца это порядок, где начало стрелки раньше её острия.
    val done = mutableListOf<Int>()
    for (start in 0 until nodes) {
        if (entered[start]) continue
        entered[start] = true
        val path = mutableListOf(start)
        while (path.isNotEmpty()) {
            val at = path.last()
            val edge = out[at]?.getOrNull(next[at]++)
            if (edge == null) {
                left[at] = true
                done += at
                path.removeAt(path.lastIndex)
            } else if (!entered[edge.to] || left[edge.to]) {
                forward += edge
                if (!entered[edge.to]) {
                    entered[edge.to] = true
                    path += edge.to
                }
            }
        }
    }
    val level = IntArray(nodes)
    val ahead = forward.groupBy { it.from }
    done.asReversed().forEach { at -> ahead[at]?.forEach { level[it.to] = maxOf(level[it.to], level[at] + 1) } }
    return level
}
