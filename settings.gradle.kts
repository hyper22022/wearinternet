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
    // Projekte dürfen keine eigenen Repositories deklarieren (Lieferketten-Härtung).
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        // GeckoView (und alles unter org.mozilla) kommt ausschließlich aus Mozillas eigenem Maven-Repo.
        exclusiveContent {
            forRepository {
                maven {
                    name = "Mozilla"
                    url = uri("https://maven.mozilla.org/maven2/")
                }
            }
            filter {
                includeGroupByRegex("org\\.mozilla(\\..*)?")
            }
        }
        google()
        mavenCentral()
    }
}

rootProject.name = "WearInternet"
include(":app")
