use crate::audio_ffi::{
    run_onnx_separation, validate_companion, AudioEngineHandle, KWinAudioInfo,
};
use crate::auto_lyrics::LyricsStoreBackend;
use crate::db::SongDatabase;
use crate::flac_writer::StreamingFlacWriter;
use crate::import_files::{
    audio_tags, clean_artist, clean_tag, decode_compressed_to_wav, is_kim_accompaniment,
    scan_folder, sha256_bytes, sha256_file, sniff_audio_extension, MAX_SIDECAR_ACCOMP_BYTES,
    MAX_SIDECAR_LYRICS_BYTES,
};
use crate::lyrics::{parse_lyrics_text, read_lyrics_file, RomajiStore};
use crate::ncm::{decode_ncm, AUDIO_LIMIT_BYTES};
use crate::models::{
    ImportCandidate, ImportCheck, ImportItem, ImportResult, LibraryError, LibraryStorage,
    PlayableSong, Practice, RomajiAssets, Song,
};
use parking_lot::Mutex;
use serde::{Deserialize, Serialize};
use std::collections::{HashMap, HashSet};
use std::fs::{self, File};
use std::io::Read;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;
use std::time::{SystemTime, UNIX_EPOCH};

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct PeerAsset {
    pub sha: String,
    pub bytes: u64,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub offset: Option<i64>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub format: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub source: Option<String>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum PeerAssetKind {
    Audio,
    Lyrics,
    Accompaniment,
    Romaji,
}

impl PeerAssetKind {
    pub fn as_str(self) -> &'static str {
        match self {
            Self::Audio => "audio",
            Self::Lyrics => "lyrics",
            Self::Accompaniment => "accompaniment",
            Self::Romaji => "romaji",
        }
    }

    pub fn from_str(raw: &str) -> Option<Self> {
        match raw {
            "audio" => Some(Self::Audio),
            "lyrics" => Some(Self::Lyrics),
            "accompaniment" => Some(Self::Accompaniment),
            "romaji" => Some(Self::Romaji),
            _ => None,
        }
    }

    pub fn limit_bytes(self) -> u64 {
        match self {
            Self::Audio => 100 * 1024 * 1024,
            Self::Lyrics => 2 * 1024 * 1024,
            Self::Accompaniment => 300 * 1024 * 1024,
            Self::Romaji => 512 * 1024,
        }
    }
}

pub fn valid_sha256_hex(v: &str) -> bool {
    v.len() == 64 && v.bytes().all(|b| matches!(b, b'0'..=b'9' | b'a'..=b'f'))
}

impl PeerAsset {
    pub fn validate(&self, kind: PeerAssetKind) -> bool {
        valid_sha256_hex(&self.sha)
            && self.bytes >= 1
            && self.bytes <= kind.limit_bytes()
            && (kind != PeerAssetKind::Lyrics || (-30_000..=30_000).contains(&self.offset.unwrap_or(0)))
    }
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct PeerTrack {
    pub key: String,
    pub title: String,
    pub artist: String,
    pub format: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub frame_hash: Option<String>,
    pub rate: u32,
    pub channels: u32,
    pub frames: u64,
    pub audio: PeerAsset,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub lyrics: Option<PeerAsset>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub accompaniment: Option<PeerAsset>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub romaji: Option<PeerAsset>,
}

impl PeerTrack {
    pub fn is_valid(&self) -> bool {
        let valid_key = match &self.frame_hash {
            Some(fh) => self.format == "flac" && valid_sha256_hex(fh) && self.key == format!("flac:{fh}"),
            None => self.format != "flac" && self.key == self.audio.sha,
        };
        valid_key
            && matches!(self.format.as_str(), "flac" | "wav" | "mp3" | "m4a" | "aac")
            && self.title.len() <= 1024
            && self.artist.len() <= 1024
            && self.rate > 0
            && self.channels > 0
            && self.frames > 0
            && self.audio.validate(PeerAssetKind::Audio)
            && self.lyrics.as_ref().map_or(true, |l| l.validate(PeerAssetKind::Lyrics))
            && self.accompaniment.as_ref().map_or(true, |a| a.validate(PeerAssetKind::Accompaniment))
            && self.romaji.as_ref().map_or(true, |r| r.validate(PeerAssetKind::Romaji))
    }

