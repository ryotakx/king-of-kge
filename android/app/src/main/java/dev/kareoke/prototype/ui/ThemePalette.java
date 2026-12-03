package dev.kareoke.prototype.ui;

import android.content.Context;
import android.content.res.Configuration;
import dev.kareoke.prototype.AppTheme;
import dev.kareoke.prototype.R;

/**
 * Semantic Morandi color tokens across 6 themes x (light, dark) modes.
 */
public final class ThemePalette {
    public enum NightMode {
        SYSTEM("system", R.string.night_mode_system),
        LIGHT("light", R.string.night_mode_light),
        DARK("dark", R.string.night_mode_dark);

        public static final String PREFERENCE_KEY = "app_night_mode";
        public final String key;
        public final int labelRes;

        NightMode(String key, int labelRes) {
            this.key = key;
            this.labelRes = labelRes;
        }

        public static NightMode fromPreference(String key) {
            for (NightMode mode : values()) {
                if (mode.key.equals(key)) return mode;
            }
            return SYSTEM;
        }
    }

    public final AppTheme theme;
    public final boolean isDark;
    public final int bg;
    public final int surface;
    public final int surfaceVariant;
    public final int surfaceElevated;
    public final int surfaceAccentTint;
    public final int primary;
    public final int onPrimary;
    public final int ink;
    public final int inkSecondary;
    public final int inkMuted;
    public final int outlineSubtle;
    public final int danger;
    public final int dangerTint;
    public final int ripple;

    private ThemePalette(AppTheme theme, boolean isDark, int bg, int surface, int surfaceVariant,
                         int surfaceElevated, int surfaceAccentTint, int primary, int onPrimary,
                         int ink, int inkSecondary, int inkMuted, int outlineSubtle,
                         int danger, int dangerTint, int ripple) {
        this.theme = theme;
        this.isDark = isDark;
        this.bg = bg;
        this.surface = surface;
        this.surfaceVariant = surfaceVariant;
        this.surfaceElevated = surfaceElevated;
        this.surfaceAccentTint = surfaceAccentTint;
        this.primary = primary;
        this.onPrimary = onPrimary;
        this.ink = ink;
        this.inkSecondary = inkSecondary;
        this.inkMuted = inkMuted;
        this.outlineSubtle = outlineSubtle;
        this.danger = danger;
        this.dangerTint = dangerTint;
        this.ripple = ripple;
    }

    public static boolean isDarkActive(Context context, NightMode mode) {
        if (mode == NightMode.DARK) return true;
        if (mode == NightMode.LIGHT) return false;
        int uiMode = context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return uiMode == Configuration.UI_MODE_NIGHT_YES;
    }

