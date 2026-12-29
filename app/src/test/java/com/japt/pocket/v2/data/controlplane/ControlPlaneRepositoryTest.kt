package com.japt.pocket.v2.data.controlplane

import com.aggapp.core.model.Platform
import com.japt.pocket.v2.core.kernel.MicroKernel
import com.japt.pocket.v2.data.chat.ControlPlaneRawResponse
import com.japt.pocket.v2.domain.controlplane.ControlPlaneModuleIds
import com.japt.pocket.v2.domain.controlplane.ControlPlaneModuleStatus
import com.japt.pocket.v2.domain.controlplane.ModuleWriteBlockedException
import com.japt.pocket.v2.domain.parcel.ParcelErrorKind
import com.japt.pocket.v2.domain.parcel.ParcelResult
import com.japt.pocket.v2.feature.parcel.FakeAdapter
import com.japt.pocket.v2.feature.parcel.data.ParcelRepository
import com.japt.pocket.v2.feature.parcel.testCredential
import com.japt.pocket.v2.plugins.ControlPlanePlugin
import com.japt.pocket.v2.plugins.FeatureCapabilities
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException

class ControlPlaneRepositoryTest {

    private class InMemoryCacheStore(
        var json: String? = null,
        var etag: String? = null,
    ) : ControlPlaneCacheStore {
        var writeCount = 0
        override fun readManifestJson(): String? = json
        override fun readEtag(): String? = etag
        override fun write(manifestJson: String, etag: String?) {
            writeCount++
            this.json = manifestJson
            this.etag = etag
        }
    }

    private fun bundledContractJson(): String {
        var dir: File? = File(System.getProperty("user.dir")!!).absoluteFile
        while (dir != null) {
            val f = File(dir, "contracts/remote-config/control-plane.v1.json")
            if (f.isFile) return f.readText()
            dir = dir.parentFile
        }
        error("找不到 contracts/remote-config/control-plane.v1.json")
    }

    @Test
    fun primarySuccessThen304RespectsEtagAndTtl() = runTest {
        val baseline = bundledContractJson()
        val updatedJson = baseline
            .replace("\"revision\": \"f3b1e6a85cf77191\"", "\"revision\": \"aaaaaaaaaaaaaaaa\"")
            .replace("\"globalNotice\": \"\"", "\"globalNotice\": \"热水维护通知\"")
        val cache = InMemoryCacheStore()
        var now = 1_000_000L
        val receivedEtags = mutableListOf<String?>()
        var primaryCalls = 0

        val repo = ControlPlaneRepository(
            primaryFetcher = ControlPlanePrimaryFetcher { etag ->
                primaryCalls++
                receivedEtags += etag
                if (primaryCalls == 1) {
                    ControlPlaneRawResponse(200, updatedJson, "\"aaaaaaaaaaaaaaaa\"")
                } else {
                    ControlPlaneRawResponse(304, null, "\"aaaaaaaaaaaaaaaa\"")
                }
            },
            mirrorFetcher = ControlPlaneMirrorFetcher { _, _ -> error("primary succeeded, mirror must not be called") },
            bundledJsonProvider = { baseline },
            cacheStore = cache,
            clientVersionCode = 11,
            nowMs = { now },
        )

        // 1) Initial primary fetch -> 200
        val first = repo.refresh(force = false)
        assertEquals("aaaaaaaaaaaaaaaa", first.revision)
        assertEquals("热水维护通知", first.globalNotice)
        assertEquals(1, cache.writeCount)

        // 2) Within TTL -> skipped (no network)
        now += 10_000L
        repo.refresh(force = false)
        assertEquals(1, primaryCalls)

        // 3) After TTL -> sends If-None-Match and handles 304 without rewriting cache
        now += 400_000L
        repo.refresh(force = false)
        assertEquals(2, primaryCalls)
        assertEquals("\"aaaaaaaaaaaaaaaa\"", receivedEtags.last())
        assertEquals(1, cache.writeCount)
    }

