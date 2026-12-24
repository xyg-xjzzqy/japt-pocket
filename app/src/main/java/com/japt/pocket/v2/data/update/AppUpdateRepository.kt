package com.japt.pocket.v2.data.update

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import com.japt.pocket.v2.BuildConfig
import com.japt.pocket.v2.core.config.SchoolConfig
import com.japt.pocket.v2.core.network.WebHttp
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext

@Singleton
class AppUpdateRepository @Inject constructor(
    @ApplicationContext private val appContext: Context,
    @WebHttp private val webHttp: OkHttpClient,
    private val json: Json,
) {
    private val launchCheckConsumed = AtomicBoolean(false)
    // 设置页重试与启动更新弹窗共用单例仓库。串行化整个下载/替换流程，
    // 后到请求等待前一个结束后直接复用已通过校验的缓存包，避免互相删改同一文件。
    private val downloadMutex = Mutex()

    private val downloadHttp: OkHttpClient by lazy {
        webHttp.newBuilder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.SECONDS)
            .build()
    }

    /** App 内置更新源配置（无需用户手动填写）。 */
    fun builtInConfig(): UpdateSourceConfig = UpdateSourceConfig(
        githubRepo = SchoolConfig.UPDATE_GITHUB_REPO,
        useGithubMirror = SchoolConfig.UPDATE_GITHUB_MIRROR_PREFIX.isNotBlank(),
        githubMirrorPrefix = SchoolConfig.UPDATE_GITHUB_MIRROR_PREFIX,
        cloudDriveName = SchoolConfig.UPDATE_CLOUD_DRIVE_NAME,
        cloudDriveUrl = SchoolConfig.UPDATE_CLOUD_DRIVE_URL,
        cloudDriveCode = SchoolConfig.UPDATE_CLOUD_DRIVE_CODE,
    )

    /** 每次 App 冷启动仅触发一次自动检查（避免横竖屏切换或主题切换时重复弹窗）。 */
    fun consumeLaunchCheckSlot(): Boolean = launchCheckConsumed.compareAndSet(false, true)

    suspend fun checkGithubUpdate(): Result<UpdateCheckResult> = withContext(Dispatchers.IO) {
        val normalizedRepo = AppUpdateProtocol.normalizeGithubRepo(SchoolConfig.UPDATE_GITHUB_REPO)
            ?: return@withContext Result.failure(
                IllegalStateException("内置 GitHub 更新仓库未配置，请改用网盘更新"),
            )

        val apiUrl = "https://api.github.com/repos/$normalizedRepo/releases/latest"
        val request = Request.Builder()
            .url(apiUrl)
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", "JaptPocket/${BuildConfig.VERSION_NAME}")
            .get()
            .build()

        runCatching {
            webHttp.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                when (response.code) {
                    200 -> AppUpdateProtocol.parseGithubRelease(
                        rawJson = body,
                        currentVersion = BuildConfig.VERSION_NAME,
                        json = json,
                    ).getOrThrow()
                    404 -> throw IOException("GitHub 暂未发布正式版本，可先通过${SchoolConfig.UPDATE_CLOUD_DRIVE_NAME}获取")
                    403, 429 -> throw IOException("GitHub 检查频率受限，请稍后重试或改用${SchoolConfig.UPDATE_CLOUD_DRIVE_NAME}")
                    else -> throw IOException("GitHub 检查更新失败（HTTP ${response.code}），可改用${SchoolConfig.UPDATE_CLOUD_DRIVE_NAME}")
                }
            }
        }
    }

    fun findCachedApk(release: GithubReleaseInfo): File? {
        val fileName = AppUpdateProtocol.sanitizeApkFileName(release.apkName, release.tagName)
        val file = File(updatesDir(), fileName)
        if (!file.exists() || !file.isFile || file.length() <= 0L) return null
        val error = validateDownloadedApk(file, release)
        if (error != null) {
            file.delete()
            return null
        }
        return file
    }

    /**
     * 应用内流式下载 APK：优先走内置加速镜像，若镜像异常则自动静默回退直连 GitHub。
     */
    suspend fun downloadApk(
        release: GithubReleaseInfo,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit,
    ): Result<File> = downloadMutex.withLock {
        withContext(Dispatchers.IO) {
            findCachedApk(release)?.let { cached ->
                val size = cached.length()
                onProgress(size, size)
                return@withContext Result.success(cached)
            }
            val rawUrl = release.apkDownloadUrl
                ?: return@withContext Result.failure(
                    IllegalStateException("该版本未附带 APK 安装包，请改用${SchoolConfig.UPDATE_CLOUD_DRIVE_NAME}下载"),
                )

            val candidates = buildList {
                val mirrored = AppUpdateProtocol.buildDownloadUrl(
                    rawAssetUrl = rawUrl,
                    useMirror = true,
                    mirrorPrefix = SchoolConfig.UPDATE_GITHUB_MIRROR_PREFIX,
                )
                val direct = AppUpdateProtocol.normalizeHttpUrl(rawUrl)
                if (mirrored.isNotBlank() && mirrored != direct) add(mirrored)
                if (direct.isNotBlank()) add(direct)
            }
            if (candidates.isEmpty()) {
                return@withContext Result.failure(IllegalStateException("安装包下载地址无效"))
            }

            var lastError: Throwable? = null
            for (url in candidates) {
                coroutineContext.ensureActive()
                val attempt = downloadSingleCandidate(url, release, onProgress)
                if (attempt.isSuccess) return@withContext attempt
                lastError = attempt.exceptionOrNull()
            }
            Result.failure(
                lastError ?: IOException("安装包下载失败，建议改用${SchoolConfig.UPDATE_CLOUD_DRIVE_NAME}下载"),
            )
        }
    }

    private suspend fun downloadSingleCandidate(
        downloadUrl: String,
        release: GithubReleaseInfo,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit,
    ): Result<File> {
        val dir = updatesDir()
        val safeName = AppUpdateProtocol.sanitizeApkFileName(release.apkName, release.tagName)
        // 每次尝试独占一个临时文件，失败只清自己的临时文件，不碰其他任务/已完成安装包。
        val partFile = File.createTempFile("$safeName.", ".part", dir)
        val finalFile = File(dir, safeName)
        var published = false

        val request = Request.Builder()
            .url(downloadUrl)
            .header("Accept", "application/octet-stream, application/vnd.android.package-archive, */*")
            .header("User-Agent", "JaptPocket/${BuildConfig.VERSION_NAME}")
            .get()
            .build()

        val call = downloadHttp.newCall(request)
        return try {
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException("安装包下载失败（HTTP ${response.code}）")
                }
                val body = response.body ?: throw IOException("服务器未返回安装包内容")
                val expectedTotal = body.contentLength().takeIf { it > 0L } ?: release.apkSizeBytes
                var downloaded = 0L
                var lastEmitAt = 0L

                body.byteStream().use { input ->
                    FileOutputStream(partFile).use { output ->
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            coroutineContext.ensureActive()
                            val read = input.read(buffer)
                            if (read == -1) break
                            output.write(buffer, 0, read)
                            downloaded += read
                            val now = System.currentTimeMillis()
                            if (now - lastEmitAt >= 80L) {
                                lastEmitAt = now
                                onProgress(downloaded, expectedTotal)
                            }
                        }
                        output.flush()
                    }
                }
                onProgress(downloaded, expectedTotal.takeIf { it > 0L } ?: downloaded)

                if (downloaded <= 0L) {
                    throw IOException("安装包下载为空，正在尝试备用线路或请改用网盘下载")
                }
                val expectedSize = release.apkSizeBytes.takeIf { it > 0L }
                if (expectedSize != null && downloaded != expectedSize) {
                    throw IOException("安装包大小校验失败（期望 $expectedSize 字节，实际 $downloaded 字节）")
                }
                val expectedSha = release.apkSha256
                if (expectedSha != null && sha256Hex(partFile) != expectedSha) {
                    throw IOException("安装包 SHA-256 校验失败，已拒绝使用该文件")
                }

                if (finalFile.exists()) finalFile.delete()
                if (!partFile.renameTo(finalFile)) {
                    // 从 copyTo 开始 finalFile 就可能已部分落盘，失败时也要作为本次产物清掉。
                    published = true
                    partFile.copyTo(finalFile, overwrite = true)
                    partFile.delete()
                }
                published = true
                val validationError = validateDownloadedApk(finalFile, release)
                if (validationError != null) {
                    finalFile.delete()
                    throw IOException(validationError)
                }
                Result.success(finalFile)
            }
        } catch (t: Throwable) {
            call.cancel()
            partFile.delete()
            if (published) finalFile.delete()
            if (t is CancellationException) throw t
            Result.failure(t)
        }
    }

    suspend fun clearDownloadedApks() = downloadMutex.withLock {
        withContext(Dispatchers.IO) {
            cleanUpdateDirectory(updatesDir())
        }
    }

    fun installApk(context: Context, apkFile: File): ApkInstallLaunchResult {
        if (!apkFile.exists() || apkFile.length() <= 0L) {
            return ApkInstallLaunchResult.Failed("安装包文件不存在或已被清理，请重新下载")
        }
        val validationError = validateDownloadedApk(apkFile, null)
        if (validationError != null) {
            return ApkInstallLaunchResult.Failed(validationError)
        }
        if (!context.packageManager.canRequestPackageInstalls()) {
            return ApkInstallLaunchResult.PermissionRequired
        }
        return runCatching {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                apkFile,
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            ApkInstallLaunchResult.Launched
        }.getOrElse { err ->
            ApkInstallLaunchResult.Failed("无法调起系统安装器：${err.message ?: "请检查系统安装权限"}")
        }
    }

    fun openUnknownSourcesSettings(context: Context): Boolean = runCatching {
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}"),
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        true
    }.getOrDefault(false)

    fun openExternalUrl(context: Context, rawUrl: String): Boolean {
        val normalized = AppUpdateProtocol.normalizeHttpUrl(rawUrl)
        if (normalized.isBlank()) return false
        return runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(normalized)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    fun openCloudDrive(context: Context): CloudDriveLaunchResult {
        val config = builtInConfig()
        val normalizedUrl = AppUpdateProtocol.normalizeHttpUrl(config.cloudDriveUrl)
        if (normalizedUrl.isBlank()) return CloudDriveLaunchResult.NotConfigured
        val code = config.cloudDriveCode.trim().takeIf { it.isNotBlank() }
        if (code != null) {
            runCatching {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("网盘提取码", code))
            }
        }
        val opened = openExternalUrl(context, normalizedUrl)
        return if (opened) {
            CloudDriveLaunchResult.Opened(copiedCode = code)
        } else {
            CloudDriveLaunchResult.Failed("未找到可打开网盘链接的应用或浏览器")
        }
    }

    private fun updatesDir(): File = File(appContext.cacheDir, "updates").apply { mkdirs() }

    private fun cleanUpdateDirectory(dir: File) {
        dir.listFiles()?.forEach { child ->
            if (child.isFile) child.delete()
        }
    }

    private fun hasZipMagicHeader(file: File): Boolean = runCatching {
        file.inputStream().use { input ->
            val header = ByteArray(2)
            input.read(header) == 2 && header[0] == 0x50.toByte() && header[1] == 0x4B.toByte()
        }
    }.getOrDefault(false)

    /**
     * APK 不可只看 ZIP 头或大小：还必须能解析为同包名、同签名证书、版本确实更高的安装包。
     * 这样即使镜像或下载链路被替换，也无法诱导应用安装第三方 APK。
     */
    private fun validateDownloadedApk(file: File, release: GithubReleaseInfo?): String? {
        if (!file.isFile || file.length() <= 0L) return "安装包文件不存在或为空"
        if (!hasZipMagicHeader(file)) return "安装包格式校验失败，已拒绝使用该文件"
        if (release != null) {
            if (release.apkSizeBytes > 0L && file.length() != release.apkSizeBytes) {
                return "安装包大小与发布信息不一致，已拒绝使用该文件"
            }
            val expectedSha = release.apkSha256
            if (expectedSha != null && sha256Hex(file) != expectedSha) {
                return "安装包 SHA-256 校验失败，已拒绝使用该文件"
            }
        }
        return try {
            val pm = appContext.packageManager
            val archive = pm.getPackageArchiveInfo(file.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES)
                ?: return "无法解析安装包，已拒绝使用该文件"
            if (archive.packageName != appContext.packageName) {
                return "安装包包名与当前应用不一致，已拒绝安装"
            }
            @Suppress("DEPRECATION")
            val installed = pm.getPackageInfo(appContext.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            val archiveSigners = archive.signingInfo?.apkContentsSigners
                ?.map { sha256Hex(it.toByteArray()) }
                ?.toSet()
                .orEmpty()
            val installedSigners = buildSet {
                installed.signingInfo?.apkContentsSigners?.forEach { add(sha256Hex(it.toByteArray())) }
                @Suppress("DEPRECATION")
                installed.signingInfo?.signingCertificateHistory?.forEach { add(sha256Hex(it.toByteArray())) }
            }
            if (archiveSigners.isEmpty() || installedSigners.isEmpty() || archiveSigners.any { it !in installedSigners }) {
                return "安装包签名证书与当前应用不一致，已拒绝安装"
            }
            if (archive.longVersionCode <= installed.longVersionCode) {
                return "该安装包版本不高于当前已安装版本，无需安装"
            }
            null
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            "安装包完整性校验失败：${t.message ?: "无法读取安装包信息"}"
        }
    }

    private fun sha256Hex(file: File): String = file.inputStream().use { input ->
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            digest.update(buffer, 0, read)
        }
        digest.digest().joinToString("") { String.format(Locale.ROOT, "%02x", it) }
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { String.format(Locale.ROOT, "%02x", it) }
}
