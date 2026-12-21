//! Comparing two to four outage queues for one Kyiv calendar day.
//!
//! Aggregate categories (see [`crate::model::Status::category`]):
//! * `ON` — guaranteed power;
//! * `OFF` / `SURE_OFF` — confirmed/forecast outage;
//! * `POSSIBLE_OUTAGE` / `PROBABLY_OFF` — uncertain (possible outage or
//!   energization/de-energization switching).
//!
//! A pairwise difference is counted as *clear* only for `ON` vs confirmed
//! `OFF`. Every slot involving an uncertain status is counted as *uncertain* so
//! the comparison never claims a guaranteed advantage the schedule does not give.

use chrono::{DateTime, Utc};
use serde::Serialize;

use crate::domain::kyiv_date;
use crate::model::{AppData, DayData, Status, StatusCategory, SLOT_COUNT, SLOT_MINUTES, TIMEZONE_NAME};

#[derive(Debug, Clone, Serialize)]
pub struct CompareQueue {
    pub id: i64,
    pub name: String,
}

#[derive(Debug, Clone, Serialize)]
pub struct QueueStats {
    pub queue_id: i64,
    pub queue_name: String,
    /// Guaranteed light (ON slots).
    pub on_minutes: i64,
    /// Confirmed outage (OFF + SURE_OFF slots).
    pub off_minutes: i64,
    /// Uncertain slots (PROBABLY_OFF).
    pub probably_minutes: i64,
    /// Best case: ON + PROBABLY_OFF (if every uncertain slot turns out to have light).
    pub best_light_minutes: i64,
    /// Neutral expectation with 50% light probability in PROBABLY_OFF slots.
    pub expected_light_minutes: i64,
    pub total_minutes: i64,
}

#[derive(Debug, Clone, Serialize)]
pub struct Leaders {
    pub most_light_ids: Vec<i64>,
    pub least_light_ids: Vec<i64>,
    pub most_off_ids: Vec<i64>,
    pub least_off_ids: Vec<i64>,
    /// Empty when no selected queue has any uncertain slots.
    pub most_uncertain_ids: Vec<i64>,
    pub least_uncertain_ids: Vec<i64>,
}

#[derive(Debug, Clone, Serialize)]
pub struct SlotStatus {
    pub queue_id: i64,
    pub status: Status,
}

#[derive(Debug, Clone, Serialize)]
pub struct SlotComparison {
    pub index: usize,
    pub start: String,
    pub end: String,
    pub statuses: Vec<SlotStatus>,
    /// "all_on" | "all_off" | "all_probably" | "clear_split" | "uncertain"
    pub kind: String,
    pub on_ids: Vec<i64>,
    pub off_ids: Vec<i64>,
    pub probably_ids: Vec<i64>,
}

#[derive(Debug, Clone, Serialize)]
pub struct CompareWindow {
    pub start_index: usize,
    pub end_index: usize,
    pub start: String,
    pub end: String,
    pub slot_count: usize,
    pub kind: String,
    pub on_ids: Vec<i64>,
    pub off_ids: Vec<i64>,
    pub probably_ids: Vec<i64>,
}

#[derive(Debug, Clone, Serialize)]
pub struct PairwiseStats {
    pub a_id: i64,
    pub b_id: i64,
    pub a_name: String,
    pub b_name: String,
    pub common_on_minutes: i64,
    pub common_off_minutes: i64,
    /// Slots where A is ON and B is confirmed OFF.
    pub clear_a_minutes: i64,
    /// Slots where B is ON and A is confirmed OFF.
    pub clear_b_minutes: i64,
    /// Slots where at least one side is PROBABLY_OFF (difference is not guaranteed).
    pub uncertain_minutes: i64,
    /// Slots where A is "not worse, possibly better": (A=ON, B=PROBABLY) or (A=PROBABLY, B=OFF).
    pub weak_a_minutes: i64,
    /// Slots where B is "not worse, possibly better": (B=ON, A=PROBABLY) or (B=PROBABLY, A=OFF).
    pub weak_b_minutes: i64,
    /// Slots where both sides are PROBABLY_OFF (pure uncertainty, a tie).
    pub common_probably_minutes: i64,
    /// Slots where both sides are confirmed OFF but the raw subtypes differ (OFF vs SURE_OFF).
    pub tie_raw_diff_slots: i64,
    /// Slot-level verdict: "equal" | "uncertain_only" | "a_better" | "b_better" | "mixed".
    /// Based only on confirmed local differences (ON vs OFF).
    pub verdict: String,
    /// Interval dominance by whole-day metrics: "a" | "b" | "a_weak" | "b_weak" | "equal" | "depends_on_q".
    pub dominance: String,
    /// Difference in guaranteed light: worst(A) − worst(B), minutes.
    pub delta_worst_minutes: i64,
    /// Difference in best-case light: best(A) − best(B), minutes.
    pub delta_best_minutes: i64,
    /// When dominance = "depends_on_q": threshold q* in [0, 1] (share of light in
    /// uncertain slots). A is better for q < q* if delta_worst > 0, and for q > q*
    /// if delta_worst < 0.
    pub q_star: Option<f64>,
    pub has_uncertainty: bool,
}

