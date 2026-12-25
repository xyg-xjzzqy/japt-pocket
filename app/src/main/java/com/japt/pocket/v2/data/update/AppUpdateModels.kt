package com.japt.pocket.v2.data.update

import com.japt.pocket.v2.core.config.SchoolConfig
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.math.BigInteger
import java.util.Locale

data class UpdateSourceConfig(
    val githubRepo: String = SchoolConfig.UPDATE_GITHUB_REPO,
    val useGithubMirror: Boolean = true,
    val githubMirrorPrefix: String = SchoolConfig.UPDATE_GITHUB_MIRROR_PREFIX,
    val cloudDriveName: String = SchoolConfig.UPDATE_CLOUD_DRIVE_NAME,
    val cloudDriveUrl: String = SchoolConfig.UPDATE_CLOUD_DRIVE_URL,
    val cloudDriveCode: String = SchoolConfig.UPDATE_CLOUD_DRIVE_CODE,
) {
    val hasGithubRepo: Boolean get() = AppUpdateProtocol.normalizeGithubRepo(githubRepo) != null
    val hasCloudDrive: Boolean get() = AppUpdateProtocol.normalizeHttpUrl(cloudDriveUrl).isNotBlank()
}

data class GithubReleaseInfo(
    val tagName: String,
    val versionName: String,
    val title: String,
    val body: String,
    val publishedDate: String,
    val htmlUrl: String,
    val apkName: String?,
    val apkDownloadUrl: String?,
    val apkSizeBytes: Long,
    val isPrerelease: Boolean = false,
    /** GitHub Release API 提供的 SHA-256（格式 `sha256:<hex>`），缺省时仍需通过 APK 签名校验。 */
    val apkSha256: String? = null,
) {
    val hasApkAsset: Boolean get() = !apkDownloadUrl.isNullOrBlank()
}

data class UpdateCheckResult(
    val currentVersion: String,
    val release: GithubReleaseInfo,
    val hasNewVersion: Boolean,
    val checkedAtMillis: Long = System.currentTimeMillis(),
)

sealed interface ApkDownloadState {
    data object Idle : ApkDownloadState

    data class Downloading(
        val fileName: String,
        val downloadedBytes: Long,
        val totalBytes: Long,
    ) : ApkDownloadState {
        val progress: Float?
            get() = if (totalBytes > 0L) {
                (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
            } else {
                null
            }
    }

    data class Ready(
        val filePath: String,
        val fileName: String,
        val sizeBytes: Long,
    ) : ApkDownloadState

    data class Failed(val message: String) : ApkDownloadState
}

sealed interface ApkInstallLaunchResult {
    data object Launched : ApkInstallLaunchResult
    data object PermissionRequired : ApkInstallLaunchResult
    data class Failed(val message: String) : ApkInstallLaunchResult
}

sealed interface CloudDriveLaunchResult {
    data class Opened(val copiedCode: String?) : CloudDriveLaunchResult
    data object NotConfigured : CloudDriveLaunchResult
    data class Failed(val message: String) : CloudDriveLaunchResult
}

@Serializable
internal data class GithubReleaseDto(
    @SerialName("tag_name") val tagName: String = "",
    @SerialName("name") val name: String = "",
    @SerialName("body") val body: String = "",
    @SerialName("published_at") val publishedAt: String = "",
    @SerialName("html_url") val htmlUrl: String = "",
    @SerialName("prerelease") val prerelease: Boolean = false,
    @SerialName("assets") val assets: List<GithubAssetDto> = emptyList(),
)

@Serializable
internal data class GithubAssetDto(
    @SerialName("name") val name: String = "",
    @SerialName("browser_download_url") val browserDownloadUrl: String = "",
    @SerialName("size") val size: Long = 0L,
    @SerialName("content_type") val contentType: String = "",
    @SerialName("digest") val digest: String = "",
)

/**
 * 纯 Kotlin 更新协议与版本解析工具（零 Android 依赖，便于单元测试覆盖）。
 */
object AppUpdateProtocol {

    private val OWNER_SEGMENT_REGEX = Regex("^[A-Za-z0-9](?:[A-Za-z0-9-]{0,37}[A-Za-z0-9])?$")
    private val REPO_SEGMENT_REGEX = Regex("^[A-Za-z0-9._-]+$")
    private val NON_SAFE_FILE_CHAR_REGEX = Regex("[^A-Za-z0-9._-]")

