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
