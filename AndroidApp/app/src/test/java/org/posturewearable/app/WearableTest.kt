package org.posturewearable.app

import org.junit.Assert.*
import org.junit.Test
import org.posturewearable.app.domain.Analytics
import org.posturewearable.app.domain.RetryPolicy
import org.posturewearable.app.domain.Totals

class WearableTest {
    private fun hex(value: String) = value.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test fun commonV1Fixtures() {
        val source = checkNotNull(javaClass.classLoader?.getResourceAsStream("vectors.txt"))
        val packets = source.bufferedReader().useLines { lines -> lines.filter { it.isNotBlank() }.associate {
            val (name, bytes) = it.split(' ')
            name to hex(bytes)
        } }
        val tilt = Protocol.decode(packets.getValue("tilt")) as Protocol.Tilt
        assertEquals(-20.0, tilt.roll!!, 0.01)
        assertEquals(Protocol.State.ALERT, tilt.state)
        assertArrayEquals(packets.getValue("threshold"), Protocol.command(Protocol.SET_THRESHOLD, 42, 2050))
        assertNull(Protocol.decode(byteArrayOf(1, 2, 4)))
        assertNull(Protocol.decode(ByteArray(20).apply { this[0] = 1; this[1] = 99 }))
    }

    @Test fun extensionHandlesUnavailableValues() {
        val analog = Protocol.decode(hex("01090000FFFFFFFFFFFFFFFFFFFFFF0000000000")) as Protocol.Analog
        assertNull(analog.batteryMv)
        assertNull(analog.batteryPercent)
        assertTrue(analog.flex.all { it == null })
        val metrics = Protocol.decode(hex("010800015000CC0524FA0080FF00000400000000")) as Protocol.Metrics
        assertEquals(14.84, metrics.flexion!!, 0.01)
        assertEquals(-15.0, metrics.lateral!!, 0.01)
        assertNull(metrics.slouch)
        assertNull(metrics.lower)
        assertFalse((Protocol.decode(hex("0101010101030101000000010000000100000000")) as Protocol.Capabilities).extended)
    }

    @Test fun scoreAndGoalExcludeUnknownAndMovement() {
        assertNull(Totals(moving = 50).score)
        assertEquals(75, Totals(good = 300, tilted = 100, moving = 500, alerts = 8).score)
        assertEquals(2, Analytics.streak(listOf(40, 45, 20, 60), 30))
        val prior = Protocol.Tilt(0, 1, 500, true, true, false, 2.0, 1.0, 2.0, Protocol.State.NEUTRAL)
        val next = prior.copy(sequence = 2, uptimeMs = 700, state = Protocol.State.ALERT)
        assertEquals(Totals(good = 200, alerts = 1), Analytics.interval(prior, next))
        assertEquals(Totals(moving = 200, alerts = 1), Analytics.interval(prior.copy(moving = true), next))
        assertEquals(Totals(), Analytics.interval(prior, next.copy(calibrated = false)))
        assertEquals(Totals(), Analytics.interval(prior, next.copy(uptimeMs = 2000)))
    }

    @Test fun reconnectAndQuietHours() {
        assertEquals(1200L, RetryPolicy.delay(0, 200))
        assertEquals(4000L, RetryPolicy.delay(2, 0))
        assertEquals(30000L, RetryPolicy.delay(7, 200))
        assertTrue(Analytics.quiet(60, 1320, 420))
        assertFalse(Analytics.quiet(420, 1320, 420))
        assertFalse(Analytics.quiet(120, 120, 120))
    }
}
