package com.pwnall.note

import android.app.AlarmManager
import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.text.format.DateUtils
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.core.content.getSystemService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Напоминания о заметке. Всё локально: будильник заводит система, уведомление показываем сами,
 * ни сервера, ни аккаунта здесь нет и быть не может — у приложения нет даже разрешения на сеть.
 *
 * В системе будильник знает только токен (RFC 8.5). Что за ним стоит, лежит в очереди [Alarms] под
 * ключом Keystore — и только у пространств, которым разрешено напоминать при закрытом приложении.
 * Остальные напоминают сами, пока открыты ([watch]). Ключ очереди — только для разблокированного
 * телефона: пока заперт, напоминание закрытого хранилища называет заметку по подписи ([Alarms.title]) —
 * если пространство разрешило детализированные напоминания, — а нет её, приходит без названия.
 */

/**
 * Работа приёмника вне главного потока.
 *
 * `onReceive` зовётся на главном потоке, поэтому `runBlocking` внутри него блокирует
 * интерфейс на всё время работы с базой — и обесценивает сам `goAsync`, ради которого
 * его и звали. Здесь `goAsync` продлевает жизнь приёмнику по-настоящему: работа уходит
 * на ввод-вывод, а `finish` случается ровно тогда, когда она кончилась.
 *
 * Область живёт от вызова до `finish()` и другой границы не имеет — это и есть её владелец.
 * Ошибку глотаем осознанно: упавший будильник не должен ронять приложение целиком,
 * а показывать пользователю тут уже нечего — экрана в этот момент нет.
 */
internal fun BroadcastReceiver.background(block: suspend () -> Unit) {
    val result = goAsync()
    CoroutineScope(Dispatchers.IO).launch {
        try {
            runCatching { block() }
        } finally {
            result.finish()
        }
    }
}

/**
 * Записи очереди, чьё время к [now] прошло, а карточки не было: показ снимает запись с очереди ([Remind.fire]). Будильник
 * такой записи пропал вместе с выключенным телефоном или с принудительной остановкой приложения.
 */
internal fun List<Alarms.Entry>.overdue(now: Long): List<Alarms.Entry> = filter { it.radius <= 0f && it.at in 1..now }

object Remind {
    private const val CHANNEL = "reminders"

    /** Токен в намерении будильника, геозоны, уведомления и виджета. */
    const val TOKEN = "token"

    /**
     * Действие намерения у карточки напоминания: такое касание ведёт к списку, где заметка стоит наверху, а не
     * в саму заметку, как касание виджета с тем же токеном.
     */
    const val ACTION = "com.pwnall.note.REMINDER"

    private val shown = MutableStateFlow(0)

    /** [sync] — по одному: два переключателя подряд, и отставший вернул бы заголовки, которые второй убрал. */
    private val syncing = Mutex()

    /**
     * Сколько окон приложения сейчас на экране ([MainActivity] onResume/onPause). Человек уже здесь: вход в зону не
     * зовёт его карточкой — заметка и так встаёт наверх списка, — а заметка, открытая на экране, увидена.
     */
    val windows: StateFlow<Int> get() = shown

    fun windowShown(visible: Boolean) = shown.update { it + if (visible) 1 else -1 }

    /**
     * Ставит будильник на [Note.remindAt]. Прошедшее время просто снимает старый. Настройки — того сеанса, что
     * взяли в начале: закрытый посреди вызова, через [Prefs] он отвечал бы «можно» и записал бы чужое.
     */
    fun set(context: Context, note: Note) {
        val vault = Vault.current ?: return
        val token = vault.token(note.id)
        val at = note.remindAt
        if (at <= System.currentTimeMillis() || note.deletedAt != 0L) {
            cancel(context, note.id)
            return
        }
        if (!vault.backgroundReminders) {
            // Срабатывает только пока пространство открыто ([watch]): в системе и в очереди его нет.
            unschedule(context, token)
            Alarms.remove(context, token)
            return
        }
        Alarms.put(context, Alarms.Entry(token, at = at))
        Alarms.putTitle(context, token, at, titleFor(context, vault, note))
        schedule(context, token, at)
    }

