package com.japt.pocket.v2.domain.controlplane

import com.japt.pocket.v2.data.controlplane.ControlPlaneJsonCodec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 跨平台黄金契约一致性测试（纯 JVM）：
 * 直接消费仓库根级 `contracts/fixtures/control-plane-golden.json` 与
 * `contracts/remote-config/control-plane.v1.json`，确保 Android 端、服务端和 iOS 端对
 * 状态降级、版本门槛与 HTTPS 白名单的语义保持 100% 字节级一致。
 */
class ControlPlaneContractTest {

    private val json = Json { ignoreUnknownKeys = true }

    private fun findRepoRoot(): File {
        var dir: File? = File(System.getProperty("user.dir")!!).absoluteFile
        while (dir != null) {
            if (File(dir, "contracts/fixtures/control-plane-golden.json").isFile) return dir
            dir = dir.parentFile
        }
        error("找不到仓库根级 contracts 目录")
    }

    @Test
    fun goldenEffectiveStatusVectorsMatchEvaluator() {
        val fixtureFile = File(findRepoRoot(), "contracts/fixtures/control-plane-golden.json")
        val root = json.parseToJsonElement(fixtureFile.readText()).jsonObject
        val cases = root.getValue("effectiveStatusCases").jsonArray
        assertTrue("黄金夹具至少应包含 7 条状态用例", cases.size >= 7)

        for (element in cases) {
            val obj = element.jsonObject
            val name = obj.getValue("name").jsonPrimitive.content
            val actual = ControlPlaneEvaluator.evaluateEffectiveStatus(
                moduleStatus = obj.getValue("moduleStatus").jsonPrimitive.content,
                minVersion = obj.getValue("minVersion").jsonPrimitive.int,
                clientVersion = obj.getValue("clientVersion").jsonPrimitive.int,
                hasFallback = obj.getValue("hasFallback").jsonPrimitive.boolean,
            )
            assertEquals(
                "[$name] effectiveStatus 不匹配",
                obj.getValue("expectedStatus").jsonPrimitive.content,
                actual.effectiveStatus.wireValue,
            )
            assertEquals(
                "[$name] allowNativeWrite 不匹配",
                obj.getValue("allowNativeWrite").jsonPrimitive.boolean,
                actual.allowNativeWrite,
            )
        }
    }

    @Test
    fun goldenEndpointAllowlistVectorsMatchEvaluator() {
        val fixtureFile = File(findRepoRoot(), "contracts/fixtures/control-plane-golden.json")
        val root = json.parseToJsonElement(fixtureFile.readText()).jsonObject
        val cases = root.getValue("endpointAllowlistCases").jsonArray
        assertTrue("黄金夹具至少应包含 6 条域名白名单用例", cases.size >= 6)

        for (element in cases) {
            val obj = element.jsonObject
            val name = obj.getValue("name").jsonPrimitive.content
            val url = obj.getValue("url").jsonPrimitive.content
            val allowedHosts = obj.getValue("allowedHosts").jsonArray.map { it.jsonPrimitive.content }
            val expected = obj.getValue("expectedAllowed").jsonPrimitive.boolean

            assertEquals(
                "[$name] endpoint allowlist 判定不匹配",
                expected,
                ControlPlaneEvaluator.isEndpointUrlAllowed(url, allowedHosts),
            )
        }
    }

    @Test
    fun bundledAssetMatchesContractManifestAndRegistry() {
        val repoRoot = findRepoRoot()
        val contractFile = File(repoRoot, "contracts/remote-config/control-plane.v1.json")
        val bundledFile = File(repoRoot, "app/src/main/assets/control-plane.v1.json")

        assertTrue("缺少内置基线资产 app/src/main/assets/control-plane.v1.json", bundledFile.isFile)
        val contractRaw = contractFile.readText().replace("\r\n", "\n")
        val bundledRaw = bundledFile.readText().replace("\r\n", "\n")
        assertEquals(
            "Android 内置 control-plane.v1.json 必须与仓库 contracts/remote-config/control-plane.v1.json 保持一致",
            contractRaw,
            bundledRaw,
        )

        val manifest = ControlPlaneJsonCodec.decodeOrNull(contractRaw, baseline = null)
        assertNotNull("默认契约 JSON 解析失败", manifest)
        manifest!!
        assertEquals(1, manifest.schemaVersion)
        assertTrue("revision 不应为空", manifest.revision.matches(Regex("^[a-f0-9]{8,64}$")))
        assertEquals(18, manifest.modules.size)

        val registry = ModuleManifestRegistry()
        assertEquals(
            "ModuleManifestRegistry 必须与契约中的 18 个模块 ID 一一对应",
            manifest.modules.keys,
            registry.descriptors.map { it.id }.toSet(),
        )

        // 验证契约中的每个默认端点均满足自身 allowedHosts。
        for ((modId, mod) in manifest.modules) {
            for ((key, url) in mod.endpoints) {
                assertTrue(
                    "默认端点 $modId.$key=$url 违反 allowedHosts=${mod.allowedHosts}",
                    ControlPlaneEvaluator.isEndpointUrlAllowed(url, mod.allowedHosts),
                )
            }
        }
    }
}
