package com.japt.pocket.v2.data.auth

import com.japt.pocket.v2.domain.auth.AuthIdentityPolicy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AuthIdentityPolicyTest {
    @Test
    fun sameStudentReconnectKeepsIndependentAccounts() {
        assertTrue(AuthIdentityPolicy.isSameAccount("20240101", "20240101"))
        assertTrue(AuthIdentityPolicy.isSameAccount(" 20240101 ", "20240101"))
        assertFalse(AuthIdentityPolicy.isAccountSwitch("20240101", "20240101"))
    }

    @Test
    fun firstLoginAfterSignOutIsTreatedAsNewIdentity() {
        // signOut 会清空账号提示；此时即使是原学号也应视为全新会话，而不是续连。
        assertFalse(AuthIdentityPolicy.isSameAccount(null, "20240101"))
        assertFalse(AuthIdentityPolicy.isSameAccount("", "20240101"))
        assertFalse(AuthIdentityPolicy.isSameAccount("   ", "20240101"))
        assertTrue(AuthIdentityPolicy.isAccountSwitch(null, "20240101"))
        assertTrue(AuthIdentityPolicy.isAccountSwitch("", "20240101"))
    }

    @Test
    fun differentStudentIsAccountSwitch() {
        assertFalse(AuthIdentityPolicy.isSameAccount("20240101", "20240102"))
        assertTrue(AuthIdentityPolicy.isAccountSwitch("20240101", "20240102"))
        assertFalse(AuthIdentityPolicy.isSameAccount("20240101", null))
    }
}
