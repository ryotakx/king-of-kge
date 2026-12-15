use cpal::traits::{DeviceTrait, HostTrait, StreamTrait};
use cpal::{SampleFormat, StreamConfig, SupportedStreamConfig};
use kareoke_core::audio_ffi::AudioRingHandle;
use kareoke_core::playback::AudioOutputSinkFactory;
use std::sync::{mpsc, Arc};
use std::thread::{self, JoinHandle};

pub struct WasapiSinkFactory;

struct WasapiStreamHandle {
    stop_tx: Option<mpsc::SyncSender<()>>,
    worker: Option<JoinHandle<()>>,
}

impl Drop for WasapiStreamHandle {
    fn drop(&mut self) {
        if let Some(tx) = self.stop_tx.take() {
            let _ = tx.send(());
        }
        if let Some(worker) = self.worker.take() {
            let _ = worker.join();
        }
    }
}

struct StereoResampler {
    ring: Arc<AudioRingHandle>,
    source_rate: u32,
    output_rate: u32,
    phase: f64,
    prev: [f32; 2],
    curr: [f32; 2],
}

impl StereoResampler {
    fn pull_next_source_frame(&mut self) -> [f32; 2] {
        let mut frame = [0.0f32; 2];
        self.ring.consume_interleaved(&mut frame);
        frame
    }

    fn fill_stereo_f32(&mut self, stereo_out: &mut [f32]) {
        if self.source_rate == self.output_rate {
            self.ring.consume_interleaved(stereo_out);
            return;
        }
        let step = (self.source_rate as f64) / (self.output_rate as f64);
        for chunk in stereo_out.chunks_exact_mut(2) {
            while self.phase >= 1.0 {
                self.prev = self.curr;
                self.curr = self.pull_next_source_frame();
                self.phase -= 1.0;
            }
            let frac = self.phase as f32;
            chunk[0] = self.prev[0] + (self.curr[0] - self.prev[0]) * frac;
            chunk[1] = self.prev[1] + (self.curr[1] - self.prev[1]) * frac;
            self.phase += step;
        }
    }
}

struct StereoPullAdapter {
    resampler: StereoResampler,
    scratch: Vec<f32>,
}

impl StereoPullAdapter {
    fn new(ring: Arc<AudioRingHandle>, source_rate: u32, output_rate: u32) -> Self {
        Self {
            resampler: StereoResampler {
                ring,
                source_rate: source_rate.max(1),
                output_rate: output_rate.max(1),
                phase: 1.0,
                prev: [0.0, 0.0],
                curr: [0.0, 0.0],
            },
            scratch: vec![0.0; 2048 * 2],
        }
    }

    fn fill_channels_f32(&mut self, output: &mut [f32], channels: usize) {
        if channels == 2 && self.resampler.source_rate == self.resampler.output_rate {
            self.resampler.ring.consume_interleaved(output);
            return;
        }
        let frames = output.len() / channels.max(1);
        let needed = frames * 2;
        if self.scratch.len() < needed {
            self.scratch.resize(needed, 0.0);
        }
        self.resampler.fill_stereo_f32(&mut self.scratch[..needed]);
        if channels == 2 {
            output.copy_from_slice(&self.scratch[..needed]);
        } else if channels == 1 {
            for (i, sample) in output.iter_mut().enumerate() {
                *sample = 0.5 * (self.scratch[i * 2] + self.scratch[i * 2 + 1]);
            }
        } else {
            for (i, frame) in output.chunks_exact_mut(channels).enumerate() {
                frame.fill(0.0);
                frame[0] = self.scratch[i * 2];
                frame[1] = self.scratch[i * 2 + 1];
            }
        }
    }
}

fn select_output_config(device: &cpal::Device, target_rate: u32) -> Result<SupportedStreamConfig, String> {
    if let Ok(ranges) = device.supported_output_configs() {
        let mut best: Option<SupportedStreamConfig> = None;
        for range in ranges {
            if range.channels() == 2
                && range.sample_format() == SampleFormat::F32
                && range.min_sample_rate().0 <= target_rate
                && range.max_sample_rate().0 >= target_rate
            {
                best = Some(range.with_sample_rate(cpal::SampleRate(target_rate)));
                break;
            }
        }
        if let Some(cfg) = best {
            return Ok(cfg);
        }
    }
    device
        .default_output_config()
        .map_err(|e| format!("Cannot obtain Windows audio output config: {e}"))
}

