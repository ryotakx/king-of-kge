export const PALETTE_NAMES = ["forest", "ocean", "iris", "amber", "rose", "slate"] as const;
export type PaletteName = (typeof PALETTE_NAMES)[number];

export interface MorandiPalette {
  name: PaletteName;
  dark: boolean;
  bg: string;
  surface: string;
  surfaceVariant: string;
  surfaceElevated: string;
  tint: string;
  primary: string;
  onPrimary: string;
  ink: string;
  secondary: string;
  muted: string;
  outline: string;
  danger: string;
  dangerTint: string;
}

type HexTuple = readonly [
  string, // bg
  string, // surface
  string, // surfaceVariant
  string, // surfaceElevated
  string, // tint
  string, // primary
  string, // onPrimary
  string, // ink
  string, // secondary
  string, // muted
  string, // outline
  string, // danger
  string, // dangerTint
];

// Exact 1:1 port of macos/Sources/DesignSystem.swift light/dark tables.
const LIGHT_TABLES: Record<PaletteName, HexTuple> = {
  forest: ["#F7F7F2", "#FFFFFF", "#ECF0E8", "#FFFFFF", "#E2EFE8", "#286B50", "#FFFFFF", "#1F2622", "#58635B", "#859188", "#DCE3DA", "#B34039", "#F7E5E4"],
  ocean: ["#F3F7FB", "#FFFFFF", "#E7EFF6", "#FFFFFF", "#DFECF5", "#315F85", "#FFFFFF", "#1E252B", "#576470", "#83919D", "#D8E3EC", "#B34039", "#F7E5E4"],
  iris: ["#F8F5FB", "#FFFFFF", "#EFEAF5", "#FFFFFF", "#EBE2F4", "#72538A", "#FFFFFF", "#25202A", "#62596B", "#8E8498", "#E2D9EC", "#B34039", "#F7E5E4"],
  amber: ["#FBF7F0", "#FFFFFF", "#F3EBD9", "#FFFFFF", "#F2E5C9", "#805A23", "#FFFFFF", "#2B231E", "#6A5B52", "#98887D", "#E9DDD0", "#B34039", "#F7E5E4"],
  rose: ["#FDF7F7", "#FFFFFF", "#F5E9E8", "#FFFFFF", "#F3E2E3", "#9B485E", "#FFFFFF", "#2C2022", "#6D5A5D", "#9A8588", "#ECDCDE", "#B34039", "#F7E5E4"],
  slate: ["#F7F7F6", "#FFFFFF", "#ECEEED", "#FFFFFF", "#E5E8E6", "#52565D", "#FFFFFF", "#202221", "#5D615F", "#8A8E8C", "#DFE2E0", "#B34039", "#F7E5E4"],
};

const DARK_TABLES: Record<PaletteName, HexTuple> = {
  forest: ["#111513", "#1B221E", "#242D28", "#202824", "#1F352B", "#72C69B", "#0C2117", "#EAEFEA", "#A4B0A7", "#6E7B72", "#2C3630", "#E27A72", "#3A2322"],
  ocean: ["#111519", "#1B2229", "#242D36", "#212931", "#1F3140", "#7DB4DE", "#0D1E2B", "#EAF0F5", "#A2B0BC", "#6E7D8A", "#2C3640", "#E27A72", "#3A2322"],
  iris: ["#151218", "#201B25", "#2B2432", "#27212E", "#32263D", "#B59BD1", "#1C1324", "#F0ECF4", "#B1A6BC", "#7D7389", "#372F40", "#E27A72", "#3A2322"],
  amber: ["#181411", "#241E19", "#302821", "#2B241E", "#3A3020", "#D2AC68", "#24150D", "#F4EEE8", "#B9ABA0", "#86786D", "#3D332B", "#E27A72", "#3A2322"],
  rose: ["#181314", "#241C1D", "#302527", "#2B2123", "#3C272B", "#E49BAB", "#2B1216", "#F5ECEE", "#BBA8AB", "#887578", "#3E3033", "#E27A72", "#3A2322"],
  slate: ["#141514", "#1E201F", "#282B2A", "#232625", "#2F3331", "#B7BBC3", "#171A18", "#EEEEEE", "#A9AEAB", "#747976", "#343836", "#E27A72", "#3A2322"],
};

export function normalizePaletteName(raw?: string | null): PaletteName {
  const lower = (raw ?? "forest").toLowerCase();
  return (PALETTE_NAMES as readonly string[]).includes(lower) ? (lower as PaletteName) : "forest";
}

export function resolveDarkMode(appearance: string, systemDark: boolean): boolean {
  if (appearance === "dark") return true;
  if (appearance === "light") return false;
  return systemDark;
}

export function resolvePalette(theme: string, dark: boolean): MorandiPalette {
  const name = normalizePaletteName(theme);
  const t = dark ? DARK_TABLES[name] : LIGHT_TABLES[name];
  return {
    name,
    dark,
    bg: t[0],
    surface: t[1],
    surfaceVariant: t[2],
    surfaceElevated: t[3],
    tint: t[4],
    primary: t[5],
    onPrimary: t[6],
    ink: t[7],
    secondary: t[8],
    muted: t[9],
    outline: t[10],
    danger: t[11],
    dangerTint: t[12],
  };
}

function hexToRgba(hex: string, alpha: number): string {
  const clean = hex.replace("#", "");
  const r = parseInt(clean.slice(0, 2), 16);
  const g = parseInt(clean.slice(2, 4), 16);
  const b = parseInt(clean.slice(4, 6), 16);
  return `rgba(${r}, ${g}, ${b}, ${alpha})`;
}

export function applyPaletteToDocument(palette: MorandiPalette): void {
  if (typeof document === "undefined") return;
  const root = document.documentElement;
  root.dataset.theme = palette.dark ? "dark" : "light";
  root.style.colorScheme = palette.dark ? "dark" : "light";
  root.style.setProperty("--bg", palette.bg);
  root.style.setProperty("--surface", palette.surface);
  root.style.setProperty("--surface-variant", palette.surfaceVariant);
  root.style.setProperty("--surface-elevated", palette.surfaceElevated);
  root.style.setProperty("--tint", palette.tint);
  root.style.setProperty("--primary", palette.primary);
  root.style.setProperty("--on-primary", palette.onPrimary);
  root.style.setProperty("--ink", palette.ink);
  root.style.setProperty("--secondary", palette.secondary);
  root.style.setProperty("--muted", palette.muted);
  root.style.setProperty("--outline", palette.outline);
  root.style.setProperty("--danger", palette.danger);
  root.style.setProperty("--danger-tint", palette.dangerTint);
  root.style.setProperty("--primary-10", hexToRgba(palette.primary, 0.1));
  root.style.setProperty("--primary-18", hexToRgba(palette.primary, 0.18));
  root.style.setProperty("--primary-24", hexToRgba(palette.primary, 0.24));
  root.style.setProperty("--danger-24", hexToRgba(palette.danger, 0.24));
  root.style.setProperty("--shadow-card", palette.dark ? "0 8px 24px rgba(0,0,0,0.45)" : "0 8px 24px rgba(15,24,20,0.08)");
  root.style.setProperty("--shadow-popover", palette.dark ? "0 14px 36px rgba(0,0,0,0.6)" : "0 14px 36px rgba(15,24,20,0.14)");
}