    pub fn asset(&self, kind: PeerAssetKind) -> Option<&PeerAsset> {
        match kind {
            PeerAssetKind::Audio => Some(&self.audio),
            PeerAssetKind::Lyrics => self.lyrics.as_ref(),
            PeerAssetKind::Accompaniment => self.accompaniment.as_ref(),
            PeerAssetKind::Romaji => self.romaji.as_ref(),
        }
    }
}

#[derive(Debug, Clone)]
pub enum PeerContent {
    File(PathBuf),
    Text(Vec<u8>),
}

#[derive(Debug, Clone)]
pub struct PeerDifference {
    pub track: PeerTrack,
    pub received: Vec<PeerAssetKind>,
    pub local_track: Option<PeerTrack>,
    pub sent: Vec<PeerAssetKind>,
    pub warnings: Vec<String>,
}

#[derive(Debug, Clone)]
pub struct PeerPreview {
    pub local_count: usize,
    pub remote_count: usize,
    pub differences: Vec<PeerDifference>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum PeerDirection {
    Send,
    Receive,
}

#[derive(Clone, Debug)]
struct FileStamp {
    size: u64,
    modified_ns: u128,
}

#[derive(Clone, Debug)]
struct AudioIdentity {
    sha: String,
    frames: Option<String>,
    ext: String,
}

impl AudioIdentity {
    fn key(&self) -> String {
        match &self.frames {
            Some(fh) => format!("flac:{fh}"),
            None => self.sha.clone(),
        }
    }
}

pub struct TrackLibrary {
    db: SongDatabase,
    assets: PathBuf,
    staging: PathBuf,
    cache: PathBuf,
    romaji_dir: PathBuf,
    songs: Mutex<HashMap<String, Song>>,
    checked_files: Mutex<HashMap<PathBuf, (FileStamp, AudioIdentity)>>,
    cached_hashes: Mutex<HashMap<PathBuf, (FileStamp, String)>>,
}

impl TrackLibrary {
    pub fn open(support_root: &Path, cache_root: &Path) -> Result<Self, LibraryError> {
        let assets = support_root.join("Audio");
        let staging = support_root.join("Staging");
        let romaji_dir = support_root.join("Romaji");
        for d in [&assets, &staging, &romaji_dir, cache_root] {
            fs::create_dir_all(d)
                .map_err(|e| LibraryError::new(format!("Unable to initialize storage directory: {e}")))?;
        }
        let db = SongDatabase::open(&support_root.join("Library.sqlite3"))?;
        let mut map = HashMap::new();
        for song in db.read()? {
            map.insert(song.id.clone(), song);
        }
        Ok(Self {
            db,
            assets,
            staging,
            cache: cache_root.to_path_buf(),
            romaji_dir,
            songs: Mutex::new(map),
            checked_files: Mutex::new(HashMap::new()),
            cached_hashes: Mutex::new(HashMap::new()),
        })
    }

    pub fn romaji_directory(&self) -> &Path {
        &self.romaji_dir
    }

    pub fn staging_directory(&self) -> &Path {
        &self.staging
    }

    pub fn list(&self) -> Vec<Song> {
        let mut list: Vec<Song> = self.songs.lock().values().cloned().collect();
        list.sort_by(|a, b| {
            b.imported
                .total_cmp(&a.imported)
                .then_with(|| a.id.cmp(&b.id))
        });
        list
    }

    pub fn song(&self, id: &str) -> Option<Song> {
        self.songs.lock().get(id).cloned()
    }

    pub fn romaji_assets(&self, song_id: &str) -> RomajiAssets {
        RomajiStore::load_assets(song_id, &self.romaji_dir).unwrap_or_default()
    }

    pub fn has_any_romaji(&self, song_id: &str) -> bool {
        RomajiStore::exists(song_id, &self.romaji_dir)
    }

    pub fn storage(&self) -> LibraryStorage {
        let songs: Vec<Song> = self.songs.lock().values().cloned().collect();
        let mut s = LibraryStorage {
            track_count: songs.len(),
            ..Default::default()
        };
        for song in &songs {
            s.original += song.bytes;
            if let Some(acc) = &song.accompaniment {
                if let Ok(m) = fs::metadata(self.assets.join(acc)) {
                    s.accompaniment += m.len();
                }
            }
            if song.ext != "wav" && song.ext != "flac" {
                if let Ok(m) = fs::metadata(self.cache.join(format!("{}.wav", song.id))) {
                    s.cache += m.len();
                }
            }
        }
        s.total = s.original + s.accompaniment + s.cache;
        s
    }

    pub fn scan_directory(&self, folder: &Path) -> Result<ImportCheck, LibraryError> {
        let (candidates, unavailable) = scan_folder(folder)?;
        Ok(self.check(candidates, unavailable))
    }

    pub fn check(&self, candidates: Vec<ImportCandidate>, mut unavailable: Vec<String>) -> ImportCheck {
        let mut result = ImportCheck {
            unavailable: std::mem::take(&mut unavailable),
            ..Default::default()
        };
        let mut groups: HashMap<String, Vec<(ImportCandidate, AudioIdentity)>> = HashMap::new();
        let mut order: Vec<String> = Vec::new();

        for cand in candidates {
            let p = PathBuf::from(&cand.audio);
            match self.preview_identity(&p) {
                Ok(identity) => {
                    let key = identity.key();
                    if !groups.contains_key(&key) {
                        order.push(key.clone());
                    }
                    groups.entry(key).or_default().push((cand, identity));
                }
                Err(err) => {
                    let name = p
                        .file_name()
                        .and_then(|s| s.to_str())
                        .unwrap_or(&cand.audio);
                    result.unavailable.push(format!("{name} — {}", err.message));
                }
            }
        }

        let songs_guard = self.songs.lock();
        let by_frames: HashMap<&str, &Song> = songs_guard
            .values()
            .filter_map(|s| s.frame_hash.as_deref().map(|fh| (fh, s)))
            .collect();

        for key in order {
            let Some(matches) = groups.get(&key) else {
                continue;
            };
            let Some((first, identity)) = matches.first() else {
                continue;
            };
            result.duplicates += matches.len() - 1;
            let existing = songs_guard
                .get(&identity.sha)
                .or_else(|| identity.frames.as_deref().and_then(|fh| by_frames.get(fh).copied()));

            let lyrics_set: HashSet<String> = matches
                .iter()
                .filter_map(|(c, _)| c.lyrics.clone())
                .collect();
            let backing_set: HashSet<String> = matches
                .iter()
                .filter_map(|(c, _)| c.accompaniment.clone())
                .collect();

            let lyric = if existing.and_then(|s| s.lyrics.as_ref()).is_none() {
                unique_sidecar(&lyrics_set, MAX_SIDECAR_LYRICS_BYTES)
            } else {
                None
            };
            let accompaniment = if existing.and_then(|s| s.accompaniment.as_ref()).is_none() {
                unique_sidecar(&backing_set, MAX_SIDECAR_ACCOMP_BYTES)
            } else {
                None
            };

            if existing.is_some() && lyric.is_none() && accompaniment.is_none() {
                result.in_library += 1;
                continue;
            }
            let ambiguous = matches.iter().any(|(c, _)| c.ambiguous)
                || (lyrics_set.len() > 1 && lyric.is_none() && existing.and_then(|s| s.lyrics.as_ref()).is_none())
                || (backing_set.len() > 1 && accompaniment.is_none() && existing.and_then(|s| s.accompaniment.as_ref()).is_none());

            result.items.push(ImportItem {
                candidate: ImportCandidate {
                    audio: first.audio.clone(),
                    lyrics: lyric,
                    accompaniment,
                    ambiguous,
                },
                supplements_existing: existing.is_some(),
            });
        }
        result
    }

