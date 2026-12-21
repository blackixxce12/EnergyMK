//! Local cache and small JSON helpers.

use std::collections::HashSet;
use std::fs;
use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};

use serde::Serialize;

use crate::model::{AppData, Envelope, SCHEMA_VERSION, SLOT_COUNT};

/// Max characters kept from `serde_json::Error` messages exposed to callers.
pub(crate) const MAX_JSON_ERROR_CHARS: usize = 240;

/// Distinguishes temp files written by concurrent refreshes in the same process.
static TMP_SEQ: AtomicU64 = AtomicU64::new(0);

/// Truncates `s` to at most `max_chars` Unicode scalar values, appending `…` if trimmed.
pub(crate) fn truncate_chars(s: &str, max_chars: usize) -> String {
    if max_chars == 0 {
        return String::new();
    }
    if s.char_indices().nth(max_chars).is_none() {
        return s.to_string();
    }
    let keep = max_chars.saturating_sub(1);
    let end = s
        .char_indices()
        .nth(keep)
        .map(|(idx, _)| idx)
        .unwrap_or(s.len());
    let mut out = String::with_capacity(end + '…'.len_utf8());
    out.push_str(&s[..end]);
    out.push('…');
    out
}

/// Writes `contents` to a unique sibling temp file, fsyncs it, and atomically
/// renames it onto `path`. Cleans up the temp file on any error.
pub(crate) fn write_atomic(path: &Path, contents: &[u8]) -> Result<(), String> {
    let mut tmp_name = path.as_os_str().to_os_string();
    let seq = TMP_SEQ.fetch_add(1, Ordering::Relaxed);
    tmp_name.push(format!(".tmp.{}.{}", std::process::id(), seq));
    let tmp = PathBuf::from(tmp_name);

    let write_res = (|| -> std::io::Result<()> {
        let mut file = fs::File::create(&tmp)?;
        file.write_all(contents)?;
        file.sync_all()?;
        Ok(())
    })();
    if let Err(e) = write_res {
        let _ = fs::remove_file(&tmp);
        return Err(format!("запись: {}", e));
    }
    if let Err(e) = fs::rename(&tmp, path) {
        let _ = fs::remove_file(&tmp);
        return Err(format!("переименование: {}", e));
    }
    Ok(())
}

pub fn cache_path(cache_dir: &str) -> PathBuf {
    Path::new(cache_dir).join("energy_cache.json")
}

pub fn load_cache(cache_dir: &str) -> Result<AppData, String> {
    let path = cache_path(cache_dir);
    let raw = fs::read_to_string(&path)
        .map_err(|e| format!("Сохранённые данные не найдены ({}).", e))?;
    let data: AppData = serde_json::from_str(&raw).map_err(|e| {
        format!(
            "Не удалось прочитать сохранённые данные: {}.",
            truncate_chars(&e.to_string(), MAX_JSON_ERROR_CHARS)
        )
    })?;
    if data.schema_version != SCHEMA_VERSION {
        return Err("Сохранённые данные созданы несовместимой версией приложения.".to_string());
    }
    let mut slot_ids = HashSet::with_capacity(data.time_series.len());
    let unique_slot_ids = data.time_series.iter().all(|slot| slot_ids.insert(slot.id));
    if data.queues.is_empty()
        || data.days.is_empty()
        || data.time_series.len() != SLOT_COUNT
        || !unique_slot_ids
        || data
            .days
            .iter()
            .any(|day| day.queues.iter().any(|q| q.statuses.len() != SLOT_COUNT))
    {
        return Err("Сохранённые данные повреждены или неполны.".to_string());
    }
    let mut data = data;
    if let Some(last) = data.time_series.last_mut() {
        if last.end == "00:00" || last.end == "24:00" {
            last.end = "24:00".to_string();
        }
    }
    Ok(data)
}

pub fn load_cache_opt(cache_dir: &str) -> Option<AppData> {
    load_cache(cache_dir).ok()
}

pub fn save_cache(cache_dir: &str, data: &AppData) -> Result<(), String> {
    fs::create_dir_all(cache_dir).map_err(|e| format!("Не удалось создать каталог кэша: {}.", e))?;
    let path = cache_path(cache_dir);
    let json = serde_json::to_string(data).map_err(|e| {
        format!(
            "Не удалось сериализовать данные для кэша: {}.",
            truncate_chars(&e.to_string(), MAX_JSON_ERROR_CHARS)
        )
    })?;
    write_atomic(&path, json.as_bytes()).map_err(|e| format!("Не удалось сохранить кэш: {}.", e))
}

pub fn to_json<T: Serialize>(value: &T) -> String {
    serde_json::to_string(value).unwrap_or_else(|e| {
        format!(
            "{{\"ok\":false,\"error\":\"Ошибка сериализации ответа: {}\",\"error_code\":\"internal\"}}",
            escape_json(&truncate_chars(&e.to_string(), MAX_JSON_ERROR_CHARS))
        )
    })
}

pub fn escape_json(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    for c in s.chars() {
        match c {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\t' => out.push_str("\\t"),
            c if (c as u32) < 0x20 => out.push_str(&format!("\\u{:04x}", c as u32)),
            c => out.push(c),
        }
    }
    out
}

