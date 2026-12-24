package com.japt.pocket.v2.property

import com.japt.pocket.v2.core.designsystem.HyperRefreshState
import com.japt.pocket.v2.core.diagnostics.DiagnosticLogBuffer
import com.japt.pocket.v2.core.diagnostics.sanitizeDiagnosticMessage
import com.japt.pocket.v2.core.diagnostics.sanitizeDiagnosticPath
import com.japt.pocket.v2.data.update.AppUpdateProtocol
import io.kotest.property.Arb
import io.kotest.property.arbitrary.choice
import io.kotest.property.arbitrary.constant
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.map
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Properties for defects outside the large campus-data domains: log redaction and bounded
 * retention, safe update URLs/file names/version ordering, and refresh-job ownership.
 */
class CoreSafetyPropertiesTest {
    private val textChunks = Arb.choice(
        listOf(
            "a", "Z", "0", "中", " ", "\t", "\n", "\r", "\u0000", "\u007f", "…", "?", "#", "&",
            "ticket=secret", "/", "\\", "..", "://", ".apk", "%00",
        ).map { Arb.constant(it) },
    )
    private val arbitraryText = Arb.list(textChunks, 0..24).map { it.joinToString("") }
    private val asciiToken = Arb.list(
        Arb.choice(listOf("a", "b", "x", "Y", "0", "9", "_", "-", ".").map { Arb.constant(it) }),
        0..16,
    ).map { it.joinToString("") }

    @Test
    fun `diagnostic text is bounded single line and reaches a fixed point`() = forAll(
        arbitraryText,
        Arb.int(1..120),
    ) { raw, maxLength ->
        val clean = sanitizeDiagnosticMessage(raw, maxLength)
        assertTrue(clean.length <= maxLength)
        assertFalse(clean.any { it == '\n' || it == '\r' || it == '\u0000' || it == '\u007f' })
        assertEquals(clean, sanitizeDiagnosticMessage(clean, maxLength))
    }

    @Test
    fun `diagnostic paths drop an entire query or fragment and redaction is idempotent`() = forAll(
        asciiToken,
        asciiToken,
    ) { pathPart, secret ->
        val raw = "/api/$pathPart?ticket=SECRET_$secret#fragment_$secret"
        val clean = sanitizeDiagnosticPath(raw)
        assertFalse(clean.contains('?'))
        assertFalse(clean.contains('#'))
        assertFalse(clean.contains("SECRET_"))
        assertFalse(clean.contains("fragment_"))
        assertEquals(clean, sanitizeDiagnosticPath(clean))
        assertTrue(clean.split('/').all { it.length < 24 && !Regex("\\d{8,}").containsMatchIn(it) })
    }

    @Test
    fun `diagnostic ring keeps a chronological suffix within both capacities`() = forAll(
        Arb.int(1..12),
        Arb.int(1..24),
        Arb.int(650..1800),
        arbitraryText,
    ) { maxEntries, count, maxChars, filler ->
        val buffer = DiagnosticLogBuffer(
            maxEntries = maxEntries,
            maxChars = maxChars,
            maxMessageLength = 120,
        )
        repeat(count) { index ->
            buffer.append(1_700_000_000_000L + index, "I", "Prop", "m$index-$filler")
        }
        val lines = buffer.snapshot()
        assertTrue(lines.size <= maxEntries)
        assertTrue(lines.sumOf { it.length + 1 } <= maxChars)
        val ids = lines.map { Regex(" m(\\d+)-").find(it)!!.groupValues[1].toInt() }
        assertEquals(ids.sorted(), ids)
        assertEquals(ids.distinct(), ids)
        assertTrue(lines.isNotEmpty())
        assertTrue(lines.last().contains(" m${count - 1}-"))
    }

    @Test
    fun `external URL normalization is scheme safe and idempotent`() = forAll(arbitraryText) { raw ->
        val clean = AppUpdateProtocol.normalizeHttpUrl(raw)
        if (clean.isNotEmpty()) {
            assertTrue(clean.startsWith("https://") || clean.startsWith("http://"))
            assertEquals(clean, AppUpdateProtocol.normalizeHttpUrl(clean))
            assertFalse(clean.contains('\n'))
            assertFalse(clean.contains('\r'))
        }
        if (raw.trim().contains("://") && !raw.trim().startsWith("http", ignoreCase = true)) {
            assertEquals("", clean)
        }
    }