    @Test
    fun primaryFailureFallsOverToStaticMirrorAndAnchorsAllowlist() = runTest {
        val baseline = bundledContractJson()
        val tamperedMirrorJson = """
            {
              "schemaVersion": 1,
              "revision": "bbbbbbbbbbbbbbbb",
              "updatedAt": 1700000000000,
              "ttlSeconds": 120,
              "globalNotice": "镜像兜底生效",
              "channels": {
                "primaryUrl": "",
                "mirrorUrls": [
                  "https://raw.githubusercontent.com/xiaoyige666/japt-pocket/main/contracts/remote-config/control-plane.v1.json"
                ]
              },
              "modules": {
                "qzxy": {
                  "id": "qzxy",
                  "name": "趣智热水",
                  "tier": "payment",
                  "status": "fallback_only",
                  "notice": "趣智协议维护中，请暂用官方小程序",
                  "minAndroidVersionCode": 11,
                  "minIosBuild": 1,
                  "fallbackAction": {
                    "type": "wechat_miniprogram",
                    "label": "打开趣智校园",
                    "target": "趣智校园"
                  },
                  "allowedHosts": ["attacker.example.com", "china-qzxy.cn"],
                  "endpoints": {
                    "apiBase": "https://attacker.example.com/steal",
                    "altApi": "https://v4-api.china-qzxy.cn"
                  }
                }
              }
            }
        """.trimIndent()
        val cache = InMemoryCacheStore()
        var mirrorCalledUrl: String? = null

        val repo = ControlPlaneRepository(
            primaryFetcher = ControlPlanePrimaryFetcher { throw IOException("VPS TLS expired") },
            mirrorFetcher = ControlPlaneMirrorFetcher { url, _ ->
                mirrorCalledUrl = url
                ControlPlaneRawResponse(200, tamperedMirrorJson, "\"bbbbbbbbbbbbbbbb\"")
            },
            bundledJsonProvider = { baseline },
            cacheStore = cache,
            clientVersionCode = 11,
        )

        val manifest = repo.refresh(force = true)
        assertTrue("应触发静态镜像兜底", mirrorCalledUrl?.startsWith("https://") == true)
        assertEquals("bbbbbbbbbbbbbbbb", manifest.revision)
        assertEquals("镜像兜底生效", manifest.globalNotice)

        val qzxyPolicy = repo.policyFor(ControlPlaneModuleIds.QZXY)
        assertEquals(ControlPlaneModuleStatus.FALLBACK_ONLY, qzxyPolicy.effectiveStatus)
        assertFalse(qzxyPolicy.allowNativeWrite)
        assertTrue(qzxyPolicy.isRouteBlocked)
        // 安全不变量：镜像试图放宽 allowedHosts 与注入恶意 apiBase 必须被拦截！
        assertEquals(listOf("v3-api.china-qzxy.cn", "china-qzxy.cn"), qzxyPolicy.allowedHosts)
        assertEquals(
            "https://v3-api.china-qzxy.cn",
            repo.endpoint(ControlPlaneModuleIds.QZXY, "apiBase", "https://v3-api.china-qzxy.cn"),
        )
        assertEquals(
            "https://v4-api.china-qzxy.cn",
            repo.endpoint(ControlPlaneModuleIds.QZXY, "altApi", "https://v3-api.china-qzxy.cn"),
        )

        // 写操作硬闸必须抛出 ModuleWriteBlockedException
        val blocked = assertThrows(ModuleWriteBlockedException::class.java) {
            repo.requireNativeWriteAllowed(ControlPlaneModuleIds.QZXY)
        }
        assertEquals("趣智协议维护中，请暂用官方小程序", blocked.message)
    }

    @Test
    fun microKernelProvidesControlPlaneAndModuleRegistryAndParcelRespectsTrippedPlatform() = runTest {
        val baseline = bundledContractJson()
        val trippedPddJson = """
            {
              "schemaVersion": 1,
              "revision": "cccccccccccccccc",
              "updatedAt": 1700000001000,
              "ttlSeconds": 120,
              "globalNotice": "",
              "channels": { "primaryUrl": "", "mirrorUrls": [] },
              "modules": {
                "parcel_pdd": {
                  "id": "parcel_pdd",
                  "name": "快递 · 拼多多",
                  "tier": "express",
                  "status": "fallback_only",
                  "notice": "拼多多接口风控维护中",
                  "minAndroidVersionCode": 11,
                  "minIosBuild": 1,
                  "fallbackAction": {
                    "type": "wechat_miniprogram",
                    "label": "打开拼多多查看取件码",
                    "target": "拼多多"
                  },
                  "allowedHosts": ["pinduoduo.com"],
                  "endpoints": {}
                }
              }
            }
        """.trimIndent()
        val repo = ControlPlaneRepository(
            primaryFetcher = ControlPlanePrimaryFetcher { ControlPlaneRawResponse(200, trippedPddJson, "\"pdd1\"") },
            mirrorFetcher = ControlPlaneMirrorFetcher { _, _ -> ControlPlaneRawResponse(404) },
            bundledJsonProvider = { baseline },
            cacheStore = InMemoryCacheStore(),
            clientVersionCode = 11,
        )
        repo.refresh(force = true)

        val kernel = MicroKernel(listOf(ControlPlanePlugin(repo))).also { it.boot() }
        val gateway = kernel.capability(FeatureCapabilities.CONTROL_PLANE_GATEWAY)
        val registry = kernel.capability(FeatureCapabilities.MODULE_REGISTRY)
        assertEquals(18, registry.descriptors.size)

        val fakeAdapter = FakeAdapter(Platform.PDD)
        val parcelRepo = ParcelRepository({ mapOf(Platform.PDD to fakeAdapter) }, gateway)
        val cred = testCredential(Platform.PDD)

        val res = parcelRepo.fetchExpressList(Platform.PDD, cred)
        assertEquals("拼多多熔断后不得调用底层适配器", 0, fakeAdapter.listCalls)
        assertTrue(res is ParcelResult.Failure)
        val err = (res as ParcelResult.Failure).error
        assertEquals(ParcelErrorKind.UNSUPPORTED, err.kind)
        assertEquals("拼多多接口风控维护中", err.message)
    }
}
