import java.util.Properties

plugins {
    id("com.android.application")
    // NOTE: with AGP 9 the Kotlin compiler is built in. Do NOT apply
    // org.jetbrains.kotlin.android here (it fails with a fatal diagnostic).
}

// Release signing is configured outside version control, so no key or password lives in this
// repository. Values are read from `keystore/keystore.properties` or `local.properties` (both
// gitignored, project root) or from environment variables:
//   koharu.storeFile     / KOHARU_STORE_FILE       keystore path, relative to the project root
//   koharu.storePassword / KOHARU_STORE_PASSWORD
//   koharu.keyAlias      / KOHARU_KEY_ALIAS
//   koharu.keyPassword   / KOHARU_KEY_PASSWORD
// Without them `assembleRelease` still builds a valid release APK, just unsigned. Official
// releases must be signed with the existing Koharu key so Mihon can install them as updates.
val signingProperties = Properties().also { props ->
    listOf("keystore/keystore.properties", "local.properties").forEach { path ->
        rootProject.file(path).takeIf { it.isFile }?.inputStream()?.use(props::load)
    }
}
fun signingSetting(name: String, env: String): String? =
    (signingProperties.getProperty(name) ?: System.getenv(env))?.trim()?.takeIf { it.isNotEmpty() }

val releaseStoreFile = signingSetting("koharu.storeFile", "KOHARU_STORE_FILE")
val releaseStorePassword = signingSetting("koharu.storePassword", "KOHARU_STORE_PASSWORD")
val releaseKeyAlias = signingSetting("koharu.keyAlias", "KOHARU_KEY_ALIAS")
val releaseKeyPassword = signingSetting("koharu.keyPassword", "KOHARU_KEY_PASSWORD")
val hasReleaseSigning = releaseStoreFile != null && releaseStorePassword != null &&
    releaseKeyAlias != null && releaseKeyPassword != null

android {
    namespace = "eu.kanade.tachiyomi.extension.en.koharu"
    compileSdk = 36

    defaultConfig {
        applicationId = "eu.kanade.tachiyomi.extension.en.koharu"
        minSdk = 23
        targetSdk = 36
        versionCode = 5
        // versionName starts with the extension-lib version ("1.6") so that clients which
        // predate the tachiyomix.extensionLib metadata still pick the right API.
        versionName = "1.6.4"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    signingConfigs {
        // Signing key + passwords come from keystore/keystore.properties, local.properties or
        // environment variables (see the top of this file); they are never committed.
        if (hasReleaseSigning) {
            create("release") {
                storeFile = rootProject.file(releaseStoreFile!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }

    packaging {
        resources.excludes += "kotlin-tooling-metadata.json"
    }

    dependenciesInfo {
        includeInApk = false
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

androidComponents {
    onVariants(selector().withBuildType("release")) { variant ->
        variant.outputs.forEach { output ->
            output.outputFileName.set("koharu-en-v1.6.4.apk")
        }
    }
}

dependencies {
    // Everything below is provided by Mihon at runtime (compileOnly: never bundled into the
    // APK). The versions mirror mihonapp/tachiyomix 1.6.0's "App Dependency Requirements".
    compileOnly("com.github.mihonapp:tachiyomix:1.6.0")
    compileOnly("com.squareup.okhttp3:okhttp:5.4.0")
    compileOnly("com.github.mihonapp:injekt:91edab2317")
    compileOnly("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    compileOnly("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    compileOnly("io.reactivex:rxjava:1.3.8")

    // Plain JVM unit tests for the pure Kotlin/org.json logic (no Android device needed).
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("org.jetbrains.kotlin:kotlin-stdlib:2.4.10")
}
