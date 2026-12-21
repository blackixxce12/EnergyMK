//! Domain model shared by the Rust core and the Kotlin UI (via JSON).

use serde::{Deserialize, Serialize};

pub const SCHEMA_VERSION: u32 = 1;
pub const SOURCE_URL: &str = "https://off.energy.mk.ua/";
pub const TIMEZONE_NAME: &str = "Europe/Kyiv";
pub const SLOT_COUNT: usize = 48;
pub const SLOT_MINUTES: i64 = 30;

/// Official website statuses (see the legend at off.energy.mk.ua):
/// - `ON` / `ENABLE` — "Є світло" (green)
/// - `POSSIBLE_OUTAGE` — "Відключення можливе" (pale yellow)
/// - `PROBABLY_OFF` — "Заживлення/знеструмлення" (yellow)
/// - `OFF` — "Прогнозоване відключення" (pink)
/// - `SURE_OFF` — "Додаткове відключення" (red)
///
/// `PossibleOutage` and `ProbablyOff` stay distinct in the domain model even
/// though both belong to the aggregate `Probably` category used by analytics,
/// comparison and calendar grouping.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum Status {
    On,
    PossibleOutage,
    ProbablyOff,
    Off,
    SureOff,
}

impl Status {
    pub fn from_api(raw: &str) -> Option<Self> {
        match raw.trim().to_ascii_uppercase().as_str() {
            "ON" | "ENABLE" => Some(Status::On),
            "POSSIBLE_OUTAGE" => Some(Status::PossibleOutage),
            "PROBABLY_OFF" => Some(Status::ProbablyOff),
            "OFF" => Some(Status::Off),
            "SURE_OFF" => Some(Status::SureOff),
            _ => None,
        }
    }