    pub fn add(&self, candidates: &[ImportCandidate]) -> ImportResult {
        let mut res = ImportResult::default();
        for cand in candidates {
            let audio_path = Path::new(&cand.audio);
            match self.import_original(audio_path, None) {
                Ok((song, reused)) => {
                    if reused {
                        res.reused += 1;
                    } else {
                        res.added += 1;
                    }
                    let mut touched = !reused || song.lyrics.is_none();
                    if let Some(lyrics_str) = &cand.lyrics {
                        let lpath = Path::new(lyrics_str);
                        match self.import_lyrics(lpath, &song.id, false) {
                            Ok(()) => touched = true,
                            Err(e) => {
                                let name = lpath
                                    .file_name()
                                    .and_then(|s| s.to_str())
                                    .unwrap_or(lyrics_str);
                                res.details.push(format!("{name} — {}", e.message));
                            }
                        }
                    }
                    if touched {
                        res.imported_song_ids.push(song.id.clone());
                    }
                    if let Some(acc_str) = &cand.accompaniment {
                        if song.accompaniment.is_none() {
                            let apath = Path::new(acc_str);
                            if let Err(e) = self.import_accompaniment(apath, &song.id, None) {
                                let name = apath
                                    .file_name()
                                    .and_then(|s| s.to_str())
                                    .unwrap_or(acc_str);
                                res.details.push(format!("{name} — {}", e.message));
                            }
                        }
                    }
                }
                Err(e) => {
                    let name = audio_path
                        .file_name()
                        .and_then(|s| s.to_str())
                        .unwrap_or(&cand.audio);
                    res.details.push(format!("{name} — {}", e.message));
                }
            }
        }
        res
    }

    pub fn prepare(&self, id: &str) -> Result<PlayableSong, LibraryError> {
        let song = self
            .song(id)
            .ok_or_else(|| LibraryError::new("Track has been removed"))?;
        let orig = self.original_path(&song);
        let playable = self.prepare_audio(&orig, &song.ext, &song.id)?;
        let accompaniment = song
            .accompaniment
            .as_ref()
            .map(|rel| self.assets.join(rel));
        Ok(PlayableSong {
            song,
            audio: playable,
            accompaniment,
        })
    }

    pub fn save_practice(&self, id: &str, practice: Practice) -> Result<(), LibraryError> {
        let mut song = match self.song(id) {
            Some(s) => s,
            None => return Ok(()),
        };
        if song.practice == practice {
            return Ok(());
        }
        song.practice = practice;
        self.persist(song)
    }

    pub fn rename(&self, id: &str, title: &str, artist: &str) -> Result<(), LibraryError> {
        let mut song = self
            .song(id)
            .ok_or_else(|| LibraryError::new("Track has been removed"))?;
        let cleaned_title = clean_tag(title);
        if cleaned_title.is_empty() {
            return Err(LibraryError::new("Please enter a song title"));
        }
        song.title = cleaned_title;
        song.artist = clean_artist(artist);
        self.persist(song)
    }

    pub fn remove(&self, id: &str) -> Result<(), LibraryError> {
        let song = match self.song(id) {
            Some(s) => s,
            None => return Ok(()),
        };
        self.db.remove(id)?;
        self.songs.lock().remove(id);
        let _ = fs::remove_file(self.original_path(&song));
        let _ = fs::remove_file(self.cache.join(format!("{id}.wav")));
        if let Some(acc) = song.accompaniment {
            let _ = fs::remove_file(self.assets.join(acc));
        }
        RomajiStore::delete(id, &self.romaji_dir);
        Ok(())
    }

    pub fn delete_lyrics(&self, id: &str) -> Result<(), LibraryError> {
        let mut song = self
            .song(id)
            .ok_or_else(|| LibraryError::new("Track has been removed"))?;
        if song.lyrics.is_none() {
            return Ok(());
        }
        song.lyrics = None;
        self.persist(song)?;
        RomajiStore::delete(id, &self.romaji_dir);
        Ok(())
    }

    pub fn import_lyrics(&self, source: &Path, song_id: &str, replace: bool) -> Result<(), LibraryError> {
        let mut song = self
            .song(song_id)
            .ok_or_else(|| LibraryError::new("Track has been removed"))?;
        let incoming = read_lyrics_file(source)?;
        if let Some(existing) = &song.lyrics {
            if !replace {
                if existing.raw == incoming.raw || existing.normalized == incoming.normalized {
                    return Ok(());
                }
                return Err(LibraryError::lyrics_conflict(
                    "Different from existing lyrics; kept library version",
                ));
            }
        }
        song.lyrics = Some(incoming);
        self.persist(song)?;
        if replace {
            RomajiStore::delete(song_id, &self.romaji_dir);
        }
        Ok(())
    }

