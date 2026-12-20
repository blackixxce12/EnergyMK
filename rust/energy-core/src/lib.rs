//! Energy MK core: networking (direct → relay fallback), parsing of the
//! off.energy.mk.ua API, caching, comparisons and JNI entry points.

#![allow(non_snake_case)]

pub mod addr;
pub mod cache;
pub mod compare;
pub mod domain;
pub mod model;
pub mod net;

use std::panic::{catch_unwind, AssertUnwindSafe};

use chrono::{DateTime, Utc};
use jni::errors::ThrowRuntimeExAndDefault;
use jni::objects::{JObject, JString};
use jni::EnvUnowned;

use crate::compare::CompareEnvelope;
use crate::model::Envelope;

pub const APP_VERSION: &str = env!("CARGO_PKG_VERSION");

/// Downloads fresh data from the site (direct first, relay fallback), builds
/// the canonical model and writes it to the on-disk cache. On failure, returns
/// the last cached snapshot (if any) together with an explanatory error.
pub fn refresh(cache_dir: &str) -> String {
    let cached = cache::load_cache_opt(cache_dir);
    match net::fetch_bundle(cached.as_ref()) {
        Ok(bundle) => {
            let now = Utc::now();
            let reference_override: Option<String> = if bundle.reused_reference {
                cached.as_ref().map(|c| {
                    if c.reference_fetched_at.trim().is_empty() {
                        c.fetched_at.clone()
                    } else {
                        c.reference_fetched_at.clone()
                    }
                })
            } else {
                None
            };
            match domain::build_app_data(
                &bundle.schedule,
                &bundle.city,
                &bundle.district,
                &bundle.sub,
                &bundle.timeseries,
                &bundle.transport,
                now,
                reference_override.as_deref(),
            ) {
                Ok(data) => {
                    // A cache write failure must not hide fresh data from the user.
                    let _ = cache::save_cache(cache_dir, &data);
                    cache::to_json(&Envelope::ok(data, &bundle.transport))
                }
                Err(e) => cache::envelope_with_cache(
                    "parse_error",
                    format!("Не удалось разобрать данные сайта: {}.", e),
                    cache_dir,
                ),
            }
        }
        Err(err) => {
            let code = match err.code {
                "rate_limited" => "rate_limited",
                "bad_response" | "relay_bad_response" | "direct_not_json" => "bad_response",
                "internal" => "internal",
                _ => "network",
            };
            cache::envelope_with_cache(code, err.message, cache_dir)
        }
    }
}

/// Loads the last successful snapshot from disk without touching the network.
pub fn load_cached(cache_dir: &str) -> String {
    match cache::load_cache(cache_dir) {
        Ok(data) => cache::to_json(&Envelope::from_cache(data)),
        Err(e) => cache::to_json(&Envelope::err("no_cache", e, None, false)),
    }
}

/// Compares queues using the last cached snapshot.
pub fn compare_from_cache(
    cache_dir: &str,
    queue_ids_json: &str,
    date_key: &str,
    now_ms: i64,
) -> String {
    let ids: Vec<i64> = match serde_json::from_str(queue_ids_json) {
        Ok(v) => v,
        Err(e) => {
            return cache::to_json(&CompareEnvelope::err(
                "bad_request",
                format!("Некорректный список очередей для сравнения: {}.", e),
            ));
        }
    };
    let data = match cache::load_cache(cache_dir) {
        Ok(d) => d,
        Err(e) => return cache::to_json(&CompareEnvelope::err("no_cache", e)),
    };
    let now = if now_ms > 0 {
        DateTime::from_timestamp_millis(now_ms).unwrap_or_else(Utc::now)
    } else {
        Utc::now()
    };
    let date = date_key.trim();
    let date_opt = if date.is_empty() { None } else { Some(date) };
    match compare::compare(&data, &ids, date_opt, now) {
        Ok(result) => cache::to_json(&CompareEnvelope::ok(result)),
        Err(msg) => cache::to_json(&CompareEnvelope::err("bad_request", msg)),
    }
}

