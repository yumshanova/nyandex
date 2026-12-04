/*
 * Copyright 2026 Nyandex contributors.
 *
 * Nyandex: Yandex Music patches for Morphe Patcher.
 * Licensed under the GNU General Public License v3.0; see LICENSE and NOTICE.
 */

package app.nyandex.extension.yandexmusic.fcensor;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Navidrome integration for Yandex Music.
 *
 * <p>Syncs the user's Navidrome song catalog via Subsonic {@code search3} into an in-memory index
 * backed by a local JSON cache. Matches existing Yandex tracks to Navidrome streams, and exposes
 * Navidrome-only tracks and albums to artist pages, search, and album views when missing from Yandex.
 */
@SuppressWarnings("unused")
public final class Navidrome {
    static final String TAG = "NyandexNavidrome";

    private static final String PREFERENCES = "nyandex";
    private static final String ENABLED_KEY = "navidrome_enabled";
    private static final String URL_KEY = "navidrome_url";
    private static final String USER_KEY = "navidrome_user";
    private static final String SALT_KEY = "navidrome_salt";
    private static final String TOKEN_KEY = "navidrome_token";
    private static final String RAW_KEY = "navidrome_raw";

    private static final String CACHE_FILE = "nyandex-navidrome.json";
    private static final int CACHE_VERSION = 2;
    private static final int SEARCH_PAGE_SIZE = 500;
    private static final int MAX_PAGES = 200;
    private static final int MAX_TRACKS = 8192;
    private static final long REFRESH_MS = 30L * 60 * 1000;
    private static final long RETRY_MS = 5L * 60 * 1000;

    private static final AtomicBoolean STARTED = new AtomicBoolean();
    private static final Object SYNC_LOCK = new Object();

    private static final class TrackMeta {
        final String title;
        final List<String> artists;
        final long durationMs;

        TrackMeta(String title, List<String> artists, long durationMs) {
            this.title = title;
            this.artists = artists;
            this.durationMs = durationMs;
        }
    }

