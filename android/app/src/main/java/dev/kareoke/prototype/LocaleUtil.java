package dev.kareoke.prototype;

import android.content.Context;
import android.content.res.Configuration;
import androidx.annotation.StringRes;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.core.os.LocaleListCompat;
import java.util.Locale;

/**
 * Resolves the user-selected app locale for Services and background helpers.
 */
public final class LocaleUtil {
    private static volatile Context appContext;

    private LocaleUtil() {}

    public static void init(Context context) {
        if (context != null) appContext = context.getApplicationContext();
    }

    public static String appStr(@StringRes int resId, String fallback, Object... args) {
        Context ctx = appContext;
        if (ctx != null) {
            return localized(ctx).getString(resId, args);
        }
        return args.length == 0 ? fallback : String.format(Locale.US, fallback, args);
    }

    public static boolean isEnglish(Context context) {
        LocaleListCompat appLocales = AppCompatDelegate.getApplicationLocales();
        if (!appLocales.isEmpty()) {
            Locale first = appLocales.get(0);
            if (first != null) return "en".equalsIgnoreCase(first.getLanguage());
        }
        Locale configLocale = context.getResources().getConfiguration().getLocales().get(0);
        return configLocale != null && "en".equalsIgnoreCase(configLocale.getLanguage());
    }

    public static Context localized(Context context) {
        LocaleListCompat appLocales = AppCompatDelegate.getApplicationLocales();
        if (appLocales.isEmpty() || appLocales.get(0) == null) {
            return context;
        }
        Configuration config = new Configuration(context.getResources().getConfiguration());
        config.setLocale(appLocales.get(0));
        return context.createConfigurationContext(config);
    }
}
