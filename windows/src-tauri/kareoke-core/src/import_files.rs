use crate::models::{ImportCandidate, LibraryError};
use lofty::prelude::{Accessor, TaggedFileExt};
use sha2::{Digest, Sha256};
use std::collections::{BTreeMap, HashSet};
use std::fs::{self, File};
use std::io::{Read, Seek, SeekFrom, Write};
use std::path::{Path, PathBuf};
use symphonia::core::audio::SampleBuffer;
use symphonia::core::codecs::DecoderOptions;
use symphonia::core::errors::Error as SymphoniaError;
use symphonia::core::formats::FormatOptions;
use symphonia::core::io::MediaSourceStream;
use symphonia::core::meta::MetadataOptions;
use symphonia::core::probe::Hint;
use unicode_normalization::UnicodeNormalization;
use walkdir::WalkDir;

pub const MAX_DECODED_WAV_BYTES: u64 = 1024 * 1024 * 1024;
pub const MAX_SIDECAR_LYRICS_BYTES: u64 = 2 * 1024 * 1024;
pub const MAX_SIDECAR_ACCOMP_BYTES: u64 = 300 * 1024 * 1024;

pub fn is_audio_extension(ext: &str) -> bool {
    matches!(
        ext.to_ascii_lowercase().as_str(),
        "mp3" | "flac" | "aac" | "m4a" | "wav" | "ncm"
    )
}

pub fn is_lyric_extension(ext: &str) -> bool {
    matches!(ext.to_ascii_lowercase().as_str(), "lrc" | "txt")
}

pub fn is_companion_path(path: &Path) -> bool {
    path.file_name()
        .and_then(|n| n.to_str())
        .map(|s| s.to_ascii_lowercase().ends_with(".instrumental.flac"))
        .unwrap_or(false)
}

pub fn sniff_audio_extension(path: &Path) -> Result<String, LibraryError> {
    let mut file = File::open(path).map_err(|_| LibraryError::new("Cannot open audio file"))?;
    let mut header = [0u8; 12];
    file.read_exact(&mut header)
        .map_err(|_| LibraryError::new("Unexpected end of file"))?;
    if &header[0..4] == b"fLaC" {
        return Ok("flac".to_string());
    }
    if &header[0..4] == b"RIFF" && &header[8..12] == b"WAVE" {
        return Ok("wav".to_string());
    }
    if &header[4..8] == b"ftyp" {
        return Ok("m4a".to_string());
    }
    if &header[0..3] == b"ID3" {
        return Ok("mp3".to_string());
    }
    if header[0] == 0xff && (header[1] & 0xf6) == 0xf0 {
        return Ok("aac".to_string());
    }
    if header[0] == 0xff && (header[1] & 0xe0) == 0xe0 {
        return Ok("mp3".to_string());
    }
    Err(LibraryError::new("Unsupported audio format"))
}

pub fn sha256_file(path: &Path, flac_frames_only: bool) -> Result<String, LibraryError> {
    let mut file = File::open(path).map_err(|_| LibraryError::new("Cannot open file for hashing"))?;
    if flac_frames_only {
        let mut magic = [0u8; 4];
        file.read_exact(&mut magic)
            .map_err(|_| LibraryError::new("Unexpected end of file"))?;
        if &magic != b"fLaC" {
            return Err(LibraryError::new("Invalid FLAC header"));
        }
        let length = file
            .seek(SeekFrom::End(0))
            .map_err(|_| LibraryError::new("Invalid FLAC file"))?;
        file.seek(SeekFrom::Start(4))
            .map_err(|_| LibraryError::new("Invalid FLAC file"))?;
        loop {
            let mut hdr = [0u8; 4];
            file.read_exact(&mut hdr)
                .map_err(|_| LibraryError::new("Incomplete FLAC metadata"))?;
            let meta_bytes =
                ((hdr[1] as u64) << 16) | ((hdr[2] as u64) << 8) | (hdr[3] as u64);
            let pos = file
                .stream_position()
                .map_err(|_| LibraryError::new("Incomplete FLAC file"))?;
            let next = pos + meta_bytes;
            if next >= length {
                return Err(LibraryError::new("Incomplete FLAC audio data"));
            }
            file.seek(SeekFrom::Start(next))
                .map_err(|_| LibraryError::new("Incomplete FLAC audio data"))?;
            if (hdr[0] & 0x80) != 0 {
                break;
            }
        }
    }
    let mut hasher = Sha256::new();
    let mut buf = vec![0u8; 64 * 1024];
    loop {
        let n = file
            .read(&mut buf)
            .map_err(|e| LibraryError::new(format!("Failed reading file: {e}")))?;
        if n == 0 {
            break;
        }
        hasher.update(&buf[..n]);
    }
    Ok(hex::encode(hasher.finalize()))
}

