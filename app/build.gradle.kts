import java.util.Properties
import java.security.MessageDigest
import java.io.File

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

val tdlibProperties = Properties().apply { rootProject.file("docs/tdlib/tdlib.properties").inputStream().use { load(it) } }
fun quoted(value: String) = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

android {
    namespace = "com.allen.televault"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.allen.televault"
        minSdk = 26
        // Match the existing verified TDLib binaries; optional ML must not add unsupported ABIs.
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        targetSdk = 37
        versionCode = 15
        versionName = "2.4"
        buildConfigField("String", "TDLIB_VERSION", quoted(tdlibProperties.getProperty("version")))
        buildConfigField("String", "TDLIB_COMMIT", quoted(tdlibProperties.getProperty("commit")))

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        debug {
            // Device regression checks must not upgrade the user's installed vault/database.
            if (providers.gradleProperty("isolatedDeviceTests").orNull == "true") {
                applicationIdSuffix = ".devicecheck"
            }
        }
        release {
            optimization {
                enable = true
            }
        }
        create("performance") {
            // Local, release-like measurements without changing the established release signing/build.
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            isDebuggable = false
            matchingFallbacks += "release"
            optimization { enable = true }
            if (providers.gradleProperty("isolatedDeviceTests").orNull == "true") {
                applicationIdSuffix = ".devicecheck"
            }
        }
    }
    if (providers.gradleProperty("performanceDeviceTests").orNull == "true") testBuildType = "performance"
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    sourceSets.getByName("androidTest").assets.directories.add(layout.projectDirectory.dir("schemas").asFile.absolutePath)
    if (providers.gradleProperty("isolatedDeviceTests").orNull == "true") {
        // Optional verified fixtures belong to the isolated test APK only.
        sourceSets.getByName("androidTest").assets.directories.add(layout.buildDirectory.dir("face-models").get().asFile.absolutePath)
    }
}

// Connected test runners uninstall the target during cleanup. Never let them use
// the application ID that holds a user's session, even when a phone reconnects.
if (providers.gradleProperty("isolatedDeviceTests").orNull != "true") {
    tasks.configureEach {
        if (name.startsWith("connected") && name.endsWith("AndroidTest")) {
            doFirst { error("Connected tests require -PisolatedDeviceTests=true to protect installed TeleVault data.") }
        }
    }
}

dependencies {
    implementation(libs.onnx.android)
    testImplementation(libs.onnx.desktop)
    implementation(libs.room.runtime)
    ksp(libs.room.compiler)
    implementation(libs.datastore)
    implementation(libs.work)
    implementation(libs.navigation)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.coil.compose)
    implementation(libs.coil.video)
    implementation(libs.coil.gif)
    implementation(libs.media3.transformer)
    implementation(libs.media3.effect)
    implementation(libs.media3.exoplayer)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.material.icons)
    testImplementation(libs.json.test)
    androidTestImplementation(libs.room.testing)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.play.app.update)
    implementation(libs.play.app.update.ktx)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    testImplementation(libs.junit)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    if (providers.gradleProperty("performanceDeviceTests").orNull == "true") {
        add("performanceImplementation", libs.androidx.compose.ui.test.manifest)
    }
    debugImplementation(libs.androidx.compose.ui.tooling)
}

ksp { arg("room.schemaLocation", "$projectDir/schemas") }

val verifyTdlibSources by tasks.registering {
    val binding = layout.projectDirectory.file("src/main/java/org/drinkless/tdlib/JsonClient.java")
    val schema = rootProject.layout.projectDirectory.file("docs/tdlib/td_api.tl")
    val expectedBinding = tdlibProperties.getProperty("bindingSha256")
    val expectedSchema = tdlibProperties.getProperty("schemaSha256")
    inputs.files(binding, schema, rootProject.file("docs/tdlib/tdlib.properties"))
    doLast {
        fun digest(file: File) = MessageDigest.getInstance("SHA-256")
            .digest(file.readBytes()).joinToString("") { "%02x".format(it) }
        check(digest(binding.asFile) == expectedBinding) { "Official TDLib binding differs from the pinned source." }
        check(digest(schema.asFile) == expectedSchema) { "TDLib schema differs from the pinned source." }
    }
}
tasks.named("preBuild") { dependsOn(verifyTdlibSources) }