    pub fn store_auto_lyrics_text(&self, text: &str, song_id: &str) -> Result<bool, LibraryError> {
        let mut song = match self.song(song_id) {
            Some(s) => s,
            None => return Ok(false),
        };
        if song.lyrics.is_some() {
            return Ok(false);
        }
        let trimmed = text.trim();
        if trimmed.is_empty() {
            return Ok(false);
        }
        song.lyrics = Some(parse_lyrics_text(trimmed, 0));
        self.persist(song)?;
        Ok(true)
    }

    pub fn change_lyrics_offset(&self, song_id: &str, delta_ms: i64) -> Result<(), LibraryError> {
        let mut song = match self.song(song_id) {
            Some(s) => s,
            None => return Ok(()),
        };
        if let Some(ref mut lyrics) = song.lyrics {
            lyrics.offset = (lyrics.offset + delta_ms).clamp(-30_000, 30_000);
            self.persist(song)?;
        }
        Ok(())
    }

    pub fn import_accompaniment(
        &self,
        source: &Path,
        song_id: &str,
        source_label: Option<&str>,
    ) -> Result<(), LibraryError> {
        let mut song = self
            .song(song_id)
            .ok_or_else(|| LibraryError::new("Track has been removed"))?;
        let temp = self.staging.join(uuid::Uuid::new_v4().to_string());
        let res = (|| -> Result<(), LibraryError> {
            stage_copy(source, &temp, MAX_SIDECAR_ACCOMP_BYTES)?;
            let info = KWinAudioInfo {
                sample_rate: song.rate,
                channels: song.channels,
                frames: song.frames,
            };
            if !validate_companion(&temp, info) {
                return Err(LibraryError::new(
                    "Accompaniment must be a valid FLAC matching the original track specs",
                ));
            }
            let detected = match source_label {
                Some(label) if !label.trim().is_empty() => {
                    crate::model_manager::AccompanimentModelId::normalize(label)
                }
                _ => {
                    if is_kim_accompaniment(&temp).unwrap_or(false) {
                        "mel-band-roformer-kim".to_string()
                    } else {
                        "ht-demucs".to_string()
                    }
                }
            };
            let previous = song.accompaniment.clone();
            let name = format!("{song_id}.{}.instrumental.flac", uuid::Uuid::new_v4());
            let destination = self.assets.join(&name);
            rename_with_retry(&temp, &destination)
                .map_err(|e| LibraryError::new(format!("Failed moving accompaniment: {e}")))?;

            song.accompaniment = Some(name);
            song.accompaniment_source = Some(detected);
            if let Err(err) = self.persist(song) {
                let _ = fs::remove_file(&destination);
                return Err(err);
            }
            if let Some(prev) = previous {
                let _ = fs::remove_file(self.assets.join(prev));
            }
            Ok(())
        })();
        let _ = fs::remove_file(&temp);
        res
    }

    pub fn publish_generated(
        &self,
        source: &Path,
        song_id: &str,
        source_label: &str,
    ) -> Result<(), LibraryError> {
        let song = match self.song(song_id) {
            Some(s) => s,
            None => return Ok(()),
        };
        if song.accompaniment.is_some() {
            return Ok(());
        }
        self.import_accompaniment(source, song_id, Some(source_label))
    }

    pub fn generate_accompaniment_blocking(
        &self,
        song_id: &str,
        runtime_path: &Path,
        model_path: &Path,
        model_id: &str,
        cancel_flag: Arc<AtomicBool>,
        mut on_progress: impl FnMut(f64),
    ) -> Result<(), LibraryError> {
        let playable = self.prepare(song_id)?;
        let temp = self
            .staging
            .join(format!("{}.gen.flac", uuid::Uuid::new_v4()));
        let mut writer: Option<StreamingFlacWriter> = None;
        let mut write_err: Option<String> = None;

        let res = run_onnx_separation(
            runtime_path,
            model_path,
            model_id,
            &playable.audio,
            &mut |completed, total| {
                if cancel_flag.load(Ordering::Relaxed) {
                    return false;
                }
                if total > 0 {
                    let frac = ((completed as f64) / (total as f64)).min(0.99);
                    on_progress(frac);
                }
                true
            },
            &mut |samples, _frames, channels, rate, _total_frames| {
                if cancel_flag.load(Ordering::Relaxed) {
                    return false;
                }
                if writer.is_none() {
                    match StreamingFlacWriter::create(&temp, rate, channels, model_id) {
                        Ok(w) => writer = Some(w),
                        Err(e) => {
                            write_err = Some(e.to_string());
                            return false;
                        }
                    }
                }
                if let Some(ref mut w) = writer {
                    if let Err(e) = w.write_interleaved(samples) {
                        write_err = Some(e.to_string());
                        return false;
                    }
                }
                true
            },
        );

        if cancel_flag.load(Ordering::Relaxed) {
            drop(writer);
            let _ = fs::remove_file(&temp);
            return Err(LibraryError::new("Cancelled"));
        }

        if let Err(err) = res {
            drop(writer);
            let _ = fs::remove_file(&temp);
            return Err(LibraryError::new(write_err.unwrap_or(err)));
        }

        if let Some(w) = writer {
            if let Err(e) = w.finish(Some(playable.song.frames)) {
                let _ = fs::remove_file(&temp);
                return Err(LibraryError::new(format!("FLAC finalize failed: {e}")));
            }
        } else {
            let _ = fs::remove_file(&temp);
            return Err(LibraryError::new("Separation produced no audio frames"));
        }

        let publish_res = self.publish_generated(&temp, song_id, model_id);
        let _ = fs::remove_file(&temp);
        publish_res
    }

