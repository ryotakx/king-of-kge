use crate::import_files::sha256_file;
use crate::models::LibraryError;
use futures_util::StreamExt;
use reqwest::Client;
use serde::Serialize;
use std::fs::{self, File};
use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::time::{Duration, Instant};
use tokio::sync::watch;

pub const LATEST_RELEASE_API_URL: &str =
    "https://api.github.com/repos/ryotakx/king-of-kge/releases/latest";
pub const FALLBACK_RELEASE_PAGE: &str = "https://github.com/ryotakx/king-of-kge/releases";

#[derive(Debug, Clone, Serialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct ReleaseInfo {
    pub version: String,
    pub tag: String,
    pub notes: String,
    pub html_url: String,
    pub asset_name: Option<String>,
    pub asset_url: Option<String>,
    pub asset_size: u64,
    pub sha256_url: Option<String>,
}

#[derive(Debug, Clone, Serialize, PartialEq)]
#[serde(tag = "kind", rename_all = "camelCase")]
pub enum UpdaterState {
    Idle,
    Checking,
    UpToDate {
        version: String,
    },
    Available {
        info: ReleaseInfo,
    },
    Downloading {
        info: ReleaseInfo,
        progress: f64,
        written: u64,
        total: u64,
    },
    Verifying {
        info: ReleaseInfo,
    },
    Ready {
        info: ReleaseInfo,
        installer_path: String,
    },
    Failed {
        reason: String,
    },
}

pub fn is_trusted_github_url(raw: &str) -> bool {
    let Ok(url) = reqwest::Url::parse(raw) else {
        return false;
    };
    if url.scheme() != "https" {
        return false;
    }
    let Some(host) = url.host_str() else {
        return false;
    };
    let lower = host.to_ascii_lowercase();
    lower == "github.com"
        || lower == "api.github.com"
        || lower.ends_with(".githubusercontent.com")
}

pub fn is_newer_version(remote: &str, current: &str) -> bool {
    fn parts(raw: &str) -> Vec<u64> {
        let mut s = raw.trim().to_string();
        if s.to_ascii_lowercase().starts_with('v') {
            s.remove(0);
        }
        if let Some(cut) = s.find(|c| c == '-' || c == '+') {
            s.truncate(cut);
        }
        s.split('.').map(|p| p.parse::<u64>().unwrap_or(0)).collect()
    }
    let r = parts(remote);
    let c = parts(current);
    let len = r.len().max(c.len());
    for i in 0..len {
        let rv = r.get(i).copied().unwrap_or(0);
        let cv = c.get(i).copied().unwrap_or(0);
        if rv != cv {
            return rv > cv;
        }
    }
    false
}

pub fn parse_sha256_sum(text: &str, filename: &str) -> Option<String> {
    let target = Path::new(filename)
        .file_name()
        .and_then(|s| s.to_str())
        .unwrap_or(filename);
    for raw_line in text.lines() {
        let line = raw_line.trim();
        if line.is_empty() {
            continue;
        }
        let mut parts = line.splitn(2, |c: char| c == ' ' || c == '\t');
        let digest = parts.next()?.to_ascii_lowercase();
        let mut file = parts.next()?.trim();
        if let Some(rest) = file.strip_prefix('*') {
            file = rest;
        }
        let base = Path::new(file)
            .file_name()
            .and_then(|s| s.to_str())
            .unwrap_or(file);
        if (file == target || base == target)
            && digest.len() == 64
            && digest.bytes().all(|b| b.is_ascii_hexdigit())
        {
            return Some(digest);
        }
    }
    None
}

