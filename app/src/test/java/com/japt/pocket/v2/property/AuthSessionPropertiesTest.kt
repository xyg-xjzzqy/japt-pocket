package com.japt.pocket.v2.property

import com.japt.pocket.v2.core.error.AppError
import com.japt.pocket.v2.core.network.MemoryCookieJar
import com.japt.pocket.v2.core.security.AccountEpochGuard
import com.japt.pocket.v2.data.auth.AuthSessionController
import com.japt.pocket.v2.data.auth.CasClient
import com.japt.pocket.v2.data.auth.InMemorySharedPreferences
import com.japt.pocket.v2.data.auth.TokenStore
import com.japt.pocket.v2.data.auth.ZfAuthClient
import com.japt.pocket.v2.data.auth.ZfLoginOutcome
import com.japt.pocket.v2.data.chat.ChatClient
import com.japt.pocket.v2.data.chat.ChatHttpException
import com.japt.pocket.v2.data.chat.ChatMessagesResponse
import com.japt.pocket.v2.data.chat.ChatRepository
import com.japt.pocket.v2.data.db.EncryptedCacheStore
import com.japt.pocket.v2.data.portal.PortalCachePolicy
import com.japt.pocket.v2.data.portal.PortalCacheScope
import com.japt.pocket.v2.data.portal.PortalRequestGate
import com.japt.pocket.v2.data.prefs.UiPrefsStore
import com.japt.pocket.v2.data.wanxiao.SmsPendingStore
import com.japt.pocket.v2.domain.auth.AuthIdentityPolicy
import com.japt.pocket.v2.domain.auth.AuthKind
import com.japt.pocket.v2.domain.chat.ChatAuthExpiredException
import com.japt.pocket.v2.domain.chat.ChatStaleSessionException
import io.kotest.property.Arb
import io.kotest.property.arbitrary.boolean
import io.kotest.property.arbitrary.choice
import io.kotest.property.arbitrary.constant
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.map
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Auth/session/concurrency regression invariants.
 *
 * Every property below generalizes a fixed historical defect. Inputs deliberately include empty,
 * whitespace-only, Unicode, control characters, very long strings, and arbitrary interleavings.
 * Concurrency tests use deferred gates rather than sleeps or wall-clock assumptions.
 */
class AuthSessionPropertiesTest {
    private val textChunks = Arb.choice(
        listOf(
            "a", "A", "Z", "0", "9", "中", "文", "学号", "密", "🔐", "😀", "é", "ß",
            " ", "\t", "\n", "\r", "\u0000", "\u007f", "\u00a0", "\u2003", "\u3000",
            "_", "-", ".", "@", "/", "\\", "=", "&", "?", "#", "%00",
            "ticket=secret", "Bearer token", "x".repeat(1024),
        ).map { Arb.constant(it) },
    )
    private val arbitraryText: Arb<String> = Arb.list(textChunks, 0..24).map { it.joinToString("") }

    /** Always non-blank, but still Unicode/whitespace/control-rich. */
    private val nonBlankText: Arb<String> = arbitraryText.map { raw ->
        if (raw.isBlank()) "nonblank-$raw" else raw
    }

    private fun prefixed(prefix: String): Arb<String> = arbitraryText.map { prefix + it }

    private enum class GuardOp { CAPTURE, RESET_ACTIVE, RESET_INACTIVE, RESET_NONE }

    /** Shared relaxed cache mock; cache contents are not under test in these properties. */
    private val cacheStore: EncryptedCacheStore by lazy { mockk(relaxed = true) }

    private fun newController(
        store: TokenStore,
        cas: CasClient = mockk(relaxed = true),
        zf: ZfAuthClient = mockk(relaxed = true),
    ): AuthSessionController = AuthSessionController(
        tokenStore = store,
        casClient = cas,
        zfAuthClient = zf,
        cacheStore = cacheStore,
        portalCookieJar = MemoryCookieJar(),
        libCookieJar = MemoryCookieJar(),
        bpmCookieJar = MemoryCookieJar(),
        zfCookieJar = MemoryCookieJar(),
    )

    // ── Persistent session ownership ─────────────────────────────────────────────

