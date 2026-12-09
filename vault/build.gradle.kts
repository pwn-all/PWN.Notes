// SPDX-License-Identifier: Apache-2.0
plugins {
    alias(libs.plugins.kotlin.jvm)
}

// Под этими координатами приложение подключает модуль: includeBuild("vault") подставляет его вместо артефакта.
group = "com.pwnall"

// Байт-код Java 17, как у приложения: его же исполняет Android.
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        // Любое предупреждение компилятора — ошибка, как в приложении.
        allWarningsAsErrors.set(true)
    }
}

dependencies {
    implementation(libs.bcprov)
    testImplementation(libs.junit)
}