pub fn parse_release_payload(
    data: &[u8],
    asset_extensions: &[&str],
    preferred_keyword: &str,
) -> Result<ReleaseInfo, LibraryError> {
    let json: serde_json::Value = serde_json::from_slice(data)
        .map_err(|_| LibraryError::new("Unable to parse release information"))?;
    let tag = json
        .get("tag_name")
        .and_then(|v| v.as_str())
        .ok_or_else(|| LibraryError::new("Unable to parse release information"))?;
    let version = tag
        .strip_prefix('v')
        .or_else(|| tag.strip_prefix('V'))
        .unwrap_or(tag)
        .to_string();
    let notes = json
        .get("body")
        .and_then(|v| v.as_str())
        .unwrap_or("")
        .trim()
        .to_string();
    let html_url = json
        .get("html_url")
        .and_then(|v| v.as_str())
        .filter(|u| is_trusted_github_url(u))
        .unwrap_or(FALLBACK_RELEASE_PAGE)
        .to_string();

    let mut asset_name: Option<String> = None;
    let mut asset_url: Option<String> = None;
    let mut asset_size: u64 = 0;
    let mut sha256_url: Option<String> = None;

    if let Some(assets) = json.get("assets").and_then(|v| v.as_array()) {
        for asset in assets {
            let Some(name) = asset.get("name").and_then(|v| v.as_str()) else {
                continue;
            };
            let Some(raw_url) = asset.get("browser_download_url").and_then(|v| v.as_str()) else {
                continue;
            };
            if !is_trusted_github_url(raw_url) {
                continue;
            }
            if name == "SHA256SUMS.txt" {
                sha256_url = Some(raw_url.to_string());
                continue;
            }
            let lower = name.to_ascii_lowercase();
            let matches_ext = asset_extensions.iter().any(|ext| lower.ends_with(ext));
            if matches_ext
                && (asset_url.is_none() || lower.contains(&preferred_keyword.to_ascii_lowercase()))
            {
                asset_name = Some(name.to_string());
                asset_url = Some(raw_url.to_string());
                asset_size = asset.get("size").and_then(|v| v.as_u64()).unwrap_or(0);
            }
        }
    }

    Ok(ReleaseInfo {
        version,
        tag: tag.to_string(),
        notes,
        html_url,
        asset_name,
        asset_url,
        asset_size,
        sha256_url,
    })
}

pub async fn check_for_updates(current_version: &str) -> Result<UpdaterState, String> {
    let client = Client::builder()
        .timeout(Duration::from_secs(15))
        .build()
        .map_err(|e| e.to_string())?;
    let resp = client
        .get(LATEST_RELEASE_API_URL)
        .header("Accept", "application/vnd.github+json")
        .header("User-Agent", format!("KingOfKge/{current_version}"))
        .send()
        .await
        .map_err(|e| e.to_string())?;
    let code = resp.status().as_u16();
    if code == 404 {
        return Ok(UpdaterState::UpToDate {
            version: current_version.to_string(),
        });
    }
    if !(200..300).contains(&code) {
        return Err(format!("GitHub returned HTTP {code}"));
    }
    let data = resp.bytes().await.map_err(|e| e.to_string())?;
    let info = parse_release_payload(&data, &[".exe", ".msi"], "windows")
        .map_err(|e| e.message)?;
    if is_newer_version(&info.version, current_version) {
        Ok(UpdaterState::Available { info })
    } else {
        Ok(UpdaterState::UpToDate {
            version: current_version.to_string(),
        })
    }
}

