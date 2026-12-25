package com.pwnall.note

import com.pwnall.note.ui.BOLD
import com.pwnall.note.ui.HIGHLIGHT
import com.pwnall.note.ui.ITALIC
import com.pwnall.note.ui.highlightInk
import com.pwnall.note.ui.inkRgb
import com.pwnall.note.ui.inked
import com.pwnall.note.ui.highlightRgb
import com.pwnall.note.ui.highlighted
import com.pwnall.note.ui.toggleMark
import com.pwnall.note.ui.Painted
import com.pwnall.note.ui.fitTo
import com.pwnall.note.ui.linkHtml
import com.pwnall.note.ui.placeQuestion
import com.pwnall.note.ui.pressureWidth
import com.pwnall.note.ui.moveBlock
import com.pwnall.note.ui.typedRuns
import com.pwnall.note.ui.numberOf
import com.pwnall.note.ui.remindTimeOf
import com.pwnall.note.ui.runMembers
import com.pwnall.note.ui.splitBlock
import com.pwnall.note.ui.Backspace
import com.pwnall.note.ui.applyParagraphs
import com.pwnall.note.ui.backspaceAtStart
import com.pwnall.note.ui.textRuns
import com.pwnall.note.ui.withType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.TimeZone

/** Поведение курсора в блочном редакторе: понижение уровня, склейка пустых строк, нумерация. */
class EditorLogicTest {

    private fun text(html: String = "") = Block(type = BlockType.TEXT, html = html)

    @Test
    fun `перенос строки в нумерованном списке меняет номера`() {
        val blocks = mutableListOf(
            Block(type = BlockType.NUMBER, html = "первый"),
            Block(type = BlockType.NUMBER, html = "второй"),
            Block(type = BlockType.NUMBER, html = "третий"),
        )
        assertEquals(true, moveBlock(blocks, 2, down = false))

        assertEquals(listOf("первый", "третий", "второй"), blocks.map { it.html })
        assertEquals(2, numberOf(blocks, 1))
        assertEquals(3, numberOf(blocks, 2))
    }

    @Test
    fun `за края списка строка не уезжает`() {
        val blocks = mutableListOf(text("одна"), text("две"))
        assertEquals(false, moveBlock(blocks, 0, down = false))
        assertEquals(false, moveBlock(blocks, 1, down = true))
        assertEquals(listOf("одна", "две"), blocks.map { it.html })
    }

    @Test
    fun `правка поля не трогает абзац, который из него ушёл`() {
        val a = text("раз")
        val b = text("два")
        val remembered = listOf(a.id, b.id)

        assertEquals(remembered, runMembers(listOf(a, b), remembered, listOf(a.id)))
        // Второй абзац стал заголовком и живёт в своём поле: запомненный состав стёр бы его.
        assertEquals(listOf(a.id), runMembers(listOf(a, b.withType(BlockType.HEAD)), remembered, listOf(a.id)))
        // И наоборот: к полю присоединился сосед, о котором запомненное не знает.
        assertEquals(remembered, runMembers(listOf(a, b), listOf(a.id), remembered))
        assertEquals(listOf(a.id), runMembers(listOf(a), null, listOf(a.id)))
    }

    @Test
    fun `напоминание ставится на выбранный день в поясе телефона`() {
        val was = TimeZone.getDefault()
        try {
            // Дата из выбора — полночь UTC; к западу от Гринвича это ещё вчера, к востоку — уже утро.
            val day = Instant.parse("2026-03-10T00:00:00Z").toEpochMilli()
            for (zone in listOf("America/Los_Angeles", "UTC", "Asia/Tokyo")) {
                TimeZone.setDefault(TimeZone.getTimeZone(zone))
                val expected = LocalDateTime.of(2026, 3, 10, 9, 5).atZone(ZoneId.of(zone)).toInstant().toEpochMilli()
                assertEquals(zone, expected, remindTimeOf(day, 9, 5))
            }
        } finally {
            TimeZone.setDefault(was)
        }
    }

    @Test
    fun `подряд идущая проза живёт одним полем`() {
        val blocks = listOf(text("раз"), text("два"), text("три"))

        assertEquals(listOf(0..2), textRuns(blocks))
    }

