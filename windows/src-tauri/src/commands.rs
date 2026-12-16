use crate::{AppState, BootstrapState, PreferencesPatch};
use kareoke_core::auto_lyrics::ManualFetchOutcome;
use kareoke_core::import_files::pair_import_files;
use kareoke_core::model_manager::AccompanimentModelId;
use kareoke_core::models::{
    ImportCandidate, ImportCheck, ImportResult, LibraryStorage, PlaybackEndMode, Song,
};
use kareoke_core::preferences::AppPreferences;
use kareoke_core::updater::UpdaterState;
use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::Arc;
use tauri::{Emitter, State};
use tauri_plugin_opener::OpenerExt;

fn parse_model_id(raw: &str) -> Result<AccompanimentModelId, String> {
    AccompanimentModelId::resolve(raw).ok_or_else(|| format!("Unknown model id: {raw}"))
}

#[tauri::command]
pub fn get_bootstrap_state(state: State<'_, Arc<AppState>>) -> BootstrapState {
    state.bootstrap_state()
}

#[tauri::command]
pub fn list_songs(state: State<'_, Arc<AppState>>) -> Vec<Song> {
    state.sorted_songs()
}

#[tauri::command]
pub fn get_storage(state: State<'_, Arc<AppState>>) -> LibraryStorage {
    state.library.storage()
}

#[tauri::command]
pub async fn select_song(
    state: State<'_, Arc<AppState>>,
    song_id: String,
    autoplay: Option<bool>,
) -> Result<(), String> {
    state
        .inner()
        .select_song_impl(song_id, autoplay.unwrap_or(false))
        .await
}

#[tauri::command]
pub async fn skip_track(
    state: State<'_, Arc<AppState>>,
    delta: i32,
    autoplay: Option<bool>,
) -> Result<(), String> {
    state
        .inner()
        .skip_track_impl(delta, autoplay.unwrap_or(true))
        .await
}

#[tauri::command]
pub async fn check_import_paths(
    state: State<'_, Arc<AppState>>,
    paths: Vec<String>,
) -> Result<ImportCheck, String> {
    let st = Arc::clone(state.inner());
    tokio::task::spawn_blocking(move || {
        let pbufs: Vec<PathBuf> = paths.into_iter().map(PathBuf::from).collect();
        let any_dirs = pbufs.iter().any(|p| p.is_dir());
        if any_dirs {
            st.check_dropped_paths(pbufs)
        } else {
            let candidates = pair_import_files(&pbufs);
            st.library.check(candidates, Vec::new())
        }
    })
    .await
    .map_err(|e| format!("Failed checking files: {e}"))
}

#[tauri::command]
pub async fn check_import_folder(
    state: State<'_, Arc<AppState>>,
    folder: String,
) -> Result<ImportCheck, String> {
    let st = Arc::clone(state.inner());
    tokio::task::spawn_blocking(move || st.library.scan_directory(&PathBuf::from(folder)))
        .await
        .map_err(|e| format!("Failed scanning folder: {e}"))?
        .map_err(|e| e.message)
}

#[tauri::command]
pub async fn confirm_import(
    state: State<'_, Arc<AppState>>,
    candidates: Vec<ImportCandidate>,
) -> Result<ImportResult, String> {
    let st = Arc::clone(state.inner());
    let res = tokio::task::spawn_blocking(move || st.library.add(&candidates))
        .await
        .map_err(|e| format!("Import task failed: {e}"))?;

    let app_state = state.inner();
    app_state.refresh_library_and_active_track();

    if !res.imported_song_ids.is_empty() {
        app_state.enqueue_auto_lyrics(res.imported_song_ids.clone());
        if app_state.prefs.snapshot().auto_accompaniment
            && app_state.models.active_ready_model().is_some()
        {
            let _ = app_state.enqueue_accompaniment(res.imported_song_ids.clone());
        }
        if app_state.playback.snapshot().song_id.is_none() {
            let first = res.imported_song_ids[0].clone();
            let _ = app_state.select_song_impl(first, false).await;
        }
    }
    Ok(res)
}

