package com.pwnall.note

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.LayoutDirection
import androidx.compose.ui.test.Locales
import androidx.compose.ui.test.WindowInsets
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.then
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.core.content.edit
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.pwnall.note.ui.CalendarScreen
import com.pwnall.note.ui.ColourPicker
import com.pwnall.note.ui.CreateSecureNoteScreen
import com.pwnall.note.ui.EditorScreen
import com.pwnall.note.ui.FoldersScreen
import com.pwnall.note.ui.GraphScreen
import com.pwnall.note.ui.ListScreen
import com.pwnall.note.ui.NotesTheme
import com.pwnall.note.ui.SettingsScreen
import com.pwnall.note.ui.StartScreen
import com.pwnall.note.ui.SyncScreen
import com.pwnall.note.ui.TemplatesScreen
import com.pwnall.note.ui.TopSheet
import com.pwnall.note.ui.TrashScreen
import com.pwnall.note.ui.UnlockNoteScreen
import com.pwnall.note.ui.VaultLockScreen
import com.pwnall.note.ui.VaultSetupScreen
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Доступность: у каждой кнопки есть имя для TalkBack, справа налево стрелки смотрят куда надо,
 * а при крупном шрифте текст не обрезан и вход в приложение остаётся нажимаемым.
 */
@RunWith(AndroidJUnit4::class)
class AccessibilityTest {

    @get:Rule
    val compose = createEmptyComposeRule()

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val db = Db.get(context)
    private var scenario: ActivityScenario<*>? = null

    private fun text(id: Int) = context.getString(id)

    @Before
    fun startClean() {
        context.getSharedPreferences("notes", Context.MODE_PRIVATE).edit {
            clear()
            putBoolean("onboarded", true)
        }
        runBlocking { db.clearAllTables() }
        File(context.filesDir, "media").deleteRecursively()
    }

    @After
    fun cleanup() {
        scenario?.close()
        runBlocking { db.clearAllTables() }
    }

    // ------------------------------------------------------------------ помощники

    /** Один экран в пустом окне, в теме приложения. Прежнее окно закрывается. */
    private fun show(content: @Composable () -> Unit) {
        scenario?.close()
        scenario = ActivityScenario.launch(ComponentActivity::class.java).also {
            it.onActivity { activity -> activity.setContent { NotesTheme { content() } } }
        }
        compose.waitForIdle()
    }

    private fun has(matcher: SemanticsMatcher) = compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()

    private fun await(matcher: SemanticsMatcher) = compose.waitUntil(15_000) { has(matcher) }

    private fun card(title: String) = hasContentDescription(title, substring = true)

    private fun back() = compose.onNodeWithContentDescription(text(R.string.back)).performClick()

    private fun seed() = runBlocking {
        db.notes().put(
            Note(
                title = "Покупки",
                body = listOf(Block(html = "список"), Block(type = BlockType.CHECK, html = "молоко")).encode(),
                preview = "список молоко",
                tag = "дом",
            )
        )
        db.notes().put(Note(title = "Отчёт", body = listOf(Block(html = "квартал")).encode(), preview = "квартал", tag = "работа"))
    }

    /** Кнопки, которым TalkBack не может дать имени: ни описания, ни текста — одно «кнопка». */
    private fun assertEveryButtonNamed(where: String) {
        val nameless = compose.onAllNodes(hasClickAction()).fetchSemanticsNodes().filter { node ->
            val config = node.config
            config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().all { it.isBlank() } &&
                config.getOrNull(SemanticsProperties.Text).orEmpty().all { it.text.isBlank() } &&
                config.getOrNull(SemanticsProperties.EditableText)?.text.isNullOrBlank()
        }
        assertTrue(
            "$where: без имени — " + nameless.joinToString {
                "${it.config.getOrNull(SemanticsProperties.Role) ?: "без роли"} ${it.boundsInRoot}"
            },
            nameless.isEmpty(),
        )
    }

