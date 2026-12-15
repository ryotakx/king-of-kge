use crate::import_files::sha256_file;
use crate::models::LibraryError;
use crate::preferences::PreferencesStore;
use crate::updater::{is_trusted_github_url, parse_sha256_sum};
use futures_util::StreamExt;
use parking_lot::Mutex;
use reqwest::Client;
use serde::{Deserialize, Serialize};
use std::collections::HashMap;
use std::fs::{self, File};
use std::future::Future;
use std::io::Write;
use std::path::{Path, PathBuf};
use std::pin::Pin;
use std::sync::Arc;
use std::time::{Duration, Instant};
use tokio::sync::watch;

pub const MODELS_RELEASE_TAG: &str = "models-v1";
pub const MODELS_RELEASE_BASE_URL: &str =
    "https://github.com/ryotakx/king-of-kge/releases/download/models-v1";
pub const HT_PINNED_SHA256: &str =
    "d05c269d0178d2a72ad484b10b11dd370193fc923201c3b27a99f848745db70a";

#[derive(Debug, Clone, Copy, Serialize, Deserialize, PartialEq, Eq, Hash)]
pub enum AccompanimentModelId {
    #[serde(rename = "ht-demucs")]
    HtDemucs,
    #[serde(rename = "mel-band-roformer-kim")]
    MelBandRoformerKim,
}

impl AccompanimentModelId {
    pub fn as_str(self) -> &'static str {
        match self {
            Self::HtDemucs => "ht-demucs",
            Self::MelBandRoformerKim => "mel-band-roformer-kim",
        }
    }

    pub fn normalize(raw: &str) -> String {
        let trimmed = raw.trim().to_ascii_lowercase();
        if trimmed.is_empty() {
            return String::new();
        }
        if matches!(
            trimmed.as_str(),
            "ht-demucs" | "htdemucs" | "htdemucs-v1" | "htdemucs-v2" | "ht"
        ) || trimmed.contains("demucs")
        {
            return Self::HtDemucs.as_str().to_string();
        }
        if matches!(trimmed.as_str(), "mel-band-roformer-kim" | "kim")
            || trimmed.contains("roformer")
        {
            return Self::MelBandRoformerKim.as_str().to_string();
        }
        trimmed
    }

    pub fn resolve(raw: &str) -> Option<Self> {
        let norm = Self::normalize(raw);
        if norm == Self::HtDemucs.as_str() {
            Some(Self::HtDemucs)
        } else if norm == Self::MelBandRoformerKim.as_str() {
            Some(Self::MelBandRoformerKim)
        } else {
            None
        }
    }
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct AccompanimentModelSpec {
    pub id: AccompanimentModelId,
    pub asset_file_name: &'static str,
    pub local_file_name: &'static str,
    pub release_tag: &'static str,
    pub download_url: String,
    pub sha256_sums_url: String,
    pub pinned_sha256: &'static str,
    pub approximate_bytes: u64,
    pub max_bytes: u64,
}

pub fn available_desktop_models() -> Vec<AccompanimentModelSpec> {
    vec![
        AccompanimentModelSpec {
            id: AccompanimentModelId::HtDemucs,
            asset_file_name: "ht-demucs-unified-v1.onnx",
            local_file_name: "ht-demucs-unified-v1.onnx",
            release_tag: MODELS_RELEASE_TAG,
            download_url: format!("{MODELS_RELEASE_BASE_URL}/ht-demucs-unified-v1.onnx"),
            sha256_sums_url: format!("{MODELS_RELEASE_BASE_URL}/SHA256SUMS.txt"),
            pinned_sha256: HT_PINNED_SHA256,
            approximate_bytes: 165_612_636,
            max_bytes: 400 * 1024 * 1024,
        },
        AccompanimentModelSpec {
            id: AccompanimentModelId::MelBandRoformerKim,
            asset_file_name: "mel-band-roformer-kim-unified-v1.onnx",
            local_file_name: "mel-band-roformer-kim-unified-v1.onnx",
            release_tag: MODELS_RELEASE_TAG,
            download_url: format!("{MODELS_RELEASE_BASE_URL}/mel-band-roformer-kim-unified-v1.onnx"),
            sha256_sums_url: format!("{MODELS_RELEASE_BASE_URL}/SHA256SUMS.txt"),
            pinned_sha256: "",
            approximate_bytes: 450 * 1024 * 1024,
            max_bytes: 1200 * 1024 * 1024,
        },
    ]
}

