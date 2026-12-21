use chrono::{DateTime, Utc};
use energy_core::compare::{compare, CompareResult};
use energy_core::domain::{build_app_data, parse_utc};
use energy_core::model::{AppData, Status, StatusCategory, SLOT_COUNT};
use serde_json::{json, Value};

fn utc(s: &str) -> DateTime<Utc> {
    parse_utc(s).expect("valid test timestamp")
}

fn queues_json() -> (String, String, String) {
    let city = json!([
        {"id": 1, "name": "1", "type_id": 1, "enabled": 0},
        {"id": 2, "name": "2", "type_id": 1, "enabled": 1},
        {"id": 10, "name": "10", "type_id": 1, "enabled": 0},
        {"id": 29, "name": "1(Р)", "type_id": 1, "enabled": 0},
        {"id": 30, "name": "2(Р)", "type_id": 1, "enabled": 0}
    ])
    .to_string();
    let district = json!([
        {"id": 11, "name": "1", "type_id": 2, "enabled": 0},
        {"id": 12, "name": "2", "type_id": 2, "enabled": 0}
    ])
    .to_string();
    let sub = json!([
        {"id": 27, "name": "6.2", "type_id": 3, "enabled": 0},
        {"id": 19, "name": "3.1", "type_id": 3, "enabled": 1},
        {"id": 26, "name": "6.1", "type_id": 3, "enabled": 0},
        {"id": 14, "name": "1.1", "type_id": 3, "enabled": 1}
    ])
    .to_string();
    (city, district, sub)
}

fn series_json() -> String {
    let mut slots = Vec::new();
    for id in 1..=48 {
        let h = (id - 1) / 2;
        let m = if id % 2 == 1 { 0 } else { 30 };
        let end_min = (id * 30) % 1440;
        slots.push(json!({
            "id": id,
            "start": format!("{:02}:{:02}:00", h, m),
            "end": format!("{:02}:{:02}:00", end_min / 60, end_min % 60),
        }));
    }
    Value::Array(slots).to_string()
}

fn entry(queue_id: i64, slot_id: i64, kind: &str) -> Value {
    json!({
        "id": 1,
        "outage_schedule_id": 100,
        "time_series_id": slot_id,
        "outage_queue_id": queue_id,
        "created_at": "2026-12-16T21:38:46.000000Z",
        "updated_at": "2026-12-16T21:38:46.000000Z",
        "type": kind
    })
}

fn build_with(schedules: Value, now: &str) -> AppData {
    let (q1, q2, q3) = queues_json();
    build_app_data(
        &schedules.to_string(),
        &q1,
        &q2,
        &q3,
        &series_json(),
        "relay",
        utc(now),
        None,
    )
    .expect("data builds")
}

fn status_of(data: &AppData, date: &str, queue_name: &str, slot_index: usize) -> Status {
    let day = data.day(date).expect("day exists");
    let q = data.queue_by_name(queue_name).expect("queue exists");
    day.statuses_for(q.id)[slot_index]
}

// Local helper to avoid importing the Kotlin extension.
trait DayExt {
    fn statuses_for(&self, queue_id: i64) -> Vec<Status>;
}
impl DayExt for energy_core::model::DayData {
    fn statuses_for(&self, queue_id: i64) -> Vec<Status> {
        self.queues
            .iter()
            .find(|q| q.queue_id == queue_id)
            .map(|q| q.statuses.clone())
            .unwrap_or_else(|| vec![Status::On; SLOT_COUNT])
    }
}

#[test]
fn kyiv_timezone_and_slot_mapping_are_independent_of_utc_date() {
    // 2026-12-16T22:00Z = 2026-12-17 00:00 Kyiv (winter, UTC+2).
    let schedules = json!([{
        "id": 230,
        "from": "2026-12-16T22:00:00.000000Z",
        "to": "2026-12-17T21:59:00.000000Z",
        "series": [
            entry(27, 1, "PROBABLY_OFF"),
            entry(27, 5, "ON"),
            entry(27, 6, "OFF"),
            entry(27, 48, "SURE_OFF")
        ]
    }]);
    let data = build_with(schedules, "2026-12-17T00:25:00Z");
    assert_eq!(data.today_kyiv, "2026-12-17");
    let day = data.day("2026-12-17").expect("Kyiv day exists");
    assert!(day.has_schedule);
    assert_eq!(day.schedule_ids, vec![230]);
    assert_eq!(status_of(&data, "2026-12-17", "6.2", 0), Status::ProbablyOff);
    // 00:25Z = 02:25 Kyiv -> slot index 4 (02:00–02:30) = explicit ON.
    assert_eq!(status_of(&data, "2026-12-17", "6.2", 4), Status::On);
    // 00:30Z = 02:30 Kyiv -> index 5 = OFF.
    assert_eq!(status_of(&data, "2026-12-17", "6.2", 5), Status::Off);
    // Slot 48 (index 47) must belong to the same Kyiv day.
    assert_eq!(status_of(&data, "2026-12-17", "6.2", 47), Status::SureOff);
    assert_eq!(data.time_series.len(), 48);
    // The live API sends "00:00" for the last slot end; the canonical model
    // normalizes it to the monotonic end-of-day boundary "24:00".
    assert_eq!(data.time_series[47].end, "24:00");
}

