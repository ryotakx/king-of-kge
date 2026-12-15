import { describe, expect, it } from "vitest";
import { en, translate, zhHans, type TranslationKey } from "../i18n";

function extractPlaceholders(value: string): string[] {
  return Array.from(value.matchAll(/\{([a-zA-Z0-9_]+)\}/g))
    .map((m) => m[1])
    .sort();
}

describe("Windows EN/ZH i18n parity", () => {
  it("has identical keys in en.json and zh-Hans.json with no empty strings", () => {
    const zhKeys = Object.keys(zhHans).sort();
    const enKeys = Object.keys(en).sort();
    expect(enKeys).toEqual(zhKeys);

    for (const key of zhKeys as TranslationKey[]) {
      expect(zhHans[key].trim().length, `empty zh value for ${key}`).toBeGreaterThan(0);
      expect(en[key].trim().length, `empty en value for ${key}`).toBeGreaterThan(0);
      expect(
        extractPlaceholders(en[key]),
        `placeholder mismatch for key "${key}"`,
      ).toEqual(extractPlaceholders(zhHans[key]));
    }
  });

  it("interpolates placeholders deterministically", () => {
    expect(translate("zh-Hans", "sidebar.count_total", { total: 12 })).toBe("共 12 首");
    expect(translate("en", "sidebar.count_total", { total: 12 })).toBe("12 songs");
  });
});
