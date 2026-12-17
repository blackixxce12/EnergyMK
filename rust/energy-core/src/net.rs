//! Network layer: tries the official site directly first, then falls back to a
//! read-only relay (r.jina.ai) when the site is unreachable from the user's
//! region (for example, when a Cloudflare 403 block is in effect).
//!
//! Warm refreshes reuse the cached queue catalogue and time-series grid and
//! download only the active schedule through the relay (1 request instead of 5),
//! which keeps the app comfortably inside Jina's 20 requests/minute limit.

use std::sync::Once;
use std::time::Duration;

use chrono::Utc;
use serde_json::Value;
use ureq::Agent;

use crate::domain::parse_utc;
use crate::model::AppData;

pub const DIRECT_BASE: &str = "https://off.energy.mk.ua";
pub const RELAY_BASE: &str = "https://r.jina.ai/";

pub const PATH_SCHEDULE: &str = "/api/v2/schedule/active";
pub const PATH_Q1: &str = "/api/outage-queue/by-type/1";
pub const PATH_Q2: &str = "/api/outage-queue/by-type/2";
pub const PATH_Q3: &str = "/api/outage-queue/by-type/3";
pub const PATH_TIMESERIES: &str = "/api/schedule/time-series";

const MAX_BODY_BYTES: u64 = 8 * 1024 * 1024;
const USER_AGENT: &str = "EnergyMK/1.1 (Android; Mykolaiv outage schedule client)";
/// Queues and time-series are re-downloaded at least every 6 hours.
const REFERENCE_TTL_SECS: i64 = 6 * 60 * 60;

static CRYPTO_INIT: Once = Once::new();

#[derive(Debug, Clone)]
pub struct NetError {
    pub code: &'static str,
    pub message: String,
    pub http_status: Option<u16>,
    pub retryable: bool,
}

impl NetError {
    fn new(
        code: &'static str,
        message: impl Into<String>,
        http_status: Option<u16>,
        retryable: bool,
    ) -> Self {
        NetError {
            code,
            message: message.into(),
            http_status,
            retryable,
        }
    }
}

/// Installs the ring crypto provider once per process (rustls 0.23 requires an
/// explicit provider when ureq is built with `rustls-no-provider`).
fn ensure_crypto_provider() {
    CRYPTO_INIT.call_once(|| {
        // rustls 0.23.49 marks the ring provider as deprecated in favour of the
        // aws-lc-rs provider (post-quantum key exchange). ring is kept because
        // it cross-compiles cleanly for all Android ABIs without CMake/NASM.
        #[allow(deprecated)]
        let _ = rustls::crypto::ring::default_provider().install_default();
    });
}

fn build_agent(connect_s: u64, recv_resp_s: u64, recv_body_s: u64, global_s: u64) -> Agent {
    ensure_crypto_provider();
    let config = Agent::config_builder()
        .timeout_connect(Some(Duration::from_secs(connect_s)))
        .timeout_recv_response(Some(Duration::from_secs(recv_resp_s)))
        .timeout_recv_body(Some(Duration::from_secs(recv_body_s)))
        .timeout_global(Some(Duration::from_secs(global_s)))
        .max_redirects(0)
        .user_agent(USER_AGENT)
        .http_status_as_error(false)
        .build();
    config.into()
}

/// Short timeouts: a 403 from Cloudflare arrives fast, and a silently dropped
/// connection must not delay the relay fallback for long.
pub fn new_direct_agent() -> Agent {
    build_agent(3, 6, 8, 8)
}

/// The relay fetches the upstream page on its side, so it gets a larger budget;
/// the total is still bounded so the UI cannot hang on a dead connection.
pub fn new_relay_agent() -> Agent {
    build_agent(5, 15, 20, 25)
}

fn read_body(resp: &mut ureq::http::Response<ureq::Body>) -> Result<String, String> {
    let bytes = resp
        .body_mut()
        .with_config()
        .limit(MAX_BODY_BYTES)
        .read_to_vec()
        .map_err(|e| format!("ошибка чтения ответа: {}", e))?;
    Ok(String::from_utf8_lossy(&bytes).into_owned())
}

fn is_json_container(text: &str) -> bool {
    let t = text.trim_start_matches('\u{feff}').trim_start();
    (t.starts_with('[') || t.starts_with('{')) && serde_json::from_str::<Value>(t).is_ok()
}

