pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // tachiyomix (Mihon's extension API stubs) and injekt are published on JitPack.
        maven(url = "https://jitpack.io")
    }
}

rootProject.name = "koharu-mihon-extension"

include(":app")
