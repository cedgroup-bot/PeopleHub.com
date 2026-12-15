plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.google.gms.google-services")
}

android {
    namespace = "com.peoplehub.app"
    compileSdk = 35

    defaultConfig {
        // Keep Android 6.0 (API 23) as the minimum supported platform.
        minSdk = 23
        targetSdk = 35
        // Increment versionCode for every installable production update.
        versionCode = 47
        versionName = "1.0.46"
        buildConfigField("String", "SUPABASE_URL", "\"https://wzhfgroslejvwlyqhkxj.supabase.co\"")
        buildConfigField("String", "SUPABASE_PUBLISHABLE_KEY", "\"sb_publishable_KRCvDwVXr1p6qD1ASuUzDg_CCvBAVdH\"")
    }

    // Work around an upstream AndroidX Lifecycle Lint detector crash with
    // Kotlin 2.4.0 analysis APIs. Keep all other Android Lint checks enabled.
    lint {
        disable += "NullSafeMutableLiveData"
    }

    signingConfigs {
        create("release") {
            storeFile = System.getenv("RELEASE_STORE_FILE")?.takeIf { it.isNotBlank() }?.let { file(it) }
            storePassword = System.getenv("RELEASE_STORE_PASSWORD")
            keyAlias = System.getenv("RELEASE_KEY_ALIAS")
            keyPassword = System.getenv("RELEASE_KEY_PASSWORD")
            storeType = System.getenv("RELEASE_STORE_TYPE")?.takeIf { it.isNotBlank() }
        }
    }

    buildTypes {
        getByName("release") {
            signingConfig = signingConfigs.getByName("release")
        }
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(platform("com.google.firebase:firebase-bom:34.7.0"))
    // Pin the API-23-compatible Firebase Auth release rather than inheriting Auth 25.x.
    implementation("com.google.firebase:firebase-auth:24.0.1")

    implementation(platform("io.github.jan-tennert.supabase:bom:3.5.0"))
    implementation("io.github.jan-tennert.supabase:postgrest-kt")
    implementation("io.github.jan-tennert.supabase:realtime-kt")
    implementation("io.ktor:ktor-client-android:3.4.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.10.2")
    testImplementation("junit:junit:4.13.2")
    // Use a real JVM JSON implementation in local unit tests; Android's
    // mockable android.jar stubs throw "method not mocked" for org.json.
    testImplementation("org.json:json:20240303")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")

    // Keep androidx.browser compatible with compileSdk 35 and AGP 8.7.3.
    constraints {
        implementation("androidx.browser:browser:1.8.0") {
            version {
                strictly("1.8.0")
            }
        }
    }
}