/// Validates that a direct response has the JSON shape expected for `path`:
/// queues and time-series are arrays; the active schedule is an array (or an
/// object with a `schedules` array). Anything else (captive portal, error
/// object, HTML) triggers the relay fallback instead of a `parse_error`.
fn is_expected_shape(path: &str, text: &str) -> bool {
    let t = text.trim_start_matches('\u{feff}').trim_start();
    match serde_json::from_str::<Value>(t) {
        Ok(Value::Array(_)) => true,
        Ok(Value::Object(map)) => {
            path == PATH_SCHEDULE
                && map
                    .get("schedules")
                    .map(|v| v.is_array())
                    .unwrap_or(false)
        }
        _ => false,
    }
}

/// Short, user-facing transport descriptions (never raw English OS errors).
fn transport_error_text(err: &ureq::Error) -> String {
    match err {
        ureq::Error::Timeout(_) => "превышено время ожидания".to_string(),
        ureq::Error::HostNotFound => "нет соединения с интернетом или DNS недоступен".to_string(),
        ureq::Error::ConnectionFailed => "не удалось установить соединение".to_string(),
        ureq::Error::Io(e) => match e.kind() {
            std::io::ErrorKind::NotFound
            | std::io::ErrorKind::AddrNotAvailable
            | std::io::ErrorKind::NetworkUnreachable
            | std::io::ErrorKind::HostUnreachable => "нет соединения с интернетом".to_string(),
            std::io::ErrorKind::ConnectionRefused
            | std::io::ErrorKind::ConnectionReset
            | std::io::ErrorKind::ConnectionAborted => "соединение отклонено или прервано".to_string(),
            std::io::ErrorKind::TimedOut => "превышено время ожидания".to_string(),
            _ => "сетевая ошибка".to_string(),
        },
        ureq::Error::Tls(_) => "не удалось установить защищённое соединение".to_string(),
        ureq::Error::TooManyRedirects => "неожиданный редирект".to_string(),
        _ => "сетевая ошибка".to_string(),
    }
}

/// GET to the origin directly. Used first from every region.
fn direct_get(agent: &Agent, path: &str) -> Result<String, NetError> {
    let url = format!("{}{}", DIRECT_BASE, path);
    let result = agent
        .get(&url)
        .header("Accept", "application/json")
        .header("Accept-Language", "uk-UA,uk;q=0.9,en;q=0.8")
        .call();
    match result {
        Ok(mut resp) => {
            let status = resp.status().as_u16();
            if !(200..300).contains(&status) {
                return Err(NetError::new(
                    "direct_blocked",
                    format!("Прямой запрос к сайту отклонён (HTTP {}).", status),
                    Some(status),
                    false,
                ));
            }
            let body = read_body(&mut resp).map_err(|e| {
                NetError::new(
                    "direct_bad_body",
                    format!("Сайт вернул некорректный ответ: {}.", e),
                    Some(status),
                    false,
                )
            })?;
            let normalized = body.trim_start_matches('\u{feff}').trim_start();
            if is_expected_shape(path, normalized) {
                Ok(normalized.to_string())
            } else {
                Err(NetError::new(
                    "direct_not_json",
                    "Сайт вернул неожиданный формат ответа (возможно, страницу-заглушку).",
                    Some(status),
                    false,
                ))
            }
        }
        Err(err) => Err(NetError::new(
            "direct_transport",
            format!(
                "Не удалось подключиться к сайту напрямую: {}.",
                transport_error_text(&err)
            ),
            None,
            false,
        )),
    }
}

