package com.pwnall.note

import android.app.Application
import android.content.Context
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.longClick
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
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Корзина, папки и шаблоны: удалённое возвращается или стирается только по явному «да», удаление папки
 * не уносит её содержимое, а шаблон даёт новую заметку и сам остаётся шаблоном.
 */
@RunWith(AndroidJUnit4::class)
class TrashFoldersTest {

    @get:Rule
    val compose = createEmptyComposeRule()

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val db = Db.get(context)
    private lateinit var scenario: ActivityScenario<MainActivity>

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
        if (::scenario.isInitialized) scenario.close()
        runBlocking { db.clearAllTables() }
    }

    // ------------------------------------------------------------------ помощники

    private fun text(id: Int) = context.getString(id)

    private fun note(id: String, title: String, text: String = "") =
        Note(id = id, title = title, body = listOf(Block(html = text)).encode(), preview = text, plain = text)

    private fun seed(vararg notes: Note) = runBlocking { notes.forEach { db.notes().put(it) } }

    private fun folders(vararg folders: Folder) = runBlocking { folders.forEach { db.folders().put(it) } }

    private fun stored(id: String) = runBlocking { db.notes().byId(id) }

    private fun live() = runBlocking { db.notes().all().first() }

    private fun folderList() = runBlocking { db.folders().list() }

    /** Та же вьюмодель, что у экрана: `viewModel()` берёт её из хранилища activity по тому же ключу. */
    private fun vmOf(activity: MainActivity) = ViewModelProvider(activity)[Vault.current!!.id, NotesVm::class.java]

    private val vm: NotesVm
        get() {
            lateinit var found: NotesVm
            scenario.onActivity { found = vmOf(it) }
            return found
        }

    /** Запускает приложение; [screen] — сразу поверх списка, как если бы туда пришли сами. */
    private fun launch(screen: Screen? = null) {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        // Приложение рисуется только после переноса данных и чтения настроек — простой Compose их не ждёт.
        await(hasContentDescription(text(R.string.search_hint)))
        if (screen != null) scenario.onActivity { vmOf(it).stack.value = listOf(Screen.Notes, screen) }
    }

    private fun has(matcher: SemanticsMatcher) = compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()

    /** Room отдаёт строки в фоне: ждём сам узел, а не простой Compose. */
    private fun await(matcher: SemanticsMatcher) = compose.waitUntil(15_000) { has(matcher) }

    private fun gone(matcher: SemanticsMatcher) = compose.waitUntil(15_000) { !has(matcher) }

    private fun card(title: String) = hasContentDescription(title, substring = true)

    private fun inDialog(label: String) = hasText(label) and hasAnyAncestor(isDialog())

    /** Строка папки: текст поля ввода с тем же именем кнопкой не считается. */
    private fun row(name: String) = hasText(name) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)

    private fun nameField() = compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))

    private fun done() = compose.onNode(inDialog(text(R.string.done)))

    private fun back() = compose.onNodeWithContentDescription(text(R.string.back)).performClick()

    private fun chip(label: Int) =
        compose.onNode(hasText(text(label)) and hasClickAction()).performScrollTo().performClick()

    private fun menuOf(folder: String, item: Int) {
        compose.onNode(hasContentDescription(text(R.string.more)) and hasAnyAncestor(row(folder))).performClick()
        compose.onNodeWithText(text(item)).performClick()
    }

    private fun askDelete(title: String) {
        compose.onNodeWithContentDescription(title, substring = true).performTouchInput { longClick() }
        compose.onNodeWithText(text(R.string.delete)).performClick()
    }

    private fun now() = System.currentTimeMillis()

    // ------------------------------------------------------------------ корзина

    @Test
    fun удаление_из_списка_спрашивает_и_уносит_заметку_в_корзину() {
        seed(note("a", "Покупки", "молоко"))
        launch()
        await(card("Покупки"))

        askDelete("Покупки")
        compose.onNode(inDialog(text(R.string.delete_note_q))).assertIsDisplayed()
        compose.onNode(inDialog(text(R.string.trash_hint))).assertIsDisplayed()
        compose.onNode(inDialog(text(R.string.cancel))).performClick()
        compose.onNode(card("Покупки")).assertIsDisplayed()
        assertEquals(0L, stored("a")!!.deletedAt)

        askDelete("Покупки")
        compose.onNode(inDialog(text(R.string.delete))).performClick()
        gone(card("Покупки"))
        assertTrue(stored("a")!!.deletedAt > 0)
    }

    @Test
    fun корзина_показывает_удалённое_и_возвращает_его_в_список() {
        seed(
            note("a", "Покупки", "молоко").copy(deletedAt = now()),
            // Раньше выброшена — в корзине ниже: первая кнопка «Восстановить» у «Покупок».
            Note(id = "s", title = "Сейф", encrypted = true, deletedAt = now() - 60_000),
        )
        launch()
        compose.onNodeWithContentDescription(text(R.string.settings)).performClick()
        compose.onNode(hasText(text(R.string.trash)) and hasClickAction()).performScrollTo().performClick()
        await(hasText("Покупки"))
        compose.onNodeWithText("молоко").assertIsDisplayed()
        // У защищённой заметки текст не прочесть — вместо превью пометка.
        compose.onNodeWithText("Сейф").assertIsDisplayed()
        compose.onNodeWithText(text(R.string.protected_note)).assertIsDisplayed()

        compose.onAllNodesWithText(text(R.string.restore))[0].performClick()
        gone(hasText("Покупки"))
        assertEquals(0L, stored("a")!!.deletedAt)

        back() // корзина → настройки
        back() // настройки → список
        await(card("Покупки"))
    }

    @Test
    fun удаление_насовсем_стирает_заметку_вместе_с_историей() {
        seed(note("a", "Покупки", "молоко").copy(deletedAt = now()))
        runBlocking { db.revisions().put(Revision(noteId = "a", title = "Покупки", body = "[]", at = 1)) }
        launch(Screen.Trash)
        await(hasText("Покупки"))

        compose.onNodeWithText(text(R.string.delete_forever)).performClick()
        compose.onNode(inDialog(text(R.string.delete_note_q))).assertIsDisplayed()
        compose.onNode(inDialog(text(R.string.delete_note_msg))).assertIsDisplayed()
        compose.onNode(inDialog(text(R.string.cancel))).performClick()
        compose.onNodeWithText("Покупки").assertIsDisplayed()
        assertNotNull(stored("a"))

        compose.onNodeWithText(text(R.string.delete_forever)).performClick()
        compose.onNode(inDialog(text(R.string.delete_forever))).performClick()
        await(hasText(text(R.string.trash_empty)))
        assertNull(stored("a"))
        assertTrue(runBlocking { db.revisions().byNote("a") }.isEmpty())
    }

    @Test
    fun очистка_корзины_стирает_только_корзину() {
        seed(
            note("a", "Покупки", "молоко").copy(deletedAt = now()),
            note("b", "Рецепт", "мука").copy(deletedAt = now()),
            note("c", "Живая", "текст"),
        )
        launch(Screen.Trash)
        await(hasText("Рецепт"))
        val empty = hasText(text(R.string.empty_trash)) and hasClickAction()

        compose.onNode(empty).performClick()
        compose.onNode(inDialog(text(R.string.empty_trash_msg))).assertIsDisplayed()
        compose.onNode(inDialog(text(R.string.delete_forever))).performClick()

        await(hasText(text(R.string.trash_empty)))
        // Кнопка есть, только пока есть что чистить.
        compose.onNode(empty).assertDoesNotExist()
        assertTrue(runBlocking { db.notes().trashed().first() }.isEmpty())
        assertNotNull(stored("c"))
    }

    @Test
    fun корзина_сама_вычищает_только_то_что_лежит_дольше_срока() = runBlocking {
        val day = 24L * 60 * 60 * 1000
        db.notes().put(note("old", "Старая").copy(deletedAt = now() - (TRASH_DAYS + 1) * day))
        db.notes().put(note("fresh", "Свежая").copy(deletedAt = now() - (TRASH_DAYS - 1) * day))

        NotesVm(app).startup.join()

        assertNull(db.notes().byId("old"))
        assertNotNull(db.notes().byId("fresh"))
    }

    // ------------------------------------------------------------------ папки

    @Test
    fun у_новой_папки_должно_быть_имя() {
        launch(Screen.Folders)
        compose.onNodeWithContentDescription(text(R.string.folder_new)).performClick()

        done().assertIsNotEnabled()
        nameField().performTextInput("   ")
        done().assertIsNotEnabled()
        nameField().performTextClearance()
        nameField().performTextInput("Работа")
        done().assertIsEnabled().performClick()

        await(row("Работа") and hasText("0"))
    }

    @Test
    fun поле_имени_папки_не_берёт_больше_60_знаков() {
        launch(Screen.Folders)
        compose.onNodeWithContentDescription(text(R.string.folder_new)).performClick()
        nameField().performTextInput("ы".repeat(70))
        nameField().assert(hasText("ы".repeat(60)))
        done().performClick()
        compose.waitUntil(15_000) { folderList().size == 1 }
        assertEquals("ы".repeat(60), folderList().single().name)
    }

    @Test
    fun подпапка_видна_сразу_и_прячется_шевроном() {
        folders(Folder(id = "w", name = "Работа"))
        launch(Screen.Folders)
        await(row("Работа"))

        menuOf("Работа", R.string.folder_new)
        nameField().performTextInput("Проекты")
        done().performClick()
        // Родитель раскрывается сам: без этого новая подпапка «пропала» бы сразу после создания.
        await(row("Проекты"))
        assertEquals("w", folderList().single { it.name == "Проекты" }.parentId)

        compose.onNodeWithContentDescription(text(R.string.collapse)).performClick()
        gone(row("Проекты"))
        compose.onNodeWithContentDescription(text(R.string.expand)).performClick()
        await(row("Проекты"))
    }

    @Test
    fun переименование_начинается_со_старого_имени() {
        folders(Folder(id = "w", name = "Работа"))
        launch(Screen.Folders)
        await(row("Работа"))

        menuOf("Работа", R.string.rename)
        nameField().assert(hasText("Работа"))
        nameField().performTextClearance()
        done().assertIsNotEnabled()
        nameField().performTextInput("Дела")
        done().performClick()

        await(row("Дела"))
        compose.onNode(row("Работа")).assertDoesNotExist()
        assertEquals(listOf("Дела"), folderList().map { it.name })
    }

    @Test
    fun удаление_папки_не_удаляет_её_содержимое() {
        folders(Folder(id = "w", name = "Работа"), Folder(id = "p", name = "Проекты", parentId = "w"))
        seed(note("n", "Отчёт", "цифры").copy(folderId = "w"))
        launch()
        scenario.onActivity { vmOf(it).filter = Filter(folderId = "w") }
        await(card("Отчёт"))
        compose.onNodeWithText(text(R.string.filter_reset)).assertIsDisplayed()

        chip(R.string.folders)
        await(row("Работа"))
        menuOf("Работа", R.string.delete)
        compose.onNode(inDialog("Работа")).assertIsDisplayed()
        compose.onNode(inDialog(text(R.string.folder_delete_hint))).assertIsDisplayed()
        compose.onNode(inDialog(text(R.string.delete))).performClick()

        gone(row("Работа"))
        // Подпапка поднялась на уровень удалённой — теперь она в корне и видна без раскрытия.
        await(row("Проекты"))
        assertEquals("", folderList().single { it.id == "p" }.parentId)
        assertEquals("", stored("n")!!.folderId)
        compose.waitUntil(15_000) { vm.filter.folderId == null }

        back()
        await(card("Отчёт"))
        compose.onNodeWithText(text(R.string.filter_reset)).assertDoesNotExist()
    }

    @Test
    fun выбранная_папка_оставляет_в_списке_только_свои_заметки() {
        folders(Folder(id = "w", name = "Работа"))
        seed(note("n", "Отчёт", "цифры").copy(folderId = "w"), note("r", "Рецепт", "мука"))
        launch()
        await(card("Рецепт"))

        chip(R.string.folders)
        compose.onNode(row("Работа")).performClick()
        await(card("Отчёт"))
        compose.onNodeWithText("Работа").assertIsDisplayed()
        compose.onNode(card("Рецепт")).assertDoesNotExist()

        compose.onNodeWithText(text(R.string.filter_reset)).performClick()
        await(card("Рецепт"))
        compose.onNode(card("Отчёт")).assertIsDisplayed()

        chip(R.string.folders)
        compose.onNode(row("Работа")).performClick()
        gone(card("Рецепт"))
        chip(R.string.folders)
        compose.onNode(row(text(R.string.folder_root))).performClick()
        await(card("Рецепт"))
        compose.onNode(card("Отчёт")).assertIsDisplayed()
        assertNull(vm.filter.folderId)
    }

    // ------------------------------------------------------------------ шаблоны

    @Test
    fun без_шаблонов_экран_подсказывает_как_их_завести() {
        launch(Screen.Templates)
        compose.onNodeWithText(text(R.string.templates_empty)).assertIsDisplayed()
    }

    @Test
    fun шаблон_даёт_новую_заметку_и_сам_остаётся_шаблоном() {
        val template = note("t", "Шаблон встречи", "Повестка").copy(template = true)
        seed(template)
        launch(Screen.Templates)
        await(hasText("Повестка"))

        compose.onNode(hasText("Шаблон встречи") and hasClickAction()).performClick()
        compose.waitUntil(15_000) {
            has(hasContentDescription(text(R.string.note_title_field)) and hasText("Шаблон встречи"))
        }
        val copy = live().single { it.id != "t" }
        assertFalse(copy.template)
        assertEquals(listOf("Повестка"), decodeBlocks(copy.body).map { it.html })
        assertEquals(template, stored("t"))

        back()
        await(card("Шаблон встречи"))
        chip(R.string.templates)
        await(hasText("Повестка") and hasClickAction())
    }

    @Test
    fun заметка_из_шаблона_ложится_в_открытую_папку() = runBlocking {
        val template = note("t", "Шаблон", "Повестка").copy(template = true)
        db.notes().put(template)
        val model = NotesVm(app).also { it.startup.join() }
        model.filter = Filter(folderId = "f")

        assertEquals("f", model.newFromTemplate(template).folderId)
    }
}