pub fn sha256_bytes(bytes: &[u8]) -> String {
    hex::encode(Sha256::digest(bytes))
}

pub fn is_kim_accompaniment(path: &Path) -> Result<bool, LibraryError> {
    let mut file = File::open(path).map_err(|_| LibraryError::new("Cannot open FLAC file"))?;
    let mut magic = [0u8; 4];
    if file.read_exact(&mut magic).is_err() || &magic != b"fLaC" {
        return Ok(false);
    }
    let length = file
        .seek(SeekFrom::End(0))
        .map_err(|_| LibraryError::new("Invalid FLAC"))?;
    file.seek(SeekFrom::Start(4))
        .map_err(|_| LibraryError::new("Invalid FLAC"))?;
    loop {
        let mut hdr = [0u8; 4];
        if file.read_exact(&mut hdr).is_err() {
            return Ok(false);
        }
        let bytes = ((hdr[1] as u64) << 16) | ((hdr[2] as u64) << 8) | (hdr[3] as u64);
        let pos = file
            .stream_position()
            .map_err(|_| LibraryError::new("Invalid FLAC"))?;
        if pos + bytes > length {
            return Ok(false);
        }
        if (hdr[0] & 0x7f) == 4 && bytes <= 1024 * 1024 {
            let mut comment = vec![0u8; bytes as usize];
            file.read_exact(&mut comment)
                .map_err(|_| LibraryError::new("Invalid FLAC comment"))?;
            let text = String::from_utf8_lossy(&comment);
            if text
                .to_ascii_lowercase()
                .contains("kareoke_model=mel-band-roformer-kim")
            {
                return Ok(true);
            }
        } else {
            file.seek(SeekFrom::Start(pos + bytes))
                .map_err(|_| LibraryError::new("Invalid FLAC"))?;
        }
        if (hdr[0] & 0x80) != 0 {
            return Ok(false);
        }
    }
}

