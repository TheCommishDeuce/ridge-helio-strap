package app.strap.integrations

import android.content.Context
import android.util.Log
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.SleepSessionRecord
import app.strap.store.LocalStore
import app.strap.sync.Owner
import app.strap.sync.PhoneScience
import strap.science.TimedValue
import strap.science.heartRate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.reflect.KClass

/**
 * Writes Ridge's days to Health Connect (D45), for the other apps on the phone that read it.
 * Write-only: Ridge asks for no read permission and takes nothing from Health Connect. Off until
 * the owner turns it on in Settings; then every day the science works out again is written again.
 */
class HealthConnect(private val context: Context, private val store: LocalStore, private val science: PhoneScience, private val owner: Owner) {
    private val lock = Mutex()

    enum class Availability { READY, NEEDS_UPDATE, MISSING }

    val permissions: Set<String> = HealthExport.TYPES.map { HealthPermission.getWritePermission(it) }.toSet()

    fun availability(): Availability = when (HealthConnectClient.getSdkStatus(context)) {
        HealthConnectClient.SDK_AVAILABLE -> Availability.READY
        HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED -> Availability.NEEDS_UPDATE
        else -> Availability.MISSING
    }

    val enabled: Boolean get() = store.metaValue(ENABLED) == "1"

    /** The permissions the owner has not granted; empty when Ridge may write everything it writes. */
    suspend fun missingPermissions(): Set<String> =
        connect()?.let { permissions - it.permissionController.getGrantedPermissions() } ?: permissions

    /** Turns the export on: the last [BACKFILL_DAYS] days go first, then every day as it changes. */
    fun enable(today: LocalDate = LocalDate.now()) {
        store.setMetaValue(ENABLED, "1")
        if (store.metaValue(FORMAT) == null) store.setMetaValue(FORMAT, FORMAT_VERSION) // nothing older to rewrite
        touched(today.minusDays(BACKFILL_DAYS))
    }

    /** Stops writing. What is in Health Connect stays; [erase] removes it. */
    fun disable() {
        store.setMetaValue(ENABLED, "")
        synchronized(owing) {
            store.setMetaValue(PENDING, "")
            store.setMetaValue(WRITING, "")
        }
    }

    /** Guards the two days owed: a derive tells of a change while an export runs. */
    private val owing = Any()

    /** Days from [from] on changed (null: only today moved on) and are owed to Health Connect. */
    fun touched(from: LocalDate?) {
        if (!enabled) return
        val day = (from ?: LocalDate.now()).toEpochDay()
        synchronized(owing) {
            val held = store.metaValue(PENDING)?.toLongOrNull()
            if (held == null || day < held) store.setMetaValue(PENDING, day.toString())
        }
    }

    /**
     * The first day owed, now in hand: a change from here on is owed anew, however far this export
     * has come. An export that failed, or that the app did not live to finish, left its day in hand.
     */
    private fun takeOwed(): LocalDate? = synchronized(owing) {
        val first = listOfNotNull(store.metaValue(PENDING)?.toLongOrNull(), store.metaValue(WRITING)?.toLongOrNull()).minOrNull() ?: return null
        store.setMetaValue(WRITING, first.toString())
        store.setMetaValue(PENDING, "")
        LocalDate.ofEpochDay(first)
    }

    /** Writes every owed day through today. Returns the failure, or null; never throws. */
    suspend fun export(now: Instant = Instant.now()): String? = lock.withLock {
        if (!enabled) return null
        try {
            val client = connect() ?: return fail("Health Connect is not available on this phone.")
            val zones = owner.zones() ?: return null
            val today = zones.dateOf(now)
            // Written the D53 way once, over the whole history the phone holds (the owner, 2026-12-02);
            // after that never further back than the backfill: an edit to an old day is not worth rewriting months.
            val rewrite = store.metaValue(FORMAT) != FORMAT_VERSION
            val reach = if (rewrite) science.era(zones)?.let { maxOf(it, today.minusDays(REWRITE_DAYS)) } ?: today.minusDays(BACKFILL_DAYS)
                else today.minusDays(BACKFILL_DAYS)
            val missing = permissions - client.permissionController.getGrantedPermissions()
            if (missing.isNotEmpty()) return fail("Health Connect no longer lets Ridge write. Open this page and allow it again.", NEEDS_PERMISSION)
            val owed = takeOwed() // the rewrite covers it too
            val first = if (rewrite) reach else maxOf(owed ?: today, reach)
            val s = science.over(first.minusDays(1), today)
            var written = 0
            var day = first
            while (!day.isAfter(today)) {
                val bounds = zones.bounds(day)
                val records = HealthExport.day(
                    day, bounds, ZoneId.of(zones.zoneOf(day)), { metric -> store.derived.get(day, metric)?.value },
                    s.data.sleepSessions(bounds.first, bounds.second).filter { it.end >= bounds.first && it.end < bounds.second },
                    s.data.workouts(bounds.first, bounds.second), now, s.heartRate(bounds.first, bounds.second),
                    steps = s.data.samples(STEPS, bounds.first, bounds.second).map { TimedValue(it.ts, it.value) },
                    gym = store.gymSessions(bounds.first.minus(Duration.ofDays(1)), bounds.second),
                )
                // Whatever Ridge wrote for the day before and does not write now goes: a hidden workout,
                // a night re-cut, a value the day no longer has, a strap workout an openGym session took in.
                val ids = records.groupBy({ it::class }, { it.metadata.clientRecordId!! })
                val key = "$WRITTEN${day.toEpochDay()}"
                val before = store.metaValue(key)?.let(::parseIds) ?: legacy(day)
                before.forEach { (type, old) ->
                    val gone = old - ids[type].orEmpty().toSet()
                    if (gone.isNotEmpty()) client.deleteRecords(type, recordIdsList = emptyList(), clientRecordIdsList = gone)
                }
                if (records.isNotEmpty()) client.insertRecords(records)
                store.setMetaValue(key, ids.entries.joinToString(";") { (type, list) -> "${type.simpleName}=${list.joinToString(",")}" })
                if (store.metaValue(sessionsKey(day)) != null) store.setMetaValue(sessionsKey(day), "")
                written += records.size
                day = day.plusDays(1)
            }
            store.setMetaValue(WRITING, "")
            if (rewrite) store.setMetaValue(FORMAT, FORMAT_VERSION)
            store.setMetaValue(STATUS, "ok@${now.toEpochMilli()}@$written")
            Log.i("strap", "health connect: $written records for $first..$today")
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Health Connect answers with SecurityException, IOException, RemoteException or IllegalStateException; none may fail a sync.
            fail(e.message ?: e::class.simpleName ?: "Health Connect refused the write.")
        }
    }

