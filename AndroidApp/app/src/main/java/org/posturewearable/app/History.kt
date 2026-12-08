package org.posturewearable.app

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.time.LocalDate

class History(context: Context) : SQLiteOpenHelper(context, "posture-history.db", null, 1) {
    data class Day(val date: String, val neutral: Long, val tilted: Long, val moving: Long, val alerts: Long)
    private data class Totals(var neutral: Long = 0, var tilted: Long = 0, var moving: Long = 0, var alerts: Long = 0)
    private val buffer = mutableMapOf<String, Totals>()

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE days(day TEXT PRIMARY KEY, neutral INTEGER NOT NULL," +
            " tilted INTEGER NOT NULL, moving INTEGER NOT NULL, alerts INTEGER NOT NULL)")
    }
    override fun onUpgrade(db: SQLiteDatabase, previous: Int, next: Int) = Unit

    fun record(previous: Protocol.State, duration: Long, alert: Boolean) {
        if (previous == Protocol.State.UNKNOWN || duration !in 1L..800L) return
        val stats = buffer.getOrPut(LocalDate.now().toString()) { Totals() }
        when (previous) {
            Protocol.State.NEUTRAL -> stats.neutral += duration
            Protocol.State.PENDING, Protocol.State.ALERT -> stats.tilted += duration
            Protocol.State.MOVING -> stats.moving += duration
            Protocol.State.UNKNOWN -> Unit
        }
        if (alert) ++stats.alerts
    }

    fun flush() {
        if (buffer.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            for ((day, totals) in buffer) {
                db.execSQL("INSERT OR IGNORE INTO days VALUES (?, 0, 0, 0, 0)", arrayOf(day))
                db.execSQL("UPDATE days SET neutral=neutral+?, tilted=tilted+?, moving=moving+?," +
                    " alerts=alerts+? WHERE day=?", arrayOf(totals.neutral, totals.tilted, totals.moving, totals.alerts, day))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        buffer.clear()
    }

    fun recent(limit: String? = "14"): List<Day> {
        flush()
        return readableDatabase.query("days", null, null, null, null, null, "day DESC", limit).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(Day(cursor.getString(0), cursor.getLong(1),
                    cursor.getLong(2), cursor.getLong(3), cursor.getLong(4)))
            }
        }
    }
}

