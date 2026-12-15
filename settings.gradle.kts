pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
    // Isolated compatibility experiment: use the R8 version required by Kotlin 2.4.
    // R8 publishes its stable prebuilt artifacts in its official Google Cloud Maven repository.
    // This does not change AGP, Kotlin, app version, signing, or production release settings.
    buildscript {
        repositories {
            google()
            mavenCentral()
            maven {
                url = uri("https://storage.googleapis.com/r8-releases/raw")
            }
        }
        dependencies {
            classpath("com.android.tools:r8:9.1.29")
        }
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "PeopleHub"
include(":app")
