/*
 * Copyright 2026 Nyandex contributors.
 *
 * Nyandex: Yandex Music patches for Morphe Patcher.
 * Licensed under the GNU General Public License v3.0; see LICENSE and NOTICE.
 */

package app.nyandex.extension.yandexmusic.covers;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure Java Apple Music animated album cover lookup and HTML/JSON parser.
 * No Android framework dependencies so it runs directly in JVM unit tests.
 */
public final class AppleMusicCoversCore {
    public static final String ITUNES_SEARCH_BASE =
            "https://itunes.apple.com/search?entity=album&limit=15&term=";
    public static final String ITUNES_LOOKUP_BASE =
            "https://itunes.apple.com/lookup?entity=album&limit=200&id=";
    public static final String APPLE_SEARCH_BASE =
            "https://music.apple.com/us/search?term=";
    public static final String CACHE_MAGIC = "nyandex-apple-cover-1";
    public static final String CACHE_NONE = "NONE";

    private static final Pattern SERIALIZED_SERVER_DATA = Pattern.compile(
            "<script[^>]*\\bid\\s*=\\s*[\"']serialized-server-data[\"'][^>]*>(.*?)</script>",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    private static final Pattern BRACKET_SEGMENT = Pattern.compile("\\s*[(\\[]([^()\\[\\]]*)[)\\]]");
    private static final Pattern TRAILING_HYPHEN_VARIANT = Pattern.compile(
            "\\s+[-\\u2013\\u2014]\\s+(ep|single|deluxe.*|remaster.*|expanded.*|anniversary.*|explicit|clean|live.*)$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern NON_WORD = Pattern.compile("[^\\p{L}\\p{N}]+");
    private static final Pattern DIACRITICS = Pattern.compile("\\p{M}+");

    private static final Set<String> EDITION_WORDS = new HashSet<>(Arrays.asList(
            "deluxe", "edition", "version", "remaster", "remastered", "expanded",
            "anniversary", "explicit", "clean", "bonus", "track", "tracks",
            "special", "super", "complete", "standard", "ep", "single",
            "live", "acoustic", "instrumental", "pt", "part"));

    private AppleMusicCoversCore() {
    }

    /** Build an iTunes Album Search API URL for the given artist and album title. */
    public static String buildItunesSearchUrl(String artist, String album) {
        String cleanAlbum = stripEditionForQuery(album);
        String cleanArtist = safeTrim(artist);
        String term;
        if (!cleanArtist.isEmpty() && !cleanAlbum.isEmpty()) {
            term = cleanArtist + " " + cleanAlbum;
        } else {
            term = !cleanAlbum.isEmpty() ? cleanAlbum : cleanArtist;
        }
        return ITUNES_SEARCH_BASE + urlEncode(term);
    }

    /** Build an iTunes artist discography lookup URL for the given iTunes artist id. */
    public static String buildArtistAlbumsLookupUrl(long artistId) {
        return ITUNES_LOOKUP_BASE + artistId;
    }

    /** Build an Apple Music web search URL for the given artist and album title. */
    public static String buildWebSearchUrl(String artist, String album) {
        String cleanAlbum = stripEditionForQuery(album);
        String cleanArtist = safeTrim(artist);
        String term = !cleanArtist.isEmpty() && !cleanAlbum.isEmpty()
                ? cleanArtist + " " + cleanAlbum
                : (!cleanAlbum.isEmpty() ? cleanAlbum : cleanArtist);
        return APPLE_SEARCH_BASE + urlEncode(term);
    }

    /** Pick the best matching Apple Music artist ID from an iTunes Search JSON response. */
    public static long pickBestArtistId(String itunesJson, String targetArtist) {
        if (itunesJson == null || itunesJson.isEmpty() || targetArtist == null || targetArtist.trim().isEmpty()) {
            return -1L;
        }
        Object parsed;
        try {
            parsed = parseJson(itunesJson);
        } catch (IllegalArgumentException ignored) {
            return -1L;
        }
        if (!(parsed instanceof Map)) return -1L;
        Object rawResults = ((Map<?, ?>) parsed).get("results");
        if (!(rawResults instanceof List)) return -1L;

        String artistNorm = normalizeFull(targetArtist);
        List<String> artistTokens = tokenize(artistNorm);
        if (artistTokens.isEmpty()) return -1L;

        long bestId = -1L;
        int bestScore = 0;
        for (Object item : (List<?>) rawResults) {
            if (!(item instanceof Map)) continue;
            Map<?, ?> entry = (Map<?, ?>) item;
            Object idObj = entry.get("artistId");
            if (!(idObj instanceof Number)) continue;
            long id = ((Number) idObj).longValue();
            if (id <= 0) continue;
            int score = scoreArtist(artistNorm, artistTokens, asString(entry.get("artistName")));
            if (score > bestScore) {
                bestScore = score;
                bestId = id;
            }
        }
        return bestScore >= 40 ? bestId : -1L;
    }

    /** Fallback parser for {@code music.apple.com/us/search?term=...} HTML pages. */
    public static String pickAlbumUrlFromWebSearchHtml(String html, String targetArtist, String targetAlbum) {
        if (html == null || html.isEmpty() || targetAlbum == null || targetAlbum.trim().isEmpty()) {
            return null;
        }
        String jsonText = extractSerializedServerData(html);
        if (jsonText == null || jsonText.isEmpty()) return null;
        Object parsed;
        try {
            parsed = parseJson(jsonText);
        } catch (IllegalArgumentException ignored) {
            return null;
        }

        String rawAlbumNorm = normalizeFull(targetAlbum);
        String coreAlbumNorm = normalizeCore(targetAlbum);
        String artistNorm = normalizeFull(targetArtist);
        List<String> artistTokens = tokenize(artistNorm);

        List<Map<?, ?>> candidates = new ArrayList<>();
        collectWebAlbumHits(parsed, candidates);

        String bestUrl = null;
        int bestScore = -1;
        for (Map<?, ?> item : candidates) {
            String title = asString(item.get("title"));
            Object cdObj = item.get("contentDescriptor");
            if (!(cdObj instanceof Map) || title == null) continue;
            String url = asString(((Map<?, ?>) cdObj).get("url"));
            if (url == null || !url.contains("music.apple.com/")) continue;

            int albumScore = scoreAlbum(rawAlbumNorm, coreAlbumNorm, title);
            if (albumScore < 70) continue;

            String candArtist = joinSubtitleTitles(item.get("subtitleLinks"));
            int artistScore = candArtist.isEmpty() ? 25 : scoreArtist(artistNorm, artistTokens, candArtist);
            if (!artistTokens.isEmpty() && !candArtist.isEmpty() && artistScore <= 0) continue;

            int total = albumScore + artistScore;
            if (total > bestScore) {
                bestScore = total;
                bestUrl = url;
            }
        }
        return bestUrl;
    }

    private static void collectWebAlbumHits(Object node, List<Map<?, ?>> out) {
        if (node instanceof Map) {
            Map<?, ?> map = (Map<?, ?>) node;
            Object cdObj = map.get("contentDescriptor");
            if (cdObj instanceof Map && "album".equals(((Map<?, ?>) cdObj).get("kind"))) {
                out.add(map);
            }
            for (Object val : map.values()) {
                collectWebAlbumHits(val, out);
            }
        } else if (node instanceof List) {
            for (Object item : (List<?>) node) {
                collectWebAlbumHits(item, out);
            }
        }
    }

    private static String joinSubtitleTitles(Object subtitleLinks) {
        if (!(subtitleLinks instanceof List)) return "";
        StringBuilder sb = new StringBuilder();
        for (Object sub : (List<?>) subtitleLinks) {
            if (!(sub instanceof Map)) continue;
            String t = asString(((Map<?, ?>) sub).get("title"));
            if (t != null && !t.trim().isEmpty()) {
                if (sb.length() > 0) sb.append(", ");
                sb.append(t.trim());
            }
        }
        return sb.toString();
    }

    /** Pick the best matching Apple Music album page URL from iTunes Search API JSON. */
    public static String pickBestAlbumUrl(String itunesJson, String targetArtist, String targetAlbum) {
        if (itunesJson == null || itunesJson.isEmpty() || targetAlbum == null || targetAlbum.trim().isEmpty()) {
            return null;
        }
        Object parsed;
        try {
            parsed = parseJson(itunesJson);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
        if (!(parsed instanceof Map)) return null;
        Object rawResults = ((Map<?, ?>) parsed).get("results");
        if (!(rawResults instanceof List)) return null;

        String rawAlbumNorm = normalizeFull(targetAlbum);
        String coreAlbumNorm = normalizeCore(targetAlbum);
        String artistNorm = normalizeFull(targetArtist);
        List<String> artistTokens = tokenize(artistNorm);

        String bestUrl = null;
        int bestScore = -1;

        for (Object item : (List<?>) rawResults) {
            if (!(item instanceof Map)) continue;
            Map<?, ?> entry = (Map<?, ?>) item;
            String viewUrl = asString(entry.get("collectionViewUrl"));
            if (viewUrl == null || !viewUrl.contains("music.apple.com/")) continue;

            String candAlbum = asString(entry.get("collectionName"));
            String candArtist = asString(entry.get("artistName"));
            if (candAlbum == null || candAlbum.isEmpty()) continue;

            int artistScore = scoreArtist(artistNorm, artistTokens, candArtist);
            if (!artistTokens.isEmpty() && artistScore <= 0) {
                continue;
            }

            int albumScore = scoreAlbum(rawAlbumNorm, coreAlbumNorm, candAlbum);
            if (albumScore <= 0) {
                continue;
            }

            int penalty = looksLikeTribute(candArtist, candAlbum, artistNorm, rawAlbumNorm) ? 80 : 0;
            int total = artistScore + albumScore - penalty;
            int minThreshold = artistTokens.isEmpty() ? 90 : 75;
            if (total >= minThreshold && total > bestScore) {
                bestScore = total;
                bestUrl = viewUrl;
            }
        }
        return bestUrl;
    }

    /**
     * Extract the Apple Music animated cover HLS playlist URL ({@code .m3u8}) from album page HTML.
     * Prefers {@code motionDetailSquare} (1:1) over {@code motionDetailTall} (3:4), inspected strictly
     * on the album's own header item ({@code data[0].data.sections[0].items[0]}) so recommendation
     * carousels on the same page are never confused with the album itself.
     */
    public static String extractAnimatedCoverUrl(String html) {
        if (html == null || html.isEmpty()) return null;
        String jsonText = extractSerializedServerData(html);
        if (jsonText == null || jsonText.isEmpty()) return null;
        return extractAnimatedCoverUrlFromJson(jsonText);
    }

    /** Extract animated cover URL directly from the {@code serialized-server-data} JSON payload. */
    public static String extractAnimatedCoverUrlFromJson(String jsonText) {
        if (jsonText == null || jsonText.isEmpty()) return null;
        Map<?, ?> headerItem;
        try {
            headerItem = new JsonReader(jsonText).parseHeaderItemOnly();
        } catch (IllegalArgumentException ignored) {
            return null;
        }
        if (headerItem == null) return null;

        String square = extractVideoFromNode(headerItem.get("videoArtwork"), "motionDetailSquare");
        if (isValidHlsUrl(square)) return square;

        String tall = extractVideoFromNode(headerItem.get("tallVideoArtwork"), "motionDetailTall");
        if (isValidHlsUrl(tall)) return tall;

        return null;
    }

    private static String extractSerializedServerData(String html) {
        int searchFrom = 0;
        while (searchFrom < html.length()) {
            int idPos = html.indexOf("serialized-server-data", searchFrom);
            if (idPos < 0) break;
            int openTag = html.lastIndexOf('<', idPos);
            int closeTag = html.indexOf('>', idPos);
            if (openTag >= 0 && closeTag > idPos) {
                int betweenClose = html.indexOf('>', openTag);
                if (betweenClose == closeTag
                        && html.regionMatches(true, openTag, "<script", 0, 7)) {
                    int endScript = indexOfIgnoreCase(html, "</script", closeTag + 1);
                    if (endScript > closeTag) {
                        return html.substring(closeTag + 1, endScript);
                    }
                }
            }
            searchFrom = idPos + 22;
        }
        Matcher matcher = SERIALIZED_SERVER_DATA.matcher(html);
        return matcher.find() ? matcher.group(1) : null;
    }

    private static int indexOfIgnoreCase(String haystack, String needle, int fromIndex) {
        int limit = haystack.length() - needle.length();
        for (int i = Math.max(0, fromIndex); i <= limit; i++) {
            if (haystack.regionMatches(true, i, needle, 0, needle.length())) {
                return i;
            }
        }
        return -1;
    }

    /** Normalized cache key for an (artist, album) pair. */
    public static String cacheKey(String artist, String album) {
        String a = normalizeFull(artist);
        String b = normalizeCore(album);
        if (b.isEmpty()) b = normalizeFull(album);
        return a + "|" + b;
    }

    /** Deterministic filesystem-safe file name for a cache key. */
    public static String cacheFileName(String key) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(key.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2 + 4);
            for (byte b : digest) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16));
                hex.append(Character.forDigit(b & 0xF, 16));
            }
            return hex.append(".txt").toString();
        } catch (Exception ignored) {
            return Integer.toHexString(key.hashCode()) + ".txt";
        }
    }

    /** Encode an animated cover lookup result for disk caching ({@code null} stores negative miss). */
    public static String encodeCacheEntry(String urlOrNull, long timestampMs) {
        String payload = isValidHlsUrl(urlOrNull) ? urlOrNull : CACHE_NONE;
        return CACHE_MAGIC + "\n" + timestampMs + "\n" + payload + "\n";
    }

    /**
     * Decode a disk cache entry.
     *
     * @return The cached URL, {@link #CACHE_NONE} for a fresh miss, or {@code null} if expired/corrupt.
     */
    public static String decodeCacheEntry(String raw, long nowMs, long missTtlMs, long hitTtlMs) {
        if (raw == null || raw.isEmpty()) return null;
        String[] lines = raw.split("\\r?\\n");
        if (lines.length < 3 || !CACHE_MAGIC.equals(lines[0])) return null;
        long savedAt;
        try {
            savedAt = Long.parseLong(lines[1].trim());
        } catch (NumberFormatException ignored) {
            return null;
        }
        long age = nowMs - savedAt;
        if (age < 0) age = 0;
        String payload = lines[2].trim();
        if (CACHE_NONE.equals(payload)) {
            return age <= missTtlMs ? CACHE_NONE : null;
        }
        if (isValidHlsUrl(payload)) {
            return age <= hitTtlMs ? payload : null;
        }
        return null;
    }

    /** Pick the primary artist name from a formatted string or first item. */
    public static String cleanArtistName(String raw) {
        if (raw == null) return "";
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return "";
        int comma = trimmed.indexOf(',');
        if (comma > 0) {
            String first = trimmed.substring(0, comma).trim();
            if (!first.isEmpty()) return first;
        }
        return trimmed;
    }

    static boolean isValidHlsUrl(String url) {
        return url != null && url.startsWith("https://") && url.contains(".m3u8");
    }

    private static String extractVideoFromNode(Object artworkNode, String motionKey) {
        if (!(artworkNode instanceof Map)) return null;
        Map<?, ?> artworkMap = (Map<?, ?>) artworkNode;
        Object dictObj = artworkMap.get("dictionary");
        Map<?, ?> container = dictObj instanceof Map ? (Map<?, ?>) dictObj : artworkMap;
        Object motionObj = container.get(motionKey);
        if (!(motionObj instanceof Map)) return null;
        return asString(((Map<?, ?>) motionObj).get("video"));
    }

    private static int scoreArtist(String targetNorm, List<String> targetTokens, String candArtist) {
        if (targetTokens.isEmpty()) return 20;
        if (candArtist == null || candArtist.trim().isEmpty()) return 0;
        String candNorm = normalizeFull(candArtist);
        if (candNorm.isEmpty()) return 0;
        if (candNorm.equals(targetNorm)) return 60;
        if (candNorm.contains(targetNorm) || targetNorm.contains(candNorm)) return 45;

        List<String> candTokens = tokenize(candNorm);
        int matches = 0;
        for (String tok : targetTokens) {
            if (candTokens.contains(tok)) matches++;
        }
        if (matches == 0) return 0;
        return (matches * 40) / targetTokens.size();
    }

    private static int scoreAlbum(String rawTarget, String coreTarget, String candAlbum) {
        String candRaw = normalizeFull(candAlbum);
        String candCore = normalizeCore(candAlbum);
        if (candRaw.isEmpty()) return 0;
        if (candRaw.equals(rawTarget)) return 100;
        if (!coreTarget.isEmpty() && candCore.equals(coreTarget)) return 85;
        if (!coreTarget.isEmpty() && (candCore.contains(coreTarget) || coreTarget.contains(candCore))) {
            int lenDiff = Math.abs(candCore.length() - coreTarget.length());
            return Math.max(40, 75 - lenDiff);
        }
        List<String> targetTokens = tokenize(coreTarget.isEmpty() ? rawTarget : coreTarget);
        List<String> candTokens = tokenize(candCore.isEmpty() ? candRaw : candCore);
        if (targetTokens.isEmpty() || candTokens.isEmpty()) return 0;
        int matches = 0;
        for (String tok : targetTokens) {
            if (candTokens.contains(tok)) matches++;
        }
        if (matches * 2 < targetTokens.size()) return 0;
        return (matches * 65) / Math.max(targetTokens.size(), candTokens.size());
    }

    private static boolean looksLikeTribute(String candArtist, String candAlbum, String targetArtist, String targetAlbum) {
        String combined = ((candArtist == null ? "" : candArtist) + " " + (candAlbum == null ? "" : candAlbum))
                .toLowerCase(Locale.ROOT);
        String target = (targetArtist + " " + targetAlbum).toLowerCase(Locale.ROOT);
        for (String marker : new String[]{"karaoke", "tribute", "made famous by", "instrumental version"}) {
            if (combined.contains(marker) && !target.contains(marker)) {
                return true;
            }
        }
        return false;
    }

    static String stripEditionForQuery(String album) {
        if (album == null) return "";
        String stripped = album.trim();
        Matcher bracket = BRACKET_SEGMENT.matcher(stripped);
        StringBuffer sb = new StringBuffer();
        while (bracket.find()) {
            String inner = bracket.group(1);
            if (isEditionOnly(inner)) {
                bracket.appendReplacement(sb, "");
            } else {
                bracket.appendReplacement(sb, Matcher.quoteReplacement(bracket.group(0)));
            }
        }
        bracket.appendTail(sb);
        stripped = TRAILING_HYPHEN_VARIANT.matcher(sb.toString()).replaceAll("").trim();
        return stripped.isEmpty() ? album.trim() : stripped;
    }

    private static boolean isEditionOnly(String text) {
        List<String> tokens = tokenize(normalizeFull(text));
        if (tokens.isEmpty()) return true;
        for (String tok : tokens) {
            if (!EDITION_WORDS.contains(tok) && !isYear(tok)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isYear(String s) {
        return s.length() == 4 && s.charAt(0) >= '1' && s.charAt(0) <= '2'
                && Character.isDigit(s.charAt(1)) && Character.isDigit(s.charAt(2)) && Character.isDigit(s.charAt(3));
    }

    static String normalizeFull(String s) {
        if (s == null) return "";
        String decomposed = Normalizer.normalize(s, Normalizer.Form.NFD);
        String noMarks = DIACRITICS.matcher(decomposed).replaceAll("");
        String cleaned = NON_WORD.matcher(noMarks.toLowerCase(Locale.ROOT)).replaceAll(" ").trim();
        return cleaned;
    }

    static String normalizeCore(String s) {
        return normalizeFull(stripEditionForQuery(s));
    }

    private static List<String> tokenize(String normalized) {
        List<String> out = new ArrayList<>();
        if (normalized == null || normalized.isEmpty()) return out;
        for (String part : normalized.split("\\s+")) {
            if (!part.isEmpty()) out.add(part);
        }
        return out;
    }

    private static String safeTrim(String s) {
        return s == null ? "" : s.trim();
    }

    private static String urlEncode(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8").replace("+", "%20");
        } catch (UnsupportedEncodingException impossible) {
            return s;
        }
    }

    private static String asString(Object o) {
        return o instanceof String ? (String) o : null;
    }

    /** Lightweight JSON parser (subset needed for iTunes and Apple Music JSON payloads). */
    public static Object parseJson(String text) {
        return new JsonReader(text).parseRoot();
    }

    private static final class JsonReader {
        private final String s;
        private int pos;

        JsonReader(String s) {
            this.s = s;
        }

        Object parseRoot() {
            skipWhitespace();
            Object v = readValue();
            skipWhitespace();
            return v;
        }

        /**
         * Streaming fast-path for album pages: walks only {@code data[0].data.sections[0].items[0]}
         * without allocating maps/lists for tracklists, recommendations, or trailing JSON.
         */
        Map<String, Object> parseHeaderItemOnly() {
            skipWhitespace();
            if (pos >= s.length() || s.charAt(pos) != '{') return null;
            pos++;
            skipWhitespace();
            if (pos < s.length() && s.charAt(pos) == '}') return null;
            while (pos < s.length()) {
                skipWhitespace();
                if (s.charAt(pos) != '"') throw new IllegalArgumentException("Expected key at " + pos);
                String key = readString();
                consumeColon();
                if ("data".equals(key)) {
                    return readFirstDataElementHeader();
                }
                skipValue();
                if (!consumeCommaOrEnd('}')) break;
            }
            return null;
        }

        private Map<String, Object> readFirstDataElementHeader() {
            skipWhitespace();
            if (pos >= s.length() || s.charAt(pos) != '[') return null;
            pos++;
            skipWhitespace();
            if (pos >= s.length() || s.charAt(pos) == ']' || s.charAt(pos) != '{') return null;
            pos++;
            skipWhitespace();
            if (pos < s.length() && s.charAt(pos) == '}') return null;
            while (pos < s.length()) {
                skipWhitespace();
                if (s.charAt(pos) != '"') throw new IllegalArgumentException("Expected key at " + pos);
                String key = readString();
                consumeColon();
                if ("data".equals(key)) {
                    return readInnerDataSections();
                }
                skipValue();
                if (!consumeCommaOrEnd('}')) break;
            }
            return null;
        }

        private Map<String, Object> readInnerDataSections() {
            skipWhitespace();
            if (pos >= s.length() || s.charAt(pos) != '{') return null;
            pos++;
            skipWhitespace();
            if (pos < s.length() && s.charAt(pos) == '}') return null;
            while (pos < s.length()) {
                skipWhitespace();
                if (s.charAt(pos) != '"') throw new IllegalArgumentException("Expected key at " + pos);
                String key = readString();
                consumeColon();
                if ("sections".equals(key)) {
                    return readSectionsFirstItemsHeader();
                }
                skipValue();
                if (!consumeCommaOrEnd('}')) break;
            }
            return null;
        }

        private Map<String, Object> readSectionsFirstItemsHeader() {
            skipWhitespace();
            if (pos >= s.length() || s.charAt(pos) != '[') return null;
            pos++;
            skipWhitespace();
            if (pos < s.length() && s.charAt(pos) == ']') return null;
            while (pos < s.length()) {
                skipWhitespace();
                if (s.charAt(pos) == '{') {
                    pos++;
                    skipWhitespace();
                    if (pos < s.length() && s.charAt(pos) == '}') {
                        pos++;
                    } else {
                        while (pos < s.length()) {
                            skipWhitespace();
                            if (s.charAt(pos) != '"') {
                                throw new IllegalArgumentException("Expected key at " + pos);
                            }
                            String key = readString();
                            consumeColon();
                            if ("items".equals(key)) {
                                skipWhitespace();
                                if (pos < s.length() && s.charAt(pos) == '[') {
                                    pos++;
                                    skipWhitespace();
                                    if (pos >= s.length() || s.charAt(pos) == ']' || s.charAt(pos) != '{') {
                                        return null;
                                    }
                                    return readHeaderArtworkFields();
                                }
                                skipValue();
                            } else {
                                skipValue();
                            }
                            if (!consumeCommaOrEnd('}')) break;
                        }
                    }
                } else {
                    skipValue();
                }
                if (!consumeCommaOrEnd(']')) break;
            }
            return null;
        }

        private Map<String, Object> readHeaderArtworkFields() {
            pos++; // '{'
            skipWhitespace();
            if (pos < s.length() && s.charAt(pos) == '}') return null;
            Map<String, Object> header = new LinkedHashMap<>(4);
            boolean hasArtworkKey = false;
            while (pos < s.length()) {
                skipWhitespace();
                if (s.charAt(pos) != '"') throw new IllegalArgumentException("Expected key at " + pos);
                String key = readString();
                consumeColon();
                if ("videoArtwork".equals(key) || "tallVideoArtwork".equals(key)) {
                    header.put(key, readValue());
                    hasArtworkKey = true;
                } else if ("artwork".equals(key)) {
                    skipValue();
                    hasArtworkKey = true;
                } else {
                    skipValue();
                }
                if (!consumeCommaOrEnd('}')) break;
            }
            return hasArtworkKey ? header : null;
        }

        private void consumeColon() {
            skipWhitespace();
            if (pos >= s.length() || s.charAt(pos) != ':') {
                throw new IllegalArgumentException("Expected ':' at " + pos);
            }
            pos++;
        }

        private boolean consumeCommaOrEnd(char closeChar) {
            skipWhitespace();
            if (pos >= s.length()) throw new IllegalArgumentException("Unexpected EOF");
            char next = s.charAt(pos++);
            if (next == closeChar) return false;
            if (next != ',') {
                throw new IllegalArgumentException("Expected ',' or '" + closeChar + "' at " + (pos - 1));
            }
            return true;
        }

        private void skipValue() {
            skipWhitespace();
            if (pos >= s.length()) throw new IllegalArgumentException("Unexpected EOF");
            char c = s.charAt(pos);
            switch (c) {
                case '{':
                case '[':
                    skipContainer();
                    return;
                case '"':
                    skipString();
                    return;
                case 't':
                    pos += 4;
                    return;
                case 'f':
                    pos += 5;
                    return;
                case 'n':
                    pos += 4;
                    return;
                default:
                    while (pos < s.length()) {
                        char n = s.charAt(pos);
                        if ((n >= '0' && n <= '9') || n == '-' || n == '+' || n == '.' || n == 'e' || n == 'E') {
                            pos++;
                        } else {
                            break;
                        }
                    }
            }
        }

        private void skipContainer() {
            int depth = 0;
            while (pos < s.length()) {
                char c = s.charAt(pos);
                if (c == '"') {
                    skipString();
                } else if (c == '{' || c == '[') {
                    depth++;
                    pos++;
                } else if (c == '}' || c == ']') {
                    pos++;
                    if (--depth == 0) return;
                } else {
                    pos++;
                }
            }
            throw new IllegalArgumentException("Unterminated container");
        }

        private void skipString() {
            pos++; // '"'
            while (pos < s.length()) {
                char c = s.charAt(pos++);
                if (c == '"') return;
                if (c == '\\') {
                    if (pos >= s.length()) throw new IllegalArgumentException("Dangling escape");
                    char esc = s.charAt(pos++);
                    if (esc == 'u') pos += 4;
                }
            }
            throw new IllegalArgumentException("Unterminated string");
        }

        private Object readValue() {
            skipWhitespace();
            if (pos >= s.length()) throw new IllegalArgumentException("Unexpected EOF");
            char c = s.charAt(pos);
            switch (c) {
                case '{': return readObject();
                case '[': return readArray();
                case '"': return readString();
                case 't': return readLiteral("true", Boolean.TRUE);
                case 'f': return readLiteral("false", Boolean.FALSE);
                case 'n': return readLiteral("null", null);
                default:
                    if (c == '-' || (c >= '0' && c <= '9')) return readNumber();
                    throw new IllegalArgumentException("Unexpected char: " + c + " at " + pos);
            }
        }

        private Map<String, Object> readObject() {
            pos++; // '{'
            Map<String, Object> map = new LinkedHashMap<>();
            skipWhitespace();
            if (pos < s.length() && s.charAt(pos) == '}') {
                pos++;
                return map;
            }
            while (pos < s.length()) {
                skipWhitespace();
                if (s.charAt(pos) != '"') throw new IllegalArgumentException("Expected key at " + pos);
                String key = readString();
                skipWhitespace();
                if (pos >= s.length() || s.charAt(pos) != ':') {
                    throw new IllegalArgumentException("Expected ':' at " + pos);
                }
                pos++;
                Object val = readValue();
                map.put(key, val);
                skipWhitespace();
                if (pos >= s.length()) throw new IllegalArgumentException("Unterminated object");
                char next = s.charAt(pos++);
                if (next == '}') return map;
                if (next != ',') throw new IllegalArgumentException("Expected ',' or '}' at " + (pos - 1));
            }
            throw new IllegalArgumentException("Unterminated object");
        }

        private List<Object> readArray() {
            pos++; // '['
            List<Object> list = new ArrayList<>();
            skipWhitespace();
            if (pos < s.length() && s.charAt(pos) == ']') {
                pos++;
                return list;
            }
            while (pos < s.length()) {
                list.add(readValue());
                skipWhitespace();
                if (pos >= s.length()) throw new IllegalArgumentException("Unterminated array");
                char next = s.charAt(pos++);
                if (next == ']') return list;
                if (next != ',') throw new IllegalArgumentException("Expected ',' or ']' at " + (pos - 1));
            }
            throw new IllegalArgumentException("Unterminated array");
        }

        private String readString() {
            pos++; // '"'
            StringBuilder sb = new StringBuilder();
            while (pos < s.length()) {
                char c = s.charAt(pos++);
                if (c == '"') return sb.toString();
                if (c == '\\') {
                    if (pos >= s.length()) throw new IllegalArgumentException("Dangling escape");
                    char esc = s.charAt(pos++);
                    switch (esc) {
                        case '"': case '\\': case '/': sb.append(esc); break;
                        case 'b': sb.append('\b'); break;
                        case 'f': sb.append('\f'); break;
                        case 'n': sb.append('\n'); break;
                        case 'r': sb.append('\r'); break;
                        case 't': sb.append('\t'); break;
                        case 'u':
                            if (pos + 4 > s.length()) throw new IllegalArgumentException("Short unicode escape");
                            sb.append((char) Integer.parseInt(s.substring(pos, pos + 4), 16));
                            pos += 4;
                            break;
                        default: sb.append(esc); break;
                    }
                } else {
                    sb.append(c);
                }
            }
            throw new IllegalArgumentException("Unterminated string");
        }

        private Object readLiteral(String lit, Object val) {
            if (!s.startsWith(lit, pos)) {
                throw new IllegalArgumentException("Expected " + lit + " at " + pos);
            }
            pos += lit.length();
            return val;
        }

        private Number readNumber() {
            int start = pos;
            boolean isFloat = false;
            while (pos < s.length()) {
                char c = s.charAt(pos);
                if (c == '.' || c == 'e' || c == 'E') isFloat = true;
                if ((c >= '0' && c <= '9') || c == '-' || c == '+' || c == '.' || c == 'e' || c == 'E') {
                    pos++;
                } else {
                    break;
                }
            }
            String num = s.substring(start, pos);
            try {
                return isFloat ? Double.valueOf(num) : Long.valueOf(num);
            } catch (NumberFormatException ignored) {
                return Double.valueOf(num);
            }
        }

        private void skipWhitespace() {
            while (pos < s.length()) {
                char c = s.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') pos++;
                else break;
            }
        }
    }
}
