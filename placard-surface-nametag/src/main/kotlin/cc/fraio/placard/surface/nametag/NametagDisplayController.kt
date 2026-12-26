package cc.fraio.placard.surface.nametag

import cc.fraio.placard.api.viewer.ViewerSession
import cc.fraio.placard.core.PlacardEngine
import cc.fraio.placard.core.packet.BillboardMode
import cc.fraio.placard.core.packet.DisplayEntitySpec
import cc.fraio.placard.core.packet.DisplayKind
import cc.fraio.placard.core.packet.DisplayMetadata
import cc.fraio.placard.core.packet.MetadataEntry
import net.kyori.adventure.text.Component
import java.util.UUID
import java.util.concurrent.ThreadLocalRandom

internal class NametagDisplayController(
    private val engine: PlacardEngine,
) {
    fun spawnAndAttach(
        viewer: ViewerSession,
        target: TargetPlayerState,
        entry: TrackedTarget,
        config: NametagConfig,
        rendered: Component,
    ) {
        val displayId = engine.packetBackend.nextEntityId()
        viewer.trackEntity(displayId)
        val rng = ThreadLocalRandom.current()
        val opacity: Byte = if (target.sneaking) SNEAK_OPACITY else NORMAL_OPACITY
        engine.packetBackend.entities.spawnDisplay(
            viewer.uuid,
            DisplayEntitySpec(
                entityId = displayId,
                uuid = UUID(rng.nextLong(), rng.nextLong()),
                kind = DisplayKind.TEXT,
                x = target.x,
                y = target.y + 1.8,
                z = target.z,
                metadata = DisplayMetadata.textDisplay(
                    text = rendered,
                    billboard = BillboardMode.CENTER,
                    translationX = config.offsetX,
                    translationY = config.offsetY,
                    translationZ = config.offsetZ,
                    textOpacity = opacity,
                    seeThrough = !target.sneaking,
                ),
            ),
        )
        entry.displayEntityId = displayId
        entry.lastText = rendered
        entry.wasSneaking = target.sneaking
        entry.offsetX = config.offsetX
        entry.offsetY = config.offsetY
        entry.offsetZ = config.offsetZ
        entry.lastAppliedConfig = config

        val passengers = appendEntityId(entry.realPassengers, displayId)
        engine.packetBackend.entities.setPassengers(viewer.uuid, entry.entityId, passengers)
    }

    fun updateDisplay(
        viewer: ViewerSession,
        target: TargetPlayerState,
        entry: TrackedTarget,
        config: NametagConfig,
        rendered: Component,
    ) {
        val sneakChanged = entry.wasSneaking != target.sneaking
        val offsetChanged = entry.offsetX != config.offsetX ||
            entry.offsetY != config.offsetY ||
            entry.offsetZ != config.offsetZ
        val textSameRef = entry.lastText === rendered
        val textChanged = !textSameRef && entry.lastText != rendered

        // Re-arm reference equality on equal-value hits so subsequent ticks hit ===.
        entry.lastAppliedConfig = config
        entry.lastText = rendered

        if (!sneakChanged && !offsetChanged && !textChanged) {
            return
        }

        val metadata = buildDeltaMetadata(
            textChanged = textChanged,
            rendered = rendered,
            offsetChanged = offsetChanged,
            config = config,
            sneakChanged = sneakChanged,
            sneaking = target.sneaking,
        )
        if (sneakChanged) entry.wasSneaking = target.sneaking
        if (offsetChanged) {
            entry.offsetX = config.offsetX
            entry.offsetY = config.offsetY
            entry.offsetZ = config.offsetZ
        }
        engine.packetBackend.entities.updateMetadata(viewer.uuid, entry.displayEntityId, metadata)
    }

    fun destroyTag(viewer: ViewerSession, entry: TrackedTarget) {
        val displayId = entry.displayEntityId
        if (displayId == -1) return
        entry.displayEntityId = -1
        entry.lastText = null
        entry.lastAppliedConfig = null
        viewer.untrackEntity(displayId)
        // DESTROY_ENTITIES detaches only displayId without disturbing real passengers.
        engine.packetBackend.entities.destroy(viewer.uuid, intArrayOf(displayId))
    }

    private fun buildDeltaMetadata(
        textChanged: Boolean,
        rendered: Component,
        offsetChanged: Boolean,
        config: NametagConfig,
        sneakChanged: Boolean,
        sneaking: Boolean,
    ): List<MetadataEntry> {
        if (textChanged && !offsetChanged && !sneakChanged) {
            return DisplayMetadata.textOnly(rendered)
        }
        if (offsetChanged && !textChanged && !sneakChanged) {
            return listOf(MetadataEntry.Vector3Val(11, config.offsetX, config.offsetY, config.offsetZ))
        }
        if (sneakChanged && !textChanged && !offsetChanged) {
            return listOf(
                MetadataEntry.ByteVal(26, if (sneaking) SNEAK_OPACITY else NORMAL_OPACITY),
                MetadataEntry.ByteVal(27, if (sneaking) SNEAK_FLAGS else NORMAL_FLAGS),
            )
        }
        val entries = ArrayList<MetadataEntry>(4)
        if (offsetChanged) {
            entries += MetadataEntry.Vector3Val(11, config.offsetX, config.offsetY, config.offsetZ)
        }
        if (textChanged) {
            entries += MetadataEntry.ComponentVal(23, rendered)
        }
        if (sneakChanged) {
            entries += MetadataEntry.ByteVal(26, if (sneaking) SNEAK_OPACITY else NORMAL_OPACITY)
            entries += MetadataEntry.ByteVal(27, if (sneaking) SNEAK_FLAGS else NORMAL_FLAGS)
        }
        return entries
    }

    private companion object {
        const val SNEAK_OPACITY: Byte = 100
        const val NORMAL_OPACITY: Byte = -1
        const val SNEAK_FLAGS: Byte = 0x00
        const val NORMAL_FLAGS: Byte = 0x02 // seeThrough
    }
}
