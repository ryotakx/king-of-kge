use crate::audio_ffi::{AudioEngineHandle, AudioRingHandle};
use crate::models::{PlayableSong, PlaybackEndMode, Practice};
use crate::preferences::PreferencesStore;
use parking_lot::Mutex;
use serde::Serialize;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;
use std::thread::{self, JoinHandle};
use std::time::Duration;

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct PlaybackSnapshot {
    pub song_id: Option<String>,
    pub practice: Practice,
    pub playing: bool,
    pub waiting: bool,
    pub completed: u32,
    pub end_mode: PlaybackEndMode,
    pub can_skip_tracks: bool,
    pub has_accompaniment: bool,
    pub failure: Option<String>,
}

pub trait AudioOutputSinkFactory: Send + Sync {
    fn start_stream(
        &self,
        sample_rate: u32,
        ring: Arc<AudioRingHandle>,
    ) -> Result<Box<dyn Send + Sync>, String>;
}

pub trait PlaybackCallbacks: Send + Sync {
    fn on_state(&self, snapshot: PlaybackSnapshot);
    fn on_skip_track(&self, delta: i32);
    fn on_track_completed(&self);
    fn on_keep_awake_changed(&self, active: bool);
}

struct ActiveSegment {
    end: u64,
    includes_a: bool,
    engine: Arc<Mutex<AudioEngineHandle>>,
    ring: Arc<AudioRingHandle>,
    _sink: Box<dyn Send + Sync>,
    stop_flag: Arc<AtomicBool>,
    worker: Option<JoinHandle<()>>,
    anchor_source: Mutex<(u64, u64, f64)>, // (source, consumed, speed)
}

impl ActiveSegment {
    fn position(&self) -> u64 {
        let guard = self.anchor_source.lock();
        let consumed = self.ring.consumed();
        let delta = consumed.saturating_sub(guard.1);
        let advanced = ((delta as f64) * guard.2).max(0.0) as u64;
        (guard.0 + advanced).min(self.end)
    }

    fn set_pitch_and_speed(&self, pitch: f64, speed: f64) -> bool {
        let ok = self.engine.lock().set_pitch_and_speed(pitch, speed);
        if ok {
            let mut guard = self.anchor_source.lock();
            let consumed = self.ring.consumed();
            let delta = consumed.saturating_sub(guard.1);
            let advanced = ((delta as f64) * guard.2).max(0.0) as u64;
            guard.0 = (guard.0 + advanced).min(self.end);
            guard.1 = consumed;
            guard.2 = speed;
        }
        ok
    }

    fn shutdown(mut self) {
        self.stop_flag.store(true, Ordering::Release);
        if let Some(handle) = self.worker.take() {
            let _ = handle.join();
        }
    }
}

struct InnerState {
    track: Option<PlayableSong>,
    practice: Practice,
    playing: bool,
    waiting: bool,
    completed: u32,
    end_mode: PlaybackEndMode,
    can_skip_tracks: bool,
    failure: Option<String>,
    generation: u64,
    segment: Option<ActiveSegment>,
}

pub struct PlaybackEngine {
    inner: Arc<Mutex<InnerState>>,
    prefs: Arc<PreferencesStore>,
    sink_factory: Arc<dyn AudioOutputSinkFactory>,
    callbacks: Arc<dyn PlaybackCallbacks>,
    keep_awake_last: Mutex<bool>,
}

impl PlaybackEngine {
    pub fn new(
        prefs: Arc<PreferencesStore>,
        sink_factory: Arc<dyn AudioOutputSinkFactory>,
        callbacks: Arc<dyn PlaybackCallbacks>,
    ) -> Arc<Self> {
        let initial_mode = prefs.snapshot().playback_end_mode;
        Arc::new(Self {
            inner: Arc::new(Mutex::new(InnerState {
                track: None,
                practice: Practice::default(),
                playing: false,
                waiting: false,
                completed: 0,
                end_mode: initial_mode,
                can_skip_tracks: false,
                failure: None,
                generation: 0,
                segment: None,
            })),
            prefs,
            sink_factory,
            callbacks,
            keep_awake_last: Mutex::new(false),
        })
    }