    @Test
    fun `заголовок, список и вложение разрывают прогон`() {
        val blocks = listOf(
            text("раз"),
            Block(type = BlockType.HEAD, html = "шапка"),
            text("два"),
            text("три"),
            Block(type = BlockType.BULLET, html = "пункт"),
            Block(type = BlockType.IMAGE, file = "a.jpg"),
            text("хвост"),
        )

        assertEquals(listOf(0..0, 1..1, 2..3, 4..4, 5..5, 6..6), textRuns(blocks))
    }

    @Test
    fun `разное выравнивание разводит прогоны`() {
        // У поля выравнивание одно на все абзацы, поэтому центрованная строка живёт отдельно.
        val blocks = listOf(text("раз"), text("два").copy(align = Align.CENTER), text("три"))

        assertEquals(listOf(0..0, 1..1, 2..2), textRuns(blocks))
    }

    @Test
    fun `абзацы возвращаются в блоки, сохраняя их идентификаторы`() {
        val run = listOf(text("раз"), text("два"))

        val same = applyParagraphs(run, listOf("раз", "два!"))
        assertEquals(run.map { it.id }, same.map { it.id })
        assertEquals(listOf("раз", "два!"), same.map { it.html })

        // Enter посреди прогона — новый абзац заводится с id, прежние остаются при своих.
        val more = applyParagraphs(run, listOf("раз", "два", "три"))
        assertEquals(3, more.size)
        assertEquals(run.map { it.id }, more.take(2).map { it.id })
        assertEquals(BlockType.TEXT, more[2].type)

        // Абзацы схлопнули в один — лишние блоки уходят, id первого остаётся.
        val less = applyParagraphs(run, listOf("раздва"))
        assertEquals(listOf(run[0].id), less.map { it.id })

        // Поле опустело: остаётся одна пустая строка, а не ноль строк.
        assertEquals(1, applyParagraphs(run, emptyList()).size)
    }

    @Test
    fun `выравнивание нового абзаца берётся от прогона`() {
        val run = listOf(text("раз").copy(align = Align.END))

        assertEquals(Align.END, applyParagraphs(run, listOf("раз", "два"))[1].align)
    }

    @Test
    fun `backspace в начале списка сперва превращает его в обычный текст`() {
        val blocks = listOf(text("шапка"), Block(type = BlockType.BULLET, html = "пункт"))

        assertEquals(Backspace.Demote(1), backspaceAtStart(blocks, 1))
    }

    @Test
    fun `backspace у чек-листа сперва снимает тип, а не склеивает строки`() {
        val blocks = listOf(text(), Block(type = BlockType.CHECK, html = "дело", done = true))

        assertEquals(Backspace.Demote(1), backspaceAtStart(blocks, 1))
    }

    @Test
    fun `пустая строка склеивается с предыдущей, курсор остаётся в её конце`() {
        val blocks = listOf(text("первая"), text())

        assertEquals(
            Backspace.Merge(into = 0, from = 1, html = "первая", caret = 6),
            backspaceAtStart(blocks, 1),
        )
    }

    @Test
    fun `непустая строка склеивается с предыдущей, а не застревает`() {
        // Раньше backspace в начале непустой строки не делал вовсе ничего.
        val blocks = listOf(text("<b>первая</b>"), text("вторая"))

        // Пометки обеих строк переезжают в склейку, курсор встаёт на шов —
        // шесть букв «первой», а не длина её разметки.
        assertEquals(
            Backspace.Merge(into = 0, from = 1, html = "<b>первая</b>вторая", caret = 6),
            backspaceAtStart(blocks, 1),
        )
    }

    @Test
    fun `склейка идёт и с пустой предыдущей строкой`() {
        val blocks = listOf(text(), text("вторая"))

        assertEquals(
            Backspace.Merge(into = 0, from = 1, html = "вторая", caret = 0),
            backspaceAtStart(blocks, 1),
        )
    }

