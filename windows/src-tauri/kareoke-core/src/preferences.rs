use crate::models::{LibrarySortDirection, LibrarySortField, LinkedFolder, PlaybackEndMode};
use parking_lot::Mutex;
use serde::{Deserialize, Serialize};
use std::fs;
use std::path::{Path, PathBuf};

fn default_theme() -> String {
    "forest".to_string()
}

fn default_appearance() -> String {
    "system".to_string()
}

fn default_language() -> String {
    "zh-Hans".to_string()
}

fn default_true() -> bool {
    true
}

fn default_sidebar_width() -> f64 {
    304.0
}

fn default_half_mic() -> f64 {
    0.30
}

fn default_model_id() -> String {
    "ht-demucs".to_string()
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AppPreferences {
    #[serde(default = "default_theme")]
    pub theme: String,
    #[serde(default = "default_appearance")]
    pub appearance: String,
    #[serde(default = "default_language")]
    pub language: String,
    #[serde(default = "default_true")]
    pub sidebar_visible: bool,
    #[serde(default = "default_sidebar_width")]
    pub sidebar_width: f64,
    #[serde(default)]
    pub auto_accompaniment: bool,
    #[serde(default = "default_model_id")]
    pub selected_accompaniment_model_id: String,
    #[serde(default)]
    pub playback_end_mode: PlaybackEndMode,
    #[serde(default)]
    pub sort_field: LibrarySortField,
    #[serde(default)]
    pub sort_direction: LibrarySortDirection,
    #[serde(default)]
    pub linked_folders: Vec<LinkedFolder>,
    #[serde(default)]
    pub last_song: Option<String>,
    #[serde(default = "default_true")]
    pub show_romaji: bool,
    #[serde(default = "default_half_mic")]
    pub half_mic: f64,
}

impl Default for AppPreferences {
    fn default() -> Self {
        Self {
            theme: default_theme(),
            appearance: default_appearance(),
            language: default_language(),
            sidebar_visible: true,
            sidebar_width: 304.0,
            auto_accompaniment: false,
            selected_accompaniment_model_id: default_model_id(),
            playback_end_mode: PlaybackEndMode::Stop,
            sort_field: LibrarySortField::Imported,
            sort_direction: LibrarySortDirection::Descending,
            linked_folders: Vec::new(),
            last_song: None,
            show_romaji: true,
            half_mic: 0.30,
        }
    }
}

pub struct PreferencesStore {
    path: PathBuf,
    data: Mutex<AppPreferences>,
    write_lock: Mutex<()>,
}

impl PreferencesStore {
    pub fn load(path: &Path) -> Self {
        let loaded = fs::read(path)
            .ok()
            .and_then(|bytes| serde_json::from_slice::<AppPreferences>(&bytes).ok())
            .unwrap_or_default();
        Self {
            path: path.to_path_buf(),
            data: Mutex::new(loaded),
            write_lock: Mutex::new(()),
        }
    }

    pub fn snapshot(&self) -> AppPreferences {
        self.data.lock().clone()
    }

    pub fn update<F>(&self, f: F) -> AppPreferences
    where
        F: FnOnce(&mut AppPreferences),
    {
        let mut guard = self.data.lock();
        f(&mut guard);
        let cloned = guard.clone();
        drop(guard);
        let _write_guard = self.write_lock.lock();
        let _ = write_atomic_json(&self.path, &cloned);
        cloned
    }
}

fn write_atomic_json<T: Serialize>(dest: &Path, value: &T) -> std::io::Result<()> {
    if let Some(parent) = dest.parent() {
        fs::create_dir_all(parent)?;
    }
    let file_name = dest
        .file_name()
        .and_then(|n| n.to_str())
        .unwrap_or("Preferences.json");
    let tmp = dest.with_file_name(format!("{file_name}.{}.part", uuid::Uuid::new_v4()));
    let bytes = serde_json::to_vec_pretty(value)
        .map_err(|e| std::io::Error::new(std::io::ErrorKind::Other, e))?;
    if let Err(e) = fs::write(&tmp, &bytes) {
        let _ = fs::remove_file(&tmp);
        return Err(e);
    }
    if dest.exists() {
        let _ = fs::remove_file(dest);
    }
    if let Err(e) = fs::rename(&tmp, dest) {
        let _ = fs::remove_file(&tmp);
        return Err(e);
    }
    Ok(())
}
