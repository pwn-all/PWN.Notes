package com.pwnall.note

import android.content.Intent
import android.service.quicksettings.TileService
import androidx.core.service.quicksettings.PendingIntentActivityWrapper
import androidx.core.service.quicksettings.TileServiceCompat

/**
 * Плитка «Новая заметка» в шторке. Открывает приложение тем же намерением, что и кнопка виджета; хранилище
 * при этом не отпирается — сначала, как всегда, вход.
 */
class QuickTile : TileService() {
    override fun onClick() {
        super.onClick()
        // На запертом телефоне — сначала его разблокировка: экран поверх замка мы не показываем.
        if (isLocked) unlockAndRun(::open) else open()
    }

    private fun open() {
        val intent = Intent(this, MainActivity::class.java)
            .setAction(Widget.NEW_NOTE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        TileServiceCompat.startActivityAndCollapse(this, PendingIntentActivityWrapper(this, 0, intent, 0, false))
    }
}
