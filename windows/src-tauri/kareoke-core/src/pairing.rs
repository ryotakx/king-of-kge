use crate::import_files::sha256_bytes;
use crate::library::{PeerAssetKind, PeerContent, PeerDifference, PeerDirection, PeerTrack, TrackLibrary};
use crate::models::LibraryError;
use crate::platform::lan_ipv4_addresses;
use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use base64::Engine as _;
use mdns_sd::{ServiceDaemon, ServiceInfo};
use parking_lot::Mutex;
use qrcode::render::svg;
use qrcode::QrCode;
use rand::Rng;
use rcgen::{CertificateParams, KeyPair};
use rustls::pki_types::{CertificateDer, PrivateKeyDer, PrivatePkcs8KeyDer};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::collections::{HashMap, HashSet};
use std::fs::{self, File, OpenOptions};
use std::io::{Read, Seek, SeekFrom, Write};
use std::net::SocketAddr;
use std::path::Path;
use std::sync::Arc;
use std::time::{Duration, Instant};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream};
use tokio::sync::watch;
use tokio_rustls::{server::TlsStream, TlsAcceptor};

const MAX_PIN_FAILURES: u32 = 5;
const QR_REFRESH_SECS: u64 = 5 * 60;

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct PeerTransferProgress {
    pub sending: bool,
    pub song_title: String,
    pub kind_title: String,
    pub song_index: usize,
    pub song_total: usize,
    pub byte_done: u64,
    pub byte_total: u64,
}

#[derive(Debug, Clone, Default, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct DeviceLinkSnapshot {
    pub code: Option<String>,
    pub qr_svg: Option<String>,
    pub pin: Option<String>,
    pub phone: Option<String>,
    pub connected: bool,
    pub preparing: bool,
    pub busy: bool,
    pub message: String,
    pub progress: Option<PeerTransferProgress>,
    pub warnings: Vec<String>,
}

#[derive(Serialize)]
struct QrPayload {
    h: Vec<String>,
    p: u16,
    f: String,
    t: String,
}

#[derive(Deserialize)]
struct HelloMessage {
    action: String,
    client: String,
    name: Option<String>,
    token: String,
}

#[derive(Clone)]
struct Authorization {
    client: String,
    name: String,
    resume: Vec<u8>,
    initial_ticket: Option<Vec<u8>>,
    initial_pin: Option<String>,
}

#[allow(deprecated)]
pub fn install_crypto_provider() {
    let _ = rustls::crypto::ring::default_provider().install_default();
}

struct PairingIdentity {
    cert_der: CertificateDer<'static>,
    key_der: Vec<u8>,
    fingerprint: String,
}

impl PairingIdentity {
    fn generate() -> Result<Self, LibraryError> {
        let mut params = CertificateParams::new(vec!["Kareoke".to_string()])
            .map_err(|_| LibraryError::new("Unable to prepare TLS parameters"))?;
        params.distinguished_name = rcgen::DistinguishedName::new();
        params
            .distinguished_name
            .push(rcgen::DnType::CommonName, "Kareoke");
        let key_pair = KeyPair::generate_for(&rcgen::PKCS_ECDSA_P256_SHA256)
            .map_err(|_| LibraryError::new("Unable to generate P-256 identity key"))?;
        let cert = params
            .self_signed(&key_pair)
            .map_err(|_| LibraryError::new("Unable to sign TLS certificate"))?;
        let cert_bytes = cert.der().to_vec();
        let fp = URL_SAFE_NO_PAD.encode(Sha256::digest(&cert_bytes));
        Ok(Self {
            cert_der: CertificateDer::from(cert_bytes),
            key_der: key_pair.serialize_der(),
            fingerprint: fp,
        })
    }

    #[allow(deprecated)]
    fn tls_acceptor(&self) -> Result<TlsAcceptor, LibraryError> {
        install_crypto_provider();
        let config = rustls::ServerConfig::builder_with_provider(Arc::new(
            rustls::crypto::ring::default_provider(),
        ))
        .with_protocol_versions(&[&rustls::version::TLS13, &rustls::version::TLS12])
        .map_err(|_| LibraryError::new("Unable to configure TLS versions"))?
        .with_no_client_auth()
        .with_single_cert(
            vec![self.cert_der.clone()],
            PrivateKeyDer::Pkcs8(PrivatePkcs8KeyDer::from(self.key_der.clone())),
        )
        .map_err(|_| LibraryError::new("Unable to initialize TLS server config"))?;
        Ok(TlsAcceptor::from(Arc::new(config)))
    }
}

pub trait DeviceLinkDelegate: Send + Sync {
    fn on_snapshot(&self, snap: DeviceLinkSnapshot);
    fn on_transfer_state_changed(&self, transferring: bool);
    fn on_library_updated(&self);
}

struct LinkState {
    code: Option<String>,
    qr_svg: Option<String>,
    pin: Option<String>,
    phone: Option<String>,
    connected: bool,
    preparing: bool,
    busy: bool,
    message: String,
    progress: Option<PeerTransferProgress>,
    warnings: Vec<String>,
    panel_visible: bool,
    port: Option<u16>,
    identity: Option<Arc<PairingIdentity>>,
    authorization: Option<Authorization>,
    ticket: Option<Vec<u8>>,
    expiry: Option<Instant>,
    pin_failures: u32,
    send_requested: bool,
    disconnect_requested: bool,
    generation: u64,
    active_conn_id: Option<u64>,
    pending_handshakes: usize,
    stop_listener_tx: Option<watch::Sender<bool>>,
    mdns_daemon: Option<ServiceDaemon>,
    mdns_fullname: Option<String>,
}

impl Default for LinkState {
    fn default() -> Self {
        Self {
            code: None,
            qr_svg: None,
            pin: None,
            phone: None,
            connected: false,
            preparing: false,
            busy: false,
            message: String::new(),
            progress: None,
            warnings: Vec::new(),
            panel_visible: false,
            port: None,
            identity: None,
            authorization: None,
            ticket: None,
            expiry: None,
            pin_failures: 0,
            send_requested: false,
            disconnect_requested: false,
            generation: 0,
            active_conn_id: None,
            pending_handshakes: 0,
            stop_listener_tx: None,
            mdns_daemon: None,
            mdns_fullname: None,
        }
    }
}

