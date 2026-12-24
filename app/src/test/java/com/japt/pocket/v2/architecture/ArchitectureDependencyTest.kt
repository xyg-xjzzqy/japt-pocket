package com.japt.pocket.v2.architecture

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 防止分层边界在后续功能迭代中悄悄回退。
 *
 * 依赖方向：app/DI -> feature -> domain <- data -> core；
 * app/DI -> widgets -> data/domain/core；feature 与 widgets 只通过 data 端口协作。
 * feature 之间只有导航壳可以认识全部页面；data 子包保持单向无环。
 */
class ArchitectureDependencyTest {

    private data class SourceFile(
        val relativePath: String,
        val projectImports: List<String>,
        val aggappImports: List<String>,
        val moduleAnnotations: List<String>,
    ) {
        val layer: String get() = relativePath.substringBefore('/')
        val packagePath: String get() = relativePath.substringBeforeLast('/', "")
        val topLevelDataPackageNode: String?
            get() = packagePath.split('/').takeIf { it.size >= 2 && it[0] == "data" }?.let { "data/${it[1]}" }
        val featurePackage: String?
            get() = relativePath.split('/').takeIf { it.size >= 3 && it[0] == "feature" }?.get(1)
        val isInDi: Boolean get() = packagePath == "di" || packagePath.startsWith("di/")
    }

    @Test
    fun `core and domain only depend on their own layer`() {
        val violations = sources
            .filter { it.layer == "core" || it.layer == "domain" }
            .flatMap { source ->
                source.projectImports.mapNotNull { imported ->
                    val targetLayer = imported.substringBefore('.')
                    if (targetLayer != source.layer && imported != "BuildConfig") {
                        "${source.relativePath} -> $imported"
                    } else {
                        null
                    }
                }
            }

        assertTrue(
            "core/domain 只能依赖本层与外部库：\n${violations.joinToString("\n")}",
            violations.isEmpty(),
        )
    }

    @Test
    fun `data layer only depends on core domain and data`() {
        val allowedLayers = setOf("core", "domain", "data")
        val violations = sources
            .filter { it.layer == "data" }
            .flatMap { source ->
                source.projectImports.filter {
                    val target = it.substringBefore('.')
                    target !in allowedLayers && it != "BuildConfig"
                }.map { "${source.relativePath} -> $it" }
            }

        assertTrue(
            "data 只能依赖 core/domain/data，不得反向依赖 feature 或 DI：\n${violations.joinToString("\n")}",
            violations.isEmpty(),
        )
    }

