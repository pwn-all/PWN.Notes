package com.pwnall.note

import androidx.compose.runtime.Immutable
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.UUID
import javax.crypto.KeyAgreement
import javax.crypto.spec.SecretKeySpec

/**
 * Синхронизация двух телефонов через QR: сверка хэшей, план миграции, слияние.
 *
 * Здесь только чистая логика без Android — её целиком проверяет `SyncTest`. Кадры и камера
 * лежат в `QrStream.kt` и `ui/SyncScreen.kt`.
 *
 * Порядок обмена:
 * 1. Получатель показывает [SyncManifest]: `id` + хэш + время правки каждой своей заметки
 *    и одноразовый ключ сеанса.
 * 2. Отправитель сканирует опись, считает [planSend] и показывает, что именно уйдёт.
 * 3. Отправитель показывает пакет — расходящиеся заметки и их вложения, а нет таких — вложения, пропавшие
 *    у получателя, — хэш каждой части и общий хэш ([packageOf]).
 * 4. Получатель собирает поток, сверяет хэши ([verifyPackage]), показывает [planApply]
 *    и только после подтверждения пишет файлы и базу.
 *
 * Синхронизация никогда ничего не удаляет: отсутствие заметки у отправителя — не приказ стереть
 * её у получателя, потому что «не создавали» и «удалили» по одному снимку не различить. Присланную
 * корзину приёмка не берёт вовсе, а скрытию и защите молча не верит: такие правки стоят в плане
 * отдельными строками.
 */

/**
 * Версия протокола — поле `p` описи и `v` пакета. Чужую версию не разбираем наугад, а просим обновить
 * приложение. 2 — приёмка проверяет присланные поля ([planApply]), напоминания не переезжают. 3 — ключ сеанса
 * по ECDH ([sealPackage]): в описи только открытый ключ.
 * У кадра своя версия ([QR_VERSION]): его формат не менялся, и старое приложение дочитывает поток до
 * описи и говорит о версии, а не ищет код вечно.
 */
const val SYNC_VERSION = 3

/** Конец 9999 года: дата дальше — уже не дата, и позже последней из `Long` правке было бы не лечь. */
internal const val LAST_DATE = 253_402_300_799_999L

/** Хэш заметки в hex. 64 бита: шанс случайного совпадения ничтожен даже для тысяч заметок. */
private const val HASH_CHARS = 16

/** Разделитель полей в хэше: нулевого байта в тексте заметки нет, поля не склеятся в одно. */
private const val FIELD_SEPARATOR = "\u0000"

private fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

private fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }

/**
 * Хэш содержимого заметки. Время правки в него не входит: две одинаковые заметки, сохранённые
 * в разное время, — это одна и та же заметка, и гонять её через камеру незачем. Время решает
 * только спор о том, чья версия свежее.
 *
 * `bioUnlock` тоже не входит: ключ под отпечаток лежит в Keystore конкретного телефона и на
 * другом устройстве не значит ничего.
 */
fun Note.contentHash(): String = sha256(hashed().joinToString(FIELD_SEPARATOR).toByteArray()).hex().take(HASH_CHARS)

/**
 * Содержание заметки для [version] — её хэш, но без остатка соли у открытой: у каждого телефона он свой ([accepted]), и
 * одна и та же версия выглядела бы разными. Прежний открытый текст защищённой заметки по нему не подобрать: в теле
 * случайные id блоков.
 */
private fun Note.content(): String = (if (encrypted) this else copy(salt = "", hint = "")).contentHash()

/** Текст заметки: метка, закрепление и новая соль у того же ключа ([NotesVm.upgradeSalt]) его не меняют, шифр его — тоже. */
private fun Note.text(): String = sha256((title + FIELD_SEPARATOR + body).toByteArray()).hex().take(HASH_CHARS)

/** Версия заметки для [Note.past]: содержание, текст и дата. Вернулось прежнее содержание — версия уже другая. */
internal fun Note.version(): String = "${content()}.${text()}@$updatedAt"

