package cc.fraio.placard.surface.hologram

import cc.fraio.placard.api.hologram.HologramDefinition
import cc.fraio.placard.api.hologram.HologramLocation
import cc.fraio.placard.api.hologram.HologramStyle
import cc.fraio.placard.api.text.Template
import cc.fraio.placard.core.packet.DisplayKind
import net.kyori.adventure.text.Component

internal class CompiledHologramLines(
    val templates: Array<Template>,
    val allStatic: Boolean,
    val generation: Long,
    @Volatile var staticComponent: Component? = null,
)

internal class InitialHologramRender(
    val text: Component,
    val compiled: CompiledHologramLines?,
    val lineComponents: Array<Component?>,
)

internal data class DisplayAttachmentSpec(
    val kind: DisplayKind,
    val key: String,
    val scale: Float,
    val spin: Boolean,
    val xOffset: Float,
    val yOffset: Float,
)

internal class ParsedHologramLines(
    val textLines: List<String>,
    val attachments: List<DisplayAttachmentSpec>,
)

internal class ActivePopup(
    val entityId: Int,
    val world: String,
    val riseDistance: Float,
    val animateAtTick: Long,
    val expiresAtTick: Long,
    var animated: Boolean = false,
)

internal class SpawnedHologram(
    val displayEntityId: Int,
    var interactionEntityId: Int?,
    var lastText: Component,
    var lastLocation: HologramLocation,
    var lastStyle: HologramStyle,
    var lastViewDistance: Double = 48.0,
    var lastRawLines: List<String> = emptyList(),
    var compiled: CompiledHologramLines? = null,
    var lastLineComponents: Array<Component?> = emptyArray(),
    var lastDefinition: HologramDefinition? = null,
    var hasCustomInteraction: Boolean = false,
    var lastInteractionWidth: Float = 0f,
    var lastInteractionHeight: Float = 0f,
    var lastInteractionTx: Float = 0f,
    var lastInteractionTy: Float = 0f,
    var lastInteractionTz: Float = 0f,
    var attachmentEntityIds: IntArray = IntArray(0),
    var attachmentSpecs: List<DisplayAttachmentSpec> = emptyList(),
    var hasSpinningAttachment: Boolean = false,
    var lastSpinTick: Long = -1L,
    var lastParsedSourceLines: List<String>? = null,
    var lastParsedLines: ParsedHologramLines? = null,
    var cachedHoverSourceStyle: HologramStyle? = null,
    var cachedHoverScale: Float = 1.0f,
    var cachedHoverStyle: HologramStyle? = null,
    var cachedPageIndex: Int = -1,
    var cachedPageTotal: Int = -1,
    var cachedPageRaw: List<String>? = null,
    var cachedPageLines: List<String>? = null,
)

internal class HologramViewerState(
    val spawned: HashMap<String, SpawnedHologram> = HashMap(2),
    val pageIndices: HashMap<String, Int> = HashMap(2),
    val popups: ArrayList<ActivePopup> = ArrayList(2),
    var closed: Boolean = false,
    var lastRegistryVersion: Long = -1L,
    var lastHasDynamicHoverCondition: Boolean = false,
    var lastPos: HologramSurface.ViewerPosition? = null,
    var lastWorld: String = "",
    var lastCellKey: Long = Long.MIN_VALUE,
    var hoveredHologramId: String? = null,
) {
    fun resetTracking() {
        hoveredHologramId = null
        lastRegistryVersion = -1L
        lastHasDynamicHoverCondition = false
        lastPos = null
        lastWorld = ""
        lastCellKey = Long.MIN_VALUE
    }
}
