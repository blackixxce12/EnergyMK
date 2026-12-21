//! Parsing raw off.energy.mk.ua payloads into the canonical [`AppData`] model.

use std::collections::{BTreeMap, BTreeSet, HashMap};

use chrono::{DateTime, NaiveDate, SecondsFormat, TimeZone, Timelike, Utc};
use chrono_tz::Tz;
use serde::Deserialize;

use crate::cache::{truncate_chars, MAX_JSON_ERROR_CHARS};
use crate::model::{
    merge_status, AppData, DayData, DayQueue, QueueInfo, RawQueue, RawSchedule, RawTimeSeries,
    Status, TimeSlot, SCHEMA_VERSION, SLOT_COUNT, SLOT_MINUTES, SOURCE_URL, TIMEZONE_NAME,
};

pub const KYIV: Tz = chrono_tz::Europe::Kyiv;
const MAX_STATUS_LABEL_CHARS: usize = 32;

#[derive(Debug, Clone)]
pub struct DomainError(pub String);

impl std::fmt::Display for DomainError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        write!(f, "{}", self.0)
    }
}

pub fn parse_utc(value: &str) -> Option<DateTime<Utc>> {
    DateTime::parse_from_rfc3339(value.trim())
        .ok()
        .map(|dt| dt.with_timezone(&Utc))
}

pub fn date_label(date: NaiveDate) -> String {
    date.format("%d.%m.%Y").to_string()
}

pub fn kyiv_date(now_utc: DateTime<Utc>) -> NaiveDate {
    now_utc.with_timezone(&KYIV).date_naive()
}

fn hhmm_from_parts(hour: i64, minute: i64) -> String {
    format!("{:02}:{:02}", hour.rem_euclid(24), minute.rem_euclid(60))
}

fn default_slot(index: usize) -> TimeSlot {
    slot_with_id(index, index as i64 + 1)
}

fn slot_with_id(index: usize, id: i64) -> TimeSlot {
    let start_min = index as i64 * SLOT_MINUTES;
    let end_min = start_min + SLOT_MINUTES;
    let end = if index + 1 == SLOT_COUNT {
        "24:00".to_string()
    } else {
        hhmm_from_parts(end_min / 60, end_min % 60)
    };
    TimeSlot {
        id,
        start: hhmm_from_parts(start_min / 60, start_min % 60),
        end,
    }
}

/// End-of-day boundary label: the last half-hour slot ends at "24:00", never
/// "00:00", so every range/CSV/ICS consumer sees a monotonic day.
fn normalized_slot_end(index: usize, end: String) -> String {
    if index + 1 == SLOT_COUNT && (end == "00:00" || end == "24:00") {
        "24:00".to_string()
    } else {
        end
    }
}

/// Parses "HH:MM" or "HH:MM:SS" without byte slicing, so arbitrary UTF-8 input
/// (including malformed API data) can never panic. When [allow_end_of_day] is
/// set, the canonical end-of-day boundary "24:00" (optionally ":00" seconds)
/// is accepted and normalized to "24:00".
fn trim_time(raw: &str, allow_end_of_day: bool) -> Option<String> {
    let t = raw.trim();
    let mut parts = t.split(':');
    let h = parts.next()?;
    let m = parts.next()?;
    let s = parts.next();
    if parts.next().is_some() {
        return None;
    }
    let is_two_digits = |p: &str| p.len() == 2 && p.bytes().all(|b| b.is_ascii_digit());
    if !is_two_digits(h) || !is_two_digits(m) {
        return None;
    }
    let ss = if let Some(sec) = s {
        if !is_two_digits(sec) {
            return None;
        }
        let ss: u32 = sec.parse().ok()?;
        if ss >= 60 {
            return None;
        }
        Some(ss)
    } else {
        None
    };
    let hh: u32 = h.parse().ok()?;
    let mm: u32 = m.parse().ok()?;
    if allow_end_of_day && hh == 24 && mm == 0 && ss.unwrap_or(0) == 0 {
        return Some("24:00".to_string());
    }
    if hh >= 24 || mm >= 60 {
        return None;
    }
    Some(format!("{:02}:{:02}", hh, mm))
}

