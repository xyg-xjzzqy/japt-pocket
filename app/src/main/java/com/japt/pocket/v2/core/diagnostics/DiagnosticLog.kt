package com.japt.pocket.v2.core.diagnostics

import android.content.Context
import android.os.Build
import com.japt.pocket.v2.BuildConfig
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** 一条可写入导出文件的日志快照；内容只包含脱敏后的诊断信息。 */
data class DiagnosticLogExport(
    val fileName: String,
    val content: String,
    val lineCount: Int,
)

internal data class DiagnosticLogMetadata(
    val appVersion: String = "unknown",
    val versionCode: Long = 0L,
    val androidVersion: String = "unknown",
    val sdkInt: Int = 0,
    val device: String = "unknown",
)

private val LINE_TIME_FORMAT: DateTimeFormatter =
    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS", Locale.ROOT)

private val EXPORT_TIME_FORMAT: DateTimeFormatter =
    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.ROOT)

private val FILE_TIME_FORMAT: DateTimeFormatter =
    DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.ROOT)

/** 日志内容必须保持单行；去掉控制字符并限制长度，避免异常消息或第三方返回值破坏导出格式。 */
internal fun sanitizeDiagnosticMessage(raw: String, maxLength: Int): String {
    if (raw.isEmpty() || maxLength <= 0) return ""
    val singleLine = buildString {
        raw.forEach { ch ->
            when {
                ch == '\r' || ch == '\n' || ch == '\t' -> append(' ')
                ch.code >= 0x20 && ch.code != 0x7f -> append(ch)
            }
        }
    }.replace(Regex("\\s+"), " ").trim()
    if (singleLine.length <= maxLength) return singleLine
    return singleLine.take(maxLength - 1).trimEnd() + "…"
}

internal fun sanitizeDiagnosticCategory(raw: String): String =
    raw.filter { it.isLetterOrDigit() || it == '_' || it == '-' || it == '.' }
        .take(24)
        .ifBlank { "App" }

/**
 * 网络日志只保留主机、路径、状态码、耗时和异常类型。
 * 查询字符串可能携带票据，绝不记录；疑似长标识/令牌的路径段也替换为占位符。
 */
internal fun sanitizeDiagnosticPath(encodedPath: String): String {
    val pathOnly = encodedPath.substringBefore('?').substringBefore('#')
    if (pathOnly.isBlank()) return "/"
    return pathOnly.split('/').joinToString("/") { segment ->
        when {
            segment.isEmpty() -> ""
            segment.length >= 24 -> ":redacted"
            Regex("\\d{8,}").containsMatchIn(segment) -> ":redacted"
            else -> segment
        }
    }.ifBlank { "/" }
}

private fun formatLogLine(
    timestampMillis: Long,
    level: String,
    category: String,
    message: String,
    maxMessageLength: Int,
): String {
    val time = LINE_TIME_FORMAT.format(
        Instant.ofEpochMilli(timestampMillis).atZone(ZoneId.systemDefault()),
    )
    val safeCategory = sanitizeDiagnosticCategory(category)
    val safeMessage = sanitizeDiagnosticMessage(message, maxMessageLength)
    return "$time ${level.take(1).uppercase(Locale.ROOT)}/$safeCategory $safeMessage"
}

/**
 * 固定容量的环形日志缓冲区。JVM 单元测试直接验证裁剪边界，不依赖 Android 环境。
 */
internal class DiagnosticLogBuffer(
    private val maxEntries: Int = 500,
    private val maxChars: Int = 160_000,
    private val maxMessageLength: Int = 480,
) {
    private val lines = ArrayDeque<String>()
    private var totalChars = 0

    @Synchronized
    fun append(timestampMillis: Long, level: String, category: String, message: String): String {
        val line = formatLogLine(timestampMillis, level, category, message, maxMessageLength)
        addLine(line)
        return line
    }

    @Synchronized
    fun addStoredLine(line: String) {
        val trimmed = line.trimEnd('\r', '\n')
        if (trimmed.isNotBlank()) addLine(trimmed)
    }

    private fun addLine(line: String) {
        require(maxEntries > 0 && maxChars > 0) { "日志容量必须为正数" }
        lines.addLast(line)
        totalChars += line.length + 1
        while (lines.size > maxEntries || totalChars > maxChars) {
            if (lines.isEmpty()) break
            val removed = lines.removeFirst()
            totalChars -= removed.length + 1
        }
    }

    @Synchronized
    fun snapshot(): List<String> = lines.toList()

    @Synchronized
    fun clear() {
        lines.clear()
        totalChars = 0
    }
}

/**
 * 应用私有目录中的滚动日志。写入失败不影响主流程；超过上限时只保留缓冲区中最新的记录。
 */