    // --- LAN PeerSync support ---

    pub fn peer_preview(&self, remote: &[PeerTrack], direction: PeerDirection, include_romaji: bool) -> PeerPreview {
        let local_songs = self.list();
        let wanted: Option<HashSet<&str>> = if direction == PeerDirection::Receive {
            Some(remote.iter().map(|t| t.key.as_str()).collect())
        } else {
            None
        };
        let local: Vec<PeerTrack> = local_songs
            .iter()
            .filter(|s| {
                wanted
                    .as_ref()
                    .map_or(true, |set| set.contains(s.source_key().as_str()))
            })
            .filter_map(|s| self.peer_descriptor(s).ok())
            .collect();

        let local_by_key: HashMap<&str, &PeerTrack> =
            local.iter().map(|t| (t.key.as_str(), t)).collect();
        let remote_by_key: HashMap<&str, &PeerTrack> =
            remote.iter().map(|t| (t.key.as_str(), t)).collect();

        let order: Vec<&PeerTrack> = match direction {
            PeerDirection::Send => local.iter().collect(),
            PeerDirection::Receive => remote.iter().collect(),
        };

        let mut kinds = vec![
            PeerAssetKind::Audio,
            PeerAssetKind::Lyrics,
            PeerAssetKind::Accompaniment,
        ];
        if include_romaji {
            kinds.push(PeerAssetKind::Romaji);
        }

        let mut differences = Vec::new();
        for track in order {
            let local_t = local_by_key.get(track.key.as_str()).copied();
            let remote_t = remote_by_key.get(track.key.as_str()).copied();
            let mut received = Vec::new();
            let mut sent = Vec::new();
            for &kind in &kinds {
                let has_local = local_t.and_then(|t| t.asset(kind)).is_some();
                let has_remote = remote_t.and_then(|t| t.asset(kind)).is_some();
                if has_local && has_remote {
                    continue;
                }
                if !has_local && has_remote && direction != PeerDirection::Send {
                    received.push(kind);
                } else if has_local && !has_remote && direction != PeerDirection::Receive {
                    sent.push(kind);
                }
            }
            if !received.is_empty() || !sent.is_empty() {
                differences.push(PeerDifference {
                    track: track.clone(),
                    received,
                    local_track: local_t.cloned(),
                    sent,
                    warnings: Vec::new(),
                });
            }
        }

        PeerPreview {
            local_count: local.len(),
            remote_count: remote.len(),
            differences,
        }
    }

    pub fn peer_manifest(&self) -> Vec<PeerTrack> {
        self.list()
            .iter()
            .filter_map(|s| self.peer_descriptor(s).ok())
            .collect()
    }

    pub fn peer_content(&self, descriptor: &PeerTrack, kind: PeerAssetKind) -> Result<PeerContent, LibraryError> {
        let song = self
            .matching_peer(descriptor)
            .ok_or_else(|| LibraryError::new("Track has been removed"))?;
        let current = self.peer_descriptor(&song)?;
        if descriptor.asset(kind) != current.asset(kind) || current.asset(kind).is_none() {
            return Err(LibraryError::new("Desktop file changed during sync"));
        }
        match kind {
            PeerAssetKind::Audio => {
                if current.title != descriptor.title || current.artist != descriptor.artist {
                    return Err(LibraryError::new("Desktop track metadata changed"));
                }
                Ok(PeerContent::File(self.original_path(&song)))
            }
            PeerAssetKind::Lyrics => {
                let lyrics = song
                    .lyrics
                    .as_ref()
                    .ok_or_else(|| LibraryError::new("Missing lyrics"))?;
                Ok(PeerContent::Text(lyrics.raw.as_bytes().to_vec()))
            }
            PeerAssetKind::Accompaniment => {
                let name = song
                    .accompaniment
                    .as_ref()
                    .ok_or_else(|| LibraryError::new("Missing accompaniment"))?;
                Ok(PeerContent::File(self.assets.join(name)))
            }
            PeerAssetKind::Romaji => {
                let path = RomajiStore::file_path(&song.id, &self.romaji_dir)?;
                if !path.is_file() {
                    return Err(LibraryError::new("Missing romaji"));
                }
                Ok(PeerContent::File(path))
            }
        }
    }

    pub fn peer_stage(
        &self,
        device: &str,
        track: &PeerTrack,
        asset: &PeerAsset,
        kind: PeerAssetKind,
    ) -> Result<PathBuf, LibraryError> {
        if uuid::Uuid::parse_str(device).is_err() || !track.is_valid() || !asset.validate(kind) {
            return Err(LibraryError::new("Invalid sync asset identity"));
        }
        let root = self.staging.join("Peer");
        fs::create_dir_all(&root)
            .map_err(|e| LibraryError::new(format!("Unable to create peer staging dir: {e}")))?;
        let identity = format!("{device}/{}/{}/{}", track.key, kind.as_str(), asset.sha);
        let name = sha256_bytes(identity.as_bytes());
        Ok(root.join(format!("{name}.part")))
    }

    pub fn peer_has_asset(&self, track: &PeerTrack, kind: PeerAssetKind) -> bool {
        let Some(local) = self.matching_peer(track) else {
            return false;
        };
        match kind {
            PeerAssetKind::Audio => true,
            PeerAssetKind::Lyrics => local.lyrics.is_some(),
            PeerAssetKind::Accompaniment => local.accompaniment.is_some(),
            PeerAssetKind::Romaji => RomajiStore::exists(&local.id, &self.romaji_dir),
        }
    }

