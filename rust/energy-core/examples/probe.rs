//! Developer diagnostic: fetches live data via the same Rust core and prints a
//! short summary. Usage: `cargo run --example probe -- <cache_dir>`.

use energy_core::model::Envelope;
use energy_core::{compare, refresh};

fn main() {
    let dir = std::env::args()
        .nth(1)
        .unwrap_or_else(|| std::env::temp_dir().join("energy_mk_probe").to_string_lossy().to_string());
    let raw = refresh(&dir);
    match serde_json::from_str::<Envelope>(&raw) {
        Ok(env) => {
            println!(
                "ok={} transport={} from_cache={} error={:?}",
                env.ok, env.transport, env.from_cache, env.error
            );
            if let Some(data) = env.data {
                println!(
                    "fetched_at={} today_kyiv={} queues={} days={:?} revision={:?}",
                    data.fetched_at,
                    data.today_kyiv,
                    data.queues.len(),
                    data.days.iter().map(|d| (&d.date, d.has_schedule, d.schedule_ids.clone())).collect::<Vec<_>>(),
                    data.revision_at
                );
                if let Some(day) = data.days.iter().find(|d| d.has_schedule) {
                    let q62 = data.queues.iter().find(|q| q.name == "6.2").map(|q| q.id);
                    let q31 = data.queues.iter().find(|q| q.name == "3.1").map(|q| q.id);
                    let q61 = data.queues.iter().find(|q| q.name == "6.1").map(|q| q.id);
                    if let (Some(a), Some(b), Some(c)) = (q62, q31, q61) {
                        match compare::compare(&data, &[a, b, c], Some(&day.date), chrono::Utc::now()) {
                            Ok(res) => {
                                for s in &res.stats {
                                    println!(
                                        "  {}: on={}m off={}m probably={}m",
                                        s.queue_name, s.on_minutes, s.off_minutes, s.probably_minutes
                                    );
                                }
                                for p in &res.pairwise {
                                    println!(
                                        "  {} vs {}: verdict={} clearA={}m clearB={}m uncertain={}m commonOn={}m commonOff={}m",
                                        p.a_name, p.b_name, p.verdict, p.clear_a_minutes, p.clear_b_minutes, p.uncertain_minutes, p.common_on_minutes, p.common_off_minutes
                                    );
                                }
                                println!("  leaders: {:?}", res.leaders);
                                println!("  windows: {}", res.windows.len());
                            }
                            Err(e) => println!("compare error: {}", e),
                        }
                    }
                }
                for w in &data.warnings {
                    println!("  warning: {}", w);
                }
            }
        }
        Err(e) => println!("invalid envelope JSON: {} — raw head: {}", e, raw.chars().take(400).collect::<String>()),
    }
}
