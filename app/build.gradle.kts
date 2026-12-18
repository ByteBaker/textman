plugins {
    id("com.android.application") version "8.13.2"
    id("org.jetbrains.kotlin.android") version "2.2.21"
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.21"
}

android {
    namespace = "dev.bytebaker.folio"
    compileSdk = 36
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "dev.bytebaker.textman"
        minSdk = 28
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
        ndk { abiFilters += "arm64-v8a" }
    }

    buildTypes {
        create("preview") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "preview.pro")
        }
        create("transport") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".transport"
            versionNameSuffix = "-transport"
            matchingFallbacks += listOf("debug")
        }
    }

    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions { unitTests.isIncludeAndroidResources = true }
}

configurations.configureEach {
    if (name == "previewRuntimeClasspath" || name == "releaseRuntimeClasspath") {
        resolutionStrategy.activateDependencyLocking()
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.12.00"))
    implementation("androidx.activity:activity-compose:1.12.2")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core:1.7.8")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.10.0")
    implementation("net.java.dev.jna:jna:5.18.1@aar")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16.1")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testRuntimeOnly("net.java.dev.jna:jna:5.18.1@jar")
}

val nativeBuild by tasks.registering(Exec::class) {
    val ndk = androidComponents.sdkComponents.ndkDirectory
    inputs.files(rootProject.files("Cargo.lock", "Cargo.toml", "crates", "scripts/build-native.sh"))
    inputs.property("ndkVersion", android.ndkVersion)
    val rustCompiler = providers.environmentVariable("RUSTC").orElse("rustc")
    inputs.property("rustCompiler", providers.exec {
        workingDir(rootProject.projectDir)
        commandLine(rustCompiler.get(), "-vV")
    }.standardOutput.asText.map { it.trim() })
    inputs.property("cargoVersion", providers.exec {
        workingDir(rootProject.projectDir)
        commandLine("cargo", "--version", "--verbose")
    }.standardOutput.asText.map { it.trim() })
    outputs.dirs(layout.buildDirectory.dir("generated/uniffi"), layout.buildDirectory.dir("generated/jniLibs"))
    outputs.file(rootProject.file("target/debug/" + System.mapLibraryName("organizer")))
    doFirst { commandLine("sh", rootProject.file("scripts/build-native.sh"), ndk.get().asFile) }
}

android.sourceSets["main"].apply {
    java.srcDir(layout.buildDirectory.dir("generated/uniffi"))
    jniLibs.srcDir(layout.buildDirectory.dir("generated/jniLibs"))
}
android.sourceSets["test"].resources.srcDir(rootProject.file("crates/organizer/tests/fixtures"))
tasks.named("preBuild") { dependsOn(nativeBuild) }

tasks.withType<Test>().configureEach {
    // Robolectric's Android 14 SystemCleaner delegates to the host JDK.
    jvmArgs("--add-exports=java.base/jdk.internal.ref=ALL-UNNAMED")
    systemProperty("jna.library.path", rootProject.file("target/debug").absolutePath)
}
