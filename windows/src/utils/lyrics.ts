import type { LyricLine, Lyrics, RomajiAssets, RomajiToken } from "../types/models";

const LRC_TAG_RE = /\[(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?\]/g;
const LRC_META_RE = /^\[[a-zA-Z]{1,12}:[^\]]*\]$/;

export function parseLyricsLines(lyrics?: Lyrics | null): LyricLine[] {
  if (!lyrics || !lyrics.normalized) return [];
  const rawLines = lyrics.normalized.split(/\r?\n/);
  const timed: LyricLine[] = [];
  const untimed: LyricLine[] = [];

  for (const rawLine of rawLines) {
    const trimmed = rawLine.trim();
    if (!trimmed) continue;
    LRC_TAG_RE.lastIndex = 0;
    const matches = Array.from(trimmed.matchAll(LRC_TAG_RE));
    if (matches.length > 0) {
      const stripped = trimmed.replace(LRC_TAG_RE, "").trim();
      for (const m of matches) {
        const min = parseInt(m[1], 10);
        const sec = parseInt(m[2], 10);
        const fracRaw = m[3] ?? "";
        const fracMs =
          fracRaw.length === 0
            ? 0
            : fracRaw.length === 1
              ? parseInt(fracRaw, 10) * 100
              : fracRaw.length === 2
                ? parseInt(fracRaw, 10) * 10
                : parseInt(fracRaw.slice(0, 3), 10);
        const ms = (min * 60 + sec) * 1000 + fracMs;
        if (stripped) {
          timed.push({ time: ms, text: stripped });
        }
      }
    } else if (!LRC_META_RE.test(trimmed)) {
      untimed.push({ time: null, text: trimmed });
    }
  }

  if (timed.length > 0) {
    timed.sort((a, b) => (a.time ?? 0) - (b.time ?? 0));
    return timed;
  }
  return untimed;
}

/**
 * Computes active lyric index matching macOS PracticeView:
 * positive lyrics.offset delays lyrics, so lookup compares playbackMs - offset against line.time.
 */
export function activeLyricIndex(
  lines: LyricLine[],
  positionFrames: number,
  sampleRate: number,
  offsetMs: number,
): number {
  if (lines.length === 0 || sampleRate <= 0) return -1;
  const playMs = (positionFrames / sampleRate) * 1000 - offsetMs;
  let active = -1;
  for (let i = 0; i < lines.length; i += 1) {
    const t = lines[i].time;
    if (t === null) continue;
    if (t <= playMs + 60) {
      active = i;
    } else {
      break;
    }
  }
  return active;
}

export function lineSeekFrame(lineTimeMs: number, offsetMs: number, sampleRate: number, totalFrames: number): number {
  const effectiveMs = Math.max(0, lineTimeMs + offsetMs);
  const frame = Math.round((effectiveMs / 1000) * Math.max(1, sampleRate));
  return Math.min(Math.max(0, frame), totalFrames);
}

export function lineRomajiTokens(assets: RomajiAssets | undefined, text: string): RomajiToken[] | null {
  if (!assets?.aligned) return null;
  const pairs = assets.aligned[text];
  if (!pairs || pairs.length === 0) return null;
  let recon = "";
  const out: RomajiToken[] = [];
  for (const pair of pairs) {
    if (!Array.isArray(pair) || pair.length !== 2 || !pair[0]) return null;
    recon += pair[0];
    out.push({ surface: pair[0], reading: pair[1] ?? "" });
  }
  return recon === text ? out : null;
}

export function lineRomajiSubtext(assets: RomajiAssets | undefined, text: string): string | null {
  const val = assets?.lines?.[text];
  return val && val.trim().length > 0 ? val.trim() : null;
}