#[test]
fn canonical_24_00_end_is_accepted_for_the_last_slot_only() {
    let (q1, q2, q3) = queues_json();
    let mut slots = Vec::new();
    for id in 1..=47 {
        let h = (id - 1) / 2;
        let m = if id % 2 == 1 { 0 } else { 30 };
        let end_min = (id * 30) % 1440;
        slots.push(json!({
            "id": id,
            "start": format!("{:02}:{:02}:00", h, m),
            "end": format!("{:02}:{:02}:00", end_min / 60, end_min % 60),
        }));
    }
    slots.push(json!({"id": 48, "start": "23:30:00", "end": "24:00:00"}));
    let schedules = json!([{"id": 1, "from": "2026-12-16T22:00:00Z", "series": []}]);
    let data = build_app_data(
        &schedules.to_string(),
        &q1,
        &q2,
        &q3,
        &Value::Array(slots).to_string(),
        "direct",
        utc("2026-12-17T09:00:00Z"),
        None,
    )
    .expect("data builds");
    assert_eq!(data.time_series[47].start, "23:30");
    assert_eq!(data.time_series[47].end, "24:00");
    assert!(data.warnings.is_empty(), "warnings: {:?}", data.warnings);

    // Non-last slot with end 24:00 is rejected and falls back to the canonical grid.
    let bad_series = json!([
        {"id": 1, "start": "00:00:00", "end": "24:00:00"}
    ]);
    let fallback = build_app_data(
        &schedules.to_string(),
        &q1,
        &q2,
        &q3,
        &bad_series.to_string(),
        "direct",
        utc("2026-12-17T09:00:00Z"),
        None,
    )
    .expect("fallback builds");
    assert_eq!(fallback.time_series[0].end, "00:30");
    assert_eq!(fallback.time_series[47].end, "24:00");
}

#[test]
fn live_api_time_series_end_of_day_is_normalized_to_24_00() {
    let (q1, q2, q3) = queues_json();
    let schedules = json!([{"id": 1, "from": "2026-12-16T22:00:00Z", "series": []}]);
    let data = build_app_data(
        &schedules.to_string(),
        &q1,
        &q2,
        &q3,
        &series_json(),
        "direct",
        utc("2026-12-17T09:00:00Z"),
        None,
    )
    .expect("data builds");
    assert_eq!(data.time_series[47].start, "23:30");
    assert_eq!(data.time_series[47].end, "24:00");
    let res = compare(&data, &[27, 19], Some("2026-12-17"), utc("2026-12-17T09:00:00Z"))
        .expect("comparison works");
    assert_eq!(res.slots[47].start, "23:30");
    assert_eq!(res.slots[47].end, "24:00");
    assert_eq!(res.windows.last().expect("windows exist").end, "24:00");
}

#[test]
fn summer_schedule_uses_eest_offset() {
    // 2026-06-30T21:00Z = 2026-07-01 00:00 Kyiv (summer, UTC+3).
    let schedules = json!([{
        "id": 500,
        "from": "2026-06-30T21:00:00.000000Z",
        "to": "2026-07-01T20:59:00.000000Z",
        "series": [entry(19, 2, "OFF")]
    }]);
    let data = build_with(schedules, "2026-07-01T01:00:00Z");
    assert!(data.day("2026-07-01").is_some());
    assert!(data.day("2026-06-30").is_none());
    assert_eq!(status_of(&data, "2026-07-01", "3.1", 1), Status::Off);
    assert_eq!(data.today_kyiv, "2026-07-01");
}

#[test]
fn duplicate_merge_rule_matches_website() {
    let schedules = json!([{
        "id": 1,
        "from": "2026-12-16T22:00:00Z",
        "series": [
            // PROBABLY then OFF -> OFF (last wins)
            entry(27, 1, "PROBABLY_OFF"), entry(27, 1, "OFF"),
            // OFF then PROBABLY -> PROBABLY (last wins, not max severity)
            entry(27, 2, "OFF"), entry(27, 2, "PROBABLY_OFF"),
            // SURE_OFF is sticky
            entry(27, 3, "SURE_OFF"), entry(27, 3, "PROBABLY_OFF"), entry(27, 3, "OFF"),
            // PROBABLY then SURE_OFF then OFF -> SURE_OFF
            entry(27, 4, "PROBABLY_OFF"), entry(27, 4, "SURE_OFF"), entry(27, 4, "OFF")
        ]
    }]);
    let data = build_with(schedules, "2026-12-17T09:00:00Z");
    assert_eq!(status_of(&data, "2026-12-17", "6.2", 0), Status::Off);
    assert_eq!(status_of(&data, "2026-12-17", "6.2", 1), Status::ProbablyOff);
    assert_eq!(status_of(&data, "2026-12-17", "6.2", 2), Status::SureOff);
    assert_eq!(status_of(&data, "2026-12-17", "6.2", 3), Status::SureOff);
    assert!(data.warnings.iter().any(|w| w.contains("конфликтующих")));
}

#[test]
fn republished_schedule_is_applied_after_older_revision() {
    // api order: newer first, older second. Deterministic (from, id) sorting
    // must apply the older id=10 first and the newer id=11 last, except SURE_OFF.
    let schedules = json!([
        {"id": 11, "from": "2026-12-16T22:00:00Z", "series": [
            entry(27, 1, "PROBABLY_OFF"),
            entry(27, 2, "SURE_OFF")
        ]},
        {"id": 10, "from": "2026-12-16T22:00:00Z", "series": [
            entry(27, 1, "OFF"),
            entry(27, 2, "OFF")
        ]}
    ]);
    let data = build_with(schedules, "2026-12-17T09:00:00Z");
    assert_eq!(status_of(&data, "2026-12-17", "6.2", 0), Status::ProbablyOff);
    assert_eq!(status_of(&data, "2026-12-17", "6.2", 1), Status::SureOff);
    let day = data.day("2026-12-17").unwrap();
    assert_eq!(day.schedule_ids, vec![10, 11]);
}

#[test]
fn multiple_days_and_missing_today_are_represented_honestly() {
    // Only tomorrow's schedule is published.
    let schedules = json!([{
        "id": 300,
        "from": "2026-12-17T22:00:00Z",
        "to": "2026-12-18T21:59:00Z",
        "series": [entry(26, 1, "OFF")]
    }]);
    let data = build_with(schedules, "2026-12-17T09:00:00Z");
    let today = data.day("2026-12-17").expect("synthetic today placeholder");
    assert!(!today.has_schedule);
    assert!(today.schedule_ids.is_empty());
    let tomorrow = data.day("2026-12-18").expect("tomorrow schedule");
    assert!(tomorrow.has_schedule);
    assert_eq!(status_of(&data, "2026-12-18", "6.1", 0), Status::Off);
    assert!(data.warnings.iter().any(|w| w.contains("не опубликован")));

    // A valid schedule with an empty series is a real "light day".
    let light = build_with(
        json!([{"id": 301, "from": "2026-12-16T22:00:00Z", "series": []}]),
        "2026-12-17T09:00:00Z",
    );
    let day = light.day("2026-12-17").unwrap();
    assert!(day.has_schedule);
    assert_eq!(day.statuses_for(19), vec![Status::On; SLOT_COUNT]);
}