    pub fn category(self) -> StatusCategory {
        match self {
            Status::On => StatusCategory::On,
            Status::Off | Status::SureOff => StatusCategory::Off,
            Status::PossibleOutage | Status::ProbablyOff => StatusCategory::Probably,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum StatusCategory {
    On,
    Off,
    Probably,
}

/// Merge two entries for the same queue/slot.
///
/// Mirrors the official website (`app.js` `initTable`): `SURE_OFF` is sticky and
/// is never overwritten by later entries; otherwise an incoming `POSSIBLE_OUTAGE`
/// does not replace an already-recorded status, while any other incoming status
/// replaces the previous one.
pub fn merge_status(existing: Option<Status>, incoming: Status) -> Status {
    match (existing, incoming) {
        (Some(Status::SureOff), _) => Status::SureOff,
        (Some(previous), Status::PossibleOutage) => previous,
        _ => incoming,
    }
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct QueueInfo {
    pub id: i64,
    pub name: String,
    pub type_id: i64,
    /// "sub" | "city" | "district" | "other"
    #[serde(rename = "type")]
    pub queue_type: String,
    pub enabled: bool,
}

impl QueueInfo {
    pub fn type_slug(type_id: i64) -> &'static str {
        match type_id {
            3 => "sub",
            1 => "city",
            2 => "district",
            _ => "other",
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct TimeSlot {
    pub id: i64,
    /// HH:MM (Kyiv local time)
    pub start: String,
    /// HH:MM (Kyiv local time)
    pub end: String,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct DayQueue {
    pub queue_id: i64,
    pub queue_name: String,
    /// Exactly 48 statuses, from 00:00 to 23:30 Kyiv time.
    pub statuses: Vec<Status>,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct DayData {
    /// YYYY-MM-DD (Kyiv local date)
    pub date: String,
    /// DD.MM.YYYY
    pub date_label: String,
    pub schedule_ids: Vec<i64>,
    /// False when the operator has not published any schedule for this date yet.
    pub has_schedule: bool,
    pub queues: Vec<DayQueue>,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct AppData {
    pub schema_version: u32,
    pub source: String,
    /// UTC instant when the data was fetched, RFC 3339.
    pub fetched_at: String,
    /// "direct" | "relay" — how the data was obtained from the network.
    pub transport: String,
    /// When queues + time series were last downloaded in full (RFC 3339).
    /// Warm refreshes reuse them and only re-download the schedule.
    #[serde(default)]
    pub reference_fetched_at: String,
    /// Latest `updated_at`/`created_at` among schedule entries (RFC 3339), if any.
    pub revision_at: Option<String>,
    /// YYYY-MM-DD in Kyiv at fetch time.
    pub today_kyiv: String,
    pub timezone: String,
    pub queues: Vec<QueueInfo>,
    pub time_series: Vec<TimeSlot>,
    pub days: Vec<DayData>,
    pub warnings: Vec<String>,
}

impl AppData {
    pub fn queue_by_name(&self, name: &str) -> Option<&QueueInfo> {
        self.queues.iter().find(|q| q.name == name)
    }

    pub fn day(&self, date: &str) -> Option<&DayData> {
        self.days.iter().find(|d| d.date == date)
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Envelope {
    pub ok: bool,
    pub data: Option<AppData>,
    /// "direct" | "relay" | "cache"
    pub transport: String,
    pub from_cache: bool,
    pub error: Option<String>,
    pub error_code: Option<String>,
}

impl Envelope {
    pub fn ok(data: AppData, transport: &str) -> Self {
        Envelope {
            ok: true,
            data: Some(data),
            transport: transport.to_string(),
            from_cache: false,
            error: None,
            error_code: None,
        }
    }

    pub fn from_cache(data: AppData) -> Self {
        Envelope {
            ok: true,
            data: Some(data),
            transport: "cache".to_string(),
            from_cache: true,
            error: None,
            error_code: None,
        }
    }

    pub fn err(
        code: &str,
        message: impl Into<String>,
        cached: Option<AppData>,
        from_cache: bool,
    ) -> Self {
        let has_cached = cached.is_some() && from_cache;
        let transport = if has_cached {
            "cache".to_string()
        } else {
            "none".to_string()
        };
        Envelope {
            ok: false,
            data: cached,
            transport,
            from_cache: has_cached,
            error: Some(message.into()),
            error_code: Some(code.to_string()),
        }
    }
}

// ---------------------------------------------------------------------------
// Raw API DTOs (off.energy.mk.ua)
// ---------------------------------------------------------------------------

/// Deserializes a missing or `null` field as `T::default()` while still
/// accepting a normal value. Used for `series: null`.
fn null_or_default<'de, D, T>(deserializer: D) -> Result<T, D::Error>
where
    D: serde::Deserializer<'de>,
    T: Default + Deserialize<'de>,
{
    Ok(Option::<T>::deserialize(deserializer)?.unwrap_or_default())
}

fn value_is_truthy(value: Option<&serde_json::Value>) -> bool {
    match value {
        Some(serde_json::Value::Bool(b)) => *b,
        Some(serde_json::Value::Number(n)) => n.as_i64().unwrap_or(0) != 0,
        Some(serde_json::Value::String(s)) => {
            let s = s.trim().to_ascii_lowercase();
            s == "1" || s == "true" || s == "yes"
        }
        _ => false,
    }
}

#[derive(Debug, Clone, Deserialize)]
pub struct RawQueue {
    pub id: i64,
    pub name: String,
    #[serde(default)]
    pub type_id: i64,
    #[serde(default)]
    pub enabled: Option<serde_json::Value>,
    #[serde(default)]
    pub deleted: Option<serde_json::Value>,
}

impl RawQueue {
    pub fn is_enabled(&self) -> bool {
        value_is_truthy(self.enabled.as_ref())
    }

    pub fn is_deleted(&self) -> bool {
        value_is_truthy(self.deleted.as_ref())
    }

    pub fn into_info(self) -> QueueInfo {
        let enabled = self.is_enabled();
        QueueInfo {
            id: self.id,
            name: self.name,
            type_id: self.type_id,
            queue_type: QueueInfo::type_slug(self.type_id).to_string(),
            enabled,
        }
    }
}

#[derive(Debug, Clone, Deserialize)]
pub struct RawTimeSeries {
    pub id: i64,
    pub start: String,
    pub end: String,
}

#[derive(Debug, Clone, Deserialize)]
pub struct RawEntry {
    #[serde(default)]
    pub id: Option<i64>,
    #[serde(default)]
    pub outage_schedule_id: Option<i64>,
    pub time_series_id: i64,
    pub outage_queue_id: i64,
    #[serde(default)]
    pub created_at: Option<String>,
    #[serde(default)]
    pub updated_at: Option<String>,
    /// A missing or `null` type is treated as an unknown status (→ OFF + warning)
    /// instead of failing the whole schedule.
    #[serde(rename = "type", default)]
    pub kind: Option<String>,
}

#[derive(Debug, Clone, Deserialize)]
pub struct RawSchedule {
    pub id: i64,
    pub from: String,
    #[serde(default)]
    pub to: Option<String>,
    #[serde(default, deserialize_with = "null_or_default")]
    pub series: Vec<RawEntry>,
}

#[derive(Debug, Clone, Deserialize)]
pub struct RawFilii {
    pub idfilial: i64,
    pub fullname: String,
}

#[derive(Debug, Clone, Deserialize)]
pub struct RawNs {
    pub idnaspunkt: i64,
    pub naznaspunkt: String,
}

#[derive(Debug, Clone, Deserialize)]
pub struct RawStreet {
    pub idstreet: i64,
    pub nazstreet: String,
}

#[derive(Debug, Clone, Deserialize)]
pub struct RawDom {
    pub iddom: i64,
    pub nazdom: String,
}

#[derive(Debug, Clone, Deserialize)]
pub struct RawOutageType {
    #[serde(default)]
    pub id: Option<i64>,
    #[serde(default)]
    pub name: Option<String>,
}

#[derive(Debug, Clone, Deserialize)]
pub struct RawOutageQueueLink {
    pub outage: RawQueue,
    #[serde(rename = "outageType", default)]
    pub outage_type: Option<RawOutageType>,
}
