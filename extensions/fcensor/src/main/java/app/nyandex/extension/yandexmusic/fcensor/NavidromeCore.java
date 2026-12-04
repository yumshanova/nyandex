/*
 * Copyright 2026 Nyandex contributors.
 *
 * Nyandex: Yandex Music patches for Morphe Patcher.
 * Licensed under the GNU General Public License v3.0; see LICENSE and NOTICE.
 */

package app.nyandex.extension.yandexmusic.fcensor;

import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure Java part of the Navidrome integration: no Android classes, so it is unit tested on the JVM.
 *
 * <p>Handles Subsonic/OpenSubsonic URL building and token auth ({@code ping}, {@code search3},
 * {@code stream}), parsing Navidrome song catalogs, indexing songs by normalized title and optional
 * Yandex track ID tags, and matching Yandex Music tracks strictly without touching unrelated tracks.
 */
public final class NavidromeCore {
    public static final String API_VERSION = "1.16.1";
    public static final String CLIENT_NAME = "nyandex";
    public static final int DEFAULT_BITRATE = 320;
    public static final int MAX_DURATION_DIFF_SECONDS = 15;

    private static final String SALT_ALPHABET = "0123456789abcdefghijklmnopqrstuvwxyz";
    private static final int SALT_LENGTH = 12;
    private static final SecureRandom RANDOM = new SecureRandom();

    /** Words that start a credit inside brackets or at the end of a title. */
    private static final Set<String> CREDIT_WORDS = new HashSet<>(Arrays.asList(
            "feat", "ft", "featuring", "with", "prod", "при", "уч"));

    /**
     * Release/censorship variant tags that can differ between Yandex's catalog entry and the
     * uncensored copy in Navidrome. Remixes, live recordings, and acoustics stay distinct.
     */
    private static final Set<String> VARIANT_WORDS = new HashSet<>(Arrays.asList(
            "remaster", "remastered", "edit", "version", "mono", "stereo", "deluxe", "bonus",
            "explicit", "clean", "censored", "uncensored", "dirty", "radio", "single",
            "anniversary", "album", "ремастер", "версия", "ценз", "цензура", "цензуры", "без"));

    private static final Pattern YANDEX_ID_TAG = Pattern.compile(
            "(?:ym|yandex(?:music)?):(\\d{4,})|music\\.yandex\\.[a-z.]+/(?:album/\\d+/)?track/(\\d{4,})",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern COMBINING_MARKS = Pattern.compile("\\p{M}+");

    private static final Pattern ARTIST_SEPARATORS = Pattern.compile(
            "\\s*(?:,|;|&|/|\\s+feat\\.?\\s+|\\s+ft\\.?\\s+|\\s+featuring\\s+|\\s+x\\s+|\\s+и\\s+)\\s*",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    private NavidromeCore() {
    }

    public static final class Song {
        public final String id;
        public final String title;
        public final String artist;
        public final List<String> artists;
        public final int durationSec;
        public final String suffix;
        public final int bitRate;
        public final String yandexTrackId;

        final String normalizedTitle;
        final String normalizedCleanTitle;
        final List<String> normalizedArtists;

        public Song(String id, String title, String artist, List<String> artists,
                    int durationSec, String suffix, int bitRate, String yandexTrackId) {
            this.id = id;
            this.title = title == null ? "" : title;
            this.artist = artist == null ? "" : artist;
            this.artists = artists == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(artists));
            this.durationSec = Math.max(0, durationSec);
            this.suffix = suffix == null ? "" : suffix.trim().toLowerCase(Locale.ROOT);
            this.bitRate = Math.max(0, bitRate);
            this.yandexTrackId = yandexTrackId;

            this.normalizedTitle = normalize(this.title);
            this.normalizedCleanTitle = normalize(cleanTitle(this.title));
            this.normalizedArtists = normalizeArtistList(this.artist, this.artists);
        }
    }

    public static final class LibraryIndex {
        public final List<Song> songs;
        final Map<String, Song> byYandexId;
        final Map<String, List<Song>> byTitleKey;

        LibraryIndex(List<Song> songs, Map<String, Song> byYandexId, Map<String, List<Song>> byTitleKey) {
            this.songs = Collections.unmodifiableList(songs);
            this.byYandexId = Collections.unmodifiableMap(byYandexId);
            this.byTitleKey = Collections.unmodifiableMap(byTitleKey);
        }

        public static LibraryIndex empty() {
            return new LibraryIndex(Collections.emptyList(), Collections.emptyMap(), Collections.emptyMap());
        }

        public boolean isEmpty() {
            return songs.isEmpty();
        }

        public int size() {
            return songs.size();
        }
    }

    public static final class StreamSpec {
        public final String url;
        public final String quality;
        public final String codec;
        public final int bitrate;

        public StreamSpec(String url, String quality, String codec, int bitrate) {
            this.url = url;
            this.quality = quality;
            this.codec = codec;
            this.bitrate = bitrate;
        }
    }

    public static final class PingResult {
        public final boolean ok;
        public final String errorMessage;

        public PingResult(boolean ok, String errorMessage) {
            this.ok = ok;
            this.errorMessage = errorMessage;
        }
    }

    // region URLs & Subsonic Auth

    public static String normalizeServerUrl(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        if (value.isEmpty()) {
            return null;
        }
        if (!value.contains("://")) {
            value = "https://" + value;
        }
        String lower = value.toLowerCase(Locale.ROOT);
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            return null;
        }
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        if (value.toLowerCase(Locale.ROOT).endsWith("/rest")) {
            value = value.substring(0, value.length() - 5);
        }
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        int schemeEnd = value.indexOf("://") + 3;
        if (schemeEnd >= value.length()) {
            return null;
        }
        return value;
    }

