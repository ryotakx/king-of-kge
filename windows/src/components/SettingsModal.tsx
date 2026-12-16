import { useEffect, useRef, useState } from "react";
import { Check, CheckCircle2, Download, ExternalLink, FolderOpen, Link2, RefreshCw, Trash2, X } from "lucide-react";
import type { TranslationKey } from "../i18n";
import { PALETTE_NAMES, resolveDarkMode, resolvePalette } from "../theme/palette";
import type {
  AccompanimentModelId,
  AppPreferences,
  DeviceLinkSnapshot,
  LibraryStorage,
  ModelManagerSnapshot,
  PreferencesPatch,
  Song,
  UpdaterState,
} from "../types/models";
import { formatBytes } from "../utils/practice";
import { ConfirmModal } from "./ConfirmModal";
import { MorandiToggle, SegmentedPillControl } from "./MorandiControls";

export function SettingsModal({
  open,
  scrollToModels,
  appVersion,
  modelsDir,
  preferences,
  songs,
  storage,
  models,
  pairing,
  updater,
  systemDark,
  t,
  onUpdatePrefs,
  onSelectModel,
  onDownloadModel,
  onCancelModelDownload,
  onDeleteModel,
  onOpenModelsFolder,
  onOpenPairing,
  onCheckUpdates,
  onDownloadUpdate,
  onCancelUpdateDownload,
  onLaunchUpdateInstaller,
  onOpenExternalUrl,
  onClose,
}: {
  open: boolean;
  scrollToModels?: boolean;
  appVersion: string;
  modelsDir: string;
  preferences: AppPreferences;
  songs: Song[];
  storage: LibraryStorage;
  models: ModelManagerSnapshot;
  pairing: DeviceLinkSnapshot;
  updater: UpdaterState;
  systemDark: boolean;
  t: (k: TranslationKey, p?: Record<string, string | number>) => string;
  onUpdatePrefs: (patch: PreferencesPatch) => void;
  onSelectModel: (id: AccompanimentModelId) => void;
  onDownloadModel: (id: AccompanimentModelId) => void;
  onCancelModelDownload: (id: AccompanimentModelId) => void;
  onDeleteModel: (id: AccompanimentModelId) => void;
  onOpenModelsFolder: () => void;
  onOpenPairing: () => void;
  onCheckUpdates: () => void;
  onDownloadUpdate: () => void;
  onCancelUpdateDownload: () => void;
  onLaunchUpdateInstaller: () => void;
  onOpenExternalUrl: (url: string) => void;
  onClose: () => void;
}) {
  const modelsSectionRef = useRef<HTMLDivElement>(null);
  const [confirmDeleteModel, setConfirmDeleteModel] = useState<AccompanimentModelId | null>(null);

  useEffect(() => {
    if (open && scrollToModels) {
      window.setTimeout(() => {
        modelsSectionRef.current?.scrollIntoView({ behavior: "smooth", block: "start" });
      }, 60);
    }
  }, [open, scrollToModels]);

  if (!open) return null;

  const isDark = resolveDarkMode(preferences.appearance, systemDark);
  const accompDoneCount = songs.filter((s) => !!s.accompaniment).length;

  return (
    <div className="modal-backdrop" onClick={onClose}>
      <div
        className="modal-window"
        style={{ maxWidth: 620, height: "min(680px, calc(100vh - 48px))" }}
        onClick={(e) => e.stopPropagation()}
        role="dialog"
        aria-modal="true"
      >
        <div className="modal-header">
          <div>
            <h2 className="modal-title">{t("settings.title")}</h2>
            <div style={{ fontSize: 12, color: "var(--secondary)", marginTop: 2 }}>
              {t("settings.version_fmt", { ver: appVersion })}
            </div>
          </div>
          <button type="button" className="icon-btn" onClick={onClose} aria-label={t("common.close")}>
            <X size={16} />
          </button>
        </div>

        <div className="modal-body-scroll">
          {/* Appearance & Language */}
          <div className="morandi-card">
            <div style={{ fontSize: 13.5, fontWeight: 700 }}>{t("settings.appearance")}</div>
            <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 12 }}>
              <span style={{ fontSize: 13, color: "var(--secondary)" }}>{t("settings.night_mode")}</span>
              <SegmentedPillControl
                value={
                  preferences.appearance === "light" || preferences.appearance === "dark"
                    ? preferences.appearance
                    : "system"
                }
                onChange={(val) => onUpdatePrefs({ appearance: val })}
                options={[
                  { value: "system", label: t("settings.night_mode_system") },
                  { value: "light", label: t("settings.night_mode_light") },
                  { value: "dark", label: t("settings.night_mode_dark") },
                ]}
              />
            </div>
            <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 12 }}>
              <span style={{ fontSize: 13, color: "var(--secondary)" }}>{t("settings.theme_color")}</span>
              <div className="theme-swatches">
                {PALETTE_NAMES.map((name) => {
                  const pal = resolvePalette(name, isDark);
                  const selected = preferences.theme === name;
                  return (
                    <button
                      key={name}
                      type="button"
                      className={`theme-swatch ${selected ? "selected" : ""}`}
                      style={{ background: pal.primary }}
                      onClick={() => onUpdatePrefs({ theme: name })}
                      aria-label={name}
                    >
                      {selected && <Check size={14} color={pal.onPrimary} />}
                    </button>
                  );
                })}
              </div>
            </div>
            <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 12 }}>
              <span style={{ fontSize: 13, color: "var(--secondary)" }}>{t("settings.language")}</span>
              <SegmentedPillControl
                value={
                  preferences.language === "zh-Hans" || preferences.language === "en"
                    ? preferences.language
                    : "system"
                }
                onChange={(val) => onUpdatePrefs({ language: val })}
                options={[
                  { value: "system", label: t("settings.language_system") },
                  { value: "zh-Hans", label: t("settings.language_zh") },
                  { value: "en", label: t("settings.language_en") },
                ]}
              />
            </div>
            <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 12 }}>
              <span style={{ fontSize: 13, color: "var(--secondary)" }}>{t("settings.romaji")}</span>
              <MorandiToggle
                checked={preferences.showRomaji}
                onChange={(next) => onUpdatePrefs({ showRomaji: next })}
                ariaLabel={t("settings.romaji")}
              />
            </div>
          </div>

          {/* Accompaniment Models & Generation */}
          <div className="morandi-card" id="settings-models-section" ref={modelsSectionRef}>
            <div style={{ display: "flex", alignItems: "center", justifyContent: "space-between", gap: 10 }}>
              <div style={{ fontSize: 13.5, fontWeight: 700 }}>{t("settings.accompaniment")}</div>
              <span className="badge badge-neutral tabular">
                {t("settings.generated_count", { done: accompDoneCount, total: songs.length })}
              </span>
            </div>

            <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 12 }}>
              <div>
                <div style={{ fontSize: 13, fontWeight: 600 }}>{t("settings.auto_generate")}</div>
                {!models.activeReady && (
                  <div style={{ fontSize: 11.5, color: "var(--muted)", marginTop: 2 }}>
                    {t("settings.auto_generate_need_model")}
                  </div>
                )}
              </div>
              <MorandiToggle
                checked={preferences.autoAccompaniment}
                onChange={(next) => onUpdatePrefs({ autoAccompaniment: next })}
                ariaLabel={t("settings.auto_generate")}
              />
            </div>

            <div style={{ display: "flex", flexDirection: "column", gap: 8 }}>
              {models.models.map((item) => {
                const isHt = item.spec.id === "ht-demucs";
                const isSelected = models.selectedModelId === item.spec.id;
                const st = item.state;
                return (
                  <div
                    key={item.spec.id}
                    style={{
                      padding: 12,
                      borderRadius: 12,
                      border: `1px solid ${isSelected ? "var(--primary-24)" : "var(--outline)"}`,
                      background: isSelected ? "var(--tint)" : "var(--surface-variant)",
                      display: "flex",
                      flexDirection: "column",
                      gap: 8,
                    }}
                  >
                    <div style={{ display: "flex", justifyContent: "space-between", alignItems: "flex-start", gap: 10 }}>
                      <div style={{ minWidth: 0, flex: 1 }}>
                        <div style={{ display: "flex", alignItems: "center", gap: 6, flexWrap: "wrap" }}>
                          <span style={{ fontSize: 13.5, fontWeight: 700 }}>
                            {t(isHt ? "model.ht_title" : "model.kim_title")}
                          </span>
                          {isSelected && (
                            <span className="badge badge-tint">{t("model.selected")}</span>
                          )}
                          {st.kind === "ready" && (
                            <span className="badge badge-neutral tabular">
                              <CheckCircle2 size={11} />
                              {t("model.ready_size", { size: formatBytes(st.bytes) })}
                            </span>
                          )}
                          {st.kind === "notDownloaded" && (
                            <span className="badge badge-neutral">{t("model.missing")}</span>
                          )}
                        </div>
                        <div style={{ fontSize: 12, color: "var(--secondary)", marginTop: 3, lineHeight: 1.45 }}>
                          {t(isHt ? "model.ht_desc" : "model.kim_desc")}
                        </div>
                      </div>

                      <div style={{ display: "flex", alignItems: "center", gap: 6, flexShrink: 0 }}>
                        {!isSelected && (
                          <button
                            type="button"
                            className="capsule-btn"
                            onClick={() => onSelectModel(item.spec.id)}
                          >
                            {t("model.select_active")}
                          </button>
                        )}
                        {st.kind === "notDownloaded" || st.kind === "failed" ? (
                          <button
                            type="button"
                            className="capsule-btn prominent"
                            onClick={() => onDownloadModel(item.spec.id)}
                          >
                            <Download size={13} />
                            {t("model.download")}
                          </button>
                        ) : st.kind === "downloading" || st.kind === "verifying" ? (
                          <button
                            type="button"
                            className="capsule-btn"
                            onClick={() => onCancelModelDownload(item.spec.id)}
                          >
                            {t("model.cancel")}
                          </button>
                        ) : (
                          <button
                            type="button"
                            className="icon-btn"
                            title={t("model.delete")}
                            onClick={() => setConfirmDeleteModel(item.spec.id)}
                          >
                            <Trash2 size={15} color="var(--danger)" />
                          </button>
                        )}
                      </div>
                    </div>

                    {st.kind === "downloading" && (
                      <div style={{ display: "flex", flexDirection: "column", gap: 4 }}>
                        <div style={{ fontSize: 11.5, color: "var(--secondary)" }} className="tabular">
                          {t("model.downloading_bytes", {
                            written: formatBytes(st.written),
                            total: formatBytes(st.total || item.spec.approximateBytes),
                          })}{" "}
                          · {Math.round(st.progress * 100)}%
                        </div>
                        <div style={{ height: 5, borderRadius: 999, background: "var(--surface)", overflow: "hidden" }}>
                          <div
                            style={{
                              width: `${Math.round(st.progress * 100)}%`,
                              height: "100%",
                              background: "var(--primary)",
                            }}
                          />
                        </div>
                      </div>
                    )}
                    {st.kind === "verifying" && (
                      <div style={{ fontSize: 12, color: "var(--primary)", fontWeight: 600 }}>
                        {t("model.verifying")}
                      </div>
                    )}
                    {st.kind === "failed" && (
                      <div style={{ fontSize: 12, color: "var(--danger)" }}>{st.error}</div>
                    )}
                  </div>
                );
              })}
            </div>

            <div style={{ display: "flex", alignItems: "center", justifyContent: "space-between", gap: 10 }}>
              <span
                style={{
                  fontSize: 11.5,
                  color: "var(--muted)",
                  overflow: "hidden",
                  textOverflow: "ellipsis",
                  whiteSpace: "nowrap",
                }}
                title={modelsDir}
              >
                {t("settings.models_dir", { dir: modelsDir })}
              </span>
              <button type="button" className="capsule-btn" onClick={onOpenModelsFolder}>
                <FolderOpen size={13} />
                {t("settings.open_models_dir")}
              </button>
            </div>
          </div>

          {/* Device Sync */}
          <div className="morandi-card">
            <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 12 }}>
              <div>
                <div style={{ fontSize: 13.5, fontWeight: 700 }}>{t("settings.device_sync")}</div>
                <div style={{ fontSize: 12, color: "var(--secondary)", marginTop: 2 }}>
                  {pairing.connected
                    ? t("pairing.connected", { device: pairing.phone || "Phone" })
                    : t("settings.device_sync_desc")}
                </div>
              </div>
              <button type="button" className="capsule-btn tint" onClick={onOpenPairing}>
                <Link2 size={14} />
                {t("settings.device_sync_open")}
              </button>
            </div>
          </div>

          {/* Storage */}
          <div className="morandi-card">
            <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center" }}>
              <div style={{ fontSize: 13.5, fontWeight: 700 }}>{t("settings.storage")}</div>
              <span className="badge badge-neutral tabular">
                {t("settings.storage_songs", { count: storage.trackCount })}
              </span>
            </div>
            <div
              style={{
                display: "grid",
                gridTemplateColumns: "repeat(4, 1fr)",
                gap: 8,
                fontSize: 12,
              }}
            >
              <div className="morandi-card" style={{ padding: 10, gap: 2 }}>
                <span style={{ color: "var(--muted)" }}>{t("settings.storage_original")}</span>
                <strong className="tabular">{formatBytes(storage.original)}</strong>
              </div>
              <div className="morandi-card" style={{ padding: 10, gap: 2 }}>
                <span style={{ color: "var(--muted)" }}>{t("settings.storage_accompaniment")}</span>
                <strong className="tabular">{formatBytes(storage.accompaniment)}</strong>
              </div>
              <div className="morandi-card" style={{ padding: 10, gap: 2 }}>
                <span style={{ color: "var(--muted)" }}>{t("settings.storage_cache")}</span>
                <strong className="tabular">{formatBytes(storage.cache)}</strong>
              </div>
              <div className="morandi-card" style={{ padding: 10, gap: 2 }}>
                <span style={{ color: "var(--muted)" }}>{t("settings.storage_total")}</span>
                <strong className="tabular">{formatBytes(storage.total)}</strong>
              </div>
            </div>
          </div>

          {/* Software Update */}
          <div className="morandi-card">
            <div style={{ display: "flex", justifyContent: "space-between", alignItems: "center", gap: 12 }}>
              <div>
                <div style={{ fontSize: 13.5, fontWeight: 700 }}>{t("settings.update")}</div>
                <div style={{ fontSize: 12, color: "var(--secondary)", marginTop: 2 }}>
                  {updater.kind === "idle" && t("update.current_version", { ver: appVersion })}
                  {updater.kind === "checking" && t("update.checking")}
                  {updater.kind === "upToDate" && t("update.up_to_date", { ver: updater.version })}
                  {updater.kind === "available" && t("update.new_version_found", { ver: updater.info.version })}
                  {updater.kind === "downloading" &&
                    t("update.downloading_pct", { pct: Math.round(updater.progress * 100) })}
                  {updater.kind === "verifying" && t("update.verifying")}
                  {updater.kind === "ready" && t("update.ready_launch")}
                  {updater.kind === "failed" && updater.reason}
                </div>
              </div>
              <div style={{ display: "flex", gap: 6, flexShrink: 0 }}>
                {(updater.kind === "idle" || updater.kind === "upToDate" || updater.kind === "failed") && (
                  <button type="button" className="capsule-btn" onClick={onCheckUpdates}>
                    <RefreshCw size={13} />
                    {t("update.check")}
                  </button>
                )}
                {updater.kind === "available" && (
                  <>
                    <button
                      type="button"
                      className="capsule-btn"
                      onClick={() => onOpenExternalUrl(updater.info.htmlUrl)}
                    >
                      <ExternalLink size={13} />
                      {t("update.open_github")}
                    </button>
                    {updater.info.assetUrl && (
                      <button type="button" className="capsule-btn prominent" onClick={onDownloadUpdate}>
                        <Download size={13} />
                        {t("update.download_install")}
                      </button>
                    )}
                  </>
                )}
                {updater.kind === "downloading" && (
                  <button type="button" className="capsule-btn" onClick={onCancelUpdateDownload}>
                    {t("common.cancel")}
                  </button>
                )}
                {updater.kind === "ready" && (
                  <button type="button" className="capsule-btn prominent" onClick={onLaunchUpdateInstaller}>
                    {t("update.ready_launch")}
                  </button>
                )}
              </div>
            </div>
          </div>
        </div>

        <ConfirmModal
          open={confirmDeleteModel !== null}
          title={t("model.delete_title")}
          message={t("model.delete_msg")}
          confirmLabel={t("common.delete")}
          cancelLabel={t("common.cancel")}
          danger
          onConfirm={() => {
            if (confirmDeleteModel) onDeleteModel(confirmDeleteModel);
            setConfirmDeleteModel(null);
          }}
          onCancel={() => setConfirmDeleteModel(null)}
        />
      </div>
    </div>
  );
}
