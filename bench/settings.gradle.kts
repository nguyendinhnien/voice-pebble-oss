// A separate build on purpose: the measuring app needs nothing of app/ and tinyasr/. Both builds use :core.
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
rootProject.name = "VoicePebbleBench"
include(":core")
// A development machine only tests :core. The app is packaged on the hosted runner.
if (!providers.gradleProperty("hostOnly").isPresent) include(":app")