#[test]
fn empty_active_schedule_does_not_crash_or_lose_queues() {
    let data = build_with(json!([]), "2026-12-17T09:00:00Z");
    assert_eq!(data.queues.len(), 11);
    let today = data.day("2026-12-17").unwrap();
    assert!(!today.has_schedule);
    assert!(data.warnings.iter().any(|w| w.contains("пусто")));
}

#[test]
fn unknown_type_becomes_off_with_warning_and_unknown_queue_is_surfaced() {
    let schedules = json!([{
        "id": 1,
        "from": "2026-12-16T22:00:00Z",
        "series": [
            entry(27, 1, "NEW_FORMAT"),
            entry(999, 2, "OFF"),
            entry(27, 99, "OFF")
        ]
    }]);
    let data = build_with(schedules, "2026-12-17T09:00:00Z");
    assert_eq!(status_of(&data, "2026-12-17", "6.2", 0), Status::Off);
    assert!(data.warnings.iter().any(|w| w.contains("NEW_FORMAT")));
    assert!(data.queues.iter().any(|q| q.id == 999));
    assert!(data.warnings.iter().any(|w| w.contains("999")));
    assert!(data.warnings.iter().any(|w| w.contains("слот")));
}

#[test]
fn queue_order_is_natural_not_lexicographic() {
    let data = build_with(json!([]), "2026-12-17T09:00:00Z");
    let subs: Vec<&str> = data
        .queues
        .iter()
        .filter(|q| q.queue_type == "sub")
        .map(|q| q.name.as_str())
        .collect();
    assert_eq!(subs, vec!["1.1", "3.1", "6.1", "6.2"]);
    let city: Vec<&str> = data
        .queues
        .iter()
        .filter(|q| q.queue_type == "city")
        .map(|q| q.name.as_str())
        .collect();
    assert_eq!(city, vec!["1", "2", "10", "1(Р)", "2(Р)"]);
}

#[test]
fn enabled_flag_does_not_affect_slot_status() {
    let schedules = json!([
        {"id": 1, "from": "2026-12-16T22:00:00Z", "series": [entry(19, 1, "PROBABLY_OFF")]}
    ]);
    let data = build_with(schedules, "2026-12-17T09:00:00Z");
    let q31 = data.queue_by_name("3.1").unwrap();
    assert!(q31.enabled);
    assert_eq!(status_of(&data, "2026-12-17", "3.1", 0), Status::ProbablyOff);
}

// ---------------------------------------------------------------------------
// Comparison
// ---------------------------------------------------------------------------

fn full_day(entries: &[(i64, usize, &str)]) -> Value {
    let series: Vec<Value> = entries
        .iter()
        .map(|(qid, idx, kind)| entry(*qid, *idx as i64 + 1, kind))
        .collect();
    json!([{"id": 1, "from": "2026-12-16T22:00:00Z", "series": series}])
}

fn compare_data(data: &AppData, ids: &[i64], date: &str) -> CompareResult {
    compare(data, ids, Some(date), utc("2026-12-17T09:00:00Z")).expect("comparison works")
}