    private fun schedule(context: Context, token: String, at: Long) {
        val alarms = context.getSystemService<AlarmManager>() ?: return
        val intent = pending(context, token) ?: return
        // Без разрешения точного будильника — неточный: в глубоком сне он ждёт окна обслуживания.
        runCatching {
            if (exact(context)) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
            else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
        }
    }

    /**
     * Можно ли ставить точный будильник. До Android 12 разрешения нет вовсе; с 14 `SCHEDULE_EXACT_ALARM` у новой
     * установки выключено, и включает его человек в «Будильники и напоминания» ([exactSettings]).
     */
    fun exact(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            context.getSystemService<AlarmManager>()?.canScheduleExactAlarms() == true

    /** Системный экран «Будильники и напоминания» этого приложения. */
    @RequiresApi(Build.VERSION_CODES.S)
    fun exactSettings(context: Context): Intent =
        Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.fromParts("package", context.packageName, null))

    private fun unschedule(context: Context, token: String) {
        val alarms = context.getSystemService<AlarmManager>() ?: return
        pending(context, token)?.let { alarms.cancel(it) }
    }

    /**
     * Напоминание по времени снято: будильник, очередь и его карточка. Геозону не трогает — [set] зовёт
     * его и тогда, когда время просто прошло; место снимает [Place.cancel].
     */
    fun cancel(context: Context, noteId: String) {
        val token = Vault.current?.token(noteId) ?: return
        // И уже показанное: карточка стёртой заметки в шторке — след того, что её прятали.
        context.getSystemService<NotificationManager>()?.cancel(token.hashCode())
        unschedule(context, token)
        Alarms.remove(context, token)
    }

    /**
     * Заметки стёрты насовсем: будильники, геозоны, карточки под обоими токенами — и одна перезапись
     * очереди на все, а не по две на каждую. Keystore и диск: звать не с главного потока.
     */
    fun cancelNotes(context: Context, noteIds: Collection<String>) {
        val vault = Vault.current ?: return
        if (noteIds.isEmpty()) return
        val notifications = context.getSystemService<NotificationManager>()
        val tokens = noteIds.flatMap { id ->
            val time = vault.token(id)
            val place = vault.placeToken(id)
            unschedule(context, time)
            Place.unregister(context, place)
            // Геозона при закрытом хранилище показывает карточку под токеном места ([Place.Entered]).
            notifications?.cancel(time.hashCode())
            notifications?.cancel(place.hashCode())
            listOf(time, place)
        }.toSet()
        Alarms.titles(context) { list -> list.removeAll { it.token in tokens } }
        Alarms.update(context) { list -> list.removeAll { it.token in tokens } }
    }

    /**
     * Убирает только уже показанное уведомление, будильник остаётся. Заметку защитили: карточка,
     * показанная до того, называет её в шторке и на экране блокировки; следующая будет уже без названия.
     * Под обоими токенами: геозона при закрытом хранилище показывает свою под токеном места.
     */
    fun dismiss(context: Context, noteId: String) {
        val vault = Vault.current ?: return
        val notifications = context.getSystemService<NotificationManager>() ?: return
        notifications.cancel(vault.token(noteId).hashCode())
        notifications.cancel(vault.placeToken(noteId).hashCode())
    }

    /**
     * Заметку защитили: обе её подписи уходят. Иначе будильник или геозона при закрытом хранилище назвали бы её
     * в шторке и на экране блокировки, а сам заголовок лежал бы вне контейнера до следующего открытия. Подписи
     * пишутся и на запертом телефоне, сбой на миг [Alarms.titles] повторяет сама. Не с главного потока.
     */
    fun retitle(context: Context, noteId: String) {
        val vault = Vault.current ?: return
        val tokens = setOf(vault.token(noteId), vault.placeToken(noteId))
        Alarms.titles(context) { list -> list.removeAll { it.token in tokens } }
    }

