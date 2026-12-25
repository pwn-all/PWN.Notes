package com.pwnall.note

import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.pwnall.note.ui.counted
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.KeyStore

/**
 * Границы сеанса: замок дожидается работы клиентов — вьюмоделей всех окон — и начатых записей до
 * последней записи, пока сеанс ещё опубликован, а запись после него отменяется, а не падает в закрытую
 * базу. Здесь же быстрый вход, которому нечего открыть, вход, опоздавший к уже открытому сеансу,
 * присланное, которое оборвал замок, ошибка последнего сохранения, напоминание заметки на её пути
 * через корзину и подписи напоминаний защищённой и переименованной заметки.
 */
@RunWith(AndroidJUnit4::class)
class SessionLifecycleTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val app = ApplicationProvider.getApplicationContext<Application>()

    @Before fun clean() = runBlocking {
        TestVault.ensure(context)
        Vault.db().clearAllTables()
        assertTrue(Vault.current!!.persist.flush())
    }

    /** Тесты закрывают хранилище, а следующий класс берёт базу прямо в конструкторе. */
    @After fun restore() {
        TestVault.ensure(context)
    }

    @Test fun замок_ждёт_работу_клиента_и_её_запись_доходит_до_контейнера() = runBlocking {
        val session = Vault.current!!
        val client = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        session.attach(client.coroutineContext.job)
        val gate = CompletableDeferred<Unit>()
        val seen = CompletableDeferred<Vault?>()
        try {
            // Как save(): входит в защищённую от отмены запись сразу, а не после диспетчеризации — иначе замок
            // успевал отменить ещё не начатую корутину, и ждать ему было некого.
            client.launch(start = CoroutineStart.UNDISPATCHED) {
                // Начатая запись доводится до конца и после отмены.
                withContext(NonCancellable) {
                    gate.await()
                    // Уборка клиентов (напоминания, файлы) находит сеанс через Vault.current.
                    seen.complete(Vault.current)
                    session.db.notes().put(Note(id = "client", title = "клиент"))
                }
            }
            val locking = launch(Dispatchers.IO) { Vault.lock() }
            delay(500)
            assertTrue("замок не дождался клиента", locking.isActive)
            gate.complete(Unit)
            withTimeout(10_000) { locking.join() }
            assertFalse(client.isActive)
            assertSame("сеанс снят с публикации раньше, чем дождались клиента", session, seen.await())
        } finally {
            // Упавшая проверка не должна оставить клиента ждать вечно: следующий замок ждал бы его.
            gate.complete(Unit)
        }
        TestVault.ensure(context)
        assertEquals("клиент", Vault.db().note("client")?.title)
    }

    @Test fun запись_вьюмодели_начатая_перед_замком_доходит_до_контейнера() = runBlocking {
        val vm = NotesVm(app).also { it.startup.join() }
        // Сохранение редактора на уходе в фон, и сразу замок — без flushSaves.
        vm.save(Note(id = "before-lock", title = "до замка"))
        Vault.lock()
        TestVault.ensure(context)
        assertEquals("до замка", Vault.db().note("before-lock")?.title)
    }

    @Test fun замок_сначала_даёт_дописать_редакторам_всех_окон() = runBlocking {
        val vm = NotesVm(app).also { it.startup.join() }
        // Редактор второго окна: набранное ещё не сохранялось, а замок пришёл из первого.
        Vault.current!!.editors += { vm.save(Note(id = "other-window", title = "второе окно")) }
        Vault.lock()
        TestVault.ensure(context)
        assertEquals("второе окно", Vault.db().note("other-window")?.title)
    }

    @Test fun замок_останавливает_вьюмодели_обоих_окон() = runBlocking {
        // launchMode standard: два окна — две вьюмодели одного сеанса.
        val first = NotesVm(app).also { it.startup.join() }
        val second = NotesVm(app).also { it.startup.join() }
        Vault.lock()
        assertFalse(first.viewModelScope.isActive)
        assertFalse(second.viewModelScope.isActive)
    }

    @Test fun запись_остановленной_вьюмодели_отменяется_и_не_ложится() = runBlocking {
        // Хранилище открыто, остановлена одна вьюмодель — как замок между её остановкой и закрытием базы.
        // После замка проверять нечего: закрытая Room и сама отвечает отменой.
        val vm = NotesVm(app).also { it.startup.join() }
        vm.viewModelScope.cancel()
        val failure = runCatching { vm.put(Note(id = "after-stop")) }.exceptionOrNull()
        assertTrue("$failure", failure is CancellationException)
        assertNull("запись остановленной вьюмодели легла в базу", Vault.db().note("after-stop"))
    }

    @Test fun замок_дожидается_начатой_записи_а_позднюю_не_пускает() = runBlocking {
        val session = Vault.current!!
        val vm = NotesVm(app).also { it.startup.join() }
        // Писатель, вошедший до замка, — как save() вьюмодели, которую уже отменили.
        assertTrue(session.enter())
        val locking = launch(Dispatchers.IO) { Vault.lock() }
        try {
            // Клиенты остановлены и ворота закрыты, а замок ждёт писателя.
            withTimeout(10_000) {
                while (session.enter()) {
                    session.leave()
                    delay(20)
                }
            }
            assertFalse(vm.viewModelScope.isActive)
            // Писатель ещё видит живой сеанс, и его запись доходит до контейнера.
            assertSame(session, Vault.current)
            session.db.notes().put(Note(id = "held", title = "до ворот"))
            // Поздняя запись не начинается — ни в закрываемую базу, ни падением.
            val late = vm.save(Note(id = "late", title = "после ворот"))
            assertTrue(late.isCompleted)
            delay(300)
            assertTrue("замок не дождался писателя", locking.isActive)
        } finally {
            session.leave()
        }
        withTimeout(10_000) { locking.join() }
        TestVault.ensure(context)
        assertEquals("до ворот", Vault.db().note("held")?.title)
        assertNull("запись после закрытия ворот легла", Vault.db().note("late"))
    }

    @Test fun удачное_закрытие_снимает_прежнюю_ошибку_сохранения() = runBlocking {
        val session = Vault.current!!
        session.db.notes().put(Note(id = "lost", title = "не дошло"))
        // Контейнер закрыт под живым сеансом: последний flush не ляжет.
        session.container.close()
        Vault.lock()
        assertNotNull(Vault.lastFailure.value)
        TestVault.ensure(context)
        Vault.lock()
        // Иначе экран входа до конца процесса говорил бы, что изменения не сохранены, — и после чужого сеанса.
        assertNull(Vault.lastFailure.value)
    }

    @Test fun защита_заметки_убирает_её_заголовок_из_подписей_напоминаний() = runBlocking {
        val session = Vault.current!!
        val vm = NotesVm(app).also { it.startup.join() }
        // Пространство нулевого уровня: напоминает при закрытом приложении и с заголовком — по умолчанию.
        val background = session.prefs["background_reminders"]
        val title = session.prefs["reminder_title"]
        session.prefs["background_reminders"] = null
        session.prefs["reminder_title"] = null
        val note = Note(id = "protect", title = "встреча с юристом", remindAt = System.currentTimeMillis() + 3_600_000)
        val token = session.token(note.id)
        val place = session.placeToken(note.id)
        try {
            Vault.db().notes().put(note)
            withContext(Dispatchers.IO) {
                Remind.set(context, note)
                // Подпись места — как от Place.set: без разрешения на местоположение геозону тот не заводит.
                Alarms.putTitle(context, place, 0, note.title)
            }
            assertNotNull(Alarms.get(context, token))
            assertEquals("встреча с юристом", Alarms.title(context, token)?.title)
            assertEquals("встреча с юристом", Alarms.title(context, place)?.title)

            val key = javax.crypto.spec.SecretKeySpec(ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }, "AES")
            vm.rekey(note, note.title, listOf(Block()), null, key, Crypto.newNoteSalt(), "")
            assertNotNull("напоминание защищённой заметки пропало", Alarms.get(context, token))
            assertNull("заголовок защищённой заметки остался в подписях", Alarms.title(context, token))
            assertNull("заголовок защищённой заметки остался в подписи места", Alarms.title(context, place))
        } finally {
            withContext(Dispatchers.IO) { Remind.cancelNotes(context, listOf(note.id)) }
            session.prefs["background_reminders"] = background
            session.prefs["reminder_title"] = title
        }
    }

    @Test fun переименование_меняет_подписи_напоминаний_только_там_где_они_есть() = runBlocking {
        val session = Vault.current!!
        val vm = NotesVm(app).also { it.startup.join() }
        // Пространство нулевого уровня: напоминает при закрытом приложении и с заголовком — по умолчанию.
        val background = session.prefs["background_reminders"]
        val title = session.prefs["reminder_title"]
        session.prefs["background_reminders"] = null
        session.prefs["reminder_title"] = null
        val at = System.currentTimeMillis() + 3_600_000
        val note = Note(id = "rename", title = "встреча с юристом", remindAt = at)
        val bare = Note(id = "rename-bare", title = "без подписи", remindAt = at)
        val token = session.token(note.id)
        val place = session.placeToken(note.id)
        val bareToken = session.token(bare.id)
        try {
            Vault.db().notes().put(note)
            Vault.db().notes().put(bare)
            withContext(Dispatchers.IO) {
                Remind.set(context, note)
                // Подпись места — как от Place.set: без разрешения на местоположение геозону тот не заводит.
                Alarms.putTitle(context, place, 0, note.title)
            }
            // Это напоминание поставили, пока детализированные были выключены: подписи у него нет.
            session.prefs["reminder_title"] = "false"
            withContext(Dispatchers.IO) { Remind.set(context, bare) }
            session.prefs["reminder_title"] = null
            assertNotNull(Alarms.get(context, bareToken))
            assertNull(Alarms.title(context, bareToken))

            // Старое имя могли сменить затем, чтобы его не было видно на экране блокировки: обе подписи — с новым,
            // и время у них прежнее.
            assertTrue(vm.put(note.copy(title = "стоматолог")))
            assertEquals("стоматолог", Alarms.title(context, token)?.title)
            assertEquals(at, Alarms.title(context, token)?.at)
            assertEquals("стоматолог", Alarms.title(context, place)?.title)
            assertEquals(0L, Alarms.title(context, place)?.at)
            // Подписи не было — переименование её не заводит.
            assertTrue(vm.put(bare.copy(title = "новое имя")))
            assertNull("переименование завело подпись", Alarms.title(context, bareToken))

            // Детализированные выключили: новое имя не пишется, а прежние подписи уходят; напоминание остаётся.
            session.prefs["reminder_title"] = "false"
            assertTrue(vm.put(note.copy(title = "третье имя")))
            assertNull("подпись пережила запрет заголовков", Alarms.title(context, token))
            assertNull("подпись места пережила запрет заголовков", Alarms.title(context, place))
            assertNotNull("переименование сняло напоминание", Alarms.get(context, token))
        } finally {
            withContext(Dispatchers.IO) { Remind.cancelNotes(context, listOf(note.id, bare.id)) }
            session.prefs["background_reminders"] = background
            session.prefs["reminder_title"] = title
        }
    }

    @Test fun отключение_быстрого_входа_без_контейнера_снимает_флаг() = runBlocking {
        Vault.lock()
        val file = Vault.file(context)
        val aside = File(context.filesDir, "vault.aside")
        assertTrue(file.renameTo(aside))
        val prefs = Prefs(context)
        try {
            // Не контейнер: файл короче заголовка, Container.open его не примет.
            file.writeBytes(ByteArray(64))
            prefs.quickAccess = true
            Vault.disableQuick(context)
            assertFalse(prefs.quickAccess)
            // Файла нет вовсе: «Забыли пароль?» уже стёр его.
            file.delete()
            prefs.quickAccess = true
            Vault.disableQuick(context)
            assertFalse(prefs.quickAccess)
        } finally {
            file.delete()
            aside.renameTo(file)
            prefs.quickAccess = false
        }
    }

    /** Экран входа появляется раньше, чем пространство стёрто: просить к нему отпечаток он в это время не должен. */
    @Test fun удаление_снимает_флаг_быстрого_входа_раньше_экрана_входа() = runBlocking {
        val prefs = Prefs(context)
        val seen = mutableListOf<Boolean>()
        // Без диспетчера: читает флаг в тот самый миг, когда сеанс снят с публикации.
        val screen = launch(Dispatchers.Unconfined) { Vault.flow.collect { if (it == null) seen += prefs.quickAccess } }
        try {
            // Область не стереть — файл закрыт под сеансом: пространство цело, и отпечаток его ещё открывает.
            prefs.quickAccess = true
            Vault.current!!.container.close()
            assertTrue(runCatching { Vault.deleteSpace(context) }.isFailure)
            assertTrue(Vault.deleteFailed.value)
            assertTrue(prefs.quickAccess)

            TestVault.ensure(context)
            Vault.deleteSpace(context)
            assertFalse(prefs.quickAccess)
            assertEquals(listOf(false, false), seen)
        } finally {
            screen.cancel()
            prefs.quickAccess = false
            if (Vault.current == null) Vault.file(context).delete()
            TestVault.ensure(context)
        }
    }

    @Test fun быстрый_вход_без_ключа_снимает_флаг_и_не_открывает_сеанс() {
        // С биометрией ключ заводится с первого запуска, и запрос ждал бы пальца.
        assumeFalse(strongBiometricsAvailable(context))
        assumeFalse(KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.containsAlias("vault_quick"))
        runBlocking { Vault.lock() }
        val prefs = Prefs(context)
        prefs.quickAccess = true
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            var activity: MainActivity? = null
            scenario.onActivity { activity = it }
            val failure = runBlocking { runCatching { Vault.unlockQuick(context, activity!!) }.exceptionOrNull() }
            assertTrue("$failure", failure is QuickAccessUnavailableException)
            // Иначе экран входа на каждом запуске сам предлагал бы отпечаток и падал бы в ошибку.
            assertFalse(prefs.quickAccess)
            assertNull(Vault.current)
        } finally {
            scenario.close()
            prefs.quickAccess = false
        }
    }

    /** Ушли, пока выводился ключ: наблюдатель ухода застал хранилище закрытым, и открывшееся запирает само открытие. */
    @Test fun открытое_для_ушедшего_окна_тут_же_запирается() {
        val prefs = Prefs(context)
        val lock = prefs.appLock
        prefs.appLock = true
        runBlocking { Vault.lock() }
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            var window: Lifecycle? = null
            scenario.onActivity { window = it.lifecycle }
            scenario.moveToState(Lifecycle.State.CREATED)
            assertNotNull("пароль подошёл", runBlocking { Vault.unlock(context, TestVault.SECRET.toCharArray(), window = window) })
            assertNull("хранилище осталось открытым в фоне", Vault.current)

            scenario.moveToState(Lifecycle.State.RESUMED)
            assertNotNull(runBlocking { Vault.unlock(context, TestVault.SECRET.toCharArray(), window = window) })
            assertNotNull("окно на месте — запирать нечего", Vault.current)
            // Ушли сразу за входом: собрался экран заметок или ещё нет — хранилище запирается.
            scenario.moveToState(Lifecycle.State.CREATED)
            runBlocking { withTimeout(15_000) { Vault.flow.first { it == null } } }
        } finally {
            scenario.close()
            runBlocking { Vault.lock() }
            TestVault.ensure(context)
            prefs.appLock = lock
        }
    }

    @Test fun вход_опоздавший_к_открытому_сеансу_его_не_закрывает_и_не_считается() = runBlocking {
        val session = Vault.current!!
        val prefs = Prefs(context)
        // Один промах уже есть: удача его сняла бы, новый промах — прибавил бы.
        prefs.setAttempts("vault", null)
        Attempts.failed(prefs, "vault")
        val before = prefs.attempts("vault")
        try {
            // Экран входа второго окна ждал мьютекса, пока первое открывало сеанс: открытый сеанс не закрывает
            // ни чужой пароль, ни верный.
            for (secret in listOf("wrong-secret-1", TestVault.SECRET)) {
                val failure = runCatching {
                    counted(prefs, "vault") { Vault.unlock(context, secret.toCharArray(), onlyIfLocked = true) != null }
                }.exceptionOrNull()
                assertTrue("$failure", failure is VaultAlreadyOpenException)
                assertSame(session, Vault.current)
                assertTrue(session.db.isOpen)
            }
            assertEquals("опоздавший вход засчитан как попытка", before, prefs.attempts("vault"))
        } finally {
            prefs.setAttempts("vault", null)
        }
    }

    @Test fun оборванное_замком_присланное_доводится_только_в_своём_пространстве() = runBlocking {
        val slot = Vault.current!!.slot
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            // Своё пространство открыто в этом окне — запись доводится. Заодно окно точно дошло до заметок.
            scenario.onActivity { it.shared.value = SharedContent("своё", "текст", emptyList(), space = slot) }
            withTimeout(15_000) { while ("своё" !in titles()) delay(100) }
            // Начато в другом пространстве: здесь не ложится и ждёт входа в своё.
            val foreign = SharedContent("чужое", "текст", emptyList(), space = slot + 1)
            scenario.onActivity { it.shared.value = foreign }
            delay(2_000)
            assertFalse("начатое в другом пространстве легло в открытое", "чужое" in titles())
            // И касание напоминания или виджета его не отменяет.
            scenario.onActivity { InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(it, Intent(app, MainActivity::class.java)) }
            var pending: SharedContent? = null
            scenario.onActivity { pending = it.shared.value }
            assertEquals("начатое в другом пространстве пропало, не дождавшись своего", foreign, pending)
        } finally {
            scenario.close()
        }
    }

    /** Пока ходят за паролем, касаются напоминания, а процесс убивают: окно пересоздаётся, и присланное ждёт и в нём. */
    @Test fun присланное_до_входа_ждёт_и_в_пересозданном_окне() = runBlocking {
        Vault.lock()
        val share = Intent(app, MainActivity::class.java).setAction(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "присланное")
        val scenario = ActivityScenario.launch<MainActivity>(share)
        try {
            scenario.onActivity { InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(it, Intent(app, MainActivity::class.java)) }
            scenario.recreate()
            var pending: SharedContent? = null
            scenario.onActivity { pending = it.shared.value }
            assertEquals("присланное", pending?.text)
        } finally {
            scenario.close()
            TestVault.ensure(context)
        }
    }

    private suspend fun titles() = Vault.db().notes().all().first().map { it.title }

    @Test fun напоминание_уходит_с_заметкой_в_корзину_и_возвращается_с_ней() = runBlocking {
        val session = Vault.current!!
        val vm = NotesVm(app).also { it.startup.join() }
        // В очередь пишут пространства с напоминаниями при закрытом приложении — обычное по умолчанию.
        val background = session.prefs["background_reminders"]
        session.prefs["background_reminders"] = null
        val note = Note(id = "remind", title = "напомнить", remindAt = System.currentTimeMillis() + 3_600_000)
        val token = session.token(note.id)
        try {
            Vault.db().notes().put(note)
            withContext(Dispatchers.IO) { Remind.set(context, note) }
            assertNotNull(Alarms.get(context, token))

            vm.delete(note).join()
            assertNull("будильник пережил удаление", Alarms.get(context, token))

            // Корзина отдаёт заметку с отметкой удаления — её и восстанавливают.
            vm.restore(Vault.db().note(note.id)!!).join()
            assertNotNull("восстановленная заметка потеряла напоминание", Alarms.get(context, token))

            vm.purge(note).join()
            assertNull(Vault.db().note(note.id))
            assertNull("будильник пережил стирание", Alarms.get(context, token))
        } finally {
            withContext(Dispatchers.IO) { Remind.cancelNotes(context, listOf(note.id)) }
            session.prefs["background_reminders"] = background
        }
    }
}
