plugins {
    id("com.android.application")
}

android {
    namespace = "com.cutbypham.tinymusic"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.cutbypham.tinymusic"
        minSdk = 26
        targetSdk = 35
        versionCode = 23
        versionName = "0.6.2"
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("debug")
            vcsInfo {
                include = false
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    packaging {
        resources {
            excludes += listOf(
                "META-INF/**",
                "kotlin/**",
                "**/*.kotlin_builtins",
                "**/*.json",
                "**/*.properties",
                "**/*.textproto"
            )
        }
    }

    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    // Pure Java, zero Kotlin, zero external dependencies.
}
