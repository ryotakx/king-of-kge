use serde::{Deserialize, Serialize};
use thiserror::Error;

#[derive(Debug, Error)]
#[error("{message}")]
pub struct LibraryError {
    pub message: String,
    pub is_lyrics_conflict: bool,
}

impl LibraryError {
    pub fn new(message: impl Into<String>) -> Self {
        Self {
            message: message.into(),
            is_lyrics_conflict: false,
        }
    }

    pub fn lyrics_conflict(message: impl Into<String>) -> Self {
        Self {
            message: message.into(),
            is_lyrics_conflict: true,
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct Lyrics {
    pub raw: String,
    pub normalized: String,
    #[serde(default)]
    pub offset: i64,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct LyricLine {
    pub time: Option<i64>,
    pub text: String,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct RomajiToken {
    pub surface: String,
    pub reading: String,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct RomajiAssets {
    pub lines: std::collections::BTreeMap<String, String>,
    pub aligned: std::collections::BTreeMap<String, Vec<Vec<String>>>,
}

impl RomajiAssets {
    pub fn is_empty(&self) -> bool {
        self.lines.is_empty() && self.aligned.is_empty()
    }

    pub fn tokens(&self, line: &str) -> Option<Vec<RomajiToken>> {
        let pairs = self.aligned.get(line)?;
        if pairs.is_empty() {
            return None;
        }
        let mut out = Vec::with_capacity(pairs.len());
        let mut reconstructed = String::new();
        for pair in pairs {
            if pair.len() != 2 {
                return None;
            }
            let surface = &pair[0];
            let reading = &pair[1];
            if surface.is_empty() {
                return None;
            }
            reconstructed.push_str(surface);
            out.push(RomajiToken {
                surface: surface.clone(),
                reading: reading.clone(),
            });
        }
        if reconstructed == line {
            Some(out)
        } else {
            None
        }
    }

    pub fn line_reading(&self, line: &str) -> Option<&str> {
        self.lines
            .get(line)
            .map(String::as_str)
            .filter(|s| !s.is_empty())
    }
}

fn default_speed() -> f64 {
    1.0
}

fn default_lead() -> f64 {
    1.0
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct Practice {
    #[serde(default)]
    pub position: u64,
    #[serde(default)]
    pub pitch: f64,
    #[serde(default = "default_speed")]
    pub speed: f64,
    #[serde(default)]
    pub mix: f64,
    #[serde(default)]
    pub vocal_solo: bool,
    #[serde(default)]
    pub enabled: bool,
    #[serde(default)]
    pub a: u64,
    #[serde(default)]
    pub b: u64,
    #[serde(default = "default_lead")]
    pub lead: f64,
    #[serde(default)]
    pub gap: f64,
    #[serde(default)]
    pub rounds: u32,
}

impl Default for Practice {
    fn default() -> Self {
        Self {
            position: 0,
            pitch: 0.0,
            speed: 1.0,
            mix: 0.0,
            vocal_solo: false,
            enabled: false,
            a: 0,
            b: 0,
            lead: 1.0,
            gap: 0.0,
            rounds: 0,
        }
    }
}

impl Practice {
    pub fn start_frame(&self, rate: u32) -> u64 {
        let lead_frames = (self.lead * (rate.max(1) as f64)).round().max(0.0) as u64;
        self.a.saturating_sub(lead_frames)
    }
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct Song {
    pub id: String,
    #[serde(default)]
    pub frame_hash: Option<String>,
    pub ext: String,
    pub frames: u64,
    pub rate: u32,
    pub channels: u32,
    pub bytes: u64,
    pub imported: f64, // Unix seconds (compatible with Date JSON timestamp / ISO)
    pub title: String,
    pub artist: String,
    #[serde(default)]
    pub lyrics: Option<Lyrics>,
    #[serde(default)]
    pub accompaniment: Option<String>,
    #[serde(default)]
    pub accompaniment_source: Option<String>,
    #[serde(default)]
    pub practice: Practice,
}

impl Song {
    pub fn duration_sec(&self) -> f64 {
        (self.frames as f64) / (self.rate.max(1) as f64)
    }

    pub fn source_key(&self) -> String {
        match &self.frame_hash {
            Some(fh) => format!("flac:{fh}"),
            None => self.id.clone(),
        }
    }
}

#[derive(Debug, Clone)]
pub struct PlayableSong {
    pub song: Song,
    pub audio: std::path::PathBuf,
    pub accompaniment: Option<std::path::PathBuf>,
}

#[derive(Debug, Clone, Copy, Serialize, Deserialize, PartialEq, Eq, Default)]
#[serde(rename_all = "camelCase")]
pub enum PlaybackEndMode {
    #[default]
    Stop,
    RepeatOne,
    Sequence,
}

impl PlaybackEndMode {
    pub fn next(self) -> Self {
        match self {
            Self::Stop => Self::RepeatOne,
            Self::RepeatOne => Self::Sequence,
            Self::Sequence => Self::Stop,
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq, Default)]
#[serde(rename_all = "camelCase")]
pub enum LibrarySortField {
    #[default]
    Imported,
    Title,
    Artist,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq, Default)]
#[serde(rename_all = "camelCase")]
pub enum LibrarySortDirection {
    #[default]
    Descending,
    Ascending,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct LinkedFolder {
    pub id: String,
    pub name: String,
    pub path: String,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct ImportCandidate {
    pub audio: String,
    pub lyrics: Option<String>,
    pub accompaniment: Option<String>,
    pub ambiguous: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct ImportItem {
    pub candidate: ImportCandidate,
    pub supplements_existing: bool,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct ImportCheck {
    pub items: Vec<ImportItem>,
    pub duplicates: usize,
    pub in_library: usize,
    pub unavailable: Vec<String>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct ImportResult {
    pub added: usize,
    pub reused: usize,
    pub details: Vec<String>,
    pub imported_song_ids: Vec<String>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct LibraryStorage {
    pub track_count: usize,
    pub original: u64,
    pub accompaniment: u64,
    pub cache: u64,
    pub total: u64,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum KeepAwakeReason {
    PracticePlayback,
    DeviceTransfer,
}

#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct KeepAwakeState {
    reasons: std::collections::HashSet<KeepAwakeReason>,
}

impl KeepAwakeState {
    pub fn is_active(&self) -> bool {
        !self.reasons.is_empty()
    }

    pub fn set(&mut self, reason: KeepAwakeReason, active: bool) -> bool {
        if active {
            self.reasons.insert(reason);
        } else {
            self.reasons.remove(&reason);
        }
        self.is_active()
    }
}
