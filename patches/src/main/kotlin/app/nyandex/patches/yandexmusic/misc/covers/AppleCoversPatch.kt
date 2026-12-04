/*
 * Copyright 2026 Nyandex contributors.
 *
 * Nyandex: Yandex Music patches for Morphe Patcher.
 * Licensed under the GNU General Public License v3.0; see LICENSE and NOTICE.
 */

package app.nyandex.patches.yandexmusic.misc.covers

import app.morphe.patcher.StringComparisonType
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.replaceInstruction
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.classDefByStrings
import app.morphe.patcher.patch.classDefForEach
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.patch.patch
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod.Companion.toMutable
import app.nyandex.patches.yandexmusic.shared.Constants.COMPATIBILITY_YANDEX_MUSIC
import app.nyandex.patches.yandexmusic.shared.PARCELABLE
import app.nyandex.patches.yandexmusic.shared.STRING
import app.nyandex.patches.yandexmusic.util.fieldReference
import app.nyandex.patches.yandexmusic.util.hasStringConstant
import app.nyandex.patches.yandexmusic.util.instructionsList
import app.nyandex.patches.yandexmusic.util.mutableMethodOf
import app.nyandex.patches.yandexmusic.util.stringValue
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.builder.MutableMethodImplementation
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod
import com.android.tools.smali.dexlib2.immutable.ImmutableMethodParameter
import java.util.logging.Logger

private val logger = Logger.getLogger("YandexMusicAppleCovers")

private const val APPLE_COVERS_EXTENSION =
    "Lapp/nyandex/extension/yandexmusic/covers/AppleMusicCovers;"
private const val RESOLVE_ALBUM_VIDEO_METHOD = "nyandexResolveAlbumVideoUrl"

private const val ALBUM_TO_STRING = "Album(id="
private const val TITLE_LABEL = ", title="
private const val ARTISTS_LABEL = ", artists="
private const val BG_VIDEO_URL_LABEL = ", bgVideoUrl="
private const val LIST = "Ljava/util/List;"

val appleCoversPatch = patch(
    name = "Анимированные обложки Apple Music",
    description = "Подгружает анимированные обложки альбомов из Apple Music, если у альбома нет собственной видеообложки.",
) {
    compatibleWith(COMPATIBILITY_YANDEX_MUSIC)
    category("Главные")

    extendWith("extensions/apple-covers.mpe")

    execute {
        hookAlbumVideoCoverReads()
    }
}

/**
 * Find the Album domain model (`Album(id=...`) and locate its `title`, `artists`, and `bgVideoUrl`
 * fields structurally via `toString()`, then replace every UI read of `Album.bgVideoUrl` outside
 * the Album class itself with a call to `nyandexResolveAlbumVideoUrl(album)` which keeps native
 * Yandex video covers intact and falls back to Apple Music animated HLS covers when missing.
 */