    pub fn publish_peer_asset(
        &self,
        file: &Path,
        track: &PeerTrack,
        kind: PeerAssetKind,
        asset: &PeerAsset,
    ) -> Result<(), LibraryError> {
        let stamp = file_stamp(file)?;
        if !track.is_valid()
            || !asset.validate(kind)
            || track.asset(kind) != Some(asset)
            || stamp.size != asset.bytes
            || sha256_file(file, false)? != asset.sha
        {
            return Err(LibraryError::new("Sync asset checksum failed"));
        }
        let current = self.matching_peer(track);
        if kind == PeerAssetKind::Audio {
            if current.is_some() {
                return Ok(());
            }
            let identity = self.audio_identity(file)?;
            if identity.key() != track.key || identity.ext != track.format {
                return Err(LibraryError::new("Original audio identity mismatch"));
            }
            let _ = self.import_original(file, Some(track))?;
            return Ok(());
        }
        let mut song = current.ok_or_else(|| LibraryError::new("Please import original track first"))?;
        match kind {
            PeerAssetKind::Audio => Ok(()),
            PeerAssetKind::Lyrics => {
                let mut incoming = read_lyrics_file(file)?;
                incoming.offset = asset.offset.unwrap_or(0);
                if let Some(local) = &song.lyrics {
                    if local == &incoming {
                        return Ok(());
                    }
                    return Err(LibraryError::new("Local lyrics already exist"));
                }
                song.lyrics = Some(incoming);
                self.persist(song)
            }
            PeerAssetKind::Accompaniment => {
                if let Some(local_name) = &song.accompaniment {
                    let local_path = self.assets.join(local_name);
                    if self.peer_hash(&local_path)? == asset.sha {
                        return Ok(());
                    }
                    return Err(LibraryError::new("Local accompaniment already exists"));
                }
                self.import_accompaniment(file, &song.id, asset.source.as_deref())
            }
            PeerAssetKind::Romaji => {
                if RomajiStore::exists(&song.id, &self.romaji_dir) {
                    return Ok(());
                }
                let data = fs::read(file)
                    .map_err(|e| LibraryError::new(format!("Cannot read staged romaji: {e}")))?;
                RomajiStore::save_validated_peer_data(&data, &song.id, &self.romaji_dir)
            }
        }
    }

    // --- Internal helpers ---

    pub fn peer_descriptor(&self, song: &Song) -> Result<PeerTrack, LibraryError> {
        let orig = self.original_path(song);
        let orig_stamp = file_stamp(&orig)?;
        let audio = PeerAsset {
            sha: song.id.clone(),
            bytes: orig_stamp.size,
            offset: None,
            format: None,
            source: None,
        };
        let lyrics = song.lyrics.as_ref().and_then(|l| {
            let bytes = l.raw.as_bytes();
            let digest = sha256_bytes(bytes);
            let lines = crate::lyrics::parse_lyrics_lines(l);
            let fmt = if lines.iter().any(|it| it.time.is_some()) {
                "lrc"
            } else {
                "text"
            };
            let asset = PeerAsset {
                sha: digest,
                bytes: bytes.len() as u64,
                offset: Some(l.offset),
                format: Some(fmt.to_string()),
                source: None,
            };
            asset.validate(PeerAssetKind::Lyrics).then_some(asset)
        });
        let accompaniment = song.accompaniment.as_ref().and_then(|rel| {
            let p = self.assets.join(rel);
            let st = file_stamp(&p).ok()?;
            let digest = self.peer_hash(&p).ok()?;
            let source = song.accompaniment_source.clone().unwrap_or_else(|| {
                if is_kim_accompaniment(&p).unwrap_or(false) {
                    "kim".to_string()
                } else {
                    "unknown".to_string()
                }
            });
            Some(PeerAsset {
                sha: digest,
                bytes: st.size,
                offset: None,
                format: None,
                source: Some(source),
            })
        });
        let romaji = if RomajiStore::exists(&song.id, &self.romaji_dir) {
            RomajiStore::file_path(&song.id, &self.romaji_dir)
                .ok()
                .and_then(|p| {
                    let st = file_stamp(&p).ok()?;
                    let digest = self.peer_hash(&p).ok()?;
                    let a = PeerAsset {
                        sha: digest,
                        bytes: st.size,
                        offset: None,
                        format: None,
                        source: None,
                    };
                    a.validate(PeerAssetKind::Romaji).then_some(a)
                })
        } else {
            None
        };
        let track = PeerTrack {
            key: song.source_key(),
            title: truncate_chars(&song.title, 256),
            artist: truncate_chars(&song.artist, 256),
            format: song.ext.clone(),
            frame_hash: song.frame_hash.clone(),
            rate: song.rate,
            channels: song.channels,
            frames: song.frames,
            audio,
            lyrics,
            accompaniment,
            romaji,
        };
        if !track.is_valid() {
            return Err(LibraryError::new("Track does not satisfy sync requirements"));
        }
        Ok(track)
    }

    fn matching_peer(&self, track: &PeerTrack) -> Option<Song> {
        let guard = self.songs.lock();
        if let Some(s) = guard.get(&track.audio.sha) {
            return Some(s.clone());
        }
        if let Some(fh) = &track.frame_hash {
            return guard
                .values()
                .find(|s| s.frame_hash.as_deref() == Some(fh.as_str()))
                .cloned();
        }
        None
    }

