import { useEffect, useMemo, useRef, useState } from "react";
import {
  Clock,
  FileText,
  ListMusic,
  Minus,
  MoreHorizontal,
  Music,
  PanelLeft,
  Pause,
  Play,
  Plus,
  Repeat,
  Repeat1,
  RotateCcw,
  SkipBack,
  SkipForward,
  Sliders,
  SlidersHorizontal,
  Sparkles,
  Square,
  TextSelect,
} from "lucide-react";
import type { TranslationKey } from "../i18n";
import type {
  AccompanimentQueueSnapshot,
  AppPreferences,
  ModelManagerSnapshot,
  PlaybackEndMode,
  PlaybackSnapshot,
  PreferencesPatch,
  RomajiAssets,
  Song,
} from "../types/models";
import {
  activeLyricIndex,
  lineRomajiSubtext,
  lineRomajiTokens,
  lineSeekFrame,
  parseLyricsLines,
} from "../utils/lyrics";
import {
  formatTimePrecise,
  getVocalMixUiState,
  isValidLoopRange,
} from "../utils/practice";
import { Popover, SegmentedPillControl } from "./MorandiControls";
import { SongActionsMenu } from "./SongActionsMenu";

type ActiveTool = "mix" | "tuning" | "loop" | "offset" | "more" | null;

const MIX_PRESETS = [0, 30, 50, 70, 100];
const SPEED_PRESETS = [0.66, 0.73, 0.82, 0.9, 1.0];
const LEAD_OPTIONS = [0, 0.5, 1, 2, 3];
const GAP_OPTIONS = [0, 1, 2, 3, 5];

