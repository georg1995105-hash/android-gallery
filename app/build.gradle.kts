import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.io.File

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.parcelize)
}

// versionCode растёт с каждым запуском CI, чтобы тестовые APK ставились поверх.
val ciRunNumber = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1
val gallerySigning = providers.gradleProperty("gallerySigning").orElse("test").get()
require(gallerySigning in setOf("test", "personal")) { "gallerySigning must be test or personal" }
val personalSigning = gallerySigning == "personal"
fun signingEnv(name: String): String = providers.environmentVariable(name).orNull
    ?.takeIf { it.isNotBlank() } ?: error("Personal signing requires $name; no test-key fallback")
val personalKeystore = if (personalSigning) {
    file(signingEnv("GALLERY_KEYSTORE_PATH")).also {
        require(it.isFile) { "Personal signing keystore is missing" }
        require(!it.canonicalPath.startsWith(rootProject.projectDir.canonicalPath + File.separator)) {
            "Keep the personal signing key outside the repository"
        }
    }
} else null

android {
    namespace = "io.personal.gallery"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.personal.gallery"
        minSdk = 30
        targetSdk = 36
        versionCode = if (personalSigning) Math.addExact(1_000_000, ciRunNumber) else ciRunNumber
        versionName = "0.1.$ciRunNumber"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        // ТЕСТОВАЯ подпись (ключ лежит в репозитории, не секретен). Не для постоянной установки:
        // постоянный ключ владелец настроит отдельно, переход потребует переустановки.
        create("test") {
            storeFile = rootProject.file("signing/test-signing.jks")
            storePassword = "gallery-test"
            keyAlias = "gallery-test"
            keyPassword = "gallery-test"
        }
        if (personalSigning) create("personal") {
            storeFile = personalKeystore
            storeType = "JKS"
            storePassword = signingEnv("GALLERY_STORE_PASSWORD")
            keyAlias = signingEnv("GALLERY_KEY_ALIAS")
            keyPassword = signingEnv("GALLERY_KEY_PASSWORD")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName(gallerySigning)
            buildConfigField("boolean", "PERSONAL_SIGNING", personalSigning.toString())
            // Нативный код (ONNX Runtime) — только для 64-битных ARM: оба целевых устройства, меньше APK.
            ndk { abiFilters += "arm64-v8a" }
        }
        debug {
            applicationIdSuffix = ".debug"
            signingConfig = signingConfigs.getByName("test")
            buildConfigField("boolean", "PERSONAL_SIGNING", "false")
            // x86_64 — для эмулятора в CI.
            ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" }
    }

    // Модель умного ластика (assets/models/lama_fp16.onnx, скачивается в CI) хранится без сжатия:
    // её можно отобразить в память прямо из APK.
    androidResources {
        noCompress += "onnx"
    }

    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    implementation(project(":core"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.exifinterface)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.extended)

    implementation(libs.coil.compose)
    implementation(libs.telephoto.zoomable.image.coil3)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.ui)
    implementation(libs.media3.transformer)
    implementation(libs.media3.effect)
    implementation(libs.onnxruntime.android)

    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.rules)
    debugImplementation(libs.compose.ui.test.manifest)
}
