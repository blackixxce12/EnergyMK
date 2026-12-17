package ua.mk.energy.app.core

import ua.mk.energy.app.i18n.AppStrings

/** Slot statuses published by the API. Missing entries are ON (power available). */
object Statuses {
    const val ON = "ON"
    const val OFF = "OFF"
    const val SURE_OFF = "SURE_OFF"
    const val PROBABLY_OFF = "PROBABLY_OFF"
    const val SLOT_COUNT = 48
    const val SLOT_MINUTES = 30
}

enum class StatusCategory { ON, OFF, PROBABLY }

fun statusCategory(code: String): StatusCategory = when (code) {
    Statuses.ON -> StatusCategory.ON
    Statuses.PROBABLY_OFF -> StatusCategory.PROBABLY
    else -> StatusCategory.OFF
}

fun String.isOn(): Boolean = this == Statuses.ON
fun String.isConfirmedOff(): Boolean = this == Statuses.OFF || this == Statuses.SURE_OFF
fun String.isProbablyOff(): Boolean = this == Statuses.PROBABLY_OFF

/** Short label for dense components — categories only, so OFF/SURE_OFF read the same. */
fun statusShortLabel(s: AppStrings, code: String): String = when (code) {
    Statuses.ON -> s.statusShortOn
    Statuses.PROBABLY_OFF -> s.statusShortProbably
    else -> s.statusShortOff
}

/** Category-level label used by the hero card and "next change" line. */
fun statusCategoryLabel(s: AppStrings, code: String): String = when (code) {
    Statuses.ON -> s.statusCatOn
    Statuses.PROBABLY_OFF -> s.statusCatProbably
    else -> s.statusCatOff
}

/** Full label for detail cards and accessibility; refines OFF into planned/actual. */
fun statusFullLabel(s: AppStrings, code: String): String = when (code) {
    Statuses.ON -> s.statusCatOn
    Statuses.PROBABLY_OFF -> s.statusCatProbably
    Statuses.SURE_OFF -> s.statusFullSureOff
    else -> s.statusFullPlannedOff
}

fun statusDescription(s: AppStrings, code: String): String = when (code) {
    Statuses.ON -> s.statusDescOn
    Statuses.PROBABLY_OFF -> s.statusDescProbably
    Statuses.SURE_OFF -> s.statusDescSureOff
    else -> s.statusDescPlannedOff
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
