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
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit tests of the pure Java part of the Apple Music animated covers extension.
 */
class AppleMusicCoversCoreTest {
    private val core: Class<*> by lazy { compileCore() }

    private fun call(name: String, vararg arguments: Any?): Any? {
        val method = core.declaredMethods.single { it.name == name && it.parameterCount == arguments.size }
        method.isAccessible = true
        return try {
            method.invoke(null, *arguments)
        } catch (e: InvocationTargetException) {
            throw e.targetException
        }
    }

    @Test
    fun `itunes search url strips edition tags and percent encodes`() {
        assertEquals(
            "https://itunes.apple.com/search?entity=album&limit=15&term=The%20Weeknd%20After%20Hours",
            call("buildItunesSearchUrl", "The Weeknd", "After Hours (Deluxe Edition)"),
        )
        assertEquals(
            "https://itunes.apple.com/search?entity=album&limit=15&term=%D0%9A%D0%B8%D0%BD%D0%BE%20%D0%93%D1%80%D1%83%D0%BF%D0%BF%D0%B0%20%D0%BA%D1%80%D0%BE%D0%B2%D0%B8",
            call("buildItunesSearchUrl", "Кино", "Группа крови [Remastered 2020]"),
        )
    }

    @Test
    fun `pickBestAlbumUrl selects exact artist and album and rejects tributes`() {
        val itunesJson = """
            {
              "resultCount": 3,
              "results": [
                {
                  "artistName": "Karaoke All-Stars",
                  "collectionName": "After Hours (Karaoke Tribute to The Weeknd)",
                  "collectionViewUrl": "https://music.apple.com/us/album/tribute/999"
                },
                {
                  "artistName": "The Weeknd",
                  "collectionName": "After Hours (Deluxe)",
                  "collectionViewUrl": "https://music.apple.com/us/album/after-hours-deluxe/1505683624"
                },
                {
                  "artistName": "The Weeknd",
                  "collectionName": "After Hours",
                  "collectionViewUrl": "https://music.apple.com/us/album/after-hours/1499385848"
                }
              ]
            }
        """.trimIndent()
        assertEquals(
            "https://music.apple.com/us/album/after-hours/1499385848",
            call("pickBestAlbumUrl", itunesJson, "The Weeknd", "After Hours"),
        )
        assertNull(call("pickBestAlbumUrl", itunesJson, "Completely Different Artist", "After Hours"))
    }

    @Test
    fun `extractAnimatedCoverUrl reads main header motionDetailSquare and ignores carousels`() {
        val html = """
            <html><body>
            <script type="application/json" id="serialized-server-data">
            {
              "data": [{
                "data": {
                  "sections": [
                    {
                      "items": [{
                        "id": "1499385848",
                        "videoArtwork": {
                          "dictionary": {
                            "motionDetailSquare": {
                              "video": "https://mvod.itunes.apple.com/itunes-assets/HLSMusic126/v4/0e/66/6b/test/P359476169_default.m3u8"
                            }
                          }
                        },
                        "tallVideoArtwork": {
                          "dictionary": {
                            "motionDetailTall": {
                              "video": "https://mvod.itunes.apple.com/itunes-assets/HLSMusic126/v4/27/ba/32/test/P359475901_default.m3u8"
                            }
                          }
                        }
                      }]
                    },
                    {
                      "items": [{
                        "videoArtwork": {
                          "dictionary": {
                            "motionDetailSquare": {
                              "video": "https://mvod.itunes.apple.com/other-recommended.m3u8"
                            }
                          }
                        }
                      }]
                    }
                  ]
                }
              }]
            }
            </script>
            </body></html>
        """.trimIndent()
        assertEquals(
            "https://mvod.itunes.apple.com/itunes-assets/HLSMusic126/v4/0e/66/6b/test/P359476169_default.m3u8",
            call("extractAnimatedCoverUrl", html),
        )

        val noMainVideoHtml = """
            <script id="serialized-server-data">
            {"data":[{"data":{"sections":[
              {"items":[{"id":"1","artwork":{"url":"https://is1.mzstatic.com/cover.jpg"}}]},
              {"items":[{"videoArtwork":{"dictionary":{"motionDetailSquare":{"video":"https://mvod.itunes.apple.com/other.m3u8"}}}}]}
            ]}}]}
            </script>
        """.trimIndent()
        assertNull(call("extractAnimatedCoverUrl", noMainVideoHtml))
    }

    @Test
    fun `cache entries encode hits and misses with ttl`() {
        val hitUrl = "https://mvod.itunes.apple.com/example/master.m3u8"
        val now = 1_700_000_000_000L
        val hitRaw = call("encodeCacheEntry", hitUrl, now) as String
        assertEquals(hitUrl, call("decodeCacheEntry", hitRaw, now + 1000L, 1000L, 10_000L))
        assertNull(call("decodeCacheEntry", hitRaw, now + 20_000L, 1000L, 10_000L))

        val missRaw = call("encodeCacheEntry", null, now) as String
        assertEquals("NONE", call("decodeCacheEntry", missRaw, now + 500L, 1000L, 10_000L))
        assertNull(call("decodeCacheEntry", missRaw, now + 5000L, 1000L, 10_000L))

        assertNotEquals(
            call("cacheFileName", "artist|album a"),
            call("cacheFileName", "artist|album b"),
        )
        assertTrue((call("cacheFileName", "artist|album a") as String).endsWith(".txt"))
    }

    private fun compileCore(): Class<*> {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }
            .first { File(it, "extensions/apple-covers").isDirectory }
        val source = File(
            root,
            "extensions/apple-covers/src/main/java/app/nyandex/extension/yandexmusic/covers/AppleMusicCoversCore.java",
        )
        val output = createTempDirectory("apple-covers-core-test").toFile()
        output.deleteOnExit()
        val compiler = ToolProvider.getSystemJavaCompiler()
        val result = compiler.run(null, null, null, "-d", output.path, "--release", "17", source.path)
        assertEquals(0, result, "AppleMusicCoversCore.java did not compile")
        val loader = URLClassLoader(arrayOf(output.toURI().toURL()), javaClass.classLoader)
        return loader.loadClass("app.nyandex.extension.yandexmusic.covers.AppleMusicCoversCore")
    }
}
