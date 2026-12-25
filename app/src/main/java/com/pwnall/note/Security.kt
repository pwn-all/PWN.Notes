package com.pwnall.note

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.annotation.VisibleForTesting
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.fragment.app.FragmentActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlin.coroutines.resume

/**
 * Итерации PBKDF2 для ключа заметки и зашифрованной копии — нынешняя планка OWASP для
 * HMAC-SHA256. Число пишется рядом с солью, поэтому, подняв его здесь, старые заметки
 * и копии не теряешь: каждая открывается тем числом, с которым её закрыли.
 */
const val PBKDF2_ITERATIONS = 600_000

/** Прежнее число: соль заметки без числа впереди, копия `NOTESBK1`. */
const val OLD_PBKDF2_ITERATIONS = 210_000

/** Число итераций приезжает и в чужой копии: без потолка одна попытка открыть её заняла бы процессор на часы. */
private const val MAX_PBKDF2_ITERATIONS = 10_000_000

private const val GCM_TAG_BITS = 128
private const val IV_BYTES = 12

fun ByteArray.b64(): String = Base64.encodeToString(this, Base64.NO_WRAP)
fun String.unb64(): ByteArray = Base64.decode(this, Base64.NO_WRAP)

/** AES-256-GCM with a PBKDF2-derived key. GCM's tag doubles as the password check. */
object Crypto {
    private val random = SecureRandom()

    /** На сколько шифротекст [encrypt] длиннее открытого текста: IV впереди и тег в конце. */
    const val OVERHEAD = IV_BYTES + 16

    fun newSalt(): ByteArray = ByteArray(16).also { random.nextBytes(it) }

    fun deriveKey(password: String, salt: ByteArray, iterations: Int): SecretKey {
        require(password.isNotEmpty()) { "пустой пароль" }
        require(iterations in 1..MAX_PBKDF2_ITERATIONS) { "итераций: $iterations" }
        val spec = PBEKeySpec(password.toCharArray(), salt, iterations, 256)
        val bytes = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        return SecretKeySpec(bytes, "AES")
    }

    /** Соль новой заметки вместе с числом итераций: `600000:base64`. */
    fun newNoteSalt(): String = "$PBKDF2_ITERATIONS:${newSalt().b64()}"

    /** Соль заметки → число итераций и сама соль в base64. Старая соль — голый base64 без числа. */
    fun kdfOf(salt: String): Pair<Int, String> =
        if (':' in salt) salt.substringBefore(':').toInt() to salt.substringAfter(':')
        else OLD_PBKDF2_ITERATIONS to salt

    /**
     * Ключ заметки по паролю и её соли. Соль бывает трёх видов:
     * - голый base64 — прежний формат, ключ выведен на [OLD_PBKDF2_ITERATIONS];
     * - `итерации:base64` — ключ выводится из пароля на этом числе итераций;
     * - `итерации:base64:конверт` — из пароля выводится ключ конверта, а в конверте лежит ключ заметки
     *   ([envelopeSalt]). Так прежняя заметка переходит на нынешнее число итераций, не перешифровывая
     *   ни тела, ни вложений, ни истории.
     *
     * Не тот пароль к конверту, как и битая соль, — исключение: вызывающий заворачивает в runCatching.
     * К соли без конверта неверный пароль даёт просто другой ключ — его выдаёт тег GCM тела.
     */
    fun noteKey(password: String, salt: String): SecretKey {
        val (iterations, rest) = kdfOf(salt)
        val derived = deriveKey(password, rest.substringBefore(':').unb64(), iterations)
        if (':' !in rest) return derived
        val key = decrypt(derived, rest.substringAfter(':').unb64()) ?: throw IllegalArgumentException("не тот пароль")
        return SecretKeySpec(key, "AES")
    }

