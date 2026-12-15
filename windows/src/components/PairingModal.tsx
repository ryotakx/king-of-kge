import { useState } from "react";
import { Check, Copy, Link2, Send, Unlink, X } from "lucide-react";
import type { TranslationKey } from "../i18n";
import type { DeviceLinkSnapshot } from "../types/models";
import { formatBytes } from "../utils/practice";

export function PairingModal({
  open,
  pairing,
  t,
  onSendLibrary,
  onDisconnect,
  onClose,
}: {
  open: boolean;
  pairing: DeviceLinkSnapshot;
  t: (k: TranslationKey, p?: Record<string, string | number>) => string;
  onSendLibrary: () => void;
  onDisconnect: () => void;
  onClose: () => void;
}) {
  const [copied, setCopied] = useState(false);

  if (!open) return null;

  const progressFraction =
    pairing.progress && pairing.progress.byteTotal > 0
      ? Math.min(1, pairing.progress.byteDone / pairing.progress.byteTotal)
      : 0;

  const rawQrSvg = pairing.qrSvg ?? "";
  const svgStart = rawQrSvg.indexOf("<svg");
  const cleanQrSvg = svgStart >= 0 ? rawQrSvg.slice(svgStart) : "";

  return (
    <div className="modal-backdrop" onClick={onClose}>
      <div
        className="modal-window"
        style={{ maxWidth: 460 }}
        onClick={(e) => e.stopPropagation()}
        role="dialog"
        aria-modal="true"
      >
        <div className="modal-header">
          <div style={{ display: "flex", alignItems: "center", gap: 10 }}>
            <div
              style={{
                width: 34,
                height: 34,
                borderRadius: 999,
                background: "var(--tint)",
                color: "var(--primary)",
                display: "flex",
                alignItems: "center",
                justifyContent: "center",
              }}
            >
              <Link2 size={17} />
            </div>
            <h2 className="modal-title">{t("pairing.title")}</h2>
          </div>
          <button type="button" className="icon-btn" onClick={onClose} aria-label={t("common.close")}>
            <X size={16} />
          </button>
        </div>

        <div className="modal-body-scroll">
          {pairing.connected ? (
            <div className="morandi-card">
              <div style={{ display: "flex", alignItems: "center", justifyContent: "space-between", gap: 8 }}>
                <span className="badge badge-tint" style={{ height: 24, padding: "0 10px", fontSize: 12 }}>
                  {t("pairing.connected", { device: pairing.phone || "Phone" })}
                </span>
                <button
                  type="button"
                  className="capsule-btn danger"
                  disabled={pairing.busy}
                  onClick={onDisconnect}
                >
                  <Unlink size={13} />
                  {t("pairing.disconnect")}
                </button>
              </div>
              <div style={{ fontSize: 13, color: "var(--secondary)", lineHeight: 1.5 }}>
                {t("pairing.desc_connected")}
              </div>
              {pairing.progress && (
                <div style={{ display: "flex", flexDirection: "column", gap: 6 }}>
                  <div style={{ display: "flex", justifyContent: "space-between", fontSize: 12 }}>
                    <span style={{ fontWeight: 600 }}>
                      {pairing.progress.songTitle} · {pairing.progress.kindTitle}
                    </span>
                    <span className="tabular" style={{ color: "var(--secondary)" }}>
                      {pairing.progress.songIndex}/{pairing.progress.songTotal} ·{" "}
                      {formatBytes(pairing.progress.byteDone)} / {formatBytes(pairing.progress.byteTotal)}
                    </span>
                  </div>
                  <div
                    style={{
                      height: 6,
                      borderRadius: 999,
                      background: "var(--surface-variant)",
                      overflow: "hidden",
                    }}
                  >
                    <div
                      style={{
                        width: `${Math.round(progressFraction * 100)}%`,
                        height: "100%",
                        background: "var(--primary)",
                      }}
                    />
                  </div>
                </div>
              )}
              {pairing.message && (
                <div style={{ fontSize: 12.5, color: "var(--primary)", fontWeight: 600 }}>
                  {pairing.message}
                </div>
              )}
              <button
                type="button"
                className="capsule-btn prominent"
                disabled={pairing.busy}
                onClick={onSendLibrary}
              >
                <Send size={14} />
                {t("pairing.send_all")}
              </button>
            </div>
          ) : (
            <div className="morandi-card" style={{ alignItems: "center", textAlign: "center" }}>
              <div style={{ fontSize: 13, color: "var(--secondary)", lineHeight: 1.55 }}>
                {t("pairing.desc_idle")}
              </div>
              {cleanQrSvg ? (
                <div
                  className="qr-frame"
                  dangerouslySetInnerHTML={{ __html: cleanQrSvg }}
                />
              ) : (
                <div
                  style={{
                    height: 180,
                    display: "flex",
                    alignItems: "center",
                    justifyContent: "center",
                    fontSize: 13,
                    color: "var(--muted)",
                  }}
                >
                  {pairing.message || t("pairing.preparing")}
                </div>
              )}
              {pairing.pin && (
                <div style={{ display: "flex", flexDirection: "column", alignItems: "center", gap: 6 }}>
                  <span style={{ fontSize: 12, color: "var(--secondary)" }}>{t("pairing.pin_label")}</span>
                  <div style={{ display: "flex", alignItems: "center", gap: 8 }}>
                    <span
                      className="tabular"
                      style={{
                        fontSize: 22,
                        fontWeight: 700,
                        letterSpacing: "0.22em",
                        padding: "4px 12px",
                        borderRadius: 12,
                        background: "var(--surface-variant)",
                      }}
                    >
                      {pairing.pin}
                    </span>
                    <button
                      type="button"
                      className="capsule-btn"
                      onClick={() => {
                        if (pairing.pin) {
                          navigator.clipboard?.writeText(pairing.pin).catch(() => {});
                          setCopied(true);
                          window.setTimeout(() => setCopied(false), 1800);
                        }
                      }}
                    >
                      {copied ? <Check size={13} /> : <Copy size={13} />}
                      {copied ? t("pairing.pin_copied") : t("pairing.pin_copy")}
                    </button>
                  </div>
                </div>
              )}
              {pairing.message && (
                <div style={{ fontSize: 12.5, color: "var(--secondary)" }}>{pairing.message}</div>
              )}
            </div>
          )}

          {pairing.warnings.length > 0 && (
            <div className="morandi-card" style={{ gap: 4 }}>
              {pairing.warnings.map((w, idx) => (
                <div key={idx} style={{ fontSize: 12, color: "var(--danger)" }}>
                  {w}
                </div>
              ))}
            </div>
          )}
        </div>
      </div>
    </div>
  );
}