    @Test
    fun `secret conditional write accepts only the exact current nonblank owner token`() =
        // Historical bug: delayed account/mobile/last-record writes from an old session overwrote
        // or repopulated the newly logged-in account (ChargingRepositoryRace regression generalized).
        forAll(arbitraryText, arbitraryText, arbitraryText, arbitraryText) {
                currentToken, otherToken, existingValue, newValue ->
            val store = TokenStore(InMemorySharedPreferences())
            val ownerKey = TokenStore.CHARGING_TOKEN_KEY
            val secretKey = "property_owned_secret"
            store.putSecret(ownerKey, currentToken)
            store.putSecret(secretKey, existingValue)
            val ownerBefore = store.getSecret(ownerKey)
            val valueBefore = store.getSecret(secretKey)
            val useCurrentToken = (currentToken.length + otherToken.length + existingValue.length + newValue.length) % 2 == 0
            val expectedToken = if (useCurrentToken) currentToken else otherToken

            val committed = store.commitSecretIfToken(expectedToken, secretKey, newValue, ownerKey)

            val shouldCommit = expectedToken.isNotBlank() && ownerBefore == expectedToken
            assertEquals("ownership check must be exact and reject blank tokens", shouldCommit, committed)
            assertEquals("owner token itself must never be rewritten by a conditional secret write", ownerBefore, store.getSecret(ownerKey))
            if (shouldCommit) {
                assertEquals(newValue.takeIf { it.isNotBlank() }, store.getSecret(secretKey))
            } else {
                assertEquals("stale or blank-token writer must leave the newer value untouched", valueBefore, store.getSecret(secretKey))
            }
        }

    @Test
    fun `blank secrets are erased while nonblank Unicode secrets round trip without touching sibling slots`() =
        // Historical bug: blank tokens/passwords were treated as values and could resurrect or clear
        // unrelated credentials; Unicode and long values must remain byte-for-byte intact.
        forAll(arbitraryText, arbitraryText) { casRaw, zfRaw ->
            val store = TokenStore(InMemorySharedPreferences())
            store.casSavedPassword = "cas-sentinel"
            store.zfSavedPassword = zfRaw
            assertEquals("cas-sentinel", store.casSavedPassword)
            assertEquals(zfRaw.takeIf { it.isNotBlank() }, store.zfSavedPassword)

            store.zfSavedPassword = "zf-sentinel"
            store.casSavedPassword = casRaw
            assertEquals("writing the CAS slot must not alter the ZF slot", "zf-sentinel", store.zfSavedPassword)
            assertEquals(casRaw.takeIf { it.isNotBlank() }, store.casSavedPassword)

            store.chatToken = casRaw
            assertEquals("chat token follows the same blank-erasure contract", casRaw.takeIf { it.isNotBlank() }, store.chatToken)
            store.chatToken = "chat-sentinel"
            store.casSavedPassword = zfRaw
            assertEquals("writing the CAS slot must not alter the chat slot", "chat-sentinel", store.chatToken)
            assertEquals(zfRaw.takeIf { it.isNotBlank() }, store.casSavedPassword)
        }

    @Test
    fun `account generation guard permanently retires earlier tokens across reset interleavings and ABA epochs`() =
        // Historical bug: a task captured before logout/account switch (or before switching away and
        // back to the same account) accepted its result because only the epoch value was compared.
        forAll(
            Arb.list(Arb.choice(GuardOp.values().map { Arb.constant(it) }), 1..36),
            Arb.int(0..100_000),
        ) { operations, seed ->
            val guard = AccountEpochGuard<Int>()
            val historical = mutableListOf<AccountEpochGuard.Token<Int>>()
            var currentGenerationTokens = mutableListOf<AccountEpochGuard.Token<Int>>()
            var logicalEpoch: Int? = null
            var logicallyActive = false

            fun assertLaws() {
                val effectiveEpoch = if (logicallyActive) logicalEpoch else null
                assertEquals(effectiveEpoch, guard.currentEpoch())
                historical.forEach { retired ->
                    assertFalse("a token from an earlier generation became current again", guard.isCurrent(retired))
                }
                val shouldBeCurrent = effectiveEpoch != null
                currentGenerationTokens.forEach { token ->
                    assertEquals(shouldBeCurrent, guard.isCurrent(token))
                }
            }

            operations.forEachIndexed { index, operation ->
                when (operation) {
                    GuardOp.CAPTURE -> currentGenerationTokens += guard.capture()
                    GuardOp.RESET_ACTIVE -> {
                        historical += currentGenerationTokens
                        currentGenerationTokens = mutableListOf()
                        val epoch = seed + index + 1
                        logicalEpoch = epoch
                        logicallyActive = true
                        currentGenerationTokens += guard.reset(epoch, true)
                    }
                    GuardOp.RESET_INACTIVE -> {
                        historical += currentGenerationTokens
                        currentGenerationTokens = mutableListOf()
                        logicalEpoch = seed - index - 1
                        logicallyActive = false
                        currentGenerationTokens += guard.reset(logicalEpoch, false)
                    }
                    GuardOp.RESET_NONE -> {
                        historical += currentGenerationTokens
                        currentGenerationTokens = mutableListOf()
                        logicalEpoch = null
                        logicallyActive = false
                        currentGenerationTokens += guard.reset(null, true)
                    }
                }
                assertLaws()
            }
            assertLaws()
        }