    /**
     * Соль нынешнего формата для заметки, чей ключ [key] уже известен: ключ ложится в конверт под
     * паролем на [PBKDF2_ITERATIONS]. Подобрать пароль теперь стоит столько же, сколько у новой заметки.
     */
    fun envelopeSalt(password: String, key: SecretKey): String {
        val salt = newSalt()
        val envelope = encrypt(deriveKey(password, salt, PBKDF2_ITERATIONS), key.encoded)
        return "$PBKDF2_ITERATIONS:${salt.b64()}:${envelope.b64()}"
    }

    /** Ключ заметки выведен на меньшем числе итераций, чем выводится сейчас: пора переводить. */
    fun isOldSalt(salt: String): Boolean = runCatching { kdfOf(salt).first < PBKDF2_ITERATIONS }.getOrDefault(false)

    /**
     * Returns iv|ciphertext. IV — 12 байт, новые на каждый вызов: `init` без параметров берёт их
     * из SecureRandom. Поэтому один ключ на тело, вложения и версии безопасен: предел для
     * случайных IV — 2³² шифрований на ключ, у заметки их на порядки меньше.
     *
     * Шифротекст пишется прямо в итоговый массив: `iv + doFinal(plain)`
     * держал бы в куче три копии вложения разом, а часовая запись — это под полсотни мегабайт.
     */
    fun encrypt(key: SecretKey, plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        // Длину IV расшифровка считает постоянной: провайдер с другой сломал бы её молча.
        require(iv.size == IV_BYTES) { "IV ${iv.size} байт" }
        val out = ByteArray(IV_BYTES + cipher.getOutputSize(plain.size))
        iv.copyInto(out)
        cipher.doFinal(plain, 0, plain.size, out, IV_BYTES)
        return out
    }

    /**
     * Null when the key is wrong or the data was tampered with. [from] — начало `iv|…` в [blob]: без копии хвоста.
     * Нехватка памяти — не «чужой ключ», а исключение: смена защиты бросила бы такой файл под прежним ключом.
     */
    fun decrypt(key: SecretKey, blob: ByteArray, from: Int = 0): ByteArray? = runCatching {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, blob, from, IV_BYTES))
        cipher.doFinal(blob, from + IV_BYTES, blob.size - from - IV_BYTES)
    }.getOrElse { if (it is OutOfMemoryError) throw it else null }
}

/**
 * Keystore key that only unlocks after a biometric prompt. It wraps a note's AES key so
 * "open with fingerprint" never has to keep the note password anywhere. Обёртка лежит в самой
 * заметке ([Note.bioWrapped]) — под ключами пространства, а не в настройках.
 */
object BioKey {
    private const val ALIAS = "notes_bio_key"
    private const val RECHECKS = 3
    private const val RECHECK_MS = 100L

    /** Ключ, если он есть; не заводит. Подменяют только тесты: промах Keystore иначе не воспроизвести. */
    @VisibleForTesting
    internal var lookup: () -> SecretKey? = {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey
    }

    /** keystore2 на своём сбое отвечает «такого нет», поэтому промах перепроверяется, как у [QuickAccess]. */
    private fun find(): SecretKey? {
        repeat(RECHECKS) { attempt ->
            lookup()?.let { return it }
            if (attempt < RECHECKS - 1) Thread.sleep(RECHECK_MS)
        }
        return null
    }

