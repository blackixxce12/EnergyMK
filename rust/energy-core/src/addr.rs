//! Address directory: Дільниця → Населений пункт → Вулиця → Будинок → черга.
//!
//! Directory responses change rarely, so successful responses are cached on
//! disk for a week. When the network is unavailable, a stale copy is served
//! with a warning instead of failing.

use std::collections::HashSet;
use std::fs;
use std::path::{Path, PathBuf};
use std::time::{SystemTime, UNIX_EPOCH};

use serde::de::DeserializeOwned;
use serde::{Deserialize, Serialize};

use crate::cache::{escape_json, truncate_chars, write_atomic, MAX_JSON_ERROR_CHARS};
use crate::model::{
    QueueInfo, RawDom, RawFilii, RawNs, RawOutageQueueLink, RawStreet,
};
use crate::net::{fetch_api_array, NetError};

/// Directory lists (filii → streets → houses) change rarely.
const OPTIONS_TTL_SECS: i64 = 7 * 24 * 60 * 60;
/// A house can be re-assigned to another queue after network repairs, so its
/// resolved queue(s) are refreshed more often.
const RESOLVE_TTL_SECS: i64 = 45 * 60;

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct AddrItem {
    pub id: i64,
    pub name: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ResolvedQueue {
    pub queue_id: i64,
    pub queue_name: String,
    pub type_id: i64,
    pub queue_type: String,
    pub enabled: bool,
    pub outage_type: Option<String>,
}

#[derive(Debug, Serialize)]
struct AddrOptionsEnvelope {
    ok: bool,
    level: String,
    parent_id: i64,
    items: Vec<AddrItem>,
    transport: String,
    from_cache: bool,
    warning: Option<String>,
    error: Option<String>,
    error_code: Option<String>,
}

#[derive(Debug, Serialize)]
struct AddrResolveEnvelope {
    ok: bool,
    items: Vec<ResolvedQueue>,
    transport: String,
    from_cache: bool,
    warning: Option<String>,
    error: Option<String>,
    error_code: Option<String>,
}

#[derive(Debug, Serialize, Deserialize)]
struct Cached<T> {
    saved_at_unix: i64,
    payload: T,
}

fn now_unix() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs() as i64)
        .unwrap_or(0)
}

fn addr_cache_dir(cache_dir: &str) -> PathBuf {
    Path::new(cache_dir).join("addr_cache")
}

fn read_cache<T: DeserializeOwned>(path: &Path) -> Option<Cached<T>> {
    let raw = fs::read_to_string(path).ok()?;
    serde_json::from_str::<Cached<T>>(&raw).ok()
}

fn write_cache<T: Serialize>(path: &Path, payload: &T) -> Result<(), String> {
    if let Some(parent) = path.parent() {
        fs::create_dir_all(parent).map_err(|e| format!("каталог кэша недоступен: {}", e))?;
    }
    let entry = Cached {
        saved_at_unix: now_unix(),
        payload,
    };
    let json = serde_json::to_string(&entry).map_err(|e| {
        format!(
            "сериализация: {}",
            truncate_chars(&e.to_string(), MAX_JSON_ERROR_CHARS)
        )
    })?;
    write_atomic(path, json.as_bytes())
}

/// Fresh when `saved_at_unix` lies within `[now - ttl, now]` (small future
/// timestamps caused by a clock moved backwards are treated as expired).
fn cache_is_fresh(saved_at_unix: i64, now: i64, ttl_secs: i64) -> bool {
    now.checked_sub(saved_at_unix)
        .is_some_and(|age| (0..ttl_secs).contains(&age))
}

fn options_error(
    level: &str,
    parent_id: i64,
    code: &str,
    message: &str,
) -> String {
    serde_json::to_string(&AddrOptionsEnvelope {
        ok: false,
        level: level.to_string(),
        parent_id,
        items: Vec::new(),
        transport: "none".to_string(),
        from_cache: false,
        warning: None,
        error: Some(message.to_string()),
        error_code: Some(code.to_string()),
    })
    .unwrap_or_else(|_| {
        format!(
            "{{\"ok\":false,\"level\":\"{}\",\"parent_id\":{},\"items\":[],\"transport\":\"none\",\"from_cache\":false,\"error\":\"{}\",\"error_code\":\"{}\"}}",
            escape_json(level),
            parent_id,
            escape_json(message),
            escape_json(code)
        )
    })
}