    /**
     * Заметку переименовали: подписи её напоминаний — с новым заголовком (или без него, если его показывать
     * нельзя), только у тех, что есть. Старое имя могли сменить как раз затем, чтобы его не было видно на
     * экране блокировки. Не с главного потока.
     */
    fun rename(context: Context, vault: Vault, note: Note) {
        val tokens = setOf(vault.token(note.id), vault.placeToken(note.id))
        val title = titleFor(context, vault, note)
        Alarms.titles(context) { list ->
            list.replaceAll { if (it.token in tokens) Alarms.Entry(it.token, at = it.at, title = title) else it }
        }
    }

    /**
     * Заголовок для уведомления и подписи: только у открытой заметки и только если пространство [vault]
     * разрешило детализированные напоминания.
     */
    internal fun titleFor(context: Context, vault: Vault, note: Note): String? = title(context, vault, note.title, note.encrypted)

    /**
     * Напоминания пространства — заново: при открытии и после смены настроек. Будущие — в систему,
     * очередь и подписи, если пространство это разрешает, иначе оттуда убираются (геозоны живут, пока
     * сеанс открыт). Прошедшие, пока было закрыто, у пространства с фоновыми напоминаниями считаются
     * сработавшими и ждут человека наверху списка ([Alert]). Карточку показал будильник ([fire]) или, если телефон был
     * выключен, загрузка ([restoreAll]); не смогли ни тот ни другая — человек уже в приложении, и о заметке скажет
     * флажок. У остальных их не показал никто: они остаются, и первый [fireDue] показывает их сразу после открытия.
     *
     * Своё — записи всех заметок пространства, а не только с живым напоминанием: запись, чьё снятие когда-то
     * не легло (заметку убрали в корзину, напоминание сняли при закрытом сеансе), иначе жила бы в очереди и
     * подписях вечно. Записи заметок, чья запись не прочлась ([Vault.unreadableRecords]), пересобрать не из чего:
     * они остаются, пока пространство это разрешает, и уходят, когда перестало.
     *
     * Пока писали, заметку могли защитить, переименовать или стереть, и её подпись, снятая раньше нашей записи, вернулась
     * бы: строки изменились — ещё раз, по новым.
     */
    suspend fun sync(context: Context, vault: Vault) = syncing.withLock {
        val now = System.currentTimeMillis()
        val dao = vault.db.notes()
        val background = vault.backgroundReminders
        val titled = background && vault.reminderTitle
        val own = hashSetOf<String>()
        val prefix = Records.note("")
        val damaged = vault.unreadableRecords.filter { it.startsWith(prefix) }.map { it.removePrefix(prefix) }
        val lost = damaged.flatMap { listOf(vault.token(it), vault.placeToken(it)) }.toSet()
        dao.reminderRows().filter { it.remindAt <= now }.forEach {
            if (background) vault.db.fired(it.id, it.remindAt)
            unschedule(context, vault.token(it.id))
        }
        var live: List<ReminderRow>
        var places: List<PlaceRow>
        do {
            live = dao.reminderRows().filter { it.remindAt > now }
            places = dao.placeRows()
            dao.allIds().flatMapTo(own) { listOf(vault.token(it), vault.placeToken(it)) }
            Alarms.titles(context) { list ->
                list.removeAll { it.token in own || !titled && it.token in lost }
                if (titled) {
                    live.forEach { row -> title(context, vault, row.title, row.encrypted)?.let { list += Alarms.Entry(vault.token(row.id), at = row.remindAt, title = it) } }
                    places.forEach { row -> title(context, vault, row.title, row.encrypted)?.let { list += Alarms.Entry(vault.placeToken(row.id), title = it) } }
                }
            }
            Alarms.update(context) { list ->
                list.removeAll { it.token in own || !background && it.token in lost }
                if (background) {
                    live.forEach { list += Alarms.Entry(vault.token(it.id), at = it.remindAt) }
                    places.forEach { list += Alarms.Entry(vault.placeToken(it.id), lat = it.lat, lon = it.lon, radius = it.radius) }
                }
            }
        } while (live != dao.reminderRows().filter { it.remindAt > now } || places != dao.placeRows())
        if (!background) damaged.forEach {
            unschedule(context, vault.token(it))
            Place.unregister(context, vault.placeToken(it))
        }
        live.forEach { if (background) schedule(context, vault.token(it.id), it.remindAt) else unschedule(context, vault.token(it.id)) }
        // Геозона заново, а не поверх: добавленная повторно, она сохраняет прежнее «внутри», и телефон, который уже
        // на месте, входа бы не получил. Снятая и поставленная, она оценивается по последнему местоположению сразу —
        // так к открытию приложения и узнаётся, что человек на месте ([Place.entered]).
        places.forEach {
            Place.unregister(context, vault.placeToken(it.id))
            Place.register(context, vault.placeToken(it.id), it.lat, it.lon, it.radius)
        }
    }