/**
 * Сколько версий помнит [Note.past].
 * shortcut: телефон, отставший на столько же сверенных версий, разбирают даты, как до 4.0.5; больше — если столько
 * синхронизаций мимо одного из телефонов станет обычным делом.
 */
private const val PAST = 16

private val VERSION = Regex("[0-9a-f]{$HASH_CHARS}[.][0-9a-f]{$HASH_CHARS}@-?[0-9]{1,19}")

/** [Note.past] списком. Поле приезжает и из чужого пакета: лишнее в нём отсеивается. */
internal fun Note.versions(): List<String> = past.split(' ').filter { VERSION.matches(it) }

/** [versions] — в [Note.past]: повторы — на последнем месте, старые выпадают. */
internal fun pastOf(versions: List<String>): String =
    versions.asReversed().distinct().take(PAST).asReversed().joinToString(" ")

/**
 * Сделана ли эта из [other]: 2 — из неё самой, 1 — из такой же, но с другой датой, 0 — нет. Дата у одинаковых бывает
 * разной: осталась от 4.0.4 или одно и то же сделали на обоих телефонах (закрепили). А такая же среди предков самой
 * [other] не в счёт: там к прежнему вернулись новой правкой, и о ней здесь не знают.
 */
private fun Note.knows(other: Note): Int {
    val content = other.content()
    val line = other.versions()
    // Та же версия под другими датами ([publishedTo]).
    val same = line.takeLastWhile { it.startsWith(content) } + other.version()
    val known = versions()
    return when {
        known.any { it in same } -> 2
        known.any { it.startsWith(content) && it !in line } -> 1
        else -> 0
    }
}

/** Сделана ли эта из текста [other], пусть и не из неё самой: закрепили её или перевели её соль там уже после. */
private fun Note.knowsText(other: Note): Boolean =
    other.text().let { text -> text == text() || versions().any { ".$text@" in it } }

/** Поля, которые сверяет синхронизация. Сменилось одно из них — сдвигается и дата ([Db.change]). */
internal fun Note.hashed(): List<String> = listOf(
    id, title, body, preview, tag, hint, salt, media, prevId, nextId, encrypted.toString(), pinned.toString(),
)

/** Хэш содержимого вложения. Имена файлов случайны, но полагаться на имя нельзя — только на байты. */
fun hashOf(bytes: ByteArray): String = sha256(bytes).hex().take(HASH_CHARS)

/** Общий хэш пакета: по нему получатель понимает, что доехало ровно то, что отправляли. */
fun digestOf(hashes: List<String>): String = sha256(hashes.joinToString(",").toByteArray()).hex()

@Serializable
data class SyncEntry(
    @SerialName("i") val id: String,
    @SerialName("h") val hash: String,
    @SerialName("t") val updatedAt: Long,
)

/**
 * Что получатель показывает отправителю: опись своих заметок, список уже лежащих у него
 * вложений и открытый ключ сеанса ([newSessionKeys]). Имена вложений случайны и неизменны, поэтому «имя уже есть» —
 * это «файл уже есть», и второй раз фотографию гонять через камеру не нужно.
 */
@Serializable
data class SyncManifest(
    // Формат описи не менялся с первого выпуска, и `v` в нём остаётся 1: старое приложение по нему
    // принимает опись и присылает свой пакет, а по пакету новое говорит, кому обновляться.
    @SerialName("v") val version: Int = 1,
    @SerialName("d") val device: String = "",
    @SerialName("k") val key: String = "",
    @SerialName("e") val entries: List<SyncEntry> = emptyList(),
    @SerialName("f") val files: List<String> = emptyList(),
    /** Версия протокола ([SYNC_VERSION]) того, кто показал опись. Нет поля — приложение до второй. */
    @SerialName("p") val protocol: Int = 1,
    /** Берёт и вложения с обратной чертой в имени. Нет поля — 4.0.4 и раньше: из-за такого имени отвергнет весь пакет. */
    @SerialName("b") val backslash: Boolean = false,
)

