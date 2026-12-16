pub mod audio_wasapi;
pub mod commands;

use crate::audio_wasapi::WasapiSinkFactory;
use kareoke_core::auto_lyrics::{AutoLyricsCoordinator, ManualFetchOutcome};
use kareoke_core::import_files::{pair_import_files, scan_folder};
use kareoke_core::library::TrackLibrary;
use kareoke_core::model_manager::AccompanimentModelManager;
use kareoke_core::model_manager::ModelManagerSnapshot;
use kareoke_core::models::{
    ImportCheck, KeepAwakeReason, LibrarySortDirection, LibrarySortField, LibraryStorage, Practice,
    RomajiAssets, Song,
};
use kareoke_core::pairing::{DeviceLinkDelegate, DeviceLinkManager, DeviceLinkSnapshot};
#[cfg(windows)]
use kareoke_core::platform::smtc::WindowsSmtc;
#[cfg(windows)]
use kareoke_core::platform::MediaCommandEvent;
use kareoke_core::platform::{AppDirectories, DisplaySleepInhibitor};
use kareoke_core::playback::{PlaybackCallbacks, PlaybackEngine, PlaybackSnapshot};
use kareoke_core::preferences::{AppPreferences, PreferencesStore};
use kareoke_core::updater::{
    check_for_updates as fetch_latest_release, download_and_verify_installer, ReleaseInfo,
    UpdaterState,
};
use parking_lot::Mutex;
use serde::{Deserialize, Serialize};
use std::collections::{HashMap, HashSet, VecDeque};
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Weak};
use tauri::{AppHandle, DragDropEvent, Emitter, Manager, WindowEvent};
use tokio::sync::watch;

pub const APP_VERSION: &str = env!("CARGO_PKG_VERSION");

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct AccompanimentQueueSnapshot {
    pub active_song_id: Option<String>,
    pub progress: f64,
    pub queued_song_ids: Vec<String>,
    pub failed: HashMap<String, String>,
}

impl Default for AccompanimentQueueSnapshot {
    fn default() -> Self {
        Self {
            active_song_id: None,
            progress: 0.0,
            queued_song_ids: Vec::new(),
            failed: HashMap::new(),
        }
    }
}

struct AccompanimentWorkerState {
    active_song_id: Option<String>,
    progress: f64,
    queued: VecDeque<String>,
    failed: HashMap<String, String>,
    cancel_flag: Option<Arc<AtomicBool>>,
    running: bool,
}

impl Default for AccompanimentWorkerState {
    fn default() -> Self {
        Self {
            active_song_id: None,
            progress: 0.0,
            queued: VecDeque::new(),
            failed: HashMap::new(),
            cancel_flag: None,
            running: false,
        }
    }
}

struct UpdaterInner {
    state: UpdaterState,
    available_info: Option<ReleaseInfo>,
    cancel_tx: Option<watch::Sender<bool>>,
}

