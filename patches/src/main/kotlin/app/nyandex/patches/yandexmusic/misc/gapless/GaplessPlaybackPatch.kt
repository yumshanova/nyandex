/*
 * Copyright 2026 Nyandex contributors.
 *
 * Nyandex: Yandex Music patches for Morphe Patcher.
 * Licensed under the GNU General Public License v3.0; see LICENSE and NOTICE.
 */

package app.nyandex.patches.yandexmusic.misc.gapless

import app.morphe.patcher.StringComparisonType
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.replaceInstruction
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.classDefBy
import app.morphe.patcher.patch.classDefByStrings
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.patch.patch
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod.Companion.toMutable
import app.nyandex.patches.yandexmusic.misc.settings.nyandexSettingsPatch
import app.nyandex.patches.yandexmusic.shared.Constants.COMPATIBILITY_YANDEX_MUSIC
import app.nyandex.patches.yandexmusic.shared.OBJECT
import app.nyandex.patches.yandexmusic.util.copyMethod
import app.nyandex.patches.yandexmusic.util.fieldReference
import app.nyandex.patches.yandexmusic.util.hasStringConstant
import app.nyandex.patches.yandexmusic.util.instructionsList
import app.nyandex.patches.yandexmusic.util.methodReference
import app.nyandex.patches.yandexmusic.util.replaceBody
import app.nyandex.patches.yandexmusic.util.stringValue
import app.nyandex.patches.yandexmusic.util.typeReference
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.builder.MutableMethodImplementation
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.NarrowLiteralInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod
import com.android.tools.smali.dexlib2.immutable.ImmutableMethodParameter
import java.util.logging.Logger

private val logger = Logger.getLogger("YandexMusicGaplessPlayback")

internal const val GAPLESS_EXTENSION =
    "Lapp/nyandex/extension/yandexmusic/gapless/GaplessPlayback;"

private const val LONG_BOX = "Ljava/lang/Long;"
private const val LONG_ARRAY = "[J"
private const val FLOAT_ONE_BITS = 0x3f800000

private const val PREHEAT_INIT_MARKER = "initializing player preheat"
private const val JUNK_AFTER_SWAP_MARKER = "Player is junk after swap: isEmptyMediaItem="
private const val SEEK_IF_NEEDED_MARKER = "seekIfNeeded Seeking to "
private const val MOVE_LISTENERS_MARKER = "moveListeners"
private const val STOP_CLEAR_MARKER = "stop and clear player, "
private const val IDLE_PLAYING_MARKER = "Illegal idlePlayer state isPlaying, but expected is idle"
private const val SHARED_STATE_HOLDER_MARKER = "SharedPlayerStateHolder"
private const val UPDATE_STATE_MARKER = "updateState() - "
private const val IS_CROSSFADING_LABEL = ", isCrossfading="

private const val ORIG_SWAP_METHOD = "nyandexOrigSwap"

val gaplessPlaybackPatch = patch(
    name = "Бесшовное воспроизведение",
    description = "Убирает паузы между треками при выключенном кроссфейде, сохраняя предзагруженный буфер и запуская следующий трек заранее.",
) {
    compatibleWith(COMPATIBILITY_YANDEX_MUSIC)
    category("Плеер")

    dependsOn(nyandexSettingsPatch)

    extendWith("extensions/gapless.mpe")

    execute {
        val bindings = discoverPlayerBindings()
        patchSeekIfNeeded(bindings)
        patchPreheatCoroutine(bindings)
        patchSetPlayWhenReady(bindings)
        addBridgeMethods(bindings)
        patchSwapPlayer(bindings)
        logger.info(
            "Gapless playback enabled on ${bindings.hostClass.type} " +
                "(manager=${bindings.managerClass.type}, wrapper=${bindings.kkvType})",
        )
    }
}

private class PlayerBindings(
    val hostClass: ClassDef,
    val swapMethod: Method,
    val setPlayWhenReadyMethod: Method,
    val prepareParamsType: String,
    val isCrossfadingField: FieldReference,
    val managerFieldOnHost: FieldReference,
    val managerClass: ClassDef,
    val activeHolderMethod: MethodReference,
    val idleHolderField: FieldReference,
    val listenersField: FieldReference,
    val holderType: String,
    val holderBundleField: FieldReference,
    val holderMetaField: FieldReference,
    val bundleType: String,
    val bundleKkvField: FieldReference,
    val kkvType: String,
    val kkvStateMethod: MethodReference,
    val kkvIsPlayingMethod: MethodReference,
    val kkvPlayWhenReadyMethod: MethodReference,
    val kkvPositionMethod: MethodReference,
    val kkvDurationMethod: MethodReference,
    val kkvSetPlayWhenReadyMethod: MethodReference,
    val kkvStopMethod: MethodReference,
    val seekIfNeededMethod: Method,
    val listenerInterface: String,
    val onStateChangedMethod: MethodReference,
    val fadeFlows: List<Pair<FieldReference, MethodReference>>,
    val preheatClass: ClassDef,
    val preheatInvokeSuspend: Method,
)

