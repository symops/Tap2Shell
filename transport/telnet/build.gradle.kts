plugins { alias(libs.plugins.kotlin.jvm) }
dependencies {
    api(project(":transport:api"))
    testImplementation(libs.junit)
}
