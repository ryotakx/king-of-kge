import en from "./en.json";
import zhHans from "./zh-Hans.json";

export type TranslationKey = keyof typeof zhHans;
export type SupportedLocale = "zh-Hans" | "en";

const DICTIONARIES: Record<SupportedLocale, Record<TranslationKey, string>> = {
  "zh-Hans": zhHans,
  en,
};

export function resolveLocale(preference?: string | null): SupportedLocale {
  const pref = (preference ?? "").trim().toLowerCase();
  if (pref.startsWith("en")) return "en";
  if (pref.startsWith("zh")) return "zh-Hans";
  if (typeof navigator !== "undefined" && navigator.language) {
    return navigator.language.toLowerCase().startsWith("en") ? "en" : "zh-Hans";
  }
  return "zh-Hans";
}

export function translate(
  locale: SupportedLocale,
  key: TranslationKey,
  params?: Record<string, string | number>,
): string {
  const dict = DICTIONARIES[locale] ?? DICTIONARIES["zh-Hans"];
  let template = dict[key] ?? DICTIONARIES["zh-Hans"][key] ?? key;
  if (params) {
    for (const [k, v] of Object.entries(params)) {
      template = template.replaceAll(`{${k}}`, String(v));
    }
  }
  return template;
}

export { en, zhHans };
