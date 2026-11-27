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
    }
}

rootProject.name = "ASIS"
include(":app", ":core:common", ":core:voice", ":core:voice-cloud", ":core:brain", ":core:data", ":feature:parental", ":feature:face")
