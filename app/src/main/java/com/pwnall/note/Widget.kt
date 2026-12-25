package com.pwnall.note

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import kotlinx.coroutines.runBlocking

/**
 * Окно на рабочем столе: последние заметки и кнопка новой.
 *
 * Заметки видны только при открытом хранилище и только если пространство это разрешило (у обычного
 * — по умолчанию да, у секретных — нет): лончер хранит строки у себя, и заголовок на рабочем столе
 * пережил бы закрытие сеанса. Закрыто — заглушка «Откройте приложение». Защищённых здесь нет никогда.
 */
class Widget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        ids.forEach { id -> manager.updateAppWidget(id, build(context, id)) }
    }

    companion object {
        const val NEW_NOTE = "com.pwnall.note.NEW_NOTE"

        // Список через службу объявлен устаревшим ради RemoteCollectionItems из Android 12,
        // но у нас minSdk 26: на старых версиях другого способа показать список нет.
        @Suppress("DEPRECATION")
        private fun build(context: Context, id: Int): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget)

            val list = Intent(context, Feed::class.java).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
            views.setRemoteAdapter(R.id.widget_list, list)
            views.setEmptyView(R.id.widget_list, R.id.widget_empty)
            views.setTextViewText(
                R.id.widget_empty,
                context.getString(if (Vault.current == null) R.string.widget_locked else R.string.empty_notes_short),
            )

            // Нажатие на строку: один шаблон на весь список, заметку подставляет сам список.
            views.setPendingIntentTemplate(
                R.id.widget_list,
                PendingIntent.getActivity(
                    context,
                    0,
                    open(context, Intent.ACTION_VIEW),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                ),
            )
            views.setOnClickPendingIntent(
                R.id.widget_add,
                PendingIntent.getActivity(
                    context,
                    1,
                    open(context, NEW_NOTE),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            return views
        }

        /** SINGLE_TOP — как у плитки и уведомления: открытое окно получает касание, а не второй экземпляр поверх. */
        private fun open(context: Context, action: String): Intent = Intent(context, MainActivity::class.java)
            .setAction(action)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)

        /** Просит систему перечитать список и заглушку. Зовётся после любой правки заметок и при смене сеанса. */
        @Suppress("DEPRECATION")
        fun refresh(context: Context) {
            val manager = AppWidgetManager.getInstance(context) ?: return
            val ids = manager.getAppWidgetIds(ComponentName(context, Widget::class.java))
            if (ids.isEmpty()) return
            ids.forEach { id -> manager.updateAppWidget(id, build(context, id)) }
            manager.notifyAppWidgetViewDataChanged(ids, R.id.widget_list)
        }
    }

    /** Поставщик строк. Система зовёт его на своём потоке, поэтому база читается напрямую. */
    class Feed : RemoteViewsService() {
        override fun onGetViewFactory(intent: Intent): RemoteViewsFactory = Rows(applicationContext)
    }

    private class Rows(private val context: Context) : RemoteViewsService.RemoteViewsFactory {
        private var notes: List<Pair<Note, String>> = emptyList()

        override fun onCreate() = Unit

        override fun onDataSetChanged() {
            // Окно на рабочем столе тоже поднимает процесс без интерфейса: копии, оставленные прошлым, стираем и отсюда.
            sweepScratchIfIdle(context)
            val vault = Vault.current
            notes = if (vault == null || !vault.widgetAllowed) emptyList() else runCatching {
                runBlocking { vault.db.notes().recent(LIMIT) }.map { it to vault.token(it.id) }
            }.getOrDefault(emptyList())
        }

        override fun onDestroy() {
            notes = emptyList()
        }

        override fun getCount() = notes.size

        override fun getViewAt(position: Int): RemoteViews {
            val row = RemoteViews(context.packageName, R.layout.widget_item)
            // Лончер спрашивает строки по прежнему счёту: список с тех пор мог стать короче.
            val (note, token) = notes.getOrNull(position) ?: return row
            row.setTextViewText(R.id.item_title, note.title.take(TITLE_MAX).ifBlank { context.getString(R.string.untitled) })
            row.setTextViewText(R.id.item_preview, note.preview.take(80))
            row.setOnClickFillInIntent(R.id.item_row, Intent().putExtra(Remind.TOKEN, token))
            return row
        }

        override fun getLoadingView(): RemoteViews? = null

        override fun getViewTypeCount() = 1

        override fun getItemId(position: Int) = notes.getOrNull(position)?.first?.id.hashCode().toLong()

        override fun hasStableIds() = true

        private companion object {
            const val LIMIT = 20
        }
    }
}
