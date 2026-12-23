plugins {
    id("com.android.application") version "8.9.2"
    id("org.jetbrains.kotlin.android") version "2.1.21"
}

val rcPackage = providers.gradleProperty("arsonplayRc").orNull == "true"
val remoteField = providers.gradleProperty("arsonRemoteField").orNull == "true"
val browserSinkQualification = providers.gradleProperty("browserSinkQualification").orNull == "true"

android {
    namespace = "com.arsonplay.mixer"
    compileSdk = if (browserSinkQualification) 36 else 35
    ndkVersion = "27.2.12479018"

    defaultConfig {
        applicationId = if (remoteField) "com.arsonplay.mixer.remote.field" else if (rcPackage) "com.arsonplay.mixer.rc" else "com.arsonplay.mixer"
        manifestPlaceholders["appLabel"] = if (remoteField) "ArSonPlay Remote FIELD" else if (rcPackage) "ArSonPlay RC" else "ArSonPlay"
        manifestPlaceholders["mainLauncherEnabled"] = (!remoteField).toString()
        manifestPlaceholders["remoteFieldLauncher"] = remoteField.toString()
        minSdk = 28
        targetSdk = 35
        versionCode = 45
        versionName = if (remoteField) "0.24-remote-field" else "0.24-rc.22"
        if (browserSinkQualification) testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
    }
    sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("approvedArtwork"))
    if (browserSinkQualification) {
        sourceSets["androidTest"].java.srcDir(rootProject.file("qualification/android"))
        sourceSets["androidTest"].assets.srcDir(rootProject.file("qualification/generated"))
    }
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

val stageApprovedArtwork by tasks.registering(Sync::class) {
    from(rootProject.file("prototype/assets")) {
        include("hardware-stereo/standard-*.png", "hardware-stereo/mute-*.png", "hardware-stereo/solo-*.png",
            "hardware-stereo/fader-pocket-original.png", "hardware-v3/graphite-brushed.png", "hardware-v3/arsonmix-reverb-sis-rotor.png",
            "hardware-v3/arsonplay-wordmark.png", "fader-colors/*.png", "dsp-thumbs/*.png")
    }
    from(rootProject.file("native/dsp/sonku")) {
        include("LICENSE", "THIRD_PARTY_8D_SONKU_HRTF.md")
        into("licenses/sonku")
    }
    from("src/main/artwork")
    into(layout.buildDirectory.dir("approvedArtwork"))
}
tasks.named("preBuild") { dependsOn(stageApprovedArtwork) }

dependencies {
    implementation("androidx.webkit:webkit:1.11.0")
    // Controller-only QR, camera opened explicitly and core decoder pinned.
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    implementation("com.google.zxing:core:3.5.4")
    testImplementation("junit:junit:4.13.2")
    // Platform org.json is a mock in JVM tests; actual parser exercised by the TLS fixture.
    testImplementation("org.json:json:20260719")
    if (browserSinkQualification) {
        androidTestImplementation("androidx.media3:media3-exoplayer:1.9.3")
        androidTestImplementation("androidx.test:runner:1.6.2")
        androidTestImplementation("androidx.test.ext:junit:1.2.1")
    }
}