    public static String randomSalt() {
        StringBuilder sb = new StringBuilder(SALT_LENGTH);
        for (int i = 0; i < SALT_LENGTH; i++) {
            sb.append(SALT_ALPHABET.charAt(RANDOM.nextInt(SALT_ALPHABET.length())));
        }
        return sb.toString();
    }

    public static String md5Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] digest = md.digest((input == null ? "" : input).getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                int v = b & 0xFF;
                if (v < 16) {
                    hex.append('0');
                }
                hex.append(Integer.toHexString(v));
            }
            return hex.toString();
        } catch (Exception e) {
            throw new IllegalStateException("MD5 unavailable", e);
        }
    }

    public static String authToken(String password, String salt) {
        return md5Hex((password == null ? "" : password) + (salt == null ? "" : salt));
    }

    public static String encode(String value) {
        try {
            return URLEncoder.encode(value == null ? "" : value, "UTF-8").replace("+", "%20");
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void appendAuth(StringBuilder url, String user, String salt, String token, boolean json) {
        url.append("u=").append(encode(user))
                .append("&t=").append(encode(token))
                .append("&s=").append(encode(salt))
                .append("&v=").append(API_VERSION)
                .append("&c=").append(CLIENT_NAME);
        if (json) {
            url.append("&f=json");
        }
    }

    public static String buildPingUrl(String serverUrl, String user, String salt, String token) {
        String base = normalizeServerUrl(serverUrl);
        if (base == null || isBlank(user) || isBlank(salt) || isBlank(token)) {
            return null;
        }
        StringBuilder url = new StringBuilder(base).append("/rest/ping.view?");
        appendAuth(url, user.trim(), salt, token, true);
        return url.toString();
    }

    public static String buildSearch3Url(String serverUrl, String user, String salt, String token,
                                         int songCount, int songOffset) {
        String base = normalizeServerUrl(serverUrl);
        if (base == null || isBlank(user) || isBlank(salt) || isBlank(token)) {
            return null;
        }
        StringBuilder url = new StringBuilder(base).append("/rest/search3.view?query=")
                .append("&artistCount=0&albumCount=0")
                .append("&songCount=").append(Math.max(1, songCount))
                .append("&songOffset=").append(Math.max(0, songOffset))
                .append('&');
        appendAuth(url, user.trim(), salt, token, true);
        return url.toString();
    }

    public static StreamSpec buildStreamSpec(String serverUrl, String user, String salt, String token,
                                             Song song, boolean rawFormat) {
        String base = normalizeServerUrl(serverUrl);
        if (base == null || isBlank(user) || isBlank(salt) || isBlank(token) || song == null || isBlank(song.id)) {
            return null;
        }
        StringBuilder url = new StringBuilder(base)
                .append("/rest/stream.view?id=").append(encode(song.id))
                .append('&');
        appendAuth(url, user.trim(), salt, token, false);

        if (!rawFormat) {
            url.append("&format=mp3&maxBitRate=").append(DEFAULT_BITRATE);
            return new StreamSpec(url.toString(), "hq", "mp3", DEFAULT_BITRATE);
        }

        url.append("&format=raw");
        String codec = song.suffix.isEmpty() ? "mp3" : song.suffix;
        int bitrate = song.bitRate > 0 ? song.bitRate : DEFAULT_BITRATE;
        String quality = ("flac".equals(codec) || "alac".equals(codec) || "wav".equals(codec))
                ? "lossless" : "hq";
        return new StreamSpec(url.toString(), quality, codec, bitrate);
    }

    // endregion

    // region Parsing & Indexing

    public static PingResult parsePingResponse(String jsonText) {
        if (isBlank(jsonText)) {
            return new PingResult(false, "Empty response");
        }
        try {
            Object parsed = parseJson(jsonText);
            Map<String, Object> subsonic = subsonicRoot(parsed);
            if (subsonic == null) {
                return new PingResult(false, "Invalid Subsonic response");
            }
            String status = asString(subsonic.get("status"));
            if ("ok".equalsIgnoreCase(status)) {
                return new PingResult(true, null);
            }
            String message = subsonicErrorMessage(subsonic);
            return new PingResult(false, message != null ? message : "Subsonic status: " + status);
        } catch (Exception e) {
            return new PingResult(false, "Invalid JSON: " + e.getMessage());
        }
    }

    public static List<Song> parseSearch3Songs(String jsonText) {
        if (isBlank(jsonText)) {
            return null;
        }
        try {
            Object parsed = parseJson(jsonText);
            Map<String, Object> subsonic = subsonicRoot(parsed);
            if (subsonic == null || !"ok".equalsIgnoreCase(asString(subsonic.get("status")))) {
                return null;
            }
            Object srObj = subsonic.get("searchResult3");
            if (!(srObj instanceof Map)) {
                return Collections.emptyList();
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> searchResult = (Map<String, Object>) srObj;
            Object songsObj = searchResult.get("song");
            if (!(songsObj instanceof List)) {
                return Collections.emptyList();
            }
            @SuppressWarnings("unchecked")
            List<Object> rawSongs = (List<Object>) songsObj;
            List<Song> result = new ArrayList<>(rawSongs.size());
            for (Object item : rawSongs) {
                if (!(item instanceof Map)) {
                    continue;
                }
                @SuppressWarnings("unchecked")
                Map<String, Object> map = (Map<String, Object>) item;
                String id = asString(map.get("id"));
                String title = asString(map.get("title"));
                if (isBlank(id) || isBlank(title)) {
                    continue;
                }
                String artist = asString(map.get("artist"));
                List<String> artistNames = new ArrayList<>();
                Object artistsObj = map.get("artists");
                if (artistsObj instanceof List) {
                    for (Object artistEntry : (List<?>) artistsObj) {
                        if (artistEntry instanceof Map) {
                            String name = asString(((Map<?, ?>) artistEntry).get("name"));
                            if (!isBlank(name)) {
                                artistNames.add(name);
                            }
                        }
                    }
                }
                if (artistNames.isEmpty() && !isBlank(artist)) {
                    artistNames.add(artist);
                }
                int duration = asInt(map.get("duration"), 0);
                String suffix = asString(map.get("suffix"));
                int bitRate = asInt(map.get("bitRate"), 0);
                String comment = asString(map.get("comment"));
                String path = asString(map.get("path"));
                String yandexId = extractYandexTrackId(comment, path);
                result.add(new Song(id, title, artist, artistNames, duration, suffix, bitRate, yandexId));
            }
            return result;
        } catch (Exception e) {
            return null;
        }
    }

    public static String extractYandexTrackId(String comment, String path) {
        String id = findYandexId(comment);
        return id != null ? id : findYandexId(path);
    }

    private static String findYandexId(String text) {
        if (isBlank(text)) {
            return null;
        }
        Matcher matcher = YANDEX_ID_TAG.matcher(text);
        if (!matcher.find()) {
            return null;
        }
        String g1 = matcher.group(1);
        return g1 != null ? g1 : matcher.group(2);
    }

    public static LibraryIndex buildIndex(List<Song> songs) {
        if (songs == null || songs.isEmpty()) {
            return LibraryIndex.empty();
        }
        Map<String, Song> byId = new LinkedHashMap<>(songs.size());
        Map<String, Song> byYandexId = new HashMap<>();
        Map<String, List<Song>> byTitleKey = new HashMap<>();

        for (Song song : songs) {
            if (song == null || isBlank(song.id) || isBlank(song.title)) {
                continue;
            }
            if (byId.containsKey(song.id)) {
                continue;
            }
            byId.put(song.id, song);
            if (!isBlank(song.yandexTrackId) && !byYandexId.containsKey(song.yandexTrackId)) {
                byYandexId.put(song.yandexTrackId, song);
            }
            if (!song.normalizedCleanTitle.isEmpty()) {
                addTitleBucket(byTitleKey, song.normalizedCleanTitle, song);
            }
            if (!song.normalizedTitle.isEmpty() && !song.normalizedTitle.equals(song.normalizedCleanTitle)) {
                addTitleBucket(byTitleKey, song.normalizedTitle, song);
            }
        }
        return new LibraryIndex(new ArrayList<>(byId.values()), byYandexId, byTitleKey);
    }

    private static void addTitleBucket(Map<String, List<Song>> map, String key, Song song) {
        List<Song> bucket = map.get(key);
        if (bucket == null) {
            bucket = new ArrayList<>(2);
            map.put(key, bucket);
        }
        bucket.add(song);
    }

    // endregion

    // region Matching

    /**
     * Find the matching song in Navidrome for a Yandex Music track, or {@code null} when none
     * matches cleanly. Non-matching tracks are never touched.
     */
    public static Song match(LibraryIndex index, String trackId, String title,
                             List<String> yandexArtists, long durationMs) {
        if (index == null || index.isEmpty()) {
            return null;
        }
        if (!isBlank(trackId)) {
            Song exactById = index.byYandexId.get(trackId);
            if (exactById != null) {
                return exactById;
            }
        }
        if (isBlank(title)) {
            return null;
        }

        String normTitle = normalize(title);
        String normClean = normalize(cleanTitle(title));
        List<Song> candidates = collectCandidates(index, normClean, normTitle);
        if (candidates.isEmpty()) {
            return null;
        }

        List<String> expectedArtists = normalizeArtistList(null, yandexArtists);
        long yandexSeconds = secondsFromMillis(durationMs);

        Song best = null;
        int bestScore = Integer.MIN_VALUE;

        for (Song candidate : candidates) {
            int artistMatches = countArtistMatches(expectedArtists, candidate.normalizedArtists);
            if (!expectedArtists.isEmpty() && artistMatches == 0) {
                continue;
            }

            int durationScore = 0;
            if (yandexSeconds > 0 && candidate.durationSec > 0) {
                long diff = Math.abs(candidate.durationSec - yandexSeconds);
                if (diff > MAX_DURATION_DIFF_SECONDS) {
                    continue;
                }
                if (diff <= 2) {
                    durationScore = 40;
                } else if (diff <= 5) {
                    durationScore = 25;
                } else {
                    durationScore = 15 - (int) diff;
                }
            }

            int score = durationScore;
            if (!normTitle.isEmpty() && normTitle.equals(candidate.normalizedTitle)) {
                score += 30;
            } else if (!normClean.isEmpty() && normClean.equals(candidate.normalizedCleanTitle)) {
                score += 15;
            }
            if (artistMatches > 0) {
                score += artistMatches * 25;
                if (artistMatches >= expectedArtists.size()) {
                    score += 10;
                }
            }
            // Prefer lossless or higher-bitrate copies when everything else ties.
            if ("flac".equals(candidate.suffix) || "alac".equals(candidate.suffix)) {
                score += 2;
            } else if (candidate.bitRate >= 320) {
                score += 1;
            }

            if (score > bestScore) {
                bestScore = score;
                best = candidate;
            }
        }
        return best;
    }

    private static List<Song> collectCandidates(LibraryIndex index, String normClean, String normTitle) {
        List<Song> cleanList = normClean.isEmpty() ? null : index.byTitleKey.get(normClean);
        List<Song> rawList = (normTitle.isEmpty() || normTitle.equals(normClean))
                ? null : index.byTitleKey.get(normTitle);
        if (cleanList == null && rawList == null) {
            return Collections.emptyList();
        }
        if (rawList == null) {
            return cleanList;
        }
        if (cleanList == null) {
            return rawList;
        }
        List<Song> merged = new ArrayList<>(cleanList.size() + rawList.size());
        Set<String> seen = new HashSet<>();
        for (Song song : cleanList) {
            if (seen.add(song.id)) {
                merged.add(song);
            }
        }
        for (Song song : rawList) {
            if (seen.add(song.id)) {
                merged.add(song);
            }
        }
        return merged;
    }

    private static int countArtistMatches(List<String> expected, List<String> actual) {
        if (expected.isEmpty() || actual.isEmpty()) {
            return 0;
        }
        int matches = 0;
        for (String want : expected) {
            for (String have : actual) {
                if (want.equals(have)) {
                    matches++;
                    break;
                }
            }
        }
        return matches;
    }

    private static List<String> normalizeArtistList(String joinedArtist, List<String> artists) {
        Set<String> unique = new HashSet<>();
        if (artists != null) {
            for (String item : artists) {
                addNormalizedArtists(unique, item);
            }
        }
        if (!isBlank(joinedArtist)) {
            addNormalizedArtists(unique, joinedArtist);
        }
        if (unique.isEmpty()) {
            return Collections.emptyList();
        }
        return new ArrayList<>(unique);
    }

    private static void addNormalizedArtists(Set<String> target, String value) {
        if (isBlank(value)) {
            return;
        }
        String whole = normalize(value);
        if (!whole.isEmpty()) {
            target.add(whole);
        }
        for (String part : ARTIST_SEPARATORS.split(value)) {
            String norm = normalize(part);
            if (!norm.isEmpty()) {
                target.add(norm);
            }
        }
    }

    public static long secondsFromMillis(long durationMs) {
        return durationMs <= 0 ? 0 : (durationMs + 500) / 1000;
    }

    /** Lower case, diacritics stripped, ё as е, letters and digits separated by single spaces. */
    public static String normalize(String text) {
        if (text == null) {
            return "";
        }
        String decomposed = Normalizer.normalize(text, Normalizer.Form.NFKD);
        String withoutMarks = COMBINING_MARKS.matcher(decomposed).replaceAll("");
        String lower = withoutMarks.toLowerCase(Locale.ROOT).replace('ё', 'е');
        StringBuilder out = new StringBuilder(lower.length());
        boolean space = true;
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if (Character.isLetterOrDigit(c)) {
                out.append(c);
                space = false;
            } else if (!space) {
                out.append(' ');
                space = true;
            }
        }
        return out.toString().trim();
    }

    /**
     * Strip feature credits and release/censorship variant tags while preserving the core title
     * (and keeping meaningful musical versions like Remix / Acoustic / Live distinct).
     */
    public static String cleanTitle(String title) {
        if (title == null) {
            return "";
        }
        String original = title.trim();
        StringBuilder result = new StringBuilder();
        int position = 0;
        while (position < original.length()) {
            char ch = original.charAt(position);
            if (ch == '(' || ch == '[') {
                char closing = ch == '(' ? ')' : ']';
                int end = original.indexOf(closing, position + 1);
                if (end > position) {
                    String inner = original.substring(position + 1, end).trim();
                    if (isRemovableBracket(inner)) {
                        position = end + 1;
                        continue;
                    }
                    result.append(original, position, end + 1);
                    position = end + 1;
                    continue;
                }
            }
            result.append(ch);
            position++;
        }

        String cleaned = result.toString().trim();
        int dash = cleaned.lastIndexOf(" - ");
        if (dash > 0) {
            String suffix = cleaned.substring(dash + 3).trim();
            if (isRemovableBracket(suffix)) {
                cleaned = cleaned.substring(0, dash).trim();
            }
        }
        cleaned = stripTrailingCredit(cleaned);
        cleaned = cleaned.replaceAll("\\s{2,}", " ").trim();
        return cleaned.isEmpty() ? original : cleaned;
    }

    private static boolean isRemovableBracket(String content) {
        String norm = normalize(content);
        if (norm.isEmpty()) {
            return true;
        }
        String[] words = norm.split(" ");
        if (CREDIT_WORDS.contains(words[0])) {
            return true;
        }
        for (String word : words) {
            if (VARIANT_WORDS.contains(word)) {
                return true;
            }
        }
        return false;
    }

    private static String stripTrailingCredit(String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        for (String marker : new String[]{" feat. ", " feat ", " ft. ", " ft ", " featuring "}) {
            int idx = lower.indexOf(marker);
            if (idx > 0) {
                return text.substring(0, idx).trim();
            }
        }
        return text;
    }

    // endregion

    // region Minimal Pure-Java JSON Parser

    @SuppressWarnings("unchecked")
    private static Map<String, Object> subsonicRoot(Object parsed) {
        if (!(parsed instanceof Map)) {
            return null;
        }
        Object inner = ((Map<String, Object>) parsed).get("subsonic-response");
        return inner instanceof Map ? (Map<String, Object>) inner : null;
    }

    @SuppressWarnings("unchecked")
    private static String subsonicErrorMessage(Map<String, Object> subsonic) {
        Object err = subsonic.get("error");
        if (!(err instanceof Map)) {
            return null;
        }
        Map<String, Object> map = (Map<String, Object>) err;
        String msg = asString(map.get("message"));
        int code = asInt(map.get("code"), -1);
        if (msg != null && code >= 0) {
            return msg + " (" + code + ")";
        }
        return msg;
    }

    private static String asString(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static int asInt(Object value, int fallback) {
        if (value instanceof Number) {
            return ((Number) value).intValue();
        }
        if (value instanceof String) {
            try {
                return Integer.parseInt(((String) value).trim());
            } catch (NumberFormatException ignored) {
            }
        }
        return fallback;
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    public static Object parseJson(String text) {
        return new JsonParser(text).parse();
    }

    private static final class JsonParser {
        private final String input;
        private int pos;

        JsonParser(String input) {
            this.input = input == null ? "" : input;
        }

        Object parse() {
            skipWhitespace();
            Object value = readValue();
            skipWhitespace();
            return value;
        }

        private Object readValue() {
            skipWhitespace();
            if (pos >= input.length()) {
                throw new IllegalArgumentException("Unexpected end of JSON");
            }
            char ch = input.charAt(pos);
            switch (ch) {
                case '{':
                    return readObject();
                case '[':
                    return readArray();
                case '"':
                    return readString();
                case 't':
                    expect("true");
                    return Boolean.TRUE;
                case 'f':
                    expect("false");
                    return Boolean.FALSE;
                case 'n':
                    expect("null");
                    return null;
                default:
                    if (ch == '-' || (ch >= '0' && ch <= '9')) {
                        return readNumber();
                    }
                    throw new IllegalArgumentException("Unexpected character '" + ch + "' at " + pos);
            }
        }

        private Map<String, Object> readObject() {
            pos++; // '{'
            Map<String, Object> map = new LinkedHashMap<>();
            skipWhitespace();
            if (pos < input.length() && input.charAt(pos) == '}') {
                pos++;
                return map;
            }
            while (pos < input.length()) {
                skipWhitespace();
                if (input.charAt(pos) != '"') {
                    throw new IllegalArgumentException("Expected string key at " + pos);
                }
                String key = readString();
                skipWhitespace();
                if (pos >= input.length() || input.charAt(pos) != ':') {
                    throw new IllegalArgumentException("Expected ':' at " + pos);
                }
                pos++;
                Object value = readValue();
                map.put(key, value);
                skipWhitespace();
                if (pos >= input.length()) {
                    throw new IllegalArgumentException("Unterminated object");
                }
                char next = input.charAt(pos++);
                if (next == '}') {
                    return map;
                }
                if (next != ',') {
                    throw new IllegalArgumentException("Expected ',' or '}' at " + (pos - 1));
                }
            }
            throw new IllegalArgumentException("Unterminated object");
        }

        private List<Object> readArray() {
            pos++; // '['
            List<Object> list = new ArrayList<>();
            skipWhitespace();
            if (pos < input.length() && input.charAt(pos) == ']') {
                pos++;
                return list;
            }
            while (pos < input.length()) {
                list.add(readValue());
                skipWhitespace();
                if (pos >= input.length()) {
                    throw new IllegalArgumentException("Unterminated array");
                }
                char next = input.charAt(pos++);
                if (next == ']') {
                    return list;
                }
                if (next != ',') {
                    throw new IllegalArgumentException("Expected ',' or ']' at " + (pos - 1));
                }
            }
            throw new IllegalArgumentException("Unterminated array");
        }

        private String readString() {
            pos++; // '"'
            StringBuilder sb = new StringBuilder();
            while (pos < input.length()) {
                char ch = input.charAt(pos++);
                if (ch == '"') {
                    return sb.toString();
                }
                if (ch == '\\') {
                    if (pos >= input.length()) {
                        throw new IllegalArgumentException("Unterminated escape");
                    }
                    char esc = input.charAt(pos++);
                    switch (esc) {
                        case '"':
                        case '\\':
                        case '/':
                            sb.append(esc);
                            break;
                        case 'b':
                            sb.append('\b');
                            break;
                        case 'f':
                            sb.append('\f');
                            break;
                        case 'n':
                            sb.append('\n');
                            break;
                        case 'r':
                            sb.append('\r');
                            break;
                        case 't':
                            sb.append('\t');
                            break;
                        case 'u':
                            if (pos + 4 > input.length()) {
                                throw new IllegalArgumentException("Invalid unicode escape");
                            }
                            sb.append((char) Integer.parseInt(input.substring(pos, pos + 4), 16));
                            pos += 4;
                            break;
                        default:
                            throw new IllegalArgumentException("Invalid escape '\\" + esc + "'");
                    }
                } else {
                    sb.append(ch);
                }
            }
            throw new IllegalArgumentException("Unterminated string");
        }

        private Number readNumber() {
            int start = pos;
            if (input.charAt(pos) == '-') {
                pos++;
            }
            boolean isFloat = false;
            while (pos < input.length()) {
                char ch = input.charAt(pos);
                if (ch >= '0' && ch <= '9') {
                    pos++;
                } else if (ch == '.' || ch == 'e' || ch == 'E') {
                    isFloat = true;
                    pos++;
                } else if ((ch == '+' || ch == '-') && pos > start
                        && (input.charAt(pos - 1) == 'e' || input.charAt(pos - 1) == 'E')) {
                    pos++;
                } else {
                    break;
                }
            }
            String token = input.substring(start, pos);
            return isFloat ? Double.parseDouble(token) : Long.parseLong(token);
        }

        private void expect(String literal) {
            if (!input.startsWith(literal, pos)) {
                throw new IllegalArgumentException("Expected '" + literal + "' at " + pos);
            }
            pos += literal.length();
        }

        private void skipWhitespace() {
            while (pos < input.length()) {
                char ch = input.charAt(pos);
                if (ch == ' ' || ch == '\t' || ch == '\n' || ch == '\r') {
                    pos++;
                } else {
                    break;
                }
            }
        }
    }

    // endregion
}
