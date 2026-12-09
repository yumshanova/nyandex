/*
 * Copyright 2026 Nyandex contributors.
 *
 * Nyandex: Yandex Music patches for Morphe Patcher.
 * Licensed under the GNU General Public License v3.0; see LICENSE and NOTICE.
 */

package app.nyandex.extension.yandexmusic.fcensor;

import java.util.Locale;

/**
 * Pure Java constants and helpers for F_ckCensor list sources and audio stream formats.
 * No Android dependencies so JVM unit tests can exercise it directly.
 */
public final class FcensorCore {
    public static final String PRIMARY_LIST_URL =
            "https://raw.githubusercontent.com/fcensor-data/FkCensorData/refs/heads/main/list_v2.json";
    public static final String DLC_LIST_URL =
            "https://raw.githubusercontent.com/yumshanova/FckCensorData/refs/heads/main/list_v2.json";

    private FcensorCore() {
    }

    public static final class AudioFormat {
        public final String quality;
        public final String codec;
        public final int bitrate;

        AudioFormat(String quality, String codec, int bitrate) {
            this.quality = quality;
            this.codec = codec;
            this.bitrate = bitrate;
        }
    }

    /** Infers stream quality, codec, and bitrate from the replacement URL extension. */
    public static AudioFormat audioFormatForUrl(String url) {
        if (url != null) {
            String path = url;
            int query = path.indexOf('?');
            if (query >= 0) path = path.substring(0, query);
            int hash = path.indexOf('#');
            if (hash >= 0) path = path.substring(0, hash);
            String lower = path.toLowerCase(Locale.ROOT);
            if (lower.endsWith(".flac")) {
                return new AudioFormat("lossless", "flac", 1000);
            }
            if (lower.endsWith(".m4a") || lower.endsWith(".aac") || lower.endsWith(".mp4")) {
                return new AudioFormat("hq", "aac", 320);
            }
            if (lower.endsWith(".ogg") || lower.endsWith(".opus")) {
                return new AudioFormat("hq", "ogg", 320);
            }
        }
        return new AudioFormat("hq", "mp3", 320);
    }
}
