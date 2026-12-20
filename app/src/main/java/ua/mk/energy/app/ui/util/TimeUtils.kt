package ua.mk.energy.app.ui.util

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.ceil
import ua.mk.energy.app.i18n.AppStrings

/**
 * All schedule times are Kyiv local times (`Europe/Kyiv`), regardless of the
 * device time zone: the user may be in another time zone (for example UTC+4),
 * while the schedule is published in Kyiv time (UTC+2/UTC+3).
 */
object KyivTime {
    /**
     * IANA renamed Europe/Kiev → Europe/Kyiv in tzdata 2022b. Android 8–12
     * devices with older tzdata only know "Europe/Kiev", so resolve the new id
     * first and fall back to the legacy id (same DST rules) instead of crashing
     * in the static initializer. A fixed UTC+2 offset is the last resort.
     */
    val zone: ZoneId = runCatching { ZoneId.of("Europe/Kyiv") }
        .getOrElse { runCatching { ZoneId.of("Europe/Kiev") }.getOrDefault(ZoneOffset.ofHours(2)) }

    // Locale.ROOT keeps ASCII digits regardless of the device locale.
    private val timeFmt = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
    private val dateTimeFmt = DateTimeFormatter.ofPattern("dd.MM.yyyy, HH:mm", Locale.ROOT)
    private val dayMonthFmt = DateTimeFormatter.ofPattern("dd.MM", Locale.ROOT)

    data class Now(
        val epochMs: Long,
        val date: String,
        val time: String,
        val slotIndex: Int,
        val secondsIntoSlot: Int,
        val slotProgress: Float,
        val currentSlotRange: String,
    )

    fun now(nowMs: Long = System.currentTimeMillis()): Now {
        val zdt: ZonedDateTime = Instant.ofEpochMilli(nowMs).atZone(zone)
        val minuteOfDay = zdt.hour * 60 + zdt.minute
        val slotIndex = (minuteOfDay / 30).coerceIn(0, 47)
        val secondsIntoSlot = (minuteOfDay % 30) * 60 + zdt.second
        val slotStartMin = slotIndex * 30
        val slotEndMin = slotStartMin + 30
        return Now(
            epochMs = nowMs,
            date = zdt.toLocalDate().toString(),
            time = timeFmt.format(zdt),
            slotIndex = slotIndex,
            secondsIntoSlot = secondsIntoSlot,
            slotProgress = (secondsIntoSlot / 1800f).coerceIn(0f, 1f),
            currentSlotRange = "${formatMinutesOfDay(slotStartMin)}–${formatSlotBoundaryMinutes(slotEndMin)}",
        )
    }

    fun today(nowMs: Long = System.currentTimeMillis()): LocalDate =
        Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()

    fun tomorrow(nowMs: Long = System.currentTimeMillis()): LocalDate = today(nowMs).plusDays(1)

    fun parseIsoMillis(iso: String?): Long? {
        if (iso.isNullOrBlank()) return null
        return try {
            Instant.parse(iso).toEpochMilli()
        } catch (_: Throwable) {
            try {
                OffsetDateTime.parse(iso).toInstant().toEpochMilli()
            } catch (_: Throwable) {
                null
            }
        }
    }

    fun formatFetchedAt(iso: String?): String {
        val millis = parseIsoMillis(iso) ?: return "—"
        return dateTimeFmt.format(Instant.ofEpochMilli(millis).atZone(zone))
    }

    fun formatTimeShort(iso: String?): String {
        val millis = parseIsoMillis(iso) ?: return "—"
        return "${dayMonthFmt.format(Instant.ofEpochMilli(millis).atZone(zone))}, ${timeFmt.format(Instant.ofEpochMilli(millis).atZone(zone))}"
    }

    fun weekdayShort(date: LocalDate, s: AppStrings): String = when (date.dayOfWeek.value) {
        1 -> s.weekdayShort1
        2 -> s.weekdayShort2
        3 -> s.weekdayShort3
        4 -> s.weekdayShort4
        5 -> s.weekdayShort5
        6 -> s.weekdayShort6
        else -> s.weekdayShort7
    }

    fun weekdayFull(date: LocalDate, s: AppStrings): String = when (date.dayOfWeek.value) {
        1 -> s.weekdayFull1
        2 -> s.weekdayFull2
        3 -> s.weekdayFull3
        4 -> s.weekdayFull4
        5 -> s.weekdayFull5
        6 -> s.weekdayFull6
        else -> s.weekdayFull7
    }

    /** "Сьогодні" / "Завтра" / "пт, 18.12" — relative to the live Kyiv date. */
    fun dateChipLabel(dateIso: String, s: AppStrings, nowMs: Long = System.currentTimeMillis()): String {
        val date = runCatching { LocalDate.parse(dateIso) }.getOrNull() ?: return dateIso
        val today = today(nowMs)
        return when (date) {
            today -> s.today
            today.plusDays(1) -> s.tomorrow
            else -> "${weekdayShort(date, s)}, ${dayMonthFmt.format(date)}"
        }
    }

    /** "Сьогодні, 17.12.2026" / "Завтра, 18.12.2026" / "П’ятниця, 19.12.2026". */
    fun dayTitle(dateIso: String, dateLabel: String, s: AppStrings, nowMs: Long = System.currentTimeMillis()): String {
        val date = runCatching { LocalDate.parse(dateIso) }.getOrNull()
            ?: return dateLabel
        val today = today(nowMs)
        val prefix = when (date) {
            today -> s.today
            today.plusDays(1) -> s.tomorrow
            else -> weekdayFull(date, s).replaceFirstChar { it.uppercase() }
        }
        return "$prefix, $dateLabel"
    }