    fn peer_hash(&self, file: &Path) -> Result<String, LibraryError> {
        let stamp = file_stamp(file)?;
        if let Some((cached_st, digest)) = self.cached_hashes.lock().get(file) {
            if cached_st.size == stamp.size && cached_st.modified_ns == stamp.modified_ns {
                return Ok(digest.clone());
            }
        }
        let digest = sha256_file(file, false)?;
        let after = file_stamp(file)?;
        if after.size != stamp.size || after.modified_ns != stamp.modified_ns {
            return Err(LibraryError::new("File changed during comparison"));
        }
        let mut cache = self.cached_hashes.lock();
        if cache.len() >= 4096 {
            cache.clear();
        }
        cache.insert(file.to_path_buf(), (stamp, digest.clone()));
        Ok(digest)
    }

    fn persist(&self, song: Song) -> Result<(), LibraryError> {
        self.db.save(&song)?;
        self.songs.lock().insert(song.id.clone(), song);
        Ok(())
    }

    fn original_path(&self, song: &Song) -> PathBuf {
        self.assets.join(format!("{}.{}", song.id, song.ext))
    }

    fn preview_identity(&self, source: &Path) -> Result<AudioIdentity, LibraryError> {
        let before = file_stamp(source)?;
        if let Some((cached_st, id)) = self.checked_files.lock().get(source) {
            if cached_st.size == before.size && cached_st.modified_ns == before.modified_ns {
                return Ok(id.clone());
            }
        }
        let is_ncm = source
            .extension()
            .and_then(|s| s.to_str())
            .map(|e| e.eq_ignore_ascii_case("ncm"))
            .unwrap_or(false);
        let identity = if is_ncm {
            let decoded = self.staging.join(uuid::Uuid::new_v4().to_string());
            let r = (|| {
                decode_ncm(source, &decoded)?;
                self.audio_identity(&decoded)
            })();
            let _ = fs::remove_file(&decoded);
            r?
        } else {
            if before.size > AUDIO_LIMIT_BYTES {
                return Err(LibraryError::new("File exceeds import size limit"));
            }
            self.audio_identity(source)?
        };
        let after = file_stamp(source)?;
        if after.size != before.size || after.modified_ns != before.modified_ns {
            return Err(LibraryError::new("File is still being modified"));
        }
        let mut cache = self.checked_files.lock();
        if cache.len() >= 4096 {
            cache.clear();
        }
        cache.insert(source.to_path_buf(), (before, identity.clone()));
        Ok(identity)
    }

    fn audio_identity(&self, source: &Path) -> Result<AudioIdentity, LibraryError> {
        let ext = sniff_audio_extension(source)?;
        if ext == "flac" && is_kim_accompaniment(source).unwrap_or(false) {
            return Err(LibraryError::new("Please import accompaniment from the song menu"));
        }
        let sha = sha256_file(source, false)?;
        let frames = if ext == "flac" {
            Some(sha256_file(source, true)?)
        } else {
            None
        };
        Ok(AudioIdentity { sha, frames, ext })
    }

    fn import_original(
        &self,
        source: &Path,
        peer: Option<&PeerTrack>,
    ) -> Result<(Song, bool), LibraryError> {
        if crate::import_files::is_companion_path(source) {
            return Err(LibraryError::new("Please import accompaniment from the song menu"));
        }
        let folder = self.staging.join(uuid::Uuid::new_v4().to_string());
        fs::create_dir_all(&folder)
            .map_err(|e| LibraryError::new(format!("Unable to create staging folder: {e}")))?;

        let res = (|| -> Result<(Song, bool), LibraryError> {
            let staged = folder.join("incoming");
            let before = file_stamp(source)?;
            let is_ncm = source
                .extension()
                .and_then(|s| s.to_str())
                .map(|e| e.eq_ignore_ascii_case("ncm"))
                .unwrap_or(false);
            if is_ncm {
                decode_ncm(source, &staged)?;
            } else {
                stage_copy(source, &staged, AUDIO_LIMIT_BYTES)?;
            }
            let after = file_stamp(source)?;
            if after.size != before.size || after.modified_ns != before.modified_ns {
                return Err(LibraryError::new("File is still being modified"));
            }

            let identity = self.audio_identity(&staged)?;
            {
                let guard = self.songs.lock();
                if let Some(existing) = guard.get(&identity.sha) {
                    return Ok((existing.clone(), true));
                }
                if let Some(fh) = &identity.frames {
                    if let Some(existing) = guard
                        .values()
                        .find(|s| s.frame_hash.as_deref() == Some(fh.as_str()))
                    {
                        return Ok((existing.clone(), true));
                    }
                }
            }

            let typed = folder.join(format!("original.{}", identity.ext));
            rename_with_retry(&staged, &typed)
                .map_err(|e| LibraryError::new(format!("Unable to stage audio: {e}")))?;
            let playable = self.prepare_audio(&typed, &identity.ext, &identity.sha)?;
            let info = {
                let mut engine = AudioEngineHandle::open(&playable)
                    .map_err(|_| LibraryError::new("Cannot decode original audio"))?;
                let info = engine.info;
                if !engine.validate() {
                    return Err(LibraryError::new("Audio data is corrupted or incomplete"));
                }
                info
            };

            let fallback_stem = peer
                .map(|p| p.title.as_str())
                .unwrap_or_else(|| {
                    source
                        .file_stem()
                        .and_then(|s| s.to_str())
                        .unwrap_or("Untitled Track")
                });
            let (tag_title, tag_artist) = audio_tags(&typed, fallback_stem);
            let title = peer
                .map(|p| clean_tag(&p.title))
                .filter(|t| !t.is_empty())
                .unwrap_or(tag_title);
            let artist = peer
                .map(|p| clean_artist(&p.artist))
                .unwrap_or(tag_artist);

            let imported_sec = SystemTime::now()
                .duration_since(UNIX_EPOCH)
                .map(|d| d.as_secs_f64())
                .unwrap_or(0.0);
            let song = Song {
                id: identity.sha.clone(),
                frame_hash: identity.frames.clone(),
                ext: identity.ext.clone(),
                frames: info.frames,
                rate: info.sample_rate,
                channels: info.channels,
                bytes: file_stamp(&typed)?.size,
                imported: imported_sec,
                title,
                artist,
                lyrics: None,
                accompaniment: None,
                accompaniment_source: None,
                practice: Practice::default(),
            };
            let dest = self.original_path(&song);
            if dest.is_file() {
                if sha256_file(&dest, false)? != song.id {
                    return Err(LibraryError::new("Library audio copy failed verification"));
                }
            } else {
                rename_with_retry(&typed, &dest)
                    .map_err(|e| LibraryError::new(format!("Unable to save audio copy: {e}")))?;
            }
            self.persist(song.clone())?;
            Ok((song, false))
        })();

        let _ = fs::remove_dir_all(&folder);
        res
    }

