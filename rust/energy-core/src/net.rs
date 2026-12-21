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
use serde::de::{IgnoredAny, SeqAccess, Visitor};
use serde::{Deserialize, Deserializer};
use serde_json::Value;
use ureq::Agent;

use crate::domain::parse_utc;
use crate::model::{AppData, SLOT_COUNT};

pub const DIRECT_BASE: &str = "https://off.energy.mk.ua";
pub const RELAY_BASE: &str = "https://r.jina.ai/";

pub const PATH_SCHEDULE: &str = "/api/v2/schedule/active";
pub const PATH_Q1: &str = "/api/outage-queue/by-type/1";
pub const PATH_Q2: &str = "/api/outage-queue/by-type/2";
pub const PATH_Q3: &str = "/api/outage-queue/by-type/3";
pub const PATH_TIMESERIES: &str = "/api/schedule/time-series";

const MAX_BODY_BYTES: u64 = 8 * 1024 * 1024;
const USER_AGENT: &str = concat!(
    "EnergyMK/",
    env!("CARGO_PKG_VERSION"),
    " (Android; Mykolaiv outage schedule client)"
);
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

struct BodyReadError {
    message: String,
    retryable: bool,
}

fn is_non_retryable_transport_error(err: &ureq::Error) -> bool {
    match err {
        ureq::Error::Timeout(_)
        | ureq::Error::BodyExceedsLimit(_)
        | ureq::Error::HostNotFound
        | ureq::Error::Tls(_)
        | ureq::Error::Rustls(_)
        | ureq::Error::LargeResponseHeader(..)
        | ureq::Error::TooManyRedirects => true,
        ureq::Error::Io(e) => matches!(
            e.kind(),
            std::io::ErrorKind::TimedOut
                | std::io::ErrorKind::NotFound
                | std::io::ErrorKind::AddrNotAvailable
                | std::io::ErrorKind::NetworkUnreachable
                | std::io::ErrorKind::HostUnreachable
        ),
        _ => false,
    }
}

fn classify_read_error(err: &ureq::Error) -> BodyReadError {
    match err {
        ureq::Error::Timeout(_) => BodyReadError {
            message: "превышено время ожидания".to_string(),
            retryable: false,
        },
        ureq::Error::Io(io) if io.kind() == std::io::ErrorKind::TimedOut => BodyReadError {
            message: "превышено время ожидания".to_string(),
            retryable: false,
        },
        ureq::Error::BodyExceedsLimit(_) => BodyReadError {
            message: "ответ превышает допустимый размер".to_string(),
            retryable: false,
        },
        _ => BodyReadError {
            message: format!("ошибка чтения ответа: {}", err),
            retryable: true,
        },
    }
}

fn read_body(resp: &mut ureq::http::Response<ureq::Body>) -> Result<String, BodyReadError> {
    let bytes = resp
        .body_mut()
        .with_config()
        .limit(MAX_BODY_BYTES)
        .read_to_vec()
        .map_err(|e| classify_read_error(&e))?;
    Ok(String::from_utf8(bytes)
        .unwrap_or_else(|e| String::from_utf8_lossy(e.as_bytes()).into_owned()))
}

fn trim_bom_and_whitespace_in_place(s: &mut String, trim_end: bool) {
    let stripped = s.trim_start_matches('\u{feff}').trim_start();
    let start = s.len() - stripped.len();
    if start > 0 {
        s.drain(..start);
    }
    if trim_end {
        let end = s.trim_end().len();
        s.truncate(end);
    }
}

/// Validates that a JSON value is an array without materializing a `Value` DOM.
struct JsonArrayMarker;

impl<'de> Deserialize<'de> for JsonArrayMarker {
    fn deserialize<D: Deserializer<'de>>(deserializer: D) -> Result<Self, D::Error> {
        struct ArrayVisitor;
        impl<'de> Visitor<'de> for ArrayVisitor {
            type Value = JsonArrayMarker;

            fn expecting(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
                f.write_str("a JSON array")
            }

