import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

/** The web app's stops.json is the single source for the bundled stop list: copy it into the APK assets. */
abstract class CopyStops : DefaultTask() {
    @get:InputFile abstract val source: RegularFileProperty
    @get:OutputDirectory abstract val outDir: DirectoryProperty

    @TaskAction
    fun copy() {
        source.get().asFile.copyTo(outDir.file("stops.json").get().asFile, overwrite = true)
    }
}

android {
    namespace = "app.chennaitwo.android"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.chennaitwo.android"
        minSdk = 23
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
    }

    // One APK per CPU architecture: MapLibre's native library is most of the size, and a phone only needs its own.
    // arm64-v8a = nearly every phone since ~2017, armeabi-v7a = older 32-bit phones, x86_64 = emulators and Chromebooks.
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64")
            isUniversalApk = false
        }
    }

    buildTypes {
        release {
            // Sideload builds are signed with the local debug key; a Play release would need its own keystore.
            signingConfig = signingConfigs.getByName("debug")
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        // java.time (used by :api) is API 26+; desugaring backports it to API 23-25.
        isCoreLibraryDesugaringEnabled = true
    }

    buildFeatures { compose = true }
}

androidComponents {
    onVariants { variant ->
        val copy = tasks.register<CopyStops>("copy${variant.name.replaceFirstChar { it.uppercase() }}Stops") {
            source.set(rootProject.layout.projectDirectory.file("../web/public/stops.json"))
        }
        variant.sources.assets?.addGeneratedSourceDirectory(copy, CopyStops::outDir)
    }
}

kotlin {
    jvmToolchain(21)
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    coreLibraryDesugaring(libs.desugar.jdk.libs)
    implementation(project(":data"))

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.maplibre)
    implementation(libs.androidx.browser)
    implementation(libs.zxing.core)
}
