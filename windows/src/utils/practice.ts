import type { AccompanimentQueueSnapshot, PlaybackEndMode } from "../types/models";

export interface VocalMixUiState {
  selectedMode: "original" | "half" | "pure" | "vocalSolo";
  controlsDisabled: boolean;
  banner:
    | { kind: "none" }
    | { kind: "generating"; progressPct: number }
    | { kind: "noModel" }
    | { kind: "noAccompaniment" };
}

export function getVocalMixUiState(params: {
  songId: string | null;
  hasAccompaniment: boolean;
  mix: number;
  vocalSolo: boolean;
  activeModelReady: boolean;
  accompaniment: AccompanimentQueueSnapshot;
}): VocalMixUiState {
  const { songId, hasAccompaniment, mix, vocalSolo, activeModelReady, accompaniment } = params;
  const isGenerating =
    !!songId &&
    (accompaniment.activeSongId === songId || accompaniment.queuedSongIds.includes(songId));

  if (!hasAccompaniment) {
    const progressPct =
      songId && accompaniment.activeSongId === songId
        ? Math.min(99, Math.max(0, Math.round(accompaniment.progress * 100)))
        : 0;
    return {
      selectedMode: "original",
      controlsDisabled: true,
      banner: isGenerating
        ? { kind: "generating", progressPct }
        : activeModelReady
          ? { kind: "noAccompaniment" }
          : { kind: "noModel" },
    };
  }

  let selectedMode: VocalMixUiState["selectedMode"] = "half";
  if (vocalSolo) {
    selectedMode = "vocalSolo";
  } else if (mix <= 0.01) {
    selectedMode = "original";
  } else if (mix >= 0.99) {
    selectedMode = "pure";
  }

  return {
    selectedMode,
    controlsDisabled: false,
    banner: { kind: "none" },
  };
}

export function isValidLoopRange(a: number, b: number, sampleRate: number, totalFrames: number): boolean {
  const minSpan = Math.max(1, Math.floor(sampleRate / 2));
  return a >= 0 && b <= totalFrames && b > a && b - a >= minSpan;
}

export function nextPlaybackEndMode(mode: PlaybackEndMode): PlaybackEndMode {
  switch (mode) {
    case "stop":
      return "repeatOne";
    case "repeatOne":
      return "sequence";
    case "sequence":
      return "stop";
  }
}

export function formatTimeSec(seconds: number): string {
  const safe = Math.max(0, Math.floor(seconds));
  const min = Math.floor(safe / 60);
  const sec = safe % 60;
  return `${min}:${sec.toString().padStart(2, "0")}`;
}

export function formatTimePrecise(frames: number, sampleRate: number): string {
  const sec = frames / Math.max(1, sampleRate);
  const min = Math.floor(sec / 60);
  const rem = sec - min * 60;
  return `${min}:${rem.toFixed(2).padStart(5, "0")}`;
}

export function formatBytes(bytes: number): string {
  if (bytes < 1024) return `${bytes} B`;
  const units = ["KB", "MB", "GB"];
  let val = bytes / 1024;
  let idx = 0;
  while (val >= 1024 && idx < units.length - 1) {
    val /= 1024;
    idx += 1;
  }
  return `${val >= 100 ? val.toFixed(0) : val.toFixed(1)} ${units[idx]}`;
}

export type ShortcutAction =
  | "togglePlay"
  | "replay"
  | "toggleLoop"
  | "prevTrack"
  | "nextTrack"
  | "cycleMix"
  | "importFiles"
  | "importFolder"
  | "toggleSidebar"
  | "openSettings"
  | "selectLyricsRange";

export function resolveShortcutAction(
  e: {
    key: string;
    code?: string;
    ctrlKey?: boolean;
    metaKey?: boolean;
    altKey?: boolean;
    shiftKey?: boolean;
    isComposing?: boolean;
  },
  isEditableTarget: boolean,
): ShortcutAction | null {
  if (isEditableTarget || e.isComposing || e.altKey) return null;
  const mod = Boolean(e.ctrlKey || e.metaKey);
  const lower = e.key.toLowerCase();

  if (mod) {
    if (e.shiftKey && lower === "o") return "importFolder";
    if (e.shiftKey && lower === "l") return "selectLyricsRange";
    if (!e.shiftKey && lower === "o") return "importFiles";
    if (e.key === "\\" || e.code === "Backslash") return "toggleSidebar";
    if (e.key === ",") return "openSettings";
    if (!e.shiftKey && lower === "r") return "replay";
    if (!e.shiftKey && lower === "l") return "toggleLoop";
    if (!e.shiftKey && e.key === "[") return "prevTrack";
    if (!e.shiftKey && e.key === "]") return "nextTrack";
    return null;
  }

  if (e.shiftKey) return null;
  if (e.key === " " || e.code === "Space") return "togglePlay";
  if (lower === "r") return "replay";
  if (lower === "l") return "toggleLoop";
  if (e.key === "[") return "prevTrack";
  if (e.key === "]") return "nextTrack";
  if (lower === "m") return "cycleMix";
  return null;
}
