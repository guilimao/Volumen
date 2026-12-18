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
        maven("https://chaquo.com/maven")
    }
}

rootProject.name = "Volumen"
include(":app")
include(":core:model")
include(":core:network")
include(":core:data")
include(":core:ytdlp")
include(":core:downloader")
include(":core:native")
include(":core:converter")
include(":core:converter")
