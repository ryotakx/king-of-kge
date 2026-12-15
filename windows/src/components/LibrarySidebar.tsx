import { useMemo, useState } from "react";
import {
  ArrowUpDown,
  Check,
  FolderPlus,
  MoreHorizontal,
  Music,
  PanelLeft,
  Plus,
  Search,
  Settings,
  Smartphone,
  X,
} from "lucide-react";
import type { TranslationKey } from "../i18n";
import type {
  AccompanimentQueueSnapshot,
  AppPreferences,
  DeviceLinkSnapshot,
  ImportResult,
  LibrarySortDirection,
  LibrarySortField,
  Song,
} from "../types/models";
import { formatTimeSec } from "../utils/practice";
import { Popover, SegmentedPillControl, WaveformBars } from "./MorandiControls";
import { SongActionsMenu } from "./SongActionsMenu";

type FilterMode = "all" | "accompaniment";

export function LibrarySidebar({
  songs,
  activeSongId,
  isPlaying,
  preferences,
  accompaniment,
  pairing,
  importBanner,
  onDismissImportBanner,
  t,
  onSelectSong,
  onPlaySong,
  onCollapseSidebar,
  onImportFiles,
  onImportFolder,
  onOpenPairing,
  onOpenSettings,
  onUpdateSort,
  onEditSong,
  onImportLyrics,
  onDeleteLyrics,
  onFetchLyricsOrRomaji,
  onImportAccompaniment,
  onGenerateAccompaniment,
  onCancelAccompaniment,
  onDeleteSong,
  onResizeWidth,
}: {
  songs: Song[];
  activeSongId: string | null;
  isPlaying: boolean;
  preferences: AppPreferences;
  accompaniment: AccompanimentQueueSnapshot;
  pairing: DeviceLinkSnapshot;
  importBanner: ImportResult | null;
  onDismissImportBanner: () => void;
  t: (k: TranslationKey, p?: Record<string, string | number>) => string;
  onSelectSong: (songId: string) => void;
  onPlaySong: (songId: string) => void;
  onCollapseSidebar: () => void;
  onImportFiles: () => void;
  onImportFolder: () => void;
  onOpenPairing: () => void;
  onOpenSettings: () => void;
  onUpdateSort: (field: LibrarySortField, direction: LibrarySortDirection) => void;
  onEditSong: (song: Song) => void;
  onImportLyrics: (song: Song) => void;
  onDeleteLyrics: (song: Song) => void;
  onFetchLyricsOrRomaji: (song: Song) => void;
  onImportAccompaniment: (song: Song) => void;
  onGenerateAccompaniment: (song: Song) => void;
  onCancelAccompaniment: (songId: string) => void;
  onDeleteSong: (song: Song) => void;
  onResizeWidth: (width: number) => void;
}) {
  const [search, setSearch] = useState("");
  const [filterMode, setFilterMode] = useState<FilterMode>("all");
  const [showImportMenu, setShowImportMenu] = useState(false);
  const [showSortMenu, setShowSortMenu] = useState(false);
  const [menuSongId, setMenuSongId] = useState<string | null>(null);

  const filteredSongs = useMemo(() => {
    const q = search.trim().toLowerCase();
    return songs.filter((s) => {
      if (filterMode === "accompaniment" && !s.accompaniment) return false;
      if (!q) return true;
      return s.title.toLowerCase().includes(q) || s.artist.toLowerCase().includes(q);
    });
  }, [songs, search, filterMode]);

  const countText =
    songs.length === 0
      ? t("sidebar.count_empty")
      : filteredSongs.length !== songs.length
        ? t("sidebar.count_filtered", { shown: filteredSongs.length, total: songs.length })
        : t("sidebar.count_total", { total: songs.length });

  const isCustomSort =
    preferences.sortField !== "imported" || preferences.sortDirection !== "descending";
  const sortFieldLabel =
    preferences.sortField === "imported"
      ? t("sort.by_added")
      : preferences.sortField === "title"
        ? t("sort.by_name")
        : t("sort.by_artist");
  const sortShortLabel = `${sortFieldLabel} ${preferences.sortDirection === "ascending" ? "↑" : "↓"}`;

  const linkLabel = pairing.progress
    ? t("sidebar.link_transferring", {
        done: pairing.progress.songIndex,
        total: pairing.progress.songTotal,
      })
    : pairing.connected
      ? t("sidebar.link_connected", { device: pairing.phone || "Phone" })
      : t("sidebar.link_title");

  return (
    <aside className="sidebar" style={{ width: preferences.sidebarWidth }}>
      <div className="sidebar-header">
        <div className="sidebar-title-wrap">
          <div className="sidebar-title">{t("app.name")}</div>
          <div className="sidebar-subtitle tabular">{countText}</div>
        </div>
        <div className="sidebar-actions">
          <div className="popover-anchor">
            <button
              type="button"
              className="tonal-icon-circle"
              style={{ width: 34, height: 34, background: "var(--tint)", color: "var(--primary)" }}
              title={t("sidebar.import")}
              aria-label={t("sidebar.import")}
              onClick={() => {
                setShowSortMenu(false);
                setShowImportMenu((v) => !v);
              }}
            >
              <Plus size={16} strokeWidth={2.2} />
            </button>
            <Popover
              open={showImportMenu}
              onClose={() => setShowImportMenu(false)}
              placement="bottom-right"
              width={224}
            >
              <div className="menu-list" style={{ padding: 0, minWidth: 0 }}>
                <button
                  type="button"
                  className="menu-item"
                  onClick={() => {
                    setShowImportMenu(false);
                    onImportFiles();
                  }}
                >
                  <Music size={14} />
                  {t("sidebar.import_files")}
                </button>
                <button
                  type="button"
                  className="menu-item"
                  onClick={() => {
                    setShowImportMenu(false);
                    onImportFolder();
                  }}
                >
                  <FolderPlus size={14} />
                  {t("sidebar.link_folder")}
                </button>
              </div>
            </Popover>
          </div>

          <button
            type="button"
            className="tonal-icon-circle"
            style={{ width: 34, height: 34 }}
            title={t("sidebar.collapse")}
            aria-label={t("sidebar.collapse")}
            onClick={onCollapseSidebar}
          >
            <PanelLeft size={15} />
          </button>
        </div>
      </div>

      <div className="sidebar-search-block">
        <div className="search-box">
          <Search size={14} color="var(--muted)" />
          <input
            type="text"
            placeholder={t("sidebar.search_placeholder")}
            value={search}
            onChange={(e) => setSearch(e.target.value)}
          />
          {search && (
            <button
              type="button"
              className="icon-btn"
              style={{ width: 22, height: 22 }}
              aria-label={t("sidebar.search_clear")}
              onClick={() => setSearch("")}
            >
              <X size={13} />
            </button>
          )}
        </div>

        <div className="sidebar-filter-row">
          <div style={{ flex: 1, minWidth: 0 }}>
            <SegmentedPillControl
              value={filterMode}
              onChange={setFilterMode}
              primaryIndicator
              options={[
                { value: "all", label: t("sidebar.filter_all") },
                { value: "accompaniment", label: t("sidebar.filter_accompaniment") },
              ]}
            />
          </div>

          <div className="popover-anchor">
            <button
              type="button"
              className={`capsule-btn ${isCustomSort ? "tint" : ""}`}
              style={{ height: 34, padding: "0 10px", fontSize: 11.5 }}
              title={t("sort.title")}
              aria-label={t("sort.title")}
              onClick={() => {
                setShowImportMenu(false);
                setShowSortMenu((v) => !v);
              }}
            >
              <ArrowUpDown size={11.5} />
              <span>{sortShortLabel}</span>
            </button>

            <Popover
              open={showSortMenu}
              onClose={() => setShowSortMenu(false)}
              placement="bottom-right"
              width={236}
            >
              <div className="menu-list" style={{ padding: 0, minWidth: 0, gap: 4 }}>
                <div style={{ fontSize: 13.5, fontWeight: 700, padding: "2px 6px 4px" }}>
                  {t("sort.title")}
                </div>
                <div style={{ padding: "0 2px 4px" }}>
                  <SegmentedPillControl
                    value={preferences.sortDirection}
                    onChange={(d) => onUpdateSort(preferences.sortField, d)}
                    primaryIndicator
                    size="sm"
                    options={[
                      { value: "ascending", label: t("sort.asc") },
                      { value: "descending", label: t("sort.desc") },
                    ]}
                  />
                </div>
                {(["imported", "title", "artist"] as LibrarySortField[]).map((f) => {
                  const label =
                    f === "imported"
                      ? t("sort.by_added")
                      : f === "title"
                        ? t("sort.by_name")
                        : t("sort.by_artist");
                  const active = preferences.sortField === f;
                  return (
                    <button
                      key={f}
                      type="button"
                      className="menu-item"
                      style={active ? { color: "var(--primary)", fontWeight: 700 } : undefined}
                      onClick={() => {
                        onUpdateSort(f, preferences.sortDirection);
                        setShowSortMenu(false);
                      }}
                    >
                      {active ? <Check size={13} /> : <ArrowUpDown size={13} />}
                      {label}
                    </button>
                  );
                })}
              </div>
            </Popover>
          </div>
        </div>
      </div>

      <div
        className="sidebar-list"
        tabIndex={0}
        onKeyDown={(e) => {
          if (filteredSongs.length === 0) return;
          const target = e.target as HTMLElement | null;
          if (target && (target.tagName === "INPUT" || target.tagName === "TEXTAREA")) return;
          if (e.key === "ArrowUp" || e.key === "ArrowDown") {
            e.preventDefault();
            const curIdx = filteredSongs.findIndex((s) => s.id === activeSongId);
            const nextIdx =
              e.key === "ArrowDown"
                ? Math.min(filteredSongs.length - 1, Math.max(0, curIdx + 1))
                : Math.max(0, curIdx <= 0 ? 0 : curIdx - 1);
            const nextSong = filteredSongs[nextIdx];
            if (nextSong) onSelectSong(nextSong.id);
          } else if (e.key === "Enter" && activeSongId) {
            const cur = filteredSongs.find((s) => s.id === activeSongId);
            if (cur) {
              e.preventDefault();
              onPlaySong(cur.id);
            }
          }
        }}
      >
        {filteredSongs.length === 0 ? (
          <div className="sidebar-empty">
            <div className="sidebar-empty-icon">
              {songs.length === 0 ? <Music size={20} /> : <Search size={19} />}
            </div>
            <div style={{ fontSize: 14, fontWeight: 600, color: "var(--ink)" }}>
              {songs.length === 0 ? t("sidebar.empty_title") : t("sidebar.empty_search_title")}
            </div>
            <div style={{ fontSize: 12, color: "var(--secondary)", lineHeight: 1.45 }}>
              {songs.length === 0 ? t("sidebar.empty_desc") : t("sidebar.empty_search_desc")}
            </div>
          </div>
        ) : (
          filteredSongs.map((song, idx) => {
            const isSelected = song.id === activeSongId;
            const isGenerating =
              accompaniment.activeSongId === song.id || accompaniment.queuedSongIds.includes(song.id);
            const isFailed = !!accompaniment.failed[song.id];
            const pct =
              accompaniment.activeSongId === song.id
                ? Math.min(99, Math.max(0, Math.round(accompaniment.progress * 100)))
                : 0;
            const durationText = formatTimeSec(song.frames / Math.max(1, song.rate));
            const subtitleText = song.artist ? `${song.artist} · ${durationText}` : durationText;

            const pitchInt = Math.round(song.practice.pitch);
            const speedChanged = Math.abs(song.practice.speed - 1.0) >= 0.005;
            const practiceSummaryParts: string[] = [];
            if (pitchInt !== 0) {
              practiceSummaryParts.push(
                pitchInt > 0 ? `+${pitchInt}` : `−${Math.abs(pitchInt)}`,
              );
            }
            if (speedChanged) {
              practiceSummaryParts.push(`${song.practice.speed.toFixed(2)}×`);
            }
            const practiceSummary = practiceSummaryParts.join(" · ");
            const popoverPlacement =
              idx >= filteredSongs.length - 3 && idx > 1 ? "top-right" : "bottom-right";

            return (
              <div
                key={song.id}
                className={`track-card ${isSelected ? "selected" : ""}`}
                onClick={() => onSelectSong(song.id)}
                onDoubleClick={() => onPlaySong(song.id)}
                onContextMenu={(e) => {
                  e.preventDefault();
                  setMenuSongId(song.id);
                }}
              >
                {isSelected && (
                  <>
                    <div className="track-active-bar" />
                    <WaveformBars playing={isPlaying} />
                  </>
                )}

                <div className="track-row-main">
                  <div className="track-row-title">{song.title || t("track.untitled")}</div>
                  <div className="track-row-meta">
                    <span className="track-row-artist tabular">{subtitleText}</span>
                    <span style={{ flex: 1, minWidth: 4 }} />
                    <span className="track-badges">
                      {song.accompaniment ? (
                        <span
                          className={`track-badge ${isSelected ? "selected-accomp" : "tint"}`}
                        >
                          {t("track.badge_accompaniment")}
                        </span>
                      ) : isGenerating ? (
                        <span className="track-badge tint tabular">
                          {t("track.badge_generating", { pct })}
                        </span>
                      ) : isFailed ? (
                        <span className="track-badge danger">{t("track.badge_failed")}</span>
                      ) : null}
                      {song.lyrics && (
                        <span className="track-badge neutral">{t("track.badge_lyrics")}</span>
                      )}
                      {practiceSummary && (
                        <span className="track-badge neutral tabular">{practiceSummary}</span>
                      )}
                      {song.practice.enabled && (
                        <span className="track-badge ab">AB</span>
                      )}
                    </span>
                  </div>
                </div>

                <div
                  className="popover-anchor"
                  onClick={(e) => e.stopPropagation()}
                  onDoubleClick={(e) => e.stopPropagation()}
                >
                  <button
                    type="button"
                    className={`track-more-circle ${menuSongId === song.id ? "open" : ""}`}
                    onClick={() => setMenuSongId((cur) => (cur === song.id ? null : song.id))}
                    aria-label={t("song_action.edit")}
                  >
                    <MoreHorizontal size={14} />
                  </button>
                  <Popover
                    open={menuSongId === song.id}
                    onClose={() => setMenuSongId(null)}
                    placement={popoverPlacement}
                    width={220}
                  >
                    <SongActionsMenu
                      song={song}
                      isGenerating={isGenerating}
                      isFailed={isFailed}
                      t={t}
                      onClose={() => setMenuSongId(null)}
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
            );
          })
        )}
      </div>

      {importBanner && (
        <div className="sidebar-import-banner">
          <span style={{ fontWeight: 600 }}>
            {t("sidebar.import_summary", {
              added: importBanner.added,
              reused: importBanner.reused,
            })}
          </span>
          <button
            type="button"
            className="icon-btn"
            style={{ width: 22, height: 22 }}
            onClick={onDismissImportBanner}
          >
            <X size={12} />
          </button>
        </div>
      )}

      <div className="sidebar-footer">
        <button
          type="button"
          className={`sidebar-link-pill ${pairing.connected ? "connected" : ""}`}
          onClick={onOpenPairing}
        >
          <span className={`status-dot ${pairing.connected ? "connected" : ""}`} />
          <span className="sidebar-link-text">{linkLabel}</span>
          <Smartphone size={13} />
        </button>
        <button
          type="button"
          className="tonal-icon-circle"
          style={{ width: 38, height: 38 }}
          title={t("sidebar.settings_title")}
          onClick={onOpenSettings}
          aria-label={t("settings.title")}
        >
          <Settings size={15} />
        </button>
      </div>

      <div
        className="sidebar-resizer"
        onDoubleClick={() => onResizeWidth(304)}
        onMouseDown={(e) => {
          e.preventDefault();
          const startX = e.clientX;
          const startWidth = preferences.sidebarWidth;
          const onMove = (ev: MouseEvent) => {
            const next = Math.min(400, Math.max(260, startWidth + (ev.clientX - startX)));
            onResizeWidth(next);
          };
          const onUp = () => {
            window.removeEventListener("mousemove", onMove);
            window.removeEventListener("mouseup", onUp);
          };
          window.addEventListener("mousemove", onMove);
          window.addEventListener("mouseup", onUp);
        }}
      >
        <div className="sidebar-resizer-line" />
      </div>
    </aside>
  );
}
