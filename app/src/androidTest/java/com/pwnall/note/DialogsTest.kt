package com.pwnall.note

import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.Intent
import android.location.LocationManager
import android.net.Uri
import android.system.Os
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityOptionsCompat
import androidx.core.location.LocationManagerCompat
import androidx.fragment.app.FragmentActivity
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.pwnall.note.ui.AppDialog
import com.pwnall.note.ui.ChoiceDialog
import com.pwnall.note.ui.ChoiceRow
import com.pwnall.note.ui.ClockPicker
import com.pwnall.note.ui.ConfirmDialog
import com.pwnall.note.ui.DeleteConfirm
import com.pwnall.note.ui.LocationPickerSheet
import com.pwnall.note.ui.NoticeDialog
import com.pwnall.note.ui.NotesTheme
import com.pwnall.note.ui.SettingsScreen
import com.pwnall.note.ui.SyncScreen
import com.pwnall.note.ui.TopSheet
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.concurrent.thread

/** Общие окна и карточки выбора сами по себе: какая кнопка что вызывает и что слышит TalkBack. */
@RunWith(AndroidJUnit4::class)
class DialogsTest {

    @get:Rule
    val compose = createComposeRule()

    private fun text(id: Int) = InstrumentationRegistry.getInstrumentation().targetContext.getString(id)

    /** Узлы с текстом: заголовок, пояснение и по одному на кнопку — подписи кнопок сливаются с ними. */
    private val texts = SemanticsMatcher.keyIsDefined(SemanticsProperties.Text)

    @Test
    fun удаление_различает_отмену_и_согласие() {
        var dismissed = 0
        var confirmed = 0
        compose.setContent {
            NotesTheme { DeleteConfirm(title = "Т", message = "М", onDismiss = { dismissed++ }) { confirmed++ } }
        }

        compose.onNodeWithText("Т").assertIsDisplayed()
        compose.onNodeWithText("М").assertIsDisplayed()
        compose.onNodeWithText(text(R.string.cancel)).performClick()
        compose.runOnIdle { assertEquals(1 to 0, dismissed to confirmed) }

        compose.onNodeWithText(text(R.string.delete)).performClick()
        compose.runOnIdle { assertEquals(1 to 1, dismissed to confirmed) }
    }

