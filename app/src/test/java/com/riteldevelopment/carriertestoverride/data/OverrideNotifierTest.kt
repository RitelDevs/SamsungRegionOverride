package com.riteldevelopment.carriertestoverride.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class OverrideNotifierTest {
    @Test fun failedReplacementIsRetriedWithoutInvalidatingTheOtherSim() {
        val posted = mutableMapOf(1 to "active", 2 to "other")
        assertThrows(IllegalStateException::class.java) {
            posted.postIfChanged(1, "check") { error("Notification manager unavailable") }
        }
        assertFalse(1 in posted)
        val deliveries = mutableListOf<Int>()
        repeat(2) {
            posted.postIfChanged(1, "check") { deliveries += 1 }
            posted.postIfChanged(2, "other") { deliveries += 2 }
        }
        assertEquals(listOf(1), deliveries)
        assertEquals(mapOf(1 to "check", 2 to "other"), posted)
    }
}
