import { invoke } from "@tauri-apps/api/core";
import { listen, type UnlistenFn } from "@tauri-apps/api/event";
import { open as openDialog } from "@tauri-apps/plugin-dialog";
import { openUrl } from "@tauri-apps/plugin-opener";
import type {
  AccompanimentQueueSnapshot,
  AppPreferences,
  BootstrapState,
  DeviceLinkSnapshot,
  ImportCandidate,
  ImportCheck,
  ImportResult,
  LibraryStorage,
  ManualFetchOutcome,
  ModelManagerSnapshot,
  PlaybackEndMode,
  PlaybackSnapshot,
  PreferencesPatch,
  RomajiAssets,
  Song,
  ToastPayload,
  UpdaterState,
} from "../types/models";

export const api = {
  getBootstrapState: () => invoke<BootstrapState>("get_bootstrap_state"),
  listSongs: () => invoke<Song[]>("list_songs"),
  getStorage: () => invoke<LibraryStorage>("get_storage"),
  selectSong: (songId: string, autoplay = false) =>
    invoke<void>("select_song", { songId, autoplay }),
  skipTrack: (delta: number, autoplay = true) =>
    invoke<void>("skip_track", { delta, autoplay }),
  checkImportPaths: (paths: string[]) =>
    invoke<ImportCheck>("check_import_paths", { paths }),
  checkImportFolder: (folder: string) =>
    invoke<ImportCheck>("check_import_folder", { folder }),
  confirmImport: (candidates: ImportCandidate[]) =>
    invoke<ImportResult>("confirm_import", { candidates }),
  renameSong: (songId: string, title: string, artist: string) =>
    invoke<void>("rename_song", { songId, title, artist }),
  deleteSong: (songId: string) => invoke<void>("delete_song", { songId }),

  playbackToggle: () => invoke<void>("playback_toggle"),
  playbackPause: () => invoke<void>("playback_pause"),
  playbackReplay: () => invoke<void>("playback_replay"),
  playbackSeek: (frame: number) => invoke<void>("playback_seek", { frame }),
  playbackSetPitch: (semitones: number) =>
    invoke<void>("playback_set_pitch", { semitones }),
  playbackSetSpeed: (speed: number) => invoke<void>("playback_set_speed", { speed }),
  playbackSetMix: (mix: number) => invoke<void>("playback_set_mix", { mix }),
  playbackSetVocalSolo: (enabled: boolean) =>
    invoke<void>("playback_set_vocal_solo", { enabled }),
  playbackSetEndMode: (mode: PlaybackEndMode) =>
    invoke<void>("playback_set_end_mode", { mode }),
  playbackCycleEndMode: () => invoke<PlaybackEndMode>("playback_cycle_end_mode"),
  playbackSetRange: (a: number, b: number) =>
    invoke<boolean>("playback_set_range", { a, b }),
  playbackUpdateMarkers: (a: number, b: number) =>
    invoke<void>("playback_update_markers", { a, b }),
  playbackToggleLoop: () => invoke<boolean>("playback_toggle_loop"),
  playbackConfigureLoop: (preRoll: number, gap: number, repeats: number | null) =>
    invoke<void>("playback_configure_loop", { preRoll, gap, repeats }),
  playbackDisableLoop: () => invoke<void>("playback_disable_loop"),

  importLyrics: (songId: string, path: string, replace: boolean) =>
    invoke<void>("import_lyrics", { songId, path, replace }),
  deleteLyrics: (songId: string) => invoke<void>("delete_lyrics", { songId }),
  changeLyricsOffset: (songId: string, deltaMs: number) =>
    invoke<void>("change_lyrics_offset", { songId, deltaMs }),
  fetchOnlineLyrics: (songId: string) =>
    invoke<ManualFetchOutcome>("fetch_online_lyrics", { songId }),

  importAccompaniment: (songId: string, path: string) =>
    invoke<void>("import_accompaniment", { songId, path }),
  generateAccompaniment: (songId: string) =>
    invoke<void>("generate_accompaniment", { songId }),
  cancelAccompaniment: (songId: string) =>
    invoke<void>("cancel_accompaniment", { songId }),

  selectModel: (modelId: string) => invoke<void>("select_model", { modelId }),
  downloadModel: (modelId: string) => invoke<void>("download_model", { modelId }),
  cancelModelDownload: (modelId: string) =>
    invoke<void>("cancel_model_download", { modelId }),
  deleteModel: (modelId: string) => invoke<void>("delete_model", { modelId }),

  updatePreferences: (patch: PreferencesPatch) =>
    invoke<AppPreferences>("update_preferences", { patch }),

  pairingShow: () => invoke<void>("pairing_show"),
  pairingHide: () => invoke<void>("pairing_hide"),
  pairingSendLibrary: () => invoke<void>("pairing_send_library"),
  pairingDisconnect: () => invoke<void>("pairing_disconnect"),

  checkForUpdates: () => invoke<UpdaterState>("check_for_updates"),
  downloadUpdate: () => invoke<void>("download_update"),
  cancelUpdateDownload: () => invoke<void>("cancel_update_download"),
  launchUpdateInstaller: () => invoke<void>("launch_update_installer"),
  openModelsFolder: () => invoke<void>("open_models_folder"),
  openExternalUrl: (url: string) => openUrl(url),
};

