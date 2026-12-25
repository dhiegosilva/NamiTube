import java.util.Properties

plugins {
    id("com.android.application")
}

// Version: version.properties, raised before tagging a release (F-Droid reads it there; -PappVersion overrides it, as CI does).
// versionCode: 1.2.3 -> 10203, the same for every CPU type, so the universal APK and a per-CPU one of one version replace each
// other (sideloading only; Play would want different codes).
val versionFile = Properties().apply { file("version.properties").inputStream().use(::load) }
fun code(name: String) = name.split('.').map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }.let { (it + listOf(0, 0, 0)).take(3) }
    .let { (major, minor, patch) -> major * 10000 + minor * 100 + patch }
require(versionFile.getProperty("versionCode").toInt() == code(versionFile.getProperty("versionName"))) { "version.properties: versionCode does not fit versionName" }
val appVersion: String = providers.gradleProperty("appVersion").orNull ?: versionFile.getProperty("versionName")
val appCode = code(appVersion)
val abis = listOf("armeabi-v7a", "x86", "x86_64", "arm64-v8a")
// one APK per CPU type next to the universal one (-PsplitApks): less than half the size each
val splitApks = providers.gradleProperty("splitApks").isPresent
// release key from the environment (CI secrets); without it releases are signed with this computer's debug key as before
val releaseKey = System.getenv("NAMITUBE_KEYSTORE")?.let(::file)?.takeIf { it.exists() }

android {
    namespace = "io.github.dhiegosilva.namitube"
    compileSdk { version = release(37) { minorApiLevel = 1 } }   // 37.1: Coil needs it; minSdk and targetSdk decide what devices see
    ndkVersion = "29.0.14206865"   // native code in app/src/main/cpp: dav1d, libvpx, FFmpeg, projectM (each built from source by tools/build-*.sh, not in git)

    defaultConfig {
        applicationId = "io.github.dhiegosilva.namitube"
        minSdk = 26            // the car unit runs Android 10 (API 29), 32-bit ARM
        targetSdk = 34         // 35+ forces edge-to-edge windows, not wanted on a head unit
        versionCode = appCode
        versionName = appVersion
        ndk { abiFilters += abis }
        // projectM is a shared library built with the shared C++ runtime, so everything uses it (one libc++_shared.so)
        externalNativeBuild { cmake { arguments += "-DANDROID_STL=c++_shared" } }
    }

    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.22.1" } }

    splits { abi { isEnable = splitApks; reset(); include(*abis.toTypedArray()); isUniversalApk = true } }

    signingConfigs {
        if (releaseKey != null) create("release") {
            storeFile = releaseKey
            storePassword = System.getenv("NAMITUBE_KEYSTORE_PASSWORD")
            keyAlias = System.getenv("NAMITUBE_KEY_ALIAS")
            keyPassword = System.getenv("NAMITUBE_KEY_PASSWORD")?.ifEmpty { null } ?: System.getenv("NAMITUBE_KEYSTORE_PASSWORD")   // CI passes an unset secret as ""
        }
    }

    buildFeatures { buildConfig = true; viewBinding = false }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true      // NewPipeExtractor uses java.time etc.
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")   // personal sideloading: the debug key unless CI hands over the release key
        }
    }
    packaging { resources.excludes += setOf("META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*", "META-INF/*.kotlin_module") }
    testOptions { unitTests.isReturnDefaultValues = true }
}

dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs_nio:2.1.5")
    implementation("androidx.core:core-ktx:1.20.0")
    implementation("androidx.appcompat:appcompat:1.8.0")
    implementation("androidx.recyclerview:recyclerview:1.4.0")
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.2.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.11.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")

    val media3 = "1.11.2"
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-exoplayer-dash:$media3")
    implementation("androidx.media3:media3-exoplayer-hls:$media3")
    implementation("androidx.media3:media3-datasource-okhttp:$media3")
    implementation("androidx.media3:media3-ui:$media3")
    implementation("androidx.media3:media3-session:$media3")

    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    implementation("io.coil-kt.coil3:coil:3.7.0")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.7.0")
    implementation("com.github.TeamNewPipe:NewPipeExtractor:v0.27.2")
    implementation("com.google.zxing:core:3.6.0")    // reads the QR code of a theme repository from a picture (Apache-2.0)

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20261213")     // real org.json for parser tests (android.jar only has stubs)
}