    fn prepare_audio(&self, file: &Path, ext: &str, identity: &str) -> Result<PathBuf, LibraryError> {
        if ext == "flac" || ext == "wav" {
            return Ok(file.to_path_buf());
        }
        let dest = self.cache.join(format!("{identity}.wav"));
        if dest.is_file() {
            return Ok(dest);
        }
        let temp = self.cache.join(format!("{}.wav", uuid::Uuid::new_v4()));
        let res = decode_compressed_to_wav(file, &temp);
        if let Err(e) = res {
            let _ = fs::remove_file(&temp);
            return Err(e);
        }
        if dest.exists() {
            let _ = fs::remove_file(&temp);
        } else {
            rename_with_retry(&temp, &dest)
                .map_err(|e| LibraryError::new(format!("Unable to finalize decode cache: {e}")))?;
        }
        Ok(dest)
    }
}

impl LyricsStoreBackend for TrackLibrary {
    fn get_song(&self, id: &str) -> Option<Song> {
        self.song(id)
    }

    fn store_auto_lyrics(&self, text: &str, song_id: &str) -> Result<bool, LibraryError> {
        self.store_auto_lyrics_text(text, song_id)
    }

    fn romaji_dir(&self) -> &Path {
        &self.romaji_dir
    }
}

fn file_stamp(path: &Path) -> Result<FileStamp, LibraryError> {
    let meta = fs::symlink_metadata(path).map_err(|_| LibraryError::new("File is unreadable"))?;
    if !meta.file_type().is_file() || meta.file_type().is_symlink() || meta.len() == 0 {
        return Err(LibraryError::new("File is unreadable or empty"));
    }
    let modified_ns = meta
        .modified()
        .ok()
        .and_then(|t| t.duration_since(UNIX_EPOCH).ok())
        .map(|d| d.as_nanos())
        .unwrap_or(0);
    Ok(FileStamp {
        size: meta.len(),
        modified_ns,
    })
}

fn stage_copy(source: &Path, dest: &Path, limit: u64) -> Result<(), LibraryError> {
    use std::io::Write;
    let before = file_stamp(source)?;
    if before.size > limit {
        return Err(LibraryError::new("File exceeds import size limit"));
    }
    let mut reader =
        File::open(source).map_err(|_| LibraryError::new("File is unreadable or empty"))?;
    let mut writer =
        File::create(dest).map_err(|_| LibraryError::new("Unable to create import temp file"))?;
    let mut buf = vec![0u8; 64 * 1024];
    let mut count = 0u64;
    loop {
        let n = reader
            .read(&mut buf)
            .map_err(|_| LibraryError::new("File is unreadable or empty"))?;
        if n == 0 {
            break;
        }
        count += n as u64;
        if count > limit {
            return Err(LibraryError::new("File exceeds import size limit"));
        }
        writer
            .write_all(&buf[..n])
            .map_err(|_| LibraryError::new("Unable to write staged file"))?;
    }
    let after = file_stamp(source)?;
    if count != before.size || after.size != before.size || after.modified_ns != before.modified_ns {
        return Err(LibraryError::new("File is still being modified"));
    }
    writer
        .flush()
        .and_then(|()| writer.sync_all())
        .map_err(|_| LibraryError::new("Unable to sync staged file"))?;
    Ok(())
}

fn unique_sidecar(paths: &HashSet<String>, limit: u64) -> Option<String> {
    if paths.len() <= 1 {
        return paths.iter().next().cloned();
    }
    let mut cands: Vec<&String> = paths.iter().collect();
    cands.sort();
    let mut hashes = HashSet::new();
    for p in &cands {
        let path = Path::new(p);
        let st = file_stamp(path).ok()?;
        if st.size > limit {
            return None;
        }
        let h = sha256_file(path, false).ok()?;
        hashes.insert(h);
        if hashes.len() > 1 {
            return None;
        }
    }
    Some(cands[0].clone())
}

fn rename_with_retry(from: &Path, to: &Path) -> std::io::Result<()> {
    for attempt in 1..=6u64 {
        match fs::rename(from, to) {
            Ok(()) => return Ok(()),
            Err(e) => {
                let is_sharing = e.kind() == std::io::ErrorKind::PermissionDenied
                    || matches!(e.raw_os_error(), Some(32) | Some(5));
                if !is_sharing {
                    return Err(e);
                }
                std::thread::sleep(std::time::Duration::from_millis(attempt * 25));
            }
        }
    }
    fs::rename(from, to)
}

fn truncate_chars(s: &str, max_chars: usize) -> String {
    s.chars().take(max_chars).collect()
}
