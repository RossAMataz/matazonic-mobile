import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

fun props(name: String) = Properties().apply {
    val f = rootProject.file(name)
    if (f.exists()) f.inputStream().use { load(it) }
}

// Kept out of git: the signing key, and the addresses built into the private "friends" version.
val keystoreProps = props("keystore.properties")
val privateProps = props("private.properties")
fun quoted(v: String?) = "\"" + (v ?: "") + "\""

android {
    namespace = "com.matazonic.mobile"
    compileSdk = 35
    buildToolsVersion = "35.0.0"
    defaultConfig {
        applicationId = "com.matazonic.mobile"
        minSdk = 26
        targetSdk = 35
        versionCode = 36
        versionName = "0.19.0"
    }
    flavorDimensions += "edition"
    productFlavors {
        // The public version: you type your own server address, and it updates itself from GitHub.
        create("github") {
            dimension = "edition"
            buildConfigField("String", "MUSIC_URL", quoted(""))
            buildConfigField("String", "BOOKS_URL", quoted(""))
            buildConfigField("String", "WELCOME", quoted("Connect to your own server"))
            buildConfigField("boolean", "UPDATES", "true")
        }
        // A private version with server addresses built in. Only exists when private.properties does.
        if (privateProps.isNotEmpty()) create("friends") {
            dimension = "edition"
            applicationIdSuffix = ".friends"
            buildConfigField("String", "MUSIC_URL", quoted(privateProps.getProperty("musicUrl")))
            buildConfigField("String", "BOOKS_URL", quoted(privateProps.getProperty("booksUrl")))
            buildConfigField("String", "WELCOME", quoted(privateProps.getProperty("welcome")))
            buildConfigField("boolean", "UPDATES", "false")
        }
    }
    // A personal version: the public one with your own mix covers in it. Only exists when the my-covers folder does.
    if (rootProject.file("my-covers").exists()) {
        productFlavors.create("mine") {
            dimension = "edition"
            buildConfigField("String", "MUSIC_URL", quoted(""))
            buildConfigField("String", "BOOKS_URL", quoted(""))
            buildConfigField("String", "WELCOME", quoted("Connect to your own server"))
            buildConfigField("boolean", "UPDATES", "true")
        }
        sourceSets.getByName("mine") { assets.srcDir(rootProject.file("my-covers/assets")); manifest.srcFile("src/github/AndroidManifest.xml") }
    }
    signingConfigs {
        create("release") {
            if (keystoreProps.isNotEmpty()) {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (keystoreProps.isNotEmpty()) signingConfig = signingConfigs.getByName("release")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    testOptions { unitTests.isReturnDefaultValues = true; unitTests.isIncludeAndroidResources = true
        unitTests.all { it.systemProperty("roborazzi.test.record", "true"); it.maxHeapSize = "2g"; it.setForkEvery(1L); it.jvmArgs("--add-opens=java.base/java.net=ALL-UNNAMED"); it.testLogging { exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL } } }
    buildFeatures { compose = true; buildConfig = true }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-session:1.5.1")
    implementation("androidx.media3:media3-datasource-okhttp:1.5.1")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("androidx.palette:palette-ktx:1.0.0")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.google.guava:guava:33.3.1-android")
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("com.squareup.okhttp3:okhttp-tls:4.12.0")
    testImplementation(platform("androidx.compose:compose-bom:2024.12.01"))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("io.github.takahirom.roborazzi:roborazzi:1.36.0")
    testImplementation("io.github.takahirom.roborazzi:roborazzi-compose:1.36.0")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
