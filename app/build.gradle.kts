import java.util.Properties
import java.security.MessageDigest
import java.io.File

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

val telegramProperties = Properties().apply {
    val file = rootProject.file("telegram.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}
val tdlibProperties = Properties().apply { rootProject.file("docs/tdlib/tdlib.properties").inputStream().use { load(it) } }
fun secret(name: String) = providers.environmentVariable(name).orNull
    ?: telegramProperties.getProperty(name, "")
fun quoted(value: String) = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

android {
    namespace = "com.allen.televault"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.allen.televault"
        minSdk = 26
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"
        buildConfigField("int", "TELEGRAM_API_ID", secret("TELEGRAM_API_ID").toIntOrNull()?.toString() ?: "0")
        buildConfigField("String", "TELEGRAM_API_HASH", quoted(secret("TELEGRAM_API_HASH")))
        buildConfigField("String", "TDLIB_VERSION", quoted(tdlibProperties.getProperty("version")))
        buildConfigField("String", "TDLIB_COMMIT", quoted(tdlibProperties.getProperty("commit")))

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            optimization {
                enable = false
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation(libs.room.runtime)
    ksp(libs.room.compiler)
    implementation(libs.datastore)
    implementation(libs.work)
    implementation(libs.navigation)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.coil.compose)
    implementation(libs.coil.video)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.material.icons)
    testImplementation(libs.json.test)
    androidTestImplementation(libs.room.testing)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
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
