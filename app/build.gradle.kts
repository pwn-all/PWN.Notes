import com.android.build.api.artifact.SingleArtifact
import java.util.Properties

// Ключи подписи лежат вне git: keystore.properties + release.jks
val signing = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}

// Без флага собирается APK для установки напрямую, с `-Pplay` — бандл для магазина.
val forPlay = providers.gradleProperty("play").isPresent

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.pwnall.note"
    compileSdk = 37
    compileSdkMinor = 1

    defaultConfig {
        applicationId = "com.pwnall.note"
        minSdk = 26
        targetSdk = 37
        versionCode = 26
        versionName = "4.0.4"
        testInstrumentationRunner = "com.pwnall.note.VaultTestRunner"

    }


    signingConfigs {
        if (signing.containsKey("storeFile")) {
            create("release") {
                storeFile = rootProject.file(signing.getProperty("storeFile"))
                storePassword = signing.getProperty("storePassword")
                keyAlias = signing.getProperty("keyAlias")
                keyPassword = signing.getProperty("keyPassword")
                enableV3Signing = true
            }
        }
    }


    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    // Нативный код распознавания приезжает под четыре архитектуры сразу: в одном APK это
    // больше сотни мегабайт, из которых телефону нужна четверть. Бандл для Play режет их сам,
    // а APK для прямой установки режем здесь — по файлу на архитектуру.
    splits {
        abi {
            isEnable = !forPlay
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64")
            isUniversalApk = false
        }
    }

    // Мост к ONNX Runtime для проверки текста — полторы сотни строк на C. Сам рантайм не
    // собираем и не везём: он уже приезжает с распознаванием речи.
    externalNativeBuild {
        cmake { path = file("src/main/cpp/CMakeLists.txt") }
    }

    buildFeatures {
        compose = true
        buildConfig = false
        resValues = false
        shaders = false
    }

    // Любое предупреждение — ошибка сборки.
    lint {
        warningsAsErrors = true
        abortOnError = true
        checkDependencies = true
        checkReleaseBuilds = true
        // checkAllWarnings намеренно выключен. Проверено на 2.9 (15): он добавляет 318 замечаний
        // ровно пяти видов, и ни одно из них не дефект. 176 DuplicateStrings (одинаковые значения
        // у разных ключей — обычное дело при двадцати пяти языках), 98 TypographyQuotes (кавычки),
        // 38 SyntheticAccessor (R8 их и так убирает), 4 ComposableLambdaParameterNaming (имя
        // параметра), 2 SelectableText — и эти два ложные: они про widget_item.xml, а строки
        // виджета рисует RemoteViews в чужом процессе, где выделять текст нечем.
        // Погасить их можно было бы только массовым подавлением или переписыванием ради линта;
        // и то и другое здесь запрещено.
        // Версии зависимостей поднимаются осознанно, а не по подсказке линта.
        disable += setOf("GradleDependency", "AndroidGradlePluginVersion", "NewerVersionAvailable")
    }

    // AGP сам собирает locales_config.xml из папок values-* и вешает android:localeConfig,
    // поэтому приложение появляется в системном выборе языка (Android 13+).
    androidResources {
        generateLocaleConfig = true
    }

    packaging {
        // Из четырёх библиотек движка нам нужны две. `libsherpa-onnx-jni.so` тянет только
        // `libonnxruntime.so`; C- и C++-обёртки лежат в AAR для тех, кто зовёт движок из своего
        // нативного кода, — у нас такого нет, а это пять мегабайт в каждом APK.
        jniLibs.excludes += setOf(
            "**/libsherpa-onnx-c-api.so",
            "**/libsherpa-onnx-cxx-api.so",
        )
        resources.excludes += setOf(
            "/META-INF/{AL2.0,LGPL2.1}",
            "/META-INF/*.version",
            "DebugProbesKt.bin",
            "kotlin-tooling-metadata.json",
        )
    }

    // Блок со списком зависимостей нужен только Play — в APK он лишний.
    dependenciesInfo { includeInApk = false }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        // Любое предупреждение компилятора — ошибка. extraWarnings не включаем:
        // он ругается на сгенерированный Room-код, который мы не правим.
        allWarningsAsErrors.set(true)
        // Kotlin 2.5 добавил проверку возвращаемых значений. Оставляем диагностику видимой
        // для существующих best-effort вызовов, остальные предупреждения по-прежнему ошибки.
        freeCompilerArgs.add("-Xwarning-level=RETURN_VALUE_NOT_USED:warning")
        freeCompilerArgs.add("-Xwarning-level=RETURN_VALUE_NOT_USED_COERCION:warning")
    }
}

// Сети у приложения нет, и это единственное обещание, которое проверяется снаружи: по списку
// разрешений. Любая зависимость может молча вписать INTERNET слиянием манифестов — поэтому
// объединённый релизный манифест сверяется при каждой проверке, а не глазами перед выпуском.
abstract class CheckNoNetwork : DefaultTask() {
    @get:InputFile
    abstract val manifest: RegularFileProperty

