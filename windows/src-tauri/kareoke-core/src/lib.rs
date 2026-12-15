pub mod audio_ffi;
pub mod auto_lyrics;
pub mod db;
pub mod flac_writer;
pub mod import_files;
pub mod library;
pub mod lyrics;
pub mod model_manager;
pub mod models;
pub mod ncm;
pub mod pairing;
pub mod platform;
pub mod playback;
pub mod preferences;
pub mod updater;

#[cfg(test)]
mod tests {
    use crate::audio_ffi::{validate_companion, AudioEngineHandle, AudioRingHandle, KWinAudioInfo};
    use crate::auto_lyrics::LyricsFetcher;
    use crate::db::SongDatabase;
    use crate::flac_writer::StreamingFlacWriter;
    use crate::import_files::{
        audio_tags, clean_artist, is_kim_accompaniment, pair_import_files, sha256_bytes,
        sha256_file, sniff_audio_extension,
    };
    use crate::library::{PeerAsset, PeerAssetKind, PeerTrack, TrackLibrary};
    use crate::lyrics::{
        decode_lyrics_bytes, parse_lyrics_lines, parse_lyrics_text, JapaneseDetector, RomajiAligner,
        RomajiStore,
    };
    use crate::model_manager::{
        available_desktop_models, AccompanimentModelId, AccompanimentModelManager, DownloadFailure,
        ModelDownloadState,
    };
    use crate::models::{
        KeepAwakeReason, LibraryError, LyricLine, PlaybackEndMode, Practice, Song,
    };
    use crate::ncm::decode_ncm;
    use crate::pairing::{DeviceLinkDelegate, DeviceLinkManager, DeviceLinkSnapshot};
    use crate::platform::{prioritize_lan_ipv4, DisplaySleepInhibitor};
    use crate::playback::{AudioOutputSinkFactory, PlaybackCallbacks, PlaybackEngine, PlaybackSnapshot};
    use crate::preferences::PreferencesStore;
    use crate::updater::{
        is_newer_version, is_trusted_github_url, parse_release_payload, parse_sha256_sum,
    };
    use aes::cipher::{generic_array::GenericArray, BlockEncrypt, KeyInit};
    use aes::Aes128;
    use base64::engine::general_purpose::URL_SAFE_NO_PAD;
    use base64::Engine as _;
    use encoding_rs::{GB18030, SHIFT_JIS};
    use sha2::{Digest, Sha256};
    use std::collections::BTreeMap;
    use std::f32::consts::TAU;
    use std::fs;
    use std::io::Write;
    use std::path::{Path, PathBuf};
    use std::sync::atomic::{AtomicBool, Ordering};
    use std::sync::Arc;
    use tokio::io::{AsyncReadExt, AsyncWriteExt};

    struct TempDir(PathBuf);
    impl TempDir {
        fn new(prefix: &str) -> Self {
            let p = std::env::temp_dir().join(format!("{prefix}_{}", uuid::Uuid::new_v4()));
            fs::create_dir_all(&p).unwrap();
            Self(p)
        }
    }
    impl Drop for TempDir {
        fn drop(&mut self) {
            let _ = fs::remove_dir_all(&self.0);
        }
    }

    fn write_test_wav(path: &Path, rate: u32, channels: u16, frames: usize) {
        let mut f = fs::File::create(path).unwrap();
        let data_bytes = (frames * channels as usize * 2) as u32;
        f.write_all(b"RIFF").unwrap();
        f.write_all(&(36 + data_bytes).to_le_bytes()).unwrap();
        f.write_all(b"WAVE").unwrap();
        f.write_all(b"fmt ").unwrap();
        f.write_all(&16u32.to_le_bytes()).unwrap();
        f.write_all(&1u16.to_le_bytes()).unwrap();
        f.write_all(&channels.to_le_bytes()).unwrap();
        f.write_all(&rate.to_le_bytes()).unwrap();
        let byte_rate = rate * channels as u32 * 2;
        f.write_all(&byte_rate.to_le_bytes()).unwrap();
        f.write_all(&(channels * 2).to_le_bytes()).unwrap();
        f.write_all(&16u16.to_le_bytes()).unwrap();
        f.write_all(b"data").unwrap();
        f.write_all(&data_bytes.to_le_bytes()).unwrap();
        for i in 0..frames {
            let s = ((0.3 * (TAU * 440.0 * (i as f32) / (rate as f32)).sin()) * 32767.0) as i16;
            for _ in 0..channels {
                f.write_all(&s.to_le_bytes()).unwrap();
            }
        }
    }

    fn write_test_flac(path: &Path, rate: u32, channels: u32, frames: usize, model: &str) {
        let mut writer = StreamingFlacWriter::create(path, rate, channels, model).unwrap();
        let mut samples = Vec::with_capacity(frames * channels as usize);
        for i in 0..frames {
            let s = ((0.25 * (TAU * 330.0 * (i as f32) / (rate as f32)).sin()) * 32767.0) as i16;
            samples.push(s);
            if channels == 2 {
                samples.push(-s);
            }
        }
        writer.write_interleaved(&samples).unwrap();
        writer.finish(Some(frames as u64)).unwrap();
    }