private fun discoverPlayerBindings(): PlayerBindings {
    val hostClass = classDefByStrings(PREHEAT_INIT_MARKER, StringComparisonType.EQUALS)
        .singleOrNull { it.hasStringConstant(JUNK_AFTER_SWAP_MARKER) }
        ?: throw PatchException("CrossfadingExoPlayerImpl class was not found")

    val swapMethod = hostClass.methods.singleOrNull { it.hasStringConstant(JUNK_AFTER_SWAP_MARKER) }
        ?: throw PatchException("swapPlayer method was not found in ${hostClass.type}")
    val prepareParamsType = swapMethod.parameterTypes.singleOrNull()?.toString()
        ?: throw PatchException("Unexpected swapPlayer parameters: ${swapMethod.parameterTypes}")

    val prepareParamsClass = classDefBy(prepareParamsType)
    val isCrossfadingField = findCrossfadingField(prepareParamsClass, prepareParamsType)

    val swapInsns = swapMethod.instructionsList()
    val junkIdx = swapInsns.indexOfFirst { it.stringValue() == JUNK_AFTER_SWAP_MARKER }
    if (junkIdx < 0) throw PatchException("Junk marker missing in ${hostClass.type}.${swapMethod.name}")

    // Find seekIfNeeded(PlayerBundle, Long): Boolean inside swapPlayer before junk marker.
    val seekCallIdx = swapInsns.subList(0, junkIdx).indexOfLast { insn ->
        insn.opcode == Opcode.INVOKE_STATIC &&
            insn.methodReference()?.let { ref ->
                ref.returnType == "Z" &&
                    ref.parameterTypes.size == 2 &&
                    ref.parameterTypes[1].toString() == LONG_BOX
            } == true
    }
    if (seekCallIdx < 0) throw PatchException("seekIfNeeded call not found in ${swapMethod.name}")
    val seekCallRef = swapInsns[seekCallIdx].methodReference()!!
    val managerType = seekCallRef.definingClass
    val bundleType = seekCallRef.parameterTypes[0].toString()
    val managerClass = classDefBy(managerType)

    val seekIfNeededMethod = managerClass.methods.singleOrNull {
        it.hasStringConstant(SEEK_IF_NEEDED_MARKER) &&
            it.parameterTypes.size == 2 &&
            it.returnType == "Z"
    } ?: throw PatchException("seekIfNeeded method not found in $managerType")

    // Manager field on host (host.k: InternalPlayerManager)
    val managerFieldOnHost = swapInsns.firstNotNullOfOrNull { insn ->
        insn.fieldReference()?.takeIf {
            insn.opcode == Opcode.IGET_OBJECT &&
                it.definingClass == hostClass.type &&
                it.type == managerType
        }
    } ?: throw PatchException("Manager field on ${hostClass.type} not found")

    // Find holder fields & idle field in swapPlayer right before seekCallIdx
    val moveListenersIdx = swapInsns.indexOfFirst { insn ->
        val ref = insn.methodReference() ?: return@indexOfFirst false
        ref.definingClass == managerType &&
            insn.opcode == Opcode.INVOKE_VIRTUAL &&
            ref.parameterTypes.size == 2 &&
            ref.returnType == "V"
    }
    if (moveListenersIdx < 0) throw PatchException("moveListeners call not found in swapPlayer")
    val moveListenersRef = swapInsns[moveListenersIdx].methodReference()!!
    val holderType = moveListenersRef.parameterTypes[0].toString()

    val moveListenersMethod = managerClass.methods.single {
        it.name == moveListenersRef.name &&
            it.parameterTypes.map(Any::toString) == listOf(holderType, holderType)
    }
    val moveInsns = moveListenersMethod.instructionsList()
    val listenersField = moveInsns.firstNotNullOfOrNull { insn ->
        insn.fieldReference()?.takeIf {
            insn.opcode == Opcode.IGET_OBJECT &&
                it.definingClass == managerType
        }
    } ?: throw PatchException("Listeners list field not found in $managerType.${moveListenersMethod.name}")

    val listenerInterface = moveInsns.firstNotNullOfOrNull { insn ->
        val ref = insn.methodReference() ?: return@firstNotNullOfOrNull null
        when (insn.opcode) {
            Opcode.INVOKE_VIRTUAL -> {
                val param = ref.parameterTypes.singleOrNull()?.toString() ?: return@firstNotNullOfOrNull null
                if (param != OBJECT && param != "Ljava/lang/String;" && param.startsWith("L")) param else null
            }
            Opcode.INVOKE_INTERFACE -> if (ref.parameterTypes.size == 1) ref.definingClass else null
            else -> null
        }
    } ?: throw PatchException("Listener interface not found in ${moveListenersMethod.name}")

    // Active holder getter (manager.S(): Holder) is called around moveListenersIdx
    val activeHolderMethod = swapInsns.subList(maxOf(0, seekCallIdx), moveListenersIdx + 1)
        .firstNotNullOfOrNull { insn ->
            insn.methodReference()?.takeIf {
                insn.opcode == Opcode.INVOKE_VIRTUAL &&
                    it.definingClass == managerType &&
                    it.parameterTypes.isEmpty() &&
                    it.returnType == holderType
            }
        } ?: throw PatchException("Active holder getter not found in $managerType")

    val clearIdleMethod = managerClass.methods.singleOrNull { it.hasStringConstant(STOP_CLEAR_MARKER) }
        ?: throw PatchException("clearIdlePlayer method not found in $managerType")
    val idleHolderField = clearIdleMethod.instructionsList().firstNotNullOfOrNull { insn ->
        insn.fieldReference()?.takeIf {
            insn.opcode == Opcode.IGET_OBJECT && it.definingClass == managerType
        }
    } ?: throw PatchException("Idle holder field not found in $managerType")

    val holderBundleField = swapInsns.subList(0, seekCallIdx).lastOrNull { insn ->
        insn.opcode == Opcode.IGET_OBJECT &&
            insn.fieldReference()?.let { it.definingClass == holderType && it.type == bundleType } == true
    }?.fieldReference() ?: throw PatchException("Holder bundle field not found")

    val holderMetaField = swapInsns.subList(0, seekCallIdx).lastOrNull { insn ->
        insn.opcode == Opcode.IGET_OBJECT &&
            insn.fieldReference()?.let {
                it.definingClass == holderType && it.type != bundleType && it != holderBundleField
            } == true
    }?.fieldReference() ?: throw PatchException("Holder metadata field not found")

    // After moveListenersIdx: newKkv.setPlayWhenReady(false) and oldKkv.stop()
    val stopAfterMove = swapInsns.subList(moveListenersIdx, junkIdx).firstNotNullOfOrNull { insn ->
        insn.methodReference()?.takeIf {
            insn.opcode == Opcode.INVOKE_VIRTUAL &&
                it.name == "stop" &&
                it.parameterTypes.isEmpty() &&
                it.returnType == "V"
        }
    } ?: throw PatchException("stop() call on outgoing player wrapper not found")
    val kkvType = stopAfterMove.definingClass
    val kkvClass = classDefBy(kkvType)

    val kkvSetPlayWhenReadyMethod = swapInsns.subList(moveListenersIdx, junkIdx).firstNotNullOfOrNull { insn ->
        insn.methodReference()?.takeIf {
            insn.opcode == Opcode.INVOKE_VIRTUAL &&
                it.definingClass == kkvType &&
                it.parameterTypes.map(Any::toString) == listOf("Z") &&
                it.returnType == "V"
        }
    } ?: throw PatchException("setPlayWhenReady(Z) call not found in swapPlayer")

    val bundleKkvField = classDefBy(bundleType).fields.singleOrNull { it.type == kkvType }
        ?.let { field ->
            swapInsns.firstNotNullOf { insn ->
                insn.fieldReference()?.takeIf { it.definingClass == bundleType && it.name == field.name }
            }
        } ?: throw PatchException("Bundle player wrapper field ($kkvType) not found in $bundleType")

    // Discover ExoPlayer wrapper methods reliably via SharedPlayerStateHolder + Lkkv
    val stateHolderClass = classDefByStrings(SHARED_STATE_HOLDER_MARKER, StringComparisonType.EQUALS)
        .singleOrNull()
        ?: throw PatchException("SharedPlayerStateHolder class was not found")

    val stateHolderInit = stateHolderClass.methods.singleOrNull { it.name == "<init>" }
        ?: throw PatchException("SharedPlayerStateHolder.<init> was not found")
    val initInsns = stateHolderInit.instructionsList()
    val ifaceStateRef = initInsns.firstNotNullOfOrNull { insn ->
        insn.methodReference()?.takeIf {
            insn.opcode == Opcode.INVOKE_INTERFACE &&
                it.parameterTypes.isEmpty() &&
                it.returnType == "I"
        }
    } ?: throw PatchException("playbackState getter not found in SharedPlayerStateHolder.<init>")
    val ifacePwrRef = initInsns.firstNotNullOfOrNull { insn ->
        insn.methodReference()?.takeIf {
            insn.opcode == Opcode.INVOKE_INTERFACE &&
                it.parameterTypes.isEmpty() &&
                it.returnType == "Z"
        }
    } ?: throw PatchException("playWhenReady getter not found in SharedPlayerStateHolder.<init>")

    val updateStateMethod = stateHolderClass.methods.singleOrNull { it.hasStringConstant(UPDATE_STATE_MARKER) }
        ?: throw PatchException("SharedPlayerStateHolder.updateState method was not found")
    val ifacePosRef = updateStateMethod.instructionsList().firstNotNullOfOrNull { insn ->
        insn.methodReference()?.takeIf {
            insn.opcode == Opcode.INVOKE_INTERFACE &&
                it.parameterTypes.isEmpty() &&
                it.returnType == "J"
        }
    } ?: throw PatchException("currentPosition getter not found in SharedPlayerStateHolder.updateState")

    // PreHeat coroutine class + isPlaying getter
    val preheatClass = classDefByStrings(IDLE_PLAYING_MARKER, StringComparisonType.EQUALS)
        .singleOrNull()
        ?: throw PatchException("TrackPreHeat coroutine class was not found")
    val preheatInvokeSuspend = preheatClass.methods.singleOrNull { it.hasStringConstant(IDLE_PLAYING_MARKER) }
        ?: throw PatchException("TrackPreHeat.invokeSuspend was not found")
    val preheatInsns = preheatInvokeSuspend.instructionsList()
    val idleMarkerIdx = preheatInsns.indexOfFirst { it.stringValue() == IDLE_PLAYING_MARKER }
    val innerIsPlayingRef = preheatInsns.subList(0, idleMarkerIdx).lastOrNull { insn ->
        insn.opcode == Opcode.INVOKE_VIRTUAL &&
            insn.methodReference()?.let { it.parameterTypes.isEmpty() && it.returnType == "Z" } == true
    }?.methodReference() ?: throw PatchException("isPlaying() call not found in TrackPreHeat")

    fun findKkvCallRef(sample: String, methodPredicate: (Method) -> Boolean): MethodReference {
        val method = kkvClass.methods.singleOrNull(methodPredicate)
            ?: throw PatchException("Method $sample was not found in $kkvType")
        val refFromSwapOrHost = (swapInsns + hostClass.methods.flatMap { it.instructionsList() })
            .firstNotNullOfOrNull { insn ->
                insn.methodReference()?.takeIf {
                    it.definingClass == kkvType &&
                        it.name == method.name &&
                        it.returnType == method.returnType &&
                        it.parameterTypes.size == method.parameterTypes.size
                }
            }
        if (refFromSwapOrHost != null) return refFromSwapOrHost
        // Fallback: look across all classes for any MethodReference to kkvType.method.name
        return swapInsns.firstNotNullOfOrNull { it.methodReference()?.takeIf { it.definingClass == kkvType && it.name == method.name } }
            ?: kkvMethodRef(method)
    }

    val kkvStateMethod = findKkvCallRef("playbackState") {
        it.name == ifaceStateRef.name && it.parameterTypes.isEmpty() && it.returnType == "I"
    }
    val kkvPlayWhenReadyMethod = findKkvCallRef("playWhenReady") {
        it.name == ifacePwrRef.name && it.parameterTypes.isEmpty() && it.returnType == "Z"
    }
    val kkvPositionMethod = findKkvCallRef("currentPosition") {
        it.name == ifacePosRef.name && it.parameterTypes.isEmpty() && it.returnType == "J"
    }
    val kkvDurationMethod = findKkvCallRef("getDuration") {
        it.name == "getDuration" && it.parameterTypes.isEmpty() && it.returnType == "J"
    }
    val kkvIsPlayingMethod = findKkvCallRef("isPlaying") { m ->
        m.parameterTypes.isEmpty() && m.returnType == "Z" &&
            m.instructionsList().any { insn ->
                val ref = insn.methodReference()
                ref?.definingClass == innerIsPlayingRef.definingClass &&
                    ref.name == innerIsPlayingRef.name &&
                    ref.returnType == "Z"
            }
    }

    // CrossfadingExoPlayerImpl.setPlayWhenReady(Z)V delegates directly to kkvSetPlayWhenReadyMethod
    val setPlayWhenReadyMethod = hostClass.methods.singleOrNull { m ->
        m.parameterTypes.map(Any::toString) == listOf("Z") &&
            m.returnType == "V" &&
            m.instructionsList().let { insns ->
                insns.size <= 10 && insns.any { it.methodReference() == kkvSetPlayWhenReadyMethod }
            }
    } ?: throw PatchException("setPlayWhenReady(Z)V not found on ${hostClass.type}")

    // Locate Lust (implements listenerInterface and calls updateStateMethod)
    val updateStateHolderCallName = stateHolderClass.methods
        .single { it.hasStringConstant(UPDATE_STATE_MARKER) }
        .name
    val listenerClass = app.morphe.patcher.patch.classDefByOrNull { candidate ->
        candidate.interfaces.contains(listenerInterface) &&
            candidate.fields.any { it.type == stateHolderClass.type } &&
            candidate.methods.any { m ->
                m.parameterTypes.map(Any::toString) == listOf("I") &&
                    m.returnType == "V" &&
                    m.instructionsList().any { insn ->
                        val ref = insn.methodReference()
                        ref?.definingClass == stateHolderClass.type && ref.name == updateStateHolderCallName
                    }
            }
    } ?: throw PatchException("Playback state listener implementing $listenerInterface not found")
    val onStateChangedMethod = listenerClass.methods.single { m ->
        m.parameterTypes.map(Any::toString) == listOf("I") &&
            m.returnType == "V" &&
            m.instructionsList().any { insn ->
                val ref = insn.methodReference()
                ref?.definingClass == stateHolderClass.type && ref.name == updateStateHolderCallName
            }
    }
    val onStateChangedRef = kkvMethodRef(
        com.android.tools.smali.dexlib2.immutable.ImmutableMethod(
            listenerInterface,
            onStateChangedMethod.name,
            listOf(ImmutableMethodParameter("I", null, null)),
            "V",
            AccessFlags.PUBLIC.value or AccessFlags.ABSTRACT.value,
            null,
            null,
            null,
        ),
    )

    // Discover the two fade StateFlow fields (b58.t and b58.s) + flow.getValue() in swapPlayer right before cmpg-float 1.0f
    val fadeFlows = discoverFadeFlows(hostClass.type, swapInsns)

    return PlayerBindings(
        hostClass = hostClass,
        swapMethod = swapMethod,
        setPlayWhenReadyMethod = setPlayWhenReadyMethod,
        prepareParamsType = prepareParamsType,
        isCrossfadingField = isCrossfadingField,
        managerFieldOnHost = managerFieldOnHost,
        managerClass = managerClass,
        activeHolderMethod = activeHolderMethod,
        idleHolderField = idleHolderField,
        listenersField = listenersField,
        holderType = holderType,
        holderBundleField = holderBundleField,
        holderMetaField = holderMetaField,
        bundleType = bundleType,
        bundleKkvField = bundleKkvField,
        kkvType = kkvType,
        kkvStateMethod = kkvStateMethod,
        kkvIsPlayingMethod = kkvIsPlayingMethod,
        kkvPlayWhenReadyMethod = kkvPlayWhenReadyMethod,
        kkvPositionMethod = kkvPositionMethod,
        kkvDurationMethod = kkvDurationMethod,
        kkvSetPlayWhenReadyMethod = kkvSetPlayWhenReadyMethod,
        kkvStopMethod = stopAfterMove,
        seekIfNeededMethod = seekIfNeededMethod,
        listenerInterface = listenerInterface,
        onStateChangedMethod = onStateChangedRef,
        fadeFlows = fadeFlows,
        preheatClass = preheatClass,
        preheatInvokeSuspend = preheatInvokeSuspend,
    )
}