    pub fn snapshot(&self) -> PlaybackSnapshot {
        let st = self.inner.lock();
        Self::make_snapshot(&st)
    }

    pub fn current_track(&self) -> Option<PlayableSong> {
        self.inner.lock().track.clone()
    }

    pub fn is_active(&self) -> bool {
        let st = self.inner.lock();
        st.playing || st.waiting
    }

    fn make_snapshot(st: &InnerState) -> PlaybackSnapshot {
        PlaybackSnapshot {
            song_id: st.track.as_ref().map(|t| t.song.id.clone()),
            practice: st.practice.clone(),
            playing: st.playing,
            waiting: st.waiting,
            completed: st.completed,
            end_mode: st.end_mode,
            can_skip_tracks: st.can_skip_tracks,
            has_accompaniment: st
                .track
                .as_ref()
                .and_then(|t| t.accompaniment.as_ref())
                .map(|p| p.is_file())
                .unwrap_or(false),
            failure: st.failure.clone(),
        }
    }

    fn emit_state(&self) {
        let (snap, awake) = {
            let st = self.inner.lock();
            (Self::make_snapshot(&st), st.playing || st.waiting)
        };
        let mut last = self.keep_awake_last.lock();
        if *last != awake {
            *last = awake;
            drop(last);
            self.callbacks.on_keep_awake_changed(awake);
        }
        self.callbacks.on_state(snap);
    }

    fn stop_segment_locked(st: &mut InnerState) {
        st.generation = st.generation.wrapping_add(1);
        if let Some(seg) = st.segment.take() {
            // Drop sink/join thread outside any engine lock
            seg.shutdown();
        }
        st.playing = false;
        st.waiting = false;
    }

    pub fn load(self: &Arc<Self>, track: PlayableSong, autoplay: bool) {
        {
            let mut st = self.inner.lock();
            Self::stop_segment_locked(&mut st);
            let mut practice = track.song.practice.clone();
            if track.accompaniment.as_ref().map_or(true, |p| !p.is_file()) {
                practice.mix = 0.0;
                practice.vocal_solo = false;
            }
            st.track = Some(track);
            st.practice = practice;
            st.completed = 0;
            st.failure = None;
        }
        self.emit_state();
        if autoplay {
            self.replay();
        }
    }

    pub fn clear(self: &Arc<Self>) {
        {
            let mut st = self.inner.lock();
            Self::stop_segment_locked(&mut st);
            st.track = None;
            st.practice = Practice::default();
            st.completed = 0;
            st.failure = None;
        }
        self.emit_state();
    }

    pub fn refresh(self: &Arc<Self>, current: PlayableSong) {
        {
            let mut st = self.inner.lock();
            let same = st
                .track
                .as_ref()
                .map(|t| t.song.id == current.song.id)
                .unwrap_or(false);
            if !same {
                return;
            }
            let prev_acc = st.track.as_ref().and_then(|t| t.accompaniment.clone());
            if let Some(ref next_acc) = current.accompaniment {
                if prev_acc.as_ref() != Some(next_acc) {
                    if let Some(ref seg) = st.segment {
                        let _ = seg.engine.lock().attach(next_acc);
                        let eng = seg.engine.lock();
                        eng.set_mix(st.practice.mix as f32);
                        eng.set_vocal_solo(st.practice.vocal_solo);
                    }
                }
            }
            st.track = Some(current);
        }
        self.emit_state();
    }

    pub fn set_can_skip_tracks(&self, enabled: bool) {
        {
            let mut st = self.inner.lock();
            if st.can_skip_tracks == enabled {
                return;
            }
            st.can_skip_tracks = enabled;
        }
        self.emit_state();
    }

    pub fn set_end_mode(&self, mode: PlaybackEndMode) {
        {
            let mut st = self.inner.lock();
            st.end_mode = mode;
        }
        self.prefs.update(|p| {
            p.playback_end_mode = mode;
        });
        self.emit_state();
    }

