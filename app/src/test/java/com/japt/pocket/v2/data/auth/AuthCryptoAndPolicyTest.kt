package com.japt.pocket.v2.data.auth

import com.japt.pocket.v2.core.crypto.Crypto
import com.japt.pocket.v2.domain.auth.CasTokenPolicy
import com.japt.pocket.v2.domain.auth.LoginInput
import com.japt.pocket.v2.domain.auth.appendCasTicket
import com.japt.pocket.v2.core.network.casServiceFromCasLocation
import com.japt.pocket.v2.core.network.looksLikeCasLoginUrl
import com.japt.pocket.v2.domain.auth.looksLikeTgtGone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPublicKey
import java.util.Base64
import javax.crypto.Cipher

class AuthCryptoAndPolicyTest {

    @Test
    fun casRawHexEncryptionProducesDeterministicHex() {
        val mod = "00b5eeb166e069920e80bebd1fea4829d3d1f3216f2aabe79b6c47a3c18dcee5fd22c2e7ac519cab59198ece036dcf289ea8201e2a0b9ded307f8fb704136eaeb670286f5ad44e691005ba9ea5af04ada5367cd724b5a26fdb5120cc95b6431604bd219c6b7d83a6f8f24b43918ea988a76f93c333aa5a20991493d4eb1117e7b1"
        val key = Crypto.rsaPublicKeyFromHex(mod, "010001")
        val cipher1 = Crypto.encryptRawHex("test123", key)
        val cipher2 = Crypto.encryptRawHex("test123", key)
        assertEquals(cipher1, cipher2)
        assertTrue(cipher1.all { it in '0'..'9' || it in 'a'..'f' })
        assertTrue(cipher1.length >= 256)
    }

    @Test
    fun zfRsaPasswordRoundTripsWithPrivateKey() {
        val kpg = KeyPairGenerator.getInstance("RSA").apply { initialize(1024) }
        val pair = kpg.generateKeyPair()
        val pub = pair.public as RSAPublicKey
        val modB64 = Base64.getEncoder().encodeToString(pub.modulus.toByteArray())
        val expB64 = Base64.getEncoder().encodeToString(pub.publicExponent.toByteArray())

        val encryptedB64 = Crypto.encryptZfPassword("Pass@2026!", modB64, expB64)
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding").apply {
            init(Cipher.DECRYPT_MODE, pair.private)
        }
        val plain = String(cipher.doFinal(Base64.getDecoder().decode(encryptedB64)), Charsets.UTF_8)
        assertEquals("Pass@2026!", plain)
    }

    @Test
    fun casTicketHelpersParseServiceAndDetectTgtGone() {
        assertEquals("https://a.com/x?ticket=ST-1", appendCasTicket("https://a.com/x", "ST-1"))
        assertEquals("https://a.com/x?a=1&ticket=ST-1", appendCasTicket("https://a.com/x?a=1", "ST-1"))
        assertTrue(looksLikeTgtGone("TGT :TGT-1-abc已失效", 500))
        assertTrue(looksLikeTgtGone("", 404))
        assertFalse(looksLikeTgtGone("ok", 200))
        assertTrue(looksLikeCasLoginUrl("https://cas.japt.com.cn:6080/lyuapServer/login"))
        assertEquals(
            "https://lib.japt.com.cn:8090/opac/special/toOpac",
            casServiceFromCasLocation(
                "https://cas.japt.com.cn:6080/lyuapServer/login?service=https%3A%2F%2Flib.japt.com.cn%3A8090%2Fopac%2Fspecial%2FtoOpac",
            ),
        )
        assertNull(casServiceFromCasLocation("https://cas.japt.com.cn:6080/lyuapServer/login"))
    }

    @Test
    fun casTokenPolicyReliesOnlyOnPresenceNotLocalTimer() {
        assertTrue(CasTokenPolicy.isUsable("TGT-123"))
        assertFalse(CasTokenPolicy.isUsable(""))
        assertNotNull(CasTokenPolicy.estimatedExpiryAt("TGT-123", 1000L))
        assertNull(CasTokenPolicy.estimatedExpiryAt("TGT-123", 0L))
    }

    @Test
    fun loginInputDetectsFullWidthAndConvertsToHalfWidth() {
        assertNull(LoginInput.inspect("20260001"))
        assertEquals(LoginInput.Issue.FullWidth, LoginInput.inspect("２０２６"))
        assertEquals("2026 !", LoginInput.toHalfWidth("２０２６　！"))
        assertEquals(LoginInput.Issue.NonAscii, LoginInput.inspect("密码123"))
    }
}