    public static ThemePalette resolve(AppTheme theme, boolean dark) {
        AppTheme safe = theme == null ? AppTheme.FOREST : theme;
        if (dark) {
            switch (safe) {
                case OCEAN:
                    return new ThemePalette(safe, true,
                            0xFF111519, 0xFF1B2229, 0xFF242D36, 0xFF212931, 0xFF1F3140,
                            0xFF7DB4DE, 0xFF0D1E2B,
                            0xFFEAF0F5, 0xFFA2B0BC, 0xFF6E7D8A, 0xFF2C3640,
                            0xFFE27A72, 0xFF3A2322, 0x26FFFFFF);
                case IRIS:
                    return new ThemePalette(safe, true,
                            0xFF151218, 0xFF201B25, 0xFF2B2432, 0xFF27212E, 0xFF32263D,
                            0xFFB59BD1, 0xFF1C1324,
                            0xFFF0ECF4, 0xFFB1A6BC, 0xFF7D7389, 0xFF372F40,
                            0xFFE27A72, 0xFF3A2322, 0x26FFFFFF);
                case AMBER:
                    return new ThemePalette(safe, true,
                            0xFF181411, 0xFF241E19, 0xFF302821, 0xFF2B241E, 0xFF3A3020,
                            0xFFD2AC68, 0xFF24150D,
                            0xFFF4EEE8, 0xFFB9ABA0, 0xFF86786D, 0xFF3D332B,
                            0xFFE27A72, 0xFF3A2322, 0x26FFFFFF);
                case ROSE:
                    return new ThemePalette(safe, true,
                            0xFF181314, 0xFF241C1D, 0xFF302527, 0xFF2B2123, 0xFF3C272B,
                            0xFFE49BAB, 0xFF2B1216,
                            0xFFF5ECEE, 0xFFBBA8AB, 0xFF887578, 0xFF3E3033,
                            0xFFE27A72, 0xFF3A2322, 0x26FFFFFF);
                case SLATE:
                    return new ThemePalette(safe, true,
                            0xFF141514, 0xFF1E201F, 0xFF282B2A, 0xFF232625, 0xFF2F3331,
                            0xFFB7BBC3, 0xFF171A18,
                            0xFFEEEEEE, 0xFFA9AEAB, 0xFF747976, 0xFF343836,
                            0xFFE27A72, 0xFF3A2322, 0x26FFFFFF);
                case FOREST:
                default:
                    return new ThemePalette(safe, true,
                            0xFF111513, 0xFF1B221E, 0xFF242D28, 0xFF202824, 0xFF1F352B,
                            0xFF72C69B, 0xFF0C2117,
                            0xFFEAEFEA, 0xFFA4B0A7, 0xFF6E7B72, 0xFF2C3630,
                            0xFFE27A72, 0xFF3A2322, 0x26FFFFFF);
            }
        }
        switch (safe) {
            case OCEAN:
                return new ThemePalette(safe, false,
                        0xFFF3F7FB, 0xFFFFFFFF, 0xFFE7EFF6, 0xFFFFFFFF, 0xFFDFECF5,
                        0xFF315F85, 0xFFFFFFFF,
                        0xFF1E252B, 0xFF576470, 0xFF83919D, 0xFFD8E3EC,
                        0xFFB34039, 0xFFF7E5E4, 0x181E252B);
            case IRIS:
                return new ThemePalette(safe, false,
                        0xFFF8F5FB, 0xFFFFFFFF, 0xFFEFEAF5, 0xFFFFFFFF, 0xFFEBE2F4,
                        0xFF72538A, 0xFFFFFFFF,
                        0xFF25202A, 0xFF62596B, 0xFF8E8498, 0xFFE2D9EC,
                        0xFFB34039, 0xFFF7E5E4, 0x1825202A);
            case AMBER:
                return new ThemePalette(safe, false,
                        0xFFFBF7F0, 0xFFFFFFFF, 0xFFF3EBD9, 0xFFFFFFFF, 0xFFF2E5C9,
                        0xFF805A23, 0xFFFFFFFF,
                        0xFF2B231E, 0xFF6A5B52, 0xFF98887D, 0xFFE9DDD0,
                        0xFFB34039, 0xFFF7E5E4, 0x182B231E);
            case ROSE:
                return new ThemePalette(safe, false,
                        0xFFFDF7F7, 0xFFFFFFFF, 0xFFF5E9E8, 0xFFFFFFFF, 0xFFF3E2E3,
                        0xFF9B485E, 0xFFFFFFFF,
                        0xFF2C2022, 0xFF6D5A5D, 0xFF9A8588, 0xFFECDCDE,
                        0xFFB34039, 0xFFF7E5E4, 0x182C2022);
            case SLATE:
                return new ThemePalette(safe, false,
                        0xFFF7F7F6, 0xFFFFFFFF, 0xFFECEEED, 0xFFFFFFFF, 0xFFE5E8E6,
                        0xFF52565D, 0xFFFFFFFF,
                        0xFF202221, 0xFF5D615F, 0xFF8A8E8C, 0xFFDFE2E0,
                        0xFFB34039, 0xFFF7E5E4, 0x18202221);
            case FOREST:
            default:
                return new ThemePalette(safe, false,
                        0xFFF7F7F2, 0xFFFFFFFF, 0xFFECF0E8, 0xFFFFFFFF, 0xFFE2EFE8,
                        0xFF286B50, 0xFFFFFFFF,
                        0xFF1F2622, 0xFF58635B, 0xFF859188, 0xFFDCE3DA,
                        0xFFB34039, 0xFFF7E5E4, 0x181F2622);
        }
    }

    public int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | ((alpha & 0xFF) << 24);
    }
}