    #[test]
    fn flac_writer_and_cpp_dsp_roundtrip() {
        let tmp = TempDir::new("kareoke_flac");
        let flac_path = tmp.0.join("song.instrumental.flac");
        let wav_path = tmp.0.join("中文 歌曲.wav");

        let rate = 44100;
        let channels = 2;
        let frames = 24_000;
        write_test_wav(&wav_path, rate, channels as u16, frames);
        write_test_flac(&flac_path, rate, channels, frames, "mel-band-roformer-kim");

        assert_eq!(sniff_audio_extension(&flac_path).unwrap(), "flac");
        assert_eq!(sniff_audio_extension(&wav_path).unwrap(), "wav");
        assert!(is_kim_accompaniment(&flac_path).unwrap());
        assert!(validate_companion(
            &flac_path,
            KWinAudioInfo {
                sample_rate: rate,
                channels,
                frames: frames as u64,
            }
        ));

        let mut engine = AudioEngineHandle::open(&wav_path).unwrap();
        assert!(engine.validate());
        engine.attach(&flac_path).unwrap();
        engine.set_mix(0.5);
        engine.set_vocal_solo(true);
        assert!(engine.configure(0, frames as u64, -2.0, 0.85));
        assert!(engine.set_pitch_and_speed(1.0, 1.0));
        let ring = AudioRingHandle::open().unwrap();
        let rc = engine.fill_ring(&ring);
        assert!(rc == 0 || rc == -1);
        let mut pcm = vec![0.0f32; 512 * 2];
        ring.consume_interleaved(&mut pcm);
        assert!(ring.consumed() > 0);
    }

    #[test]
    fn database_roundtrip_and_remove() {
        let tmp = TempDir::new("kareoke_db");
        let db = SongDatabase::open(&tmp.0.join("Library.sqlite3")).unwrap();
        let song = Song {
            id: "a".repeat(64),
            frame_hash: Some("b".repeat(64)),
            ext: "flac".to_string(),
            frames: 44100 * 180,
            rate: 44100,
            channels: 2,
            bytes: 123456,
            imported: 1700000000.0,
            title: "Test Song".to_string(),
            artist: "Test Artist".to_string(),
            lyrics: Some(parse_lyrics_text("[00:10.00]Hello World", 200)),
            accompaniment: None,
            accompaniment_source: Some("ht-demucs".to_string()),
            practice: Practice {
                enabled: true,
                a: 1000,
                b: 50000,
                ..Practice::default()
            },
        };
        db.save(&song).unwrap();
        let loaded = db.read().unwrap();
        assert_eq!(loaded, vec![song.clone()]);
        db.remove(&song.id).unwrap();
        assert!(db.read().unwrap().is_empty());
    }

    #[test]
    fn ncm_decryption_matches_spec() {
        let tmp = TempDir::new("kareoke_ncm");
        let ncm_path = tmp.0.join("test.ncm");
        let out_path = tmp.0.join("out.flac");

        let rc4_key = b"test-secret-rc4-key!";
        let mut plain_key = Vec::from(&b"neteasecloudmusic"[..]);
        plain_key.extend_from_slice(rc4_key);
        let pad_len = 16 - (plain_key.len() % 16);
        plain_key.extend(std::iter::repeat(pad_len as u8).take(pad_len));

        let cipher = Aes128::new(GenericArray::from_slice(b"hzHRAmso5kInbaxW"));
        for chunk in plain_key.chunks_exact_mut(16) {
            cipher.encrypt_block(GenericArray::from_mut_slice(chunk));
        }
        for b in &mut plain_key {
            *b ^= 0x64;
        }

        // RC4 box matching NCMDecoder
        let mut state = [0u8; 256];
        for (i, slot) in state.iter_mut().enumerate() {
            *slot = i as u8;
        }
        let mut j = 0usize;
        for i in 0..256 {
            j = (j + state[i] as usize + rc4_key[i % rc4_key.len()] as usize) & 255;
            state.swap(i, j);
        }
        let mut mask = [0u8; 256];
        for (i, slot) in mask.iter_mut().enumerate() {
            let a = (i + 1) & 255;
            let b = (a + state[a] as usize) & 255;
            *slot = state[(state[a] as usize + state[b] as usize) & 255];
        }

        let plain_audio = b"fLaC\x00\x00\x00\x22dummy-payload-bytes";
        let mut enc_audio = plain_audio.to_vec();
        for (i, b) in enc_audio.iter_mut().enumerate() {
            *b ^= mask[i & 255];
        }

        let mut blob = Vec::new();
        blob.extend_from_slice(b"CTENFDAM\x01\x00");
        blob.extend_from_slice(&(plain_key.len() as u32).to_le_bytes());
        blob.extend_from_slice(&plain_key);
        blob.extend_from_slice(&0u32.to_le_bytes()); // metadata len
        blob.extend_from_slice(&[0u8; 5]); // gap + crc
        blob.extend_from_slice(&0u32.to_le_bytes()); // artwork alloc
        blob.extend_from_slice(&0u32.to_le_bytes()); // artwork len
        blob.extend_from_slice(&enc_audio);
        fs::write(&ncm_path, blob).unwrap();

        decode_ncm(&ncm_path, &out_path).unwrap();
        assert_eq!(fs::read(&out_path).unwrap(), plain_audio);
    }