/// Extracts the API JSON from a Jina Reader response.
///
/// With `X-Return-Format: text` the raw JSON arrives unchanged. If the header
/// is ignored, Jina wraps the payload in a `Title:/URL Source:/Markdown Content:`
/// envelope. Raw upstream errors (`404\nNOT FOUND`), HTML and Jina error objects
/// are converted into typed [`NetError`]s. Both the JSON array shape and the
/// `{"schedules": [...]}` wrapper are accepted.
fn extract_relay_json(body: &str) -> Result<String, NetError> {
    let trimmed = body.trim_start_matches('\u{feff}').trim();
    let candidate: &str = if trimmed.starts_with('[') || trimmed.starts_with('{') {
        trimmed
    } else if let Some(pos) = trimmed.find("Markdown Content:") {
        trimmed[pos + "Markdown Content:".len()..].trim_start()
    } else {
        trimmed
    };

    if candidate.starts_with('{') {
        if let Ok(v) = serde_json::from_str::<Value>(candidate) {
            let is_schedules_wrapper = v
                .get("schedules")
                .map(|s| s.is_array())
                .unwrap_or(false);
            if is_schedules_wrapper {
                return Ok(candidate.trim().to_string());
            }
            let data_missing_or_null = v.get("data").map(|d| d.is_null()).unwrap_or(true);
            let has_code = v.get("code").is_some();
            let has_error_text = v.get("readableMessage").is_some()
                || v.get("name").is_some()
                || v.get("message").is_some();
            if has_code && data_missing_or_null && has_error_text {
                let raw_code = v.get("code").and_then(|c| {
                    c.as_i64()
                        .or_else(|| c.as_str().and_then(|s| s.trim().parse::<i64>().ok()))
                });
                let status = raw_code.and_then(|code| {
                    if (100..=599).contains(&code) {
                        Some(code as u16)
                    } else {
                        // Jina assertion errors use codes like 42206 (= 422 + suffix).
                        let family = (code / 100) as u16;
                        (100..=599).contains(&family).then_some(family)
                    }
                });
                let readable = v
                    .get("readableMessage")
                    .and_then(|m| m.as_str())
                    .or_else(|| v.get("message").and_then(|m| m.as_str()))
                    .unwrap_or("резервный канал вернул ошибку");
                return Err(relay_error_from_code(status, readable));
            }
        }
    }

    if candidate.starts_with('[') && is_json_container(candidate) {
        Ok(candidate.trim().to_string())
    } else {
        // Covers HTML error pages, `404\nNOT FOUND`, truncated JSON, etc.
        Err(NetError::new(
            "relay_bad_response",
            "Резервный канал вернул ответ неизвестного формата.",
            Some(200),
            true,
        ))
    }
}

fn relay_error_from_code(status: Option<u16>, details: &str) -> NetError {
    let _ = details; // never echo upstream/relay body into user-facing errors
    match status {
        Some(429) | Some(402) => NetError::new(
            "rate_limited",
            "Резервный канал временно ограничил частоту запросов. Повторите через минуту.",
            status,
            false,
        ),
        Some(401) | Some(403) => NetError::new(
            "relay_unavailable",
            "Резервный канал отклонил запрос. Повторите позже.",
            status,
            false,
        ),
        Some(408) => NetError::new(
            "relay_unavailable",
            "Резервный канал не успел ответить (HTTP 408).",
            status,
            true,
        ),
        Some(code) if code >= 500 => NetError::new(
            "relay_unavailable",
            format!("Резервный канал временно недоступен (HTTP {}).", code),
            status,
            true,
        ),
        Some(422) => NetError::new(
            "relay_bad_response",
            "Резервный канал не смог обработать ответ сайта. Повторите позже.",
            Some(422),
            false,
        ),
        Some(code) => NetError::new(
            "relay_bad_response",
            format!("Резервный канал не смог получить данные (HTTP {}).", code),
            status,
            false,
        ),
        None => NetError::new(
            "relay_unavailable",
            "Резервный канал временно недоступен. Повторите попытку позже.",
            None,
            true,
        ),
    }
}

/// One relay attempt via r.jina.ai (returns the raw upstream JSON body).
fn relay_get_once(agent: &Agent, path: &str) -> Result<String, NetError> {
    let url = format!("{}{}{}", RELAY_BASE, DIRECT_BASE, path);
    let result = agent
        .get(&url)
        .header("X-Return-Format", "text")
        .header("Accept", "*/*")
        .call();
    match result {
        Ok(mut resp) => {
            let status = resp.status().as_u16();
            let body = read_body(&mut resp).map_err(|e| {
                NetError::new(
                    "relay_bad_response",
                    format!("Ошибка чтения ответа резервного канала: {}.", e),
                    Some(status),
                    true,
                )
            })?;
            if (200..300).contains(&status) {
                extract_relay_json(&body)
            } else {
                let short: String = body.chars().take(160).collect();
                Err(relay_error_from_code(Some(status), short.trim()))
            }
        }
        Err(err) => {
            // A timeout already consumed the whole per-attempt budget; retrying
            // it would double the worst-case wait. Fast connection failures are
            // retried once.
            let is_timeout = matches!(err, ureq::Error::Timeout(_));
            Err(NetError::new(
                "relay_unavailable",
                format!(
                    "Не удалось подключиться к резервному каналу: {}.",
                    transport_error_text(&err)
                ),
                None,
                !is_timeout,
            ))
        }
    }
}