            fn visit_seq<A: SeqAccess<'de>>(self, mut seq: A) -> Result<Self::Value, A::Error> {
                while seq.next_element::<IgnoredAny>()?.is_some() {}
                Ok(JsonArrayMarker)
            }
        }
        deserializer.deserialize_seq(ArrayVisitor)
    }
}

#[derive(Deserialize)]
struct SchedulesProbe {
    #[allow(dead_code)]
    schedules: JsonArrayMarker,
}

#[derive(Deserialize)]
struct RelayErrorProbe {
    #[serde(default)]
    code: Option<Value>,
    #[serde(rename = "readableMessage", default)]
    readable_message: Option<Value>,
    #[serde(default)]
    name: Option<Value>,
    #[serde(default)]
    message: Option<Value>,
}

fn is_json_array(text: &str) -> bool {
    text.starts_with('[') && serde_json::from_str::<JsonArrayMarker>(text).is_ok()
}

fn is_schedules_wrapper(text: &str) -> bool {
    text.starts_with('{') && serde_json::from_str::<SchedulesProbe>(text).is_ok()
}

/// Validates that a direct response has the JSON shape expected for `path`:
/// queues, time-series and address directory endpoints are arrays; the active
/// schedule is an array (or an object with a `schedules` array) when
/// `expect_array` is false. Anything else triggers the relay fallback instead
/// of a `parse_error`.
fn is_expected_shape(path: &str, text: &str, expect_array: bool) -> bool {
    let t = text.trim_start_matches('\u{feff}').trim_start();
    if is_json_array(t) {
        return true;
    }
    !expect_array && path == PATH_SCHEDULE && is_schedules_wrapper(t)
}

fn parse_relay_status_code(code: i64) -> Option<u16> {
    if (100..=599).contains(&code) {
        Some(code as u16)
    } else {
        // Jina assertion errors use codes like 42206 (= 422 + suffix).
        let family = code / 100;
        (100..=599).contains(&family).then_some(family as u16)
    }
}

fn is_obvious_error_body(candidate: &str) -> bool {
    let head: String = candidate.chars().take(128).collect();
    let lower = head.trim_start().to_ascii_lowercase();
    if lower.starts_with("<!doctype html")
        || lower.starts_with("<html")
        || lower.starts_with("<head")
        || lower.starts_with("<body")
        || lower.starts_with("<title")
    {
        return true;
    }
    let first_line = lower.lines().next().unwrap_or("").trim();
    first_line == "404"
        || first_line == "not found"
        || first_line.starts_with("404 ")
        || first_line.starts_with("404:")
        || (lower.starts_with("404\n") && lower.contains("not found"))
        || (lower.starts_with("404\r\n") && lower.contains("not found"))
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
        ureq::Error::Tls(_) | ureq::Error::Rustls(_) => {
            "не удалось установить защищённое соединение".to_string()
        }
        ureq::Error::LargeResponseHeader(..) => "сервер вернул слишком большие заголовки".to_string(),
        ureq::Error::TooManyRedirects => "неожиданный редирект".to_string(),
        _ => "сетевая ошибка".to_string(),
    }
}