    @Test
    fun `identity policy is symmetric whitespace-stable case-insensitive and blank-safe`() =
        // Historical bug: same-account re-login with surrounding spaces/case differences was treated
        // as an account switch (or blank hints matched each other), dropping other suites' sessions.
        forAll(arbitraryText, arbitraryText) { previous, next ->
            val expectedSame = previous.trim().isNotEmpty() && next.trim().isNotEmpty() &&
                previous.trim().equals(next.trim(), ignoreCase = true)
            val same = AuthIdentityPolicy.isSameAccount(previous, next)

            assertEquals(expectedSame, same)
            assertEquals(same, AuthIdentityPolicy.isSameAccount(next, previous))
            assertEquals(!same, AuthIdentityPolicy.isAccountSwitch(previous, next))
            assertEquals(!same, AuthIdentityPolicy.isAccountSwitch(next, previous))
            assertEquals(same, AuthIdentityPolicy.isSameAccount(" \t\u2003\u3000$previous\r\n", next))

            val asciiCaseFlipped = previous.map { ch ->
                when (ch) {
                    in 'a'..'z' -> ch.uppercaseChar()
                    in 'A'..'Z' -> ch.lowercaseChar()
                    else -> ch
                }
            }.joinToString("")
            assertEquals("ASCII case folding must not change identity", same, AuthIdentityPolicy.isSameAccount(asciiCaseFlipped, next))

            if (previous.isBlank()) {
                assertFalse("a blank hint is never proof of same account", same)
                assertTrue(AuthIdentityPolicy.isAccountSwitch(previous, previous))
            } else {
                assertTrue(AuthIdentityPolicy.isSameAccount(previous, previous))
                assertFalse(AuthIdentityPolicy.isAccountSwitch(previous, " $previous "))
            }
        }

    // ── Stale asynchronous writers and account-scoped caches ────────────────────

    @Test
    fun `portal request gate only lets the newest overview writer and newest overall ticket commit`() =
        // Historical bug: an older overview/card refresh response overwrote the newer tile content.
        forAll(Arb.list(Arb.boolean(), 1..48), Arb.int(-8..80)) { operations, probeInt ->
            val gate = PortalRequestGate()
            val issued = mutableListOf<Long>()
            var latestOverview = 0L
            var latestTicket = 0L
            val probe = probeInt.toLong()

            operations.forEachIndexed { index, isOverview ->
                val ticket = if (isOverview) gate.startOverview() else gate.startCardRefresh()
                assertEquals("tickets must be strictly increasing and never reused", (index + 1).toLong(), ticket)
                if (isOverview) latestOverview = ticket
                latestTicket = ticket
                issued += ticket

                issued.forEach { id ->
                    assertEquals(id == latestOverview, gate.canCommitOverview(id))
                    assertEquals(id >= latestTicket, gate.canCommitCard(id))
                }
                assertEquals(probe == latestOverview, gate.canCommitOverview(probe))
                assertEquals(probe >= latestTicket, gate.canCommitCard(probe))
            }
        }

    @Test
    fun `portal cache scope admits only the current owner and snapshots not older than its accepted epoch`() =
        // Historical bug: after logout/account switch or a cold restart with the same numeric epoch,
        // the previous account's encrypted portal snapshot was shown as the current account's data.
        forAll(
            Arb.list(Arb.int(0..5), 1..12),
            Arb.list(Arb.boolean(), 1..12),
            Arb.list(arbitraryText, 1..12),
            Arb.list(Arb.int(0..200), 1..12),
        ) { epochs, initializations, owners, advances ->
            var scope: PortalCacheScope? = null
            var previousEpoch: Long? = null
            var acceptedSince = 0L
            var coldStartOnly = true
            var now = 1_000L

            epochs.forEachIndexed { index, rawEpoch ->
                now += advances[index % advances.size].toLong()
                val epoch = rawEpoch.toLong()
                val initialized = initializations[index % initializations.size]
                val owner = owners[index % owners.size]
                val next = PortalCachePolicy.nextScope(scope, epoch, initialized, owner, now)

                if (previousEpoch == null) {
                    coldStartOnly = true
                    acceptedSince = 0L
                } else if (previousEpoch != epoch) {
                    coldStartOnly = false
                    acceptedSince = now
                }

                assertEquals(epoch, next.epoch)
                assertEquals(initialized, next.initialized)
                assertEquals(owner, next.ownerKey)
                assertEquals(coldStartOnly, next.coldStartOnly)
                assertEquals(acceptedSince, next.acceptedSinceMillis)

                val timestamps = listOf(-1L, 0L, acceptedSince - 1L, acceptedSince, acceptedSince + 1L, now, now + 5_000L)
                timestamps.forEach { updatedAt ->
                    val expected = initialized && owner.isNotBlank() &&
                        (coldStartOnly || updatedAt >= acceptedSince)
                    assertEquals(expected, PortalCachePolicy.allows(next, updatedAt, owner))
                    assertFalse(PortalCachePolicy.allows(next, updatedAt, null))
                    assertFalse("a different stored owner must never be admitted", PortalCachePolicy.allows(next, updatedAt, "!$owner"))
                }
                scope = next
                previousEpoch = epoch
            }
        }

