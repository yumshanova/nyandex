/*
 * Copyright 2026 Nyandex contributors.
 *
 * Nyandex: Yandex Music patches for Morphe Patcher.
 * Licensed under the GNU General Public License v3.0; see LICENSE and NOTICE.
 */

package app.nyandex.extension.yandexmusic.covers;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Looper;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Android runtime for fetching and caching animated album covers from Apple Music.
 * Called from bytecode hooks inserted by {@code AppleCoversPatch}.
 */
@SuppressWarnings("unused")
public final class AppleMusicCovers {
    private static final String TAG = "NyandexAppleCovers";
    private static final String PREFS_NAME = "nyandex";
    public static final String PREF_ENABLED = "apple_music_covers";

    private static final String CACHE_DIR = "nyandex-apple-covers";
    private static final int MAX_MEMORY_ENTRIES = 1024;
    private static final int MAX_DISK_FILES = 1500;
    private static final int PRUNE_EVERY_WRITES = 30;
    private static final long MISS_TTL_MS = 3L * 24 * 60 * 60 * 1000;
    private static final long HIT_TTL_MS = 14L * 24 * 60 * 60 * 1000;
    private static final long MTIME_TOUCH_INTERVAL_MS = 6L * 60 * 60 * 1000;

    private static final int CONNECT_TIMEOUT_MS = 2500;
    private static final int READ_TIMEOUT_MS = 3500;
    private static final int PREFETCH_THREADS = 4;
    private static final int MAX_PREFETCH_QUEUE = 24;
    private static final long SYNC_LIST_BURST_WINDOW_NS = 50_000_000L; // 50 ms
    private static final String BROWSER_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