    fun formatMinutesOfDay(totalMinutes: Int): String {
        val m = ((totalMinutes % 1440) + 1440) % 1440
        return "%02d:%02d".format(Locale.ROOT, m / 60, m % 60)
    }

    /** Slot boundary label: 1440 minutes (end of day) renders as "24:00", not "00:00". */
    fun formatSlotBoundaryMinutes(totalMinutes: Int): String =
        if (totalMinutes >= 24 * 60) "24:00" else formatMinutesOfDay(totalMinutes)

    fun minutesLeftInSlot(secondsIntoSlot: Int): Int = ceil((1800 - secondsIntoSlot) / 60.0).toInt().coerceAtLeast(0)

    /** "10 год", "8 год 30 хв", "45 хв" (Ukrainian) / "10 ч", "8 ч 30 мин", "45 мин" (Russian). */
    fun formatDuration(minutes: Int, s: AppStrings): String {
        if (minutes <= 0) return s.durationZero
        val h = minutes / 60
        val m = minutes % 60
        return when {
            h > 0 && m > 0 -> s.durationHm(h, m)
            h > 0 -> s.durationH(h)
            else -> s.durationM(m)
        }
    }

    /** Compact duration for dense cards: "10 год" or "8,5 год" / "10 ч" or "8,5 ч". */
    fun formatHoursCompact(minutes: Int, s: AppStrings): String {
        val h = minutes / 60.0
        return if (minutes % 60 == 0) {
            s.hoursCompactInt(minutes / 60)
        } else {
            s.hoursCompactFrac("%.1f".format(java.util.Locale.US, h).replace('.', ','))
        }
    }

    fun formatCountdownMillis(millis: Long, s: AppStrings): String {
        if (millis <= 0) return s.durationZero
        val totalMinutes = ceil(millis / 60_000.0).toLong()
        val h = totalMinutes / 60
        val m = totalMinutes % 60
        return when {
            h > 0 && m > 0 -> s.durationHm(h.toInt(), m.toInt())
            h > 0 -> s.durationH(h.toInt())
            else -> s.durationM(m.toInt())
        }
    }

    fun percent(part: Int, total: Int): Int {
        if (total <= 0) return 0
        return Math.round(part * 100.0 / total).toInt()
    }

    fun weekdayIndex(day: DayOfWeek): Int = day.value

    /** "UTC+2" in winter, "UTC+3" during summer time (or for any [targetZone]). */
    fun utcOffsetLabel(nowMs: Long = System.currentTimeMillis(), targetZone: ZoneId = zone): String {
        val offsetSeconds = Instant.ofEpochMilli(nowMs).atZone(targetZone).offset.totalSeconds
        val absSeconds = kotlin.math.abs(offsetSeconds)
        val hours = absSeconds / 3600
        val minutes = (absSeconds % 3600) / 60
        val sign = if (offsetSeconds >= 0) "+" else "−"
        return if (minutes == 0) "UTC$sign$hours" else "UTC$sign$hours:${minutes.toString().padStart(2, '0')}"
    }

    /**
     * UTC offset label for another calendar date (noon in Kyiv on that date), so
     * a future/past DST day shows its own offset instead of today's.
     */
    fun utcOffsetLabelForDate(dateIso: String, fallbackNowMs: Long = System.currentTimeMillis()): String {
        val date = runCatching { LocalDate.parse(dateIso) }.getOrNull() ?: return utcOffsetLabel(fallbackNowMs)
        val noonMs = date.atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
        return utcOffsetLabel(noonMs)
    }

    /** "Київ · UTC+2" / "Киев · UTC+2" chip label. */
    fun kyivChipLabel(nowMs: Long = System.currentTimeMillis(), s: AppStrings): String =
        s.kyivChip(utcOffsetLabel(nowMs))

    /**
     * When the device calendar date differs from the Kyiv date (for example,
     * the device is in another time zone and already on 18.12 while Kyiv is
     * still on 17.12), returns an explanatory line for the UI; otherwise null.
     */
    fun deviceDateMismatchNote(nowMs: Long = System.currentTimeMillis(), s: AppStrings): String? {
        val instant = Instant.ofEpochMilli(nowMs)
        val kyiv = instant.atZone(zone)
        val deviceZone = ZoneId.systemDefault()
        val device = instant.atZone(deviceZone)
        if (kyiv.toLocalDate() == device.toLocalDate()) return null
        val fmt = DateTimeFormatter.ofPattern("dd.MM, HH:mm", Locale.ROOT)
        return s.dateMismatchNote(fmt.format(kyiv), fmt.format(device))
    }

    /** "17.12.2026" from ISO yyyy-MM-dd (falls back to the input). */
    fun formatDateLabel(dateIso: String): String {
        val date = runCatching { LocalDate.parse(dateIso) }.getOrNull() ?: return dateIso
        return "${dayMonthFmt.format(date)}.${date.year}"
    }

    /** Short human date from ISO yyyy-MM-dd: "17.12". */
    fun shortDate(dateIso: String): String {
        val date = runCatching { LocalDate.parse(dateIso) }.getOrNull() ?: return dateIso
        return dayMonthFmt.format(date)
    }
}
