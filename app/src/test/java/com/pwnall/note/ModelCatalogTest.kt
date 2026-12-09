package com.pwnall.note

import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.security.MessageDigest

/**
 * Модель из каталога узнаётся только по SHA-256 скачанного: ни вес, ни имя папки её не делают
 * рекомендованной. Своя модель при этом остаётся рабочей — это проверяют тесты установки.
 */
class ModelCatalogTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val other = "0".repeat(64)

    @Test
    fun `у каждой модели каталога настоящий sha256`() {
        val hex = Regex("[0-9a-f]{64}")
        GRAMMAR_MODELS.forEach { model ->
            model.files.forEach { assertTrue("${model.repo}: ${it.path}", hex.matches(it.sha256)) }
        }
        STT_MODELS.forEach { model ->
            assertTrue(model.folder, model.sha256.isNotEmpty() && model.sha256.all(hex::matches))
        }
    }

    @Test
    fun `у модели проверки текста роли файлов не повторяются — иначе строгое узнавание не сработает`() {
        GRAMMAR_MODELS.forEach { model ->
            val roles = model.files.mapNotNull { grammarRole(it.path.substringAfterLast('/')) }
            assertEquals(model.repo, roles.size, roles.toSet().size)
        }
    }

    @Test
    fun `модель проверки текста узнаётся по хэшам, а не по весу`() {
        val model = GRAMMAR_MODELS.first { it.bos != null }
        val hashes = model.files.associate { grammarRole(it.path.substringAfterLast('/'))!! to it.sha256 }
        assertEquals(model, catalogGrammar(hashes))
        // Лишний файл движок откроет — с ним модель уже своя, без доверия каталога (F-24).
        assertNull(catalogGrammar(hashes + ("spm.model" to other)))
        assertNull(catalogGrammar(hashes - hashes.keys.first()))
        // Подменённый файл той же роли — уже своя модель, и затравку каталога она не получает.
        assertNull(catalogGrammar(hashes + ("encoder.onnx" to other)))
        assertNull(catalogGrammar(hashes + ("vocab.json" to other)))
        assertNull(catalogGrammar(emptyMap()))
    }

    @Test
    fun `модель распознавания узнаётся по хэшам всего скачанного`() {
        val packed = STT_MODELS.single { it.folder == "sherpa-onnx-streaming-zipformer-ar_en_id_ja_ru_th_vi_zh-2025-02-10" }
        assertTrue(packed.single && packed.sha256.size >= 2)
        for (sha in packed.sha256) {
            assertEquals(packed, catalogStt(packed.folder, mapOf("archive" to sha)))
        }
        // То же имя папки, другой архив — своя модель.
        assertNull(catalogStt(packed.folder, mapOf("archive" to other)))
        // Хэшей нет — модель ставили раньше, чем их начали записывать.
        assertNull(catalogStt(packed.folder, null))
        // Хэш сошёлся, а папка другая: по имени папки движок узнаёт семейство, оно часть модели.
        assertNull(catalogStt("sherpa-onnx-streaming-zipformer-other", mapOf("archive" to packed.sha256.first())))

        // Модель, которую у авторов берут по файлам: в каталоге хэш каждого файла.
        val loose = STT_MODELS.first { it.archiveMb == 0 }
        assertEquals(loose, catalogStt(loose.folder, mapOf("encoder" to loose.sha256[0], "tokens" to loose.sha256[1])))
        assertNull(catalogStt(loose.folder, mapOf("encoder" to loose.sha256[0], "tokens" to other)))

        // Наш zip с Hugging Face ([MODEL_ZIPS]) узнаётся по хэшу всего архива — той же папкой.
        val zipped = STT_MODELS.first { it.zip != null }
        assertEquals(zipped, catalogStt(zipped.folder, mapOf("archive" to zipped.zip!!.sha256)))
        assertNull(catalogStt("sherpa-onnx-streaming-zipformer-other", mapOf("archive" to zipped.zip!!.sha256)))
    }

    /** Хэш архива — всего файла: распаковка дочитывает и хвост за меткой конца tar. */
    @Test
    fun `хэш архива считается по всему файлу`() {
        val bytes = ByteArrayOutputStream()
        TarArchiveOutputStream(bytes).use { tar ->
            val data = "токены".toByteArray()
            tar.putArchiveEntry(TarArchiveEntry("m/tokens.txt").apply { size = data.size.toLong() })
            tar.write(data)
            tar.closeArchiveEntry()
        }
        val file = bytes.toByteArray() + ByteArray(50_000) { 7 }
        val hashing = Hashing(file.inputStream())
        assertEquals("m", unpackModel(hashing, "m.tar", folder.newFolder()))
        val expected = MessageDigest.getInstance("SHA-256").digest(file).joinToString("") { "%02x".format(it) }
        assertEquals(expected, hashing.hex())
    }
}