    @TaskAction
    fun check() {
        val declared = Regex("""<uses-permission[^>]*android:name="([^"]+)"""")
            .findAll(manifest.get().asFile.readText())
            .map { it.groupValues[1] }
            .toSet()
        val network = declared intersect setOf("android.permission.INTERNET", "android.permission.ACCESS_NETWORK_STATE")
        if (network.isNotEmpty()) {
            throw GradleException(
                "В релизном манифесте сетевые разрешения: ${network.joinToString()}. Их принесла " +
                    "зависимость — кто именно, видно в build/outputs/logs/manifest-merger-release-report.txt. " +
                    "Вычеркнуть через tools:node=\"remove\" в AndroidManifest.xml, как ACCESS_NETWORK_STATE, " +
                    "или отказаться от зависимости: приложение обещает работать без сети.",
            )
        }
    }
}

val checkNoNetwork = tasks.register<CheckNoNetwork>("checkNoNetwork") {
    group = "verification"
    description = "Нет ли в объединённом релизном манифесте INTERNET и ACCESS_NETWORK_STATE."
}

androidComponents {
    onVariants(selector().withBuildType("release")) { variant ->
        checkNoNetwork.configure { manifest.set(variant.artifacts.get(SingleArtifact.MERGED_MANIFEST)) }
    }
}

// Lint тестов читает сгенерированные исходники release, пока KSP может пересоздавать их.
tasks.matching { it.name == "lintAnalyzeDebugUnitTest" || it.name == "lintAnalyzeDebugAndroidTest" }.configureEach {
    mustRunAfter("kspReleaseKotlin")
}

// Тесты ядра хранилища уехали в vault/: гоняются вместе с юнит-тестами приложения, которые зовут CI и pre-commit.
tasks.matching { it.name == "testDebugUnitTest" }.configureEach {
    dependsOn(gradle.includedBuild("vault").task(":test"))
}

// Одна команда на всё: сборка обоих вариантов, линт, юнит-тесты, манифест без сети. CI (ключей подписи там нет)
// и pre-commit зовут её части поштучно; checkNoNetwork — оба.
tasks.register("qualityGate") {
    group = "verification"
    description = "Компиляция + линт + юнит-тесты + проверка манифеста."
    dependsOn(
        "compileDebugKotlin",
        "compileReleaseKotlin",
        "lintDebug",
        "lintRelease",
        // Юнит-тесты только отладочные: AGP заводит их для testBuildType, а он один.
        // Релизный вариант проверяется компиляцией выше и линтом lintRelease.
        "testDebugUnitTest",
        checkNoNetwork,
    )
}

// Перед релизом зависимости обязаны быть последних стабильных версий.
tasks.register<Exec>("checkDependencyVersions") {
    group = "verification"
    description = "Сверяет зависимости с Maven Central и Google Maven."
    workingDir = rootProject.projectDir
    commandLine("python3", rootProject.file("scripts/check-versions.py").absolutePath)
}

tasks.register("releaseGate") {
    group = "verification"
    description = "Полная проверка перед выпуском: версии, линт, тесты, подписанная сборка."
    // Без флага собираются раздельные APK, с `-Pplay` — AAB. Вместе они не собираются.
    dependsOn(
        "checkDependencyVersions",
        "qualityGate",
        checkNoNetwork,
        if (forPlay) "bundleRelease" else "assembleRelease",
    )
}

// Отчёты компилятора Compose: что перезапускается и что не пропускается при рекомпозиции.
composeCompiler {
    reportsDestination = layout.buildDirectory.dir("compose_compiler")
    metricsDestination = layout.buildDirectory.dir("compose_compiler")
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.exifinterface)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.biometric)
    implementation(libs.androidx.fragment)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.zxing.core)
    // Распознавание речи на устройстве. Метаданных у релизного AAR нет, поэтому тип артефакта
    // называем сами; модель приложение не везёт — её выбирают в настройках.
    implementation(variantOf(libs.sherpa.onnx) { artifactType("aar") })
    implementation(libs.commons.compress)
    implementation(libs.bcprov)
    constraints {
        // GHSA-xxph-c9ww-hj94 — в Java-десериализации Guava, которой приложение не пользуется; Guava приезжает с
        // media3 (CameraX), и исправленная версия ставится явно, чтобы в APK не было известной уязвимости.
        implementation(libs.guava) { because("GHSA-xxph-c9ww-hj94") }
    }
    implementation(libs.vault)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)

    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)

    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit)

    androidTestImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.espresso.core)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.test.manifest)

    // То же, что в корневом build.gradle.kts: lint собирает свой classpath отдельно.
    "androidLintTool"(platform(libs.bouncycastle.bom))
}