    pub fn cycle_end_mode(&self) -> PlaybackEndMode {
        let next = {
            let mut st = self.inner.lock();
            st.end_mode = st.end_mode.next();
            st.end_mode
        };
        self.prefs.update(|p| {
            p.playback_end_mode = next;
        });
        self.emit_state();
        next
    }

    pub fn toggle(self: &Arc<Self>) {
        let action = {
            let mut st = self.inner.lock();
            if st.playing || st.waiting {
                if let Some(ref seg) = st.segment {
                    st.practice.position = seg.position();
                }
                Self::stop_segment_locked(&mut st);
                None
            } else if let Some((track_frames, track_rate)) =
                st.track.as_ref().map(|t| (t.song.frames, t.song.rate))
            {
                if (st.practice.enabled && st.practice.position >= st.practice.b)
                    || st.practice.position >= track_frames
                {
                    st.completed = 0;
                    Some(if st.practice.enabled {
                        st.practice.start_frame(track_rate)
                    } else {
                        0
                    })
                } else {
                    Some(st.practice.position)
                }
            } else {
                None
            }
        };
        if let Some(frame) = action {
            self.play_from(frame, None);
        } else {
            self.emit_state();
        }
    }

    pub fn pause(&self) {
        {
            let mut st = self.inner.lock();
            if let Some(ref seg) = st.segment {
                st.practice.position = seg.position();
            }
            Self::stop_segment_locked(&mut st);
        }
        self.emit_state();
    }

    pub fn replay(self: &Arc<Self>) {
        let target = {
            let mut st = self.inner.lock();
            let Some(track_rate) = st.track.as_ref().map(|t| t.song.rate) else {
                return;
            };
            st.completed = 0;
            if st.practice.enabled {
                st.practice.start_frame(track_rate)
            } else {
                0
            }
        };
        self.play_from(target, None);
    }

    pub fn seek(self: &Arc<Self>, frame: u64) {
        let (was_active, clamped, should_play) = {
            let mut st = self.inner.lock();
            let Some((track_frames, track_rate)) =
                st.track.as_ref().map(|t| (t.song.frames, t.song.rate))
            else {
                return;
            };
            let was_active = st.playing || st.waiting;
            Self::stop_segment_locked(&mut st);
            let clamped = frame.min(track_frames);
            st.practice.position = clamped;
            if st.practice.enabled
                && (clamped < st.practice.start_frame(track_rate) || clamped >= st.practice.b)
            {
                st.practice.enabled = false;
            }
            (was_active, clamped, clamped < track_frames)
        };
        if was_active && should_play {
            self.play_from(clamped, None);
        } else {
            self.emit_state();
        }
    }

    pub fn pitch(self: &Arc<Self>, semitones: f64) {
        let clamped = semitones.clamp(-6.0, 6.0);
        let restart = {
            let mut st = self.inner.lock();
            st.practice.pitch = clamped;
            let speed = st.practice.speed;
            if st.playing {
                if let Some(ref seg) = st.segment {
                    if !seg.set_pitch_and_speed(clamped, speed) {
                        Some((seg.position(), seg.includes_a))
                    } else {
                        None
                    }
                } else {
                    None
                }
            } else {
                None
            }
        };
        if let Some((pos, inc_a)) = restart {
            self.play_from(pos, Some(inc_a));
        } else {
            self.emit_state();
        }
    }

    pub fn speed(self: &Arc<Self>, speed: f64) {
        let clamped = speed.clamp(0.5, 1.25);
        let restart = {
            let mut st = self.inner.lock();
            st.practice.speed = clamped;
            let pitch = st.practice.pitch;
            if st.playing {
                if let Some(ref seg) = st.segment {
                    if !seg.set_pitch_and_speed(pitch, clamped) {
                        Some((seg.position(), seg.includes_a))
                    } else {
                        None
                    }
                } else {
                    None
                }
            } else {
                None
            }
        };
        if let Some((pos, inc_a)) = restart {
            self.play_from(pos, Some(inc_a));
        } else {
            self.emit_state();
        }
    }

