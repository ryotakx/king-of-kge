use crate::models::{LibraryError, LyricLine, Lyrics, RomajiAssets};
use encoding_rs::{GB18030, SHIFT_JIS};
use regex::Regex;
use std::collections::BTreeMap;
use std::fs;
use std::io::Read;
use std::path::{Path, PathBuf};
use std::sync::OnceLock;
use unicode_normalization::UnicodeNormalization;

pub const MAX_LYRICS_BYTES: usize = 2 * 1024 * 1024;
pub const MAX_ROMAJI_BYTES: usize = 512 * 1024;

pub fn decode_lyrics_bytes(data: &[u8]) -> Result<String, LibraryError> {
    if data.is_empty() {
        return Err(LibraryError::new("Lyrics file is empty or unreadable"));
    }

    let decoded = if data.starts_with(&[0xFE, 0xFF]) {
        decode_utf16_be(&data[2..])
    } else if data.starts_with(&[0xFF, 0xFE]) {
        decode_utf16_le(&data[2..])
    } else if data.starts_with(&[0xEF, 0xBB, 0xBF]) {
        std::str::from_utf8(&data[3..]).ok().map(str::to_string)
    } else if let Ok(utf8) = std::str::from_utf8(data) {
        if !utf8.contains('\0') {
            Some(utf8.to_string())
        } else {
            None
        }
    } else if data.contains(&0x00) && data.len() >= 2 && data.len() % 2 == 0 {
        let sample_len = data.len().min(128);
        let even_zeros = (0..sample_len).step_by(2).filter(|&i| data[i] == 0).count();
        let odd_zeros = (1..sample_len).step_by(2).filter(|&i| data[i] == 0).count();
        if even_zeros > odd_zeros {
            decode_utf16_be(data).or_else(|| decode_utf16_le(data))
        } else {
            decode_utf16_le(data).or_else(|| decode_utf16_be(data))
        }
    } else {
        let (sjis_cow, _, sjis_err) = SHIFT_JIS.decode(data);
        let (gb_cow, _, gb_err) = GB18030.decode(data);
        match (!sjis_err, !gb_err) {
            (true, true) | (false, false) => {
                let sjis = sjis_cow.into_owned();
                let gb = gb_cow.into_owned();
                let sjis_kana = count_kana(&sjis);
                let gb_kana = count_kana(&gb);
                if (JapaneseDetector::is_japanese_lyrics(&sjis)
                    && !JapaneseDetector::is_japanese_lyrics(&gb))
                    || (sjis_kana >= 4 && sjis_kana > gb_kana * 2)
                {
                    Some(sjis)
                } else {
                    Some(gb)
                }
            }
            (true, false) => Some(sjis_cow.into_owned()),
            (false, true) => Some(gb_cow.into_owned()),
        }
    };

    match decoded {
        Some(s) if !s.trim().is_empty() => Ok(s),
        _ => Err(LibraryError::new("Lyrics encoding could not be decoded")),
    }
}

fn decode_utf16_be(data: &[u8]) -> Option<String> {
    if data.len() % 2 != 0 {
        return None;
    }
    let units: Vec<u16> = data
        .chunks_exact(2)
        .map(|c| u16::from_be_bytes([c[0], c[1]]))
        .collect();
    String::from_utf16(&units).ok()
}

fn decode_utf16_le(data: &[u8]) -> Option<String> {
    if data.len() % 2 != 0 {
        return None;
    }
    let units: Vec<u16> = data
        .chunks_exact(2)
        .map(|c| u16::from_le_bytes([c[0], c[1]]))
        .collect();
    String::from_utf16(&units).ok()
}

pub fn read_lyrics_file(path: &Path) -> Result<Lyrics, LibraryError> {
    let mut file =
        fs::File::open(path).map_err(|_| LibraryError::new("Cannot open lyrics file"))?;
    let mut buf = Vec::new();
    file.by_ref()
        .take((MAX_LYRICS_BYTES + 1) as u64)
        .read_to_end(&mut buf)
        .map_err(|_| LibraryError::new("Cannot read lyrics file"))?;
    if buf.len() > MAX_LYRICS_BYTES {
        return Err(LibraryError::new("Lyrics file exceeds 2 MiB"));
    }
    let text = decode_lyrics_bytes(&buf)?;
    Ok(parse_lyrics_text(&text, 0))
}