#[test]
fn comparison_handles_uncertainty_weak_advantage_and_dominance() {
    // Queues: 27 = 6.2 (A), 19 = 3.1 (B), 26 = 6.1 (C).
    // Slots 0..47, each 30 min.
    // A: ON 0-11 (6h), PROBABLY 12-19 (4h), OFF 20-35 (8h), ON 36-47 (6h) -> ON 12h, P 4h, OFF 8h; best 16h
    // B: ON 0-11 (6h), OFF 12-19 (4h), PROBABLY 20-35 (8h), ON 36-47 (6h) -> ON 12h, P 8h, OFF 4h; best 20h
    // C: ON 0-23 (12h), PROBABLY 24-31 (4h), OFF 32-47 (8h) -> ON 12h, P 4h, OFF 8h; best 16h
    let mut e: Vec<(i64, usize, &str)> = Vec::new();
    for i in 0..12 { e.push((27, i, "ON")); e.push((19, i, "ON")); e.push((26, i, "ON")); }
    for i in 12..20 { e.push((27, i, "PROBABLY_OFF")); e.push((19, i, "OFF")); e.push((26, i, "ON")); }
    for i in 20..24 { e.push((27, i, "OFF")); e.push((19, i, "PROBABLY_OFF")); e.push((26, i, "ON")); }
    for i in 24..32 { e.push((27, i, "OFF")); e.push((19, i, "PROBABLY_OFF")); e.push((26, i, "PROBABLY_OFF")); }
    for i in 32..36 { e.push((27, i, "OFF")); e.push((19, i, "PROBABLY_OFF")); e.push((26, i, "OFF")); }
    for i in 36..48 { e.push((27, i, "ON")); e.push((19, i, "ON")); e.push((26, i, "OFF")); }
    let data = build_with(full_day(&e), "2026-12-17T09:00:00Z");
    let res = compare_data(&data, &[27, 19, 26], "2026-12-17");
    assert_eq!(res.stats.len(), 3);
    let s = |id: i64| res.stats.iter().find(|s| s.queue_id == id).unwrap();
    assert_eq!((s(27).on_minutes, s(27).probably_minutes, s(27).off_minutes), (720, 240, 480));
    assert_eq!((s(27).best_light_minutes, s(27).expected_light_minutes), (960, 840));
    assert_eq!((s(19).on_minutes, s(19).probably_minutes, s(19).off_minutes), (720, 480, 240));
    assert_eq!((s(19).best_light_minutes, s(19).expected_light_minutes), (1200, 960));
    assert_eq!(s(26).on_minutes, 720);

    // All three tie on guaranteed light -> all are "most light" and "least light".
    assert_eq!(res.leaders.most_light_ids.len(), 3);
    assert_eq!(res.leaders.least_light_ids.len(), 3);
    assert_eq!(res.leaders.most_uncertain_ids, vec![19]);
    assert_eq!(res.leaders.most_off_ids, vec![27, 26]);

    // All pairs tie on confirmed local differences (no ON vs confirmed OFF).
    // A vs B: A is never worse in 12..20 (PROB vs OFF = weak A, 4h);
    // B is never worse in 20..36 (A confirmed OFF, B uncertain = weak B, 8h).
    let ab = res.pairwise.iter().find(|p| p.a_id == 27 && p.b_id == 19).unwrap();
    assert_eq!(ab.common_on_minutes, 720);
    assert_eq!(ab.common_off_minutes, 0);
    assert_eq!(ab.clear_a_minutes, 0);
    assert_eq!(ab.clear_b_minutes, 0);
    assert_eq!(ab.weak_a_minutes, 240);
    assert_eq!(ab.weak_b_minutes, 480);
    assert_eq!(ab.common_probably_minutes, 0);
    assert_eq!(ab.uncertain_minutes, 720);
    assert_eq!(ab.verdict, "uncertain_only");
    // Same guaranteed light (12h), B has higher best case (20h vs 16h).
    assert_eq!(ab.delta_worst_minutes, 0);
    assert_eq!(ab.delta_best_minutes, -240);
    assert_eq!(ab.dominance, "b_weak");
    assert_eq!(ab.q_star, None);

    // A vs C: equal whole-day totals (both 12h ON, 4h PROB, 8h OFF), but clear local windows exist.
    let ac = res.pairwise.iter().find(|p| p.a_id == 27 && p.b_id == 26).unwrap();
    // 0..12 ON/ON (6h); 12..20: A PROB, C ON -> weak C (4h); 20..24: A OFF, C ON -> clear C (2h);
    // 24..32: A OFF, C PROB -> weak C (4h); 32..36: both OFF (2h); 36..48: A ON, C OFF -> clear A (6h).
    assert_eq!(ac.common_on_minutes, 360);
    assert_eq!(ac.common_off_minutes, 120);
    assert_eq!(ac.clear_a_minutes, 360);
    assert_eq!(ac.clear_b_minutes, 120);
    assert_eq!(ac.weak_b_minutes, 480);
    assert_eq!(ac.weak_a_minutes, 0);
    assert_eq!(ac.common_probably_minutes, 0);
    assert_eq!(ac.uncertain_minutes, 480);
    assert_eq!(ac.verdict, "a_better");
    assert_eq!(ac.delta_worst_minutes, 0);
    assert_eq!(ac.delta_best_minutes, 0);
    assert_eq!(ac.dominance, "equal");
    assert_eq!(ac.q_star, None);

    // Sums of every partition must cover all 48 slots (1440 minutes).
    for p in &res.pairwise {
        assert_eq!(
            p.common_on_minutes
                + p.common_off_minutes
                + p.clear_a_minutes
                + p.clear_b_minutes
                + p.uncertain_minutes,
            1440
        );
    }
    assert_eq!(res.windows.iter().map(|w| w.slot_count).sum::<usize>(), 48);
}

#[test]
fn dominance_depends_on_q_produces_threshold() {
    // A (27): ON 0..23 (12h), OFF 24..47 (12h) -> worst 12h, best 12h, no uncertainty.
    // B (19): ON 0..15 (8h), PROB 16..47 (16h), never OFF -> worst 8h, best 24h.
    // A has more guaranteed light (+4h), B has better best case (+12h).
    let mut e: Vec<(i64, usize, &str)> = Vec::new();
    for i in 0..16 { e.push((27, i, "ON")); e.push((19, i, "ON")); }
    for i in 16..24 { e.push((27, i, "ON")); e.push((19, i, "PROBABLY_OFF")); }
    for i in 24..48 { e.push((27, i, "OFF")); e.push((19, i, "PROBABLY_OFF")); }
    let data = build_with(full_day(&e), "2026-12-17T09:00:00Z");
    let res = compare_data(&data, &[27, 19], "2026-12-17");
    let p = &res.pairwise[0];
    assert_eq!(p.delta_worst_minutes, 240); // +4h
    assert_eq!(p.delta_best_minutes, -720); // -12h
    assert_eq!(p.dominance, "depends_on_q");
    // q* = |ΔW| / (|ΔW| + |ΔBest|) = 240 / 960 = 0.25.
    assert!((p.q_star.unwrap() - 0.25).abs() < 1e-9);
    // Local confirmed advantage: A ON vs B PROB (weak A, 4h); A OFF vs B PROB (weak B, 12h).
    assert_eq!(p.weak_a_minutes, 240);
    assert_eq!(p.weak_b_minutes, 720);
    assert_eq!(p.clear_a_minutes, 0);
    assert_eq!(p.clear_b_minutes, 0);
    assert_eq!(p.verdict, "uncertain_only");
}

#[test]
fn confirmed_off_subtypes_differ_but_count_as_tie() {
    let mut e: Vec<(i64, usize, &str)> = Vec::new();
    for i in 0..48 {
        if i == 0 { e.push((27, i, "SURE_OFF")); e.push((19, i, "OFF")); }
        else { e.push((27, i, "ON")); e.push((19, i, "ON")); }
    }
    let data = build_with(full_day(&e), "2026-12-17T09:00:00Z");
    let res = compare_data(&data, &[27, 19], "2026-12-17");
    let p = &res.pairwise[0];
    assert_eq!(p.common_off_minutes, 30);
    assert_eq!(p.tie_raw_diff_slots, 1);
    assert_eq!(p.dominance, "equal");
    assert_eq!(p.verdict, "equal");
    assert_eq!(res.slots[0].kind, "all_off");
}

