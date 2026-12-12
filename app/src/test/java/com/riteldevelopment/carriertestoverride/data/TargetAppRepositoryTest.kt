package com.riteldevelopment.carriertestoverride.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class TargetAppRepositoryTest {
    private val installed = TargetApp("com.example.Store", "Galaxy Store", installed = true)
    private val removed = TargetApp("com.old.store", "GALAXY STORE", installed = false)
    private val maps = TargetApp("com.example.maps", "Maps", installed = true)
    private val targets = listOf(installed, removed, maps)

    @Test
    fun pastedPackageMatchesWithoutSurroundingWhitespace() {
        assertEquals(listOf(installed), targets.matchingTargets("  COM.Example.STORE\n"))
        assertEquals(listOf(removed), targets.matchingTargets("OLD.Store"))
    }

    @Test
    fun labelSearchPreservesBothPackagesAndOriginalOrder() {
        assertEquals(listOf(installed, removed), targets.matchingTargets("gAlAxY st"))
        assertEquals(emptyList<TargetApp>(), targets.matchingTargets("missing"))
        assertSame(targets, targets.matchingTargets("\t "))
    }
}