    /** На телефоне оно выключено: панель говорит это и ведёт в настройки, а не ждёт без конца. Включили — ищет. */
    @Test
    fun выключенное_местоположение_не_ждут_без_конца() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext
        val manager = app.getSystemService(LocationManager::class.java)
        instrumentation.uiAutomation.grantRuntimePermission(app.packageName, Manifest.permission.ACCESS_FINE_LOCATION)
        instrumentation.uiAutomation.grantRuntimePermission(app.packageName, Manifest.permission.ACCESS_COARSE_LOCATION)
        fun turn(on: Boolean) {
            instrumentation.uiAutomation.executeShellCommand("settings put secure location_mode ${if (on) 3 else 0}").close()
            compose.waitUntil(15_000) { LocationManagerCompat.isLocationEnabled(manager) == on }
        }
        val was = LocationManagerCompat.isLocationEnabled(manager)
        turn(false)
        try {
            compose.setContent { NotesTheme { LocationPickerSheet(onPin = {}, onCancel = {}) } }
            compose.onNodeWithText(text(R.string.location_failed)).assertIsDisplayed()
            compose.onNode(hasText(text(R.string.settings)) and hasClickAction()).assertIsEnabled()

            turn(true)
            compose.waitUntil(15_000) { compose.onAllNodesWithText(text(R.string.location_failed)).fetchSemanticsNodes().isEmpty() }
            compose.onAllNodesWithText(text(R.string.settings)).assertCountEquals(0)
        } finally {
            turn(was)
        }
    }

    /** Лёжа циферблат рядом с часами накрывал минуты и был обрезан: в низком окне время набирают. */
    @Test
    @OptIn(ExperimentalMaterial3Api::class)
    fun в_низком_окне_время_набирают() {
        var height by mutableIntStateOf(400)
        compose.setContent {
            val window = with(LocalDensity.current) { IntSize(800.dp.roundToPx(), height.dp.roundToPx()) }
            CompositionLocalProvider(LocalWindowInfo provides object : WindowInfo {
                override val isWindowFocused = true
                override val containerSize = window
            }) { NotesTheme { ClockPicker(rememberTimePickerState()) } }
        }
        assertTrue(compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty())

        height = 800
        compose.waitForIdle()
        compose.onAllNodes(hasSetTextAction()).assertCountEquals(0)
    }

    @Test
    fun своя_надпись_заменяет_удалить_а_пустое_пояснение_не_рисуется() {
        compose.setContent {
            NotesTheme { DeleteConfirm(title = "Т", message = "", confirmLabel = "Стереть", onDismiss = {}) {} }
        }

        compose.onNodeWithText("Стереть").assertIsDisplayed()
        compose.onAllNodesWithText(text(R.string.delete)).assertCountEquals(0)
        // Заголовок и две кнопки — пустой строки между ними нет.
        compose.onAllNodes(texts).assertCountEquals(3)
    }

    @Test
    fun кнопка_назад_закрывает_подтверждение_удаления() {
        var dismissed = 0
        var confirmed = 0
        compose.setContent {
            NotesTheme { DeleteConfirm(title = "Т", onDismiss = { dismissed++ }) { confirmed++ } }
        }
        compose.onNodeWithText("Т").assertIsDisplayed()

        Espresso.pressBack()

        compose.runOnIdle { assertEquals(1 to 0, dismissed to confirmed) }
    }

    @Test
    fun уведомление_закрывается_своей_единственной_кнопкой() {
        var dismissed = 0
        var step by mutableIntStateOf(0)
        compose.setContent {
            NotesTheme {
                if (step == 0) NoticeDialog(title = "Сохранено", onDismiss = { dismissed++ })
                else NoticeDialog(title = "Сохранено", label = "Ясно", onDismiss = {})
            }
        }

        compose.onAllNodes(hasClickAction()).assertCountEquals(1)
        compose.onNodeWithText(text(R.string.got_it)).performClick()
        compose.runOnIdle {
            assertEquals(1, dismissed)
            step = 1
        }

        compose.onNodeWithText("Ясно").assertIsDisplayed()
        compose.onAllNodesWithText(text(R.string.got_it)).assertCountEquals(0)
    }

    @Test
    fun вопрос_без_своей_надписи_отказа_предлагает_отмену() {
        var dismissed = 0
        var confirmed = 0
        compose.setContent {
            NotesTheme {
                ConfirmDialog(
                    icon = R.drawable.ic_check,
                    title = "Продолжить?",
                    confirmLabel = "Да",
                    onDismiss = { dismissed++ },
                ) { confirmed++ }
            }
        }

        compose.onNodeWithText(text(R.string.cancel)).performClick()
        compose.runOnIdle { assertEquals(1 to 0, dismissed to confirmed) }
        compose.onNodeWithText("Да").performClick()
        compose.runOnIdle { assertEquals(1 to 1, dismissed to confirmed) }
    }

    @Test
    fun карточка_выбора_сообщает_выбрана_ли_она() {
        compose.setContent {
            NotesTheme {
                Column {
                    ChoiceRow(title = "Выбранная", onClick = {}, selected = true)
                    ChoiceRow(title = "Другая", onClick = {}, selected = false)
                    // Действие, а не вариант: «не выбрана» о нём говорить нельзя.
                    ChoiceRow(title = "Действие", onClick = {})
                }
            }
        }

        compose.onNode(hasText("Выбранная") and hasClickAction()).assertIsSelected()
        compose.onNode(hasText("Другая") and hasClickAction()).assertIsNotSelected()
        compose.onNode(hasText("Действие") and hasClickAction())
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected))
    }

    @Test
    fun удаление_в_карточке_выбора_нажимается_отдельно() {
        var clicked = 0
        var deleted = 0
        compose.setContent {
            NotesTheme {
                ChoiceRow(title = "Модель", onClick = { clicked++ }, selected = true, onDelete = { deleted++ })
            }
        }

        // Два отдельных узла: карточка и «Удалить», а не один слитый.
        compose.onNode(hasText("Модель") and hasClickAction()).assert(!hasText(text(R.string.delete)))
        compose.onNode(hasText(text(R.string.delete)) and hasClickAction()).performClick()
        compose.runOnIdle { assertEquals(0 to 1, clicked to deleted) }

        compose.onNode(hasText("Модель") and hasClickAction()).performClick()
        compose.runOnIdle { assertEquals(1 to 1, clicked to deleted) }
    }

    @Test
    fun окно_выбора_без_пояснения_закрывается_отменой() {
        var dismissed = 0
        compose.setContent {
            NotesTheme {
                ChoiceDialog(icon = R.drawable.ic_check, title = "Формат", onDismiss = { dismissed++ }) {
                    ChoiceRow(title = "Вариант", onClick = {})
                }
            }
        }

        // Заголовок, карточка и «Отмена» — места под пустое пояснение нет.
        compose.onAllNodes(texts).assertCountEquals(3)
        compose.onNodeWithText(text(R.string.cancel)).performClick()
        compose.runOnIdle { assertEquals(1, dismissed) }
    }

    @Test
    fun в_окне_выбора_листаются_карточки_а_отмена_стоит_на_месте() {
        var picked = -1
        compose.setContent {
            NotesTheme {
                ChoiceDialog(icon = R.drawable.ic_check, title = "Движок", onDismiss = {}) {
                    repeat(30) { ChoiceRow(title = "Вариант $it", onClick = { picked = it }) }
                }
            }
        }

        compose.onNodeWithText(text(R.string.cancel)).assertIsDisplayed()
        compose.onNodeWithText("Вариант 29").performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(29, picked) }
    }

    @Test
    fun в_окне_с_полями_листается_содержимое_а_кнопки_стоят_на_месте() {
        compose.setContent {
            NotesTheme {
                AppDialog(
                    onDismissRequest = {},
                    title = { Text("Метка") },
                    text = { repeat(60) { Text("Строка $it") } },
                    confirmButton = { Text("Готово") },
                )
            }
        }

        listOf("Метка", "Готово").forEach { compose.onNodeWithText(it).assertIsDisplayed() }
        compose.onNodeWithText("Строка 59").performScrollTo().assertIsDisplayed()
        listOf("Метка", "Готово").forEach { compose.onNodeWithText(it).assertIsDisplayed() }
    }

    @Test
    fun длинный_заголовок_не_выталкивает_из_окна_ни_пояснение_ни_кнопки() {
        compose.setContent {
            NotesTheme { DeleteConfirm(title = "Очень длинное имя ".repeat(60), message = "Пояснение", onDismiss = {}) {} }
        }

        compose.onNodeWithText(text(R.string.delete)).assertIsDisplayed()
        compose.onNodeWithText("Пояснение").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.cancel)).assertIsDisplayed()
    }

    /** Системный выбор файла, за который отвечает тест: [request] — последний запрос. */
    private class Results : ActivityResultRegistryOwner {
        private var request = 0
        var asked = 0
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                request = requestCode
                asked++
            }
        }

        fun answer(file: File) {
            activityResultRegistry.dispatchResult(request, Activity.RESULT_OK, Intent().setData(Uri.fromFile(file)))
        }
    }

    /** Окно с итогом зовётся по тому, что делали: неудача ввоза под словом «Экспорт» звучит как потеря копии. */
    @Test
    fun итог_восстановления_и_ввоза_не_зовётся_экспортом() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        TestVault.ensure(context)
        val vm = NotesVm(context.applicationContext as Application)
        val broken = File.createTempFile("copy", ".json", context.cacheDir).apply { writeText("{}") }
        val results = Results()
        val window = compose.runOnUiThread { FragmentActivity() }
        compose.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides results) {
                NotesTheme { SettingsScreen(vm, window, {}, {}, {}) }
            }
        }
        fun press(id: Int) {
            compose.onNodeWithText(text(id)).performSemanticsAction(SemanticsActions.OnClick)
            compose.waitForIdle()
        }
        // Строка настроек под окном зовётся так же, как и само окно.
        fun titled(id: Int) {
            compose.waitUntil(15_000) { compose.onAllNodesWithText(text(id)).fetchSemanticsNodes().size == 2 }
            compose.onAllNodesWithText(text(R.string.export)).assertCountEquals(0)
        }
        try {
            press(R.string.import_export)
            press(R.string.restore_backup)
            press(R.string.choose_file)
            compose.runOnUiThread { results.answer(broken) }
            compose.waitUntil(15_000) { compose.onAllNodesWithText(broken.name).fetchSemanticsNodes().isNotEmpty() }
            press(R.string.restore)
            compose.waitUntil(15_000) { compose.onAllNodesWithText(text(R.string.restore_failed)).fetchSemanticsNodes().isNotEmpty() }
            titled(R.string.restore_backup)
            press(R.string.done)

            press(R.string.import_notes)
            compose.runOnUiThread { results.answer(broken) }
            titled(R.string.import_notes)
        } finally {
            broken.delete()
        }
    }

    /** Окончившийся ввоз погасил бы полосу и экран под выгрузкой, а с экраном её оборвал бы замок. */
    @Test
    fun пока_идёт_выгрузка_ни_восстановление_ни_ввоз_не_начинаются() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        TestVault.ensure(context)
        val vm = NotesVm(context.applicationContext as Application)
        // Медленное облако: выгрузка стоит, пока файл не начнут читать.
        val slow = File(context.cacheDir, "slow-export.zip").apply { delete() }
        Os.mkfifo(slow.path, 0b110_000_000)
        val results = Results()
        val window = compose.runOnUiThread { FragmentActivity() }
        runBlocking {
            vm.startup.join()
            Vault.db().clearAllTables()
            Vault.db().notes().put(Note(id = "live", title = "живая"))
        }
        compose.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides results) {
                NotesTheme { SettingsScreen(vm, window, {}, {}, {}) }
            }
        }
        fun press(id: Int) {
            compose.onNodeWithText(text(id)).performSemanticsAction(SemanticsActions.OnClick)
            compose.waitForIdle()
        }
        compose.waitUntil(15_000) { vm.notes.value.isNotEmpty() }
        try {
            press(R.string.import_export)
            press(R.string.export_notes)
            press(R.string.export_markdown)
            compose.runOnUiThread { results.answer(slow) }
            compose.waitForIdle()
            val asked = results.asked

            press(R.string.restore_backup)
            compose.onAllNodesWithText(text(R.string.choose_file)).assertCountEquals(0)
            press(R.string.import_notes)
            assertEquals("ввоз открыл выбор файла посреди выгрузки", asked, results.asked)

            thread(isDaemon = true) { slow.inputStream().use { it.readBytes() } }
            compose.waitUntil(15_000) { compose.onAllNodesWithText(text(R.string.done)).fetchSemanticsNodes().isNotEmpty() }
            press(R.string.done)
            press(R.string.import_notes)
            assertEquals(asked + 1, results.asked)
        } finally {
            slow.delete()
            Vault.db().clearAllTables()
        }
    }

    /** Защищённые заметки в Markdown и PDF не идут: итог их называет, а из одних защищённых пустого файла не выходит. */
    @Test
    fun выгрузка_называет_защищённые_заметки_которых_в_ней_нет() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        TestVault.ensure(context)
        val vm = NotesVm(context.applicationContext as Application)
        val target = File.createTempFile("notes", ".zip", context.cacheDir)
        val results = Results()
        val window = compose.runOnUiThread { FragmentActivity() }
        runBlocking {
            vm.startup.join()
            Vault.db().clearAllTables()
            Vault.db().notes().put(Note(id = "live", title = "живая"))
            repeat(2) { Vault.db().notes().put(Note(id = "locked-$it", encrypted = true)) }
        }
        compose.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides results) {
                NotesTheme { SettingsScreen(vm, window, {}, {}, {}) }
            }
        }
        fun press(id: Int) {
            compose.onNodeWithText(text(id)).performSemanticsAction(SemanticsActions.OnClick)
            compose.waitForIdle()
        }
        fun told(count: Int) {
            val message = context.getString(R.string.export_markdown_done, count) + "\n\n" + context.getString(R.string.export_protected_left, 2)
            compose.waitUntil(15_000) { compose.onAllNodesWithText(message).fetchSemanticsNodes().isNotEmpty() }
            press(R.string.done)
        }
        try {
            compose.waitUntil(15_000) { vm.notes.value.size == 3 }
            press(R.string.import_export)
            press(R.string.export_notes)
            press(R.string.export_markdown)
            compose.runOnUiThread { results.answer(target) }
            told(1)

            runBlocking { Vault.db().notes().put(Note(id = "live", title = "живая", encrypted = true, deletedAt = 1)) }
            compose.waitUntil(15_000) { vm.notes.value.size == 2 }
            val asked = results.asked
            for (format in listOf(R.string.export_markdown, R.string.export_pdf)) {
                press(R.string.export_notes)
                press(format)
                told(0)
            }
            assertEquals("под пустую выгрузку выбирали файл", asked, results.asked)
        } finally {
            target.delete()
            Vault.db().clearAllTables()
        }
    }

    /** Корзина едет в копию вместе со всеми: окно обещает столько же заметок, сколько назовёт итог, и о корзине говорит. */
    @Test
    fun окно_копии_считает_и_корзину() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        TestVault.ensure(context)
        val vm = NotesVm(context.applicationContext as Application)
        val target = File.createTempFile("copy", ".zip", context.cacheDir)
        val results = Results()
        val window = compose.runOnUiThread { FragmentActivity() }
        runBlocking {
            vm.startup.join()
            Vault.db().clearAllTables()
            Vault.db().notes().put(Note(id = "live", title = "живая"))
            Vault.db().notes().put(Note(id = "gone", title = "удалённая", deletedAt = System.currentTimeMillis()))
        }
        compose.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides results) {
                NotesTheme { SettingsScreen(vm, window, {}, {}, {}) }
            }
        }
        try {
            for (step in listOf(R.string.import_export, R.string.export_notes, R.string.export_backup)) {
                compose.onNodeWithText(text(step)).performSemanticsAction(SemanticsActions.OnClick)
                compose.waitForIdle()
            }
            val promised = context.getString(R.string.export_dialog_msg, 2) + "\n" + text(R.string.trash) + ": 1"
            compose.waitUntil(15_000) { compose.onAllNodesWithText(promised).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(text(R.string.encrypt_archive)).performSemanticsAction(SemanticsActions.OnClick)
            compose.onNodeWithText(text(R.string.export)).performSemanticsAction(SemanticsActions.OnClick)
            compose.runOnUiThread { results.answer(target) }
            compose.waitUntil(15_000) {
                compose.onAllNodesWithText(context.getString(R.string.export_done, 2)).fetchSemanticsNodes().isNotEmpty()
            }
        } finally {
            target.delete()
            Vault.db().clearAllTables()
        }
    }

    /** Хранилище закрылось, пока собиралась опись: экран говорит, что проход не вышел, а не роняет приложение. */
    @Test
    fun опись_для_синхронизации_без_хранилища_не_роняет() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        TestVault.ensure(context)
        val vm = NotesVm(context.applicationContext as Application)
        val window = compose.runOnUiThread { FragmentActivity() }
        compose.setContent { NotesTheme { SyncScreen(vm, window) {} } }
        try {
            // Замок закрывает хранилище уже после того, как экран его взял.
            Vault.current!!.space.close()
            compose.onNodeWithText(text(R.string.sync_receive)).performClick()
            compose.waitUntil(15_000) { compose.onAllNodesWithText(text(R.string.sync_broken)).fetchSemanticsNodes().isNotEmpty() }
        } finally {
            TestVault.lock(compose)
            TestVault.ensure(context)
        }
    }

    /** Система уничтожила окно за системным выбором файла: ответ приходит, а пароль копии пропал вместе с вьюмоделью. */
    @Test
    fun обещанная_зашифрованной_копия_без_пароля_не_пишется() {
        TestVault.ensure(InstrumentationRegistry.getInstrumentation().targetContext)
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val vm = NotesVm(app)
        val target = File.createTempFile("copy", ".notes", app.cacheDir)
        val results = Results()
        val window = compose.runOnUiThread { FragmentActivity() }
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides results) {
                NotesTheme { SettingsScreen(vm, window, {}, {}, {}) }
            }
        }
        try {
            for (step in listOf(R.string.import_export, R.string.export_notes, R.string.export_backup)) {
                compose.onNodeWithText(text(step)).performSemanticsAction(SemanticsActions.OnClick)
                compose.waitForIdle()
            }
            for (field in listOf(R.string.archive_password, R.string.repeat)) {
                compose.onNode(hasText(text(field)) and hasSetTextAction()).performTextInput("пароль копии")
            }
            compose.onNodeWithText(text(R.string.export)).performSemanticsAction(SemanticsActions.OnClick)
            compose.runOnIdle { vm.exportPassword = null }
            restoration.emulateSavedInstanceStateRestore()

            compose.runOnUiThread { results.answer(target) }
            compose.waitUntil(15_000) { compose.onAllNodesWithText(text(R.string.export_failed)).fetchSemanticsNodes().isNotEmpty() }
            assertEquals("копия легла без пароля", 0L, target.length())
        } finally {
            target.delete()
        }
    }

    @Test
    fun верхняя_шторка_закрывается_назад_только_когда_уехала() {
        var dismissed = 0
        var open by mutableStateOf(true)
        compose.setContent {
            // Как на экранах: по onDismiss шторку убирают из композиции.
            NotesTheme { if (open) TopSheet(onDismiss = { dismissed++; open = false }) { Text("Пункт") } }
        }

        compose.onNodeWithText("Пункт").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, dismissed) }

        compose.mainClock.autoAdvance = false
        Espresso.pressBack()
        compose.mainClock.advanceTimeByFrame()
        // Шторка ещё едет вверх: убери окно сейчас — анимация оборвалась бы на середине.
        compose.onNodeWithText("Пункт").assertExists()
        assertEquals(0, dismissed)

        compose.mainClock.autoAdvance = true
        compose.runOnIdle { assertEquals(1, dismissed) }
        compose.onAllNodesWithText("Пункт").assertCountEquals(0)
    }
}
