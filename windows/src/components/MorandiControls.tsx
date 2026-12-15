import React, { useEffect, useRef } from "react";

export interface SegmentedOption<T extends string> {
  value: T;
  label: string;
  disabled?: boolean;
}

export function SegmentedPillControl<T extends string>({
  options,
  value,
  onChange,
  ariaLabel,
  primaryIndicator = true,
  size = "md",
}: {
  options: SegmentedOption<T>[];
  value: T;
  onChange: (next: T) => void;
  ariaLabel?: string;
  primaryIndicator?: boolean;
  size?: "sm" | "md";
}) {
  return (
    <div
      className={`segmented-control ${primaryIndicator ? "primary-indicator" : ""} ${size === "sm" ? "sm" : ""}`}
      role="tablist"
      aria-label={ariaLabel}
    >
      {options.map((opt) => {
        const selected = opt.value === value;
        return (
          <button
            key={opt.value}
            type="button"
            role="tab"
            aria-selected={selected}
            disabled={opt.disabled}
            className={`segmented-item ${selected ? "selected" : ""}`}
            onClick={() => {
              if (!opt.disabled) onChange(opt.value);
            }}
          >
            {opt.label}
          </button>
        );
      })}
    </div>
  );
}

export function WaveformBars({ playing }: { playing: boolean }) {
  return (
    <span className={`waveform-bars ${playing ? "playing" : ""}`} aria-hidden="true">
      <span className="waveform-bar b1" />
      <span className="waveform-bar b2" />
      <span className="waveform-bar b3" />
    </span>
  );
}

export function MorandiToggle({
  checked,
  disabled,
  onChange,
  ariaLabel,
}: {
  checked: boolean;
  disabled?: boolean;
  onChange: (next: boolean) => void;
  ariaLabel?: string;
}) {
  return (
    <button
      type="button"
      role="switch"
      aria-checked={checked}
      aria-label={ariaLabel}
      disabled={disabled}
      className={`morandi-toggle ${checked ? "checked" : ""}`}
      onClick={() => onChange(!checked)}
    >
      <span className="morandi-toggle-knob" />
    </button>
  );
}

export function Popover({
  open,
  onClose,
  placement = "top",
  width,
  children,
}: {
  open: boolean;
  onClose: () => void;
  placement?: "top" | "top-left" | "top-right" | "bottom-left" | "bottom-right";
  width?: number;
  children: React.ReactNode;
}) {
  const ref = useRef<HTMLDivElement>(null);

  useEffect(() => {
    if (!open) return;
    const onPointerDown = (e: MouseEvent) => {
      if (ref.current && !ref.current.contains(e.target as Node)) {
        onClose();
      }
    };
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key === "Escape") onClose();
    };
    window.addEventListener("mousedown", onPointerDown);
    window.addEventListener("keydown", onKeyDown);
    return () => {
      window.removeEventListener("mousedown", onPointerDown);
      window.removeEventListener("keydown", onKeyDown);
    };
  }, [open, onClose]);

  if (!open) return null;
  return (
    <div
      ref={ref}
      className={`popover-panel ${placement}`}
      style={width ? { width } : undefined}
      onClick={(e) => e.stopPropagation()}
    >
      {children}
    </div>
  );
}

export function ToastPill({
  text,
  tone,
}: {
  text: string | null;
  tone: string;
}) {
  if (!text) return null;
  return (
    <div className={`toast-pill ${tone === "warning" ? "warning" : ""}`} role="status">
      {text}
    </div>
  );
}
