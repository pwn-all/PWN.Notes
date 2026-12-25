// SPDX-License-Identifier: Apache-2.0
package com.pwnall.note.vault

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption

/** Что открывает каждый пароль: записи пространства (id → байты) или null — не открывает ничего. */
private typealias State = Map<String, Map<String, String>?>

/**
 * GATE-12, RFC 11.1.8: сбой на каждой записи и каждом force коммита, сворачивания, смены пароля, создания и
 * удаления пространства. После каждого контейнер открывается с диска заново всеми паролями: каждое пространство
 * в прежнем или новом состоянии целиком — не нечитаемое и не смесь, остальные не тронуты, в каждое уцелевшее
 * можно писать. Сбой трёх видов: смерть процесса (записанное до сбоя на диске, последняя запись порвана) и
 * отключение питания — после последнего force не осталось ничего или осталась только последняя запись (диск
 * переставил её раньше прочих: так видна пропущенная перед ней синхронизация). Переименований в ядре нет.
 * Создание и смена пароля повторяют шаги `Vault.createSpace` и `Vault.changePassword` приложения.
 *
 * Коммиты — только там, где известно, чьих блоков касаться нельзя: в обычном (размеченный контейнер) и в самом
 * секретном. Запись среднего может задеть неизвестное ему верхнее — это не сбой, а остаток ADR-004.
 */
class FaultInjectionTest {
    @get:Rule val temp = TemporaryFolder()
    private val fast = KdfParams(1024, 1, 1)

    private fun payload(slot: Int, level: Int, area: Int, lower: List<SlotPayload>) = SlotPayload(
        slot, level, area, if (level == 0) 1 else 2, 0,
        VaultCrypto.random(16), VaultCrypto.random(32), VaultCrypto.random(32),
        lower.map { LowerRef(it.slot, it.rootArea, it.kMap) },
    )

    // Ячейки и области — вразброс; у D, которое создаёт сценарий, они свободны.
    private val a = payload(3, 0, 5, emptyList())
    private val b = payload(6, 1, 2, listOf(a))
    private val c = payload(1, 2, 7, listOf(a, b))
    private val d = payload(4, 3, 0, listOf(a, b, c))
    private val names = listOf(A, B, C, B2, D)

    @Test fun `коммит в обычном пространстве`() = inject { box -> change(box, A) }

    @Test fun `коммит в самом секретном пространстве`() = inject { box -> change(box, C) }

    /** RFC 7.5: под потолком 3/4 места нет — контейнер растёт посреди коммита. */
    @Test fun `коммит с ростом контейнера`() = inject { box ->
        open(box, C).use { s ->
            s.diskRoom = { Long.MAX_VALUE }
            val usage = s.usage()
            s.put("grown", 1, bytes(((usage.total * 3 / 4 - usage.occupied) / 2 + 4) * RecordBlocks.DATA, 22))
        }
        check(box.blocks > 512) { "контейнер не вырос" }
    }

    /** RFC 7.5: нули после обрыва ищут в последних 16 МиБ — больше несброшенного на диск рост не держит. */
    @Test fun `рост сбрасывает на диск не реже, чем проверяется хвост`() {
        val file = copy(base())
        val salt = Container.open(file, fast)!!.use { it.salt.copyOf() }
        val channel = FaultChannel(FileChannel.open(file.toPath(), StandardOpenOption.READ, StandardOpenOption.WRITE))
        Container(channel, salt, fast, partitioned = true).use {
            it.grow(9_000)
            assertEquals(9_512, it.blocks)
        }
        assertEquals(16L shl 20, channel.mostUnforced)
    }

    @Test fun `сворачивание журнала`() = inject { box -> open(box, B).use { it.compact() } }

    /** RFC 6.6: между записью нового поколения и стиранием прежнего открывают оба пароля — данные одни. */
    @Test fun `смена пароля`() = inject(between = { before -> before + (B2 to before[B]) }) { box ->
        val (slot, fresh) = Slots.unlock(box, key(box, B))!!
        Slots.changePassword(box, slot, fresh, key(box, B2))
    }

    @Test fun `создание пространства`() = inject { box ->
        Space.create(box, d).close()
        Slots.replace(box, d.slot, key(box, D), d)
    }

    @Test fun `удаление обычного пространства`() = inject { box -> open(box, A).destroy() }

    @Test fun `удаление среднего пространства`() = inject { box -> open(box, B).destroy() }

