package com.pwnall.note

import com.pwnall.note.ui.Day
import com.pwnall.note.ui.SMALL_RESERVE
import com.pwnall.note.ui.START_RESERVE
import com.pwnall.note.ui.clearance
import com.pwnall.note.ui.folderTree
import com.pwnall.note.ui.monthDays
import com.pwnall.note.ui.shiftMonth
import com.pwnall.note.ui.startOfDay
import com.pwnall.note.ui.startOfMonth
import com.pwnall.note.ui.startReserve
import com.pwnall.note.ui.visibleFolders
import com.pwnall.note.vault.Container
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * Правила экранов списка без устройства: границы поиска и фильтра, сетка календаря при любой
 * локали и переходе на летнее время, дерево папок и буквальность присланного текста.
 */
class ScreenLogicTest {
    /** Советы, как включить расшифровку, ведут в раздел настроек: он назван так же, как в самих настройках. */
    @Test
    fun `сообщения о расшифровке называют настоящий раздел настроек`() {
        val files = java.io.File("src/main/res").walkTopDown().filter { it.name == "strings.xml" }.map { it.parentFile!!.name to it.readText() }.toList()
        assertEquals(25, files.size)
        fun String.line(name: String) = Regex("<string name=\"$name\">(.*?)</string>").find(this)!!.groupValues[1]
        val wrong = files.flatMap { (language, text) ->
            listOf("transcription_failed", "file_recognizer_needed_msg").filter { text.line("speech") !in text.line(it) }.map { "$language $it" }
        }
        assertEquals(emptyList<String>(), wrong)
    }


    private fun note(
        title: String = "",
        plain: String = "",
        archived: Boolean = false,
        template: Boolean = false,
        folderId: String = "",
        updatedAt: Long = 1_000,
        blocks: List<Block> = emptyList(),
    ) = Note(
        title = title,
        plain = plain,
        preview = plain.take(400),
        archived = archived,
        template = template,
        folderId = folderId,
        updatedAt = updatedAt,
        body = blocks.encode(),
    )

    private fun titles(all: List<Note>, query: String = "", filter: Filter = Filter()) =
        filterNotes(all, query, filter).map { it.title }

    @Test
    fun `гигабайт под хранилище берётся, только если телефону останется место`() {
        val enough = START_RESERVE + Container.HEADER_BYTES + (64L shl 20)
        assertEquals(listOf(START_RESERVE, SMALL_RESERVE, SMALL_RESERVE), listOf(enough, enough - 1, 0L).map(::startReserve))
    }

    // ------------------------------------------------------------------ поиск и фильтр

    @Test
    fun `запрос обрезается по краям и не зависит от регистра`() {
        val all = listOf(note(title = "Игла"), note(title = "Сено", plain = "тут игла"), note(title = "Пусто"))
        assertEquals(listOf("Игла", "Сено"), titles(all, "  игла  "))
        assertEquals(listOf("Игла", "Сено"), titles(all, "ИГЛА"))
    }

    @Test
    fun `запрос из одних пробелов работает как пустой`() {
        val all = listOf(note(title = "Видна"), note(title = "Вторая"))
        assertEquals(listOf("Видна", "Вторая"), titles(all, "   "))
        assertEquals(listOf("Видна", "Вторая"), titles(all, " \t "))
    }

    @Test
    fun `найденная заметка из архива или шаблон не всплывают в обычном списке`() {
        val archived = note(title = "Игла в архиве", archived = true)
        val template = note(title = "Игла-шаблон", template = true)
        assertEquals(emptyList<String>(), titles(listOf(archived, template), "игла"))
        assertEquals(listOf("Игла в архиве"), titles(listOf(archived, template), "игла", filter = Filter(archived = true)))
    }

    @Test
    fun `запрос и папка сужают выдачу вместе`() {
        val all = listOf(
            note(title = "Игла в f1", folderId = "f1"),
            note(title = "Сено в f1", folderId = "f1"),
            note(title = "Игла в f2", folderId = "f2"),
            note(title = "Игла в корне"),
        )
        assertEquals(listOf("Игла в f1"), titles(all, "игла", filter = Filter(folderId = "f1")))
    }

    @Test
    fun `границы дат включают сам момент правки`() {
        val all = listOf(note(title = "Ровно", updatedAt = 1_000))
        assertEquals(listOf("Ровно"), titles(all, filter = Filter(from = 1_000)))
        assertEquals(listOf("Ровно"), titles(all, filter = Filter(to = 1_000)))
        assertEquals(listOf("Ровно"), titles(all, filter = Filter(from = 1_000, to = 1_000)))
        // Перепутанные границы — пустой промежуток, а не «без границ».
        assertEquals(emptyList<String>(), titles(all, filter = Filter(from = 2_000, to = 1_000)))
    }