#[derive(Debug, Clone, Serialize)]
pub struct CompareResult {
    pub date: String,
    pub date_label: String,
    pub timezone: String,
    pub has_schedule: bool,
    pub queues: Vec<CompareQueue>,
    pub stats: Vec<QueueStats>,
    pub leaders: Leaders,
    pub slots: Vec<SlotComparison>,
    pub windows: Vec<CompareWindow>,
    pub pairwise: Vec<PairwiseStats>,
    pub total_minutes: i64,
}

#[derive(Debug, Clone, Serialize)]
pub struct CompareEnvelope {
    pub ok: bool,
    pub result: Option<CompareResult>,
    pub error: Option<String>,
    pub error_code: Option<String>,
}

impl CompareEnvelope {
    pub fn ok(result: CompareResult) -> Self {
        CompareEnvelope {
            ok: true,
            result: Some(result),
            error: None,
            error_code: None,
        }
    }

    pub fn err(code: &str, message: impl Into<String>) -> Self {
        CompareEnvelope {
            ok: false,
            result: None,
            error: Some(message.into()),
            error_code: Some(code.to_string()),
        }
    }
}

fn slot_kind(statuses: &[Status]) -> &'static str {
    let all_on = statuses.iter().all(|s| s.category() == StatusCategory::On);
    if all_on {
        return "all_on";
    }
    let all_off = statuses.iter().all(|s| s.category() == StatusCategory::Off);
    if all_off {
        return "all_off";
    }
    let all_probably = statuses
        .iter()
        .all(|s| s.category() == StatusCategory::Probably);
    if all_probably {
        return "all_probably";
    }
    if statuses
        .iter()
        .any(|s| s.category() == StatusCategory::Probably)
    {
        "uncertain"
    } else {
        "clear_split"
    }
}

fn ids_equal(a: &[i64], b: &[i64]) -> bool {
    a == b
}

