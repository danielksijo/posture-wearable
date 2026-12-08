package org.posturewearable.app.domain

import org.posturewearable.app.Protocol

object RetryPolicy {
    fun delay(attempt: Int, jitter: Long): Long =
        ((1000L shl attempt.coerceIn(0, 5)) + jitter.coerceIn(0, 400)).coerceAtMost(30_000)
}

data class Totals(val good: Long = 0, val tilted: Long = 0, val moving: Long = 0, val alerts: Long = 0) {
    val score: Int? get() = (good + tilted).takeIf { it > 0 }?.let { (100.0 * good / it).toInt() }
    val tracked: Long get() = good + tilted + moving
    operator fun plus(other: Totals) = Totals(good + other.good, tilted + other.tilted,
        moving + other.moving, alerts + other.alerts)
}

object Analytics {
    fun interval(previous: Protocol.Tilt, next: Protocol.Tilt): Totals {
        val time = (next.uptimeMs - previous.uptimeMs) and 0xffffffffL
        if (previous.id != next.id || !previous.calibrated || !next.calibrated ||
            time !in 1..800 || next.state == Protocol.State.UNKNOWN) return Totals()
        val opened = next.state == Protocol.State.ALERT && previous.state != Protocol.State.ALERT &&
            previous.state != Protocol.State.UNKNOWN
        if (previous.moving) return Totals(moving = time, alerts = if (opened) 1 else 0)
        return when (previous.state) {
            Protocol.State.NEUTRAL -> Totals(good = time, alerts = if (opened) 1 else 0)
            Protocol.State.PENDING, Protocol.State.ALERT -> Totals(tilted = time, alerts = if (opened) 1 else 0)
            Protocol.State.MOVING -> Totals(moving = time, alerts = if (opened) 1 else 0)
            Protocol.State.UNKNOWN -> Totals()
        }
    }

    fun quiet(now: Int, start: Int, end: Int): Boolean = when {
        start == end -> false
        start < end -> now in start until end
        else -> now >= start || now < end
    }

    fun streak(dailyGood: List<Long>, goal: Long) = dailyGood.takeWhile { it >= goal }.size
}