fn resolve_error(code: &str, message: &str) -> String {
    serde_json::to_string(&AddrResolveEnvelope {
        ok: false,
        items: Vec::new(),
        transport: "none".to_string(),
        from_cache: false,
        warning: None,
        error: Some(message.to_string()),
        error_code: Some(code.to_string()),
    })
    .unwrap_or_else(|_| {
        format!(
            "{{\"ok\":false,\"items\":[],\"transport\":\"none\",\"from_cache\":false,\"error\":\"{}\",\"error_code\":\"{}\"}}",
            escape_json(message),
            escape_json(code)
        )
    })
}

fn parse_options(level: &str, raw_json: &str) -> Result<Vec<AddrItem>, String> {
    fn map<T, F>(raw_json: &str, f: F) -> Result<Vec<AddrItem>, String>
    where
        T: DeserializeOwned,
        F: Fn(T) -> AddrItem,
    {
        let raw: Vec<T> = serde_json::from_str(raw_json).map_err(|e| {
            format!(
                "неожиданный формат справочника: {}",
                truncate_chars(&e.to_string(), MAX_JSON_ERROR_CHARS)
            )
        })?;
        let mut seen = HashSet::new();
        let mut items = Vec::with_capacity(raw.len());
        for entry in raw {
            let item = f(entry);
            if seen.insert(item.id) {
                items.push(item);
            }
        }
        Ok(items)
    }
    match level {
        "filii" => map::<RawFilii, _>(raw_json, |r| AddrItem {
            id: r.idfilial,
            name: r.fullname,
        }),
        "ns" => map::<RawNs, _>(raw_json, |r| AddrItem {
            id: r.idnaspunkt,
            name: r.naznaspunkt,
        }),
        "street" => map::<RawStreet, _>(raw_json, |r| AddrItem {
            id: r.idstreet,
            name: r.nazstreet,
        }),
        "dom" => map::<RawDom, _>(raw_json, |r| AddrItem {
            id: r.iddom,
            name: r.nazdom,
        }),
        other => Err(format!("неизвестный уровень адреса: {}", other)),
    }
}

fn api_path(level: &str, parent_id: i64) -> Result<String, String> {
    match level {
        "filii" => Ok("/api/addr/filii".to_string()),
        "ns" if parent_id > 0 => Ok(format!("/api/addr/filii/{}/ns", parent_id)),
        "street" if parent_id > 0 => Ok(format!("/api/addr/ns/{}/street", parent_id)),
        "dom" if parent_id > 0 => Ok(format!("/api/addr/street/{}/dom", parent_id)),
        "ns" | "street" | "dom" => Err("Не выбран родительский элемент адреса.".to_string()),
        other => Err(format!("Неизвестный уровень адреса: {}.", other)),
    }
}

fn net_error_code(err: &NetError) -> &'static str {
    match err.code {
        "rate_limited" => "rate_limited",
        "bad_response" | "relay_bad_response" | "direct_not_json" => "bad_response",
        "internal" => "internal",
        _ => "network",
    }
}

fn options_cache_path(cache_dir: &str, level: &str, parent_id: i64) -> PathBuf {
    addr_cache_dir(cache_dir).join(format!("options_{}_{}.json", level, parent_id))
}

fn resolve_cache_path(cache_dir: &str, dom_id: i64) -> PathBuf {
    addr_cache_dir(cache_dir).join(format!("resolve_{}.json", dom_id))
}