    // ── One-shot SMS pending challenge ───────────────────────────────────────────

    @Test
    fun `out-of-order SMS commits never move the pending challenge back to an older request`() =
        // Historical bug: the slower earlier SMS send returned later and replaced the newer code.
        forAll(
            Arb.list(Arb.int(0..7), 1..36),
            Arb.list(arbitraryText, 8..8),
            Arb.list(arbitraryText, 8..8),
        ) { commitOrder, sessionIds, appKeys ->
            var now = 10_000L
            val store = SmsPendingStore(clock = { now })
            val tickets = List(8) { store.beginRequest() }
            val phones = List(8) { "phone-${it + 1}" }
            var winner = -1
            var maxCommittedSeq = 0L
            var winnerCreatedAt = 0L

            commitOrder.forEach { index ->
                val sequence = tickets[index].seq
                val shouldCommit = sequence >= maxCommittedSeq
                val actual = store.commit(tickets[index], phones[index], sessionIds[index], appKeys[index])
                assertEquals("only a ticket at least as new as the committed one may win", shouldCommit, actual)
                if (shouldCommit) {
                    winner = index
                    maxCommittedSeq = sequence
                    winnerCreatedAt = now
                }

                for (candidate in phones.indices) {
                    if (candidate == winner) {
                        val pending = store.usable(phones[candidate])
                        assertNotNull("latest committed challenge must be usable", pending)
                        assertEquals(phones[candidate], pending!!.phone)
                        assertEquals(sessionIds[candidate], pending.sessionId)
                        assertEquals(appKeys[candidate], pending.appKey)
                        assertEquals(winnerCreatedAt, pending.createdAtMillis)
                    } else {
                        assertNull("an older or superseded challenge must not be usable", store.usable(phones[candidate]))
                    }
                }
                now += 17L
            }
        }

    @Test
    fun `SMS clearing invalidates every in-flight ticket and usable enforces exact phone and TTL boundaries`() =
        // Historical bug: a code requested before logout/account switch committed afterwards, or an
        // expired/clock-rolled-back code was still accepted (and wrong phones could read it).
        forAll(Arb.int(1..12), Arb.int(0..1_200), Arb.int(-500..2_500), Arb.boolean()) {
                ticketCount, ttlMillisInt, ageMillisInt, useAdvance ->
            var now = 50_000L
            val ttl = ttlMillisInt.toLong()
            val store = SmsPendingStore(clock = { now }, ttlMillis = ttl)
            val tickets = List(ticketCount) { store.beginRequest() }
            assertTrue(store.commit(tickets.last(), "phone-main", "session-main", "app-main"))
            now += ageMillisInt.toLong()

            val observed = store.usable("phone-main")
            if (ageMillisInt.toLong() in 0L..ttl) {
                assertNotNull("age inside 0..ttl must be usable", observed)
                assertEquals("session-main", observed!!.sessionId)
            } else {
                assertNull("negative age or age beyond ttl must be rejected", observed)
            }
            assertNull(store.usable("phone-other"))
            assertNull(store.usable(""))

            if (useAdvance) store.clearAndAdvance() else store.clear()
            assertNull(store.usable("phone-main"))
            tickets.forEach { ticket ->
                assertFalse("a ticket issued before clear must never commit", store.commit(ticket, "phone-main", "old-session", "old-app"))
            }
            assertNull(store.usable("phone-main"))

            val fresh = store.beginRequest()
            assertTrue(store.commit(fresh, "phone-main", "fresh-session", "fresh-app"))
            val freshCode = store.usable("phone-main")
            assertNotNull(freshCode)
            assertEquals("fresh-session", freshCode!!.sessionId)
            now += ttl + 1L
            assertNull("ttl + 1 ms must be expired even for the newest ticket", store.usable("phone-main"))
        }

    // ── AuthSessionController commit races ───────────────────────────────────────