internal class DiagnosticLogStore(
    private val file: File,
    private val buffer: DiagnosticLogBuffer = DiagnosticLogBuffer(),
    private val maxFileBytes: Long = 192L * 1024L,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /**
     * 日志读写全部在一个守护线程按提交顺序执行：冷启动、网络回调和界面线程只负责入队，
     * 不会为了初始化旧日志、mkdirs、append 或压缩而等待磁盘。导出前显式 [flush]。
     */
    private val writer = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "japt-diagnostics").apply { isDaemon = true }
    }

    init {
        writer.execute { load() }
    }

    fun info(category: String, message: String) {
        append("I", category, message)
    }

    fun warn(category: String, message: String) {
        append("W", category, message)
    }

    /** 等待已提交的日志落盘。仅用于导出/测试，不在 UI 高频路径调用。 */
    fun flush() {
        val done = java.util.concurrent.CountDownLatch(1)
        writer.execute { done.countDown() }
        done.await(2, TimeUnit.SECONDS)
    }

    fun snapshot(): List<String> {
        flush()
        return buffer.snapshot()
    }

    private fun append(level: String, category: String, message: String) {
        val timestamp = clock()
        writer.execute {
            val line = buffer.append(timestamp, level, category, message)
            persist(line)
        }
    }

    private fun persist(line: String) {
        try {
            file.parentFile?.let { parent -> if (!parent.exists()) parent.mkdirs() }
            file.appendText(line + "\n", Charsets.UTF_8)
            if (file.length() > maxFileBytes) compact()
        } catch (_: IOException) {
            // 磁盘已满或目录不可写时只保留内存日志，导出仍可继续。
        } catch (_: SecurityException) {
            // 不因诊断日志失败影响业务请求。
        }
    }

    private fun load() {
        if (!file.isFile) return
        try {
            file.forEachLine(Charsets.UTF_8) { line ->
                if (line.isNotBlank()) buffer.addStoredLine(line)
            }
        } catch (_: IOException) {
            // 日志文件损坏时从空缓冲区继续。
        } catch (_: SecurityException) {
            // 忽略不可读的旧日志。
        }
    }

    private fun compact() {
        val text = buffer.snapshot().joinToString(separator = "\n", postfix = "\n")
        val temp = File(file.parentFile, "${file.name}.tmp")
        temp.writeText(text, Charsets.UTF_8)
        try {
            Files.move(
                temp.toPath(),
                file.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (_: IOException) {
            temp.delete()
            file.writeText(text, Charsets.UTF_8)
        }
    }
}

internal fun buildDiagnosticLogExport(
    metadata: DiagnosticLogMetadata,
    entries: List<String>,
    exportedAtMillis: Long,
    zone: ZoneId = ZoneId.systemDefault(),
): DiagnosticLogExport {
    val time = EXPORT_TIME_FORMAT.format(Instant.ofEpochMilli(exportedAtMillis).atZone(zone))
    val fileName = "japt-pocket-log-${FILE_TIME_FORMAT.format(Instant.ofEpochMilli(exportedAtMillis).atZone(zone))}.txt"
    val content = buildString {
        appendLine("吉通 · 诊断日志")
        appendLine("导出时间：$time")
        appendLine("应用版本：${metadata.appVersion} (${metadata.versionCode})")
        appendLine("系统版本：Android ${metadata.androidVersion} (SDK ${metadata.sdkInt})")
        appendLine("设备：${sanitizeDiagnosticMessage(metadata.device, 80)}")
        appendLine("日志条数：${entries.size}")
        appendLine()
        appendLine("说明：仅记录应用启动与网络请求状态；不包含账号、密码、Cookie、验证码、")
        appendLine("      请求参数或响应正文。长路径段会以 :redacted 代替。")
        appendLine("------------------------------------------------------------")
        if (entries.isEmpty()) {
            appendLine("（暂无日志）")
        } else {
            entries.forEach { appendLine(it) }
        }
    }
    return DiagnosticLogExport(fileName = fileName, content = content, lineCount = entries.size)
}

/**
 * 应用内诊断日志入口。初始化前调用会安全地降级为不记录；导出仍会给出环境信息。
 */
object AppDiagnosticLog {

    @Volatile
    private var store: DiagnosticLogStore? = null

    @Volatile
    private var metadata = DiagnosticLogMetadata()

    fun initialize(context: Context) {
        if (store != null) return
        synchronized(this) {
            if (store != null) return
            metadata = DiagnosticLogMetadata(
                appVersion = BuildConfig.VERSION_NAME,
                versionCode = BuildConfig.VERSION_CODE.toLong(),
                androidVersion = Build.VERSION.RELEASE ?: "unknown",
                sdkInt = Build.VERSION.SDK_INT,
                device = listOf(Build.MANUFACTURER, Build.MODEL)
                    .filter { !it.isNullOrBlank() }
                    .joinToString(" "),
            )
            store = DiagnosticLogStore(
                file = File(context.filesDir, "diagnostics/app.log"),
            )
        }
    }

    fun info(category: String, message: String) {
        store?.info(category, message)
    }

    fun warn(category: String, message: String) {
        store?.warn(category, message)
    }

    fun createExport(nowMillis: Long = System.currentTimeMillis()): DiagnosticLogExport =
        buildDiagnosticLogExport(
            metadata = metadata,
            entries = store?.snapshot().orEmpty(),
            exportedAtMillis = nowMillis,
        )
}