    /**
     * Карточки этого пространства, которые ещё висят в шторке, — флажками наверху списка ([Alert]): человек открыл
     * приложение, не нажав на «Напоминание», которое заметку не называет, и должен увидеть, о какой оно. Чаще всего
     * это геозона, сработавшая при закрытом хранилище: от неё не осталось ничего, кроме карточки. Шторка — наша
     * же, без разрешений; токены других пространств здесь не вычисляются, и их карточки не значат ничего.
     */
    suspend fun noticed(context: Context, vault: Vault) {
        val shown = context.getSystemService<NotificationManager>()?.activeNotifications.orEmpty().mapTo(HashSet()) { it.id }
        if (shown.isEmpty()) return
        val now = System.currentTimeMillis()
        val dao = vault.db.notes()
        val alerts = vault.db.alerts()
        val trashed = dao.trashedIds().toHashSet()
        for (id in dao.allIds()) {
            if (id in trashed || alerts.of(id) != null) continue
            val place = vault.placeToken(id).hashCode() in shown
            if (place || vault.token(id).hashCode() in shown) alerts.put(Alert(id, now, place))
        }
    }

    private fun title(context: Context, vault: Vault, title: String, encrypted: Boolean): String? =
        if (!encrypted && vault.reminderTitle) title.take(TITLE_MAX).ifBlank { context.getString(R.string.untitled) } else null

    /** Закрытие сеанса: геозоны пространства без фоновых напоминаний снимаются до следующего входа. */
    suspend fun suspend(context: Context, vault: Vault) {
        if (vault.backgroundReminders) return
        vault.db.notes().placeRows().forEach { Place.unregister(context, vault.placeToken(it.id)) }
    }