    pub fn set_mix(&self, mix: f64) {
        {
            let mut st = self.inner.lock();
            let has_accomp = st
                .track
                .as_ref()
                .and_then(|t| t.accompaniment.as_ref())
                .map(|p| p.is_file())
                .unwrap_or(false);
            if !has_accomp {
                return;
            }
            let clamped = mix.clamp(0.0, 1.0);
            st.practice.mix = clamped;
            if let Some(ref seg) = st.segment {
                seg.engine.lock().set_mix(clamped as f32);
            }
        }
        self.emit_state();
    }

    pub fn set_vocal_solo(&self, enabled: bool) {
        {
            let mut st = self.inner.lock();
            let has_accomp = st
                .track
                .as_ref()
                .and_then(|t| t.accompaniment.as_ref())
                .map(|p| p.is_file())
                .unwrap_or(false);
            if !has_accomp {
                return;
            }
            st.practice.vocal_solo = enabled;
            if let Some(ref seg) = st.segment {
                seg.engine.lock().set_vocal_solo(enabled);
            }
        }
        self.emit_state();
    }

    pub fn set_range(self: &Arc<Self>, a: u64, b: u64) -> bool {
        let start_pos = {
            let mut st = self.inner.lock();
            let Some((track_frames, track_rate)) =
                st.track.as_ref().map(|t| (t.song.frames, t.song.rate))
            else {
                return false;
            };
            let min_span = (track_rate / 2).max(1) as u64;
            if b > track_frames || b <= a || (b - a) < min_span {
                return false;
            }
            let was_active = st.playing || st.waiting;
            Self::stop_segment_locked(&mut st);
            st.practice.a = a;
            st.practice.b = b;
            st.practice.enabled = true;
            let pos = st.practice.start_frame(track_rate);
            st.practice.position = pos;
            st.completed = 0;
            if was_active {
                Some(pos)
            } else {
                None
            }
        };
        if let Some(pos) = start_pos {
            self.play_from(pos, None);
        } else {
            self.emit_state();
        }
        true
    }

    pub fn update_markers(self: &Arc<Self>, a: u64, b: u64) {
        enum Action {
            Emit,
            SetRange(u64, u64),
            Resume(u64),
        }
        let action = {
            let mut st = self.inner.lock();
            let Some(ref track) = st.track else {
                return;
            };
            let clamped_a = a.min(track.song.frames);
            let clamped_b = b.min(track.song.frames);
            let min_span = (track.song.rate / 2).max(1) as u64;
            if st.practice.enabled && clamped_b > clamped_a && (clamped_b - clamped_a) >= min_span {
                Action::SetRange(clamped_a, clamped_b)
            } else {
                st.practice.a = clamped_a;
                st.practice.b = clamped_b;
                if st.practice.enabled {
                    let was_active = st.playing || st.waiting;
                    if let Some(ref seg) = st.segment {
                        st.practice.position = seg.position();
                    }
                    Self::stop_segment_locked(&mut st);
                    st.practice.enabled = false;
                    st.completed = 0;
                    if was_active {
                        Action::Resume(st.practice.position)
                    } else {
                        Action::Emit
                    }
                } else {
                    Action::Emit
                }
            }
        };
        match action {
            Action::Emit => self.emit_state(),
            Action::SetRange(ca, cb) => {
                let _ = self.set_range(ca, cb);
            }
            Action::Resume(pos) => self.play_from(pos, None),
        }
    }

    pub fn toggle_loop(self: &Arc<Self>) -> bool {
        let bounds = {
            let st = self.inner.lock();
            if st.practice.enabled {
                None
            } else if let Some(ref track) = st.track {
                let min_span = (track.song.rate / 2).max(1) as u64;
                if st.practice.b <= track.song.frames
                    && st.practice.b > st.practice.a
                    && (st.practice.b - st.practice.a) >= min_span
                {
                    Some((st.practice.a, st.practice.b))
                } else {
                    return false;
                }
            } else {
                return false;
            }
        };
        if let Some((a, b)) = bounds {
            self.set_range(a, b)
        } else {
            self.disable_loop();
            true
        }
    }