    @Test
    fun `late successful CAS login cannot overwrite a newer committed session`() =
        // Historical bug: concurrent logins both returned success; the slower older response wrote
        // its TGT/hint last and replaced the newer account's session.
        forAll(nonBlankText, arbitraryText, arbitraryText, nonBlankText) { tokenSeed, oldAccount, newAccount, newTokenSeed ->
            val oldPassword = "old-pw-$oldAccount"
            val newPassword = "new-pw-$newAccount"
            val previousTgt = "previous-tgt-$tokenSeed"
            val olderLateTgt = "older-late-tgt-$tokenSeed"
            val newerTgt = "newer-tgt-$newTokenSeed"
            val store = TokenStore(InMemorySharedPreferences()).apply {
                autoReloginEnabled = true
                casTgt = previousTgt
                casAccountHint = oldAccount
                casSavedPassword = "previous-password"
            }
            val cas = mockk<CasClient>(relaxed = true)
            val olderEntered = CompletableDeferred<Unit>()
            val newerEntered = CompletableDeferred<Unit>()
            val olderGate = CompletableDeferred<CasClient.LoginResult>()
            val newerGate = CompletableDeferred<CasClient.LoginResult>()
            coEvery { cas.login(any(), any(), any(), any(), any(), any()) } coAnswers {
                val password = secondArg<String>()
                if (password == oldPassword) {
                    olderEntered.complete(Unit)
                    olderGate.await()
                } else {
                    newerEntered.complete(Unit)
                    newerGate.await()
                }
            }
            val controller = newController(store, cas = cas)

            // The older login is expected to fail with AppError.Business (not CancellationException).
            // supervisorScope lets us await and assert that failure without cancelling this property.
            supervisorScope {
                val older = async { controller.loginCas(oldAccount, oldPassword, null, null) }
                withTimeout(10_000L) { olderEntered.await() }
                val newer = async { controller.loginCas(newAccount, newPassword, null, null) }
                withTimeout(10_000L) { newerEntered.await() }

                newerGate.complete(CasClient.LoginResult(newerTgt, "ST-newer"))
                withTimeout(10_000L) { newer.await() }
                olderGate.complete(CasClient.LoginResult(olderLateTgt, "ST-older-late"))
                val failure = withTimeout(10_000L) { runCatching { older.await() }.exceptionOrNull() }
                assertTrue("the stale successful response must be rejected as superseded, got $failure", failure is AppError.Business)
            }

            assertEquals(newerTgt, store.casTgt)
            assertEquals(newAccount.trim(), store.casAccountHint)
            assertEquals(newPassword, store.casSavedPassword)
            assertEquals(1L, controller.casSessionVersion.value)
            val expectedAccountEpoch = if (AuthIdentityPolicy.isAccountSwitch(oldAccount, newAccount)) 1L else 0L
            assertEquals(expectedAccountEpoch, controller.casAccountEpoch.value)
        }

    @Test
    fun `in-flight explicit login that succeeds after auto-relogin was disabled cannot restore preference or passwords`() =
        // Historical bug: disabling auto-relogin while CAS/ZF login was in flight let the late success
        // re-enable the switch and write the submitted password back to encrypted storage.
        forAll(Arb.boolean(), arbitraryText, arbitraryText, nonBlankText) { isZf, account, password, tgt ->
            val store = TokenStore(InMemorySharedPreferences()).apply {
                autoReloginEnabled = true
                casTgt = "seed-cas-tgt"
                casAccountHint = "seed-account"
                casSavedPassword = "seed-cas-password"
                zfLoggedIn = false
                zfAccountHint = "seed-account"
                zfSavedPassword = "seed-zf-password"
            }
            val cas = mockk<CasClient>(relaxed = true)
            val zf = mockk<ZfAuthClient>(relaxed = true)
            val controller = newController(store, cas = cas, zf = zf)

            coroutineScope {
                val entered = CompletableDeferred<Unit>()
                if (isZf) {
                    val gate = CompletableDeferred<ZfLoginOutcome>()
                    coEvery { zf.loginNative(any(), any(), any()) } coAnswers {
                        entered.complete(Unit)
                        gate.await()
                    }
                    val pending = async { controller.loginZfNative(account, password, null) }
                    withTimeout(10_000L) { entered.await() }
                    controller.setAutoReloginEnabled(false)
                    gate.complete(ZfLoginOutcome.Success)
                    val outcome = withTimeout(10_000L) { pending.await() }
                    assertTrue("in-flight explicit login itself still commits a session", outcome is ZfLoginOutcome.Success)
                } else {
                    val gate = CompletableDeferred<CasClient.LoginResult>()
                    coEvery { cas.login(any(), any(), any(), any(), any(), any()) } coAnswers {
                        entered.complete(Unit)
                        gate.await()
                    }
                    val pending = async { controller.loginCas(account, password, null, null) }
                    withTimeout(10_000L) { entered.await() }
                    controller.setAutoReloginEnabled(false)
                    gate.complete(CasClient.LoginResult(tgt, "ST-toggle-off"))
                    withTimeout(10_000L) { pending.await() }
                }
            }

            assertFalse(store.autoReloginEnabled)
            assertNull("CAS password must stay erased after the late success", store.casSavedPassword)
            assertNull("ZF password must stay erased after the late success", store.zfSavedPassword)
            if (isZf) {
                assertTrue(store.zfLoggedIn)
                assertEquals(account.trim(), store.zfAccountHint)
                assertEquals(1L, controller.zfSessionVersion.value)
                assertEquals("seed-cas-tgt", store.casTgt)
            } else {
                assertEquals(tgt, store.casTgt)
                assertEquals(account.trim(), store.casAccountHint)
                assertEquals(1L, controller.casSessionVersion.value)
            }
        }

