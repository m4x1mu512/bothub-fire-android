import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.kapt)
}

/**
 * Значения конфигурации берутся из трёх источников (по убыванию приоритета):
 *  1) переменные окружения  — их задаёт CI (GitHub Actions secrets);
 *  2) local.properties       — локальная разработка, файл не попадает в git;
 *  3) gradle.properties / значения по умолчанию.
 *
 * Так проект собирается «из коробки» без Firebase-конфига: все ключи пустые,
 * а приложение аккуратно отключает модули, которым нужны учётные данные.
 */
val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

fun conf(key: String, env: String = key): String =
    (System.getenv(env) ?: localProps.getProperty(key) ?: "").trim()

fun confBool(key: String): Boolean = conf(key).toBoolean()

android {
    namespace = "ru.bothub.fire"
    compileSdk = 35

    defaultConfig {
        applicationId = "ru.bothub.fire"
        minSdk = 24
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"

        // Базовый адрес сайта; можно переопределить для стенда/зеркала.
        buildConfigField("String", "SITE_URL", "\"${conf("SITE_URL", "SITE_URL").ifBlank { "https://fire.bothub.ru" }}\"")
        buildConfigField("String", "MCP_URL", "\"${conf("MCP_URL", "MCP_URL").ifBlank { "https://fire.bothub.chat/mcp" }}\"")

        buildConfigField("String", "FIREBASE_APP_ID", "\"${conf("FIREBASE_APP_ID")}\"")
        buildConfigField("String", "FIREBASE_API_KEY", "\"${conf("FIREBASE_API_KEY")}\"")
        buildConfigField("String", "FIREBASE_PROJECT_ID", "\"${conf("FIREBASE_PROJECT_ID")}\"")
        buildConfigField("String", "FIREBASE_SENDER_ID", "\"${conf("FIREBASE_SENDER_ID")}\"")
        buildConfigField("String", "FIREBASE_DATABASE_URL", "\"${conf("FIREBASE_DATABASE_URL")}\"")
        buildConfigField("String", "GOOGLE_CLIENT_ID", "\"${conf("GOOGLE_CLIENT_ID")}\"")

        buildConfigField("boolean", "FIREBASE_CONFIGURED", "${conf("FIREBASE_APP_ID").isNotBlank()}")
    }

    signingConfigs {
        create("release") {
            val store = conf("KEYSTORE_FILE", "KEYSTORE_FILE")
            if (store.isNotBlank()) {
                storeFile = file(store)
                storePassword = conf("KEYSTORE_PASSWORD")
                keyAlias = conf("KEY_ALIAS")
                keyPassword = conf("KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
            isMinifyEnabled = false
            buildConfigField("boolean", "DEBUG_WIDGET", "true")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            buildConfigField("boolean", "DEBUG_WIDGET", "false")
            signingConfig = if (conf("KEYSTORE_FILE", "KEYSTORE_FILE").isNotBlank()) {
                signingConfigs.getByName("release")
            } else {
                // Без ключа release собирается как debug-подписанный, чтобы пайплайн
                // не падал до того, как владелец добавит секреты.
                signingConfigs.getByName("debug")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = false
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
            )
        }
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

kapt {
    correctErrorTypes = true
    arguments {
        arg("room.schemaLocation", "$projectDir/schemas")
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.google.material)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.swiperefreshlayout)
    implementation(libs.androidx.webkit)
    implementation(libs.androidx.work.runtime)
    implementation(libs.androidx.lifecycle.runtime)
    implementation(libs.androidx.lifecycle.viewmodel)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.androidx.activity.ktx)
    implementation(libs.androidx.fragment.ktx)
    implementation(libs.androidx.recyclerview)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    kapt(libs.androidx.room.compiler)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.coroutines.play.services)
    implementation(libs.okhttp)

    // Google-вход
    implementation(libs.play.services.auth)
    implementation(libs.androidx.credentials)
    implementation(libs.androidx.credentials.play.services)
    implementation(libs.googleid)

    // Firebase: пуш, авторизация, синхронизация между устройствами
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.messaging)
    implementation(libs.firebase.auth)
    implementation(libs.firebase.database)
}
