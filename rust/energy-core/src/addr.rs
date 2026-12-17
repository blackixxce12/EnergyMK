//! Address directory: Дільниця → Населений пункт → Вулиця → Будинок → черга.
//!
//! Directory responses change rarely, so successful responses are cached on
//! disk for a week. When the network is unavailable, a stale copy is served
//! with a warning instead of failing.

use std::fs;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::{SystemTime, UNIX_EPOCH};

use serde::de::DeserializeOwned;
use serde::{Deserialize, Serialize};

/// Distinguishes temp files written by concurrent cache writers in one process.
static TMP_SEQ: AtomicU64 = AtomicU64::new(0);

use crate::cache::escape_json;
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
    let json = serde_json::to_string(&entry).map_err(|e| format!("сериализация: {}", e))?;
    let mut tmp_name = path.as_os_str().to_os_string();
    let seq = TMP_SEQ.fetch_add(1, Ordering::Relaxed);
    tmp_name.push(format!(".tmp.{}.{}", std::process::id(), seq));
    let tmp = PathBuf::from(tmp_name);
    fs::write(&tmp, json).map_err(|e| format!("запись: {}", e))?;
    if let Err(e) = fs::rename(&tmp, path) {
        let _ = fs::remove_file(&tmp);
        return Err(format!("переименование: {}", e));
    }
    Ok(())
}

/// Fresh when `saved_at_unix` lies within `[now - ttl, now]` (small future
/// timestamps caused by a clock moved backwards are treated as expired).
fn cache_is_fresh(saved_at_unix: i64, now: i64, ttl_secs: i64) -> bool {
    let age = now - saved_at_unix;
    (0..ttl_secs).contains(&age)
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
        let raw: Vec<T> = serde_json::from_str(raw_json)
            .map_err(|e| format!("неожиданный формат справочника: {}", e))?;
        Ok(raw.into_iter().map(f).collect())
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
        "relay_unavailable" | "direct_transport" => "network",
        "relay_bad_response" | "direct_not_json" => "bad_response",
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

fn parse_resolved(raw_json: &str) -> Result<Vec<ResolvedQueue>, String> {
    let raw: Vec<RawOutageQueueLink> = serde_json::from_str(raw_json)
        .map_err(|e| format!("неожиданный формат ответа по адресу: {}", e))?;
    Ok(raw
        .into_iter()
        .map(|link| {
            let outage_type = link
                .outage_type
                .and_then(|t| t.name)
                .filter(|s| !s.trim().is_empty());
            ResolvedQueue {
                queue_id: link.outage.id,
                queue_name: link.outage.name.clone(),
                type_id: link.outage.type_id,
                queue_type: QueueInfo::type_slug(link.outage.type_id).to_string(),
                enabled: link.outage.is_enabled(),
                outage_type,
            }
        })
        .collect())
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
            Ok(items) => {
                // Never silently overwrite a known non-empty binding with an
                // empty response: the site may return [] during maintenance.
                if items.is_empty() {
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
