package com.japt.pocket.v2.data.widget

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class WidgetReminderTicketTest {
    @Test
    fun onlyExactAccountCourseAndOccurrenceCanConsumeATicket() {
        val encoded = WidgetReminderTicket.encode(
            requestCode = 20001,
            generation = 7L,
            courseId = 42L,
            startMs = 1_800_000_000_000L,
        )

        assertTrue(WidgetReminderTicket.matches(encoded, 20001, 7L, 42L, 1_800_000_000_000L))
        assertFalse(WidgetReminderTicket.matches(encoded, 20001, 8L, 42L, 1_800_000_000_000L))
        assertFalse(WidgetReminderTicket.matches(encoded, 20002, 7L, 42L, 1_800_000_000_000L))
        assertFalse(WidgetReminderTicket.matches(encoded, 20001, 7L, 43L, 1_800_000_000_000L))
        assertFalse(WidgetReminderTicket.matches(encoded, 20001, 7L, 42L, 1_800_000_060_000L))
        assertFalse(WidgetReminderTicket.matches("malformed", 20001, 7L, 42L, 1_800_000_000_000L))
    }

    @Test
    fun sessionLockSerializesSnapshotAndAlarmTransitions() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val secondEnteredWhileHeld = AtomicBoolean(false)
        val first = Thread {
            WidgetSessionState.withLock {
                entered.countDown()
                release.await(2, TimeUnit.SECONDS)
            }
        }
        first.start()
        assertTrue(entered.await(2, TimeUnit.SECONDS))
        val second = Thread {
            WidgetSessionState.withLock { secondEnteredWhileHeld.set(true) }
        }
        second.start()
        second.join(150)
        assertFalse(secondEnteredWhileHeld.get())
        release.countDown()
        first.join(2_000)
        second.join(2_000)
        assertTrue(secondEnteredWhileHeld.get())
        assertFalse(second.isAlive)
    }
}
