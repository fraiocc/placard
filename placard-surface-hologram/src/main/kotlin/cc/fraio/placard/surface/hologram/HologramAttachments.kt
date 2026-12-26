package cc.fraio.placard.surface.hologram

import cc.fraio.placard.api.hologram.HologramLocation
import cc.fraio.placard.api.hologram.HologramStyle
import cc.fraio.placard.api.viewer.ViewerSession
import cc.fraio.placard.core.PlacardEngine
import cc.fraio.placard.core.packet.DisplayEntitySpec
import cc.fraio.placard.core.packet.DisplayKind
import cc.fraio.placard.core.packet.DisplayMetadata
import cc.fraio.placard.core.packet.MetadataEntry
import java.util.UUID

internal class HologramAttachments(
    private val engine: PlacardEngine,
    private val renderer: HologramRenderer,
) {
    fun spawn(
        viewer: ViewerSession,
        spawned: SpawnedHologram,
        specs: List<DisplayAttachmentSpec>,
        loc: HologramLocation,
        style: HologramStyle,
        viewDistance: Double,
        tick: Long,
    ) {
        val ids = IntArray(specs.size)
        val rot = spinAngle(tick)
        var hasSpin = false
        for (i in specs.indices) {
            val spec = specs[i]
            if (spec.spin) hasSpin = true
            val attId = engine.packetBackend.nextEntityId()
            ids[i] = attId
            viewer.trackEntity(attId)
            engine.packetBackend.entities.spawnDisplay(
                viewer.uuid,
                DisplayEntitySpec(
                    entityId = attId,
                    uuid = UUID.randomUUID(),
                    kind = spec.kind,
                    x = loc.x,
                    y = loc.y,
                    z = loc.z,
                    yaw = loc.yaw,
                    pitch = loc.pitch,
                    metadata = renderer.buildAttachmentMetadata(spec, style, viewDistance, if (spec.spin) rot else 0f),
                ),
            )
        }
        spawned.attachmentEntityIds = ids
        spawned.attachmentSpecs = specs
        spawned.hasSpinningAttachment = hasSpin
        spawned.lastSpinTick = tick
    }

    fun updateInPlace(
        viewer: ViewerSession,
        spawned: SpawnedHologram,
        style: HologramStyle,
        viewDistance: Double,
        tick: Long,
    ) {
        val specs = spawned.attachmentSpecs
        val ids = spawned.attachmentEntityIds
        val rot = spinAngle(tick)
        for (i in specs.indices) {
            if (i >= ids.size) break
            val spec = specs[i]
            val meta = renderer.buildAttachmentMetadata(
                spec,
                style,
                viewDistance,
                if (spec.spin) rot else 0f,
                resetInterpolation = true,
            )
            engine.packetBackend.entities.updateMetadata(viewer.uuid, ids[i], meta)
        }
        spawned.lastSpinTick = tick
    }

    fun tickSpin(
        viewer: ViewerSession,
        spawned: SpawnedHologram,
        style: HologramStyle,
        tick: Long,
    ) {
        if (!spawned.hasSpinningAttachment || spawned.lastSpinTick == tick) return
        spawned.lastSpinTick = tick
        val specs = spawned.attachmentSpecs
        val ids = spawned.attachmentEntityIds
        val step = Math.floorMod(tick, SPIN_STEPS.toLong()).toInt()
        val rot = SPIN_ANGLES[step]
        val interpDuration = (engine.mainConfig.surfaceIntervalsTicks["hologram"] ?: DEFAULT_SPIN_INTERP_TICKS).coerceIn(1, 20)
        var itemSpinMeta: List<MetadataEntry>? = null
        for (i in specs.indices) {
            val spec = specs[i]
            if (!spec.spin || i >= ids.size) continue
            val meta = if (spec.kind == DisplayKind.BLOCK) {
                val sx = spec.scale * style.scaleX
                val sy = spec.scale * style.scaleY
                val sz = spec.scale * style.scaleZ
                DisplayMetadata.spinOnlyBlock(
                    rotYRadians = rot,
                    baseX = style.translationX + spec.xOffset * style.scaleX,
                    baseY = style.translationY + spec.yOffset * style.scaleY - sy * 0.5f,
                    baseZ = style.translationZ,
                    halfScaleX = sx * 0.5f,
                    halfScaleZ = sz * 0.5f,
                    interpolationDuration = interpDuration,
                )
            } else {
                itemSpinMeta ?: (
                    if (interpDuration == DEFAULT_SPIN_INTERP_TICKS) {
                        DEFAULT_ITEM_SPIN_META[step]
                    } else {
                        DisplayMetadata.spinOnly(rot, interpDuration)
                    }
                ).also { itemSpinMeta = it }
            }
            engine.packetBackend.entities.updateMetadata(viewer.uuid, ids[i], meta)
        }
    }

    fun destroy(viewer: ViewerSession, spawned: SpawnedHologram) {
        val ids = spawned.attachmentEntityIds
        if (ids.isEmpty()) return
        for (id in ids) viewer.untrackEntity(id)
        engine.packetBackend.entities.destroy(viewer.uuid, ids)
        spawned.attachmentEntityIds = IntArray(0)
        spawned.attachmentSpecs = emptyList()
        spawned.hasSpinningAttachment = false
    }

    private fun spinAngle(tick: Long): Float =
        SPIN_ANGLES[Math.floorMod(tick, SPIN_STEPS.toLong()).toInt()]

    companion object {
        private const val SPIN_STEPS = 40
        private const val DEFAULT_SPIN_INTERP_TICKS = 2
        private val SPIN_ANGLES = FloatArray(SPIN_STEPS) { step ->
            (step.toFloat() / SPIN_STEPS.toFloat()) * (Math.PI * 2.0).toFloat()
        }
        private val DEFAULT_ITEM_SPIN_META = Array(SPIN_STEPS) { step ->
            DisplayMetadata.spinOnly(SPIN_ANGLES[step], DEFAULT_SPIN_INTERP_TICKS)
        }
    }
}
