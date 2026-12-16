use crate::lyrics::{
    parse_lyrics_lines, parse_lyrics_text, JapaneseDetector, RomajiAligner, RomajiStore,
};
use crate::models::{LyricLine, Song};
use parking_lot::Mutex;
use regex::Regex;
use reqwest::Client;
use std::collections::{BTreeMap, HashSet};
use std::path::Path;
use std::sync::{Arc, OnceLock};
use std::time::Duration;
use unicode_normalization::UnicodeNormalization;

#[derive(Debug, Clone, Copy, PartialEq, Eq, serde::Serialize)]
#[serde(rename_all = "camelCase")]
pub enum ManualFetchOutcome {
    LyricsAndRomajiAdded,
    LyricsAdded,
    RomajiAdded,
    NotFoundLyrics,
    NotFoundRomaji,
    NetworkError,
    AlreadyComplete,
}

#[derive(Debug, Clone)]
pub struct FetchLyricsResult {
    pub lyrics_text: Option<String>,
    pub source: Option<String>,
    pub is_synced: bool,
    pub netease_lrc: Option<String>,
    pub netease_romalrc: Option<String>,
    pub network_or_rate_limit_error: bool,
}

#[derive(Debug, Clone)]
pub struct FetchRomajiResult {
    pub lines: BTreeMap<String, String>,
    pub network_or_rate_limit_error: bool,
}

pub struct LyricsFetcher;

