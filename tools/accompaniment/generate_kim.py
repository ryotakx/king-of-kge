#!/usr/bin/env python3
"""Prepare original songs and Kim accompaniments for the phone import page."""
import argparse
import hashlib
import json
import math
import shutil
import subprocess
import sys
import tempfile
import urllib.request
from pathlib import Path
from types import SimpleNamespace

import numpy as np
import soundfile as sf
import torch
from scipy.signal import resample_poly
from ml_collections import ConfigDict
import yaml
from mutagen.flac import FLAC
import requests
from requests_toolbelt.multipart.encoder import MultipartEncoder
from mel_band_roformer import get_model_from_config, ensure_model_assets, DEFAULT_MODEL
from mel_band_roformer.inference import run_folder, SafeLoaderWithTuple

SUPPORTED = {'.ncm', '.flac', '.wav', '.mp3', '.m4a', '.aac'}
KIM_CHECKPOINT_SHA256 = '87201f4d31afb5bc79993230fc49446918425574db48c01c405e44f365c7559e'


def flac_audio_hash(path):
    with path.open('rb') as stream:
        if stream.read(4) != b'fLaC':
            return None
        while True:
            header = stream.read(4)
            if len(header) != 4:
                raise ValueError('FLAC 元数据被截断')
            length = int.from_bytes(header[1:], 'big')
            if stream.tell() + length > path.stat().st_size:
                raise ValueError('FLAC 元数据被截断')
            stream.seek(length, 1)
            if header[0] & 128:
                break
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def read_audio(source_path, scratch_dir):
    try:
        return sf.read(source_path, dtype='float32', always_2d=True)
    except Exception:
        ffmpeg_bin = shutil.which('ffmpeg')
        if not ffmpeg_bin:
            raise
        wav_path = scratch_dir / 'decoded.wav'
        subprocess.run(
            [ffmpeg_bin, '-y', '-v', 'error', '-i', str(source_path), '-f', 'wav', '-acodec', 'pcm_f32le', str(wav_path)],
            check=True,
            stdout=subprocess.DEVNULL,
        )
        return sf.read(wav_path, dtype='float32', always_2d=True)