#[tauri::command]
pub fn rename_song(
    state: State<'_, Arc<AppState>>,
    song_id: String,
    title: String,
    artist: String,
) -> Result<(), String> {
    state
        .library
        .rename(&song_id, &title, &artist)
        .map_err(|e| e.message)?;
    state.refresh_library_and_active_track();
    Ok(())
}

#[tauri::command]
pub fn delete_song(state: State<'_, Arc<AppState>>, song_id: String) -> Result<(), String> {
    state.cancel_accompaniment_for(&song_id);
    if state.playback.snapshot().song_id.as_deref() == Some(song_id.as_str()) {
        state.playback.clear();
    }
    state.library.remove(&song_id).map_err(|e| e.message)?;
    state.emit_library_changed();
    if state.playback.snapshot().song_id.is_none() {
        if let Some(first) = state.sorted_songs().first() {
            let first_id = first.id.clone();
            let st = Arc::clone(state.inner());
            tauri::async_runtime::spawn(async move {
                let _ = st.select_song_impl(first_id, false).await;
            });
        }
    }
    Ok(())
}

#[tauri::command]
pub fn playback_toggle(state: State<'_, Arc<AppState>>) {
    state.playback.toggle();
}

#[tauri::command]
pub fn playback_pause(state: State<'_, Arc<AppState>>) {
    state.playback.pause();
}

#[tauri::command]
pub fn playback_replay(state: State<'_, Arc<AppState>>) {
    state.playback.replay();
}

#[tauri::command]
pub fn playback_seek(state: State<'_, Arc<AppState>>, frame: u64) {
    state.playback.seek(frame);
}

#[tauri::command]
pub fn playback_set_pitch(state: State<'_, Arc<AppState>>, semitones: f64) {
    state.playback.pitch(semitones);
}

#[tauri::command]
pub fn playback_set_speed(state: State<'_, Arc<AppState>>, speed: f64) {
    state.playback.speed(speed);
}

#[tauri::command]
pub fn playback_set_mix(state: State<'_, Arc<AppState>>, mix: f64) {
    state.playback.set_mix(mix);
}

#[tauri::command]
pub fn playback_set_vocal_solo(state: State<'_, Arc<AppState>>, enabled: bool) {
    state.playback.set_vocal_solo(enabled);
}

#[tauri::command]
pub fn playback_set_end_mode(state: State<'_, Arc<AppState>>, mode: PlaybackEndMode) {
    state.playback.set_end_mode(mode);
    let _ = state.app.emit("preferences-changed", &state.prefs.snapshot());
}

#[tauri::command]
pub fn playback_cycle_end_mode(state: State<'_, Arc<AppState>>) -> PlaybackEndMode {
    let next = state.playback.cycle_end_mode();
    let _ = state.app.emit("preferences-changed", &state.prefs.snapshot());
    next
}

#[tauri::command]
pub fn playback_set_range(state: State<'_, Arc<AppState>>, a: u64, b: u64) -> bool {
    state.playback.set_range(a, b)
}

#[tauri::command]
pub fn playback_update_markers(state: State<'_, Arc<AppState>>, a: u64, b: u64) {
    state.playback.update_markers(a, b);
}

#[tauri::command]
pub fn playback_toggle_loop(state: State<'_, Arc<AppState>>) -> bool {
    state.playback.toggle_loop()
}

#[tauri::command]
pub fn playback_configure_loop(
    state: State<'_, Arc<AppState>>,
    pre_roll: f64,
    gap: f64,
    repeats: Option<u32>,
) {
    state
        .playback
        .configure_loop(pre_roll, gap, repeats.unwrap_or(0));
}

#[tauri::command]
pub fn playback_disable_loop(state: State<'_, Arc<AppState>>) {
    state.playback.disable_loop();
}

