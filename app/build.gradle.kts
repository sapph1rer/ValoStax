import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "app.valostax"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        applicationId = "app.valostax"
        minSdk = 26
        targetSdk = 37
        versionCode = 6
        versionName = "0.6.0"
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }

    // Release key and its passwords live in /keystore (kept out of version control). Without it, release falls back to the debug key.
    val keyProps = Properties().apply { rootProject.file("keystore/keystore.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) } }
    signingConfigs {
        if (keyProps.isNotEmpty()) create("release") {
            storeFile = file(keyProps.getProperty("storeFile"))
            storePassword = keyProps.getProperty("storePassword")
            keyAlias = keyProps.getProperty("keyAlias")
            keyPassword = keyProps.getProperty("keyPassword")
        }
    }

    buildTypes {
        release {
            // R8 makes Compose noticeably smoother than the debug build.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    val bom = platform("androidx.compose:compose-bom:2026.12.00")
    implementation(bom)
    implementation("androidx.core:core-ktx:1.19.0")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.10.0")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended:1.7.8")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.media3:media3-exoplayer:1.8.0")
    implementation("androidx.media3:media3-datasource:1.8.0")
    implementation("androidx.media3:media3-database:1.8.0")
    debugImplementation("androidx.compose.ui:ui-tooling")
    implementation("androidx.compose.ui:ui-tooling-preview")
}

// ── The Rust core (/core) is built with the NDK and packed as jniLibs ──

val sdkDir: String = Properties().run {
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
    getProperty("sdk.dir") ?: System.getenv("ANDROID_HOME")
    ?: "${System.getenv("LOCALAPPDATA")}/Android/Sdk"
}
val ndkVersion = "27.3.13750724"
val isWindows = System.getProperty("os.name").lowercase().contains("windows")
val host = if (isWindows) "windows-x86_64" else "linux-x86_64"
val coreDir = rootProject.file("core")
val jniOut = layout.projectDirectory.dir("src/main/jniLibs")

// Rust target → Android ABI, NDK clang prefix.
val targets = listOf(
    Triple("aarch64-linux-android", "arm64-v8a", "aarch64-linux-android26-clang"),
    Triple("x86_64-linux-android", "x86_64", "x86_64-linux-android26-clang"),
)

val buildRust = tasks.register("buildRust") {
    description = "Builds libvalostax.so for every ABI with cargo and the NDK."
    inputs.dir(coreDir.resolve("src"))
    inputs.file(coreDir.resolve("Cargo.toml"))
    outputs.dir(jniOut)
    doLast {
        val bin = "$sdkDir/ndk/$ndkVersion/toolchains/llvm/prebuilt/$host/bin"
        val ext = if (isWindows) ".cmd" else ""
        for ((target, abi, clang) in targets) {
            val env = target.uppercase().replace('-', '_')
            val cc = "$bin/$clang$ext"
            val proc = ProcessBuilder("cargo", "build", "--release", "--target", target)
                .directory(coreDir)
                .inheritIO()
                .apply {
                    environment()["CARGO_TARGET_${env}_LINKER"] = cc
                    // Android 15+ phones with 16 KB memory pages refuse 4 KB-aligned libraries.
                    environment()["CARGO_TARGET_${env}_RUSTFLAGS"] = "-C link-arg=-Wl,-z,max-page-size=16384"
                    environment()["CC_${target.replace('-', '_')}"] = cc
                    environment()["AR_${target.replace('-', '_')}"] = "$bin/llvm-ar${if (isWindows) ".exe" else ""}"
                }
                .start()
            check(proc.waitFor() == 0) { "cargo build failed for $target" }
            val out = jniOut.dir(abi).asFile.apply { mkdirs() }
            coreDir.resolve("target/$target/release/libvalostax.so").copyTo(out.resolve("libvalostax.so"), overwrite = true)
        }
    }
}

tasks.named("preBuild") { dependsOn(buildRust) }
