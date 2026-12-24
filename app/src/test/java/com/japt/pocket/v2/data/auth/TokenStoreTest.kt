package com.japt.pocket.v2.data.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TokenStoreTest {
    private val tokenKey = TokenStore.CHARGING_TOKEN_KEY
    private val mobileKey = "issks_charge_mobile"
    private val recordKey = "issks_charge_last_record"

    private fun newStore(): TokenStore = TokenStore(InMemorySharedPreferences())

    @Test
    fun commitSecretIfToken_writesAndClearsOnlyWhenTokenMatches() {
        val store = newStore()
        store.putSecret(tokenKey, "token-a")
        store.putSecret(mobileKey, "13800000000")

        assertTrue(store.commitSecretIfToken("token-a", mobileKey, "13800000001"))
        assertEquals("13800000001", store.getSecret(mobileKey))
        assertTrue(store.commitSecretIfToken("token-a", mobileKey, null))
        assertNull(store.getSecret(mobileKey))
    }

    @Test
    fun staleTokenCannotOverwriteOrClearNewAccountSecrets() {
        val store = newStore()
        store.putSecret(tokenKey, "token-new")
        store.putSecret(mobileKey, "13900000000")
        store.putSecret(recordKey, "222")

        assertFalse(store.commitSecretIfToken("token-old", mobileKey, "13800000000"))
        assertFalse(store.commitSecretIfToken("token-old", recordKey, "333"))
        assertFalse(store.commitSecretIfToken("token-old", recordKey, null))
        assertEquals("13900000000", store.getSecret(mobileKey))
        assertEquals("222", store.getSecret(recordKey))
    }

    @Test
    fun blankExpectedTokenNeverWritesEvenWhenStoredTokenIsBlank() {
        val store = newStore()
        store.putSecret(tokenKey, "")
        store.putSecret(mobileKey, "13900000000")

        assertFalse(store.commitSecretIfToken("", mobileKey, "13800000000"))
        assertFalse(store.commitSecretIfToken("   ", mobileKey, null))
        assertEquals("13900000000", store.getSecret(mobileKey))
    }
}