    @Test
    fun `remember false clears only its own saved password and never resumes or wipes the sibling suite`() =
        // Historical bug: choosing "do not remember" persisted the password anyway, flipped global
        // auto-relogin on, or cleared the other suite's password/session while keeping the same account.
        forAll(Arb.boolean(), nonBlankText, arbitraryText, nonBlankText) { isZf, account, password, tgt ->
            val normalizedAccount = account.trim()
            val store = TokenStore(InMemorySharedPreferences()).apply {
                autoReloginEnabled = true
                casTgt = "keep-cas-tgt"
                casAccountHint = normalizedAccount
                casSavedPassword = "keep-cas-secret"
                zfLoggedIn = true
                zfLoginAt = 123L
                zfAccountHint = normalizedAccount
                zfSavedPassword = "keep-zf-secret"
            }
            val cas = mockk<CasClient>(relaxed = true)
            val zf = mockk<ZfAuthClient>(relaxed = true)
            coEvery { cas.login(any(), any(), any(), any(), any(), any()) } returns CasClient.LoginResult(tgt, null)
            coEvery { zf.loginNative(any(), any(), any()) } returns ZfLoginOutcome.Success
            val controller = newController(store, cas = cas, zf = zf)

            if (isZf) {
                val outcome = controller.loginZfNative(account, password, null, rememberCredentials = false)
                assertTrue(outcome is ZfLoginOutcome.Success)
                assertTrue(store.zfLoggedIn)
                assertEquals(normalizedAccount, store.zfAccountHint)
                assertNull("ZF's own saved password must be cleared", store.zfSavedPassword)
                assertEquals("CAS saved password must survive a ZF remember=false login", "keep-cas-secret", store.casSavedPassword)
                assertEquals("keep-cas-tgt", store.casTgt)
                assertTrue("remember=false must not toggle the global switch", store.autoReloginEnabled)
                assertEquals(0L, controller.zfAccountEpoch.value)
            } else {
                val error = runCatching {
                    controller.loginCas(account, password, null, null, rememberCredentials = false)
                }.exceptionOrNull()
                assertNull("same-account CAS login with remember=false should succeed: $error", error)
                assertEquals(tgt, store.casTgt)
                assertEquals(normalizedAccount, store.casAccountHint)
                assertNull("CAS's own saved password must be cleared", store.casSavedPassword)
                assertTrue("same-account CAS login must not disconnect ZF", store.zfLoggedIn)
                assertEquals(normalizedAccount, store.zfAccountHint)
                assertEquals("ZF saved password must survive a CAS remember=false login", "keep-zf-secret", store.zfSavedPassword)
                assertTrue("remember=false must not toggle the global switch", store.autoReloginEnabled)
                assertEquals(0L, controller.casAccountEpoch.value)
                assertEquals(0L, controller.zfSessionVersion.value)
            }
        }

    @Test
    fun `silent ZF renewal completing after auto-relogin is disabled cannot commit a ghost session`() =
        // Historical bug: an in-flight silent SSO renewal wrote zfLoggedIn/password after the user
        // turned auto-relogin off, resurrecting a session with disabled credentials.
        forAll(nonBlankText, arbitraryText, nonBlankText) { account, passwordSeed, seedCasTgt ->
            val normalizedAccount = account.trim()
            val casPassword = "cas-secret-$passwordSeed"
            val zfPassword = "zf-secret-$passwordSeed"
            val store = TokenStore(InMemorySharedPreferences()).apply {
                autoReloginEnabled = true
                casTgt = seedCasTgt
                casAccountHint = normalizedAccount
                casSavedPassword = casPassword
                zfLoggedIn = false
                zfAccountHint = normalizedAccount
                zfSavedPassword = zfPassword
            }
            val cas = mockk<CasClient>(relaxed = true)
            val zf = mockk<ZfAuthClient>(relaxed = true)
            coEvery { cas.serviceTicket(any(), any(), any()) } returns "ST-prop-silent"
            val entered = CompletableDeferred<Unit>()
            val gate = CompletableDeferred<ZfLoginOutcome>()
            coEvery { zf.loginWithServiceTicket(any()) } coAnswers {
                entered.complete(Unit)
                gate.await()
            }
            val controller = newController(store, cas = cas, zf = zf)

            val renewed = coroutineScope {
                val pending = async { controller.trySilentReloginZf() }
                withTimeout(10_000L) { entered.await() }
                controller.setAutoReloginEnabled(false)
                gate.complete(ZfLoginOutcome.Success)
                withTimeout(10_000L) { pending.await() }
            }

            assertFalse("renewal that raced with disabling auto-relogin must report failure", renewed)
            assertFalse(store.autoReloginEnabled)
            assertFalse("late silent success must not mark ZF logged in", store.zfLoggedIn)
            assertNull(store.zfSavedPassword)
            assertNull(store.casSavedPassword)
            assertEquals(0L, controller.zfSessionVersion.value)
            assertEquals(0L, controller.zfAccountEpoch.value)
            assertEquals(0L, controller.casSessionVersion.value)
            assertEquals(seedCasTgt, store.casTgt)
            assertEquals(normalizedAccount, store.casAccountHint)
        }

