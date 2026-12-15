use crate::models::{KeepAwakeReason, KeepAwakeState};
use directories::BaseDirs;
use parking_lot::Mutex;
use std::collections::HashSet;
use std::net::{IpAddr, Ipv4Addr};
use std::path::PathBuf;

pub struct AppDirectories {
    pub support_root: PathBuf,
    pub cache_root: PathBuf,
    pub models_dir: PathBuf,
    pub preferences_file: PathBuf,
}

impl AppDirectories {
    pub fn resolve_default() -> Self {
        let base = BaseDirs::new();
        let data_local = base
            .as_ref()
            .map(|b| b.data_local_dir().to_path_buf())
            .unwrap_or_else(|| std::env::temp_dir());
        let support_root = data_local.join("KingOfKge");
        let cache_root = support_root.join("Cache");
        let models_dir = support_root.join("Models");
        let preferences_file = support_root.join("Preferences.json");
        Self {
            support_root,
            cache_root,
            models_dir,
            preferences_file,
        }
    }
}

/// Prevents Windows idle display sleep while singing practice or LAN sync transfer is active.
pub struct DisplaySleepInhibitor {
    state: Mutex<KeepAwakeState>,
}

impl Default for DisplaySleepInhibitor {
    fn default() -> Self {
        Self::new()
    }
}

impl DisplaySleepInhibitor {
    pub fn new() -> Self {
        Self {
            state: Mutex::new(KeepAwakeState::default()),
        }
    }

    pub fn set_reason(&self, reason: KeepAwakeReason, active: bool) -> bool {
        let mut st = self.state.lock();
        let was_active = st.is_active();
        let is_active = st.set(reason, active);
        if was_active != is_active {
            apply_os_keep_awake(is_active);
        }
        is_active
    }

    pub fn is_active(&self) -> bool {
        self.state.lock().is_active()
    }
}

impl Drop for DisplaySleepInhibitor {
    fn drop(&mut self) {
        if self.state.lock().is_active() {
            apply_os_keep_awake(false);
        }
    }
}

#[cfg(windows)]
fn apply_os_keep_awake(active: bool) {
    use windows::Win32::System::Power::{
        SetThreadExecutionState, ES_CONTINUOUS, ES_DISPLAY_REQUIRED, ES_SYSTEM_REQUIRED,
    };
    unsafe {
        if active {
            SetThreadExecutionState(ES_CONTINUOUS | ES_DISPLAY_REQUIRED | ES_SYSTEM_REQUIRED);
        } else {
            SetThreadExecutionState(ES_CONTINUOUS);
        }
    }
}

#[cfg(not(windows))]
fn apply_os_keep_awake(_active: bool) {}

fn is_virtual_interface_name(name: &str) -> bool {
    const VIRTUAL_KEYWORDS: &[&str] = &[
        "vethernet",
        "wsl",
        "hyper-v",
        "docker",
        "vmware",
        "virtualbox",
        "vbox",
        "zerotier",
        "tailscale",
        "utun",
        "loopback",
        "br-",
        "veth",
        "virbr",
        "tun",
        "tap",
    ];
    let lower = name.to_ascii_lowercase();
    VIRTUAL_KEYWORDS.iter().any(|kw| lower.contains(kw))
}

fn private_ipv4_tier(ip: Ipv4Addr) -> Option<u8> {
    let o = ip.octets();
    if o[0] == 192 && o[1] == 168 {
        Some(0)
    } else if o[0] == 10 {
        Some(1)
    } else if o[0] == 172 && (16..=31).contains(&o[1]) {
        Some(2)
    } else {
        None
    }
}

/// Filters and ranks RFC 1918 LAN IPv4 addresses, preferring physical interfaces and `192.168.*`.
pub fn prioritize_lan_ipv4(entries: Vec<(String, Ipv4Addr)>) -> Vec<String> {
    let mut ranked: Vec<(u8, u8, usize, String)> = Vec::new();
    for (idx, (name, ip)) in entries.into_iter().enumerate() {
        let Some(subnet_tier) = private_ipv4_tier(ip) else {
            continue;
        };
        let iface_tier = if is_virtual_interface_name(&name) {
            1
        } else {
            0
        };
        ranked.push((iface_tier, subnet_tier, idx, ip.to_string()));
    }
    ranked.sort_by(|a, b| (a.0, a.1, a.2).cmp(&(b.0, b.1, b.2)));

    let mut seen = HashSet::new();
    let mut out = Vec::new();
    for (_, _, _, ip) in ranked {
        if seen.insert(ip.clone()) {
            out.push(ip);
        }
    }
    out
}

