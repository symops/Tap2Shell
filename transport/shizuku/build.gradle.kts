plugins { alias(libs.plugins.android.library) }
android {
    namespace = "com.symo.tap2shell.transport.shizuku"
    compileSdk { version = release(libs.versions.compileSdk.get().toInt()) { minorApiLevel = libs.versions.compileSdkMinor.get().toInt() } }
    defaultConfig { minSdk = libs.versions.minSdk.get().toInt(); consumerProguardFiles("consumer-rules.pro") }
    buildFeatures { aidl = true }
}
dependencies {
    api(project(":transport:pty"))
    implementation(libs.shizuku.api); implementation(libs.shizuku.provider)
}
