use crate::models::LibraryError;
use aes::cipher::{generic_array::GenericArray, BlockDecrypt, KeyInit};
use aes::Aes128;
use std::fs::File;
use std::io::{Read, Seek, SeekFrom, Write};
use std::path::Path;

pub const AUDIO_LIMIT_BYTES: u64 = 100 * 1024 * 1024;
const KEY_PREFIX: &[u8] = b"neteasecloudmusic";
const CORE_KEY: &[u8; 16] = b"hzHRAmso5kInbaxW";

fn read_exact_vec(file: &mut File, len: usize) -> Result<Vec<u8>, LibraryError> {
    if len == 0 {
        return Ok(Vec::new());
    }
    let mut buf = vec![0u8; len];
    file.read_exact(&mut buf)
        .map_err(|_| LibraryError::new("Unexpected end of file"))?;
    Ok(buf)
}

fn read_u32_le(file: &mut File) -> Result<usize, LibraryError> {
    let b = read_exact_vec(file, 4)?;
    let v = u32::from_le_bytes([b[0], b[1], b[2], b[3]]) as usize;
    if v > 16 * 1024 * 1024 {
        return Err(LibraryError::new("NCM header is too large"));
    }
    Ok(v)
}

/// Decrypts a `.ncm` audio file into `destination`. Compatible with Android `NcmDecoder` and macOS `NCMDecoder`.
pub fn decode_ncm(source: &Path, destination: &Path) -> Result<(), LibraryError> {
    let mut input = File::open(source).map_err(|e| LibraryError::new(format!("Cannot open NCM: {e}")))?;
    let magic = read_exact_vec(&mut input, 10)?;
    if &magic[..8] != b"CTENFDAM" {
        return Err(LibraryError::new("Unsupported NCM file"));
    }

    let enc_len = read_u32_le(&mut input)?;
    if enc_len < 16 || enc_len > 4096 || enc_len % 16 != 0 {
        return Err(LibraryError::new("Invalid NCM key length"));
    }
    let mut decrypted = read_exact_vec(&mut input, enc_len)?;
    for b in &mut decrypted {
        *b ^= 0x64;
    }

    let cipher = Aes128::new(GenericArray::from_slice(CORE_KEY));
    for chunk in decrypted.chunks_exact_mut(16) {
        cipher.decrypt_block(GenericArray::from_mut_slice(chunk));
    }

    let pad = *decrypted.last().unwrap_or(&0) as usize;
    if pad == 0 || pad > 16 || pad > decrypted.len() {
        return Err(LibraryError::new("Invalid NCM key padding"));
    }
    let unpadded_len = decrypted.len() - pad;
    if !decrypted[..unpadded_len].starts_with(KEY_PREFIX) || unpadded_len <= KEY_PREFIX.len() {
        return Err(LibraryError::new("Invalid NCM key"));
    }
    let key = &decrypted[KEY_PREFIX.len()..unpadded_len];

    // RC4 KSA + keystream box lookup table
    let mut state = [0u8; 256];
    for (i, slot) in state.iter_mut().enumerate() {
        *slot = i as u8;
    }
    let mut j: usize = 0;
    for i in 0..256 {
        j = (j + state[i] as usize + key[i % key.len()] as usize) & 255;
        state.swap(i, j);
    }
    let mut mask = [0u8; 256];
    for (i, slot) in mask.iter_mut().enumerate() {
        let a = (i + 1) & 255;
        let b = (a + state[a] as usize) & 255;
        *slot = state[(state[a] as usize + state[b] as usize) & 255];
    }

    let metadata_len = read_u32_le(&mut input)?;
    input
        .seek(SeekFrom::Current((metadata_len as i64) + 5))
        .map_err(|_| LibraryError::new("Unexpected end of file"))?;
    let artwork_alloc = read_u32_le(&mut input)?;
    let artwork_len = read_u32_le(&mut input)?;
    if artwork_len > artwork_alloc {
        return Err(LibraryError::new("Invalid NCM artwork length"));
    }
    input
        .seek(SeekFrom::Current(artwork_len as i64))
        .map_err(|_| LibraryError::new("Unexpected end of file"))?;

    let mut output = File::create(destination)
        .map_err(|e| LibraryError::new(format!("Unable to create temporary file: {e}")))?;
    let mut buf = vec![0u8; 64 * 1024];
    let mut offset: usize = 0;
    loop {
        let n = input
            .read(&mut buf)
            .map_err(|e| LibraryError::new(format!("Failed reading NCM stream: {e}")))?;
        if n == 0 {
            break;
        }
        if (offset as u64) + (n as u64) > AUDIO_LIMIT_BYTES {
            return Err(LibraryError::new("Audio exceeds 100 MiB"));
        }
        for i in 0..n {
            buf[i] ^= mask[(offset + i) & 255];
        }
        output
            .write_all(&buf[..n])
            .map_err(|e| LibraryError::new(format!("Failed writing NCM output: {e}")))?;
        offset += n;
    }
    if offset < 12 {
        return Err(LibraryError::new("NCM audio payload is incomplete"));
    }
    output
        .flush()
        .and_then(|()| output.sync_all())
        .map_err(|e| LibraryError::new(format!("Failed flushing NCM output: {e}")))?;
    Ok(())
}
