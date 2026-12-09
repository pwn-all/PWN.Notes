package com.pwnall.note

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import com.pwnall.note.ui.Dark
import com.pwnall.note.ui.DarkTags
import com.pwnall.note.ui.Light
import com.pwnall.note.ui.LightTags
import com.pwnall.note.ui.TagColors
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Сторож контраста: любая правка палитры, роняющая её ниже WCAG 2.1, валит сборку.
 * Текст — 4.5:1 (1.4.3), границы и активные элементы управления — 3:1 (1.4.11).
 */
class ContrastTest {

    private fun ratio(a: Color, b: Color): Float {
        val la = a.luminance() + 0.05f
        val lb = b.luminance() + 0.05f
        return maxOf(la, lb) / minOf(la, lb)
    }

    private fun assertContrast(what: String, fg: Color, bg: Color, min: Float) {
        val r = ratio(fg, bg)
        assertTrue("$what: %.2f:1, нужно %.1f:1".format(r, min), r >= min)
    }

    private fun checkScheme(name: String, s: ColorScheme, tags: TagColors) {
        for ((surfaceName, surface) in listOf("background" to s.background, "surface" to s.surface)) {
            val on = if (surfaceName == "background") s.onBackground else s.onSurface
            assertContrast("$name основной текст на $surfaceName", on, surface, 4.5f)
            assertContrast("$name вторичный текст на $surfaceName", s.onSurfaceVariant, surface, 4.5f)
            assertContrast("$name primary как текст на $surfaceName", s.primary, surface, 4.5f)
            assertContrast("$name error на $surfaceName", s.error, surface, 4.5f)
            assertContrast("$name контур элемента на $surfaceName", s.outline, surface, 3.0f)
        }
        assertContrast("$name вторичный на surfaceVariant", s.onSurfaceVariant, s.surfaceVariant, 4.5f)
        // Подложки окон, меню и шторок.
        listOf(
            s.surfaceContainerLowest, s.surfaceContainerLow, s.surfaceContainer,
            s.surfaceContainerHigh, s.surfaceContainerHighest,
        ).forEach { container ->
            assertContrast("$name текст на $container", s.onSurface, container, 4.5f)
            assertContrast("$name вторичный на $container", s.onSurfaceVariant, container, 4.5f)
            assertContrast("$name primary на $container", s.primary, container, 4.5f)
            assertContrast("$name error на $container", s.error, container, 4.5f)
        }
        assertContrast("$name onPrimary на кнопке", s.onPrimary, s.primary, 4.5f)
        assertContrast("$name onPrimaryContainer на контейнере", s.onPrimaryContainer, s.primaryContainer, 4.5f)
        assertContrast("$name primary на primaryContainer", s.primary, s.primaryContainer, 4.5f)

        // Метка читается на собственной полупрозрачной подложке.
        for (tag in tags.palette) {
            for (under in listOf(s.surface, s.background)) {
                val chip = tag.copy(alpha = tags.containerAlpha).compositeOver(under)
                assertContrast("$name чип $tag на $under", tag, chip, 4.5f)
            }
        }

        // Строка патча в истории. Убранная строка красная целиком, добавленная зелёная, и обе
        // лежат на полосе своей же краски — мерить надо на ней, а не на чистой подложке.
        // Изменившееся слово выделено инверсией: той же краской по нему было бы 3:1.
        for (mark in listOf(tags.palette[1], s.error)) {
            val band = mark.copy(alpha = tags.containerAlpha).compositeOver(s.surface)
            assertContrast("$name строка правки на своей полосе", mark, band, 4.5f)
            assertContrast("$name номер строки на полосе", s.onSurface, band, 4.5f)
            assertContrast("$name изменившееся слово в инверсии", s.surface, mark, 4.5f)
        }
    }

    @Test
    fun `светлая тема проходит WCAG`() = checkScheme("светлая", Light, LightTags)

    @Test
    fun `тёмная тема проходит WCAG`() = checkScheme("тёмная", Dark, DarkTags)
}