impl LyricsFetcher {
    const TIMEOUT_SECS: u64 = 8;
    const MAX_RESPONSE_BYTES: usize = 2 * 1024 * 1024;
    const VERSION_TAGS: &'static [&'static str] = &[
        "live",
        "现场",
        "現場",
        "cover",
        "翻唱",
        "instrumental",
        "伴奏",
        "offvocal",
        "karaoke",
        "remix",
        "dj",
        "acoustic",
    ];

    fn unsearchable_re() -> &'static Regex {
        static RE: OnceLock<Regex> = OnceLock::new();
        RE.get_or_init(|| {
            Regex::new(r"(?i)^(?:track|audio|recording|song|untitled)[\s_-]*\d*$").unwrap()
        })
    }

    fn paren_suffix_re() -> &'static Regex {
        static RE: OnceLock<Regex> = OnceLock::new();
        RE.get_or_init(|| {
            Regex::new(r"(?i)\s*[\[(（【](?:remaster(?:ed)?|feat\.?[^\])）】]*|ft\.?[^\])）】]*|ver\.?[^\])）】]*|explicit|clean|deluxe|bonus)[\])）】]\s*$").unwrap()
        })
    }

    pub fn is_searchable_title(title: &str) -> bool {
        let clean: String = title.nfkc().collect();
        let trimmed = clean.trim();
        if trimmed.is_empty() || Self::unsearchable_re().is_match(trimmed) {
            return false;
        }
        trimmed.chars().any(|c| c.is_alphabetic())
    }

    pub fn normalize_for_match(text: &str) -> String {
        let mut s: String = text
            .nfkc()
            .collect::<String>()
            .trim()
            .to_lowercase()
            .replace('（', "(")
            .replace('）', ")")
            .replace('【', "[")
            .replace('】', "]");
        let stripped = Self::paren_suffix_re().replace_all(&s, "").trim().to_string();
        if !stripped.is_empty() {
            s = stripped;
        }
        s.split_whitespace().collect::<Vec<_>>().join(" ")
    }

    pub fn extract_version_tags(text: &str) -> HashSet<String> {
        let lower: String = text.nfkc().collect::<String>().to_lowercase();
        let mut tags = HashSet::new();
        if lower.replace(' ', "").contains("offvocal") {
            tags.insert("offvocal".to_string());
        }
        for tok in lower.split(|c: char| !c.is_alphanumeric()) {
            if Self::VERSION_TAGS.contains(&tok) {
                tags.insert(tok.to_string());
            }
        }
        for tag in ["现场", "現場", "翻唱", "伴奏"] {
            if lower.contains(tag) {
                tags.insert(tag.to_string());
            }
        }
        tags
    }

    pub fn artist_tokens(artist: &str) -> Vec<String> {
        static FEAT_RE: OnceLock<Regex> = OnceLock::new();
        let re = FEAT_RE.get_or_init(|| Regex::new(r"(?i)\b(?:feat|ft)\.?\b").unwrap());
        let nfkc: String = artist.nfkc().collect();
        let trimmed = nfkc.trim();
        if trimmed.is_empty() {
            return Vec::new();
        }
        let replaced = re.replace_all(trimmed, "/");
        replaced
            .split(|c| matches!(c, '/' | ',' | '、' | '&' | ';'))
            .map(|s| s.trim().to_lowercase())
            .filter(|s| !s.is_empty())
            .collect()
    }

    fn compact_alnum(text: &str) -> String {
        text.nfkc()
            .flat_map(char::to_lowercase)
            .filter(|c| c.is_alphanumeric())
            .collect()
    }

    fn similarity(a: &str, b: &str) -> f64 {
        let ac: Vec<char> = a.chars().collect();
        let bc: Vec<char> = b.chars().collect();
        let max_len = ac.len().max(bc.len());
        if max_len == 0 {
            return 1.0;
        }
        let mut prev: Vec<usize> = (0..=bc.len()).collect();
        let mut curr = vec![0usize; bc.len() + 1];
        for i in 1..=ac.len() {
            curr[0] = i;
            for j in 1..=bc.len() {
                let cost = usize::from(ac[i - 1] != bc[j - 1]);
                curr[j] = (curr[j - 1] + 1).min(prev[j] + 1).min(prev[j - 1] + cost);
            }
            std::mem::swap(&mut prev, &mut curr);
        }
        1.0 - (prev[bc.len()] as f64) / (max_len as f64)
    }

    pub fn score_candidate(
        local_title: &str,
        local_artist: &str,
        local_duration_sec: f64,
        cand_title: &str,
        cand_artist: &str,
        cand_duration_sec: f64,
    ) -> f64 {
        if cand_title.trim().is_empty() {
            return -1.0;
        }
        if local_duration_sec > 0.0 && cand_duration_sec > 0.0 {
            let tol = 5.0_f64.max(local_duration_sec * 0.04);
            if (cand_duration_sec - local_duration_sec).abs() > tol {
                return -1.0;
            }
        }
        let local_versions = Self::extract_version_tags(local_title);
        let cand_versions = Self::extract_version_tags(cand_title);
        if cand_versions.iter().any(|t| !local_versions.contains(t)) {
            return -1.0;
        }
        let compact_local = Self::compact_alnum(&Self::normalize_for_match(local_title));
        let compact_cand = Self::compact_alnum(&Self::normalize_for_match(cand_title));
        if compact_local.is_empty() || compact_cand.is_empty() {
            return -1.0;
        }

        let mut score = if compact_local == compact_cand {
            100.0
        } else if compact_local.chars().count().min(compact_cand.chars().count()) >= 2
            && (compact_cand.contains(&compact_local) || compact_local.contains(&compact_cand))
        {
            82.0
        } else {
            let sim = Self::similarity(&compact_local, &compact_cand);
            if sim < 0.72 {
                return -1.0;
            }
            sim * 80.0
        };

        let local_artists = Self::artist_tokens(local_artist);
        if !local_artists.is_empty() {
            let compact_cand_artist = Self::compact_alnum(cand_artist);
            if compact_cand_artist.is_empty() {
                return -1.0;
            }
            let matched = local_artists.iter().any(|tok| {
                let ct = Self::compact_alnum(tok);
                !ct.is_empty()
                    && (compact_cand_artist.contains(&ct) || ct.contains(&compact_cand_artist))
            });
            if !matched {
                return -1.0;
            }
            score += 20.0;
        }

        if local_duration_sec > 0.0 && cand_duration_sec > 0.0 {
            score -= (cand_duration_sec - local_duration_sec).abs() * 0.5;
        }
        score
    }

    pub fn is_valid_lyrics_content(raw_lyrics: &str) -> bool {
        static TS_RE: OnceLock<Regex> = OnceLock::new();
        let ts_re =
            TS_RE.get_or_init(|| Regex::new(r"\[\d{1,3}:\d{2}(?:[.:]\d{1,3})?\]").unwrap());
        let trimmed = raw_lyrics.trim();
        if trimmed.is_empty() {
            return false;
        }
        let normalized = parse_lyrics_text(trimmed, 0).normalized;
        let mut valid_lines = 0usize;
        let mut total_chars = 0usize;
        for line in normalized.lines() {
            let stripped = ts_re.replace_all(line, "").trim().to_string();
            if stripped.is_empty() || JapaneseDetector::is_credit_or_meta_line(&stripped) {
                continue;
            }
            let lower = stripped.to_lowercase();
            if lower == "instrumental" || lower == "纯音乐" {
                continue;
            }
            valid_lines += 1;
            total_chars += stripped.chars().count();
        }
        valid_lines >= 3 && total_chars >= 20
    }

    pub fn looks_bilingual_or_noisy_lyrics(synced_lyrics: &str) -> bool {
        let timed: Vec<LyricLine> = parse_lyrics_lines(&parse_lyrics_text(synced_lyrics, 0))
            .into_iter()
            .filter(|l| l.time.is_some())
            .collect();
        if timed.len() < 4 {
            return false;
        }
        let mut same_ts = 0usize;
        let mut arrow_lines = 0usize;
        for i in 0..timed.len() {
            if timed[i].text.contains('→') {
                arrow_lines += 1;
            }
            if i > 0 {
                if let (Some(prev), Some(curr)) = (timed[i - 1].time, timed[i].time) {
                    if (curr - prev).abs() <= 20 {
                        same_ts += 1;
                    }
                }
            }
        }
        same_ts * 5 >= timed.len() || arrow_lines >= 3
    }

    fn http_client() -> Result<Client, ()> {
        Client::builder()
            .timeout(Duration::from_secs(Self::TIMEOUT_SECS))
            .build()
            .map_err(|_| ())
    }

    async fn http_get(
        client: &Client,
        url: reqwest::Url,
        user_agent: &str,
        referer: Option<&str>,
    ) -> Result<(u16, Vec<u8>), ()> {
        if url.scheme() != "https" {
            return Err(());
        }
        let mut req = client
            .get(url)
            .header("Accept", "application/json")
            .header("User-Agent", user_agent);
        if let Some(r) = referer {
            req = req.header("Referer", r);
        }
        let resp = req.send().await.map_err(|_| ())?;
        let status = resp.status().as_u16();
        if status == 403 || status == 429 || status >= 500 {
            return Err(());
        }
        let bytes = resp.bytes().await.map_err(|_| ())?;
        if bytes.len() > Self::MAX_RESPONSE_BYTES {
            return Err(());
        }
        Ok((status, bytes.to_vec()))
    }

    async fn query_lrclib(
        client: &Client,
        title: &str,
        artist: &str,
        duration_sec: f64,
    ) -> Result<Vec<(f64, serde_json::Value)>, ()> {
        let ua = format!(
            "KingOfKge/{} (https://github.com/ryotakx/king-of-kge)",
            env!("CARGO_PKG_VERSION")
        );
        let primary_artist = Self::artist_tokens(artist).into_iter().next().unwrap_or_default();
        let mut out: Vec<(f64, serde_json::Value)> = Vec::new();
        let mut seen = HashSet::new();

        if !primary_artist.is_empty() && duration_sec > 0.0 {
            let mut url = reqwest::Url::parse("https://lrclib.net/api/get").map_err(|_| ())?;
            url.query_pairs_mut()
                .append_pair("track_name", title)
                .append_pair("artist_name", &primary_artist)
                .append_pair("duration", &(duration_sec.round() as i64).to_string());
            if let Ok((200, data)) = Self::http_get(client, url, &ua, None).await {
                if let Ok(obj) = serde_json::from_slice::<serde_json::Value>(&data) {
                    let id = obj.get("id").and_then(|v| v.as_i64());
                    if id.map_or(true, |x| seen.insert(x)) {
                        Self::add_lrclib_candidate(&mut out, obj, title, artist, duration_sec);
                    }
                }
            }
        }

        let has_clean_synced = out.iter().any(|(_, obj)| {
            obj.get("syncedLyrics")
                .and_then(|v| v.as_str())
                .map(|s| !s.trim().is_empty() && !Self::looks_bilingual_or_noisy_lyrics(s))
                .unwrap_or(false)
        });

        if !has_clean_synced {
            let mut url = reqwest::Url::parse("https://lrclib.net/api/search").map_err(|_| ())?;
            {
                let mut q = url.query_pairs_mut();
                q.append_pair("track_name", title);
                if !primary_artist.is_empty() {
                    q.append_pair("artist_name", &primary_artist);
                }
            }
            if let Ok((200, data)) = Self::http_get(client, url, &ua, None).await {
                if let Ok(arr) = serde_json::from_slice::<Vec<serde_json::Value>>(&data) {
                    for obj in arr {
                        if let Some(id) = obj.get("id").and_then(|v| v.as_i64()) {
                            if !seen.insert(id) {
                                continue;
                            }
                        }
                        Self::add_lrclib_candidate(&mut out, obj, title, artist, duration_sec);
                    }
                }
            }
        }

        out.sort_by(|a, b| b.0.total_cmp(&a.0));
        Ok(out)
    }

    fn add_lrclib_candidate(
        out: &mut Vec<(f64, serde_json::Value)>,
        obj: serde_json::Value,
        local_title: &str,
        local_artist: &str,
        local_duration_sec: f64,
    ) {
        if obj.get("instrumental").and_then(|v| v.as_bool()) == Some(true) {
            return;
        }
        let cand_title = obj.get("trackName").and_then(|v| v.as_str()).unwrap_or("");
        let cand_artist = obj.get("artistName").and_then(|v| v.as_str()).unwrap_or("");
        let cand_dur = obj.get("duration").and_then(|v| v.as_f64()).unwrap_or(0.0);
        let mut score = Self::score_candidate(
            local_title,
            local_artist,
            local_duration_sec,
            cand_title,
            cand_artist,
            cand_dur,
        );
        if score >= 0.0 {
            if let Some(synced) = obj.get("syncedLyrics").and_then(|v| v.as_str()) {
                if !synced.is_empty() {
                    score += 10.0;
                    if Self::looks_bilingual_or_noisy_lyrics(synced) {
                        score -= 35.0;
                    }
                }
            }
            out.push((score, obj));
        }
    }

    async fn query_netease_candidates(
        client: &Client,
        title: &str,
        artist: &str,
        duration_sec: f64,
    ) -> Result<Vec<(f64, serde_json::Value)>, ()> {
        let primary_artist = Self::artist_tokens(artist).into_iter().next().unwrap_or_default();
        let query = if primary_artist.is_empty() {
            title.to_string()
        } else {
            format!("{title} {primary_artist}")
        };
        let mut url =
            reqwest::Url::parse("https://music.163.com/api/search/get/web").map_err(|_| ())?;
        url.query_pairs_mut()
            .append_pair("s", &query)
            .append_pair("type", "1")
            .append_pair("limit", "8");
        let (status, data) =
            Self::http_get(client, url, "Mozilla/5.0", Some("https://music.163.com/")).await?;
        if status != 200 {
            return Ok(Vec::new());
        }
        let Ok(root) = serde_json::from_slice::<serde_json::Value>(&data) else {
            return Ok(Vec::new());
        };
        if let Some(code) = root.get("code").and_then(|v| v.as_i64()) {
            if code == -460 || code == 406 || code == 429 || code >= 500 {
                return Err(());
            }
        }
        let Some(songs) = root
            .get("result")
            .and_then(|r| r.get("songs"))
            .and_then(|s| s.as_array())
        else {
            return Ok(Vec::new());
        };
        let mut out = Vec::new();
        for s in songs {
            let cand_title = s.get("name").and_then(|v| v.as_str()).unwrap_or("");
            let cand_dur = s.get("duration").and_then(|v| v.as_f64()).unwrap_or(0.0) / 1000.0;
            let cand_artist = s
                .get("artists")
                .and_then(|a| a.as_array())
                .map(|arr| {
                    arr.iter()
                        .filter_map(|it| it.get("name").and_then(|v| v.as_str()))
                        .collect::<Vec<_>>()
                        .join(" / ")
                })
                .unwrap_or_default();
            let score = Self::score_candidate(
                title,
                artist,
                duration_sec,
                cand_title,
                &cand_artist,
                cand_dur,
            );
            if score >= 0.0 {
                out.push((score, s.clone()));
            }
        }
        out.sort_by(|a, b| b.0.total_cmp(&a.0));
        Ok(out)
    }

    async fn fetch_netease_lyric_json(
        client: &Client,
        song_id: i64,
    ) -> Result<Option<serde_json::Value>, ()> {
        let mut url = reqwest::Url::parse("https://music.163.com/api/song/lyric").map_err(|_| ())?;
        url.query_pairs_mut()
            .append_pair("id", &song_id.to_string())
            .append_pair("lv", "-1")
            .append_pair("tv", "-1")
            .append_pair("rv", "-1");
        let (status, data) =
            Self::http_get(client, url, "Mozilla/5.0", Some("https://music.163.com/")).await?;
        if status != 200 {
            return Ok(None);
        }
        let Ok(root) = serde_json::from_slice::<serde_json::Value>(&data) else {
            return Ok(None);
        };
        if let Some(code) = root.get("code").and_then(|v| v.as_i64()) {
            if code == -460 || code == 406 || code == 429 || code >= 500 {
                return Err(());
            }
        }
        Ok(Some(root))
    }

    pub async fn fetch_lyrics(title: &str, artist: &str, duration_sec: f64) -> FetchLyricsResult {
        if !Self::is_searchable_title(title) {
            return FetchLyricsResult {
                lyrics_text: None,
                source: None,
                is_synced: false,
                netease_lrc: None,
                netease_romalrc: None,
                network_or_rate_limit_error: false,
            };
        }
        let Ok(client) = Self::http_client() else {
            return FetchLyricsResult {
                lyrics_text: None,
                source: None,
                is_synced: false,
                netease_lrc: None,
                netease_romalrc: None,
                network_or_rate_limit_error: true,
            };
        };

        let mut best_plain: Option<String> = None;
        let mut had_error = false;

        match Self::query_lrclib(&client, title, artist, duration_sec).await {
            Ok(cands) => {
                for (_, obj) in cands {
                    if let Some(synced) = obj.get("syncedLyrics").and_then(|v| v.as_str()) {
                        let parsed = parse_lyrics_lines(&parse_lyrics_text(synced, 0));
                        if !synced.trim().is_empty()
                            && parsed.iter().any(|l| l.time.is_some())
                            && Self::is_valid_lyrics_content(synced)
                        {
                            return FetchLyricsResult {
                                lyrics_text: Some(synced.to_string()),
                                source: Some("lrclib".to_string()),
                                is_synced: true,
                                netease_lrc: None,
                                netease_romalrc: None,
                                network_or_rate_limit_error: false,
                            };
                        }
                    }
                    if best_plain.is_none() {
                        if let Some(plain) = obj.get("plainLyrics").and_then(|v| v.as_str()) {
                            if Self::is_valid_lyrics_content(plain) {
                                best_plain = Some(plain.to_string());
                            }
                        }
                    }
                }
            }
            Err(()) => had_error = true,
        }

        match Self::query_netease_candidates(&client, title, artist, duration_sec).await {
            Ok(cands) => {
                for (_, obj) in cands.into_iter().take(3) {
                    let Some(id) = obj.get("id").and_then(|v| v.as_i64()) else {
                        continue;
                    };
                    match Self::fetch_netease_lyric_json(&client, id).await {
                        Ok(Some(resp)) => {
                            let raw_lrc = resp
                                .get("lrc")
                                .and_then(|v| v.get("lyric"))
                                .and_then(|v| v.as_str())
                                .unwrap_or("");
                            let norm = parse_lyrics_text(raw_lrc, 0).normalized;
                            let lines = parse_lyrics_lines(&parse_lyrics_text(&norm, 0));
                            if lines.iter().any(|l| l.time.is_some())
                                && Self::is_valid_lyrics_content(&norm)
                            {
                                let roma = resp
                                    .get("romalrc")
                                    .and_then(|v| v.get("lyric"))
                                    .and_then(|v| v.as_str())
                                    .filter(|s| !s.trim().is_empty())
                                    .map(str::to_string);
                                return FetchLyricsResult {
                                    lyrics_text: Some(norm.clone()),
                                    source: Some("netease".to_string()),
                                    is_synced: true,
                                    netease_lrc: Some(norm),
                                    netease_romalrc: roma,
                                    network_or_rate_limit_error: false,
                                };
                            }
                        }
                        Ok(None) => {}
                        Err(()) => had_error = true,
                    }
                }
            }
            Err(()) => had_error = true,
        }

        if let Some(plain) = best_plain {
            return FetchLyricsResult {
                lyrics_text: Some(plain),
                source: Some("lrclib".to_string()),
                is_synced: false,
                netease_lrc: None,
                netease_romalrc: None,
                network_or_rate_limit_error: false,
            };
        }

        FetchLyricsResult {
            lyrics_text: None,
            source: None,
            is_synced: false,
            netease_lrc: None,
            netease_romalrc: None,
            network_or_rate_limit_error: had_error,
        }
    }

    pub async fn fetch_netease_romaji(
        title: &str,
        artist: &str,
        duration_sec: f64,
        local_lines: &[LyricLine],
    ) -> FetchRomajiResult {
        if !Self::is_searchable_title(title) || local_lines.is_empty() {
            return FetchRomajiResult {
                lines: BTreeMap::new(),
                network_or_rate_limit_error: false,
            };
        }
        let Ok(client) = Self::http_client() else {
            return FetchRomajiResult {
                lines: BTreeMap::new(),
                network_or_rate_limit_error: true,
            };
        };
        let Ok(cands) = Self::query_netease_candidates(&client, title, artist, duration_sec).await
        else {
            return FetchRomajiResult {
                lines: BTreeMap::new(),
                network_or_rate_limit_error: true,
            };
        };
        for (_, obj) in cands.into_iter().take(3) {
            let Some(id) = obj.get("id").and_then(|v| v.as_i64()) else {
                continue;
            };
            let Ok(Some(resp)) = Self::fetch_netease_lyric_json(&client, id).await else {
                return FetchRomajiResult {
                    lines: BTreeMap::new(),
                    network_or_rate_limit_error: true,
                };
            };
            let raw_lrc = resp
                .get("lrc")
                .and_then(|v| v.get("lyric"))
                .and_then(|v| v.as_str())
                .unwrap_or("");
            let raw_roma = resp
                .get("romalrc")
                .and_then(|v| v.get("lyric"))
                .and_then(|v| v.as_str())
                .unwrap_or("");
            if raw_roma.trim().is_empty() {
                continue;
            }
            let aligned = RomajiAligner::align(local_lines, raw_lrc, raw_roma);
            if !aligned.is_empty() {
                return FetchRomajiResult {
                    lines: aligned,
                    network_or_rate_limit_error: false,
                };
            }
        }
        FetchRomajiResult {
            lines: BTreeMap::new(),
            network_or_rate_limit_error: false,
        }
    }
}