#[test]
fn probably_subtypes_differ_but_count_as_tie_with_raw_diff() {
    let mut e: Vec<(i64, usize, &str)> = Vec::new();
    for i in 0..48 {
        if i == 0 { e.push((27, i, "POSSIBLE_OUTAGE")); e.push((19, i, "PROBABLY_OFF")); }
        else { e.push((27, i, "ON")); e.push((19, i, "ON")); }
    }
    let data = build_with(full_day(&e), "2026-12-17T09:00:00Z");
    let res = compare_data(&data, &[27, 19], "2026-12-17");
    let p = &res.pairwise[0];
    assert_eq!(p.common_probably_minutes, 30);
    assert_eq!(p.tie_raw_diff_slots, 1);
    assert_eq!(p.dominance, "equal");
    assert_eq!(res.slots[0].kind, "all_probably");
}

#[test]
fn compare_windows_split_same_macro_category_when_raw_statuses_differ() {
    let mut e: Vec<(i64, usize, &str)> = Vec::new();
    for i in 0..48 {
        match i {
            // Both macro-category "probably", but different official states.
            10 => {
                e.push((27, i, "POSSIBLE_OUTAGE"));
                e.push((19, i, "OFF"));
            }
            11 => {
                e.push((27, i, "PROBABLY_OFF"));
                e.push((19, i, "OFF"));
            }
            12 => {
                e.push((27, i, "OFF"));
                e.push((19, i, "SURE_OFF"));
            }
            13 => {
                e.push((27, i, "SURE_OFF"));
                e.push((19, i, "OFF"));
            }
            _ => {
                e.push((27, i, "ON"));
                e.push((19, i, "ON"));
            }
        }
    }
    let data = build_with(full_day(&e), "2026-12-17T09:00:00Z");
    let res = compare_data(&data, &[27, 19], "2026-12-17");
    // The slots and windows carry exact raw statuses instead of one chip for
    // the whole merged macro window.
    for index in [10usize, 11, 12, 13] {
        let window = res
            .windows
            .iter()
            .find(|w| w.start_index <= index && index <= w.end_index)
            .expect("index belongs to a window");
        assert_eq!(window.slot_count, 1, "mixed raw statuses must split window at {index}");
        assert_eq!(
            res.slots[index].statuses[0].status,
            match index {
                10 => Status::PossibleOutage,
                11 => Status::ProbablyOff,
                12 => Status::Off,
                _ => Status::SureOff,
            }
        );
    }
    assert_eq!(res.windows.iter().map(|w| w.slot_count).sum::<usize>(), 48);
}

#[test]
fn compare_refuses_unpublished_day() {
    let data = build_with(json!([]), "2026-12-17T09:00:00Z");
    let err = compare(&data, &[27, 19], Some("2026-12-17"), utc("2026-12-17T09:00:00Z"))
        .expect_err("must not compare an unpublished day");
    assert!(err.contains("не опубликован"));
}

#[test]
fn compare_requires_two_to_four_queues() {
    let data = build_with(
        json!([{"id": 1, "from": "2026-12-16T22:00:00Z", "series": []}]),
        "2026-12-17T09:00:00Z",
    );
    assert!(compare(&data, &[27], Some("2026-12-17"), utc("2026-12-17T09:00:00Z")).is_err());
    // Five distinct queues are rejected; a duplicate does not count as a fifth queue.
    assert!(compare(&data, &[27, 19, 26, 14, 1], Some("2026-12-17"), utc("2026-12-17T09:00:00Z")).is_err());
    assert!(compare(&data, &[27, 19, 26, 14, 27], Some("2026-12-17"), utc("2026-12-17T09:00:00Z")).is_ok());
}

#[test]
fn dst_days_use_the_civil_slot_grid_without_spilling_into_next_day() {
    // 2027-03-27T22:00Z = 2027-03-28 00:00 EET (DST starts at 03:00 local).
    let spring = build_with(
        json!([{
            "id": 700,
            "from": "2027-03-27T22:00:00Z",
            "series": [
                entry(27, 1, "OFF"),
                entry(27, 7, "SURE_OFF"),
                entry(27, 42, "OFF"),
                entry(27, 48, "SURE_OFF")
            ]
        }]),
        "2027-03-28T12:00:00Z",
    );
    let dates: Vec<&str> = spring.days.iter().map(|d| d.date.as_str()).collect();
    assert_eq!(dates, vec!["2027-03-28"]);
    assert_eq!(status_of(&spring, "2027-03-28", "6.2", 0), Status::Off);
    assert_eq!(status_of(&spring, "2027-03-28", "6.2", 6), Status::SureOff);
    assert_eq!(status_of(&spring, "2027-03-28", "6.2", 41), Status::Off);
    assert_eq!(status_of(&spring, "2027-03-28", "6.2", 47), Status::SureOff);

    // 2027-10-30T21:00Z = 2027-10-31 00:00 EEST (DST ends at 04:00 local).
    let autumn = build_with(
        json!([{
            "id": 701,
            "from": "2027-10-30T21:00:00Z",
            "series": [
                entry(27, 46, "OFF"),
                entry(27, 47, "PROBABLY_OFF"),
                entry(27, 48, "SURE_OFF")
            ]
        }]),
        "2027-10-31T12:00:00Z",
    );
    let dates: Vec<&str> = autumn.days.iter().map(|d| d.date.as_str()).collect();
    assert_eq!(dates, vec!["2027-10-31"]);
    assert_eq!(status_of(&autumn, "2027-10-31", "6.2", 45), Status::Off);
    assert_eq!(status_of(&autumn, "2027-10-31", "6.2", 46), Status::ProbablyOff);
    assert_eq!(status_of(&autumn, "2027-10-31", "6.2", 47), Status::SureOff);
}