pub fn spec_for(id: AccompanimentModelId) -> AccompanimentModelSpec {
    available_desktop_models()
        .into_iter()
        .find(|s| s.id == id)
        .expect("desktop catalog includes both HT and Kim")
}

#[derive(Debug, Clone, Serialize, PartialEq)]
#[serde(tag = "kind", rename_all = "camelCase")]
pub enum ModelDownloadState {
    NotDownloaded,
    Downloading {
        progress: f64,
        written: u64,
        total: u64,
    },
    Verifying,
    Ready {
        bytes: u64,
    },
    Failed {
        error: String,
    },
}

impl ModelDownloadState {
    pub fn is_ready(&self) -> bool {
        matches!(self, Self::Ready { .. })
    }

    pub fn is_busy(&self) -> bool {
        matches!(self, Self::Downloading { .. } | Self::Verifying)
    }
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ModelManagerSnapshot {
    pub selected_model_id: AccompanimentModelId,
    pub models: Vec<ModelItemSnapshot>,
    pub active_ready: bool,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ModelItemSnapshot {
    pub spec: AccompanimentModelSpec,
    pub state: ModelDownloadState,
}

pub type BoxFuture<T> = Pin<Box<dyn Future<Output = T> + Send>>;

pub type FileDownloaderFn = Arc<
    dyn Fn(
            String,
            PathBuf,
            u64,
            u64,
            Arc<dyn Fn(u64, u64) + Send + Sync>,
            watch::Receiver<bool>,
        ) -> BoxFuture<Result<(), DownloadFailure>>
        + Send
        + Sync,
>;

pub type ShaSumsFetcherFn =
    Arc<dyn Fn(String) -> BoxFuture<Result<String, LibraryError>> + Send + Sync>;

#[derive(Debug)]
pub enum DownloadFailure {
    Cancelled,
    Error(String),
}

pub struct AccompanimentModelManager {
    models_directory: PathBuf,
    prefs: Arc<PreferencesStore>,
    runtime: Option<tokio::runtime::Handle>,
    selected_id: Mutex<AccompanimentModelId>,
    states: Mutex<HashMap<AccompanimentModelId, ModelDownloadState>>,
    cancels: Mutex<HashMap<AccompanimentModelId, watch::Sender<bool>>>,
    downloader: FileDownloaderFn,
    sha_fetcher: ShaSumsFetcherFn,
    on_change: Arc<dyn Fn() + Send + Sync>,
}

impl AccompanimentModelManager {
    pub fn new(
        models_directory: PathBuf,
        prefs: Arc<PreferencesStore>,
        on_change: Arc<dyn Fn() + Send + Sync>,
    ) -> Self {
        Self::with_backends(
            models_directory,
            prefs,
            Arc::new(default_download_file),
            Arc::new(default_fetch_sha_sums),
            on_change,
        )
    }

    pub fn with_backends(
        models_directory: PathBuf,
        prefs: Arc<PreferencesStore>,
        downloader: FileDownloaderFn,
        sha_fetcher: ShaSumsFetcherFn,
        on_change: Arc<dyn Fn() + Send + Sync>,
    ) -> Self {
        let _ = fs::create_dir_all(&models_directory);
        let initial_id = AccompanimentModelId::resolve(&prefs.snapshot().selected_accompaniment_model_id)
            .unwrap_or(AccompanimentModelId::HtDemucs);

        let mgr = Self {
            models_directory,
            prefs,
            runtime: None,
            selected_id: Mutex::new(initial_id),
            states: Mutex::new(HashMap::new()),
            cancels: Mutex::new(HashMap::new()),
            downloader,
            sha_fetcher,
            on_change,
        };
        mgr.refresh_states();
        mgr
    }

    pub fn with_runtime(mut self, handle: tokio::runtime::Handle) -> Self {
        self.runtime = Some(handle);
        self
    }

    pub fn models_directory(&self) -> &Path {
        &self.models_directory
    }

    pub fn selected_model_id(&self) -> AccompanimentModelId {
        *self.selected_id.lock()
    }

    pub fn select_model(&self, id: AccompanimentModelId) {
        *self.selected_id.lock() = id;
        self.prefs.update(|p| {
            p.selected_accompaniment_model_id = id.as_str().to_string();
        });
        (self.on_change)();
    }

    pub fn refresh_states(&self) {
        let mut states = self.states.lock();
        let cancels = self.cancels.lock();
        for spec in available_desktop_models() {
            if cancels.contains_key(&spec.id) {
                continue;
            }
            let path = self.models_directory.join(spec.local_file_name);
            let st = match fs::metadata(&path) {
                Ok(meta) if meta.is_file() && meta.len() > 0 => {
                    ModelDownloadState::Ready { bytes: meta.len() }
                }
                _ => ModelDownloadState::NotDownloaded,
            };
            states.insert(spec.id, st);
        }
    }

    pub fn active_ready_model(&self) -> Option<(AccompanimentModelSpec, PathBuf)> {
        let id = self.selected_model_id();
        let spec = spec_for(id);
        let path = self.models_directory.join(spec.local_file_name);
        let meta = fs::metadata(&path).ok()?;
        if meta.is_file() && meta.len() > 0 {
            Some((spec, path))
        } else {
            None
        }
    }

    pub fn has_any_ready_model(&self) -> bool {
        available_desktop_models().into_iter().any(|spec| {
            fs::metadata(self.models_directory.join(spec.local_file_name))
                .map(|m| m.is_file() && m.len() > 0)
                .unwrap_or(false)
        })
    }

    pub fn snapshot(&self) -> ModelManagerSnapshot {
        let selected = self.selected_model_id();
        let states = self.states.lock();
        let models = available_desktop_models()
            .into_iter()
            .map(|spec| {
                let state = states
                    .get(&spec.id)
                    .cloned()
                    .unwrap_or(ModelDownloadState::NotDownloaded);
                ModelItemSnapshot { spec, state }
            })
            .collect();
        let active_ready = states
            .get(&selected)
            .map(ModelDownloadState::is_ready)
            .unwrap_or(false);
        ModelManagerSnapshot {
            selected_model_id: selected,
            models,
            active_ready,
        }
    }

    pub fn cancel_download(&self, id: AccompanimentModelId) {
        if let Some(tx) = self.cancels.lock().get(&id) {
            let _ = tx.send(true);
        }
    }

    pub fn delete_model(&self, id: AccompanimentModelId) {
        self.cancel_download(id);
        let spec = spec_for(id);
        let dest = self.models_directory.join(spec.local_file_name);
        let part = self
            .models_directory
            .join(format!("{}.part", spec.local_file_name));
        let _ = fs::remove_file(dest);
        let _ = fs::remove_file(part);
        self.states.lock().insert(id, ModelDownloadState::NotDownloaded);
        (self.on_change)();
    }

    pub fn start_download(self: &Arc<Self>, id: AccompanimentModelId) {
        {
            let states = self.states.lock();
            if states
                .get(&id)
                .map(ModelDownloadState::is_busy)
                .unwrap_or(false)
            {
                return;
            }
        }
        let spec = spec_for(id);
        let (tx, rx) = watch::channel(false);
        if let Some(prev) = self.cancels.lock().insert(id, tx) {
            let _ = prev.send(true);
        }

        let handle = self
            .runtime
            .clone()
            .or_else(|| tokio::runtime::Handle::try_current().ok());
        let Some(handle) = handle else {
            self.cancels.lock().remove(&id);
            self.states.lock().insert(
                id,
                ModelDownloadState::Failed {
                    error: "Async runtime unavailable".to_string(),
                },
            );
            (self.on_change)();
            return;
        };

        let this = Arc::clone(self);
        handle.spawn(async move {
            this.run_download(spec, rx).await;
        });
    }

    pub async fn run_download_blocking(self: &Arc<Self>, id: AccompanimentModelId) {
        let spec = spec_for(id);
        let (tx, rx) = watch::channel(false);
        if let Some(prev) = self.cancels.lock().insert(id, tx) {
            let _ = prev.send(true);
        }
        self.run_download(spec, rx).await;
    }

    async fn run_download(
        self: &Arc<Self>,
        spec: AccompanimentModelSpec,
        cancel_rx: watch::Receiver<bool>,
    ) {
        let id = spec.id;
        let _ = fs::create_dir_all(&self.models_directory);
        let dest = self.models_directory.join(spec.local_file_name);
        let part = self
            .models_directory
            .join(format!("{}.part", spec.local_file_name));
        let had_existing_bytes = fs::metadata(&dest)
            .ok()
            .filter(|m| m.is_file() && m.len() > 0)
            .map(|m| m.len());

        self.states.lock().insert(
            id,
            ModelDownloadState::Downloading {
                progress: 0.0,
                written: 0,
                total: spec.approximate_bytes,
            },
        );
        (self.on_change)();

        let restore_or_fail = |err_opt: Option<String>| {
            let _ = fs::remove_file(&part);
            self.cancels.lock().remove(&id);
            let next_state = match (had_existing_bytes, err_opt) {
                (Some(bytes), _) => ModelDownloadState::Ready { bytes },
                (None, Some(error)) => ModelDownloadState::Failed { error },
                (None, None) => ModelDownloadState::NotDownloaded,
            };
            self.states.lock().insert(id, next_state);
            (self.on_change)();
        };

        if !is_trusted_github_url(&spec.download_url) {
            restore_or_fail(Some("Untrusted model download URL".to_string()));
            return;
        }
        let _ = fs::remove_file(&part);

        let this_progress = Arc::clone(self);
        let approx = spec.approximate_bytes;
        let progress_cb: Arc<dyn Fn(u64, u64) + Send + Sync> = Arc::new(move |written, total| {
            let denom = if total > 0 { total } else { approx };
            let frac = if denom > 0 {
                ((written as f64) / (denom as f64)).clamp(0.0, 1.0)
            } else {
                0.0
            };
            this_progress.states.lock().insert(
                id,
                ModelDownloadState::Downloading {
                    progress: frac,
                    written,
                    total: denom,
                },
            );
            (this_progress.on_change)();
        });

        match (self.downloader)(
            spec.download_url.clone(),
            part.clone(),
            spec.approximate_bytes,
            spec.max_bytes,
            progress_cb,
            cancel_rx.clone(),
        )
        .await
        {
            Ok(()) => {}
            Err(DownloadFailure::Cancelled) => {
                restore_or_fail(None);
                return;
            }
            Err(DownloadFailure::Error(msg)) => {
                restore_or_fail(Some(msg));
                return;
            }
        }

        if *cancel_rx.borrow() {
            restore_or_fail(None);
            return;
        }

        self.states.lock().insert(id, ModelDownloadState::Verifying);
        (self.on_change)();

        let expected = match resolve_expected_sha256(&spec, &self.sha_fetcher).await {
            Ok(hex) => hex,
            Err(e) => {
                restore_or_fail(Some(e.message));
                return;
            }
        };

        if *cancel_rx.borrow() {
            restore_or_fail(None);
            return;
        }

        let part_for_hash = part.clone();
        let actual_res = tokio::task::spawn_blocking(move || sha256_file(&part_for_hash, false)).await;
        let actual = match actual_res {
            Ok(Ok(hex)) => hex,
            Ok(Err(e)) => {
                restore_or_fail(Some(e.message));
                return;
            }
            Err(e) => {
                restore_or_fail(Some(format!("Verification failed: {e}")));
                return;
            }
        };

        if *cancel_rx.borrow() {
            restore_or_fail(None);
            return;
        }

        if !constant_time_eq_ascii(&actual.to_ascii_lowercase(), &expected.to_ascii_lowercase()) {
            restore_or_fail(Some(
                "Model SHA-256 verification failed; partial download removed".to_string(),
            ));
            return;
        }

        if dest.exists() {
            let _ = fs::remove_file(&dest);
        }
        if let Err(e) = fs::rename(&part, &dest) {
            restore_or_fail(Some(format!("Failed moving verified model into place: {e}")));
            return;
        }

        let final_size = fs::metadata(&dest)
            .map(|m| m.len())
            .unwrap_or(spec.approximate_bytes);
        self.cancels.lock().remove(&id);
        self.states
            .lock()
            .insert(id, ModelDownloadState::Ready { bytes: final_size });
        (self.on_change)();
    }
}

async fn resolve_expected_sha256(
    spec: &AccompanimentModelSpec,
    fetcher: &ShaSumsFetcherFn,
) -> Result<String, LibraryError> {
    let pinned = spec.pinned_sha256.trim().to_ascii_lowercase();
    if is_valid_sha256_hex(&pinned) {
        return Ok(pinned);
    }
    if !is_trusted_github_url(&spec.sha256_sums_url) {
        return Err(LibraryError::new("Untrusted SHA256SUMS URL"));
    }
    let sums = (fetcher)(spec.sha256_sums_url.clone()).await?;
    parse_sha256_sum(&sums, spec.asset_file_name)
        .ok_or_else(|| LibraryError::new("Model checksum not found in SHA256SUMS.txt"))
}

fn is_valid_sha256_hex(s: &str) -> bool {
    s.len() == 64 && s.bytes().all(|b| b.is_ascii_hexdigit())
}

fn constant_time_eq_ascii(a: &str, b: &str) -> bool {
    let ab = a.as_bytes();
    let bb = b.as_bytes();
    if ab.len() != bb.len() {
        return false;
    }
    let mut diff = 0u8;
    for (&x, &y) in ab.iter().zip(bb.iter()) {
        diff |= x ^ y;
    }
    diff == 0
}

fn default_fetch_sha_sums(url: String) -> BoxFuture<Result<String, LibraryError>> {
    Box::pin(async move {
        if !is_trusted_github_url(&url) {
            return Err(LibraryError::new("Untrusted URL"));
        }
        let client = Client::builder()
            .timeout(Duration::from_secs(20))
            .redirect(reqwest::redirect::Policy::custom(|attempt| {
                if attempt.previous().len() > 5 || !is_trusted_github_url(attempt.url().as_str())
                {
                    attempt.stop()
                } else {
                    attempt.follow()
                }
            }))
            .build()
            .map_err(|e| LibraryError::new(format!("HTTP error: {e}")))?;

        let resp = client
            .get(&url)
            .header("User-Agent", format!("KingOfKge/{}", env!("CARGO_PKG_VERSION")))
            .send()
            .await
            .map_err(|e| LibraryError::new(format!("Network error: {e}")))?;

        if !resp.status().is_success() || !is_trusted_github_url(resp.url().as_str()) {
            return Err(LibraryError::new("Model SHA-256 verification failed"));
        }
        let bytes = resp
            .bytes()
            .await
            .map_err(|e| LibraryError::new(format!("Network error: {e}")))?;
        if bytes.len() > 2 * 1024 * 1024 {
            return Err(LibraryError::new("SHA256SUMS response too large"));
        }
        String::from_utf8(bytes.to_vec())
            .map_err(|_| LibraryError::new("Invalid SHA256SUMS encoding"))
    })
}

fn default_download_file(
    url: String,
    dest: PathBuf,
    expected_total: u64,
    max_bytes: u64,
    on_progress: Arc<dyn Fn(u64, u64) + Send + Sync>,
    mut cancel_rx: watch::Receiver<bool>,
) -> BoxFuture<Result<(), DownloadFailure>> {
    Box::pin(async move {
        if !is_trusted_github_url(&url) {
            return Err(DownloadFailure::Error("Untrusted download URL".to_string()));
        }
        let client = Client::builder()
            .connect_timeout(Duration::from_secs(20))
            .timeout(Duration::from_secs(1800))
            .redirect(reqwest::redirect::Policy::custom(|attempt| {
                if attempt.previous().len() > 5 || !is_trusted_github_url(attempt.url().as_str())
                {
                    attempt.stop()
                } else {
                    attempt.follow()
                }
            }))
            .build()
            .map_err(|e| DownloadFailure::Error(format!("HTTP error: {e}")))?;

        let resp = client
            .get(&url)
            .header("User-Agent", format!("KingOfKge/{}", env!("CARGO_PKG_VERSION")))
            .send()
            .await
            .map_err(|e| DownloadFailure::Error(e.to_string()))?;

        if !is_trusted_github_url(resp.url().as_str()) {
            return Err(DownloadFailure::Error("Untrusted redirect target".to_string()));
        }
        if !resp.status().is_success() {
            return Err(DownloadFailure::Error(format!(
                "GitHub returned HTTP {}",
                resp.status().as_u16()
            )));
        }

        let total = resp.content_length().filter(|&n| n > 0).unwrap_or(expected_total);
        let mut file =
            File::create(&dest).map_err(|e| DownloadFailure::Error(format!("Storage error: {e}")))?;
        let mut written: u64 = 0;
        let mut last_notify = Instant::now();
        let mut stream = resp.bytes_stream();

        loop {
            let next_chunk = tokio::select! {
                _ = cancel_rx.changed() => {
                    if *cancel_rx.borrow() {
                        drop(file);
                        let _ = fs::remove_file(&dest);
                        return Err(DownloadFailure::Cancelled);
                    }
                    continue;
                }
                chunk = stream.next() => chunk,
            };

            let Some(chunk_res) = next_chunk else {
                break;
            };
            let chunk = chunk_res.map_err(|e| DownloadFailure::Error(e.to_string()))?;
            written += chunk.len() as u64;
            if written > max_bytes {
                drop(file);
                let _ = fs::remove_file(&dest);
                return Err(DownloadFailure::Error(
                    "Model file exceeds size limit".to_string(),
                ));
            }
            file.write_all(&chunk)
                .map_err(|e| DownloadFailure::Error(format!("Storage error: {e}")))?;
            if last_notify.elapsed() >= Duration::from_millis(120)
                || (total > 0 && written >= total)
            {
                last_notify = Instant::now();
                (on_progress)(written, total);
            }
        }
        file.flush()
            .and_then(|()| file.sync_all())
            .map_err(|e| DownloadFailure::Error(format!("Storage error: {e}")))?;
        Ok(())
    })
}