/** Вложение в пакете: имя файла, длина и хэш содержимого. */
@Serializable
data class SyncFile(
    @SerialName("n") val name: String,
    @SerialName("s") val size: Int,
    @SerialName("h") val hash: String,
)

/** Опись пакета: заметки, хэш каждой, опись вложений и общий хэш всего вместе. */
@Serializable
data class SyncPayload(
    @SerialName("v") val version: Int = SYNC_VERSION,
    @SerialName("d") val device: String = "",
    @SerialName("n") val notes: List<Note> = emptyList(),
    @SerialName("h") val hashes: List<String> = emptyList(),
    @SerialName("f") val files: List<SyncFile> = emptyList(),
    @SerialName("g") val digest: String = "",
)

/** Разобранный пакет: опись и байты вложений по именам. */
class SyncPackage(val payload: SyncPayload, val files: Map<String, ByteArray>)

/**
 * Ключи сеанса. Заметки едут по воздуху картинкой: снять оба экрана на видео проще, чем влезть в чужой
 * Wi-Fi. Поэтому ключа в кадрах нет вовсе: опись несёт открытый ключ получателя (P-256), пакет — открытый
 * ключ одноразовой пары отправителя, а шифрует его общий ключ ECDH, которого по двум открытым не вывести.
 * AES-GCM заодно ловит подмену кадров.
 *
 * shortcut: подмену самих кодов (чужой QR перед камерой, MITM) ловит только глаз — сверки короткого кода на
 * обоих экранах нет. Нужна станет — SAS из [sessionKey].
 */
fun newSessionKeys(): KeyPair = KeyPairGenerator.getInstance("EC").apply { initialize(P256) }.generateKeyPair()

private val P256: ECParameterSpec by lazy {
    AlgorithmParameters.getInstance("EC").apply { init(ECGenParameterSpec("secp256r1")) }.getParameterSpec(ECParameterSpec::class.java)
}

/** Открытый ключ из описи или пакета. null — не EC или не P-256: с ключом чужой кривой общий не считаем. */
fun decodePublicKey(encoded: ByteArray): PublicKey? = runCatching {
    KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(encoded)) as ECPublicKey
}.getOrNull()?.takeIf { it.params.curve == P256.curve && it.params.generator == P256.generator }

fun String.decodePublicKey(): PublicKey? =
    runCatching { Base64.getDecoder().decode(this) }.getOrNull()?.let(::decodePublicKey)

/** AES-256 сеанса: SHA-256 секрета ECDH и обоих открытых ключей — получателя, затем отправителя. */
private fun sessionKey(own: PrivateKey, theirs: PublicKey, receiver: ByteArray, sender: ByteArray): ByteArray {
    val shared = KeyAgreement.getInstance("ECDH").run { init(own); doPhase(theirs, true); generateSecret() }
    return MessageDigest.getInstance("SHA-256").run { update(shared); update(receiver); update(sender); digest() }
        .also { shared.fill(0) }
}

/** Пакет к отправке: длина и открытый ключ одноразовой пары отправителя, затем [packStream] под общим ключом. */
fun sealPackage(plain: ByteArray, receiver: PublicKey): ByteArray {
    val own = newSessionKeys()
    val sender = own.public.encoded
    val key = sessionKey(own.private, receiver, receiver.encoded, sender)
    val sealed = try { packStream(plain, key) } finally { key.fill(0) }
    return byteArrayOf((sender.size shr 8).toByte(), sender.size.toByte()) + sender + sealed
}

/** Обратный разбор [sealPackage]. null — битый ключ отправителя, чужая пара, мусор или больше [limit] байт. */
fun openPackage(blob: ByteArray, own: KeyPair, limit: Int = PACKAGE_LIMIT): ByteArray? {
    if (blob.size < 2) return null
    val size = ((blob[0].toInt() and 0xFF) shl 8) or (blob[1].toInt() and 0xFF)
    if (size > blob.size - 2) return null
    val sender = blob.copyOfRange(2, 2 + size)
    val theirs = decodePublicKey(sender) ?: return null
    val key = runCatching { sessionKey(own.private, theirs, own.public.encoded, sender) }.getOrNull() ?: return null
    return try { unpackStream(blob, key, limit, from = 2 + size) } finally { key.fill(0) }
}