pub struct DeviceLinkManager {
    library: Arc<TrackLibrary>,
    delegate: Arc<dyn DeviceLinkDelegate>,
    runtime: Option<tokio::runtime::Handle>,
    state: Mutex<LinkState>,
}

impl DeviceLinkManager {
    pub fn new(library: Arc<TrackLibrary>, delegate: Arc<dyn DeviceLinkDelegate>) -> Arc<Self> {
        Self::new_with_runtime(library, delegate, None)
    }

    pub fn new_with_runtime(
        library: Arc<TrackLibrary>,
        delegate: Arc<dyn DeviceLinkDelegate>,
        runtime: Option<tokio::runtime::Handle>,
    ) -> Arc<Self> {
        Arc::new(Self {
            library,
            delegate,
            runtime,
            state: Mutex::new(LinkState::default()),
        })
    }

    fn spawn_task<F>(&self, fut: F) -> bool
    where
        F: std::future::Future<Output = ()> + Send + 'static,
    {
        if let Some(ref handle) = self.runtime {
            handle.spawn(fut);
            return true;
        }
        if let Ok(handle) = tokio::runtime::Handle::try_current() {
            handle.spawn(fut);
            return true;
        }
        false
    }

    pub fn snapshot(&self) -> DeviceLinkSnapshot {
        let st = self.state.lock();
        Self::to_snapshot(&st)
    }

    fn to_snapshot(st: &LinkState) -> DeviceLinkSnapshot {
        DeviceLinkSnapshot {
            code: st.code.clone(),
            qr_svg: st.qr_svg.clone(),
            pin: st.pin.clone(),
            phone: st.phone.clone(),
            connected: st.connected,
            preparing: st.preparing,
            busy: st.busy,
            message: st.message.clone(),
            progress: st.progress.clone(),
            warnings: st.warnings.clone(),
        }
    }

    fn emit(&self) {
        let snap = self.snapshot();
        self.delegate.on_snapshot(snap);
    }

    pub fn show_pairing(self: &Arc<Self>) {
        let need_start;
        let port_for_qr;
        {
            let mut st = self.state.lock();
            st.panel_visible = true;
            if st.authorization.is_some() {
                drop(st);
                self.emit();
                return;
            }
            need_start = st.stop_listener_tx.is_none();
            port_for_qr = st.port;
        }
        if need_start {
            self.start_listener();
        } else if let Some(port) = port_for_qr {
            self.make_qr(port);
        }
        self.emit();
    }

    pub fn hide_pairing(&self) {
        let mdns = {
            let mut st = self.state.lock();
            st.panel_visible = false;
            st.code = None;
            st.qr_svg = None;
            st.pin = None;
            st.pin_failures = 0;
            st.preparing = false;
            st.ticket = None;
            let mut mdns = Self::take_mdns(&mut st);
            if st.authorization.is_none() {
                if let Some(m) = Self::stop_listener_locked(&mut st) {
                    mdns = Some(m);
                }
            }
            mdns
        };
        Self::shutdown_mdns(mdns);
        self.emit();
    }

    pub fn send_library(&self) {
        {
            let mut st = self.state.lock();
            if !st.connected || st.busy || st.send_requested {
                return;
            }
            st.send_requested = true;
            st.busy = true;
            st.message = "Preparing to send library…".to_string();
        }
        self.emit();
    }

    pub fn disconnect(&self) {
        {
            let mut st = self.state.lock();
            if st.connected && !st.busy {
                st.disconnect_requested = true;
                st.busy = true;
                st.message = "Disconnecting…".to_string();
            } else {
                self.reset_link_locked(&mut st);
            }
        }
        self.emit();
    }

    pub async fn stop(&self) {
        let early_mdns = {
            let mut st = self.state.lock();
            st.panel_visible = false;
            if st.connected && !st.busy {
                st.disconnect_requested = true;
                st.busy = true;
                None
            } else {
                self.reset_link_locked(&mut st);
                Some(Self::stop_listener_locked(&mut st))
            }
        };
        if let Some(mdns) = early_mdns {
            Self::shutdown_mdns(mdns);
            return;
        }
        let deadline = Instant::now() + Duration::from_secs(2);
        while Instant::now() < deadline {
            if !self.state.lock().connected {
                break;
            }
            tokio::time::sleep(Duration::from_millis(50)).await;
        }
        let final_mdns = {
            let mut st = self.state.lock();
            self.reset_link_locked(&mut st);
            Self::stop_listener_locked(&mut st)
        };
        Self::shutdown_mdns(final_mdns);
        self.emit();
    }

