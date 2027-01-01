plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val cargoVersion =
    rootProject
        .file("Cargo.toml")
        .readLines()
        .first { it.startsWith("version =") }
        .substringAfter('"')
        .substringBefore('"')

// Reserve three decimal digits each for the minor and patch release.
val versionParts = cargoVersion.split('.').map { it.toInt() }

require(versionParts.size == 3 && versionParts.all { it in 0..999 })

val androidVersionCode = versionParts.fold(0) { code, part -> code * 1000 + part }

require(androidVersionCode > 0)

android {
    namespace = "co.jolars.brev"
    compileSdk = 36
    ndkVersion = "28.2.13676358"
    defaultConfig {
        applicationId = "co.jolars.brev"
        minSdk = 28
        targetSdk = 36
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        versionCode = androidVersionCode
        versionName = cargoVersion
        manifestPlaceholders["appAuthRedirectScheme"] = "co.jolars.brev"
    }
    buildTypes {
        getByName("debug") {
            applicationIdSuffix = ".debug"
            manifestPlaceholders["appAuthRedirectScheme"] = "co.jolars.brev.debug"
        }
        create("personal") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            isDebuggable = false
        }
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    sourceSets["main"].jniLibs.srcDir(layout.buildDirectory.dir("rust"))
}

kotlin {
    jvmToolchain(21)
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

val buildRust by
    tasks.registering(Exec::class) {
        workingDir = rootDir
        inputs.files(
            fileTree("../src"),
            rootProject.file("Cargo.toml"),
            rootProject.file("Cargo.lock"),
            rootProject.file("rust-toolchain.toml"),
            rootProject.file("build-android.sh"),
        )
        outputs.dir(layout.buildDirectory.dir("rust"))
        commandLine("bash", "build-android.sh")
    }

tasks.named("preBuild").configure { dependsOn(buildRust) }

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.10.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.11.1")
    implementation("org.jsoup:jsoup:1.24.1")
    implementation("net.openid:appauth:0.11.1")
    androidTestImplementation(platform("androidx.compose:compose-bom:2025.10.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
}