pub fn parse_lyrics_text(raw: &str, offset: i64) -> Lyrics {
    let text = raw.replace('\u{feff}', "").replace("\r\n", "\n");
    let normalized = text
        .split('\n')
        .map(|line| {
            let trimmed = line.trim();
            if trimmed.starts_with('{') {
                if let Ok(val) = serde_json::from_str::<serde_json::Value>(line) {
                    if let (Some(time), Some(words)) =
                        (val.get("t").and_then(|v| v.as_i64()), val.get("c").and_then(|v| v.as_array()))
                    {
                        if (0..=59_999_999).contains(&time) {
                            let content: String = words
                                .iter()
                                .filter_map(|w| w.get("tx").and_then(|tx| tx.as_str()))
                                .collect();
                            return format!(
                                "[{:02}:{:02}.{:03}]{}",
                                time / 60_000,
                                (time / 1000) % 60,
                                time % 1000,
                                content
                            );
                        }
                    }
                }
            }
            line.to_string()
        })
        .collect::<Vec<_>>()
        .join("\n");

    Lyrics {
        raw: raw.to_string(),
        normalized,
        offset: offset.clamp(-30_000, 30_000),
    }
}

pub fn parse_lyrics_lines(lyrics: &Lyrics) -> Vec<LyricLine> {
    static LEADING_RE: OnceLock<Regex> = OnceLock::new();
    static TIMESTAMP_RE: OnceLock<Regex> = OnceLock::new();
    static INLINE_RE: OnceLock<Regex> = OnceLock::new();
    static OFFSET_RE: OnceLock<Regex> = OnceLock::new();

    let leading_re = LEADING_RE.get_or_init(|| {
        Regex::new(r"^\s*((?:\[\d{1,3}:\d{2}(?:[.:]\d{1,3})?\]\s*)+)(.*)$").unwrap()
    });
    let ts_re = TIMESTAMP_RE
        .get_or_init(|| Regex::new(r"\[(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?\]").unwrap());
    let inline_re = INLINE_RE.get_or_init(|| {
        Regex::new(r"\[\d{1,3}:\d{2}(?:[.:]\d{1,3})?\]|<\d{1,3}:\d{2}(?:[.:]\d{1,3})?>").unwrap()
    });
    let offset_re = OFFSET_RE.get_or_init(|| Regex::new(r"(?i)\[offset:([+-]?\d+)\]").unwrap());

    let mut file_offset: i64 = 0;
    let mut timed = Vec::new();
    let mut plain = Vec::new();

    for raw_line in lyrics.normalized.split('\n') {
        let line = raw_line.trim();
        if line.is_empty() {
            continue;
        }
        if let Some(cap) = offset_re.captures(line) {
            if let Ok(val) = cap[1].parse::<i64>() {
                file_offset = val.clamp(-86_400_000, 86_400_000);
                continue;
            }
        }
        let Some(cap) = leading_re.captures(line) else {
            plain.push(LyricLine {
                time: None,
                text: line.to_string(),
            });
            continue;
        };
        let prefix = &cap[1];
        let body = inline_re.replace_all(&cap[2], "").trim().to_string();
        if body.is_empty() {
            continue;
        }
        for ts in ts_re.captures_iter(prefix) {
            let mins = ts[1].parse::<i64>().unwrap_or(0);
            let secs = ts[2].parse::<i64>().unwrap_or(0);
            let frac = ts
                .get(3)
                .map(|m| {
                    let s = m.as_str();
                    let padded = format!("{s:0<3}");
                    padded[..3].parse::<i64>().unwrap_or(0)
                })
                .unwrap_or(0);
            let t = (60_000 * mins + 1000 * secs + frac + file_offset).max(0);
            timed.push(LyricLine {
                time: Some((t + lyrics.offset).max(0)),
                text: body.clone(),
            });
        }
    }

    if timed.is_empty() {
        plain
    } else {
        timed.sort_by_key(|l| l.time.unwrap_or(0));
        timed
    }
}

fn is_kana(c: char) -> bool {
    let v = c as u32;
    if v == 0x30FC || v == 0x30FB {
        return false;
    }
    (0x3040..=0x309F).contains(&v) || (0x30A0..=0x30FF).contains(&v)
}

fn is_hangul(c: char) -> bool {
    let v = c as u32;
    (0xAC00..=0xD7AF).contains(&v)
        || (0x1100..=0x11FF).contains(&v)
        || (0x3130..=0x318F).contains(&v)
}

fn is_ideograph(c: char) -> bool {
    let v = c as u32;
    (0x4E00..=0x9FFF).contains(&v)
        || (0x3400..=0x4DBF).contains(&v)
        || (0xF900..=0xFAFF).contains(&v)
}

