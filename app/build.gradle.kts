plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("app.cash.paparazzi")
}

val buildNumber = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()

val robolectricAndroid by configurations.creating
val robolectricJars by tasks.registering(Copy::class) {
    from(robolectricAndroid)
    into(layout.buildDirectory.dir("robolectric-jars"))
}

android {
    namespace = "panko.app"
    // Android 16 (API 36); raise both about once a year to keep current Android behaviour
    compileSdk = 36

    defaultConfig {
        applicationId = "io.usucap.panko"
        minSdk = 29
        targetSdk = 36
        // public releases (io.usucap.panko) start at 1.0; the id differs from the dev app, so both can sit on one phone
        versionCode = 10_000 + buildNumber
        versionName = "1.0.$buildNumber"
    }

    // One permanent key, so every new build installs over the old one and keeps your data. It never lives in the
    // repository: CI gets it from secrets (PANKO_KEYSTORE_B64 and passwords, written to a file by the workflow), a local
    // build from ~/.gradle/gradle.properties (panko.keystore, panko.storePassword, panko.keyPassword). Without one the
    // release APK is left unsigned.
    // CI passes unset secrets as empty strings: blank counts as absent
    fun setting(prop: String, env: String) = ((findProperty(prop) as String?) ?: System.getenv(env))?.takeIf { it.isNotBlank() }
    val keystorePath = setting("panko.keystore", "PANKO_KEYSTORE")
    val signed = keystorePath != null && file(keystorePath).exists()
    fun secret(prop: String, env: String) = setting(prop, env)
    signingConfigs {
        if (signed) create("panko") {
            storeFile = file(keystorePath!!)
            storePassword = secret("panko.storePassword", "PANKO_STORE_PASSWORD")
            keyAlias = "panko"
            keyPassword = secret("panko.keyPassword", "PANKO_KEY_PASSWORD")
        }
    }

    buildTypes {
        getByName("release") {
            // shrink unused library code (Compose is big) but keep names readable in crash logs
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (signed) signingConfig = signingConfigs.getByName("panko")
        }
        // The release build, but debuggable ("usb"): only for the testing loop, where "GET Panko data (USB).cmd" copies the
        // database off the phone with adb run-as. Same key and app id, so it installs over (and back under) release.
        create("usb") {
            initWith(getByName("release"))
            isDebuggable = true
            matchingFallbacks += "release"
        }
        getByName("debug") {
            if (signed) signingConfig = signingConfigs.getByName("panko")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true }
    // lint runs in CI and its report lands in the ci-output branch; it informs, it does not block a build
    lint { abortOnError = false; checkReleaseBuilds = false; textReport = true }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        // Robolectric runs the database tests on a jar of real Android. Left alone it downloads that jar from Maven
        // Central while the tests run, with no retry and no cache, so a busy Maven Central fails the build. Gradle
        // fetches it instead (see robolectricAndroid below), where it is cached like every other dependency.
        // Offline machines can still point at their own copy with -Probolectric.deps=<dir>.
        unitTests.all { t ->
            val own = project.findProperty("robolectric.deps") as String?
            if (own == null) t.dependsOn(robolectricJars)
            t.systemProperty("robolectric.offline", "true")
            t.systemProperty("robolectric.dependency.dir", own ?: robolectricJars.get().destinationDir.path)
        }
    }
}

dependencies {
    implementation(project(":core"))
    val bom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(bom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.glance:glance-appwidget:1.1.1")
    // write-only export to Android Health Connect (Settings › Your data)
    implementation("androidx.health.connect:connect-client:1.1.0-alpha11")
    debugImplementation("androidx.compose.ui:ui-tooling")
    testImplementation("junit:junit:4.13.2")
    // the database and backups run on Android's real SQLite in JVM tests
    testImplementation("org.robolectric:robolectric:4.12.2")
    // Android 14 as Robolectric 4.12 wants it (the tests say @Config(sdk = [34])); change it together with either
    robolectricAndroid("org.robolectric:android-all-instrumented:14-robolectric-10818077-i6") { isTransitive = false }
    testImplementation("androidx.test:core:1.5.0")
    testImplementation(bom)
    testImplementation("androidx.compose.ui:ui-test-junit4")
}
