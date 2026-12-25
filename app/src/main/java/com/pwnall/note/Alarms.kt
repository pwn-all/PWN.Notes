package com.pwnall.note

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import androidx.annotation.VisibleForTesting
import kotlinx.serialization.Serializable
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Очередь напоминаний при закрытом хранилище (RFC 8.5): времена, координаты и токены под ключом
 * Keystore `vault_alarms`. Единственное, что лежит вне контейнера, и единственное, что читает
 * будильник или геозона без пароля. Токен — HMAC от идентификатора пространства и заметки: его
 * знает только открытое пространство, а снаружи он ни о чём не говорит.
 *
 * Файл есть всегда и всегда кратен 4 КиБ со случайным хвостом: по размеру не видно, есть ли
 * напоминания и сколько их. Пространства, где напоминания при закрытом приложении выключены, в
 * очередь не пишут вовсе.
 *
 * Заголовков в очереди нет никогда — у них свой файл, подписи детализированных напоминаний (`alarm_titles`,
 * ключ `vault_alarm_titles`): токен, время и заголовок, без координат. Ключ подписей — без
 * setUnlockedDeviceRequired: очередь на запертом телефоне не прочесть, а подписи — да, и уведомление называет
 * заметку и там. Подписи пишутся сами по себе ([titles]), поэтому и снимаются в любой момент: заметку,
 * защищённую или переименованную при запертом телефоне, они не назовут прежним именем. В подписях — только
 * открытые заметки пространств, где разрешены и фоновые, и детализированные напоминания. Этот файл тоже есть
 * всегда и кратен 4 КиБ.
 */
object Alarms {
    private const val ALIAS = "vault_alarms"
    private const val FILE = "alarms"
    private const val TITLES_ALIAS = "vault_alarm_titles"
    private const val TITLES_FILE = "alarm_titles"
    private const val PAGE = 4096
    private const val NONCE = 12
    private const val TAG_BITS = 128

    /** Пропавший ключ перепроверяется столько раз с такой паузой, прежде чем очередь признаётся мёртвой. */
    private const val RECHECKS = 3
    private const val RECHECK_MS = 100L
    private val AAD = "alarms".toByteArray()
    private val TITLES_AAD = "alarm_titles".toByteArray()
    private val random = SecureRandom()

    @Serializable
    class Entry(
        val token: String,
        /** Время напоминания; 0 — геозона. */
        val at: Long = 0,
        val lat: Double = 0.0,
        val lon: Double = 0.0,
        val radius: Float = 0f,
        /** Заголовок — только у подписи ([titles]); в очереди его не бывает. */
        val title: String? = null,
    )

