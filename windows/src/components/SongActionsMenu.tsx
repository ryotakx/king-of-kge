import { FileText, Music, Pencil, Sparkles, Trash2 } from "lucide-react";
import type { TranslationKey } from "../i18n";
import type { Song } from "../types/models";

export function SongActionsMenu({
  song,
  isGenerating,
  isFailed,
  t,
  onClose,
  onEditSong,
  onImportLyrics,
  onDeleteLyrics,
  onFetchLyricsOrRomaji,
  onImportAccompaniment,
  onGenerateAccompaniment,
  onCancelAccompaniment,
  onDeleteSong,
}: {
  song: Song;
  isGenerating: boolean;
  isFailed: boolean;
  t: (k: TranslationKey, p?: Record<string, string | number>) => string;
  onClose: () => void;
  onEditSong: (song: Song) => void;
  onImportLyrics: (song: Song) => void;
  onDeleteLyrics: (song: Song) => void;
  onFetchLyricsOrRomaji: (song: Song) => void;
  onImportAccompaniment: (song: Song) => void;
  onGenerateAccompaniment: (song: Song) => void;
  onCancelAccompaniment: (songId: string) => void;
  onDeleteSong: (song: Song) => void;
}) {
  return (
    <div className="menu-list" style={{ padding: 0, minWidth: 0 }}>
      <button
        type="button"
        className="menu-item"
        onClick={() => {
          onClose();
          onEditSong(song);
        }}
      >
        <Pencil size={14} />
        {t("song_action.edit")}
      </button>
      <button
        type="button"
        className="menu-item"
        onClick={() => {
          onClose();
          onImportLyrics(song);
        }}
      >
        <FileText size={14} />
        {t(song.lyrics ? "song_action.replace_lyrics" : "song_action.import_lyrics")}
      </button>
      {song.lyrics && (
        <button
          type="button"
          className="menu-item danger"
          onClick={() => {
            onClose();
            onDeleteLyrics(song);
          }}
        >
          <Trash2 size={14} />
          {t("song_action.delete_lyrics")}
        </button>
      )}
      <button
        type="button"
        className="menu-item"
        onClick={() => {
          onClose();
          onFetchLyricsOrRomaji(song);
        }}
      >
        <Sparkles size={14} />
        {t(song.lyrics ? "song_action.fetch_romaji" : "song_action.fetch_lyrics")}
      </button>
      <button
        type="button"
        className="menu-item"
        onClick={() => {
          onClose();
          onImportAccompaniment(song);
        }}
      >
        <Music size={14} />
        {t(
          song.accompaniment
            ? "song_action.replace_accompaniment"
            : "song_action.import_accompaniment",
        )}
      </button>
      {!song.accompaniment && (
        <button
          type="button"
          className="menu-item"
          onClick={() => {
            onClose();
            if (isGenerating) {
              onCancelAccompaniment(song.id);
            } else {
              onGenerateAccompaniment(song);
            }
          }}
        >
          <Sparkles size={14} />
          {isGenerating
            ? t("song_action.cancel_accompaniment")
            : isFailed
              ? t("song_action.retry_accompaniment")
              : t("song_action.generate_accompaniment")}
        </button>
      )}
      <div className="menu-divider" />
      <button
        type="button"
        className="menu-item danger"
        onClick={() => {
          onClose();
          onDeleteSong(song);
        }}
      >
        <Trash2 size={14} />
        {t("song_action.remove")}
      </button>
    </div>
  );
}