fn relay_get(agent: &Agent, path: &str) -> Result<String, NetError> {
    let first = relay_get_once(agent, path);
    match first {
        Ok(body) => Ok(body),
        Err(err) if err.retryable => {
            // One gentle retry for transient 5xx/transport errors only; 429 is
            // never retried immediately (the per-minute quota needs to reset).
            std::thread::sleep(Duration::from_millis(900));
            relay_get_once(agent, path)
        }
        Err(err) => Err(err),
    }
}

fn join_or_first_error(results: Vec<Result<String, NetError>>) -> Result<Vec<String>, NetError> {
    let mut out = Vec::with_capacity(results.len());
    let mut errors: Vec<NetError> = Vec::new();
    for r in results {
        match r {
            Ok(v) => out.push(v),
            Err(e) => errors.push(e),
        }
    }
    if errors.is_empty() {
        return Ok(out);
    }
    // Prefer the most actionable error: rate limit > other errors.
    if let Some(pos) = errors.iter().position(|e| e.code == "rate_limited") {
        return Err(errors.remove(pos));
    }
    Err(errors.remove(0))
}

fn parallel<F>(paths: &[&'static str], f: F) -> Vec<Result<String, NetError>>
where
    F: Fn(&'static str) -> Result<String, NetError> + Sync,
{
    std::thread::scope(|scope| {
        let handles: Vec<_> = paths
            .iter()
            .map(|p| {
                let path = *p;
                let func = &f;
                scope.spawn(move || func(path))
            })
            .collect();
        handles
            .into_iter()
            .map(|h| {
                h.join().unwrap_or_else(|_| {
                    Err(NetError::new(
                        "internal",
                        "Сбой потока загрузки данных.",
                        None,
                        false,
                    ))
                })
            })
            .collect()
    })
}

pub struct RawBundle {
    pub schedule: String,
    pub city: String,
    pub district: String,
    pub sub: String,
    pub timeseries: String,
    pub transport: String,
    /// True when queues/time-series were reused from a fresh local snapshot and
    /// only the active schedule was downloaded.
    pub reused_reference: bool,
}

fn pick_five(mut v: Vec<String>) -> [String; 5] {
    let ts = v.pop().unwrap_or_default();
    let sub = v.pop().unwrap_or_default();
    let district = v.pop().unwrap_or_default();
    let city = v.pop().unwrap_or_default();
    let schedule = v.pop().unwrap_or_default();
    [schedule, city, district, sub, ts]
}

fn reference_is_fresh(cache: &AppData) -> bool {
    if cache.queues.is_empty() || cache.time_series.len() != 48 {
        return false;
    }
    let stamp = if cache.reference_fetched_at.trim().is_empty() {
        cache.fetched_at.as_str()
    } else {
        cache.reference_fetched_at.as_str()
    };
    match parse_utc(stamp) {
        Some(dt) => {
            let age = Utc::now().signed_duration_since(dt).num_seconds();
            // Tolerate 5 minutes of clock skew into the future, but a timestamp
            // months ahead (clock was wrong at fetch time) must not keep the
            // reference cache "fresh" forever.
            (-300..REFERENCE_TTL_SECS).contains(&age)
        }
        None => false,
    }
}

/// Converts low-level relay errors into concise, user-facing explanations.
/// Technical details (DNS messages, TLS errors, status dumps) stay out of the UI.
fn failure_prefix(err: NetError) -> NetError {
    match err.code {
        "rate_limited" => err,
        "relay_bad_response" | "direct_not_json" => NetError::new(
            "bad_response",
            "Сайт вернул неожиданный ответ, а резервный канал не смог его обработать. Повторите попытку позже.",
            None,
            false,
        ),
        _ => NetError::new(
            "network",
            "Сайт недоступен напрямую, резервный канал не ответил. Проверьте подключение к интернету и повторите попытку.",
            None,
            false,
        ),
    }
}

fn address_failure(err: NetError) -> NetError {
    match err.code {
        "rate_limited" => err,
        "relay_bad_response" | "direct_not_json" => NetError::new(
            "bad_response",
            "Справочник адресов вернул неожиданный ответ. Повторите попытку позже.",
            None,
            false,
        ),
        _ => NetError::new(
            "network",
            "Не удалось загрузить справочник адресов: нет связи с сайтом и резервным каналом. Проверьте подключение к интернету и повторите попытку.",
            None,
            false,
        ),
    }
}

/// Fetches the API payloads. Direct origin is always tried first (all five
/// endpoints in parallel). When it is blocked/unreachable:
/// * with a fresh cached snapshot — only the active schedule is downloaded via
///   the relay, while queues and time-series are reused from the cache;
/// * otherwise — all five payloads are downloaded through the relay.
pub fn fetch_bundle(cached: Option<&AppData>) -> Result<RawBundle, NetError> {
    let direct_agent = new_direct_agent();
    let relay_agent = new_relay_agent();
    let paths = [PATH_SCHEDULE, PATH_Q1, PATH_Q2, PATH_Q3, PATH_TIMESERIES];

    // 1. Direct origin first.
    let direct_results = {
        let ag = direct_agent.clone();
        parallel(&paths, move |p| direct_get(&ag, p))
    };
    if let Ok(values) = join_or_first_error(direct_results) {
        let [schedule, city, district, sub, timeseries] = pick_five(values);
        return Ok(RawBundle {
            schedule,
            city,
            district,
            sub,
            timeseries,
            transport: "direct".to_string(),
            reused_reference: false,
        });
    }

    // 2. Relay with a warm cache: one request for the active schedule.
    if let Some(cache) = cached.filter(|c| reference_is_fresh(c)) {
        let schedule = relay_get(&relay_agent, PATH_SCHEDULE).map_err(failure_prefix)?;
        let city_list: Vec<_> = cache
            .queues
            .iter()
            .filter(|q| q.queue_type == "city")
            .collect();
        let district_list: Vec<_> = cache
            .queues
            .iter()
            .filter(|q| q.queue_type == "district")
            .collect();
        let sub_list: Vec<_> = cache
            .queues
            .iter()
            .filter(|q| q.queue_type == "sub")
            .collect();
        let city = serde_json::to_string(&city_list).map_err(|e| {
            failure_prefix(NetError::new(
                "internal",
                format!("Не удалось использовать сохранённый справочник очередей: {}.", e),
                None,
                false,
            ))
        })?;
        let district = serde_json::to_string(&district_list).map_err(|e| {
            failure_prefix(NetError::new(
                "internal",
                format!("Не удалось использовать сохранённый справочник очередей: {}.", e),
                None,
                false,
            ))
        })?;
        let sub = serde_json::to_string(&sub_list).map_err(|e| {
            failure_prefix(NetError::new(
                "internal",
                format!("Не удалось использовать сохранённый справочник очередей: {}.", e),
                None,
                false,
            ))
        })?;
        let timeseries = serde_json::to_string(&cache.time_series).map_err(|e| {
            failure_prefix(NetError::new(
                "internal",
                format!("Не удалось использовать сохранённую сетку слотов: {}.", e),
                None,
                false,
            ))
        })?;
        return Ok(RawBundle {
            schedule,
            city,
            district,
            sub,
            timeseries,
            transport: "relay".to_string(),
            reused_reference: true,
        });
    }

    // 3. Relay cold start: all five payloads in parallel.
    let relayed = {
        let ag = relay_agent.clone();
        parallel(&paths, move |p| relay_get(&ag, p))
    };
    match join_or_first_error(relayed) {
        Ok(values) => {
            let [schedule, city, district, sub, timeseries] = pick_five(values);
            Ok(RawBundle {
                schedule,
                city,
                district,
                sub,
                timeseries,
                transport: "relay".to_string(),
                reused_reference: false,
            })
        }
        Err(err) => Err(failure_prefix(err)),
    }
}

/// Fetches a single JSON array endpoint (used by the address directory).
/// Returns `(json_body, transport)` where transport is "direct" or "relay".
pub fn fetch_api_array(path: &str) -> Result<(String, String), NetError> {
    let direct_agent = new_direct_agent();
    let relay_agent = new_relay_agent();
    if let Ok(body) = direct_get(&direct_agent, path) {
        if let Ok(Value::Array(_)) = serde_json::from_str::<Value>(&body) {
            return Ok((body, "direct".to_string()));
        }
    }
    match relay_get(&relay_agent, path) {
        Ok(body) => {
            if let Ok(Value::Array(_)) = serde_json::from_str::<Value>(&body) {
                Ok((body, "relay".to_string()))
            } else {
                Err(NetError::new(
                    "relay_bad_response",
                    "Резервный канал вернул неожиданный формат справочника адресов.",
                    Some(200),
                    false,
                ))
            }
        }
        Err(err) => Err(address_failure(err)),
    }
}