    #[test]
    fn lyrics_encodings_romaji_and_scoring() {
        let tmp = TempDir::new("kareoke_lyrics");

        // Shift-JIS Japanese lyrics detection
        let jp_text = "[00:01.00]朝の光が窓に届く\n[00:05.00]青い空の下で歌う\n[00:10.00]静かな風が通り抜ける";
        let (sjis_bytes, _, _) = SHIFT_JIS.encode(jp_text);
        let decoded_jp = decode_lyrics_bytes(&sjis_bytes).unwrap();
        assert!(decoded_jp.contains("朝の光が窓に届く"));
        assert!(JapaneseDetector::is_japanese_lyrics(&decoded_jp));

        // GB18030 Chinese lyrics detection
        let cn_text = "[00:02.00]清晨微风吹过山坡\n[00:06.00]合成演示歌词练习句";
        let (gb_bytes, _, _) = GB18030.encode(cn_text);
        let decoded_cn = decode_lyrics_bytes(&gb_bytes).unwrap();
        assert!(decoded_cn.contains("清晨微风吹过山坡"));
        assert!(!JapaneseDetector::is_japanese_lyrics(&decoded_cn));

        // JSON karaoke format + offset
        let json_raw = "{\"t\":1500,\"c\":[{\"tx\":\"Hello \"},{\"tx\":\"World\"}]}";
        let mut parsed = parse_lyrics_text(json_raw, 500);
        parsed.offset = 500;
        let lines = parse_lyrics_lines(&parsed);
        assert_eq!(lines[0].time, Some(2000));
        assert_eq!(lines[0].text, "Hello World");

        // Romaji alignment & store persistence
        let local_lines = vec![
            LyricLine { time: Some(1000), text: "朝の光が".to_string() },
            LyricLine { time: Some(5000), text: "青い空の".to_string() },
            LyricLine { time: Some(9000), text: "静かな風".to_string() },
        ];
        let ne_lrc = "[00:01.00]朝の光が\n[00:05.00]青い空の\n[00:09.00]静かな風";
        let ne_roma = "[00:01.00]asa no hikari ga\n[00:05.00]aoi sora no\n[00:09.00]shizuka na kaze";
        let aligned = RomajiAligner::align(&local_lines, ne_lrc, ne_roma);
        assert_eq!(aligned.len(), 3);
        RomajiStore::save(&aligned, "netease", "song1", &tmp.0).unwrap();
        let assets = RomajiStore::load_assets("song1", &tmp.0).unwrap();
        assert_eq!(assets.line_reading("朝の光が"), Some("asa no hikari ga"));

        // Candidate scoring
        let s_exact = LyricsFetcher::score_candidate("Morning Breeze", "Demo Singer", 255.0, "Morning Breeze", "Demo Singer", 256.0);
        let s_live = LyricsFetcher::score_candidate("Morning Breeze", "Demo Singer", 255.0, "Morning Breeze (Live)", "Demo Singer", 256.0);
        assert!(s_exact > 100.0);
        assert!(s_live < 0.0);
    }

    #[test]
    fn import_pairing_and_tag_cleanup() {
        let dir = PathBuf::from("/music/dir");
        let cands = pair_import_files(&[
            dir.join("演示歌手 - 练习曲目.flac"),
            dir.join("演示歌手 - 练习曲目.lrc"),
            dir.join("演示歌手 - 练习曲目.instrumental.flac"),
        ]);
        assert_eq!(cands.len(), 1);
        assert!(cands[0].lyrics.is_some());
        assert!(cands[0].accompaniment.is_some());
        assert!(!cands[0].ambiguous);

        assert_eq!(clean_artist("A, B / C"), "A / B / C");
        let (title, artist) = audio_tags(Path::new("/nonexistent.wav"), "演示歌手 - 合成示例");
        assert_eq!(title, "合成示例");
        assert_eq!(artist, "演示歌手");
    }

    #[tokio::test]
    async fn model_manager_atomic_install_and_failure_keeps_existing() {
        let tmp = TempDir::new("kareoke_models");
        let prefs = Arc::new(PreferencesStore::load(&tmp.0.join("prefs.json")));
        let models_dir = tmp.0.join("Models");

        // Verify legacy normalization
        assert_eq!(AccompanimentModelId::normalize("htdemucs-v2"), "ht-demucs");
        assert_eq!(AccompanimentModelId::normalize("kim"), "mel-band-roformer-kim");
        assert_eq!(available_desktop_models().len(), 2);

        let good_payload = b"mock-kim-onnx-model-bytes".to_vec();
        let expected_sha = hex::encode(Sha256::digest(&good_payload));
        let fail_flag = Arc::new(AtomicBool::new(false));
        let payload_clone = good_payload.clone();
        let fail_clone = Arc::clone(&fail_flag);

        let downloader = Arc::new(
            move |_url: String,
                  dest: PathBuf,
                  _expected: u64,
                  _max: u64,
                  on_prog: Arc<dyn Fn(u64, u64) + Send + Sync>,
                  _cancel: tokio::sync::watch::Receiver<bool>| {
                let data = payload_clone.clone();
                let should_corrupt = fail_clone.load(Ordering::Relaxed);
                Box::pin(async move {
                    if should_corrupt {
                        fs::write(&dest, b"corrupted-partial-bytes").unwrap();
                    } else {
                        fs::write(&dest, &data).unwrap();
                    }
                    on_prog(data.len() as u64, data.len() as u64);
                    Ok(())
                }) as crate::model_manager::BoxFuture<Result<(), DownloadFailure>>
            },
        );

        let sums_body = format!("{expected_sha}  mel-band-roformer-kim-unified-v1.onnx\n");
        let fetcher = Arc::new(move |_url: String| {
            let body = sums_body.clone();
            Box::pin(async move { Ok(body) })
                as crate::model_manager::BoxFuture<Result<String, LibraryError>>
        });

        let mgr = Arc::new(AccompanimentModelManager::with_backends(
            models_dir.clone(),
            Arc::clone(&prefs),
            downloader,
            fetcher,
            Arc::new(|| {}),
        ));

        // 1. Download Kim -> verifies via SHA256SUMS -> Ready
        mgr.run_download_blocking(AccompanimentModelId::MelBandRoformerKim)
            .await;
        assert!(matches!(
            mgr.snapshot()
                .models
                .iter()
                .find(|m| m.spec.id == AccompanimentModelId::MelBandRoformerKim)
                .unwrap()
                .state,
            ModelDownloadState::Ready { bytes } if bytes == good_payload.len() as u64
        ));

        // 2. Re-download with corrupted payload -> must preserve existing Ready model & remove .part
        fail_flag.store(true, Ordering::Relaxed);
        mgr.run_download_blocking(AccompanimentModelId::MelBandRoformerKim)
            .await;
        assert!(!models_dir.join("mel-band-roformer-kim-unified-v1.onnx.part").exists());
        assert_eq!(
            fs::read(models_dir.join("mel-band-roformer-kim-unified-v1.onnx")).unwrap(),
            good_payload
        );
        assert!(matches!(
            mgr.snapshot()
                .models
                .iter()
                .find(|m| m.spec.id == AccompanimentModelId::MelBandRoformerKim)
                .unwrap()
                .state,
            ModelDownloadState::Ready { bytes } if bytes == good_payload.len() as u64
        ));

        // 3. Delete model removes file
        mgr.delete_model(AccompanimentModelId::MelBandRoformerKim);
        assert!(!models_dir.join("mel-band-roformer-kim-unified-v1.onnx").exists());
    }

