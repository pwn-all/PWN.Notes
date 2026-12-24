buildscript {
    dependencies {
        // GHSA-cggx-vw4r-j93f: AGP приносит Bouncy Castle 1.80.2. В APK он не попадает, но сборка его исполняет.
        classpath(platform(libs.bouncycastle.bom))
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
}