    fn start_listener(self: &Arc<Self>) {
        let identity = match PairingIdentity::generate() {
            Ok(id) => Arc::new(id),
            Err(e) => {
                let mut st = self.state.lock();
                st.preparing = false;
                st.message = e.message;
                drop(st);
                self.emit();
                return;
            }
        };
        let acceptor = match identity.tls_acceptor() {
            Ok(a) => a,
            Err(e) => {
                let mut st = self.state.lock();
                st.preparing = false;
                st.message = e.message;
                drop(st);
                self.emit();
                return;
            }
        };

        let (stop_tx, stop_rx) = watch::channel(false);
        let (old_mdns, gen_id) = {
            let mut st = self.state.lock();
            let old = Self::stop_listener_locked(&mut st);
            st.generation = st.generation.wrapping_add(1);
            st.identity = Some(Arc::clone(&identity));
            st.stop_listener_tx = Some(stop_tx);
            st.preparing = true;
            st.message = "Preparing QR code…".to_string();
            (old, st.generation)
        };
        Self::shutdown_mdns(old_mdns);
        self.emit();

        let this = Arc::clone(self);
        let spawned = self.spawn_task(async move {
            let listener = match TcpListener::bind(("0.0.0.0", 0)).await {
                Ok(l) => l,
                Err(e) => {
                    let mut st = this.state.lock();
                    if st.generation == gen_id {
                        st.preparing = false;
                        st.stop_listener_tx = None;
                        st.message = format!("Unable to open LAN listener: {e}");
                    }
                    drop(st);
                    this.emit();
                    return;
                }
            };
            let port = match listener.local_addr() {
                Ok(addr) => addr.port(),
                Err(_) => return,
            };
            {
                let mut st = this.state.lock();
                if st.generation != gen_id {
                    return;
                }
                st.port = Some(port);
            }
            this.make_qr(port);

            let mut stop_rx = stop_rx;
            let mut refresh_interval = tokio::time::interval(Duration::from_secs(QR_REFRESH_SECS));
            refresh_interval.tick().await; // skip initial immediate tick

            loop {
                tokio::select! {
                    _ = stop_rx.changed() => {
                        if *stop_rx.borrow() { break; }
                    }
                    _ = refresh_interval.tick() => {
                        let should_refresh = {
                            let st = this.state.lock();
                            st.generation == gen_id && st.panel_visible && st.authorization.is_none()
                        };
                        if should_refresh {
                            this.make_qr(port);
                        }
                    }
                    accepted = listener.accept() => {
                        let Ok((stream, addr)) = accepted else { break; };
                        let allow = {
                            let mut st = this.state.lock();
                            let ok = st.generation == gen_id
                                && st.pending_handshakes < 4
                                && st.active_conn_id.is_none()
                                && (st.ticket.is_some() || st.pin.is_some() || st.authorization.is_some());
                            if ok {
                                st.pending_handshakes += 1;
                            }
                            ok
                        };
                        if !allow {
                            drop(stream);
                            continue;
                        }
                        let this_conn = Arc::clone(&this);
                        let acc_clone = acceptor.clone();
                        if !this.spawn_task(async move {
                            this_conn.handle_client(stream, addr, acc_clone, gen_id).await;
                        }) {
                            let mut st = this.state.lock();
                            st.pending_handshakes = st.pending_handshakes.saturating_sub(1);
                        }
                    }
                }
            }
        });
        if !spawned {
            let mut st = self.state.lock();
            if st.generation == gen_id {
                st.preparing = false;
                st.stop_listener_tx = None;
                st.message = "Async runtime unavailable".to_string();
            }
            drop(st);
            self.emit();
        }
    }

    fn stop_listener_locked(st: &mut LinkState) -> Option<(ServiceDaemon, String)> {
        st.generation = st.generation.wrapping_add(1);
        if let Some(tx) = st.stop_listener_tx.take() {
            let _ = tx.send(true);
        }
        let mdns = Self::take_mdns(st);
        st.port = None;
        st.code = None;
        st.qr_svg = None;
        st.pin = None;
        st.pin_failures = 0;
        st.preparing = false;
        st.ticket = None;
        mdns
    }

    fn take_mdns(st: &mut LinkState) -> Option<(ServiceDaemon, String)> {
        match (st.mdns_daemon.take(), st.mdns_fullname.take()) {
            (Some(daemon), Some(fullname)) => Some((daemon, fullname)),
            (Some(daemon), None) => {
                let _ = daemon.shutdown();
                None
            }
            _ => None,
        }
    }

    fn shutdown_mdns(mdns: Option<(ServiceDaemon, String)>) {
        if let Some((daemon, fullname)) = mdns {
            let _ = daemon.unregister(&fullname);
            let _ = daemon.shutdown();
        }
    }

    fn reset_link_locked(&self, st: &mut LinkState) {
        st.authorization = None;
        st.phone = None;
        st.active_conn_id = None;
        st.connected = false;
        st.preparing = false;
        st.busy = false;
        st.progress = None;
        st.send_requested = false;
        st.disconnect_requested = false;
        st.warnings.clear();
        st.message.clear();
    }

    fn make_qr(self: &Arc<Self>, port: u16) {
        let addresses: Vec<String> = lan_ipv4_addresses().into_iter().take(6).collect();
        let (old_mdns, mdns_setup) = {
            let mut st = self.state.lock();
            if !st.panel_visible || st.authorization.is_some() {
                return;
            }
            st.preparing = false;
            if addresses.is_empty() {
                st.code = None;
                st.qr_svg = None;
                st.pin = None;
                st.message = "Please connect to Wi-Fi/LAN and reopen Device Sync".to_string();
                (Self::take_mdns(&mut st), None)
            } else {
                let mut nonce = vec![0u8; 24];
                rand::thread_rng().fill(&mut nonce[..]);
                let pin_num: u32 = rand::thread_rng().gen_range(0..1_000_000);
                let pin = format!("{pin_num:06}");
                let fp = st
                    .identity
                    .as_ref()
                    .map(|i| i.fingerprint.clone())
                    .unwrap_or_default();
                let payload = QrPayload {
                    h: addresses.clone(),
                    p: port,
                    f: fp.clone(),
                    t: URL_SAFE_NO_PAD.encode(&nonce),
                };
                let mut mdns_setup = None;
                if let Ok(json_bytes) = serde_json::to_vec(&payload) {
                    let code = format!("K2.{}", URL_SAFE_NO_PAD.encode(json_bytes));
                    let qr_svg = QrCode::new(code.as_bytes()).ok().map(|qr| {
                        let raw = qr
                            .render::<svg::Color<'_>>()
                            .min_dimensions(210, 210)
                            .dark_color(svg::Color("#000000"))
                            .light_color(svg::Color("#ffffff"))
                            .build();
                        raw.find("<svg")
                            .map(|idx| raw[idx..].to_string())
                            .unwrap_or(raw)
                    });
                    st.code = Some(code);
                    st.qr_svg = qr_svg;
                    st.pin = Some(pin);
                    st.pin_failures = 0;
                    st.ticket = Some(nonce);
                    st.expiry = Some(Instant::now() + Duration::from_secs(QR_REFRESH_SECS));
                    st.message.clear();
                    mdns_setup = Some((fp, addresses));
                }
                (Self::take_mdns(&mut st), mdns_setup)
            }
        };

        Self::shutdown_mdns(old_mdns);

        if let Some((fp, addresses)) = mdns_setup {
            let suffix: String = fp
                .chars()
                .filter(|c| c.is_ascii_alphanumeric())
                .take(8)
                .collect();
            let safe_suffix = if suffix.is_empty() {
                "00000000".to_string()
            } else {
                suffix
            };
            if let Ok(daemon) = ServiceDaemon::new() {
                let instance = format!("Kareoke-{safe_suffix}");
                let host = format!("{instance}.local.");
                let ips: Vec<std::net::IpAddr> = addresses
                    .iter()
                    .filter_map(|s| s.parse().ok())
                    .collect();
                let mut props = HashMap::new();
                props.insert("f".to_string(), fp);
                props.insert("h".to_string(), addresses.join(","));
                props.insert("p".to_string(), port.to_string());
                if let Ok(svc) = ServiceInfo::new(
                    "_kareoke-sync._tcp.local.",
                    &instance,
                    &host,
                    ips.as_slice(),
                    port,
                    Some(props),
                ) {
                    let fullname = svc.get_fullname().to_string();
                    if daemon.register(svc).is_ok() {
                        let keep = {
                            let mut st = self.state.lock();
                            if st.panel_visible
                                && st.authorization.is_none()
                                && st.port == Some(port)
                            {
                                st.mdns_daemon = Some(daemon);
                                st.mdns_fullname = Some(fullname);
                                None
                            } else {
                                Some((daemon, fullname))
                            }
                        };
                        Self::shutdown_mdns(keep);
                    } else {
                        let _ = daemon.shutdown();
                    }
                } else {
                    let _ = daemon.shutdown();
                }
            }
        }

        self.emit();
    }

