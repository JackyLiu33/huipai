import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// 正式包只给手机用（arm64）；模拟手机内测时用 -Ptrial，换成 x86_64，并把圆点位置写进日志给脚本看
val trial = project.hasProperty("trial")
val run = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()

android {
    namespace = "app.huipai"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.huipai"
        minSdk = 31
        targetSdk = 36
        versionCode = run
        versionName = "0.1.$run"
        ndk { abiFilters += if (trial) "x86_64" else "arm64-v8a" }
        buildConfigField("boolean", "TRIAL", "$trial")
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard.pro")
            // 正式包在这里不签名：签名钥匙不放进公开仓库，打包完再单独签
            signingConfig = if (trial) signingConfigs.getByName("debug") else null
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // 依赖清单会加密后塞进安装包，自用不需要
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.02.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.camera:camera-camera2:1.5.3")
    implementation("androidx.camera:camera-lifecycle:1.5.3")
    implementation("androidx.camera:camera-view:1.5.3")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.22.0")
}
