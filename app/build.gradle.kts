import java.util.Properties

plugins { alias(libs.plugins.android.application); alias(libs.plugins.kotlin.compose) }

// Ключ подписи: keystore.properties (storeFile, storePassword, keyAlias, keyPassword), в репозиторий не попадает.
val signing = Properties().apply { rootProject.file("keystore.properties").takeIf { it.exists() }?.inputStream()?.use(::load) }

android {
    namespace = "com.symo.tap2shell"
    compileSdk { version = release(libs.versions.compileSdk.get().toInt()) { minorApiLevel = libs.versions.compileSdkMinor.get().toInt() } }
    defaultConfig {
        applicationId = "com.symo.tap2shell"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        versionCode = 4
        versionName = "1.2.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
    }
    androidResources { generateLocaleConfig = true }
    signingConfigs {
        if (signing.isNotEmpty()) create("release") {
            storeFile = rootProject.file(signing.getProperty("storeFile")); storePassword = signing.getProperty("storePassword")
            keyAlias = signing.getProperty("keyAlias"); keyPassword = signing.getProperty("keyPassword")
        }
    }
    buildTypes {
        debug { applicationIdSuffix = ".debug" }
        release {
            isMinifyEnabled = true; isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
    }
    buildFeatures { compose = true; buildConfig = true }
    packaging {
        jniLibs.useLegacyPackaging = true // mosh-client запускается как отдельная программа и должен лежать на диске
        resources.excludes += listOf("META-INF/versions/**", "META-INF/*.md", "META-INF/LICENSE*", "META-INF/NOTICE*")
    }
}
dependencies {
    implementation(project(":data")); implementation(project(":terminal"))
    // Реестр протоколов — App.kt; отключить протокол = убрать строку здесь и там.
    implementation(project(":transport:ssh")); implementation(project(":transport:telnet"))
    implementation(project(":transport:local")); implementation(project(":transport:mosh"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui); implementation(libs.compose.material3); implementation(libs.compose.icons)
    implementation(libs.activity.compose); implementation(libs.navigation.compose); implementation(libs.lifecycle.compose)
    implementation(libs.core.ktx); implementation(libs.fragment.ktx); implementation(libs.biometric); implementation(libs.glance.appwidget)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit); androidTestImplementation(libs.androidx.runner); androidTestImplementation(libs.uiautomator)
}
