package com.pwnall.note

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import com.pwnall.note.ui.Dark
import com.pwnall.note.ui.Light
import com.pwnall.note.ui.hintInk
import com.pwnall.note.ui.ink
import com.pwnall.note.ui.textInk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Свой фон заметки: текст редактора и подсказки читаются (WCAG 1.4.3, 4.5:1) на фоне, который
 * ставится при включении, в обеих темах и при любом положении ползунка непрозрачности.
 */
class NoteBackgroundContrastTest {

    /** BG_START из Background.kt: он private, а копия не заметила бы смены цвета. */
    private val startColour = Color(
        Class.forName("com.pwnall.note.ui.BackgroundKt").getDeclaredField("BG_START")
            .apply { setAccessible(true) }.getInt(null),
    )

    /** Ползунок непрозрачности (Background.kt) и значение новой заметки. */
    private val opacities = ((1..10).map { it / 10f } + Note().bgOpacity).distinct()

    /** Цвет при включении и другие, что можно выбрать: тёмный, светлый и средней яркости. */
    private val colours = listOf(startColour, Color.Black, Color.White, Color(0xFF757575), Color(0xFFE53935))

    private fun ratio(a: Color, b: Color): Float {
        val la = a.luminance() + 0.05f
        val lb = b.luminance() + 0.05f
        return maxOf(la, lb) / minOf(la, lb)
    }

    /**
     * Где буквы [ink] не дотягивают до 4.5:1. NoteBackdrop кладёт фон с непрозрачностью заметки
     * поверх background темы, а цвет текста и подсказок редактор берёт под этот фон ([textInk], [hintInk]).
     */
    private fun unreadable(scheme: ColorScheme, ink: Note.(ColorScheme) -> Color): List<String> =
        colours.flatMap { colour ->
            opacities.mapNotNull { alpha ->
                val note = Note(bgColour = colour.toArgb(), bgOpacity = alpha)
                val r = ratio(note.ink(scheme), colour.copy(alpha = alpha).compositeOver(scheme.background))
                if (r < 4.5f) "%06X, непрозрачность %.1f: %.2f:1".format(colour.toArgb() and 0xFFFFFF, alpha, r) else null
            }
        }

    @Test
    fun `светлая тема - текст читается на фоне заметки`() {
        val bad = unreadable(Light) { textInk(it) }
        assertTrue("$bad", bad.isEmpty())
    }

    @Test
    fun `светлая тема - подсказки читаются на фоне заметки`() {
        val bad = unreadable(Light) { hintInk(it) }
        assertTrue("$bad", bad.isEmpty())
    }

    @Test
    fun `тёмная тема - текст читается на фоне заметки`() {
        val bad = unreadable(Dark) { textInk(it) }
        assertTrue("$bad", bad.isEmpty())
    }

    @Test
    fun `тёмная тема - подсказки читаются на фоне заметки`() {
        val bad = unreadable(Dark) { hintInk(it) }
        assertTrue("$bad", bad.isEmpty())
    }

    /** Ссылки, действия и сообщения об ошибке без своей подложки: похожие заметки, таблица, сноски, чтение снимка. */
    @Test
    fun `цвета ссылок и ошибок читаются на фоне заметки в обеих темах`() {
        for (scheme in listOf(Light, Dark)) for (wanted in listOf(scheme.primary, scheme.error)) {
            val bad = unreadable(scheme) { ink(wanted, it) }
            assertTrue("$bad", bad.isEmpty())
        }
    }

    /**
     * Блоки редактора, которые рисуют текст прямо на фоне заметки, берут приглушённый цвет и цвет действий через
     * [com.pwnall.note.ui.LocalNoteInk]: сам цвет темы на своём фоне заметки не читается.
     */
    @Test
    fun `тексты без подложки не берут цвет темы напрямую`() {
        val ui = File("src/main/java/com/pwnall/note/ui")
        val texts = mapOf(
            "EditorScreen.kt" to listOf("R.string.similar_notes", "hit.note.title", "R.string.suggest_tag"),
            "CodeTableBlocks.kt" to listOf("R.string.block_table)", "R.string.table_shown", "stringResource(label),\n        fontSize = 12.sp"),
            "Media.kt" to listOf("R.string.ocr_running", "R.string.ocr_failed"),
            "ListScreen.kt" to listOf("R.string.ocr_search_progress"),
        )
        val direct = texts.flatMap { (file, marks) ->
            val code = File(ui, file).readText()
            marks.filter { mark ->
                val colour = code.substring(code.indexOf(mark).also { assertTrue("$file: $mark", it >= 0) }).substringAfter("color = ")
                colour.startsWith("MaterialTheme.")
            }.map { "$file: $it" }
        }
        assertEquals(emptyList<String>(), direct)
    }

    @Test
    fun `без своего фона и на снимке цвета остаются цветами темы`() {
        for (note in listOf(null, Note(), Note(bgColour = 1, bgPhoto = "a.jpg"))) {
            assertEquals(Dark.primary, note.ink(Dark.primary, Dark))
            assertEquals(Dark.onBackground to Dark.onSurfaceVariant, note.textInk(Dark) to note.hintInk(Dark))
        }
    }
}