    fun token(spaceId: ByteArray, what: String): String = Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(spaceId, "HmacSHA256"))
        doFinal(what.toByteArray()).joinToString("") { "%02x".format(it) }.take(32)
    }

    /**
     * Null — очередь сейчас не прочесть: телефон заперт (ключ — только для разблокированного), Keystore не
     * ответил или файл не прочёлся. Очередь не тронута, и это «неизвестно», а не «пусто»: приёмник, которому
     * нужна запись, показывает карточку без названия и ничего не снимает ([Remind.fire], [Place.entered]).
     * Файла нет — пустая очередь.
     *
     * Файл, который не откроет уже ничто, заменяется пустой очередью ([reset]): иначе null был бы навсегда,
     * [update] не писал бы поверх, и напоминания молча перестали бы работать. Замена не записалась — тоже null.
     * Ключ чтение только ищет ([lookup]): заведённый на промахе Keystore заменил бы настоящий, и живая очередь
     * ушла бы вместе с ним.
     */
    @Synchronized
    fun load(context: Context): List<Entry>? {
        val file = File(context.filesDir, FILE)
        if (!file.exists()) return emptyList()
        val blob = runCatching { file.readBytes() }.getOrNull() ?: return null
        // Короче nonce и тега — обрывок, а не очередь.
        if (blob.size < NONCE + TAG_BITS / 8) return reset(context)
        val plain = try {
            // Промах на миг (нашёлся на перепроверке) — читаем найденным: иначе каждый, кому нужна очередь, получил
            // бы «не прочесть» от одного сбоя keystore2.
            val key = lookup() ?: (if (gone()) return reset(context, fresh = true) else lookup()) ?: return null
            open(blob, key, AAD)
        } catch (_: AEADBadTagException) {
            // Ключ на месте, а тег не сошёлся: файл испорчен или записан ключом, которого уже нет.
            return reset(context)
        } catch (_: KeyPermanentlyInvalidatedException) {
            // Ключ не откроет уже ничего (сняли блокировку экрана), а [lookup] находил бы его и дальше.
            runCatching { KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(ALIAS) }
            return reset(context)
        } catch (_: Exception) {
            // Остальное проходит само: телефон заперт (UserNotAuthenticatedException или InvalidKeyException
            // с DEVICE_LOCKED), служба Keystore занята или не ответила. Файл цел — дождётся разблокировки.
            // shortcut: ключ, сломанный в самом Keystore, приходит сюда же, и очередь ждёт его вечно: коды
            // ошибок Keystore различимы только с API 33, а поломка редкая.
            return null
        }
        return runCatching { parse(plain) }.getOrElse { reset(context) }
    }

    /**
     * Подпись по токену — заголовок для уведомления, и на запертом телефоне тоже. Null — подписи нет (пространство
     * не разрешило, заметка защищена, запись снята) или её не прочесть. Только читает: ни файла, ни ключа не трогает.
     */
    fun title(context: Context, token: String): Entry? = runCatching {
        val key = titlesLookup() ?: return null
        parse(open(File(context.filesDir, TITLES_FILE).readBytes(), key, TITLES_AAD)).firstOrNull { it.token == token }
    }.getOrNull()

    /**
     * Меняет подписи целиком; false — не записались, файл как был. Ключ подписей работает и на запертом телефоне:
     * снять заголовок можно, даже когда очередь недоступна. Подписи, которые не открыть уже ничем (файл испорчен,
     * ключа нет и на перепроверках), начинаются заново пустыми: потерянная подпись — это всего лишь нейтральная
     * карточка, а открытие пространства пишет свои заново ([Remind.sync]). Keystore не ответил на миг — false.
     */
    @Synchronized
    fun titles(context: Context, change: (MutableList<Entry>) -> Unit): Boolean {
        val file = File(context.filesDir, TITLES_FILE)
        val entries = tries { readTitles(file) } ?: return false
        change(entries)
        return runCatching {
            val kept = entries.filter { it.title != null }.map { Entry(it.token, at = it.at, title = it.title) }
            seal(file, titlesLookup() ?: generate(TITLES_ALIAS, unlocked = false), TITLES_AAD, json.encodeToString(kept))
        }.isSuccess
    }

    /** Подпись записи [token]: заголовок [title] напоминания на [at] (0 — геозона); null — подписи нет. */
    fun putTitle(context: Context, token: String, at: Long, title: String?) = titles(context) { list ->
        list.removeAll { it.token == token }
        if (title != null) list += Entry(token, at = at, title = title)
    }

    /** Подписи для правки. Null — Keystore не ответил, файл не трогать; не открыть уже ничем — пусто. */
    private fun readTitles(file: File): MutableList<Entry>? {
        if (!file.exists()) return mutableListOf()
        val blob = runCatching { file.readBytes() }.getOrNull() ?: return null
        if (blob.size < NONCE + TAG_BITS / 8) return mutableListOf()
        val plain = try {
            val key = titlesLookup() ?: (if (gone(::titlesLookup)) return mutableListOf() else titlesLookup()) ?: return null
            open(blob, key, TITLES_AAD)
        } catch (_: AEADBadTagException) {
            return mutableListOf()
        } catch (_: KeyPermanentlyInvalidatedException) {
            runCatching { KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(TITLES_ALIAS) }
            return mutableListOf()
        } catch (_: Exception) {
            return null
        }
        return runCatching { parse(plain).toMutableList() }.getOrElse { mutableListOf() }
    }

    private fun open(blob: ByteArray, key: SecretKey, aad: ByteArray): ByteArray = Cipher.getInstance("AES/GCM/NoPadding").run {
        init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, blob, 0, NONCE))
        updateAAD(aad)
        doFinal(blob, NONCE, blob.size - NONCE)
    }

    private fun parse(plain: ByteArray): List<Entry> =
        json.decodeFromString(String(plain, 4, ByteBuffer.wrap(plain).int, Charsets.UTF_8))

    /**
     * Пустая очередь под нынешним ключом, а нет его — под новым ([key]). Не записалась — null, и повторит
     * следующий вызов: «пусто» сняло бы геозону и лишило бы будильник подписи ([Place.entered], [Remind.fire]).
     * [fresh] — ключа не нашли и на перепроверках ([gone]): пишется только под заведённым тут же. Нашёлся при
     * записи — Keystore ожил, очередь под ним жива, и пустая затёрла бы её.
     */
    private fun reset(context: Context, fresh: Boolean = false): List<Entry>? =
        if (save(context, emptyList(), fresh)) emptyList() else null

    @Synchronized
    fun save(context: Context, entries: List<Entry>): Boolean = save(context, entries, fresh = false)

    /** [fresh] — только под новым ключом ([reset]): [lookup] находит прежний — false, и файл не тронут. */
    @Synchronized
    private fun save(context: Context, entries: List<Entry>, fresh: Boolean): Boolean = runCatching {
        val key = if (fresh) { check(lookup() == null); create() } else key()
        // Заголовок в очередь не попадает, даже если его принесли: его место — подписи ([titles]).
        val plain = entries.map { if (it.title == null) it else Entry(it.token, it.at, it.lat, it.lon, it.radius) }
        seal(File(context.filesDir, FILE), key, AAD, json.encodeToString(plain))
    }.isSuccess

    /** Записи — в файл целиком: длина, JSON и случайный хвост до целых страниц, под [key]; на место — переименованием. */
    private fun seal(file: File, key: SecretKey, aad: ByteArray, text: String) {
        val body = text.toByteArray()
        val padded = ((4 + body.size + PAGE - 1) / PAGE * PAGE).coerceAtLeast(PAGE)
        val plain = ByteArray(padded).also { random.nextBytes(it) }
        ByteBuffer.wrap(plain).putInt(body.size).put(body)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key) }
        cipher.updateAAD(aad)
        val sealed = cipher.doFinal(plain)
        plain.fill(0)
        val part = File(file.parentFile, "${file.name}.part")
        // На диск до переименования: иначе после внезапного выключения на месте файла мог оказаться пустой, и очередь
        // начиналась бы заново — со всеми напоминаниями всех пространств.
        FileOutputStream(part).use {
            it.write(cipher.iv)
            it.write(sealed)
            it.fd.sync()
        }
        check(part.renameTo(file))
    }

    /** Чтение, которое может не удаться на миг (Keystore, диск): до [RECHECKS] попыток с паузой [RECHECK_MS]. */
    private inline fun <T> tries(read: () -> T?): T? {
        repeat(RECHECKS) { attempt ->
            read()?.let { return it }
            if (attempt < RECHECKS - 1) Thread.sleep(RECHECK_MS)
        }
        return null
    }

    /**
     * Пустая очередь с первого запуска: появившийся позже файл сам был бы свидетельством. Есть — читаем:
     * мёртвую очередь [load] заменит пустой при этом же открытии хранилища. Подписи — так же, и мёртвые тоже
     * заменяются здесь.
     */
    @Synchronized
    fun ensure(context: Context) {
        if (!File(context.filesDir, FILE).exists()) save(context, emptyList()) else load(context)
        titles(context) {}
    }

    /** Хранилище стирают («Забыли пароль»): ни очереди, ни подписей; [ensure] нового заведёт пустые. */
    @Synchronized
    fun wipe(context: Context) {
        File(context.filesDir, FILE).delete()
        File(context.filesDir, TITLES_FILE).delete()
    }

    /**
     * Меняет очередь целиком; false — ключ недоступен, и очередь не тронута. Сбой на миг — ещё попытка: упущенная
     * запись значила бы будильник, который при закрытом хранилище сработает впустую.
     */
    @Synchronized
    fun update(context: Context, change: (MutableList<Entry>) -> Unit): Boolean {
        val entries = tries { load(context) }?.toMutableList() ?: return false
        change(entries)
        return save(context, entries)
    }

    /** Запись по токену; null — её нет или очередь сейчас не прочесть. Приёмникам эта разница важна: им — [load]. */
    fun get(context: Context, token: String): Entry? = load(context)?.firstOrNull { it.token == token }

    fun put(context: Context, entry: Entry) = update(context) { list ->
        list.removeAll { it.token == entry.token }
        list += entry
    }

    /**
     * Запись снята: из подписей — раньше очереди, это выходит и на запертом телефоне, — и из очереди. [until] —
     * только со временем не позже него: переставленное, пока показывали прежнее, ждёт своего будильника.
     */
    fun remove(context: Context, token: String, until: Long = Long.MAX_VALUE): Boolean {
        val gone = { entry: Entry -> entry.token == token && entry.at <= until }
        val untitled = titles(context) { list -> list.removeAll(gone) }
        return update(context) { list -> list.removeAll(gone) } && untitled
    }

    /** Ключ очереди, если он есть; не заводит. Подменяют только тесты: промах Keystore иначе не воспроизвести. */
    @VisibleForTesting
    internal var lookup: () -> SecretKey? = { find(ALIAS) }

    private fun titlesLookup(): SecretKey? = find(TITLES_ALIAS)

    private fun find(alias: String): SecretKey? =
        (KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.getEntry(alias, null) as? KeyStore.SecretKeyEntry)?.secretKey

    /**
     * Ключа нет наверняка. keystore2 на своём сбое отвечает «такого нет» (getEntry глотает ошибку), поэтому
     * промах засчитывается, только если повторился ещё [RECHECKS] раза, каждый раз с новым KeyStore. Нашёлся
     * на повторе или Keystore упал — false: очередь не трогаем, следующее чтение попробует снова.
     * shortcut: до 0,3 с сна под замком очереди; бывает, только когда ключа и правда нет или Keystore сбоит.
     */
    private fun gone(find: () -> SecretKey? = lookup): Boolean = runCatching {
        repeat(RECHECKS) {
            Thread.sleep(RECHECK_MS)
            if (find() != null) return false
        }
        true
    }.getOrDefault(false)

    /**
     * Ключ для записи: нет — заводится ([create]). Заменить прежний на промахе Keystore здесь не страшно: очередь
     * тут же целиком ложится под новый.
     */
    @Synchronized
    private fun key(): SecretKey = lookup() ?: create()

    /** Новый ключ на месте прежнего: без биометрии, но только на разблокированном телефоне, где система это умеет. */
    private fun create(): SecretKey = runCatching { generate(ALIAS, unlocked = true) }.getOrElse { generate(ALIAS, unlocked = false) }

    private fun generate(alias: String, unlocked: Boolean): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .apply { if (unlocked && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) setUnlockedDeviceRequired(true) }
                .build(),
        )
        return generator.generateKey()
    }
}
