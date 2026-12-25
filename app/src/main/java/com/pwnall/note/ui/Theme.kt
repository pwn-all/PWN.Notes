package com.pwnall.note.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Все пары цветов проверены по WCAG 2.1: текст ≥ 4.5:1, границы и активные элементы
 * управления ≥ 3:1 (1.4.3 и 1.4.11). Дублирующая проверка живёт в `ContrastTest`.
 */
internal val Light = lightColorScheme(
    primary = Color(0xFF4F46E5),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE9E6FF),
    onPrimaryContainer = Color(0xFF241C7A),
    secondary = Color(0xFF57556F),
    onSecondary = Color.White,
    background = Color(0xFFF6F6FA),
    onBackground = Color(0xFF15151C),
    surface = Color.White,
    onSurface = Color(0xFF15151C),
    surfaceVariant = Color(0xFFF0F0F5),
    onSurfaceVariant = Color(0xFF6A6A80),
    // outline участвует в контурах элементов управления, поэтому держит 3:1
    outline = Color(0xFF6A6A80),
    outlineVariant = Color(0xFFE8E8EF),
    error = Color(0xFFC62828),
    onError = Color.White,
    // Окна, меню и шторки берут подложку отсюда; без этих ролей Material подставил бы свою сиреневую.
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFFAFAFD),
    surfaceContainer = Color(0xFFF4F4F8),
    surfaceContainerHigh = Color(0xFFF0F0F5),
    surfaceContainerHighest = Color(0xFFEEEEF3),
)

internal val Dark = darkColorScheme(
    primary = Color(0xFF9B95FF),
    onPrimary = Color(0xFF15104A),
    primaryContainer = Color(0xFF2E2A63),
    onPrimaryContainer = Color(0xFFE1DEFF),
    secondary = Color(0xFFB6B3D0),
    onSecondary = Color(0xFF1E1D2C),
    background = Color(0xFF101014),
    onBackground = Color(0xFFEDEDF2),
    surface = Color(0xFF191920),
    onSurface = Color(0xFFEDEDF2),
    surfaceVariant = Color(0xFF23232C),
    onSurfaceVariant = Color(0xFFA5A5B8),
    outline = Color(0xFFA5A5B8),
    outlineVariant = Color(0xFF2A2A34),
    error = Color(0xFFFF8A80),
    onError = Color(0xFF3B0906),
    surfaceContainerLowest = Color(0xFF0C0C10),
    surfaceContainerLow = Color(0xFF15151B),
    surfaceContainer = Color(0xFF191920),
    surfaceContainerHigh = Color(0xFF1F1F27),
    surfaceContainerHighest = Color(0xFF23232C),
)

/** Цвета меток задаются отдельно: они должны читаться на своей же подложке в обеих темах. */
@Immutable
data class TagColors(val palette: List<Color>, val containerAlpha: Float)

internal val LightTags = TagColors(
    listOf(
        Color(0xFF4338CA), Color(0xFF166534), Color(0xFF9A3412),
        Color(0xFF155E75), Color(0xFF86198F), Color(0xFF92400E),
    ),
    containerAlpha = 0.12f,
)

internal val DarkTags = TagColors(
    listOf(
        Color(0xFFB4AEFF), Color(0xFF7EE0A5), Color(0xFFFFB088),
        Color(0xFF7FD8EE), Color(0xFFF0A6F5), Color(0xFFF5C563),
    ),
    containerAlpha = 0.22f,
)

/**
 * Цвета подсветки кода. Как и метки, они заданы отдельно от схемы Material: подсветка обязана
 * читаться на своей подложке (`surfaceVariant`) в обеих темах, и это проверяет `ContrastTest`.
 */
@Immutable
data class CodeSyntaxColors(
    val keyword: Color,
    val type: Color,
    val string: Color,
    val comment: Color,
    val number: Color,
    val meta: Color,
)

internal val LightCode = CodeSyntaxColors(
    keyword = Color(0xFF7C3AED),
    type = Color(0xFF0F766E),
    string = Color(0xFF166534),
    comment = Color(0xFF5B6472),
    number = Color(0xFF9A3412),
    meta = Color(0xFFA21CAF),
)

internal val DarkCode = CodeSyntaxColors(
    keyword = Color(0xFFC4B5FD),
    type = Color(0xFF7FD8CD),
    string = Color(0xFF9BE3B4),
    comment = Color(0xFFA5AEBD),
    number = Color(0xFFFFB088),
    meta = Color(0xFFF0A6F5),
)

/**
 * Палитра вывода git в истории заметки: те же роли, что у `color.diff.*` и `color.decorate.*`.
 *
 * Ни одного нового цвета: каждое поле — уже проверенная роль схемы или ячейка палитры меток.
 * Совпадение не случайное — у git словарь из жёлтого, голубого, зелёного и красного, и ровно
 * они в палитре есть. Правка палитры двигает эту таблицу за собой, а `ContrastTest` берёт
 * `LightGit` и `DarkGit` напрямую.
 */
