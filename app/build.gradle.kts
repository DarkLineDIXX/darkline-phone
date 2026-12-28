plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}
// Universal APKs remain available only for internal verification.
// Publishing must use -PdarklineSplitApks=true, which yields four standalone APKs.
val darklineSplitApks = providers.gradleProperty("darklineSplitApks").orNull == "true"
android {
    namespace = "com.darkline.phone"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        applicationId = "com.darkline.phone"
        minSdk = 29
        targetSdk = 37
        versionCode = 2
        versionName = "1.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    splits {
        abi {
            isEnable = darklineSplitApks
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86", "x86_64")
            isUniversalApk = false
        }
    }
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
val darklineUseSourceSdk = providers.gradleProperty("darklineSdkRepo").orNull?.isNotBlank() == true
if (darklineUseSourceSdk) {
    configurations.configureEach {
        resolutionStrategy.eachDependency {
            check(requested.group != "org.linphone") { "Vendor SDK dependency forbidden in source-built SDK mode." }
        }
    }
}
dependencies {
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
    if (darklineUseSourceSdk) {
        implementation("com.darkline.thirdparty:linphone-sdk-android:5.5.52-dlp.1")
    } else {
        implementation("org.linphone:linphone-sdk-android:5.5.52")
    }
    debugImplementation("androidx.compose.ui:ui-tooling")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20261213")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test:core:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
}