    async fn handle_client(
        self: Arc<Self>,
        tcp: TcpStream,
        _addr: SocketAddr,
        acceptor: TlsAcceptor,
        gen_id: u64,
    ) {
        let mut tls = match tokio::time::timeout(Duration::from_secs(10), acceptor.accept(tcp)).await
        {
            Ok(Ok(stream)) => stream,
            _ => {
                self.state.lock().pending_handshakes -= 1;
                return;
            }
        };

        let mut len_buf = [0u8; 4];
        if !read_exact_timeout(&mut tls, &mut len_buf, 5).await {
            self.state.lock().pending_handshakes -= 1;
            return;
        }
        let hello_len = u32::from_be_bytes(len_buf) as usize;
        if !(1..=4096).contains(&hello_len) {
            self.state.lock().pending_handshakes -= 1;
            return;
        }
        let mut hello_bytes = vec![0u8; hello_len];
        if !read_exact_timeout(&mut tls, &mut hello_bytes, 5).await {
            self.state.lock().pending_handshakes -= 1;
            return;
        }
        let Ok(hello) = serde_json::from_slice::<HelloMessage>(&hello_bytes) else {
            self.state.lock().pending_handshakes -= 1;
            return;
        };

        enum HandshakeOutcome {
            Accept(Authorization, bool),
            Reject(Option<u16>),
        }

        let conn_id: u64 = rand::thread_rng().gen();
        let outcome = {
            let mut st = self.state.lock();
            st.pending_handshakes = st.pending_handshakes.saturating_sub(1);
            if st.generation != gen_id || st.active_conn_id.is_some() {
                return;
            }
            let supplied_digits: String = hello.token.chars().filter(|c| c.is_ascii_digit()).collect();
            let supplied_data = URL_SAFE_NO_PAD.decode(hello.token.as_bytes()).ok();

            let mut out_auth: Option<(Authorization, bool)> = None;
            let mut reject_rotate: Option<Option<u16>> = None;
            if let Some(auth) = st.authorization.clone() {
                if auth.client == hello.client {
                    let ok = (hello.action == "resume"
                        && supplied_data
                            .as_ref()
                            .map_or(false, |d| ct_eq(&auth.resume, d)))
                        || (hello.action == "pair"
                            && auth.initial_ticket.as_ref().map_or(false, |t| {
                                supplied_data.as_ref().map_or(false, |d| ct_eq(t, d))
                            }))
                        || (hello.action == "pair_pin"
                            && auth.initial_pin.as_ref().map_or(false, |p| {
                                supplied_digits.len() == 6
                                    && ct_eq(p.as_bytes(), supplied_digits.as_bytes())
                            }));
                    if ok {
                        out_auth = Some((auth, hello.action != "resume"));
                    }
                }
            } else if hello.action == "pair" {
                if let (Some(ticket), Some(exp), Some(sup)) =
                    (st.ticket.clone(), st.expiry, supplied_data.as_ref())
                {
                    if Instant::now() < exp && ct_eq(&ticket, sup) {
                        let name = hello.name.unwrap_or_default().trim().chars().take(64).collect::<String>();
                        let mut resume = vec![0u8; 32];
                        rand::thread_rng().fill(&mut resume[..]);
                        out_auth = Some((
                            Authorization {
                                client: hello.client.clone(),
                                name: if name.is_empty() {
                                    "Phone".to_string()
                                } else {
                                    name
                                },
                                resume,
                                initial_ticket: Some(ticket),
                                initial_pin: None,
                            },
                            true,
                        ));
                    }
                }
            } else if hello.action == "pair_pin" {
                if let (Some(active_pin), Some(exp)) = (st.pin.clone(), st.expiry) {
                    if Instant::now() < exp {
                        if supplied_digits.len() == 6
                            && ct_eq(active_pin.as_bytes(), supplied_digits.as_bytes())
                        {
                            let name = hello.name.unwrap_or_default().trim().chars().take(64).collect::<String>();
                            let mut resume = vec![0u8; 32];
                            rand::thread_rng().fill(&mut resume[..]);
                            out_auth = Some((
                                Authorization {
                                    client: hello.client.clone(),
                                    name: if name.is_empty() {
                                        "Phone".to_string()
                                    } else {
                                        name
                                    },
                                    resume,
                                    initial_ticket: None,
                                    initial_pin: Some(active_pin),
                                },
                                true,
                            ));
                        } else {
                            st.pin_failures += 1;
                            let rotate = (st.pin_failures >= MAX_PIN_FAILURES)
                                .then_some(st.port)
                                .flatten();
                            reject_rotate = Some(rotate);
                        }
                    }
                }
            }

            if let Some((auth, first)) = out_auth {
                st.active_conn_id = Some(conn_id);
                HandshakeOutcome::Accept(auth, first)
            } else {
                HandshakeOutcome::Reject(reject_rotate.flatten())
            }
        };

        let (accepted_auth, is_first) = match outcome {
            HandshakeOutcome::Accept(auth, first) => (auth, first),
            HandshakeOutcome::Reject(rotate_port) => {
                if let Some(p) = rotate_port {
                    self.make_qr(p);
                }
                let _ = write_raw_frame(&mut tls, "rejected", None).await;
                return;
            }
        };

        let token_str = if is_first {
            Some(URL_SAFE_NO_PAD.encode(&accepted_auth.resume))
        } else {
            None
        };
        if !write_raw_frame(&mut tls, "connected", token_str.as_deref()).await {
            let mut st = self.state.lock();
            if st.active_conn_id == Some(conn_id) {
                st.active_conn_id = None;
            }
            return;
        }

        let device_uuid = accepted_auth.client.to_ascii_lowercase();
        let prev_mdns = {
            let mut st = self.state.lock();
            if st.generation != gen_id || st.active_conn_id != Some(conn_id) {
                return;
            }
            st.phone = Some(accepted_auth.name.clone());
            st.authorization = Some(accepted_auth);
            st.ticket = None;
            st.code = None;
            st.qr_svg = None;
            st.pin = None;
            st.pin_failures = 0;
            st.connected = true;
            st.message.clear();
            Self::take_mdns(&mut st)
        };
        Self::shutdown_mdns(prev_mdns);
        self.emit();

        self.run_session(&mut tls, &device_uuid, conn_id).await;
    }