fn slot_index_from_hhmm(hhmm: &str) -> Option<usize> {
    let (h, m) = hhmm.split_once(':')?;
    let mm = m.parse::<usize>().ok()?;
    if mm != 0 && mm != 30 {
        return None;
    }
    let hh = h.parse::<usize>().ok()?;
    let total = hh * 60 + mm;
    let idx = total / (SLOT_MINUTES as usize);
    (idx < SLOT_COUNT).then_some(idx)
}

/// Builds the 48-slot civil-time grid of Kyiv (00:00 … 23:30). Each API row is
/// placed by its `start` time, not by `id == index + 1`; missing/invalid rows
/// fall back to the standard half-hour grid. Also returns the mapping
/// `API time_series_id → slot index` used when applying schedule entries.
pub fn normalize_time_series(
    raw: &[RawTimeSeries],
    warnings: &mut Vec<String>,
) -> (Vec<TimeSlot>, HashMap<i64, usize>) {
    let mut slots: Vec<Option<TimeSlot>> = vec![None; SLOT_COUNT];
    let mut index_map: HashMap<i64, usize> = HashMap::new();
    let mut invalid_or_duplicate = 0usize;

    for item in raw {
        let parsed = match (trim_time(&item.start, false), trim_time(&item.end, true)) {
            (Some(start), Some(end)) => slot_index_from_hhmm(&start)
                .filter(|idx| *idx < SLOT_COUNT)
                .map(|idx| (start, end, idx))
                .filter(|(_, end, idx)| end != "24:00" || idx + 1 == SLOT_COUNT),
            _ => None,
        };
        match parsed {
            Some((start, end, idx))
                if slots[idx].is_none() && !index_map.contains_key(&item.id) =>
            {
                slots[idx] = Some(TimeSlot {
                    id: item.id,
                    start,
                    end: normalized_slot_end(idx, end),
                });
                index_map.insert(item.id, idx);
            }
            _ => invalid_or_duplicate += 1,
        }
    }

    // An empty or completely invalid reference falls back to the canonical
    // half-hour grid (IDs 1..48). A partial reference with non-standard IDs
    // keeps its own mapping; missing cells must never alias an API ID.
    let standard_grid = raw.is_empty()
        || index_map.is_empty()
        || index_map
            .iter()
            .all(|(id, idx)| *id == *idx as i64 + 1);

    let mut out = Vec::with_capacity(SLOT_COUNT);
    let mut missing_cells = 0usize;
    let mut next_synthetic_id: i64 = -1;
    for (idx, slot) in slots.into_iter().enumerate() {
        match slot {
            Some(s) => out.push(s),
            None => {
                missing_cells += 1;
                if standard_grid {
                    let fallback = default_slot(idx);
                    index_map.entry(fallback.id).or_insert(idx);
                    out.push(fallback);
                } else {
                    // Non-standard partial grid: give synthetic placeholder
                    // slots unique negative IDs that cannot collide with any
                    // real API ID. They are intentionally not added to the
                    // schedule-ID map, so unknown schedule references stay
                    // rejected rather than mapped to a guessed slot.
                    while index_map.contains_key(&next_synthetic_id)
                        || out.iter().any(|slot| slot.id == next_synthetic_id)
                    {
                        next_synthetic_id -= 1;
                    }
                    out.push(slot_with_id(idx, next_synthetic_id));
                    next_synthetic_id -= 1;
                }
            }
        }
    }
    if missing_cells > 0 {
        push_warning(
            warnings,
            format!(
                "В справочнике временных слотов отсутствовало {} из 48 — использованы стандартные получасовые интервалы.",
                missing_cells
            ),
        );
    }
    if invalid_or_duplicate > 0 {
        push_warning(
            warnings,
            format!(
                "В справочнике временных слотов найдено некорректных или повторяющихся записей: {}.",
                invalid_or_duplicate
            ),
        );
    }
    (out, index_map)
}

