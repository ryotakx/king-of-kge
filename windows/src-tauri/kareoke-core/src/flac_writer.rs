use std::fs::{File, OpenOptions};
use std::io::{self, Seek, SeekFrom, Write};
use std::path::Path;

const BLOCK_FRAMES: usize = 4096;

/// Streaming 16-bit lossless FLAC writer with embedded `KAREOKE_MODEL` Vorbis Comment.
pub struct StreamingFlacWriter {
    file: File,
    sample_rate: u32,
    channels: u32,
    model_id: String,
    frame_index: u64,
    total_frames: u64,
    pending: Vec<i16>,
    header_written: bool,
}

impl StreamingFlacWriter {
    pub fn create(path: &Path, sample_rate: u32, channels: u32, model_id: &str) -> io::Result<Self> {
        if !(1..=2).contains(&channels) || !(22050..=192000).contains(&sample_rate) {
            return Err(io::Error::new(
                io::ErrorKind::InvalidInput,
                "Unsupported FLAC format",
            ));
        }
        let file = OpenOptions::new()
            .create(true)
            .write(true)
            .read(true)
            .truncate(true)
            .open(path)?;
        let mut writer = Self {
            file,
            sample_rate,
            channels,
            model_id: model_id.to_string(),
            frame_index: 0,
            total_frames: 0,
            pending: Vec::with_capacity(BLOCK_FRAMES * channels as usize * 2),
            header_written: false,
        };
        writer.write_headers()?;
        Ok(writer)
    }

    fn write_headers(&mut self) -> io::Result<()> {
        self.file.write_all(b"fLaC")?;

        // Block 0: STREAMINFO (not last -> 0x00, size = 34)
        self.file.write_all(&[0x00, 0x00, 0x00, 34])?;
        let mut info = [0u8; 34];
        info[0..2].copy_from_slice(&16u16.to_be_bytes()); // min_blocksize
        info[2..4].copy_from_slice(&(BLOCK_FRAMES as u16).to_be_bytes()); // max_blocksize
        // min_framesize / max_framesize = 0 (bytes 4..10)
        let packed = ((self.sample_rate as u64 & 0xFFFFF) << 44)
            | ((((self.channels - 1) as u64) & 0x7) << 41)
            | ((15u64 & 0x1F) << 36);
        info[10..18].copy_from_slice(&packed.to_be_bytes());
        // MD5 unset (bytes 18..34 = 0)
        self.file.write_all(&info)?;

        // Block 1: VORBIS_COMMENT (last -> 0x84)
        let vendor = b"KingOfKge FLAC";
        let comment = format!("KAREOKE_MODEL={}", self.model_id);
        let comment_bytes = comment.as_bytes();
        let mut vc = Vec::with_capacity(4 + vendor.len() + 4 + 4 + comment_bytes.len());
        vc.extend_from_slice(&(vendor.len() as u32).to_le_bytes());
        vc.extend_from_slice(vendor);
        vc.extend_from_slice(&1u32.to_le_bytes());
        vc.extend_from_slice(&(comment_bytes.len() as u32).to_le_bytes());
        vc.extend_from_slice(comment_bytes);

        let len = vc.len() as u32;
        self.file.write_all(&[
            0x84,
            ((len >> 16) & 0xFF) as u8,
            ((len >> 8) & 0xFF) as u8,
            (len & 0xFF) as u8,
        ])?;
        self.file.write_all(&vc)?;
        self.header_written = true;
        Ok(())
    }

    pub fn write_interleaved(&mut self, samples: &[i16]) -> io::Result<()> {
        let ch = self.channels as usize;
        if samples.len() % ch != 0 {
            return Err(io::Error::new(
                io::ErrorKind::InvalidInput,
                "Misaligned PCM channel count",
            ));
        }
        self.pending.extend_from_slice(samples);
        let full_chunk = BLOCK_FRAMES * ch;
        let mut offset = 0usize;
        while self.pending.len() - offset >= full_chunk {
            let block = &self.pending[offset..offset + full_chunk];
            encode_flac_frame(
                &mut self.file,
                block,
                BLOCK_FRAMES,
                self.sample_rate,
                self.channels,
                self.frame_index,
            )?;
            self.frame_index += 1;
            self.total_frames += BLOCK_FRAMES as u64;
            offset += full_chunk;
        }
        if offset > 0 {
            self.pending.drain(..offset);
        }
        Ok(())
    }

