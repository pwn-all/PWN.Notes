package com.pwnall.note

import android.Manifest
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.core.content.getSystemService

/**
 * Напоминание по месту: «покажи эту заметку, когда я буду здесь».
 *
 * Считает сама система через [LocationManager.addProximityAlert] — этот вызов есть с самого
 * первого Android, не объявлен устаревшим и, главное, **не требует ни Play Services, ни сети,
 * ни единого тайла карты**. Координаты никуда не уходят: они лежат в заметке, а сравнение
 * происходит внутри системной службы на этом же телефоне.
 *
 * **Чего это стоит.** Чтобы геозона срабатывала, когда приложение закрыто, Android 10 и новее
 * требует `ACCESS_BACKGROUND_LOCATION` — то самое «Разрешать всегда», за которое Play спрашивает
 * обоснование. Разрешение запрашивается только в момент, когда человек ставит первое
 * напоминание по месту; без него геозона всё равно заводится, но сработает лишь пока
 * приложение открыто, и об этом сказано прямо в интерфейсе.
 *
 * Системе геозона известна по токену (RFC 8.5); координаты для срабатывания при закрытом приложении
 * лежат в очереди [Alarms] — только у пространств, которым это разрешено. У остальных геозоны живут,
 * пока сеанс открыт, и снимаются при закрытии. Пока телефон заперт, очередь не прочесть: геозона
 * закрытого хранилища тогда напоминает по подписи ([Alarms.title]), а нет её — без названия ([entered]).
 */
object Place {
    /** Радиус по умолчанию. Меньше сотни метров бытовой GPS не различает надёжно. */
    const val DEFAULT_RADIUS_METERS = 150f

    /** Геозона живёт, пока её не снимут: срока годности у напоминания нет. */
    private const val NO_EXPIRY = -1L

    /** Идентификатор заметки в интенте геозоны прежней версии, до хранилища ([forgetLegacy]). */
    private const val LEGACY_NOTE = "note"

    /** Есть ли у нас право знать местоположение вообще. */
    fun canUseLocation(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    /**
     * Сработает ли геозона, когда приложение закрыто. До Android 10 отдельного разрешения
     * не было, поэтому там ответ зависит только от обычного доступа к местоположению.
     */
    fun worksInBackground(context: Context): Boolean = when {
        !canUseLocation(context) -> false
        Build.VERSION.SDK_INT < Build.VERSION_CODES.Q -> true
        else -> ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_BACKGROUND_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
    }

    /**
     * Заводит геозону заметки. Нулевой радиус снимает старую и ничего не заводит.
     * Что помешало — в ответе: напоминание, молча не заведённое, хуже честного отказа.
     */
    fun set(context: Context, note: Note): PlaceResult {
        val vault = Vault.current ?: return PlaceResult.FAILED
        val token = vault.placeToken(note.id)
        unregister(context, token)
        Alarms.remove(context, token)
        if (note.placeRadius <= 0f || note.deletedAt != 0L) return PlaceResult.OK
        val result = register(context, token, note.placeLat, note.placeLon, note.placeRadius)
        // Настройки — взятого в начале сеанса: закрытый посреди вызова, через [Prefs] он разрешил бы всё.
        if (result != PlaceResult.FAILED && result != PlaceResult.NO_PRECISE && vault.backgroundReminders) {
            Alarms.put(context, Alarms.Entry(token, lat = note.placeLat, lon = note.placeLon, radius = note.placeRadius))
            Alarms.putTitle(context, token, 0, Remind.titleFor(context, vault, note))
        }
        return result
    }

    /** Геозона по токену — для открытия сеанса и перезагрузки, когда заметки под рукой нет. */
    internal fun register(context: Context, token: String, lat: Double, lon: Double, radius: Float): PlaceResult {
        if (radius <= 0f) return PlaceResult.OK
        // Проверка развёрнута здесь, а не спрятана в [canUseLocation]: линт не умеет ходить
        // через вспомогательную функцию и без этой строки считает вызов небезопасным.
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            // С Android 12 можно дать только «приблизительно» — геозону система тогда не заводит.
            val coarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
            return if (coarse) PlaceResult.NO_PRECISE else PlaceResult.FAILED
        }
        val manager = context.getSystemService<LocationManager>() ?: return PlaceResult.FAILED
        val intent = pending(context, token) ?: return PlaceResult.FAILED
        val added = runCatching { manager.addProximityAlert(lat, lon, radius, NO_EXPIRY, intent) }
        return when {
            added.isFailure -> PlaceResult.FAILED
            // Геозона заведена, но сработает впустую: пусть человек знает, пока не поздно.
            !Remind.canNotify(context) -> PlaceResult.NO_NOTIFICATIONS
            else -> PlaceResult.OK
        }
    }

    /** Напоминание по месту снято — удалением, синхронизацией, редактором: геозона, очередь и его карточка. */
    fun cancel(context: Context, noteId: String) {
        val token = Vault.current?.placeToken(noteId) ?: return
        unregister(context, token)
        // Карточка, показанная при закрытом хранилище, лежит под токеном места ([Entered]).
        context.getSystemService<NotificationManager>()?.cancel(token.hashCode())
        Alarms.remove(context, token)
    }