    /** Тексты, которым не хватило высоты: их обрезало контейнером или лишними строками. */
    private fun clippedTexts(): List<String> {
        val nodes = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true)
            .fetchSemanticsNodes()
        return compose.runOnIdle {
            nodes.mapNotNull { node ->
                val layout = mutableListOf<TextLayoutResult>()
                node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layout)
                layout.firstOrNull()?.takeIf { it.didOverflowHeight }?.let {
                    "«${it.layoutInput.text}»: нужно ${it.multiParagraph.height.roundToInt()} px, есть ${it.size.height} px"
                }
            }
        }
    }

    private fun localized(tag: String, id: Int): String {
        val config = Configuration(context.resources.configuration).apply { setLocale(Locale.forLanguageTag(tag)) }
        return context.createConfigurationContext(config).getString(id)
    }

    // ------------------------------------------------------------------ имена кнопок

    @Test
    fun экраны_замка_и_стартовый_называют_каждую_кнопку() {
        show { UnlockNoteScreen(Note(title = "T", hint = "h", encrypted = true), false, {}, { false }, { false }) }
        assertEveryButtonNamed("вход в заметку")

        show { CreateSecureNoteScreen(onBack = {}, onCreate = { _, _, _, _ -> }) }
        assertEveryButtonNamed("новая защищённая заметка")

        show { StartScreen {} }
        assertEveryButtonNamed("стартовый экран")
    }

    @Test
    fun корзина_папки_и_шаблоны_называют_каждую_кнопку() {
        runBlocking {
            db.notes().put(Note(title = "Старое", deletedAt = System.currentTimeMillis()))
            db.notes().put(Note(title = "Бланк", template = true))
            val home = Folder(name = "Дом")
            db.folders().put(home)
            db.folders().put(Folder(name = "Кухня", parentId = home.id))
        }
        val vm = NotesVm(app)

        show { TrashScreen(vm) {} }
        await(hasText("Старое"))
        assertEveryButtonNamed("корзина")

        show { FoldersScreen(vm, onPick = {}) {} }
        await(hasText("Дом"))
        assertEveryButtonNamed("папки")

        show { TemplatesScreen(vm, onUse = {}) {} }
        await(hasText("Бланк"))
        assertEveryButtonNamed("шаблоны")
    }

    @Test
    fun приложение_называет_каждую_кнопку_в_списке_настройках_заметке_и_листе_новой() {
        seed()
        scenario = ActivityScenario.launch(MainActivity::class.java)
        await(card("Покупки"))
        assertEveryButtonNamed("список")

        compose.onNodeWithContentDescription(text(R.string.settings)).performClick()
        await(hasText(text(R.string.spaces)))
        assertEveryButtonNamed("настройки")

        back()
        await(card("Покупки"))
        compose.onNode(card("Покупки")).performClick()
        await(hasContentDescription("молоко")) // Галочка называется текстом своей строки.
        assertEveryButtonNamed("заметка")

        back()
        await(card("Покупки"))
        compose.onNodeWithContentDescription(text(R.string.new_note)).performClick()
        await(hasText(text(R.string.plain_note)))
        assertEveryButtonNamed("лист новой заметки")
    }

    @Test
    fun палитра_называет_каждый_образец_цвета() {
        show { ColourPicker(initial = Color.Red, title = "Цвет", allowTransparent = true, onPick = {}, onDismiss = {}) }

        assertEveryButtonNamed("палитра")
    }

    @Test
    fun затемнение_верхней_шторки_названо() {
        show { TopSheet(onDismiss = {}) { Text("Меню") } }
        await(hasText("Меню"))

        assertEveryButtonNamed("верхняя шторка")
    }

    // ------------------------------------------------------------------ справа налево

    @Test
    fun справа_налево_стрелка_назад_стоит_у_правого_края() {
        show {
            DeviceConfigurationOverride(DeviceConfigurationOverride.LayoutDirection(LayoutDirection.Rtl)) {
                UnlockNoteScreen(Note(title = "T", encrypted = true), false, {}, { false }, { false })
            }
        }

        val arrow = compose.onNodeWithContentDescription(text(R.string.back)).getBoundsInRoot()
        val root = compose.onRoot().getBoundsInRoot()
        assertTrue("стрелка на $arrow при ширине ${root.width}", arrow.left > root.width / 2)
    }

    /** Закрашенные точки картинки узла: значок чёрный на белом. */
    private fun ink(tag: String): List<BooleanArray> {
        val bitmap = compose.onNodeWithTag(tag).captureToImage().asAndroidBitmap()
        return List(bitmap.height) { y -> BooleanArray(bitmap.width) { x -> android.graphics.Color.red(bitmap.getPixel(x, y)) < 128 } }
    }

    /** Доля несовпавших точек среди закрашенных хоть в одной из картинок. */
    private fun mismatch(a: List<BooleanArray>, b: List<BooleanArray>): Double {
        var inked = 0
        var differ = 0
        a.indices.forEach { y ->
            a[y].indices.forEach { x ->
                if (a[y][x] || b[y][x]) inked++
                if (a[y][x] != b[y][x]) differ++
            }
        }
        return differ.toDouble() / inked
    }

    private fun List<BooleanArray>.mirrored() = map { it.reversedArray() }

    @Test
    fun справа_налево_направленные_значки_зеркалятся() {
        val icons = mapOf(
            "ic_back" to R.drawable.ic_back,
            "ic_indent" to R.drawable.ic_indent,
            "ic_outdent" to R.drawable.ic_outdent,
            "ic_align_left" to R.drawable.ic_align_left,
            "ic_align_right" to R.drawable.ic_align_right,
        )
        var direction by mutableStateOf(LayoutDirection.Ltr)
        show {
            DeviceConfigurationOverride(DeviceConfigurationOverride.LayoutDirection(direction)) {
                Column(Modifier.statusBarsPadding()) {
                    icons.forEach { (name, id) ->
                        Icon(
                            painterResource(id),
                            contentDescription = null,
                            tint = Color.Black,
                            modifier = Modifier.testTag(name).size(48.dp).background(Color.White),
                        )
                    }
                }
            }
        }
        val ltr = icons.keys.associateWith { ink(it) }
        compose.runOnIdle { direction = LayoutDirection.Rtl }

        val unmirrored = icons.keys.filter { name ->
            val before = ltr.getValue(name)
            // Симметричный значок проверять бессмысленно: зеркало совпало бы с ним и так.
            assertTrue("$name симметричен", mismatch(before, before.mirrored()) > 0.2)
            mismatch(ink(name), before.mirrored()) > 0.1
        }
        assertEquals(emptyList<String>(), unmirrored)
    }

    @Test
    fun стартовый_экран_на_арабском_персидском_и_урду_пускает_дальше() {
        var tag by mutableStateOf("ar")
        val started = mutableListOf<String>()
        show {
            DeviceConfigurationOverride(
                DeviceConfigurationOverride.Locales(LocaleList(tag)) then
                    DeviceConfigurationOverride.LayoutDirection(LayoutDirection.Rtl)
            ) {
                StartScreen { started += tag }
            }
        }
        listOf("ar", "fa", "ur").forEach {
            compose.runOnIdle { tag = it }
            compose.onNodeWithText(localized(it, R.string.start_button)).performClick()
        }
        assertEquals(listOf("ar", "fa", "ur"), started)
    }

    // ------------------------------------------------------------------ крупный шрифт

    /**
     * Окно [size] при шрифте 200 %: ширину даёт [ForcedSize], высоту — рамка вокруг экрана.
     * Системных панелей нет вовсе — с ними места только меньше, так что проверка мягче жизни.
     */
    @Composable
    private fun LargeFontWindow(size: DpSize, content: @Composable () -> Unit) =
        DeviceConfigurationOverride(
            DeviceConfigurationOverride.FontScale(2f) then
                DeviceConfigurationOverride.ForcedSize(size) then
                DeviceConfigurationOverride.WindowInsets(WindowInsetsCompat.CONSUMED)
        ) {
            Box(Modifier.fillMaxSize()) { Box(Modifier.size(size).testTag("window")) { content() } }
        }

    /** Стартовый экран — единственный вход к заметкам: кнопка обязана остаться целой и нажимаемой, пусть и с прокруткой. */
    private fun startButtonReachable(size: DpSize) {
        var started = false
        show { LargeFontWindow(size) { StartScreen { started = true } } }

        val button = compose.onNodeWithText(text(R.string.start_button)).performScrollTo()
        val bounds = button.getBoundsInRoot()
        val clipped = clippedTexts()
        assertTrue("кнопка $bounds в окне $size, обрезано: $clipped", bounds.height >= 48.dp && bounds.bottom <= size.height)
        assertEquals(emptyList<String>(), clipped)
        button.assertIsDisplayed().performClick()
        assertTrue(started)
    }

    @Test
    fun стартовый_экран_в_низком_широком_окне_при_крупном_шрифте_пускает_дальше() =
        startButtonReachable(DpSize(640.dp, 360.dp))

    @Test
    fun стартовый_экран_в_половине_экрана_при_крупном_шрифте_пускает_дальше() =
        startButtonReachable(DpSize(640.dp, 300.dp))

    private fun assertNothingClipped(where: String, content: @Composable () -> Unit) {
        show { DeviceConfigurationOverride(DeviceConfigurationOverride.FontScale(2f)) { content() } }
        assertEquals(where, emptyList<String>(), clippedTexts())
    }

    @Test
    fun при_крупном_шрифте_текст_входа_в_заметку_не_обрезан() = assertNothingClipped("вход в заметку") {
        UnlockNoteScreen(Note(title = "T", hint = "h", encrypted = true), false, {}, { false }, { false })
    }

    @Test
    fun при_крупном_шрифте_текст_новой_защищённой_заметки_не_обрезан() =
        assertNothingClipped("новая защищённая заметка") { CreateSecureNoteScreen(onBack = {}, onCreate = { _, _, _, _ -> }) }

    @Test
    fun при_крупном_шрифте_текст_стартового_экрана_не_обрезан() = assertNothingClipped("стартовый экран") { StartScreen {} }

    @Test
    fun список_при_крупном_шрифте_оставляет_кнопки_и_все_переходы() {
        val vm = NotesVm(app)
        show { DeviceConfigurationOverride(DeviceConfigurationOverride.FontScale(2f)) { ListScreen(vm, {}, {}, {}) } }

        listOf(R.string.new_note, R.string.settings, R.string.view_grid).forEach {
            compose.onNodeWithContentDescription(text(it)).assertIsDisplayed()
        }
        val calendar = hasText(text(R.string.calendar))
        compose.onNode(hasScrollAction() and hasAnyDescendant(calendar)).performScrollToNode(calendar)
        compose.onNodeWithText(text(R.string.calendar)).assertIsDisplayed()
    }

    // ------------------------------------------------------------------ низкое окно

    /** Листает, как рукой, пока нижнее из [what] не окажется в окне целиком: за его краем не нажать. */
    private fun reach(what: SemanticsMatcher = hasClickAction()): SemanticsNodeInteraction {
        val window = compose.onNodeWithTag("window")
        compose.waitUntil("${what.description} — целиком в окне", 60_000) {
            val last = compose.onAllNodes(what).fetchSemanticsNodes().maxByOrNull { it.positionInRoot.y + it.size.height }
            val whole = last != null && last.size.height > 0 && last.boundsInRoot.height > last.size.height - 1 &&
                last.boundsInRoot.bottom < window.fetchSemanticsNode().boundsInRoot.bottom + 1
            if (!whole) window.performTouchInput { swipe(percentOffset(0.5f, 0.3f), percentOffset(0.5f, 0.05f), 1_000) }
            whole
        }
        return compose.onNode(what)
    }

    /** Узлы графа рисуются и нажимаются от левого края при любом письме — и кнопки TalkBack стоят там же. */
    @Test
    fun узлы_графа_стоят_на_своих_местах_и_справа_налево() {
        val vm = NotesVm(app)
        runBlocking {
            vm.startup.join()
            (1..5).forEach { db.notes().put(Note(id = "n$it", title = "Узел $it")) }
            db.links().put((2..5).map { NoteLink("n1", "n$it") })
        }
        fun places(direction: LayoutDirection): List<Float> {
            show {
                DeviceConfigurationOverride(DeviceConfigurationOverride.LayoutDirection(direction)) { GraphScreen(vm, {}) {} }
            }
            await(hasContentDescription("Узел 1"))
            return (1..5).map { compose.onNode(hasContentDescription("Узел $it")).fetchSemanticsNode().positionInRoot.x }
        }
        assertEquals(places(LayoutDirection.Ltr), places(LayoutDirection.Rtl))
    }

    /** Телефон боком и шрифт 200 %: шапка, сетка дней, квадрат графа или панель занимали окно целиком. */
    @Test
    fun в_низком_окне_при_крупном_шрифте_до_последнего_действия_долистывают_на_каждом_экране() {
        val vm = NotesVm(app)
        val activity = InstrumentationRegistry.getInstrumentation().run {
            lateinit var made: FragmentActivity
            runOnMainSync { made = FragmentActivity() }
            made
        }
        val rows = vm.prefs.toolRows
        val now = System.currentTimeMillis()
        runBlocking {
            vm.startup.join()
            (1..8).forEach {
                db.notes().put(Note(id = "n$it", title = "Заметка $it", updatedAt = now - it))
                db.notes().put(Note(title = "Шаблон $it", template = true, updatedAt = now - it))
                db.folders().put(Folder(name = "Папка $it"))
            }
            db.notes().put(Note(title = "Стёртая", deletedAt = now))
            db.links().put(listOf(NoteLink("n1", "n2")))
            db.notes().put(Note(id = "check", body = listOf(Block(type = BlockType.CHECK, html = "дело")).encode(), archived = true))
        }
        var opened = ""
        fun low(content: @Composable () -> Unit) = show { LargeFontWindow(DpSize(640.dp, 320.dp), content) }
        fun press(id: Int) = compose.onNode(hasText(text(id)) and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)

        low { ListScreen(vm, { opened = it.id }, {}, {}) }
        reach(card("Заметка 8")).performClick()
        assertEquals("n8", opened)

        low { GraphScreen(vm, { opened = it }) {} }
        await(card("Заметка 1"))
        compose.onNode(card("Заметка 1")).performClick()
        reach(hasText("Заметка 1") and hasClickAction()).performClick()
        assertEquals("n1", opened)

        low { CalendarScreen(vm, { opened = it.id }) {} }
        reach(hasText("Заметка 8") and hasClickAction()).performClick()
        assertEquals("n8", opened)

        low { TrashScreen(vm) {} }
        reach(hasText(text(R.string.delete_forever)))
        low { FoldersScreen(vm, onPick = {}) {} }
        reach(hasText("Папка 8"))
        low { TemplatesScreen(vm, onUse = { opened = it.title }) {} }
        reach(hasText("Шаблон 8") and hasClickAction()).performClick()
        assertEquals("Шаблон 8", opened)

        low { SettingsScreen(vm, activity, {}, {}, {}) }
        reach()
        listOf(R.string.security, R.string.spaces, R.string.speech, R.string.grammar, R.string.import_export, R.string.about).forEach {
            press(it)
            reach()
            back()
        }

        low { SyncScreen(vm, checkNotNull(LocalActivity.current)) {} }
        reach()
        press(R.string.sync_receive)
        val code = hasContentDescription(text(R.string.sync_qr_image))
        await(code)
        // Код считывают только целиком.
        compose.onNode(code).performScrollTo().fetchSemanticsNode().run { assertEquals(size.height.toFloat(), boundsInRoot.height, 1f) }
        reach()

        low { VaultSetupScreen() }
        reach()
        low { VaultLockScreen(activity, vm.prefs) }
        reach()
        low { CreateSecureNoteScreen(onBack = {}, onCreate = { _, _, _, _ -> }) }
        reach()
        low { UnlockNoteScreen(Note(title = "T", hint = "h", encrypted = true), false, {}, { false }, { false }) }
        reach()

        try {
            vm.prefs.toolRows = 4
            low { EditorScreen(vm, "check", null, onSettings = {}) {} }
            // Дело в списке — над панелью, а не под ней; последний её ряд — следом.
            reach(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
            reach()
            // Провести вниз по самой панели — вернуться к шапке, а не убрать ряд у всех заметок.
            val head = compose.onNodeWithContentDescription(text(R.string.back))
            compose.waitUntil("шапка вернулась", 60_000) {
                val whole = head.fetchSemanticsNode().run { boundsInRoot.height > size.height - 1 }
                if (!whole) compose.onNodeWithTag("window")
                    .performTouchInput { swipe(percentOffset(0.5f, 0.6f), percentOffset(0.5f, 0.95f), 1_000) }
                whole
            }
            assertEquals(4, vm.prefs.toolRows)
        } finally {
            vm.prefs.toolRows = rows
        }
    }
}
