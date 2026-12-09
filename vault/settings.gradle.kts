// SPDX-License-Identifier: Apache-2.0
// Ядро хранилища собирается отдельно, одним JDK: без Android SDK и без Google Maven.
pluginManagement {
    repositories {
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositories {
        mavenCentral()
    }
}

rootProject.name = "vault"
