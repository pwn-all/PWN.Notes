package com.pwnall.note

import android.content.Context
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.test.runner.AndroidJUnitRunner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking

/**
 * Тесты ходят в базу через `Db.get(context)` прямо в полях классов — раньше любого `@Before`.
 * База теперь живёт только в открытом хранилище, поэтому хранилище открывается здесь, до того как
 * JUnit создаст первый класс. Так ни один из прежних тестов не меняется.
 */
class VaultTestRunner : AndroidJUnitRunner() {
    override fun onStart() {
        TestVault.ensure(targetContext)
        super.onStart()
    }
}

/** Тестовое хранилище: маленькое, под известным паролем, одно на все прогоны. */
object TestVault {
    const val SECRET = "test-vault-secret"

    /** 32 МиБ: случайное заполнение — доли секунды, а места хватает любому тесту. */
    private const val BLOCKS = 8192

    fun ensure(context: Context) {
        if (Vault.current != null) return
        runBlocking {
            if (Vault.exists(context)) {
                checkNotNull(Vault.unlock(context, SECRET.toCharArray())) {
                    "существующее хранилище не тестовое; используйте отдельный эмулятор"
                }
            } else {
                Vault.create(context, SECRET.toCharArray(), BLOCKS)
            }
            // Замок при уходе в фон по умолчанию включён; прежние тесты ходят в фон и обратно без него.
            if (Vault.current!!.prefs["app_lock"] == null) Prefs(context).appLock = false
        }
    }

    /** Замок после теста экрана: упавший тест бросает действие экрана на полпути ([act]). */
    fun lock(compose: ComposeTestRule) = act(compose) { Vault.lock() }

    /**
     * Действие над [Vault], пока открыт экран. Очередь за [Vault] действие экрана отпускает только на часах Compose, а в
     * `runBlocking` их никто не крутит: он ждал бы вечно.
     */
    fun act(compose: ComposeTestRule, action: suspend () -> Unit) {
        val acting = CoroutineScope(Dispatchers.IO).async { action() }
        compose.waitUntil(60_000) { acting.isCompleted }
        runBlocking { acting.await() }
    }

    /** [block] с хранилищем, занятым до последних блоков, — и телефон места под рост больше не даёт. */
    fun <T> full(block: () -> T): T {
        val vault = Vault.current!!
        val room = vault.space.diskRoom
        val filler = mutableListOf<String>()
        try {
            vault.space.diskRoom = { 0 }
            var size = 1 shl 20
            while (size >= 4096) {
                val name = "filler-${filler.size}.bin"
                runCatching { vault.putAttachment(name, size.toLong(), ByteArray(size).inputStream()) }
                    .onSuccess { filler += name }
                    .onFailure { size /= 2 }
            }
            return block()
        } finally {
            vault.space.diskRoom = room
            vault.deleteAttachments(filler)
        }
    }

    /** Закрыть и открыть заново тем же паролем: так тест проверяет, что доехало до диска. */
    fun reopen(context: Context) = runBlocking {
        Vault.lock()
        requireNotNull(Vault.unlock(context, SECRET.toCharArray())) { "тестовое хранилище не открылось" }
    }
}