private fun hookAlbumVideoCoverReads() {
    val albumClass = findAlbumModel()
    val albumType = albumClass.type
    val toString = albumClass.methods.singleOrNull {
        it.name == "toString" && it.parameterTypes.isEmpty() && it.hasStringConstant(BG_VIDEO_URL_LABEL)
    } ?: throw PatchException("Album.toString() was not found in $albumType")

    val titleField = toString.albumStringFieldsAfter(TITLE_LABEL, albumType).getOrNull(1)
        ?: toString.typedFieldAfterString(TITLE_LABEL, albumType, STRING)
        ?: throw PatchException("Album title field was not found in $albumType")
    val artistsField = toString.typedFieldAfterString(ARTISTS_LABEL, albumType, LIST)
        ?: throw PatchException("Album artists field was not found in $albumType")
    val bgVideoUrlField = toString.typedFieldAfterString(BG_VIDEO_URL_LABEL, albumType, STRING)
        ?: throw PatchException("Album bgVideoUrl field was not found in $albumType")

    val mutableAlbum = mutableClassDefBy(albumType)
    val helper = ImmutableMethod(
        albumType,
        RESOLVE_ALBUM_VIDEO_METHOD,
        listOf(ImmutableMethodParameter(albumType, null, null)),
        STRING,
        AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
        null,
        null,
        MutableMethodImplementation(4),
    ).toMutable()
    helper.addInstructions(
        0,
        """
            :try_start
            if-eqz p0, :null_album
            iget-object v0, p0, $albumType->${bgVideoUrlField.name}:$STRING
            iget-object v1, p0, $albumType->${titleField.name}:$STRING
            iget-object v2, p0, $albumType->${artistsField.name}:$LIST
            invoke-static {v0, v1, v2}, $APPLE_COVERS_EXTENSION->resolveAlbumVideoUrl($STRING$STRING$LIST)$STRING
            move-result-object v0
            return-object v0
            :null_album
            const/4 v0, 0x0
            return-object v0
            :try_end
            .catch Ljava/lang/Throwable; {:try_start .. :try_end} :fallback
            :fallback
            iget-object v0, p0, $albumType->${bgVideoUrlField.name}:$STRING
            return-object v0
        """,
    )
    mutableAlbum.methods.add(helper)

    val targets = mutableListOf<Triple<ClassDef, Method, List<Triple<Int, Int, Int>>>>()
    classDefForEach { classDef ->
        if (classDef.type == albumType) return@classDefForEach
        classDef.methods.forEach { method ->
            if (method.implementation == null) return@forEach
            val hits = method.instructionsList().mapIndexedNotNull { index, instruction ->
                if (instruction.opcode != Opcode.IGET_OBJECT) return@mapIndexedNotNull null
                val field = instruction.fieldReference() ?: return@mapIndexedNotNull null
                if (field.definingClass != albumType || field.name != bgVideoUrlField.name) {
                    return@mapIndexedNotNull null
                }
                val twoReg = instruction as? TwoRegisterInstruction ?: return@mapIndexedNotNull null
                Triple(index, twoReg.registerA, twoReg.registerB)
            }
            if (hits.isNotEmpty()) {
                targets += Triple(classDef, method, hits)
            }
        }
    }

    if (targets.isEmpty()) {
        throw PatchException("No readers of Album.${bgVideoUrlField.name} (bgVideoUrl) were found")
    }

    var hookedReads = 0
    targets.forEach { (owner, method, hits) ->
        val mutableMethod = mutableMethodOf(owner.type, method)
        hits.asReversed().forEach { (index, destReg, objReg) ->
            mutableMethod.replaceInstruction(
                index,
                "invoke-static {v$objReg}, $albumType->$RESOLVE_ALBUM_VIDEO_METHOD($albumType)$STRING",
            )
            mutableMethod.addInstructions(
                index + 1,
                "move-result-object v$destReg",
            )
            hookedReads++
        }
        logger.info("Hooked ${hits.size} bgVideoUrl read(s) in ${owner.type}.${method.name}")
    }
    logger.info(
        "Apple Music covers enabled on $albumType (title=${titleField.name}, artists=${artistsField.name}, " +
            "bgVideoUrl=${bgVideoUrlField.name}, readers=$hookedReads)",
    )
}

private fun findAlbumModel(): ClassDef =
    classDefByStrings(ALBUM_TO_STRING, StringComparisonType.EQUALS)
        .singleOrNull { candidate ->
            candidate.interfaces.contains(PARCELABLE) &&
                candidate.hasStringConstant(BG_VIDEO_URL_LABEL)
        }
        ?: throw PatchException("Album model was not found")

private fun Method.typedFieldAfterString(label: String, owner: String, expectedType: String): FieldReference? {
    val instructions = instructionsList()
    val start = instructions.indexOfFirst { it.stringValue() == label }
    if (start < 0) return null
    return instructions.drop(start + 1).firstNotNullOfOrNull { instruction ->
        instruction.fieldReference()
            ?.takeIf {
                instruction.opcode == Opcode.IGET_OBJECT &&
                    it.definingClass == owner &&
                    it.type == expectedType
            }
    }
}

private fun Method.albumStringFieldsAfter(label: String, owner: String): List<FieldReference> {
    val instructions = instructionsList()
    val start = instructions.indexOfFirst { it.stringValue() == label }
    if (start < 0) return emptyList()
    return instructions.drop(start + 1).mapNotNull { instruction ->
        instruction.fieldReference()
            ?.takeIf {
                instruction.opcode == Opcode.IGET_OBJECT &&
                    it.definingClass == owner &&
                    it.type == STRING
            }
    }
}
