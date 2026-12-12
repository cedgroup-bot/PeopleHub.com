plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.google.gms.google-services")
    dependencies {
        implementation(platform("com.google.firebase:firebase-bom:35.3.0"))
        implementation("com.google.firebase:firebase-auth")
    }
}

android {
    namespace = "com.peoplehub.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.peoplehub.app"
        minSdk = 23
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"
        buildConfigField("String", "SUPABASE_URL", "\"https://wzhfgroslejvwlyqhkxj.supabase.co\"")
        buildConfigField("String", "SUPABASE_PUBLISHABLE_KEY", "\"sb_publishable_KRCvDwVXr1p6qD1ASuUzDg_CCvBAVdH\"")
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}