/// Human-friendly ordering: sub-queues by numeric parts (1.1, 1.2, …, 6.2),
/// city queues numerically with (Р) variants after the base ones.
pub fn queue_sort_key(q: &QueueInfo) -> (u8, u8, u64, u64, String) {
    let type_rank = match q.queue_type.as_str() {
        "sub" => 0u8,
        "city" => 1u8,
        "district" => 2u8,
        _ => 3u8,
    };
    if let Some((a, b)) = q.name.split_once('.') {
        if let (Ok(x), Ok(y)) = (a.trim().parse::<u64>(), b.trim().parse::<u64>()) {
            return (type_rank, 0u8, x, y, q.name.clone());
        }
    }
    let has_suffix = q.name.contains('(') || q.name.contains('（');
    let digits: String = q
        .name
        .trim()
        .chars()
        .take_while(|c| c.is_ascii_digit())
        .collect();
    let num = digits.parse::<u64>().unwrap_or(u64::MAX);
    let group = if !digits.is_empty() && !has_suffix {
        1u8
    } else if !digits.is_empty() {
        2u8
    } else {
        3u8
    };
    (type_rank, group, num, 0, q.name.clone())
}

fn push_warning(warnings: &mut Vec<String>, message: String) {
    if warnings.len() < 24 && !warnings.iter().any(|w| w == &message) {
        warnings.push(message);
    }
}

fn parse_schedules(json: &str) -> Result<Vec<RawSchedule>, DomainError> {
    let trimmed = json.trim_start_matches('\u{feff}').trim_start();
    // Try the documented array shape first so its error message is preserved.
    match serde_json::from_str::<Vec<RawSchedule>>(trimmed) {
        Ok(list) => Ok(list),
        Err(list_err) => {
            #[derive(Deserialize)]
            struct Wrapped {
                schedules: Vec<RawSchedule>,
            }
            match serde_json::from_str::<Wrapped>(trimmed) {
                Ok(wrapped) => Ok(wrapped.schedules),
                Err(_) => Err(DomainError(format!(
                    "Некорректный ответ расписания: {}",
                    truncate_chars(&list_err.to_string(), MAX_JSON_ERROR_CHARS)
                ))),
            }
        }
    }
}

fn parse_vec<T: for<'de> Deserialize<'de>>(json: &str, what: &str) -> Result<Vec<T>, DomainError> {
    let trimmed = json.trim_start_matches('\u{feff}').trim_start();
    serde_json::from_str::<Vec<T>>(trimmed).map_err(|e| {
        DomainError(format!(
            "Некорректный ответ «{}»: {}",
            what,
            truncate_chars(&e.to_string(), MAX_JSON_ERROR_CHARS)
        ))
    })
}

#[derive(Default)]
struct DayBuild {
    schedule_ids: BTreeSet<i64>,
    /// queue_id -> 48 raw slots (None = ON by default).
    statuses: HashMap<i64, [Option<Status>; SLOT_COUNT]>,
}

