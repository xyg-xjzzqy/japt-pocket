package com.japt.pocket.v2

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 分层架构边界守护测试（纯 JVM）：
 * 静态扫描应用源码导入图，固化「core ← domain ← data ← feature/plugins/widgets，仅在 di 装配根合流」的分层契约，
 * 防止表现层重新穿透到 Room/EncryptedCacheStore 或底层 HTTP Client，并确保 data 子包无环。
 */
class ArchitectureBoundaryTest {

    private val internalImportRegex = Regex("""^\s*import\s+com\.japt\.pocket\.v2\.([A-Za-z0-9_.]+)""")
    private val externalImportRegex = Regex("""^\s*import\s+([A-Za-z0-9_.]+)""")
    private val excludedFiles = setOf("CasCaptchaDecoder.kt", "CasCaptchaSolver.kt")

    @Test
    fun coreLayerNeverDependsOnUpperLayers() {
        val forbidden = setOf("domain", "data", "feature", "di", "plugins", "widgets")
        val offenders = collectInternalViolations("core") { _, dstLayer, _, _ -> dstLayer in forbidden }
        assertTrue("core 层不能反向依赖上层包：$offenders", offenders.isEmpty())
    }

    @Test
    fun domainLayerRemainsPureAndIndependentOfDataOrFramework() {
        val root = findSourceRoot()
        val forbiddenLayers = setOf("data", "feature", "di", "plugins", "widgets")
        val forbiddenPrefixes = listOf("android.", "okhttp3.", "androidx.room.", "dagger.", "javax.inject.")
        val offenders = mutableListOf<String>()

        sourceFilesUnder(root, "domain").forEach { file ->
            val rel = file.relativeTo(root).path.replace('\\', '/')
            file.readLines().forEach { line ->
                internalImportRegex.find(line)?.let { m ->
                    val imp = m.groupValues[1]
                    val dstLayer = imp.substringBefore('.')
                    if (dstLayer in forbiddenLayers) offenders += "$rel -> $imp"
                }
                externalImportRegex.find(line)?.let { m ->
                    val imp = m.groupValues[1]
                    if (forbiddenPrefixes.any { imp.startsWith(it) }) offenders += "$rel -> $imp"
                }
            }
        }
        assertTrue("domain 层必须保持纯领域模型与端口契约：$offenders", offenders.isEmpty())
    }

    @Test
    fun dataLayerNeverDependsOnPresentationOrPlatformAdapters() {
        val forbidden = setOf("feature", "di", "widgets")
        val offenders = collectInternalViolations("data") { _, dstLayer, _, _ -> dstLayer in forbidden }
        assertTrue("data 层不能依赖 feature / di / widgets：$offenders", offenders.isEmpty())
    }

    @Test
    fun authLayerDoesNotCoupleToWidgetPackage() {
        val offenders = collectInternalViolations("data/auth") { _, dstLayer, dstSub, _ ->
            dstLayer == "data" && dstSub == "data.widget"
        }
        assertTrue("data.auth 必须通过 domain.auth.AccountChangeGuard 解耦，不得直接依赖 data.widget：$offenders", offenders.isEmpty())
    }

    @Test
    fun dataSubpackagesFormAcyclicGraph() {
        val root = findSourceRoot()
        val graph = mutableMapOf<String, MutableSet<String>>()
        sourceFilesUnder(root, "data").forEach { file ->
            val rel = file.relativeTo(root).path.replace('\\', '/')
            val parts = rel.split('/')
            if (parts.size < 3) return@forEach
            val srcSub = "data.${parts[1]}"
            graph.getOrPut(srcSub) { mutableSetOf() }
            file.readLines().forEach { line ->
                internalImportRegex.find(line)?.let { m ->
                    val segs = m.groupValues[1].split('.')
                    if (segs.size >= 3 && segs[0] == "data" && segs[1].first().isLowerCase()) {
                        val dstSub = "data.${segs[1]}"
                        if (dstSub != srcSub) graph.getOrPut(srcSub) { mutableSetOf() }.add(dstSub)
                    }
                }
            }
        }

        val state = mutableMapOf<String, Int>() // 0=unvisited, 1=visiting, 2=visited
        val stack = ArrayDeque<String>()
        val cycles = mutableListOf<String>()

        fun dfs(node: String) {
            state[node] = 1
            stack.addLast(node)
            graph[node].orEmpty().sorted().forEach { next ->
                when (state[next] ?: 0) {
                    0 -> dfs(next)
                    1 -> {
                        val startIdx = stack.indexOf(next)
                        val cyclePath = stack.drop(startIdx) + next
                        cycles += cyclePath.joinToString(" -> ")
                    }
                }
            }
            stack.removeLast()
            state[node] = 2
        }

        graph.keys.sorted().forEach { node ->
            if ((state[node] ?: 0) == 0) dfs(node)
        }
        assertTrue("data 子包存在循环依赖：$cycles", cycles.isEmpty())
    }

