/*
 * Copyright 2026 Nyandex contributors.
 *
 * Nyandex: Yandex Music patches for Morphe Patcher.
 * Licensed under the GNU General Public License v3.0; see LICENSE and NOTICE.
 */

package app.nyandex.extension.yandexmusic.settings;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import java.util.Locale;

/**
 * Preferences of the Nyandex settings page, stored in the app's own private storage.
 */
@SuppressWarnings("unused")
public final class NyandexSettings {
    static final String TAG = "NyandexSettings";
    /**
     * The stock activity the patch turns into the settings page (see {@link NyandexSettingsActivity}).
     * Keep in sync with {@code HOST_ACTIVITY} in NyandexSettingsPatch.
     */
    static final String HOST_ACTIVITY = "ru.yandex.music.debug.DebugSettingsActivity";
    static final String PREFERENCES = "nyandex";
    static final String HIDDEN_TAB_PREFIX = "hide_tab_";
    static final String TAB_TOUCH_AREA_KEY = "tab_touch_area";
    static final String HIDE_PROMO_KEY = "hide_promo_blocks";
    static final String HIDE_OFFERS_KEY = "hide_offer_blocks";

    /** Keys read by the LRCLIB lyrics extension (LrcLibLyrics). */
    static final String LYRICS_OFFSET_KEY = "lyrics_offset_ms";
    static final String LYRICS_PREFETCH_KEY = "lyrics_prefetch";
    static final String LYRICS_CACHE_LIMIT_KEY = "lyrics_cache_limit";
    static final String LYRICS_DOWNLOAD_KEY = "lyrics_download_with_tracks";
    static final String LYRICS_KEEP_DOWNLOADED_KEY = "lyrics_keep_downloaded";
    /** Choices for the number of lyrics kept on disk; 0 keeps none. Must contain the default. */
    static final int[] LYRICS_CACHE_LIMITS = {0, 500, 1000, 3000, 10000};
    static final int LYRICS_CACHE_LIMIT_DEFAULT = 3000;
    static final int LYRICS_OFFSET_STEP_MS = 100;
    static final int LYRICS_OFFSET_LIMIT_MS = 5000;
    static final String LYRICS_CLASS = "app.nyandex.extension.yandexmusic.lyrics.LrcLibLyrics";

    /** Keys read by the haptics extension (HapticsHook). */
    static final String HAPTICS_CLASS = "app.nyandex.extension.yandexmusic.haptics.HapticsHook";
    static final String HAPTICS_BUTTONS_KEY = "haptics_buttons";
    static final String HAPTICS_OTHER_TAPS_KEY = "haptics_other_taps";
    static final String HAPTICS_LONG_PRESS_KEY = "haptics_long_press";
    static final String HAPTICS_REFRESH_KEY = "haptics_refresh";

    /** Keys read by the F_ckCensor and Navidrome extensions (Fcensor, Navidrome). */
    static final String FCENSOR_CLASS = "app.nyandex.extension.yandexmusic.fcensor.Fcensor";
    static final String NAVIDROME_CLASS = "app.nyandex.extension.yandexmusic.fcensor.Navidrome";
    static final String APPLE_COVERS_CLASS = "app.nyandex.extension.yandexmusic.covers.AppleMusicCovers";
    static final String GAPLESS_CLASS = "app.nyandex.extension.yandexmusic.gapless.GaplessPlayback";
    static final String FCENSOR_ENABLED_KEY = "fcensor_enabled";
    static final String FCENSOR_DLC_KEY = "fcensor_dlc_enabled";
    static final String FCENSOR_BADGE_KEY = "fcensor_badge";
    static final String APPLE_COVERS_KEY = "apple_music_covers";
    static final String GAPLESS_ENABLED_KEY = "gapless_playback";
    static final String NAVIDROME_ENABLED_KEY = "navidrome_enabled";
    static final String NAVIDROME_URL_KEY = "navidrome_url";
    static final String NAVIDROME_USER_KEY = "navidrome_user";
    static final String NAVIDROME_SALT_KEY = "navidrome_salt";
    static final String NAVIDROME_TOKEN_KEY = "navidrome_token";
    static final String NAVIDROME_RAW_KEY = "navidrome_raw";

