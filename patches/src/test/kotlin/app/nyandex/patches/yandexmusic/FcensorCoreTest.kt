/*
 * Copyright 2026 Nyandex contributors.
 *
 * Nyandex: Yandex Music patches for Morphe Patcher.
 * Licensed under the GNU General Public License v3.0; see LICENSE and NOTICE.
 */

package app.nyandex.patches.yandexmusic

import java.io.File
import java.net.URLClassLoader
import javax.tools.ToolProvider
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Unit tests for the pure Java F_ckCensor source URLs and audio format helper.
 */
class FcensorCoreTest {
    private val core: Class<*> by lazy { compileCore() }

    @Test
    fun `primary and yumshanova dlc urls point to list_v2`() {
        val primary = core.getField("PRIMARY_LIST_URL").get(null) as String
        val dlc = core.getField("DLC_LIST_URL").get(null) as String
        assertTrue(primary.contains("fcensor-data/FkCensorData") && primary.endsWith("list_v2.json"))
        assertTrue(dlc.contains("yumshanova/FckCensorData") && dlc.endsWith("list_v2.json"))
    }

    @Test
    fun `audioFormatForUrl detects flac lossless, aac, ogg, and mp3`() {
        val method = core.getMethod("audioFormatForUrl", String::class.java)
        fun assertFormat(url: String?, quality: String, codec: String, bitrate: Int) {
            val fmt = method.invoke(null, url)!!
            assertEquals(quality, fmt.javaClass.getField("quality").get(fmt))
            assertEquals(codec, fmt.javaClass.getField("codec").get(fmt))
            assertEquals(bitrate, fmt.javaClass.getField("bitrate").get(fmt))
        }

        assertFormat("https://raw.githubusercontent.com/yumshanova/FckCensorData/refs/heads/main/tracks/3264.flac", "lossless", "flac", 1000)
        assertFormat("https://example.com/track.FLAC?v=2#frag", "lossless", "flac", 1000)
        assertFormat("https://example.com/track.m4a", "hq", "aac", 320)
        assertFormat("https://example.com/track.opus", "hq", "ogg", 320)
        assertFormat("https://example.com/123.mp3", "hq", "mp3", 320)
        assertFormat(null, "hq", "mp3", 320)
    }

    private fun compileCore(): Class<*> {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }
            .first { File(it, "extensions/fcensor").isDirectory }
        val source = File(
            root,
            "extensions/fcensor/src/main/java/app/nyandex/extension/yandexmusic/fcensor/FcensorCore.java",
        )
        val classesDir = createTempDirectory("fcensor-core-test").toFile()
        classesDir.deleteOnExit()
        val compiler = ToolProvider.getSystemJavaCompiler()
            ?: error("A JDK is required to compile FcensorCore")
        val result = compiler.run(null, null, null, "-d", classesDir.path, "--release", "17", source.path)
        assertEquals(0, result, "Failed to compile FcensorCore.java")
        return URLClassLoader(arrayOf(classesDir.toURI().toURL()), javaClass.classLoader)
            .loadClass("app.nyandex.extension.yandexmusic.fcensor.FcensorCore")
    }
}
