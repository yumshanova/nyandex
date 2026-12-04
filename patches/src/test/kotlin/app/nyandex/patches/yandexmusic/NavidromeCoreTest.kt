/*
 * Copyright 2026 Nyandex contributors.
 *
 * Nyandex: Yandex Music patches for Morphe Patcher.
 * Licensed under the GNU General Public License v3.0; see LICENSE and NOTICE.
 */

package app.nyandex.patches.yandexmusic

import java.io.File
import java.lang.reflect.InvocationTargetException
import java.net.URLClassLoader
import javax.tools.ToolProvider
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit tests of the pure Java part of the Navidrome integration. Compiles [NavidromeCore.java]
 * directly from the extension module so tests always run against the bundled code.
 */
class NavidromeCoreTest {
    private val loader: URLClassLoader by lazy { compileCoreLoader() }
    private val core: Class<*> by lazy { loader.loadClass("app.nyandex.extension.yandexmusic.fcensor.NavidromeCore") }
    private val songClass: Class<*> by lazy { loader.loadClass("app.nyandex.extension.yandexmusic.fcensor.NavidromeCore\$Song") }
    private val indexClass: Class<*> by lazy { loader.loadClass("app.nyandex.extension.yandexmusic.fcensor.NavidromeCore\$LibraryIndex") }

    private fun call(name: String, vararg arguments: Any?): Any? {
        val method = core.declaredMethods.single { it.name == name && it.parameterCount == arguments.size }
        method.isAccessible = true
        return try {
            method.invoke(null, *arguments)
        } catch (e: InvocationTargetException) {
            throw e.targetException
        }
    }

    private fun song(
        id: String,
        title: String,
        artist: String,
        artists: List<String> = listOf(artist),
        durationSec: Int = 200,
        suffix: String = "flac",
        bitRate: Int = 1000,
        yandexId: String? = null,
    ): Any = songClass.getConstructor(
        String::class.java,
        String::class.java,
        String::class.java,
        List::class.java,
        Int::class.javaPrimitiveType,
        String::class.java,
        Int::class.javaPrimitiveType,
        String::class.java,
    ).newInstance(id, title, artist, artists, durationSec, suffix, bitRate, yandexId)

    @Test
    fun `server url normalization handles schemes, slashes and trailing rest`() {
        assertEquals("https://music.example.com", call("normalizeServerUrl", "music.example.com/"))
        assertEquals("https://music.example.com", call("normalizeServerUrl", "https://music.example.com/rest/"))
        assertEquals("http://192.168.1.10:4533", call("normalizeServerUrl", " http://192.168.1.10:4533/rest "))
        assertNull(call("normalizeServerUrl", "   "))
        assertNull(call("normalizeServerUrl", "ftp://music.example.com"))
    }

    @Test
    fun `subsonic token and stream urls are built accurately`() {
        val token = call("authToken", "secret", "salty") as String
        assertEquals(call("md5Hex", "secretsalty"), token)

        val searchUrl = call("buildSearch3Url", "https://nav.local/", "alice", "salty", token, 500, 0) as String
        assertTrue(searchUrl.startsWith("https://nav.local/rest/search3.view?query=&artistCount=0&albumCount=0&songCount=500&songOffset=0&"))
        assertTrue(searchUrl.contains("u=alice&t=$token&s=salty&v=1.16.1&c=nyandex&f=json"))

        val flacSong = song("s-42", "Track", "Artist", suffix = "flac", bitRate = 950)
        val mp3Spec = call("buildStreamSpec", "https://nav.local", "alice", "salty", token, flacSong, false)!!
        val urlField = mp3Spec.javaClass.getField("url")
        val qualityField = mp3Spec.javaClass.getField("quality")
        val codecField = mp3Spec.javaClass.getField("codec")
        val bitrateField = mp3Spec.javaClass.getField("bitrate")
        assertTrue((urlField.get(mp3Spec) as String).contains("/rest/stream.view?id=s-42&"))
        assertTrue((urlField.get(mp3Spec) as String).endsWith("&format=mp3&maxBitRate=320"))
        assertEquals("hq", qualityField.get(mp3Spec))
        assertEquals("mp3", codecField.get(mp3Spec))
        assertEquals(320, bitrateField.get(mp3Spec))

        val rawSpec = call("buildStreamSpec", "https://nav.local", "alice", "salty", token, flacSong, true)!!
        assertTrue((urlField.get(rawSpec) as String).endsWith("&format=raw"))
        assertEquals("lossless", qualityField.get(rawSpec))
        assertEquals("flac", codecField.get(rawSpec))
        assertEquals(950, bitrateField.get(rawSpec))
    }

    @Test
    fun `ping and search3 responses parse songs and yandex id tags`() {
        val pingOk = call("parsePingResponse", """{"subsonic-response":{"status":"ok","version":"1.16.1"}}""")!!
        assertTrue(pingOk.javaClass.getField("ok").getBoolean(pingOk))

        val pingErr = call(
            "parsePingResponse",
            """{"subsonic-response":{"status":"failed","error":{"code":40,"message":"Wrong username or password"}}}""",
        )!!
        assertFalse(pingErr.javaClass.getField("ok").getBoolean(pingErr))
        assertEquals("Wrong username or password (40)", pingErr.javaClass.getField("errorMessage").get(pingErr))

        val searchJson = """
            {"subsonic-response":{"status":"ok","searchResult3":{"song":[
              {"id":"101","title":"Song (Explicit)","artist":"Artist A & Artist B","artists":[{"name":"Artist A"},{"name":"Artist B"}],"duration":215,"suffix":"flac","bitRate":1020,"comment":"ym:98765432"},
              {"id":"102","title":"Another","artist":"Кино","duration":180,"suffix":"mp3","bitRate":320}
            ]}}}
        """.trimIndent()
        @Suppress("UNCHECKED_CAST")
        val songs = call("parseSearch3Songs", searchJson) as List<Any>
        assertEquals(2, songs.size)
        assertEquals("98765432", songClass.getField("yandexTrackId").get(songs[0]))
        assertNull(songClass.getField("yandexTrackId").get(songs[1]))
    }