private fun kkvMethodRef(method: Method): MethodReference =
    object : com.android.tools.smali.dexlib2.base.reference.BaseMethodReference() {
        override fun getDefiningClass(): String = method.definingClass
        override fun getName(): String = method.name
        override fun getParameterTypes(): List<CharSequence> = method.parameterTypes.map { it.toString() }
        override fun getReturnType(): String = method.returnType
    }

private fun findCrossfadingField(prepareParamsClass: ClassDef, prepareParamsType: String): FieldReference {
    val toString = prepareParamsClass.methods.singleOrNull {
        it.name == "toString" && it.hasStringConstant(IS_CROSSFADING_LABEL)
    } ?: throw PatchException("PrepareParams.toString() not found in $prepareParamsType")
    val insns = toString.instructionsList()
    val start = insns.indexOfFirst { it.stringValue() == IS_CROSSFADING_LABEL }
    return insns.drop(start + 1).firstNotNullOfOrNull { insn ->
        insn.fieldReference()?.takeIf {
            insn.opcode == Opcode.IGET_BOOLEAN &&
                it.definingClass == prepareParamsType &&
                it.type == "Z"
        }
    } ?: throw PatchException("isCrossfading field not found in $prepareParamsType")
}

private fun discoverFadeFlows(
    hostType: String,
    swapInsns: List<Instruction>,
): List<Pair<FieldReference, MethodReference>> {
    swapInsns.forEachIndexed { constOneIdx, insn ->
        if (insn.opcode != Opcode.CONST_HIGH16 ||
            (insn as? NarrowLiteralInstruction)?.narrowLiteral != FLOAT_ONE_BITS
        ) {
            return@forEachIndexed
        }
        val window = swapInsns.subList(maxOf(0, constOneIdx - 12), minOf(swapInsns.size, constOneIdx + 16))
        val fields = mutableListOf<Pair<FieldReference, MethodReference>>()
        for (i in window.indices) {
            val field = window[i].fieldReference() ?: continue
            if (window[i].opcode != Opcode.IGET_OBJECT || field.definingClass != hostType) continue
            val getVal = window.drop(i + 1).firstOrNull { call ->
                call.opcode == Opcode.INVOKE_VIRTUAL &&
                    call.methodReference()?.let {
                        it.definingClass == field.type &&
                            it.parameterTypes.isEmpty() &&
                            it.returnType == OBJECT
                    } == true
            }?.methodReference() ?: continue
            fields += field to getVal
        }
        val distinct = fields.distinctBy { it.first.name }
        if (distinct.size >= 2) return distinct.take(2)
    }
    return emptyList()
}