/// Builds the canonical model from the five raw API payloads.
///
/// `now_utc` is injected for deterministic tests.
#[allow(clippy::too_many_arguments)]
pub fn build_app_data(
    schedule_json: &str,
    q1_json: &str,
    q2_json: &str,
    q3_json: &str,
    timeseries_json: &str,
    transport: &str,
    now_utc: DateTime<Utc>,
    reference_fetched_at: Option<&str>,
) -> Result<AppData, DomainError> {
    let mut warnings: Vec<String> = Vec::new();

    let raw_schedules = parse_schedules(schedule_json)?;
    let raw_city = parse_vec::<RawQueue>(q1_json, "городские очереди")?;
    let raw_district = parse_vec::<RawQueue>(q2_json, "районные очереди")?;
    let raw_sub = parse_vec::<RawQueue>(q3_json, "подочереди")?;
    let raw_ts = parse_vec::<RawTimeSeries>(timeseries_json, "временные слоты")?;

    if raw_sub.is_empty() {
        return Err(DomainError(
            "Справочник подочередей ГПВ пуст — данные не могут быть построены.".to_string(),
        ));
    }

    let mut queue_map: HashMap<i64, QueueInfo> = HashMap::new();
    for raw in raw_sub.into_iter().chain(raw_city).chain(raw_district) {
        if raw.is_deleted() {
            continue;
        }
        queue_map
            .entry(raw.id)
            .or_insert_with(|| raw.into_info());
    }
    if queue_map.is_empty() || !queue_map.values().any(|q| q.queue_type == "sub") {
        return Err(DomainError(
            "Сайт вернул пустой список очередей — данные не могут быть построены.".to_string(),
        ));
    }

    let (time_series, ts_index) = normalize_time_series(&raw_ts, &mut warnings);

    let mut days: BTreeMap<NaiveDate, DayBuild> = BTreeMap::new();
    let mut revision: Option<(DateTime<Utc>, String)> = None;
    let mut unknown_kinds: BTreeSet<String> = BTreeSet::new();
    let mut unknown_queue_ids: BTreeSet<i64> = BTreeSet::new();
    let mut bad_from = 0usize;
    let mut bad_slot = 0usize;
    let mut skipped_schedules = 0usize;
    let mut non_midnight = 0usize;
    let mut conflicts = 0usize;

    // Deterministic revision order: older `from` first, then lower id. When the
    // operator republishes the same Kyiv day, the newer revision is applied later.
    let mut parsed_schedules: Vec<(DateTime<Utc>, &RawSchedule)> = Vec::new();
    for schedule in &raw_schedules {
        match parse_utc(&schedule.from) {
            Some(dt) => parsed_schedules.push((dt, schedule)),
            None => bad_from += 1,
        }
    }
    parsed_schedules.sort_by_key(|(from, s)| (*from, s.id));

    for (from_utc, schedule) in parsed_schedules {
        let from_local = from_utc.with_timezone(&KYIV);
        let schedule_local_date = from_local.date_naive();
        if from_local.hour() != 0 || from_local.minute() != 0 || from_local.second() != 0 {
            non_midnight += 1;
        }

        // Collect changes first so a schedule whose entries are all invalid does
        // not leave behind a fake "published" all-ON day or advance revision_at.
        let mut changes: Vec<(usize, i64, Status)> = Vec::with_capacity(schedule.series.len());
        let mut schedule_revision: Option<DateTime<Utc>> = None;
        for entry in &schedule.series {
            let idx = match ts_index.get(&entry.time_series_id) {
                Some(idx) => *idx,
                None => {
                    bad_slot += 1;
                    continue;
                }
            };

            let stamp = entry
                .updated_at
                .as_deref()
                .and_then(parse_utc)
                .or_else(|| entry.created_at.as_deref().and_then(parse_utc));
            if let Some(stamp) = stamp {
                if schedule_revision.is_none_or(|cur| stamp > cur) {
                    schedule_revision = Some(stamp);
                }
            }

            let raw_kind = entry
                .kind
                .as_deref()
                .map(str::trim)
                .filter(|s| !s.is_empty());
            let status = match raw_kind.and_then(Status::from_api) {
                Some(s) => s,
                None => {
                    let label =
                        truncate_chars(raw_kind.unwrap_or("(пусто)"), MAX_STATUS_LABEL_CHARS);
                    if unknown_kinds.insert(label.clone()) {
                        push_warning(
                            &mut warnings,
                            format!(
                                "Неизвестный тип статуса «{}» — показан как отключение.",
                                label
                            ),
                        );
                    }
                    Status::Off
                }
            };

            if !queue_map.contains_key(&entry.outage_queue_id) {
                unknown_queue_ids.insert(entry.outage_queue_id);
            }
            changes.push((idx, entry.outage_queue_id, status));
        }

        if !schedule.series.is_empty() && changes.is_empty() {
            skipped_schedules += 1;
            continue;
        }

        if let Some(stamp) = schedule_revision {
            if revision.as_ref().is_none_or(|(cur, _)| stamp > *cur) {
                revision = Some((stamp, stamp.to_rfc3339_opts(SecondsFormat::Millis, true)));
            }
        }

        // Slots are indices of the civil Kyiv time grid; `from` only selects the
        // calendar day. This keeps DST days (23/25 real hours) aligned with the
        // 48 nominal half-hour slots shown on the website.
        let day = days.entry(schedule_local_date).or_default();
        day.schedule_ids.insert(schedule.id);
        for (idx, queue_id, status) in changes {
            let slots = day
                .statuses
                .entry(queue_id)
                .or_insert([None; SLOT_COUNT]);
            let previous = slots[idx];
            if let Some(prev) = previous {
                if prev != status {
                    conflicts += 1;
                }
            }
            slots[idx] = Some(merge_status(previous, status));
        }
    }

    if conflicts > 0 {
        push_warning(
            &mut warnings,
            format!(
                "Обнаружено конфликтующих записей расписания: {} (применено правило сайта: SURE_OFF имеет приоритет, иначе побеждает последняя запись).",
                conflicts
            ),
        );
    }
    if non_midnight > 0 {
        push_warning(
            &mut warnings,
            format!(
                "Расписаний, начинающихся не с 00:00 по Киеву: {}. Слоты сопоставлены по номерам получасовых интервалов.",
                non_midnight
            ),
        );
    }
    if skipped_schedules > 0 {
        push_warning(
            &mut warnings,
            format!(
                "Пропущено расписаний, в которых ни одна запись не попала в сетку слотов: {}.",
                skipped_schedules
            ),
        );
    }
    if bad_from > 0 {
        push_warning(
            &mut warnings,
            format!(
                "Пропущено расписаний с некорректной датой начала: {}.",
                bad_from
            ),
        );
    }
    if bad_slot > 0 {
        push_warning(
            &mut warnings,
            format!("Пропущено записей с некорректным номером слота: {}.", bad_slot),
        );
    }
    for qid in unknown_queue_ids {
        push_warning(
            &mut warnings,
            format!(
                "В расписании встретилась очередь id={}, которой нет в справочнике.",
                qid
            ),
        );
        queue_map.insert(
            qid,
            QueueInfo {
                id: qid,
                name: format!("ID {}", qid),
                type_id: 0,
                queue_type: "other".to_string(),
                enabled: false,
            },
        );
    }

    // The website always shows today's date, even when no schedule was published;
    // `has_schedule=false` lets the UI show an honest "not published" state.
    let today = kyiv_date(now_utc);
    days.entry(today).or_default();

    let mut queues: Vec<QueueInfo> = queue_map.into_values().collect();
    queues.sort_by_key(queue_sort_key);

    let has_today_schedule = days
        .get(&today)
        .map(|d| !d.schedule_ids.is_empty())
        .unwrap_or(false);

    let day_list: Vec<DayData> = days
        .into_iter()
        .map(|(date, build)| {
            let schedule_ids: Vec<i64> = build.schedule_ids.into_iter().collect();
            let has_schedule = !schedule_ids.is_empty();
            let day_queues = queues
                .iter()
                .map(|q| {
                    let arr = build.statuses.get(&q.id);
                    let statuses = (0..SLOT_COUNT)
                        .map(|i| arr.and_then(|slots| slots[i]).unwrap_or(Status::On))
                        .collect();
                    DayQueue {
                        queue_id: q.id,
                        queue_name: q.name.clone(),
                        statuses,
                    }
                })
                .collect();
            DayData {
                date: date.format("%Y-%m-%d").to_string(),
                date_label: date_label(date),
                schedule_ids,
                has_schedule,
                queues: day_queues,
            }
        })
        .collect();

    if raw_schedules.is_empty() {
        push_warning(
            &mut warnings,
            "Активное расписание пусто: сайт не вернул ни одного опубликованного графика."
                .to_string(),
        );
    } else if !has_today_schedule {
        push_warning(
            &mut warnings,
            "График на сегодня (по Киеву) не опубликован.".to_string(),
        );
    }

    let fetched_at = now_utc.to_rfc3339_opts(SecondsFormat::Millis, true);
    Ok(AppData {
        schema_version: SCHEMA_VERSION,
        source: SOURCE_URL.to_string(),
        fetched_at: fetched_at.clone(),
        transport: transport.to_string(),
        reference_fetched_at: reference_fetched_at
            .filter(|s| !s.trim().is_empty())
            .map(str::to_string)
            .unwrap_or(fetched_at),
        revision_at: revision.map(|(_, s)| s),
        today_kyiv: today.format("%Y-%m-%d").to_string(),
        timezone: TIMEZONE_NAME.to_string(),
        queues,
        time_series,
        days: day_list,
        warnings,
    })
}

/// Formats an arbitrary UTC instant in Kyiv time as `HH:MM` (used in tests/diagnostics).
#[allow(dead_code)]
pub fn kyiv_hhmm(utc: DateTime<Utc>) -> String {
    let local = utc.with_timezone(&KYIV);
    format!("{:02}:{:02}", local.hour(), local.minute())
}

/// Helper for tests: builds a UTC instant from a Kyiv local date/time.
#[allow(dead_code)]
pub fn kyiv_to_utc(date: NaiveDate, hour: u32, minute: u32) -> DateTime<Utc> {
    KYIV
        .from_local_datetime(&date.and_hms_opt(hour, minute, 0).unwrap())
        .earliest()
        .map(|d| d.with_timezone(&Utc))
        .unwrap_or_else(Utc::now)
}