    @Test
    fun featureLayerDoesNotBypassRepositoriesToDbOrHttpClients() {
        val root = findSourceRoot()
        val offenders = mutableListOf<String>()
        sourceFilesUnder(root, "feature").forEach { file ->
            val rel = file.relativeTo(root).path.replace('\\', '/')
            file.readLines().forEach { line ->
                internalImportRegex.find(line)?.let { m ->
                    val imp = m.groupValues[1]
                    val segs = imp.split('.')
                    val leaf = segs.last()
                    if (segs.size >= 2 && segs[0] == "data" && segs[1] == "db") {
                        offenders += "$rel -> $imp (禁止表现层直接依赖 data.db)"
                    }
                    if (segs.size >= 2 && segs[0] == "data" && leaf.endsWith("Client")) {
                        offenders += "$rel -> $imp (禁止表现层绕过 Repository 直接依赖底层 Client)"
                    }
                }
                externalImportRegex.find(line)?.let { m ->
                    val imp = m.groupValues[1]
                    if (imp.startsWith("okhttp3.") || imp.startsWith("androidx.room.")) {
                        offenders += "$rel -> $imp (禁止表现层直接依赖网络/数据库框架)"
                    }
                }
            }
        }
        assertTrue("表现层绕过仓库层直接访问底层实现：$offenders", offenders.isEmpty())
    }

    @Test
    fun featuresStayIsolatedExceptNavigationCompositionRoot() {
        val root = findSourceRoot()
        val offenders = mutableListOf<String>()
        sourceFilesUnder(root, "feature").forEach { file ->
            val rel = file.relativeTo(root).path.replace('\\', '/')
            val parts = rel.split('/')
            if (parts.size < 3) return@forEach
            val srcFeature = parts[1]
            if (srcFeature == "navigation") return@forEach
            file.readLines().forEach { line ->
                internalImportRegex.find(line)?.let { m ->
                    val segs = m.groupValues[1].split('.')
                    if (segs.size >= 3 && segs[0] == "feature" && segs[1] != srcFeature) {
                        offenders += "$rel -> ${m.groupValues[1]}"
                    }
                }
            }
        }
        assertTrue("除 navigation 装配入口外，业务 feature 之间禁止横向互相耦合：$offenders", offenders.isEmpty())
    }

    @Test
    fun widgetsNeverDependOnFeaturesOrDi() {
        val forbidden = setOf("feature", "di")
        val offenders = collectInternalViolations("widgets") { _, dstLayer, _, _ -> dstLayer in forbidden }
        assertTrue("widgets 平台适配器不得依赖 feature 或 di：$offenders", offenders.isEmpty())
    }

    private fun collectInternalViolations(
        subPath: String,
        predicate: (relPath: String, dstLayer: String, dstSub: String, fullImp: String) -> Boolean,
    ): List<String> {
        val root = findSourceRoot()
        val offenders = mutableListOf<String>()
        sourceFilesUnder(root, subPath).forEach { file ->
            val rel = file.relativeTo(root).path.replace('\\', '/')
            file.readLines().forEach { line ->
                internalImportRegex.find(line)?.let { m ->
                    val imp = m.groupValues[1]
                    val segs = imp.split('.')
                    val dstLayer = segs.first()
                    val dstSub = if (segs.size >= 2 && segs[1].first().isLowerCase()) {
                        "${segs[0]}.${segs[1]}"
                    } else {
                        dstLayer
                    }
                    if (predicate(rel, dstLayer, dstSub, imp)) {
                        offenders += "$rel -> $imp"
                    }
                }
            }
        }
        return offenders
    }

    private fun sourceFilesUnder(root: File, subPath: String): Sequence<File> {
        val dir = File(root, subPath)
        if (!dir.isDirectory) return emptySequence()
        return dir.walkTopDown().filter { it.isFile && it.extension == "kt" && it.name !in excludedFiles }
    }

    private fun findSourceRoot(): File {
        var directory: File? = File(System.getProperty("user.dir")!!).absoluteFile
        while (directory != null) {
            val candidate = File(directory, "app/src/main/java/com/japt/pocket/v2")
            if (candidate.isDirectory) return candidate
            directory = directory.parentFile
        }
        error("找不到应用源码根目录")
    }
}
