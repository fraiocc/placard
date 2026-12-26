package cc.fraio.placard.core.packet

import net.kyori.adventure.text.Component

enum class BillboardMode(val wireValue: Byte) {
    FIXED(0),
    VERTICAL(1),
    HORIZONTAL(2),
    CENTER(3),
}

enum class TextAlignment(val bits: Int) {
    CENTER(0),
    LEFT(1),
    RIGHT(2),
}

// Entity metadata wire indices target Minecraft 1.21.11+ Display/TextDisplay.
object DisplayMetadata {
    fun textDisplay(
        text: Component,
        billboard: BillboardMode = BillboardMode.CENTER,
        translationX: Float = 0f,
        translationY: Float = 0f,
        translationZ: Float = 0f,
        scaleX: Float = 1f,
        scaleY: Float = 1f,
        scaleZ: Float = 1f,
        lineWidth: Int = 200,
        backgroundColor: Int = 0x40000000,
        textOpacity: Byte = -1,
        shadow: Boolean = false,
        seeThrough: Boolean = false,
        defaultBackground: Boolean = false,
        alignment: TextAlignment = TextAlignment.CENTER,
        viewRange: Float = 1.0f,
        interpolationDelay: Int = 0,
        interpolationDuration: Int = 0,
    ): List<MetadataEntry> {
        var flags = 0
        if (shadow) flags = flags or 0x01
        if (seeThrough) flags = flags or 0x02
        if (defaultBackground) flags = flags or 0x04
        flags = flags or ((alignment.bits and 0x03) shl 3)

        val entries = ArrayList<MetadataEntry>(11)
        if (interpolationDelay != 0 || interpolationDuration > 0) {
            entries += MetadataEntry.IntVal(8, interpolationDelay)
        }
        if (interpolationDuration != 0) entries += MetadataEntry.IntVal(9, interpolationDuration)
        entries += MetadataEntry.Vector3Val(11, translationX, translationY, translationZ)
        entries += MetadataEntry.Vector3Val(12, scaleX, scaleY, scaleZ)
        entries += MetadataEntry.ByteVal(15, billboard.wireValue)
        entries += MetadataEntry.FloatVal(17, viewRange)
        entries += MetadataEntry.ComponentVal(23, text)
        entries += MetadataEntry.IntVal(24, lineWidth)
        entries += MetadataEntry.IntVal(25, backgroundColor)
        entries += MetadataEntry.ByteVal(26, textOpacity)
        entries += MetadataEntry.ByteVal(27, flags.toByte())
        return entries
    }

    fun textOnly(text: Component): List<MetadataEntry> =
        listOf(MetadataEntry.ComponentVal(23, text))

    fun itemDisplay(
        itemKey: String,
        billboard: BillboardMode = BillboardMode.CENTER,
        translationX: Float = 0f,
        translationY: Float = 0f,
        translationZ: Float = 0f,
        scaleX: Float = 0.75f,
        scaleY: Float = 0.75f,
        scaleZ: Float = 0.75f,
        rotYRadians: Float = 0f,
        viewRange: Float = 1.0f,
        interpolationDuration: Int = 0,
        emitRotation: Boolean = false,
        resetInterpolation: Boolean = false,
    ): List<MetadataEntry> {
        val entries = ArrayList<MetadataEntry>(9)
        if (interpolationDuration > 0) {
            entries += MetadataEntry.IntVal(8, 0)
            entries += MetadataEntry.IntVal(9, interpolationDuration)
        } else if (resetInterpolation) {
            entries += MetadataEntry.IntVal(8, 0)
            entries += MetadataEntry.IntVal(9, 0)
        }
        entries += MetadataEntry.Vector3Val(11, translationX, translationY, translationZ)
        entries += MetadataEntry.Vector3Val(12, scaleX, scaleY, scaleZ)
        if (emitRotation || rotYRadians != 0f) {
            val half = rotYRadians * 0.5f
            entries += MetadataEntry.QuaternionVal(13, 0f, kotlin.math.sin(half), 0f, kotlin.math.cos(half))
        }
        entries += MetadataEntry.ByteVal(15, billboard.wireValue)
        entries += MetadataEntry.FloatVal(17, viewRange)
        entries += MetadataEntry.ItemVal(23, itemKey)
        entries += MetadataEntry.ByteVal(24, 7) // GROUND display transform
        return entries
    }