    pub fn configure_loop(&self, lead: f64, gap: f64, rounds: u32) {
        {
            let mut st = self.inner.lock();
            st.practice.lead = lead.clamp(0.0, 10.0);
            st.practice.gap = gap.clamp(0.0, 15.0);
            st.practice.rounds = rounds.min(99);
        }
        self.emit_state();
    }

    pub fn disable_loop(self: &Arc<Self>) {
        let resume = {
            let mut st = self.inner.lock();
            let was_active = st.playing || st.waiting;
            if let Some(ref seg) = st.segment {
                st.practice.position = seg.position();
            }
            Self::stop_segment_locked(&mut st);
            st.practice.enabled = false;
            st.completed = 0;
            was_active.then_some(st.practice.position)
        };
        if let Some(pos) = resume {
            self.play_from(pos, None);
        } else {
            self.emit_state();
        }
    }

    pub fn skip_delta(&self, delta: i32) {
        self.callbacks.on_skip_track(delta);
    }

    fn play_from(self: &Arc<Self>, frame: u64, includes_a_override: Option<bool>) {
        let setup_res = {
            let mut st = self.inner.lock();
            Self::stop_segment_locked(&mut st);
            let Some(track) = st.track.clone() else {
                return;
            };
            let end = if st.practice.enabled {
                st.practice.b
            } else {
                track.song.frames
            };
            if frame >= end {
                None
            } else {
                st.practice.position = frame;
                st.failure = None;
                let expected_gen = st.generation;
                let includes_a = includes_a_override
                    .unwrap_or(st.practice.enabled && frame <= st.practice.a);
                let practice_copy = st.practice.clone();
                Some((track, practice_copy, end, expected_gen, includes_a))
            }
        };

        let Some((track, practice, end, expected_gen, includes_a)) = setup_res else {
            self.emit_state();
            return;
        };

        let start_res = (|| -> Result<ActiveSegment, String> {
            let mut engine = AudioEngineHandle::open(&track.audio)?;
            if let Some(ref acc) = track.accompaniment {
                if acc.is_file() {
                    engine.attach(acc)?;
                }
            }
            engine.set_mix(practice.mix as f32);
            engine.set_vocal_solo(practice.vocal_solo);
            if !engine.configure(frame, end, practice.pitch, practice.speed) {
                return Err("Cannot configure playback range".to_string());
            }
            let ring = AudioRingHandle::open()?;
            let fill_rc = engine.fill_ring(&ring);
            if fill_rc == -2 {
                return Err("Failed reading audio data".to_string());
            }
            let sink = self.sink_factory.start_stream(engine.info.sample_rate, Arc::clone(&ring))?;
            let engine_arc = Arc::new(Mutex::new(engine));
            let stop_flag = Arc::new(AtomicBool::new(false));
            let seg_engine = Arc::clone(&engine_arc);
            let seg_ring = Arc::clone(&ring);
            let seg_stop = Arc::clone(&stop_flag);
            let engine_self = Arc::clone(self);

            let worker = thread::Builder::new()
                .name("kareoke-audio-feeder".to_string())
                .spawn(move || {
                    let mut render_rc = fill_rc;
                    let mut tick = 0u32;
                    while !seg_stop.load(Ordering::Acquire) {
                        if render_rc == 0 {
                            render_rc = seg_engine.lock().fill_ring(&seg_ring);
                        }
                        if render_rc < 0 && seg_ring.is_empty() {
                            let succeeded = render_rc == -1;
                            engine_self.on_segment_complete(expected_gen, succeeded, includes_a, end);
                            break;
                        }
                        tick = tick.wrapping_add(1);
                        if tick % 7 == 0 {
                            // Update elapsed position ~every 42ms
                            engine_self.tick_position(expected_gen);
                        }
                        thread::sleep(Duration::from_millis(6));
                    }
                })
                .map_err(|e| format!("Failed spawning audio feeder thread: {e}"))?;

            Ok(ActiveSegment {
                end,
                includes_a,
                engine: engine_arc,
                ring,
                _sink: sink,
                stop_flag,
                worker: Some(worker),
                anchor_source: Mutex::new((frame, 0, practice.speed)),
            })
        })();

        match start_res {
            Ok(seg) => {
                let mut st = self.inner.lock();
                if st.generation != expected_gen {
                    drop(st);
                    seg.shutdown();
                    return;
                }
                st.segment = Some(seg);
                st.playing = true;
                st.waiting = false;
            }
            Err(msg) => {
                let mut st = self.inner.lock();
                Self::stop_segment_locked(&mut st);
                st.failure = Some(msg);
            }
        }
        self.emit_state();
    }