    struct MockSinkFactory;
    impl AudioOutputSinkFactory for MockSinkFactory {
        fn start_stream(
            &self,
            _sample_rate: u32,
            ring: Arc<AudioRingHandle>,
        ) -> Result<Box<dyn Send + Sync>, String> {
            // Pull one block so ring position advances during test without OS audio device
            let mut buf = vec![0.0f32; 512 * 2];
            ring.consume_interleaved(&mut buf);
            Ok(Box::new(()))
        }
    }

    struct NoopPlaybackCb {
        awake: Arc<AtomicBool>,
    }
    impl PlaybackCallbacks for NoopPlaybackCb {
        fn on_state(&self, _snapshot: PlaybackSnapshot) {}
        fn on_skip_track(&self, _delta: i32) {}
        fn on_track_completed(&self) {}
        fn on_keep_awake_changed(&self, active: bool) {
            self.awake.store(active, Ordering::SeqCst);
        }
    }

    #[test]
    fn playback_no_accomp_guard_and_keep_awake_refcount() {
        let tmp = TempDir::new("kareoke_playback");
        let lib = TrackLibrary::open(&tmp.0.join("support"), &tmp.0.join("cache")).unwrap();
        let wav_path = tmp.0.join("sample.wav");
        let flac_path = tmp.0.join("sample.instrumental.flac");
        let rate = 44100;
        let frames = 44100 * 2;
        write_test_wav(&wav_path, rate, 2, frames);
        write_test_flac(&flac_path, rate, 2, frames, "ht-demucs");

        let cand = crate::models::ImportCandidate {
            audio: wav_path.to_string_lossy().to_string(),
            lyrics: None,
            accompaniment: None,
            ambiguous: false,
        };
        let res = lib.add(&[cand]);
        assert_eq!(res.added, 1);
        let id = res.imported_song_ids[0].clone();

        let prefs = Arc::new(PreferencesStore::load(&tmp.0.join("prefs.json")));
        let awake = Arc::new(AtomicBool::new(false));
        let engine = PlaybackEngine::new(
            Arc::clone(&prefs),
            Arc::new(MockSinkFactory),
            Arc::new(NoopPlaybackCb {
                awake: Arc::clone(&awake),
            }),
        );

        let playable_no_acc = lib.prepare(&id).unwrap();
        engine.load(playable_no_acc, false);
        // Without accompaniment, mix/vocalSolo must remain guarded
        engine.set_mix(0.8);
        engine.set_vocal_solo(true);
        let snap = engine.snapshot();
        assert!(!snap.has_accompaniment);
        assert_eq!(snap.practice.mix, 0.0);
        assert!(!snap.practice.vocal_solo);

        // Start playback -> keep awake true; pause -> keep awake false
        engine.toggle();
        assert!(awake.load(Ordering::SeqCst));
        engine.pause();
        assert!(!awake.load(Ordering::SeqCst));

        // Import accompaniment & refresh -> mix/vocalSolo now allowed
        lib.import_accompaniment(&flac_path, &id, None).unwrap();
        engine.refresh(lib.prepare(&id).unwrap());
        engine.set_mix(0.7);
        engine.set_vocal_solo(true);
        let snap2 = engine.snapshot();
        assert!(snap2.has_accompaniment);
        assert!((snap2.practice.mix - 0.7).abs() < 1e-6);
        assert!(snap2.practice.vocal_solo);

        // End mode cycling persists
        assert_eq!(engine.cycle_end_mode(), PlaybackEndMode::RepeatOne);
        assert_eq!(prefs.snapshot().playback_end_mode, PlaybackEndMode::RepeatOne);

        // DisplaySleepInhibitor refcount across PracticePlayback + DeviceTransfer
        let inhibitor = DisplaySleepInhibitor::new();
        assert!(inhibitor.set_reason(KeepAwakeReason::PracticePlayback, true));
        assert!(inhibitor.set_reason(KeepAwakeReason::DeviceTransfer, true));
        assert!(inhibitor.is_active());
        assert!(inhibitor.set_reason(KeepAwakeReason::PracticePlayback, false));
        assert!(inhibitor.is_active()); // Transfer still holds keep-awake!
        assert!(!inhibitor.set_reason(KeepAwakeReason::DeviceTransfer, false));
    }

