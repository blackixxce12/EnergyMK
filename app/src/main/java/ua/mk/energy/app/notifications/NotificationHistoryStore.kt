package ua.mk.energy.app.notifications

import android.content.Context
import androidx.core.content.edit
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import ua.mk.energy.app.core.AppJson

/** Delivery outcomes recorded in the in-app notification history. */
object NotificationDelivery {
    const val POSTED = "posted"
    const val SUPPRESSED_QUIET = "suppressed_quiet"
    const val SUPPRESSED_SYSTEM = "suppressed_system"
    const val FAILED = "failed"

    fun isMissed(delivery: String): Boolean = delivery != POSTED
}

/** One notification that was posted or suppressed, with its final localized text. */
@Serializable
data class NotificationRecord(
    val id: String = "",
    val timestampMs: Long = 0L,
    val profileId: String = "",
    val profileName: String = "",
    val queueName: String = "",
    /** One of [ua.mk.energy.app.core.NotificationKinds]. */
    val kind: String = "",
    val title: String = "",
    val body: String = "",
    /** One of [NotificationDelivery]. */
    val delivery: String = "",
    val deliveryDetail: String? = null,
)

/** Bounded notification audit log, newest first. */
object NotificationHistoryStore {
    private const val PREFS = "energy_notification_history"
    private const val KEY_RECORDS = "records"
    private const val MAX_RECORDS = 150

    @Synchronized
    fun record(context: Context, record: NotificationRecord) {
        try {
            val prefs = (context.applicationContext ?: context)
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val current = decode(prefs.getString(KEY_RECORDS, null))
            val updated = (listOf(record) + current.filterNot { it.id == record.id }).take(MAX_RECORDS)
            prefs.edit(commit = true) {
                putString(KEY_RECORDS, AppJson.encodeToString(ListSerializer(NotificationRecord.serializer()), updated))
            }
        } catch (_: Throwable) {
            // Logging must never break notification delivery.
        }
    }

    /** Convenience helper that generates a unique id for immediate records. */
    fun recordNew(
        context: Context,
        timestampMs: Long,
        profileId: String,
        profileName: String,
        queueName: String,
        kind: String,
        title: String,
        body: String,
        delivery: String,
        deliveryDetail: String? = null,
    ) {
        record(
            context,
            NotificationRecord(
                id = UUID.randomUUID().toString(),
                timestampMs = timestampMs,
                profileId = profileId,
                profileName = profileName,
                queueName = queueName,
                kind = kind,
                title = title,
                body = body,
                delivery = delivery,
                deliveryDetail = deliveryDetail,
            ),
        )
    }

    @Synchronized
    fun list(context: Context): List<NotificationRecord> {
        return try {
            val prefs = (context.applicationContext ?: context)
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            decode(prefs.getString(KEY_RECORDS, null))
        } catch (_: Throwable) {
            emptyList()
        }
    }

    @Synchronized
    fun clear(context: Context) {
        try {
            val prefs = (context.applicationContext ?: context)
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            prefs.edit(commit = true) { remove(KEY_RECORDS) }
        } catch (_: Throwable) {
            // Ignore.
        }
    }

    private fun decode(raw: String?): List<NotificationRecord> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            AppJson.decodeFromString(ListSerializer(NotificationRecord.serializer()), raw)
        } catch (_: Throwable) {
            emptyList()
        }
    }
}
