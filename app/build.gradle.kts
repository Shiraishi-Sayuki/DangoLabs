import org.gradle.api.GradleException
import org.gradle.api.tasks.Exec
import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

val localProperties = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.isFile) file.inputStream().use(::load)
}

val rustTargets = listOf("aarch64-linux-android", "x86_64-linux-android")
val abiByTarget = mapOf("aarch64-linux-android" to "arm64-v8a", "x86_64-linux-android" to "x86_64")

fun cargoEnvironment(): MutableMap<String, Any> {
    val environment = mutableMapOf<String, Any>()
    environment.putAll(System.getenv())
    val cargoBin = "${System.getProperty("user.home")}/.cargo/bin"
    environment["PATH"] = "$cargoBin:${(environment["PATH"] as? String).orEmpty()}"
    environment["ANDROID_HOME"] = System.getenv("ANDROID_HOME") ?: localProperties.getProperty("sdk.dir").orEmpty()
    environment["ANDROID_NDK_HOME"] = System.getenv("ANDROID_NDK_HOME") ?: localProperties.getProperty("ndk.dir").orEmpty()
    return environment
}

val cargoExecutable = System.getenv("CARGO") ?: "${System.getProperty("user.home")}/.cargo/bin/cargo"

val cargoNdkVersion by tasks.registering(Exec::class) {
    environment = cargoEnvironment()
    commandLine(cargoExecutable, "ndk", "--version")
}

val buildRust by tasks.registering {
    dependsOn(cargoNdkVersion)
    inputs.files(fileTree(rootDir.resolve("core")) { include("**/*.rs", "**/Cargo.toml") })
    inputs.file(rootDir.resolve("Cargo.toml"))
    outputs.dir(layout.buildDirectory.dir("rustJniLibs"))
    doLast {
        val output = layout.buildDirectory.dir("rustJniLibs").get().asFile
        output.deleteRecursively()
        rustTargets.forEach { target ->
            exec {
                environment = cargoEnvironment()
                workingDir = rootDir
                val arguments = mutableListOf(
                    cargoExecutable, "ndk", "--target", target,
                    "--platform", "26", "--output-dir", output.resolve(abiByTarget.getValue(target)),
                    "build", "--package", "dango-jni", "--package", "dango-package", "--locked",
                )
                if (project.hasProperty("releaseRust")) arguments += "--release"
                commandLine(arguments)
            }
        }
        // cargo-ndk emits one ABI-level directory per invocation. Keep standard jniLibs layout.
        val merged = layout.buildDirectory.dir("rustJniLibsMerged").get().asFile
        merged.deleteRecursively()
        rustTargets.forEach { target ->
            val abi = abiByTarget.getValue(target)
            val nested = output.resolve("$abi/$abi")
            val source = if (nested.isDirectory) nested else output.resolve(abi)
            source.listFiles()?.forEach { file ->
                if (file.isFile) file.copyTo(merged.resolve("$abi/${file.name}").apply { parentFile.mkdirs() }, overwrite = true)
            }
            val profile = if (project.hasProperty("releaseRust")) "release" else "debug"
            val dango = rootDir.resolve("target/$target/$profile/dango")
            if (!dango.isFile) throw GradleException("Rust dango CLI was not produced: ${dango.absolutePath}")
            dango.copyTo(merged.resolve("$abi/libdango_cli.so").apply { parentFile.mkdirs() }, overwrite = true)
        }
        output.deleteRecursively()
        merged.renameTo(output)
    }
}

android {
    namespace = "com.sayuki.dangolabs.ide"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.sayuki.dangolabs.ide"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables.useSupportLibrary = true

        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        externalNativeBuild.cmake { arguments += listOf("-DANDROID_STL=c++_shared") }
    }

    signingConfigs {
        create("release") {
            val propertiesFile = rootProject.file("release-signing.properties")
            if (propertiesFile.isFile) {
                val properties = Properties().apply { propertiesFile.inputStream().use(::load) }
                storeFile = properties.getProperty("storeFile")?.let(::file)
                    ?: throw GradleException("release-signing.properties: storeFile is required")
                storePassword = properties.getProperty("storePassword")
                keyAlias = properties.getProperty("keyAlias")
                keyPassword = properties.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            val propertiesFile = rootProject.file("release-signing.properties")
            if (propertiesFile.isFile) signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }

    kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }
    buildFeatures { compose = true }
    packaging { resources.excludes += setOf("META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*") }

    sourceSets {
        getByName("main") {
            jniLibs.srcDir(layout.buildDirectory.dir("rustJniLibs"))
            assets.srcDir("src/main/assets")
        }
    }

    testOptions { unitTests.isIncludeAndroidResources = true }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.04.01")
    implementation(composeBom)
    androidTestImplementation(composeBom)
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.core:core-splashscreen:1.0.1")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.datastore:datastore-preferences:1.1.3")
    implementation("androidx.documentfile:documentfile:1.0.1")
    implementation("androidx.window:window:1.3.0")
    implementation("androidx.webkit:webkit:1.12.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")
    implementation("com.jakewharton.retrofit:retrofit2-kotlinx-serialization-converter:1.0.0")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.6.1")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

tasks.matching { it.name.startsWith("merge") && it.name.endsWith("JniLibFolders") }.configureEach { dependsOn(buildRust) }
tasks.matching { it.name.startsWith("package") && (it.name.endsWith("Debug") || it.name.endsWith("Release")) }.configureEach { dependsOn(buildRust) }