export function PracticeView({
  song,
  songsEmpty,
  playback,
  romaji,
  preferences,
  models,
  accompaniment,
  t,
  onToggleSidebar,
  onImportFiles,
  onImportFolder,
  onTogglePlay,
  onReplay,
  onSeek,
  onSkipTrack,
  onCycleEndMode,
  onSetPitch,
  onSetSpeed,
  onSetMix,
  onSetVocalSolo,
  onSetLoopRange,
  onUpdateLoopMarkers,
  onToggleLoop,
  onConfigureLoop,
  onDisableLoop,
  onUpdatePrefs,
  onEditSong,
  onImportLyrics,
  onDeleteLyrics,
  onChangeLyricsOffset,
  onFetchLyricsOrRomaji,
  onImportAccompaniment,
  onGenerateAccompaniment,
  onCancelAccompaniment,
  onDeleteSong,
  onOpenModelDownloadSettings,
}: {
  song: Song | null;
  songsEmpty: boolean;
  playback: PlaybackSnapshot;
  romaji: RomajiAssets;
  preferences: AppPreferences;
  models: ModelManagerSnapshot;
  accompaniment: AccompanimentQueueSnapshot;
  t: (k: TranslationKey, p?: Record<string, string | number>) => string;
  onToggleSidebar: () => void;
  onImportFiles: () => void;
  onImportFolder: () => void;
  onTogglePlay: () => void;
  onReplay: () => void;
  onSeek: (frame: number) => void;
  onSkipTrack: (delta: number) => void;
  onCycleEndMode: () => void;
  onSetPitch: (semitones: number) => void;
  onSetSpeed: (speed: number) => void;
  onSetMix: (mix: number) => void;
  onSetVocalSolo: (enabled: boolean) => void;
  onSetLoopRange: (a: number, b: number) => void;
  onUpdateLoopMarkers: (a: number, b: number) => void;
  onToggleLoop: () => void;
  onConfigureLoop: (preRoll: number, gap: number, repeats: number | null) => void;
  onDisableLoop: () => void;
  onUpdatePrefs: (patch: PreferencesPatch) => void;
  onEditSong: (song: Song) => void;
  onImportLyrics: (song: Song) => void;
  onDeleteLyrics: (song: Song) => void;
  onChangeLyricsOffset: (songId: string, deltaMs: number) => void;
  onFetchLyricsOrRomaji: (song: Song) => void;
  onImportAccompaniment: (song: Song) => void;
  onGenerateAccompaniment: (song: Song) => void;
  onCancelAccompaniment: (songId: string) => void;
  onDeleteSong: (song: Song) => void;
  onOpenModelDownloadSettings: () => void;
}) {
  const [tool, setTool] = useState<ActiveTool>(null);
  const [linePickAnchor, setLinePickAnchor] = useState<number | null>(null);
  const [linePickEnd, setLinePickEnd] = useState<number | null>(null);
  const [linePickMode, setLinePickMode] = useState(false);
  const [userScrolledAway, setUserScrolledAway] = useState(false);
  const [draftA, setDraftA] = useState<number | null>(null);
  const [draftB, setDraftB] = useState<number | null>(null);
  const [scrubFrame, setScrubFrame] = useState<number | null>(null);
  const [lyricCtxMenu, setLyricCtxMenu] = useState<{
    idx: number;
    x: number;
    y: number;
  } | null>(null);

  const lyricsScrollRef = useRef<HTMLDivElement>(null);
  const lineRefs = useRef<(HTMLDivElement | null)[]>([]);
  const programmaticScrollRef = useRef(false);
  const scrollResumeTimerRef = useRef<number | null>(null);

  const practice = playback.practice;
  const rate = Math.max(1, song?.rate ?? 44100);
  const totalFrames = Math.max(1, song?.frames ?? 1);
  const offsetMs = song?.lyrics?.offset ?? 0;
  const displayFrame = scrubFrame ?? practice.position;

  const lines = useMemo(() => parseLyricsLines(song?.lyrics), [song?.lyrics]);
  const hasTimedLyrics = useMemo(() => lines.some((l) => l.time !== null), [lines]);
  const currentLineIdx = useMemo(
    () => activeLyricIndex(lines, displayFrame, rate, offsetMs),
    [lines, displayFrame, rate, offsetMs],
  );

  // Reset per-song local UI state
  useEffect(() => {
    setDraftA(null);
    setDraftB(null);
    setScrubFrame(null);
    setLinePickMode(false);
    setLinePickAnchor(null);
    setLinePickEnd(null);
    setUserScrolledAway(false);
    setLyricCtxMenu(null);
    if (scrollResumeTimerRef.current) {
      window.clearTimeout(scrollResumeTimerRef.current);
      scrollResumeTimerRef.current = null;
    }
  }, [song?.id]);

  useEffect(() => {
    if (tool === "loop") {
      setDraftA(practice.b > practice.a ? practice.a : null);
      setDraftB(practice.b > practice.a ? practice.b : null);
    }
  }, [tool, practice.a, practice.b]);

  useEffect(() => {
    return () => {
      if (scrollResumeTimerRef.current) {
        window.clearTimeout(scrollResumeTimerRef.current);
      }
    };
  }, []);

  // Dismiss lyric right-click menu on outside click / escape
  useEffect(() => {
    if (!lyricCtxMenu) return;
    const onDown = () => setLyricCtxMenu(null);
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") setLyricCtxMenu(null);
    };
    window.addEventListener("mousedown", onDown);
    window.addEventListener("keydown", onKey);
    return () => {
      window.removeEventListener("mousedown", onDown);
      window.removeEventListener("keydown", onKey);
    };
  }, [lyricCtxMenu]);

  // Smooth auto-scroll to active lyric line
  useEffect(() => {
    if (userScrolledAway || linePickMode || currentLineIdx < 0) return;
    const el = lineRefs.current[currentLineIdx];
    const container = lyricsScrollRef.current;
    if (!el || !container) return;
    const elRect = el.getBoundingClientRect();
    const contRect = container.getBoundingClientRect();
    const targetTop =
      container.scrollTop + (elRect.top - contRect.top) - contRect.height * 0.42 + elRect.height / 2;
    programmaticScrollRef.current = true;
    container.scrollTo({ top: Math.max(0, targetTop), behavior: "smooth" });
    const timer = window.setTimeout(() => {
      programmaticScrollRef.current = false;
    }, 360);
    return () => window.clearTimeout(timer);
  }, [currentLineIdx, userScrolledAway, linePickMode]);

  const pauseFollowForManualScroll = () => {
    if (!hasTimedLyrics) return;
    setUserScrolledAway(true);
    if (scrollResumeTimerRef.current) {
      window.clearTimeout(scrollResumeTimerRef.current);
    }
    scrollResumeTimerRef.current = window.setTimeout(() => {
      setUserScrolledAway(false);
      scrollResumeTimerRef.current = null;
    }, 3400);
  };

  const activeLoopA = draftA ?? (practice.b > practice.a ? practice.a : null);
  const activeLoopB = draftB ?? (practice.b > practice.a ? practice.b : null);
  const loopBoundsValid =
    activeLoopA !== null &&
    activeLoopB !== null &&
    isValidLoopRange(activeLoopA, activeLoopB, rate, totalFrames);

  const isGenerating =
    !!song &&
    (accompaniment.activeSongId === song.id || accompaniment.queuedSongIds.includes(song.id));
  const isFailed = !!song && !!accompaniment.failed[song.id];
  const genPct =
    song && accompaniment.activeSongId === song.id
      ? Math.min(99, Math.max(0, Math.round(accompaniment.progress * 100)))
      : 0;

  const mixState = getVocalMixUiState({
    songId: song?.id ?? null,
    hasAccompaniment: playback.hasAccompaniment,
    mix: practice.mix,
    vocalSolo: practice.vocalSolo,
    activeModelReady: models.activeReady,
    accompaniment,
  });

  const vocalPercent = playback.hasAccompaniment ? Math.round((1 - practice.mix) * 100) : 100;
  const mixPillLabel = (() => {
    if (!playback.hasAccompaniment || mixState.selectedMode === "original") {
      return t("mix.mode_original");
    }
    if (mixState.selectedMode === "pure") return t("mix.mode_pure");
    if (mixState.selectedMode === "vocalSolo") return t("mix.vocal_solo");
    return t("mix.half_fmt", { pct: vocalPercent });
  })();

  const mixPillVariant = (() => {
    if (!playback.hasAccompaniment || mixState.selectedMode === "original") return "original";
    if (mixState.selectedMode === "pure" || mixState.selectedMode === "vocalSolo") {
      return "prominent";
    }
    return "tint";
  })();

  const mixReadoutText = (() => {
    if (mixState.selectedMode === "vocalSolo") return t("mix.readout_vocal_solo");
    if (!playback.hasAccompaniment || vocalPercent >= 100) return t("mix.readout_original");
    if (vocalPercent <= 0) return t("mix.readout_pure");
    return t("mix.readout_fmt", { orig: vocalPercent, acc: 100 - vocalPercent });
  })();

  const pitchInt = Math.round(practice.pitch);
  const tuningChanged = pitchInt !== 0 || Math.abs(practice.speed - 1.0) >= 0.005;
  const tuningPillLabel = (() => {
    const pitchLabel =
      pitchInt === 0
        ? t("pitch.original")
        : pitchInt > 0
          ? t("pitch.up_short", { n: pitchInt })
          : t("pitch.down_short", { n: Math.abs(pitchInt) });
    return `${pitchLabel} · ${practice.speed.toFixed(2)}×`;
  })();

  const hasRomaji = Object.keys(romaji.lines).length > 0 || Object.keys(romaji.aligned).length > 0;

  const renderEndModeIcon = (mode: PlaybackEndMode) => {
    if (mode === "repeatOne") return <Repeat1 size={14} />;
    if (mode === "sequence") return <ListMusic size={14} />;
    return <Square size={13} />;
  };

  const endModeLabel = (mode: PlaybackEndMode) => {
    if (mode === "repeatOne") return t("practice.end_mode_repeat_one");
    if (mode === "sequence") return t("practice.end_mode_sequence");
    return t("practice.end_mode_stop");
  };

  if (!song) {
    return (
      <main className="main-pane">
        {!preferences.sidebarVisible && (
          <header className="practice-header">
            <div className="practice-header-left">
              <button
                type="button"
                className="tonal-icon-circle"
                style={{ width: 36, height: 36 }}
                onClick={onToggleSidebar}
                title={t("sidebar.expand")}
                aria-label={t("sidebar.expand")}
              >
                <PanelLeft size={15} />
              </button>
            </div>
          </header>
        )}
        <div className="empty-workspace">
          <div className="empty-icon-circle">
            <Music size={26} />
          </div>
          <h2 style={{ margin: 0, fontSize: 18, fontWeight: 700 }}>
            {songsEmpty ? t("track.empty_title") : t("track.select_title")}
          </h2>
          <p style={{ margin: 0, fontSize: 13.5, color: "var(--secondary)", maxWidth: 380 }}>
            {songsEmpty ? t("track.empty_desc") : t("track.select_desc")}
          </p>
          {songsEmpty && (
            <div style={{ display: "flex", gap: 10, marginTop: 8 }}>
              <button type="button" className="capsule-btn prominent" onClick={onImportFiles}>
                {t("sidebar.import_files")}
              </button>
              <button type="button" className="capsule-btn tint" onClick={onImportFolder}>
                {t("sidebar.link_folder")}
              </button>
            </div>
          )}
        </div>
      </main>
    );
  }

  const adjustLoopMark = (isStart: boolean, delta: number) => {
    const step = Math.max(1, Math.round(rate * 0.05));
    const minSpan = Math.max(1, Math.floor(rate / 2));
    if (isStart) {
      const base = activeLoopA ?? practice.position;
      const maxA = activeLoopB !== null ? Math.max(0, activeLoopB - minSpan) : totalFrames;
      const nextA = Math.min(maxA, Math.max(0, base + delta * step));
      setDraftA(nextA);
      if (activeLoopB !== null) {
        onUpdateLoopMarkers(nextA, activeLoopB);
      }
    } else {
      const base = activeLoopB ?? practice.position;
      const minB = activeLoopA !== null ? Math.min(totalFrames, activeLoopA + minSpan) : 0;
      const nextB = Math.min(totalFrames, Math.max(minB, base + delta * step));
      setDraftB(nextB);
      if (activeLoopA !== null) {
        onUpdateLoopMarkers(activeLoopA, nextB);
      }
    }
  };

  const applyLineRange = (loIdx: number, hiIdx: number) => {
    const lo = Math.min(loIdx, hiIdx);
    const hi = Math.max(loIdx, hiIdx);
    const first = lines[lo];
    if (!first || first.time === null) return;
    const afterHi = lines.slice(hi + 1).find((l) => l.time !== null)?.time ?? null;
    const a = lineSeekFrame(first.time, offsetMs, rate, totalFrames);
    const b =
      afterHi !== null
        ? lineSeekFrame(afterHi, offsetMs, rate, totalFrames)
        : Math.min(totalFrames, a + Math.round(rate * 4));
    if (isValidLoopRange(a, b, rate, totalFrames)) {
      setDraftA(a);
      setDraftB(b);
      onSetLoopRange(a, b);
    }
    setLinePickMode(false);
    setLinePickAnchor(null);
    setLinePickEnd(null);
  };

  const handleLoopCurrentLine = () => {
    const idx = currentLineIdx >= 0 ? currentLineIdx : lines.findIndex((l) => l.time !== null);
    if (idx < 0 || lines[idx]?.time === null) return;
    applyLineRange(idx, idx);
    setTool(null);
  };

  const handleLineSelectionTap = (idx: number) => {
    if (lines[idx]?.time === null) return;
    if (linePickAnchor === null) {
      setLinePickAnchor(idx);
      setLinePickEnd(idx);
      return;
    }
    if (linePickEnd !== idx) {
      setLinePickEnd(idx);
      applyLineRange(linePickAnchor, idx);
    } else {
      applyLineRange(linePickAnchor, linePickAnchor);
    }
  };

  const isLineInActiveLoop = (timeMs: number | null) => {
    if (!practice.enabled || practice.b <= practice.a || timeMs === null) return false;
    const startMs = (practice.a / rate) * 1000;
    const endMs = (practice.b / rate) * 1000;
    return timeMs >= startMs - 150 && timeMs < endMs - 80;
  };

  const loopTimelineStatusText = (() => {
    if (practice.enabled) {
      if (playback.waiting) return t("practice.waiting");
      return `A–B · ${playback.completed}/${practice.rounds === 0 ? "∞" : practice.rounds}`;
    }
    if (practice.b > practice.a) return t("practice.ab_set");
    if (!song.accompaniment && isGenerating) {
      return t("practice.accomp_generating", { pct: genPct });
    }
    return null;
  })();

  const progressPct = Math.min(100, Math.max(0, (displayFrame / totalFrames) * 100));
  const abLeftPct = activeLoopA !== null ? (activeLoopA / totalFrames) * 100 : null;
  const abRightPct = activeLoopB !== null ? (activeLoopB / totalFrames) * 100 : null;

  const clientXToFrame = (el: HTMLElement, clientX: number) => {
    const rect = el.getBoundingClientRect();
    const ratio = Math.min(1, Math.max(0, (clientX - rect.left) / Math.max(1, rect.width)));
    return Math.round(ratio * totalFrames);
  };

  return (
    <main className="main-pane">
      {/* Top Borderless Header (macOS parity) */}
      <header className="practice-header">
        <div className="practice-header-left">
          {!preferences.sidebarVisible && (
            <button
              type="button"
              className="tonal-icon-circle"
              style={{ width: 36, height: 36, flexShrink: 0 }}
              onClick={onToggleSidebar}
              title={t("sidebar.expand")}
              aria-label={t("sidebar.expand")}
            >
              <PanelLeft size={15} />
            </button>
          )}
          <div className="song-heading">
            <div className="song-heading-title" title={song.title}>
              {song.title}
            </div>
            {song.artist && <div className="song-heading-artist">{song.artist}</div>}
          </div>
        </div>

        <div className="practice-header-right">
          {/* 1. End Mode Circle */}
          <button
            type="button"
            className={`tonal-icon-circle ${playback.endMode !== "stop" ? "active" : ""}`}
            style={{ width: 34, height: 34 }}
            onClick={onCycleEndMode}
            title={t("practice.end_mode_fmt", { mode: endModeLabel(playback.endMode) })}
            aria-label={t("practice.end_mode_fmt", { mode: endModeLabel(playback.endMode) })}
          >
            {renderEndModeIcon(playback.endMode)}
          </button>

          {/* 2. Romaji Circle ("あ") */}
          {hasRomaji && (
            <button
              type="button"
              className={`tonal-icon-circle ${preferences.showRomaji ? "active" : ""}`}
              style={{ width: 34, height: 34, fontSize: 13.5, fontWeight: 700 }}
              onClick={() => onUpdatePrefs({ showRomaji: !preferences.showRomaji })}
              title={t(preferences.showRomaji ? "practice.romaji_hide" : "practice.romaji_show")}
              aria-label={t(
                preferences.showRomaji ? "practice.romaji_hide" : "practice.romaji_show",
              )}
            >
              あ
            </button>
          )}

          {/* 3. Lyrics Offset Pill */}
          {hasTimedLyrics && (
            <div className="popover-anchor">
              <button
                type="button"
                className={`capsule-btn ${offsetMs !== 0 || tool === "offset" ? "tint" : ""}`}
                style={{ height: 34, padding: "0 12px", fontSize: 12.5 }}
                onClick={() => setTool((cur) => (cur === "offset" ? null : "offset"))}
              >
                <Clock size={12.5} />
                <span className="tabular">
                  {offsetMs === 0
                    ? t("practice.offset_default")
                    : t("practice.offset_badge", {
                        sign: offsetMs > 0 ? "+" : "−",
                        val: (Math.abs(offsetMs) / 1000).toFixed(1),
                      })}
                </span>
              </button>
              <Popover
                open={tool === "offset"}
                onClose={() => setTool(null)}
                placement="bottom-right"
                width={344}
              >
                <div style={{ display: "flex", flexDirection: "column", gap: 12 }}>
                  <div
                    style={{
                      display: "flex",
                      justifyContent: "space-between",
                      alignItems: "center",
                    }}
                  >
                    <strong style={{ fontSize: 16.5 }}>{t("offset.title")}</strong>
                    <span
                      className="tabular"
                      style={{ fontSize: 15.5, fontWeight: 700, color: "var(--primary)" }}
                    >
                      {offsetMs === 0
                        ? "0.0s"
                        : `${offsetMs > 0 ? "+" : "−"}${(Math.abs(offsetMs) / 1000).toFixed(1)}s`}
                    </span>
                  </div>
                  <div style={{ display: "grid", gridTemplateColumns: "repeat(5, 1fr)", gap: 6 }}>
                    <button
                      type="button"
                      className="popover-chip"
                      onClick={() => onChangeLyricsOffset(song.id, -500)}
                    >
                      −0.5s
                    </button>
                    <button
                      type="button"
                      className="popover-chip"
                      onClick={() => onChangeLyricsOffset(song.id, -100)}
                    >
                      −0.1s
                    </button>
                    <button
                      type="button"
                      className={`popover-chip ${offsetMs === 0 ? "selected" : ""}`}
                      disabled={offsetMs === 0}
                      onClick={() => onChangeLyricsOffset(song.id, -offsetMs)}
                    >
                      {t("offset.zero")}
                    </button>
                    <button
                      type="button"
                      className="popover-chip"
                      onClick={() => onChangeLyricsOffset(song.id, 100)}
                    >
                      +0.1s
                    </button>
                    <button
                      type="button"
                      className="popover-chip"
                      onClick={() => onChangeLyricsOffset(song.id, 500)}
                    >
                      +0.5s
                    </button>
                  </div>
                  <div style={{ fontSize: 11.5, color: "var(--muted)", lineHeight: 1.45 }}>
                    {t("offset.tip")}
                  </div>
                </div>
              </Popover>
            </div>
          )}

          {/* 4. Line Selection Loop Pill */}
          {hasTimedLyrics && (
            <button
              type="button"
              className={`capsule-btn ${linePickMode ? "prominent" : ""}`}
              style={{ height: 34, padding: "0 12px", fontSize: 12.5 }}
              onClick={() => {
                setLinePickMode((v) => !v);
                setLinePickAnchor(null);
                setLinePickEnd(null);
              }}
            >
              <TextSelect size={13} />
              {t(linePickMode ? "practice.select_lines_exit" : "practice.select_lines_enter")}
            </button>
          )}

          {/* 5. Song Actions ("...") Circle */}
          <div className="popover-anchor">
            <button
              type="button"
              className={`tonal-icon-circle ${tool === "more" ? "active" : ""}`}
              style={{ width: 34, height: 34 }}
              aria-label={t("song_action.edit")}
              onClick={() => setTool((cur) => (cur === "more" ? null : "more"))}
            >
              <MoreHorizontal size={15} />
            </button>
            <Popover
              open={tool === "more"}
              onClose={() => setTool(null)}
              placement="bottom-right"
              width={224}
            >
              <SongActionsMenu
                song={song}
                isGenerating={isGenerating}
                isFailed={isFailed}
                t={t}
                onClose={() => setTool(null)}
                onEditSong={onEditSong}
                onImportLyrics={onImportLyrics}
                onDeleteLyrics={onDeleteLyrics}
                onFetchLyricsOrRomaji={onFetchLyricsOrRomaji}
                onImportAccompaniment={onImportAccompaniment}
                onGenerateAccompaniment={onGenerateAccompaniment}
                onCancelAccompaniment={onCancelAccompaniment}
                onDeleteSong={onDeleteSong}
              />
            </Popover>
          </div>
        </div>
      </header>

      {/* Inline Multi-line Selection Banner */}
      {linePickMode && (
        <div className="lyrics-selection-banner">
          <Repeat1 size={14} color="var(--primary)" />
          <span style={{ flex: 1, fontWeight: 600 }}>
            {linePickAnchor === null
              ? t("practice.select_lines_anchor")
              : linePickEnd === null || linePickEnd === linePickAnchor
                ? t("practice.select_lines_single", { start: linePickAnchor + 1 })
                : t("practice.select_lines_range", {
                    count: Math.abs(linePickEnd - linePickAnchor) + 1,
                    start: Math.min(linePickAnchor, linePickEnd) + 1,
                    end: Math.max(linePickAnchor, linePickEnd) + 1,
                  })}
          </span>
          {linePickAnchor !== null && (
            <button
              type="button"
              className="capsule-btn prominent"
              style={{ height: 30, fontSize: 12.5 }}
              onClick={() => applyLineRange(linePickAnchor, linePickEnd ?? linePickAnchor)}
            >
              {t("practice.select_lines_apply")}
            </button>
          )}
          <button
            type="button"
            className="capsule-btn"
            style={{ height: 30, fontSize: 12.5 }}
            onClick={() => {
              setLinePickMode(false);
              setLinePickAnchor(null);
              setLinePickEnd(null);
            }}
          >
            {t("common.cancel")}
          </button>
        </div>
      )}

      {/* Feathered Left-Aligned Lyrics Stage */}
      <section className="lyrics-stage">
        {lines.length === 0 ? (
          <div className="empty-workspace">
            <div className="empty-icon-circle" style={{ width: 58, height: 58 }}>
              <FileText size={24} />
            </div>
            <h3 style={{ margin: 0, fontSize: 17, fontWeight: 700 }}>
              {t("practice.lyrics_empty_title")}
            </h3>
            <p style={{ margin: 0, fontSize: 13.5, color: "var(--secondary)", maxWidth: 340 }}>
              {t("practice.lyrics_empty_desc")}
            </p>
            <div style={{ display: "flex", gap: 10, marginTop: 6 }}>
              <button
                type="button"
                className="capsule-btn prominent"
                style={{ height: 38, padding: "0 18px" }}
                onClick={() => onFetchLyricsOrRomaji(song)}
              >
                <Sparkles size={14} />
                {t("practice.lyrics_fetch")}
              </button>
              <button
                type="button"
                className="capsule-btn tint"
                style={{ height: 38, padding: "0 18px" }}
                onClick={() => onImportLyrics(song)}
              >
                <FileText size={14} />
                {t("practice.lyrics_import")}
              </button>
            </div>
          </div>
        ) : (
          <div className="lyrics-scroll-wrap">
            <div
              ref={lyricsScrollRef}
              className="lyrics-scroll"
              onWheel={pauseFollowForManualScroll}
              onTouchMove={pauseFollowForManualScroll}
              onScroll={() => {
                if (!programmaticScrollRef.current) {
                  pauseFollowForManualScroll();
                }
              }}
            >
              <div className="lyrics-inner">
                {lines.map((line, idx) => {
                  const isCurrent = idx === currentLineIdx;
                  const isAdjacent =
                    currentLineIdx >= 0 && Math.abs(idx - currentLineIdx) === 1;
                  const lo =
                    linePickAnchor !== null
                      ? Math.min(linePickAnchor, linePickEnd ?? linePickAnchor)
                      : null;
                  const hi =
                    linePickAnchor !== null
                      ? Math.max(linePickAnchor, linePickEnd ?? linePickAnchor)
                      : null;
                  const isRange = lo !== null && hi !== null && idx >= lo && idx <= hi;
                  const inActiveLoop = isLineInActiveLoop(line.time);
                  const tokens = preferences.showRomaji
                    ? lineRomajiTokens(romaji, line.text)
                    : null;
                  const subline =
                    preferences.showRomaji && !tokens ? lineRomajiSubtext(romaji, line.text) : null;

                  const tierClass =
                    line.time === null
                      ? "plain"
                      : isCurrent || isRange
                        ? "active"
                        : isAdjacent
                          ? "adjacent"
                          : "far";

                  return (
                    <div
                      key={idx}
                      ref={(el) => {
                        lineRefs.current[idx] = el;
                      }}
                      className={`lyric-line ${tierClass} ${isRange ? "range-selected" : ""} ${line.time !== null ? "timed" : ""}`}
                      onClick={() => {
                        if (linePickMode) {
                          handleLineSelectionTap(idx);
                          return;
                        }
                        if (line.time !== null) {
                          onSeek(lineSeekFrame(line.time, offsetMs, rate, totalFrames));
                        }
                      }}
                      onContextMenu={(e) => {
                        if (line.time === null) return;
                        e.preventDefault();
                        const x = Math.min(window.innerWidth - 200, Math.max(12, e.clientX));
                        const y = Math.min(window.innerHeight - 140, Math.max(12, e.clientY));
                        setLyricCtxMenu({ idx, x, y });
                      }}
                    >
                      <span
                        className={`lyric-loop-bar ${inActiveLoop || isRange ? "visible" : ""}`}
                      />
                      <div className="lyric-line-body">
                        {tokens ? (
                          <div className="lyric-tokens">
                            {tokens.map((tok, tIdx) => (
                              <span key={tIdx} className="lyric-token">
                                <span className="lyric-token-surface">{tok.surface}</span>
                                {tok.reading && (
                                  <span className="lyric-token-reading">{tok.reading}</span>
                                )}
                              </span>
                            ))}
                          </div>
                        ) : (
                          <>
                            <div className="lyric-line-main">{line.text}</div>
                            {subline && <div className="lyric-romaji-sub">{subline}</div>}
                          </>
                        )}
                      </div>
                    </div>
                  );
                })}
              </div>
            </div>
            <div className="lyrics-fade-top" />
            <div className="lyrics-fade-bottom" />
          </div>
        )}

        {userScrolledAway && hasTimedLyrics && (
          <button
            type="button"
            className="back-to-current-pill"
            onClick={() => {
              if (scrollResumeTimerRef.current) {
                window.clearTimeout(scrollResumeTimerRef.current);
                scrollResumeTimerRef.current = null;
              }
              setUserScrolledAway(false);
            }}
          >
            {t("practice.back_to_current")}
          </button>
        )}

        {lyricCtxMenu && lines[lyricCtxMenu.idx]?.time !== null && (
          <div
            className="popover-panel"
            style={{
              position: "fixed",
              left: lyricCtxMenu.x,
              top: lyricCtxMenu.y,
              width: 192,
              padding: 8,
              zIndex: 80,
            }}
            onMouseDown={(e) => e.stopPropagation()}
          >
            <div className="menu-list" style={{ padding: 0, minWidth: 0 }}>
              <button
                type="button"
                className="menu-item"
                onClick={() => {
                  const tMs = lines[lyricCtxMenu.idx]?.time;
                  setLyricCtxMenu(null);
                  if (tMs !== null && tMs !== undefined) {
                    onSeek(lineSeekFrame(tMs, offsetMs, rate, totalFrames));
                    if (!playback.playing && !playback.waiting) {
                      onTogglePlay();
                    }
                  }
                }}
              >
                <Play size={13} />
                {t("lyric.menu_play_from")}
              </button>
              <button
                type="button"
                className="menu-item"
                onClick={() => {
                  const idx = lyricCtxMenu.idx;
                  setLyricCtxMenu(null);
                  applyLineRange(idx, idx);
                }}
              >
                <Repeat1 size={13} />
                {t("lyric.menu_loop_line")}
              </button>
              <button
                type="button"
                className="menu-item"
                onClick={() => {
                  const idx = lyricCtxMenu.idx;
                  setLyricCtxMenu(null);
                  setLinePickMode(true);
                  setLinePickAnchor(idx);
                  setLinePickEnd(idx);
                }}
              >
                <TextSelect size={13} />
                {t("lyric.menu_start_range")}
              </button>
            </div>
          </div>
        )}
      </section>

      {/* Bottom Floating Cockpit Card (macOS parity) */}
      <footer className="cockpit-card">
        {/* Integrated Draggable Timeline */}
        <div className="timeline-section">
          <div
            className={`timeline-bar ${scrubFrame !== null ? "scrubbing" : ""}`}
            role="slider"
            aria-valuemin={0}
            aria-valuemax={totalFrames}
            aria-valuenow={displayFrame}
            onPointerDown={(e) => {
              if (e.button !== 0) return;
              e.currentTarget.setPointerCapture(e.pointerId);
              setScrubFrame(clientXToFrame(e.currentTarget, e.clientX));
            }}
            onPointerMove={(e) => {
              if (scrubFrame === null) return;
              setScrubFrame(clientXToFrame(e.currentTarget, e.clientX));
            }}
            onPointerUp={(e) => {
              if (scrubFrame === null) return;
              const finalFrame = clientXToFrame(e.currentTarget, e.clientX);
              setScrubFrame(null);
              if (e.currentTarget.hasPointerCapture(e.pointerId)) {
                e.currentTarget.releasePointerCapture(e.pointerId);
              }
              onSeek(finalFrame);
            }}
            onPointerCancel={() => setScrubFrame(null)}
          >
            <div className="timeline-track">
              {abLeftPct !== null && abRightPct !== null && abRightPct > abLeftPct && (
                <div
                  className={`timeline-ab-range ${practice.enabled ? "" : "inactive"}`}
                  style={{ left: `${abLeftPct}%`, width: `${abRightPct - abLeftPct}%` }}
                />
              )}
              <div className="timeline-progress" style={{ width: `${progressPct}%` }} />
              {abLeftPct !== null && (
                <div
                  className={`timeline-marker ${practice.enabled ? "" : "inactive"}`}
                  style={{ left: `${abLeftPct}%` }}
                />
              )}
              {abRightPct !== null && (
                <div
                  className={`timeline-marker ${practice.enabled ? "" : "inactive"}`}
                  style={{ left: `${abRightPct}%` }}
                />
              )}
              <div className="timeline-thumb" style={{ left: `${progressPct}%` }} />
            </div>
          </div>

          <div className="timeline-readouts tabular">
            <span style={{ color: "var(--muted)" }}>{formatTimePrecise(displayFrame, rate)}</span>
            <span
              style={{
                fontWeight: 700,
                color: practice.enabled ? "var(--primary)" : "var(--muted)",
              }}
            >
              {loopTimelineStatusText || ""}
            </span>
            <span style={{ color: "var(--muted)" }}>{formatTimePrecise(totalFrames, rate)}</span>
          </div>
        </div>

        {/* Balanced 3-zone Cockpit Controls Row (Left: Tuning | Center: 5 Transport Keys | Right: Split Mix + Loop) */}
        <div className="cockpit-controls-row">
          {/* Left Zone: Pitch & Speed Pill */}
          <div className="cockpit-left">
            <div className="popover-anchor">
              <button
                type="button"
                className={`capsule-btn ${tuningChanged ? "tint" : ""}`}
                style={{ height: 34, padding: "0 12px", fontSize: 12 }}
                onClick={() => setTool((cur) => (cur === "tuning" ? null : "tuning"))}
              >
                <SlidersHorizontal size={12.5} />
                <span className="tabular">{tuningPillLabel}</span>
              </button>

              <Popover
                open={tool === "tuning"}
                onClose={() => setTool(null)}
                placement="top-left"
                width={344}
              >
                <div style={{ display: "flex", flexDirection: "column", gap: 14 }}>
                  <div style={{ display: "flex", alignItems: "center", gap: 8 }}>
                    <strong style={{ fontSize: 17, flex: 1 }}>{t("tuning.title")}</strong>
                    <button
                      type="button"
                      className="tonal-icon-circle"
                      style={{ width: 32, height: 32 }}
                      onClick={onTogglePlay}
                    >
                      {playback.playing || playback.waiting ? (
                        <Pause size={13} />
                      ) : (
                        <Play size={13} style={{ marginLeft: 1 }} />
                      )}
                    </button>
                    <button
                      type="button"
                      className="capsule-btn tint"
                      style={{ height: 30, padding: "0 12px", fontSize: 12.5 }}
                      onClick={() => {
                        onSetPitch(0);
                        onSetSpeed(1.0);
                      }}
                    >
                      {t("common.reset")}
                    </button>
                  </div>

                  {/* Pitch Card */}
                  <div className="morandi-card" style={{ padding: 14, background: "var(--surface-variant)", border: "none", borderRadius: 18 }}>
                    <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center" }}>
                      <span style={{ fontSize: 13, color: "var(--secondary)" }}>{t("tuning.pitch")}</span>
                      <span
                        className="tabular"
                        style={{
                          fontSize: 15.5,
                          fontWeight: 700,
                          color: pitchInt === 0 ? "var(--ink)" : "var(--primary)",
                        }}
                      >
                        {pitchInt === 0
                          ? t("pitch.original")
                          : pitchInt > 0
                            ? t("pitch.up_full", { n: pitchInt })
                            : t("pitch.down_full", { n: Math.abs(pitchInt) })}
                      </span>
                    </div>
                    <div style={{ display: "grid", gridTemplateColumns: "repeat(3, 1fr)", gap: 8 }}>
                      <button
                        type="button"
                        className="popover-segment-btn"
                        disabled={pitchInt <= -6}
                        onClick={() => onSetPitch(Math.max(-6, pitchInt - 1))}
                      >
                        <Minus size={13} /> 1
                      </button>
                      <button
                        type="button"
                        className={`popover-segment-btn ${pitchInt === 0 ? "selected" : ""}`}
                        onClick={() => onSetPitch(0)}
                      >
                        {t("pitch.original")}
                      </button>
                      <button
                        type="button"
                        className="popover-segment-btn"
                        disabled={pitchInt >= 6}
                        onClick={() => onSetPitch(Math.min(6, pitchInt + 1))}
                      >
                        <Plus size={13} /> 1
                      </button>
                    </div>
                  </div>

                  {/* Speed Card */}
                  <div className="morandi-card" style={{ padding: 14, background: "var(--surface-variant)", border: "none", borderRadius: 18 }}>
                    <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center" }}>
                      <span style={{ fontSize: 13, color: "var(--secondary)" }}>{t("tuning.speed")}</span>
                      <span
                        className="tabular"
                        style={{
                          fontSize: 15.5,
                          fontWeight: 700,
                          color: Math.abs(practice.speed - 1.0) < 0.005 ? "var(--ink)" : "var(--primary)",
                        }}
                      >
                        {practice.speed.toFixed(2)}×
                      </span>
                    </div>
                    <input
                      type="range"
                      min={0.5}
                      max={1.25}
                      step={0.01}
                      className="morandi-slider"
                      value={practice.speed}
                      onChange={(e) => onSetSpeed(Number(e.target.value))}
                    />
                    <div style={{ display: "grid", gridTemplateColumns: "repeat(5, 1fr)", gap: 6 }}>
                      {SPEED_PRESETS.map((sp) => (
                        <button
                          key={sp}
                          type="button"
                          className={`popover-chip ${Math.abs(practice.speed - sp) < 0.005 ? "selected" : ""}`}
                          onClick={() => onSetSpeed(sp)}
                        >
                          {sp.toFixed(2)}×
                        </button>
                      ))}
                    </div>
                  </div>
                </div>
              </Popover>
            </div>
          </div>

          {/* Center Zone: 5 Symmetric Transport Controls (Prev | Replay | Play/Pause | Loop Toggle | Next) */}
          <div className="cockpit-center">
            <button
              type="button"
              className="tonal-icon-circle"
              style={{ width: 34, height: 34 }}
              disabled={!playback.canSkipTracks}
              title={t("practice.prev_track")}
              aria-label={t("practice.prev_track")}
              onClick={() => onSkipTrack(-1)}
            >
              <SkipBack size={14} />
            </button>
            <button
              type="button"
              className="tonal-icon-circle"
              style={{ width: 36, height: 36 }}
              title={t("practice.replay")}
              aria-label={t("practice.replay")}
              onClick={onReplay}
            >
              <RotateCcw size={15} />
            </button>
            <button
              type="button"
              className="cockpit-play-btn"
              title={playback.playing || playback.waiting ? t("practice.pause") : t("practice.play")}
              aria-label={
                playback.playing || playback.waiting ? t("practice.pause") : t("practice.play")
              }
              onClick={onTogglePlay}
            >
              {playback.playing || playback.waiting ? (
                <Pause size={18} />
              ) : (
                <Play size={18} style={{ marginLeft: 2 }} />
              )}
            </button>
            <button
              type="button"
              className={`tonal-icon-circle ${practice.enabled ? "active" : ""}`}
              style={{ width: 36, height: 36 }}
              title={
                practice.enabled ? t("practice.loop_toggle_on") : t("practice.loop_toggle_off")
              }
              aria-label={
                practice.enabled ? t("practice.loop_toggle_on") : t("practice.loop_toggle_off")
              }
              onClick={() => {
                if (
                  practice.enabled ||
                  (practice.b > practice.a &&
                    isValidLoopRange(practice.a, practice.b, rate, totalFrames))
                ) {
                  onToggleLoop();
                } else {
                  setTool("loop");
                }
              }}
            >
              <Repeat size={15} />
            </button>
            <button
              type="button"
              className="tonal-icon-circle"
              style={{ width: 34, height: 34 }}
              disabled={!playback.canSkipTracks}
              title={t("practice.next_track")}
              aria-label={t("practice.next_track")}
              onClick={() => onSkipTrack(1)}
            >
              <SkipForward size={14} />
            </button>
          </div>

          {/* Right Zone: Split Vocal Mix Pill + A-B Loop Pill */}
          <div className="cockpit-right">
            {/* Split Vocal Mix Pill & Popover */}
            <div className="popover-anchor">
              <div className={`split-mix-pill ${mixPillVariant}`}>
                <button
                  type="button"
                  className="split-mix-left tabular"
                  onClick={() => {
                    if (!playback.hasAccompaniment) {
                      setTool((cur) => (cur === "mix" ? null : "mix"));
                      return;
                    }
                    const { mix, vocalSolo } = practice;
                    if (vocalSolo || mix <= 0.01) {
                      onSetVocalSolo(false);
                      onSetMix(Math.max(0.05, Math.min(0.95, 1 - preferences.halfMic)));
                    } else if (mix < 0.99) {
                      onSetVocalSolo(false);
                      onSetMix(1.0);
                    } else {
                      onSetVocalSolo(false);
                      onSetMix(0.0);
                    }
                  }}
                >
                  {mixPillLabel}
                </button>
                <span className="split-mix-divider" />
                <button
                  type="button"
                  className="split-mix-right"
                  aria-label={t("mix.title")}
                  onClick={() => setTool((cur) => (cur === "mix" ? null : "mix"))}
                >
                  <Sliders size={12.5} />
                </button>
              </div>

              <Popover
                open={tool === "mix"}
                onClose={() => setTool(null)}
                placement="top-right"
                width={376}
              >
                <div style={{ display: "flex", flexDirection: "column", gap: 14 }}>
                  <div style={{ display: "flex", alignItems: "center", justifyContent: "space-between" }}>
                    <strong style={{ fontSize: 17 }}>{t("mix.title")}</strong>
                    <button
                      type="button"
                      className="tonal-icon-circle"
                      style={{ width: 32, height: 32 }}
                      onClick={onTogglePlay}
                    >
                      {playback.playing || playback.waiting ? (
                        <Pause size={13} />
                      ) : (
                        <Play size={13} style={{ marginLeft: 1 }} />
                      )}
                    </button>
                  </div>

                  {mixState.banner.kind !== "none" && (
                    <div
                      style={{
                        padding: 12,
                        borderRadius: 16,
                        background: "var(--surface-variant)",
                        display: "flex",
                        flexDirection: "column",
                        gap: 8,
                      }}
                    >
                      {mixState.banner.kind === "generating" && (
                        <>
                          <div style={{ fontSize: 13.5, fontWeight: 700 }} className="tabular">
                            {t("mix.banner_generating_title", { pct: mixState.banner.progressPct })}
                          </div>
                          <div style={{ fontSize: 12, color: "var(--secondary)" }}>
                            {t("mix.banner_generating_desc")}
                          </div>
                          <div style={{ height: 5, borderRadius: 999, background: "var(--surface)", overflow: "hidden" }}>
                            <div
                              style={{
                                width: `${mixState.banner.progressPct}%`,
                                height: "100%",
                                background: "var(--primary)",
                              }}
                            />
                          </div>
                          <button
                            type="button"
                            className="capsule-btn"
                            onClick={() => onCancelAccompaniment(song.id)}
                          >
                            {t("common.cancel")}
                          </button>
                        </>
                      )}

                      {mixState.banner.kind === "noModel" && (
                        <>
                          <div style={{ fontSize: 13.5, fontWeight: 700 }}>
                            {t("mix.banner_no_model_title")}
                          </div>
                          <div style={{ fontSize: 12, color: "var(--secondary)", lineHeight: 1.45 }}>
                            {t("mix.banner_no_model_desc")}
                          </div>
                          <div style={{ display: "flex", gap: 8 }}>
                            <button
                              type="button"
                              className="capsule-btn prominent"
                              style={{ flex: 1 }}
                              onClick={() => {
                                setTool(null);
                                onOpenModelDownloadSettings();
                              }}
                            >
                              {t("action.go_download_model")}
                            </button>
                            <button
                              type="button"
                              className="capsule-btn"
                              style={{ flex: 1 }}
                              onClick={() => {
                                setTool(null);
                                onImportAccompaniment(song);
                              }}
                            >
                              {t("action.import_accomp")}
                            </button>
                          </div>
                        </>
                      )}

                      {mixState.banner.kind === "noAccompaniment" && (
                        <>
                          <div style={{ fontSize: 13.5, fontWeight: 700 }}>
                            {t("mix.banner_no_accomp_title")}
                          </div>
                          <div style={{ fontSize: 12, color: "var(--secondary)", lineHeight: 1.45 }}>
                            {t("mix.banner_no_accomp_desc")}
                          </div>
                          <div style={{ display: "flex", gap: 8 }}>
                            <button
                              type="button"
                              className="capsule-btn prominent"
                              style={{ flex: 1 }}
                              onClick={() => onGenerateAccompaniment(song)}
                            >
                              {t("action.generate_accomp")}
                            </button>
                            <button
                              type="button"
                              className="capsule-btn"
                              style={{ flex: 1 }}
                              onClick={() => {
                                setTool(null);
                                onImportAccompaniment(song);
                              }}
                            >
                              {t("action.import_accomp")}
                            </button>
                          </div>
                        </>
                      )}
                    </div>
                  )}

                  <SegmentedPillControl
                    value={mixState.selectedMode}
                    ariaLabel={t("mix.title")}
                    primaryIndicator
                    options={[
                      { value: "original", label: t("mix.mode_original") },
                      { value: "half", label: t("mix.mode_half"), disabled: mixState.controlsDisabled },
                      { value: "pure", label: t("mix.mode_pure"), disabled: mixState.controlsDisabled },
                      {
                        value: "vocalSolo",
                        label: t("mix.vocal_solo"),
                        disabled: mixState.controlsDisabled,
                      },
                    ]}
                    onChange={(mode) => {
                      if (mode === "original") {
                        onSetVocalSolo(false);
                        onSetMix(0);
                      } else if (!mixState.controlsDisabled) {
                        if (mode === "vocalSolo") {
                          onSetVocalSolo(true);
                        } else if (mode === "pure") {
                          onSetVocalSolo(false);
                          onSetMix(1);
                        } else {
                          onSetVocalSolo(false);
                          onSetMix(Math.max(0.05, Math.min(0.95, 1 - preferences.halfMic)));
                        }
                      }
                    }}
                  />

                  <div
                    style={{
                      padding: 14,
                      borderRadius: 18,
                      background: "var(--surface-variant)",
                      opacity: mixState.controlsDisabled ? 0.42 : practice.vocalSolo ? 0.55 : 1,
                      display: "flex",
                      flexDirection: "column",
                      gap: 8,
                    }}
                  >
                    <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center" }}>
                      <span style={{ fontSize: 13, color: "var(--secondary)" }}>{t("mix.level")}</span>
                      <span
                        className="tabular"
                        style={{
                          fontSize: 14.5,
                          fontWeight: 700,
                          color: !practice.vocalSolo && vocalPercent === 100 ? "var(--ink)" : "var(--primary)",
                        }}
                      >
                        {mixReadoutText}
                      </span>
                    </div>
                    <input
                      type="range"
                      min={0}
                      max={100}
                      step={1}
                      className="morandi-slider"
                      disabled={mixState.controlsDisabled || practice.vocalSolo}
                      value={vocalPercent}
                      onChange={(e) => {
                        if (mixState.controlsDisabled) return;
                        const pct = Number(e.target.value);
                        if (pct > 0 && pct < 100) {
                          onUpdatePrefs({ halfMic: pct / 100 });
                        }
                        onSetMix(1 - pct / 100);
                      }}
                    />
                    <div style={{ display: "flex", justifyContent: "space-between", fontSize: 11, color: "var(--muted)" }}>
                      <span>{t("mix.end_pure")}</span>
                      <span>{t("mix.end_original")}</span>
                    </div>
                    <div style={{ display: "grid", gridTemplateColumns: "repeat(5, 1fr)", gap: 6, paddingTop: 4 }}>
                      {MIX_PRESETS.map((pct) => {
                        const selectedPreset =
                          !mixState.controlsDisabled && !practice.vocalSolo && vocalPercent === pct;
                        return (
                          <button
                            key={pct}
                            type="button"
                            disabled={mixState.controlsDisabled}
                            className={`popover-chip ${selectedPreset ? "selected" : ""}`}
                            onClick={() => {
                              if (mixState.controlsDisabled) return;
                              onSetVocalSolo(false);
                              if (pct > 0 && pct < 100) {
                                onUpdatePrefs({ halfMic: pct / 100 });
                              }
                              onSetMix(1 - pct / 100);
                            }}
                          >
                            {pct}%
                          </button>
                        );
                      })}
                    </div>
                  </div>
                </div>
              </Popover>
            </div>

            {/* A-B Loop Sheet Pill */}
            <div className="popover-anchor">
              <button
                type="button"
                className={`capsule-btn ${practice.enabled ? "tint" : ""}`}
                style={{ height: 34, padding: "0 13px", fontSize: 12 }}
                onClick={() => setTool((cur) => (cur === "loop" ? null : "loop"))}
              >
                <Repeat1 size={12.5} />
                <span>
                  {practice.enabled ? t("practice.loop_btn_active") : t("practice.loop_btn_idle")}
                </span>
              </button>

              <Popover
                open={tool === "loop"}
                onClose={() => setTool(null)}
                placement="top-right"
                width={416}
              >
                <div style={{ display: "flex", flexDirection: "column", gap: 12 }}>
                  <div style={{ display: "flex", alignItems: "center", justifyContent: "space-between" }}>
                    <strong style={{ fontSize: 17 }}>{t("loop.title")}</strong>
                    <button
                      type="button"
                      className="tonal-icon-circle"
                      style={{ width: 32, height: 32 }}
                      onClick={onTogglePlay}
                    >
                      {playback.playing || playback.waiting ? (
                        <Pause size={13} />
                      ) : (
                        <Play size={13} style={{ marginLeft: 1 }} />
                      )}
                    </button>
                  </div>

                  <div style={{ display: "grid", gridTemplateColumns: "1fr 1fr", gap: 10 }}>
                    {[
                      { label: t("loop.start_a"), value: activeLoopA, isStart: true },
                      { label: t("loop.end_b"), value: activeLoopB, isStart: false },
                    ].map((pt) => (
                      <div
                        key={pt.label}
                        className="morandi-card"
                        style={{
                          padding: 12,
                          gap: 8,
                          background: "var(--surface-variant)",
                          border: "none",
                          borderRadius: 16,
                        }}
                      >
                        <span style={{ fontSize: 11.5, fontWeight: 700, color: "var(--primary)" }}>
                          {pt.label}
                        </span>
                        <span
                          className="tabular"
                          style={{
                            fontSize: 17,
                            fontWeight: 700,
                            color: pt.value !== null ? "var(--ink)" : "var(--muted)",
                          }}
                        >
                          {pt.value !== null ? formatTimePrecise(pt.value, rate) : t("loop.unset")}
                        </span>
                        <button
                          type="button"
                          className="popover-chip"
                          onClick={() => {
                            const livePos = playback.practice.position;
                            if (pt.isStart) {
                              setDraftA(livePos);
                              if (
                                activeLoopB !== null &&
                                isValidLoopRange(livePos, activeLoopB, rate, totalFrames)
                              ) {
                                onUpdateLoopMarkers(livePos, activeLoopB);
                              }
                            } else {
                              setDraftB(livePos);
                              if (
                                activeLoopA !== null &&
                                isValidLoopRange(activeLoopA, livePos, rate, totalFrames)
                              ) {
                                onUpdateLoopMarkers(activeLoopA, livePos);
                              }
                            }
                          }}
                        >
                          {t("loop.set_here")}
                        </button>
                        <div style={{ display: "grid", gridTemplateColumns: "1fr 1fr", gap: 6 }}>
                          <button
                            type="button"
                            className="popover-chip"
                            onClick={() => adjustLoopMark(pt.isStart, -1)}
                          >
                            −0.05s
                          </button>
                          <button
                            type="button"
                            className="popover-chip"
                            onClick={() => adjustLoopMark(pt.isStart, 1)}
                          >
                            +0.05s
                          </button>
                        </div>
                      </div>
                    ))}
                  </div>

                  <div
                    style={{
                      fontSize: 12,
                      color:
                        loopBoundsValid || activeLoopA === null || activeLoopB === null
                          ? "var(--secondary)"
                          : "var(--danger)",
                    }}
                  >
                    {activeLoopA === null && activeLoopB === null
                      ? t("loop.hint_empty")
                      : activeLoopA !== null && activeLoopB === null
                        ? t("loop.hint_need_b")
                        : activeLoopA === null && activeLoopB !== null
                          ? t("loop.hint_need_a")
                          : !loopBoundsValid
                            ? t("loop.hint_invalid")
                            : t("loop.hint_span", {
                                sec: ((activeLoopB! - activeLoopA!) / rate).toFixed(2),
                              })}
                  </div>

                  {hasTimedLyrics && (
                    <div style={{ display: "flex", gap: 8 }}>
                      <button
                        type="button"
                        className="capsule-btn"
                        style={{ height: 34, fontSize: 12.5 }}
                        disabled={currentLineIdx < 0}
                        onClick={handleLoopCurrentLine}
                      >
                        {t("loop.current_line")}
                      </button>
                      <button
                        type="button"
                        className="capsule-btn"
                        style={{ height: 34, fontSize: 12.5 }}
                        onClick={() => {
                          setTool(null);
                          setLinePickMode(true);
                          setLinePickAnchor(null);
                          setLinePickEnd(null);
                        }}
                      >
                        {t("loop.pick_lines")}
                      </button>
                    </div>
                  )}

                  {/* Lead / Gap / Rounds Card */}
                  <div
                    className="morandi-card"
                    style={{
                      padding: 13,
                      gap: 8,
                      background: "var(--surface-variant)",
                      border: "none",
                      borderRadius: 18,
                    }}
                  >
                    <div style={{ fontSize: 12, color: "var(--secondary)" }}>{t("loop.lead")}</div>
                    <div style={{ display: "grid", gridTemplateColumns: "repeat(5, 1fr)", gap: 6 }}>
                      {LEAD_OPTIONS.map((v) => (
                        <button
                          key={v}
                          type="button"
                          className={`popover-chip ${Math.abs(practice.lead - v) < 0.05 ? "selected" : ""}`}
                          onClick={() =>
                            onConfigureLoop(v, practice.gap, practice.rounds || null)
                          }
                        >
                          {Number.isInteger(v) ? `${v}s` : `${v.toFixed(1)}s`}
                        </button>
                      ))}
                    </div>

                    <div style={{ fontSize: 12, color: "var(--secondary)", paddingTop: 2 }}>
                      {t("loop.gap")}
                    </div>
                    <div style={{ display: "grid", gridTemplateColumns: "repeat(5, 1fr)", gap: 6 }}>
                      {GAP_OPTIONS.map((v) => (
                        <button
                          key={v}
                          type="button"
                          className={`popover-chip ${Math.abs(practice.gap - v) < 0.05 ? "selected" : ""}`}
                          onClick={() =>
                            onConfigureLoop(practice.lead, v, practice.rounds || null)
                          }
                        >
                          {v}s
                        </button>
                      ))}
                    </div>

                    <div
                      style={{
                        display: "flex",
                        justifyContent: "space-between",
                        alignItems: "center",
                        paddingTop: 2,
                      }}
                    >
                      <span style={{ fontSize: 12, color: "var(--secondary)" }}>
                        {t("loop.rounds")}
                      </span>
                      <span
                        className="tabular"
                        style={{ fontSize: 12.5, fontWeight: 700, color: "var(--primary)" }}
                      >
                        {practice.rounds === 0
                          ? t("loop.rounds_infinite")
                          : t("loop.rounds_fmt", { n: practice.rounds })}
                      </span>
                    </div>
                    <div style={{ display: "flex", gap: 6 }}>
                      {[0, 3, 5, 10].map((r) => (
                        <button
                          key={r}
                          type="button"
                          className={`popover-chip ${practice.rounds === r ? "selected" : ""}`}
                          style={{ flex: 1 }}
                          onClick={() =>
                            onConfigureLoop(practice.lead, practice.gap, r === 0 ? null : r)
                          }
                        >
                          {r === 0 ? "∞" : t("loop.rounds_short_fmt", { n: r })}
                        </button>
                      ))}
                      <button
                        type="button"
                        className="popover-chip"
                        style={{ width: 34, flex: "none" }}
                        onClick={() => {
                          const next = Math.max(0, practice.rounds - 1);
                          onConfigureLoop(practice.lead, practice.gap, next === 0 ? null : next);
                        }}
                      >
                        −
                      </button>
                      <button
                        type="button"
                        className="popover-chip"
                        style={{ width: 34, flex: "none" }}
                        onClick={() => {
                          const next = Math.min(99, practice.rounds + 1);
                          onConfigureLoop(practice.lead, practice.gap, next);
                        }}
                      >
                        +
                      </button>
                    </div>
                  </div>

                  <button
                    type="button"
                    className={`capsule-btn ${practice.enabled ? "danger" : "prominent"}`}
                    style={{ height: 40, width: "100%", fontSize: 13.5 }}
                    disabled={!practice.enabled && !loopBoundsValid}
                    onClick={() => {
                      if (practice.enabled) {
                        onDisableLoop();
                        setTool(null);
                      } else if (activeLoopA !== null && activeLoopB !== null && loopBoundsValid) {
                        onSetLoopRange(activeLoopA, activeLoopB);
                        setTool(null);
                      }
                    }}
                  >
                    {t(practice.enabled ? "loop.exit" : "loop.start")}
                  </button>
                </div>
              </Popover>
            </div>
          </div>
        </div>
      </footer>
    </main>
  );
}