/**
 * Skips redundant {@code seekTo(0)} in {@code InternalPlayerManager.seekIfNeeded} when the
 * preheated player is already {@code STATE_READY} within 25 ms of the target position.
 */
private fun patchSeekIfNeeded(bindings: PlayerBindings) {
    val seekMethod = mutableClassDefBy(bindings.managerClass.type)
        .methods
        .single {
            it.name == bindings.seekIfNeededMethod.name &&
                it.parameterTypes.map(Any::toString) == bindings.seekIfNeededMethod.parameterTypes.map(Any::toString) &&
                it.returnType == "Z"
        }
    val impl = seekMethod.implementation
        ?: throw PatchException("seekIfNeeded has no implementation")
    // Local v0..v4 are guaranteed unused at entry (v0/v1 overwritten immediately by const-wide/16).
    if (impl.registerCount - seekMethod.parameterCountCompat() < 5) {
        throw PatchException("seekIfNeeded does not have enough scratch registers")
    }
    seekMethod.addInstructions(
        0,
        """
            move-object/from16 v0, p0
            if-eqz v0, :nyandex_stock_seek
            iget-object v0, v0, ${bindings.bundleType}->${bindings.bundleKkvField.name}:${bindings.kkvType}
            if-eqz v0, :nyandex_stock_seek
            invoke-virtual {v0}, ${bindings.kkvType}->${bindings.kkvStateMethod.name}()I
            move-result v1
            invoke-virtual {v0}, ${bindings.kkvType}->${bindings.kkvPositionMethod.name}()J
            move-result-wide v2
            move-object/from16 v4, p1
            invoke-static/range {v1 .. v4}, $GAPLESS_EXTENSION->shouldSkipSeek(I${"J"}$LONG_BOX)Z
            move-result v0
            if-eqz v0, :nyandex_stock_seek
            const/4 v0, 0x0
            return v0
            :nyandex_stock_seek
            nop
        """.trimIndent(),
    )
}

