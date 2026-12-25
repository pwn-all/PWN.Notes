package com.pwnall.note

import android.content.Context
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyChild
import androidx.compose.ui.test.hasAnySibling
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.core.content.edit
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Job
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
import java.util.Calendar

/**
 * Список заметок на устройстве: поиск и пароль показа, меню карточки, сработавшие напоминания наверху,
 * полоса фишек, лист фильтров и календарь — и что скрытое не просачивается на соседние экраны.
 */
@RunWith(AndroidJUnit4::class)
class ListScreenTest {

    @get:Rule
    val compose = createEmptyComposeRule()

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val db = Db.get(context)
    private val prefs = Prefs(context)
    private var scenario: ActivityScenario<MainActivity>? = null

    private fun text(id: Int) = context.getString(id)

    @Before
    fun startClean() {
        context.getSharedPreferences("notes", Context.MODE_PRIVATE).edit(commit = true) {
            clear()
            putBoolean("onboarded", true)
        }
        // Вся база, а не только живые заметки: корзина, папки и связи тоже влияют на экраны.
        db.clearAllTables()
    }

    @After
    fun cleanup() {
        scenario?.close()
        prefs.gridView = false
        // NotesFlowTest чистит только живые заметки: папки, шаблоны и корзина остались бы ему.
        db.clearAllTables()
    }

    // ------------------------------------------------------------------ помощники

    private fun note(title: String, text: String = "", updatedAt: Long = System.currentTimeMillis()) =
        Note(title = title, preview = text, plain = text, updatedAt = updatedAt)

    private fun seed(vararg notes: Note) = runBlocking { notes.forEach { db.notes().put(it) } }

    private fun folder(id: String, name: String, parentId: String = "") =
        runBlocking { db.folders().put(Folder(id = id, name = name, parentId = parentId)) }