/// Returns the next level of the address directory for `level`/`parent_id`.
pub fn addr_options(cache_dir: &str, level: &str, parent_id: i64) -> String {
    let level = level.trim().to_ascii_lowercase();
    let parent = if level == "filii" { 0 } else { parent_id };
    let path = match api_path(&level, parent) {
        Ok(p) => p,
        Err(msg) => return options_error(&level, parent, "bad_request", &msg),
    };

    let cache_path = options_cache_path(cache_dir, &level, parent);
    let cached = read_cache::<Vec<AddrItem>>(&cache_path);
    let now = now_unix();
    if let Some(entry) = &cached {
        if cache_is_fresh(entry.saved_at_unix, now, OPTIONS_TTL_SECS) {
            return serde_json::to_string(&AddrOptionsEnvelope {
                ok: true,
                level: level.clone(),
                parent_id: parent,
                items: entry.payload.clone(),
                transport: "cache".to_string(),
                from_cache: true,
                warning: None,
                error: None,
                error_code: None,
            })
            .unwrap_or_else(|_| options_error(&level, parent, "internal", "Ошибка сериализации."));
        }
    }

    match fetch_api_array(&path) {
        Ok((body, transport)) => match parse_options(&level, &body) {
            Ok(items) => {
                if items.is_empty() {
                    // Do not wipe a known non-empty directory because of a
                    // transient empty response from the site/relay.
                    if let Some(entry) = cached.filter(|e| !e.payload.is_empty()) {
                        return serde_json::to_string(&AddrOptionsEnvelope {
                            ok: true,
                            level,
                            parent_id: parent,
                            items: entry.payload,
                            transport: "cache".to_string(),
                            from_cache: true,
                            warning: Some(
                                "Сайт вернул пустой список — показан сохранённый справочник."
                                    .to_string(),
                            ),
                            error: None,
                            error_code: None,
                        })
                        .unwrap_or_else(|_| {
                            options_error("unknown", parent, "internal", "Ошибка сериализации.")
                        });
                    }
                } else {
                    let _ = write_cache(&cache_path, &items);
                }
                serde_json::to_string(&AddrOptionsEnvelope {
                    ok: true,
                    level,
                    parent_id: parent,
                    items,
                    transport,
                    from_cache: false,
                    warning: None,
                    error: None,
                    error_code: None,
                })
                .unwrap_or_else(|_| {
                    options_error("unknown", parent, "internal", "Ошибка сериализации ответа.")
                })
            }
            Err(msg) => {
                if let Some(entry) = cached {
                    return serde_json::to_string(&AddrOptionsEnvelope {
                        ok: true,
                        level,
                        parent_id: parent,
                        items: entry.payload,
                        transport: "cache".to_string(),
                        from_cache: true,
                        warning: Some(
                            "Справочник вернул неожиданный ответ — показаны сохранённые данные."
                                .to_string(),
                        ),
                        error: None,
                        error_code: None,
                    })
                    .unwrap_or_else(|_| {
                        options_error("unknown", parent, "internal", "Ошибка сериализации.")
                    });
                }
                options_error(&level, parent, "bad_response", &msg)
            }
        },
        Err(err) => {
            if let Some(entry) = cached {
                return serde_json::to_string(&AddrOptionsEnvelope {
                    ok: true,
                    level,
                    parent_id: parent,
                    items: entry.payload,
                    transport: "cache".to_string(),
                    from_cache: true,
                    warning: Some(format!(
                        "Не удалось обновить справочник, показаны сохранённые данные. {}",
                        err.message
                    )),
                    error: None,
                    error_code: None,
                })
                .unwrap_or_else(|_| {
                    options_error("unknown", parent, "internal", "Ошибка сериализации.")
                });
            }
            options_error(&level, parent, net_error_code(&err), &err.message)
        }
    }
}

struct ParsedResolved {
    items: Vec<ResolvedQueue>,
    raw_empty: bool,
}

