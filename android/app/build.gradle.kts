import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Chave de assinatura: fica fora do Git (veja o README).
val chave = Properties().apply {
    rootProject.file("chave.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}

android {
    namespace = "br.baixatudo"
    compileSdk = 35
    defaultConfig {
        applicationId = "br.baixatudo"
        minSdk = 29
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    signingConfigs {
        if (chave.isNotEmpty()) create("propria") {
            storeFile = rootProject.file(chave.getProperty("arquivo"))
            storePassword = chave.getProperty("senha")
            keyAlias = chave.getProperty("apelido")
            keyPassword = chave.getProperty("senha")
        }
    }
    buildTypes {
        release { signingConfig = signingConfigs.findByName("propria") ?: signingConfigs.getByName("debug") }
    }
    splits.abi {
        isEnable = true
        reset()
        include("arm64-v8a", "armeabi-v7a", "x86_64")
        isUniversalApk = false
    }
    // O Python e o ffmpeg são executáveis: precisam ser extraídos na instalação.
    packaging.jniLibs.useLegacyPackaging = true
    packaging.jniLibs.keepDebugSymbols += "**/*.zip.so"
    androidResources.noCompress += "zip"
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions.jvmTarget = "17"
    testBuildType = "release"
    lint.checkReleaseBuilds = false
}

dependencies {
    implementation("io.github.junkfood02.youtubedl-android:library:0.18.1")
    implementation("io.github.junkfood02.youtubedl-android:ffmpeg:0.18.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("junit:junit:4.13.2")
}