private fun Method.parameterCountCompat(): Int =
    parameterTypes.sumOf { if (it.toString() == "J" || it.toString() == "D") 2 else 1 } +
        (if (AccessFlags.STATIC.isSet(accessFlags)) 0 else 1)

/**
 * Cancels any delayed tail {@code stop()} right before {@code preHeatPlayer} stops an idle wrapper,
 * and triggers pre-EOF monitoring right after {@code fyw.d} is updated with the preheated track.
 */
private fun patchPreheatCoroutine(bindings: PlayerBindings) {
    val mutablePreheat = mutableClassDefBy(bindings.preheatClass.type)
    val invokeSuspend = mutablePreheat.methods.single { it.name == bindings.preheatInvokeSuspend.name }
    val insns = invokeSuspend.instructionsList()
    val markerIdx = insns.indexOfFirst { it.stringValue() == IDLE_PLAYING_MARKER }
    if (markerIdx < 0) throw PatchException("Idle playing marker missing in TrackPreHeat.invokeSuspend")

    val stopRelIdx = insns.drop(markerIdx).indexOfFirst { insn ->
        insn.opcode == Opcode.INVOKE_VIRTUAL && insn.methodReference() == bindings.kkvStopMethod
    }
    if (stopRelIdx < 0) throw PatchException("kkv.stop() after preheat marker not found")
    val stopIdx = markerIdx + stopRelIdx
    val stopReg = (insns[stopIdx] as com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction).registerC

    val idlePutRelIdx = insns.drop(stopIdx).indexOfFirst { insn ->
        insn.opcode == Opcode.IPUT_OBJECT && insn.fieldReference() == bindings.idleHolderField
    }
    if (idlePutRelIdx < 0) throw PatchException("idleHolder assignment after preheat stop() not found")
    val idlePutIdx = stopIdx + idlePutRelIdx
    val managerReg = (insns[idlePutIdx] as TwoRegisterInstruction).registerB

    // Patch from bottom to top so earlier indices remain valid.
    invokeSuspend.addInstructions(
        idlePutIdx + 1,
        "invoke-static/range {v$managerReg .. v$managerReg}, $GAPLESS_EXTENSION->onPreheated(Ljava/lang/Object;)V",
    )
    invokeSuspend.addInstructions(
        stopIdx,
        "invoke-static/range {v$stopReg .. v$stopReg}, $GAPLESS_EXTENSION->cancelScheduledStop(Ljava/lang/Object;)V",
    )
}

