package org.posturewearable.app.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.posturewearable.app.domain.Totals

@Entity(tableName = "minute_aggregate", primaryKeys = ["slot", "minuteEpoch"])
data class Minute(val slot: Int, val minuteEpoch: Long, val goodMs: Long = 0, val tiltMs: Long = 0,
                  val movingMs: Long = 0, val alerts: Long = 0, val flexSum: Double = 0.0,
                  val lateralSum: Double = 0.0, val measured: Int = 0) {
    fun totals() = Totals(goodMs, tiltMs, movingMs, alerts)
}

@Entity(tableName = "event")
data class Event(@PrimaryKey(autoGenerate = true) val id: Long = 0, val time: Long, val type: String, val value: String)

@Entity(tableName = "session")
data class Session(@PrimaryKey val started: Long, val ended: Long? = null, val device: String)

@Dao
interface Tracking {
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun ensure(minute: Minute)
    @Query("UPDATE minute_aggregate SET goodMs=goodMs+:good, tiltMs=tiltMs+:tilt, movingMs=movingMs+:moving, " +
        "alerts=alerts+:alerts, flexSum=flexSum+:flex, lateralSum=lateralSum+:lateral, measured=measured+:measured " +
        "WHERE slot=:slot AND minuteEpoch=:time")
    suspend fun add(slot: Int, time: Long, good: Long, tilt: Long, moving: Long, alerts: Long,
                    flex: Double, lateral: Double, measured: Int)
    @Transaction
    suspend fun record(rows: List<Minute>) {
        for (row in rows) {
            ensure(Minute(row.slot, row.minuteEpoch))
            add(row.slot, row.minuteEpoch, row.goodMs, row.tiltMs, row.movingMs,
                row.alerts, row.flexSum, row.lateralSum, row.measured)
        }
    }
    @Insert suspend fun event(event: Event)
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun save(session: Session)
    @Query("UPDATE session SET ended=:time WHERE ended IS NULL") suspend fun closeSessions(time: Long)
    @Query("SELECT * FROM minute_aggregate WHERE minuteEpoch>=:since ORDER BY minuteEpoch")
    fun observe(since: Long): Flow<List<Minute>>
    @Query("SELECT * FROM minute_aggregate ORDER BY minuteEpoch") suspend fun all(): List<Minute>
    @Query("SELECT * FROM event ORDER BY time DESC LIMIT 100") fun events(): Flow<List<Event>>
    @Query("SELECT * FROM session ORDER BY started DESC LIMIT 30") fun sessions(): Flow<List<Session>>
    @Query("DELETE FROM minute_aggregate WHERE minuteEpoch<:before") suspend fun pruneMinutes(before: Long)
    @Query("DELETE FROM event WHERE time<:before") suspend fun pruneEvents(before: Long)
    @Query("DELETE FROM session WHERE started<:before") suspend fun pruneSessions(before: Long)
}

@Database(entities = [Minute::class, Event::class, Session::class], version = 1, exportSchema = true)
abstract class WearableDatabase : RoomDatabase() {
    abstract fun tracking(): Tracking
    companion object {
        @Volatile private var db: WearableDatabase? = null
        fun get(context: Context): WearableDatabase = db ?: synchronized(this) {
            db ?: Room.databaseBuilder(context.applicationContext, WearableDatabase::class.java,
                "posture-tracking-v2.db").build().also { db = it }
        }
    }
}

private val Context.preferences by preferencesDataStore("wearable_settings")
data class Options(val address: String = "", val goal: Int = 30, val vibrate: Boolean = false,
                   val theme: Int = 0, val onBoot: Boolean = false, val retention: Int = 90)

class SettingsStore(context: Context) {
    private val settings = context.applicationContext.preferences
    private val address = stringPreferencesKey("device_address")
    private val goal = intPreferencesKey("goal_minutes")
    private val vibration = booleanPreferencesKey("phone_vibration")
    private val theme = intPreferencesKey("theme")
    private val boot = booleanPreferencesKey("on_boot")
    private val retention = intPreferencesKey("retention")
    val flow = settings.data.map { Options(it[address].orEmpty(), it[goal] ?: 30,
        it[vibration] ?: false, it[theme] ?: 0, it[boot] ?: false, it[retention] ?: 90) }

    suspend fun remember(value: String) { settings.edit { it[address] = value } }
    suspend fun goal(value: Int) { settings.edit { it[goal] = value.coerceIn(5, 240) } }
    suspend fun vibrate(value: Boolean) { settings.edit { it[vibration] = value } }
    suspend fun theme(value: Int) { settings.edit { it[theme] = value.coerceIn(0, 2) } }
    suspend fun onBoot(value: Boolean) { settings.edit { it[boot] = value } }
    suspend fun retention(value: Int) { settings.edit { it[retention] = value.coerceIn(7, 365) } }
}
