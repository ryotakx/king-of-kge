import { describe, expect, it } from "vitest";
import { normalizePaletteName, PALETTE_NAMES, resolveDarkMode, resolvePalette } from "../theme/palette";

const HEX_RE = /^#[0-9A-Fa-f]{6}$/;

describe("Morandi palette system", () => {
  it("provides valid 6-digit hex colors for all 6 palettes in light and dark modes", () => {
    expect(PALETTE_NAMES).toEqual(["forest", "ocean", "iris", "amber", "rose", "slate"]);
    for (const name of PALETTE_NAMES) {
      for (const dark of [false, true]) {
        const pal = resolvePalette(name, dark);
        expect(pal.name).toBe(name);
        expect(pal.dark).toBe(dark);
        for (const field of [
          pal.bg,
          pal.surface,
          pal.surfaceVariant,
          pal.surfaceElevated,
          pal.tint,
          pal.primary,
          pal.onPrimary,
          pal.ink,
          pal.secondary,
          pal.muted,
          pal.outline,
          pal.danger,
          pal.dangerTint,
        ]) {
          expect(field, `${name} (${dark ? "dark" : "light"}) hex`).toMatch(HEX_RE);
        }
      }
    }
  });

  it("normalizes unknown palette names to forest and resolves system appearance", () => {
    expect(normalizePaletteName("unknown")).toBe("forest");
    expect(normalizePaletteName("OCEAN")).toBe("ocean");
    expect(resolveDarkMode("system", true)).toBe(true);
    expect(resolveDarkMode("system", false)).toBe(false);
    expect(resolveDarkMode("light", true)).toBe(false);
    expect(resolveDarkMode("dark", false)).toBe(true);
  });
});
