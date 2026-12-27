plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Properties

fun loadFnAuthxMaterial(): Pair<String, String> {
    val envKey = System.getenv("ANIBOX_FN_AUTHX_KEY")?.trim().orEmpty()
    val envSecret = System.getenv("ANIBOX_FN_AUTHX_SECRET")?.trim().orEmpty()
    if (envKey.isNotEmpty() && envSecret.isNotEmpty()) {
        return envKey to envSecret
    }
    val localFile = rootProject.file("../secrets/fn-authx.local")
    if (localFile.isFile) {
        val props = Properties()
        localFile.inputStream().use { props.load(it) }
        val k = props.getProperty("ANIBOX_FN_AUTHX_KEY")?.trim().orEmpty()
        val s = props.getProperty("ANIBOX_FN_AUTHX_SECRET")?.trim().orEmpty()
        if (k.isNotEmpty() && s.isNotEmpty()) {
            return k to s
        }
    }
    logger.warn("未注入飞牛签名材料（secrets/fn-authx.local 缺失），BuildConfig.FN_AUTHX_* 将为空")
    return "" to ""
}

val (fnAuthxKey, fnAuthxSecret) = loadFnAuthxMaterial()
val tmdbMirrorSecret: String = run {
    val env = System.getenv("FNTV_TMDB_SECRET")?.trim().orEmpty()
    if (env.isNotEmpty()) env else {
        val candidates = listOf(
            rootProject.file("../secrets/tmdb-mirror/.secret.local"),
            rootProject.file("../secrets/tmdb.local"),
        )
        val file = candidates.firstOrNull { it.isFile }
        val raw = file?.readText()?.trim().orEmpty()
        when {
            raw.isEmpty() -> ""
            raw.contains("=") -> {
                val props = Properties()
                raw.reader().use { props.load(it) }
                props.getProperty("FNTV_TMDB_SECRET")?.trim().orEmpty()
            }
            else -> raw
        }
    }
}
val (dandanplayAppId, dandanplayAppSecret) = run {
    val envId = System.getenv("DANDANPLAY_APP_ID")?.trim().orEmpty()
    val envSec = System.getenv("DANDANPLAY_APP_SECRET")?.trim().orEmpty()
    if (envId.isNotEmpty() && envSec.isNotEmpty()) {
        envId to envSec
    } else {
        val localFile = rootProject.file("../secrets/dandanplay.local")
        if (localFile.isFile) {
            val props = Properties()
            localFile.inputStream().use { props.load(it) }
            props.getProperty("DANDANPLAY_APP_ID")?.trim().orEmpty() to
                props.getProperty("DANDANPLAY_APP_SECRET")?.trim().orEmpty()
        } else {
            "" to ""
        }
    }
}
val bgmMirrorSecret: String = run {
    val env = System.getenv("FNTV_BGM_SECRET")?.trim().orEmpty()
    if (env.isNotEmpty()) env else {
        val candidates = listOf(
            rootProject.file("../secrets/bgm-mirror/.secret.local"),
            rootProject.file("../secrets/bgm.local"),
        )
        val file = candidates.firstOrNull { it.isFile }
        val raw = file?.readText()?.trim().orEmpty()
        when {
            raw.isEmpty() -> ""
            raw.startsWith("FNTV_BGM_SECRET=") || raw.contains("\nFNTV_BGM_SECRET=") -> {
                val props = Properties()
                raw.reader().use { props.load(it) }
                props.getProperty("FNTV_BGM_SECRET")?.trim().orEmpty()
            }
            else -> raw
        }
    }
}
fun String.asBuildConfigString(): String = "\"" + replace("\\", "\\\\").replace("\"", "\\\"") + "\""

val buildTimeStr: String = ZonedDateTime.now(ZoneId.systemDefault())
    .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))

/**
 * 独立于 versionName 的累计构建号（存储在 app-mobile/build-number.properties）：
 * 仅在执行 assemble/bundle 打包任务时自动 +1，避免 sync / compile 等动作误增。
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
    val isPackagingTask = gradle.startParameter.taskNames.any { raw ->
        val name = raw.substringAfterLast(':').lowercase()
        name.startsWith("assemble") || name.startsWith("bundle")
    }
    if (!isPackagingTask) return base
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
        versionName = "2.01"
        buildConfigField("String", "FN_AUTHX_KEY", fnAuthxKey.asBuildConfigString())
        buildConfigField("String", "FN_AUTHX_SECRET", fnAuthxSecret.asBuildConfigString())
        buildConfigField("String", "FNTV_TMDB_SECRET", tmdbMirrorSecret.asBuildConfigString())
        buildConfigField("String", "FNTV_BGM_SECRET", bgmMirrorSecret.asBuildConfigString())
        buildConfigField("String", "DANDANPLAY_APP_ID", dandanplayAppId.asBuildConfigString())
        buildConfigField("String", "DANDANPLAY_APP_SECRET", dandanplayAppSecret.asBuildConfigString())
        buildConfigField("String", "BUILD_TIME", buildTimeStr.asBuildConfigString())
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

    debugImplementation(libs.androidx.compose.ui.tooling)
}