    @Test
    fun `feature layer does not depend on platform adapters or composition root`() {
        val allowedLayers = setOf("core", "domain", "data", "feature")
        val violations = sources
            .filter { it.layer == "feature" }
            .flatMap { source ->
                source.projectImports.filter {
                    val target = it.substringBefore('.')
                    target !in allowedLayers && it !in GENERATED_SYMBOLS
                }.map { "${source.relativePath} -> $it" }
            }

        assertTrue(
            "feature 只能依赖 core/domain/data/feature；桌面组件等平台能力应通过 data 端口与 DI 接入：\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun `feature layer uses domain ports for migrated charging chat bus and train capabilities`() {
        val retiredAdapters = listOf(
            "data.charging.",
            "data.chat.",
            "data.bus.",
            "data.train.",
        )
        val violations = sources
            .filter { it.layer == "feature" }
            .flatMap { source ->
                source.projectImports
                    .filter { imported -> retiredAdapters.any(imported::startsWith) }
                    .map { "${source.relativePath} -> $it" }
            }

        assertTrue(
            "充电、聊天、公交和铁路页面须依赖 domain 端口与模型，不得重新引用 data 适配器：\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun `logistics view model encodes attachments through a pure domain port`() {
        val root = findSourceRoot()
        val viewModel = File(root, "feature/logistics/LogisticsViewModel.kt").readText()
        val forbidden = listOf(
            "import android.content.Context",
            "import android.graphics.",
            "import android.net.Uri",
            "import android.util.Base64",
            "contentResolver",
            "BitmapFactory",
        )
        assertTrue(
            "后勤 ViewModel 不得重新承担 Android 图片解码/Base64：${forbidden.filter(viewModel::contains)}",
            forbidden.none(viewModel::contains),
        )
        assertTrue(
            "后勤 ViewModel 应通过领域 AttachmentEncoder 上传附件",
            "import com.japt.pocket.v2.domain.logistics.AttachmentEncoder" in viewModel &&
                "attachmentEncoder.encode(uri)" in viewModel,
        )

        val port = File(root, "domain/logistics/AttachmentEncoder.kt").readText()
        assertTrue(
            "AttachmentEncoder 领域端口必须保持平台无关",
            "fun interface AttachmentEncoder" in port && "import android." !in port,
        )
        val adapter = File(root, "data/media/AndroidImageAttachmentEncoder.kt").readText()
        assertTrue(
            "Android 编码器应作为 data 层适配器实现领域端口",
            "class AndroidImageAttachmentEncoder" in adapter && ": AttachmentEncoder" in adapter,
        )
        val module = File(root, "di/MediaModule.kt").readText()
        assertTrue(
            "Hilt 装配根应把 Android 编码器绑定到 AttachmentEncoder",
            "bindAttachmentEncoder" in module && "MediaModule" in module,
        )
    }

    @Test
    fun `platform widgets only depend on inward layers and the platform sdk`() {
        val allowedLayers = setOf("core", "domain", "data", "widgets")
        val violations = sources
            .filter { it.layer == "widgets" }
            .flatMap { source ->
                source.projectImports.filter {
                    val target = it.substringBefore('.')
                    target !in allowedLayers && it !in GENERATED_SYMBOLS
                }.map { "${source.relativePath} -> $it" }
            }

        assertTrue(
            "widgets 只能依赖 core/domain/data/widgets，不能反向引用 feature、DI 或 MainActivity：\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun `feature packages are independent except for the navigation shell`() {
        val violations = sources
            .filter { it.layer == "feature" && it.featurePackage != null }
            .flatMap { source ->
                val owner = source.featurePackage!!
                if (owner == "navigation") return@flatMap emptyList<String>()
                source.projectImports.mapNotNull { imported ->
                    val parts = imported.split('.')
                    val target = if (parts.firstOrNull() == "feature") parts.getOrNull(1) else null
                    if (target != null && target != owner) {
                        "${source.relativePath} -> $imported"
                    } else {
                        null
                    }
                }
            }

        assertTrue(
            "功能包之间只能通过 domain/data/core 协作，不能互相 import：\n${violations.joinToString("\n")}",
            violations.isEmpty(),
        )
    }

    @Test
    fun `all packages containing data segment form an acyclic dependency graph`() {
        // 顶层 data/<子包> 继续按子包为节点；出现嵌套 data 包（例如 feature/parcel/data）时，
        // 把它所在的整个功能模块按实际包路径建节点，这样 data 与其上层 UI/状态包之间的环也会被检出。
        val nestedDataRoots = sources
            .map { it.packagePath }
            .filter { path -> "data" in path.split('/').drop(1) }
            .map { path ->
                val parts = path.split('/')
                parts.take(parts.indexOf("data")).joinToString("/")
            }
            .filter { it.isNotEmpty() }
            .distinct()

        val nodes = linkedSetOf<String>()
        sources.mapNotNullTo(nodes) { it.topLevelDataPackageNode }
        nestedDataRoots.forEach { root ->
            sources
                .filter { it.packagePath == root || it.packagePath.startsWith("$root/") }
                .mapTo(nodes) { it.packagePath }
        }
        val adjacency = nodes.associateWith { mutableSetOf<String>() }
        val nodesByDepth = nodes.sortedByDescending { it.length }

        sources.forEach { source ->
            val pkg = source.packagePath
            val owner = when {
                pkg.startsWith("data/") -> pkg.split('/').take(2).joinToString("/")
                else -> nestedDataRoots
                    .firstOrNull { pkg == it || pkg.startsWith("$it/") }
                    ?.let { pkg }
            } ?: return@forEach
            source.projectImports.forEach { imported ->
                val importPath = imported.replace('.', '/')
                val target = nodesByDepth.firstOrNull {
                    importPath == it || importPath.startsWith("$it/")
                } ?: return@forEach
                if (target != owner) adjacency.getValue(owner).add(target)
            }
        }

        assertTrue(
            "依赖扫描异常，未发现预期的 data 包与嵌套 data 包：$nodes",
            nodes.containsAll(
                listOf(
                    "data/auth",
                    "data/portal",
                    "data/swzx",
                    "data/library",
                    "data/logistics",
                    "feature/parcel/data",
                ),
            ),
        )

        val visited = mutableSetOf<String>()
        val visiting = linkedSetOf<String>()

        fun visit(node: String): String? {
            if (node in visiting) {
                val cycle = visiting.dropWhile { it != node } + node
                return cycle.joinToString(" -> ")
            }
            if (node in visited) return null
            visiting += node
            adjacency.getValue(node).sorted().forEach { target ->
                visit(target)?.let { return it }
            }
            visiting -= node
            visited += node
            return null
        }

        val cycle = nodes.sorted().firstNotNullOfOrNull { visit(it) }
        assertTrue("data 相关包之间出现循环依赖：$cycle", cycle == null)
    }

    @Test
    fun `japt layers only depend on allowed aggapp packages`() {
        fun allowed(source: SourceFile, imported: String): Boolean {
            val pkg = source.packagePath
            val isDataPackage = "data" in pkg.split('/')
            return when {
                source.isInDi -> true
                isDataPackage -> imported.startsWith("core.model.") ||
                    imported.startsWith("core.storage.") ||
                    imported.startsWith("platform.")
                source.layer in setOf("core", "domain", "feature", "widgets") ->
                    imported.startsWith("core.model.")
                else -> false
            }
        }

        val violations = sources.flatMap { source ->
            source.aggappImports
                .filterNot { allowed(source, it) }
                .map { "${source.relativePath} -> com.aggapp.$it" }
        }

        assertTrue(
            "仅 data 层可依赖 com.aggapp.platform.* 与 com.aggapp.core.storage.*；" +
                "feature/UI、domain、core、widgets 只能使用共享纯模型 com.aggapp.core.model.*，平台能力通过 data 端口与 DI 注入：\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun `aggapp core and platform keep inward dependencies and do not depend on japt`() {
        val violations = aggappSources.flatMap { source ->
            val aggappLayer = source.relativePath.substringBefore('/')
            val japtViolations = source.projectImports.map {
                "${source.relativePath} -> com.japt.pocket.v2.$it"
            }
            val aggappViolations = source.aggappImports.mapNotNull { imported ->
                val allowed = when (aggappLayer) {
                    "core" -> imported.startsWith("core.")
                    "platform" -> imported.startsWith("core.") || imported.startsWith("platform.")
                    else -> false
                }
                if (allowed) null else "${source.relativePath} -> com.aggapp.$imported"
            }
            japtViolations + aggappViolations
        }

        assertTrue(
            "com.aggapp.core 不得依赖 platform 或业务层；com.aggapp.platform 只能依赖 aggapp core/platform，且不得反向依赖 japt：\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
        assertTrue(
            "依赖扫描异常，未发现预期的 aggapp core/platform 源码",
            aggappSources.any { it.relativePath.startsWith("core/model/") } &&
                aggappSources.any { it.relativePath.startsWith("platform/") },
        )
    }

    @Test
    fun `Module and InstallIn annotations only appear in di`() {
        val annotated = (sources + aggappSources).filter { it.moduleAnnotations.isNotEmpty() }
        val violations = annotated
            .filterNot { it.isInDi }
            .map { "${it.relativePath}: ${it.moduleAnnotations.joinToString()}" }

        assertTrue(
            "除 di 层外禁止使用 @Module/@InstallIn，框架装配统一放到 di：\n" +
                violations.joinToString("\n"),
            violations.isEmpty(),
        )
        assertTrue(
            "依赖扫描异常，di 下未发现 @Module 注解",
            annotated.any { it.isInDi && it.moduleAnnotations.any { annotation -> annotation.endsWith("Module") } },
        )
        assertTrue(
            "依赖扫描异常，di 下未发现 @InstallIn 注解",
            annotated.any { it.isInDi && it.moduleAnnotations.any { annotation -> annotation.endsWith("InstallIn") } },
        )
    }

    @Test
    fun `composition root is not left under core`() {
        val misplaced = sources.filter { it.relativePath.startsWith("core/di/") }
        assertTrue(
            "DI 装配根应位于 app 根包的 di/，不能放在 core：${misplaced.map { it.relativePath }}",
            misplaced.isEmpty(),
        )
    }

    private fun importedPathOf(line: String): String? =
        IMPORT_PATTERN.matchEntire(line.trim())?.groupValues?.get(1)

    /**
     * 去掉 Kotlin 注释、字符串与字符字面量，避免文档/文案里提到的 `@Module` 等字样造成误报。
     * 只需保留注解所在的代码结构，因此不需要完整的 Kotlin 词法分析器。
     */
    private fun stripCommentsAndStrings(source: String): String {
        val out = StringBuilder(source.length)
        var i = 0
        while (i < source.length) {
            val c = source[i]
            when {
                c == '/' && i + 1 < source.length && source[i + 1] == '/' -> {
                    i += 2
                    while (i < source.length && source[i] != '\n') i++
                }
                c == '/' && i + 1 < source.length && source[i + 1] == '*' -> {
                    var depth = 1
                    i += 2
                    while (i < source.length && depth > 0) {
                        if (source[i] == '/' && i + 1 < source.length && source[i + 1] == '*') {
                            depth++
                            i += 2
                        } else if (source[i] == '*' && i + 1 < source.length && source[i + 1] == '/') {
                            depth--
                            i += 2
                        } else {
                            if (source[i] == '\n') out.append('\n')
                            i++
                        }
                    }
                }
                c == '"' -> {
                    if (i + 2 < source.length && source[i + 1] == '"' && source[i + 2] == '"') {
                        i += 3
                        while (i + 2 < source.length &&
                            !(source[i] == '"' && source[i + 1] == '"' && source[i + 2] == '"')
                        ) {
                            if (source[i] == '\n') out.append('\n')
                            i++
                        }
                        i = minOf(source.length, i + 3)
                    } else {
                        i++
                        while (i < source.length && source[i] != '"' && source[i] != '\n') {
                            if (source[i] == '\\' && i + 1 < source.length) i += 2 else i++
                        }
                        if (i < source.length && source[i] == '"') i++
                    }
                    out.append(' ')
                }
                c == '\'' -> {
                    i++
                    while (i < source.length && source[i] != '\'' && source[i] != '\n') {
                        if (source[i] == '\\' && i + 1 < source.length) i += 2 else i++
                    }
                    if (i < source.length && source[i] == '\'') i++
                    out.append(' ')
                }
                else -> {
                    out.append(c)
                    i++
                }
            }
        }
        return out.toString()
    }

    private fun scanSources(root: File): List<SourceFile> {
        return root.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .sortedBy { it.path }
            .map { file ->
                val relative = file.relativeTo(root).path.replace('\\', '/')
                val rawImports = file.readLines().mapNotNull(::importedPathOf).distinct()
                val projectImports = rawImports
                    .filter { it.startsWith(PROJECT_PREFIX) }
                    .map { it.removePrefix(PROJECT_PREFIX) }
                val aggappImports = rawImports
                    .filter { it.startsWith(AGGAPP_PREFIX) }
                    .map { it.removePrefix(AGGAPP_PREFIX) }
                val annotations = MODULE_ANNOTATION_PATTERN
                    .findAll(stripCommentsAndStrings(file.readText()))
                    .map { it.value }
                    .distinct()
                    .toList()
                SourceFile(relative, projectImports, aggappImports, annotations)
            }
            .toList()
    }

    private val sources: List<SourceFile> by lazy {
        scanSources(findSourceRoot())
    }

    private val aggappSources: List<SourceFile> by lazy {
        val root = File(findSourceRoot(), "../../../aggapp").canonicalFile
        check(root.isDirectory) { "找不到 aggapp 源码根目录：$root" }
        scanSources(root)
    }

    private fun findSourceRoot(): File {
        var directory: File? = File(System.getProperty("user.dir")!!).absoluteFile
        val candidates = listOf(
            "app/src/main/java/com/japt/pocket/v2",
            "src/main/java/com/japt/pocket/v2",
        )
        while (directory != null) {
            candidates.forEach { relative ->
                val candidate = File(directory, relative)
                if (candidate.isDirectory) return candidate
            }
            directory = directory.parentFile
        }
        error("找不到应用源码根目录，user.dir=${System.getProperty("user.dir")}")
    }

    private companion object {
        const val PROJECT_PREFIX = "com.japt.pocket.v2."
        const val AGGAPP_PREFIX = "com.aggapp."
        val GENERATED_SYMBOLS = setOf("BuildConfig", "R")
        val IMPORT_PATTERN = Regex("""^import\s+([A-Za-z0-9_.*]+)""")
        val MODULE_ANNOTATION_PATTERN = Regex("""@(?:[A-Za-z_][A-Za-z0-9_]*\.)*(?:Module|InstallIn)\b""")
    }
}