impl Default for UpdaterInner {
    fn default() -> Self {
        Self {
            state: UpdaterState::Idle,
            available_info: None,
            cancel_tx: None,
        }
    }
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ToastPayload {
    pub key: Option<String>,
    pub message: Option<String>,
    pub params: HashMap<String, String>,
    pub tone: String,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct BootstrapState {
    pub app_version: String,
    pub models_dir: String,
    pub songs: Vec<Song>,
    pub storage: LibraryStorage,
    pub preferences: AppPreferences,
    pub playback: PlaybackSnapshot,
    pub active_romaji: RomajiAssets,
    pub models: ModelManagerSnapshot,
    pub accompaniment: AccompanimentQueueSnapshot,
    pub pairing: DeviceLinkSnapshot,
    pub updater: UpdaterState,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PreferencesPatch {
    pub theme: Option<String>,
    pub appearance: Option<String>,
    pub language: Option<String>,
    pub sidebar_visible: Option<bool>,
    pub sidebar_width: Option<f64>,
    pub auto_accompaniment: Option<bool>,
    pub sort_field: Option<LibrarySortField>,
    pub sort_direction: Option<LibrarySortDirection>,
    pub show_romaji: Option<bool>,
    pub half_mic: Option<f64>,
}

#[cfg(windows)]
type SmtcSlot = Mutex<Option<WindowsSmtc>>;
#[cfg(not(windows))]
type SmtcSlot = Mutex<Option<()>>;

struct PendingSelection {
    seq: u64,
    song_id: String,
    autoplay: bool,
}

pub struct AppState {
    pub app: AppHandle,
    pub dirs: AppDirectories,
    pub prefs: Arc<PreferencesStore>,
    pub library: Arc<TrackLibrary>,
    pub models: Arc<AccompanimentModelManager>,
    pub playback: Arc<PlaybackEngine>,
    pub pairing: Arc<DeviceLinkManager>,
    pub auto_lyrics: Arc<AutoLyricsCoordinator>,
    pub keep_awake: DisplaySleepInhibitor,
    smtc: SmtcSlot,
    accomp: Mutex<AccompanimentWorkerState>,
    updater: Mutex<UpdaterInner>,
    skip_auto_lyrics: Mutex<HashSet<String>>,
    selection_seq: AtomicU64,
    pending_selection: Mutex<Option<PendingSelection>>,
}

struct PlaybackBridge {
    state: Weak<AppState>,
}

impl PlaybackCallbacks for PlaybackBridge {
    fn on_state(&self, snapshot: PlaybackSnapshot) {
        if let Some(st) = self.state.upgrade() {
            let _ = st.app.emit("playback-changed", &snapshot);
            st.sync_smtc(&snapshot);
        }
    }

    fn on_skip_track(&self, delta: i32) {
        if let Some(st) = self.state.upgrade() {
            tauri::async_runtime::spawn(async move {
                let _ = st.skip_track_impl(delta, true).await;
            });
        }
    }

    fn on_track_completed(&self) {
        if let Some(st) = self.state.upgrade() {
            st.flush_current_practice();
        }
    }

    fn on_keep_awake_changed(&self, active: bool) {
        if let Some(st) = self.state.upgrade() {
            st.keep_awake
                .set_reason(KeepAwakeReason::PracticePlayback, active);
        }
    }
}

struct PairingBridge {
    state: Weak<AppState>,
}

impl DeviceLinkDelegate for PairingBridge {
    fn on_snapshot(&self, snap: DeviceLinkSnapshot) {
        if let Some(st) = self.state.upgrade() {
            let _ = st.app.emit("pairing-changed", &snap);
        }
    }

    fn on_transfer_state_changed(&self, transferring: bool) {
        if let Some(st) = self.state.upgrade() {
            st.keep_awake
                .set_reason(KeepAwakeReason::DeviceTransfer, transferring);
        }
    }

    fn on_library_updated(&self) {
        if let Some(st) = self.state.upgrade() {
            st.refresh_library_and_active_track();
        }
    }
}

impl AppState {
    pub fn initialize(app: AppHandle) -> Result<Arc<Self>, String> {
        kareoke_core::pairing::install_crypto_provider();
        let dirs = AppDirectories::resolve_default();
        std::fs::create_dir_all(&dirs.support_root)
            .map_err(|e| format!("Failed initializing app data folder: {e}"))?;
        let prefs = Arc::new(PreferencesStore::load(&dirs.preferences_file));
        let library = Arc::new(
            TrackLibrary::open(&dirs.support_root, &dirs.cache_root).map_err(|e| e.message)?,
        );
        let rt_handle = tauri::async_runtime::handle().inner().clone();

        let arc_state = Arc::new_cyclic(|weak: &Weak<AppState>| {
            let weak_models = Weak::clone(weak);
            let models = Arc::new(
                AccompanimentModelManager::new(
                    dirs.models_dir.clone(),
                    Arc::clone(&prefs),
                    Arc::new(move || {
                        if let Some(st) = weak_models.upgrade() {
                            st.handle_models_changed();
                        }
                    }),
                )
                .with_runtime(rt_handle.clone()),
            );

            if prefs.snapshot().auto_accompaniment && models.active_ready_model().is_none() {
                prefs.update(|p| {
                    p.auto_accompaniment = false;
                });
            }

            let playback = PlaybackEngine::new(
                Arc::clone(&prefs),
                Arc::new(WasapiSinkFactory),
                Arc::new(PlaybackBridge {
                    state: Weak::clone(weak),
                }),
            );
            let pairing = DeviceLinkManager::new_with_runtime(
                Arc::clone(&library),
                Arc::new(PairingBridge {
                    state: Weak::clone(weak),
                }),
                Some(rt_handle.clone()),
            );
            let auto_lyrics = Arc::new(AutoLyricsCoordinator::new());
            let keep_awake = DisplaySleepInhibitor::new();

            Self {
                app: app.clone(),
                dirs,
                prefs,
                library,
                models,
                playback,
                pairing,
                auto_lyrics,
                keep_awake,
                smtc: Mutex::new(None),
                accomp: Mutex::new(AccompanimentWorkerState::default()),
                updater: Mutex::new(UpdaterInner::default()),
                skip_auto_lyrics: Mutex::new(HashSet::new()),
                selection_seq: AtomicU64::new(0),
                pending_selection: Mutex::new(None),
            }
        });

        arc_state
            .playback
            .set_can_skip_tracks(arc_state.library.list().len() > 1);
        Ok(arc_state)
    }

    pub fn restore_last_song(self: &Arc<Self>) {
        let songs = self.sorted_songs();
        let target_id = self
            .prefs
            .snapshot()
            .last_song
            .filter(|id| songs.iter().any(|s| &s.id == id))
            .or_else(|| songs.first().map(|s| s.id.clone()));
        if let Some(id) = target_id {
            let st = Arc::clone(self);
            tauri::async_runtime::spawn(async move {
                let _ = st.select_song_impl(id, false).await;
            });
        }
        if self.prefs.snapshot().auto_accompaniment
            && self.models.active_ready_model().is_some()
        {
            let pending: Vec<String> = songs
                .into_iter()
                .filter(|s| s.accompaniment.is_none())
                .map(|s| s.id)
                .collect();
            if !pending.is_empty() {
                let _ = self.enqueue_accompaniment(pending);
            }
        }
    }

    #[cfg(windows)]
    pub fn attach_smtc(self: &Arc<Self>, window: &tauri::WebviewWindow) {
        use raw_window_handle::{HasWindowHandle, RawWindowHandle};
        let Ok(handle) = window.window_handle() else {
            return;
        };
        let RawWindowHandle::Win32(win32) = handle.as_raw() else {
            return;
        };
        let hwnd_raw = win32.hwnd.get() as isize;
        let weak = Arc::downgrade(self);
        let controls = WindowsSmtc::attach_to_hwnd(
            hwnd_raw,
            Arc::new(move |cmd| {
                let Some(st) = weak.upgrade() else {
                    return;
                };
                match cmd {
                    MediaCommandEvent::Play => {
                        if !st.playback.is_active() {
                            st.playback.toggle();
                        }
                    }
                    MediaCommandEvent::Pause => {
                        st.playback.pause();
                    }
                    MediaCommandEvent::Next => {
                        tauri::async_runtime::spawn(async move {
                            let _ = st.skip_track_impl(1, true).await;
                        });
                    }
                    MediaCommandEvent::Previous => {
                        tauri::async_runtime::spawn(async move {
                            let _ = st.skip_track_impl(-1, true).await;
                        });
                    }
                }
            }),
        );
        if let Some(smtc) = controls {
            *self.smtc.lock() = Some(smtc);
            let snap = self.playback.snapshot();
            self.sync_smtc(&snap);
        }
    }

    #[cfg(not(windows))]
    pub fn attach_smtc(self: &Arc<Self>, _window: &tauri::WebviewWindow) {}

    fn sync_smtc(&self, snapshot: &PlaybackSnapshot) {
        #[cfg(windows)]
        {
            let guard = self.smtc.lock();
            if let Some(ref smtc) = *guard {
                let track = self.playback.current_track();
                let title = track.as_ref().map(|t| t.song.title.as_str());
                let artist = track
                    .as_ref()
                    .map(|t| t.song.artist.as_str())
                    .filter(|s| !s.is_empty());
                smtc.update(
                    title,
                    artist,
                    snapshot.playing || snapshot.waiting,
                    snapshot.can_skip_tracks,
                );
            }
        }
        #[cfg(not(windows))]
        let _ = snapshot;
    }

    pub fn emit_toast_key(&self, key: &str, tone: &str) {
        let payload = ToastPayload {
            key: Some(key.to_string()),
            message: None,
            params: HashMap::new(),
            tone: tone.to_string(),
        };
        let _ = self.app.emit("toast", &payload);
    }

    pub fn emit_toast_key_params(&self, key: &str, params: HashMap<String, String>, tone: &str) {
        let payload = ToastPayload {
            key: Some(key.to_string()),
            message: None,
            params,
            tone: tone.to_string(),
        };
        let _ = self.app.emit("toast", &payload);
    }

    pub fn emit_toast_raw(&self, message: impl Into<String>, tone: &str) {
        let payload = ToastPayload {
            key: None,
            message: Some(message.into()),
            params: HashMap::new(),
            tone: tone.to_string(),
        };
        let _ = self.app.emit("toast", &payload);
    }

    pub fn sorted_songs(&self) -> Vec<Song> {
        let prefs = self.prefs.snapshot();
        let mut list = self.library.list();
        let ascending = prefs.sort_direction == LibrarySortDirection::Ascending;
        list.sort_by(|a, b| {
            let ord = match prefs.sort_field {
                LibrarySortField::Imported => a.imported.total_cmp(&b.imported),
                LibrarySortField::Title => a
                    .title
                    .to_lowercase()
                    .cmp(&b.title.to_lowercase())
                    .then_with(|| a.title.cmp(&b.title)),
                LibrarySortField::Artist => a
                    .artist
                    .to_lowercase()
                    .cmp(&b.artist.to_lowercase())
                    .then_with(|| a.title.to_lowercase().cmp(&b.title.to_lowercase())),
            };
            let directed = if ascending { ord } else { ord.reverse() };
            directed.then_with(|| a.id.cmp(&b.id))
        });
        list
    }

    pub fn emit_library_changed(&self) {
        let songs = self.sorted_songs();
        let storage = self.library.storage();
        self.playback.set_can_skip_tracks(songs.len() > 1);
        #[derive(Serialize)]
        #[serde(rename_all = "camelCase")]
        struct LibraryPayload {
            songs: Vec<Song>,
            storage: LibraryStorage,
        }
        let _ = self
            .app
            .emit("library-changed", &LibraryPayload { songs, storage });
    }

    pub fn emit_accompaniment_changed(&self) {
        let snap = self.accompaniment_snapshot();
        let _ = self.app.emit("accompaniment-changed", &snap);
    }

    pub fn emit_romaji_changed(&self, song_id: &str) {
        #[derive(Serialize)]
        #[serde(rename_all = "camelCase")]
        struct RomajiPayload<'a> {
            song_id: &'a str,
            romaji: RomajiAssets,
        }
        let romaji = self.library.romaji_assets(song_id);
        let _ = self
            .app
            .emit("romaji-changed", &RomajiPayload { song_id, romaji });
    }

    pub fn accompaniment_snapshot(&self) -> AccompanimentQueueSnapshot {
        let guard = self.accomp.lock();
        AccompanimentQueueSnapshot {
            active_song_id: guard.active_song_id.clone(),
            progress: guard.progress,
            queued_song_ids: guard.queued.iter().cloned().collect(),
            failed: guard.failed.clone(),
        }
    }

    pub fn bootstrap_state(&self) -> BootstrapState {
        let playback = self.playback.snapshot();
        let active_romaji = playback
            .song_id
            .as_deref()
            .map(|id| self.library.romaji_assets(id))
            .unwrap_or_default();
        BootstrapState {
            app_version: APP_VERSION.to_string(),
            models_dir: self.dirs.models_dir.to_string_lossy().to_string(),
            songs: self.sorted_songs(),
            storage: self.library.storage(),
            preferences: self.prefs.snapshot(),
            playback,
            active_romaji,
            models: self.models.snapshot(),
            accompaniment: self.accompaniment_snapshot(),
            pairing: self.pairing.snapshot(),
            updater: self.updater.lock().state.clone(),
        }
    }

    pub fn flush_current_practice(&self) {
        if let Some(track) = self.playback.current_track() {
            let snap = self.playback.snapshot();
            let mut practice: Practice = snap.practice;
            if track.accompaniment.as_ref().map_or(true, |p| !p.is_file()) {
                practice.mix = track.song.practice.mix;
                practice.vocal_solo = track.song.practice.vocal_solo;
            }
            let _ = self.library.save_practice(&track.song.id, practice);
        }
    }

    fn handle_models_changed(&self) {
        let snap = self.models.snapshot();
        if !snap.active_ready && self.prefs.snapshot().auto_accompaniment {
            let prefs = self.prefs.update(|p| {
                p.auto_accompaniment = false;
            });
            let _ = self.app.emit("preferences-changed", &prefs);
        }
        let _ = self.app.emit("models-changed", &snap);
    }

    pub fn refresh_library_and_active_track(self: &Arc<Self>) {
        if let Some(cur) = self.playback.current_track() {
            if self.library.song(&cur.song.id).is_some() {
                if let Ok(playable) = self.library.prepare(&cur.song.id) {
                    self.playback.refresh(playable);
                }
                self.emit_romaji_changed(&cur.song.id);
            } else {
                self.playback.clear();
            }
        }
        self.emit_library_changed();
    }

    pub async fn select_song_impl(
        self: &Arc<Self>,
        song_id: String,
        autoplay: bool,
    ) -> Result<(), String> {
        {
            let mut pending = self.pending_selection.lock();
            if let Some(ref mut cur) = *pending {
                if cur.song_id == song_id {
                    cur.autoplay = cur.autoplay || autoplay;
                    return Ok(());
                }
            }
            if pending.is_none()
                && self.playback.snapshot().song_id.as_deref() == Some(song_id.as_str())
            {
                if autoplay && !self.playback.is_active() {
                    drop(pending);
                    self.playback.toggle();
                }
                return Ok(());
            }
        }

        let seq = self.selection_seq.fetch_add(1, Ordering::AcqRel) + 1;
        {
            let mut pending = self.pending_selection.lock();
            *pending = Some(PendingSelection {
                seq,
                song_id: song_id.clone(),
                autoplay,
            });
        }

        self.playback.pause();
        self.flush_current_practice();

        let lib = Arc::clone(&self.library);
        let id_clone = song_id.clone();
        let prepare_res = tokio::task::spawn_blocking(move || lib.prepare(&id_clone))
            .await
            .map_err(|e| format!("Failed preparing track: {e}"))
            .and_then(|r| r.map_err(|e| e.message));

        let playable = match prepare_res {
            Ok(p) => p,
            Err(err) => {
                let mut pending = self.pending_selection.lock();
                if pending.as_ref().map(|p| p.seq) == Some(seq) {
                    *pending = None;
                }
                return Err(err);
            }
        };

        let should_play = {
            let mut pending = self.pending_selection.lock();
            if pending.as_ref().map(|p| p.seq) != Some(seq) {
                return Ok(());
            }
            pending.take().map(|p| p.autoplay).unwrap_or(autoplay)
        };

        let prefs = self.prefs.update(|p| {
            p.last_song = Some(song_id.clone());
        });
        let _ = self.app.emit("preferences-changed", &prefs);

        let needs_enrich = playable.song.lyrics.is_none()
            || (!self.library.has_any_romaji(&song_id)
                && kareoke_core::lyrics::JapaneseDetector::is_japanese_lyrics(
                    playable
                        .song
                        .lyrics
                        .as_ref()
                        .map(|l| l.normalized.as_str())
                        .unwrap_or(""),
                ));
        let skip_auto = self.skip_auto_lyrics.lock().contains(&song_id);

        self.playback.load(playable, false);
        if should_play && !self.playback.is_active() {
            self.playback.toggle();
        }
        self.emit_romaji_changed(&song_id);

        if needs_enrich && !skip_auto {
            self.enqueue_auto_lyrics(vec![song_id]);
        }
        Ok(())
    }

    pub async fn skip_track_impl(
        self: &Arc<Self>,
        delta: i32,
        autoplay: bool,
    ) -> Result<(), String> {
        let songs = self.sorted_songs();
        if songs.len() <= 1 {
            return Ok(());
        }
        let current_id = self.playback.snapshot().song_id;
        let next_idx = match current_id.and_then(|cid| songs.iter().position(|s| s.id == cid)) {
            Some(idx) => {
                let len = songs.len() as isize;
                ((idx as isize + delta as isize).rem_euclid(len)) as usize
            }
            None => 0,
        };
        let target_id = songs[next_idx].id.clone();
        self.select_song_impl(target_id, autoplay).await
    }

    pub fn enqueue_auto_lyrics(self: &Arc<Self>, song_ids: Vec<String>) {
        if song_ids.is_empty() {
            return;
        }
        let coord = Arc::clone(&self.auto_lyrics);
        let lib = Arc::clone(&self.library);
        let this = Arc::clone(self);
        tauri::async_runtime::spawn(async move {
            coord
                .enqueue_auto(song_ids, lib, move |id, _lyrics_added, romaji_added| {
                    this.emit_library_changed();
                    if this.playback.snapshot().song_id.as_deref() == Some(id.as_str()) {
                        if let Ok(playable) = this.library.prepare(&id) {
                            this.playback.refresh(playable);
                        }
                        if romaji_added {
                            this.emit_romaji_changed(&id);
                        }
                    }
                })
                .await;
        });
    }

    pub fn resolve_onnxruntime_path(&self) -> Result<PathBuf, String> {
        let mut candidates = Vec::new();
        if let Ok(exe) = std::env::current_exe() {
            if let Some(dir) = exe.parent() {
                candidates.push(dir.join("onnxruntime.dll"));
                candidates.push(dir.join("resources").join("onnxruntime.dll"));
            }
        }
        if let Ok(res_dir) = self.app.path().resource_dir() {
            candidates.push(res_dir.join("onnxruntime.dll"));
            candidates.push(res_dir.join("resources").join("onnxruntime.dll"));
        }
        if let Ok(cwd) = std::env::current_dir() {
            candidates.push(cwd.join("src-tauri").join("resources").join("onnxruntime.dll"));
            candidates.push(cwd.join("resources").join("onnxruntime.dll"));
        }
        for c in candidates {
            if c.is_file() {
                return Ok(c);
            }
        }
        Err("Missing onnxruntime.dll runtime library".to_string())
    }

    pub fn enqueue_accompaniment(self: &Arc<Self>, song_ids: Vec<String>) -> Result<(), String> {
        if self.models.active_ready_model().is_none() {
            self.emit_toast_key("toast.model_required", "warning");
            return Err("Accompaniment model not downloaded".to_string());
        }
        let mut added_any = false;
        let should_spawn;
        {
            let mut st = self.accomp.lock();
            for id in song_ids {
                let Some(song) = self.library.song(&id) else {
                    continue;
                };
                if song.accompaniment.is_some() {
                    st.failed.remove(&id);
                    continue;
                }
                if st.active_song_id.as_deref() == Some(id.as_str())
                    || st.queued.iter().any(|q| q == &id)
                {
                    continue;
                }
                st.failed.remove(&id);
                st.queued.push_back(id);
                added_any = true;
            }
            should_spawn = !st.running && !st.queued.is_empty();
            if should_spawn {
                st.running = true;
            }
        }
        if added_any || should_spawn {
            self.emit_accompaniment_changed();
        }
        if should_spawn {
            let this = Arc::clone(self);
            tauri::async_runtime::spawn(async move {
                this.run_accompaniment_worker().await;
            });
        }
        Ok(())
    }

    pub fn cancel_accompaniment_for(&self, song_id: &str) {
        let mut st = self.accomp.lock();
        if st.active_song_id.as_deref() == Some(song_id) {
            if let Some(ref flag) = st.cancel_flag {
                flag.store(true, Ordering::Release);
            }
        }
        st.queued.retain(|q| q != song_id);
        drop(st);
        self.emit_accompaniment_changed();
    }

    async fn run_accompaniment_worker(self: &Arc<Self>) {
        loop {
            let next_job = {
                let mut st = self.accomp.lock();
                match st.queued.pop_front() {
                    Some(id) => {
                        let flag = Arc::new(AtomicBool::new(false));
                        st.active_song_id = Some(id.clone());
                        st.progress = 0.0;
                        st.cancel_flag = Some(Arc::clone(&flag));
                        Some((id, flag))
                    }
                    None => {
                        st.active_song_id = None;
                        st.progress = 0.0;
                        st.cancel_flag = None;
                        st.running = false;
                        None
                    }
                }
            };
            self.emit_accompaniment_changed();

            let Some((song_id, cancel_flag)) = next_job else {
                break;
            };

            let Some((model_spec, model_path)) = self.models.active_ready_model() else {
                let mut st = self.accomp.lock();
                st.queued.clear();
                st.failed.insert(song_id, "Model not downloaded".to_string());
                st.active_song_id = None;
                st.cancel_flag = None;
                st.running = false;
                drop(st);
                self.emit_accompaniment_changed();
                self.emit_toast_key("toast.model_required", "warning");
                break;
            };

            let runtime_res = self.resolve_onnxruntime_path();
            let result = match runtime_res {
                Err(err) => Err(err),
                Ok(runtime_path) => {
                    let lib = Arc::clone(&self.library);
                    let id_inner = song_id.clone();
                    let model_id = model_spec.id.as_str().to_string();
                    let flag_clone = Arc::clone(&cancel_flag);
                    let app_clone = Arc::clone(self);
                    let mut last_emit = std::time::Instant::now()
                        .checked_sub(std::time::Duration::from_secs(1))
                        .unwrap_or_else(std::time::Instant::now);

                    tokio::task::spawn_blocking(move || {
                        lib.generate_accompaniment_blocking(
                            &id_inner,
                            &runtime_path,
                            &model_path,
                            &model_id,
                            flag_clone,
                            |frac| {
                                let now = std::time::Instant::now();
                                if now.duration_since(last_emit).as_millis() >= 80 {
                                    last_emit = now;
                                    {
                                        let mut st = app_clone.accomp.lock();
                                        st.progress = frac;
                                    }
                                    app_clone.emit_accompaniment_changed();
                                }
                            },
                        )
                        .map_err(|e| e.message)
                    })
                    .await
                    .map_err(|e| format!("Separation worker failed: {e}"))
                    .and_then(|r| r)
                }
            };

            let was_cancelled = cancel_flag.load(Ordering::Acquire);
            {
                let mut st = self.accomp.lock();
                match &result {
                    Ok(()) => {
                        st.failed.remove(&song_id);
                    }
                    Err(msg) => {
                        if !was_cancelled {
                            st.failed.insert(song_id.clone(), msg.clone());
                        }
                    }
                }
                st.active_song_id = None;
                st.progress = 0.0;
                st.cancel_flag = None;
            }

            if result.is_ok() {
                if self.playback.snapshot().song_id.as_deref() == Some(song_id.as_str()) {
                    if let Ok(playable) = self.library.prepare(&song_id) {
                        self.playback.refresh(playable);
                    }
                }
                self.emit_library_changed();
            } else if !was_cancelled {
                self.emit_library_changed();
            }
            self.emit_accompaniment_changed();
        }
    }

    pub fn check_dropped_paths(&self, paths: Vec<PathBuf>) -> ImportCheck {
        let mut all_files = Vec::new();
        let mut unavailable = Vec::new();
        for p in paths {
            if p.is_dir() {
                match scan_folder(&p) {
                    Ok((cands, mut unav)) => {
                        for c in cands {
                            all_files.push(PathBuf::from(c.audio));
                            if let Some(l) = c.lyrics {
                                all_files.push(PathBuf::from(l));
                            }
                            if let Some(a) = c.accompaniment {
                                all_files.push(PathBuf::from(a));
                            }
                        }
                        unavailable.append(&mut unav);
                    }
                    Err(e) => {
                        unavailable.push(format!("{} — {}", p.display(), e.message));
                    }
                }
            } else if p.is_file() {
                all_files.push(p);
            }
        }
        let candidates = pair_import_files(&all_files);
        self.library.check(candidates, unavailable)
    }

    pub async fn fetch_manual_lyrics_impl(self: &Arc<Self>, song_id: String) -> ManualFetchOutcome {
        let coord = Arc::clone(&self.auto_lyrics);
        let lib = Arc::clone(&self.library);
        let outcome = coord.fetch_manual(&song_id, lib.as_ref()).await;
        match outcome {
            ManualFetchOutcome::LyricsAndRomajiAdded | ManualFetchOutcome::LyricsAdded | ManualFetchOutcome::RomajiAdded => {
                self.skip_auto_lyrics.lock().remove(&song_id);
                self.emit_library_changed();
                if self.playback.snapshot().song_id.as_deref() == Some(song_id.as_str()) {
                    if let Ok(playable) = self.library.prepare(&song_id) {
                        self.playback.refresh(playable);
                    }
                    self.emit_romaji_changed(&song_id);
                }
            }
            _ => {}
        }
        outcome
    }

    pub async fn check_updates_impl(self: &Arc<Self>) -> UpdaterState {
        {
            let mut guard = self.updater.lock();
            guard.state = UpdaterState::Checking;
            let _ = self.app.emit("updater-changed", &guard.state);
        }
        let res = fetch_latest_release(APP_VERSION).await;
        let next = match res {
            Ok(state) => {
                let mut guard = self.updater.lock();
                guard.available_info = match &state {
                    UpdaterState::Available { info } => Some(info.clone()),
                    _ => None,
                };
                guard.state = state.clone();
                state
            }
            Err(reason) => {
                let mut guard = self.updater.lock();
                let st = UpdaterState::Failed { reason };
                guard.state = st.clone();
                st
            }
        };
        let _ = self.app.emit("updater-changed", &next);
        next
    }

    pub fn download_update_impl(self: &Arc<Self>) {
        let info = {
            let mut guard = self.updater.lock();
            if matches!(
                guard.state,
                UpdaterState::Downloading { .. } | UpdaterState::Verifying { .. }
            ) {
                return;
            }
            let Some(info) = guard.available_info.clone() else {
                return;
            };
            let (tx, rx) = watch::channel(false);
            guard.cancel_tx = Some(tx);
            let st = UpdaterState::Downloading {
                info: info.clone(),
                progress: 0.0,
                written: 0,
                total: info.asset_size,
            };
            guard.state = st.clone();
            let _ = self.app.emit("updater-changed", &st);
            (info, rx)
        };

        let this = Arc::clone(self);
        tauri::async_runtime::spawn(async move {
            let (info, rx) = info;
            let app_cb = Arc::clone(&this);
            let res = download_and_verify_installer(
                &info,
                &this.dirs.cache_root,
                rx,
                Arc::new(move |st| {
                    {
                        let mut g = app_cb.updater.lock();
                        g.state = st.clone();
                    }
                    let _ = app_cb.app.emit("updater-changed", &st);
                }),
            )
            .await;

            let final_state = match res {
                Ok(path) => UpdaterState::Ready {
                    info,
                    installer_path: path.to_string_lossy().to_string(),
                },
                Err(reason) => UpdaterState::Failed { reason },
            };
            let mut guard = this.updater.lock();
            guard.cancel_tx = None;
            guard.state = final_state.clone();
            let _ = this.app.emit("updater-changed", &final_state);
        });
    }

    pub fn cancel_update_download_impl(&self) {
        let guard = self.updater.lock();
        if let Some(ref tx) = guard.cancel_tx {
            let _ = tx.send(true);
        }
    }
}

fn install_panic_log_hook() {
    let prev = std::panic::take_hook();
    std::panic::set_hook(Box::new(move |info| {
        let dirs = AppDirectories::resolve_default();
        let _ = std::fs::create_dir_all(&dirs.support_root);
        let log_path = dirs.support_root.join("last-crash.log");
        let ts = chrono::Utc::now().to_rfc3339();
        let location = info
            .location()
            .map(|l| format!("{}:{}:{}", l.file(), l.line(), l.column()))
            .unwrap_or_else(|| "unknown".to_string());
        let payload = if let Some(s) = info.payload().downcast_ref::<&str>() {
            (*s).to_string()
        } else if let Some(s) = info.payload().downcast_ref::<String>() {
            s.clone()
        } else {
            "non-string panic payload".to_string()
        };
        if let Ok(mut f) = std::fs::OpenOptions::new()
            .create(true)
            .append(true)
            .open(&log_path)
        {
            use std::io::Write;
            let _ = writeln!(f, "[{ts}] PANIC at {location}: {payload}");
        }
        prev(info);
    }));
}

pub fn run() {
    install_panic_log_hook();
    tauri::Builder::default()
        .plugin(tauri_plugin_dialog::init())
        .plugin(tauri_plugin_opener::init())
        .setup(|app| {
            let state = AppState::initialize(app.handle().clone())
                .map_err(|e| std::io::Error::new(std::io::ErrorKind::Other, e))?;
            if let Some(window) = app.get_webview_window("main") {
                state.attach_smtc(&window);
                let st_events = Arc::clone(&state);
                window.on_window_event(move |event| match event {
                    WindowEvent::CloseRequested { .. } => {
                        st_events.playback.pause();
                        st_events.flush_current_practice();
                        let st_stop = Arc::clone(&st_events);
                        tauri::async_runtime::spawn(async move {
                            st_stop.pairing.stop().await;
                        });
                    }
                    WindowEvent::DragDrop(DragDropEvent::Drop { paths, .. }) => {
                        let paths_clone = paths.clone();
                        let st_drop = Arc::clone(&st_events);
                        tauri::async_runtime::spawn(async move {
                            let st_inner = Arc::clone(&st_drop);
                            let res = tokio::task::spawn_blocking(move || {
                                st_inner.check_dropped_paths(paths_clone)
                            })
                            .await;
                            if let Ok(check) = res {
                                if check.items.is_empty()
                                    && check.duplicates == 0
                                    && check.in_library == 0
                                    && check.unavailable.is_empty()
                                {
                                    st_drop.emit_toast_key("toast.drop_empty", "info");
                                } else {
                                    let _ = st_drop.app.emit("dropped-import-check", &check);
                                }
                            }
                        });
                    }
                    _ => {}
                });
            }
            app.manage(Arc::clone(&state));
            state.restore_last_song();
            Ok(())
        })
        .invoke_handler(tauri::generate_handler![
            commands::get_bootstrap_state,
            commands::list_songs,
            commands::get_storage,
            commands::select_song,
            commands::skip_track,
            commands::check_import_paths,
            commands::check_import_folder,
            commands::confirm_import,
            commands::rename_song,
            commands::delete_song,
            commands::playback_toggle,
            commands::playback_pause,
            commands::playback_replay,
            commands::playback_seek,
            commands::playback_set_pitch,
            commands::playback_set_speed,
            commands::playback_set_mix,
            commands::playback_set_vocal_solo,
            commands::playback_set_end_mode,
            commands::playback_cycle_end_mode,
            commands::playback_set_range,
            commands::playback_update_markers,
            commands::playback_toggle_loop,
            commands::playback_configure_loop,
            commands::playback_disable_loop,
            commands::import_lyrics,
            commands::delete_lyrics,
            commands::change_lyrics_offset,
            commands::fetch_online_lyrics,
            commands::import_accompaniment,
            commands::generate_accompaniment,
            commands::cancel_accompaniment,
            commands::select_model,
            commands::download_model,
            commands::cancel_model_download,
            commands::delete_model,
            commands::update_preferences,
            commands::pairing_show,
            commands::pairing_hide,
            commands::pairing_send_library,
            commands::pairing_disconnect,
            commands::check_for_updates,
            commands::download_update,
            commands::cancel_update_download,
            commands::launch_update_installer,
            commands::open_models_folder,
        ])
        .run(tauri::generate_context!())
        .expect("error while running K歌之王");
}
