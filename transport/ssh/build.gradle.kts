plugins { alias(libs.plugins.kotlin.jvm) }
dependencies {
    api(project(":transport:api"))
    implementation(libs.jsch)
    implementation(libs.bouncycastle)
    testImplementation(libs.junit)
}
