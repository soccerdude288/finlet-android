pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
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

rootProject.name = "finlet-android"
include(":core")
include(":app")
include(":baselineprofile")
include(":store3d")
// The renderer's test bench. Off by default: -PwithStoreLab
if (providers.gradleProperty("withStoreLab").isPresent) {
    include(":storelab")
    project(":storelab").projectDir = file("store3d/lab")
}