    /** Новый ключ — только для новой обёртки: заведённый на месте живого, он сделал бы мусором все прежние. */
    private fun generate(): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setUserAuthenticationRequired(true)
                .setInvalidatedByBiometricEnrollment(true)
                .apply {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
                    } else {
                        @Suppress("DEPRECATION")
                        setUserAuthenticationValidityDurationSeconds(-1)
                    }
                    // Запертый телефон ключ не отдаёт вовсе, даже если отпечаток подделали. Касается
                    // только нового ключа: уже созданный остаётся как был, иначе пропали бы все обёртки.
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) setUnlockedDeviceRequired(true)
                }
                .build()
        )
        return generator.generateKey()
    }

    /**
     * Шифр для новой обёртки. Ключ, инвалидированный новым отпечатком, заводится заново: иначе «открывать по
     * отпечатку» не включалось бы до очистки данных приложения. Прежние обёртки он и так уже не откроет.
     * Блокирует до 0,2 с — звать не с главного потока.
     */
    fun encryptCipher(): Cipher? = runCatching {
        try {
            Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, find() ?: generate()) }
        } catch (_: KeyPermanentlyInvalidatedException) {
            KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(ALIAS)
            Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, generate()) }
        }
    }.getOrNull()

    /**
     * Null when the key was invalidated (new fingerprint enrolled) or Keystore didn't hand it over — the password
     * still works. Ключ здесь не заводится никогда: мгновенный сбой Keystore иначе заменил бы живой ключ новым.
     */
    fun decryptCipher(blob: String): Cipher? = runCatching {
        val iv = blob.substringBefore(':').unb64()
        val key = lookup() ?: return null
        Cipher.getInstance("AES/GCM/NoPadding")
            .apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv)) }
    }.getOrNull()

    fun wrap(cipher: Cipher, raw: ByteArray): String = cipher.iv.b64() + ":" + cipher.doFinal(raw).b64()

    fun unwrap(cipher: Cipher, blob: String): ByteArray? =
        runCatching { cipher.doFinal(blob.substringAfter(':').unb64()) }.getOrNull()
}

/**
 * Паузы после череды промахов: пароль хранилища («vault»), пароль защищённой заметки («note»). Пять
 * промахов подряд даром — опечатки случаются, — дальше 30 секунд, минута, 5 минут и по 15 минут на
 * каждый следующий. Верный ввод обнуляет счёт; стирать ничего не стираем.
 *
 * Счёт лежит в настройках и переживает перезапуск. Пауза меряется часами с загрузки телефона: их, в
 * отличие от часов на стене, не переведёшь. После перезагрузки пауза идёт заново, с её начала.
 * Счёт один на все пространства: по нему не видно, какую ячейку мог бы открыть пароль.
 */
object Attempts {
    /** Столько промахов подряд проходят без паузы. */
    private const val FREE = 5
    private val PAUSES = longArrayOf(30_000L, 60_000L, 5 * 60_000L, 15 * 60_000L)

    private class State(val fails: Int, val at: Long, val boot: Int)

    private fun read(prefs: Prefs, kind: String): State? {
        val raw = prefs.attempts(kind) ?: return null
        return runCatching {
            val (fails, at, boot) = raw.split(':')
            State(fails.toInt(), at.toLong(), boot.toInt())
        }.getOrNull()
    }

    private fun pause(fails: Int): Long = if (fails < FREE) 0L else PAUSES[minOf(fails - FREE, PAUSES.lastIndex)]

    /** Сколько ещё ждать до следующей попытки, мс. 0 — можно пробовать. */
    fun waitMs(prefs: Prefs, kind: String): Long {
        val state = read(prefs, kind) ?: return 0L
        val pause = pause(state.fails)
        if (pause == 0L) return 0L
        val now = SystemClock.elapsedRealtime()
        // Та же загрузка — по часам с загрузки; после перезагрузки пауза идёт с её начала: настенные часы переводят в обе
        // стороны. Номер загрузки не прочесть (-1) — считается той же: иначе спустя четверть часа работы пауз не было бы.
        val left = if (state.boot == prefs.bootCount && now >= state.at) state.at + pause - now else pause - now
        return left.coerceIn(0L, pause)
    }

    /** Промах. Пишется на диск сразу: снятое в этот миг приложение иначе не засчитало бы попытку. */
    fun failed(prefs: Prefs, kind: String) {
        val fails = (read(prefs, kind)?.fails ?: 0) + 1
        prefs.setAttempts(kind, "$fails:${SystemClock.elapsedRealtime()}:${prefs.bootCount}")
    }

    fun succeeded(prefs: Prefs, kind: String) {
        if (prefs.attempts(kind) != null) prefs.setAttempts(kind, null)
    }
}

/** Настройка пространства: имя вложения-снимка фона списка ([Prefs.listBackground]); уборка вложений его не трогает. */
internal const val LIST_BG_PHOTO = "list_bg_photo"

