plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val kyrosKeystorePath: String? = System.getenv("KYROS_KEYSTORE_PATH")
val hasKyrosSigning: Boolean = !kyrosKeystorePath.isNullOrBlank() && file(kyrosKeystorePath).exists()

android {
    namespace = "com.kyros.browser"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.kyros.browser"
        minSdk = 26
        targetSdk = 34
        versionCode = 19
        versionName = "1.2.2"

        vectorDrawables.useSupportLibrary = true
    }

    signingConfigs {
        if (hasKyrosSigning) {
            create("kyros") {
                storeFile = file(kyrosKeystorePath!!)
                storePassword = System.getenv("KYROS_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KYROS_KEY_ALIAS")
                keyPassword = System.getenv("KYROS_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            isDebuggable = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            if (hasKyrosSigning) {
                signingConfig = signingConfigs.getByName("kyros")
            }
        }
        debug {
            isMinifyEnabled = false
            if (hasKyrosSigning) {
                signingConfig = signingConfigs.getByName("kyros")
            }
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
        viewBinding = false
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.cardview:cardview:1.0.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.media3:media3-exoplayer:1.4.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.4.1")
    implementation("androidx.media3:media3-ui:1.4.1")
    implementation("com.google.zxing:core:3.5.3")

    testImplementation("junit:junit:4.13.2")
}