    fun blockDisplay(
        blockKey: String,
        billboard: BillboardMode = BillboardMode.FIXED,
        translationX: Float = -0.3f,
        translationY: Float = 0f,
        translationZ: Float = -0.3f,
        scaleX: Float = 0.6f,
        scaleY: Float = 0.6f,
        scaleZ: Float = 0.6f,
        rotYRadians: Float = 0f,
        viewRange: Float = 1.0f,
        interpolationDuration: Int = 0,
        emitRotation: Boolean = false,
        resetInterpolation: Boolean = false,
    ): List<MetadataEntry> {
        val entries = ArrayList<MetadataEntry>(8)
        if (interpolationDuration > 0) {
            entries += MetadataEntry.IntVal(8, 0)
            entries += MetadataEntry.IntVal(9, interpolationDuration)
        } else if (resetInterpolation) {
            entries += MetadataEntry.IntVal(8, 0)
            entries += MetadataEntry.IntVal(9, 0)
        }
        entries += MetadataEntry.Vector3Val(11, translationX, translationY, translationZ)
        entries += MetadataEntry.Vector3Val(12, scaleX, scaleY, scaleZ)
        if (emitRotation || rotYRadians != 0f) {
            val half = rotYRadians * 0.5f
            entries += MetadataEntry.QuaternionVal(13, 0f, kotlin.math.sin(half), 0f, kotlin.math.cos(half))
        }
        entries += MetadataEntry.ByteVal(15, billboard.wireValue)
        entries += MetadataEntry.FloatVal(17, viewRange)
        entries += MetadataEntry.BlockStateVal(23, blockKey)
        return entries
    }

    fun centeredBlockTranslation(
        baseX: Float,
        baseZ: Float,
        halfScaleX: Float,
        halfScaleZ: Float,
        rotYRadians: Float,
    ): Pair<Float, Float> {
        val cos = kotlin.math.cos(rotYRadians)
        val sin = kotlin.math.sin(rotYRadians)
        val tx = baseX - (halfScaleX * cos + halfScaleZ * sin)
        val tz = baseZ - (-halfScaleX * sin + halfScaleZ * cos)
        return tx to tz
    }

    fun spinOnly(rotYRadians: Float, interpolationDuration: Int = 2): List<MetadataEntry> {
        val half = rotYRadians * 0.5f
        return listOf(
            MetadataEntry.IntVal(8, 0),
            MetadataEntry.IntVal(9, interpolationDuration),
            MetadataEntry.QuaternionVal(13, 0f, kotlin.math.sin(half), 0f, kotlin.math.cos(half)),
        )
    }

    fun spinOnlyBlock(
        rotYRadians: Float,
        baseX: Float,
        baseY: Float,
        baseZ: Float,
        halfScaleX: Float,
        halfScaleZ: Float,
        interpolationDuration: Int = 2,
    ): List<MetadataEntry> {
        val half = rotYRadians * 0.5f
        val (tx, tz) = centeredBlockTranslation(baseX, baseZ, halfScaleX, halfScaleZ, rotYRadians)
        return listOf(
            MetadataEntry.IntVal(8, 0),
            MetadataEntry.IntVal(9, interpolationDuration),
            MetadataEntry.Vector3Val(11, tx, baseY, tz),
            MetadataEntry.QuaternionVal(13, 0f, kotlin.math.sin(half), 0f, kotlin.math.cos(half)),
        )
    }
}
