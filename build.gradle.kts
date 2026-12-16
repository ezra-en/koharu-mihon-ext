buildscript {
    repositories {
        google()
        mavenCentral()
    }
    dependencies {
        // AGP 9 has built-in Kotlin support: the Kotlin compiler version is taken from the
        // Kotlin Gradle plugin on the buildscript classpath. It must be new enough to read
        // tachiyomix 1.6 (compiled with Kotlin 2.4).
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.10")
    }
}

plugins {
    id("com.android.application") version "9.3.1" apply false
}
