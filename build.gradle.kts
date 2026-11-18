// Top-level build file where you can add configuration options common to all sub-projects/modules.
// LiteRT 2.3 carries Kotlin 2.4 metadata; use a matching compiler with AGP's built-in Kotlin.
buildscript {
    dependencies {
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.0")
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
}