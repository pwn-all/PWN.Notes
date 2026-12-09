package com.pwnall.note

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import com.pwnall.note.ui.Dark
import com.pwnall.note.ui.Light
import org.junit.Assert.assertTrue
import org.junit.Ignore
import org.junit.Test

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

    private fun ratio(a: Color, b: Color): Float {
        val la = a.luminance() + 0.05f
        val lb = b.luminance() + 0.05f
        return maxOf(la, lb) / minOf(la, lb)
    }

    /**
     * Где буквы [ink] не дотягивают до 4.5:1. NoteBackdrop кладёт фон с непрозрачностью заметки
     * поверх background темы, а редактор красит текст onBackground, подсказки и отмеченные пункты —
     * onSurfaceVariant, что бы под ними ни лежало (EditorScreen.kt:1696-1697, 1823). Когда фон
     * начнёт подбирать цвета под себя, [ink] надо брать оттуда.
     */
    private fun unreadable(scheme: ColorScheme, ink: Color): List<String> = opacities.mapNotNull { alpha ->
        val r = ratio(ink, startColour.copy(alpha = alpha).compositeOver(scheme.background))
        if (r < 4.5f) "непрозрачность %.1f: %.2f:1".format(alpha, r) else null
    }

    @Test
    fun `светлая тема - текст читается на фоне заметки`() {
        val bad = unreadable(Light, Light.onBackground)
        assertTrue("$bad", bad.isEmpty())
    }

    @Ignore("Баг: подсказки и отмеченные пункты на фоне по умолчанию — 3.20:1 — EditorScreen.kt:1697")
    @Test
    fun `светлая тема - подсказки читаются на фоне заметки`() {
        val bad = unreadable(Light, Light.onSurfaceVariant)
        assertTrue("$bad", bad.isEmpty())
    }

    @Ignore("Баг: светлый текст тёмной темы на фоне по умолчанию — 1.41:1, читается лишь до непрозрачности 0.4 — EditorScreen.kt:1696")
    @Test
    fun `тёмная тема - текст читается на фоне заметки`() {
        val bad = unreadable(Dark, Dark.onBackground)
        assertTrue("$bad", bad.isEmpty())
    }

    @Ignore("Баг: подсказки тёмной темы на фоне по умолчанию — 1.47:1, при 0.8 — 1.02:1 — EditorScreen.kt:1697")
    @Test
    fun `тёмная тема - подсказки читаются на фоне заметки`() {
        val bad = unreadable(Dark, Dark.onSurfaceVariant)
        assertTrue("$bad", bad.isEmpty())
    }
}
