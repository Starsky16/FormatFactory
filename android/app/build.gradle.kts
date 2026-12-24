import com.android.build.api.variant.FilterConfiguration
import java.io.FileInputStream
import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.kapt")
}

// 正式签名密钥信息放在 android/key.properties（不入库）；缺失时回退 debug 签名。
val keystorePropertiesFile = rootProject.file("key.properties")
val keystoreProperties = Properties().apply {
    if (keystorePropertiesFile.exists()) {
        FileInputStream(keystorePropertiesFile).use { load(it) }
    }
}

// 版本号唯一事实源（原 pubspec.yaml 的 version: X.Y.Z+N 已迁到这里）。
// +N 是 versionCode，必须严格递增；ABI 分包会在 base 上叠加 1000*ABI 序号。
val baseVersionCode = 20
val appVersionName = "0.6.2"

// dev 预发布包（CI 设 DEV_BUILD=true）使用 .dev 包名与 -dev 版本后缀，
// 可作为独立应用与正式版并存；正式发版不设该环境变量，包名不变。
val devBuild = System.getenv("DEV_BUILD") == "true"

android {
    namespace = "com.starksky16.formatfactory"
    // Compose BOM 2026.12 / lifecycle 2.11 / core 1.19 等依赖要求 compileSdk >= 37；
    // targetSdk 仍保持 36（不改运行时行为），minSdk 24（FFmpeg 硬底线）。
    compileSdk = 37

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    defaultConfig {
        applicationId = "com.starksky16.formatfactory"
        // 不可再调低：ffmpeg-kit 底层库要求 minSdk >= 24
        minSdk = 24
        targetSdk = 36
        versionCode = baseVersionCode
        versionName = appVersionName
    }

    // 复刻 Flutter 的 --split-per-abi 三架构分包（产物体积与既有升级链一致）。
    splits {
        abi {
            isEnable = true
            reset()
            include("armeabi-v7a", "arm64-v8a", "x86_64")
            isUniversalApk = false
        }
    }

    signingConfigs {
        if (keystorePropertiesFile.exists()) {
            create("release") {
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
                storeFile = file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
            }
        }
    }

    buildTypes {
        release {
            if (devBuild) {
                applicationIdSuffix = ".dev"
                versionNameSuffix = "-dev"
            }
            signingConfig = if (keystorePropertiesFile.exists()) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    buildFeatures {
        compose = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

// 严格复刻既有 Flutter 的 ABI versionCode 规则：
//   armeabi-v7a=1、arm64-v8a=2、x86_64=4；输出 versionCode = abiCode * 1000 + base
// v0.6.2(base=20) 三个包即 1020 / 2020 / 4020，保证已安装用户覆盖升级不倒退。
androidComponents {
    onVariants { variant ->
        variant.outputs.forEach { output ->
            val abi = output.filters
                .firstOrNull { it.filterType == FilterConfiguration.FilterType.ABI }
                ?.identifier ?: return@forEach
            val abiCode = when (abi) {
                "armeabi-v7a" -> 1
                "arm64-v8a" -> 2
                "x86_64" -> 4
                else -> 0
            }
            if (abiCode > 0) {
                output.versionCode.set(abiCode * 1000 + baseVersionCode)
            }
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

// 本地构建提速（沿用既有约定）：CI 上照常执行全部检查，本地跳过重检查。
if (System.getenv("CI") != "true") {
    tasks.matching { it.name.startsWith("check") && it.name.endsWith("DuplicateClasses") }
        .configureEach { enabled = false }
    tasks.matching { it.name.startsWith("lintVital") }
        .configureEach { enabled = false }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.12.00")
    implementation(composeBom)
    debugImplementation(composeBom)

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
    implementation("io.insert-koin:koin-android:4.2.2")
    implementation("io.insert-koin:koin-androidx-compose:4.2.2")

    implementation("androidx.room:room-runtime:2.8.5")
    implementation("androidx.room:room-ktx:2.8.5")
    kapt("androidx.room:room-compiler:2.8.5")

    implementation("com.antonkarpenko:ffmpeg-kit-full-gpl:2.2.1")
    implementation("androidx.documentfile:documentfile:1.0.1")
    implementation("androidx.core:core-ktx:1.19.1")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")

    testImplementation("junit:junit:4.13.2")
    testImplementation("androidx.test:core:1.7.0")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
    testImplementation("androidx.room:room-testing:2.8.5")
}