pub fn decode_compressed_to_wav(source: &Path, destination: &Path) -> Result<(), LibraryError> {
    let file = File::open(source).map_err(|_| LibraryError::new("Unable to decode original audio"))?;
    let mss = MediaSourceStream::new(Box::new(file), Default::default());
    let mut hint = Hint::new();
    if let Some(ext) = source.extension().and_then(|s| s.to_str()) {
        hint.with_extension(ext);
    }

    let probed = symphonia::default::get_probe()
        .format(
            &hint,
            mss,
            &FormatOptions::default(),
            &MetadataOptions::default(),
        )
        .map_err(|_| LibraryError::new("Unsupported audio format"))?;

    let mut format = probed.format;
    let track = format
        .default_track()
        .ok_or_else(|| LibraryError::new("Unsupported audio format"))?;
    let track_id = track.id;
    let params = track.codec_params.clone();
    let mut decoder = symphonia::default::get_codecs()
        .make(&params, &DecoderOptions::default())
        .map_err(|_| LibraryError::new("Unsupported audio format"))?;

    let mut out = File::create(destination)
        .map_err(|_| LibraryError::new("Unable to create decoded cache file"))?;
    out.write_all(&[0u8; 44])
        .map_err(|_| LibraryError::new("Failed writing WAV header"))?;

    let mut sample_rate: Option<u32> = params.sample_rate;
    let mut channels: Option<u16> = params.channels.map(|c| c.count() as u16);
    let mut total_pcm_bytes: u64 = 0;

    loop {
        let packet = match format.next_packet() {
            Ok(p) => p,
            Err(SymphoniaError::IoError(ref e))
                if e.kind() == std::io::ErrorKind::UnexpectedEof =>
            {
                break;
            }
            Err(SymphoniaError::ResetRequired) => {
                return Err(LibraryError::new("Audio format changed mid-stream"));
            }
            Err(_) => {
                if total_pcm_bytes > 0 {
                    break;
                }
                return Err(LibraryError::new("Unable to decode original audio"));
            }
        };
        if packet.track_id() != track_id {
            continue;
        }
        let decoded = match decoder.decode(&packet) {
            Ok(buf) => buf,
            Err(SymphoniaError::DecodeError(_)) => continue,
            Err(_) => break,
        };
        let spec = *decoded.spec();
        let rate = spec.rate;
        let ch = spec.channels.count() as u16;
        if !(22_050..=192_000).contains(&rate) || !(1..=2).contains(&ch) {
            return Err(LibraryError::new(
                "Only MP3 or AAC-LC with 22.05-192 kHz and 1-2 channels is supported",
            ));
        }
        if let Some(prev_r) = sample_rate {
            if prev_r != rate {
                return Err(LibraryError::new("Variable sample rate is not supported"));
            }
        } else {
            sample_rate = Some(rate);
        }
        if let Some(prev_c) = channels {
            if prev_c != ch {
                return Err(LibraryError::new("Channel count changed mid-stream"));
            }
        } else {
            channels = Some(ch);
        }

        let mut sample_buf = SampleBuffer::<i16>::new(decoded.capacity() as u64, spec);
        sample_buf.copy_interleaved_ref(decoded);
        let samples = sample_buf.samples();
        let byte_count = (samples.len() * 2) as u64;
        total_pcm_bytes += byte_count;
        if total_pcm_bytes > MAX_DECODED_WAV_BYTES {
            return Err(LibraryError::new("Decoded audio cache exceeds 1 GiB"));
        }
        let mut raw = Vec::with_capacity(samples.len() * 2);
        for &s in samples {
            raw.extend_from_slice(&s.to_le_bytes());
        }
        out.write_all(&raw)
            .map_err(|_| LibraryError::new("Failed writing decoded WAV"))?;
    }

    let (Some(rate), Some(ch)) = (sample_rate, channels) else {
        return Err(LibraryError::new("Decoded audio output is empty"));
    };
    if total_pcm_bytes == 0 || total_pcm_bytes > u32::MAX as u64 - 36 {
        return Err(LibraryError::new("Decoded audio output is empty"));
    }

    let data_len = total_pcm_bytes as u32;
    let block_align = ch * 2;
    let byte_rate = rate * (block_align as u32);
    let mut header = [0u8; 44];
    header[0..4].copy_from_slice(b"RIFF");
    header[4..8].copy_from_slice(&(36 + data_len).to_le_bytes());
    header[8..12].copy_from_slice(b"WAVE");
    header[12..16].copy_from_slice(b"fmt ");
    header[16..20].copy_from_slice(&16u32.to_le_bytes());
    header[20..22].copy_from_slice(&1u16.to_le_bytes()); // PCM
    header[22..24].copy_from_slice(&ch.to_le_bytes());
    header[24..28].copy_from_slice(&rate.to_le_bytes());
    header[28..32].copy_from_slice(&byte_rate.to_le_bytes());
    header[32..34].copy_from_slice(&block_align.to_le_bytes());
    header[34..36].copy_from_slice(&16u16.to_le_bytes());
    header[36..40].copy_from_slice(b"data");
    header[40..44].copy_from_slice(&data_len.to_le_bytes());

    out.seek(SeekFrom::Start(0))
        .and_then(|_| out.write_all(&header))
        .and_then(|_| out.flush())
        .and_then(|_| out.sync_all())
        .map_err(|_| LibraryError::new("Failed finalizing WAV header"))?;

    Ok(())
}

pub fn clean_tag(value: &str) -> String {
    let cleaned = value
        .nfc()
        .collect::<String>()
        .split_whitespace()
        .collect::<Vec<_>>()
        .join(" ");
    match cleaned.to_lowercase().as_str() {
        "<unknown>" | "unknown" | "unknown artist" | "未知歌手" => String::new(),
        _ => cleaned,
    }
}

pub fn clean_artist(value: &str) -> String {
    clean_tag(value)
        .split(|c| matches!(c, ',' | '，' | '、' | ';' | '；' | '/'))
        .map(clean_tag)
        .filter(|s| !s.is_empty())
        .collect::<Vec<_>>()
        .join(" / ")
}

fn split_filename_title(full: &str) -> (String, String) {
    let seps = [" - ", " – ", " — "];
    let mut best: Option<(usize, usize)> = None;
    for sep in seps {
        if let Some(pos) = full.find(sep) {
            if pos > 0 && pos + sep.len() < full.len() {
                if best.map_or(true, |(b_pos, _)| pos < b_pos) {
                    best = Some((pos, sep.len()));
                }
            }
        }
    }
    if let Some((pos, slen)) = best {
        let artist = clean_artist(&full[..pos]);
        let title = full[pos + slen..].to_string();
        (title, artist)
    } else {
        (full.to_string(), String::new())
    }
}

pub fn audio_tags(source: &Path, filename_stem: &str) -> (String, String) {
    let mut meta_title = String::new();
    let mut meta_artist = String::new();

    if let Ok(tagged) = lofty::read_from_path(source) {
        if let Some(tag) = tagged.primary_tag().or_else(|| tagged.first_tag()) {
            if let Some(t) = tag.title() {
                meta_title = clean_tag(t.as_ref());
            }
            if let Some(a) = tag.artist() {
                meta_artist = clean_artist(a.as_ref());
            }
        }
    }

    let from_name = split_filename_title(&clean_tag(filename_stem));
    if !meta_title.is_empty() && !meta_artist.is_empty() {
        return (meta_title, meta_artist);
    }
    if !meta_title.is_empty() {
        let embedded = split_filename_title(&meta_title);
        let artist = if embedded.1.is_empty() {
            from_name.1
        } else {
            embedded.1
        };
        return (embedded.0, artist);
    }
    let title = if from_name.0.is_empty() {
        "Untitled Track".to_string()
    } else {
        from_name.0
    };
    let artist = if meta_artist.is_empty() {
        from_name.1
    } else {
        meta_artist
    };
    (title, artist)
}

