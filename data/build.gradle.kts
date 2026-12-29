plugins { alias(libs.plugins.android.library); alias(libs.plugins.ksp) }
android {
    namespace = "com.symo.tap2shell.data"
    compileSdk { version = release(libs.versions.compileSdk.get().toInt()) { minorApiLevel = libs.versions.compileSdkMinor.get().toInt() } }
    defaultConfig { minSdk = libs.versions.minSdk.get().toInt() }
}
ksp { arg("room.schemaLocation", "$projectDir/schemas") }
dependencies {
    api(project(":transport:api"))
    implementation(project(":transport:fido"))
    api(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    api(libs.coroutines.android)
}
