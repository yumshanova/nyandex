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
import kotlin.test.assertTrue

/**
 * Unit tests for the pure Java decision and timing logic of the gapless playback extension.
 */
class GaplessCoreTest {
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
    fun `shouldSkipSeek avoids flushing preheated buffer at zero or within tolerance`() {
        assertEquals(true, call("shouldSkipSeek", true, 3, 0L, null))
        assertEquals(true, call("shouldSkipSeek", true, 3, 0L, java.lang.Long.valueOf(0L)))
        assertEquals(true, call("shouldSkipSeek", true, 3, 18L, java.lang.Long.valueOf(0L)))
        assertEquals(true, call("shouldSkipSeek", true, 3, 12000L, java.lang.Long.valueOf(12020L)))
        assertEquals(false, call("shouldSkipSeek", true, 3, 0L, java.lang.Long.valueOf(500L)))
        assertEquals(false, call("shouldSkipSeek", true, 2, 0L, java.lang.Long.valueOf(0L)))
        assertEquals(false, call("shouldSkipSeek", false, 3, 0L, java.lang.Long.valueOf(0L)))
    }

    @Test
    fun `shouldSkipPreheatedReseek and shouldResumeOnSwap respect crossfade and enabled flags`() {
        assertEquals(true, call("shouldSkipPreheatedReseek", true, false))
        assertEquals(false, call("shouldSkipPreheatedReseek", true, true))
        assertEquals(false, call("shouldSkipPreheatedReseek", false, false))

        assertEquals(true, call("shouldResumeOnSwap", true, false, true, false))
        assertEquals(true, call("shouldResumeOnSwap", true, false, false, true))
        assertEquals(false, call("shouldResumeOnSwap", true, false, false, false))
        assertEquals(false, call("shouldResumeOnSwap", true, true, true, true))
        assertEquals(false, call("shouldResumeOnSwap", false, false, true, true))
    }

    @Test
    fun `computeTailStopDelayMs preserves short pre-EOF audio tail and cuts immediately otherwise`() {
        assertEquals(0L, call("computeTailStopDelayMs", false, false, true, 180000L, 179920L))
        assertEquals(0L, call("computeTailStopDelayMs", true, true, true, 180000L, 179920L))
        assertEquals(0L, call("computeTailStopDelayMs", true, false, false, 180000L, 179920L))
        assertEquals(0L, call("computeTailStopDelayMs", true, false, true, 180000L, 180000L))
        assertEquals(125L, call("computeTailStopDelayMs", true, false, true, 180000L, 179920L))
        assertEquals(180L, call("computeTailStopDelayMs", true, false, true, 180000L, 179000L))
        assertEquals(45L, call("computeTailStopDelayMs", true, false, true, -1L, 0L))
    }

    @Test
    fun `shouldTriggerPreEof fires only inside lead window when active and next are ready`() {
        assertTrue(call("shouldTriggerPreEof", true, false, 3, true, true, 3, 180000L, 179920L) as Boolean)
        assertTrue(call("shouldTriggerPreEof", true, false, 3, true, true, 3, 180000L, 179910L) as Boolean)
        assertFalse(call("shouldTriggerPreEof", true, false, 3, true, true, 3, 180000L, 179909L) as Boolean)
        assertFalse(call("shouldTriggerPreEof", true, false, 3, true, true, 3, 180000L, 180000L) as Boolean)
        assertFalse(call("shouldTriggerPreEof", true, false, 3, false, true, 3, 180000L, 179920L) as Boolean)
        assertFalse(call("shouldTriggerPreEof", true, false, 3, true, false, 3, 180000L, 179920L) as Boolean)
        assertFalse(call("shouldTriggerPreEof", true, false, 3, true, true, 2, 180000L, 179920L) as Boolean)
        assertFalse(call("shouldTriggerPreEof", true, true, 3, true, true, 3, 180000L, 179920L) as Boolean)
        assertFalse(call("shouldTriggerPreEof", false, false, 3, true, true, 3, 180000L, 179920L) as Boolean)
        assertFalse(call("shouldTriggerPreEof", true, false, 3, true, true, 3, 900L, 850L) as Boolean)
    }

    @Test
    fun `nextPollDelayMs uses tight polling near EOF and coarse sleep earlier`() {
        assertEquals(120L, call("nextPollDelayMs", -1L, 0L))
        assertEquals(12L, call("nextPollDelayMs", 180000L, 179700L))
        assertEquals(12L, call("nextPollDelayMs", 180000L, 179920L))
        assertEquals(120L, call("nextPollDelayMs", 180000L, 179550L))
        assertEquals(1600L, call("nextPollDelayMs", 180000L, 178000L))
    }

    private fun compileCore(): Class<*> {
        val candidates = listOf(
            File("extensions/gapless/src/main/java/app/nyandex/extension/yandexmusic/gapless/GaplessCore.java"),
            File("../extensions/gapless/src/main/java/app/nyandex/extension/yandexmusic/gapless/GaplessCore.java"),
        )
        val source = candidates.firstOrNull { it.isFile }
            ?: error("GaplessCore.java not found from ${File(".").absolutePath}")

        val compiler = ToolProvider.getSystemJavaCompiler()
            ?: error("A JDK is required to compile GaplessCore")
        val classesDir = createTempDirectory("gapless-core-test").toFile()
        val ok = compiler.getTask(
            null,
            null,
            null,
            listOf("-d", classesDir.absolutePath, source.absolutePath),
            null,
            null,
        ).call()
        assertTrue(ok, "Failed to compile GaplessCore.java")
        return URLClassLoader(arrayOf(classesDir.toURI().toURL()))
            .loadClass("app.nyandex.extension.yandexmusic.gapless.GaplessCore")
    }
}