/**
 * Notifies {@code GaplessPlayback} whenever {@code CrossfadingExoPlayerImpl.setPlayWhenReady(Z)}
 * changes playback state so the pre-EOF monitor starts/pauses cleanly.
 */
private fun patchSetPlayWhenReady(bindings: PlayerBindings) {
    val mutableHost = mutableClassDefBy(bindings.hostClass.type)
    val method = mutableHost.methods.single {
        it.name == bindings.setPlayWhenReadyMethod.name &&
            it.parameterTypes.map(Any::toString) == listOf("Z") &&
            it.returnType == "V"
    }
    val retIdx = method.instructionsList().indexOfLast { it.opcode == Opcode.RETURN_VOID }
    if (retIdx < 0) throw PatchException("return-void missing in ${bindings.hostClass.type}.setPlayWhenReady")
    method.addInstructions(
        retIdx,
        "invoke-static/range {p0 .. p1}, $GAPLESS_EXTENSION->onPlayWhenReadyChanged(Ljava/lang/Object;Z)V",
    )
}

/**
 * Wraps {@code swapPlayer(PrepareParams)} with {@code onEnterSwap}/{@code onExitSwap} and
 * replaces the three preheated-swap bottlenecks inside {@code nyandexOrigSwap}:
 * 1) coerces {@code seekIfNeeded} result so preheated {@code seekTo(pos-1); seekTo(pos)} is skipped
 * 2) avoids forcing {@code playWhenReady = false} when already playing & syncs {@code STATE_READY}
 * 3) lets a pre-EOF gapless outgoing player finish draining its short tail instead of hard-cutting
 */
private fun patchSwapPlayer(bindings: PlayerBindings) {
    val mutableHost = mutableClassDefBy(bindings.hostClass.type)
    val swapMethod = mutableHost.methods.single {
        it.name == bindings.swapMethod.name &&
            it.parameterTypes.map(Any::toString) == listOf(bindings.prepareParamsType)
    }

    val origCopy: MutableMethod = copyMethod(mutableHost, swapMethod, ORIG_SWAP_METHOD)
    patchPreheatedBranchInSwapCopy(origCopy, bindings)

    // Replace original swapPlayer body with clean enter/orig/finally-exit wrapper (locals=9: v0..v8, p0=v9, p1=v10 <= 15).
    val hostType = bindings.hostClass.type
    val mgrType = bindings.managerClass.type
    val holderType = bindings.holderType
    val bundleType = bindings.bundleType
    val kkvType = bindings.kkvType
    val paramsType = bindings.prepareParamsType

    replaceBody(
        mutableHost,
        swapMethod,
        9,
        """
            move-object v0, p0
            iget-object v1, v0, $hostType->${bindings.managerFieldOnHost.name}:$mgrType
            const/4 v2, 0x0
            if-eqz p1, :nyandex_no_params
            iget-boolean v2, p1, $paramsType->${bindings.isCrossfadingField.name}:Z
            :nyandex_no_params
            const/4 v3, 0x0
            const-wide/16 v4, -0x1
            const-wide/16 v6, -0x1
            if-eqz v1, :nyandex_got_outgoing
            invoke-virtual {v1}, $mgrType->${bindings.activeHolderMethod.name}()$holderType
            move-result-object v8
            if-eqz v8, :nyandex_got_outgoing
            iget-object v8, v8, $holderType->${bindings.holderBundleField.name}:$bundleType
            if-eqz v8, :nyandex_got_outgoing
            iget-object v8, v8, $bundleType->${bindings.bundleKkvField.name}:$kkvType
            if-eqz v8, :nyandex_got_outgoing
            invoke-virtual {v8}, $kkvType->${bindings.kkvPlayWhenReadyMethod.name}()Z
            move-result v3
            invoke-virtual {v8}, $kkvType->${bindings.kkvDurationMethod.name}()J
            move-result-wide v4
            invoke-virtual {v8}, $kkvType->${bindings.kkvPositionMethod.name}()J
            move-result-wide v6
            :nyandex_got_outgoing
            invoke-static/range {v0 .. v7}, $GAPLESS_EXTENSION->onEnterSwap(Ljava/lang/Object;Ljava/lang/Object;ZZJJ)V
            :nyandex_try_start
            invoke-virtual {p0, p1}, $hostType->$ORIG_SWAP_METHOD($paramsType)V
            :nyandex_try_end
            .catch Ljava/lang/Throwable; {:nyandex_try_start .. :nyandex_try_end} :nyandex_catch
            invoke-static {p0}, $GAPLESS_EXTENSION->onExitSwap(Ljava/lang/Object;)V
            return-void
            :nyandex_catch
            move-exception v0
            invoke-static {p0}, $GAPLESS_EXTENSION->onExitSwap(Ljava/lang/Object;)V
            throw v0
        """.trimIndent(),
    )
}

