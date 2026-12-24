package com.pwnall.note

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Список лицензий в настройках называет всё, от чего приложение зависит и что предлагает поставить: MIT и BSD велят
 * показать авторов тому, у кого есть только APK.
 *
 * shortcut: видны только прямые зависимости; то, что приезжает с ними и внутри их .so, при обновлении сверяют руками.
 */
class LicensesTest {
    private val strings = File("src/main/res/values/strings.xml").readText()

    private fun list(name: String) =
        Regex("<string name=\"$name\"[^>]*>(.*?)</string>").find(strings)!!.groupValues[1].split("\\n")

    /** Группа зависимости — как она названа в списке. Точнее — раньше: берётся первая подошедшая. */
    private val names = listOf(
        "androidx.compose" to "Jetpack Compose", "androidx.room" to "Room", "androidx.camera" to "CameraX",
        "androidx.biometric" to "Biometric", "androidx." to "AndroidX", "com.google.zxing" to "ZXing", "com.google.guava" to "Guava",
        "com.k2fsa.sherpa.onnx" to "sherpa-onnx", "org.apache.commons:commons-compress" to "Commons Compress",
        "org.bouncycastle" to "Bouncy Castle ©", "org.jetbrains.kotlinx" to "kotlinx.serialization",
    )

    @Test
    fun `названа каждая библиотека, от которой зависит приложение`() {
        val modules = Regex("""(?m)^([\w-]+) = \{ module = "([^"]+)"""").findAll(File("../gradle/libs.versions.toml").readText())
            .associate { it.groupValues[1].replace('-', '.') to it.groupValues[2] }
        val used = Regex("""(?m)^\s+implementation\((?:variantOf\()?libs\.([\w.]+)\)""").findAll(File("build.gradle.kts").readText())
            .map { modules.getValue(it.groupValues[1]) }.filter { it != "com.pwnall:vault" }.toList()
        assertTrue(used.size > 10)
        used.forEach { module ->
            val name = names.firstOrNull { module.startsWith(it.first) }?.second
            assertTrue("$module: нет в списке лицензий", name != null && list("licenses_libraries").any { name in it })
        }
    }

    /** Модели без нашего архива ([MODEL_ZIPS]): автор и условия — по карточке модели или её исходника. */
    private val elsewhere = mapOf(
        "shenava" to "Shenava (mah92) — CC BY-NC 4.0",
        "ar_en_id_ja_ru_th_vi_zh" to "PengChengStarling (stdo) — Apache 2.0",
        "-uk-20k" to "NeMo multilingual 20k (NVIDIA) — NVIDIA NGC Terms of Use",
        "-vi-30M" to "Vietnamese zipformer 30M (hynt) — CC BY-NC-ND 4.0",
    )

    /** Модель попадает в наш репозиторий только с лицензией, и её сверяет соседний тест; прочие сверяются здесь. */
    @Test
    fun `названа каждая модель, которую приложение предлагает`() {
        val offered = STT_MODELS.map { it.repo } + GRAMMAR_MODELS.map { it.repo } + OCR_READERS.map { it.repo }
        val others = offered - MODEL_ZIPS.keys
        assertTrue(others.isNotEmpty())
        others.forEach { repo ->
            val line = elsewhere.entries.singleOrNull { it.key in repo }?.value
            assertTrue("$repo: нет в списке лицензий", line in list("licenses_model_list"))
        }
        // Условия строже, чем «назови автора», видны там, где модель выбирают.
        val strict = STT_MODELS.filter { model -> elsewhere.any { (key, line) -> key in model.repo && !line.endsWith("Apache 2.0") } }
        assertTrue(strict.size == 4)
        strict.forEach { model ->
            val license = elsewhere.entries.single { it.key in model.repo }.value.substringAfter("— ")
            assertTrue("${model.repo}: условий нет в заметке", model.note.endsWith("· $license"))
        }
    }

    @Test
    fun `краткая строка называет каждую лицензию из списков`() {
        val summary = list("licenses_summary").single().split(" · ")
        val licenses = (list("licenses_libraries") + list("licenses_model_list")).map { it.substringAfterLast("— ") }.toSet()
        assertTrue(licenses.size > 8)
        licenses.forEach { license -> assertTrue(license, summary.any { "$license ".startsWith("$it ") }) }
    }

    @Test
    fun `у каждой модели из нашего репозитория названы автор и лицензия`() {
        val models = Regex("""\(\s*"(Apache-2\.0|MIT|CC-BY(?:-SA)?-4\.0)",\s*"([^"]+)"""")
            .findAll(File("../scripts/build-models.py").readText()).map { it.groupValues[1] to it.groupValues[2] }.toSet()
        assertTrue(models.size > 10)
        models.forEach { (license, author) ->
            val words = author.split(Regex("[^\\w-]+")).filter { it.length > 3 }
            val shown = license.replace("CC-", "CC ").replace(Regex("-(?=\\d)"), " ")
            assertTrue(
                "$author, $license",
                list("licenses_model_list").any { line -> line.endsWith("— $shown") && words.any { line.contains(it, ignoreCase = true) } },
            )
        }
    }
}