    @Test
    fun `CAS re-login preserves ZF session only for the same normalized account and switch disconnects and advances epochs`() =
        // Historical bug: same-account CAS renewal dropped the ZF session/cache, while a different
        // account kept the previous identity's ZF session. Blank hints must never count as same.
        forAll(nonBlankText, arbitraryText, arbitraryText, nonBlankText) { oldHint, nextAccount, nextPassword, newTgt ->
            val store = TokenStore(InMemorySharedPreferences()).apply {
                autoReloginEnabled = true
                casAccountHint = oldHint
                casSavedPassword = "old-cas-secret"
                zfLoggedIn = true
                zfLoginAt = 456L
                zfAccountHint = oldHint
                zfSavedPassword = "old-zf-secret"
            }
            val cas = mockk<CasClient>(relaxed = true)
            coEvery { cas.login(any(), any(), any(), any(), any(), any()) } returns CasClient.LoginResult(newTgt, null)
            val controller = newController(store, cas = cas)
            val sameAccount = AuthIdentityPolicy.isSameAccount(oldHint, nextAccount)

            val failure = runCatching {
                controller.loginCas(nextAccount, nextPassword, null, null)
            }.exceptionOrNull()
            assertNull("CAS login should succeed: $failure", failure)

            assertEquals(newTgt, store.casTgt)
            assertEquals(nextAccount.trim(), store.casAccountHint)
            assertEquals(nextPassword.takeIf { it.isNotBlank() }, store.casSavedPassword)
            assertEquals(1L, controller.casSessionVersion.value)
            assertEquals(if (sameAccount) 0L else 1L, controller.casAccountEpoch.value)

            if (sameAccount) {
                assertTrue("same account must preserve ZF logged-in state", store.zfLoggedIn)
                assertEquals(oldHint, store.zfAccountHint)
                assertEquals("same account must preserve ZF saved password", "old-zf-secret", store.zfSavedPassword)
                assertEquals(0L, controller.zfSessionVersion.value)
                assertEquals(0L, controller.zfAccountEpoch.value)
            } else {
                assertFalse("different/blank account must disconnect ZF", store.zfLoggedIn)
                assertNull(store.zfAccountHint)
                assertNull(store.zfSavedPassword)
                assertEquals(1L, controller.zfSessionVersion.value)
                assertEquals(1L, controller.zfAccountEpoch.value)
            }
        }

    @Test
    fun `stale ZF session observations cannot clear a newer login or resurrect a signed-out session`() =
        // Historical bug: a 401 observed for version N cleared the newly logged-in version N+1; an
        // old probe's "alive" observation could also flip logged-out state back to logged-in.
        forAll(Arb.int(0..5_000).map { it.toLong() }) { rawCandidate ->
            val store = TokenStore(InMemorySharedPreferences()).apply { autoReloginEnabled = true }
            val zf = mockk<ZfAuthClient>(relaxed = true)
            coEvery { zf.loginNative(any(), any(), any()) } returns ZfLoginOutcome.Success
            val controller = newController(store, zf = zf)
            val login = controller.loginZfNative("prop-account", "prop-password", null)
            assertTrue(login is ZfLoginOutcome.Success)
            val currentVersion = controller.zfSessionVersion.value
            assertEquals(1L, currentVersion)
            val futureSignedOutVersion = currentVersion + 1
            var staleVersion = rawCandidate
            while (staleVersion == currentVersion || staleVersion == futureSignedOutVersion) {
                staleVersion++
            }
            assertTrue("stale observation must predate the current login", staleVersion != currentVersion)
            assertTrue("stale observation must also differ from the generation signOut will create", staleVersion != futureSignedOutVersion)

            controller.markZfSessionLost(staleVersion)
            assertTrue("stale loss observation must leave the new login logged in", store.zfLoggedIn)
            assertEquals(currentVersion, controller.zfSessionVersion.value)
            assertEquals("prop-password", store.zfSavedPassword)
            verify(exactly = 0) { zf.cancelPending() }

            assertFalse(controller.markZfSessionAlive(staleVersion))
            assertTrue(store.zfLoggedIn)
            assertEquals(currentVersion, controller.zfSessionVersion.value)

            controller.signOut(AuthKind.ZF)
            val signedOutVersion = controller.zfSessionVersion.value
            assertEquals(2L, signedOutVersion)
            assertFalse(store.zfLoggedIn)

            assertFalse("old 'alive' observation must not resurrect a signed-out session", controller.markZfSessionAlive(currentVersion))
            assertFalse(controller.markZfSessionAlive(staleVersion))
            assertFalse(store.zfLoggedIn)
            assertEquals(signedOutVersion, controller.zfSessionVersion.value)
            verify(exactly = 0) { zf.cancelPending() }
        }