fun ByteArray.asKey(): SecretKeySpec = SecretKeySpec(this, "AES")

fun manifestOf(
    notes: List<Note>,
    device: String,
    key: PublicKey,
    files: List<String>,
): SyncManifest = SyncManifest(
    device = device,
    key = Base64.getEncoder().encodeToString(key.encoded),
    entries = notes.map { SyncEntry(it.id, it.contentHash(), it.updatedAt) },
    files = files,
    protocol = SYNC_VERSION,
    backslash = true,
)

/** Что уйдёт с этого телефона и почему. Числа показываются человеку до показа кода. */
@Immutable
data class SendPlan(
    val notes: List<Note> = emptyList(),
    /** Нет у получателя. */
    val fresh: Int = 0,
    /** Есть у обоих, у нас свежее. */
    val newer: Int = 0,
    /** Есть у обоих, у получателя свежее — уйдёт всё равно, решать будет он. */
    val older: Int = 0,
    val same: Int = 0,
    /** Вложения отправляемых заметок, которых у получателя ещё нет: имя и размер. */
    val files: List<Outgoing> = emptyList(),
    /** Вложения, которые не уедут: их здесь нет, блоки потеряны ([withoutLost]) или имя получателю не подходит. */
    val lost: List<String> = emptyList(),
    /** Сколько вложений совпавших заметок у получателя пропало: они едут отдельным проходом ([planSend]). */
    val later: Int = 0,
) {
    val empty: Boolean get() = notes.isEmpty() && files.isEmpty()

    /** Тот же план без потерянных вложений; [reads] — прочлось ли до конца. Заметки с ними едут, как и с пропавшими. */
    fun withoutLost(reads: (String) -> Boolean): SendPlan {
        val (whole, torn) = files.partition { reads(it.name) }
        return copy(files = whole, lost = lost + torn.map { it.name })
    }
}

/** Вложение к отправке: имя и размер в хранилище. */
@Immutable
data class Outgoing(val name: String, val size: Long)

/**
 * Отправитель шлёт всё, что не совпало побайтово, включая заметки, где его версия старее:
 * выбор «чья версия победит» принадлежит той базе, которую будут менять, а она у получателя. [stored] — вложения
 * здешнего хранилища: имя и размер.
 */
fun planSend(mine: List<Note>, theirs: SyncManifest, stored: Map<String, Long>): SendPlan {
    val known = theirs.entries.associateBy { it.id }
    val sending = mutableListOf<Note>()
    var fresh = 0
    var newer = 0
    var older = 0
    var same = 0
    for (note in mine) {
        val their = known[note.id]
        when {
            their == null -> { fresh++; sending += note }
            their.hash == note.contentHash() -> same++
            note.updatedAt > their.updatedAt || note.versions().any { it.startsWith(their.hash) && it.endsWith("@${their.updatedAt}") } -> { newer++; sending += note }
            else -> { older++; sending += note }
        }
    }
    // Файла может не быть и здесь — заметка тогда уже сломана, и на том телефоне она будет сломана ровно так же:
    // переносится состояние, а не догадки о нём. Но человек об этом узнает ([SendPlan.lost]).
    val there = theirs.files.toSet()
    fun missing(notes: List<Note>): Pair<List<Outgoing>, List<String>> {
        val (sent, left) = namesOf(notes.map { it.media }, stored.keys + there).filter { it !in there }
            .partition { it in stored && (theirs.backslash || '\\' !in it) }
        return sent.map { Outgoing(it, stored.getValue(it)) } to left
    }
    val (whole, wholeLost) = missing(mine)
    // Заметка совпала, а вложения её у получателя нет: там потеряли его блоки, и целое — только здесь. Едет такое,
    // когда заметок слать не надо: вместе с ним пара строк шла бы под камерой часами, а то и не поместилась бы вовсе.
    if (sending.isEmpty()) return SendPlan(same = same, files = whole, lost = wholeLost)
    val (files, lost) = missing(sending)
    return SendPlan(sending, fresh, newer, older, same, files, lost, later = (whole - files.toSet()).size)
}

