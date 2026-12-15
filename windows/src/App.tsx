import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import {
  api,
  pickAccompanimentFileDialog,
  pickImportFilesDialog,
  pickImportFolderDialog,
  pickLyricsFileDialog,
  subscribeAppEvents,
} from "./api/client";
import { ConfirmModal } from "./components/ConfirmModal";
import { EditSongModal } from "./components/EditSongModal";
import { ImportPreviewModal } from "./components/ImportPreviewModal";
import { LibrarySidebar } from "./components/LibrarySidebar";
import { ToastPill } from "./components/MorandiControls";
import { PairingModal } from "./components/PairingModal";
import { PracticeView } from "./components/PracticeView";
import { SettingsModal } from "./components/SettingsModal";
import { resolveLocale, translate, type TranslationKey } from "./i18n";
import { applyPaletteToDocument, resolveDarkMode, resolvePalette } from "./theme/palette";
import type {
  BootstrapState,
  ImportCandidate,
  ImportCheck,
  ImportResult,
  Song,
  ToastPayload,
} from "./types/models";
import { resolveShortcutAction } from "./utils/practice";

export default function App() {
  const [state, setState] = useState<BootstrapState | null>(null);
  const [systemDark, setSystemDark] = useState<boolean>(() =>
    typeof window !== "undefined" && window.matchMedia
      ? window.matchMedia("(prefers-color-scheme: dark)").matches
      : false,
  );
  const [settingsOpen, setSettingsOpen] = useState(false);
  const [settingsScrollToModels, setSettingsScrollToModels] = useState(false);
  const [pairingOpen, setPairingOpen] = useState(false);
  const [editingSong, setEditingSong] = useState<Song | null>(null);
  const [deletingSong, setDeletingSong] = useState<Song | null>(null);
  const [deletingLyricsSong, setDeletingLyricsSong] = useState<Song | null>(null);
  const [importPreview, setImportPreview] = useState<{ check: ImportCheck; title?: string | null } | null>(null);
  const [importBanner, setImportBanner] = useState<ImportResult | null>(null);
  const [lyricsConflict, setLyricsConflict] = useState<{ songId: string; path: string } | null>(null);
  const [toast, setToast] = useState<{ text: string; tone: string } | null>(null);
  const toastTimerRef = useRef<number | null>(null);

  const locale = resolveLocale(state?.preferences.language);
  const t = useCallback(
    (key: TranslationKey, params?: Record<string, string | number>) => translate(locale, key, params),
    [locale],
  );

  const showToast = useCallback(
    (text: string, tone = "info") => {
      setToast({ text, tone });
      if (toastTimerRef.current) {
        window.clearTimeout(toastTimerRef.current);
      }
      toastTimerRef.current = window.setTimeout(() => {
        setToast(null);
      }, 2600);
    },
    [],
  );

  // Track OS dark mode changes
  useEffect(() => {
    if (typeof window === "undefined" || !window.matchMedia) return;
    const mq = window.matchMedia("(prefers-color-scheme: dark)");
    const listener = (e: MediaQueryListEvent) => setSystemDark(e.matches);
    mq.addEventListener("change", listener);
    return () => mq.removeEventListener("change", listener);
  }, []);

  // Apply Morandi theme CSS variables
  useEffect(() => {
    const dark = resolveDarkMode(state?.preferences.appearance ?? "system", systemDark);
    const pal = resolvePalette(state?.preferences.theme ?? "forest", dark);
    applyPaletteToDocument(pal);
  }, [state?.preferences.appearance, state?.preferences.theme, systemDark]);

  // Initial bootstrap + Tauri event subscription
  useEffect(() => {
    let mounted = true;
    let cleanup: (() => void) | null = null;

    api
      .getBootstrapState()
      .then((boot) => {
        if (mounted) setState(boot);
      })
      .catch((err) => {
        console.error("Failed to bootstrap state:", err);
      });

    subscribeAppEvents({
      onPlayback: (playback) =>
        setState((prev) => (prev ? { ...prev, playback } : prev)),
      onLibrary: ({ songs, storage }) =>
        setState((prev) => (prev ? { ...prev, songs, storage } : prev)),
      onModels: (models) =>
        setState((prev) => (prev ? { ...prev, models } : prev)),
      onAccompaniment: (accompaniment) =>
        setState((prev) => (prev ? { ...prev, accompaniment } : prev)),
      onPairing: (pairing) =>
        setState((prev) => (prev ? { ...prev, pairing } : prev)),
      onPreferences: (preferences) =>
        setState((prev) => (prev ? { ...prev, preferences } : prev)),
      onUpdater: (updater) =>
        setState((prev) => (prev ? { ...prev, updater } : prev)),
      onRomaji: ({ songId, romaji }) =>
        setState((prev) =>
          prev && prev.playback.songId === songId ? { ...prev, activeRomaji: romaji } : prev,
        ),
      onDroppedImportCheck: (check) => setImportPreview({ check, title: null }),
      onToast: (payload: ToastPayload) => {
        const key = payload.key as TranslationKey | undefined;
        const msg = key ? translate(locale, key, payload.params) : payload.message || "";
        if (msg) showToast(msg, payload.tone);
      },
    }).then((unlisten) => {
      if (mounted) cleanup = unlisten;
      else unlisten();
    });

    return () => {
      mounted = false;
      cleanup?.();
    };
  }, [locale, showToast]);

  const activeSong = useMemo(() => {
    if (!state?.playback.songId) return null;
    return state.songs.find((s) => s.id === state.playback.songId) ?? null;
  }, [state?.songs, state?.playback.songId]);

  const handleImportFiles = useCallback(async () => {
    const paths = await pickImportFilesDialog();
    if (paths.length === 0) return;
    const check = await api.checkImportPaths(paths);
    setImportPreview({ check, title: null });
  }, []);

  const handleImportFolder = useCallback(async () => {
    const folder = await pickImportFolderDialog();
    if (!folder) return;
    const check = await api.checkImportFolder(folder);
    const parts = folder.split(/[\\/]/).filter(Boolean);
    setImportPreview({ check, title: parts[parts.length - 1] ?? folder });
  }, []);

  const handleConfirmImport = useCallback(
    async (candidates: ImportCandidate[]) => {
      setImportPreview(null);
      const res = await api.confirmImport(candidates);
      setImportBanner(res);
    },
    [],
  );

  const handleImportLyrics = useCallback(
    async (song: Song) => {
      const path = await pickLyricsFileDialog();
      if (!path) return;
      try {
        await api.importLyrics(song.id, path, false);
        showToast(t("toast.lyrics_imported"));
      } catch (err) {
        const msg = String(err);
        if (msg.startsWith("LYRICS_CONFLICT:")) {
          setLyricsConflict({ songId: song.id, path });
        } else {
          showToast(msg, "warning");
        }
      }
    },
    [showToast, t],
  );

  const handleImportAccompaniment = useCallback(
    async (song: Song) => {
      const path = await pickAccompanimentFileDialog();
      if (!path) return;
      try {
        await api.importAccompaniment(song.id, path);
        showToast(t("toast.accomp_imported"));
      } catch (err) {
        showToast(String(err), "warning");
      }
    },
    [showToast, t],
  );

  const handleFetchLyricsOrRomaji = useCallback(
    async (song: Song) => {
      showToast(t("lyrics_fetch.loading"));
      const res = await api.fetchOnlineLyrics(song.id);
      const map: Record<string, TranslationKey> = {
        lyricsAndRomajiAdded: "lyrics_fetch.found_both",
        lyricsAdded: "lyrics_fetch.found",
        romajiAdded: "lyrics_fetch.romaji_found",
        notFoundLyrics: "lyrics_fetch.not_found",
        notFoundRomaji: "lyrics_fetch.romaji_not_found",
        networkError: "lyrics_fetch.network_error",
        alreadyComplete: "lyrics_fetch.already_complete",
      };
      const tone = res === "networkError" ? "warning" : "info";
      showToast(t(map[res] ?? "lyrics_fetch.not_found"), tone);
    },
    [showToast, t],
  );

  const handleCycleMixShortcut = useCallback(() => {
    if (!state || !state.playback.hasAccompaniment) {
      showToast(t("mix.banner_no_accomp_title"));
      return;
    }
    const { mix, vocalSolo } = state.playback.practice;
    if (vocalSolo || mix <= 0.01) {
      api.playbackSetVocalSolo(false);
      api.playbackSetMix(Math.max(0.05, Math.min(0.95, 1 - state.preferences.halfMic)));
    } else if (mix < 0.99) {
      api.playbackSetVocalSolo(false);
      api.playbackSetMix(1.0);
    } else {
      api.playbackSetVocalSolo(false);
      api.playbackSetMix(0.0);
    }
  }, [state, showToast, t]);

  // Global macOS-parity keyboard shortcuts
  useEffect(() => {
    const onKeyDown = (e: KeyboardEvent) => {
      const target = e.target as HTMLElement | null;
      const isEditable =
        !!target &&
        (target.tagName === "INPUT" ||
          target.tagName === "TEXTAREA" ||
          target.isContentEditable);
      const action = resolveShortcutAction(e, isEditable);
      if (!action) return;
      e.preventDefault();
      switch (action) {
        case "togglePlay":
          api.playbackToggle();
          break;
        case "replay":
          api.playbackReplay();
          break;
        case "toggleLoop":
          api.playbackToggleLoop().then((ok) => {
            if (!ok) showToast(t("toast.ab_invalid"), "warning");
          });
          break;
        case "prevTrack":
          if (state?.playback.canSkipTracks) {
            api.skipTrack(-1, true);
          } else {
            showToast(t("toast.no_other_track"));
          }
          break;
        case "nextTrack":
          if (state?.playback.canSkipTracks) {
            api.skipTrack(1, true);
          } else {
            showToast(t("toast.no_other_track"));
          }
          break;
        case "cycleMix":
          handleCycleMixShortcut();
          break;
        case "importFiles":
          handleImportFiles();
          break;
        case "importFolder":
          handleImportFolder();
          break;
        case "toggleSidebar":
          if (state) {
            api.updatePreferences({ sidebarVisible: !state.preferences.sidebarVisible });
          }
          break;
        case "openSettings":
          setSettingsScrollToModels(false);
          setSettingsOpen(true);
          break;
        default:
          break;
      }
    };
    window.addEventListener("keydown", onKeyDown);
    return () => window.removeEventListener("keydown", onKeyDown);
  }, [
    state,
    showToast,
    t,
    handleCycleMixShortcut,
    handleImportFiles,
    handleImportFolder,
  ]);

  if (!state) {
    return (
      <div className="app-shell" style={{ alignItems: "center", justifyContent: "center" }}>
        <div style={{ color: "var(--muted)", fontSize: 13.5 }}>Loading…</div>
      </div>
    );
  }

  return (
    <div className="app-shell">
      {state.preferences.sidebarVisible && (
        <LibrarySidebar
          songs={state.songs}
          activeSongId={state.playback.songId}
          isPlaying={state.playback.playing || state.playback.waiting}
          preferences={state.preferences}
          accompaniment={state.accompaniment}
          pairing={state.pairing}
          importBanner={importBanner}
          onDismissImportBanner={() => setImportBanner(null)}
          t={t}
          onSelectSong={(id) => api.selectSong(id, false)}
          onPlaySong={(id) => api.selectSong(id, true)}
          onCollapseSidebar={() => api.updatePreferences({ sidebarVisible: false })}
          onImportFiles={handleImportFiles}
          onImportFolder={handleImportFolder}
          onOpenPairing={() => {
            api.pairingShow().catch((e) => showToast(String(e), "warning"));
            setPairingOpen(true);
          }}
          onOpenSettings={() => {
            setSettingsScrollToModels(false);
            setSettingsOpen(true);
          }}
          onUpdateSort={(sortField, sortDirection) =>
            api.updatePreferences({ sortField, sortDirection })
          }
          onEditSong={(s) => setEditingSong(s)}
          onImportLyrics={handleImportLyrics}
          onDeleteLyrics={(s) => setDeletingLyricsSong(s)}
          onFetchLyricsOrRomaji={handleFetchLyricsOrRomaji}
          onImportAccompaniment={handleImportAccompaniment}
          onGenerateAccompaniment={(s) => {
            api.generateAccompaniment(s.id).catch((e) => showToast(String(e), "warning"));
          }}
          onCancelAccompaniment={(songId) => api.cancelAccompaniment(songId)}
          onDeleteSong={(s) => setDeletingSong(s)}
          onResizeWidth={(sidebarWidth) => {
            setState((prev) =>
              prev ? { ...prev, preferences: { ...prev.preferences, sidebarWidth } } : prev,
            );
            api.updatePreferences({ sidebarWidth });
          }}
        />
      )}

      <PracticeView
        song={activeSong}
        songsEmpty={state.songs.length === 0}
        playback={state.playback}
        romaji={state.activeRomaji}
        preferences={state.preferences}
        models={state.models}
        accompaniment={state.accompaniment}
        t={t}
        onToggleSidebar={() =>
          api.updatePreferences({ sidebarVisible: !state.preferences.sidebarVisible })
        }
        onImportFiles={handleImportFiles}
        onImportFolder={handleImportFolder}
        onTogglePlay={() => api.playbackToggle()}
        onReplay={() => api.playbackReplay()}
        onSeek={(frame) => api.playbackSeek(frame)}
        onSkipTrack={(delta) => api.skipTrack(delta, true)}
        onCycleEndMode={() => api.playbackCycleEndMode()}
        onSetPitch={(semitones) => api.playbackSetPitch(semitones)}
        onSetSpeed={(speed) => api.playbackSetSpeed(speed)}
        onSetMix={(mix) => api.playbackSetMix(mix)}
        onSetVocalSolo={(enabled) => api.playbackSetVocalSolo(enabled)}
        onSetLoopRange={(a, b) => api.playbackSetRange(a, b)}
        onUpdateLoopMarkers={(a, b) => api.playbackUpdateMarkers(a, b)}
        onToggleLoop={() =>
          api.playbackToggleLoop().then((ok) => {
            if (!ok) showToast(t("toast.ab_invalid"), "warning");
          })
        }
        onConfigureLoop={(preRoll, gap, repeats) =>
          api.playbackConfigureLoop(preRoll, gap, repeats)
        }
        onDisableLoop={() => api.playbackDisableLoop()}
        onUpdatePrefs={(patch) => api.updatePreferences(patch)}
        onEditSong={(s) => setEditingSong(s)}
        onImportLyrics={handleImportLyrics}
        onDeleteLyrics={(s) => setDeletingLyricsSong(s)}
        onChangeLyricsOffset={(songId, deltaMs) => api.changeLyricsOffset(songId, deltaMs)}
        onFetchLyricsOrRomaji={handleFetchLyricsOrRomaji}
        onImportAccompaniment={handleImportAccompaniment}
        onGenerateAccompaniment={(s) => {
          api.generateAccompaniment(s.id).catch((e) => showToast(String(e), "warning"));
        }}
        onCancelAccompaniment={(songId) => api.cancelAccompaniment(songId)}
        onDeleteSong={(s) => setDeletingSong(s)}
        onOpenModelDownloadSettings={() => {
          setSettingsScrollToModels(true);
          setSettingsOpen(true);
        }}
      />

      <SettingsModal
        open={settingsOpen}
        scrollToModels={settingsScrollToModels}
        appVersion={state.appVersion}
        modelsDir={state.modelsDir}
        preferences={state.preferences}
        songs={state.songs}
        storage={state.storage}
        models={state.models}
        pairing={state.pairing}
        updater={state.updater}
        systemDark={systemDark}
        t={t}
        onUpdatePrefs={(patch) => api.updatePreferences(patch)}
        onSelectModel={(modelId) => api.selectModel(modelId)}
        onDownloadModel={(modelId) => api.downloadModel(modelId)}
        onCancelModelDownload={(modelId) => api.cancelModelDownload(modelId)}
        onDeleteModel={(modelId) => api.deleteModel(modelId)}
        onOpenModelsFolder={() => api.openModelsFolder()}
        onOpenPairing={() => {
          setSettingsOpen(false);
          api.pairingShow().catch((e) => showToast(String(e), "warning"));
          setPairingOpen(true);
        }}
        onCheckUpdates={() => api.checkForUpdates()}
        onDownloadUpdate={() => api.downloadUpdate()}
        onCancelUpdateDownload={() => api.cancelUpdateDownload()}
        onLaunchUpdateInstaller={() =>
          api.launchUpdateInstaller().catch((e) => showToast(String(e), "warning"))
        }
        onOpenExternalUrl={(url) => api.openExternalUrl(url)}
        onClose={() => {
          setSettingsOpen(false);
          setSettingsScrollToModels(false);
        }}
      />

      <PairingModal
        open={pairingOpen}
        pairing={state.pairing}
        t={t}
        onSendLibrary={() => api.pairingSendLibrary()}
        onDisconnect={() => api.pairingDisconnect()}
        onClose={() => {
          setPairingOpen(false);
          api.pairingHide();
        }}
      />

      <ImportPreviewModal
        check={importPreview?.check ?? null}
        folderTitle={importPreview?.title}
        t={t}
        onImport={handleConfirmImport}
        onClose={() => setImportPreview(null)}
      />

      <EditSongModal
        song={editingSong}
        t={t}
        onSave={(songId, title, artist) => api.renameSong(songId, title, artist)}
        onClose={() => setEditingSong(null)}
      />

      <ConfirmModal
        open={deletingSong !== null}
        title={t("delete.title")}
        message={deletingSong ? t("delete.message", { title: deletingSong.title }) : ""}
        confirmLabel={t("delete.confirm")}
        cancelLabel={t("common.cancel")}
        danger
        onConfirm={() => {
          if (deletingSong) api.deleteSong(deletingSong.id);
          setDeletingSong(null);
        }}
        onCancel={() => setDeletingSong(null)}
      />

      <ConfirmModal
        open={deletingLyricsSong !== null}
        title={t("delete_lyrics.title")}
        message={deletingLyricsSong ? t("delete_lyrics.message", { title: deletingLyricsSong.title }) : ""}
        confirmLabel={t("common.delete")}
        cancelLabel={t("common.cancel")}
        danger
        onConfirm={() => {
          if (deletingLyricsSong) {
            api.deleteLyrics(deletingLyricsSong.id).then(() => showToast(t("toast.lyrics_deleted")));
          }
          setDeletingLyricsSong(null);
        }}
        onCancel={() => setDeletingLyricsSong(null)}
      />

      <ConfirmModal
        open={lyricsConflict !== null}
        title={t("song_action.replace_lyrics_confirm_title")}
        message={t("song_action.replace_lyrics_confirm_msg")}
        confirmLabel={t("song_action.replace_lyrics_confirm_btn")}
        cancelLabel={t("common.keep")}
        danger
        onConfirm={() => {
          if (lyricsConflict) {
            api
              .importLyrics(lyricsConflict.songId, lyricsConflict.path, true)
              .then(() => showToast(t("toast.lyrics_imported")));
          }
          setLyricsConflict(null);
        }}
        onCancel={() => setLyricsConflict(null)}
      />

      <ToastPill text={toast?.text ?? null} tone={toast?.tone ?? "info"} />
    </div>
  );
}
