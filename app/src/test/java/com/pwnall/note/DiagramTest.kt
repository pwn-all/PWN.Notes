package com.pwnall.note

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import com.pwnall.note.ui.DiagramLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class DiagramTest {

    @Test
    fun `блок-схема разбирается вместе с подписями и формами`() {
        val diagram = parseDiagram(
            """
            graph TD
                A[Начало] --> B{Готово?}
                B -->|да| C(Конец)
                B -->|нет| A
            """.trimIndent()
        )!!
        assertEquals(listOf("Начало", "Готово?", "Конец"), diagram.nodes.map { it.label })
        assertEquals(NodeShape.DIAMOND, diagram.nodes[1].shape)
        assertEquals(NodeShape.ROUND, diagram.nodes[2].shape)
        assertEquals(listOf("да", "нет"), diagram.edges.drop(1).map { it.label })
        assertEquals(listOf(0, 1, 2), diagram.nodes.map { it.level })
        assertTrue(diagram.vertical)
    }

    @Test
    fun `узлы раскладываются по длине пути`() {
        val diagram = parseDiagram("graph TD\n A --> B\n B --> C")!!
        assertEquals(listOf(0, 1, 2), diagram.nodes.map { it.level })
        assertEquals(3, diagram.levels)
        assertEquals(1, diagram.widest)
    }

    @Test
    fun `ветки одного уровня встают рядом`() {
        val diagram = parseDiagram("graph TD\n A --> B\n A --> C")!!
        assertEquals(listOf(0, 1, 1), diagram.nodes.map { it.level })
        assertEquals(listOf(0, 0, 1), diagram.nodes.map { it.slot })
        assertEquals(2, diagram.widest)
    }

    @Test
    fun `цепочка в одной строке даёт две связи`() {
        val diagram = parseDiagram("flowchart LR\n A --> B --> C")!!
        assertEquals(listOf(0 to 1, 1 to 2), diagram.edges.map { it.from to it.to })
        assertTrue(!diagram.vertical)
    }

    @Test
    fun `пунктирная связь помечена`() {
        val diagram = parseDiagram("graph TD\n A -.-> B")!!
        assertTrue(diagram.edges.single().dashed)
    }

    @Test
    fun `оформление пропускается, а не ломает разбор`() {
        val diagram = parseDiagram(
            """
            graph TD
                %% комментарий
                A --> B
                style A fill:#f9f
                B --> C ;
            """.trimIndent()
        )!!
        assertEquals(listOf("A", "B", "C"), diagram.nodes.map { it.label })
        assertEquals(2, diagram.edges.size)
    }

    @Test
    fun `схема, понятная не вся, показывается кодом`() {
        listOf(
            "A -- да --> B", "A --x B", "A <--> B", "A & B --> C", "A[[Счёт]] --> B", "A:::big --> B", "A --> B; B --> C",
            "A -->", "A --> A", "--> B", "Начало --> Конец",
            "A --- B", "A === B", "A -.- B", "A ---|да| B", "A[(База)] --> B", "A([Этап]) --> B", "A{{Шаг}} --> B",
            "A(()", "A(() => x)", "A((x)", "A((x) --> B",
            "subgraph один\n A --> B\n end", "subgraph\n A --> B\n end",
        ).forEach { lines ->
            assertNull(lines, parseDiagram("graph TD\n C --> D\n $lines"))
        }
    }

    @Test
    fun `с подписи снимаются только рамка и кавычки`() {
        val diagram = parseDiagram(
            """
            graph TD
                A["f(x)"] -->|"[да]"| B((x + [y]))
                B ==> C{x (y)?}
                C --> D[ ""в кавычках"" ]
            """.trimIndent()
        )!!
        assertEquals(listOf("f(x)", "x + [y]", "x (y)?", "\"в кавычках\""), diagram.nodes.map { it.label })
        assertEquals(listOf("[да]", "", ""), diagram.edges.map { it.label })
    }

    @Test
    fun `цикл не зацикливает раскладку`() {
        val diagram = parseDiagram("graph TD\n A --> B\n B --> A")!!
        assertEquals(listOf(0, 1), diagram.nodes.map { it.level })
    }

    /** «Повторить» посреди цепочки возвращает на шаг назад, а не сваливает всё за ним в последний ряд. */
    @Test
    fun `стрелка назад не сдвигает ряды`() {
        val chain = (0 until 20).joinToString(" --> ") { "n$it" }
        val straight = (0 until 20).toList()
        assertEquals(straight, parseDiagram("graph TD\n $chain\n n5 --> n3")!!.nodes.map { it.level })
        assertEquals(straight, parseDiagram("graph LR\n $chain\n n19 --> n0\n n7 --> n2")!!.nodes.map { it.level })
        // Обход в два шага длиннее прямой стрелки: ряд — по нему, в каком бы порядке их ни назвали.
        assertEquals(listOf(0, 2, 1, 3), parseDiagram("graph TD\n A --> B\n A --> C\n C --> B\n B --> D\n D --> A")!!.nodes.map { it.level })
    }

    /** Скрытая чужой рамкой стрелка пропала бы или вышла бы не из того узла: ни одна под чужую не заходит. */
    @Test
    fun `стрелки обходят чужие рамки и друг с другом не сливаются`() {
        val charts = listOf(
            "A --> B{OK?}\n B -->|yes| C\n C --> D\n B -->|no| D",
            "Start --> Check\n Start --> Skip\n Check --> Done\n Check --> Fix\n Fix --> Check",
            "A --> B\n A --> C\n A --> D\n A --> E\n B --> F\n F --> G\n E --> A\n G --> C\n A --> G\n B --> G",
        )
        for (chart in charts) for (way in listOf("TD", "LR")) {
            val diagram = parseDiagram("graph $way\n $chart")!!
            val layout = DiagramLayout(diagram, Size(116f, 46f), Size(14f, 34f), 6f)
            val turns = mutableListOf<Offset>()
            diagram.edges.forEachIndexed { index, edge ->
                val route = layout.route(index)
                if (route.size > 2) turns += route[2]
                val target = layout.centre(edge.to)
                route.zipWithNext { start, end ->
                    for (step in 0..200) {
                        val spot = start + (end - start) * (step / 200f)
                        assertTrue("$chart: $edge за краем", spot.x in 0f..layout.size.width && spot.y in 0f..layout.size.height)
                        diagram.nodes.indices.filter { it != edge.from }.forEach {
                            val off = spot - layout.centre(it)
                            assertFalse("$way $chart: $edge под рамкой $it", abs(off.x) < 57.9f && abs(off.y) < 22.9f)
                        }
                    }
                }
                val tip = route.last() - target
                assertTrue("$edge не дошла до рамки", abs(tip.x) == 58f || abs(tip.y) == 23f)
            }
            assertEquals(turns.size, layout.detours)
            // Своя дорожка у каждого обхода — по обеим осям.
            assertEquals(turns.size, turns.map { it.x }.distinct().size)
            assertEquals(turns.size, turns.map { it.y }.distinct().size)
        }
    }

    /** Наложенные подписи не прочесть: чьё условие у какой стрелки, уже не понять. */
    @Test
    fun `подписи стрелок не ложатся друг на друга и под рамки`() {
        val charts = listOf(
            "A --> B\n B --> C\n C --> D\n A -->|x| C\n A -->|y| D",
            "A --> B --> C --> D\n D -->|a| A\n C -->|b| B",
            "Draft -->|submitted| Review\n Review -->|rejected| Draft",
            "A -->|да| B\n B -->|назад| A\n A -->|мимо| C\n B -->|дальше| C",
            // Две в одну рамку, крест-накрест и две из одной.
            "Start --> A\n Start --> B\n A -->|approved| C\n B -->|free| C\n C --> Start",
            "A --> C\n A -->|x| D\n B -->|y| C",
            "A -->|accepted by bank| B\n A -->|declined| C",
            "A -->|paid by credit card| B\n A -->|paid by bank transfer| C\n A -->|paid in cash| D",
            "A -->|by card today| B\n A -->|by transfer| C\n A -->|in cash only| D\n A -->|not paid| E\n B --> F\n A -->|later| F",
        )
        for (chart in charts) for (way in listOf("TD", "LR")) for (font in listOf(1f, 2f)) {
            val diagram = parseDiagram("graph $way\n $chart")!!
            val gap = Size(if (way == "TD") 14f else 96f, maxOf(34f, 32f * font))
            val layout = DiagramLayout(diagram, Size(116f, 46f), gap, 16f * font, margin = if (way == "TD") 96f else 0f)
            val texts = diagram.edges.map { edge -> edge.label.length.takeIf { it > 0 }?.let { Size(it * 6f, 15f) * font } }
                .mapIndexed { index, text -> text?.copy(width = minOf(text.width, layout.labelWidth(index))) }
            val labels = layout.labels(texts).zip(texts).mapNotNull { (spot, text) -> spot?.let { Rect(it, text!!) } }
            labels.forEachIndexed { index, label ->
                assertTrue("$way $chart: подпись $index за краем", label.left >= 0 && label.right <= layout.size.width && label.bottom <= layout.size.height)
                labels.drop(index + 1).forEach { assertFalse("$way $chart: $label на $it", label.overlaps(it)) }
                diagram.nodes.indices.forEach {
                    assertFalse("$way $chart: $label под рамкой $it", label.overlaps(Rect(layout.centre(it) - Offset(58f, 23f), layout.box)))
                }
            }
        }
    }

    @Test
    fun `чужой вид схемы честно не разбирается`() {
        assertNull(parseDiagram("sequenceDiagram\n Алиса->>Боб: привет"))
        assertNull(parseDiagram("просто текст"))
    }

    @Test(timeout = 2_000)
    fun `огромная схема не разбирается — показывается кодом`() {
        val huge = "graph TD\n" + (0 until 20_000).joinToString("\n") { "n$it-->n${it + 1}" }
        assertNull(parseDiagram(huge))
    }
}