    fn tick_position(&self, expected_gen: u64) {
        let updated = {
            let mut st = self.inner.lock();
            if st.generation != expected_gen || !st.playing {
                return;
            }
            let Some(pos) = st.segment.as_ref().map(ActiveSegment::position) else {
                return;
            };
            if pos == st.practice.position {
                return;
            }
            st.practice.position = pos;
            true
        };
        if updated {
            self.emit_state();
        }
    }

    fn on_segment_complete(self: &Arc<Self>, expected_gen: u64, succeeded: bool, includes_a: bool, end: u64) {
        enum NextAction {
            Done,
            PlayFrom(u64),
            TrackCompletedCallback,
            WaitGap { gen_id: u64, gap_secs: f64, resume_frame: u64 },
        }

        let action = {
            let mut st = self.inner.lock();
            if st.generation != expected_gen {
                return;
            }
            let pos = if succeeded {
                end
            } else {
                st.segment.as_ref().map(ActiveSegment::position).unwrap_or(st.practice.position)
            };
            st.practice.position = pos;
            // Clear segment without joining ourselves (we are inside segment worker thread!)
            st.generation = st.generation.wrapping_add(1);
            if let Some(mut seg) = st.segment.take() {
                seg.stop_flag.store(true, Ordering::Release);
                // Detach handle so Drop does not hang joining current thread
                let _ = seg.worker.take();
            }
            st.playing = false;
            st.waiting = false;

            if !succeeded {
                st.failure = Some("Audio playback interrupted".to_string());
                NextAction::Done
            } else if !st.practice.enabled {
                match st.end_mode {
                    PlaybackEndMode::Stop => NextAction::Done,
                    PlaybackEndMode::RepeatOne => NextAction::PlayFrom(0),
                    PlaybackEndMode::Sequence => NextAction::TrackCompletedCallback,
                }
            } else {
                if includes_a {
                    st.completed = st.completed.saturating_add(1);
                }
                if st.practice.rounds > 0 && st.completed >= st.practice.rounds {
                    NextAction::Done
                } else if let Some(ref track) = st.track {
                    let start = st.practice.start_frame(track.song.rate);
                    if st.practice.gap <= 0.0 {
                        NextAction::PlayFrom(start)
                    } else {
                        st.waiting = true;
                        NextAction::WaitGap {
                            gen_id: st.generation,
                            gap_secs: st.practice.gap,
                            resume_frame: start,
                        }
                    }
                } else {
                    NextAction::Done
                }
            }
        };

        self.emit_state();
        match action {
            NextAction::Done => {}
            NextAction::PlayFrom(frame) => self.play_from(frame, None),
            NextAction::TrackCompletedCallback => self.callbacks.on_track_completed(),
            NextAction::WaitGap {
                gen_id,
                gap_secs,
                resume_frame,
            } => {
                let engine_self = Arc::clone(self);
                thread::Builder::new()
                    .name("kareoke-loop-gap".to_string())
                    .spawn(move || {
                        thread::sleep(Duration::from_secs_f64(gap_secs));
                        let still_valid = {
                            let st = engine_self.inner.lock();
                            st.generation == gen_id && st.waiting
                        };
                        if still_valid {
                            engine_self.play_from(resume_frame, None);
                        }
                    })
                    .ok();
            }
        }
    }
}