/// Enumerates active private LAN IPv4 addresses (RFC 1918), preferring Wi-Fi/Ethernet interfaces.
pub fn lan_ipv4_addresses() -> Vec<String> {
    let Ok(ifaces) = if_addrs::get_if_addrs() else {
        return Vec::new();
    };
    let entries: Vec<(String, Ipv4Addr)> = ifaces
        .into_iter()
        .filter(|iface| !iface.is_loopback())
        .filter_map(|iface| match iface.ip() {
            IpAddr::V4(ip) => Some((iface.name, ip)),
            IpAddr::V6(_) => None,
        })
        .collect();
    prioritize_lan_ipv4(entries)
}

#[derive(Debug, Clone, Copy)]
pub enum MediaCommandEvent {
    Play,
    Pause,
    Next,
    Previous,
}

#[cfg(windows)]
pub mod smtc {
    use super::MediaCommandEvent;
    use std::sync::Arc;
    use windows::Foundation::TypedEventHandler;
    use windows::Media::{
        MediaPlaybackStatus, MediaPlaybackType, SystemMediaTransportControls,
        SystemMediaTransportControlsButton, SystemMediaTransportControlsButtonPressedEventArgs,
    };

    pub struct WindowsSmtc {
        controls: SystemMediaTransportControls,
    }

    impl WindowsSmtc {
        pub fn attach_to_hwnd(
            hwnd_raw: isize,
            callback: Arc<dyn Fn(MediaCommandEvent) + Send + Sync>,
        ) -> Option<Self> {
            use windows::Win32::Foundation::HWND;
            use windows::Win32::System::WinRT::ISystemMediaTransportControlsInterop;
            let interop: ISystemMediaTransportControlsInterop = windows::core::factory::<
                SystemMediaTransportControls,
                ISystemMediaTransportControlsInterop,
            >()
            .ok()?;
            let controls: SystemMediaTransportControls =
                unsafe { interop.GetForWindow(HWND(hwnd_raw as *mut _)) }.ok()?;
            let _ = controls.SetIsEnabled(true);
            let _ = controls.SetIsPlayEnabled(true);
            let _ = controls.SetIsPauseEnabled(true);
            let _ = controls.SetIsPreviousEnabled(false);
            let _ = controls.SetIsNextEnabled(false);

            let cb = Arc::clone(&callback);
            let handler = TypedEventHandler::<
                SystemMediaTransportControls,
                SystemMediaTransportControlsButtonPressedEventArgs,
            >::new(move |_, args| {
                if let Some(a) = args.as_ref() {
                    if let Ok(btn) = a.Button() {
                        match btn {
                            SystemMediaTransportControlsButton::Play => {
                                cb(MediaCommandEvent::Play)
                            }
                            SystemMediaTransportControlsButton::Pause => {
                                cb(MediaCommandEvent::Pause)
                            }
                            SystemMediaTransportControlsButton::Next => {
                                cb(MediaCommandEvent::Next)
                            }
                            SystemMediaTransportControlsButton::Previous => {
                                cb(MediaCommandEvent::Previous)
                            }
                            _ => {}
                        }
                    }
                }
                Ok(())
            });
            let _ = controls.ButtonPressed(&handler);
            Some(Self { controls })
        }

        pub fn update(
            &self,
            title: Option<&str>,
            artist: Option<&str>,
            active: bool,
            can_skip: bool,
        ) {
            let _ = self.controls.SetIsPreviousEnabled(can_skip);
            let _ = self.controls.SetIsNextEnabled(can_skip);
            let status = match (title, active) {
                (None, _) => MediaPlaybackStatus::Stopped,
                (Some(_), true) => MediaPlaybackStatus::Playing,
                (Some(_), false) => MediaPlaybackStatus::Paused,
            };
            let _ = self.controls.SetPlaybackStatus(status);
            if let Ok(updater) = self.controls.DisplayUpdater() {
                if let Some(t) = title {
                    let _ = updater.SetType(MediaPlaybackType::Music);
                    if let Ok(music) = updater.MusicProperties() {
                        let _ = music.SetTitle(&windows::core::HSTRING::from(t));
                        let _ = music.SetArtist(&windows::core::HSTRING::from(
                            artist.unwrap_or("Local Offline Practice"),
                        ));
                    }
                    let _ = updater.Update();
                } else {
                    let _ = updater.ClearAll();
                    let _ = updater.Update();
                }
            }
        }
    }
}