/** Длина описи в начале пакета. */
private const val PACKAGE_HEADER = 4

/**
 * Пакет: `длина описи (4 байта) | опись JSON | байты вложений подряд`.
 *
 * Вложения лежат рядом с JSON, а не внутри него: base64 раздул бы каждую фотографию на треть,
 * а треть лишних байт — это треть лишнего времени под камерой.
 */
fun packageOf(notes: List<Note>, device: String, files: List<String>, read: (String) -> ByteArray): ByteArray {
    // Напоминания остаются на своём телефоне ([accepted]) — незачем и отдавать места и время тому, кто их не возьмёт.
    val sent = notes.map { it.copy(remindAt = 0, placeLat = 0.0, placeLon = 0.0, placeRadius = 0f) }
    // Два прохода по вложениям, а не один: описи нужны их длины и хэши, а она идёт в пакете
    // раньше самих байтов. Зато в куче живёт одно вложение за раз, а не все сразу и не втроём
    // (список байтов, буфер потока и его копия) — на десятке фотографий это разница в разы.
    val entries = files.map { name -> read(name).let { SyncFile(name, it.size, hashOf(it)) } }
    val hashes = sent.map { it.contentHash() }
    val head = json.encodeToString(
        SyncPayload(
            device = device,
            notes = sent,
            hashes = hashes,
            files = entries,
            digest = digestOf(hashes + entries.map { it.hash }),
        )
    ).toByteArray()
    val out = ByteArray(PACKAGE_HEADER + head.size + entries.sumOf { it.size })
    intArrayOf(24, 16, 8, 0).forEachIndexed { index, shift ->
        out[index] = (head.size ushr shift and 0xFF).toByte()
    }
    head.copyInto(out, PACKAGE_HEADER)
    var at = PACKAGE_HEADER + head.size
    files.forEachIndexed { index, name ->
        val bytes = read(name)
        // Файл изменился между проходами — с описью он уже не сойдётся, отправлять нечего.
        require(bytes.size == entries[index].size) { "вложение $name изменилось" }
        bytes.copyInto(out, at)
        at += bytes.size
    }
    return out
}

/** null — это не пакет: обрезанная опись, чужой формат или несходящиеся длины вложений. */
fun readPackage(raw: ByteArray): SyncPackage? {
    if (raw.size <= PACKAGE_HEADER) return null
    var length = 0
    for (index in 0 until PACKAGE_HEADER) length = length shl 8 or (raw[index].toInt() and 0xFF)
    // Вычитанием, как и у вложений ниже: сложение при длине под Int.MAX_VALUE уходит в минус.
    if (length <= 0 || length > raw.size - PACKAGE_HEADER) return null
    val payload = runCatching {
        json.decodeFromString<SyncPayload>(String(raw, PACKAGE_HEADER, length, Charsets.UTF_8))
    }.getOrNull() ?: return null
    var at = PACKAGE_HEADER + length
    val files = LinkedHashMap<String, ByteArray>()
    for (entry in payload.files) {
        // Вычитанием, а не сложением: `at + entry.size` при заявленной длине под два миллиарда
        // переполняет Int, уходит в минус и проходит проверку — а copyOfRange потом падает.
        if (entry.size < 0 || entry.size > raw.size - at) return null
        files[entry.name] = raw.copyOfRange(at, at + entry.size)
        at += entry.size
    }
    return SyncPackage(payload, files)
}