    /** Removes everything Ridge wrote (Health Connect only lets an app delete its own records) and turns the export off. */
    suspend fun erase(): String? = lock.withLock {
        try {
            disable()
            val client = connect() ?: return null
            val all = androidx.health.connect.client.time.TimeRangeFilter.between(Instant.EPOCH, Instant.now().plusSeconds(86_400))
            HealthExport.TYPES.forEach { type: kotlin.reflect.KClass<out Record> -> client.deleteRecords(type, all) }
            store.setMetaValue(STATUS, "")
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            e.message ?: "Health Connect refused."
        }
    }

    /** What Settings shows: when it last wrote and how much, or why it could not. */
    fun status(): Status? {
        if (!enabled) return null
        val parts = store.metaValue(STATUS)?.takeIf { it.isNotEmpty() }?.split('@', limit = 3) ?: return Status(null, null, 0, false)
        val at = parts.getOrNull(1)?.toLongOrNull()?.let(Instant::ofEpochMilli)
        val ok = parts[0] == "ok"
        return Status(at, parts.getOrNull(2).takeIf { !ok }, if (ok) parts.getOrNull(2)?.toIntOrNull() ?: 0 else 0, parts[0] == NEEDS_PERMISSION)
    }

    data class Status(val at: Instant?, val failure: String?, val records: Int, val needsPermission: Boolean)

    /** Health Connect, or null when this phone has none ready; the tests put their own here. */
    internal var connect: () -> HealthConnectClient? = { if (availability() == Availability.READY) HealthConnectClient.getOrCreate(context) else null }

    private val byName: Map<String, KClass<out Record>> = HealthExport.TYPES.associateBy { it.simpleName!! }

    /** "StepsRecord=id,id;SleepSessionRecord=id" back into ids by type; an unknown type is skipped. */
    private fun parseIds(text: String): Map<KClass<out Record>, List<String>> = text.split(';').mapNotNull { part ->
        val (name, list) = part.split('=', limit = 2).takeIf { it.size == 2 } ?: return@mapNotNull null
        byName[name]?.let { it to list.split(',').filter(String::isNotEmpty) }
    }.toMap()

    /** The key the writes before D53 kept a day's sessions under: "hc_sessions$" and the epoch day. */
    private fun sessionsKey(day: LocalDate) = SESSIONS + "$" + day.toEpochDay()

    /** What a day written before D53 may hold: its day-long records, and the sessions listed then (naps among them). */
    private fun legacy(day: LocalDate): Map<KClass<out Record>, List<String>> {
        val sessions = store.metaValue(sessionsKey(day)).orEmpty().split('|').map { it.split(',').filter(String::isNotEmpty) }
        return HealthExport.legacyIds(day) + mapOf(
            SleepSessionRecord::class to sessions.getOrElse(0) { emptyList() },
            ExerciseSessionRecord::class to sessions.getOrElse(1) { emptyList() },
        )
    }

    private fun fail(message: String, kind: String = "failed"): String {
        store.setMetaValue(STATUS, "$kind@${Instant.now().toEpochMilli()}@$message")
        Log.i("strap", "health connect: $message")
        return message
    }

    companion object {
        /** How far back turning it on reaches, and the furthest any rewrite goes. */
        const val BACKFILL_DAYS = 30L
        /** The furthest the one rewrite after a change to what is written reaches; it starts at the first day the phone holds. */
        const val REWRITE_DAYS = 3650L
        private const val ENABLED = "hc_enabled"
        private const val PENDING = "hc_pending_from" // epoch day
        private const val WRITING = "hc_writing_from" // epoch day: what an export took from PENDING and has not finished
        private const val STATUS = "hc_status" // "ok@ms@records", "failed@ms@message", "permission@ms@message"
        private const val SESSIONS = "hc_sessions" // before D53: + "$epochDay" → "sleep ids|workout ids"
        private const val WRITTEN = "hc_written" // + "$epochDay" → "StepsRecord=id,id;SleepSessionRecord=id;…"
        private const val FORMAT = "hc_format" // the version of what is written that the stored days have
        private const val FORMAT_VERSION = "D53.1" // D53.1: the rewrite reaches the whole history
        private const val STEPS = "steps_per_minute"
        private const val NEEDS_PERMISSION = "permission"
    }
}
