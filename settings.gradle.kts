pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        // sherpa-onnx на Maven Central не публикуется: готовый AAR лежит в релизах GitHub.
        // Своего скрипта скачивания не заводим — Gradle умеет это сам и сам же кэширует.
        // Группа закреплена только за GitHub: иначе чужой com.k2fsa.sherpa.onnx, выложенный
        // в Central, нашёлся бы раньше и тихо уехал в APK рядом с расшифрованными заметками.
        exclusiveContent {
            forRepository {
                ivy("https://github.com/k2-fsa/sherpa-onnx/releases/download") {
                    patternLayout { artifact("v[revision]/[artifact]-[revision].[ext]") }
                    metadataSources { artifact() }
                }
            }
            filter { includeGroup("com.k2fsa.sherpa.onnx") }
        }
    }
}

rootProject.name = "Notes"
include(":app")
// Ядро хранилища — отдельная сборка на чистом JVM (vault/README.md): приложение берёт её как com.pwnall:vault.
includeBuild("vault")