    async fn run_session(self: &Arc<Self>, tls: &mut TlsStream<TcpStream>, device: &str, conn_id: u64) {
        let mut disconnect_after = false;
        loop {
            let (still_active, disconnect_req, send_req) = {
                let st = self.state.lock();
                if st.active_conn_id != Some(conn_id) {
                    (false, false, false)
                } else if st.disconnect_requested {
                    (true, true, false)
                } else {
                    let sr = st.send_requested;
                    (true, false, sr)
                }
            };
            if !still_active {
                break;
            }
            if disconnect_req {
                let _: Result<serde_json::Value, _> =
                    peer_request(tls, serde_json::json!({"op": "end-link"})).await;
                disconnect_after = true;
                break;
            }

            let Ok(pulse) = peer_request::<serde_json::Value>(tls, serde_json::json!({"op": "poll"})).await else {
                break;
            };
            {
                let mut st = self.state.lock();
                if st.active_conn_id != Some(conn_id) {
                    break;
                }
                if let Some(ref mut auth) = st.authorization {
                    auth.initial_ticket = None;
                    auth.initial_pin = None;
                }
            }

            let status = pulse.get("status").and_then(|v| v.as_str()).unwrap_or("");
            match status {
                "closed" => {
                    disconnect_after = true;
                    break;
                }
                "offered" => {
                    let count = pulse.get("count").and_then(|v| v.as_u64()).unwrap_or(0) as usize;
                    if count > 10_000 {
                        break;
                    }
                    {
                        let mut st = self.state.lock();
                        st.busy = true;
                        st.warnings.clear();
                        st.message = "Receiving tracks from phone…".to_string();
                    }
                    self.delegate.on_transfer_state_changed(true);
                    self.emit();

                    match self.receive_push(tls, count, device, conn_id).await {
                        Ok((received, skipped, warnings)) => {
                            let send_more = {
                                let mut st = self.state.lock();
                                st.warnings = warnings;
                                st.message = format!("Received {received} items · skipped {skipped} tracks.");
                                st.progress = None;
                                st.busy = st.send_requested;
                                st.send_requested
                            };
                            if !send_more {
                                self.delegate.on_transfer_state_changed(false);
                            }
                            self.delegate.on_library_updated();
                            self.emit();
                        }
                        Err(e) => {
                            let mut st = self.state.lock();
                            st.message = e.message;
                            break;
                        }
                    }
                }
                "ok" => {
                    if send_req {
                        {
                            let mut st = self.state.lock();
                            st.send_requested = false;
                            st.warnings.clear();
                            st.message = "Sending library to phone…".to_string();
                        }
                        self.delegate.on_transfer_state_changed(true);
                        self.emit();

                        match self.send_push(tls, conn_id).await {
                            Ok((sent, skipped, warnings)) => {
                                {
                                    let mut st = self.state.lock();
                                    st.warnings = warnings;
                                    st.message = format!("Sent {sent} items · skipped {skipped} tracks.");
                                    st.progress = None;
                                    st.busy = false;
                                }
                                self.delegate.on_transfer_state_changed(false);
                                self.emit();
                            }
                            Err(e) => {
                                let mut st = self.state.lock();
                                st.message = e.message;
                                break;
                            }
                        }
                    } else {
                        tokio::time::sleep(Duration::from_secs(1)).await;
                    }
                }
                _ => break,
            }
        }

        self.delegate.on_transfer_state_changed(false);
        let (was_busy, restart_port, stop_mdns) = {
            let mut st = self.state.lock();
            let was_busy = st.busy;
            let mut restart_port = None;
            let mut stop_mdns = None;
            if st.active_conn_id == Some(conn_id) {
                st.active_conn_id = None;
                st.connected = false;
                if disconnect_after || st.disconnect_requested {
                    self.reset_link_locked(&mut st);
                    if st.panel_visible {
                        restart_port = st.port;
                    } else {
                        stop_mdns = Self::stop_listener_locked(&mut st);
                    }
                } else {
                    if st.busy {
                        st.message = "Transfer interrupted. Reconnect to try again.".to_string();
                    }
                    st.busy = false;
                    st.progress = None;
                    st.send_requested = false;
                }
            }
            (was_busy, restart_port, stop_mdns)
        };
        Self::shutdown_mdns(stop_mdns);
        if was_busy {
            self.delegate.on_library_updated();
        }
        if let Some(p) = restart_port {
            self.make_qr(p);
        }
        self.emit();
    }