pub trait LyricsStoreBackend: Send + Sync {
    fn get_song(&self, id: &str) -> Option<Song>;
    fn store_auto_lyrics(&self, text: &str, song_id: &str) -> Result<bool, crate::models::LibraryError>;
    fn romaji_dir(&self) -> &Path;
}

pub struct AutoLyricsCoordinator {
    in_flight: Arc<Mutex<HashSet<String>>>,
}

impl Default for AutoLyricsCoordinator {
    fn default() -> Self {
        Self::new()
    }
}

impl AutoLyricsCoordinator {
    pub fn new() -> Self {
        Self {
            in_flight: Arc::new(Mutex::new(HashSet::new())),
        }
    }

    pub async fn enqueue_auto<S, F>(
        &self,
        song_ids: Vec<String>,
        store: Arc<S>,
        mut on_enriched: F,
    ) where
        S: LyricsStoreBackend + 'static,
        F: FnMut(String, bool, bool) + Send + 'static,
    {
        let accepted: Vec<String> = {
            let mut guard = self.in_flight.lock();
            song_ids
                .into_iter()
                .filter(|id| !id.is_empty() && guard.insert(id.clone()))
                .collect()
        };
        if accepted.is_empty() {
            return;
        }
        let in_flight = Arc::clone(&self.in_flight);
        let mut circuit_tripped = false;
        for (idx, id) in accepted.iter().enumerate() {
            if circuit_tripped {
                break;
            }
            if idx > 0 {
                tokio::time::sleep(Duration::from_millis(300)).await;
            }
            let res = Self::process_song(id, store.as_ref()).await;
            if res.network_error {
                circuit_tripped = true;
            } else if res.lyrics_added || res.romaji_added {
                on_enriched(id.clone(), res.lyrics_added, res.romaji_added);
            }
        }
        let mut guard = in_flight.lock();
        for id in &accepted {
            guard.remove(id);
        }
    }

