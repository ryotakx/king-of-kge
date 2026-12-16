import { useEffect, useState } from "react";
import { AlertTriangle, CheckCircle2, Circle } from "lucide-react";
import type { TranslationKey } from "../i18n";
import type { ImportCandidate, ImportCheck } from "../types/models";

function baseNameNoExt(path: string): string {
  const parts = path.split(/[\\/]/);
  const name = parts[parts.length - 1] ?? path;
  const dot = name.lastIndexOf(".");
  return dot > 0 ? name.slice(0, dot) : name;
}

export function ImportPreviewModal({
  check,
  folderTitle,
  t,
  onImport,
  onClose,
}: {
  check: ImportCheck | null;
  folderTitle?: string | null;
  t: (k: TranslationKey, p?: Record<string, string | number>) => string;
  onImport: (candidates: ImportCandidate[]) => void;
  onClose: () => void;
}) {
  const [selected, setSelected] = useState<Set<string>>(new Set());
  const [showUnavailable, setShowUnavailable] = useState(false);

  useEffect(() => {
    if (check) {
      setSelected(new Set(check.items.map((i) => i.candidate.audio)));
      setShowUnavailable(false);
    }
  }, [check]);

  if (!check) return null;

  const summaryParts: string[] = [];
  if (check.inLibrary > 0) summaryParts.push(t("import_preview.in_library", { count: check.inLibrary }));
  if (check.duplicates > 0) summaryParts.push(t("import_preview.duplicates", { count: check.duplicates }));
  if (check.unavailable.length > 0) {
    summaryParts.push(t("import_preview.unavailable", { count: check.unavailable.length }));
  }

  return (
    <div className="modal-backdrop" onClick={onClose}>
      <div
        className="modal-window"
        style={{ maxWidth: 580, height: 470 }}
        onClick={(e) => e.stopPropagation()}
        role="dialog"
        aria-modal="true"
      >
        <div className="modal-header">
          <h2 className="modal-title">{folderTitle || t("import_preview.default_title")}</h2>
          <span className="badge badge-tint tabular" style={{ height: 24, padding: "0 10px", fontSize: 12 }}>
            {t("import_preview.selected_count", { count: selected.size })}
          </span>
        </div>

        {summaryParts.length > 0 && (
          <div style={{ fontSize: 12.5, color: "var(--secondary)" }}>{summaryParts.join("  ·  ")}</div>
        )}

        <div className="modal-body-scroll">
          {check.items.length === 0 ? (
            <div className="morandi-card" style={{ alignItems: "center", justifyContent: "center", minHeight: 190 }}>
              <CheckCircle2 size={28} color="var(--primary)" />
              <div style={{ fontWeight: 700 }}>{t("import_preview.empty")}</div>
            </div>
          ) : (
            <div style={{ display: "flex", flexDirection: "column", gap: 8 }}>
              {check.items.map((item) => {
                const cand = item.candidate;
                const isChecked = selected.has(cand.audio);
                const details: string[] = [];
                if (item.supplementsExisting) details.push(t("import_preview.supplements"));
                if (cand.lyrics) details.push(t("import_preview.lyrics"));
                if (cand.accompaniment) details.push(t("import_preview.accompaniment"));
                if (cand.ambiguous) details.push(t("import_preview.ambiguous"));
                return (
                  <button
                    key={cand.audio}
                    type="button"
                    onClick={() => {
                      setSelected((prev) => {
                        const next = new Set(prev);
                        if (next.has(cand.audio)) next.delete(cand.audio);
                        else next.add(cand.audio);
                        return next;
                      });
                    }}
                    style={{
                      display: "flex",
                      alignItems: "center",
                      gap: 12,
                      padding: "10px 14px",
                      borderRadius: 14,
                      textAlign: "left",
                      cursor: "pointer",
                      background: isChecked ? "var(--tint)" : "var(--surface)",
                      border: `1px solid ${isChecked ? "var(--primary-24)" : "var(--outline)"}`,
                    }}
                  >
                    {isChecked ? (
                      <CheckCircle2 size={18} color="var(--primary)" style={{ flexShrink: 0 }} />
                    ) : (
                      <Circle size={18} color="var(--muted)" style={{ flexShrink: 0 }} />
                    )}
                    <div style={{ minWidth: 0, flex: 1 }}>
                      <div
                        style={{
                          fontSize: 13.5,
                          fontWeight: 600,
                          whiteSpace: "nowrap",
                          overflow: "hidden",
                          textOverflow: "ellipsis",
                        }}
                      >
                        {baseNameNoExt(cand.audio)}
                      </div>
                      {details.length > 0 && (
                        <div style={{ fontSize: 11.5, color: "var(--secondary)", marginTop: 2 }}>
                          {details.join(" · ")}
                        </div>
                      )}
                    </div>
                  </button>
                );
              })}
            </div>
          )}

          {showUnavailable && check.unavailable.length > 0 && (
            <div className="morandi-card" style={{ gap: 4 }}>
              <div style={{ fontSize: 12.5, fontWeight: 700 }}>{t("import_preview.view_unavailable")}</div>
              {check.unavailable.map((msg, idx) => (
                <div key={idx} style={{ fontSize: 11.5, color: "var(--secondary)" }}>
                  {msg}
                </div>
              ))}
            </div>
          )}
        </div>

        <div className="modal-footer" style={{ justifyContent: "space-between" }}>
          <div style={{ display: "flex", gap: 8 }}>
            {check.items.length > 0 && (
              <>
                <button
                  type="button"
                  className="capsule-btn"
                  onClick={() => setSelected(new Set(check.items.map((i) => i.candidate.audio)))}
                >
                  {t("import_preview.select_all")}
                </button>
                <button
                  type="button"
                  className="capsule-btn"
                  disabled={selected.size === 0}
                  onClick={() => setSelected(new Set())}
                >
                  {t("import_preview.clear_all")}
                </button>
              </>
            )}
            {check.unavailable.length > 0 && (
              <button
                type="button"
                className="capsule-btn"
                onClick={() => setShowUnavailable((v) => !v)}
              >
                <AlertTriangle size={14} />
                {t("import_preview.view_unavailable")}
              </button>
            )}
          </div>
          <div style={{ display: "flex", gap: 8 }}>
            <button type="button" className="capsule-btn" onClick={onClose}>
              {check.items.length === 0 ? t("common.done") : t("common.cancel")}
            </button>
            {check.items.length > 0 && (
              <button
                type="button"
                className="capsule-btn prominent"
                disabled={selected.size === 0}
                onClick={() => {
                  const chosen = check.items
                    .filter((i) => selected.has(i.candidate.audio))
                    .map((i) => i.candidate);
                  onImport(chosen);
                }}
              >
                {t("import_preview.import_n", { count: selected.size })}
              </button>
            )}
          </div>
        </div>
      </div>
    </div>
  );
}
