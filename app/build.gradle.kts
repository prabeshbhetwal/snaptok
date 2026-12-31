import org.gradle.api.file.FileSystemOperations
import javax.inject.Inject
import java.security.KeyFactory
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}
// Local CLI builds can keep generated binaries outside synchronised project folders.
providers.environmentVariable("SNAPTOK_BUILD_DIR").orNull?.let { layout.buildDirectory.set(file(it)) }
val nativeRuntimeDirectory = providers.environmentVariable("SNAPTOK_NATIVE_DIR").orNull?.let(rootProject::file)
    ?: rootProject.file("work/native-runtime")
val runtimeAbis = listOf("arm64-v8a", "armeabi-v7a", "x86_64")
// Select the ABI before merging assets because AGP's ABI splits share one asset set.
val packageAbi = providers.gradleProperty("snaptokAbi").orElse("universal").get()
check(packageAbi == "universal" || packageAbi in runtimeAbis) {
    "snaptokAbi must be universal or one of ${runtimeAbis.joinToString()}."
}
val packagedAbis = if (packageAbi == "universal") runtimeAbis else listOf(packageAbi)
val feedKeyFile = rootProject.file("updates/preview-key.spki")
val feedKey = if (feedKeyFile.isFile) feedKeyFile.readText().trim().also {
    require(it.isNotEmpty()) { "The Preview feed verification key cannot be empty." }
    KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(it)))
} else ""

fun signingValues(channel: String, required: Boolean = false): Map<String, String> {
    val suffixes = listOf("STORE_FILE", "STORE_PASSWORD", "KEY_ALIAS", "KEY_PASSWORD")
    val values = suffixes.associateWith { providers.environmentVariable("SNAPTOK_${channel}_$it").orNull }
    if (!required && values.values.all { it == null }) return emptyMap()
    val missing = values.filterValues { it.isNullOrBlank() }.keys
    check(missing.isEmpty()) {
        "Incomplete $channel signing configuration. Set ${missing.joinToString { "SNAPTOK_${channel}_$it" }}."
    }
    val completeValues = values.mapValues { (_, value) -> checkNotNull(value) }
    val store = rootProject.file(completeValues.getValue("STORE_FILE"))
    check(store.isFile && store.canRead()) {
        "SNAPTOK_${channel}_STORE_FILE must point to a readable keystore."
    }
    return completeValues
}

val previewSigningValues = signingValues("PREVIEW")
val validationBuild = providers.gradleProperty("snaptokValidationBuild").orNull == "true"
val onCi = providers.environmentVariable("CI").orNull?.lowercase() in setOf("1", "true")
val releaseSigningValues = signingValues(
    "RELEASE",
    required = providers.gradleProperty("snaptokRequireReleaseSigning").orNull == "true"
)
android {
    namespace = "app.snaptok"
    compileSdk = 35
    defaultConfig {
        applicationId = "app.snaptok"
        minSdk = 29
        targetSdk = 35
        versionCode = 27
        versionName = "2.2.1"
        buildConfigField("String", "PREVIEW_FEED_PUBLIC_KEY", "\"$feedKey\"")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk { abiFilters += packagedAbis }
    }
    buildFeatures { compose = true; buildConfig = true }
    signingConfigs {
        for ((name, values) in listOf("previewSigning" to previewSigningValues, "releaseSigning" to releaseSigningValues)) {
            if (values.isNotEmpty()) {
                create(name) {
                    storeFile = rootProject.file(values.getValue("STORE_FILE"))
                    storePassword = values.getValue("STORE_PASSWORD")
                    keyAlias = values.getValue("KEY_ALIAS")
                    keyPassword = values.getValue("KEY_PASSWORD")
                }
            }
        }
    }
    buildTypes {
        getByName("debug") { }
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.findByName("releaseSigning")
        }
        // A complete SNAPTOK_PREVIEW_* configuration selects the dedicated keystore.
        // Local installers also have to match the previous Preview certificate in the packaging script.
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
    if (packageAbi == "universal") {
        sourceSets["main"].assets.srcDir(nativeRuntimeDirectory.resolve("assets"))
    }
    sourceSets["main"].jniLibs.srcDir(nativeRuntimeDirectory.resolve("jniLibs"))
    sourceSets["androidTest"].assets.srcDir("$projectDir/schemas")
    for (tests in listOf("test", "androidTest")) sourceSets[tests].java.srcDir("src/sharedTest/java")
    testOptions { unitTests.isIncludeAndroidResources = true }
    lint { abortOnError = true }
}

abstract class StageAbiAssets @Inject constructor(private val fileSystem: FileSystemOperations) : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sourceDirectory: DirectoryProperty

    @get:Input
    abstract val abi: Property<String>

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun stage() {
        fileSystem.sync {
            from(sourceDirectory)
            into(outputDirectory)
            val selectedAbi = abi.get()
            exclude { entry ->
                val segments = entry.relativePath.segments
                segments.size > 1 && segments[0] == "native-runtime" && segments[1] != selectedAbi
            }
        }
    }
}

if (packageAbi != "universal") {
    androidComponents.onVariants { variant ->
        val variantName = variant.name.replaceFirstChar { it.uppercaseChar() }
        val stageAbiAssets = tasks.register<StageAbiAssets>("stage${variantName}AbiAssets") {
            sourceDirectory.fileValue(nativeRuntimeDirectory.resolve("assets"))
            abi.set(packageAbi)
        }
        checkNotNull(variant.sources.assets).addGeneratedSourceDirectory(stageAbiAssets, StageAbiAssets::outputDirectory)
    }
}

val verifyPackagedRuntime = tasks.register("verifyPackagedRuntime") {
    doLast {
        for (abi in packagedAbis) {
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
if (validationBuild) {
    composeCompiler { metricsDestination.set(layout.buildDirectory.dir("compose-metrics")) }
}
if (onCi) {
    tasks.matching { it.name == "prePreviewBuild" || it.name == "preReleaseBuild" }.configureEach {
        val preview = name == "prePreviewBuild"
        val configured = if (preview) previewSigningValues.isNotEmpty() || validationBuild else releaseSigningValues.isNotEmpty()
        doFirst {
            check(configured) {
                "Publishing from CI requires explicit ${if (preview) "PREVIEW" else "RELEASE"} signing settings."
            }
        }
    }
}
tasks.named("preBuild") { dependsOn(verifyPackagedRuntime) }
ksp { arg("room.schemaLocation", "$projectDir/schemas") }
tasks.matching { it.name == "mergeDebugAndroidTestAssets" }.configureEach {
    dependsOn("kspDebugKotlin")
}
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
    implementation("dev.chrisbanes.haze:haze:1.6.10")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.0")
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.exifinterface:exifinterface:1.4.2")
    implementation("androidx.work:work-runtime-ktx:2.10.5")
    implementation("androidx.room:room-runtime:2.7.1")
    implementation("androidx.room:room-ktx:2.7.1")
    ksp("androidx.room:room-compiler:2.7.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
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