    async fn fetch_manifest(tls: &mut TlsStream<TcpStream>) -> Result<(Vec<PeerTrack>, bool), LibraryError> {
        let mut tracks = Vec::new();
        let mut keys = HashSet::new();
        let mut cursor = 0usize;
        let mut romaji_sync = false;
        loop {
            let page: serde_json::Value =
                peer_request(tls, serde_json::json!({"op": "manifest", "cursor": cursor})).await?;
            let status = page.get("status").and_then(|v| v.as_str()).unwrap_or("");
            if status != "ok" {
                return Err(LibraryError::new("Invalid manifest status"));
            }
            let items: Vec<PeerTrack> = page
                .get("items")
                .cloned()
                .map(serde_json::from_value)
                .transpose()
                .map_err(|_| LibraryError::new("Invalid manifest items"))?
                .unwrap_or_default();
            let excluded_len = page
                .get("excluded")
                .and_then(|v| v.as_array())
                .map_or(0, |a| a.len());
            if items.len() > 16 || excluded_len > 16 || tracks.len() + items.len() > 10_000 {
                return Err(LibraryError::new("Invalid manifest size"));
            }
            for item in &items {
                if !item.is_valid() || !keys.insert(item.key.clone()) {
                    return Err(LibraryError::new("Invalid manifest track entry"));
                }
            }
            if page.get("romajiSync").and_then(|v| v.as_bool()) == Some(true) {
                romaji_sync = true;
            }
            tracks.extend(items);
            match page.get("next").and_then(|v| v.as_u64()) {
                Some(next) => {
                    let n = next as usize;
                    if n <= cursor || n > 10_000 {
                        return Err(LibraryError::new("Invalid manifest pagination"));
                    }
                    cursor = n;
                }
                None => break,
            }
        }
        Ok((tracks, romaji_sync))
    }

    async fn receive_push(
        &self,
        tls: &mut TlsStream<TcpStream>,
        count: usize,
        device: &str,
        conn_id: u64,
    ) -> Result<(usize, usize, Vec<String>), LibraryError> {
        let (remote_tracks, romaji_sync) = Self::fetch_manifest(tls).await?;
        if remote_tracks.len() > count {
            return Err(LibraryError::new("Invalid remote track count"));
        }
        let preview = self
            .library
            .peer_preview(&remote_tracks, PeerDirection::Receive, romaji_sync);
        let skipped = remote_tracks.len() - preview.differences.len();
        let unavailable = count - remote_tracks.len();
        let (completed, mut warnings) =
            self.transfer_entries(tls, &preview.differences, &remote_tracks, device, conn_id)
                .await?;
        if unavailable > 0 {
            warnings.push(format!("{unavailable} phone tracks were unavailable"));
        }
        let reply: serde_json::Value = peer_request(
            tls,
            serde_json::json!({
                "op": "push-finished",
                "received": completed,
                "skipped": skipped,
                "failed": warnings.len() + unavailable
            }),
        )
        .await?;
        if reply.get("status").and_then(|v| v.as_str()) != Some("ok") {
            return Err(LibraryError::new("Phone did not confirm receipt"));
        }
        Ok((completed, skipped, warnings))
    }

    async fn send_push(
        &self,
        tls: &mut TlsStream<TcpStream>,
        conn_id: u64,
    ) -> Result<(usize, usize, Vec<String>), LibraryError> {
        let begun: serde_json::Value =
            peer_request(tls, serde_json::json!({"op": "begin-send"})).await?;
        if begun.get("status").and_then(|v| v.as_str()) != Some("ok") {
            return Err(LibraryError::new("Phone cannot begin receiving library"));
        }
        let (remote_tracks, romaji_sync) = Self::fetch_manifest(tls).await?;
        let preview = self
            .library
            .peer_preview(&remote_tracks, PeerDirection::Send, romaji_sync);
        let skipped = preview.local_count - preview.differences.len();
        let (sent, warnings) =
            self.transfer_entries(tls, &preview.differences, &remote_tracks, "", conn_id)
                .await?;
        let finished: serde_json::Value = peer_request(
            tls,
            serde_json::json!({
                "op": "end-send",
                "received": sent,
                "skipped": skipped,
                "failed": warnings.len()
            }),
        )
        .await?;
        if finished.get("status").and_then(|v| v.as_str()) != Some("ok") {
            return Err(LibraryError::new("Phone did not confirm send completion"));
        }
        Ok((sent, skipped, warnings))
    }

