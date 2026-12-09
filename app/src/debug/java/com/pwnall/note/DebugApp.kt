package com.pwnall.note

import android.app.Application
import android.os.Build
import android.os.StrictMode

/**
 * Строгий режим для отладочной сборки: дисковый и сетевой ввод-вывод на главном потоке,
 * утёкшие activity, незакрытые курсоры и файлы жалуются в лог там же, где случились.
 *
 * Лежит в `src/debug`, а не под флагом в общем коде: так этого класса в релизном APK нет
 * физически, а не «выключен условием».
 *
 * shortcut: penaltyLog, а не penaltyDeath. Падение на первом же нарушении рвёт и ручную
 * отладку, и инструментальные тесты; нужен жёсткий режим — penaltyDeath ставится здесь.
 */
class DebugApp : Application() {
    override fun onCreate() {
        StrictMode.setThreadPolicy(
            StrictMode.ThreadPolicy.Builder()
                .detectDiskReads()
                .detectDiskWrites()
                .detectNetwork()
                .detectCustomSlowCalls()
                .detectUnbufferedIo()
                .penaltyLog()
                .build()
        )
        StrictMode.setVmPolicy(
            StrictMode.VmPolicy.Builder()
                .detectActivityLeaks()
                .detectLeakedClosableObjects()
                .detectLeakedSqlLiteObjects()
                .detectLeakedRegistrationObjects()
                .detectFileUriExposure()
                .detectCleartextNetwork()
                .apply {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) detectUnsafeIntentLaunch()
                }
                .penaltyLog()
                .build()
        )
        super.onCreate()
    }
}