#[test]
fn malformed_utf8_time_and_series_null_never_panic() {
    let (q1, q2, q3) = queues_json();
    // Slot 1 has a broken UTF-8 continuation inside the time string; series is null.
    let ts = json!([
        {"id": 1, "start": "12:3ї", "end": "00:30:00"},
        {"id": 2, "start": "00:30:00", "end": "01:00:00"}
    ])
    .to_string();
    let schedules = json!([{"id": 1, "from": "2026-12-16T22:00:00Z", "series": null}]).to_string();
    let data = build_app_data(&schedules, &q1, &q2, &q3, &ts, "relay", utc("2026-12-17T09:00:00Z"), None)
        .expect("malformed time falls back instead of panicking");
    assert_eq!(data.time_series[0].start, "00:00");
    assert!(data.day("2026-12-17").unwrap().has_schedule);
    assert!(!data.warnings.is_empty());

    // Null entry type becomes OFF with a warning, while the schedule still loads.
    let schedules = json!([{
        "id": 2,
        "from": "2026-12-16T22:00:00Z",
        "series": [{
            "id": 1, "outage_schedule_id": 2, "time_series_id": 1,
            "outage_queue_id": 27, "type": null
        }]
    }]);
    let data = build_with(schedules, "2026-12-17T09:00:00Z");
    assert_eq!(status_of(&data, "2026-12-17", "6.2", 0), Status::Off);
}

#[test]
fn time_series_rows_are_placed_by_start_and_mapping_uses_start() {
    let (q1, q2, q3) = queues_json();
    // Non-identity ids: id 101 is the 00:30–01:00 slot.
    let ts = json!([
        {"id": 101, "start": "00:30:00", "end": "01:00:00"},
        {"id": 100, "start": "00:00:00", "end": "00:30:00"}
    ])
    .to_string();
    let schedules = json!([{
        "id": 1,
        "from": "2026-12-16T22:00:00Z",
        "series": [{
            "id": 1, "outage_schedule_id": 1, "time_series_id": 101,
            "outage_queue_id": 27, "type": "OFF"
        }]
    }])
    .to_string();
    let data = build_app_data(&schedules, &q1, &q2, &q3, &ts, "relay", utc("2026-12-17T09:00:00Z"), None)
        .expect("shifted ids still map by start time");
    assert_eq!(data.time_series[0].start, "00:00");
    assert_eq!(data.time_series[1].start, "00:30");
    assert_eq!(status_of(&data, "2026-12-17", "6.2", 0), Status::On);
    assert_eq!(status_of(&data, "2026-12-17", "6.2", 1), Status::Off);
}

#[test]
fn empty_sub_queue_catalog_and_all_invalid_entries_are_rejected() {
    let (q1, q2, _q3_unused) = queues_json();
    let now = utc("2026-12-17T09:00:00Z");
    let ts = series_json();
    let err = build_app_data(
        &json!([{"id": 1, "from": "2026-12-16T22:00:00Z", "series": []}]).to_string(),
        &q1, &q2, "[]", &ts, "relay", now, None,
    )
    .expect_err("empty GPV catalog must not degrade into ID-only queues");
    assert!(err.0.contains("ГПВ"));

    let (q1, q2, q3_live) = queues_json();
    let q3_with_deleted = json!([
        {"id": 27, "name": "6.2", "type_id": 3, "enabled": 0, "deleted": 1},
        {"id": 19, "name": "3.1", "type_id": 3, "enabled": 1, "deleted": 0}
    ])
    .to_string();
    let _ = q3_live;
    // Only 3.1 remains -> 6.2 becomes an unknown id from the series and is synthesized with a warning.
    let deleted = build_app_data(
        &json!([{"id": 1, "from": "2026-12-16T22:00:00Z", "series": []}]).to_string(),
        &q1, &q2, &q3_with_deleted, &ts, "relay", now, None,
    )
    .expect("deleted queues are filtered, remaining catalog is valid");
    let q31 = deleted.queues.iter().find(|q| q.name == "3.1").unwrap();
    assert_eq!(q31.id, 19);
    assert!(!deleted.queues.iter().any(|q| q.id == 27));

    // A schedule whose entries are all out-of-grid must not create a published all-ON day.
    let (q1, q2, q3) = queues_json();
    let all_bad = build_app_data(
        &json!([{"id": 5, "from": "2026-12-16T22:00:00Z", "series": [
            {"time_series_id": 0, "outage_queue_id": 27, "type": "OFF"},
            {"time_series_id": 49, "outage_queue_id": 27, "type": "OFF"}
        ]}]).to_string(),
        &q1, &q2, &q3, &ts, "relay", now, None,
    )
    .unwrap();
    let today = all_bad.day("2026-12-17").unwrap();
    assert!(!today.has_schedule);
    assert!(all_bad.warnings.iter().any(|w| w.contains("Пропущено расписаний")));
    assert!(compare(&all_bad, &[27, 19], Some("2026-12-17"), now).is_err());
}

#[test]
fn bom_prefixed_payloads_parse_in_core() {
    let (q1, q2, q3) = queues_json();
    let data = build_app_data(
        "\u{feff}[]", &q1, &q2, &q3, &series_json(), "relay", utc("2026-12-17T09:00:00Z"), None,
    )
    .expect("BOM is tolerated by core parsers as well");
    assert!(!data.day("2026-12-17").unwrap().has_schedule);
}

#[test]
fn explicit_missing_compare_date_is_rejected_but_empty_date_picks_published_day() {
    let data = build_with(
        json!([{"id": 1, "from": "2026-12-16T22:00:00Z", "series": [entry(27, 1, "OFF")]}]),
        "2026-12-17T09:00:00Z",
    );
    let now = utc("2026-12-17T09:00:00Z");
    assert!(compare(&data, &[27, 19], Some("2027-01-05"), now).is_err());
    let res = compare(&data, &[27, 19], None, now).expect("empty date picks a published day");
    assert_eq!(res.date, "2026-12-17");
    let res = compare(&data, &[27, 19], Some(""), now).expect("blank date picks a published day");
    assert_eq!(res.date, "2026-12-17");
}