    /**
     * Список появляется только после переноса данных и чтения настроек — ни то ни другое
     * Compose не ждёт, поэтому ждём само поле поиска.
     */
    private fun launch() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        awaitList()
    }

    private fun awaitList() = compose.waitUntil(15_000) {
        compose.onAllNodesWithContentDescription(text(R.string.search_hint)).fetchSemanticsNodes().isNotEmpty()
    }

    private fun vm(): NotesVm {
        var vm: NotesVm? = null
        scenario!!.onActivity { vm = ViewModelProvider(it)[Vault.current!!.id, NotesVm::class.java] }
        return vm!!
    }

    private fun cards(title: String) = compose.onAllNodesWithContentDescription(title, substring = true)

    private fun card(title: String) = compose.onNodeWithContentDescription(title, substring = true)

    private fun awaitCard(title: String) = compose.waitUntil(15_000) { cards(title).fetchSemanticsNodes().isNotEmpty() }

    private fun awaitNoCard(title: String) = compose.waitUntil(15_000) { cards(title).fetchSemanticsNodes().isEmpty() }

    private fun awaitText(value: String) = compose.waitUntil(15_000) {
        compose.onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty()
    }

    private fun top(title: String) = card(title).fetchSemanticsNode().boundsInRoot.top

    private fun role(role: Role) = SemanticsMatcher.expectValue(SemanticsProperties.Role, role)

    /** Фишка-кнопка: в полосе над списком или в листе фильтров. Карточки заметок — без роли. */
    private fun chip(label: String) = compose.onNode(hasText(label) and (role(Role.Button) or role(Role.Checkbox) or role(Role.RadioButton)))

    /** Полоса фишек над списком листается вбок: дальние сначала докручиваем. */
    private fun tapChip(id: Int) = chip(text(id)).performScrollTo().performClick()

    /** Строка-переключатель в листе фильтров. Её текст совпадает с фишками полосы, роль — нет. */
    private fun filterRow(id: Int) = compose.onNode(hasText(text(id)) and role(Role.Switch))

    private fun openFilters() {
        tapChip(R.string.filters)
        compose.waitUntil(15_000) { filterRow(R.string.filter_favorites).isPresent() }
    }

    private fun SemanticsNodeInteraction.isPresent() = runCatching { assertExists() }.isSuccess

    private fun longPress(title: String) = card(title).performTouchInput { longClick() }

    /** Пункт меню карточки: в выпадающем окне, а не одноимённая фишка под ним. */
    private fun menuItem(id: Int) = compose.onNode(hasText(text(id)) and hasAnyAncestor(isPopup()))

    private fun menu(title: String, item: Int) {
        longPress(title)
        menuItem(item).performClick()
    }

    private fun search(query: String) =
        compose.onNodeWithContentDescription(text(R.string.search_hint)).performTextInput(query)

    private fun clearSearch() = compose.onNodeWithContentDescription(text(R.string.search_hint)).performTextClearance()

    /** Проверка пароля показа идёт в фоне после паузы; ждём её конца, чтобы судить об итоге. */
    private fun awaitEditor() = compose.waitUntil(15_000) {
        compose.onAllNodesWithContentDescription(text(R.string.bold)).fetchSemanticsNodes().isNotEmpty()
    }

    private fun liveNotes() = runBlocking { db.notes().all().first() }

    // ------------------------------------------------------------------ поиск

    @Test
    fun поиск_находит_по_тексту_без_учёта_регистра_и_очищается() {
        seed(note("Список покупок", "молоко хлеб"), note("Работа", "отчёт"))
        launch()
        awaitCard("Работа")

        search("МОЛОКО")
        awaitNoCard("Работа")
        cards("Список покупок").assertCountEquals(1)

        compose.onNodeWithContentDescription(text(R.string.clear)).performClick()
        awaitCard("Работа")
        cards("Список покупок").assertCountEquals(1)
    }

    @Test
    fun пустой_поиск_говорит_ничего_не_найдено_а_пробелы_не_считаются_запросом() {
        seed(note("Список покупок", "молоко"), note("Работа"), note("План").copy(encrypted = true, body = "AAAA"))
        launch()
        awaitCard("План")

        search("zzz")
        awaitText(text(R.string.empty_search))
        cards("Работа").assertCountEquals(0)

        // В защищённую поиск не заходит даже по заголовку.
        clearSearch()
        search("план")
        awaitNoCard("План")
        compose.onNodeWithText(text(R.string.empty_search)).assertIsDisplayed()

        clearSearch()
        search("   ")
        awaitCard("План")
        cards("Работа").assertCountEquals(1)
        cards("Список покупок").assertCountEquals(1)
        compose.onAllNodesWithText(text(R.string.empty_search)).assertCountEquals(0)
    }

    @Test
    fun найденная_заметка_из_архива_видна_только_с_фишкой_архива() {
        seed(note("Квартальный отчёт", "итоги").copy(archived = true), note("Живая", "итоги"))
        launch()
        awaitCard("Живая")

        search("итоги")
        cards("Квартальный отчёт").assertCountEquals(0)
        cards("Живая").assertCountEquals(1)

        tapChip(R.string.filter_archived)
        awaitCard("Квартальный отчёт")
        cards("Живая").assertCountEquals(0)
    }

    // ------------------------------------------------------------------ карточка и её меню

    @Test
    fun карточка_озвучивается_заголовком_превью_и_пометками() {
        seed(
            note("Обычная", "превью"),
            note("Без превью"),
            note("", "безымянная"),
            note("Сейф").copy(encrypted = true, body = "AAAA"),
            note("Наверху", "первая").copy(pinned = true),
        )
        launch()
        awaitCard("Наверху")

        // Дальше в описании — дата и метки: они меняются, сверяем начало.
        compose.onNodeWithContentDescription("Обычная, превью", substring = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("Без превью", substring = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("${text(R.string.untitled)}, безымянная", substring = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("Сейф, ${text(R.string.encrypted_content)}", substring = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("Наверху, первая, ${text(R.string.note_pinned)}", substring = true).assertIsDisplayed()
    }

    @Test
    fun закреплённая_поднимается_наверх_и_меню_предлагает_открепить() {
        val now = System.currentTimeMillis()
        seed(note("Старая", updatedAt = now - 60 * 60 * 1000), note("Новая", updatedAt = now))
        launch()
        awaitCard("Старая")
        assertTrue(top("Новая") < top("Старая"))

        menu("Старая", R.string.pin)
        awaitCard("Старая, ${text(R.string.note_pinned)}")
        assertTrue(top("Старая") < top("Новая"))

        longPress("Старая")
        menuItem(R.string.pin).assertDoesNotExist()
        menuItem(R.string.unpin).performClick()
        awaitNoCard(text(R.string.note_pinned))
    }

    @Test
    fun избранное_отбирается_фишкой() {
        seed(note("Звезда"), note("Серость"))
        launch()
        awaitCard("Серость")

        menu("Звезда", R.string.favorite_add)
        compose.waitUntil(15_000) { liveNotes().any { it.title == "Звезда" && it.favorite } }
        tapChip(R.string.filter_favorites)
        awaitNoCard("Серость")
        cards("Звезда").assertCountEquals(1)

        tapChip(R.string.filter_favorites)
        awaitCard("Серость")

        longPress("Звезда")
        menuItem(R.string.favorite_add).assertDoesNotExist()
        menuItem(R.string.favorite_remove).performClick()
        compose.waitUntil(15_000) { liveNotes().none { it.favorite } }
    }

    @Test
    fun архив_убирает_карточку_и_возвращает_её() {
        seed(note("Старьё"), note("Живая"))
        launch()
        awaitCard("Старьё")

        menu("Старьё", R.string.archive_add)
        awaitNoCard("Старьё")

        tapChip(R.string.filter_archived)
        awaitCard("Старьё")
        cards("Живая").assertCountEquals(0)

        menu("Старьё", R.string.archive_remove)
        awaitNoCard("Старьё")
        compose.onNodeWithText(text(R.string.archive_empty)).assertIsDisplayed()
    }

    @Test
    fun перенос_в_папку_предлагает_все_папки_и_кладёт_в_выбранную() {
        folder("work", "Работа")
        folder("proj", "Проекты", parentId = "work")
        seed(note("Бумаги"))
        launch()
        awaitCard("Бумаги")

        menu("Бумаги", R.string.move_to_folder)
        compose.onNodeWithText(text(R.string.folder_none)).assertIsDisplayed()
        // Подпапка свёрнутой папки тоже в списке: здесь дерево раскрыто целиком.
        compose.onNodeWithText("Проекты").assertIsDisplayed()
        compose.onNodeWithText("Работа").performClick()

        compose.waitUntil(15_000) { liveNotes().single().folderId == "work" }
    }

    @Test
    fun сохранённая_шаблоном_уходит_из_списка_в_шаблоны() {
        seed(note("Каркас"), note("Обычная"))
        launch()
        awaitCard("Каркас")

        menu("Каркас", R.string.template_add)
        awaitNoCard("Каркас")

        tapChip(R.string.templates)
        awaitText("Каркас")
        compose.onAllNodesWithText("Обычная").assertCountEquals(0)
    }

    @Test
    fun шаблон_перестаёт_им_быть_или_уходит_в_корзину_с_экрана_шаблонов() {
        seed(note("Каркас").copy(template = true), note("Лишний").copy(template = true))
        fun act(title: String, item: Int) {
            awaitText(title)
            // Кнопка «Ещё» — внутри строки шаблона, а её пункты — в окне меню.
            compose.onNode(hasContentDescription(text(R.string.more)) and hasAnyAncestor(hasText(title, substring = true))).performClick()
            menuItem(item).performClick()
        }
        launch()
        tapChip(R.string.templates)

        act("Каркас", R.string.template_remove)
        compose.waitUntil(15_000) { liveNotes().any { it.title == "Каркас" && !it.template } }

        act("Лишний", R.string.delete)
        compose.onNodeWithText(text(R.string.delete_note_q)).assertIsDisplayed()
        compose.onNode(hasText(text(R.string.delete)) and hasAnyAncestor(isDialog())).performClick()
        compose.waitUntil(15_000) { liveNotes().none { it.title == "Лишний" } }
        awaitText(text(R.string.templates_empty))
    }

    @Test
    fun вид_плиткой_запоминается_между_запусками() {
        launch()
        compose.onNodeWithContentDescription(text(R.string.view_grid)).performClick()
        compose.onNodeWithContentDescription(text(R.string.view_list)).assertIsDisplayed()

        scenario!!.close()
        launch()
        compose.onNodeWithContentDescription(text(R.string.view_list)).assertIsDisplayed()
    }

    // ------------------------------------------------------------------ сработавшие напоминания

    /** Карточка сработавшего напоминания: её озвучивание начинается с «Сработало напоминание», дальше заголовок. */
    private fun raised(title: String) = SemanticsMatcher("«$title» поднята сработавшим напоминанием") { node ->
        node.config.getOrElseNullable(SemanticsProperties.ContentDescription) { null }.orEmpty()
            .any { it.startsWith("${text(R.string.reminder_fired)}, $title") }
    }

    private fun awaitRaised(title: String) =
        compose.waitUntil(15_000) { compose.onAllNodes(raised(title)).fetchSemanticsNodes().isNotEmpty() }

    /** Флажок прямо в базе — так его ставят будильник и касание уведомления. */
    private fun alert(note: Note) =
        runBlocking { Vault.db().alerts().put(Alert(note.id, System.currentTimeMillis(), place = false)) }

    /** Карточка на экране. За краем ленивого списка её узла нет вовсе — это тоже «не видна». */
    private fun shown(title: String) = runCatching { card(title).assertIsDisplayed() }.isSuccess

    @Test
    fun сработавшая_стоит_над_закреплённой_пока_её_не_откроют() {
        val now = System.currentTimeMillis()
        val old = note("Давняя", updatedAt = now - 60 * 60 * 1000)
        seed(old, note("Наверху", updatedAt = now).copy(pinned = true))
        alert(old)
        launch()
        awaitRaised("Давняя")

        compose.onNode(raised("Давняя")).assertIsDisplayed()
        assertTrue("сработавшая ниже закреплённой", top("Давняя") < top("Наверху"))

        card("Давняя").performClick()
        awaitEditor()
        compose.onNodeWithContentDescription(text(R.string.back)).performClick()

        // Открыли — значит, увидели: флажок снят, и заметка возвращается на своё место под закреплённой.
        awaitList()
        awaitNoCard(text(R.string.reminder_fired))
        awaitCard("Давняя")
        card("Давняя").assertIsDisplayed()
        assertTrue("закреплённая не вернулась наверх", top("Наверху") < top("Давняя"))
        assertNull(runBlocking { Vault.db().alerts().of(old.id) })
    }

    @Test
    fun сработавшая_при_открытом_длинном_списке_встаёт_наверх_и_видна() {
        val now = System.currentTimeMillis()
        val old = note("Давняя", updatedAt = now - 24 * 60 * 60 * 1000)
        val fresh = (1..12).map { note("Свежая " + it.toString().padStart(2, '0'), updatedAt = now - it * 60_000L) }
        seed(*(fresh + old).toTypedArray())
        launch()
        awaitCard("Свежая 01")
        // Давняя — последняя, за нижним краем экрана.
        assertFalse("список короче экрана: давняя видна и без прокрутки", shown("Давняя"))

        alert(old)

        // Ленивый список держит прежнюю первую строку, и поднятая встала бы выше видимого — он докручивается к ней.
        compose.waitUntil(15_000) { shown("Давняя") }
        compose.onNode(raised("Давняя")).assertIsDisplayed()
        assertTrue("сработавшая не первая", top("Давняя") < top("Свежая 01"))
    }

    // ------------------------------------------------------------------ лист фильтров

    @Test
    fun лист_фильтров_отбирает_по_признакам() {
        seed(
            note("Любимая").copy(favorite = true),
            note("С файлом").copy(media = "a.jpg"),
            note("С кодом").copy(body = listOf(Block(type = BlockType.CODE, html = "x")).encode()),
            note("С таблицей").copy(body = listOf(Block(type = BlockType.TABLE, rows = listOf(listOf("a")))).encode()),
            note("Простая"),
        )
        launch()
        awaitCard("Простая")
        openFilters()

        val all = listOf("Любимая", "С файлом", "С кодом", "С таблицей", "Простая")
        listOf(
            R.string.filter_favorites to "Любимая",
            R.string.filter_has_attachment to "С файлом",
            R.string.filter_has_code to "С кодом",
            R.string.filter_has_table to "С таблицей",
        ).forEach { (row, only) ->
            filterRow(row).performClick()
            (all - only).forEach(::awaitNoCard)
            cards(only).assertCountEquals(1)
            filterRow(row).performClick()
            all.forEach(::awaitCard)
        }
    }

    @Test
    fun метки_в_листе_идут_по_алфавиту_и_снимаются_повторным_нажатием() {
        seed(note("Хозяйство").copy(tag = "дом, дела"), note("Служба").copy(tag = "работа"))
        launch()
        awaitCard("Служба")
        openFilters()

        val lefts = listOf("дела", "дом", "работа").map { chip(it).fetchSemanticsNode().boundsInRoot.left }
        assertEquals(lefts.sorted(), lefts)

        chip("дом").performClick()
        awaitNoCard("Служба")
        cards("Хозяйство").assertCountEquals(1)

        chip("дом").performClick()
        awaitCard("Служба")
        assertEquals("", vm().filter.tag)
    }

    @Test
    fun фильтр_за_неделю_прячет_давнее() {
        val day = 24L * 60 * 60 * 1000
        seed(note("Свежая"), note("Давняя", updatedAt = System.currentTimeMillis() - 10 * day))
        launch()
        awaitCard("Давняя")
        openFilters()

        chip(text(R.string.filter_date_week)).performClick()
        awaitNoCard("Давняя")
        cards("Свежая").assertCountEquals(1)

        chip(text(R.string.filter_date_any)).performClick()
        awaitCard("Давняя")
    }

    @Test
    fun под_десятками_меток_до_дат_в_листе_можно_долистать() {
        seed(
            note("Меченая").copy(tag = (1..60).joinToString(", ") { "метка-$it" }),
            note("Давняя", updatedAt = System.currentTimeMillis() - 10 * 24L * 60 * 60 * 1000),
        )
        launch()
        awaitCard("Давняя")
        openFilters()

        val week = chip(text(R.string.filter_date_week))
        // Строка дат листается вбок сама: докручивать надо до неё, а не до фишки внутри.
        val dates = compose.onNode(hasScrollAction() and hasAnyChild(hasText(text(R.string.filter_date_week))))
        // Половину пути шторка вытягивается сама и только потом листается.
        repeat(5) { if (!week.isDisplayed()) dates.performScrollTo() }
        week.assertIsDisplayed().performClick()
        awaitNoCard("Давняя")
        cards("Меченая").assertCountEquals(1)
    }

    @Test
    fun сброс_в_листе_снимает_и_папку_и_архив() {
        folder("work", "Работа")
        seed(note("В папке").copy(folderId = "work", archived = true), note("В корне"))
        launch()
        val vm = vm()
        scenario!!.onActivity { vm.filter = Filter(folderId = "work", archived = true, favorite = true) }
        awaitNoCard("В корне")
        openFilters()

        // «Сбросить» есть и на плашке папки; нужный — рядом с заголовком листа.
        compose.onNode(hasText(text(R.string.filter_reset)) and hasAnySibling(hasText(text(R.string.filters))))
            .performClick()

        compose.waitUntil(15_000) { vm.filter == Filter() }
        awaitCard("В корне")
    }

    // ------------------------------------------------------------------ календарь

    @Test
    fun календарь_показывает_заметки_выбранного_дня_без_шаблонов() {
        val today = Calendar.getInstance().get(Calendar.DAY_OF_MONTH)
        // Числа 15–22 в сетке из шести недель встречаются ровно один раз.
        val (day, emptyDay) = (15..22).filter { it != today }.let { it[0] to it[1] }
        val noon = Calendar.getInstance().apply {
            set(Calendar.DAY_OF_MONTH, day)
            set(Calendar.HOUR_OF_DAY, 12)
        }.timeInMillis
        seed(
            note("Сегодняшняя"),
            note("Тогдашняя", updatedAt = noon),
            note("Шаблонная").copy(template = true),
        )
        launch()
        awaitCard("Тогдашняя")

        tapChip(R.string.calendar)
        awaitText("Сегодняшняя")
        listOf("Тогдашняя", "Шаблонная").forEach { compose.onAllNodesWithText(it).assertCountEquals(0) }

        compose.onNode(hasText("$day") and hasClickAction()).performClick()
        awaitText("Тогдашняя")
        compose.onAllNodesWithText("Сегодняшняя").assertCountEquals(0)

        compose.onNode(hasText("$emptyDay") and hasClickAction()).performClick()
        awaitText(text(R.string.calendar_empty))
    }

    @Test
    fun из_календаря_обычная_открывается_в_редакторе_а_защищённая_просит_пароль() {
        seed(note("Открытая"), note("Под замком").copy(encrypted = true, body = "AAAA", salt = "1:AAAA"))
        launch()
        awaitCard("Открытая")

        tapChip(R.string.calendar)
        awaitText("Открытая")
        compose.onNode(hasText("Открытая") and hasClickAction()).performClick()
        awaitEditor()

        compose.onNodeWithContentDescription(text(R.string.back)).performClick()
        awaitText("Под замком")
        compose.onNode(hasText("Под замком") and hasClickAction()).performClick()
        awaitText(text(R.string.password))
        compose.onNodeWithText(text(R.string.open_note_action)).assertIsDisplayed()
    }

    // ------------------------------------------------------------------ доступность

    /** Интерактивный узел без единой подписи: TalkBack прочтёт его как «Кнопка». */
    private val unlabeled = hasClickAction() and
        SemanticsMatcher.keyNotDefined(SemanticsProperties.Text) and
        SemanticsMatcher.keyNotDefined(SemanticsProperties.ContentDescription)

    private val switchedOn = SemanticsMatcher("выбран или включён") {
        it.config.getOrElseNullable(SemanticsProperties.Selected) { null } == true ||
            it.config.getOrElseNullable(SemanticsProperties.ToggleableState) { null } == ToggleableState.On
    }

    @Test
    fun в_календаре_все_кнопки_подписаны() {
        launch()
        tapChip(R.string.calendar)
        awaitText(text(R.string.calendar_empty))

        compose.onAllNodes(unlabeled).assertCountEquals(0)
    }

    @Test
    fun выбранный_день_календаря_объявляется_выбранным() {
        launch()
        tapChip(R.string.calendar)
        awaitText(text(R.string.calendar_empty))

        compose.onNode(hasText("16") and hasClickAction()).performClick()
        compose.onNode(hasText("16") and hasClickAction()).assertIsSelected()
    }

    @Test
    fun включённая_фишка_избранного_объявляется_включённой() {
        launch()
        tapChip(R.string.filter_favorites)

        chip(text(R.string.filter_favorites)).assert(switchedOn)
    }

    @Test
    fun строка_фильтра_это_один_переключатель_с_подписью() {
        launch()
        openFilters()

        filterRow(R.string.filter_has_code).performClick()
        // Как в настройках: подпись и состояние в одном узле, а не строка плюс безымянный Switch.
        compose.onNode(hasText(text(R.string.filter_has_code)) and isToggleable()).assert(switchedOn)
    }

    // ------------------------------------------------------------------ что не должно просачиваться

    // ------------------------------------------------------------------ создание в контексте

    @Test
    fun новая_заметка_остаётся_в_открытой_папке() {
        folder("work", "Работа")
        launch()

        tapChip(R.string.folders)
        compose.onNode(hasText("Работа") and hasClickAction()).performClick()

        compose.onNodeWithContentDescription(text(R.string.new_note)).performClick()
        compose.onNodeWithText(text(R.string.plain_note)).performClick()
        compose.onNodeWithContentDescription(text(R.string.note_title_field)).performTextInput("Новая в папке")
        compose.onNodeWithContentDescription(text(R.string.back)).performClick()

        compose.waitUntil(15_000) { liveNotes().any { it.title == "Новая в папке" } }
        assertEquals("work", liveNotes().single().folderId)
        awaitCard("Новая в папке")
    }

    @Test
    fun копия_защищённого_шаблона_остаётся_защищённой() {
        // Одна итерация PBKDF2 вместо боевых: ключ нужен быстро, стойкость здесь ни при чём.
        val salt = "1:" + Crypto.newSalt().b64()
        val blocks = listOf(Block(html = "тайное")).encode()
        val body = Crypto.encrypt(Crypto.noteKey("1234", salt), blocks.toByteArray()).b64()
        seed(note("Секретный шаблон").copy(template = true, encrypted = true, salt = salt, body = body))
        launch()

        tapChip(R.string.templates)
        compose.onNode(hasText("Секретный шаблон") and hasClickAction()).performClick()

        compose.waitUntil(15_000) { liveNotes().any { !it.template } }
        val copy = liveNotes().single { !it.template }
        // Тело копии — тот же шифротекст: она должна остаться защищённой и открываться паролем шаблона.
        assertTrue("копия открытая, а тело у неё — шифротекст", copy.encrypted)
        assertEquals(blocks, Crypto.decrypt(Crypto.noteKey("1234", copy.salt), copy.body.unb64())?.decodeToString())
    }
}