/**
 * Настройки. Общих, в `notes.xml`, семь: первый запуск (`onboarded`), версия данных (`data_version`), счёт
 * промахов (`attempts_*`), флаг быстрого входа (`quick_access`), вид секрета (`pin_lock`), имя отложенного хранилища,
 * которое решили оставить (`set_aside_kept`), и — единственный секрет среди них, запечатанный ключом Keystore, —
 * вход без пароля (`plain_secret`). Остальное — у пространства, в записи PREFS под его ключами ([SpacePrefs]):
 * настройка, изменённая в одном пространстве, из другого не видна.
 * Без открытого пространства читаются умолчания, а запись никуда не идёт.
 */
class Prefs(context: Context) {
    // Через контекст приложения, а не тот, что передали: путь к настройкам вычисляется
    // и создаётся один раз на контекст, и [warm] прогреет ровно тот же самый.
    private val sp = context.applicationContext.getSharedPreferences("notes", Context.MODE_PRIVATE)
    private val resolver = context.applicationContext.contentResolver

    // ------------------------------------------------------------------ общие

    var onboarded: Boolean
        get() = sp.getBoolean("onboarded", false)
        set(v) = sp.edit { putBoolean("onboarded", v) }

    /**
     * Какой перенос данных уже сделан ([Upgrade]). Пишется только после того, как он дошёл до конца;
     * перенос прежней базы в хранилище ставит его раньше — сразу после сверки, это его точка невозврата
     * ([Migration]).
     */
    var dataVersion: Int
        get() = sp.getInt("data_version", 0)
        set(v) = sp.edit(commit = true) { putInt("data_version", v) }

    /** Имя отложенного хранилища, которое человек решил оставить ([setAside]): о нём больше не спрашиваем. */
    var setAsideKept: String?
        get() = sp.getString("set_aside_kept", null)
        set(v) = sp.edit { putString("set_aside_kept", v) }

    /**
     * Быстрый вход включён для какого-то пространства. Для какого — записано только в области под
     * ключом Keystore; этот флаг лишь говорит экрану входа, предлагать ли отпечаток сразу.
     */
    var quickAccess: Boolean
        get() = sp.getBoolean("quick_access", false)
        set(v) = sp.edit(commit = true) { putBoolean("quick_access", v) }

    /**
     * Обычный режим: секрет первого пространства под ключом Keystore ([com.pwnall.note.vault.PlainSecret]).
     * Есть — хранилище открывается само, без экрана входа; null — у хранилища пароль.
     */
    var plainSecret: String?
        get() = sp.getString("plain_secret", null)
        set(v) = sp.edit(commit = true) { if (v == null) remove("plain_secret") else putString("plain_secret", v) }

    /**
     * Экран входа сразу показывает поле ПИНа, а не пароля. Ставится при создании: говорит лишь, какой
     * секрет выбран тогда, — тот же вид поля видит всякий, кто смотрит, как его вводят.
     */
    var pinLock: Boolean
        get() = sp.getBoolean("pin_lock", false)
        set(v) = sp.edit { putBoolean("pin_lock", v) }

    /** Счёт промахов для [Attempts]: `промахи:часы с загрузки:номер загрузки`. */
    internal fun attempts(kind: String): String? = sp.getString("attempts_$kind", null)

    internal fun setAttempts(kind: String, value: String?) =
        sp.edit(commit = true) { if (value == null) remove("attempts_$kind") else putString("attempts_$kind", value) }

    /** Номер загрузки телефона: по нему [Attempts] узнаёт, что часы с загрузки начались заново. */
    internal val bootCount: Int
        get() = runCatching { Settings.Global.getInt(resolver, Settings.Global.BOOT_COUNT, -1) }.getOrDefault(-1)

    // ------------------------------------------------------------------ пространство

    private val level: Int get() = Vault.current?.level ?: 0

    private fun text(key: String): String? = Vault.current?.prefs?.get(key)