    async fn transfer_entries(
        &self,
        tls: &mut TlsStream<TcpStream>,
        entries: &[PeerDifference],
        fresh_remote: &[PeerTrack],
        device: &str,
        conn_id: u64,
    ) -> Result<(usize, Vec<String>), LibraryError> {
        let fresh: HashMap<&str, &PeerTrack> =
            fresh_remote.iter().map(|t| (t.key.as_str(), t)).collect();
        let song_total = entries.len();
        let mut count_done = 0usize;
        let mut warnings = Vec::new();

        for (idx, entry) in entries.iter().enumerate() {
            let song_index = idx + 1;
            for &kind in &entry.received {
                let Some(update) = fresh.get(entry.track.key.as_str()).copied() else {
                    continue;
                };
                if update.audio != entry.track.audio
                    || entry.track.asset(kind) != update.asset(kind)
                {
                    warnings.push(format!("{} · {} changed on phone", entry.track.title, kind.as_str()));
                    continue;
                }
                let Some(asset) = update.asset(kind) else {
                    continue;
                };
                if self.library.peer_has_asset(update, kind) {
                    continue;
                }
                let staged = match self.library.peer_stage(device, update, asset, kind) {
                    Ok(p) => p,
                    Err(e) => {
                        warnings.push(format!("{} · {} · {}", update.title, kind.as_str(), e.message));
                        continue;
                    }
                };
                let fetched = self
                    .fetch_asset(tls, update, kind, asset, &staged, song_index, song_total, conn_id)
                    .await?;
                if !fetched {
                    warnings.push(format!("{} · {} changed on phone", update.title, kind.as_str()));
                    continue;
                }
                if let Err(e) = self.library.publish_peer_asset(&staged, update, kind, asset) {
                    warnings.push(format!("{} · {} · {}", update.title, kind.as_str(), e.message));
                } else {
                    count_done += 1;
                }
                let _ = fs::remove_file(&staged);
            }

            if let Some(ref local) = entry.local_track {
                for &kind in &entry.sent {
                    if fresh
                        .get(local.key.as_str())
                        .and_then(|t| t.asset(kind))
                        .is_some()
                    {
                        continue;
                    }
                    let content = match self.library.peer_content(local, kind) {
                        Ok(c) => c,
                        Err(e) => {
                            warnings.push(format!("{} · {} · {}", local.title, kind.as_str(), e.message));
                            continue;
                        }
                    };
                    let err_opt = self
                        .upload_asset(tls, local, kind, content, song_index, song_total, conn_id)
                        .await?;
                    if let Some(fail) = err_opt {
                        warnings.push(format!("{} · {} · {}", local.title, kind.as_str(), fail));
                    } else {
                        count_done += 1;
                    }
                }
            }
        }
        Ok((count_done, warnings))
    }

    async fn fetch_asset(
        &self,
        tls: &mut TlsStream<TcpStream>,
        track: &PeerTrack,
        kind: PeerAssetKind,
        asset: &crate::library::PeerAsset,
        staged: &Path,
        song_index: usize,
        song_total: usize,
        conn_id: u64,
    ) -> Result<bool, LibraryError> {
        let mut file = OpenOptions::new()
            .create(true)
            .read(true)
            .write(true)
            .open(staged)
            .map_err(|_| LibraryError::new("Unable to open staged sync file"))?;
        let mut offset = file.seek(SeekFrom::End(0)).unwrap_or(0);
        if offset > asset.bytes {
            let _ = file.set_len(0);
            let _ = file.seek(SeekFrom::Start(0));
            offset = 0;
        }
        let resp: serde_json::Value = peer_request(
            tls,
            serde_json::json!({
                "op": "get",
                "key": track.key,
                "kind": kind.as_str(),
                "sha": asset.sha,
                "offset": offset
            }),
        )
        .await?;
        let status = resp.get("status").and_then(|v| v.as_str()).unwrap_or("");
        if status == "asset-changed" {
            return Ok(false);
        }
        if status != "ready"
            || resp.get("offset").and_then(|v| v.as_u64()) != Some(offset)
            || resp.get("bytes").and_then(|v| v.as_u64()) != Some(asset.bytes)
        {
            return Err(LibraryError::new("Phone asset changed"));
        }

        let mut cur = offset;
        self.update_progress(conn_id, false, &track.title, kind.as_str(), song_index, song_total, cur, asset.bytes);
        while cur < asset.bytes {
            let limit = (asset.bytes - cur).min(65536) as usize;
            let chunk = read_typed_frame(tls, 2, limit, 15).await?;
            file.write_all(&chunk)
                .map_err(|_| LibraryError::new("Failed writing sync chunk"))?;
            cur += chunk.len() as u64;
            self.update_progress(conn_id, false, &track.title, kind.as_str(), song_index, song_total, cur, asset.bytes);
        }
        file.flush()
            .and_then(|()| file.sync_all())
            .map_err(|_| LibraryError::new("Failed syncing staged file"))?;
        Ok(true)
    }

    async fn upload_asset(
        &self,
        tls: &mut TlsStream<TcpStream>,
        track: &PeerTrack,
        kind: PeerAssetKind,
        content: PeerContent,
        song_index: usize,
        song_total: usize,
        conn_id: u64,
    ) -> Result<Option<String>, LibraryError> {
        let Some(asset) = track.asset(kind) else {
            return Ok(Some("Missing local file".to_string()));
        };
        let resp: serde_json::Value = peer_request(
            tls,
            serde_json::json!({
                "op": "put",
                "track": track,
                "kind": kind.as_str()
            }),
        )
        .await?;
        let status = resp.get("status").and_then(|v| v.as_str()).unwrap_or("");
        if status == "exists" {
            return Ok(None);
        }
        let offset = resp.get("offset").and_then(|v| v.as_u64());
        let bytes = resp.get("bytes").and_then(|v| v.as_u64());
        let (Some(mut cursor), Some(expected_bytes)) = (offset, bytes) else {
            return Ok(Some(upload_reject_message(status)));
        };
        if status != "ready" || cursor > asset.bytes || expected_bytes != asset.bytes {
            return Ok(Some(upload_reject_message(status)));
        }

        let mut file_opt = match &content {
            PeerContent::File(p) => Some(
                File::open(p)
                    .map_err(|_| LibraryError::new("Desktop file disappeared"))?,
            ),
            PeerContent::Text(_) => None,
        };
        if let Some(ref mut f) = file_opt {
            f.seek(SeekFrom::Start(cursor))
                .map_err(|_| LibraryError::new("Desktop file changed"))?;
        }
        self.update_progress(conn_id, true, &track.title, kind.as_str(), song_index, song_total, cursor, asset.bytes);

        let mut buf = vec![0u8; 65536];
        while cursor < asset.bytes {
            let count = ((asset.bytes - cursor).min(65536)) as usize;
            let chunk: Vec<u8> = match (&mut file_opt, &content) {
                (Some(f), _) => {
                    let slice = &mut buf[..count];
                    f.read_exact(slice)
                        .map_err(|_| LibraryError::new("Desktop file changed"))?;
                    slice.to_vec()
                }
                (None, PeerContent::Text(data)) => data[cursor as usize..(cursor as usize + count)].to_vec(),
                _ => unreachable!(),
            };
            write_typed_frame(tls, 2, &chunk).await?;
            cursor += count as u64;
            self.update_progress(conn_id, true, &track.title, kind.as_str(), song_index, song_total, cursor, asset.bytes);
        }

        let receipt_bytes = read_typed_frame(tls, 1, 4096, 90).await?;
        let receipt: serde_json::Value = serde_json::from_slice(&receipt_bytes)
            .map_err(|_| LibraryError::new("Invalid phone upload receipt"))?;
        let r_status = receipt.get("status").and_then(|v| v.as_str()).unwrap_or("");
        if r_status == "saved" {
            Ok(None)
        } else {
            Ok(Some(upload_reject_message(r_status)))
        }
    }