/**
 * Сверка приёмки: каждая заметка и каждое вложение совпадают со своим хэшем, а список хэшей —
 * с общим. Не сошлось — на диск не пишется ничего.
 */
fun verifyPackage(pkg: SyncPackage): Boolean {
    val payload = pkg.payload
    if (payload.version != SYNC_VERSION) return false
    if (payload.notes.size != payload.hashes.size) return false
    if (payload.notes.indices.any { payload.notes[it].contentHash() != payload.hashes[it] }) return false
    if (payload.files.size != pkg.files.size) return false
    for (entry in payload.files) {
        if (!validMediaName(entry.name)) return false
        val bytes = pkg.files[entry.name] ?: return false
        if (bytes.size != entry.size || hashOf(bytes) != entry.hash) return false
    }
    return digestOf(payload.hashes + payload.files.map { it.hash }) == payload.digest
}

/** Что делать с заметкой, которая есть у обоих, но разная. */
enum class MergeMode {
    /** Побеждает свежая по времени правки. */
    NEWER,

    /** Обе остаются: присланная ложится рядом копией. Не теряется ничего и никогда. */
    BOTH,

    /** Побеждает присланная. */
    INCOMING,
}

/** План миграции базы: показывается до записи, ровно этими же списками потом и пишется. */
@Immutable
data class ApplyPlan(
    /** Заметок нет у нас — появятся. */
    val added: List<Note> = emptyList(),
    /** Заметки есть у нас — будут переписаны присланной версией. */
    val updated: List<Note> = emptyList(),
    /** Версии, которые лягут рядом отдельными заметками: присланные ([MergeMode.BOTH]) и наши ([aside]). */
    val copies: List<Note> = emptyList(),
    /** Расхождения, где наша версия остаётся как есть. */
    val kept: Int = 0,
    /** Совпало побайтово — трогать нечего. */
    val same: Int = 0,
    /** Из [updated]: защиту поставят, снимут или сменят соль либо подсказку. */
    val protection: Int = 0,
    /** Из [updated]: наша открытая правка, о которой присланная защищённая не знает. Уходит в историю. */
    val unseen: Set<String> = emptySet(),
    /**
     * Из [updated]: наша защищённая, текста которой присланная не знает, а соль у той другая, — id заметки и той из
     * [copies], которой наша остаётся. Соль живёт в заметке: в истории такую версию не открыл бы и её пароль.
     */
    val aside: Map<String, String> = emptyMap(),
    /** Наши версии, против которых решалось [updated]: сменилась такая до записи — решение уже не о ней. */
    val replaced: List<Note> = emptyList(),
) {
    /** Всё, что уйдёт в базу одной пачкой. */
    val writes: List<Note> get() = added + updated + copies

    val changes: Int get() = added.size + updated.size + copies.size
}

/**
 * Разбор пакета против своей базы. Ничего не пишет — только считает, что произойдёт.
 * `copyTitle` даёт заголовок копии («Планы» → «Планы (копия)»): строка приходит из ресурсов.
 */
