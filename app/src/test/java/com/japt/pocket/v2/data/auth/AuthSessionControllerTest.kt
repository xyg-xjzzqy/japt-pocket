package com.japt.pocket.v2.data.auth

import com.japt.pocket.v2.core.network.MemoryCookieJar
import com.japt.pocket.v2.data.db.EncryptedCacheStore
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AuthSessionControllerTest {

    @Test
    fun inFlightLoginDoesNotReenableAutoReloginOrPersistPasswordAfterToggleOff() = runTest {
        val fixture = Fixture()
        val gate = CompletableDeferred<CasClient.LoginResult>()
        coEvery { fixture.casClient.login(any(), any(), any(), any(), any(), any()) } coAnswers { gate.await() }

        val login = launch {
            fixture.controller.loginCas(
                account = "20240001",
                password = "new-secret",
                captcha = null,
                captchaCode = null,
                otpCode = null,
                rememberCredentials = true,
            )
        }
        runCurrent()
        coVerify(exactly = 1) { fixture.casClient.login(any(), any(), any(), any(), any(), any()) }

        // 用户在密码登录仍在途时关闭自动保持登录。
        fixture.controller.setAutoReloginEnabled(false)
        assertFalse(fixture.autoEnabled)
        gate.complete(CasClient.LoginResult(tgt = "TGT-NEW", ticket = "ST-NEW"))
        login.join()

        // 登录结果仍应提交，但保活偏好和凭据都不能被旧请求重新写回。
        assertEquals("TGT-NEW", fixture.casTgt)
        assertEquals("20240001", fixture.casHint)
        assertFalse(fixture.autoEnabled)
        assertNull(fixture.casPassword)
        assertNull(fixture.zfPassword)
        assertEquals(1L, fixture.controller.casSessionVersion.value)
        val info = fixture.controller.accountInfo.value
        assertTrue(info.casConnected)
        assertEquals("20240001", info.casAccountHint)
        assertFalse(info.autoReloginEnabled)
        assertFalse(info.hasSavedCredentials)
    }

    @Test
    fun loginWithRememberDisabledClearsOnlyOwnCredentialAndKeepsAutoReloginPreference() = runTest {
        val fixture = Fixture()
        fixture.zfHint = "20240002"
        fixture.zfPassword = "unrelated-zf-secret"
        coEvery { fixture.casClient.login(any(), any(), any(), any(), any(), any()) } returns
            CasClient.LoginResult(tgt = "TGT-NEW", ticket = null)

        fixture.controller.loginCas(
            account = "20240001",
            password = "new-secret",
            captcha = null,
            captchaCode = null,
            otpCode = null,
            rememberCredentials = false,
        )

        assertEquals("TGT-NEW", fixture.casTgt)
        assertTrue(fixture.autoEnabled)
        assertNull(fixture.casPassword)
        assertEquals("unrelated-zf-secret", fixture.zfPassword)
        assertEquals("20240002", fixture.zfHint)
        verify(exactly = 0) { fixture.tokenStore.clearSavedCredentials() }
    }

    @Test
    fun inFlightZfLoginDoesNotReenableAutoReloginOrPersistPasswordAfterToggleOff() = runTest {
        val fixture = Fixture()
        fixture.zfHint = "20240009"
        fixture.casPassword = "cas-secret"
        val gate = CompletableDeferred<ZfLoginOutcome>()
        coEvery { fixture.zfAuthClient.loginNative(any(), any(), any()) } coAnswers { gate.await() }

        val login = async {
            fixture.controller.loginZfNative(
                account = "20240001",
                password = "new-zf-secret",
                captchaCode = null,
                rememberCredentials = true,
            )
        }
        runCurrent()
        coVerify(exactly = 1) { fixture.zfAuthClient.loginNative("20240001", "new-zf-secret", null) }

        // 用户在教务密码登录仍在途时关闭自动保持登录。
        fixture.controller.setAutoReloginEnabled(false)
        assertFalse(fixture.autoEnabled)
        assertNull(fixture.casPassword)
        assertNull(fixture.zfPassword)

        gate.complete(ZfLoginOutcome.Success)
        val outcome = login.await()

        // 本次教务登录仍能提交，但保活偏好不能被旧请求重新开启，密码也不能被恢复或重新保存。
        assertTrue(outcome is ZfLoginOutcome.Success)
        assertTrue(fixture.zfLoggedIn)
        assertEquals("20240001", fixture.zfHint)
        assertFalse(fixture.autoEnabled)
        assertNull(fixture.casPassword)
        assertNull(fixture.zfPassword)
        assertEquals(1L, fixture.controller.zfSessionVersion.value)
        verify(exactly = 0) { fixture.tokenStore.autoReloginEnabled = true }
    }

    @Test
    fun explicitZfLoginWithRememberDisabledKeepsUnrelatedSavedCasCredential() = runTest {
        val fixture = Fixture()
        fixture.casHint = "20240001"
        fixture.casPassword = "cas-secret"
        fixture.zfHint = "20240009"
        fixture.zfPassword = "old-zf-secret"
        coEvery {
            fixture.zfAuthClient.loginNative("20240002", "new-zf-secret", null)
        } returns ZfLoginOutcome.Success

        val outcome = fixture.controller.loginZfNative(
            account = "20240002",
            password = "new-zf-secret",
            captchaCode = null,
            rememberCredentials = false,
        )

        assertTrue(outcome is ZfLoginOutcome.Success)
        assertTrue(fixture.autoEnabled)
        assertEquals("cas-secret", fixture.casPassword)
        assertEquals("20240001", fixture.casHint)
        assertNull(fixture.zfPassword)
        assertEquals("20240002", fixture.zfHint)
        verify(exactly = 0) { fixture.tokenStore.clearSavedCredentials() }
    }

    @Test
    fun zfAccountSwitchPublishesNewSessionVersionOnlyAfterOldCacheWasCleared() = runTest {
        val fixture = Fixture()
        fixture.zfLoggedIn = true
        fixture.zfHint = "20240001"
        val clearing = CompletableDeferred<Unit>()
        val allowClear = CompletableDeferred<Unit>()
        coEvery { fixture.zfAuthClient.loginNative("20240002", any(), any()) } returns ZfLoginOutcome.Success
        coEvery { fixture.cacheStore.clearOwner(com.japt.pocket.v2.domain.auth.AuthKind.ZF) } coAnswers {
            clearing.complete(Unit)
            allowClear.await()
        }

        val login = async {
            fixture.controller.loginZfNative("20240002", "new-secret", captchaCode = null, rememberCredentials = false)
        }
        runCurrent()
        clearing.await()

        // 账号代次已推进以拦住旧账号写入；但版本尚未广播，课表页不会把“旧列表仍在”的瞬间当成同步完成。
        assertEquals(1L, fixture.controller.zfAccountEpoch.value)
        assertEquals(1L, fixture.controller.zfSessionVersion.value)

        allowClear.complete(Unit)
        val outcome = login.await()
        assertTrue(outcome is ZfLoginOutcome.Success)
        assertEquals(2L, fixture.controller.zfSessionVersion.value)
        assertEquals("20240002", fixture.controller.accountInfo.value.zfAccountHint)
    }

    private class Fixture {
        var autoEnabled: Boolean = true
        var casTgt: String? = "TGT-OLD"
        var casIssuedAt: Long = 100L
        var casHint: String? = "20240001"
        var casPassword: String? = "old-secret"
        var zfLoggedIn: Boolean = false
        var zfLoginAt: Long = 0L
        var zfHint: String? = null
        var zfPassword: String? = "old-zf-secret"

        val tokenStore = mockk<TokenStore>(relaxed = true).also { store ->
            every { store.autoReloginEnabled } answers { autoEnabled }
            every { store.autoReloginEnabled = any() } answers { autoEnabled = firstArg() }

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

            every { store.hasSavedCredentials() } answers {
                (!casHint.isNullOrBlank() && !casPassword.isNullOrBlank()) ||
                    (!zfHint.isNullOrBlank() && !zfPassword.isNullOrBlank())
            }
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