pub fn error_envelope_json(code: &str, message: &str) -> String {
    format!(
        "{{\"ok\":false,\"data\":null,\"transport\":\"none\",\"from_cache\":false,\"error\":\"{}\",\"error_code\":\"{}\"}}",
        escape_json(message),
        escape_json(code)
    )
}

pub fn internal_error(msg: &str) -> String {
    error_envelope_json("internal", &format!("Внутренняя ошибка приложения: {}", msg))
}

pub fn envelope_with_cache(
    code: &str,
    message: impl Into<String>,
    cache_dir: &str,
) -> String {
    let cached = load_cache_opt(cache_dir);
    to_json(&Envelope::err(code, message, cached, true))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::model::{DayData, DayQueue, QueueInfo, Status, TimeSlot};
    use std::time::{SystemTime, UNIX_EPOCH};

    fn unique_temp_dir(label: &str) -> PathBuf {
        let nanos = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap()
            .as_nanos();
        let dir = std::env::temp_dir().join(format!(
            "energymk_cache_test_{}_{}_{}",
            label,
            std::process::id(),
            nanos
        ));
        fs::create_dir_all(&dir).unwrap();
        dir
    }

    fn valid_app_data() -> AppData {
        AppData {
            schema_version: SCHEMA_VERSION,
            source: "https://off.energy.mk.ua/".to_string(),
            fetched_at: "2026-12-17T09:00:00.000Z".to_string(),
            transport: "relay".to_string(),
            reference_fetched_at: "2026-12-17T09:00:00.000Z".to_string(),
            revision_at: None,
            today_kyiv: "2026-12-17".to_string(),
            timezone: "Europe/Kyiv".to_string(),
            queues: vec![QueueInfo {
                id: 14,
                name: "1.1".to_string(),
                type_id: 3,
                queue_type: "sub".to_string(),
                enabled: true,
            }],
            time_series: (0..SLOT_COUNT)
                .map(|i| TimeSlot {
                    id: i as i64 + 1,
                    start: "00:00".to_string(),
                    end: "00:30".to_string(),
                })
                .collect(),
            days: vec![DayData {
                date: "2026-12-17".to_string(),
                date_label: "17.12.2026".to_string(),
                schedule_ids: vec![1],
                has_schedule: true,
                queues: vec![DayQueue {
                    queue_id: 14,
                    queue_name: "1.1".to_string(),
                    statuses: vec![Status::On; SLOT_COUNT],
                }],
            }],
            warnings: Vec::new(),
        }
    }

    #[test]
    fn write_atomic_succeeds_overwrites_and_cleans_tmp_on_rename_error() {
        let dir = unique_temp_dir("atomic");
        let file_path = dir.join("item.json");

        write_atomic(&file_path, b"first").unwrap();
        assert_eq!(fs::read_to_string(&file_path).unwrap(), "first");

        write_atomic(&file_path, b"second").unwrap();
        assert_eq!(fs::read_to_string(&file_path).unwrap(), "second");

        // Target is an existing directory so rename fails; temp file must be removed.
        let target_dir = dir.join("as_dir");
        fs::create_dir_all(&target_dir).unwrap();
        assert!(write_atomic(&target_dir, b"payload").is_err());

        let leftovers: Vec<_> = fs::read_dir(&dir)
            .unwrap()
            .filter_map(|e| e.ok())
            .filter(|e| e.file_name().to_string_lossy().contains(".tmp."))
            .collect();
        assert!(leftovers.is_empty(), "leftover tmp files: {:?}", leftovers);

        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn load_cache_validates_slot_counts_and_truncates_json_errors() {
        let dir = unique_temp_dir("load");
        let dir_str = dir.to_str().unwrap();

        let good = valid_app_data();
        save_cache(dir_str, &good).unwrap();
        assert!(load_cache(dir_str).is_ok());

        let mut bad_ts = valid_app_data();
        bad_ts.time_series.pop();
        save_cache(dir_str, &bad_ts).unwrap();
        assert!(load_cache(dir_str).is_err());

        let mut bad_statuses = valid_app_data();
        bad_statuses.days[0].queues[0].statuses.pop();
        save_cache(dir_str, &bad_statuses).unwrap();
        assert!(load_cache(dir_str).is_err());

        let mut duplicate_ids = valid_app_data();
        duplicate_ids.time_series[1].id = duplicate_ids.time_series[0].id;
        save_cache(dir_str, &duplicate_ids).unwrap();
        assert!(load_cache(dir_str).is_err());

        let huge = format!("\"{}\"", "x".repeat(500));
        fs::write(cache_path(dir_str), huge).unwrap();
        let err = load_cache(dir_str).unwrap_err();
        assert!(
            err.chars().count()
                <= "Не удалось прочитать сохранённые данные: .".chars().count()
                    + MAX_JSON_ERROR_CHARS,
            "error too long: {} chars",
            err.chars().count()
        );

        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn truncate_chars_is_utf8_safe() {
        assert_eq!(truncate_chars("abc", 3), "abc");
        assert_eq!(truncate_chars("абвгд", 4), "абв…");
        assert_eq!(truncate_chars("абвгд", 0), "");
    }
}