fn run_guarded<F: FnOnce() -> String + std::panic::UnwindSafe>(f: F) -> String {
    catch_unwind(AssertUnwindSafe(f))
        .unwrap_or_else(|_| cache::internal_error("непредвиденный сбой ядра приложения"))
}

// ---------------------------------------------------------------------------
// JNI entry points for ua.mk.energy.app.core.RustBridge (Kotlin object).
// ---------------------------------------------------------------------------

#[unsafe(no_mangle)]
pub extern "system" fn Java_ua_mk_energy_app_core_RustBridge_nativeRefresh<'local>(
    mut unowned_env: EnvUnowned<'local>,
    _this: JObject<'local>,
    cache_dir: JString<'local>,
) -> JString<'local> {
    let outcome = unowned_env.with_env(|env| -> Result<JString<'local>, jni::errors::Error> {
        let dir = cache_dir.try_to_string(env)?;
        let json = run_guarded(|| refresh(&dir));
        JString::from_str(env, json)
    });
    outcome.resolve::<ThrowRuntimeExAndDefault>()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_ua_mk_energy_app_core_RustBridge_nativeLoadCache<'local>(
    mut unowned_env: EnvUnowned<'local>,
    _this: JObject<'local>,
    cache_dir: JString<'local>,
) -> JString<'local> {
    let outcome = unowned_env.with_env(|env| -> Result<JString<'local>, jni::errors::Error> {
        let dir = cache_dir.try_to_string(env)?;
        let json = run_guarded(|| load_cached(&dir));
        JString::from_str(env, json)
    });
    outcome.resolve::<ThrowRuntimeExAndDefault>()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_ua_mk_energy_app_core_RustBridge_nativeCompare<'local>(
    mut unowned_env: EnvUnowned<'local>,
    _this: JObject<'local>,
    cache_dir: JString<'local>,
    queue_ids_json: JString<'local>,
    date_key: JString<'local>,
    now_ms: jni::sys::jlong,
) -> JString<'local> {
    let outcome = unowned_env.with_env(|env| -> Result<JString<'local>, jni::errors::Error> {
        let dir = cache_dir.try_to_string(env)?;
        let ids = queue_ids_json.try_to_string(env)?;
        let date = date_key.try_to_string(env)?;
        let json = run_guarded(|| compare_from_cache(&dir, &ids, &date, now_ms));
        JString::from_str(env, json)
    });
    outcome.resolve::<ThrowRuntimeExAndDefault>()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_ua_mk_energy_app_core_RustBridge_nativeAddrOptions<'local>(
    mut unowned_env: EnvUnowned<'local>,
    _this: JObject<'local>,
    cache_dir: JString<'local>,
    level: JString<'local>,
    parent_id: jni::sys::jlong,
) -> JString<'local> {
    let outcome = unowned_env.with_env(|env| -> Result<JString<'local>, jni::errors::Error> {
        let dir = cache_dir.try_to_string(env)?;
        let lvl = level.try_to_string(env)?;
        let json = run_guarded(|| addr::addr_options(&dir, &lvl, parent_id));
        JString::from_str(env, json)
    });
    outcome.resolve::<ThrowRuntimeExAndDefault>()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_ua_mk_energy_app_core_RustBridge_nativeAddrResolve<'local>(
    mut unowned_env: EnvUnowned<'local>,
    _this: JObject<'local>,
    cache_dir: JString<'local>,
    dom_id: jni::sys::jlong,
) -> JString<'local> {
    let outcome = unowned_env.with_env(|env| -> Result<JString<'local>, jni::errors::Error> {
        let dir = cache_dir.try_to_string(env)?;
        let json = run_guarded(|| addr::addr_resolve(&dir, dom_id));
        JString::from_str(env, json)
    });
    outcome.resolve::<ThrowRuntimeExAndDefault>()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_ua_mk_energy_app_core_RustBridge_nativeVersion<'local>(
    mut unowned_env: EnvUnowned<'local>,
    _this: JObject<'local>,
) -> JString<'local> {
    let outcome = unowned_env.with_env(|env| -> Result<JString<'local>, jni::errors::Error> {
        JString::from_str(env, APP_VERSION)
    });
    outcome.resolve::<ThrowRuntimeExAndDefault>()
}