    @Test
    fun `matching replaces navidrome tracks and leaves rest of library untouched`() {
        val songs = listOf(
            song("nv-1", "Группа крови", "Кино", durationSec = 285),
            song("nv-2", "Bad Word (Explicit)", "Artist One, Artist Two", artists = listOf("Artist One", "Artist Two"), durationSec = 190),
            song("nv-3", "***", "Hidden Artist", durationSec = 210, yandexId = "55566677"),
        )
        val index = call("buildIndex", songs)

        // Matched with uncensored vs clean/censored title and ё/е normalization.
        val match1 = call("match", index, "111", "Группа крови (Remastered)", listOf("Кино"), 285_000L)
        assertNotNull(match1)
        assertEquals("nv-1", songClass.getField("id").get(match1))

        val match2 = call("match", index, "222", "Bad Word (Clean)", listOf("Artist One", "Artist Two"), 192_000L)
        assertNotNull(match2)
        assertEquals("nv-2", songClass.getField("id").get(match2))

        // Matched by ym:<id> tag even when title is completely redacted.
        val matchById = call("match", index, "55566677", "Цензура", listOf("Other"), 210_000L)
        assertNotNull(matchById)
        assertEquals("nv-3", songClass.getField("id").get(matchById))

        // Unrelated tracks (wrong artist, wrong duration, or not in Navidrome) must NOT match.
        assertNull(call("match", index, "333", "Группа крови", listOf("Different Artist"), 285_000L))
        assertNull(call("match", index, "444", "Группа крови", listOf("Кино"), 60_000L))
        assertNull(call("match", index, "999", "Unknown Yandex Track", listOf("Кино"), 200_000L))
    }

    @Test
    fun `missing albums are grouped by artist, ordered by track and searchable`() {
        val searchJson = """
            {"subsonic-response":{"status":"ok","searchResult3":{"song":[
              {"id":"k-2","title":"Freak on a Leash","artist":"Korn","album":"Follow the Leader","albumId":"alb-ftl","track":2,"discNumber":1,"year":1998,"duration":255,"coverArt":"al-ftl","suffix":"flac","bitRate":1020},
              {"id":"k-1","title":"It's On!","artist":"Korn","album":"Follow the Leader","albumId":"alb-ftl","track":1,"discNumber":1,"year":1998,"duration":268,"coverArt":"al-ftl","suffix":"flac","bitRate":1020},
              {"id":"k-3","title":"Falling Away from Me","artist":"Korn","album":"Issues","albumId":"alb-iss","track":2,"discNumber":1,"year":1999,"duration":270,"coverArt":"al-iss","suffix":"flac","bitRate":980}
            ]}}}
        """.trimIndent()
        @Suppress("UNCHECKED_CAST")
        val songs = call("parseSearch3Songs", searchJson) as List<Any>
        val index = call("buildIndex", songs)!!

        @Suppress("UNCHECKED_CAST")
        val kornAlbums = call("albumsForArtist", index, "Korn") as List<Any>
        assertEquals(2, kornAlbums.size)
        // Sorted newest year first: Issues (1999), then Follow the Leader (1998).
        assertEquals("Issues", kornAlbums[0].javaClass.getField("title").get(kornAlbums[0]))
        assertEquals("Follow the Leader", kornAlbums[1].javaClass.getField("title").get(kornAlbums[1]))

        @Suppress("UNCHECKED_CAST")
        val ftlSongs = kornAlbums[1].javaClass.getField("songs").get(kornAlbums[1]) as List<Any>
        assertEquals(listOf("It's On!", "Freak on a Leash"), ftlSongs.map { songClass.getField("title").get(it) })

        val ftlSynId = kornAlbums[1].javaClass.getField("syntheticId").get(kornAlbums[1]) as String
        assertTrue(call("isSyntheticAlbumId", ftlSynId) as Boolean)

        val freakSynId = songClass.getField("syntheticId").get(ftlSongs[1]) as String
        assertTrue(call("isSyntheticTrackId", freakSynId) as Boolean)
        val matchedBySyn = call("match", index, freakSynId, null, emptyList<String>(), 0L)
        assertNotNull(matchedBySyn)
        assertEquals("k-2", songClass.getField("id").get(matchedBySyn))

        @Suppress("UNCHECKED_CAST")
        val foundAlbums = call("searchAlbums", index, "follow leader", 5) as List<Any>
        assertEquals(1, foundAlbums.size)
        assertEquals("Follow the Leader", foundAlbums[0].javaClass.getField("title").get(foundAlbums[0]))
    }

    private fun compileCoreLoader(): URLClassLoader {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }
            .first { File(it, "extensions/fcensor").isDirectory }
        val source = File(
            root,
            "extensions/fcensor/src/main/java/app/nyandex/extension/yandexmusic/fcensor/NavidromeCore.java",
        )
        val output = createTempDirectory("navidrome-core").toFile()
        val compiler = ToolProvider.getSystemJavaCompiler()
        val result = compiler.run(null, null, null, "-d", output.path, "--release", "17", source.path)
        assertEquals(0, result, "NavidromeCore.java did not compile")
        return URLClassLoader(arrayOf(output.toURI().toURL()), javaClass.classLoader)
    }
}
