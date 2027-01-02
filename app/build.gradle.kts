plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}
// One complete universal APK. Retired engineering SDK/split flags must not silently
// revive the retired internet-call engine or the prior split distribution.
val retiredBuildFlags = listOf("darklineSplitApks", "darklineSdkRepo", "darklineRequireSourceSdk", "darklineSdkAarSha256")
check(retiredBuildFlags.none { providers.gradleProperty(it).isPresent }) {
    "Retired SIP SDK / ABI split release configuration. Build the universal app normally."
}
android {
    namespace = "com.darkline.phone"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        applicationId = "com.darkline.phone"
        minSdk = 29
        targetSdk = 37
        versionCode = 16
        versionName = "1.2.11"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    // Release source revision is bound in the signed external provenance and source archive.
    // AGP's optional Git-dependent metadata differs in a checkout vs an archive-only build.
    buildTypes { getByName("release") { vcsInfo.include = false } }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    androidResources { ignoreAssetsPattern = "!.svn:!.git:!.ds_store:!*.scc:.*:<dir>_*:!CVS:!thumbs.db:!picasa.ini:!*~:*.mkv:*.mp3:*.wav:*.ogg" }
    packaging {
        resources.excludes += setOf("META-INF/DEPENDENCIES", "META-INF/INDEX.LIST", "META-INF/*.SF", "META-INF/*.RSA", "META-INF/*.DSA")
    }
    lint { abortOnError = true; checkReleaseBuilds = true }
}
// Prevent an Internet-call engine from being reintroduced as a transitive SDK.
configurations.configureEach {
    resolutionStrategy.eachDependency {
        check(requested.group !in setOf("org.linphone", "com.darkline.thirdparty")) {
            "Retired SIP engine dependency is not permitted."
        }
    }
}
dependencies {
    // Maintain the already source-reviewed AndroidX annotation metadata/JVM pair
    // after the retired SIP dependency no longer supplies this transitive constraint.
    constraints {
        implementation("androidx.annotation:annotation:1.11.0")
        implementation("androidx.annotation:annotation-jvm:1.11.0")
    }
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.core:core-ktx:1.20.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.11.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("com.googlecode.libphonenumber:libphonenumber:9.0.46")
    // Local QR generation for the opt-in business card; no native code or network.
    implementation("com.google.zxing:core:3.5.3")
    debugImplementation("androidx.compose.ui:ui-tooling")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20261213")
    // In-process Compose semantics for FLAG_SECURE diagnostics screen; test-only.
    androidTestImplementation(platform("androidx.compose:compose-bom:2026.12.00"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test:core:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
}