#[tauri::command]
pub fn import_lyrics(
    state: State<'_, Arc<AppState>>,
    song_id: String,
    path: String,
    replace: bool,
) -> Result<(), String> {
    state
        .library
        .import_lyrics(&PathBuf::from(path), &song_id, replace)
        .map_err(|e| {
            if e.is_lyrics_conflict {
                format!("LYRICS_CONFLICT:{}", e.message)
            } else {
                e.message
            }
        })?;
    state.skip_auto_lyrics.lock().remove(&song_id);
    state.refresh_library_and_active_track();
    state.enqueue_auto_lyrics(vec![song_id]);
    Ok(())
}

#[tauri::command]
pub fn delete_lyrics(state: State<'_, Arc<AppState>>, song_id: String) -> Result<(), String> {
    state.skip_auto_lyrics.lock().insert(song_id.clone());
    state.library.delete_lyrics(&song_id).map_err(|e| e.message)?;
    state.refresh_library_and_active_track();
    Ok(())
}

#[tauri::command]
pub fn change_lyrics_offset(
    state: State<'_, Arc<AppState>>,
    song_id: String,
    delta_ms: i32,
) -> Result<(), String> {
    state
        .library
        .change_lyrics_offset(&song_id, delta_ms as i64)
        .map_err(|e| e.message)?;
    state.refresh_library_and_active_track();
    Ok(())
}

#[tauri::command]
pub async fn fetch_online_lyrics(
    state: State<'_, Arc<AppState>>,
    song_id: String,
) -> Result<ManualFetchOutcome, String> {
    let outcome = state.inner().fetch_manual_lyrics_impl(song_id).await;
    Ok(outcome)
}

#[tauri::command]
pub async fn import_accompaniment(
    state: State<'_, Arc<AppState>>,
    song_id: String,
    path: String,
) -> Result<(), String> {
    let st = Arc::clone(state.inner());
    let sid = song_id.clone();
    tokio::task::spawn_blocking(move || {
        st.library
            .import_accompaniment(&PathBuf::from(path), &sid, None)
    })
    .await
    .map_err(|e| format!("Failed importing accompaniment: {e}"))?
    .map_err(|e| e.message)?;
    state.refresh_library_and_active_track();
    Ok(())
}

#[tauri::command]
pub fn generate_accompaniment(
    state: State<'_, Arc<AppState>>,
    song_id: String,
) -> Result<(), String> {
    state.inner().enqueue_accompaniment(vec![song_id])
}

#[tauri::command]
pub fn cancel_accompaniment(state: State<'_, Arc<AppState>>, song_id: String) {
    state.cancel_accompaniment_for(&song_id);
}

#[tauri::command]
pub fn select_model(state: State<'_, Arc<AppState>>, model_id: String) -> Result<(), String> {
    let id = parse_model_id(&model_id)?;
    state.models.select_model(id);
    Ok(())
}

#[tauri::command]
pub async fn download_model(state: State<'_, Arc<AppState>>, model_id: String) -> Result<(), String> {
    let id = parse_model_id(&model_id)?;
    state.models.start_download(id);
    Ok(())
}

#[tauri::command]
pub fn cancel_model_download(state: State<'_, Arc<AppState>>, model_id: String) -> Result<(), String> {
    let id = parse_model_id(&model_id)?;
    state.models.cancel_download(id);
    Ok(())
}

#[tauri::command]
pub fn delete_model(state: State<'_, Arc<AppState>>, model_id: String) -> Result<(), String> {
    let id = parse_model_id(&model_id)?;
    state.models.delete_model(id);
    Ok(())
}

