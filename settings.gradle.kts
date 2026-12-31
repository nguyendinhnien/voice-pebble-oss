pluginManagement {
    repositories {
        google { content { includeGroupByRegex("com\\.android.*"); includeGroupByRegex("androidx.*"); includeGroup("com.google.testing.platform") } }
        mavenCentral()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google {
            content {
                includeGroupByRegex("androidx.*")
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google\\.android.*")
            }
        }
        mavenCentral()
    }
}
rootProject.name = "VoicePebble"
include(":app", ":tinyasr", ":core")
// The part of live translation without Android. The measuring app under bench/ uses the same folder in its own build.
project(":core").projectDir = file("bench/core")
