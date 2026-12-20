package ua.mk.energy.app.data

import android.content.Context
import androidx.core.content.edit
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import ua.mk.energy.app.core.AppJson
import ua.mk.energy.app.core.truncateUtf16Safe

/**
 * One refresh attempt recorded for the diagnostics screen. [trigger] is a
 * stable ASCII key (manual, app_start, resume, auto, worker_periodic,
 * worker_boundary, worker_immediate, worker_alert, exact_alarm,
 * foreground_service) localized by the UI.
 */
@Serializable
data class RefreshAttempt(
    val timestampMs: Long,
    val trigger: String,
    val ok: Boolean,
    val transport: String = "none",
    val fromCache: Boolean = false,
    val errorCode: String? = null,
    val errorRaw: String? = null,
    val durationMs: Long = 0L,
    val fetchedAt: String? = null,
    val revisionAt: String? = null,
    val warningsCount: Int = 0,
    val appVersion: String = "",
)

/** Persistent, bounded log of API refresh attempts, newest first. */
object DiagnosticsStore {
    private const val PREFS = "energy_diagnostics"
    private const val KEY_ATTEMPTS = "attempts"
    private const val MAX_RECORDS = 40
    private const val MAX_ERROR_RAW_LENGTH = 512
    private const val MAX_ERROR_CODE_LENGTH = 64
    private const val MAX_TIMESTAMP_LENGTH = 64
    private const val MAX_APP_VERSION_LENGTH = 32

    @Synchronized
    fun record(context: Context, attempt: RefreshAttempt) {
        try {
            val prefs = (context.applicationContext ?: context)
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val current = decode(prefs.getString(KEY_ATTEMPTS, null))
            val sanitized = sanitize(attempt)
            val updated = (listOf(sanitized) + current).take(MAX_RECORDS)
            prefs.edit(commit = true) {
                putString(KEY_ATTEMPTS, AppJson.encodeToString(ListSerializer(RefreshAttempt.serializer()), updated))
            }
        } catch (_: Throwable) {
            // Diagnostics must never break a refresh.
        }
    }

    @Synchronized
    fun list(context: Context): List<RefreshAttempt> {
        return try {
            val prefs = (context.applicationContext ?: context)
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            decode(prefs.getString(KEY_ATTEMPTS, null))
        } catch (_: Throwable) {
            emptyList()
        }
    }

    @Synchronized
    fun clear(context: Context) {
        try {
            val prefs = (context.applicationContext ?: context)
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            prefs.edit(commit = true) { remove(KEY_ATTEMPTS) }
        } catch (_: Throwable) {
            // Ignore.
        }
    }

    private fun sanitize(attempt: RefreshAttempt): RefreshAttempt = attempt.copy(
        errorCode = attempt.errorCode?.let { truncateUtf16Safe(it, MAX_ERROR_CODE_LENGTH) },
        errorRaw = attempt.errorRaw?.let { truncateUtf16Safe(it, MAX_ERROR_RAW_LENGTH) },
        fetchedAt = attempt.fetchedAt?.let { truncateUtf16Safe(it, MAX_TIMESTAMP_LENGTH) },
        revisionAt = attempt.revisionAt?.let { truncateUtf16Safe(it, MAX_TIMESTAMP_LENGTH) },
        appVersion = truncateUtf16Safe(attempt.appVersion, MAX_APP_VERSION_LENGTH),
    )

    private fun decode(raw: String?): List<RefreshAttempt> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            AppJson.decodeFromString(ListSerializer(RefreshAttempt.serializer()), raw)
        } catch (_: Throwable) {
            emptyList()
        }
    }
}