pub async fn download_and_verify_installer(
    info: &ReleaseInfo,
    cache_dir: &Path,
    mut cancel_rx: watch::Receiver<bool>,
    on_state: Arc<dyn Fn(UpdaterState) + Send + Sync>,
) -> Result<PathBuf, String> {
    let Some(asset_url) = info.asset_url.as_ref() else {
        return Err("No installer asset available".to_string());
    };
    let Some(asset_name) = info.asset_name.as_ref() else {
        return Err("No installer filename available".to_string());
    };
    let Some(sha_url) = info.sha256_url.as_ref() else {
        return Err("SHA256SUMS.txt missing from release".to_string());
    };
    if !is_trusted_github_url(asset_url) || !is_trusted_github_url(sha_url) {
        return Err("Untrusted release URL".to_string());
    }

    let updates_dir = cache_dir.join("KareokeUpdates");
    if let Ok(entries) = fs::read_dir(&updates_dir) {
        for ent in entries.flatten() {
            let _ = fs::remove_file(ent.path());
        }
    }
    fs::create_dir_all(&updates_dir).map_err(|e| e.to_string())?;

    let safe_name = Path::new(asset_name)
        .file_name()
        .and_then(|s| s.to_str())
        .unwrap_or("KingOfKge-Setup.exe");
    let part_path = updates_dir.join(format!("{safe_name}.part"));
    let dest_path = updates_dir.join(safe_name);

    let client = Client::builder()
        .connect_timeout(Duration::from_secs(30))
        .timeout(Duration::from_secs(600))
        .redirect(reqwest::redirect::Policy::custom(|attempt| {
            if attempt.previous().len() > 5 || !is_trusted_github_url(attempt.url().as_str()) {
                attempt.stop()
            } else {
                attempt.follow()
            }
        }))
        .build()
        .map_err(|e| e.to_string())?;

    let resp = client
        .get(asset_url)
        .header(
            "User-Agent",
            format!("KingOfKge/{}", env!("CARGO_PKG_VERSION")),
        )
        .send()
        .await
        .map_err(|e| e.to_string())?;
    if !resp.status().is_success() || !is_trusted_github_url(resp.url().as_str()) {
        return Err(format!("GitHub returned HTTP {}", resp.status().as_u16()));
    }

    let total = resp.content_length().unwrap_or(info.asset_size);
    let mut file = File::create(&part_path).map_err(|e| e.to_string())?;
    let mut written: u64 = 0;
    let mut last_notify = Instant::now();
    let mut stream = resp.bytes_stream();

    loop {
        let next = tokio::select! {
            _ = cancel_rx.changed() => {
                if *cancel_rx.borrow() {
                    drop(file);
                    let _ = fs::remove_file(&part_path);
                    return Err("Cancelled".to_string());
                }
                continue;
            }
            chunk = stream.next() => chunk,
        };
        let Some(chunk_res) = next else {
            break;
        };
        let chunk = chunk_res.map_err(|e| e.to_string())?;
        written += chunk.len() as u64;
        file.write_all(&chunk).map_err(|e| e.to_string())?;
        if last_notify.elapsed() >= Duration::from_millis(100) || (total > 0 && written >= total) {
            last_notify = Instant::now();
            let progress = if total > 0 {
                (written as f64 / total as f64).clamp(0.0, 1.0)
            } else {
                0.0
            };
            (on_state)(UpdaterState::Downloading {
                info: info.clone(),
                progress,
                written,
                total,
            });
        }
    }
    file.flush()
        .and_then(|()| file.sync_all())
        .map_err(|e| e.to_string())?;
    drop(file);

    (on_state)(UpdaterState::Verifying { info: info.clone() });

    let sha_resp = client
        .get(sha_url)
        .header(
            "User-Agent",
            format!("KingOfKge/{}", env!("CARGO_PKG_VERSION")),
        )
        .send()
        .await
        .map_err(|e| e.to_string())?;
    if !sha_resp.status().is_success() || !is_trusted_github_url(sha_resp.url().as_str()) {
        let _ = fs::remove_file(&part_path);
        return Err("Installer SHA-256 verification failed".to_string());
    }
    let sha_text = sha_resp.text().await.map_err(|e| e.to_string())?;
    let expected = parse_sha256_sum(&sha_text, safe_name).ok_or_else(|| {
        let _ = fs::remove_file(&part_path);
        "Installer checksum missing".to_string()
    })?;
    let actual = sha256_file(&part_path, false).map_err(|e| e.message)?;
    if actual != expected {
        let _ = fs::remove_file(&part_path);
        return Err("Installer SHA-256 checksum mismatch".to_string());
    }
    if dest_path.exists() {
        let _ = fs::remove_file(&dest_path);
    }
    fs::rename(&part_path, &dest_path).map_err(|e| e.to_string())?;
    Ok(dest_path)
}
