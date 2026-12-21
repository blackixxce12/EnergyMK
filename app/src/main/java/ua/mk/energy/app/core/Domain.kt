package ua.mk.energy.app.core

import java.util.Locale
import ua.mk.energy.app.i18n.AppStrings

/**
 * Five official slot statuses published by off.energy.mk.ua. Missing entries
 * are ON (power available). `POSSIBLE_OUTAGE` and `PROBABLY_OFF` are distinct
 * official states, not aliases.
 */
object Statuses {
    const val ON = "ON"
    const val POSSIBLE_OUTAGE = "POSSIBLE_OUTAGE"
    const val PROBABLY_OFF = "PROBABLY_OFF"
    const val OFF = "OFF"
    const val SURE_OFF = "SURE_OFF"
    const val SLOT_COUNT = 48
    const val SLOT_MINUTES = 30
}

/** Aggregate calculation group (3 buckets), not the five-state display label. */
enum class StatusCategory { ON, OFF, PROBABLY }

/**
 * Canonical five-state code. Accepts legacy aliases (`ENABLE` -> `ON`) and
 * maps unknown values to `OFF` (the Rust core already warns and maps unknown
 * API values this way). Use this for equality/grouping whenever the five
 * official states differ (grid/clock/windows/next-change detection).
 */
fun statusKey(code: String): String = when (code.trim().uppercase(Locale.ROOT)) {
    Statuses.ON, "ENABLE" -> Statuses.ON
    Statuses.POSSIBLE_OUTAGE -> Statuses.POSSIBLE_OUTAGE
    Statuses.PROBABLY_OFF -> Statuses.PROBABLY_OFF
    Statuses.OFF -> Statuses.OFF
    Statuses.SURE_OFF -> Statuses.SURE_OFF
    else -> Statuses.OFF
}

/**
 * Macro category used by analytics, comparison, calendar runs and transition
 * notifications: ON; OFF = OFF + SURE_OFF; PROBABLY = POSSIBLE_OUTAGE +
 * PROBABLY_OFF.
 */
fun statusCategory(code: String): StatusCategory = when (statusKey(code)) {
    Statuses.ON -> StatusCategory.ON
    Statuses.POSSIBLE_OUTAGE, Statuses.PROBABLY_OFF -> StatusCategory.PROBABLY
    else -> StatusCategory.OFF
}

fun String.isOn(): Boolean = statusKey(this) == Statuses.ON
fun String.isConfirmedOff(): Boolean = statusKey(this) == Statuses.OFF || statusKey(this) == Statuses.SURE_OFF
fun String.isProbablyOff(): Boolean = statusCategory(this) == StatusCategory.PROBABLY

/** Short five-state label for dense components (tiles, badges, widget cells). */
fun statusShortLabel(s: AppStrings, code: String): String = when (statusKey(code)) {
    Statuses.ON -> s.statusShortOn
    Statuses.POSSIBLE_OUTAGE -> s.statusShortPossible
    Statuses.PROBABLY_OFF -> s.statusShortProbably
    Statuses.SURE_OFF -> s.statusShortSureOff
    else -> s.statusShortOff
}

/** Official full label for detail cards, legends, hero and accessibility. */
fun statusFullLabel(s: AppStrings, code: String): String = when (statusKey(code)) {
    Statuses.ON -> s.statusFullOn
    Statuses.POSSIBLE_OUTAGE -> s.statusFullPossible
    Statuses.PROBABLY_OFF -> s.statusFullProbably
    Statuses.SURE_OFF -> s.statusFullSureOff
    else -> s.statusFullOff
}

/** Lower-case phrase for "next change at HH:mm — ..." sentences. */
fun statusNextLabel(s: AppStrings, code: String): String = when (statusKey(code)) {
    Statuses.ON -> s.heroNextOn
    Statuses.POSSIBLE_OUTAGE -> s.heroNextPossible
    Statuses.PROBABLY_OFF -> s.heroNextProbably
    Statuses.SURE_OFF -> s.heroNextSureOff
    else -> s.heroNextOff
}

fun statusDescription(s: AppStrings, code: String): String = when (statusKey(code)) {
    Statuses.ON -> s.statusDescOn
    Statuses.POSSIBLE_OUTAGE -> s.statusDescPossible
    Statuses.PROBABLY_OFF -> s.statusDescProbably
    Statuses.SURE_OFF -> s.statusDescSureOff
    else -> s.statusDescOff
}

fun queueTypeLabel(s: AppStrings, type: String): String = when (type) {
    "sub" -> s.queueTypeSub
    "city" -> s.queueTypeCity
    "district" -> s.queueTypeDistrict
    else -> s.queueTypeOther
}

fun queueTypeSectionTitle(s: AppStrings, type: String): String = when (type) {
    "sub" -> s.queueSectionSub
    "city" -> s.queueSectionCity
    "district" -> s.queueSectionDistrict
    else -> s.queueSectionOther
}

fun transportLabel(s: AppStrings, transport: String): String = when (transport) {
    "direct" -> s.transportDirect
    "relay" -> s.transportRelay
    "cache" -> s.transportCache
    else -> s.transportNone
}

fun AppData.subQueues(): List<QueueInfo> = queues.filter { it.type == "sub" }

fun AppData.queueById(id: Long): QueueInfo? = queues.firstOrNull { it.id == id }
fun AppData.queueByName(name: String): QueueInfo? = queues.firstOrNull { it.name == name }
fun AppData.queueName(id: Long): String = queueById(id)?.name ?: "ID $id"

fun DayData.statusesFor(queueId: Long): List<String> {
    val found = queues.firstOrNull { it.queueId == queueId }?.statuses ?: emptyList()
    if (found.size == Statuses.SLOT_COUNT) return found
    return List(Statuses.SLOT_COUNT) { i -> found.getOrElse(i) { Statuses.ON } }
}