    /**
     * [op] над копией общего начала с отказом на каждом событии по очереди, пока оно не пройдёт целиком. [between] —
     * допустимое промежуточное состояние, кроме прежнего и нового.
     */
    private fun inject(between: ((State) -> State)? = null, op: (Container) -> Unit) {
        val base = base()
        val before = state(copy(base))
        val after = copy(base).also { run(it, op) }.let { state(it) }
        val allowed = listOfNotNull(before, after, between?.invoke(before))
        for (crash in Crash.entries) {
            var event = 1
            while (true) {
                val file = copy(base)
                val crashed = run(file, op, event, crash)
                val found = state(file)
                assertTrue("$crash, событие $event: ${brief(found)} вместо одного из ${allowed.map { brief(it) }}", found in allowed)
                probe(file)
                if (!crashed) break
                event++
            }
            assertTrue("сбоев слишком мало: $event", event > 3)
        }
    }

    /** A, B, C с записями; последний коммит каждого заменяет запись — у всех есть пул и список очистки. */
    private fun base(): File {
        val file = File(temp.root, "base")
        if (file.exists()) return file
        Container.create(file, 512, fast).use { box ->
            for ((password, p) in listOf(A to a, B to b, C to c)) {
                Space.create(box, p).use { s ->
                    s.commit(listOf(
                        Space.Change.Put("small", 1, bytes(100, p.level)),
                        Space.Change.Put("x", 1, bytes(5000, p.level)),
                        Space.Change.Put("gone", 1, bytes(10, p.level)),
                    ))
                    s.put("x", 1, bytes(6000, p.level + 10))
                }
                Slots.write(box, p.slot, key(box, password), p)
            }
        }
        return file
    }

    private fun change(box: Container, password: String) = open(box, password).use {
        it.commit(listOf(
            Space.Change.Put("x", 1, bytes(9000, 20)),
            Space.Change.Del("gone"),
            Space.Change.Put("new", 1, bytes(20, 21)),
        ))
    }

    /** Как вход приложения: пароль → ячейка → пространство. */
    private fun open(box: Container, password: String): Space = Space.open(box, Slots.unlock(box, key(box, password))!!.second)!!

    private fun key(box: Container, password: String) = Slots.deriveKey(box, password.toCharArray())

    private fun copy(base: File): File = File(temp.root, "work").also { base.copyTo(it, overwrite = true) }

    /** Смерть процесса; питание — пропало всё после force; питание — уцелела только последняя запись. */
    private enum class Crash { KILL, POWER, POWER_KEEP_LAST }

    /** [op] через [FaultChannel] с отказом на событии [failAt]; true — отказ случился. */
    private fun run(file: File, op: (Container) -> Unit, failAt: Int = Int.MAX_VALUE, crash: Crash = Crash.KILL): Boolean {
        val salt = Container.open(file, fast)!!.use { it.salt.copyOf() }
        val channel = FaultChannel(FileChannel.open(file.toPath(), StandardOpenOption.READ, StandardOpenOption.WRITE))
        channel.failAt = failAt
        channel.powerLoss = crash != Crash.KILL
        channel.keepLast = crash == Crash.POWER_KEEP_LAST
        Container(channel, salt, fast, partitioned = true).use { box ->
            try {
                op(box)
            } catch (e: Exception) {
                if (!channel.crashed) throw e
            }
        }
        return channel.crashed
    }

    /** Открывает с диска каждым паролем; ячейка без пространства, потерянная или порченая копия — провал. */
    private fun state(file: File): State = Container.open(file, fast)!!.use { box ->
        names.associateWith { password ->
            Slots.unlock(box, key(box, password))?.let { (_, payload) ->
                val space = Space.open(box, payload) ?: throw AssertionError("$password открывает ячейку, но не пространство")
                space.use { s ->
                    assertTrue("$password: потеряны ${s.openingScrub.lostRecords}", s.openingScrub.lostRecords.isEmpty())
                    assertEquals("$password: испорчены копии", 0, s.openingScrub.repairedBlocks)
                    s.entries().associate { it.id to String(s.get(it.id)!!, Charsets.ISO_8859_1) }
                }
            }
        }
    }

    /** В каждое уцелевшее можно писать. От секретного к обычному: запись нижнего не знает верхнего и могла бы его задеть. */
    private fun probe(file: File) = Container.open(file, fast)!!.use { box ->
        names.mapNotNull { Slots.unlock(box, key(box, it))?.second }.distinctBy { it.slot }.sortedByDescending { it.level }.forEach { p ->
            Space.open(box, p)!!.use { it.put("probe", 1, bytes(50, 30)) }
        }
    }

    private fun brief(state: State) = state.mapValues { (_, records) -> records?.mapValues { it.value.length } }

    private fun bytes(size: Int, seed: Int) = ByteArray(size) { (it * 31 + seed).toByte() }

    private companion object {
        const val A = "пароль обычного"
        const val B = "пароль среднего"
        const val C = "пароль верхнего"
        const val B2 = "новый пароль среднего"
        const val D = "пароль нового"
    }
}
