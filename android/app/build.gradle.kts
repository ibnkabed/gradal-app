import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Gradal for Android: the same app as ios/Gradal (questions from a book with the teacher's own free AI key, the
// answer sheets, grading with the camera, the record sheet). The release key is the author's, never in this repository.
val sign = Properties().apply {
    val f = rootProject.file("../../../../signing/keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

// The two papers' layouts are the repository's shared/*.json, the same files the iPhone app bundles.
val layoutAssets = layout.buildDirectory.dir("generated/layoutAssets").get().asFile
val copyLayout by tasks.registering(Copy::class) {
    from(rootProject.file("../shared/sheet-layouts.json"), rootProject.file("../shared/paper-layout.json"))
    into(layoutAssets)
}

// versionCode grows by itself: the base below plus the number of commits, so new content always gets a new number.
// versionName is raised by hand when features or fixes change.
fun gitText(vararg args: String): String? = runCatching {
    providers.exec {
        workingDir(rootDir)
        commandLine("git", *args)
        isIgnoreExitValue = true
    }.standardOutput.asText.get().trim()
}.getOrNull()
val commitCount = gitText("rev-list", "--count", "HEAD")?.toIntOrNull() ?: 0

// A release APK is built from committed code only: uncommitted changes would share the last build's number.
if (gradle.startParameter.taskNames.any { it.contains("Release") }) {
    require(commitCount > 0) { "The Git history is needed to number a release build." }
    require(gitText("status", "--porcelain", "--untracked-files=no") == "") { "Commit the changes first, then build the release APK." }
}

android {
    namespace = "com.ibnkabed.gradal"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.ibnkabed.gradal"
        minSdk = 26
        targetSdk = 36
        versionCode = 3 + commitCount     // the base is never lowered
        versionName = "3.1.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        create("release") {
            if (sign.getProperty("storeFile") != null) {
                storeFile = rootProject.file("../../../../signing/ibnkabed-release.jks")
                storePassword = sign.getProperty("storePassword")
                keyAlias = sign.getProperty("keyAlias")
                keyPassword = sign.getProperty("keyPassword")
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
    }

    sourceSets["main"].assets.srcDir(layoutAssets)

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

tasks.named("preBuild") { dependsOn(copyLayout) }

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.06.01")
    implementation(composeBom)
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.activity:activity-compose:1.12.4")
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    // Reads a book's text and cuts out its pages (PDFKit on the iPhone)
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    // The camera that reads the answer sheets (AVFoundation on the iPhone)
    val camerax = "1.5.1"
    implementation("androidx.camera:camera-core:$camerax")
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
    implementation("androidx.camera:camera-view:$camerax")

    androidTestImplementation(composeBom)
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
