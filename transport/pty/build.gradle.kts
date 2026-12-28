plugins { alias(libs.plugins.android.library) }
android {
    namespace = "com.symo.tap2shell.transport.pty"
    compileSdk { version = release(libs.versions.compileSdk.get().toInt()) { minorApiLevel = libs.versions.compileSdkMinor.get().toInt() } }
    defaultConfig { minSdk = libs.versions.minSdk.get().toInt() }
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt") } }
    ndkVersion = libs.versions.ndk.get()
}
dependencies {
    api(project(":transport:api"))
}
