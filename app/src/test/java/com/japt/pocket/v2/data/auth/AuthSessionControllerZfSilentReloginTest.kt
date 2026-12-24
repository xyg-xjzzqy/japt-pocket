package com.japt.pocket.v2.data.auth

import com.japt.pocket.v2.core.config.SchoolConfig
import com.japt.pocket.v2.core.network.MemoryCookieJar
import com.japt.pocket.v2.data.db.EncryptedCacheStore
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AuthSessionControllerZfSilentReloginTest {

    @Test
    fun silentZfReloginRefusesConflictingCasAndZfHintsWithoutSideEffects() = runTest {
        val fixture = Fixture(
            initialCasHint = "20240001",
            initialZfHint = "20240002",
            initialCasPassword = "cas-secret-A",
            initialZfPassword = "zf-secret-B",
            initialZfLoggedIn = true,
        )
        val lastLoginAt = fixture.zfLoginAt

        assertFalse(fixture.controller.trySilentReloginZf())

        assertEquals("20240001", fixture.casHint)
        assertEquals("20240002", fixture.zfHint)
        assertEquals("cas-secret-A", fixture.casPassword)
        assertEquals("zf-secret-B", fixture.zfPassword)
        assertTrue(fixture.zfLoggedIn)
        assertEquals(lastLoginAt, fixture.zfLoginAt)
        assertEquals(0L, fixture.controller.zfSessionVersion.value)
        assertEquals(0L, fixture.controller.zfAccountEpoch.value)

        verify(exactly = 0) { fixture.zfAuthClient.invalidateSession() }
        verify(exactly = 0) { fixture.zfAuthClient.cancelPending() }
        coVerify(exactly = 0) { fixture.casClient.serviceTicket(any(), any(), any()) }
        coVerify(exactly = 0) { fixture.casClient.login(any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { fixture.zfAuthClient.loginWithServiceTicket(any()) }
        coVerify(exactly = 0) { fixture.zfAuthClient.loginNative(any(), any(), any()) }
        coVerify(exactly = 0) { fixture.cacheStore.clearOwner(any()) }
    }

    @Test
    fun silentZfReloginStillUsesCasTicketWhenHintsMatch() = runTest {
        val fixture = Fixture(
            initialCasHint = "20240001",
            initialZfHint = " 20240001 ",
            initialCasPassword = "cas-secret-A",
            initialZfPassword = "zf-secret-A",
            initialZfLoggedIn = false,
        )
        coEvery {
            fixture.casClient.serviceTicket(
                "TGT-A",
                SchoolConfig.ZF_SSO_URL,
                SchoolConfig.ZF_SSO_LOGIN_TOKEN,
            )
        } returns "ST-ZF-TEST"
        coEvery { fixture.zfAuthClient.loginWithServiceTicket("ST-ZF-TEST") } returns ZfLoginOutcome.Success

        assertTrue(fixture.controller.trySilentReloginZf())

        assertTrue(fixture.zfLoggedIn)
        assertTrue(fixture.zfLoginAt > 0L)
        assertEquals("20240001", fixture.zfHint)
        assertNull(fixture.zfPassword)
        assertEquals(1L, fixture.controller.zfSessionVersion.value)
        assertEquals(0L, fixture.controller.zfAccountEpoch.value)

        coVerify(exactly = 1) {
            fixture.casClient.serviceTicket(
                "TGT-A",
                SchoolConfig.ZF_SSO_URL,
                SchoolConfig.ZF_SSO_LOGIN_TOKEN,
            )
        }
        coVerify(exactly = 1) { fixture.zfAuthClient.loginWithServiceTicket("ST-ZF-TEST") }
        coVerify(exactly = 0) { fixture.casClient.login(any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { fixture.zfAuthClient.loginNative(any(), any(), any()) }
        coVerify(exactly = 0) { fixture.cacheStore.clearOwner(any()) }
    }

    @Test
    fun inFlightSilentZfSsoDoesNotCommitAfterAutoReloginDisabled() = runTest {
        val fixture = Fixture(
            initialCasHint = "20240001",
            initialZfHint = "20240001",
            initialCasPassword = "cas-secret-A",
            initialZfPassword = "zf-secret-A",
            initialZfLoggedIn = false,
        )
        val gate = CompletableDeferred<ZfLoginOutcome>()
        coEvery {
            fixture.casClient.serviceTicket(
                "TGT-A",
                SchoolConfig.ZF_SSO_URL,
                SchoolConfig.ZF_SSO_LOGIN_TOKEN,
            )
        } returns "ST-ZF-TEST"
        coEvery { fixture.zfAuthClient.loginWithServiceTicket("ST-ZF-TEST") } coAnswers { gate.await() }

        val attempt = async { fixture.controller.trySilentReloginZf() }
        runCurrent()
        coVerify(exactly = 1) { fixture.zfAuthClient.loginWithServiceTicket("ST-ZF-TEST") }

        fixture.controller.setAutoReloginEnabled(false)
        assertFalse(fixture.autoEnabled)
        assertNull(fixture.casPassword)
        assertNull(fixture.zfPassword)

        gate.complete(ZfLoginOutcome.Success)
        assertFalse(attempt.await())
        assertFalse(fixture.zfLoggedIn)
        assertEquals("20240001", fixture.zfHint)
        assertEquals(0L, fixture.controller.zfSessionVersion.value)
        assertEquals(0L, fixture.controller.zfAccountEpoch.value)
    }

    private class Fixture(
        initialCasHint: String?,
        initialZfHint: String?,
        initialCasPassword: String?,
        initialZfPassword: String?,
        initialZfLoggedIn: Boolean,
    ) {
        var autoEnabled: Boolean = true
        var casHint: String? = initialCasHint
        var zfHint: String? = initialZfHint
        var casPassword: String? = initialCasPassword
        var zfPassword: String? = initialZfPassword
        var casTgt: String? = "TGT-A"
        var casIssuedAt: Long = 100L
        var zfLoggedIn: Boolean = initialZfLoggedIn
        var zfLoginAt: Long = 200L

        val tokenStore = mockk<TokenStore>(relaxed = true).also { store ->
            every { store.autoReloginEnabled } answers { this@Fixture.autoEnabled }
            every { store.autoReloginEnabled = any() } answers { this@Fixture.autoEnabled = firstArg() }

            every { store.casTgt } answers { this@Fixture.casTgt }
            every { store.casTgt = any() } answers { this@Fixture.casTgt = firstArg() }
            every { store.casTgtIssuedAt } answers { this@Fixture.casIssuedAt }
            every { store.casTgtIssuedAt = any() } answers { this@Fixture.casIssuedAt = firstArg() }
            every { store.casAccountHint } answers { this@Fixture.casHint }
            every { store.casAccountHint = any() } answers { this@Fixture.casHint = firstArg() }
            every { store.casSavedPassword } answers { this@Fixture.casPassword }
            every { store.casSavedPassword = any() } answers { this@Fixture.casPassword = firstArg() }

            every { store.zfLoggedIn } answers { this@Fixture.zfLoggedIn }
            every { store.zfLoggedIn = any() } answers { this@Fixture.zfLoggedIn = firstArg() }
            every { store.zfLoginAt } answers { this@Fixture.zfLoginAt }
            every { store.zfLoginAt = any() } answers { this@Fixture.zfLoginAt = firstArg() }
            every { store.zfAccountHint } answers { this@Fixture.zfHint }
            every { store.zfAccountHint = any() } answers { this@Fixture.zfHint = firstArg() }
            every { store.zfSavedPassword } answers { this@Fixture.zfPassword }
            every { store.zfSavedPassword = any() } answers { this@Fixture.zfPassword = firstArg() }
            every { store.clearSavedCredentials() } answers {
                this@Fixture.casPassword = null
                this@Fixture.zfPassword = null
            }
        }
        val casClient = mockk<CasClient>(relaxed = true)
        val zfAuthClient = mockk<ZfAuthClient>(relaxed = true)
        val cacheStore = mockk<EncryptedCacheStore>(relaxed = true)

        val controller = AuthSessionController(
            tokenStore = tokenStore,
            casClient = casClient,
            zfAuthClient = zfAuthClient,
            cacheStore = cacheStore,
            portalCookieJar = MemoryCookieJar(),
            libCookieJar = MemoryCookieJar(),
            bpmCookieJar = MemoryCookieJar(),
            zfCookieJar = MemoryCookieJar(),
        )
    }
}
