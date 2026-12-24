package com.pwnall.note

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.InputStream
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
        assertEquals(listOf("a/../b.md", "..\\c.md"), unsafe)
    }

    @Test
    fun `пропуск записи идёт со счётом`() {
        // Бесконечный поток нулей: пропустить его «одним вызовом» значило бы распаковывать вечно.
        val endless = object : InputStream() {
            override fun read() = 0
            override fun read(b: ByteArray, off: Int, len: Int) = len
        }
        assertThrows(ArchiveTooBig::class.java) { UnpackBudget().counted(endless).skip(Long.MAX_VALUE) }
    }
}
