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

        val entries = mutableListOf<MetadataEntry>()
        if (interpolationDelay != 0) entries += MetadataEntry.IntVal(8, interpolationDelay)
        if (interpolationDuration != 0) entries += MetadataEntry.IntVal(9, interpolationDuration)
        if (translationX != 0f || translationY != 0f || translationZ != 0f) {
            entries += MetadataEntry.Vector3Val(11, translationX, translationY, translationZ)
        }
        if (scaleX != 1f || scaleY != 1f || scaleZ != 1f) {
            entries += MetadataEntry.Vector3Val(12, scaleX, scaleY, scaleZ)
        }
        entries += MetadataEntry.ByteVal(15, billboard.wireValue)
        if (viewRange != 1.0f) entries += MetadataEntry.FloatVal(17, viewRange)
        entries += MetadataEntry.ComponentVal(23, text)
        entries += MetadataEntry.IntVal(24, lineWidth)
        entries += MetadataEntry.IntVal(25, backgroundColor)
        entries += MetadataEntry.ByteVal(26, textOpacity)
        entries += MetadataEntry.ByteVal(27, flags.toByte())
        return entries
    }

    fun textOnly(text: Component): List<MetadataEntry> =
        listOf(MetadataEntry.ComponentVal(23, text))
}
