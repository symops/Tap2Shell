plugins { alias(libs.plugins.android.library) }
android {
    namespace = "com.symo.tap2shell.transport.mosh"
    compileSdk { version = release(libs.versions.compileSdk.get().toInt()) { minorApiLevel = libs.versions.compileSdkMinor.get().toInt() } }
    defaultConfig { minSdk = libs.versions.minSdk.get().toInt() }
}
dependencies {
    api(project(":transport:pty"))
    api(project(":transport:ssh"))
}