    @Test
    fun `код и таблица вместе требуют обоих блоков`() {
        val code = Block(type = BlockType.CODE, html = "x")
        val table = Block(type = BlockType.TABLE, rows = listOf(listOf("a")))
        val all = listOf(note(title = "Только код", blocks = listOf(code)), note(title = "Оба", blocks = listOf(code, table)))
        assertEquals(listOf("Оба"), titles(all, filter = Filter(hasCode = true, hasTable = true)))
    }

    @Test
    fun `вложения защищённой заметки видны по колонке media`() {
        val secret = note(title = "Сейф").copy(encrypted = true, media = "a.enc", body = "шифротекст")
        val blank = note(title = "Пробелы").copy(media = "   ")
        assertEquals(listOf("Сейф"), titles(listOf(secret, blank), filter = Filter(hasAttachment = true)))
    }

    @Test
    fun `метка из пробелов не включает фильтр и ничего не отсекает`() {
        val filter = Filter(tag = "   ")
        assertFalse(filter.active)
        val all = listOf(note(title = "Без метки"), note(title = "С меткой").copy(tag = "дом"))
        assertEquals(listOf("Без метки", "С меткой"), titles(all, filter = filter))
    }

    @Test
    fun `фильтр сохраняет порядок, в котором пришли заметки`() {
        // Порядок задаёт база: закреплённые сверху, дальше свежие. Фильтр его не трогает.
        val all = listOf(note(title = "Закреплена", updatedAt = 10).copy(pinned = true), note(title = "Свежая", updatedAt = 9_000))
        assertEquals(listOf("Закреплена", "Свежая"), titles(all))
        assertEquals(listOf("Свежая", "Закреплена"), titles(all.reversed()))
    }

    // ------------------------------------------------------------------ календарь

