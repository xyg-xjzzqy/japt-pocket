package com.japt.pocket.v2.data.update

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateProtocolTest {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    @Test
    fun normalizeGithubRepo_acceptsValidFormsAndRejectsInvalid() {
        assertEquals("octocat/japt-pocket", AppUpdateProtocol.normalizeGithubRepo("octocat/japt-pocket"))
        assertEquals("octocat/japt.pocket", AppUpdateProtocol.normalizeGithubRepo("  octocat/japt.pocket.git  "))
        assertEquals("octocat/japt-pocket", AppUpdateProtocol.normalizeGithubRepo("https://github.com/octocat/japt-pocket"))
        assertEquals(
            "octocat/japt-pocket",
            AppUpdateProtocol.normalizeGithubRepo("https://www.github.com/octocat/japt-pocket/releases/latest"),
        )
        assertEquals("octocat/japt-pocket", AppUpdateProtocol.normalizeGithubRepo("github.com/octocat/japt-pocket/"))

        assertNull(AppUpdateProtocol.normalizeGithubRepo(""))
        assertNull(AppUpdateProtocol.normalizeGithubRepo("only-owner"))
        assertNull(AppUpdateProtocol.normalizeGithubRepo("https://gitlab.com/octocat/japt-pocket"))
        assertNull(AppUpdateProtocol.normalizeGithubRepo("gitlab.com/octocat/japt-pocket"))
        assertNull(AppUpdateProtocol.normalizeGithubRepo("octocat/.."))
    }

    @Test
    fun normalizeHttpUrl_handlesSchemesAndBlocksUnsafeSchemes() {
        assertEquals("https://pan.quark.cn/s/abc123", AppUpdateProtocol.normalizeHttpUrl("https://pan.quark.cn/s/abc123"))
        assertEquals("http://example.com/pkg", AppUpdateProtocol.normalizeHttpUrl("http://example.com/pkg"))
        assertEquals("https://pan.quark.cn/s/abc123", AppUpdateProtocol.normalizeHttpUrl("pan.quark.cn/s/abc123"))
        assertEquals("", AppUpdateProtocol.normalizeHttpUrl("javascript:alert(1)"))
        assertEquals("", AppUpdateProtocol.normalizeHttpUrl("file:///etc/passwd"))
        assertEquals("", AppUpdateProtocol.normalizeHttpUrl("   "))
    }

    @Test
    fun buildDownloadUrl_appliesMirrorWithoutDoublePrefixing() {
        val raw = "https://github.com/octocat/app/releases/download/v2.1.0/app-release.apk"
        assertEquals(
            "https://gh-proxy.com/$raw",
            AppUpdateProtocol.buildDownloadUrl(raw, useMirror = true, mirrorPrefix = "https://gh-proxy.com"),
        )
        assertEquals(
            raw,
            AppUpdateProtocol.buildDownloadUrl(raw, useMirror = false, mirrorPrefix = "https://gh-proxy.com/"),
        )
        val alreadyProxied = "https://gh-proxy.com/$raw"
        assertEquals(
            alreadyProxied,
            AppUpdateProtocol.buildDownloadUrl(alreadyProxied, useMirror = true, mirrorPrefix = "https://gh-proxy.com/"),
        )
    }

    @Test
    fun compareSemVer_ordersReleasesAndPreReleasesCorrectly() {
        assertTrue(AppUpdateProtocol.compareSemVer("v2.0.1", "2.0.0") > 0)
        assertTrue(AppUpdateProtocol.compareSemVer("2.0.10", "2.0.2") > 0)
        assertTrue(AppUpdateProtocol.compareSemVer("v2.1.0", "2.0.99") > 0)
        assertEquals(0, AppUpdateProtocol.compareSemVer("v2.1", "2.1.0"))
        assertTrue(AppUpdateProtocol.compareSemVer("2.1.0", "2.1.0-rc.1") > 0)
        assertTrue(AppUpdateProtocol.compareSemVer("2.1.0-rc.2", "2.1.0-rc.1") > 0)
        assertTrue(AppUpdateProtocol.compareSemVer("1.9.9", "2.0.0") < 0)
    }

    @Test
    fun parseGithubRelease_prefersReleaseArm64ApkAndDetectsUpdate() {
        val payload = """
            {
              "tag_name": "v2.1.0",
              "name": "吉职口袋 v2.1.0",
              "body": "1. 新增设置与关于页\n2. 支持双通道软件更新",
              "published_at": "2026-04-01T08:30:00Z",
              "html_url": "https://github.com/octocat/japt-pocket/releases/tag/v2.1.0",
              "prerelease": false,
              "assets": [
                {
                  "name": "app-debug.apk",
                  "browser_download_url": "https://github.com/octocat/japt-pocket/releases/download/v2.1.0/app-debug.apk",
                  "size": 12000000
                },
                {
                  "name": "japt-pocket-v2.1.0-arm64-release.apk",
                  "browser_download_url": "https://github.com/octocat/japt-pocket/releases/download/v2.1.0/japt-pocket-v2.1.0-arm64-release.apk",
                  "size": 6750000
                }
              ]
            }
        """.trimIndent()

        val result = AppUpdateProtocol.parseGithubRelease(payload, currentVersion = "2.0.0", json = json).getOrThrow()
        assertTrue(result.hasNewVersion)
        assertEquals("2.1.0", result.release.versionName)
        assertEquals("2026-04-01", result.release.publishedDate)
        assertEquals("japt-pocket-v2.1.0-arm64-release.apk", result.release.apkName)
        assertEquals(6750000L, result.release.apkSizeBytes)
        assertTrue(result.release.hasApkAsset)

        val sameVer = AppUpdateProtocol.parseGithubRelease(payload, currentVersion = "2.1.0", json = json).getOrThrow()
        assertFalse(sameVer.hasNewVersion)
    }

    @Test
    fun sanitizeApkFileName_andFormatByteSize_handleEdgeCases() {
        assertEquals("evil.apk", AppUpdateProtocol.sanitizeApkFileName("../../evil.apk", "v2.1.0").substringAfterLast('_'))
        assertTrue(AppUpdateProtocol.sanitizeApkFileName("release-v2", "v2.1.0").endsWith(".apk"))
        assertFalse(AppUpdateProtocol.sanitizeApkFileName("../a/b.apk", "v2.1.0").contains("/"))

        assertEquals("未知大小", AppUpdateProtocol.formatByteSize(0L))
        assertEquals("512 B", AppUpdateProtocol.formatByteSize(512L))
        assertEquals("2.0 KB", AppUpdateProtocol.formatByteSize(2048L))
        assertEquals("6.50 MB", AppUpdateProtocol.formatByteSize(6_815_744L))
    }

    @Test
    fun parseGithubRelease_acceptsOnlyWellFormedSha256Digest() {
        val digest = "A".repeat(64)
        fun payload(value: String) = """
            {"tag_name":"v2.3.0","assets":[{"name":"app-arm64-release.apk",
            "browser_download_url":"https://example.com/app.apk","size":100,"digest":"$value"}]}
        """.trimIndent()

        val valid = AppUpdateProtocol.parseGithubRelease(payload("sha256:$digest"), "2.0.0", json).getOrThrow()
        assertEquals(digest.lowercase(), valid.release.apkSha256)
        assertNull(AppUpdateProtocol.parseGithubRelease(payload("md5:$digest"), "2.0.0", json).getOrThrow().release.apkSha256)
        assertNull(AppUpdateProtocol.parseGithubRelease(payload("sha256:abc"), "2.0.0", json).getOrThrow().release.apkSha256)
        assertNull(AppUpdateProtocol.parseGithubRelease(payload(""), "2.0.0", json).getOrThrow().release.apkSha256)
    }
}