#[tauri::command]
pub fn update_preferences(
    state: State<'_, Arc<AppState>>,
    patch: PreferencesPatch,
) -> AppPreferences {
    let has_ready_model = state.models.active_ready_model().is_some();
    let mut blocked_auto_accomp = false;
    let updated = state.prefs.update(|p| {
        if let Some(theme) = patch.theme {
            p.theme = theme;
        }
        if let Some(appearance) = patch.appearance {
            p.appearance = appearance;
        }
        if let Some(language) = patch.language {
            p.language = language;
        }
        if let Some(vis) = patch.sidebar_visible {
            p.sidebar_visible = vis;
        }
        if let Some(w) = patch.sidebar_width {
            p.sidebar_width = w.clamp(240.0, 420.0);
        }
        if let Some(auto_acc) = patch.auto_accompaniment {
            if auto_acc && !has_ready_model {
                p.auto_accompaniment = false;
                blocked_auto_accomp = true;
            } else {
                p.auto_accompaniment = auto_acc;
            }
        }
        if let Some(sf) = patch.sort_field {
            p.sort_field = sf;
        }
        if let Some(sd) = patch.sort_direction {
            p.sort_direction = sd;
        }
        if let Some(sr) = patch.show_romaji {
            p.show_romaji = sr;
        }
        if let Some(hm) = patch.half_mic {
            p.half_mic = hm.clamp(0.05, 0.80);
        }
    });

    if blocked_auto_accomp {
        state.emit_toast_key("toast.model_required", "warning");
    } else if updated.auto_accompaniment && has_ready_model {
        let missing: Vec<String> = state
            .sorted_songs()
            .into_iter()
            .filter(|s| s.accompaniment.is_none())
            .map(|s| s.id)
            .collect();
        if !missing.is_empty() {
            let _ = state.inner().enqueue_accompaniment(missing);
        }
    }

    let _ = state.app.emit("preferences-changed", &updated);
    state.emit_library_changed();
    updated
}

#[tauri::command]
pub async fn pairing_show(state: State<'_, Arc<AppState>>) -> Result<(), String> {
    state.pairing.show_pairing();
    Ok(())
}

#[tauri::command]
pub async fn pairing_hide(state: State<'_, Arc<AppState>>) -> Result<(), String> {
    state.pairing.hide_pairing();
    Ok(())
}

#[tauri::command]
pub fn pairing_send_library(state: State<'_, Arc<AppState>>) {
    state.pairing.send_library();
}

#[tauri::command]
pub fn pairing_disconnect(state: State<'_, Arc<AppState>>) {
    state.pairing.disconnect();
}

#[tauri::command]
pub async fn check_for_updates(state: State<'_, Arc<AppState>>) -> Result<UpdaterState, String> {
    Ok(state.inner().check_updates_impl().await)
}

#[tauri::command]
pub fn download_update(state: State<'_, Arc<AppState>>) {
    state.inner().download_update_impl();
}

#[tauri::command]
pub fn cancel_update_download(state: State<'_, Arc<AppState>>) {
    state.cancel_update_download_impl();
}

#[tauri::command]
pub fn launch_update_installer(state: State<'_, Arc<AppState>>) -> Result<(), String> {
    let installer = {
        let guard = state.updater.lock();
        match &guard.state {
            UpdaterState::Ready { installer_path, .. } => installer_path.clone(),
            _ => return Err("No downloaded update installer ready".to_string()),
        }
    };
    let path = PathBuf::from(&installer);
    if !path.is_file() {
        return Err("Update installer file missing".to_string());
    }
    #[cfg(windows)]
    {
        std::process::Command::new(&path)
            .spawn()
            .map_err(|e| format!("Unable to start installer: {e}"))?;
        Ok(())
    }
    #[cfg(not(windows))]
    {
        state
            .app
            .opener()
            .open_path(path.to_string_lossy().to_string(), None::<&str>)
            .map_err(|e| format!("Unable to open installer: {e}"))
    }
}

#[tauri::command]
pub fn open_models_folder(state: State<'_, Arc<AppState>>) -> Result<(), String> {
    std::fs::create_dir_all(&state.dirs.models_dir)
        .map_err(|e| format!("Unable to access models folder: {e}"))?;
    state
        .app
        .opener()
        .open_path(
            state.dirs.models_dir.to_string_lossy().to_string(),
            None::<&str>,
        )
        .map_err(|e| format!("Unable to open folder: {e}"))
}

#[allow(dead_code)]
fn _toast_params_helper() -> HashMap<String, String> {
    HashMap::new()
}
