plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.protobuf)
}

// Same key as the launcher and the bridge; without it the release build is signed with the debug key.
val keystore: String? = System.getenv("TVHOME_KEYSTORE")

android {
    namespace = "com.gathin.tvcompanion"
    // Compose BOM 2026.09.00 and core 1.19.1 refuse to build against anything older.
    compileSdk = 37

    defaultConfig {
        applicationId = "com.gathin.tvcompanion"
        minSdk = 33
        // Not 37: Android 17 restricts local network access for apps that target it.
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
    }

    signingConfigs {
        if (keystore != null) {
            create("release") {
                storeFile = file(keystore)
                storePassword = System.getenv("TVHOME_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("TVHOME_KEY_ALIAS") ?: "tvhome"
                keyPassword = System.getenv("TVHOME_KEY_PASSWORD") ?: System.getenv("TVHOME_KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName(if (keystore != null) "release" else "debug")
        }
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// Remote v2 messages (polo.proto, remotemessage.proto from androidtvremote2), generated as Java lite classes.
protobuf {
    protoc {
        artifact = libs.protobuf.protoc.get().toString()
    }
    generateProtoTasks {
        all().configureEach {
            builtins {
                create("java") {
                    option("lite")
                }
            }
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.media3.session)
    implementation(libs.androidx.media3.common)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.protobuf.javalite)

    testImplementation(libs.junit)
    // Android's org.json is a stub in local unit tests.
    testImplementation(libs.json)
}
