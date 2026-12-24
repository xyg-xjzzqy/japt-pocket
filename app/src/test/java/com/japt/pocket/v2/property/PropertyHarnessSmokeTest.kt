package com.japt.pocket.v2.property

import io.kotest.property.Arb
import io.kotest.property.arbitrary.constant
import io.kotest.property.arbitrary.int
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PropertyHarnessSmokeTest {
    @Test
    fun `generated integers round trip through identity without losing information`() = forAll(
        Arb.int(),
        Arb.int(),
    ) { value, delta ->
        val changed = value + delta
        val restored = changed - delta
        assertEquals(value, restored)
    }

    @Test
    fun `assertion failures surface with the seed and input instead of becoming assumptions`() {
        val failure = assertThrows(AssertionError::class.java) {
            forAll(Arb.constant(2), attempts = 2) { value ->
                assertEquals("deliberately broken invariant", 1, value)
            }
        }
        assertTrue(failure.message.orEmpty().contains("seed="))
        assertTrue(failure.message.orEmpty().contains("input=2"))
        assertTrue(failure.cause is AssertionError)
    }
}
