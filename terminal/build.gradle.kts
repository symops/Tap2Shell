plugins { alias(libs.plugins.android.library) }
android {
    namespace = "com.termux.view"
    compileSdk { version = release(libs.versions.compileSdk.get().toInt()) { minorApiLevel = libs.versions.compileSdkMinor.get().toInt() } }
    defaultConfig { minSdk = libs.versions.minSdk.get().toInt() }
    sourceSets["main"].java.directories.add("vendor/termux/java")
    sourceSets["main"].res.directories.add("vendor/termux/res")
    lint { checkReleaseBuilds = false } // third-party code
}
dependencies {
    api(project(":transport:api"))
    implementation(libs.annotation)
}
