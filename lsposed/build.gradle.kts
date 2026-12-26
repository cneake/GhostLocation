plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.ghostlocation.lsposed"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.ghostlocation.lsposed"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "1.0.0"
    }

    signingConfigs {
        create("release") {
            // 与宿主 APK 共用同一签名，签名不一致 LSPosed Manager 拒绝激活
            // keystore 路径需与 app 模块一致
            storeFile = file("../app/ghostlocation.keystore")
            storePassword = "GhostLoc2026"
            keyAlias = "ghostlocation"
            keyPassword = "GhostLoc2026"
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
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
}

dependencies {
    // api.lsposed.org 国内不可达；HookEntry 仅使用标准 Xposed API（IXposedHookLoadPackage 等）
    compileOnly("de.robv.android.xposed:api:82")
    // compileOnly("org.lsposed.lspd:api:7.0.3")
    // compileOnly("org.lsposed.lspd:lspd:7.0.3")
}
