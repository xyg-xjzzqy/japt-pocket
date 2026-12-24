package com.japt.pocket.v2.architecture

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/** 微内核只能认识自己的契约；业务插件不得反向依赖 UI、导航或装配根。 */
class MicroKernelArchitectureTest {

    private fun sourceRoot(): File {
        var directory: File? = File(System.getProperty("user.dir")!!).absoluteFile
        val candidates = listOf(
            "app/src/main/java/com/japt/pocket/v2",
            "src/main/java/com/japt/pocket/v2",
        )
        while (directory != null) {
            candidates.forEach { relative ->
                File(directory, relative).takeIf { it.isDirectory }?.let { return it }
            }
            directory = directory.parentFile
        }
        error("找不到应用源码根目录")
    }

    private fun importsUnder(root: File, relativeDir: String): List<Pair<String, String>> {
        val directory = File(root, relativeDir)
        assertTrue("缺少目录: $relativeDir", directory.isDirectory)
        return directory.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .flatMap { file ->
                file.readLines()
                    .mapNotNull { line ->
                        Regex("""^import\s+([A-Za-z0-9_.]+)""")
                            .find(line)?.groupValues?.get(1)
                            ?.let { file.name to it }
                    }
            }
            .toList()
    }

    @Test
    fun `kernel core stays independent from Android Hilt and business packages`() {
        val imports = importsUnder(sourceRoot(), "core/kernel")
        assertTrue("未扫描到微内核源码", imports.isNotEmpty())
        val violations = imports.filterNot { (_, imported) ->
            imported.startsWith("java.") ||
                imported.startsWith("kotlin.") ||
                imported.startsWith("kotlinx.coroutines.") ||
                imported.startsWith("com.japt.pocket.v2.core.kernel.")
        }
        assertTrue("core/kernel 只能依赖自身和 Kotlin/JVM 标准库：\n$violations", violations.isEmpty())
    }

    @Test
    fun `plugins only depend on kernel contracts and inward implementation layers`() {
        val imports = importsUnder(sourceRoot(), "plugins")
        val allowed = listOf(
            "com.japt.pocket.v2.core.kernel.",
            "com.japt.pocket.v2.domain.",
            "com.japt.pocket.v2.data.",
            "com.japt.pocket.v2.plugins.",
        )
        val violations = imports.filter { (_, imported) ->
            imported.startsWith("com.japt.pocket.v2.") && allowed.none(imported::startsWith)
        }
        assertTrue("业务插件只能依赖内核契约及向内层实现，不能反向引用 UI、DI 或平台入口：\n$violations", violations.isEmpty())
    }
}
