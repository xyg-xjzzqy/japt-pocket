package com.japt.pocket.v2.core.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.ZoneOffset

class DiagnosticLogTest {

    @Test
    fun messageIsSingleLineAndBounded() {
        val raw = "第一行\r\n第二行\t\u0000控制符" + "长".repeat(30)
        val sanitized = sanitizeDiagnosticMessage(raw, maxLength = 20)

        assertFalse(sanitized.contains('\n'))
        assertFalse(sanitized.contains('\r'))
        assertFalse(sanitized.contains('\u0000'))
        assertEquals(20, sanitized.length)
        assertTrue(sanitized.endsWith("…"))
    }

    @Test
    fun pathNeverContainsQueryOrFragmentAndRedactsLongSegments() {
        val path = "/info/1058/177151.htm?ticket=secret#section"

        assertEquals("/info/1058/177151.htm", sanitizeDiagnosticPath(path))
        assertEquals("/api/:redacted/detail", sanitizeDiagnosticPath("/api/${"a".repeat(36)}/detail"))
        assertEquals("/student/:redacted/profile", sanitizeDiagnosticPath("/student/1725260103/profile"))
        assertEquals("/", sanitizeDiagnosticPath(""))
    }

    @Test
    fun bufferKeepsNewestEntriesWithinLimits() {
        val buffer = DiagnosticLogBuffer(maxEntries = 3, maxChars = 10_000, maxMessageLength = 30)
        (1..5).forEach { index ->
            buffer.append(
                timestampMillis = 1_700_000_000_000L + index * 1_000L,
                level = "I",
                category = "Test",
                message = "entry-$index",
            )
        }

        val lines = buffer.snapshot()
        assertEquals(3, lines.size)
        assertTrue(lines.first().endsWith("entry-3"))
        assertTrue(lines.last().endsWith("entry-5"))

        val charLimited = DiagnosticLogBuffer(maxEntries = 100, maxChars = 100, maxMessageLength = 40)
        (1..20).forEach { index ->
            charLimited.append(1_700_000_000_000L, "I", "Test", "message-$index")
        }
        assertTrue(charLimited.snapshot().sumOf { it.length + 1 } <= 100)
        assertTrue(charLimited.snapshot().last().endsWith("message-20"))
    }

    @Test
    fun storePersistsReloadsAndCompactsOnDisk() {
        val dir = Files.createTempDirectory("japt-diagnostic-log-test").toFile()
        try {
            val file = File(dir, "app.log")
            val buffer = DiagnosticLogBuffer(maxEntries = 30, maxChars = 240, maxMessageLength = 40)
            val store = DiagnosticLogStore(
                file = file,
                buffer = buffer,
                maxFileBytes = 300L,
                clock = { 1_700_000_000_000L },
            )
            (1..12).forEach { index ->
                store.info("Http", "GET example.edu/api/$index -> 200")
            }
            store.flush()

            assertTrue(file.isFile)
            assertTrue(file.length() <= 300L)
            val reloaded = DiagnosticLogStore(file, buffer = DiagnosticLogBuffer()).snapshot()
            assertEquals(store.snapshot(), reloaded)
            assertTrue(reloaded.last().contains("GET example.edu/api/12 -> 200"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun exportContainsMetadataAndEntriesWithoutClaimingSensitiveData() {
        val export = buildDiagnosticLogExport(
            metadata = DiagnosticLogMetadata(
                appVersion = "2.3.2",
                versionCode = 7L,
                androidVersion = "15",
                sdkInt = 35,
                device = "Test Phone",
            ),
            entries = listOf(
                "2026-12-21 22:00:00.000 I/App 应用启动",
                "2026-12-21 22:00:01.000 I/Http GET www.japt.com.cn/tzgg.htm -> 200 (10ms)",
            ),
            exportedAtMillis = 0L,
            zone = ZoneOffset.UTC,
        )

        assertEquals("japt-pocket-log-19700101-000000.txt", export.fileName)
        assertEquals(2, export.lineCount)
        assertTrue(export.content.contains("应用版本：2.3.2 (7)"))
        assertTrue(export.content.contains("GET www.japt.com.cn/tzgg.htm -> 200"))
        assertTrue(export.content.contains("不包含账号、密码、Cookie、验证码"))
    }
}