    /**
     * Пространство стирается: всё его — из системы, очереди и шторки. Карточки и записи очереди — всех
     * заметок, а не только с напоминанием: сработавшее уже снялось с заметки ([NoteDao.remindDone]), а его
     * карточка осталась бы в шторке следом стёртого пространства. И заметок, чья запись не прочлась
     * ([Vault.unreadableRecords]): в базе их нет, а будильник, геозона и запись очереди с прошлых открытий живы.
     * После стирания токены пространства не вычислит уже ничто, поэтому очередь — с повтором.
     */
    suspend fun forget(context: Context, vault: Vault) {
        val dao = vault.db.notes()
        val prefix = Records.note("")
        val damaged = vault.unreadableRecords.filter { it.startsWith(prefix) }.map { it.removePrefix(prefix) }
        dao.reminderRows().forEach { unschedule(context, vault.token(it.id)) }
        dao.placeRows().forEach { Place.unregister(context, vault.placeToken(it.id)) }
        damaged.forEach {
            unschedule(context, vault.token(it))
            Place.unregister(context, vault.placeToken(it))
        }
        val tokens = (dao.allIds() + damaged).flatMap { listOf(vault.token(it), vault.placeToken(it)) }.toSet()
        val notifications = context.getSystemService<NotificationManager>()
        // shortcut: две отмены на каждую заметку — на тысячах заметок это секунды; стирают пространство редко.
        tokens.forEach { notifications?.cancel(it.hashCode()) }
        // Подписи — первыми: их заголовки читаются и с запертого телефона.
        Alarms.titles(context) { list -> list.removeAll { it.token in tokens } }
        // Очередь могла не прочесться на миг (Keystore промахнулся): записи стёртого пространства остались бы в ней
        // навсегда, а геозоны из них заводил бы каждый [restoreAll].
        repeat(3) {
            if (Alarms.update(context) { list -> list.removeAll { it.token in tokens } }) return
            delay(100)
        }
        // shortcut: не вышло и с третьего раза — записи остаются; отказать в стирании, пока очередь не прочесть,
        // мог бы только [Vault.deleteSpace].
    }

    /** Пока сеанс открыт: раз в полминуты показывает напоминания, которым пора, если система их не ведёт. */
    suspend fun watch(context: Context, vault: Vault) {
        while (currentCoroutineContext().isActive) {
            runCatching { fireDue(context, vault) }
            delay(POLL_MS)
        }
    }

    internal suspend fun fireDue(context: Context, vault: Vault) {
        if (vault.backgroundReminders) return
        val now = System.currentTimeMillis()
        vault.db.notes().dueReminders(now).forEach { id ->
            // Прочитанное заново: за время обхода напоминание могли переставить.
            val note = vault.db.note(id)?.takeIf { it.remindAt in 1..now } ?: return@forEach
            showNote(context, vault, note)
            vault.db.fired(note.id, note.remindAt)
        }
    }

    private fun pending(context: Context, token: String): PendingIntent? {
        val intent = Intent(context, Alarm::class.java).setAction(token).putExtra(TOKEN, token)
        return PendingIntent.getBroadcast(
            context,
            token.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    /**
     * Покажется ли уведомление вообще. Выключенные уведомления приложения или его канала глушат
     * напоминание молча: будильник и геозона срабатывают впустую.
     */
    fun canNotify(context: Context): Boolean {
        val manager = context.getSystemService<NotificationManager>() ?: return false
        return manager.areNotificationsEnabled() &&
            manager.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
    }

    /** Канал уведомлений заводится по требованию: до первого напоминания он не нужен. */
    private fun channel(context: Context): NotificationManager? {
        val manager = context.getSystemService<NotificationManager>() ?: return null
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL,
                context.getString(R.string.reminders),
                NotificationManager.IMPORTANCE_HIGH,
            )
        )
        return manager
    }