def main():
    parser = argparse.ArgumentParser(description='生成可与原曲一起导入手机的伴奏文件')
    parser.add_argument('sources', nargs='+', type=Path, help='歌曲文件或文件夹')
    parser.add_argument('--output', required=True, type=Path, help='新建的输出文件夹')
    parser.add_argument('--ncmc', type=Path, default=None, help='本机 ncmc 可执行程序路径（默认从 PATH 查找）')
    parser.add_argument('--checkpoint', type=Path, help='本机已有的 Kim 模型权重')
    parser.add_argument('--config', type=Path, help='本机已有的 Kim 模型配置')
    parser.add_argument('--library-url', help='手机导入页地址；跳过手机已有 Kim 伴奏的歌曲')
    parser.add_argument('--upload', action='store_true', help='每首生成后立即上传到手机')
    parser.add_argument('--accompaniment-only', action='store_true', help='只保存伴奏，不复制原曲和歌词')
    parser.add_argument('--device', choices=('cpu', 'mps', 'cuda'), default='cpu', help='推理设备（默认 CPU）')
    parser.add_argument('--threads', type=int, default=6, choices=range(1, 9), help='每个任务的 CPU 线程数（1～8）')
    args = parser.parse_args()
    if args.upload and not args.library_url:
        parser.error('--upload 需要 --library-url')
    if args.upload and args.accompaniment_only:
        parser.error('--upload 需要原曲，不能与 --accompaniment-only 同时使用')
    if args.device == 'mps' and not torch.backends.mps.is_available():
        parser.error('此电脑无法使用 MPS')
    if args.device == 'cuda' and not torch.cuda.is_available():
        parser.error('此电脑无法使用 CUDA')
    files = []
    for source in args.sources:
        files.extend(sorted(source.iterdir()) if source.is_dir() else [source])
    files = [p for p in files if p.is_file() and p.suffix.lower() in SUPPORTED and not p.name.lower().endswith('.instrumental.flac')]
    if not files:
        parser.error('没有找到支持的歌曲')
    seen = set()
    for song in files:
        key = song.stem.casefold()
        if key in seen:
            parser.error('歌曲名称重复，请分批处理：' + song.stem)
        seen.add(key)
    args.output.mkdir(parents=True, exist_ok=False)
    if bool(args.checkpoint) != bool(args.config):
        parser.error('--checkpoint 与 --config 需要同时指定')
    known_kim = set()
    library_hashes = None
    audio_matches = {}
    if args.library_url:
        with urllib.request.urlopen(args.library_url.rstrip('/') + '/library-models', timeout=180) as response:
            library = json.load(response)
        library_hashes = {item['sha256'] for item in library}
        known_kim = {item['sha256'] for item in library if item['model'] == 'mel-band-roformer-kim'}
        for item in library:
            if item.get('audio_sha256'):
                audio_matches.setdefault(item['audio_sha256'], []).append(item['sha256'])
    model = config = None
    torch.set_num_threads(args.threads)
    failures = 0
    with tempfile.TemporaryDirectory(prefix='kareoke-kim-') as tmp:
        temporary = Path(tmp)
        for index, song in enumerate(files, 1):
            print(f'[{index}/{len(files)}] {song.name}', flush=True)
            try:
                for name in ('input', 'output', 'decoded'):
                    (temporary / name).mkdir(exist_ok=True)
                decoded = song
                if song.suffix.lower() == '.ncm':
                    found = shutil.which('ncmc')
                    ncmc_bin = args.ncmc or (Path(found) if found else None)
                    if ncmc_bin is None or not ncmc_bin.is_file():
                        raise RuntimeError('缺少 ncmc，请将其加入 PATH 或使用 --ncmc 指定本机程序')
                    copy = temporary / 'decoded' / 'source.ncm'
                    shutil.copyfile(song, copy)
                    subprocess.run([str(ncmc_bin), '--auto', str(copy)], check=True, stdout=subprocess.DEVNULL)
                    options = [p for p in copy.parent.glob('source.*') if p != copy]
                    if len(options) != 1:
                        raise RuntimeError('无法识别 NCM 音频')
                    decoded = options[0]
                with decoded.open('rb') as source:
                    digest = hashlib.file_digest(source, 'sha256').hexdigest()
                if library_hashes is not None and digest not in library_hashes:
                    candidates = audio_matches.get(flac_audio_hash(decoded), [])
                    if len(candidates) == 1:
                        digest = candidates[0]
                if library_hashes is not None and digest not in library_hashes:
                    print('跳过：歌曲不在手机曲库', flush=True)
                    continue
                if digest in known_kim:
                    print('跳过：手机已有 Kim 伴奏', flush=True)
                    continue
                if model is None:
                    checkpoint, config_path = (args.checkpoint, args.config) if args.checkpoint else ensure_model_assets(DEFAULT_MODEL)
                    with Path(checkpoint).open('rb') as weights:
                        if hashlib.file_digest(weights, 'sha256').hexdigest() != KIM_CHECKPOINT_SHA256:
                            raise RuntimeError('模型权重与已验证的 Kim 模型不一致，不能标记为 Kim')
                    config = ConfigDict(yaml.load(config_path.read_text(), Loader=SafeLoaderWithTuple))
                    model = get_model_from_config('mel_band_roformer', config)
                    model.load_state_dict(torch.load(checkpoint, map_location='cpu'))
                    model.eval().to(args.device)
                audio, rate = read_audio(decoded, temporary / 'decoded')
                if audio.shape[1] not in (1, 2):
                    raise RuntimeError('只支持单声道或双声道')
                factor = math.gcd(rate, 44100)
                model_audio = resample_poly(audio, 44100 // factor, rate // factor, axis=0) if rate != 44100 else audio
                if audio.shape[1] == 1:
                    model_audio = np.repeat(model_audio, 2, axis=1)
                sf.write(temporary / 'input' / 'song.wav', model_audio, 44100, subtype='FLOAT')
                run_folder(model, SimpleNamespace(input_folder=temporary / 'input', store_dir=temporary / 'output'), config, torch.device(args.device))
                instrumental, model_rate = sf.read(temporary / 'output' / 'song_instrumental.wav', dtype='float32', always_2d=True)
                if model_rate != 44100:
                    raise RuntimeError('分离输出采样率错误')
                if audio.shape[1] == 1:
                    instrumental = instrumental.mean(axis=1, keepdims=True)
                if rate != 44100:
                    instrumental = resample_poly(instrumental, rate // factor, 44100 // factor, axis=0)
                instrumental = np.pad(instrumental, ((0, max(0, len(audio) - len(instrumental))), (0, 0)))[:len(audio)]
                peak = np.max(np.abs(instrumental))
                if not np.isfinite(instrumental).all():
                    raise RuntimeError('分离输出包含无效数据')
                if peak > 0.999:
                    instrumental *= 0.999 / peak
                destination = args.output / (song.stem + '.instrumental.flac')
                sf.write(destination, instrumental, rate, subtype='PCM_24')
                tagged = FLAC(destination)
                tagged['KAREOKE_MODEL'] = 'mel-band-roformer-kim'
                tagged.save()
                metadata = sf.info(destination)
                if metadata.frames != len(audio) or metadata.samplerate != rate or metadata.channels != audio.shape[1]:
                    raise RuntimeError('伴奏格式校验失败')
                if not args.accompaniment_only:
                    shutil.copyfile(song, args.output / song.name)
                    lyric = song.with_suffix('.lrc')
                    if lyric.is_file():
                        shutil.copyfile(lyric, args.output / lyric.name)
                if args.upload:
                    with (args.output / song.name).open('rb') as original, destination.open('rb') as accompaniment:
                        form = MultipartEncoder(fields=[('files', (song.name, original, 'application/octet-stream')),
                                                        ('files', (destination.name, accompaniment, 'audio/flac'))])
                        response = requests.post(args.library_url.rstrip('/') + '/upload', data=form,
                                                 headers={'Content-Type': form.content_type}, timeout=(30, 900))
                        response.raise_for_status()
                        result = response.json()
                        if result.get('failed') or result.get('reused') != 1 or result.get('added'):
                            raise RuntimeError('手机导入未确认复用已有歌曲：' + str(result))
                    with urllib.request.urlopen(args.library_url.rstrip('/') + '/library-models', timeout=180) as response:
                        verified = json.load(response)
                    if not any(item['sha256'] == digest and item['model'] == 'mel-band-roformer-kim' for item in verified):
                        raise RuntimeError('手机未确认 Kim 伴奏，保留本地文件以便重试')
                    known_kim.add(digest)
                print('完成：', destination.name, flush=True)
            except Exception as error:
                failures += 1
                print(f'失败：{song.name}（{error}）', flush=True)
                if args.upload:
                    print('自动上传已停止；检查原因后可使用新输出目录继续。', flush=True)
                    break
            finally:
                for name in ('input', 'output', 'decoded'):
                    shutil.rmtree(temporary / name)
    if failures:
        sys.exit(f'{failures} 首歌曲处理失败')


if __name__ == '__main__':
    main()