    pub fn finish(mut self, expected_frames: Option<u64>) -> io::Result<()> {
        if !self.pending.is_empty() {
            let rem_frames = self.pending.len() / self.channels as usize;
            let block = std::mem::take(&mut self.pending);
            encode_flac_frame(
                &mut self.file,
                &block,
                rem_frames,
                self.sample_rate,
                self.channels,
                self.frame_index,
            )?;
            self.frame_index += 1;
            self.total_frames += rem_frames as u64;
        }
        if let Some(expected) = expected_frames {
            if self.total_frames != expected {
                return Err(io::Error::new(
                    io::ErrorKind::InvalidData,
                    "FLAC written frame count mismatch",
                ));
            }
        }
        if !self.header_written || self.total_frames >= (1u64 << 36) {
            return Err(io::Error::new(
                io::ErrorKind::InvalidData,
                "Invalid FLAC stream state",
            ));
        }

        // Update STREAMINFO total_samples at file offset 18 (fLaC=4 + blockhdr=4 + bytes[0..10])
        self.file.seek(SeekFrom::Start(18))?;
        let packed = ((self.sample_rate as u64 & 0xFFFFF) << 44)
            | ((((self.channels - 1) as u64) & 0x7) << 41)
            | ((15u64 & 0x1F) << 36)
            | (self.total_frames & ((1u64 << 36) - 1));
        self.file.write_all(&packed.to_be_bytes())?;
        self.file.flush()?;
        self.file.sync_all()?;
        Ok(())
    }
}

struct BitWriter {
    bytes: Vec<u8>,
    acc: u64,
    bits: u8,
}

impl BitWriter {
    fn new(cap: usize) -> Self {
        Self {
            bytes: Vec::with_capacity(cap),
            acc: 0,
            bits: 0,
        }
    }

    fn write_bits(&mut self, value: u64, count: u8) {
        if count == 0 {
            return;
        }
        let mask = if count == 64 { u64::MAX } else { (1u64 << count) - 1 };
        let v = value & mask;
        self.acc = (self.acc << count) | v;
        self.bits += count;
        while self.bits >= 8 {
            self.bits -= 8;
            let byte = ((self.acc >> self.bits) & 0xFF) as u8;
            self.bytes.push(byte);
        }
        if self.bits == 0 {
            self.acc = 0;
        } else {
            self.acc &= (1u64 << self.bits) - 1;
        }
    }

    fn write_signed(&mut self, value: i32, width: u8) {
        self.write_bits(value as i64 as u64, width);
    }

    fn write_rice_signed(&mut self, value: i32, param: u8) {
        let folded: u32 = if value >= 0 {
            (value as u32) << 1
        } else {
            ((-value) as u32) * 2 - 1
        };
        let quotient = folded >> param;
        let remainder = folded & ((1u32 << param) - 1);
        for _ in 0..quotient {
            self.write_bits(0, 1);
        }
        self.write_bits(1, 1);
        self.write_bits(remainder as u64, param);
    }

    fn pad_to_byte(&mut self) {
        if self.bits > 0 {
            let pad = 8 - self.bits;
            self.write_bits(0, pad);
        }
    }

    fn finish(mut self) -> Vec<u8> {
        self.pad_to_byte();
        self.bytes
    }
}

fn encode_utf8_number(val: u64) -> Vec<u8> {
    if val < 0x80 {
        return vec![val as u8];
    }
    let extra_bytes = if val < (1u64 << 11) {
        1
    } else if val < (1u64 << 16) {
        2
    } else if val < (1u64 << 21) {
        3
    } else if val < (1u64 << 26) {
        4
    } else if val < (1u64 << 31) {
        5
    } else {
        6
    };
    let mut out = vec![0u8; extra_bytes + 1];
    let mut v = val;
    for i in (1..=extra_bytes).rev() {
        out[i] = 0x80 | ((v & 0x3F) as u8);
        v >>= 6;
    }
    let prefix = 0xFFu8 << (7 - extra_bytes);
    out[0] = prefix | (v as u8);
    out
}

fn crc8_flac(data: &[u8]) -> u8 {
    let mut crc = 0u8;
    for &b in data {
        crc ^= b;
        for _ in 0..8 {
            if (crc & 0x80) != 0 {
                crc = (crc << 1) ^ 0x07;
            } else {
                crc <<= 1;
            }
        }
    }
    crc
}