    internal fun unregister(context: Context, token: String) {
        val manager = context.getSystemService<LocationManager>() ?: return
        pending(context, token)?.let { runCatching { manager.removeProximityAlert(it) } }
    }

    /**
     * Система кладёт в этот интент свой признак «вошёл или вышел», поэтому он обязан быть
     * изменяемым. Ключ различения — токен в действии интента.
     */
    private fun pending(context: Context, token: String): PendingIntent? {
        val intent = Intent(context, Entered::class.java)
            .setAction("place-$token")
            .putExtra(Remind.TOKEN, token)
        return PendingIntent.getBroadcast(
            context,
            token.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
        )
    }

    /**
     * Пришли на место. Уведомление показываем только на вход в зону: выход из неё — это
     * обычно просто уход, и напоминать вдогонку незачем.
     */
    class Entered : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val entering = intent.getBooleanExtra(LocationManager.KEY_PROXIMITY_ENTERING, false)
            val token = intent.getStringExtra(Remind.TOKEN)
            val legacy = intent.getStringExtra(LEGACY_NOTE)
            background {
                // И выход из зоны мог поднять процесс заново — копии прошлого стираем на любом.
                runCatching { sweepScratchIfIdle(context) }
                when {
                    token != null -> if (entering) entered(context, token)
                    // Вход или выход — всё равно: показывать нечего, а сторожить место дальше незачем.
                    legacy != null -> forgetLegacy(context, legacy)
                }
            }
        }
    }

    /**
     * Геозона прежней версии — по идентификатору заметки, а не по токену. Такие снимает перенос ([Migration]);
     * пережившая его (перенос оборвался после отметки, или прежняя версия стёрла заметку раньше её геозоны)
     * снимается на первом же срабатывании и ничего не показывает: иначе система до перезагрузки сторожила бы
     * координаты скрытой заметки и при закрытом пространстве (RFC 8.5). Ключ — как у прежнего `pending`: класс,
     * действие, код запроса и изменяемость; FLAG_UPDATE_CURRENT и FLAG_NO_CREATE в ключ не входят.
     */
    internal fun forgetLegacy(context: Context, noteId: String) {
        val legacy = PendingIntent.getBroadcast(
            context,
            noteId.hashCode(),
            Intent(context, Entered::class.java).setAction("place-$noteId").putExtra(LEGACY_NOTE, noteId),
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_MUTABLE,
        ) ?: return
        runCatching { context.getSystemService<LocationManager>()?.removeProximityAlert(legacy) }
        legacy.cancel()
    }

    /** Вошли в зону: по токену — из открытого пространства или из очереди. */
    internal suspend fun entered(context: Context, token: String) {
        val vault = Vault.current
        // Через ворота записи и до первого чтения, как в [Remind.fire]; не вошли — отвечает очередь.
        if (vault != null && vault.enter()) try {
            val noteId = vault.noteIdOf(token)
            if (noteId != null) {
                val note = vault.db.note(noteId)
                // Напоминание по месту не снимается: «покупки рядом с магазином» нужны
                // каждый раз, а не однажды. Снимает его человек, а не срабатывание.
                if (note != null && note.deletedAt == 0L && note.placeRadius > 0f) {
                    // Карточка — только тому, кто не в приложении и ещё не позван: геозону заводят заново при каждом
                    // открытии, и вход, присланный тут же, звенел бы при каждом входе в приложение на месте.
                    if (Remind.windows.value == 0 && vault.db.alerts().of(note.id) == null) Remind.showNote(context, vault, note, place = true)
                    // Заметка наверху списка, пока её не откроют. Геозону заводят заново при каждом открытии
                    // ([Remind.sync]), и, если телефон уже в зоне, система тут же присылает вход: так и проверяется
                    // «пришёл ли человек на место» к открытию приложения — без единого запроса местоположения.
                    vault.db.alerts().put(Alert(note.id, System.currentTimeMillis(), place = true))
                } else {
                    unregister(context, token)
                    Alarms.remove(context, token)
                }
                return
            }
        } finally {
            vault.leave()
        }
        // Заметку здесь не узнать, поэтому карточка — под токеном места: гасят её [cancel], [Remind.dismiss] и
        // [Remind.cancelNotes].
        val title = Remind.label(context, Alarms.title(context, token))
        val queue = Alarms.load(context)
        if (queue == null) {
            // Очередь не прочесть — телефон заперт, а ключ только для разблокированного, — не значит «записи нет»:
            // карточка по подписи или без названия, геозона остаётся.
            Remind.show(context, token, title)
            return
        }
        if (queue.any { it.token == token }) {
            Remind.show(context, token, title)
            return
        }
        // Геозона пережила то, ради чего заводилась, или пространство ей напоминать при закрытом приложении
        // не разрешало: молчит и снимается — до следующего открытия, вместе с подписью.
        unregister(context, token)
        Alarms.titles(context) { list -> list.removeAll { it.token == token } }
    }
}

/** Чем кончилась постановка геозоны ([Place.set]). Всё, кроме [OK], редактор объясняет. */
enum class PlaceResult { OK, NO_PRECISE, NO_NOTIFICATIONS, FAILED }
