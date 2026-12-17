//! Local cache and small JSON helpers.

use std::fs;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};

use serde::Serialize;

use crate::model::{AppData, Envelope, SCHEMA_VERSION};

/// Distinguishes temp files written by concurrent refreshes in the same process.
static TMP_SEQ: AtomicU64 = AtomicU64::new(0);

pub fn cache_path(cache_dir: &str) -> PathBuf {
    Path::new(cache_dir).join("energy_cache.json")
}

pub fn load_cache(cache_dir: &str) -> Result<AppData, String> {
    let path = cache_path(cache_dir);
    let raw = fs::read_to_string(&path)
        .map_err(|e| format!("Сохранённые данные не найдены ({}).", e))?;
    let data: AppData = serde_json::from_str(&raw)
        .map_err(|e| format!("Не удалось прочитать сохранённые данные: {}.", e))?;
    if data.schema_version != SCHEMA_VERSION {
        return Err("Сохранённые данные созданы несовместимой версией приложения.".to_string());
    }
    if data.queues.is_empty() || data.days.is_empty() {
        return Err("Сохранённые данные повреждены или неполны.".to_string());
    }
    Ok(data)
}

pub fn load_cache_opt(cache_dir: &str) -> Option<AppData> {
    load_cache(cache_dir).ok()
}

pub fn save_cache(cache_dir: &str, data: &AppData) -> Result<(), String> {
    fs::create_dir_all(cache_dir).map_err(|e| format!("Не удалось создать каталог кэша: {}.", e))?;
    let path = cache_path(cache_dir);
    // Unique temp file per write (pid + sequence) in the same directory + single
    // atomic rename. Concurrent foreground/worker refreshes in one process never
    // share a temp path, so a rename can never expose a partially written file.
    let seq = TMP_SEQ.fetch_add(1, Ordering::Relaxed);
    let tmp = Path::new(cache_dir).join(format!(
        "energy_cache.json.tmp.{}.{}",
        std::process::id(),
        seq
    ));
    let json = serde_json::to_string(data)
        .map_err(|e| format!("Не удалось сериализовать данные для кэша: {}.", e))?;
    fs::write(&tmp, json).map_err(|e| format!("Не удалось записать кэш: {}.", e))?;
    if let Err(e) = fs::rename(&tmp, &path) {
        let _ = fs::remove_file(&tmp);
        return Err(format!("Не удалось сохранить кэш: {}.", e));
    }
    Ok(())
}

pub fn to_json<T: Serialize>(value: &T) -> String {
    serde_json::to_string(value).unwrap_or_else(|e| {
        format!(
            "{{\"ok\":false,\"error\":\"Ошибка сериализации ответа: {}\",\"error_code\":\"internal\"}}",
            escape_json(&e.to_string())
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
