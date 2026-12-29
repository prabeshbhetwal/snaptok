plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}
// Local CLI builds can keep generated binaries outside synchronised project folders.
providers.environmentVariable("SNAPTOK_BUILD_DIR").orNull?.let { layout.buildDirectory.set(file(it)) }
val nativeRuntimeDirectory = providers.environmentVariable("SNAPTOK_NATIVE_DIR").orNull?.let(::file)
    ?: rootProject.file("work/native-runtime")
val runtimeAbis = listOf("arm64-v8a", "armeabi-v7a", "x86_64")
android {
    namespace = "app.snaptok"
    compileSdk = 35
    defaultConfig {
        applicationId = "app.snaptok"
        minSdk = 29
        targetSdk = 35
        versionCode = 25
        versionName = "2.1.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk { abiFilters += runtimeAbis }
    }
    splits {
        abi {
            isEnable = true
            reset()
            include(*runtimeAbis.toTypedArray())
            isUniversalApk = true
        }
    }
    buildFeatures { compose = true; buildConfig = true }
    signingConfigs {
        val previewStore = providers.environmentVariable("SNAPTOK_PREVIEW_STORE_FILE").orNull
        if (!previewStore.isNullOrBlank()) {
            create("previewSigning") {
                storeFile = file(previewStore)
                storePassword = providers.environmentVariable("SNAPTOK_PREVIEW_STORE_PASSWORD").orNull
                keyAlias = providers.environmentVariable("SNAPTOK_PREVIEW_KEY_ALIAS").orNull
                keyPassword = providers.environmentVariable("SNAPTOK_PREVIEW_KEY_PASSWORD").orNull
            }
        }
    }
    buildTypes {
        getByName("debug") { }
        // Uses SNAPTOK_PREVIEW_STORE_* when provided for reproducible dedicated Preview signing,
        // falling back to the local debug keystore only when unset to preserve existing in-place upgrades.
        create("preview") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.findByName("previewSigning") ?: signingConfigs.getByName("debug")
            isDebuggable = false
            matchingFallbacks += listOf("release")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    packaging { jniLibs.useLegacyPackaging = true }
    sourceSets["main"].assets.srcDir(nativeRuntimeDirectory.resolve("assets"))
    sourceSets["main"].jniLibs.srcDir(nativeRuntimeDirectory.resolve("jniLibs"))
    sourceSets["androidTest"].assets.srcDir("$projectDir/schemas")
    for (tests in listOf("test", "androidTest")) sourceSets[tests].java.srcDir("src/sharedTest/java")
    testOptions { unitTests.isIncludeAndroidResources = true }
    lint { abortOnError = true }
}
val verifyPackagedRuntime = tasks.register("verifyPackagedRuntime") {
    doLast {
        for (abi in runtimeAbis) {
            val files = listOf("libsnaptok_python.so", "libqjs.so", "libffmpeg.so", "libffprobe.so")
                .map { nativeRuntimeDirectory.resolve("jniLibs/$abi/$it") } +
                nativeRuntimeDirectory.resolve("assets/native-runtime/$abi/python.zip")
            for (file in files) {
                check(file.isFile && file.length() > 0) {
                    "Missing native runtime asset $file. See docs/android-native-source.md."
                }
            }
        }
    }
}
tasks.named("preBuild") { dependsOn(verifyPackagedRuntime) }
ksp { arg("room.schemaLocation", "$projectDir/schemas") }
// Variants share versioned Room schemas. Finish one exporter before another reads its file.
tasks.matching { it.name == "kspPreviewKotlin" }.configureEach {
    mustRunAfter(tasks.matching { it.name == "kspDebugKotlin" })
}
tasks.matching { it.name == "kspReleaseKotlin" }.configureEach {
    mustRunAfter(tasks.matching { it.name == "kspDebugKotlin" || it.name == "kspPreviewKotlin" })
}
dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.04.01"))
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.0")
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.work:work-runtime-ktx:2.10.5")
    implementation("androidx.room:room-runtime:2.7.1")
    implementation("androidx.room:room-ktx:2.7.1")
    ksp("androidx.room:room-compiler:2.7.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("org.bouncycastle:bcpg-jdk15to18:1.87")
    implementation("androidx.media3:media3-exoplayer:1.6.1")
    implementation("androidx.media3:media3-ui:1.6.1")
    implementation("androidx.media3:media3-transformer:1.6.1")
    androidTestImplementation("androidx.room:room-testing:2.7.1")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
    androidTestImplementation("androidx.work:work-testing:2.10.5")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1") {
        // Use the app's bcprov version in JVM tests to avoid duplicate provider classes.
        exclude(group = "org.bouncycastle", module = "bcprov-jdk18on")
    }
    testImplementation("androidx.test:core:1.6.1")
    testImplementation("androidx.work:work-testing:2.10.5")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
}