private fun patchPreheatedBranchInSwapCopy(origCopy: MutableMethod, bindings: PlayerBindings) {
    val insns = origCopy.instructionsList()
    val junkIdx = insns.indexOfFirst { it.stringValue() == JUNK_AFTER_SWAP_MARKER }
    if (junkIdx < 0) throw PatchException("Junk marker missing in $ORIG_SWAP_METHOD")

    val seekIdx = insns.subList(0, junkIdx).indexOfLast { insn ->
        insn.opcode == Opcode.INVOKE_STATIC &&
            insn.methodReference()?.let {
                it.definingClass == bindings.managerClass.type && it.returnType == "Z" && it.parameterTypes.size == 2
            } == true
    }
    if (seekIdx < 0 || insns[seekIdx + 1].opcode != Opcode.MOVE_RESULT) {
        throw PatchException("seekIfNeeded call site missing in $ORIG_SWAP_METHOD")
    }
    val seekResultReg = (insns[seekIdx + 1] as OneRegisterInstruction).registerA

    val moveIdx = insns.subList(seekIdx, junkIdx).indexOfFirst { insn ->
        insn.opcode == Opcode.INVOKE_VIRTUAL &&
            insn.methodReference()?.let {
                it.definingClass == bindings.managerClass.type && it.parameterTypes.size == 2 && it.returnType == "V"
            } == true
    } + seekIdx
    if (moveIdx <= seekIdx) throw PatchException("moveListeners call missing in $ORIG_SWAP_METHOD")

    val pwrIdx = insns.subList(moveIdx, junkIdx).indexOfFirst { insn ->
        insn.opcode == Opcode.INVOKE_VIRTUAL && insn.methodReference() == bindings.kkvSetPlayWhenReadyMethod
    } + moveIdx
    if (pwrIdx <= moveIdx) throw PatchException("setPlayWhenReady(Z) after moveListeners missing in $ORIG_SWAP_METHOD")
    val newKkvReg = (insns[pwrIdx] as com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction).registerC

    val stopIdx = insns.subList(pwrIdx, junkIdx).indexOfFirst { insn ->
        insn.opcode == Opcode.INVOKE_VIRTUAL && insn.methodReference() == bindings.kkvStopMethod
    } + pwrIdx
    if (stopIdx <= pwrIdx) throw PatchException("stop() after setPlayWhenReady missing in $ORIG_SWAP_METHOD")
    val oldKkvReg = (insns[stopIdx] as com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction).registerC

    // Apply edits from bottom to top so indices above stay exact.
    origCopy.replaceInstruction(
        stopIdx,
        "invoke-static/range {v$oldKkvReg .. v$oldKkvReg}, $GAPLESS_EXTENSION->stopOutgoingPlayer(Ljava/lang/Object;)V",
    )
    origCopy.replaceInstruction(
        pwrIdx,
        "invoke-static/range {v$newKkvReg .. v$newKkvReg}, $GAPLESS_EXTENSION->applyPlayWhenReadyAndNotify(Ljava/lang/Object;)V",
    )
    origCopy.addInstructions(
        seekIdx + 2,
        """
            invoke-static/range {v$seekResultReg .. v$seekResultReg}, $GAPLESS_EXTENSION->coerceSkipReseek(Z)Z
            move-result v$seekResultReg
        """.trimIndent(),
    )
}

/**
 * Adds fast, reflection-free bridge methods on {@code CrossfadingExoPlayerImpl} so
 * {@code GaplessPlayback} never depends on obfuscated field/method names at runtime.
 */