    private static final byte[] SCRIPT_MARKER_BYTES =
            "serialized-server-data".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] END_SCRIPT_BYTES =
            "</script".getBytes(StandardCharsets.US_ASCII);

    private static final Map<String, String> MEMORY = new LinkedHashMap<String, String>(128, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
            return size() > MAX_MEMORY_ENTRIES;
        }
    };

    private static final Map<String, String> FILE_NAMES = new LinkedHashMap<String, String>(256, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
            return size() > MAX_MEMORY_ENTRIES;
        }
    };

    private static final Map<String, Object> LOCKS = new ConcurrentHashMap<>();
    private static final Set<String> QUEUED_KEYS = ConcurrentHashMap.newKeySet();
    private static final ThreadLocal<Long> LAST_SYNC_FETCH_DONE_NS = new ThreadLocal<>();

    private static final LinkedBlockingDeque<Runnable> PREFETCH_QUEUE = new LinkedBlockingDeque<Runnable>() {
        @Override
        public boolean offer(Runnable runnable) {
            while (size() >= MAX_PREFETCH_QUEUE) {
                Runnable dropped = pollLast();
                if (dropped == null) break;
                if (dropped instanceof PrefetchTask) {
                    QUEUED_KEYS.remove(((PrefetchTask) dropped).key);
                }
            }
            return offerFirst(runnable);
        }
    };

    private static final ThreadPoolExecutor PREFETCHER = createPrefetcher();

    private static ThreadPoolExecutor createPrefetcher() {
        ThreadPoolExecutor executor = new ThreadPoolExecutor(
                PREFETCH_THREADS,
                PREFETCH_THREADS,
                30L,
                TimeUnit.SECONDS,
                PREFETCH_QUEUE,
                runnable -> {
                    Thread thread = new Thread(runnable, "NyandexAppleCovers");
                    thread.setDaemon(true);
                    thread.setPriority(Thread.NORM_PRIORITY);
                    return thread;
                });
        executor.allowCoreThreadTimeOut(true);
        return executor;
    }

    private static volatile Context context;
    private static volatile Class<?> cachedArtistClass;
    private static volatile Field cachedArtistNameField;
    private static int diskWrites;

    private AppleMusicCovers() {
    }

    /** Called from Application.onCreate or resolved lazily via ActivityThread. */
    public static void install(Context appContext) {
        if (appContext == null) return;
        Context application = appContext.getApplicationContext();
        context = application != null ? application : appContext;
    }

    private static Context appContext() {
        Context current = context;
        if (current != null) return current;
        for (String helper : new String[]{"android.app.ActivityThread", "android.app.AppGlobals"}) {
            try {
                Class<?> cls = Class.forName(helper);
                String method = "android.app.ActivityThread".equals(helper)
                        ? "currentApplication"
                        : "getInitialApplication";
                Object app = cls.getMethod(method).invoke(null);
                if (app instanceof Context) {
                    install((Context) app);
                    return context;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    public static boolean isEnabled() {
        Context ctx = appContext();
        if (ctx == null) return true;
        try {
            SharedPreferences prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            return prefs.getBoolean(PREF_ENABLED, true);
        } catch (Throwable ignored) {
            return true;
        }
    }

    /**
     * Resolve an animated cover URL for an album when opened in the UI.
     * Never overrides an existing native Yandex Music animated cover.
     */
    public static String resolveAlbumVideoUrl(String existingUrl, String title, List<?> artists) {
        try {
            if (existingUrl != null && !existingUrl.trim().isEmpty()) return existingUrl;
            if (!isEnabled()) return existingUrl;
            if (title == null || title.trim().isEmpty()) return existingUrl;

            String artist = extractPrimaryArtist(artists);
            String key = AppleMusicCoversCore.cacheKey(artist, title);
            if (key.isEmpty() || "|".equals(key)) return existingUrl;

            String mem = readMemory(key);
            if (mem != null) {
                return mem.isEmpty() ? existingUrl : mem;
            }

            String disk = readDisk(key);
            if (disk != null) {
                String value = AppleMusicCoversCore.CACHE_NONE.equals(disk) ? "" : disk;
                writeMemory(key, value);
                return value.isEmpty() ? existingUrl : value;
            }

            if (Looper.myLooper() == Looper.getMainLooper()) {
                enqueuePrefetch(key, artist, title);
                return existingUrl;
            }

            Long prevDoneNs = LAST_SYNC_FETCH_DONE_NS.get();
            if (prevDoneNs != null && (System.nanoTime() - prevDoneNs) < SYNC_LIST_BURST_WINDOW_NS) {
                LAST_SYNC_FETCH_DONE_NS.set(System.nanoTime());
                enqueuePrefetch(key, artist, title);
                return existingUrl;
            }

            try {
                String fetched = lookupAndCache(key, artist, title);
                return fetched != null && !fetched.isEmpty() ? fetched : existingUrl;
            } finally {
                LAST_SYNC_FETCH_DONE_NS.set(System.nanoTime());
            }
        } catch (Throwable throwable) {
            Log.w(TAG, "Failed resolving Apple Music cover", throwable);
            return existingUrl;
        }
    }

    private static void enqueuePrefetch(String key, String artist, String title) {
        if (!QUEUED_KEYS.add(key)) return;
        try {
            PREFETCHER.execute(new PrefetchTask(key, artist, title));
        } catch (Throwable t) {
            QUEUED_KEYS.remove(key);
        }
    }

    private static final class PrefetchTask implements Runnable {
        final String key;
        final String artist;
        final String title;

        PrefetchTask(String key, String artist, String title) {
            this.key = key;
            this.artist = artist;
            this.title = title;
        }

        @Override
        public void run() {
            try {
                lookupAndCache(key, artist, title);
            } finally {
                QUEUED_KEYS.remove(key);
            }
        }
    }

    /**
     * Fast, zero-network cache check usable when mapping album models inside lists.
     */
    public static String resolveCachedVideoUrl(String existingUrl, String title, List<?> artists) {
        try {
            if (existingUrl != null && !existingUrl.trim().isEmpty()) return existingUrl;
            if (!isEnabled()) return existingUrl;
            if (title == null || title.trim().isEmpty()) return existingUrl;

            String artist = extractPrimaryArtist(artists);
            String key = AppleMusicCoversCore.cacheKey(artist, title);
            if (key.isEmpty() || "|".equals(key)) return existingUrl;

            String mem = readMemory(key);
            if (mem != null) {
                return mem.isEmpty() ? existingUrl : mem;
            }

            String disk = readDisk(key);
            if (disk != null) {
                String value = AppleMusicCoversCore.CACHE_NONE.equals(disk) ? "" : disk;
                writeMemory(key, value);
                return value.isEmpty() ? existingUrl : value;
            }
            return existingUrl;
        } catch (Throwable ignored) {
            return existingUrl;
        }
    }

    /** Clear in-memory and disk Apple Music cover cache. Returns deleted file count. */
    public static int clearCache() {
        synchronized (MEMORY) {
            MEMORY.clear();
        }
        File dir = cacheDirectory(false);
        if (dir == null || !dir.isDirectory()) return 0;
        int deleted = 0;
        File[] files = dir.listFiles();
        if (files != null) {
            for (File file : files) {
                if (file.isFile() && file.delete()) deleted++;
            }
        }
        return deleted;
    }

    private static String lookupAndCache(String key, String artist, String title) {
        Object lock = LOCKS.computeIfAbsent(key, k -> new Object());
        try {
            synchronized (lock) {
                String mem = readMemory(key);
                if (mem != null) return mem;

                String disk = readDisk(key);
                if (disk != null) {
                    String value = AppleMusicCoversCore.CACHE_NONE.equals(disk) ? "" : disk;
                    writeMemory(key, value);
                    return value;
                }

                LookupOutcome outcome = fetchFromApple(artist, title);
                if (outcome.cacheable) {
                    String value = outcome.url != null ? outcome.url : "";
                    writeMemory(key, value);
                    writeDisk(key, outcome.url);
                    return value;
                }
                return "";
            }
        } finally {
            LOCKS.remove(key, lock);
        }
    }

    private static LookupOutcome fetchFromApple(String artist, String title) {
        try {
            String searchUrl = AppleMusicCoversCore.buildItunesSearchUrl(artist, title);
            String json = httpGet(searchUrl, "application/json", false);
            if (json == null) return LookupOutcome.transientFailure();

            String albumPageUrl = AppleMusicCoversCore.pickBestAlbumUrl(json, artist, title);
            if (albumPageUrl == null) {
                long artistId = AppleMusicCoversCore.pickBestArtistId(json, artist);
                if (artistId > 0) {
                    String lookupJson = httpGet(
                            AppleMusicCoversCore.buildArtistAlbumsLookupUrl(artistId),
                            "application/json",
                            false);
                    if (lookupJson != null) {
                        albumPageUrl = AppleMusicCoversCore.pickBestAlbumUrl(lookupJson, artist, title);
                    }
                } else {
                    String searchHtml = httpGet(
                            AppleMusicCoversCore.buildWebSearchUrl(artist, title),
                            "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
                            true);
                    if (searchHtml != null) {
                        albumPageUrl = AppleMusicCoversCore.pickAlbumUrlFromWebSearchHtml(
                                "<script id=\"serialized-server-data\">" + searchHtml + "</script>",
                                artist,
                                title);
                    }
                }
            }
            if (albumPageUrl == null) {
                return LookupOutcome.miss();
            }

            String serializedJson = httpGet(albumPageUrl,
                    "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
                    true);
            if (serializedJson == null) return LookupOutcome.miss();

            String m3u8 = AppleMusicCoversCore.extractAnimatedCoverUrlFromJson(serializedJson);
            if (m3u8 != null) {
                return LookupOutcome.hit(m3u8);
            }
            return LookupOutcome.miss();
        } catch (IOException io) {
            Log.d(TAG, "Apple Music lookup network error for " + artist + " - " + title + ": " + io.getMessage());
            return LookupOutcome.transientFailure();
        } catch (Throwable throwable) {
            Log.w(TAG, "Apple Music lookup unexpected error", throwable);
            return LookupOutcome.transientFailure();
        }
    }

    private static String httpGet(String urlString, String accept, boolean extractSerializedScriptOnly)
            throws IOException {
        String currentUrl = urlString;
        for (int redirects = 0; redirects < 4; redirects++) {
            HttpURLConnection conn = (HttpURLConnection) new URL(currentUrl).openConnection();
            boolean keepAlive = false;
            try {
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
                conn.setReadTimeout(READ_TIMEOUT_MS);
                conn.setRequestProperty("User-Agent", BROWSER_USER_AGENT);
                conn.setRequestProperty("Accept", accept);
                conn.setRequestProperty("Accept-Language", "en-US,en;q=0.9");
                int status = conn.getResponseCode();
                if (status >= 300 && status < 400) {
                    String location = conn.getHeaderField("Location");
                    if (location == null || location.isEmpty()) return null;
                    currentUrl = new URL(new URL(currentUrl), location).toString();
                    continue;
                }
                if (status == HttpURLConnection.HTTP_NOT_FOUND) {
                    return null;
                }
                if (status != HttpURLConnection.HTTP_OK) {
                    throw new IOException("HTTP " + status);
                }
                try (InputStream input = conn.getInputStream()) {
                    if (extractSerializedScriptOnly) {
                        SerializedReadResult result = readSerializedScriptStream(input);
                        keepAlive = result.reachedEof;
                        return result.json;
                    }
                    keepAlive = true;
                    return readAll(input);
                }
            } finally {
                if (!keepAlive) {
                    conn.disconnect();
                }
            }
        }
        throw new IOException("Too many redirects");
    }

    private static final class SerializedReadResult {
        final String json;
        final boolean reachedEof;

        SerializedReadResult(String json, boolean reachedEof) {
            this.json = json;
            this.reachedEof = reachedEof;
        }
    }

    private static final class CapturingBuffer extends ByteArrayOutputStream {
        CapturingBuffer(int initialCapacity) {
            super(initialCapacity);
        }

        byte[] rawBuffer() {
            return buf;
        }
    }

    /**
     * Discards HTML markup before {@code id="serialized-server-data">}, captures only the JSON
     * inside that script tag up to {@code </script}, and avoids allocating pre-script HTML.
     */
    private static SerializedReadResult readSerializedScriptStream(InputStream input) throws IOException {
        byte[] buf = new byte[16384];
        byte[] tail = new byte[64];
        int tailLen = 0;

        boolean foundId = false;
        boolean capturing = false;
        CapturingBuffer captured = null;
        final int maxCaptureBytes = 4 * 1024 * 1024;

        int read;
        while ((read = input.read(buf)) != -1) {
            if (!capturing) {
                int combinedLen = tailLen + read;
                byte[] combined = new byte[combinedLen];
                System.arraycopy(tail, 0, combined, 0, tailLen);
                System.arraycopy(buf, 0, combined, tailLen, read);

                int scanFrom = 0;
                if (!foundId) {
                    int idPos = indexOfBytes(combined, combinedLen, SCRIPT_MARKER_BYTES, 0);
                    if (idPos < 0) {
                        tailLen = Math.min(tail.length, combinedLen);
                        System.arraycopy(combined, combinedLen - tailLen, tail, 0, tailLen);
                        continue;
                    }
                    foundId = true;
                    scanFrom = idPos + SCRIPT_MARKER_BYTES.length;
                }

                int gt = -1;
                for (int i = scanFrom; i < combinedLen; i++) {
                    if (combined[i] == '>') {
                        gt = i;
                        break;
                    }
                }
                if (gt < 0) {
                    tailLen = 0;
                    continue;
                }
                capturing = true;
                captured = new CapturingBuffer(131072);
                int start = gt + 1;
                int endIdx = indexOfBytes(combined, combinedLen, END_SCRIPT_BYTES, start);
                if (endIdx >= 0) {
                    captured.write(combined, start, endIdx - start);
                    boolean eof = (combinedLen - (endIdx + END_SCRIPT_BYTES.length) <= 64)
                            && (input.read() == -1);
                    return new SerializedReadResult(
                            new String(captured.rawBuffer(), 0, captured.size(), StandardCharsets.UTF_8),
                            eof);
                }
                captured.write(combined, start, combinedLen - start);
            } else {
                int prevLen = captured.size();
                captured.write(buf, 0, read);
                int curLen = captured.size();
                byte[] raw = captured.rawBuffer();
                int checkFrom = Math.max(0, prevLen - END_SCRIPT_BYTES.length);
                int endIdx = indexOfBytes(raw, curLen, END_SCRIPT_BYTES, checkFrom);
                if (endIdx >= 0) {
                    boolean eof = (curLen - (endIdx + END_SCRIPT_BYTES.length) <= 64)
                            && (input.read() == -1);
                    return new SerializedReadResult(
                            new String(raw, 0, endIdx, StandardCharsets.UTF_8), eof);
                }
                if (curLen > maxCaptureBytes) {
                    return new SerializedReadResult(null, false);
                }
            }
        }
        return new SerializedReadResult(null, true);
    }

    private static int indexOfBytes(byte[] haystack, int haystackLen, byte[] needle, int from) {
        int limit = haystackLen - needle.length;
        for (int i = Math.max(0, from); i <= limit; i++) {
            boolean match = true;
            for (int j = 0; j < needle.length; j++) {
                byte h = haystack[i + j];
                byte n = needle[j];
                if (h != n && toAsciiLower(h) != toAsciiLower(n)) {
                    match = false;
                    break;
                }
            }
            if (match) return i;
        }
        return -1;
    }

    private static byte toAsciiLower(byte b) {
        return (b >= 'A' && b <= 'Z') ? (byte) (b + 32) : b;
    }

    private static String readAll(InputStream input) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream(16384);
        byte[] buffer = new byte[16384];
        int read;
        while ((read = input.read(buffer)) != -1) {
            output.write(buffer, 0, read);
        }
        return output.toString("UTF-8");
    }

    static String extractPrimaryArtist(List<?> artists) {
        if (artists == null || artists.isEmpty()) return "";
        for (Object item : artists) {
            if (item == null) continue;
            if (item instanceof String) {
                String cleaned = AppleMusicCoversCore.cleanArtistName((String) item);
                if (!cleaned.isEmpty()) return cleaned;
                continue;
            }
            String name = readArtistName(item);
            if (name != null && !name.trim().isEmpty()) {
                return AppleMusicCoversCore.cleanArtistName(name);
            }
        }
        return "";
    }

    private static String readArtistName(Object artist) {
        try {
            Class<?> cls = artist.getClass();
            Field nameField = cachedArtistNameField;
            if (cachedArtistClass != cls || nameField == null) {
                nameField = findArtistNameField(cls);
                cachedArtistNameField = nameField;
                cachedArtistClass = cls;
            }
            if (nameField != null) {
                Object val = nameField.get(artist);
                if (val instanceof String && !((String) val).trim().isEmpty()) {
                    return (String) val;
                }
            }
        } catch (Throwable ignored) {
        }
        return parseArtistFromToString(String.valueOf(artist));
    }

    private static Field findArtistNameField(Class<?> cls) {
        // Yandex Artist model: field 'b' is name ("Artist{id=" + a + ", name=" + b + "}")
        for (String preferred : new String[]{"b", "name"}) {
            try {
                Field f = cls.getDeclaredField(preferred);
                if (f.getType() == String.class) {
                    f.setAccessible(true);
                    return f;
                }
            } catch (NoSuchFieldException ignored) {
            }
        }
        return null;
    }

    static String parseArtistFromToString(String text) {
        if (text == null || text.isEmpty()) return null;
        int idx = text.indexOf(", name=");
        if (idx >= 0) {
            int start = idx + 7;
            int endComma = text.indexOf(',', start);
            int endBrace = text.indexOf('}', start);
            int endParen = text.indexOf(')', start);
            int end = text.length();
            if (endComma >= 0 && endComma < end) end = endComma;
            if (endBrace >= 0 && endBrace < end) end = endBrace;
            if (endParen >= 0 && endParen < end) end = endParen;
            String candidate = text.substring(start, end).trim();
            if (!candidate.isEmpty() && !"null".equals(candidate)) {
                return candidate;
            }
        }
        return null;
    }

    private static String readMemory(String key) {
        synchronized (MEMORY) {
            return MEMORY.get(key);
        }
    }

    private static void writeMemory(String key, String value) {
        synchronized (MEMORY) {
            MEMORY.put(key, value);
        }
    }

    private static File cacheDirectory(boolean create) {
        Context ctx = appContext();
        if (ctx == null) return null;
        File dir = new File(ctx.getCacheDir(), CACHE_DIR);
        if (dir.isDirectory()) return dir;
        return create && dir.mkdirs() ? dir : null;
    }

    private static String diskFileName(String key) {
        synchronized (FILE_NAMES) {
            String cached = FILE_NAMES.get(key);
            if (cached != null) return cached;
        }
        String computed = AppleMusicCoversCore.cacheFileName(key);
        synchronized (FILE_NAMES) {
            FILE_NAMES.put(key, computed);
        }
        return computed;
    }

    private static String readDisk(String key) {
        try {
            File dir = cacheDirectory(false);
            if (dir == null) return null;
            File file = new File(dir, diskFileName(key));
            if (!file.isFile()) return null;
            String raw;
            try (InputStream input = new FileInputStream(file)) {
                raw = readAll(input);
            }
            long now = System.currentTimeMillis();
            String decoded = AppleMusicCoversCore.decodeCacheEntry(
                    raw, now, MISS_TTL_MS, HIT_TTL_MS);
            if (decoded == null) {
                //noinspection ResultOfMethodCallIgnored
                file.delete();
                return null;
            }
            if (now - file.lastModified() > MTIME_TOUCH_INTERVAL_MS) {
                //noinspection ResultOfMethodCallIgnored
                file.setLastModified(now);
            }
            return decoded;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void writeDisk(String key, String urlOrNull) {
        try {
            File dir = cacheDirectory(true);
            if (dir == null) return;
            File target = new File(dir, diskFileName(key));
            File temp = new File(dir, target.getName() + ".tmp");
            String encoded = AppleMusicCoversCore.encodeCacheEntry(urlOrNull, System.currentTimeMillis());
            try (FileOutputStream out = new FileOutputStream(temp)) {
                out.write(encoded.getBytes(StandardCharsets.UTF_8));
            }
            if (!temp.renameTo(target)) {
                //noinspection ResultOfMethodCallIgnored
                target.delete();
                //noinspection ResultOfMethodCallIgnored
                temp.renameTo(target);
            }
            maybePruneDisk(dir);
        } catch (Throwable throwable) {
            Log.d(TAG, "Failed writing Apple Music cover cache", throwable);
        }
    }

    private static synchronized void maybePruneDisk(File dir) {
        if (++diskWrites % PRUNE_EVERY_WRITES != 0) return;
        File[] files = dir.listFiles();
        if (files == null || files.length <= MAX_DISK_FILES) return;
        Arrays.sort(files, Comparator.comparingLong(File::lastModified));
        int toDelete = files.length - MAX_DISK_FILES;
        for (int i = 0; i < toDelete; i++) {
            //noinspection ResultOfMethodCallIgnored
            files[i].delete();
        }
    }

    private static final class LookupOutcome {
        final String url;
        final boolean cacheable;

        private LookupOutcome(String url, boolean cacheable) {
            this.url = url;
            this.cacheable = cacheable;
        }

        static LookupOutcome hit(String url) {
            return new LookupOutcome(url, true);
        }

        static LookupOutcome miss() {
            return new LookupOutcome(null, true);
        }

        static LookupOutcome transientFailure() {
            return new LookupOutcome(null, false);
        }
    }
}