    /**
     * Bottom bar tabs, by the name of the app's tab enum constant, in bar order.
     * Each entry: {enum name, English label, Russian label}.
     */
    static final String[][] BOTTOM_TABS = {
            {"WAVE", "My Vibe", "Моя волна"},
            {"LANDING", "Main", "Главное"},
            {"PODCASTS", "Podcasts and books", "Подкасты и книги"},
            {"CONCERTS", "Concerts", "Концерты"},
            {"KIDS", "For kids", "Детям"},
            {"MY_MUSIC", "Collection", "Коллекция"},
    };

    private static volatile Context context;

    private NyandexSettings() {
    }

    /**
     * Whether the «Скрыть вкладки нижней панели» patch is applied. The patch replaces this method so it
     * returns true; the settings page shows the tab section only then.
     */
    public static boolean bottomTabsAvailable() {
        return false;
    }

    static Context context() {
        Context current = context;
        if (current != null) return current;
        try {
            // The application object of the current process; a public, unrestricted hidden API.
            Object application = Class.forName("android.app.ActivityThread")
                    .getMethod("currentApplication")
                    .invoke(null);
            if (application instanceof Context) {
                current = ((Context) application).getApplicationContext();
                context = current;
            }
        } catch (Throwable throwable) {
            Log.e(TAG, "No application context", throwable);
        }
        return current;
    }