export async function pickImportFilesDialog(): Promise<string[]> {
  const res = await openDialog({
    multiple: true,
    filters: [
      {
        name: "Audio & Lyrics",
        extensions: ["mp3", "m4a", "aac", "wav", "flac", "ncm", "lrc", "txt"],
      },
    ],
  });
  if (!res) return [];
  return Array.isArray(res) ? res : [res];
}

export async function pickImportFolderDialog(): Promise<string | null> {
  const res = await openDialog({ directory: true, multiple: false });
  return typeof res === "string" ? res : null;
}

export async function pickLyricsFileDialog(): Promise<string | null> {
  const res = await openDialog({
    multiple: false,
    filters: [{ name: "Lyrics", extensions: ["lrc", "txt"] }],
  });
  return typeof res === "string" ? res : null;
}

export async function pickAccompanimentFileDialog(): Promise<string | null> {
  const res = await openDialog({
    multiple: false,
    filters: [{ name: "FLAC Backing", extensions: ["flac"] }],
  });
  return typeof res === "string" ? res : null;
}

export interface EventHandlers {
  onPlayback: (snap: PlaybackSnapshot) => void;
  onLibrary: (payload: { songs: Song[]; storage: LibraryStorage }) => void;
  onModels: (snap: ModelManagerSnapshot) => void;
  onAccompaniment: (snap: AccompanimentQueueSnapshot) => void;
  onPairing: (snap: DeviceLinkSnapshot) => void;
  onPreferences: (prefs: AppPreferences) => void;
  onUpdater: (state: UpdaterState) => void;
  onRomaji: (payload: { songId: string; romaji: RomajiAssets }) => void;
  onDroppedImportCheck: (check: ImportCheck) => void;
  onToast: (toast: ToastPayload) => void;
}

export async function subscribeAppEvents(h: EventHandlers): Promise<() => void> {
  const unlisteners: UnlistenFn[] = await Promise.all([
    listen<PlaybackSnapshot>("playback-changed", (e) => h.onPlayback(e.payload)),
    listen<{ songs: Song[]; storage: LibraryStorage }>("library-changed", (e) =>
      h.onLibrary(e.payload),
    ),
    listen<ModelManagerSnapshot>("models-changed", (e) => h.onModels(e.payload)),
    listen<AccompanimentQueueSnapshot>("accompaniment-changed", (e) =>
      h.onAccompaniment(e.payload),
    ),
    listen<DeviceLinkSnapshot>("pairing-changed", (e) => h.onPairing(e.payload)),
    listen<AppPreferences>("preferences-changed", (e) => h.onPreferences(e.payload)),
    listen<UpdaterState>("updater-changed", (e) => h.onUpdater(e.payload)),
    listen<{ songId: string; romaji: RomajiAssets }>("romaji-changed", (e) =>
      h.onRomaji(e.payload),
    ),
    listen<ImportCheck>("dropped-import-check", (e) =>
      h.onDroppedImportCheck(e.payload),
    ),
    listen<ToastPayload>("toast", (e) => h.onToast(e.payload)),
  ]);
  return () => {
    for (const unlisten of unlisteners) {
      unlisten();
    }
  };
}
