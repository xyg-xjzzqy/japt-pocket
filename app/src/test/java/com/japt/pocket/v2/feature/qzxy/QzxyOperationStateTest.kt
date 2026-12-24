package com.japt.pocket.v2.feature.qzxy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QzxyOperationStateTest {
    @Test
    fun lateOwnerCannotClearOrReleaseAnotherOperation() {
        val gate = QzxyOperationGate()
        val first = requireNotNull(gate.begin())
        assertNull("忙碌期间必须拒绝第二个写操作", gate.begin())
        assertFalse(gate.release(-1L))
        assertTrue(gate.isOwner(first))

        assertTrue(gate.release(first))
        val second = requireNotNull(gate.begin())
        assertTrue(second != first)
        assertFalse("旧操作 finally 重复释放不得清掉新票据", gate.release(first))
        assertTrue(gate.isOwner(second))
    }

    @Test
    fun logoutClearInvalidatesInFlightOwnerAndAllowsFreshLogin() {
        val gate = QzxyOperationGate()
        val old = requireNotNull(gate.begin())
        gate.clear()

        assertFalse(gate.isOwner(old))
        assertFalse(gate.release(old))
        val fresh = requireNotNull(gate.begin())
        assertTrue(fresh != old)
        assertTrue(gate.isOwner(fresh))
    }

    @Test
    fun candidateIsUsableStrictlyBeforeDeadlineAndExpiresAtBoundary() {
        val issued = issueQzxyCandidateCode("12345678", remainTimes = 2, nowMillis = 1_000L)

        assertEquals(2, issued.remainTimes)
        assertEquals(181_000L, issued.expiresAtMillis)
        assertTrue(issued.isActiveAt(180_999L))
        assertEquals(1L, issued.remainingValidityMs(180_999L))
        assertFalse("到服务端有效期边界即失效，不能确认旧码", issued.isActiveAt(181_000L))
        assertFalse(issued.isActiveAt(190_000L))
        assertEquals(0L, issued.remainingValidityMs(190_000L))
    }
}