fn count_kana(text: &str) -> usize {
    text.chars().filter(|&c| is_kana(c)).count()
}

pub struct JapaneseDetector;

impl JapaneseDetector {
    fn tag_regex() -> &'static Regex {
        static RE: OnceLock<Regex> = OnceLock::new();
        RE.get_or_init(|| {
            Regex::new(r"(?i)^\[(?:ti|ar|al|by|offset|re|ve|length|tool):.*\]$").unwrap()
        })
    }

    fn timestamp_regex() -> &'static Regex {
        static RE: OnceLock<Regex> = OnceLock::new();
        RE.get_or_init(|| Regex::new(r"\[(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?\]").unwrap())
    }

    fn credit_regex() -> &'static Regex {
        static RE: OnceLock<Regex> = OnceLock::new();
        RE.get_or_init(|| {
            Regex::new(
                r"(?i)^(?:作[词詞]|作曲|[编編]曲|制作人|混音|母[带帶]|和声|吉[他タ]|贝斯|鼓|弦[乐樂]|监制|统筹|lyricist|lyrics|composer|composed|arranged|arrangement|producer|vocal|mix(?:ing)?|master(?:ing)?|词|曲|詞)\s*[:：]|^纯音乐[，,、\s]*请欣赏",
            )
            .unwrap()
        })
    }

    pub fn is_credit_or_meta_line(raw: &str) -> bool {
        let trimmed = raw.trim();
        if trimmed.is_empty() || trimmed.starts_with('{') {
            return true;
        }
        if Self::tag_regex().is_match(trimmed) {
            return true;
        }
        let stripped = Self::timestamp_regex().replace_all(trimmed, "");
        let stripped = stripped.trim();
        stripped.is_empty() || Self::credit_regex().is_match(stripped)
    }

    pub fn contains_japanese_char(text: &str) -> bool {
        text.chars().any(|c| is_kana(c) || is_ideograph(c))
    }

    pub fn is_japanese_lyrics(raw: &str) -> bool {
        if raw.trim().is_empty() {
            return false;
        }
        let normalized = parse_lyrics_text(raw, 0).normalized;
        let mut kana_count = 0usize;
        let mut hangul_count = 0usize;
        let mut letter_count = 0usize;

        for line in normalized.lines() {
            let trimmed = line.trim();
            if trimmed.is_empty() || trimmed.starts_with('{') || Self::tag_regex().is_match(trimmed)
            {
                continue;
            }
            let stripped = Self::timestamp_regex().replace_all(trimmed, "");
            let stripped = stripped.trim();
            if stripped.is_empty() || Self::credit_regex().is_match(stripped) {
                continue;
            }
            for ch in stripped.chars() {
                if is_kana(ch) {
                    kana_count += 1;
                    letter_count += 1;
                } else if is_hangul(ch) {
                    hangul_count += 1;
                    letter_count += 1;
                } else if ch.is_alphabetic() {
                    letter_count += 1;
                }
            }
        }
        kana_count >= 8
            && letter_count > 0
            && (kana_count as f64) / (letter_count as f64) >= 0.08
            && kana_count > hangul_count
    }
}

pub struct RomajiStore;

impl RomajiStore {
    pub fn file_path(song_id: &str, directory: &Path) -> Result<PathBuf, LibraryError> {
        if song_id.is_empty()
            || song_id.contains('/')
            || song_id.contains('\\')
            || song_id.contains("..")
        {
            return Err(LibraryError::new("Invalid song ID"));
        }
        Ok(directory.join(format!("{song_id}.json")))
    }

    pub fn exists(song_id: &str, directory: &Path) -> bool {
        let Ok(path) = Self::file_path(song_id, directory) else {
            return false;
        };
        let Ok(meta) = fs::metadata(path) else {
            return false;
        };
        meta.is_file() && meta.len() > 0 && meta.len() <= MAX_ROMAJI_BYTES as u64
    }

    pub fn save(
        lines: &BTreeMap<String, String>,
        source: &str,
        song_id: &str,
        directory: &Path,
    ) -> Result<(), LibraryError> {
        let mut cleaned = BTreeMap::new();
        for (k, v) in lines {
            let val = v.trim();
            if !k.is_empty() && !val.is_empty() {
                cleaned.insert(k.clone(), val.to_string());
            }
        }
        if cleaned.is_empty() {
            return Err(LibraryError::new("Empty romaji lines"));
        }
        let payload = serde_json::json!({
            "version": 1,
            "source": source,
            "lines": cleaned,
        });
        let bytes = serde_json::to_vec(&payload)
            .map_err(|e| LibraryError::new(format!("Failed encoding romaji: {e}")))?;
        if bytes.len() > MAX_ROMAJI_BYTES {
            return Err(LibraryError::new("Romaji payload exceeds 512 KiB"));
        }
        Self::write_atomic(&bytes, song_id, directory)
    }