    @Test
    fun `backspace под вложением удаляет вложение, а не строку`() {
        val blocks = listOf(text("шапка"), Block(type = BlockType.IMAGE, file = "a.jpg"), text())

        assertEquals(Backspace.DropPrevious(1), backspaceAtStart(blocks, 2))
    }

    @Test
    fun `непустой текст под вложением остаётся на месте`() {
        // Склеивать буквы с фотографией некуда, и терять их молча тоже нельзя.
        val blocks = listOf(Block(type = BlockType.IMAGE, file = "a.jpg"), text("подпись"))

        assertEquals(Backspace.None, backspaceAtStart(blocks, 1))
    }

    @Test
    fun `backspace в самой первой строке ничего не ломает`() {
        assertEquals(Backspace.None, backspaceAtStart(listOf(text()), 0))
        assertEquals(Backspace.None, backspaceAtStart(listOf(text()), 7))
    }

    @Test
    fun `нумерация считает только подряд идущие пункты`() {
        val n = { html: String -> Block(type = BlockType.NUMBER, html = html) }
        val blocks = listOf(n("раз"), n("два"), text("разрыв"), n("снова раз"), n("снова два"))

        assertEquals(1, numberOf(blocks, 0))
        assertEquals(2, numberOf(blocks, 1))
        assertEquals(1, numberOf(blocks, 3))
        assertEquals(2, numberOf(blocks, 4))
    }

    @Test
    fun `заголовок из меню выделения переводит в него всю строку и повторно снимается`() {
        val line = text("часть строки выделена").copy(type = BlockType.BULLET, done = true)

        val head = line.withType(BlockType.HEAD)
        assertEquals(BlockType.HEAD, head.type)
        assertEquals("часть строки выделена", head.html)
        assertEquals(false, head.done)

        assertEquals(BlockType.TEXT, head.withType(BlockType.HEAD).type)
    }

    @Test
    fun `выравнивание переживает сохранение, у старых заметок оно по умолчанию`() {
        val centered = text("по центру").copy(align = Align.CENTER)
        assertEquals(Align.CENTER, decodeBlocks(listOf(centered).encode()).single().align)

        val stored = """[{"id":"1","type":"TEXT","html":"старая заметка"}]"""
        assertEquals(Align.START, decodeBlocks(stored).single().align)
    }

    @Test
    fun `пометка ложится на дописанное, а не на слово целиком`() {
        // Клавиатура ведёт слово целиком: набрали «л», включили жирный, печатаем «ю» —
        // и в поле приезжает всё слово разом. Прежняя буква обязана остаться обычной.
        val runs = typedRuns("л", "лю", longArrayOf(0), BOLD)

        assertEquals(listOf(Painted(0, 1, 0), Painted(1, 2, BOLD)), runs)
    }

    @Test
    fun `снятая пометка не стирает уже помеченное слово`() {
        // «любовь» набрано жирным, жирный выключили и жмём пробел: слово остаётся жирным,
        // а пробел — нет. Раньше клавиатура переписывала слово, и пометка слетала со всего.
        val marks = LongArray(6) { BOLD }
        val runs = typedRuns("любовь", "любовь ", marks, 0)

        assertEquals(listOf(Painted(0, 6, BOLD), Painted(6, 7, 0)), runs)
    }

    @Test
    fun `буква посреди помеченного слова не сбивает его хвост`() {
        // Курсор в середине жирного слова, жирный выключили, печатаем «X»: неизменными
        // остались и начало, и конец, — пометку теряет только сам новый знак.
        val runs = typedRuns("любовь", "люXбовь", LongArray(6) { BOLD }, 0)

        assertEquals(listOf(Painted(0, 2, BOLD), Painted(2, 3, 0), Painted(3, 7, BOLD)), runs)
    }

    @Test
    fun `набор поверх выделенного берёт текущие пометки, а не прежние`() {
        // Слово выделили и печатают поверх: совпадения в начале нет, и прежним пометкам
        // взяться неоткуда — новый знак получает то, что выбрано в тулбаре сейчас.
        val runs = typedRuns("жирное", "н", LongArray(6) { BOLD }, ITALIC)

        assertEquals(listOf(Painted(0, 1, ITALIC)), runs)
    }

