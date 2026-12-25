package com.pwnall.note

import org.apache.commons.compress.archivers.zip.Zip64Mode
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream
import com.pwnall.note.vault.Space
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Предел распаковки чужого архива: 200 000 файлов и 2 ГБ на всё, пропущенное тоже считается. */
class UnpackLimitsTest {

    private fun emptyEntries(count: Int): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { zip ->
            repeat(count) {
                zip.putNextEntry(ZipEntry("f$it.md"))
                zip.closeEntry()
            }
        }
    }.toByteArray()

    /** Временный файл пишется раньше хранилища: полный телефон — это про место, а не про битую копию. */
    @Test
    fun `сбой записи на полном телефоне называет место`() {
        fun disk(free: Long) = object : File("e") { override fun getUsableSpace() = free }
        assertThrows(Space.NoSpaceException::class.java) { orNoSpace(disk(4_095), 4_096) { throw IOException() } }
        val other = IOException()
        assertSame(other, assertThrows(IOException::class.java) { orNoSpace(disk(4_096), 4_096) { throw other } })
        assertEquals(7, orNoSpace(disk(0), 1) { 7 })
    }

    @Test
    fun `двести тысяч записей читаются, двести тысяч первая - нет`() {
        assertEquals(200_000, readZip(emptyEntries(200_000)).size)
        assertThrows(ArchiveTooBig::class.java) { readZip(emptyEntries(200_001)) }
    }

    @Test
    fun `папки в счёт файлов не идут`() {
        val zip = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                repeat(10) { zip.putNextEntry(ZipEntry("dir$it/")); zip.closeEntry() }
                repeat(200_000) { zip.putNextEntry(ZipEntry("f$it.md")); zip.closeEntry() }
            }
        }.toByteArray()
        assertEquals(200_000, readZip(zip).size)
    }

    @Test
    fun `запись больше 64 МиБ не обрезается, а пропускается с именем`() {
        val zip = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                zip.putNextEntry(ZipEntry("big/video.mp4"))
                val zeros = ByteArray(1 shl 20)
                repeat(65) { zip.write(zeros) }
                zip.closeEntry()
                zip.putNextEntry(ZipEntry("note.md"))
                zip.write("# Заметка".toByteArray())
                zip.closeEntry()
            }
        }.toByteArray()
        val oversized = mutableListOf<String>()
        val entries = readZip(zip, UnpackBudget(), oversized)
        assertEquals(setOf("note.md"), entries.keys)
        assertEquals(listOf("big/video.mp4"), oversized)
    }

    @Test
    fun `многоточие в имени - не путь наружу, а путь наружу назван`() {
        val zip = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                listOf("Подожди....md", "a/../b.md", "..\\c.md", "ok.md").forEach {
                    zip.putNextEntry(ZipEntry(it))
                    zip.write(1)
                    zip.closeEntry()
                }
            }
        }.toByteArray()
        val unsafe = mutableListOf<String>()
        assertEquals(setOf("Подожди....md", "ok.md"), readZip(zip, UnpackBudget(), unsafe = unsafe).keys)
        // Обратную черту архива Windows читалка отдаёт косой.
        assertEquals(listOf("a/../b.md", "../c.md"), unsafe)
    }

    /** Копия Bear: размеры каждой записи — после данных и по восемь байт, хотя файлы крохотные. */
    @Test
    fun `копия Bear читается целиком`() {
        val files = mapOf(
            "Bear Notes 2026-08-12 at 09.54.bear2bk/Рецепт 👋.textbundle/text.md" to "# Рецепт 👋\n\n#еда/супы",
            "Bear Notes 2026-08-12 at 09.54.bear2bk/Рецепт 👋.textbundle/info.json" to "{\"version\":2}",
            "Bear Notes 2026-08-12 at 09.54.bear2bk/tags.json" to "[]",
        )
        val zip = ByteArrayOutputStream().also { out ->
            ZipArchiveOutputStream(out).use { zip ->
                zip.setUseZip64(Zip64Mode.Always)
                files.forEach { (name, text) ->
                    zip.putArchiveEntry(ZipArchiveEntry(name))
                    zip.write(text.toByteArray())
                    zip.closeArchiveEntry()
                }
            }
        }.toByteArray()
        var broken = false
        assertEquals(files, readZip(zip) { broken = true }.mapValues { it.value.decodeToString() })
        assertFalse(broken)
    }

    /** Дата файла Obsidian — единственная дата заметки. Первый день 1980 года пишут вместо неё, а будущей не бывает. */
    @Test
    fun `время изменения файла известно, если архив его знает`() {
        val at = 1_700_000_000_000
        val zip = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                mapOf("a.md" to at, "пусто.md" to 315_532_800_000 - 12 * 3_600_000, "будущее.md" to System.currentTimeMillis() + 86_400_000).forEach { (name, time) ->
                    zip.putNextEntry(ZipEntry(name).apply { setTime(time) })
                    zip.write(1)
                    zip.closeEntry()
                }
            }
        }.toByteArray()
        val times = HashMap<String, Long>()
        assertEquals(3, readZip(zip, times = times).size)
        assertEquals(mapOf("a.md" to at), times)
    }

    /** Проводник Windows пишет имена и в кодировке DOS: такая запись пропадает не молча и соседей не отменяет. */
    @Test
    fun `имя не в UTF-8 и испорченные данные называются, а соседи читаются`() {
        val zip = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                listOf("AAA.md" to "первая", "b.md" to "вторая", "c.md" to "третья").forEach { (name, text) ->
                    zip.setMethod(ZipOutputStream.STORED)
                    val data = text.toByteArray()
                    zip.putNextEntry(ZipEntry(name).apply { size = data.size.toLong(); crc = CRC32().apply { update(data) }.value })
                    zip.write(data)
                    zip.closeEntry()
                }
            }
        }.toByteArray()
        fun read(bytes: ByteArray): Pair<Set<String>, Boolean> {
            var broken = false
            return readZip(bytes) { broken = true }.keys to broken
        }
        assertEquals(setOf("AAA.md", "b.md", "c.md") to false, read(zip))
        val name = String(zip, Charsets.ISO_8859_1).indexOf("AAA.md")
        assertEquals(setOf("b.md", "c.md") to true, read(zip.copyOf().also { it[name] = 0x84.toByte() }))
        val data = String(zip, Charsets.ISO_8859_1).indexOf(String("вторая".toByteArray(), Charsets.ISO_8859_1))
        assertEquals(setOf("AAA.md", "c.md") to true, read(zip.copyOf().also { it[data + 1] = (it[data + 1] + 1).toByte() }))
    }

    @Test
    fun `пропуск записи идёт со счётом`() {
        // Бесконечный поток нулей: пропустить его «одним вызовом» значило бы распаковывать вечно.
        val endless = object : InputStream() {
            override fun read() = 0
            override fun read(b: ByteArray, off: Int, len: Int) = len
        }
        assertThrows(ArchiveTooBig::class.java) { UnpackBudget().counted(endless).skip(Long.MAX_VALUE) }
        // У восстановления копии предел растёт с прочитанным: честной большой копии его хватает, бомбе — нет.
        val copy = UnpackBudget(maxBytes = 1_000, packed = { 100 }, over = Space::NoSpaceException)
        assertEquals(6_000, copy.counted(endless).skip(6_000))
        assertThrows(Space.NoSpaceException::class.java) { copy.counted(endless).skip(1) }
    }
}
