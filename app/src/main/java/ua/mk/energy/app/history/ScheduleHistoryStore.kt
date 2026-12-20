package ua.mk.energy.app.history

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.sqlite.transaction
import ua.mk.energy.app.core.AppData
import ua.mk.energy.app.core.statusesFor
import ua.mk.energy.app.core.subQueues

/**
 * Persistent history of published schedule snapshots in the private
 * `energy_history.db` SQLite database.
 *
 * Every scheduled day and relevant queue gets one row per distinct schedule
 * fingerprint. The whole record pass runs inside one transaction guarded by a
 * process-wide lock, so concurrent foreground and background refreshes cannot
 * insert duplicate versions. After recording, the table is pruned to at most
 * [MAX_VERSIONS] newest rows and to rows captured within [RETENTION_DAYS] days.
 */
class ScheduleHistoryStore(context: Context) : SQLiteOpenHelper(
    context.applicationContext ?: context,
    DB_NAME,
    null,
    DB_VERSION,
) {
    private val appContext: Context = context.applicationContext ?: context

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE $TABLE_VERSIONS (
                $COL_ID INTEGER PRIMARY KEY AUTOINCREMENT,
                $COL_QUEUE_ID INTEGER NOT NULL,
                $COL_QUEUE_NAME TEXT NOT NULL,
                $COL_DATE TEXT NOT NULL,
                $COL_CAPTURED_AT INTEGER NOT NULL,
                $COL_FETCHED_AT TEXT NOT NULL,
                $COL_STATUSES TEXT NOT NULL,
                $COL_TRANSPORT TEXT NOT NULL,
                $COL_REVISION_AT TEXT,
                $COL_FINGERPRINT TEXT NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL(
            "CREATE INDEX $INDEX_QUEUE_DATE ON $TABLE_VERSIONS " +
                "($COL_QUEUE_ID, $COL_DATE, $COL_CAPTURED_AT, $COL_ID)",
        )
        db.execSQL(
            "CREATE INDEX $INDEX_CAPTURED_AT ON $TABLE_VERSIONS ($COL_CAPTURED_AT)",
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Keep DB_VERSION = 1 until explicit, version-preserving migrations
        // (ALTER TABLE / copy-into-new-table) are added for each version step.
        // Never drop stored history on upgrade.
    }

    /**
     * Records a snapshot of every published schedule day for every sub-queue
     * (falling back to the day's own queues when [AppData.subQueues] is empty).
     * Unchanged fingerprints are skipped. Returns only the newly inserted
     * versions, each paired with the previous version for that (queue, date).
     */
    fun recordSnapshot(
        data: AppData,
        capturedAtMs: Long = System.currentTimeMillis(),
    ): List<NewHistoryVersion> {
        val subQueues = data.subQueues().distinctBy { it.id }
        val scheduledDays = data.days.filter { it.hasSchedule }.distinctBy { it.date }
        if (scheduledDays.isEmpty()) return emptyList()
        if (subQueues.isEmpty() && scheduledDays.all { it.queues.isEmpty() }) return emptyList()

        return synchronized(LOCK) {
            val db = writableDatabase
            db.transaction {
                val created = ArrayList<NewHistoryVersion>()
                for (day in scheduledDays) {
                    val targets: List<Pair<Long, String>> = if (subQueues.isNotEmpty()) {
                        subQueues.map { queue ->
                            val dayName = day.queues
                                .firstOrNull { it.queueId == queue.id }
                                ?.queueName
                                .orEmpty()
                            queue.id to queue.name.ifBlank { dayName }
                        }
                    } else {
                        day.queues
                            .distinctBy { it.queueId }
                            .map { it.queueId to it.queueName }
                    }

                    for ((queueId, queueName) in targets) {
                        val statuses = day.statusesFor(queueId)
                        val fingerprint = statusFingerprint(statuses)
                        val previous = latestVersion(db, queueId, day.date)
                        if (previous != null && previous.fingerprint == fingerprint) continue

                        val values = ContentValues().apply {
                            put(COL_QUEUE_ID, queueId)
                            put(COL_QUEUE_NAME, queueName)
                            put(COL_DATE, day.date)
                            put(COL_CAPTURED_AT, capturedAtMs)
                            put(COL_FETCHED_AT, data.fetchedAt)
                            put(COL_STATUSES, fingerprint)
                            put(COL_TRANSPORT, data.transport)
                            if (data.revisionAt != null) {
                                put(COL_REVISION_AT, data.revisionAt)
                            } else {
                                putNull(COL_REVISION_AT)
                            }
                            put(COL_FINGERPRINT, fingerprint)
                        }
                        val rowId = db.insertOrThrow(TABLE_VERSIONS, null, values)
                        val version = ScheduleVersion(
                            id = rowId,
                            queueId = queueId,
                            queueName = queueName,
                            date = day.date,
                            capturedAtMs = capturedAtMs,
                            fetchedAt = data.fetchedAt,
                            statuses = statuses,
                            transport = data.transport,
                            revisionAt = data.revisionAt,
                            fingerprint = fingerprint,
                        )
                        created += NewHistoryVersion(
                            version = version,
                            previous = previous,
                            isInitial = previous == null,
                        )
                    }
                }
                prune(db, capturedAtMs)
                created
            }
        }
    }

    /** Versions for one queue/day, oldest first. */
    fun versions(queueId: Long, date: String): List<ScheduleVersion> = synchronized(LOCK) {
        val result = ArrayList<ScheduleVersion>()
        readableDatabase.rawQuery(
            "SELECT $ALL_COLUMNS FROM $TABLE_VERSIONS " +
                "WHERE $COL_QUEUE_ID = ? AND $COL_DATE = ? " +
                "ORDER BY $COL_ID ASC",
            arrayOf(queueId.toString(), date),
        ).use { cursor ->
            while (cursor.moveToNext()) result += readVersion(cursor)
        }
        result
    }

    /** Distinct dates with stored history for [queueId], newest date first. */
    fun availableDates(queueId: Long, limit: Int = 14): List<String> {
        if (limit <= 0) return emptyList()
        return synchronized(LOCK) {
            val result = ArrayList<String>()
            readableDatabase.rawQuery(
                "SELECT DISTINCT $COL_DATE FROM $TABLE_VERSIONS " +
                    "WHERE $COL_QUEUE_ID = ? ORDER BY $COL_DATE DESC LIMIT ?",
                arrayOf(queueId.toString(), limit.toString()),
            ).use { cursor ->
                while (cursor.moveToNext()) result += cursor.getString(0).orEmpty()
            }
            result
        }
    }

    fun versionCount(queueId: Long, date: String): Int = synchronized(LOCK) {
        readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM $TABLE_VERSIONS WHERE $COL_QUEUE_ID = ? AND $COL_DATE = ?",
            arrayOf(queueId.toString(), date),
        ).use { cursor ->
            if (cursor.moveToFirst()) cursor.getInt(0) else 0
        }
    }

    /** Number of recorded changes for a queue/day: versions minus the initial one. */
    fun totalChanges(queueId: Long, date: String): Int =
        (versionCount(queueId, date) - 1).coerceAtLeast(0)

    fun clearAll() {
        synchronized(LOCK) {
            writableDatabase.delete(TABLE_VERSIONS, null, null)
        }
    }

    /** Size of the history database file in bytes (0 when it has not been created yet). */
    fun databaseSizeBytes(): Long {
        val file = appContext.getDatabasePath(DB_NAME)
        return if (file.exists()) file.length() else 0L
    }

    // -----------------------------------------------------------------------
    // Internal helpers (callers hold [LOCK] and, for writes, a transaction)
    // -----------------------------------------------------------------------

    private fun latestVersion(db: SQLiteDatabase, queueId: Long, date: String): ScheduleVersion? {
        db.rawQuery(
            "SELECT $ALL_COLUMNS FROM $TABLE_VERSIONS " +
                "WHERE $COL_QUEUE_ID = ? AND $COL_DATE = ? " +
                "ORDER BY $COL_ID DESC LIMIT 1",
            arrayOf(queueId.toString(), date),
        ).use { cursor ->
            return if (cursor.moveToFirst()) readVersion(cursor) else null
        }
    }

    private fun prune(db: SQLiteDatabase, nowMs: Long) {
        // Keep at most the MAX_VERSIONS newest rows by insertion order.
        db.execSQL(
            "DELETE FROM $TABLE_VERSIONS WHERE $COL_ID NOT IN (" +
                "SELECT $COL_ID FROM $TABLE_VERSIONS " +
                "ORDER BY $COL_ID DESC LIMIT $MAX_VERSIONS)",
        )
        // Guard age-based deletion against backward clock skew / jumps: if nowMs
        // precedes the newest recorded timestamp, skip deleting by cutoff.
        val maxCapturedAt = db.rawQuery(
            "SELECT MAX($COL_CAPTURED_AT) FROM $TABLE_VERSIONS",
            null,
        ).use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else null
        }
        if (maxCapturedAt == null || nowMs < maxCapturedAt) return
        // Drop rows captured more than RETENTION_DAYS days before this observation.
        val cutoff = nowMs - RETENTION_MS
        db.delete(TABLE_VERSIONS, "$COL_CAPTURED_AT < ?", arrayOf(cutoff.toString()))
    }

    private fun readVersion(cursor: Cursor): ScheduleVersion {
        val statuses = parseStatuses(cursor.getString(cursor.getColumnIndexOrThrow(COL_STATUSES)))
        val revisionIndex = cursor.getColumnIndexOrThrow(COL_REVISION_AT)
        val revisionAt = if (cursor.isNull(revisionIndex)) {
            null
        } else {
            cursor.getString(revisionIndex)
        }
        return ScheduleVersion(
            id = cursor.getLong(cursor.getColumnIndexOrThrow(COL_ID)),
            queueId = cursor.getLong(cursor.getColumnIndexOrThrow(COL_QUEUE_ID)),
            queueName = cursor.getString(cursor.getColumnIndexOrThrow(COL_QUEUE_NAME)).orEmpty(),
            date = cursor.getString(cursor.getColumnIndexOrThrow(COL_DATE)).orEmpty(),
            capturedAtMs = cursor.getLong(cursor.getColumnIndexOrThrow(COL_CAPTURED_AT)),
            fetchedAt = cursor.getString(cursor.getColumnIndexOrThrow(COL_FETCHED_AT)).orEmpty(),
            statuses = statuses,
            transport = cursor.getString(cursor.getColumnIndexOrThrow(COL_TRANSPORT)) ?: "direct",
            revisionAt = revisionAt,
            fingerprint = cursor.getString(cursor.getColumnIndexOrThrow(COL_FINGERPRINT))
                ?: statusFingerprint(statuses),
        )
    }

    private fun parseStatuses(csv: String?): List<String> {
        if (csv.isNullOrEmpty()) return emptyList()
        return csv.split(',')
    }

    companion object {
        const val DB_NAME = "energy_history.db"
        const val MAX_VERSIONS = 1200
        const val RETENTION_DAYS = 45L

        private const val DB_VERSION = 1
        private const val RETENTION_MS = RETENTION_DAYS * 24L * 60L * 60L * 1000L

        private const val TABLE_VERSIONS = "versions"
        private const val COL_ID = "id"
        private const val COL_QUEUE_ID = "queue_id"
        private const val COL_QUEUE_NAME = "queue_name"
        private const val COL_DATE = "date"
        private const val COL_CAPTURED_AT = "captured_at"
        private const val COL_FETCHED_AT = "fetched_at"
        private const val COL_STATUSES = "statuses"
        private const val COL_TRANSPORT = "transport"
        private const val COL_REVISION_AT = "revision_at"
        private const val COL_FINGERPRINT = "fingerprint"
        private const val INDEX_QUEUE_DATE = "idx_versions_queue_date"
        private const val INDEX_CAPTURED_AT = "idx_versions_captured_at"

        private const val ALL_COLUMNS =
            "$COL_ID, $COL_QUEUE_ID, $COL_QUEUE_NAME, $COL_DATE, $COL_CAPTURED_AT, " +
                "$COL_FETCHED_AT, $COL_STATUSES, $COL_TRANSPORT, $COL_REVISION_AT, $COL_FINGERPRINT"

        /**
         * Process-wide lock shared by every store instance so the UI and the
         * background worker serialize their read-compare-insert passes.
         */
        private val LOCK = Any()
    }
}