fn crc16_flac(data: &[u8]) -> u16 {
    let mut crc = 0u16;
    for &b in data {
        crc ^= (b as u16) << 8;
        for _ in 0..8 {
            if (crc & 0x8000) != 0 {
                crc = (crc << 1) ^ 0x8005;
            } else {
                crc <<= 1;
            }
        }
    }
    crc
}

fn encode_flac_frame(
    out: &mut File,
    interleaved: &[i16],
    frames: usize,
    _sample_rate: u32,
    channels: u32,
    frame_index: u64,
) -> io::Result<()> {
    let mut bw = BitWriter::new(frames * channels as usize * 2 + 32);

    // Frame header:
    // Sync code 0x3FFE (14 bits) + reserved 0 (1 bit) + blocking strategy 0 fixed (1 bit)
    bw.write_bits(0xFFF8, 16);
    // Block size bits = 0111 (16-bit (blocksize - 1) follows), sample rate = 0000 (from STREAMINFO)
    bw.write_bits(0b0111_0000, 8);
    let ch_assign = if channels == 1 { 0 } else { 1 };
    // Channel assignment (4 bits), sample size = 100 (16-bit), reserved = 0 (1 bit)
    bw.write_bits(((ch_assign as u64) << 4) | 0b1000, 8);
    for b in encode_utf8_number(frame_index) {
        bw.write_bits(b as u64, 8);
    }
    bw.write_bits((frames - 1) as u64, 16);
    bw.pad_to_byte();
    let crc8 = crc8_flac(&bw.bytes);
    bw.write_bits(crc8 as u64, 8);

    // Encode each channel subframe
    for ch in 0..(channels as usize) {
        let mut ch_samples = Vec::with_capacity(frames);
        for f in 0..frames {
            ch_samples.push(interleaved[f * channels as usize + ch]);
        }
        encode_subframe(&mut bw, &ch_samples);
    }

    let mut frame_bytes = bw.finish();
    let crc16 = crc16_flac(&frame_bytes);
    frame_bytes.extend_from_slice(&crc16.to_be_bytes());
    out.write_all(&frame_bytes)
}

fn encode_subframe(bw: &mut BitWriter, samples: &[i16]) {
    let n = samples.len();
    if n < 4 {
        write_verbatim_subframe(bw, samples);
        return;
    }

    // Check if all samples are identical -> CONSTANT subframe
    let first = samples[0];
    if samples.iter().all(|&s| s == first) {
        bw.write_bits(0b0_000000_0, 8);
        bw.write_signed(first as i32, 16);
        return;
    }

    // Try FIXED order 1 (s[i] - s[i-1]) with partition order 0
    let mut sum_abs: u64 = 0;
    let mut max_abs: i32 = 0;
    for i in 1..n {
        let res = (samples[i] as i32) - (samples[i - 1] as i32);
        let abs = res.abs();
        sum_abs += abs as u64;
        if abs > max_abs {
            max_abs = abs;
        }
    }

    let mean = sum_abs / (n as u64 - 1).max(1);
    let mut rice_param: u8 = if mean == 0 {
        0
    } else {
        (63 - mean.leading_zeros()).min(14) as u8
    };
    while rice_param < 14 && (max_abs as u64) > (64u64 << rice_param) {
        rice_param += 1;
    }

    // Estimate bit cost vs verbatim (16 * n bits); fall back to verbatim if FIXED would bloat
    let est_bits = 16 + 10 + (n - 1) * (rice_param as usize + 2);
    if est_bits >= n * 16 {
        write_verbatim_subframe(bw, samples);
        return;
    }

    // Subframe header: zero pad (1) + FIXED order 1 (001001) + wasted=0 (1) => 0b0_001001_0 = 0x12
    bw.write_bits(0x12, 8);
    // Warm-up sample 0 (16-bit)
    bw.write_signed(samples[0] as i32, 16);
    // Residual coding method: 00 (4-bit Rice), partition order: 0 (4 bits)
    bw.write_bits(0b00_0000, 6);
    bw.write_bits(rice_param as u64, 4);
    for i in 1..n {
        let res = (samples[i] as i32) - (samples[i - 1] as i32);
        bw.write_rice_signed(res, rice_param);
    }
}

fn write_verbatim_subframe(bw: &mut BitWriter, samples: &[i16]) {
    // Subframe header: zero pad (1) + VERBATIM (000001) + wasted=0 (1) => 0b0_000001_0 = 0x02
    bw.write_bits(0x02, 8);
    for &s in samples {
        bw.write_signed(s as i32, 16);
    }
}