fun planApply(
    mine: List<Note>,
    payload: SyncPayload,
    mode: MergeMode,
    copyTitle: (String) -> String,
): ApplyPlan {
    val now = System.currentTimeMillis()
    val byId = mine.associateBy { it.id }
    val here = byId.keys + payload.notes.filter { it.deletedAt == 0L }.map { it.id }
    val added = mutableListOf<Note>()
    val updated = mutableListOf<Note>()
    val copies = mutableListOf<Note>()
    val replaced = mutableListOf<Note>()
    val unseen = mutableSetOf<String>()
    val aside = mutableMapOf<String, String>()
    var kept = 0
    var same = 0
    var protection = 0
    // Один id — одна заметка. Повтор писался бы поверх себя же, и каждый прежний дубль уходил бы в
    // историю, пока не вытеснил бы из неё все настоящие версии.
    for (note in payload.notes.distinctBy { it.id }) {
        val current = byId[note.id]
        val incoming = note.accepted(current, now)
        when {
            // Чужая корзина — не приказ: синхронизация ничего не удаляет. Отправитель шлёт только живые
            // заметки, так что это подделанный пакет. Негодный id — тоже: такую запись хранилище не примет.
            note.deletedAt != 0L || !validRecordId(note.id) -> kept++
            current == null -> added += incoming
            current.contentHash() == incoming.contentHash() -> same++
            mode == MergeMode.BOTH -> copies += note.accepted(null, now).copy(
                id = UUID.randomUUID().toString(),
                past = "",
                title = copyTitle(note.title),
                pinned = false,
            )
            // Соль слабее нашей: прежний формат лёг бы на место переведённого, и подбор пароля снова
            // стоил бы втрое дешевле. Тот же ли в ней ключ, без пароля не понять — такую версию не берём.
            // shortcut: соль переводят только при входе паролем. Правки с телефона, где заметку открывают лишь
            // отпечатком, сюда не лягут («Останется как есть»), пока там не войдут паролем.
            current.encrypted && incoming.encrypted &&
                iterationsOf(incoming.salt) < iterationsOf(current.salt) -> kept++
            mode == MergeMode.INCOMING || incoming.replaces(current) -> {
                updated += incoming
                replaced += current
                val news = !incoming.knowsText(current)
                // Предков нет — прислал 4.0.4: там прежний текст от правки отличает только дата.
                if (news && incoming.encrypted && !current.encrypted &&
                    (incoming.past.isNotEmpty() || current.updatedAt > incoming.updatedAt)
                ) {
                    unseen += current.id
                }
                // Здесь дата не поможет: пропал бы текст, а лишняя заметка — нет. Тот же ли ключ под другой солью, без
                // пароля не понять.
                if (news && current.encrypted && (!incoming.encrypted || incoming.salt != current.salt)) {
                    val own = current.asOwnNote(copyTitle)
                    aside[current.id] = own.id
                    if (own.id !in here) copies += own
                }
                if (incoming.encrypted != current.encrypted || incoming.salt != current.salt ||
                    incoming.hint != current.hint
                ) {
                    protection++
                }
            }
            else -> kept++
        }
    }
    return ApplyPlan(added, updated, copies, kept, same, protection, unseen, aside, replaced)
}

/**
 * Эта версия отдельной заметкой: со своими солью, подсказкой, файлами и ключом под отпечаток. Id — из неё самой: на
 * каждом телефоне, где лежала такая же, выйдет одна и та же заметка, и повторная синхронизация второй не заведёт.
 * Напоминания остаются у прежней.
 */
internal fun Note.asOwnNote(copyTitle: (String) -> String): Note = copy(
    id = UUID.nameUUIDFromBytes("$id$FIELD_SEPARATOR$title$FIELD_SEPARATOR$body".toByteArray()).toString(),
    title = copyTitle(title),
    pinned = false,
    remindAt = 0,
    placeLat = 0.0,
    placeLon = 0.0,
    placeRadius = 0f,
    past = "",
)

/**
 * Ляжет ли эта версия поверх [mine] — здесь и на том телефоне ответ один, иначе они не сошлись бы никогда.
 *
 * Одна сделана из другой ([knows]) — ложится поздняя, что бы ни показывали часы. Не знает другую ни одна — это две правки,
 * и ложится свежая ([BY_FRESHNESS]), но защищённая поверх открытой — всегда: защиты человек не снимал. А смену защиты,
 * сделанную из того же текста ([knowsText]), не отменяют ни закрепление, ни перевод соли.
 *
 * shortcut: 4.0.4 предков не пишет. Снятая там защита и заметка, возвращённая там к уже сверенному состоянию, сюда сами
 * не доедут: вторую не отличить от давней версии, у которой спешили часы. «Останется как есть», пока не выберут «Взять
 * присланную».
 */
