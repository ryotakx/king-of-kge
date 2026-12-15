use std::ffi::{CStr, CString};
use std::os::raw::{c_char, c_int, c_void};
use std::path::Path;
use std::sync::Arc;

#[repr(C)]
#[derive(Debug, Clone, Copy, Default)]
pub struct KWinAudioInfo {
    pub sample_rate: u32,
    pub channels: u32,
    pub frames: u64,
}

#[repr(C)]
pub struct KWinAudioEngine {
    _private: [u8; 0],
}

#[repr(C)]
pub struct KWinAudioRing {
    _private: [u8; 0],
}

pub type KWinDemucsProgress =
    Option<unsafe extern "C" fn(completed: u64, total: u64, context: *mut c_void) -> bool>;

pub type KWinSeparationWritePcm = Option<
    unsafe extern "C" fn(
        samples: *const i16,
        frames: u32,
        channels: u32,
        sample_rate: u32,
        total_frames: u64,
        context: *mut c_void,
    ) -> bool,
>;

extern "C" {
    pub fn kWinAudioOpen(path: *const c_char, info: *mut KWinAudioInfo) -> *mut KWinAudioEngine;
    pub fn kWinAudioClose(audio: *mut KWinAudioEngine);
    pub fn kWinAudioValidate(audio: *mut KWinAudioEngine) -> bool;
    pub fn kWinAudioValidateCompanion(path: *const c_char, info: KWinAudioInfo) -> bool;
    pub fn kWinAudioAttach(audio: *mut KWinAudioEngine, path: *const c_char) -> bool;
    pub fn kWinAudioSetMix(audio: *mut KWinAudioEngine, mix: f32);
    pub fn kWinAudioSetVocalSolo(audio: *mut KWinAudioEngine, enabled: bool);
    pub fn kWinAudioSetPitchAndSpeed(
        audio: *mut KWinAudioEngine,
        pitch: f64,
        speed: f64,
    ) -> bool;
    pub fn kWinAudioConfigure(
        audio: *mut KWinAudioEngine,
        start: u64,
        end: u64,
        pitch: f64,
        speed: f64,
    ) -> bool;
    pub fn kWinAudioRender(audio: *mut KWinAudioEngine, stereo1024: *mut f32) -> c_int;

    pub fn kWinAudioRingOpen() -> *mut KWinAudioRing;
    pub fn kWinAudioRingClose(ring: *mut KWinAudioRing);
    pub fn kWinAudioRingReset(ring: *mut KWinAudioRing);
    pub fn kWinAudioRingFill(ring: *mut KWinAudioRing, audio: *mut KWinAudioEngine) -> c_int;
    pub fn kWinAudioRingConsumed(ring: *const KWinAudioRing) -> u64;
    pub fn kWinAudioRingIsEmpty(ring: *const KWinAudioRing) -> bool;
    pub fn kWinAudioRingConsumeInterleaved(
        ring: *mut KWinAudioRing,
        output: *mut f32,
        frames: u32,
    );

    pub fn kWinAudioGenerateAccompanimentForModel(
        runtime: *const c_char,
        model: *const c_char,
        model_id: *const c_char,
        original: *const c_char,
        progress: KWinDemucsProgress,
        write_pcm: KWinSeparationWritePcm,
        context: *mut c_void,
        error: *mut c_char,
        error_capacity: u32,
    ) -> bool;
}

fn path_to_cstr(path: &Path) -> Result<CString, String> {
    let s = path
        .to_str()
        .ok_or_else(|| "Path contains invalid UTF-8".to_string())?;
    CString::new(s).map_err(|_| "Path contains interior NUL byte".to_string())
}

pub struct AudioEngineHandle {
    ptr: *mut KWinAudioEngine,
    pub info: KWinAudioInfo,
}

unsafe impl Send for AudioEngineHandle {}

impl AudioEngineHandle {
    pub fn open(path: &Path) -> Result<Self, String> {
        let c_path = path_to_cstr(path)?;
        let mut info = KWinAudioInfo::default();
        let ptr = unsafe { kWinAudioOpen(c_path.as_ptr(), &mut info) };
        if ptr.is_null() {
            return Err("Cannot open audio file".to_string());
        }
        Ok(Self { ptr, info })
    }

    pub fn validate(&mut self) -> bool {
        unsafe { kWinAudioValidate(self.ptr) }
    }

    pub fn attach(&mut self, companion: &Path) -> Result<(), String> {
        let c_path = path_to_cstr(companion)?;
        let ok = unsafe { kWinAudioAttach(self.ptr, c_path.as_ptr()) };
        if ok {
            Ok(())
        } else {
            Err("Cannot open accompaniment FLAC".to_string())
        }
    }

    pub fn set_mix(&self, mix: f32) {
        unsafe { kWinAudioSetMix(self.ptr, mix) };
    }

    pub fn set_vocal_solo(&self, enabled: bool) {
        unsafe { kWinAudioSetVocalSolo(self.ptr, enabled) };
    }

