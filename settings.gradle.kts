pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
// Engineering source SDK can be supplied explicitly; no vendor fallback in this mode.
val darklineSdkRepo = providers.gradleProperty("darklineSdkRepo").orNull?.takeIf { it.isNotBlank() }
val darklineRequireSourceSdk = providers.gradleProperty("darklineRequireSourceSdk").orNull == "true"
check(!darklineRequireSourceSdk || darklineSdkRepo != null) { "A locally source-built SDK is mandatory." }
if (darklineSdkRepo != null) {
    val repo = file(darklineSdkRepo).canonicalFile
    check(repo.isDirectory) { "Missing local source SDK repository." }
    val coordinate = "com/darkline/thirdparty/linphone-sdk-android/5.5.52-dlp.1/linphone-sdk-android-5.5.52-dlp.1"
    val aar = repo.resolve(coordinate + ".aar")
    check(aar.isFile && repo.resolve(coordinate + ".pom").isFile && repo.resolve("sdk-build-provenance.json").isFile) {
        "Local source-built AAR/POM/provenance is incomplete."
    }
    val expected = providers.gradleProperty("darklineSdkAarSha256").orNull
    check(expected != null && Regex("[0-9a-f]{64}").matches(expected)) { "Provide exact audited AAR SHA-256 using -PdarklineSdkAarSha256." }
    val md = java.security.MessageDigest.getInstance("SHA-256")
    aar.inputStream().use { input ->
        val buffer = ByteArray(1024 * 1024)
        while (true) { val n = input.read(buffer); if (n < 0) break; md.update(buffer, 0, n) }
    }
    val actual = md.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    check(actual == expected) { "Local source-built AAR SHA-256 mismatch." }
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
        if (darklineSdkRepo != null) {
            exclusiveContent {
                forRepository {
                    maven {
                        url = uri(file(darklineSdkRepo))
                        metadataSources { mavenPom() }
                    }
                }
                filter { includeGroup("com.darkline.thirdparty") }
            }
        } else {
            exclusiveContent {
                forRepository { maven { url = uri("https://download.linphone.org/maven_repository/") } }
                filter { includeGroup("org.linphone") }
            }
        }
    }
}
rootProject.name = "DarkLinePhone"
include(":app")
