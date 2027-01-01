import java.util.Properties

plugins { alias(libs.plugins.android.application); alias(libs.plugins.kotlin.compose) }

// Signing key: keystore.properties (storeFile, storePassword, keyAlias, keyPassword), never committed.
val signing = Properties().apply { rootProject.file("keystore.properties").takeIf { it.exists() }?.inputStream()?.use(::load) }

val abis = listOf("arm64-v8a", "armeabi-v7a", "x86_64")
/** One APK for all architectures by default, a separate one for each with -PperAbi. */
val perAbi = providers.gradleProperty("perAbi").isPresent

android {
    sourceSets["androidTest"].assets.directories.add("../data/schemas") // for the migration test
    namespace = "com.symo.tap2shell"
    compileSdk { version = release(libs.versions.compileSdk.get().toInt()) { minorApiLevel = libs.versions.compileSdkMinor.get().toInt() } }
    defaultConfig {
        applicationId = "com.symo.tap2shell"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        versionCode = 12
        versionName = "1.4.2"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        if (!perAbi) ndk { abiFilters += abis }
    }
    if (perAbi) splits { abi { isEnable = true; reset(); include(*abis.toTypedArray()) } }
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
        jniLibs.useLegacyPackaging = true // mosh-client runs as a separate program and must exist on disk
        resources.excludes += listOf("META-INF/versions/**", "META-INF/*.md", "META-INF/LICENSE*", "META-INF/NOTICE*")
    }
}
dependencies {
    implementation(project(":data")); implementation(project(":terminal"))
    // The protocol registry is App.kt; to drop a protocol, remove its line here and there.
    implementation(project(":transport:ssh")); implementation(project(":transport:telnet"))
    implementation(project(":transport:local")); implementation(project(":transport:shizuku")); implementation(project(":transport:mosh"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui); implementation(libs.compose.material3); implementation(libs.compose.icons)
    implementation(libs.activity.compose); implementation(libs.navigation.compose); implementation(libs.lifecycle.compose)
    implementation(libs.core.ktx); implementation(libs.fragment.ktx); implementation(libs.biometric); implementation(libs.glance.appwidget)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit); androidTestImplementation(libs.androidx.runner); androidTestImplementation(libs.uiautomator)
}