fn candidate_key(path: &Path) -> String {
    let fname = path
        .file_name()
        .and_then(|s| s.to_str())
        .unwrap_or_default()
        .nfc()
        .collect::<String>()
        .to_lowercase();
    let stem = if fname.ends_with(".instrumental.flac") {
        fname.trim_end_matches(".instrumental.flac").to_string()
    } else {
        path.file_stem()
            .and_then(|s| s.to_str())
            .unwrap_or_default()
            .nfc()
            .collect::<String>()
            .to_lowercase()
    };
    let dir = path
        .parent()
        .map(|p| p.to_string_lossy().to_string())
        .unwrap_or_default();
    format!("{dir}\0{stem}")
}

pub fn pair_import_files(files: &[PathBuf]) -> Vec<ImportCandidate> {
    let unique: HashSet<PathBuf> = files.iter().cloned().collect();
    let mut groups: BTreeMap<String, Vec<PathBuf>> = BTreeMap::new();
    for file in unique {
        groups.entry(candidate_key(&file)).or_default().push(file);
    }

    let mut candidates = Vec::new();
    for (_key, group) in groups {
        let originals: Vec<&PathBuf> = group
            .iter()
            .filter(|p| {
                p.extension()
                    .and_then(|s| s.to_str())
                    .map(is_audio_extension)
                    .unwrap_or(false)
                    && !is_companion_path(p)
            })
            .collect();
        let lyrics: Vec<&PathBuf> = group
            .iter()
            .filter(|p| {
                p.extension()
                    .and_then(|s| s.to_str())
                    .map(is_lyric_extension)
                    .unwrap_or(false)
            })
            .collect();
        let accompaniments: Vec<&PathBuf> =
            group.iter().filter(|p| is_companion_path(p)).collect();

        let ambiguous = originals.len() > 1 || lyrics.len() > 1 || accompaniments.len() > 1;
        for orig in &originals {
            candidates.push(ImportCandidate {
                audio: orig.to_string_lossy().to_string(),
                lyrics: if originals.len() == 1 && lyrics.len() == 1 {
                    Some(lyrics[0].to_string_lossy().to_string())
                } else {
                    None
                },
                accompaniment: if originals.len() == 1 && accompaniments.len() == 1 {
                    Some(accompaniments[0].to_string_lossy().to_string())
                } else {
                    None
                },
                ambiguous,
            });
        }
    }

    candidates.sort_by(|a, b| a.audio.to_lowercase().cmp(&b.audio.to_lowercase()));
    candidates
}

pub fn scan_folder(folder: &Path) -> Result<(Vec<ImportCandidate>, Vec<String>), LibraryError> {
    if !folder.is_dir() {
        return Err(LibraryError::new("Folder is unreadable"));
    }
    let mut unavailable = Vec::new();
    let mut files = Vec::new();
    for entry in WalkDir::new(folder).follow_links(false) {
        match entry {
            Err(err) => {
                if let Some(p) = err.path() {
                    if let Some(name) = p.file_name().and_then(|n| n.to_str()) {
                        unavailable.push(name.to_string());
                    }
                }
            }
            Ok(ent) => {
                let path = ent.path();
                if path
                    .file_name()
                    .and_then(|s| s.to_str())
                    .map(|n| n.starts_with('.'))
                    .unwrap_or(false)
                {
                    continue;
                }
                if !ent.file_type().is_file() {
                    continue;
                }
                let ext = path
                    .extension()
                    .and_then(|s| s.to_str())
                    .unwrap_or_default();
                if !is_audio_extension(ext) && !is_lyric_extension(ext) {
                    continue;
                }
                match fs::metadata(path) {
                    Ok(meta) if meta.len() == 0 => {
                        if let Some(name) = path.file_name().and_then(|n| n.to_str()) {
                            unavailable.push(name.to_string());
                        }
                    }
                    Ok(_) => files.push(path.to_path_buf()),
                    Err(_) => {
                        if let Some(name) = path.file_name().and_then(|n| n.to_str()) {
                            unavailable.push(name.to_string());
                        }
                    }
                }
            }
        }
    }
    Ok((pair_import_files(&files), unavailable))
}