    static SharedPreferences preferences() {
        Context current = context();
        return current == null ? null : current.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE);
    }

    /**
     * Whether the «Скрыть рекламу и промо» patch is applied. The patch replaces this method so it
     * returns true; the settings page shows the promo section only then.
     */
    public static boolean promoAvailable() {
        return false;
    }

    static boolean hidePromo() {
        SharedPreferences preferences = preferences();
        return preferences == null || preferences.getBoolean(HIDE_PROMO_KEY, true);
    }

    static boolean hideOffers() {
        SharedPreferences preferences = preferences();
        return preferences == null || preferences.getBoolean(HIDE_OFFERS_KEY, true);
    }

    static void setHidePromo(boolean hide) {
        SharedPreferences preferences = preferences();
        if (preferences != null) preferences.edit().putBoolean(HIDE_PROMO_KEY, hide).apply();
    }

    static void setHideOffers(boolean hide) {
        SharedPreferences preferences = preferences();
        if (preferences != null) preferences.edit().putBoolean(HIDE_OFFERS_KEY, hide).apply();
    }

    /** Whether a touch anywhere in a tab's share of the bottom bar counts as a tap on the tab. */
    static boolean tabTouchArea() {
        SharedPreferences preferences = preferences();
        return preferences == null || preferences.getBoolean(TAB_TOUCH_AREA_KEY, true);
    }

    static void setTabTouchArea(boolean enabled) {
        SharedPreferences preferences = preferences();
        if (preferences != null) preferences.edit().putBoolean(TAB_TOUCH_AREA_KEY, enabled).apply();
    }

    static boolean isTabHidden(SharedPreferences preferences, String tab) {
        return preferences.getBoolean(HIDDEN_TAB_PREFIX + tab, false);
    }

    static void setTabHidden(String tab, boolean hidden) {
        SharedPreferences preferences = preferences();
        if (preferences != null) preferences.edit().putBoolean(HIDDEN_TAB_PREFIX + tab, hidden).apply();
    }

    /** Whether the «Тактильный отклик» patch is applied (its extension class is in the app). */
    static boolean hapticsAvailable() {
        return classPresent(HAPTICS_CLASS);
    }

    /** Whether an extension class is in the app, that is, whether its patch is applied. */
    private static boolean classPresent(String name) {
        try {
            Class.forName(name);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Whether the F_ckCensor patch is applied (its extension class is in the app). */
    static boolean fcensorAvailable() {
        return classPresent(FCENSOR_CLASS);
    }

    static void reloadFcensor() {
        try {
            Class.forName(FCENSOR_CLASS).getMethod("reloadAsync").invoke(null);
        } catch (Throwable ignored) {
        }
    }

    static boolean appleCoversAvailable() {
        return classPresent(APPLE_COVERS_CLASS);
    }

    static boolean gaplessAvailable() {
        return classPresent(GAPLESS_CLASS);
    }

    static int clearAppleCoversCache() {
        try {
            Object result = Class.forName(APPLE_COVERS_CLASS).getMethod("clearCache").invoke(null);
            return result instanceof Integer ? (Integer) result : 0;
        } catch (Throwable ignored) {
            return -1;
        }
    }

    static boolean preference(String key, boolean fallback) {
        SharedPreferences preferences = preferences();
        return preferences == null ? fallback : preferences.getBoolean(key, fallback);
    }

    static void setPreference(String key, boolean value) {
        SharedPreferences preferences = preferences();
        if (preferences != null) preferences.edit().putBoolean(key, value).apply();
    }

    static String stringPreference(String key, String fallback) {
        SharedPreferences preferences = preferences();
        return preferences == null ? fallback : preferences.getString(key, fallback);
    }

    static void setStringPreference(String key, String value) {
        SharedPreferences preferences = preferences();
        if (preferences != null) preferences.edit().putString(key, value).apply();
    }

    static boolean navidromeHasPassword() {
        String salt = stringPreference(NAVIDROME_SALT_KEY, "");
        String token = stringPreference(NAVIDROME_TOKEN_KEY, "");
        return salt != null && !salt.isEmpty() && token != null && !token.isEmpty();
    }

    static void setNavidromePassword(String password) {
        SharedPreferences preferences = preferences();
        if (preferences == null) return;
        if (password == null || password.isEmpty()) {
            preferences.edit()
                    .remove(NAVIDROME_SALT_KEY)
                    .remove(NAVIDROME_TOKEN_KEY)
                    .apply();
            return;
        }
        String salt = randomSalt();
        String token = md5Hex(password + salt);
        preferences.edit()
                .putString(NAVIDROME_SALT_KEY, salt)
                .putString(NAVIDROME_TOKEN_KEY, token)
                .commit();
    }

    static String normalizeServerUrl(String raw) {
        if (raw == null) return "";
        String value = raw.trim();
        if (value.isEmpty()) return "";
        if (!value.contains("://")) value = "https://" + value;
        while (value.endsWith("/")) value = value.substring(0, value.length() - 1);
        if (value.toLowerCase(Locale.ROOT).endsWith("/rest")) {
            value = value.substring(0, value.length() - 5);
        }
        while (value.endsWith("/")) value = value.substring(0, value.length() - 1);
        return value;
    }

    static String syncNavidrome() {
        try {
            Class<?> navidrome = Class.forName(NAVIDROME_CLASS);
            return String.valueOf(navidrome.getMethod("syncNow").invoke(null));
        } catch (Throwable throwable) {
            Log.e(TAG, "Navidrome sync failed", throwable);
            return "ERR:" + throwable.getMessage();
        }
    }

    static int navidromeIndexedCount() {
        try {
            Class<?> navidrome = Class.forName(NAVIDROME_CLASS);
            return (Integer) navidrome.getMethod("indexedCount").invoke(null);
        } catch (Throwable ignored) {
            return 0;
        }
    }

    static int navidromeIndexedAlbumCount() {
        try {
            Class<?> navidrome = Class.forName(NAVIDROME_CLASS);
            return (Integer) navidrome.getMethod("indexedAlbumCount").invoke(null);
        } catch (Throwable ignored) {
            return 0;
        }
    }

    static String navidromeLastError() {
        try {
            Class<?> navidrome = Class.forName(NAVIDROME_CLASS);
            Object result = navidrome.getMethod("lastError").invoke(null);
            return result == null ? null : String.valueOf(result);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String randomSalt() {
        final String alphabet = "0123456789abcdefghijklmnopqrstuvwxyz";
        java.security.SecureRandom random = new java.security.SecureRandom();
        StringBuilder sb = new StringBuilder(12);
        for (int i = 0; i < 12; i++) {
            sb.append(alphabet.charAt(random.nextInt(alphabet.length())));
        }
        return sb.toString();
    }

    private static String md5Hex(String input) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("MD5");
            byte[] digest = md.digest(input.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                int v = b & 0xFF;
                if (v < 16) hex.append('0');
                hex.append(Integer.toHexString(v));
            }
            return hex.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** The lyrics extension class, present only when the «Тексты песен из LRCLIB» patch is applied. */
    static Class<?> lyricsClass() {
        try {
            return Class.forName(LYRICS_CLASS);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** Call a public static no-argument int method of the lyrics extension, or return -1. */
    static int callLyrics(String method) {
        try {
            Class<?> lyrics = lyricsClass();
            return lyrics == null ? -1 : (Integer) lyrics.getMethod(method).invoke(null);
        } catch (Throwable throwable) {
            Log.e(TAG, "Lyrics call " + method + " failed", throwable);
            return -1;
        }
    }

    static int lyricsOffset() {
        SharedPreferences preferences = preferences();
        return preferences == null ? 0 : preferences.getInt(LYRICS_OFFSET_KEY, 0);
    }

    static void setLyricsOffset(int offsetMs) {
        SharedPreferences preferences = preferences();
        if (preferences != null) preferences.edit().putInt(LYRICS_OFFSET_KEY, offsetMs).apply();
    }

    static int lyricsCacheLimit() {
        SharedPreferences preferences = preferences();
        return preferences == null
                ? LYRICS_CACHE_LIMIT_DEFAULT
                : preferences.getInt(LYRICS_CACHE_LIMIT_KEY, LYRICS_CACHE_LIMIT_DEFAULT);
    }

    /** Store the limit synchronously: the lyrics extension trims its cache right after. */
    static void setLyricsCacheLimit(int limit) {
        SharedPreferences preferences = preferences();
        if (preferences != null) preferences.edit().putInt(LYRICS_CACHE_LIMIT_KEY, limit).commit();
    }

    static boolean lyricsDownloadWithTracks() {
        SharedPreferences preferences = preferences();
        return preferences == null || preferences.getBoolean(LYRICS_DOWNLOAD_KEY, true);
    }

    static void setLyricsDownloadWithTracks(boolean enabled) {
        SharedPreferences preferences = preferences();
        if (preferences != null) preferences.edit().putBoolean(LYRICS_DOWNLOAD_KEY, enabled).apply();
    }

    static boolean lyricsKeepDownloaded() {
        SharedPreferences preferences = preferences();
        return preferences == null || preferences.getBoolean(LYRICS_KEEP_DOWNLOADED_KEY, true);
    }

    /** Stored synchronously: the lyrics extension moves its files right after. */
    static void setLyricsKeepDownloaded(boolean enabled) {
        SharedPreferences preferences = preferences();
        if (preferences != null) preferences.edit().putBoolean(LYRICS_KEEP_DOWNLOADED_KEY, enabled).commit();
    }

    static boolean lyricsPrefetch() {
        SharedPreferences preferences = preferences();
        return preferences == null || preferences.getBoolean(LYRICS_PREFETCH_KEY, true);
    }

    static void setLyricsPrefetch(boolean enabled) {
        SharedPreferences preferences = preferences();
        if (preferences != null) preferences.edit().putBoolean(LYRICS_PREFETCH_KEY, enabled).apply();
    }

    /** The Nyandex bundle version; the settings patch makes this return it. */
    public static String version() {
        return null;
    }

    static boolean isRussian() {
        return "ru".equals(Locale.getDefault().getLanguage());
    }

    static String text(String english, String russian) {
        return isRussian() ? russian : english;
    }
}