fn parse_resolved(raw_json: &str) -> Result<ParsedResolved, String> {
    let raw: Vec<RawOutageQueueLink> = serde_json::from_str(raw_json).map_err(|e| {
        format!(
            "неожиданный формат ответа по адресу: {}",
            truncate_chars(&e.to_string(), MAX_JSON_ERROR_CHARS)
        )
    })?;
    let raw_empty = raw.is_empty();
    let mut seen = HashSet::new();
    let mut items = Vec::with_capacity(raw.len());
    for link in raw {
        if link.outage.is_deleted() {
            continue;
        }
        let queue_id = link.outage.id;
        if seen.insert((queue_id, link.outage.name.clone())) {
            let enabled = link.outage.is_enabled();
            let outage_type = link
                .outage_type
                .and_then(|t| t.name)
                .filter(|s| !s.trim().is_empty());
            items.push(ResolvedQueue {
                queue_id,
                queue_name: link.outage.name,
                type_id: link.outage.type_id,
                queue_type: QueueInfo::type_slug(link.outage.type_id).to_string(),
                enabled,
                outage_type,
            });
        }
    }
    Ok(ParsedResolved { items, raw_empty })
}

/// Resolves a building id to the outage queue(s) serving it.
pub fn addr_resolve(cache_dir: &str, dom_id: i64) -> String {
    if dom_id <= 0 {
        return resolve_error("bad_request", "Некорректный идентификатор дома.");
    }
    let cache_path = resolve_cache_path(cache_dir, dom_id);
    let cached = read_cache::<Vec<ResolvedQueue>>(&cache_path);
    let now = now_unix();
    if let Some(entry) = &cached {
        if cache_is_fresh(entry.saved_at_unix, now, RESOLVE_TTL_SECS) {
            return serde_json::to_string(&AddrResolveEnvelope {
                ok: true,
                items: entry.payload.clone(),
                transport: "cache".to_string(),
                from_cache: true,
                warning: None,
                error: None,
                error_code: None,
            })
            .unwrap_or_else(|_| resolve_error("internal", "Ошибка сериализации."));
        }
    }

    let path = format!("/api/addr/dom/{}/outage-queue", dom_id);
    match fetch_api_array(&path) {
        Ok((body, transport)) => match parse_resolved(&body) {
            Ok(parsed) => {
                // Never silently overwrite a known non-empty binding with an
                // empty response: the site may return [] during maintenance.
                // An API response containing only deleted links is explicit and
                // must not serve stale cache.
                if parsed.raw_empty {
                    if let Some(entry) = cached.filter(|e| !e.payload.is_empty()) {
                        return serde_json::to_string(&AddrResolveEnvelope {
                            ok: true,
                            items: entry.payload,
                            transport: "cache".to_string(),
                            from_cache: true,
                            warning: Some(
                                "Сайт вернул пустой список очередей для этого дома — показан сохранённый результат."
                                    .to_string(),
                            ),
                            error: None,
                            error_code: None,
                        })
                        .unwrap_or_else(|_| resolve_error("internal", "Ошибка сериализации."));
                    }
                }
                let items = parsed.items;
                // Cache empty results too (with the short resolve TTL) so a
                // house without a queue does not trigger a relay request on
                // every selection.
                let _ = write_cache(&cache_path, &items);
                serde_json::to_string(&AddrResolveEnvelope {
                    ok: true,
                    items,
                    transport,
                    from_cache: false,
                    warning: None,
                    error: None,
                    error_code: None,
                })
                .unwrap_or_else(|_| resolve_error("internal", "Ошибка сериализации ответа."))
            }
            Err(msg) => {
                if let Some(entry) = cached {
                    return serde_json::to_string(&AddrResolveEnvelope {
                        ok: true,
                        items: entry.payload,
                        transport: "cache".to_string(),
                        from_cache: true,
                        warning: Some(
                            "Сайт вернул неожиданный ответ — показан сохранённый результат."
                                .to_string(),
                        ),
                        error: None,
                        error_code: None,
                    })
                    .unwrap_or_else(|_| resolve_error("internal", "Ошибка сериализации."));
                }
                resolve_error("bad_response", &msg)
            }
        },
        Err(err) => {
            if let Some(entry) = cached {
                return serde_json::to_string(&AddrResolveEnvelope {
                    ok: true,
                    items: entry.payload,
                    transport: "cache".to_string(),
                    from_cache: true,
                    warning: Some(format!(
                        "Не удалось обновить данные по адресу, показан сохранённый результат. {}",
                        err.message
                    )),
                    error: None,
                    error_code: None,
                })
                .unwrap_or_else(|_| resolve_error("internal", "Ошибка сериализации."));
            }
            resolve_error(net_error_code(&err), &err.message)
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn net_error_code_preserves_bad_response_and_internal() {
        for (input, expected) in [
            ("rate_limited", "rate_limited"),
            ("bad_response", "bad_response"),
            ("relay_bad_response", "bad_response"),
            ("direct_not_json", "bad_response"),
            ("internal", "internal"),
            ("direct_transport", "network"),
            ("relay_unavailable", "network"),
            ("unknown_code", "network"),
        ] {
            let err = NetError {
                code: input,
                message: "msg".to_string(),
                http_status: None,
                retryable: false,
            };
            assert_eq!(net_error_code(&err), expected, "code={}", input);
        }
    }

    #[test]
    fn cache_is_fresh_handles_extreme_timestamps_without_overflow() {
        assert!(!cache_is_fresh(i64::MIN, 1_000, OPTIONS_TTL_SECS));
        assert!(!cache_is_fresh(i64::MAX, i64::MIN, OPTIONS_TTL_SECS));
        assert!(!cache_is_fresh(1_001, 1_000, OPTIONS_TTL_SECS));
        assert!(cache_is_fresh(1_000, 1_000, OPTIONS_TTL_SECS));
        assert!(!cache_is_fresh(1_000, 1_000 + OPTIONS_TTL_SECS, OPTIONS_TTL_SECS));
    }

    #[test]
    fn parse_options_deduplicates_by_id_and_truncates_json_errors() {
        let raw = r#"[
            {"idfilial": 1, "fullname": "Перша"},
            {"idfilial": 2, "fullname": "Друга"},
            {"idfilial": 1, "fullname": "Дублікат"}
        ]"#;
        let items = parse_options("filii", raw).unwrap();
        assert_eq!(items.len(), 2);
        assert_eq!(items[0].id, 1);
        assert_eq!(items[0].name, "Перша");
        assert_eq!(items[1].id, 2);

        let huge = format!("\"{}\"", "я".repeat(500));
        let err = parse_options("filii", &huge).unwrap_err();
        assert!(
            err.chars().count() <= "неожиданный формат справочника: ".chars().count() + MAX_JSON_ERROR_CHARS,
            "error too long: {} chars",
            err.chars().count()
        );
    }

    #[test]
    fn parse_resolved_filters_deleted_deduplicates_and_tracks_raw_empty() {
        let empty = parse_resolved("[]").unwrap();
        assert!(empty.raw_empty);
        assert!(empty.items.is_empty());

        let all_deleted = parse_resolved(
            r#"[
                {"outage": {"id": 14, "name": "1.1", "type_id": 3, "enabled": 1, "deleted": 1}},
                {"outage": {"id": 15, "name": "1.2", "type_id": 3, "enabled": 0, "deleted": true}}
            ]"#,
        )
        .unwrap();
        assert!(!all_deleted.raw_empty);
        assert!(all_deleted.items.is_empty());

        let mixed = parse_resolved(
            r#"[
                {"outage": {"id": 14, "name": "1.1", "type_id": 3, "enabled": 1, "deleted": 1}},
                {"outage": {"id": 15, "name": "1.2", "type_id": 3, "enabled": 1, "deleted": 0}, "outageType": {"name": "ГПВ"}},
                {"outage": {"id": 15, "name": "1.2", "type_id": 3, "enabled": 0, "deleted": 0}},
                {"outage": {"id": 15, "name": "1.2 (dup-id)", "type_id": 3, "enabled": 0, "deleted": 0}}
            ]"#,
        )
        .unwrap();
        assert!(!mixed.raw_empty);
        assert_eq!(mixed.items.len(), 2);
        assert_eq!(mixed.items[0].queue_id, 15);
        assert_eq!(mixed.items[0].queue_name, "1.2");
        assert!(mixed.items[0].enabled);
        assert_eq!(mixed.items[0].outage_type.as_deref(), Some("ГПВ"));
        assert_eq!(mixed.items[1].queue_name, "1.2 (dup-id)");
    }
}