@Immutable
data class GitColors(
    /** Хэш и скобки украшения — жёлтый `color.diff.commit`. */
    val commit: Color,
    /** `HEAD` — голубой `color.decorate.head`, жирным. */
    val head: Color,
    /** Имя ветки — зелёный `color.decorate.branch`, жирным. */
    val branch: Color,
    /** `diff --git`, `index`, `---`, `+++` — `color.diff.meta`, жирным. */
    val meta: Color,
    /** `@@ … @@` — голубой `color.diff.frag`. */
    val frag: Color,
    /** Пришедшее: знак «+», его доля полоски, заливка строки. */
    val added: Color,
    /** Ушедшее: знак «−», его доля полоски, заливка строки. */
    val removed: Color,
    /** Неизменные строки, номера, пути, даты — `color.diff.context`. */
    val muted: Color,
    /** Узел графа. У git «*» — единственный знак, который он не красит никогда. */
    val node: Color,
    /** Рельс графа и черта гуттера: это структура, поэтому 3:1, а не невидимый outlineVariant. */
    val rail: Color,
)

internal val LightGit = GitColors(
    commit = LightTags.palette[5],
    head = Light.primary,
    branch = LightTags.palette[1],
    meta = Light.onSurface,
    frag = LightTags.palette[3],
    added = LightTags.palette[1],
    removed = Light.error,
    muted = Light.onSurfaceVariant,
    node = Light.onSurface,
    rail = Light.outline,
)

internal val DarkGit = GitColors(
    commit = DarkTags.palette[5],
    head = Dark.primary,
    branch = DarkTags.palette[1],
    meta = Dark.onSurface,
    frag = DarkTags.palette[3],
    added = DarkTags.palette[1],
    removed = Dark.error,
    muted = Dark.onSurfaceVariant,
    node = Dark.onSurface,
    rail = Dark.outline,
)

val LocalCodeColors = staticCompositionLocalOf { LightCode }

val LocalTagColors = staticCompositionLocalOf { LightTags }

val LocalGitColors = staticCompositionLocalOf { LightGit }

/** Один и тот же текст метки всегда получает один и тот же цвет. */
@Composable
@ReadOnlyComposable
fun tagColor(tag: String): Color {
    val palette = LocalTagColors.current.palette
    return palette[(tag.hashCode().toUInt() % palette.size.toUInt()).toInt()]
}

/** Минимальная область нажатия по Material и WCAG 2.5.5. */
val TOUCH_TARGET = 48.dp

/**
 * Сколько от окна оставлять тому, где набирают ([TallScreen]): строке с подписью. Больше нельзя — над клавиатурой обычного
 * телефона столько бывает и так, и панель под текстом ушла бы под неё.
 */
val LEAST_FORM = 120.dp

/** Высота главной кнопки экрана — средняя кнопка Material 3 Expressive; форма у неё своя, полностью скруглённая. */
val BUTTON_HEIGHT = 56.dp

/**
 * Высота строки чек-листа. 48.dp растягивали список вдвое: между отметками зияла пустая полоса,
 * хотя текст рядом занимает 24. Ширина остаётся 48, так что палец промахивается только по
 * вертикали и попадает в соседнюю строку того же списка — не в другой элемент.
 * shortcut: это WCAG 2.5.8 (24×24, AA), а не 2.5.5 (48×48, AAA) — осознанный размен на плотность.
 */
val CHECK_TARGET = 24.dp

/**
 * Кнопка нижнего тулбара и просвет между кнопками. Кнопок там два десятка, они идут подряд
 * и в них попадают вслепую, не глядя вниз, — поэтому и цель, и просвет на 15% больше обычных
 * (48 → 55, а видимый зазор между значками 26 → 30).
 */
val TOOL_TARGET = 55.dp
val TOOL_GAP = 4.dp

/** Значок и буква на кнопке тулбара — те же +15% к обычным 22.dp и 19.sp. */
val TOOL_ICON = 25.dp
val TOOL_GLYPH = 22.sp

@Composable
fun NotesTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    androidx.compose.runtime.CompositionLocalProvider(
        LocalTagColors provides if (dark) DarkTags else LightTags,
        LocalCodeColors provides if (dark) DarkCode else LightCode,
        LocalGitColors provides if (dark) DarkGit else LightGit,
    ) {
        val scheme = if (dark) Dark else Light
        // Текст без своего цвета — цвета текста темы, а не чёрный по умолчанию: в тёмной теме он пропадал.
        MaterialTheme(colorScheme = scheme) {
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.material3.LocalContentColor provides scheme.onBackground,
                content = content,
            )
        }
    }
}