    /**
     * 规范化 GitHub 仓库输入：支持 `owner/repo`、`owner/repo.git` 或完整 `https://github.com/owner/repo/...` 链接。
     */
    fun normalizeGithubRepo(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val lower = trimmed.lowercase(Locale.ROOT)
        val pathPart = when {
            "://" in trimmed -> {
                val afterScheme = when {
                    lower.startsWith("https://") -> trimmed.substring(8)
                    lower.startsWith("http://") -> trimmed.substring(7)
                    else -> return null
                }
                val afterWww = if (afterScheme.lowercase(Locale.ROOT).startsWith("www.")) {
                    afterScheme.substring(4)
                } else {
                    afterScheme
                }
                if (!afterWww.lowercase(Locale.ROOT).startsWith("github.com/")) return null
                afterWww.substring("github.com/".length)
            }
            lower.startsWith("www.github.com/") -> trimmed.substring("www.github.com/".length)
            lower.startsWith("github.com/") -> trimmed.substring("github.com/".length)
            else -> trimmed
        }.trim('/')

        val parts = pathPart.split('/').filter { it.isNotBlank() }
        if (parts.size < 2) return null
        val owner = parts[0]
        val repo = parts[1].removeSuffix(".git")
        if (repo == "." || repo == "..") return null
        if (!OWNER_SEGMENT_REGEX.matches(owner) || !REPO_SEGMENT_REGEX.matches(repo)) return null
        return "$owner/$repo"
    }

    /** 规范化外部 HTTP(S) 链接（缺省协议自动补全 https://，拒绝非 http/https 危险协议）。 */
    fun normalizeHttpUrl(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        // 未编码的空白/控制字符不是合法 URL 的一部分；尤其要拒绝混入 CR/LF 的“已带协议”链接，
        // 不能把原始控制字符继续传给下载器或外部打开组件。
        if (trimmed.any { it.isWhitespace() || it.isISOControl() }) return ""
        val lower = trimmed.lowercase(Locale.ROOT)
        return when {
            lower.startsWith("https://") || lower.startsWith("http://") -> trimmed
            "://" in trimmed -> ""
            '.' in trimmed && ' ' !in trimmed -> "https://$trimmed"
            else -> ""
        }
    }

    /** 规范化 GitHub 加速镜像前缀（例如 `https://gh-proxy.com/`）。 */
    fun normalizeMirrorPrefix(raw: String): String {
        val normalized = normalizeHttpUrl(raw)
        if (normalized.isEmpty()) return ""
        return if (normalized.endsWith("/") || normalized.endsWith("=")) normalized else "$normalized/"
    }

    /** 根据加速镜像开关构造最终 APK 下载地址。 */
    fun buildDownloadUrl(
        rawAssetUrl: String,
        useMirror: Boolean,
        mirrorPrefix: String,
    ): String {
        val cleanAsset = normalizeHttpUrl(rawAssetUrl)
        if (cleanAsset.isEmpty()) return ""
        if (!useMirror) return cleanAsset
        val prefix = normalizeMirrorPrefix(mirrorPrefix)
        if (prefix.isEmpty()) return cleanAsset
        if (cleanAsset.startsWith(prefix, ignoreCase = true)) return cleanAsset
        return "$prefix$cleanAsset"
    }

    /**
     * 语义化版本号对比：支持 `v2.1.0`、`2.0.10`、`2.1.0-rc1`、`2.1.0+12` 等格式。
     * 返回正数表示 remote 更新，0 表示相同，负数表示 remote 更旧。
     */
    fun compareSemVer(remoteVersion: String, localVersion: String): Int {
        val remote = parseSemVer(remoteVersion)
        val local = parseSemVer(localVersion)
        val maxLen = maxOf(remote.numbers.size, local.numbers.size)
        for (i in 0 until maxLen) {
            val r = remote.numbers.getOrElse(i) { BigInteger.ZERO }
            val l = local.numbers.getOrElse(i) { BigInteger.ZERO }
            if (r != l) return r.compareTo(l)
        }
        return when {
            remote.preRelease == local.preRelease -> 0
            remote.preRelease == null -> 1
            local.preRelease == null -> -1
            else -> comparePreRelease(remote.preRelease, local.preRelease)
        }
    }

