package dev.kareoke.prototype;

public enum AppTheme {
    FOREST("forest", R.color.theme_forest,
            R.style.ThemeOverlay_Kareoke_Forest, 0xFFFAF9F5, 0xFFEDF0E8),
    OCEAN("ocean", R.color.theme_ocean,
            R.style.ThemeOverlay_Kareoke_Ocean, 0xFFF5F9FC, 0xFFE7EFF7),
    IRIS("iris", R.color.theme_iris,
            R.style.ThemeOverlay_Kareoke_Iris, 0xFFFAF7FC, 0xFFF0E9F6),
    AMBER("amber", R.color.theme_amber,
            R.style.ThemeOverlay_Kareoke_Amber, 0xFFFCF8F1, 0xFFF5EBDD),
    ROSE("rose", R.color.theme_rose,
            R.style.ThemeOverlay_Kareoke_Rose, 0xFFFDF7F7, 0xFFF4E8E7),
    SLATE("slate", R.color.theme_slate,
            R.style.ThemeOverlay_Kareoke_Slate, 0xFFF7F7F6, 0xFFECEEED);

    public static final String PREFERENCE_KEY = "app_theme";

    public final String key;
    public final int accent;
    public final int overlay;
    public final int background;
    public final int surface;

    AppTheme(String key, int accent, int overlay, int background, int surface) {
        this.key = key;
        this.accent = accent;
        this.overlay = overlay;
        this.background = background;
        this.surface = surface;
    }

    public static AppTheme fromPreference(String key) {
        if ("sage".equals(key)) return FOREST;
        if ("indigo".equals(key)) return OCEAN;
        for (AppTheme theme : values()) {
            if (theme.key.equals(key)) return theme;
        }
        return FOREST;
    }
}
