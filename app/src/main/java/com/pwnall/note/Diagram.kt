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
 * останется кодом, каким и был. Понадобятся — начинать надо с отдельной раскладки под каждый
 * вид схемы, а не с расширения этого разбора.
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

/** Связь: стрелка любого из принятых у mermaid начертаний и подпись к ней. */
private val LINK = Regex("""^\s*(-\.-+>|-\.-+|-{2,}>|-{3,}|={2,}>|={2,})\s*(?:\|([^|]*)\|\s*)?""")

private const val DIAGRAM_MAX_CHARS = 20_000

/** Строки, которые мы честно пропускаем: оформление на раскладку не влияет. */
private val IGNORED = Regex("""^\s*(%%|style\s|classDef\s|class\s|click\s|linkStyle\s|end\b|subgraph\s)""")

/**
 * Разбор блока mermaid. `null` — это не блок-схема, показывать её как схему нечем. Разбор идёт в композиции, на
 * главном потоке, и растёт как узлы × рёбра: схема из ввезённой заметки в сотни килобайт — зависание. Больше
 * [DIAGRAM_MAX_CHARS] знаков на холст всё равно не влезает и показывается кодом.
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
        var rest = line.trim().removeSuffix(";")
        var previous = -1
        while (rest.isNotEmpty()) {
            val node = NODE.find(rest) ?: break
            val id = node.groupValues[1]
            val at = index(id)
            node.groupValues[2].takeIf { it.isNotBlank() }?.let { decoration ->
                labels[id] = decoration.trim('(', ')', '[', ']', '{', '}', '"', ' ')
                shapes[id] = when (decoration.first()) {
                    '{' -> NodeShape.DIAMOND
                    '(' -> NodeShape.ROUND
                    else -> NodeShape.RECT
                }
            }
            rest = rest.removeRange(node.range).trimStart()
            val link = LINK.find(rest)
            if (previous >= 0) {
                // Стрелка запомнена на прошлом шаге: сейчас известен её конец.
                val pending = edges.removeAt(edges.size - 1)
                edges += pending.copy(to = at)
            }
            if (link == null) break
            edges += DiagramEdge(
                from = at,
                to = at,
                label = link.groupValues[2].trim(),
                dashed = link.groupValues[1].startsWith("-."),
            )
            previous = at
            rest = rest.removeRange(link.range).trimStart()
        }
        // Стрелка без второго конца — незаконченная строка, в схему она не идёт.
        edges.lastOrNull()?.takeIf { it.from == it.to }?.let { edges.removeAt(edges.size - 1) }
    }
    if (ids.isEmpty()) return null

    // Уровень — самый длинный путь от начала. Столько же проходов, сколько узлов: цикл в схеме
    // тогда просто упирается в потолок, а не крутится вечно.
    val level = IntArray(ids.size)
    val ceiling = ids.size - 1
    repeat(ids.size) {
        edges.forEach { edge ->
            val next = minOf(level[edge.from] + 1, ceiling)
            if (level[edge.to] < next) level[edge.to] = next
        }
    }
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
        edges = edges.filter { it.from != it.to },
        vertical = vertical,
        levels = (level.maxOrNull() ?: 0) + 1,
        widest = used.values.maxOrNull() ?: 1,
    )
}
