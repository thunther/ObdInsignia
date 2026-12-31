import java.text.SimpleDateFormat
import java.util.Date

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// En GitHub Actions el número de compilación es la versión; en el PC vale 1
val buildNumber = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1
// "usuario/repositorio" de GitHub (solo existe en GitHub Actions)
val githubRepo = System.getenv("GITHUB_REPOSITORY") ?: ""
// Versión para Google Play: fecha y hora de compilación (aaMMddHH), siempre creciente
val playVersion = SimpleDateFormat("yyMMddHH").format(Date()).toInt()
// Clave de Aptabase (estadísticas anónimas). Va en gradle.properties: APTABASE_KEY=A-EU-...
// Vacía = estadísticas desactivadas.
val aptabaseKey = (findProperty("APTABASE_KEY") as String?)?.trim() ?: ""

android {
    namespace = "es.nando.obdinsignia"
    compileSdk = 36

    defaultConfig {
        applicationId = "es.nando.obdinsignia"
        minSdk = 24
        targetSdk = 36
        versionCode = buildNumber
        versionName = "1.0.$buildNumber"
        buildConfigField("String", "GITHUB_REPO", "\"$githubRepo\"")
        buildConfigField("String", "APTABASE_KEY", "\"$aptabaseKey\"")
    }

    buildFeatures {
        buildConfig = true
    }

    // Dos versiones de la app:
    //  - github: se actualiza sola desde GitHub Releases (la que compila GitHub Actions)
    //  - play:   para Google Play, sin autoactualizador (Play no lo permite)
    flavorDimensions += "tienda"
    productFlavors {
        create("github") {
            dimension = "tienda"
            buildConfigField("boolean", "SELF_UPDATE", "true")
        }
        create("play") {
            dimension = "tienda"
            versionCode = playVersion
            versionName = "1.1.$playVersion"
            buildConfigField("boolean", "SELF_UPDATE", "false")
        }
    }

    // Firma fija: la misma en el PC y en GitHub, para poder actualizar sin desinstalar
    signingConfigs {
        getByName("debug") {
            storeFile = file("nando.keystore")
            storePassword = "nandoobd2"
            keyAlias = "nando"
            keyPassword = "nandoobd2"
        }
    }

    buildTypes {
        release {
            // R8: reduce y optimiza la versión de Google Play (la de GitHub es debug y no cambia)
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.core:core-splashscreen:1.0.1")
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("androidx.activity:activity-ktx:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.github.aptabase:aptabase-kotlin:0.0.8")
}
