export interface Lyrics {
  raw: string;
  normalized: string;
  offset: number;
}

export interface LyricLine {
  time: number | null;
  text: string;
}

export interface RomajiToken {
  surface: string;
  reading: string;
}

export interface RomajiAssets {
  lines: Record<string, string>;
  aligned: Record<string, string[][]>;
}

export interface Practice {
  position: number;
  pitch: number;
  speed: number;
  mix: number;
  vocalSolo: boolean;
  enabled: boolean;
  a: number;
  b: number;
  lead: number;
  gap: number;
  rounds: number;
}

export interface Song {
  id: string;
  frameHash?: string | null;
  ext: string;
  frames: number;
  rate: number;
  channels: number;
  bytes: number;
  imported: number;
  title: string;
  artist: string;
  lyrics?: Lyrics | null;
  accompaniment?: string | null;
  accompanimentSource?: string | null;
  practice: Practice;
}

export type PlaybackEndMode = "stop" | "repeatOne" | "sequence";
export type LibrarySortField = "imported" | "title" | "artist";
export type LibrarySortDirection = "descending" | "ascending";
export type AccompanimentModelId = "ht-demucs" | "mel-band-roformer-kim";

export interface PlaybackSnapshot {
  songId: string | null;
  practice: Practice;
  playing: boolean;
  waiting: boolean;
  completed: number;
  endMode: PlaybackEndMode;
  canSkipTracks: boolean;
  hasAccompaniment: boolean;
  failure?: string | null;
}

export interface LinkedFolder {
  id: string;
  name: string;
  path: string;
}

export interface AppPreferences {
  theme: string;
  appearance: "system" | "light" | "dark" | string;
  language: string;
  sidebarVisible: boolean;
  sidebarWidth: number;
  autoAccompaniment: boolean;
  selectedAccompanimentModelId: string;
  playbackEndMode: PlaybackEndMode;
  sortField: LibrarySortField;
  sortDirection: LibrarySortDirection;
  linkedFolders: LinkedFolder[];
  lastSong?: string | null;
  showRomaji: boolean;
  halfMic: number;
}

export interface PreferencesPatch {
  theme?: string;
  appearance?: string;
  language?: string;
  sidebarVisible?: boolean;
  sidebarWidth?: number;
  autoAccompaniment?: boolean;
  sortField?: LibrarySortField;
  sortDirection?: LibrarySortDirection;
  showRomaji?: boolean;
  halfMic?: number;
}

export interface LibraryStorage {
  trackCount: number;
  original: number;
  accompaniment: number;
  cache: number;
  total: number;
}

export interface ImportCandidate {
  audio: string;
  lyrics?: string | null;
  accompaniment?: string | null;
  ambiguous: boolean;
}

export interface ImportItem {
  candidate: ImportCandidate;
  supplementsExisting: boolean;
}

export interface ImportCheck {
  items: ImportItem[];
  duplicates: number;
  inLibrary: number;
  unavailable: string[];
}

export interface ImportResult {
  added: number;
  reused: number;
  details: string[];
  importedSongIds: string[];
}

export interface AccompanimentModelSpec {
  id: AccompanimentModelId;
  assetFileName: string;
  localFileName: string;
  releaseTag: string;
  downloadUrl: string;
  sha256SumsUrl: string;
  pinnedSha256: string;
  approximateBytes: number;
  maxBytes: number;
}

export type ModelDownloadState =
  | { kind: "notDownloaded" }
  | { kind: "downloading"; progress: number; written: number; total: number }
  | { kind: "verifying" }
  | { kind: "ready"; bytes: number }
  | { kind: "failed"; error: string };

export interface ModelItemSnapshot {
  spec: AccompanimentModelSpec;
  state: ModelDownloadState;
}

export interface ModelManagerSnapshot {
  selectedModelId: AccompanimentModelId;
  models: ModelItemSnapshot[];
  activeReady: boolean;
}

export interface AccompanimentQueueSnapshot {
  activeSongId: string | null;
  progress: number;
  queuedSongIds: string[];
  failed: Record<string, string>;
}

export interface PeerTransferProgress {
  sending: boolean;
  songTitle: string;
  kindTitle: string;
  songIndex: number;
  songTotal: number;
  byteDone: number;
  byteTotal: number;
}

export interface DeviceLinkSnapshot {
  code?: string | null;
  qrSvg?: string | null;
  pin?: string | null;
  phone?: string | null;
  connected: boolean;
  preparing: boolean;
  busy: boolean;
  message: string;
  progress?: PeerTransferProgress | null;
  warnings: string[];
}

export interface ReleaseInfo {
  version: string;
  tag: string;
  notes: string;
  htmlUrl: string;
  assetName?: string | null;
  assetUrl?: string | null;
  assetSize: number;
  sha256Url?: string | null;
}

export type UpdaterState =
  | { kind: "idle" }
  | { kind: "checking" }
  | { kind: "upToDate"; version: string }
  | { kind: "available"; info: ReleaseInfo }
  | { kind: "downloading"; info: ReleaseInfo; progress: number; written: number; total: number }
  | { kind: "verifying"; info: ReleaseInfo }
  | { kind: "ready"; info: ReleaseInfo; installerPath: string }
  | { kind: "failed"; reason: string };

export type ManualFetchOutcome =
  | "lyricsAndRomajiAdded"
  | "lyricsAdded"
  | "romajiAdded"
  | "notFoundLyrics"
  | "notFoundRomaji"
  | "networkError"
  | "alreadyComplete";

export interface ToastPayload {
  key?: string | null;
  message?: string | null;
  params: Record<string, string>;
  tone: string;
}

export interface BootstrapState {
  appVersion: string;
  modelsDir: string;
  songs: Song[];
  storage: LibraryStorage;
  preferences: AppPreferences;
  playback: PlaybackSnapshot;
  activeRomaji: RomajiAssets;
  models: ModelManagerSnapshot;
  accompaniment: AccompanimentQueueSnapshot;
  pairing: DeviceLinkSnapshot;
  updater: UpdaterState;
}