#[test]
fn reference_fetched_at_survives_partial_refresh_metadata() {
    let (q1, q2, q3) = queues_json();
    let data = build_app_data(
        &json!([{"id": 1, "from": "2026-12-16T22:00:00Z", "series": []}]).to_string(),
        &q1,
        &q2,
        &q3,
        &series_json(),
        "relay",
        utc("2026-12-17T09:00:00Z"),
        Some("2026-12-17T03:00:00.000Z"),
    )
    .unwrap();
    assert_eq!(data.reference_fetched_at, "2026-12-17T03:00:00.000Z");
    assert_eq!(data.fetched_at, "2026-12-17T09:00:00.000Z");
}

#[test]
fn app_version_matches_package_version() {
    assert_eq!(energy_core::APP_VERSION, "1.3.0");
}

#[test]
fn possible_outage_status_maps_to_distinct_possible_outage_without_warning() {
    let schedules = json!([{
        "id": 229,
        "from": "2026-12-19T22:00:00.000000Z",
        "series": [
            entry(27, 1, "POSSIBLE_OUTAGE"),
            entry(27, 2, "PROBABLY_OFF"),
            entry(27, 3, "OFF"),
            entry(27, 4, "SURE_OFF"),
            entry(27, 5, "ENABLE")
        ]
    }]);
    let data = build_with(schedules, "2026-12-20T09:00:00Z");
    assert_eq!(status_of(&data, "2026-12-20", "6.2", 0), Status::PossibleOutage);
    assert_eq!(status_of(&data, "2026-12-20", "6.2", 1), Status::ProbablyOff);
    assert_eq!(status_of(&data, "2026-12-20", "6.2", 2), Status::Off);
    assert_eq!(status_of(&data, "2026-12-20", "6.2", 3), Status::SureOff);
    assert_eq!(status_of(&data, "2026-12-20", "6.2", 4), Status::On);
    assert_eq!(Status::PossibleOutage.category(), StatusCategory::Probably);
    assert_eq!(Status::ProbablyOff.category(), StatusCategory::Probably);
    assert_eq!(Status::Off.category(), StatusCategory::Off);
    assert_eq!(Status::SureOff.category(), StatusCategory::Off);
    assert_eq!(Status::On.category(), StatusCategory::On);
    assert!(
        data.warnings.iter().all(|w| !w.contains("POSSIBLE_OUTAGE")),
        "POSSIBLE_OUTAGE must not be reported as unknown: {:?}",
        data.warnings
    );
    // Canonical JSON uses the exact five-state codes.
    let json = serde_json::to_value(&data).unwrap();
    let statuses: Vec<&str> = json["days"][0]["queues"]
        .as_array()
        .unwrap()
        .iter()
        .find(|q| q["queue_name"] == "6.2")
        .unwrap()["statuses"]
        .as_array()
        .unwrap()
        .iter()
        .take(5)
        .map(|v| v.as_str().unwrap())
        .collect();
    assert_eq!(
        statuses,
        vec!["POSSIBLE_OUTAGE", "PROBABLY_OFF", "OFF", "SURE_OFF", "ON"]
    );
}

#[test]
fn merge_preserves_five_statuses_with_sure_off_sticky() {
    let schedules = json!([{
        "id": 1,
        "from": "2026-12-19T22:00:00.000000Z",
        "series": [
            entry(27, 1, "POSSIBLE_OUTAGE"),
            entry(27, 1, "PROBABLY_OFF"),
            entry(27, 2, "SURE_OFF"),
            entry(27, 2, "OFF"),
            entry(27, 3, "OFF"),
            entry(27, 3, "SURE_OFF"),
            // Official app.js initTable: an incoming POSSIBLE_OUTAGE never
            // overwrites an existing status, while any other incoming status
            // does (unless the existing status is sticky SURE_OFF).
            entry(27, 4, "PROBABLY_OFF"),
            entry(27, 4, "POSSIBLE_OUTAGE"),
            entry(27, 5, "OFF"),
            entry(27, 5, "POSSIBLE_OUTAGE"),
            entry(27, 6, "SURE_OFF"),
            entry(27, 6, "POSSIBLE_OUTAGE"),
            entry(27, 7, "POSSIBLE_OUTAGE"),
            entry(27, 7, "OFF"),
            entry(27, 8, "POSSIBLE_OUTAGE"),
            entry(27, 8, "POSSIBLE_OUTAGE")
        ]
    }]);
    let data = build_with(schedules, "2026-12-20T09:00:00Z");
    // POSSIBLE_OUTAGE followed by another state: that later state wins.
    assert_eq!(status_of(&data, "2026-12-20", "6.2", 0), Status::ProbablyOff);
    // SURE_OFF is never overwritten by a later entry.
    assert_eq!(status_of(&data, "2026-12-20", "6.2", 1), Status::SureOff);
    assert_eq!(status_of(&data, "2026-12-20", "6.2", 2), Status::SureOff);
    // A later POSSIBLE_OUTAGE is ignored when a status already exists.
    assert_eq!(status_of(&data, "2026-12-20", "6.2", 3), Status::ProbablyOff);
    assert_eq!(status_of(&data, "2026-12-20", "6.2", 4), Status::Off);
    assert_eq!(status_of(&data, "2026-12-20", "6.2", 5), Status::SureOff);
    // POSSIBLE_OUTAGE followed by a different status still lets it overwrite.
    assert_eq!(status_of(&data, "2026-12-20", "6.2", 6), Status::Off);
    assert_eq!(status_of(&data, "2026-12-20", "6.2", 7), Status::PossibleOutage);
}

