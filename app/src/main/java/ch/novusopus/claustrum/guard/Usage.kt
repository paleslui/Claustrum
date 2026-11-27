package ch.novusopus.claustrum.guard

import android.content.Context
import android.database.SQLException
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.Log
import ch.novusopus.claustrum.block.Periods
import ch.novusopus.claustrum.block.Sites
import ch.novusopus.claustrum.block.UsageSnapshot
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Usage counters on the device, per app and local clock hour: time in front
 * (screen on), opens, blocked attempts, dismissed notifications. Sites a
 * schedule names count under their [Sites.key],
 * pages caught by a keyword under "kw:" plus the keyword (blocked attempts
 * only); no other address is ever stored. They survive restarts and
 * reboots, and nothing ever leaves the phone. The statistics read the same table.
 *
 * The current hour and day are also kept in memory, so the guard can decide
 * without a query; every write updates both.
 */
class Usage private constructor(context: Context) : SQLiteOpenHelper(context, "usage.db", null, 2) {

    init {
        setWriteAheadLoggingEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE usage (
                hour_start INTEGER NOT NULL,
                day TEXT NOT NULL,
                pkg TEXT NOT NULL,
                fg_ms INTEGER NOT NULL DEFAULT 0,
                launches INTEGER NOT NULL DEFAULT 0,
                blocked INTEGER NOT NULL DEFAULT 0,
                notifications INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY (hour_start, pkg))"""
        )
        db.execSQL("CREATE INDEX usage_day ON usage (day)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) db.execSQL("ALTER TABLE usage ADD COLUMN notifications INTEGER NOT NULL DEFAULT 0")
    }

    private var hourKey = Long.MIN_VALUE
    private var dayKey = ""
    private val hourMs = HashMap<String, Long>()
    private val dayMs = HashMap<String, Long>()
    private val hourLaunches = HashMap<String, Int>()
    private val dayLaunches = HashMap<String, Int>()

    /** [pkg] was in front from [from] to [to]: split at every local hour. */
    @Synchronized
    fun addTime(pkg: String, from: Instant, to: Instant, zone: ZoneId = ZoneId.systemDefault()) {
        for (piece in Periods.splitByHour(from, to, zone)) add(piece.hourStart, pkg, ms = piece.ms)
    }

    @Synchronized
    fun addLaunch(pkg: String, at: ZonedDateTime) = add(Periods.hourStart(at), pkg, launches = 1)

    @Synchronized
    fun addBlocked(pkg: String, at: ZonedDateTime) = add(Periods.hourStart(at), pkg, blocked = 1)

    @Synchronized
    fun addNotification(pkg: String, at: ZonedDateTime) = add(Periods.hourStart(at), pkg, notifications = 1)

    /** One app's (or site's) totals over some time, for the statistics. */
    data class Row(val pkg: String, val ms: Long, val launches: Int, val blocked: Int, val notifications: Int)

    /** Totals per app from [from] (inclusive) to [to] (exclusive), most time first. */
    @Synchronized
    fun totals(from: ZonedDateTime, to: ZonedDateTime): List<Row> {
        val rows = mutableListOf<Row>()
        safely {
            readableDatabase.rawQuery(
                """SELECT pkg, SUM(fg_ms), SUM(launches), SUM(blocked), SUM(notifications) FROM usage
                   WHERE hour_start >= ? AND hour_start < ? GROUP BY pkg""",
                arrayOf(from.toInstant().toEpochMilli().toString(), to.toInstant().toEpochMilli().toString()),
            ).use { c ->
                while (c.moveToNext()) rows += Row(c.getString(0), c.getLong(1), c.getInt(2), c.getInt(3), c.getInt(4))
            }
        }
        return rows.sortedWith(compareByDescending<Row> { it.ms }.thenByDescending { it.launches + it.blocked + it.notifications })
    }

    /** Time in front per stretch: [starts] are consecutive boundaries, the result has one less entry. */
    @Synchronized
    fun series(starts: List<ZonedDateTime>, exclude: Set<String> = emptySet()): List<Long> {
        val result = MutableList(maxOf(0, starts.size - 1)) { 0L }
        if (result.isEmpty()) return result
        val bounds = starts.map { it.toInstant().toEpochMilli() }
        safely {
            readableDatabase.rawQuery(
                "SELECT hour_start, pkg, fg_ms FROM usage WHERE hour_start >= ? AND hour_start < ?",
                arrayOf(bounds.first().toString(), bounds.last().toString()),
            ).use { c ->
                while (c.moveToNext()) {
                    if (c.getString(1) in exclude || Sites.isKey(c.getString(1))) continue
                    val at = c.getLong(0)
                    val i = bounds.indexOfLast { it <= at }.coerceIn(0, result.size - 1)
                    result[i] += c.getLong(2)
                }
            }
        }
        return result
    }

    /**
     * Deletes the statistics. With [keepToday] (while locked) today's rows
     * stay: they are what the day's and the hour's limits count.
     */
    @Synchronized
    fun clearStatistics(now: ZonedDateTime, keepToday: Boolean) {
        if (!keepToday) {
            clear()
            return
        }
        val today = Periods.dayStart(now).toInstant().toEpochMilli()
        safely { writableDatabase.delete("usage", "hour_start < ?", arrayOf(today.toString())) }
    }

    /** The current hour and day, plus [live]: time not written yet for the apps on screen. */
    @Synchronized
    fun snapshot(now: ZonedDateTime, live: Map<String, Long> = emptyMap()): UsageSnapshot {
        ensure(now)
        val hour = HashMap(hourMs)
        val day = HashMap(dayMs)
        for ((pkg, ms) in live) {
            if (ms <= 0) continue
            hour.merge(pkg, ms, Long::plus)
            day.merge(pkg, ms, Long::plus)
        }
        return UsageSnapshot(hour, day, HashMap(hourLaunches), HashMap(dayLaunches))
    }

    /** Drops everything older than [days] days. */
    @Synchronized
    fun prune(now: ZonedDateTime, days: Long = KEEP_DAYS) {
        val cutoff = Periods.dayStart(now).minusDays(days).toInstant().toEpochMilli()
        safely { writableDatabase.delete("usage", "hour_start < ?", arrayOf(cutoff.toString())) }
    }

    @Synchronized
    fun clear() {
        safely { writableDatabase.delete("usage", null, null) }
        hourKey = Long.MIN_VALUE
        dayKey = ""
    }

    private fun add(hourStart: ZonedDateTime, pkg: String, ms: Long = 0, launches: Int = 0, blocked: Int = 0, notifications: Int = 0) {
        val hour = hourStart.toInstant().toEpochMilli()
        val day = hourStart.toLocalDate().toString()
        // The in-memory counts below go on even if the disk refuses, so limits keep working.
        safely {
            writableDatabase.execSQL(
                """INSERT INTO usage (hour_start, day, pkg, fg_ms, launches, blocked, notifications) VALUES (?, ?, ?, ?, ?, ?, ?)
                   ON CONFLICT (hour_start, pkg) DO UPDATE SET
                     fg_ms = fg_ms + excluded.fg_ms,
                     launches = launches + excluded.launches,
                     blocked = blocked + excluded.blocked,
                     notifications = notifications + excluded.notifications""",
                arrayOf<Any>(hour, day, pkg, ms, launches, blocked, notifications),
            )
        }
        if (hour == hourKey) {
            if (ms > 0) hourMs.merge(pkg, ms, Long::plus)
            if (launches > 0) hourLaunches.merge(pkg, launches, Int::plus)
        }
        if (day == dayKey) {
            if (ms > 0) dayMs.merge(pkg, ms, Long::plus)
            if (launches > 0) dayLaunches.merge(pkg, launches, Int::plus)
        }
    }

    /** Loads the current hour and day from disk when either has moved on. */
    private fun ensure(now: ZonedDateTime) {
        val hour = Periods.hourStart(now).toInstant().toEpochMilli()
        val day = now.toLocalDate().toString()
        if (hour == hourKey && day == dayKey) return
        hourMs.clear(); dayMs.clear(); hourLaunches.clear(); dayLaunches.clear()
        // Unreadable: count from zero in memory rather than stop the guard.
        safely {
            val db = readableDatabase
            db.rawQuery("SELECT pkg, fg_ms, launches FROM usage WHERE hour_start = ?", arrayOf(hour.toString())).use { c ->
                while (c.moveToNext()) {
                    hourMs[c.getString(0)] = c.getLong(1)
                    hourLaunches[c.getString(0)] = c.getInt(2)
                }
            }
            db.rawQuery("SELECT pkg, SUM(fg_ms), SUM(launches) FROM usage WHERE day = ? GROUP BY pkg", arrayOf(day)).use { c ->
                while (c.moveToNext()) {
                    dayMs[c.getString(0)] = c.getLong(1)
                    dayLaunches[c.getString(0)] = c.getInt(2)
                }
            }
        }
        if (dayKey != day) prune(now)
        hourKey = hour
        dayKey = day
    }

    private inline fun safely(block: () -> Unit) {
        try {
            block()
        } catch (e: SQLException) {
            Log.e("Claustrum", "usage database", e)
        } catch (e: IllegalStateException) {
            Log.e("Claustrum", "usage database", e)
        }
    }

    companion object {
        const val KEEP_DAYS = 60L

        @Volatile private var instance: Usage? = null

        fun get(context: Context): Usage =
            instance ?: synchronized(this) { instance ?: Usage(context.applicationContext).also { instance = it } }
    }
}