    pub fn set_pitch_and_speed(&mut self, pitch: f64, speed: f64) -> bool {
        unsafe { kWinAudioSetPitchAndSpeed(self.ptr, pitch, speed) }
    }

    pub fn configure(&mut self, start: u64, end: u64, pitch: f64, speed: f64) -> bool {
        unsafe { kWinAudioConfigure(self.ptr, start, end, pitch, speed) }
    }

    pub fn fill_ring(&mut self, ring: &AudioRingHandle) -> i32 {
        unsafe { kWinAudioRingFill(ring.ptr, self.ptr) }
    }
}

impl Drop for AudioEngineHandle {
    fn drop(&mut self) {
        if !self.ptr.is_null() {
            unsafe { kWinAudioClose(self.ptr) };
            self.ptr = std::ptr::null_mut();
        }
    }
}

pub struct AudioRingHandle {
    ptr: *mut KWinAudioRing,
}

unsafe impl Send for AudioRingHandle {}
unsafe impl Sync for AudioRingHandle {}

impl AudioRingHandle {
    pub fn open() -> Result<Arc<Self>, String> {
        let ptr = unsafe { kWinAudioRingOpen() };
        if ptr.is_null() {
            return Err("Cannot allocate audio ring buffer".to_string());
        }
        Ok(Arc::new(Self { ptr }))
    }

    pub fn reset(&self) {
        unsafe { kWinAudioRingReset(self.ptr) };
    }

    pub fn consumed(&self) -> u64 {
        unsafe { kWinAudioRingConsumed(self.ptr) }
    }

    pub fn is_empty(&self) -> bool {
        unsafe { kWinAudioRingIsEmpty(self.ptr) }
    }

    pub fn consume_interleaved(&self, output: &mut [f32]) {
        let frames = (output.len() / 2) as u32;
        unsafe { kWinAudioRingConsumeInterleaved(self.ptr, output.as_mut_ptr(), frames) };
    }
}

impl Drop for AudioRingHandle {
    fn drop(&mut self) {
        if !self.ptr.is_null() {
            unsafe { kWinAudioRingClose(self.ptr) };
            self.ptr = std::ptr::null_mut();
        }
    }
}

pub fn validate_companion(path: &Path, info: KWinAudioInfo) -> bool {
    let Ok(c_path) = path_to_cstr(path) else {
        return false;
    };
    unsafe { kWinAudioValidateCompanion(c_path.as_ptr(), info) }
}

pub struct SeparationCallbacks<'a> {
    pub on_progress: &'a mut dyn FnMut(u64, u64) -> bool,
    pub on_write_pcm: &'a mut dyn FnMut(&[i16], u32, u32, u32, u64) -> bool,
}

unsafe extern "C" fn progress_trampoline(
    completed: u64,
    total: u64,
    context: *mut c_void,
) -> bool {
    let cb = &mut *(context as *mut SeparationCallbacks<'_>);
    (cb.on_progress)(completed, total)
}

unsafe extern "C" fn write_pcm_trampoline(
    samples: *const i16,
    frames: u32,
    channels: u32,
    sample_rate: u32,
    total_frames: u64,
    context: *mut c_void,
) -> bool {
    let cb = &mut *(context as *mut SeparationCallbacks<'_>);
    let count = (frames as usize) * (channels as usize);
    let slice = std::slice::from_raw_parts(samples, count);
    (cb.on_write_pcm)(slice, frames, channels, sample_rate, total_frames)
}

pub fn run_onnx_separation(
    runtime_path: &Path,
    model_path: &Path,
    model_id: &str,
    original_path: &Path,
    on_progress: &mut dyn FnMut(u64, u64) -> bool,
    on_write_pcm: &mut dyn FnMut(&[i16], u32, u32, u32, u64) -> bool,
) -> Result<(), String> {
    let c_runtime = path_to_cstr(runtime_path)?;
    let c_model = path_to_cstr(model_path)?;
    let c_model_id =
        CString::new(model_id).map_err(|_| "Invalid model ID string".to_string())?;
    let c_original = path_to_cstr(original_path)?;
    let mut err_buf = vec![0u8; 512];
    let mut callbacks = SeparationCallbacks {
        on_progress,
        on_write_pcm,
    };
    let ok = unsafe {
        kWinAudioGenerateAccompanimentForModel(
            c_runtime.as_ptr(),
            c_model.as_ptr(),
            c_model_id.as_ptr(),
            c_original.as_ptr(),
            Some(progress_trampoline),
            Some(write_pcm_trampoline),
            (&mut callbacks as *mut SeparationCallbacks<'_>).cast::<c_void>(),
            err_buf.as_mut_ptr().cast::<c_char>(),
            err_buf.len() as u32,
        )
    };
    if ok {
        Ok(())
    } else {
        let msg = unsafe { CStr::from_ptr(err_buf.as_ptr().cast::<c_char>()) }
            .to_string_lossy()
            .trim()
            .to_string();
        Err(if msg.is_empty() {
            "Accompaniment separation failed".to_string()
        } else {
            msg
        })
    }
}
