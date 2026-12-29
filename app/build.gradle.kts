import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.util.Properties

val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) keystorePropsFile.inputStream().use { load(it) }
}
// storeFile 写在项目根目录的 keystore.properties 中，按根目录解析，避免误到 app/ 下找而判定为未配置签名。
val releaseStoreFile = keystoreProps.getProperty("storeFile")?.let { rootProject.file(it) }
val hasReleaseSigning = releaseStoreFile?.exists() == true

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

android {
    namespace = "com.japt.pocket.v2"
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }

    defaultConfig {
        applicationId = "com.japt.pocket.v2"
        minSdk = 31
        targetSdk = 36
        versionCode = 12
        versionName = "2.5.0"
        ndk {
            // 仅打包现代安卓主流 arm64-v8a，消除 armeabi-v7a/x86/x86_64 冗余 .so 体积负担。
            abiFilters += listOf("arm64-v8a")
        }
    }

    androidResources {
        localeFilters += listOf("zh", "zh-rCN", "en")
        // 剥离 glasmio-icons 传递携带的 71.27 MB 全量 sfcompose 矢量分片，运行时由零 I/O 的 JaptAppleIconResolver 解析。
        ignoreAssetsPattern = "!.svn:!.git:!.ds_store:!*.scc:.*:<dir>_*:!CVS:!thumbs.db:!picasa.ini:!*~:*.sfc:<dir>sfcompose"
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("japtpocket") {
                storeFile = releaseStoreFile
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            if (hasReleaseSigning) signingConfig = signingConfigs.getByName("japtpocket")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("japtpocket")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources.excludes += setOf(
            "/META-INF/{AL2.0,LGPL2.1}",
            "/META-INF/DEPENDENCIES",
            "/META-INF/*.kotlin_module",
            "/META-INF/*.version",
            "/META-INF/NOTICE*",
            "/META-INF/Glasmio-Capture-*",
            "/META-INF/glasmio/**",
            "/META-INF/androidx/**",
            "/META-INF/versions/**",
            "DebugProbesKt.bin",
            "kotlin-tooling-metadata.json",
        )
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_21)
    }
}

ksp {
    // 导出 Room schema 供后续编写/校验显式 Migration，禁止再使用破坏性回退清空本地课表。
    arg("room.schemaLocation", "$projectDir/schemas")
}

// 发布包绝不能静默回退到 Android 默认 debug 证书；缺少正式签名材料时直接失败。
tasks.configureEach {
    if (name == "packageRelease" || name == "assembleRelease" || name == "bundleRelease") {
        doFirst {
            if (!hasReleaseSigning) {
                throw GradleException("缺少发布签名材料：请在项目根目录配置 keystore.properties 与对应 .jks 文件")
            }
        }
    }
    // 兜底清除合并后的 assets/glasmio/sfcompose 71MB 离线矢量包（AGP mergeAssets 对 AAR 资产可能绕过 ignoreAssetsPattern）。
    if (name == "mergeDebugAssets" || name == "mergeReleaseAssets") {
        doLast {
            outputs.files.forEach { dir ->
                val sfDir = File(dir, "glasmio/sfcompose")
                if (sfDir.exists()) sfDir.deleteRecursively()
            }
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(libs.kotlinx.coroutines.android)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.glasmio.ui)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.tooling.preview)

    implementation(libs.material.color.utilities)

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.hilt.navigation.compose)

    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)

    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.security.crypto)
    // 顺丰极验 / 京东 JCAP / 拼多多官方验证页：仅用于隔离的 WebView 登录宿主。
    implementation("androidx.webkit:webkit:1.12.1")

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    // 超轻纯 Java 二维码解码 + CameraX（零 8MB MLKit native .so）
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.zxing.core)

    testImplementation(libs.junit)
    testImplementation(libs.mockk)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.kotest.property)
    // Android 单元测试里的 org.json 是空桩；用真实实现覆盖登录回调 JSON 解析的状态机测试。
    testImplementation("org.json:json:20240303")
}