impl AudioOutputSinkFactory for WasapiSinkFactory {
    fn start_stream(
        &self,
        sample_rate: u32,
        ring: Arc<AudioRingHandle>,
    ) -> Result<Box<dyn Send + Sync>, String> {
        let (ready_tx, ready_rx) = mpsc::sync_channel::<Result<(), String>>(1);
        let (stop_tx, stop_rx) = mpsc::sync_channel::<()>(1);

        let worker = thread::Builder::new()
            .name("kareoke-wasapi-owner".to_string())
            .spawn(move || {
                let host = cpal::default_host();
                let Some(device) = host.default_output_device() else {
                    let _ = ready_tx.send(Err("No audio output device available".to_string()));
                    return;
                };
                let supported = match select_output_config(&device, sample_rate) {
                    Ok(c) => c,
                    Err(e) => {
                        let _ = ready_tx.send(Err(e));
                        return;
                    }
                };

                let format = supported.sample_format();
                let out_channels = supported.channels() as usize;
                let out_rate = supported.sample_rate().0;
                let config: StreamConfig = supported.into();
                let mut adapter = StereoPullAdapter::new(ring, sample_rate, out_rate);

                let stream_res = match format {
                    SampleFormat::F32 => device.build_output_stream(
                        &config,
                        move |data: &mut [f32], _| {
                            adapter.fill_channels_f32(data, out_channels);
                        },
                        |err| eprintln!("WASAPI stream error: {err}"),
                        None,
                    ),
                    SampleFormat::I16 => {
                        let mut f32_buf = vec![0.0f32; 4096];
                        device.build_output_stream(
                            &config,
                            move |data: &mut [i16], _| {
                                if f32_buf.len() < data.len() {
                                    f32_buf.resize(data.len(), 0.0);
                                }
                                adapter.fill_channels_f32(&mut f32_buf[..data.len()], out_channels);
                                for (dst, &src) in data.iter_mut().zip(f32_buf.iter()) {
                                    let clamped = src.clamp(-1.0, 1.0);
                                    *dst = (clamped * i16::MAX as f32) as i16;
                                }
                            },
                            |err| eprintln!("WASAPI stream error: {err}"),
                            None,
                        )
                    }
                    SampleFormat::U16 => {
                        let mut f32_buf = vec![0.0f32; 4096];
                        device.build_output_stream(
                            &config,
                            move |data: &mut [u16], _| {
                                if f32_buf.len() < data.len() {
                                    f32_buf.resize(data.len(), 0.0);
                                }
                                adapter.fill_channels_f32(&mut f32_buf[..data.len()], out_channels);
                                for (dst, &src) in data.iter_mut().zip(f32_buf.iter()) {
                                    let clamped = (src.clamp(-1.0, 1.0) * 0.5) + 0.5;
                                    *dst = (clamped * u16::MAX as f32) as u16;
                                }
                            },
                            |err| eprintln!("WASAPI stream error: {err}"),
                            None,
                        )
                    }
                    other => {
                        let _ = ready_tx.send(Err(format!("Unsupported output sample format: {other:?}")));
                        return;
                    }
                };

                let stream = match stream_res {
                    Ok(s) => s,
                    Err(e) => {
                        let _ = ready_tx.send(Err(format!("Failed opening WASAPI stream: {e}")));
                        return;
                    }
                };

                if let Err(e) = stream.play() {
                    let _ = ready_tx.send(Err(format!("Failed starting WASAPI playback: {e}")));
                    return;
                }

                let _ = ready_tx.send(Ok(()));
                let _ = stop_rx.recv();
                drop(stream);
            })
            .map_err(|e| format!("Failed spawning WASAPI audio thread: {e}"))?;

        match ready_rx.recv() {
            Ok(Ok(())) => Ok(Box::new(WasapiStreamHandle {
                stop_tx: Some(stop_tx),
                worker: Some(worker),
            })),
            Ok(Err(err)) => {
                let _ = worker.join();
                Err(err)
            }
            Err(_) => {
                let _ = worker.join();
                Err("WASAPI audio thread terminated unexpectedly".to_string())
            }
        }
    }
}