    pub async fn fetch_manual<S: LyricsStoreBackend + ?Sized>(
        &self,
        song_id: &str,
        store: &S,
    ) -> ManualFetchOutcome {
        let had_lyrics = store
            .get_song(song_id)
            .and_then(|s| s.lyrics)
            .is_some();
        let res = Self::process_song(song_id, store).await;
        if res.lyrics_added && res.romaji_added {
            return ManualFetchOutcome::LyricsAndRomajiAdded;
        }
        if res.lyrics_added {
            return ManualFetchOutcome::LyricsAdded;
        }
        if res.romaji_added {
            return ManualFetchOutcome::RomajiAdded;
        }
        if res.already_complete {
            return ManualFetchOutcome::AlreadyComplete;
        }
        if res.network_error {
            return ManualFetchOutcome::NetworkError;
        }
        if had_lyrics {
            ManualFetchOutcome::NotFoundRomaji
        } else {
            ManualFetchOutcome::NotFoundLyrics
        }
    }

    async fn process_song<S: LyricsStoreBackend + ?Sized>(id: &str, store: &S) -> ProcessResult {
        let Some(mut song) = store.get_song(id) else {
            return ProcessResult::default();
        };
        let mut lyrics_added = false;
        let mut romaji_added = false;
        let mut network_error = false;
        let mut cached_ne_lrc = None;
        let mut cached_ne_roma = None;

        if song.lyrics.is_none() {
            let fetched = LyricsFetcher::fetch_lyrics(&song.title, &song.artist, song.duration_sec()).await;
            network_error = fetched.network_or_rate_limit_error;
            if let Some(text) = fetched.lyrics_text {
                if store.store_auto_lyrics(&text, id).unwrap_or(false) {
                    lyrics_added = true;
                    cached_ne_lrc = fetched.netease_lrc;
                    cached_ne_roma = fetched.netease_romalrc;
                }
                if let Some(refreshed) = store.get_song(id) {
                    song = refreshed;
                }
            }
        }

        let Some(ref current_lyrics) = song.lyrics else {
            return ProcessResult {
                lyrics_added: false,
                romaji_added: false,
                network_error,
                already_complete: false,
            };
        };
        if !JapaneseDetector::is_japanese_lyrics(&current_lyrics.normalized) {
            return ProcessResult {
                lyrics_added,
                romaji_added: false,
                network_error,
                already_complete: !lyrics_added,
            };
        }
        if RomajiStore::exists(&song.id, store.romaji_dir()) {
            return ProcessResult {
                lyrics_added,
                romaji_added: false,
                network_error,
                already_complete: !lyrics_added,
            };
        }

        let local_lines = RomajiAligner::extract_lyric_lines(current_lyrics);
        let mut aligned = match (&cached_ne_lrc, &cached_ne_roma) {
            (Some(lrc), Some(roma)) => RomajiAligner::align(&local_lines, lrc, roma),
            _ => BTreeMap::new(),
        };
        if aligned.is_empty() {
            let roma_res = LyricsFetcher::fetch_netease_romaji(
                &song.title,
                &song.artist,
                song.duration_sec(),
                &local_lines,
            )
            .await;
            network_error = network_error || roma_res.network_or_rate_limit_error;
            aligned = roma_res.lines;
        }
        if !aligned.is_empty()
            && RomajiStore::save(&aligned, "netease", id, store.romaji_dir()).is_ok()
        {
            romaji_added = true;
        }

        ProcessResult {
            lyrics_added,
            romaji_added,
            network_error,
            already_complete: false,
        }
    }
}

#[derive(Default)]
struct ProcessResult {
    lyrics_added: bool,
    romaji_added: bool,
    network_error: bool,
    already_complete: bool,
}
