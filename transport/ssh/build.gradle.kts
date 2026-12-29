plugins { alias(libs.plugins.kotlin.jvm) }
dependencies {
    api(project(":transport:api"))
    api(project(":transport:fido"))
    implementation(libs.jsch)
    implementation(libs.bouncycastle)
    testImplementation(libs.junit)
}
