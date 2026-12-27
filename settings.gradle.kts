pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google(); mavenCentral()
        exclusiveContent {
            forRepository { maven { url = uri("https://download.linphone.org/maven_repository/") } }
            filter { includeGroup("org.linphone") }
        }
    }
}
rootProject.name = "DarkLinePhone"
include(":app")
