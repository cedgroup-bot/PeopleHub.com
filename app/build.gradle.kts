plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.google.gms.google-services")
}

android {
    namespace = "com.peoplehub.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.peoplehub.app"
        // Firebase Authentication 25.0.0 requires Android API 24 or newer.
        minSdk = 24
        targetSdk = 35
        versionCode = 12
        versionName = "1.0.11"
        buildConfigField("String", "SUPABASE_URL", "\"https://wzhfgroslejvwlyqhkxj.supabase.co\"")
        buildConfigField("String", "SUPABASE_PUBLISHABLE_KEY", "\"sb_publishable_KRCvDwVXr1p6qD1ASuUzDg_CCvBAVdH\"")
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
    implementation(platform("com.google.firebase:firebase-bom:35.3.0"))
    implementation("com.google.firebase:firebase-auth")
}