    /** Настройки вида приносит и чужая копия: «NaN» — тоже число, но ползунок на нём падает. */
    private fun number(key: String): Float? = text(key)?.toFloatOrNull()?.takeIf { it.isFinite() }

    private fun put(key: String, value: String?) {
        Vault.current?.prefs?.set(key, value?.ifEmpty { null })
    }

    private fun bool(key: String, default: Boolean): Boolean = text(key)?.toBooleanStrictOrNull() ?: default

    private fun put(key: String, value: Boolean) = put(key, value.toString())

    /**
     * Запирать хранилище при уходе в фон: ключи обнуляются, база в памяти исчезает. В обычном режиме
     * ([plainSecret]) — никогда, что бы ни было записано: открылось бы оно тут же само, а уход оборвал бы работу
     * и бросил бы набранное. Секретное пространство под паролем само не открывается, и [plainSecret] первого ему не указ.
     */
    var appLock: Boolean
        get() = (level > 0 || plainSecret == null) && bool("app_lock", true)
        set(v) = put("app_lock", v)

    /** Сколько рядов у панели инструментов в заметке: тянут её вверх — рядов больше. */
    var toolRows: Int
        get() = text("tool_rows")?.toIntOrNull() ?: 1
        set(v) = put("tool_rows", v.toString())

    /**
     * Выбранный движок распознавания: имя службы, «ondevice», «model» — своя модель на
     * устройстве — или пусто, пока человек не выбрал ничего.
     */
    var recognizer: String?
        get() = text("recognizer")
        set(v) = put("recognizer", v)

    /**
     * Имя папки своей модели распознавания. Пусто — модели нет. По этому же имени узнаётся
     * её тип: у моделей k2-fsa он всегда написан в названии.
     */
    var sttModel: String?
        get() = text("stt_model")
        set(v) = put("stt_model", v)

    /**
     * Модель проверки текста: репозиторий из каталога или имя файла, если модель своя.
     * Пусто — модели нет.
     */
    var grammarModel: String?
        get() = text("grammar_model")
        set(v) = put("grammar_model", v)

    /** Поиск смотрит и в текст вложений — значок в строке поиска. Настройка пространства, по умолчанию нет. */
    var searchAttachments: Boolean
        get() = bool("search_attachments", false)
        set(v) = put("search_attachments", v)

    /** Модель чтения текста на снимках: репозиторий чтения из каталога или имя файла. Пусто — модели нет. */
    var ocrModel: String?
        get() = text("ocr_model")
        set(v) = put("ocr_model", v)

    /** Язык диктовки. Пусто — язык системы: движку язык нужен на каждый сеанс. */
    var dictationLanguage: String?
        get() = text("dictation_language")
        set(v) = put("dictation_language", v)

    /** Скрывать из «Недавних» и запрещать снимки экрана. У секретных пространств — по умолчанию да. */
    var hideInRecents: Boolean
        get() = bool("hide_recents", level > 0)
        set(v) = put("hide_recents", v)

    /**
     * Детализированные напоминания: «[Время: 18:30] Заголовок» — и на запертом телефоне. У секретных — по
     * умолчанию только «Напоминание». Сеанса нет — нет: настройка приватности не разрешает ничего за закрытое.
     */
    var reminderTitle: Boolean
        get() = Vault.current?.reminderTitle ?: false
        set(v) = put("reminder_title", v)

    /**
     * Напоминания при закрытом приложении: будильники и геозоны регистрируются в системе, а их
     * времена и координаты лежат в очереди под ключом телефона ([Alarms]). У секретных пространств
     * по умолчанию выключено: тогда напоминания срабатывают, только пока пространство открыто.
     */
    var backgroundReminders: Boolean
        get() = Vault.current?.backgroundReminders ?: false
        set(v) = put("background_reminders", v)

    /** Заметки этого пространства в окне на рабочем столе, пока оно открыто. У секретных — по умолчанию нет. */
    var widget: Boolean
        get() = Vault.current?.widgetAllowed ?: true
        set(v) = put("widget", v)