    private static final Map<String, TrackMeta> TRACKS = new LinkedHashMap<String, TrackMeta>(256, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, TrackMeta> eldest) {
            return size() > MAX_TRACKS;
        }
    };

    private static final Map<String, NavidromeCore.Song> MATCHES = new ConcurrentHashMap<>();
    private static final Map<String, String> ARTIST_NAMES = new ConcurrentHashMap<>();
    private static final Map<String, String> ARTIST_IDS_BY_NAME = new ConcurrentHashMap<>();

    private static volatile Context context;
    private static volatile NavidromeCore.LibraryIndex index = NavidromeCore.LibraryIndex.empty();
    private static volatile String lastError;

    private Navidrome() {
    }

    static void install(Context applicationContext) {
        if (applicationContext == null) {
            return;
        }
        Context app = applicationContext.getApplicationContext();
        context = app != null ? app : applicationContext;
        if (!STARTED.compareAndSet(false, true)) {
            return;
        }

        readCache();
        Thread thread = new Thread(Navidrome::refreshLoop, "nyandex-navidrome");
        thread.setDaemon(true);
        thread.start();
    }

    static boolean isEnabled() {
        SharedPreferences prefs = preferences();
        if (prefs == null || !prefs.getBoolean(ENABLED_KEY, false)) {
            return false;
        }
        return !isBlank(prefs.getString(URL_KEY, null))
                && !isBlank(prefs.getString(USER_KEY, null))
                && !isBlank(prefs.getString(SALT_KEY, null))
                && !isBlank(prefs.getString(TOKEN_KEY, null));
    }

    private static boolean rawFormat() {
        SharedPreferences prefs = preferences();
        return prefs == null || prefs.getBoolean(RAW_KEY, true);
    }

    static void rememberArtistName(String artistId, String artistName) {
        if (isBlank(artistId) || isBlank(artistName)) {
            return;
        }
        String trimmedId = artistId.trim();
        String trimmedName = artistName.trim();
        ARTIST_NAMES.put(trimmedId, trimmedName);
        String norm = NavidromeCore.normalize(trimmedName);
        if (!norm.isEmpty()) {
            ARTIST_IDS_BY_NAME.putIfAbsent(norm, trimmedId);
        }
    }

    static String knownArtistName(String artistId) {
        return isBlank(artistId) ? null : ARTIST_NAMES.get(artistId.trim());
    }

    static void rememberTrack(String trackId, String title, long durationMs, List<?> artists) {
        if (trackId == null || title == null || !isEnabled()) {
            return;
        }
        List<String> artistNames = new ArrayList<>();
        if (artists != null) {
            for (Object artist : artists) {
                if (artist != null) {
                    String name = String.valueOf(artist).trim();
                    if (!name.isEmpty()) {
                        artistNames.add(name);
                    }
                }
            }
        }
        putTrackMeta(trackId, title, artistNames, durationMs);
    }

    static void rememberDto(String trackId, String title, List<String> artists, long durationMs) {
        if (trackId == null || title == null || title.isEmpty() || !isEnabled()) {
            return;
        }
        putTrackMeta(trackId, title, artists != null ? artists : Collections.emptyList(), durationMs);
    }

    private static void putTrackMeta(String trackId, String title, List<String> artists, long durationMs) {
        String id = normalizeTrackId(trackId);
        if (id == null) {
            return;
        }
        synchronized (TRACKS) {
            TRACKS.put(id, new TrackMeta(title, artists, durationMs));
        }
        MATCHES.remove(id);
    }

    static boolean hasMatch(String trackId) {
        return match(trackId) != null;
    }

    static NavidromeCore.StreamSpec streamSpec(String trackId) {
        NavidromeCore.Song song = match(trackId);
        if (song == null) {
            return null;
        }
        SharedPreferences prefs = preferences();
        if (prefs == null) {
            return null;
        }
        return NavidromeCore.buildStreamSpec(
                prefs.getString(URL_KEY, null),
                prefs.getString(USER_KEY, null),
                prefs.getString(SALT_KEY, null),
                prefs.getString(TOKEN_KEY, null),
                song,
                rawFormat());
    }

    private static NavidromeCore.Song match(String trackId) {
        if (trackId == null || !isEnabled()) {
            return null;
        }
        NavidromeCore.LibraryIndex current = index;
        if (current.isEmpty()) {
            return null;
        }
        String id = normalizeTrackId(trackId);
        if (id == null) {
            return null;
        }
        NavidromeCore.Song cached = MATCHES.get(id);
        if (cached != null) {
            return cached;
        }
        TrackMeta meta;
        synchronized (TRACKS) {
            meta = TRACKS.get(id);
        }
        String title = meta != null ? meta.title : null;
        List<String> artists = meta != null ? meta.artists : Collections.emptyList();
        long durationMs = meta != null ? meta.durationMs : 0L;

        NavidromeCore.Song matched = NavidromeCore.match(current, id, title, artists, durationMs);
        if (matched != null) {
            MATCHES.put(id, matched);
        }
        return matched;
    }

    // region Missing Releases (Albums, Artist Pages & Search)

    static List<NavidromeCore.Album> artistAlbums(String artistId, String artistName) {
        if (!isEnabled() || isBlank(artistName)) {
            return Collections.emptyList();
        }
        rememberArtistName(artistId, artistName);
        return NavidromeCore.albumsForArtist(index, artistName);
    }

    static List<NavidromeCore.Song> artistSongs(String artistId, String artistName) {
        if (!isEnabled() || isBlank(artistName)) {
            return Collections.emptyList();
        }
        rememberArtistName(artistId, artistName);
        return NavidromeCore.songsForArtist(index, artistName);
    }

    static List<NavidromeCore.Album> searchAlbums(String query, int limit) {
        return isEnabled() ? NavidromeCore.searchAlbums(index, query, limit) : Collections.emptyList();
    }

    static List<NavidromeCore.Song> searchSongs(String query, int limit) {
        return isEnabled() ? NavidromeCore.searchSongs(index, query, limit) : Collections.emptyList();
    }

    static JSONObject albumJson(String albumId) {
        if (!isEnabled() || !NavidromeCore.isSyntheticAlbumId(albumId)) {
            return null;
        }
        NavidromeCore.Album album = NavidromeCore.albumBySyntheticId(index, albumId);
        if (album == null) {
            return null;
        }
        try {
            return buildAlbumJson(album, true);
        } catch (Exception e) {
            Log.w(TAG, "Cannot build album JSON for " + albumId, e);
            return null;
        }
    }

    static JSONObject albumSummaryJson(NavidromeCore.Album album) throws Exception {
        return buildAlbumJson(album, false);
    }

    static JSONObject listTrackJson(String trackId, JSONObject album, JSONObject position) {
        if (!isEnabled() || !NavidromeCore.isSyntheticTrackId(trackId)) {
            return null;
        }
        NavidromeCore.Song song = NavidromeCore.songBySyntheticId(index, trackId);
        if (song == null) {
            return null;
        }
        try {
            if (album == null && !song.album.isEmpty()) {
                NavidromeCore.Album parent = findSongAlbum(song);
                if (parent != null) {
                    JSONObject stub = buildAlbumStub(parent,
                            song.discNumber, song.trackNumber > 0 ? song.trackNumber : 1);
                    return buildSongJson(song, stub);
                }
            }
            JSONObject stub = null;
            if (album != null) {
                stub = new JSONObject();
                for (String name : new String[]{"id", "title", "coverUri", "artists", "year", "type", "metaType"}) {
                    if (album.has(name)) {
                        stub.put(name, album.get(name));
                    }
                }
                stub.put("available", true);
                if (position != null) {
                    stub.put("trackPosition", position);
                }
            }
            return buildSongJson(song, stub);
        } catch (Exception e) {
            Log.w(TAG, "Cannot build track JSON for " + trackId, e);
            return null;
        }
    }

    private static NavidromeCore.Album findSongAlbum(NavidromeCore.Song song) {
        for (NavidromeCore.Album album : index.albums) {
            if (album.songs.contains(song)) {
                return album;
            }
        }
        return null;
    }

    private static JSONObject buildAlbumJson(NavidromeCore.Album album, boolean includeVolumes) throws Exception {
        JSONObject json = new JSONObject();
        json.put("id", album.syntheticId);
        json.put("title", album.title);
        json.put("type", album.songs.size() == 1 ? "single" : "album");
        json.put("metaType", "music");
        json.put("available", true);
        json.put("availableForPremiumUsers", true);
        if (album.year > 0) {
            json.put("year", album.year);
        }
        String cover = coverUri(album.coverArt);
        if (cover != null) {
            json.put("coverUri", cover);
        }
        json.put("artists", buildArtistsArray(album.artists, album.artist));
        json.put("trackCount", album.songs.size());
        if (!includeVolumes) {
            return json;
        }

        Map<Integer, JSONArray> byDisc = new LinkedHashMap<>();
        Map<Integer, Integer> discCounters = new LinkedHashMap<>();
        for (NavidromeCore.Song song : album.songs) {
            int disc = Math.max(1, song.discNumber);
            JSONArray volume = byDisc.get(disc);
            if (volume == null) {
                volume = new JSONArray();
                byDisc.put(disc, volume);
            }
            int idx = discCounters.containsKey(disc) ? discCounters.get(disc) + 1 : 1;
            discCounters.put(disc, idx);
            JSONObject stub = buildAlbumStub(album, disc, idx);
            volume.put(buildSongJson(song, stub));
        }
        JSONArray volumes = new JSONArray();
        for (JSONArray volume : byDisc.values()) {
            volumes.put(volume);
        }
        json.put("volumes", volumes);
        return json;
    }

    private static JSONObject buildAlbumStub(NavidromeCore.Album album, int volume, int index) throws Exception {
        JSONObject stub = new JSONObject();
        stub.put("id", album.syntheticId);
        stub.put("title", album.title);
        stub.put("type", album.songs.size() == 1 ? "single" : "album");
        stub.put("metaType", "music");
        stub.put("available", true);
        stub.put("availableForPremiumUsers", true);
        if (album.year > 0) {
            stub.put("year", album.year);
        }
        String cover = coverUri(album.coverArt);
        if (cover != null) {
            stub.put("coverUri", cover);
        }
        stub.put("artists", buildArtistsArray(album.artists, album.artist));
        stub.put("trackPosition", new JSONObject().put("volume", volume).put("index", index));
        return stub;
    }

    private static JSONObject buildSongJson(NavidromeCore.Song song, JSONObject albumStub) throws Exception {
        JSONObject track = new JSONObject();
        track.put("id", song.syntheticId);
        track.put("realId", song.syntheticId);
        track.put("title", song.title);
        track.put("available", true);
        track.put("availableForPremiumUsers", true);
        track.put("type", "music");
        if (song.durationSec > 0) {
            track.put("durationMs", song.durationSec * 1000L);
        }
        String cover = coverUri(song.coverArt);
        if (cover != null) {
            track.put("coverUri", cover);
        }
        track.put("artists", buildArtistsArray(song.artists, song.artist));
        if (albumStub != null) {
            track.put("albums", new JSONArray().put(albumStub));
            if (!track.has("coverUri") && albumStub.has("coverUri")) {
                track.put("coverUri", albumStub.get("coverUri"));
            }
        }
        return track;
    }

    private static JSONArray buildArtistsArray(List<String> artists, String fallbackArtist) throws Exception {
        JSONArray array = new JSONArray();
        List<String> names = (artists != null && !artists.isEmpty())
                ? artists
                : (!isBlank(fallbackArtist) ? Collections.singletonList(fallbackArtist) : Collections.emptyList());
        for (String name : names) {
            if (isBlank(name)) continue;
            String trimmed = name.trim();
            String yandexId = ARTIST_IDS_BY_NAME.get(NavidromeCore.normalize(trimmed));
            String id = yandexId != null ? yandexId : NavidromeCore.syntheticArtistId(trimmed);
            array.put(new JSONObject().put("id", id).put("name", trimmed));
        }
        return array;
    }

    private static String coverUri(String coverArtId) {
        if (isBlank(coverArtId)) {
            return null;
        }
        SharedPreferences prefs = preferences();
        if (prefs == null) {
            return null;
        }
        return NavidromeCore.buildCoverArtUri(
                prefs.getString(URL_KEY, null),
                prefs.getString(USER_KEY, null),
                prefs.getString(SALT_KEY, null),
                prefs.getString(TOKEN_KEY, null),
                coverArtId);
    }

    // endregion

    /** Called via reflection by NyandexSettingsActivity to test/sync on demand. */
    public static String syncNow() {
        synchronized (SYNC_LOCK) {
            SharedPreferences prefs = preferences();
            if (prefs == null) {
                lastError = "No app context";
                return "ERR:" + lastError;
            }
            String server = prefs.getString(URL_KEY, null);
            String user = prefs.getString(USER_KEY, null);
            String salt = prefs.getString(SALT_KEY, null);
            String token = prefs.getString(TOKEN_KEY, null);

            String pingUrl = NavidromeCore.buildPingUrl(server, user, salt, token);
            if (pingUrl == null) {
                lastError = "Server URL, username or password is not set";
                return "ERR:" + lastError;
            }
            String pingBody = Fcensor.httpGet(pingUrl);
            if (pingBody == null) {
                lastError = "Cannot reach Navidrome server";
                return "ERR:" + lastError;
            }
            NavidromeCore.PingResult ping = NavidromeCore.parsePingResponse(pingBody);
            if (!ping.ok) {
                lastError = ping.errorMessage != null ? ping.errorMessage : "Authentication failed";
                return "ERR:" + lastError;
            }

            List<NavidromeCore.Song> allSongs = new ArrayList<>();
            for (int page = 0; page < MAX_PAGES; page++) {
                int offset = page * SEARCH_PAGE_SIZE;
                String searchUrl = NavidromeCore.buildSearch3Url(server, user, salt, token, SEARCH_PAGE_SIZE, offset);
                if (searchUrl == null) {
                    lastError = "Invalid Navidrome configuration";
                    return "ERR:" + lastError;
                }
                String body = Fcensor.httpGet(searchUrl);
                if (body == null) {
                    lastError = "Failed to load songs from Navidrome";
                    return "ERR:" + lastError;
                }
                List<NavidromeCore.Song> batch = NavidromeCore.parseSearch3Songs(body);
                if (batch == null) {
                    lastError = "Invalid search3 response from Navidrome";
                    return "ERR:" + lastError;
                }
                allSongs.addAll(batch);
                if (batch.size() < SEARCH_PAGE_SIZE) {
                    break;
                }
            }

            NavidromeCore.LibraryIndex built = NavidromeCore.buildIndex(allSongs);
            index = built;
            MATCHES.clear();
            lastError = null;
            writeCache(built.songs);
            Log.i(TAG, "Synced " + built.size() + " song(s), " + built.albums.size() + " album(s) from Navidrome");
            return "OK:" + built.size();
        }
    }

    /** Called via reflection by NyandexSettingsActivity. */
    public static int indexedCount() {
        return index.size();
    }

    /** Called via reflection by NyandexSettingsActivity. */
    public static int indexedAlbumCount() {
        return index.albums.size();
    }

    /** Called via reflection by NyandexSettingsActivity. */
    public static String lastError() {
        return lastError;
    }

    private static void refreshLoop() {
        while (true) {
            boolean ok = true;
            try {
                if (isEnabled()) {
                    ok = syncNow().startsWith("OK:");
                }
            } catch (Throwable t) {
                ok = false;
                Log.w(TAG, "Navidrome background sync failed", t);
            }
            try {
                Thread.sleep(ok ? REFRESH_MS : RETRY_MS);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    private static void readCache() {
        Context app = context;
        if (app == null) {
            return;
        }
        File file = new File(app.getFilesDir(), CACHE_FILE);
        if (!file.isFile()) {
            return;
        }
        try (InputStream input = new BufferedInputStream(new FileInputStream(file))) {
            JSONObject root = new JSONObject(readAll(input));
            if (root.optInt("v", 1) < CACHE_VERSION) {
                return;
            }
            JSONArray array = root.optJSONArray("songs");
            if (array == null) {
                return;
            }
            List<NavidromeCore.Song> songs = new ArrayList<>(array.length());
            for (int i = 0; i < array.length(); i++) {
                JSONObject item = array.optJSONObject(i);
                if (item == null) {
                    continue;
                }
                String id = item.optString("id", "");
                String title = item.optString("title", "");
                if (id.isEmpty() || title.isEmpty()) {
                    continue;
                }
                String artist = item.optString("artist", "");
                JSONArray artistsJson = item.optJSONArray("artists");
                List<String> artists = new ArrayList<>();
                if (artistsJson != null) {
                    for (int a = 0; a < artistsJson.length(); a++) {
                        String name = artistsJson.optString(a, "");
                        if (!name.isEmpty()) {
                            artists.add(name);
                        }
                    }
                }
                int duration = item.optInt("duration", 0);
                String suffix = item.optString("suffix", "");
                int bitRate = item.optInt("bitRate", 0);
                String yandexId = item.has("yandexId") && !item.isNull("yandexId")
                        ? item.optString("yandexId", null) : null;
                String album = item.optString("album", "");
                String albumId = item.optString("albumId", "");
                int trackNumber = item.optInt("track", 0);
                int discNumber = item.optInt("disc", 1);
                int year = item.optInt("year", 0);
                String coverArt = item.optString("coverArt", "");
                songs.add(new NavidromeCore.Song(id, title, artist, artists, duration, suffix, bitRate,
                        yandexId, album, albumId, trackNumber, discNumber, year, coverArt));
            }
            index = NavidromeCore.buildIndex(songs);
            MATCHES.clear();
            Log.i(TAG, "Loaded " + index.size() + " cached Navidrome song(s), "
                    + index.albums.size() + " album(s)");
        } catch (Throwable t) {
            Log.w(TAG, "Cannot read Navidrome cache", t);
        }
    }

    private static void writeCache(List<NavidromeCore.Song> songs) {
        Context app = context;
        if (app == null) {
            return;
        }
        File file = new File(app.getFilesDir(), CACHE_FILE);
        File temporary = new File(app.getFilesDir(), CACHE_FILE + ".tmp");
        try {
            JSONArray array = new JSONArray();
            for (NavidromeCore.Song song : songs) {
                JSONObject item = new JSONObject();
                item.put("id", song.id);
                item.put("title", song.title);
                item.put("artist", song.artist);
                item.put("artists", new JSONArray(song.artists));
                item.put("duration", song.durationSec);
                item.put("suffix", song.suffix);
                item.put("bitRate", song.bitRate);
                if (song.yandexTrackId != null) {
                    item.put("yandexId", song.yandexTrackId);
                }
                if (!song.album.isEmpty()) item.put("album", song.album);
                if (!song.albumId.isEmpty()) item.put("albumId", song.albumId);
                if (song.trackNumber > 0) item.put("track", song.trackNumber);
                if (song.discNumber > 1) item.put("disc", song.discNumber);
                if (song.year > 0) item.put("year", song.year);
                if (!song.coverArt.isEmpty()) item.put("coverArt", song.coverArt);
                array.put(item);
            }
            JSONObject root = new JSONObject();
            root.put("v", CACHE_VERSION);
            root.put("songs", array);
            try (OutputStreamWriter writer = new OutputStreamWriter(
                    new FileOutputStream(temporary), StandardCharsets.UTF_8)) {
                writer.write(root.toString());
            }
            if (!temporary.renameTo(file)) {
                if (!file.delete() || !temporary.renameTo(file)) {
                    temporary.delete();
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "Cannot write Navidrome cache", t);
            temporary.delete();
        }
    }

    private static String readAll(InputStream input) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream(64 * 1024);
        byte[] buffer = new byte[16 * 1024];
        int read;
        while ((read = input.read(buffer)) != -1) {
            output.write(buffer, 0, read);
        }
        return output.toString(StandardCharsets.UTF_8.name());
    }

    private static SharedPreferences preferences() {
        Context app = context;
        if (app == null) {
            try {
                Object application = Class.forName("android.app.ActivityThread")
                        .getMethod("currentApplication")
                        .invoke(null);
                if (application instanceof Context) {
                    app = ((Context) application).getApplicationContext();
                    context = app;
                }
            } catch (Throwable ignored) {
            }
        }
        return app == null ? null : app.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE);
    }

    private static String normalizeTrackId(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        int colon = trimmed.indexOf(':');
        return colon > 0 ? trimmed.substring(0, colon) : trimmed;
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