    @Test
    fun `mirrored APK URL never double prefixes and always points at the same asset`() = forAll(
        asciiToken,
        Arb.choice(
            listOf("https://gh-proxy.com", "https://mirror.example/", "http://mirror.test")
                .map { Arb.constant(it) },
        ),
    ) { pathPart, prefix ->
        val raw = "https://github.com/example/app/releases/download/v1.2.3/$pathPart.apk"
        val first = AppUpdateProtocol.buildDownloadUrl(raw, useMirror = true, mirrorPrefix = prefix)
        val again = AppUpdateProtocol.buildDownloadUrl(first, useMirror = true, mirrorPrefix = prefix)
        assertEquals(first, again)
        assertTrue(first.endsWith(raw))
        assertEquals(1, Regex(Regex.escape(AppUpdateProtocol.normalizeMirrorPrefix(prefix))).findAll(first).count())
    }

    @Test
    fun `semantic versions form a total preorder with newest prerelease losing to its release`() = forAll(
        Arb.list(Arb.int(0..80), 3..3).map { it.joinToString(".") },
        Arb.list(Arb.int(0..80), 3..3).map { it.joinToString(".") },
        Arb.list(Arb.int(0..80), 3..3).map { it.joinToString(".") },
    ) { a, b, c ->
        assertEquals(0, Integer.signum(AppUpdateProtocol.compareSemVer("v$a", a)))
        assertEquals(
            Integer.signum(AppUpdateProtocol.compareSemVer(a, b)),
            -Integer.signum(AppUpdateProtocol.compareSemVer(b, a)),
        )
        if (AppUpdateProtocol.compareSemVer(a, b) <= 0 && AppUpdateProtocol.compareSemVer(b, c) <= 0) {
            assertTrue(AppUpdateProtocol.compareSemVer(a, c) <= 0)
        }
        assertTrue(AppUpdateProtocol.compareSemVer("$a-rc.1", a) < 0)
    }

    @Test
    fun `sanitized APK filename cannot traverse directories and is stable`() = forAll(
        arbitraryText,
        asciiToken,
    ) { suggested, tag ->
        val clean = AppUpdateProtocol.sanitizeApkFileName(
            suggested.takeIf { it.isNotBlank() },
            "v${tag.ifBlank { "1" }}",
        )
        assertTrue(clean.endsWith(".apk", ignoreCase = true))
        assertTrue(clean.isNotEmpty())
        assertFalse(clean.contains('/'))
        assertFalse(clean.contains('\\'))
        assertFalse(clean.contains(':'))
        assertFalse(clean.contains('\u0000'))
        assertEquals(clean, AppUpdateProtocol.sanitizeApkFileName(clean, tag))
    }

    @Test
    fun `refresh pull consumption is additive bounded and triggers only after crossing threshold`() = forAll(
        Arb.int(20..200),
        Arb.list(Arb.int(1..1000), 1..16),
    ) { trigger, pulls ->
        val state = HyperRefreshState(triggerDistance = trigger.toFloat())
        var acceptedTotal = 0f
        pulls.forEach { delta ->
            val accepted = state.onPull(delta.toFloat())
            assertTrue(accepted >= 0f)
            assertTrue(accepted <= delta.toFloat())
            acceptedTotal += accepted
            assertTrue(state.pullDistance <= trigger * 2.5f + 0.001f)
        }
        assertEquals(acceptedTotal, state.pullDistance, 0.001f)
        val release = state.onRelease()
        if (state.pullDistance >= trigger) {
            assertTrue(release is HyperRefreshState.Release.AwaitRefresh)
        } else {
            assertEquals(HyperRefreshState.Release.Retract, release)
            assertEquals(0L, state.activeRequestId)
        }
        assertEquals(acceptedTotal, state.pullDistance, 0.001f)
    }

    @Test
    fun `completed refresh generations can never close a newer accepted job`() = forAll(
        Arb.int(20..200),
        Arb.int(2..8),
    ) { trigger, attempts ->
        val state = HyperRefreshState(triggerDistance = trigger.toFloat())
        val completed = mutableListOf<Long>()
        repeat(attempts) {
            state.onPull(trigger * 3f)
            val requestId = (state.onRelease() as HyperRefreshState.Release.AwaitRefresh).requestId
            assertTrue(state.onJobAccepted(requestId))
            assertEquals(HyperRefreshState.Phase.Refreshing, state.phase)
            completed.forEach { stale ->
                assertFalse(state.onJobFinished(stale))
                assertFalse(state.onConfirmationTimeout(stale))
                assertEquals(HyperRefreshState.Phase.Refreshing, state.phase)
                assertEquals(requestId, state.activeRequestId)
            }
            assertTrue(state.onJobFinished(requestId))
            completed += requestId
            state.onAnimationFrame(0f)
            assertTrue(state.onRetractFinished())
            assertEquals(HyperRefreshState.Phase.Idle, state.phase)
        }
        assertEquals(completed.sorted(), completed)
        assertEquals(completed.distinct(), completed)
    }
}
