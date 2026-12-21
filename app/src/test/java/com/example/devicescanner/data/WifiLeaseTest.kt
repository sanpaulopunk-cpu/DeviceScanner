package com.example.devicescanner.data

import org.junit.Assert.*
import org.junit.Test

class WifiLeaseTest {
    private val probes = mutableListOf<Int>()
    private val errors = mutableListOf<String>()
    private var released = 0

    private fun lease() = WifiLease<Int>({ probes.add(it) }, { errors.add(it) }) { released++ }

    @Test fun staysRegisteredWhileProbingAndSelecting() {
        val x = lease()
        x.available(1)
        x.available(1)
        assertEquals(listOf(1), probes)
        assertNull(x.networkFor(x.id))
        assertTrue(x.handOff())
        assertFalse(x.handOff())
        assertEquals(1, x.networkFor(x.id))
        assertNull(x.networkFor(null))
        assertNull(x.networkFor("different-session"))
        assertEquals(0, released)
        x.close()
        x.close()
        assertEquals(1, released)
        assertNull(x.networkFor(x.id))
    }

    @Test fun staleNotificationsCannotRestartAnAttempt() {
        val x = lease()
        x.close()
        val y = lease()
        y.available(2)
        x.available(1)
        x.lost(1)
        x.fail("late")
        assertEquals(listOf(2), probes)
        assertTrue(errors.isEmpty())
        assertTrue(y.handOff())
        assertNull(y.networkFor(x.id))
        assertEquals(2, y.networkFor(y.id))
        y.close()
        assertEquals(2, released)
    }

    @Test fun networkLossDuringProbeInvalidatesSocketFactory() {
        val x = lease()
        x.available(1)
        x.lost(2)
        assertEquals(1, x.network)
        x.lost(1)
        x.available(1)
        assertEquals(1, errors.size)
        assertEquals(1, released)
        assertFalse(x.handOff())
        assertNull(x.network)
        assertEquals(listOf(1), probes)
    }

    @Test fun lostAfterHandoffNeverUsesDefaultOrReplacementNetwork() {
        val x = lease()
        x.available(1)
        assertTrue(x.handOff())
        x.onFailure = { errors.add(it) }
        x.lost(1)
        x.available(2)
        assertEquals(1, errors.size)
        assertNull(x.networkFor(x.id))
        assertEquals(listOf(1), probes)
        assertEquals(1, released)
    }

    @Test fun networkReplacementRequiresAnotherUserSelection() {
        val x = lease()
        x.available(1)
        x.available(2)
        assertNull(x.network)
        assertEquals(listOf(1), probes)
        assertEquals(1, errors.size)
        assertEquals(1, released)
    }

    @Test fun unavailableIsFinalAndIsNotAProbe() {
        val x = lease()
        x.fail("unavailable")
        x.fail("timeout")
        x.available(2)
        assertEquals(listOf("unavailable"), errors)
        assertTrue(probes.isEmpty())
        assertEquals(1, released)
        assertNull(x.network)
    }
}
