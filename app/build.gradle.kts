import java.io.File

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.tuffamogus.app"
    compileSdk = 37
    compileSdkMinor = 0
    buildToolsVersion = "37.0.0"
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "com.tuffamogus.app"
        minSdk = 26
        targetSdk = 37
        versionCode = 4
        versionName = "2.0.0"

        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    flavorDimensions += "rom"
    productFlavors {
        create("hyperos") {
            dimension = "rom"
            versionNameSuffix = "-hyperos"
            buildConfigField("String", "ROM_TARGET", "\"hyperos\"")
            buildConfigField("String", "ROM_DISPLAY", "\"HyperOS 4\"")
            buildConfigField("int", "DEFAULT_CC_W_DP", "56")
            buildConfigField("int", "DEFAULT_CC_H_DP", "22")
        }
        create("coloros") {
            dimension = "rom"
            versionNameSuffix = "-coloros"
            buildConfigField("String", "ROM_TARGET", "\"coloros\"")
            buildConfigField("String", "ROM_DISPLAY", "\"ColorOS 17\"")
            buildConfigField("int", "DEFAULT_CC_W_DP", "64")
            buildConfigField("int", "DEFAULT_CC_H_DP", "26")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
        debug {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        jniLibs {
            useLegacyPackaging = false
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

val buildRustAndroid by tasks.registering(Exec::class) {
    val rustDir = File(rootProject.projectDir, "rust_core")
    workingDir = rustDir
    environment(
        "PATH",
        "/opt/cargo/bin:/opt/android-sdk/ndk/28.2.13676358/toolchains/llvm/prebuilt/linux-x86_64/bin:" +
            (System.getenv("PATH") ?: "")
    )
    commandLine("cargo", "build", "--release", "--target", "aarch64-linux-android")
    doLast {
        val builtSo = File(rustDir, "target/aarch64-linux-android/release/libtuff_amogus_core.so")
        val destDir = File(projectDir, "src/main/jniLibs/arm64-v8a")
        destDir.mkdirs()
        builtSo.copyTo(File(destDir, "libtuff_amogus_core.so"), overwrite = true)
    }
}

tasks.named("preBuild") {
    dependsOn(buildRustAndroid)
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.10.01")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
}
