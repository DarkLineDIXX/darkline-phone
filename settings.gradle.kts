pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google(); mavenCentral()
        // Maven Central's official alternate endpoint is used for test-only groups;
        // keep production dependency resolution unchanged.
        exclusiveContent {
            forRepository { maven { url = uri("https://repo1.maven.org/maven2/") } }
            filter { includeGroup("junit"); includeGroup("org.hamcrest"); includeGroup("org.json") }
        }
        exclusiveContent {
            forRepository { maven { url = uri("https://download.linphone.org/maven_repository/") } }
            filter { includeGroup("org.linphone") }
        }
    }
}
rootProject.name = "DarkLinePhone"
include(":app")