    /** О каких чужих движках речи в защищённой заметке уже предупредили: «read», «dictate». */
    var speechWarned: Set<String>
        get() = text("speech_warned")?.split(',')?.filter { it.isNotEmpty() }?.toSet().orEmpty()
        set(v) = put("speech_warned", v.joinToString(","))

    /** Предупреждение о старой системе или телефоне без блокировки экрана уже закрыли. */
    var deviceWarningSeen: Boolean
        get() = bool("device_warning_seen", false)
        set(v) = put("device_warning_seen", v)

    /**
     * Свой фон списка заметок, как в 3.x: заметка-образец без текста с полями фона ([Note.bgColour], [Note.bgPhoto],
     * [Note.bgOpacity], [Note.bgBlur]) — их же рисует и правит фон заметки. Снимок — вложение этого пространства
     * ([LIST_BG_PHOTO] держит его от уборки). Настройка пространства: у каждого свой фон или никакого.
     */
    var listBackground: Note
        get() = Note(
            bgColour = text("list_bg_colour")?.toIntOrNull() ?: 0,
            bgPhoto = text(LIST_BG_PHOTO).orEmpty(),
            bgOpacity = number("list_bg_opacity") ?: 1f,
            bgBlur = number("list_bg_blur") ?: 0f,
        )
        set(v) {
            put("list_bg_colour", v.bgColour.takeIf { it != 0 }?.toString())
            put(LIST_BG_PHOTO, v.bgPhoto)
            put("list_bg_opacity", v.bgOpacity.toString())
            put("list_bg_blur", v.bgBlur.toString())
        }

    /** Список плиткой вместо строк. Это привычка, а не разовый выбор, — поэтому помним. */
    var gridView: Boolean
        get() = bool("grid_view", false)
        set(v) = put("grid_view", v)

    companion object {
        @Volatile
        private var warmed = false

        /**
         * Читает настройки с диска заранее, вне главного потока.
         *
         * `getSharedPreferences` заводит папку настроек, а первое же чтение ждёт, пока
         * разберётся XML. И то и другое — диск, и оба случались на главном потоке в момент
         * создания [NotesVm]: StrictMode показывал это как DiskReadViolation при запуске.
         * После прогрева и папка, и разобранный файл лежат в кэше процесса, поэтому те же
         * вызовы из [NotesVm] уже никуда не ходят.
         *
         * Повторный вызов ничего не делает и, главное, ничего не откладывает: на повороте
         * экрана `warm` возвращается не приостанавливаясь, и кадр не теряется.
         */
        suspend fun warm(context: Context) {
            if (warmed) return
            withContext(Dispatchers.IO) { Prefs(context).onboarded }
            warmed = true
        }
    }
}

fun strongBiometricsAvailable(context: Context): Boolean =
    BiometricManager.from(context).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) ==
        BiometricManager.BIOMETRIC_SUCCESS

/** Сильная биометрия над шифром Keystore: ключ отдаётся только после отпечатка или лица. null — отменили. */
suspend fun bioCipher(activity: FragmentActivity, title: String, cipher: Cipher): Cipher? =
    suspendCancellableCoroutine { cont ->
        // Ушли, пока готовился шифр: окно библиотека уже не покажет, но и не ответит — экран ждал бы её вечно.
        if (activity.supportFragmentManager.isStateSaved) {
            cont.resume(null)
            return@suspendCancellableCoroutine
        }
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                if (cont.isActive) cont.resume(result.cryptoObject?.cipher)
            }

            override fun onAuthenticationError(code: Int, message: CharSequence) {
                if (cont.isActive) cont.resume(null)
            }
        }
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            .setNegativeButtonText(activity.getString(R.string.cancel))
            .build()
        val biometricPrompt = BiometricPrompt(activity, ContextCompat.getMainExecutor(activity), callback)
        biometricPrompt.authenticate(info, BiometricPrompt.CryptoObject(cipher))
        cont.invokeOnCancellation { biometricPrompt.cancelAuthentication() }
    }