private fun addBridgeMethods(bindings: PlayerBindings) {
    val mutableHost = mutableClassDefBy(bindings.hostClass.type)
    val hostType = bindings.hostClass.type
    val mgrType = bindings.managerClass.type
    val holderType = bindings.holderType
    val bundleType = bindings.bundleType
    val kkvType = bindings.kkvType

    // 1. nyandexReadSnapshot(Object hostObj, long[] out) -> boolean
    val fadeCheckSmali = if (bindings.fadeFlows.size == 2) {
        val (f0, m0) = bindings.fadeFlows[0]
        val (f1, m1) = bindings.fadeFlows[1]
        """
            iget-object v2, v0, $hostType->${f0.name}:${f0.type}
            if-eqz v2, :nyandex_no_preheat
            invoke-virtual {v2}, ${f0.type}->${m0.name}()Ljava/lang/Object;
            move-result-object v2
            check-cast v2, Ljava/lang/Number;
            invoke-virtual {v2}, Ljava/lang/Number;->floatValue()F
            move-result v2
            const/high16 v3, 0x3f800000
            cmpg-float v4, v2, v3
            if-ltz v4, :nyandex_no_preheat
            iget-object v2, v0, $hostType->${f1.name}:${f1.type}
            if-eqz v2, :nyandex_no_preheat
            invoke-virtual {v2}, ${f1.type}->${m1.name}()Ljava/lang/Object;
            move-result-object v2
            check-cast v2, Ljava/lang/Number;
            invoke-virtual {v2}, Ljava/lang/Number;->floatValue()F
            move-result v2
            cmpg-float v4, v2, v3
            if-ltz v4, :nyandex_no_preheat
        """.trimIndent()
    } else {
        ""
    }

    val readSnapshot = ImmutableMethod(
        hostType,
        "nyandexReadSnapshot",
        listOf(
            ImmutableMethodParameter(OBJECT, null, null),
            ImmutableMethodParameter(LONG_ARRAY, null, null),
        ),
        "Z",
        AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
        null,
        null,
        MutableMethodImplementation(10), // v0..v7 locals + p0=v8, p1=v9 (all <= 15)
    ).toMutable()
    readSnapshot.addInstructions(
        0,
        """
            if-eqz p0, :nyandex_fail
            if-eqz p1, :nyandex_fail
            check-cast p0, $hostType
            move-object v0, p0
            iget-object v1, v0, $hostType->${bindings.managerFieldOnHost.name}:$mgrType
            if-eqz v1, :nyandex_fail
            invoke-virtual {v1}, $mgrType->${bindings.activeHolderMethod.name}()$holderType
            move-result-object v2
            if-eqz v2, :nyandex_fail
            iget-object v2, v2, $holderType->${bindings.holderBundleField.name}:$bundleType
            if-eqz v2, :nyandex_fail
            iget-object v2, v2, $bundleType->${bindings.bundleKkvField.name}:$kkvType
            if-eqz v2, :nyandex_fail
            invoke-virtual {v2}, $kkvType->${bindings.kkvStateMethod.name}()I
            move-result v3
            int-to-long v4, v3
            const/4 v3, 0x0
            aput-wide v4, p1, v3
            invoke-virtual {v2}, $kkvType->${bindings.kkvIsPlayingMethod.name}()Z
            move-result v3
            int-to-long v4, v3
            const/4 v3, 0x1
            aput-wide v4, p1, v3
            invoke-virtual {v2}, $kkvType->${bindings.kkvPositionMethod.name}()J
            move-result-wide v4
            const/4 v3, 0x2
            aput-wide v4, p1, v3
            invoke-virtual {v2}, $kkvType->${bindings.kkvDurationMethod.name}()J
            move-result-wide v4
            const/4 v3, 0x3
            aput-wide v4, p1, v3
            invoke-static {v2}, Ljava/lang/System;->identityHashCode(Ljava/lang/Object;)I
            move-result v3
            int-to-long v4, v3
            const/4 v3, 0x5
            aput-wide v4, p1, v3
            const-wide/16 v4, 0x0
            const/4 v3, 0x4
            aput-wide v4, p1, v3
            $fadeCheckSmali
            iget-object v2, v1, $mgrType->${bindings.idleHolderField.name}:Ljava/lang/Object;
            check-cast v2, $holderType
            if-eqz v2, :nyandex_no_preheat
            iget-object v3, v2, $holderType->${bindings.holderMetaField.name}:${bindings.holderMetaField.type}
            if-eqz v3, :nyandex_no_preheat
            iget-object v2, v2, $holderType->${bindings.holderBundleField.name}:$bundleType
            if-eqz v2, :nyandex_no_preheat
            iget-object v2, v2, $bundleType->${bindings.bundleKkvField.name}:$kkvType
            if-eqz v2, :nyandex_no_preheat
            invoke-virtual {v2}, $kkvType->${bindings.kkvStateMethod.name}()I
            move-result v3
            const/4 v2, 0x3
            if-ne v3, v2, :nyandex_no_preheat
            const-wide/16 v4, 0x1
            const/4 v3, 0x4
            aput-wide v4, p1, v3
            :nyandex_no_preheat
            const/4 v0, 0x1
            return v0
            :nyandex_fail
            const/4 v0, 0x0
            return v0
        """.trimIndent(),
    )
    mutableHost.methods.add(readSnapshot)

    // 2 & 3. nyandexTriggerEnded (state=4) and nyandexNotifyReady (state=3)
    fun addListenerNotifier(name: String, stateLiteral: Int) {
        val notifier = ImmutableMethod(
            hostType,
            name,
            listOf(ImmutableMethodParameter(OBJECT, null, null)),
            "V",
            AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
            null,
            null,
            MutableMethodImplementation(6), // v0..v4 locals + p0=v5
        ).toMutable()
        notifier.addInstructions(
            0,
            """
                if-eqz p0, :nyandex_done
                check-cast p0, $hostType
                iget-object v0, p0, $hostType->${bindings.managerFieldOnHost.name}:$mgrType
                if-eqz v0, :nyandex_done
                iget-object v0, v0, $mgrType->${bindings.listenersField.name}:Ljava/lang/Object;
                check-cast v0, Ljava/util/ArrayList;
                if-eqz v0, :nyandex_done
                invoke-virtual {v0}, Ljava/util/ArrayList;->size()I
                move-result v1
                const/4 v2, 0x0
                const/4 v3, 0x$stateLiteral
                :nyandex_loop
                if-ge v2, v1, :nyandex_done
                invoke-virtual {v0, v2}, Ljava/util/ArrayList;->get(I)Ljava/lang/Object;
                move-result-object v4
                add-int/lit8 v2, v2, 0x1
                if-eqz v4, :nyandex_loop
                check-cast v4, ${bindings.listenerInterface}
                invoke-interface {v4, v3}, ${bindings.listenerInterface}->${bindings.onStateChangedMethod.name}(I)V
                goto :nyandex_loop
                :nyandex_done
                return-void
            """.trimIndent(),
        )
        mutableHost.methods.add(notifier)
    }

    addListenerNotifier("nyandexTriggerEnded", 4)
    addListenerNotifier("nyandexNotifyReady", 3)

    // 4. nyandexStopPlayer(Object playerObj)
    val stopPlayer = ImmutableMethod(
        hostType,
        "nyandexStopPlayer",
        listOf(ImmutableMethodParameter(OBJECT, null, null)),
        "V",
        AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
        null,
        null,
        MutableMethodImplementation(2),
    ).toMutable()
    stopPlayer.addInstructions(
        0,
        """
            if-eqz p0, :nyandex_done
            check-cast p0, $kkvType
            invoke-virtual {p0}, $kkvType->${bindings.kkvStopMethod.name}()V
            :nyandex_done
            return-void
        """.trimIndent(),
    )
    mutableHost.methods.add(stopPlayer)

    // 5. nyandexSetPlayWhenReady(Object playerObj, boolean pwr)
    val setPwr = ImmutableMethod(
        hostType,
        "nyandexSetPlayWhenReady",
        listOf(
            ImmutableMethodParameter(OBJECT, null, null),
            ImmutableMethodParameter("Z", null, null),
        ),
        "V",
        AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
        null,
        null,
        MutableMethodImplementation(3),
    ).toMutable()
    setPwr.addInstructions(
        0,
        """
            if-eqz p0, :nyandex_done
            check-cast p0, $kkvType
            invoke-virtual {p0, p1}, $kkvType->${bindings.kkvSetPlayWhenReadyMethod.name}(Z)V
            :nyandex_done
            return-void
        """.trimIndent(),
    )
    mutableHost.methods.add(setPwr)
}