    pub fn save_validated_peer_data(
        data: &[u8],
        song_id: &str,
        directory: &Path,
    ) -> Result<(), LibraryError> {
        if data.is_empty() || data.len() > MAX_ROMAJI_BYTES {
            return Err(LibraryError::new("Invalid romaji size"));
        }
        if std::str::from_utf8(data).is_err() {
            return Err(LibraryError::new("Invalid UTF-8 romaji"));
        }
        let obj: serde_json::Value =
            serde_json::from_slice(data).map_err(|_| LibraryError::new("Invalid romaji JSON"))?;
        let version = obj.get("version").and_then(|v| v.as_i64());
        let lines = obj.get("lines").and_then(|v| v.as_object());
        let (Some(1), Some(lines)) = (version, lines) else {
            return Err(LibraryError::new("Invalid romaji JSON"));
        };
        if lines.is_empty() {
            return Err(LibraryError::new("Invalid romaji JSON"));
        }
        for val in lines.values() {
            let Some(text) = val.as_str() else {
                return Err(LibraryError::new("Invalid romaji entry"));
            };
            if text.trim().is_empty() {
                return Err(LibraryError::new("Invalid romaji entry"));
            }
        }
        Self::write_atomic(data, song_id, directory)
    }

    pub fn load_assets(song_id: &str, directory: &Path) -> Option<RomajiAssets> {
        let path = Self::file_path(song_id, directory).ok()?;
        let meta = fs::metadata(&path).ok()?;
        if !meta.is_file() || meta.len() == 0 || meta.len() > MAX_ROMAJI_BYTES as u64 {
            return None;
        }
        let data = fs::read(&path).ok()?;
        let obj: serde_json::Value = serde_json::from_slice(&data).ok()?;
        let mut lines = BTreeMap::new();
        if let Some(wrapped) = obj.get("lines").and_then(|v| v.as_object()) {
            for (k, v) in wrapped {
                if let Some(s) = v.as_str() {
                    lines.insert(k.clone(), s.to_string());
                }
            }
        } else if obj.get("version").is_none() && obj.get("aligned").is_none() {
            if let Some(flat) = obj.as_object() {
                for (k, v) in flat {
                    if let Some(s) = v.as_str() {
                        lines.insert(k.clone(), s.to_string());
                    }
                }
            }
        }
        let mut aligned = BTreeMap::new();
        if let Some(map) = obj.get("aligned").and_then(|v| v.as_object()) {
            for (k, v) in map {
                if let Ok(pairs) = serde_json::from_value::<Vec<Vec<String>>>(v.clone()) {
                    aligned.insert(k.clone(), pairs);
                }
            }
        }
        if lines.is_empty() && aligned.is_empty() {
            None
        } else {
            Some(RomajiAssets { lines, aligned })
        }
    }

    pub fn delete(song_id: &str, directory: &Path) {
        if let Ok(path) = Self::file_path(song_id, directory) {
            let _ = fs::remove_file(path);
        }
    }

    fn write_atomic(data: &[u8], song_id: &str, directory: &Path) -> Result<(), LibraryError> {
        fs::create_dir_all(directory)
            .map_err(|e| LibraryError::new(format!("Cannot create romaji dir: {e}")))?;
        let dest = Self::file_path(song_id, directory)?;
        let temp = directory.join(format!("{song_id}.{}.part", uuid::Uuid::new_v4()));
        fs::write(&temp, data)
            .map_err(|e| LibraryError::new(format!("Cannot write romaji temp: {e}")))?;
        if dest.exists() {
            let _ = fs::remove_file(&dest);
        }
        if let Err(e) = fs::rename(&temp, &dest) {
            let _ = fs::remove_file(&temp);
            return Err(LibraryError::new(format!("Cannot save romaji file: {e}")));
        }
        Ok(())
    }
}

pub struct RomajiAligner;

impl RomajiAligner {
    const PAIR_TOLERANCE_MS: i64 = 50;
    const FALLBACK_TOLERANCE_MS: i64 = 1500;
    const MIN_MATCHED_LINES: usize = 3;
    const MIN_COVERAGE_RATIO: f64 = 0.40;

