import org.gradle.api.Project
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Properties

/**
 * AniBox Android 双端（:app-mobile 与 :app-tv）共用密钥注入器（单一事实源）：
 * 统一从环境变量或仓库外围本地 secrets 凭据文件读取 6 项密钥并生成 BuildConfig 合法字面量，
 * 杜绝两端复制粘贴与漏注密钥隐患。
 */
object AniBoxSecrets {
    fun loadQuoted(rootProject: Project): Map<String, String> {
        val authxPair = run {
            val envKey = System.getenv("ANIBOX_FN_AUTHX_KEY")?.trim().orEmpty()
            val envSecret = System.getenv("ANIBOX_FN_AUTHX_SECRET")?.trim().orEmpty()
            if (envKey.isNotEmpty() && envSecret.isNotEmpty()) {
                envKey to envSecret
            } else {
                val localFile = rootProject.file("../secrets/fn-authx.local")
                if (localFile.isFile) {
                    val props = Properties()
                    localFile.inputStream().use { props.load(it) }
                    val k = props.getProperty("ANIBOX_FN_AUTHX_KEY")?.trim().orEmpty()
                    val s = props.getProperty("ANIBOX_FN_AUTHX_SECRET")?.trim().orEmpty()
                    if (k.isNotEmpty() && s.isNotEmpty()) k to s else "" to ""
                } else {
                    rootProject.logger.warn("未注入飞牛签名材料（secrets/fn-authx.local 缺失），BuildConfig.FN_AUTHX_* 将为空")
                    "" to ""
                }
            }
        }

        val tmdbSecret = run {
            val env = System.getenv("FNTV_TMDB_SECRET")?.trim().orEmpty()
            if (env.isNotEmpty()) env else {
                val file = listOf(
                    rootProject.file("../secrets/tmdb-mirror/.secret.local"),
                    rootProject.file("../secrets/tmdb.local"),
                ).firstOrNull { it.isFile }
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

        val bgmSecret = run {
            val env = System.getenv("FNTV_BGM_SECRET")?.trim().orEmpty()
            if (env.isNotEmpty()) env else {
                val file = listOf(
                    rootProject.file("../secrets/bgm-mirror/.secret.local"),
                    rootProject.file("../secrets/bgm.local"),
                ).firstOrNull { it.isFile }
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

        val ghSecret = run {
            val env = System.getenv("FNTV_GH_SECRET")?.trim().orEmpty()
            if (env.isNotEmpty()) env else {
                val file = listOf(
                    rootProject.file("../secrets/gh-mirror/.secret.local"),
                    rootProject.file("../secrets/gh.local"),
                ).firstOrNull { it.isFile }
                val raw = file?.readText()?.trim().orEmpty()
                when {
                    raw.isEmpty() -> ""
                    raw.contains("=") -> {
                        val props = Properties()
                        raw.reader().use { props.load(it) }
                        props.getProperty("FNTV_GH_SECRET")?.trim().orEmpty()
                    }
                    else -> raw
                }
            }
        }

        val dandanPair = run {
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

        val buildTime = ZonedDateTime.now(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))

        fun quote(value: String): String =
            "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

        return mapOf(
            "FN_AUTHX_KEY" to quote(authxPair.first),
            "FN_AUTHX_SECRET" to quote(authxPair.second),
            "FNTV_TMDB_SECRET" to quote(tmdbSecret),
            "FNTV_BGM_SECRET" to quote(bgmSecret),
            "FNTV_GH_SECRET" to quote(ghSecret),
            "DANDANPLAY_APP_ID" to quote(dandanPair.first),
            "DANDANPLAY_APP_SECRET" to quote(dandanPair.second),
            "BUILD_TIME" to quote(buildTime),
        )
    }
}