    fun parseGithubRelease(
        rawJson: String,
        currentVersion: String,
        json: Json,
    ): Result<UpdateCheckResult> = runCatching {
        val dto = json.decodeFromString<GithubReleaseDto>(rawJson)
        val tag = dto.tagName.trim()
        require(tag.isNotBlank()) { "Release 缺少版本号标签（tag_name）" }
        val cleanVer = tag.removePrefix("v").removePrefix("V").trim()
        val bestApk = selectBestApkAsset(dto.assets)
        val publishedDate = dto.publishedAt.trim().take(10)
        val release = GithubReleaseInfo(
            tagName = tag,
            versionName = cleanVer.ifBlank { tag },
            title = dto.name.trim().ifBlank { tag },
            body = dto.body.trim(),
            publishedDate = publishedDate,
            htmlUrl = normalizeHttpUrl(dto.htmlUrl),
            apkName = bestApk?.name?.trim()?.takeIf { it.isNotBlank() },
            apkDownloadUrl = bestApk?.browserDownloadUrl?.let(::normalizeHttpUrl)?.takeIf { it.isNotBlank() },
            apkSizeBytes = bestApk?.size?.coerceAtLeast(0L) ?: 0L,
            isPrerelease = dto.prerelease,
            apkSha256 = bestApk?.digest?.trim()
                ?.takeIf { it.lowercase(Locale.ROOT).startsWith("sha256:") }
                ?.substringAfter(':')
                ?.trim()
                ?.takeIf { it.length == 64 && it.all { ch -> ch in '0'..'9' || ch in 'a'..'f' || ch in 'A'..'F' } }
                ?.lowercase(Locale.ROOT),
        )
        UpdateCheckResult(
            currentVersion = currentVersion,
            release = release,
            hasNewVersion = compareSemVer(release.versionName, currentVersion) > 0,
        )
    }

    fun sanitizeApkFileName(rawName: String?, tagName: String): String {
        val base = rawName?.trim().takeIf { !it.isNullOrBlank() }
            ?: "japt-pocket-$tagName.apk"
        val cleaned = base.replace(NON_SAFE_FILE_CHAR_REGEX, "_").trim('_').ifBlank { "japt_pocket_update" }
        return if (cleaned.endsWith(".apk", ignoreCase = true)) cleaned else "$cleaned.apk"
    }

    fun formatByteSize(bytes: Long): String {
        if (bytes <= 0L) return "未知大小"
        val kb = 1024.0
        val mb = kb * 1024.0
        return when {
            bytes < 1024L -> "$bytes B"
            bytes < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", bytes / kb)
            else -> String.format(Locale.US, "%.2f MB", bytes / mb)
        }
    }

    internal fun selectBestApkAsset(assets: List<GithubAssetDto>): GithubAssetDto? {
        val apkAssets = assets.filter { asset ->
            val name = asset.name.lowercase(Locale.ROOT)
            val url = asset.browserDownloadUrl
            url.isNotBlank() && (
                name.endsWith(".apk") ||
                    asset.contentType.equals("application/vnd.android.package-archive", ignoreCase = true)
                )
        }
        if (apkAssets.isEmpty()) return null
        return apkAssets.maxByOrNull { asset ->
            val lower = asset.name.lowercase(Locale.ROOT)
            var score = 0
            if ("release" in lower) score += 20
            if ("arm64" in lower || "v8a" in lower) score += 15
            if ("universal" in lower || "all" in lower) score += 10
            if ("debug" in lower) score -= 30
            if ("x86" in lower || "armeabi" in lower) score -= 10
            score
        }
    }

    private data class SemVer(
        val numbers: List<BigInteger>,
        val preRelease: String?,
    )

    private fun parseSemVer(raw: String): SemVer {
        val cleaned = raw.trim()
            .removePrefix("v")
            .removePrefix("V")
            .substringBefore('+')
            .trim()
        val corePart = cleaned.substringBefore('-')
        val prePart = if ('-' in cleaned) cleaned.substringAfter('-').trim().ifBlank { null } else null
        val nums = corePart.split('.').map { token ->
            val digits = token.takeWhile(Char::isDigit)
            if (digits.isNotEmpty()) BigInteger(digits) else BigInteger.ZERO
        }
        return SemVer(numbers = nums.ifEmpty { listOf(BigInteger.ZERO) }, preRelease = prePart)
    }

    private fun comparePreRelease(a: String, b: String): Int {
        val partsA = a.split('.', '-', '_')
        val partsB = b.split('.', '-', '_')
        val maxLen = maxOf(partsA.size, partsB.size)
        for (i in 0 until maxLen) {
            val pa = partsA.getOrNull(i) ?: return -1
            val pb = partsB.getOrNull(i) ?: return 1
            val na = pa.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }?.let(::BigInteger)
            val nb = pb.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }?.let(::BigInteger)
            val cmp = when {
                na != null && nb != null -> na.compareTo(nb)
                else -> pa.compareTo(pb, ignoreCase = true)
            }
            if (cmp != 0) return cmp
        }
        return 0
    }
}