    pub fn normalize_lyric_line(text: &str) -> String {
        text.nfkc()
            .flat_map(char::to_lowercase)
            .filter(|c| c.is_alphanumeric())
            .collect()
    }

    pub fn clean_romaji(text: &str) -> String {
        text.split_whitespace().collect::<Vec<_>>().join(" ")
    }

    pub fn extract_lyric_lines(lyrics: &Lyrics) -> Vec<LyricLine> {
        let parsed = parse_lyrics_lines(lyrics);
        let timed: Vec<LyricLine> = parsed.iter().filter(|l| l.time.is_some()).cloned().collect();
        if !timed.is_empty() {
            return timed;
        }
        parsed
            .into_iter()
            .filter(|l| !JapaneseDetector::is_credit_or_meta_line(&l.text))
            .collect()
    }

    pub fn align(
        local_lines: &[LyricLine],
        netease_lrc: &str,
        netease_romalrc: &str,
    ) -> BTreeMap<String, String> {
        if local_lines.is_empty() || netease_romalrc.trim().is_empty() {
            return BTreeMap::new();
        }
        let ne_lrc: Vec<LyricLine> =
            parse_lyrics_lines(&parse_lyrics_text(netease_lrc, 0))
                .into_iter()
                .filter(|l| l.time.is_some())
                .collect();
        let ne_roma: Vec<LyricLine> =
            parse_lyrics_lines(&parse_lyrics_text(netease_romalrc, 0))
                .into_iter()
                .filter(|l| l.time.is_some())
                .collect();
        if ne_roma.is_empty() {
            return BTreeMap::new();
        }

        let mut by_norm_text: BTreeMap<String, String> = BTreeMap::new();
        let mut timed_romaji: Vec<(i64, String)> = Vec::new();
        let mut used_lrc = vec![false; ne_lrc.len()];

        for roma_line in &ne_roma {
            let Some(r_time) = roma_line.time else {
                continue;
            };
            let cleaned = Self::clean_romaji(&roma_line.text);
            if cleaned.is_empty() {
                continue;
            }
            timed_romaji.push((r_time, cleaned.clone()));

            let mut best_idx: Option<usize> = None;
            let mut best_diff = i64::MAX;
            for (i, candidate) in ne_lrc.iter().enumerate() {
                if used_lrc[i] {
                    continue;
                }
                let Some(l_time) = candidate.time else {
                    continue;
                };
                if JapaneseDetector::is_credit_or_meta_line(&candidate.text) {
                    continue;
                }
                let diff = (l_time - r_time).abs();
                if diff <= Self::PAIR_TOLERANCE_MS && diff < best_diff {
                    best_diff = diff;
                    best_idx = Some(i);
                }
            }
            if let Some(idx) = best_idx {
                used_lrc[idx] = true;
                let key = Self::normalize_lyric_line(&ne_lrc[idx].text);
                if !key.is_empty() {
                    by_norm_text.entry(key).or_insert(cleaned);
                }
            }
        }

        let mut aligned = BTreeMap::new();
        let mut total_jp = 0usize;
        let mut matched_jp = 0usize;

        for line in local_lines {
            if JapaneseDetector::is_credit_or_meta_line(&line.text) {
                continue;
            }
            let is_jp = JapaneseDetector::contains_japanese_char(&line.text);
            if is_jp {
                total_jp += 1;
            }
            let norm = Self::normalize_lyric_line(&line.text);
            let mut reading = if norm.is_empty() {
                None
            } else {
                by_norm_text.get(&norm).cloned()
            };

            if reading.is_none() && is_jp {
                if let Some(local_time) = line.time {
                    let mut best_diff = i64::MAX;
                    let mut best_roma = None;
                    for (cand_time, cand_roma) in &timed_romaji {
                        let diff = (*cand_time - local_time).abs();
                        if diff <= Self::FALLBACK_TOLERANCE_MS && diff < best_diff {
                            best_diff = diff;
                            best_roma = Some(cand_roma.clone());
                        }
                    }
                    reading = best_roma;
                }
            }

            if let Some(r) = reading {
                if !r.is_empty() {
                    aligned.insert(line.text.clone(), r);
                    if is_jp {
                        matched_jp += 1;
                    }
                }
            }
        }

        if total_jp == 0
            || matched_jp < Self::MIN_MATCHED_LINES
            || (matched_jp as f64) / (total_jp as f64) < Self::MIN_COVERAGE_RATIO
        {
            return BTreeMap::new();
        }
        aligned
    }
}