/// Computes the full comparison. `queue_ids` order defines the A/B ordering in
/// pairwise rows and the row order in the UI; duplicates are ignored.
pub fn compare(
    data: &AppData,
    queue_ids: &[i64],
    date_key: Option<&str>,
    now_utc: DateTime<Utc>,
) -> Result<CompareResult, String> {
    let mut ids: Vec<i64> = Vec::new();
    for id in queue_ids {
        if !ids.contains(id) {
            ids.push(*id);
        }
    }
    if ids.len() < 2 {
        return Err("Для сравнения выберите минимум две очереди.".to_string());
    }
    if ids.len() > 4 {
        return Err("Одновременно можно сравнивать не более четырёх очередей.".to_string());
    }

    let mut queues: Vec<CompareQueue> = Vec::new();
    for id in &ids {
        let q = data
            .queues
            .iter()
            .find(|q| q.id == *id)
            .ok_or_else(|| format!("Очередь id={} отсутствует в загруженных данных.", id))?;
        queues.push(CompareQueue {
            id: q.id,
            name: q.name.clone(),
        });
    }

    // An explicitly requested date must exist — silently substituting another
    // day would make JNI callers compare the wrong schedule. With no date, pick
    // the first published day (live today → fetch-day today → earliest).
    let day: &DayData = match date_key.map(str::trim).filter(|s| !s.is_empty()) {
        Some(requested) => data
            .day(requested)
            .ok_or_else(|| format!("Нет данных за {} — сравнивать нечего.", requested))?,
        None => {
            let live_today = kyiv_date(now_utc).format("%Y-%m-%d").to_string();
            data.days
                .iter()
                .find(|d| d.date == live_today && d.has_schedule)
                .or_else(|| data.day(&data.today_kyiv).filter(|d| d.has_schedule))
                .or_else(|| data.days.iter().find(|d| d.has_schedule))
                .ok_or_else(|| "В загруженных данных нет опубликованных дней расписания.".to_string())?
        }
    };
    if !day.has_schedule {
        return Err(format!(
            "График на {} не опубликован — сравнивать нечего.",
            day.date_label
        ));
    }

    // Resolve 48 statuses per selected queue (missing entries default to ON,
    // exactly like the official website).
    let mut per_queue: Vec<Vec<Status>> = Vec::with_capacity(ids.len());
    for id in &ids {
        let day_queue = day.queues.iter().find(|q| q.queue_id == *id);
        let mut statuses = Vec::with_capacity(SLOT_COUNT);
        for i in 0..SLOT_COUNT {
            let st = day_queue
                .and_then(|q| q.statuses.get(i).copied())
                .unwrap_or(Status::On);
            statuses.push(st);
        }
        per_queue.push(statuses);
    }

    let n = ids.len();
    let total_minutes = (SLOT_COUNT as i64) * SLOT_MINUTES;

    // --- per-queue stats -------------------------------------------------
    let mut stats: Vec<QueueStats> = Vec::with_capacity(n);
    for (qi, q) in queues.iter().enumerate() {
        let mut on = 0i64;
        let mut off = 0i64;
        let mut probably = 0i64;
        for st in &per_queue[qi] {
            match st.category() {
                StatusCategory::On => on += SLOT_MINUTES,
                StatusCategory::Off => off += SLOT_MINUTES,
                StatusCategory::Probably => probably += SLOT_MINUTES,
            }
        }
        stats.push(QueueStats {
            queue_id: q.id,
            queue_name: q.name.clone(),
            on_minutes: on,
            off_minutes: off,
            probably_minutes: probably,
            best_light_minutes: on + probably,
            expected_light_minutes: on + probably / 2,
            total_minutes,
        });
    }

    // --- leaders ---------------------------------------------------------
    let max_on = stats.iter().map(|s| s.on_minutes).max().unwrap_or(0);
    let min_on = stats.iter().map(|s| s.on_minutes).min().unwrap_or(0);
    let max_off = stats.iter().map(|s| s.off_minutes).max().unwrap_or(0);
    let min_off = stats.iter().map(|s| s.off_minutes).min().unwrap_or(0);
    let max_prob = stats.iter().map(|s| s.probably_minutes).max().unwrap_or(0);
    let min_prob = stats.iter().map(|s| s.probably_minutes).min().unwrap_or(0);

    let leaders = Leaders {
        most_light_ids: stats
            .iter()
            .filter(|s| s.on_minutes == max_on)
            .map(|s| s.queue_id)
            .collect(),
        least_light_ids: stats
            .iter()
            .filter(|s| s.on_minutes == min_on)
            .map(|s| s.queue_id)
            .collect(),
        most_off_ids: stats
            .iter()
            .filter(|s| s.off_minutes == max_off)
            .map(|s| s.queue_id)
            .collect(),
        least_off_ids: stats
            .iter()
            .filter(|s| s.off_minutes == min_off)
            .map(|s| s.queue_id)
            .collect(),
        most_uncertain_ids: if max_prob > 0 {
            stats
                .iter()
                .filter(|s| s.probably_minutes == max_prob)
                .map(|s| s.queue_id)
                .collect()
        } else {
            Vec::new()
        },
        least_uncertain_ids: if max_prob > 0 {
            stats
                .iter()
                .filter(|s| s.probably_minutes == min_prob)
                .map(|s| s.queue_id)
                .collect()
        } else {
            Vec::new()
        },
    };

    // --- per-slot comparison --------------------------------------------
    let mut slots: Vec<SlotComparison> = Vec::with_capacity(SLOT_COUNT);
    for i in 0..SLOT_COUNT {
        let mut statuses = Vec::with_capacity(n);
        let status_values: Vec<Status> = per_queue.iter().map(|queue| queue[i]).collect();
        let mut on_ids = Vec::new();
        let mut off_ids = Vec::new();
        let mut probably_ids = Vec::new();
        for (qi, st) in status_values.iter().enumerate() {
            let qid = queues[qi].id;
            statuses.push(SlotStatus {
                queue_id: qid,
                status: *st,
            });
            match st.category() {
                StatusCategory::On => on_ids.push(qid),
                StatusCategory::Off => off_ids.push(qid),
                StatusCategory::Probably => probably_ids.push(qid),
            }
        }
        let ts = data.time_series.get(i);
        let start = ts.map(|t| t.start.clone()).unwrap_or_else(|| {
            let m = i as i64 * SLOT_MINUTES;
            format!("{:02}:{:02}", m / 60, m % 60)
        });
        let end = match ts {
            Some(t) if i + 1 == SLOT_COUNT && (t.end == "00:00" || t.end == "24:00") => {
                "24:00".to_string()
            }
            Some(t) => t.end.clone(),
            None => {
                let m = (i as i64 + 1) * SLOT_MINUTES;
                if i + 1 == SLOT_COUNT {
                    "24:00".to_string()
                } else {
                    format!("{:02}:{:02}", (m / 60), m % 60)
                }
            }
        };
        let kind = slot_kind(&status_values).to_string();
        slots.push(SlotComparison {
            index: i,
            start,
            end,
            statuses,
            kind,
            on_ids,
            off_ids,
            probably_ids,
        });
    }

    // --- windows: consecutive slots with the same kind, same sets and same
    // raw five-state statuses per queue. Splitting on raw statuses keeps the
    // window's displayed statuses truthful (e.g. POSSIBLE_OUTAGE vs
    // PROBABLY_OFF, or OFF vs SURE_OFF, inside one macro category).
    let mut windows: Vec<CompareWindow> = Vec::new();
    for slot in &slots {
        let prev_raw_matches = windows
            .last()
            .and_then(|w| slots.get(w.end_index))
            .is_some_and(|prev| {
                prev.statuses.len() == slot.statuses.len()
                    && prev
                        .statuses
                        .iter()
                        .zip(slot.statuses.iter())
                        .all(|(a, b)| a.queue_id == b.queue_id && a.status == b.status)
            });
        let can_extend = windows.last().is_some_and(|w| {
            w.end_index + 1 == slot.index
                && w.kind == slot.kind
                && ids_equal(&w.on_ids, &slot.on_ids)
                && ids_equal(&w.off_ids, &slot.off_ids)
                && ids_equal(&w.probably_ids, &slot.probably_ids)
                && prev_raw_matches
        });
        if can_extend {
            let w = windows.last_mut().expect("checked above");
            w.end_index = slot.index;
            w.end = slot.end.clone();
            w.slot_count += 1;
        } else {
            windows.push(CompareWindow {
                start_index: slot.index,
                end_index: slot.index,
                start: slot.start.clone(),
                end: slot.end.clone(),
                slot_count: 1,
                kind: slot.kind.clone(),
                on_ids: slot.on_ids.clone(),
                off_ids: slot.off_ids.clone(),
                probably_ids: slot.probably_ids.clone(),
            });
        }
    }

    // --- pairwise comparison --------------------------------------------
    let mut pairwise: Vec<PairwiseStats> = Vec::new();
    for a in 0..n {
        for b in (a + 1)..n {
            let mut common_on = 0i64;
            let mut common_off = 0i64;
            let mut clear_a = 0i64;
            let mut clear_b = 0i64;
            let mut uncertain = 0i64;
            let mut weak_a = 0i64;
            let mut weak_b = 0i64;
            let mut common_probably = 0i64;
            let mut tie_raw_diff_slots = 0i64;
            for (raw_a, raw_b) in per_queue[a].iter().zip(per_queue[b].iter()) {
                let (raw_a, raw_b) = (*raw_a, *raw_b);
                let ca = raw_a.category();
                let cb = raw_b.category();
                match (ca, cb) {
                    (StatusCategory::On, StatusCategory::On) => common_on += SLOT_MINUTES,
                    (StatusCategory::Off, StatusCategory::Off) => {
                        common_off += SLOT_MINUTES;
                        if raw_a != raw_b {
                            tie_raw_diff_slots += 1;
                        }
                    }
                    (StatusCategory::On, StatusCategory::Off) => clear_a += SLOT_MINUTES,
                    (StatusCategory::Off, StatusCategory::On) => clear_b += SLOT_MINUTES,
                    // A = ON, B uncertain: A is never worse, possibly better.
                    (StatusCategory::On, StatusCategory::Probably) => {
                        weak_a += SLOT_MINUTES;
                        uncertain += SLOT_MINUTES;
                    }
                    // A uncertain, B = ON: B is never worse, possibly better.
                    (StatusCategory::Probably, StatusCategory::On) => {
                        weak_b += SLOT_MINUTES;
                        uncertain += SLOT_MINUTES;
                    }
                    // A uncertain, B confirmed OFF: A is never worse, possibly better.
                    (StatusCategory::Probably, StatusCategory::Off) => {
                        weak_a += SLOT_MINUTES;
                        uncertain += SLOT_MINUTES;
                    }
                    // A confirmed OFF, B uncertain: B is never worse, possibly better.
                    (StatusCategory::Off, StatusCategory::Probably) => {
                        weak_b += SLOT_MINUTES;
                        uncertain += SLOT_MINUTES;
                    }
                    // Both uncertain: pure uncertainty, a tie; raw official
                    // subtypes (POSSIBLE_OUTAGE vs PROBABLY_OFF) still differ.
                    (StatusCategory::Probably, StatusCategory::Probably) => {
                        common_probably += SLOT_MINUTES;
                        uncertain += SLOT_MINUTES;
                        if raw_a != raw_b {
                            tie_raw_diff_slots += 1;
                        }
                    }
                }
            }
            let stats_a = &stats[a];
            let stats_b = &stats[b];
            let delta_worst = stats_a.on_minutes - stats_b.on_minutes;
            let delta_best = stats_a.best_light_minutes - stats_b.best_light_minutes;
            let dominance = if delta_worst == 0 && delta_best == 0 {
                "equal"
            } else if delta_worst >= 0 && delta_best >= 0 {
                if delta_worst > 0 && delta_best > 0 { "a" } else { "a_weak" }
            } else if delta_worst <= 0 && delta_best <= 0 {
                if delta_worst < 0 && delta_best < 0 { "b" } else { "b_weak" }
            } else {
                "depends_on_q"
            };
            let q_star = if (delta_worst > 0 && delta_best < 0)
                || (delta_worst < 0 && delta_best > 0)
            {
                let denom = (delta_worst.abs() + delta_best.abs()) as f64;
                let q = (delta_worst.abs() as f64) / denom;
                Some((q * 10_000.0).round() / 10_000.0)
            } else {
                None
            };
            let verdict = if clear_a == 0 && clear_b == 0 {
                if uncertain > 0 {
                    "uncertain_only".to_string()
                } else {
                    "equal".to_string()
                }
            } else if clear_a > clear_b {
                "a_better".to_string()
            } else if clear_b > clear_a {
                "b_better".to_string()
            } else {
                "mixed".to_string()
            };
            pairwise.push(PairwiseStats {
                a_id: queues[a].id,
                b_id: queues[b].id,
                a_name: queues[a].name.clone(),
                b_name: queues[b].name.clone(),
                common_on_minutes: common_on,
                common_off_minutes: common_off,
                clear_a_minutes: clear_a,
                clear_b_minutes: clear_b,
                uncertain_minutes: uncertain,
                weak_a_minutes: weak_a,
                weak_b_minutes: weak_b,
                common_probably_minutes: common_probably,
                tie_raw_diff_slots,
                verdict,
                dominance: dominance.to_string(),
                delta_worst_minutes: delta_worst,
                delta_best_minutes: delta_best,
                q_star,
                has_uncertainty: uncertain > 0,
            });
        }
    }

    Ok(CompareResult {
        date: day.date.clone(),
        date_label: day.date_label.clone(),
        timezone: TIMEZONE_NAME.to_string(),
        has_schedule: day.has_schedule,
        queues,
        stats,
        leaders,
        slots,
        windows,
        pairwise,
        total_minutes,
    })
}