    @Test
    fun `CAS cache publication runs only for the current account epoch across repeated logout and account switches`() =
        // Historical bug: an old CAS refresh finished after logout/switch and wrote its result into
        // the new account's cache; the epoch check and publication must be one atomic critical section.
        forAll(Arb.list(Arb.boolean(), 1..10), nonBlankText) { operations, tgt ->
            val store = TokenStore(InMemorySharedPreferences()).apply { autoReloginEnabled = true }
            val cas = mockk<CasClient>(relaxed = true)
            coEvery { cas.login(any(), any(), any(), any(), any(), any()) } returns CasClient.LoginResult(tgt, null)
            val controller = newController(store, cas = cas)
            val staleEpochs = mutableListOf<Long>()
            var accountCounter = 0

            operations.forEach { useLogin ->
                staleEpochs += controller.currentCasAccountEpoch()
                if (useLogin) {
                    accountCounter += 1
                    controller.loginCas("switch-account-$accountCounter", "pw-$accountCounter", null, null)
                } else {
                    controller.signOut(AuthKind.CAS)
                }
                assertTrue(
                    "every logout/switch must advance the CAS account epoch",
                    controller.currentCasAccountEpoch() > staleEpochs.last(),
                )
            }

            val currentEpoch = controller.currentCasAccountEpoch()
            val executed = mutableListOf<Long>()
            staleEpochs.forEach { stale ->
                assertFalse("stale epoch $stale must not publish", controller.commitCasCacheIfCurrent(stale) { executed += stale })
            }
            assertTrue("no stale cache block may run", executed.isEmpty())
            assertTrue(controller.commitCasCacheIfCurrent(currentEpoch) { executed += currentEpoch })
            assertEquals(listOf(currentEpoch), executed)
        }

    // ── Chat session late-result isolation ───────────────────────────────────────

    @Test
    fun `stale chat 401 or late success cannot clear or overwrite the newer token while expectedToken guards results`() =
        // Historical bug: an old chat poll's 401 cleared the just-reopened chat token and disabled the
        // switch; a late successful old response could also be delivered after a close/reopen.
        forAll(prefixed("chat-old-"), prefixed("chat-new-"), Arb.int(0..2), nonBlankText) {
                oldToken, newToken, mode, marker ->
            val newUserId = "uid-$marker"
            val newNickname = "nick-$marker"
            val store = TokenStore(InMemorySharedPreferences()).apply {
                chatToken = oldToken
                chatUserId = "uid-old"
                chatNickname = "old-nick"
            }
            val client = mockk<ChatClient>(relaxed = true)
            val uiPrefs = mockk<UiPrefsStore>(relaxed = true)
            var requestedToken: String? = null
            coEvery { client.listMessages(any(), any(), any()) } coAnswers {
                requestedToken = firstArg<String>()
                // Simulate close-and-reopen completing while this request was in flight.
                store.chatToken = newToken
                store.chatUserId = newUserId
                store.chatNickname = newNickname
                if (mode == 2) {
                    ChatMessagesResponse(ok = true, messages = emptyList(), online = 3, serverTime = 42L)
                } else {
                    throw ChatHttpException(401, "old session expired")
                }
            }
            val repository = ChatRepository(client, store, uiPrefs) { "ST-test-ticket-0001" }
            val guardedExpected = when (mode) {
                0, 2 -> oldToken
                else -> null
            }
            val failure = runCatching {
                repository.listMessages(afterId = null, limit = 30, expectedToken = guardedExpected)
            }.exceptionOrNull()

            assertEquals("request must have used the pre-rotation token", oldToken, requestedToken)
            if (mode == 1) {
                assertTrue("unguarded stale 401 may report auth expiry, got $failure", failure is ChatAuthExpiredException)
            } else {
                assertTrue("guarded stale 401/success must be discarded as stale, got $failure", failure is ChatStaleSessionException)
            }
            assertEquals("newer chat token must never be cleared by an old request", newToken, store.chatToken)
            assertEquals(newUserId, store.chatUserId)
            assertEquals(newNickname, store.chatNickname)
            coVerify(exactly = 0) { uiPrefs.setChatEnabled(false) }
        }
}