    fn update_progress(
        &self,
        conn_id: u64,
        sending: bool,
        song_title: &str,
        kind_title: &str,
        song_index: usize,
        song_total: usize,
        byte_done: u64,
        byte_total: u64,
    ) {
        {
            let mut st = self.state.lock();
            if st.active_conn_id != Some(conn_id) || !st.busy {
                return;
            }
            st.progress = Some(PeerTransferProgress {
                sending,
                song_title: song_title.to_string(),
                kind_title: kind_title.to_string(),
                song_index,
                song_total,
                byte_done,
                byte_total,
            });
        }
        self.emit();
    }
}

fn upload_reject_message(status: &str) -> String {
    match status {
        "no-space" => "Insufficient phone storage".to_string(),
        "deleted" => "Removed on phone".to_string(),
        "checksum" => "Checksum failed on phone".to_string(),
        "asset-changed" => "Phone file changed".to_string(),
        "audio-missing" => "Phone is missing original track".to_string(),
        "commit-rejected" => "Phone rejected import".to_string(),
        _ => "Phone rejected file".to_string(),
    }
}

fn ct_eq(a: &[u8], b: &[u8]) -> bool {
    if a.len() != b.len() {
        return false;
    }
    let mut diff = 0u8;
    for (&x, &y) in a.iter().zip(b.iter()) {
        diff |= x ^ y;
    }
    diff == 0
}

async fn read_exact_timeout(
    tls: &mut TlsStream<TcpStream>,
    buf: &mut [u8],
    secs: u64,
) -> bool {
    matches!(
        tokio::time::timeout(Duration::from_secs(secs), tls.read_exact(buf)).await,
        Ok(Ok(_))
    )
}

async fn write_raw_frame(
    tls: &mut TlsStream<TcpStream>,
    status: &str,
    token: Option<&str>,
) -> bool {
    let mut obj = serde_json::json!({ "status": status });
    if let Some(t) = token {
        obj["token"] = serde_json::Value::String(t.to_string());
    }
    let Ok(payload) = serde_json::to_vec(&obj) else {
        return false;
    };
    let len = (payload.len() as u32).to_be_bytes();
    let mut out = Vec::with_capacity(4 + payload.len());
    out.extend_from_slice(&len);
    out.extend_from_slice(&payload);
    tokio::time::timeout(Duration::from_secs(15), tls.write_all(&out))
        .await
        .map_or(false, |r| r.is_ok())
        && tls.flush().await.is_ok()
}

async fn write_typed_frame(
    tls: &mut TlsStream<TcpStream>,
    kind: u8,
    payload: &[u8],
) -> Result<(), LibraryError> {
    let len = (payload.len() as u32).to_be_bytes();
    let mut out = Vec::with_capacity(5 + payload.len());
    out.push(kind);
    out.extend_from_slice(&len);
    out.extend_from_slice(payload);
    tokio::time::timeout(Duration::from_secs(15), tls.write_all(&out))
        .await
        .map_err(|_| LibraryError::new("Peer write timed out"))?
        .map_err(|_| LibraryError::new("Peer connection closed"))?;
    tls.flush()
        .await
        .map_err(|_| LibraryError::new("Peer connection closed"))?;
    Ok(())
}

async fn read_typed_frame(
    tls: &mut TlsStream<TcpStream>,
    expected_type: u8,
    limit: usize,
    timeout_secs: u64,
) -> Result<Vec<u8>, LibraryError> {
    let mut hdr = [0u8; 5];
    if !read_exact_timeout(tls, &mut hdr, timeout_secs).await {
        return Err(LibraryError::new("Peer connection timed out or closed"));
    }
    let count = u32::from_be_bytes([hdr[1], hdr[2], hdr[3], hdr[4]]) as usize;
    if hdr[0] != expected_type || count == 0 || count > limit {
        return Err(LibraryError::new("Invalid peer chunk frame"));
    }
    let mut buf = vec![0u8; count];
    if !read_exact_timeout(tls, &mut buf, timeout_secs).await {
        return Err(LibraryError::new("Peer chunk read timed out"));
    }
    Ok(buf)
}

async fn peer_request<T: serde::de::DeserializeOwned>(
    tls: &mut TlsStream<TcpStream>,
    req: serde_json::Value,
) -> Result<T, LibraryError> {
    let bytes = serde_json::to_vec(&req)
        .map_err(|e| LibraryError::new(format!("JSON serialize failed: {e}")))?;
    write_typed_frame(tls, 1, &bytes).await?;
    let reply = read_typed_frame(tls, 1, 256 * 1024, 60).await?;
    serde_json::from_slice(&reply).map_err(|_| LibraryError::new("Invalid peer JSON reply"))
}

// Keep unused sha256_bytes import warning away if only used elsewhere
#[allow(dead_code)]
fn _sha_check_helper(b: &[u8]) -> String {
    sha256_bytes(b)
}