    @Test
    fun `цвет выделения едет в пометке и не сбивается набором`() {
        val red = highlighted(0xFF8A80)
        val yellow = highlighted(HIGHLIGHT_BG)
        // Допечатали в красном — кусок остаётся одним и красным, а не перекрашивается в жёлтый.
        assertEquals(listOf(Painted(0, 3, red)), typedRuns("аб", "абв", longArrayOf(red, red), red))
        assertEquals(
            listOf(Painted(0, 2, red), Painted(2, 3, yellow)),
            typedRuns("аб", "абв", longArrayOf(red, red), yellow),
        )
        // Включают выделение жёлтым, а снимают вместе с цветом: иначе куски не склеятся.
        assertEquals(yellow or BOLD, toggleMark(BOLD, HIGHLIGHT))
        assertEquals(BOLD, toggleMark(red or BOLD, HIGHLIGHT))
        assertEquals(0xFF8A80, highlightRgb(red))
        // Чёрный — тоже цвет, а не «по умолчанию».
        assertEquals(0, highlightRgb(highlighted(0)))
        // Буквы читаются и на светлом, и на тёмном выделении.
        assertEquals(HIGHLIGHT_FG, highlightInk(HIGHLIGHT_BG))
        assertEquals(0xFFFFFF, highlightInk(0x1A237E))
    }

    @Test
    fun `цвет букв живёт рядом с выделением и не мешает ему`() {
        val red = inked(BOLD, 0xE53935)
        assertEquals(0xE53935, inkRgb(red))
        assertNull(inkRgb(BOLD))
        // Чёрный — тоже свой цвет, а не «как у темы».
        assertEquals(0, inkRgb(inked(0, 0)))
        // Сброс возвращает цвет темы и не трогает остальное.
        assertEquals(BOLD, inked(red, null))
        // Выделение включают и снимают поверх цвета букв — цвет остаётся.
        val lit = toggleMark(red, HIGHLIGHT)
        assertEquals(0xE53935, inkRgb(lit))
        assertEquals(HIGHLIGHT_BG, highlightRgb(lit))
        assertEquals(red, toggleMark(lit, HIGHLIGHT))
        // Перепечатка слова цвет не сбивает: кусок остаётся одним и красным.
        assertEquals(listOf(Painted(0, 3, red)), typedRuns("аб", "абв", longArrayOf(red, red), red))
    }

    @Test
    fun `ссылка с текстом становится тегом, без текста — самим адресом`() {
        assertEquals(
            """<a href="https://pwn-all.com">сайт</a>""",
            linkHtml("https://pwn-all.com", "сайт"),
        )
        assertEquals("https://pwn-all.com", linkHtml("https://pwn-all.com", ""))
        // Кавычки и скобки в адресе не должны разломать ни тег, ни текст вокруг него.
        assertEquals(
            """<a href="https://x/?a=1&amp;b=2">a &lt;b&gt;</a>""",
            linkHtml("https://x/?a=1&b=2", "a <b>"),
        )
        assertEquals(
            """<a href="https://x/&quot; onclick=&quot;a">t</a>""",
            linkHtml("https://x/\" onclick=\"a", "t"),
        )
        // Окно ссылки в режиме разметки пишет её этой же записью: скобки и пробел ссылку не ломают.
        val links = listOf(
            "https://a.b/c (d)" to "Отчёт [2025]", "https://a.b/)" to "*а*",
            "tel:+7999" to "tel:+7999", "mailto:a_b@example.com" to "mailto:a_b@example.com",
        )
        for ((address, label) in links) {
            val back = markdownToBlocks(inlineToMarkdown(linkHtml(address, label))).single().html
            assertEquals(linkHtml(address.replace(" ", "%20"), label), back)
        }
        // Слово вплотную за адресом в него не входит, а знак в конце фразы — не слово.
        val site = linkHtml("https://a.b", "https://a.b")
        for (beyond in listOf("，然后", "слово", "<b>слово</b>")) {
            assertEquals("[https://a.b](https://a.b)", inlineToMarkdown(site + beyond).take(26))
        }
        for (beyond in listOf(".", ", и", " слово", "")) assertEquals("https://a.b$beyond", inlineToMarkdown(site + beyond))
        // Адрес сайта нажимается и без скобок.
        assertEquals("https://a.b/c?d=1&e", inlineToMarkdown(linkHtml("https://a.b/c?d=1&e", "https://a.b/c?d=1&e")))
    }

