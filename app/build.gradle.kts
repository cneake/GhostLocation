plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.ghostlocation"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.ghostlocation"
        minSdk = 26
        targetSdk = 34
        versionCode = 17 // 修复看门狗唤醒链断裂：schedule() 从子线程末尾提到 onReceive 同步路径（进程冻结时线程未跑完会导致 alarm 链永久断掉）；核心六条未动；保持 debug 签名不变
        versionName = "1.0.4.2"

        ndk {
            abiFilters += listOf("armeabi-v7a", "arm64-v8a", "x86", "x86_64")
        }
    }

    signingConfigs {
        create("release") {
            storeFile = file("ghostlocation.keystore")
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
            // 开启 R8 混淆保护核心逻辑，但【保持 debug 签名】。
            // ⚠️ 线上历史版本一直是 debug 签名的包，若换成 release keystore，
            //    老用户更新时会签名冲突 → 安装失败 → 只能卸载重装（丢历史位置/设置）。
            //    所以这里只开混淆、不换签名。
            //
            // ⚠️ 必须 isDebuggable = false：AGP 对 debuggable 变体会自动加
            //    -dontobfuscate（实测 3172 个类全部原名保留，混淆形同虚设）。
            //    代价：`adb shell run-as` 读不了私有数据，诊断改用 dumpsys location。
            isMinifyEnabled = true
            isDebuggable = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    sourceSets {
        getByName("main") {
            jniLibs.srcDirs("libs")
        }
    }
}

dependencies {
    // lsposed 模块现在是独立 APK，不再作为 library 依赖
    implementation("androidx.activity:activity-ktx:1.8.2")
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("com.google.android.material:material:1.11.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.cardview:cardview:1.0.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // OSMDroid - 开源地图（Apache 2.0）
    implementation("org.osmdroid:osmdroid-android:6.1.14")
    // AutoStarter - 引导用户打开各厂商自启动/后台设置页（MIT）
    implementation("com.github.judemanutd:autostarter:1.1.0")
}