    /** Будильник сработал: по токену — из открытого пространства или из очереди. */
    class Alarm : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val token = intent.getStringExtra(TOKEN) ?: return
            background {
                // Приёмник мог поднять процесс заново: копии, оставленные прошлым, стираем сразу.
                runCatching { sweepScratchIfIdle(context) }
                fire(context, token)
            }
        }
    }

    /**
     * Уже отправленный будильник опаздывает: напоминание успели переставить на завтра, а рассылка несёт только
     * токен. Поэтому срабатывает лишь то, чему к [now] пора: переставленное ждёт своего будильника.
     */
    internal suspend fun fire(context: Context, token: String, now: Long = System.currentTimeMillis()) {
        val vault = Vault.current
        // Через ворота записи и до первого чтения: приёмник не клиент сеанса, и замок закрыл бы базу у него под рукой.
        // Не вошли — сеанс закрывается: напоминает очередь, а отметку в заметке поставит [sync].
        if (vault != null && vault.enter()) try {
            val noteId = vault.noteIdOf(token)
            if (noteId != null) {
                val note = vault.db.note(noteId)
                if (note != null && note.deletedAt == 0L && note.remindAt > 0) {
                    if (note.remindAt > now) return
                    showNote(context, vault, note)
                    // Только отметка и флажок: переписать всю строку значило бы затереть то, что редактор сохранил за
                    // этот миг.
                    vault.db.fired(note.id, note.remindAt)
                }
                Alarms.remove(context, token, until = now)
                return
            }
        } finally {
            vault.leave()
        }
        // Очередь не прочесть — телефон заперт, а ключ только для разблокированного, — не значит «записи нет».
        // Будильник одноразовый, другого не будет: карточка по подписи или без названия, а очередь и система —
        // как были; отметку «показано» поставит [sync] при открытии пространства.
        val titled = Alarms.title(context, token)
        val title = label(context, titled)
        val queue = Alarms.load(context)
        if (queue == null) {
            if (titled == null || titled.at <= now) show(context, token, title)
            return
        }
        // Записи нет, а будильник жив: снятие снимает их вместе, так что очередь сбрасывали (ключ пропал), а заметка —
        // в закрытом пространстве. Нейтральная карточка вместо тишины: ни пространства, ни заметки она не называет.
        val known = queue.firstOrNull { it.token == token }
        if (known != null && known.at > now) return
        show(context, token, if (known != null) title else null)
        Alarms.remove(context, token, until = now)
    }

    /**
     * Уведомление об открытой заметке. Общее для напоминания по времени и по месту ([place]); у места — под
     * токеном места, как и при закрытом хранилище: касание говорит, что сработало, а снимает её [Place.cancel].
     */
    fun showNote(context: Context, vault: Vault, note: Note, place: Boolean = false) {
        val title = titleFor(context, vault, note)?.let { label(context, if (place) 0 else note.remindAt, it) }
        val token = if (place) vault.placeToken(note.id) else vault.token(note.id)
        show(context, token, title)
    }

    /** Подпись записи очереди: null — без заголовка, и карточка нейтральная. */
    fun label(context: Context, entry: Alarms.Entry?): String? = entry?.title?.let { label(context, entry.at, it) }

    /**
     * Детализированное напоминание: «[Время: 18:30] Заголовок» или, при [at] = 0, «[Гео-напоминание] Заголовок».
     * Время — в формате телефона; не сегодняшнее — с датой: пропущенное вчера не выдаёт себя за сегодняшнее.
     */
    fun label(context: Context, at: Long, title: String): String {
        if (at <= 0) return context.getString(R.string.reminder_place, title)
        val date = if (DateUtils.isToday(at)) 0 else DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH
        return context.getString(R.string.reminder_at, DateUtils.formatDateTime(context, at, DateUtils.FORMAT_SHOW_TIME or date), title)
    }

    /** [title] null — нейтральное «Напоминание»: ни в шторке, ни на экране блокировки заголовка нет. */
    fun show(context: Context, token: String, title: String?) {
        val manager = channel(context) ?: return
        val open = PendingIntent.getActivity(
            context,
            token.hashCode(),
            // SINGLE_TOP: открытое приложение получает касание в onNewIntent, а не пересоздаётся — пересоздание
            // остановило бы прежнее окно, а с ним и сеанс, прежде чем новое дойдёт до заметки.
            Intent(context, MainActivity::class.java)
                .setAction(ACTION)
                .putExtra(TOKEN, token)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val shown = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_feather)
            .setAutoCancel(true)
            .setContentIntent(open)
        // Только заголовок (или «Напоминание») и в шторке: настройка обещает время и заголовок, не текст.
        val public = title ?: context.getString(R.string.reminder_neutral)
        shown.setContentTitle(public)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(
                NotificationCompat.Builder(context, CHANNEL)
                    .setSmallIcon(R.drawable.ic_feather)
                    .setContentTitle(public)
                    .build()
            )
        runCatching { manager.notify(token.hashCode(), shown.build()) }
    }

    /**
     * Будильники и геозоны — заново из очереди: после перезагрузки и принудительной остановки система их не помнит.
     * Обновление приложения и перевод часов их не снимают. Те, чьё время уже прошло ([overdue]), показываются
     * сразу. Зовут [Boot] и, раз на процесс, открытие хранилища: после принудительной остановки рассылки может не
     * быть, а к приходу BOOT_COMPLETED телефон мог снова запереться, и ключ очереди — только для разблокированного.
     * false — очередь сейчас не прочесть; на запертом телефоне [Boot] попробует ещё ([retry]).
     *
     * Показанное на запертом телефоне осталось в очереди ([fire]) и здесь покажется ещё раз: лучше дважды, чем ни разу.
     */
    suspend fun restoreAll(context: Context): Boolean = syncing.withLock {
        val entries = Alarms.load(context)
        if (entries == null) {
            retry(context)
            return@withLock false
        }
        val now = System.currentTimeMillis()
        entries.forEach { entry ->
            when {
                entry.radius > 0f -> Place.register(context, entry.token, entry.lat, entry.lon, entry.radius)
                entry.at > now -> schedule(context, entry.token, entry.at)
            }
        }
        entries.overdue(now).forEach {
            // Неточный будильник мог ещё ждать своего окна: записи он уже не нашёл бы и показал бы вторую карточку.
            unschedule(context, it.token)
            fire(context, it.token, now)
        }
        true
    }

    /**
     * Телефон заперт, и очередь не прочесть: [Boot] попробует снова через минуту, но сам телефон ради этого не
     * просыпается. Очередь, которая не читается и на разблокированном, ждёт открытия хранилища.
     */
    private fun retry(context: Context) {
        if (context.getSystemService<KeyguardManager>()?.isDeviceLocked != true) return
        val again = PendingIntent.getBroadcast(
            context, 0, Intent(context, Boot::class.java).setAction(RETRY), PendingIntent.FLAG_IMMUTABLE,
        )
        context.getSystemService<AlarmManager>()
            ?.set(AlarmManager.ELAPSED_REALTIME, SystemClock.elapsedRealtime() + RETRY_MS, again)
    }

    /**
     * Хранилище стирают («Забыли пароль»): что ведёт система — из системы, карточки — из шторки (других
     * уведомлений у приложения нет), очередь и подписи — с диска. Телефон в этот момент разблокирован, но Keystore
     * мог промахнуться на миг: без очереди снять будильники и геозоны уже нечем, поэтому читается она с повтором.
     */
    fun wipe(context: Context) {
        val queue = (1..3).firstNotNullOfOrNull { Alarms.load(context) ?: null.also { SystemClock.sleep(100) } }
        queue?.forEach { if (it.radius > 0f) Place.unregister(context, it.token) else unschedule(context, it.token) }
        context.getSystemService<NotificationManager>()?.cancelAll()
        Alarms.wipe(context)
    }

    /**
     * Перезагрузка, ещё одна попытка после неё ([retry]) — или человек разрешил точный будильник: уже заведённые
     * неточные перезаводятся точными.
     * Отзыв разрешения рассылки не шлёт: система останавливает приложение и снимает точные будильники сама, а
     * заново их заводит первое открытие хранилища ([restoreAll]) — уже неточными.
     */
    class Boot : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == RETRY || Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                intent.action == AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED
            ) {
                background { restoreAll(context) }
                return
            }
            if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
            background {
                // После перезагрузки прошлых процессов нет: всё, что лежит в копиях, ничьё.
                runCatching { sweepScratchIfIdle(context) }
                restoreAll(context)
            }
        }
    }

    private const val POLL_MS = 30_000L
    private const val RETRY = "retry"
    private const val RETRY_MS = 60_000L
}
