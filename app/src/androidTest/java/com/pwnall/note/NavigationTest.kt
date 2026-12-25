package com.pwnall.note

import android.app.Application
import android.content.Context
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Входы в приложение и переходы: приветствие, «Поделиться», уведомление и виджет, «Назад» со всех
 * второстепенных экранов. Каждый вход открывает ровно то, что обещал, и ровно один раз.
 */
@RunWith(AndroidJUnit4::class)
class NavigationTest {

    @get:Rule
    val compose = createEmptyComposeRule()

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val prefs = context.getSharedPreferences("notes", Context.MODE_PRIVATE)
    private val db = Db.get(context)
    private lateinit var scenario: ActivityScenario<MainActivity>

    @Before
    fun startClean() {
        prefs.edit {
            clear()
            putBoolean("onboarded", true)
        }
        runBlocking { db.clearAllTables() }
        File(context.filesDir, "media").deleteRecursively()
    }

    @After
    fun cleanup() {
        if (::scenario.isInitialized) scenario.close()
        runBlocking { db.clearAllTables() }
        prefs.edit { putBoolean("onboarded", true) }
    }

    // ------------------------------------------------------------------ помощники

    private fun text(id: Int) = context.getString(id)

    private fun app() = Intent(context, MainActivity::class.java)

    private fun share(text: String, subject: String? = null) = app()
        .setAction(Intent.ACTION_SEND)
        .setType("text/plain")
        .putExtra(Intent.EXTRA_TEXT, text)
        .apply { if (subject != null) putExtra(Intent.EXTRA_SUBJECT, subject) }

    private fun reminder(noteId: String) = app().putExtra(Remind.TOKEN, Vault.current!!.token(noteId))

    /**
     * Касание карточки напоминания в шторке ([Remind.show]): токен с [Remind.ACTION]. Токен, а не заметка, —
     * карточка бывает и под токеном места ([Vault.placeToken]).
     */
    private fun reminderTap(token: String) = app().setAction(Remind.ACTION).putExtra(Remind.TOKEN, token)

    private fun launch(intent: Intent = app()) {
        scenario = ActivityScenario.launch(intent)
    }