    /** Часовой пояс и локаль — глобальные, поэтому каждое изменение возвращается на место. */
    private fun <T> under(zone: String, locale: Locale, block: () -> T): T {
        val oldZone = TimeZone.getDefault()
        val oldLocale = Locale.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone(zone))
            Locale.setDefault(locale)
            return block()
        } finally {
            TimeZone.setDefault(oldZone)
            Locale.setDefault(oldLocale)
        }
    }

    /** Момент по часам пояса [zone]. Месяц — человеческий, с единицы. */
    private fun at(zone: String, year: Int, month: Int, day: Int, hour: Int = 0): Long =
        Calendar.getInstance(TimeZone.getTimeZone(zone)).apply {
            clear()
            set(year, month - 1, day, hour, 0, 0)
        }.timeInMillis

    private fun firstOfMonthIndex(days: List<Day>) = days.indexOfFirst { it.inMonth && it.number == 1 }

    @Test
    fun `февраль начинается с того дня недели, что принят в локали`() {
        val feb = at("UTC", 2026, 2, 15, 12)
        under("UTC", Locale.US) {
            val days = monthDays(startOfMonth(feb))
            assertEquals(Day(at("UTC", 2026, 2, 1), 1, true), days[0])
            assertEquals(28, days.count { it.inMonth })
        }
        under("UTC", Locale.GERMANY) {
            val days = monthDays(startOfMonth(feb))
            assertEquals(Day(at("UTC", 2026, 1, 26), 26, false), days[0])
            assertEquals(6, firstOfMonthIndex(days))
        }
        // В Египте неделя начинается с субботы.
        under("UTC", Locale.forLanguageTag("ar-EG")) {
            val days = monthDays(startOfMonth(feb))
            assertEquals(Day(at("UTC", 2026, 1, 31), 31, false), days[0])
            assertEquals(1, firstOfMonthIndex(days))
        }
    }

    @Test
    fun `переход на летнее время не ломает сетку месяца`() {
        val cases = listOf(
            Triple("Europe/Berlin", 2026, 3),
            Triple("Europe/Berlin", 2026, 10),
            Triple("America/Santiago", 2026, 9),
            Triple("America/Sao_Paulo", 2018, 11),
            // Здесь стрелки переводили в полночь: суток с 00:00 в тот день просто не было.
            Triple("America/Asuncion", 2023, 10),
        )
        for ((zone, year, month) in cases) under(zone, Locale.GERMANY) {
            val days = monthDays(startOfMonth(at(zone, year, month, 15, 12)))
            val starts = days.map { it.start }
            val where = "$zone $year-$month"
            assertEquals(where, 42, starts.toSet().size)
            starts.zipWithNext { a, b -> assertTrue(where, b > a) }
            days.forEach { assertEquals("$where, ${it.number}", it.start, startOfDay(it.start + 12 * HOUR)) }
            // Заметка, правленная в полдень любого дня месяца, попадает в свою клетку.
            val inMonth = days.count { it.inMonth }
            for (day in 1..inMonth) {
                val cell = days.single { it.start == startOfDay(at(zone, year, month, day, 12)) }
                assertEquals("$where, $day", day, cell.number)
                assertTrue("$where, $day", cell.inMonth)
            }
        }
    }

    @Test
    fun `листание месяцев переходит через год`() = under("UTC", Locale.US) {
        assertEquals(at("UTC", 2026, 1, 1), shiftMonth(startOfMonth(at("UTC", 2025, 12, 10)), 1))
        assertEquals(at("UTC", 2025, 12, 1), shiftMonth(startOfMonth(at("UTC", 2026, 1, 10)), -1))
        // От 31 января — в 1 февраля, а не в 28-е: календарь листает от начала месяца.
        assertEquals(at("UTC", 2026, 2, 1), shiftMonth(startOfMonth(at("UTC", 2026, 1, 31, 12)), 1))
    }

    // ------------------------------------------------------------------ папки и присланный текст

    @Test
    fun `соседние папки идут по алфавиту без учёта регистра`() {
        // С учётом регистра вышло бы A, C, b.
        val tree = folderTree(listOf(Folder(id = "b", name = "b"), Folder(id = "A", name = "A"), Folder(id = "C", name = "C")))
        assertEquals(listOf("A", "b", "C"), tree.map { it.first.name })
    }

    @Test
    fun `папки, замкнутые в кольцо, видны в дереве`() {
        val ring = listOf(
            Folder(id = "1", name = "Один", parentId = "2"),
            Folder(id = "2", name = "Два", parentId = "1"),
            Folder(id = "x", name = "Сама себе", parentId = "x"),
        )
        // Из корня до них не дойти, а удалить их можно только в дереве: кольцо рвётся на первой по алфавиту.
        assertEquals(listOf("Два" to 0, "Один" to 1, "Сама себе" to 0), folderTree(ring).map { it.first.name to it.second })
    }

    @Test
    fun `раскрытая несуществующая папка ничего не меняет`() {
        val tree = folderTree(listOf(Folder(id = "1", name = "Работа"), Folder(id = "2", name = "Проекты", parentId = "1")))
        assertEquals(visibleFolders(tree, emptySet()), visibleFolders(tree, setOf("нет такой")))
    }

    @Test
    fun `присланный текст хранится буквально, даже если похож на разметку`() {
        listOf("<b>x</b> & y", "&lt;", "&amp;lt;", "&#60;", "&#x41;", "&nbsp;", "1 < 2 > 0").forEach { s ->
            assertEquals(s, plainOf(listOf(Block(html = escapeHtmlText(s)))))
            assertEquals(s, plainOf(listOf(Block(type = BlockType.AUDIO, transcript = s))))
        }
        val table = Block(type = BlockType.TABLE, rows = listOf(listOf("железо", "<5"), listOf("&#169;", ">10")))
        assertEquals("железо <5 &#169; >10", plainOf(listOf(table)))
    }

    @Test
    fun `пустые и повторные метки схлопываются`() {
        assertEquals(listOf("дом"), "дом,,  , дом".toTagList())
    }

    @Test
    fun `подпись ползунка гаснет до касания и не видна под ним`() {
        // Подпись 100..200, ползунок шириной 60, гаснет на последних 12 px.
        assertEquals(1f, clearance(100f, 200f, 240f, 300f, 12f), 0f)
        assertEquals(0.5f, clearance(100f, 200f, 206f, 266f, 12f), 1e-6f)
        assertEquals("касается — уже не видна", 0f, clearance(100f, 200f, 200f, 260f, 12f), 0f)
        assertEquals("над ней — не видна", 0f, clearance(100f, 200f, 150f, 210f, 12f), 0f)
        assertEquals("с другой стороны — так же", 0.5f, clearance(100f, 200f, 34f, 94f, 12f), 1e-6f)
    }

    private companion object {
        const val HOUR = 60L * 60 * 1000
    }

    /** Окно и шторка Material лишнее обрезают; обёртка его листает — и мимо неё ни одно окно открываться не должно. */
    @Test
    fun `окна и шторки открывает одна обёртка`() {
        val direct = Regex("""\b(?:Basic)?AlertDialog\(|\bModalBottomSheet\(|\bDatePicker\((?!.*verticalScroll)""")
        val found = File("src/main/java").walkTopDown().filter { it.extension == "kt" }
            .flatMap { file -> file.readLines().filter { direct.containsMatchIn(it) }.map { file.name to it.trim() } }
            .toList()
        assertEquals(
            listOf(
                "Popup.kt" to ") = AlertDialog(",
                "Popup.kt" to ") = ModalBottomSheet(onDismissRequest = onDismissRequest, sheetState = sheetState, containerColor = containerColor) {",
            ),
            found,
        )
    }
}
