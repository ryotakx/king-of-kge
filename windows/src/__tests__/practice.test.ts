import { describe, expect, it } from "vitest";
import { activeLyricIndex, lineSeekFrame, parseLyricsLines } from "../utils/lyrics";
import {
  formatBytes,
  formatTimeSec,
  getVocalMixUiState,
  isValidLoopRange,
  nextPlaybackEndMode,
  resolveShortcutAction,
} from "../utils/practice";

describe("Practice, mix guard, and LRC utilities", () => {
  it("keeps Original enabled and locks Semi/Pure/Solo when accompaniment is missing", () => {
    const emptyQueue = { activeSongId: null, progress: 0, queuedSongIds: [], failed: {} };

    const noModel = getVocalMixUiState({
      songId: "song-1",
      hasAccompaniment: false,
      mix: 0.7,
      vocalSolo: true,
      activeModelReady: false,
      accompaniment: emptyQueue,
    });
    expect(noModel.selectedMode).toBe("original");
    expect(noModel.controlsDisabled).toBe(true);
    expect(noModel.banner).toEqual({ kind: "noModel" });

    const readyModel = getVocalMixUiState({
      songId: "song-1",
      hasAccompaniment: false,
      mix: 0.0,
      vocalSolo: false,
      activeModelReady: true,
      accompaniment: emptyQueue,
    });
    expect(readyModel.selectedMode).toBe("original");
    expect(readyModel.controlsDisabled).toBe(true);
    expect(readyModel.banner).toEqual({ kind: "noAccompaniment" });

    const generating = getVocalMixUiState({
      songId: "song-1",
      hasAccompaniment: false,
      mix: 0.0,
      vocalSolo: false,
      activeModelReady: true,
      accompaniment: { activeSongId: "song-1", progress: 0.42, queuedSongIds: [], failed: {} },
    });
    expect(generating.controlsDisabled).toBe(true);
    expect(generating.banner).toEqual({ kind: "generating", progressPct: 42 });

    const unlocked = getVocalMixUiState({
      songId: "song-1",
      hasAccompaniment: true,
      mix: 0.7,
      vocalSolo: false,
      activeModelReady: true,
      accompaniment: emptyQueue,
    });
    expect(unlocked.controlsDisabled).toBe(false);
    expect(unlocked.selectedMode).toBe("half");
    expect(unlocked.banner).toEqual({ kind: "none" });
  });

  it("parses LRC lines and applies positive/negative lyric offsets accurately", () => {
    const lines = parseLyricsLines({
      raw: "[ar:Artist]\n[00:10.00]First line\n[00:15.50]Second line",
      normalized: "[00:10.00]First line\n[00:15.50]Second line",
      offset: 1000,
    });
    expect(lines).toEqual([
      { time: 10000, text: "First line" },
      { time: 15500, text: "Second line" },
    ]);
    // With +1000ms offset (delayed), at 10.0s playback time line 0 has not appeared yet
    expect(activeLyricIndex(lines, 10 * 44100, 44100, 1000)).toBe(-1);
    expect(activeLyricIndex(lines, 11 * 44100, 44100, 1000)).toBe(0);
    expect(lineSeekFrame(10000, 1000, 44100, 30 * 44100)).toBe(11 * 44100);
  });

  it("validates A-B loop ranges and cycles end modes", () => {
    expect(isValidLoopRange(0, 44100, 44100, 100000)).toBe(true);
    expect(isValidLoopRange(1000, 1000 + 10000, 44100, 100000)).toBe(false); // < 0.5s
    expect(isValidLoopRange(5000, 2000, 44100, 100000)).toBe(false);
    expect(nextPlaybackEndMode("stop")).toBe("repeatOne");
    expect(nextPlaybackEndMode("repeatOne")).toBe("sequence");
    expect(nextPlaybackEndMode("sequence")).toBe("stop");
    expect(formatTimeSec(125)).toBe("2:05");
    expect(formatBytes(158 * 1024 * 1024)).toBe("158 MB");
  });

  it("matches desktop keyboard shortcuts and ignores text input elements", () => {
    expect(resolveShortcutAction({ key: " ", code: "Space" }, false)).toBe("togglePlay");
    expect(resolveShortcutAction({ key: " ", code: "Space" }, true)).toBeNull();
    expect(resolveShortcutAction({ key: "[" }, false)).toBe("prevTrack");
    expect(resolveShortcutAction({ key: "]" }, false)).toBe("nextTrack");
    expect(resolveShortcutAction({ key: "r" }, false)).toBe("replay");
    expect(resolveShortcutAction({ key: "l" }, false)).toBe("toggleLoop");
    expect(resolveShortcutAction({ key: "m" }, false)).toBe("cycleMix");
    expect(resolveShortcutAction({ key: "o", ctrlKey: true }, false)).toBe("importFiles");
    expect(resolveShortcutAction({ key: "O", ctrlKey: true, shiftKey: true }, false)).toBe("importFolder");
    expect(resolveShortcutAction({ key: "\\", ctrlKey: true }, false)).toBe("toggleSidebar");
    expect(resolveShortcutAction({ key: ",", ctrlKey: true }, false)).toBe("openSettings");
  });
});