    @Test
    fun `нажим меняет толщину линии, а неизвестный нажим её не трогает`() {
        assertEquals(10f, pressureWidth(10f, 1f), 0.001f)
        assertEquals(7.5f, pressureWidth(10f, 0.5f), 0.001f)
        // Экран без датчика силы отдаёт 0 или NaN — это «нажим неизвестен», а не «еле касается».
        assertEquals(10f, pressureWidth(10f, 0f), 0.001f)
        assertEquals(10f, pressureWidth(10f, Float.NaN), 0.001f)
        // Больше единицы нажим не бывает, даже если так сказала система.
        assertEquals(10f, pressureWidth(10f, 3f), 0.001f)
    }

    @Test
    fun `рисунок с другого экрана ужимается вместе с толщинами и подложкой`() {
        val sketch = Sketch(
            width = 100f,
            height = 100f,
            strokes = listOf(Stroke(width = 8f, points = listOf(0f, 0f, 100f, 100f), widths = listOf(8f, 4f))),
            background = 0xFF112233.toInt(),
        )
        val fitted = sketch.fitTo(50f, 50f)

        assertEquals(listOf(0f, 0f, 50f, 50f), fitted.strokes.single().points)
        assertEquals(listOf(4f, 2f), fitted.strokes.single().widths)
        assertEquals(4f, fitted.strokes.single().width, 0.001f)
        assertEquals(0xFF112233.toInt(), fitted.background)
    }

    @Test
    fun `имя файла экспорта зависит от шифрования`() {
        assertEquals("notes-2026-08-15.zip", exportFileName("2026-08-15", encrypted = false))
        assertEquals("notes-2026-08-15.notes", exportFileName("2026-08-15", encrypted = true))
    }

    @Test fun `Enter перед первым знаком оставляет вид и отметку при тексте`() {
        fun facts(block: Block, vararg pieces: String) = splitBlock(block, pieces.toList()).map { Triple(it.type, it.html, it.done) }
        assertEquals(
            listOf(Triple(BlockType.CHECK, "", false), Triple(BlockType.CHECK, "Buy", true)),
            facts(Block(type = BlockType.CHECK, done = true), "Buy"),
        )
        assertEquals(
            listOf(Triple(BlockType.TEXT, "", false), Triple(BlockType.HEAD, "Title", false)),
            facts(Block(type = BlockType.HEAD), "Title"),
        )
        // Посреди строки и в конце — как прежде: ниже новая строка, у заголовка — текст.
        assertEquals(
            listOf(Triple(BlockType.CHECK, "Bu", true), Triple(BlockType.CHECK, "y", false)),
            facts(Block(type = BlockType.CHECK, html = "Bu", done = true), "y"),
        )
        assertEquals(
            listOf(Triple(BlockType.HEAD, "Title", false), Triple(BlockType.TEXT, "", false)),
            facts(Block(type = BlockType.HEAD, html = "Title"), ""),
        )
        assertEquals(listOf(Triple(BlockType.BULLET, "", false), Triple(BlockType.BULLET, "", false)), facts(Block(type = BlockType.BULLET), ""))
        assertEquals(Align.CENTER, splitBlock(Block(type = BlockType.HEAD, html = "a", align = Align.CENTER), listOf("b"))[1].align)
    }

    @Test
    fun `напоминание по месту обещает работу при закрытом приложении, только когда она включена`() {
        assertEquals(R.string.remind_place_q, placeQuestion(background = true, protected = false))
        assertEquals(R.string.remind_place_q_protected, placeQuestion(background = true, protected = true))
        assertEquals(R.string.remind_place_q_open, placeQuestion(background = false, protected = false))
        assertEquals(R.string.remind_place_q_open, placeQuestion(background = false, protected = true))
    }
}