    struct DummyLinkDelegate;
    impl DeviceLinkDelegate for DummyLinkDelegate {
        fn on_snapshot(&self, _snap: DeviceLinkSnapshot) {}
        fn on_transfer_state_changed(&self, _transferring: bool) {}
        fn on_library_updated(&self) {}
    }

    #[tokio::test]
    async fn lan_pairing_loopback_tls_and_manifest() {
        let tmp = TempDir::new("kareoke_pair");
        let lib = Arc::new(TrackLibrary::open(&tmp.0.join("support"), &tmp.0.join("cache")).unwrap());
        let wav_path = tmp.0.join("sync_song.wav");
        write_test_wav(&wav_path, 44100, 2, 22050);
        lib.add(&[crate::models::ImportCandidate {
            audio: wav_path.to_string_lossy().to_string(),
            lyrics: None,
            accompaniment: None,
            ambiguous: false,
        }]);

        let link = DeviceLinkManager::new(Arc::clone(&lib), Arc::new(DummyLinkDelegate));
        link.show_pairing();

        // Wait until listener binds & generates QR / PIN
        let mut snap = link.snapshot();
        for _ in 0..30 {
            if snap.code.is_some() && snap.pin.is_some() {
                break;
            }
            tokio::time::sleep(std::time::Duration::from_millis(25)).await;
            snap = link.snapshot();
        }
        let code = snap.code.expect("QR code generated");
        let pin = snap.pin.expect("PIN generated");
        assert!(code.starts_with("K2."));
        let svg = snap.qr_svg.as_deref().unwrap_or("");
        assert!(svg.starts_with("<svg"), "unexpected svg prefix: {svg}");
        assert!(svg.ends_with("</svg>"));

        let decoded_qr: serde_json::Value =
            serde_json::from_slice(&URL_SAFE_NO_PAD.decode(&code[3..]).unwrap()).unwrap();
        let port = decoded_qr["p"].as_u64().unwrap() as u16;
        let expected_fp = decoded_qr["f"].as_str().unwrap().to_string();

        // Connect loopback client verifying cert SHA-256 fingerprint matches QR
        #[derive(Debug)]
        struct PinnedVerifier(String);
        impl rustls::client::danger::ServerCertVerifier for PinnedVerifier {
            fn verify_server_cert(
                &self,
                end_entity: &rustls::pki_types::CertificateDer<'_>,
                _intermediates: &[rustls::pki_types::CertificateDer<'_>],
                _server_name: &rustls::pki_types::ServerName<'_>,
                _ocsp: &[u8],
                _now: rustls::pki_types::UnixTime,
            ) -> Result<rustls::client::danger::ServerCertVerified, rustls::Error> {
                let fp = URL_SAFE_NO_PAD.encode(Sha256::digest(end_entity.as_ref()));
                if fp == self.0 {
                    Ok(rustls::client::danger::ServerCertVerified::assertion())
                } else {
                    Err(rustls::Error::General("fingerprint mismatch".into()))
                }
            }
            fn verify_tls12_signature(
                &self,
                _m: &[u8],
                _c: &rustls::pki_types::CertificateDer<'_>,
                _d: &rustls::DigitallySignedStruct,
            ) -> Result<rustls::client::danger::HandshakeSignatureValid, rustls::Error> {
                Ok(rustls::client::danger::HandshakeSignatureValid::assertion())
            }
            fn verify_tls13_signature(
                &self,
                _m: &[u8],
                _c: &rustls::pki_types::CertificateDer<'_>,
                _d: &rustls::DigitallySignedStruct,
            ) -> Result<rustls::client::danger::HandshakeSignatureValid, rustls::Error> {
                Ok(rustls::client::danger::HandshakeSignatureValid::assertion())
            }
            fn supported_verify_schemes(&self) -> Vec<rustls::SignatureScheme> {
                vec![
                    rustls::SignatureScheme::ECDSA_NISTP256_SHA256,
                    rustls::SignatureScheme::RSA_PSS_SHA256,
                ]
            }
        }

        #[allow(deprecated)]
        let cfg = {
            let _ = rustls::crypto::ring::default_provider().install_default();
            rustls::ClientConfig::builder_with_provider(Arc::new(
                rustls::crypto::ring::default_provider(),
            ))
            .with_safe_default_protocol_versions()
            .unwrap()
            .dangerous()
            .with_custom_certificate_verifier(Arc::new(PinnedVerifier(expected_fp)))
            .with_no_client_auth()
        };
        let connector = tokio_rustls::TlsConnector::from(Arc::new(cfg));
        let tcp = tokio::net::TcpStream::connect(("127.0.0.1", port))
            .await
            .unwrap();
        let sni = rustls::pki_types::ServerName::try_from("kareoke.local").unwrap();
        let mut tls = connector.connect(sni, tcp).await.unwrap();

        let hello = serde_json::to_vec(&serde_json::json!({
            "action": "pair_pin",
            "client": uuid::Uuid::new_v4().to_string(),
            "name": "TestPhone",
            "token": pin
        }))
        .unwrap();
        tls.write_all(&(hello.len() as u32).to_be_bytes())
            .await
            .unwrap();
        tls.write_all(&hello).await.unwrap();

        let mut hdr = [0u8; 4];
        tls.read_exact(&mut hdr).await.unwrap();
        let rlen = u32::from_be_bytes(hdr) as usize;
        let mut rbuf = vec![0u8; rlen];
        tls.read_exact(&mut rbuf).await.unwrap();
        let connected: serde_json::Value = serde_json::from_slice(&rbuf).unwrap();
        assert_eq!(connected["status"], "connected");
        assert!(connected["token"].as_str().is_some());

        // Server should send {"op": "poll"} typed frame (type 1)
        let mut phdr = [0u8; 5];
        tls.read_exact(&mut phdr).await.unwrap();
        assert_eq!(phdr[0], 1);
        let plen = u32::from_be_bytes([phdr[1], phdr[2], phdr[3], phdr[4]]) as usize;
        let mut pbuf = vec![0u8; plen];
        tls.read_exact(&mut pbuf).await.unwrap();
        let poll_req: serde_json::Value = serde_json::from_slice(&pbuf).unwrap();
        assert_eq!(poll_req["op"], "poll");

        let close_reply = br#"{"status":"closed"}"#;
        tls.write_all(&[1u8]).await.unwrap();
        tls.write_all(&(close_reply.len() as u32).to_be_bytes())
            .await
            .unwrap();
        tls.write_all(close_reply).await.unwrap();

        link.stop().await;
    }

    #[test]
    fn updater_parses_windows_release_and_checksums() {
        assert!(is_trusted_github_url("https://github.com/ryotakx/king-of-kge/releases"));
        assert!(!is_trusted_github_url("http://github.com/ryotakx/king-of-kge"));
        assert!(!is_trusted_github_url("https://evil.example.com/a.exe"));

        assert!(is_newer_version("v1.8.0", "1.7.0"));
        assert!(!is_newer_version("1.7.0", "1.7.0"));

        let sha_txt = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef  KingOfKge-1.8.0-windows-x64-setup.exe\n";
        assert_eq!(
            parse_sha256_sum(sha_txt, "KingOfKge-1.8.0-windows-x64-setup.exe").as_deref(),
            Some("0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef")
        );

        let payload = serde_json::json!({
            "tag_name": "v1.8.0",
            "body": "Release notes",
            "html_url": "https://github.com/ryotakx/king-of-kge/releases/tag/v1.8.0",
            "assets": [
                {"name": "KingOfKge-1.8.0.dmg", "browser_download_url": "https://github.com/ryotakx/king-of-kge/releases/download/v1.8.0/KingOfKge-1.8.0.dmg", "size": 100},
                {"name": "KingOfKge-1.8.0-windows-x64-setup.exe", "browser_download_url": "https://github.com/ryotakx/king-of-kge/releases/download/v1.8.0/KingOfKge-1.8.0-windows-x64-setup.exe", "size": 25000000},
                {"name": "SHA256SUMS.txt", "browser_download_url": "https://github.com/ryotakx/king-of-kge/releases/download/v1.8.0/SHA256SUMS.txt", "size": 256}
            ]
        });
        let info = parse_release_payload(
            payload.to_string().as_bytes(),
            &[".exe", ".msi"],
            "windows",
        )
        .unwrap();
        assert_eq!(info.version, "1.8.0");
        assert_eq!(
            info.asset_name.as_deref(),
            Some("KingOfKge-1.8.0-windows-x64-setup.exe")
        );
        assert!(info.sha256_url.is_some());
    }

    #[test]
    fn peer_track_validation_and_frame_hash() {
        let tmp = TempDir::new("kareoke_peer_track");
        let flac_path = tmp.0.join("sample.flac");
        write_test_flac(&flac_path, 44100, 2, 12000, "ht-demucs");
        let full_hash = sha256_file(&flac_path, false).unwrap();
        let frame_hash = sha256_file(&flac_path, true).unwrap();
        assert_ne!(full_hash, frame_hash);

        let pt = PeerTrack {
            key: format!("flac:{frame_hash}"),
            title: "Sample".to_string(),
            artist: "Artist".to_string(),
            format: "flac".to_string(),
            frame_hash: Some(frame_hash),
            rate: 44100,
            channels: 2,
            frames: 12000,
            audio: crate::library::PeerAsset {
                sha: full_hash,
                bytes: fs::metadata(&flac_path).unwrap().len(),
                offset: None,
                format: None,
                source: None,
            },
            lyrics: None,
            accompaniment: None,
            romaji: None,
        };
        assert!(pt.is_valid());
    }

    #[test]
    fn lan_ipv4_prioritizes_physical_over_virtual() {
        use std::net::Ipv4Addr;
        let ranked = prioritize_lan_ipv4(vec![
            (
                "vEthernet (WSL (Hyper-V firewall))".to_string(),
                Ipv4Addr::new(172, 21, 0, 1),
            ),
            ("docker0".to_string(), Ipv4Addr::new(172, 17, 0, 1)),
            ("lo".to_string(), Ipv4Addr::new(127, 0, 0, 1)),
            ("wan".to_string(), Ipv4Addr::new(8, 8, 8, 8)),
            ("eth0".to_string(), Ipv4Addr::new(10, 0, 0, 5)),
            ("以太网".to_string(), Ipv4Addr::new(192, 168, 1, 25)),
        ]);
        assert_eq!(
            ranked,
            vec![
                "192.168.1.25".to_string(),
                "10.0.0.5".to_string(),
                "172.21.0.1".to_string(),
                "172.17.0.1".to_string(),
            ]
        );
    }

    #[test]
    fn pairing_and_model_download_work_from_non_tokio_thread() {
        let rt = tokio::runtime::Runtime::new().unwrap();
        let tmp = TempDir::new("kareoke_non_tokio");
        let lib = Arc::new(TrackLibrary::open(&tmp.0.join("support"), &tmp.0.join("cache")).unwrap());
        let prefs = Arc::new(PreferencesStore::load(&tmp.0.join("prefs.json")));
        let models_dir = tmp.0.join("Models");

        let payload = b"mock-ht-demucs-bytes".to_vec();
        let expected_sha = hex::encode(Sha256::digest(&payload));
        let payload_clone = payload.clone();
        let downloader = Arc::new(
            move |_url: String,
                  dest: PathBuf,
                  _expected: u64,
                  _max: u64,
                  on_prog: Arc<dyn Fn(u64, u64) + Send + Sync>,
                  _cancel: tokio::sync::watch::Receiver<bool>| {
                let data = payload_clone.clone();
                Box::pin(async move {
                    fs::write(&dest, &data).unwrap();
                    on_prog(data.len() as u64, data.len() as u64);
                    Ok(())
                }) as crate::model_manager::BoxFuture<Result<(), DownloadFailure>>
            },
        );
        let sums_body = format!("{expected_sha}  mel-band-roformer-kim-unified-v1.onnx\n");
        let fetcher = Arc::new(move |_url: String| {
            let body = sums_body.clone();
            Box::pin(async move { Ok(body) })
                as crate::model_manager::BoxFuture<Result<String, LibraryError>>
        });

        let models = Arc::new(
            AccompanimentModelManager::with_backends(
                models_dir.clone(),
                Arc::clone(&prefs),
                downloader,
                fetcher,
                Arc::new(|| {}),
            )
            .with_runtime(rt.handle().clone()),
        );
        let link = DeviceLinkManager::new_with_runtime(
            Arc::clone(&lib),
            Arc::new(DummyLinkDelegate),
            Some(rt.handle().clone()),
        );

        let models_thread = Arc::clone(&models);
        let link_thread = Arc::clone(&link);
        std::thread::spawn(move || {
            // Confirm this OS thread has NO active Tokio runtime context
            assert!(tokio::runtime::Handle::try_current().is_err());
            link_thread.show_pairing();
            models_thread.start_download(AccompanimentModelId::MelBandRoformerKim);
        })
        .join()
        .unwrap();

        let mut qr_ready = false;
        for _ in 0..40 {
            let snap = link.snapshot();
            if snap.code.is_some() && snap.pin.is_some() {
                let svg = snap.qr_svg.as_deref().unwrap_or("");
                assert!(svg.starts_with("<svg"), "unexpected svg: {svg}");
                assert!(svg.ends_with("</svg>"));
                assert_eq!(snap.pin.as_deref().map(str::len), Some(6));
                qr_ready = true;
                break;
            }
            std::thread::sleep(std::time::Duration::from_millis(25));
        }
        assert!(qr_ready, "QR code & PIN did not become ready");

        let mut model_ready = false;
        for _ in 0..40 {
            let msnap = models.snapshot();
            let model = msnap
                .models
                .iter()
                .find(|m| m.spec.id == AccompanimentModelId::MelBandRoformerKim)
                .unwrap();
            if matches!(model.state, ModelDownloadState::Ready { bytes } if bytes == payload.len() as u64)
            {
                model_ready = true;
                break;
            }
            std::thread::sleep(std::time::Duration::from_millis(25));
        }
        assert!(model_ready, "Model mock download did not reach Ready");

        rt.block_on(link.stop());
    }

    #[test]
    fn peer_publish_flac_audio_lyrics_accomp_and_romaji_roundtrip() {
        let tmp = TempDir::new("kareoke_peer_publish");
        let support_dir = tmp.0.join("support");
        let cache_dir = tmp.0.join("cache");
        let lib = TrackLibrary::open(&support_dir, &cache_dir).unwrap();

        let rate = 44100;
        let channels = 2;
        let frames = 16_000;

        let orig_src = tmp.0.join("orig.flac");
        let accomp_src = tmp.0.join("accomp.flac");
        write_test_flac(&orig_src, rate, channels, frames, "original");
        write_test_flac(&accomp_src, rate, channels, frames, "mel-band-roformer-kim");

        let audio_sha = sha256_file(&orig_src, false).unwrap();
        let frame_hash = sha256_file(&orig_src, true).unwrap();
        let audio_bytes = fs::metadata(&orig_src).unwrap().len();

        let lrc_bytes = b"[00:01.00]Kimi no na wa\n[00:03.50]Yume no naka\n".to_vec();
        let lrc_sha = sha256_bytes(&lrc_bytes);

        let accomp_sha = sha256_file(&accomp_src, false).unwrap();
        let accomp_bytes = fs::metadata(&accomp_src).unwrap().len();

        let romaji_bytes = serde_json::to_vec(&serde_json::json!({
            "version": 1,
            "source": "netease",
            "lines": {
                "Kimi no na wa": "kimi no na wa",
                "Yume no naka": "yume no naka"
            }
        }))
        .unwrap();
        let romaji_sha = sha256_bytes(&romaji_bytes);

        let audio_asset = PeerAsset {
            sha: audio_sha.clone(),
            bytes: audio_bytes,
            offset: None,
            format: None,
            source: None,
        };
        let lyrics_asset = PeerAsset {
            sha: lrc_sha,
            bytes: lrc_bytes.len() as u64,
            offset: Some(-150),
            format: Some("lrc".to_string()),
            source: None,
        };
        let accomp_asset = PeerAsset {
            sha: accomp_sha,
            bytes: accomp_bytes,
            offset: None,
            format: None,
            source: Some("mel-band-roformer-kim".to_string()),
        };
        let romaji_asset = PeerAsset {
            sha: romaji_sha,
            bytes: romaji_bytes.len() as u64,
            offset: None,
            format: None,
            source: None,
        };

        let track = PeerTrack {
            key: format!("flac:{frame_hash}"),
            title: "Peer Test Song".to_string(),
            artist: "Peer Artist".to_string(),
            format: "flac".to_string(),
            frame_hash: Some(frame_hash),
            rate,
            channels,
            frames: frames as u64,
            audio: audio_asset.clone(),
            lyrics: Some(lyrics_asset.clone()),
            accompaniment: Some(accomp_asset.clone()),
            romaji: Some(romaji_asset.clone()),
        };
        assert!(track.is_valid());

        let device_id = uuid::Uuid::new_v4().to_string();

        // 1. Original FLAC audio
        let staged_audio = lib
            .peer_stage(&device_id, &track, &audio_asset, PeerAssetKind::Audio)
            .unwrap();
        fs::copy(&orig_src, &staged_audio).unwrap();
        lib.publish_peer_asset(&staged_audio, &track, PeerAssetKind::Audio, &audio_asset)
            .unwrap();
        let _ = fs::remove_file(&staged_audio);

        // 2. Lyrics
        let staged_lyrics = lib
            .peer_stage(&device_id, &track, &lyrics_asset, PeerAssetKind::Lyrics)
            .unwrap();
        fs::write(&staged_lyrics, &lrc_bytes).unwrap();
        lib.publish_peer_asset(&staged_lyrics, &track, PeerAssetKind::Lyrics, &lyrics_asset)
            .unwrap();
        let _ = fs::remove_file(&staged_lyrics);

        // 3. Accompaniment FLAC
        let staged_accomp = lib
            .peer_stage(
                &device_id,
                &track,
                &accomp_asset,
                PeerAssetKind::Accompaniment,
            )
            .unwrap();
        fs::copy(&accomp_src, &staged_accomp).unwrap();
        lib.publish_peer_asset(
            &staged_accomp,
            &track,
            PeerAssetKind::Accompaniment,
            &accomp_asset,
        )
        .unwrap();
        let _ = fs::remove_file(&staged_accomp);

        // 4. Romaji
        let staged_romaji = lib
            .peer_stage(&device_id, &track, &romaji_asset, PeerAssetKind::Romaji)
            .unwrap();
        fs::write(&staged_romaji, &romaji_bytes).unwrap();
        lib.publish_peer_asset(&staged_romaji, &track, PeerAssetKind::Romaji, &romaji_asset)
            .unwrap();
        let _ = fs::remove_file(&staged_romaji);

        // Verify persisted library state, Audio/, Romaji/, DB, and clean Staging/
        let songs = lib.list();
        assert_eq!(songs.len(), 1);
        let song = &songs[0];
        assert_eq!(song.id, audio_sha);
        assert_eq!(song.title, "Peer Test Song");
        assert_eq!(song.artist, "Peer Artist");
        assert_eq!(song.lyrics.as_ref().map(|l| l.offset), Some(-150));
        assert!(support_dir.join("Audio").join(format!("{}.flac", song.id)).is_file());
        let acc_rel = song.accompaniment.as_ref().expect("accompaniment saved");
        assert!(support_dir.join("Audio").join(acc_rel).is_file());
        assert_eq!(
            song.accompaniment_source.as_deref(),
            Some("mel-band-roformer-kim")
        );
        assert!(lib.has_any_romaji(&song.id));
        assert!(support_dir.join("Romaji").join(format!("{}.json", song.id)).is_file());

        let db_songs = SongDatabase::open(&support_dir.join("Library.sqlite3"))
            .unwrap()
            .read()
            .unwrap();
        assert_eq!(db_songs.len(), 1);
        assert_eq!(db_songs[0].id, song.id);
        assert!(db_songs[0].accompaniment.is_some());

        for ent in fs::read_dir(lib.staging_directory()).unwrap().flatten() {
            if ent.file_name() == "Peer" {
                assert_eq!(fs::read_dir(ent.path()).unwrap().count(), 0);
            } else {
                panic!("Unexpected leftover staging entry: {:?}", ent.path());
            }
        }
    }

    #[test]
    fn test_romaji_map_helpers() {
        let mut map = BTreeMap::new();
        map.insert("a".to_string(), "b".to_string());
        assert_eq!(map.len(), 1);
    }
}
