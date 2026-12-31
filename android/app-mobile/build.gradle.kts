plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

import java.util.Properties

val aniboxSecrets = AniBoxSecrets.loadQuoted(rootProject)

/**
 * 独立于 versionName 的累计构建号（存储在 app-mobile/build-number.properties）：
 * 仅在明确针对 :app-mobile（或无模块前缀全局）执行 assemble/bundle 打包任务时自动 +1，
 * 避免仅构建 :app-tv 或 sync / compile 时误增手机端构建号。
 */
fun resolveAutoBuildNumber(): Int {
    val file = project.file("build-number.properties")
    val props = Properties()
    val base = if (file.isFile) {
        file.inputStream().use { props.load(it) }
        props.getProperty("BUILD_NUMBER")?.trim()?.toIntOrNull()?.coerceAtLeast(1) ?: 28
    } else {
        28
    }
    val isMobilePackagingTask = gradle.startParameter.taskNames.any { raw ->
        val norm = raw.trim().lowercase()
        val taskName = norm.substringAfterLast(':')
        val targetsMobile = !norm.contains(':') || norm.startsWith(":app-mobile:") || norm.startsWith("app-mobile:")
        targetsMobile && (taskName.startsWith("assemble") || taskName.startsWith("bundle"))
    }
    if (!isMobilePackagingTask) return base
    val next = base + 1
    file.writeText(
        "# 独立于 versionName 的累计构建号：每次执行 assemble/bundle 打包任务自动 +1\n" +
            "BUILD_NUMBER=$next\n",
        Charsets.UTF_8,
    )
    logger.lifecycle("[AniBox] 自动递增 Build 号：$base -> $next")
    return next
}

val autoBuildNumber: Int = resolveAutoBuildNumber()

android {
    namespace = "com.anibox.mobile"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.anibox.mobile"
        minSdk = 26
        targetSdk = 35
        versionCode = autoBuildNumber
        versionName = "2.20"
        aniboxSecrets.forEach { (k, quotedVal) ->
            buildConfigField("String", k, quotedVal)
        }
    }

    buildTypes {
        debug {
            ndk {
                abiFilters += listOf("arm64-v8a", "x86_64")
            }
        }
        release {
            isMinifyEnabled = false
            ndk {
                abiFilters += listOf("arm64-v8a")
            }
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }
}

dependencies {
    implementation(project(":core-model"))
    implementation(project(":core-network"))
    implementation(project(":core-danmaku"))
    implementation(project(":core-player"))
    implementation(project(":core-tvbox"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.okhttp)
    implementation(libs.zxing.core)
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    // TVBox / CatVod spider.jar 宿主标准公共库（避免插件后台线程缺类崩溃）
    implementation("com.google.code.gson:gson:2.11.0")
    implementation("org.jsoup:jsoup:1.18.1")
    coreLibraryDesugaring(libs.desugar.jdk.libs)

    testImplementation(libs.junit)
    debugImplementation(libs.androidx.compose.ui.tooling)
}
