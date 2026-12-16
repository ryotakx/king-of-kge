import { useEffect, useState } from "react";
import type { TranslationKey } from "../i18n";
import type { Song } from "../types/models";

export function EditSongModal({
  song,
  t,
  onSave,
  onClose,
}: {
  song: Song | null;
  t: (k: TranslationKey, p?: Record<string, string | number>) => string;
  onSave: (songId: string, title: string, artist: string) => void;
  onClose: () => void;
}) {
  const [title, setTitle] = useState("");
  const [artist, setArtist] = useState("");

  useEffect(() => {
    if (song) {
      setTitle(song.title);
      setArtist(song.artist);
    }
  }, [song]);

  if (!song) return null;
  const trimmedTitle = title.trim();

  return (
    <div className="modal-backdrop" onClick={onClose}>
      <div
        className="modal-window"
        style={{ maxWidth: 420 }}
        onClick={(e) => e.stopPropagation()}
        role="dialog"
        aria-modal="true"
      >
        <div className="modal-header">
          <h2 className="modal-title">{t("edit_song.title")}</h2>
        </div>
        <form
          style={{ display: "flex", flexDirection: "column", gap: 14 }}
          onSubmit={(e) => {
            e.preventDefault();
            if (!trimmedTitle) return;
            onSave(song.id, trimmedTitle, artist.trim());
            onClose();
          }}
        >
          <div className="morandi-card">
            <label style={{ display: "flex", flexDirection: "column", gap: 6 }}>
              <span style={{ fontSize: 12, fontWeight: 600, color: "var(--secondary)" }}>
                {t("edit_song.field_title")}
              </span>
              <input
                className="text-input"
                value={title}
                onChange={(e) => setTitle(e.target.value)}
                autoFocus
              />
            </label>
            <label style={{ display: "flex", flexDirection: "column", gap: 6 }}>
              <span style={{ fontSize: 12, fontWeight: 600, color: "var(--secondary)" }}>
                {t("edit_song.field_artist")}
              </span>
              <input
                className="text-input"
                value={artist}
                onChange={(e) => setArtist(e.target.value)}
              />
            </label>
          </div>
          <div className="modal-footer">
            <button type="button" className="capsule-btn" onClick={onClose}>
              {t("common.cancel")}
            </button>
            <button type="submit" className="capsule-btn prominent" disabled={!trimmedTitle}>
              {t("common.save")}
            </button>
          </div>
        </form>
      </div>
    </div>
  );
}