private fun Note.replaces(mine: Note): Boolean {
    val line = knows(mine) - mine.knows(this)
    val text = knowsText(mine).compareTo(mine.knowsText(this))
    return when {
        line != 0 -> line > 0
        stale(mine) && text != 0 -> text > 0
        knows(mine) == 0 && encrypted != mine.encrypted -> encrypted
        else -> BY_FRESHNESS.compare(this, mine) > 0
    }
}

/**
 * Какая из двух версий заметки свежее: по дате, а при одной дате — по содержимому, одинаково на обоих телефонах, иначе
 * они не сошлись бы никогда. Дата одна у закреплённой в 4.0.4 и раньше и у прочитанной поиском на обоих телефонах:
 * остаётся защищённая, закреплённая, та, где текста больше.
 */
private val BY_FRESHNESS = compareBy<Note>(
    { it.updatedAt }, { it.encrypted }, { it.pinned }, { it.body.length }, { it.contentHash() },
)

/** Итерации PBKDF2 по соли заметки. Нечитаемая соль — ноль: слабее любой настоящей. */
private fun iterationsOf(salt: String): Int = runCatching { Crypto.kdfOf(salt).first }.getOrDefault(0)

/**
 * Присланная заметка в том виде, в каком её можно записать поверх [current] (null — новая).
 *
 * Ключ под отпечаток и напоминания остаются на своём телефоне: чужого ключа у нас нет, а чужой будильник
 * или геозона заводились бы здесь, так и не показавшись в плане. Сменилась защита — геометку не
 * берём и свою: напоминание ставят заново. Свой ключ под отпечаток годится, пока соль та же.
 *
 * Папки не едут, поэтому папка всегда своя, а у новой заметки — корень. Архив, избранное и признак шаблона —
 * тоже свои: в [contentHash] их нет, и в плане такая перемена не показалась бы.
 *
 * Дата из будущего остаётся как есть: у того телефона спешили часы, а следующая правка и здесь ляжет позже неё
 * ([datedOver]). Приведённая к «сейчас», она осталась бы будущей там, и правки отсюда туда не доехали бы никогда.
 * Открытой заметке соль не нужна; свою, если осталась, не трогаем — иначе запись ушла бы в ветку смены
 * защиты, мимо истории. Присланная «соль» открытой заметки не берётся по той же причине.
 */
private fun Note.accepted(current: Note?, now: Long): Note {
    val place = current?.takeIf { it.encrypted == encrypted }
    val open = current?.takeIf { !it.encrypted }
    val keyed = current?.takeIf { encrypted && it.encrypted && it.salt == salt }
    return copy(
        bioUnlock = keyed?.bioUnlock ?: false,
        bioWrapped = keyed?.bioWrapped.orEmpty(),
        folderId = current?.folderId.orEmpty(),
        archived = current?.archived ?: archived,
        favorite = current?.favorite ?: favorite,
        template = current?.template ?: template,
        salt = if (encrypted) salt else open?.salt.orEmpty(),
        hint = if (encrypted) hint else open?.hint.orEmpty(),
        updatedAt = if (updatedAt > LAST_DATE) now else updatedAt,
        remindAt = current?.remindAt ?: 0L,
        placeLat = place?.placeLat ?: 0.0,
        placeLon = place?.placeLon ?: 0.0,
        placeRadius = place?.placeRadius ?: 0f,
    ).readable()
}

/**
 * Финальная проверка: записанное перечитывается из базы и сверяется по хэшу. Ловит не только
 * помехи в канале, но и всё, что могло случиться при самой записи.
 */
fun verifyWritten(written: List<Note>, reread: List<Note?>): Boolean =
    written.size == reread.size &&
        written.indices.all { reread[it]?.contentHash() == written[it].contentHash() }

/** То же самое для вложений: байты перечитываются из хранилища и сверяются по длине и хэшу. */
fun verifyFiles(files: List<SyncFile>, read: (String) -> ByteArray?): Boolean = files.all { entry ->
    val bytes = if (validMediaName(entry.name)) read(entry.name) else null
    bytes != null && bytes.size == entry.size && hashOf(bytes) == entry.hash
}