#[test]
fn all_invalid_time_series_falls_back_to_standard_grid_with_mapping() {
    let (q1, q2, q3) = queues_json();
    let ts = json!([
        {"id": 1, "start": "bad", "end": "bad"},
        {"id": 2, "start": "01:15:00", "end": "01:45:00"}
    ])
    .to_string();
    let schedules = json!([{
        "id": 1,
        "from": "2026-12-16T22:00:00Z",
        "series": [entry(27, 1, "OFF")]
    }])
    .to_string();
    let data = build_app_data(
        &schedules,
        &q1,
        &q2,
        &q3,
        &ts,
        "relay",
        utc("2026-12-17T09:00:00Z"),
        None,
    )
    .unwrap();
    let day = data.day("2026-12-17").expect("standard fallback day exists");
    assert!(day.has_schedule);
    assert_eq!(status_of(&data, "2026-12-17", "6.2", 0), Status::Off);
    assert_eq!(data.time_series.len(), SLOT_COUNT);
    assert_eq!(data.time_series[0].id, 1);
}

#[test]
fn duplicate_time_series_ids_are_rejected_with_warning_and_first_wins() {
    let (q1, q2, q3) = queues_json();
    let ts = json!([
        {"id": 100, "start": "00:00:00", "end": "00:30:00"},
        {"id": 100, "start": "00:30:00", "end": "01:00:00"},
        {"id": 1, "start": "01:00:00", "end": "01:30:00"}
    ])
    .to_string();
    let schedules = json!([{
        "id": 1,
        "from": "2026-12-16T22:00:00Z",
        "series": [entry(27, 100, "OFF")]
    }])
    .to_string();
    let data = build_app_data(
        &schedules,
        &q1,
        &q2,
        &q3,
        &ts,
        "relay",
        utc("2026-12-17T09:00:00Z"),
        None,
    )
    .unwrap();
    assert_eq!(status_of(&data, "2026-12-17", "6.2", 0), Status::Off);
    assert_eq!(status_of(&data, "2026-12-17", "6.2", 1), Status::On);
    let unique: std::collections::HashSet<i64> = data.time_series.iter().map(|s| s.id).collect();
    assert_eq!(unique.len(), SLOT_COUNT);
    assert!(data
        .warnings
        .iter()
        .any(|w| w.contains("некорректных или повторяющихся записей: 1")));
}

#[test]
fn time_series_rejects_bad_seconds_and_off_grid_minutes_and_skips_nonstandard_fallback_ids() {
    let (q1, q2, q3) = queues_json();
    let now = utc("2026-12-17T09:00:00Z");

    // sec == 60 and mm == 15 are invalid; standard row id=1 still identifies standard grid.
    let ts_bad = json!([
        {"id": 1, "start": "00:00:00", "end": "00:30:00"},
        {"id": 2, "start": "00:30:60", "end": "01:00:00"},
        {"id": 3, "start": "01:15:00", "end": "01:45:00"}
    ])
    .to_string();
    let data = build_app_data("[]", &q1, &q2, &q3, &ts_bad, "relay", now, None).unwrap();
    assert!(data
        .warnings
        .iter()
        .any(|w| w.contains("некорректных или повторяющихся записей: 2")));

    // Non-standard ids (100, 101): fallback id=3 must NOT be inserted into index_map.
    let ts_shifted = json!([
        {"id": 100, "start": "00:00:00", "end": "00:30:00"},
        {"id": 101, "start": "00:30:00", "end": "01:00:00"}
    ])
    .to_string();
    let schedules = json!([{
        "id": 1,
        "from": "2026-12-16T22:00:00Z",
        "series": [
            {"id": 1, "outage_schedule_id": 1, "time_series_id": 3, "outage_queue_id": 27, "type": "OFF"}
        ]
    }])
    .to_string();
    let shifted = build_app_data(&schedules, &q1, &q2, &q3, &ts_shifted, "relay", now, None).unwrap();
    assert!(!shifted.day("2026-12-17").unwrap().has_schedule);
    assert!(shifted.warnings.iter().any(|w| w.contains("Пропущено расписаний")));
}

#[test]
fn revision_at_ignores_invalid_slot_entries_and_skipped_schedules() {
    let (q1, q2, q3) = queues_json();
    let now = utc("2026-12-17T09:00:00Z");
    let ts = series_json();
    let schedules = json!([
        {
            "id": 1,
            "from": "2026-12-16T22:00:00Z",
            "series": [
                {
                    "id": 1, "outage_schedule_id": 1, "time_series_id": 1,
                    "outage_queue_id": 27, "type": "OFF",
                    "updated_at": "2026-12-17T01:00:00.000Z"
                },
                {
                    "id": 2, "outage_schedule_id": 1, "time_series_id": 999,
                    "outage_queue_id": 27, "type": "OFF",
                    "updated_at": "2026-12-17T08:00:00.000Z"
                }
            ]
        },
        {
            "id": 2,
            "from": "2026-12-17T22:00:00Z",
            "series": [
                {
                    "id": 3, "outage_schedule_id": 2, "time_series_id": 0,
                    "outage_queue_id": 27, "type": "OFF",
                    "updated_at": "2026-12-17T09:00:00.000Z"
                }
            ]
        }
    ])
    .to_string();
    let data = build_app_data(&schedules, &q1, &q2, &q3, &ts, "relay", now, None).unwrap();
    assert_eq!(data.revision_at.as_deref(), Some("2026-12-17T01:00:00.000Z"));
}

#[test]
fn unknown_status_label_in_warning_is_capped_at_32_chars() {
    let long_kind = "STATUS_".to_string() + &"X".repeat(120);
    let schedules = json!([{
        "id": 1,
        "from": "2026-12-16T22:00:00Z",
        "series": [entry(27, 1, &long_kind)]
    }]);
    let data = build_with(schedules, "2026-12-17T09:00:00Z");
    let warning = data
        .warnings
        .iter()
        .find(|w| w.contains("Неизвестный тип статуса"))
        .expect("unknown status warning present");
    assert!(!warning.contains(&long_kind));
    let start = warning.find('«').unwrap() + '«'.len_utf8();
    let end = warning.find('»').unwrap();
    let label = &warning[start..end];
    assert!(label.chars().count() <= 32, "label len={}", label.chars().count());
    assert!(label.ends_with('…'));
}
