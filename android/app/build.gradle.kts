plugins {
    id("com.android.application")
    // The Flutter Gradle Plugin must be applied after the Android and Kotlin Gradle plugins.
    id("dev.flutter.flutter-gradle-plugin")
}

val releaseKeystore = System.getenv("KEYSTORE_PATH")?.takeIf { it.isNotBlank() }

android {
    buildFeatures { aidl = true }
    namespace = "io.github.futpib.iroh_adb"
    compileSdk = flutter.compileSdkVersion
    ndkVersion = "30.0.16248370"

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    defaultConfig {
        applicationId = "io.github.futpib.iroh_adb"
        manifestPlaceholders["appLabel"] = "Iroh ADB"
        // You can update the following values to match your application needs.
        // For more information, see: https://flutter.dev/to/review-gradle-config.
        minSdk = 26
        targetSdk = flutter.targetSdkVersion
        // Uses the version code from pubspec.yaml. When using split APKs, 1000 * ABI_VERSION
        // is added automatically by Flutter. (https://developer.android.com/studio/build/configure-apk-splits#configure-APK-versions)
        // You can force using the value of versionCode by specifying the `-P force-version-code-ignoring-abi=true`
        // flag during build.
        versionCode = flutter.versionCode
        versionName = flutter.versionName
    }

    signingConfigs {
        releaseKeystore?.let { keystorePath ->
            create("release") {
                storeFile = file(keystorePath)
                storePassword = System.getenv("KEYSTORE_PASSWORD")?.takeIf { it.isNotBlank() } ?: "android"
                keyAlias = System.getenv("KEY_ALIAS")?.takeIf { it.isNotBlank() } ?: "release"
                keyPassword = System.getenv("KEY_PASSWORD")?.takeIf { it.isNotBlank() } ?: storePassword
            }
        }
    }

    buildTypes {
        configureEach {
            if (name != "release" || releaseKeystore == null) {
                applicationIdSuffix = ".dev"
                manifestPlaceholders["appLabel"] = "Iroh ADB Dev"
            }
        }
        release {
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Local builds keep development signing; published builds supply a stable key.
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
    }
}

flutter {
    source = "../.."
}

val buildNative by tasks.registering(Exec::class) {
    workingDir = file("../..")
    commandLine("bash", "scripts/build-native.sh")
}
tasks.named("preBuild") { dependsOn(buildNative) }
repositories {
    maven { url = uri("https://github.com/rustls/rustls-platform-verifier/raw/maven-archive/android-release-support/maven/") }
}
val nativeLock = file("../../Cargo.lock").readText()
val verifierVersion = Regex("name = \"rustls-platform-verifier-android\"\\nversion = \"([^\"]+)\"")
    .find(nativeLock)?.groupValues?.get(1) ?: error("Missing Android verifier dependency")
dependencies {
    testImplementation("junit:junit:4.13.2")
    implementation("org.rustls:rustls-platform-verifier:$verifierVersion")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    implementation("com.google.zxing:core:3.5.3")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
}
