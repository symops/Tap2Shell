pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { google(); mavenCentral() }
}
rootProject.name = "Tap2Shell"
include(":app", ":data", ":terminal")
include(":transport:api", ":transport:fido", ":transport:ssh", ":transport:telnet", ":transport:pty", ":transport:local", ":transport:shizuku", ":transport:mosh")