    /** Поверх уже открытого окна: намерение доходит через onNewIntent, а не через onCreate. */
    private fun deliver(intent: Intent) =
        scenario.onActivity { it.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)) }

    private fun vmOf(activity: MainActivity) = ViewModelProvider(activity)[Vault.current!!.id, NotesVm::class.java]

    private fun seed(vararg notes: Note) = runBlocking { notes.forEach { db.notes().put(it) } }

    private fun note(id: String, title: String) =
        Note(id = id, title = title, body = listOf(Block(html = "текст")).encode(), preview = "текст", plain = "текст")

    private fun live() = runBlocking { db.notes().all().first() }

    private fun has(matcher: SemanticsMatcher) = compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()

    /** Приложение рисуется после переноса данных и чтения настроек, а Room отвечает в фоне: ждём узел. */
    private fun await(matcher: SemanticsMatcher) = compose.waitUntil(15_000) { has(matcher) }

    /**
     * Того, чего быть не должно, ждём с запасом, а не один кадр: открытие заметки идёт через запрос
     * к базе, и ошибочный переход случился бы уже после того, как список нарисован.
     */
    private fun assertNever(what: String, condition: () -> Boolean) = assertTrue(
        what,
        runCatching { compose.waitUntil(2_000) { condition() } }.exceptionOrNull() is ComposeTimeoutException,
    )

    private val list get() = hasContentDescription(text(R.string.search_hint))

    /** Редактор узнаётся по панели форматирования — она есть только там. */
    private val editor get() = hasContentDescription(text(R.string.bold))

    private val start get() = hasText(text(R.string.start_button))

    private fun titleIs(title: String) = hasContentDescription(text(R.string.note_title_field)) and hasText(title)

    private fun card(title: String) = hasContentDescription(title, substring = true)

    /** Карточка сработавшего напоминания: её озвучивание начинается с «Сработало напоминание», дальше заголовок. */
    private fun raised(title: String) = SemanticsMatcher("«$title» поднята сработавшим напоминанием") { node ->
        node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
            .any { it.startsWith("${text(R.string.reminder_fired)}, $title") }
    }

    /** Флажки сработавших напоминаний — в базе открытого сейчас пространства, а не той, что была при создании теста. */
    private fun alerts() = runBlocking { Vault.db().alerts().all().first() }

    private fun alertOf(noteId: String) = runBlocking { Vault.db().alerts().of(noteId) }

    private fun back() {
        compose.onNodeWithContentDescription(text(R.string.back)).performClick()
    }

    // ------------------------------------------------------------------ приветствие

    @Test
    fun приветствие_показывается_один_раз() {
        prefs.edit { putBoolean("onboarded", false) }
        launch()
        await(start)
        // Пейзаж — украшение: читалке достаются только название, девиз и кнопка.
        val texts = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text))
            .fetchSemanticsNodes()
            .flatMap { node -> node.config[SemanticsProperties.Text].map { it.text } }
        assertEquals(
            setOf(text(R.string.app_name), text(R.string.start_tagline), text(R.string.start_button)),
            texts.toSet(),
        )
        assertFalse(has(SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription)))

        compose.onNode(start).performClick()
        await(list)
        assertTrue(prefs.getBoolean("onboarded", false))

        scenario.close()
        launch()
        compose.waitUntil(15_000) { has(list) || has(start) }
        assertFalse("приветствие показано повторно", has(start))
    }

    @Test
    fun вход_с_виджета_при_первом_запуске_не_возвращает_приветствие() {
        prefs.edit { putBoolean("onboarded", false) }
        launch(app().setAction(Widget.NEW_NOTE))
        await(editor)
        back()
        await(list)

        scenario.close()
        launch()
        compose.waitUntil(15_000) { has(list) || has(start) }
        assertFalse("список уже видели, а при следующем запуске снова приветствие", has(start))
    }

    // ------------------------------------------------------------------ «Поделиться»

    @Test
    fun присланный_текст_становится_одной_заметкой_и_после_пересоздания() {
        launch(share("строка1\nстрока2", subject = "Статья"))
        compose.waitUntil(15_000) { live().isNotEmpty() }
        val note = live().single()
        assertEquals("Статья", note.title)
        assertEquals("строка1 строка2", note.plain)

        // Пересоздание отдаёт activity то же намерение — вторая копия заметки была бы ошибкой.
        scenario.recreate()
        assertNever("пересоздание завело вторую заметку") { live().size > 1 }
    }

    @Test
    fun присланный_текст_сразу_открывается_в_редакторе() {
        // Гонка с кадром: один запуск проигрывает её примерно через раз, пять подряд — почти всегда.
        repeat(5) {
            launch(share("строка1\nстрока2", subject = "Статья"))
            compose.waitUntil(15_000) { has(editor) && has(titleIs("Статья")) }
            scenario.close()
        }
    }

    @Test
    fun пустое_поделиться_ничего_не_создаёт() {
        launch(share("   "))
        await(list)

        assertNever("пустое «Поделиться» что-то открыло или создало") { has(editor) || live().isNotEmpty() }
    }

    @Test
    fun присланное_ложится_текстом_в_открытую_папку() = runBlocking {
        val vm = NotesVm(ApplicationProvider.getApplicationContext<Application>()).also { it.startup.join() }
        vm.filter = Filter(folderId = "f")

        val note = vm.noteFromShared("т".repeat(200), "<b>x</b> & y\nстрока2", emptyList())

        assertEquals("т".repeat(200), note.title)
        assertEquals("f", note.folderId)
        val blocks = decodeBlocks(note.body)
        assertEquals(listOf(BlockType.TEXT, BlockType.TEXT), blocks.map { it.type })
        // Присланное — текст, а не разметка: жирным «x» не становится.
        assertEquals(listOf("&lt;b&gt;x&lt;/b&gt; &amp; y", "строка2"), blocks.map { it.html })
        assertEquals("<b>x</b> & y строка2", note.plain)
        assertEquals(note, db.notes().byId(note.id))
    }

    @Test
    fun присланный_файл_сохраняет_имя() = runBlocking {
        val vm = NotesVm(ApplicationProvider.getApplicationContext<Application>()).also { it.startup.join() }
        val context = ApplicationProvider.getApplicationContext<Application>()
        val stored = com.pwnall.note.ui.saveMedia(context, byteArrayOf(1, 2, 3), "pdf", null)

        val note = vm.noteFromShared("", "", listOf(VaultProvider.share(context, stored, null, "Договор.pdf")))

        assertEquals("Договор.pdf", decodeBlocks(note.body).single { it.type == BlockType.FILE }.html)
    }

    /** Картинку, которую телефон не понимает, не кладём, но и не молчим: человек стёр бы исходник. */
    @Test
    fun о_непонятой_картинке_говорится() {
        val vm = NotesVm(ApplicationProvider.getApplicationContext<Application>()).also { runBlocking { it.startup.join() } }
        val context = ApplicationProvider.getApplicationContext<Application>()
        val shared = VaultProvider.share(context, com.pwnall.note.ui.saveMedia(context, "<svg/>".toByteArray(), "svg", null), null, "рисунок.svg")
        var note: Note? = null

        InstrumentationRegistry.getInstrumentation().uiAutomation.executeAndWaitForEvent(
            { note = runBlocking { vm.noteFromShared("", "", listOf(shared)) } },
            {
                it.eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED &&
                    context.getString(R.string.export_failed) in it.text.joinToString()
            },
            60_000,
        )

        assertEquals(emptyList<String>(), decodeBlocks(note!!.body).map { it.file }.filter { it.isNotEmpty() })
    }

    // ------------------------------------------------------------------ уведомление и виджет

    @Test
    fun уведомление_открывает_свою_заметку_а_назад_ведёт_к_списку() {
        seed(note("a", "Встреча"))
        launch(reminder("a"))
        compose.waitUntil(15_000) { has(editor) && has(titleIs("Встреча")) }

        back()
        await(card("Встреча"))

        // После поворота уведомление не должно снова открыть заметку поверх списка.
        scenario.recreate()
        await(list)
        assertNever("пересоздание снова открыло заметку из уведомления") { has(editor) }
    }

    @Test
    fun защищённая_заметка_из_уведомления_сначала_просит_пароль() {
        seed(Note(id = "s", title = "Сейф", encrypted = true))
        launch(reminder("s"))

        await(hasText(text(R.string.open_note_action)))
        compose.onNodeWithText(text(R.string.password)).assertExists()
        assertFalse(has(editor))
    }

    @Test
    fun уведомление_о_несуществующей_заметке_оставляет_список() {
        launch(reminder("нет-такой"))
        await(list)

        assertNever("открылся редактор несуществующей заметки") { has(editor) }
    }

    @Test
    fun уведомление_о_заметке_из_корзины_её_не_открывает() {
        seed(note("t", "Выброшенная").copy(deletedAt = System.currentTimeMillis()))
        launch(reminder("t"))
        compose.waitUntil(15_000) { has(list) || has(editor) }

        assertNever("заметка из корзины открылась в редакторе") { has(editor) }
    }

    @Test
    fun плюс_на_виджете_открывает_пустую_заметку() {
        launch(app().setAction(Widget.NEW_NOTE))
        await(editor)
        compose.onNode(titleIs("")).assertExists()

        back()
        await(list)
        assertNever("незаполненная пустышка осталась в списке") { live().isNotEmpty() }
    }

    @Test
    fun ярлык_чек_листа_открывает_заметку_с_пунктом() {
        launch(app().setAction(NEW_CHECKLIST))
        await(editor)
        await(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))

        back()
        await(list)
        assertNever("пустой чек-лист остался в списке") { live().isNotEmpty() }
    }

    /** Сосед заметки — она сама: открывать нечего, и уходят из неё одним «назад», а не двумя. */
    @Test
    fun ссылка_заметки_на_саму_себя_не_кладёт_её_в_стопку_дважды() {
        seed(note("a", "Кольцо").copy(nextId = "a"))
        launch(reminder("a"))
        compose.waitUntil(15_000) { has(editor) && has(titleIs("Кольцо")) }
        compose.onNodeWithContentDescription(text(R.string.more)).performClick()
        val next = hasContentDescription(text(R.string.open_note)) and hasClickAction() and isEnabled()
        await(next)
        compose.onNode(next).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(15_000) { !has(next) }

        back()
        await(card("Кольцо"))
    }

    /** Отложенное переносом хранилище: оставили — больше не спрашиваем, а стирается оно только по просьбе. */
    @Test
    fun отложенное_хранилище_стирается_только_по_просьбе() {
        val old = File(context.filesDir, "vault.set-aside-1").apply { writeBytes(ByteArray(8)) }
        val notice = hasText(text(R.string.set_aside_title))
        try {
            launch()
            await(notice)
            compose.onNodeWithText(text(R.string.shared_location_keep)).performClick()
            await(list)
            scenario.close()
            launch()
            await(list)
            assertNever("решили оставить, а спросили снова") { has(notice) }
            assertTrue(old.exists())

            scenario.close()
            prefs.edit { remove("set_aside_kept") }
            launch()
            await(notice)
            compose.onNodeWithText(text(R.string.delete_forever)).performClick()
            compose.waitUntil(15_000) { !old.exists() }
        } finally {
            old.delete()
        }
    }

    /** Действие ярлыка доступно и чужому приложению: микрофон — только после касания в нашем окне, вопрос — один раз. */
    @Test
    fun ярлык_диктовки_сначала_спрашивает() {
        launch(app().setAction(DICTATE))
        await(hasText(text(R.string.dictate_outside_q)))

        compose.onNodeWithText(text(R.string.cancel)).performClick()
        await(editor)
        scenario.recreate()
        await(editor)
        assertNever("отказались, а спросили снова") { has(hasText(text(R.string.dictate_outside_q))) }
    }

    @Test
    fun уведомление_поверх_настроек_заменяет_стопку_экранов() {
        seed(note("a", "Встреча"))
        launch()
        await(list)
        compose.onNodeWithContentDescription(text(R.string.settings)).performClick()
        await(hasText(text(R.string.settings)))

        deliver(reminder("a"))
        compose.waitUntil(15_000) { has(editor) && has(titleIs("Встреча")) }

        back()
        await(card("Встреча"))
        assertFalse("под заметкой остались настройки", has(hasText(text(R.string.settings))))
    }

    @Test
    fun касание_виджета_не_ставит_флажок_сработавшего() {
        // Защищённая уходит на экран пароля, а не в редактор: флажок, поставленный по ошибке, там ничто не сняло бы.
        seed(Note(id = "s", title = "Сейф", encrypted = true))
        launch(reminder("s"))
        await(hasText(text(R.string.open_note_action)))

        assertNever("касание виджета подняло заметку как сработавшую") { alerts().isNotEmpty() }
    }

    // ------------------------------------------------------------------ касание напоминания

    @Test
    fun касание_напоминания_поднимает_заметку_наверх_списка_а_не_открывает_её() {
        seed(note("a", "Встреча"), note("b", "Другая"))
        launch(reminderTap(Vault.current!!.token("a")))
        await(raised("Встреча"))

        assertTrue(has(list))
        assertNever("касание напоминания открыло заметку вместо списка") { has(editor) }
        assertFalse("поднялась соседняя заметка", has(raised("Другая")))
        assertFalse("напоминание по времени отмечено как по месту", checkNotNull(alertOf("a")).place)

        // Открыли — значит, увидели: флажок снят, и пересоздание не поднимает заметку тем же касанием снова.
        compose.onNode(raised("Встреча")).performClick()
        compose.waitUntil(15_000) { has(editor) && has(titleIs("Встреча")) }
        back()
        await(card("Встреча"))
        compose.waitUntil(15_000) { !has(raised("Встреча")) }
        assertNull(alertOf("a"))

        scenario.recreate()
        await(card("Встреча"))
        assertNever("пересоздание снова подняло заметку из уведомления") {
            has(raised("Встреча")) || alertOf("a") != null
        }
    }

    @Test
    fun касание_напоминания_поверх_настроек_возвращает_к_списку() {
        seed(note("a", "Встреча"))
        launch()
        await(list)
        compose.onNodeWithContentDescription(text(R.string.settings)).performClick()
        await(hasText(text(R.string.settings)))

        deliver(reminderTap(Vault.current!!.token("a")))
        await(raised("Встреча"))

        // Стопка — один список: «назад» с него уводит из приложения, а не обратно в настройки.
        lateinit var stack: List<Screen>
        scenario.onActivity { stack = vmOf(it).stack.value }
        assertEquals(listOf<Screen>(Screen.Notes), stack)
        assertFalse("напоминание по времени отмечено как по месту", checkNotNull(alertOf("a")).place)
        assertNever("касание напоминания открыло заметку вместо списка") { has(editor) }
        // ActivityScenario узнаёт своё окно по намерению, а onNewIntent сменил его действие: без прежнего намерения
        // close() в @After не дождался бы закрытия, хотя окно закрывается как обычно.
        scenario.onActivity { it.intent = app() }
    }

    @Test
    fun касание_напоминания_по_месту_ставит_флажок_места() {
        seed(note("a", "Аптека"))
        launch(reminderTap(Vault.current!!.placeToken("a")))
        await(raised("Аптека"))

        assertTrue("напоминание по месту отмечено как по времени", checkNotNull(alertOf("a")).place)
        assertNever("касание напоминания по месту открыло заметку") { has(editor) }
    }

    @Test
    fun касание_напоминания_о_защищённой_поднимает_её_не_спрашивая_пароль() {
        seed(Note(id = "s", title = "Сейф", encrypted = true))
        launch(reminderTap(Vault.current!!.token("s")))
        await(raised("Сейф"))

        assertNever("касание напоминания сразу спросило пароль") { has(hasText(text(R.string.open_note_action))) }
    }

    @Test
    fun касание_напоминания_о_несуществующей_или_выброшенной_заметке_ничего_не_поднимает() {
        seed(note("a", "Встреча"), note("t", "Выброшенная").copy(deletedAt = System.currentTimeMillis()))
        launch(reminderTap(Vault.current!!.token("нет-такой")))
        await(card("Встреча"))

        assertNever("касание о несуществующей заметке что-то открыло или подняло") {
            has(editor) || has(raised("Встреча")) || alerts().isNotEmpty()
        }

        // Уведомление могло пережить удаление заметки: флажок заметке из корзины не ставится.
        deliver(reminderTap(Vault.current!!.token("t")))
        assertNever("касание о заметке из корзины что-то открыло или подняло") {
            has(editor) || alerts().isNotEmpty()
        }
        assertTrue(has(card("Встреча")))
    }

    // ------------------------------------------------------------------ «Назад»

    @Test
    fun назад_со_второстепенных_экранов_возвращает_к_списку_с_тем_же_фильтром() {
        launch()
        await(list)
        // И папка, и признак: «назад» с экрана папок не должен ни выбрать папку, ни сбросить её.
        val filter = Filter(folderId = "w", favorite = true)
        scenario.onActivity { vmOf(it).filter = filter }

        val chips = listOf(R.string.folders, R.string.templates, R.string.graph, R.string.calendar)
        chips.forEach { label ->
            listOf({ Espresso.pressBack() }, { back() }).forEach { goBack ->
                compose.onNode(hasText(text(label)) and hasClickAction()).performScrollTo().performClick()
                compose.waitUntil(15_000) { !has(list) && has(hasText(text(label))) }
                goBack()
                await(list)
            }
        }
        listOf({ Espresso.pressBack() }, { back() }).forEach { goBack ->
            compose.onNodeWithContentDescription(text(R.string.settings)).performClick()
            await(hasText(text(R.string.settings)))
            goBack()
            await(list)
        }

        lateinit var after: Filter
        scenario.onActivity { after = vmOf(it).filter }
        assertEquals(filter, after)
    }

    @Test
    fun назад_в_корне_уводит_из_приложения() {
        launch()
        await(list)

        Espresso.pressBackUnconditionally()

        compose.waitUntil(15_000) { scenario.state != Lifecycle.State.RESUMED }
    }

    // ------------------------------------------------------------------ граф

    private fun openGraph() {
        compose.onNode(hasText(text(R.string.graph)) and hasClickAction()).performScrollTo().performClick()
        compose.waitUntil(15_000) { !has(list) }
    }

    @Test
    fun граф_без_связей_пуст_а_со_связью_нет() {
        seed(note("a", "Альфа"), note("b", "Бета"))
        launch()
        await(card("Альфа"))
        openGraph()
        await(hasText(text(R.string.graph_empty)))

        runBlocking { db.links().put(listOf(NoteLink("a", "b"))) }

        compose.waitUntil(15_000) { !has(hasText(text(R.string.graph_empty))) }
    }
}