/// GET to the origin directly. Used first from every region.
fn direct_get(agent: &Agent, path: &str, expect_array: bool) -> Result<String, NetError> {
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
            let mut body = read_body(&mut resp).map_err(|e| {
                NetError::new(
                    "direct_bad_body",
                    format!("Сайт вернул некорректный ответ: {}.", e.message),
                    Some(status),
                    false,
                )
            })?;
            trim_bom_and_whitespace_in_place(&mut body, false);
            if is_expected_shape(path, &body, expect_array) {
                Ok(body)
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
/// are converted into typed [`NetError`]s. When `expect_array` is false, the
/// `{"schedules": [...]}` wrapper is also accepted.
fn extract_relay_json(mut body: String, expect_array: bool) -> Result<String, NetError> {
    trim_bom_and_whitespace_in_place(&mut body, true);
    if !body.starts_with('[') && !body.starts_with('{') {
        if let Some(pos) = body.find("Markdown Content:") {
            body.drain(..pos + "Markdown Content:".len());
            trim_bom_and_whitespace_in_place(&mut body, true);
        }
    }

    if body.starts_with('{') {
        if is_schedules_wrapper(&body) {
            if !expect_array {
                return Ok(body);
            }
            return Err(NetError::new(
                "relay_bad_response",
                "Резервный канал вернул неожиданный формат справочника адресов.",
                Some(200),
                false,
            ));
        }
        if let Ok(probe) = serde_json::from_str::<RelayErrorProbe>(&body) {
            let has_code = probe.code.is_some();
            let has_error_text = probe.readable_message.is_some()
                || probe.name.is_some()
                || probe.message.is_some();
            if has_code && has_error_text {
                let raw_code = probe.code.as_ref().and_then(|c| {
                    c.as_i64()
                        .or_else(|| c.as_str().and_then(|s| s.trim().parse::<i64>().ok()))
                });
                let status = raw_code.and_then(parse_relay_status_code);
                let readable = probe
                    .readable_message
                    .as_ref()
                    .and_then(|m| m.as_str())
                    .or_else(|| probe.message.as_ref().and_then(|m| m.as_str()))
                    .unwrap_or("резервный канал вернул ошибку");
                return Err(relay_error_from_code(status, readable));
            }
        }
    }

    if is_json_array(&body) {
        Ok(body)
    } else {
        // Covers HTML error pages, `404\nNOT FOUND`, truncated JSON, etc.
        let retryable = !is_obvious_error_body(&body);
        Err(NetError::new(
            "relay_bad_response",
            "Резервный канал вернул ответ неизвестного формата.",
            Some(200),
            retryable,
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

fn relay_read_error(status: u16, err: BodyReadError) -> NetError {
    NetError::new(
        "relay_unavailable",
        format!("Ошибка чтения ответа резервного канала: {}.", err.message),
        Some(status),
        err.retryable,
    )
}

/// One relay attempt via r.jina.ai (returns the raw upstream JSON body).
fn relay_get_once(agent: &Agent, path: &str, expect_array: bool) -> Result<String, NetError> {
    let url = format!("{}{}{}", RELAY_BASE, DIRECT_BASE, path);
    let result = agent
        .get(&url)
        .header("X-Return-Format", "text")
        .header("Accept", "*/*")
        .call();
    match result {
        Ok(mut resp) => {
            let status = resp.status().as_u16();
            let body = read_body(&mut resp).map_err(|e| relay_read_error(status, e))?;
            if (200..300).contains(&status) {
                extract_relay_json(body, expect_array)
            } else {
                let short: String = body.chars().take(160).collect();
                Err(relay_error_from_code(Some(status), short.trim()))
            }
        }
        Err(err) => {
            // Timeouts, DNS/reachability errors, TLS and redirect failures are
            // not worth retrying immediately.
            let retryable = !is_non_retryable_transport_error(&err);
            Err(NetError::new(
                "relay_unavailable",
                format!(
                    "Не удалось подключиться к резервному каналу: {}.",
                    transport_error_text(&err)
                ),
                None,
                retryable,
            ))
        }
    }
}

fn relay_get(agent: &Agent, path: &str, expect_array: bool) -> Result<String, NetError> {
    let first = relay_get_once(agent, path, expect_array);
    match first {
        Ok(body) => Ok(body),
        Err(err) if err.retryable => {
            // One gentle retry for transient 5xx/transport errors only; 429 is
            // never retried immediately (the per-minute quota needs to reset).
            std::thread::sleep(Duration::from_millis(900));
            relay_get_once(agent, path, expect_array)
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
    if cache.queues.is_empty()
        || !cache
            .queues
            .iter()
            .any(|q| q.queue_type == "sub" && q.type_id == 3)
        || cache.time_series.len() != SLOT_COUNT
    {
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

fn serialize_cached_reference(cache: &AppData) -> Option<(String, String, String, String)> {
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
    // Keep the GPV sub-queues plus any real "other"-type queues. Synthetic
    // unknown queues (type_id = 0) are dropped so the next build can report
    // them again instead of silently treating them as known catalog entries.
    let sub_list: Vec<_> = cache
        .queues
        .iter()
        .filter(|q| {
            (q.queue_type == "sub" && q.type_id == 3)
                || (q.queue_type == "other" && q.type_id > 0)
        })
        .collect();
    if !cache.queues.iter().any(|q| q.queue_type == "sub" && q.type_id == 3)
        || cache.time_series.len() != SLOT_COUNT
    {
        return None;
    }
    let city = serde_json::to_string(&city_list).ok()?;
    let district = serde_json::to_string(&district_list).ok()?;
    let sub = serde_json::to_string(&sub_list).ok()?;
    let timeseries = serde_json::to_string(&cache.time_series).ok()?;
    Some((city, district, sub, timeseries))
}

fn warm_bundle(
    schedule: String,
    transport: &str,
    cached: Option<&AppData>,
) -> Option<RawBundle> {
    let cache = cached.filter(|c| reference_is_fresh(c))?;
    let (city, district, sub, timeseries) = serialize_cached_reference(cache)?;
    Some(RawBundle {
        schedule,
        city,
        district,
        sub,
        timeseries,
        transport: transport.to_string(),
        reused_reference: true,
    })
}

/// Converts low-level relay errors into concise, user-facing explanations.
/// Technical details (DNS messages, TLS errors, status dumps) stay out of the UI.
fn failure_prefix(err: NetError) -> NetError {
    match err.code {
        "rate_limited" => err,
        "internal" => NetError::new(
            "internal",
            "Внутренняя ошибка при обработке данных. Повторите попытку позже.",
            None,
            false,
        ),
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
        parallel(&paths, move |p| direct_get(&ag, p, p != PATH_SCHEDULE))
    };
    let direct_schedule = direct_results
        .first()
        .and_then(|result| result.as_ref().ok())
        .cloned();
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

    // A fresh direct schedule is already useful even if one of the four
    // reference endpoints failed: combine it with a warm cached reference
    // instead of spending a relay request (and risking a 429 failure).
    if let Some(schedule) = direct_schedule {
        if let Some(bundle) = warm_bundle(schedule, "direct", cached) {
            return Ok(bundle);
        }
    }

    // 2. Relay with a warm cache: validate and serialize the cached reference
    // before spending a relay request on the active schedule.
    if let Some(cache) = cached.filter(|c| reference_is_fresh(c)) {
        if let Some((city, district, sub, timeseries)) = serialize_cached_reference(cache) {
            let schedule = relay_get(&relay_agent, PATH_SCHEDULE, false).map_err(failure_prefix)?;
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
    }

    // 3. Relay cold start: all five payloads in parallel.
    let relayed = {
        let ag = relay_agent.clone();
        parallel(&paths, move |p| relay_get(&ag, p, p != PATH_SCHEDULE))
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

fn validate_api_path(path: &str) -> bool {
    path.starts_with("/api/")
        && !path.contains("..")
        && !path.chars().any(|c| {
            c.is_control() || c.is_whitespace() || matches!(c, '@' | '\\' | '?' | '#')
        })
}

/// Fetches a single JSON array endpoint (used by the address directory).
/// Returns `(json_body, transport)` where transport is "direct" or "relay".
pub(crate) fn fetch_api_array(path: &str) -> Result<(String, String), NetError> {
    if !validate_api_path(path) {
        return Err(NetError::new(
            "bad_response",
            "Некорректный путь запроса к справочнику адресов.",
            None,
            false,
        ));
    }
    let direct_agent = new_direct_agent();
    let relay_agent = new_relay_agent();
    if let Ok(body) = direct_get(&direct_agent, path, true) {
        return Ok((body, "direct".to_string()));
    }
    match relay_get(&relay_agent, path, true) {
        Ok(body) => Ok((body, "relay".to_string())),
        Err(err) => Err(address_failure(err)),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::model::{QueueInfo, TimeSlot};
    use std::io;

    fn fresh_cache_with_queues(queues: Vec<QueueInfo>) -> AppData {
        AppData {
            schema_version: 1,
            source: "https://off.energy.mk.ua/".to_string(),
            fetched_at: Utc::now().to_rfc3339(),
            transport: "relay".to_string(),
            reference_fetched_at: Utc::now().to_rfc3339(),
            revision_at: None,
            today_kyiv: "2026-12-17".to_string(),
            timezone: "Europe/Kyiv".to_string(),
            queues,
            time_series: (0..SLOT_COUNT)
                .map(|i| TimeSlot {
                    id: i as i64 + 1,
                    start: "00:00".to_string(),
                    end: "00:30".to_string(),
                })
                .collect(),
            days: Vec::new(),
            warnings: Vec::new(),
        }
    }

    #[test]
    fn user_agent_tracks_cargo_pkg_version() {
        assert!(USER_AGENT.starts_with(&format!("EnergyMK/{} ", env!("CARGO_PKG_VERSION"))));
        assert_eq!(env!("CARGO_PKG_VERSION"), "1.3.0");
    }

    #[test]
    fn parse_relay_status_code_checks_range_before_casting() {
        assert_eq!(parse_relay_status_code(429), Some(429));
        assert_eq!(parse_relay_status_code(42206), Some(422));
        assert_eq!(parse_relay_status_code(6_593_600), None);
        assert_eq!(parse_relay_status_code(-6_513_600), None);
        assert_eq!(parse_relay_status_code(i64::MAX), None);
        assert_eq!(parse_relay_status_code(i64::MIN), None);
    }

    #[test]
    fn failure_prefix_preserves_internal_without_leaking_details() {
        let err = failure_prefix(NetError::new(
            "internal",
            "serde_json secret stack detail",
            None,
            false,
        ));
        assert_eq!(err.code, "internal");
        assert!(!err.retryable);
        assert!(!err.message.contains("serde_json"));
        assert!(!err.message.contains("secret"));
    }

    #[test]
    fn read_and_transport_error_retryability_is_classified_accurately() {
        assert!(!classify_read_error(&ureq::Error::Timeout(ureq::Timeout::RecvBody)).retryable);
        assert!(!classify_read_error(&ureq::Error::Io(io::Error::new(
            io::ErrorKind::TimedOut,
            "timed out"
        )))
        .retryable);
        assert!(!classify_read_error(&ureq::Error::BodyExceedsLimit(9_000_000)).retryable);
        assert!(classify_read_error(&ureq::Error::Io(io::Error::new(
            io::ErrorKind::ConnectionReset,
            "reset"
        )))
        .retryable);

        assert!(is_non_retryable_transport_error(&ureq::Error::HostNotFound));
        assert!(is_non_retryable_transport_error(&ureq::Error::Tls("bad cert")));
        let rustls_err = ureq::Error::Rustls(rustls::Error::General("bad cert".into()));
        assert!(is_non_retryable_transport_error(&rustls_err));
        assert_eq!(
            transport_error_text(&rustls_err),
            transport_error_text(&ureq::Error::Tls("bad cert"))
        );
        assert!(is_non_retryable_transport_error(&ureq::Error::TooManyRedirects));
        assert!(is_non_retryable_transport_error(&ureq::Error::BodyExceedsLimit(1)));
        assert!(is_non_retryable_transport_error(&ureq::Error::LargeResponseHeader(1, 2)));
        assert!(is_non_retryable_transport_error(&ureq::Error::Timeout(
            ureq::Timeout::Global
        )));
        for kind in [
            io::ErrorKind::TimedOut,
            io::ErrorKind::NotFound,
            io::ErrorKind::AddrNotAvailable,
            io::ErrorKind::NetworkUnreachable,
            io::ErrorKind::HostUnreachable,
        ] {
            assert!(is_non_retryable_transport_error(&ureq::Error::Io(
                io::Error::new(kind, "err")
            )));
        }
        assert!(!is_non_retryable_transport_error(&ureq::Error::ConnectionFailed));
        assert!(!is_non_retryable_transport_error(&ureq::Error::Io(
            io::Error::new(io::ErrorKind::ConnectionReset, "reset")
        )));
    }

    #[test]
    fn extract_relay_json_handles_error_objects_with_data_and_non_retryable_html_404() {
        // Error object with non-null `data` must still be recognized.
        let err = extract_relay_json(
            r#"{"code":422,"data":{"reason":"bad"},"message":"upstream failed"}"#.to_string(),
            false,
        )
        .unwrap_err();
        assert_eq!(err.code, "relay_bad_response");
        assert_eq!(err.http_status, Some(422));
        assert!(!err.retryable);

        // Error object with overflowing numeric code must not wrap into HTTP 400.
        let err = extract_relay_json(
            r#"{"code":6593600,"name":"Weird","message":"bad"}"#.to_string(),
            false,
        )
        .unwrap_err();
        assert_eq!(err.http_status, None);
        assert_eq!(err.code, "relay_unavailable");

        // Schedule wrapper accepted only when expect_array == false.
        let wrapped = r#"{"schedules":[]}"#.to_string();
        assert_eq!(extract_relay_json(wrapped.clone(), false).unwrap(), wrapped);
        let arr_err = extract_relay_json(wrapped, true).unwrap_err();
        assert_eq!(arr_err.code, "relay_bad_response");
        assert!(!arr_err.retryable);

        // Obvious 200-OK HTML and 404 bodies are non-retryable.
        for body in [
            "<!DOCTYPE html><html><body>blocked</body></html>",
            "<html><head></head></html>",
            "Title: 404\nURL Source: x\nMarkdown Content:\n404\nNOT FOUND",
            "404 Not Found",
        ] {
            let err = extract_relay_json(body.to_string(), true).unwrap_err();
            assert_eq!(err.code, "relay_bad_response");
            assert!(!err.retryable, "expected non-retryable for {:?}", body);
        }

        // Truncated JSON remains retryable.
        let err = extract_relay_json("[{\"id\":1".to_string(), true).unwrap_err();
        assert_eq!(err.code, "relay_bad_response");
        assert!(err.retryable);

        // BOM + markdown envelope trimmed properly in place.
        let ok = extract_relay_json(
            "\u{feff}Title: api\nMarkdown Content:\n  [1,2,3]  ".to_string(),
            true,
        )
        .unwrap();
        assert_eq!(ok, "[1,2,3]");
    }

    #[test]
    fn reference_is_fresh_requires_sub_queue_with_type_id_3() {
        let city_only = fresh_cache_with_queues(vec![QueueInfo {
            id: 1,
            name: "1".to_string(),
            type_id: 1,
            queue_type: "city".to_string(),
            enabled: false,
        }]);
        assert!(!reference_is_fresh(&city_only));
        assert!(serialize_cached_reference(&city_only).is_none());

        let mismatched_type = fresh_cache_with_queues(vec![QueueInfo {
            id: 2,
            name: "1.1".to_string(),
            type_id: 1,
            queue_type: "sub".to_string(),
            enabled: false,
        }]);
        assert!(!reference_is_fresh(&mismatched_type));
        assert!(serialize_cached_reference(&mismatched_type).is_none());

        let valid = fresh_cache_with_queues(vec![QueueInfo {
            id: 14,
            name: "1.1".to_string(),
            type_id: 3,
            queue_type: "sub".to_string(),
            enabled: true,
        }]);
        assert!(reference_is_fresh(&valid));
        assert!(serialize_cached_reference(&valid).is_some());
    }

    #[test]
    fn relay_read_errors_are_network_not_bad_response() {
        let timeout = relay_read_error(
            200,
            classify_read_error(&ureq::Error::Timeout(ureq::Timeout::RecvBody)),
        );
        assert_eq!(timeout.code, "relay_unavailable");
        assert!(!timeout.retryable);
        assert_eq!(failure_prefix(timeout.clone()).code, "network");
        assert_eq!(address_failure(timeout).code, "network");

        let too_large = relay_read_error(
            200,
            classify_read_error(&ureq::Error::BodyExceedsLimit(9_000_000)),
        );
        assert_eq!(too_large.code, "relay_unavailable");
        assert!(!too_large.retryable);
        assert_eq!(failure_prefix(too_large).code, "network");
    }

    #[test]
    fn warm_bundle_uses_direct_schedule_and_preserves_other_queues() {
        let valid = fresh_cache_with_queues(vec![
            QueueInfo {
                id: 14,
                name: "1.1".to_string(),
                type_id: 3,
                queue_type: "sub".to_string(),
                enabled: true,
            },
            QueueInfo {
                id: 50,
                name: "NewType".to_string(),
                type_id: 4,
                queue_type: "other".to_string(),
                enabled: true,
            },
        ]);
        let bundle = warm_bundle("[]".to_string(), "direct", Some(&valid))
            .expect("fresh cache plus direct schedule must build a warm bundle");
        assert_eq!(bundle.schedule, "[]");
        assert_eq!(bundle.transport, "direct");
        assert!(bundle.reused_reference);
        assert!(bundle.sub.contains("NewType"), "other queue must survive warm cache: {}", bundle.sub);

        let mut stale = valid.clone();
        stale.reference_fetched_at = "2000-01-01T00:00:00Z".to_string();
        assert!(warm_bundle("[]".to_string(), "direct", Some(&stale)).is_none());

        let city_only = fresh_cache_with_queues(vec![QueueInfo {
            id: 1,
            name: "1".to_string(),
            type_id: 1,
            queue_type: "city".to_string(),
            enabled: true,
        }]);
        assert!(warm_bundle("[]".to_string(), "direct", Some(&city_only)).is_none());
        assert!(warm_bundle("[]".to_string(), "direct", None).is_none());
    }

    #[test]
    fn warm_cache_roundtrip_preserves_partial_nonstandard_time_series_mapping() {
        use crate::domain::build_app_data;
        use chrono::TimeZone;

        let q3 = r#"[{"id":27,"name":"6.2","type_id":3,"enabled":1}]"#;
        let ts = r#"[{"id":5,"start":"00:00:00","end":"00:30:00"}]"#;
        let schedule = r#"[{"id":1,"from":"2026-12-16T22:00:00Z","series":[{"id":1,"outage_schedule_id":1,"time_series_id":5,"outage_queue_id":27,"type":"OFF"}]}]"#;
        let now = Utc.with_ymd_and_hms(2026, 12, 17, 9, 0, 0).unwrap();
        let first = build_app_data(schedule, "[]", "[]", q3, ts, "relay", now, None).unwrap();
        assert_eq!(first.time_series[0].id, 5);
        let first_statuses = &first
            .day("2026-12-17")
            .unwrap()
            .queues
            .iter()
            .find(|q| q.queue_id == 27)
            .unwrap()
            .statuses;
        assert_eq!(first_statuses[0], crate::model::Status::Off);
        assert!(first_statuses[1..].iter().all(|s| *s == crate::model::Status::On));

        let (city, district, sub, timeseries) =
            serialize_cached_reference(&first).expect("cache serializes");
        let second = build_app_data(
            schedule,
            &city,
            &district,
            &sub,
            &timeseries,
            "relay",
            now,
            Some(&first.fetched_at),
        )
        .unwrap();
        assert_eq!(second.time_series, first.time_series);
        let statuses = &second
            .day("2026-12-17")
            .unwrap()
            .queues
            .iter()
            .find(|q| q.queue_id == 27)
            .unwrap()
            .statuses;
        assert_eq!(statuses[0], crate::model::Status::Off);
        assert!(statuses[1..].iter().all(|s| *s == crate::model::Status::On));
    }

    #[test]
    fn validate_api_path_blocks_traversal_and_special_chars() {
        assert!(validate_api_path("/api/addr/filii"));
        assert!(validate_api_path("/api/addr/dom/42/outage-queue"));
        for bad in [
            "/other/api/addr/filii",
            "/api/addr/../secret",
            "/api/addr/filii?x=1",
            "/api/addr/filii#frag",
            "/api/addr/filii@evil",
            "/api/addr\\filii",
            "/api/addr/filii with space",
            "/api/addr/filii\nnewline",
        ] {
            assert!(!validate_api_path(bad), "expected reject for {:?}", bad);
        }
    }
}
