package cc.fraio.placard.surface.hologram

import cc.fraio.placard.api.hologram.PopupSpec
import cc.fraio.placard.api.text.RenderContext
import cc.fraio.placard.api.viewer.ViewerSession
import cc.fraio.placard.core.PlacardEngine
import cc.fraio.placard.core.packet.DisplayEntitySpec
import cc.fraio.placard.core.packet.DisplayKind
import cc.fraio.placard.core.packet.DisplayMetadata
import cc.fraio.placard.core.packet.MetadataEntry
import java.util.UUID

internal class HologramPopups(
    private val engine: PlacardEngine,
    private val surfaceId: String,
    private val renderer: HologramRenderer,
    private val locationProvider: (UUID) -> HologramSurface.ViewerPosition?,
    private val stateAccessor: (ViewerSession) -> HologramViewerState?,
    private val isActive: () -> Boolean,
) {
    fun spawnPopup(spec: PopupSpec) {
        if (!isActive()) return
        if (!spec.location.x.isFinite() || !spec.location.y.isFinite() || !spec.location.z.isFinite()) return
        if (!spec.scale.isFinite() || spec.scale <= 0f || !spec.riseDistance.isFinite()) return
        if (!spec.viewDistance.isFinite() || spec.viewDistance <= 0.0) return

        val viewerFilter = spec.viewers
        val targets = if (viewerFilter != null) {
            viewerFilter.mapNotNull { engine.viewers.get(it) }
        } else {
            engine.viewers.all()
        }
        if (targets.isEmpty()) return

        val duration = spec.durationTicks.coerceIn(2, 200)
        val maxDistSq = spec.viewDistance * spec.viewDistance
        val viewRange = renderer.viewRange(spec.viewDistance)
        val billboard = renderer.parseBillboard(spec.billboard)

        for (viewer in targets) {
            engine.scheduler.runPlayer(viewer.uuid) {
                if (!isActive() || engine.viewers.get(viewer.uuid) !== viewer) return@runPlayer
                if (!viewer.capabilities.supportsDisplayEntities) return@runPlayer
                if (!viewer.isSurfaceEnabled(surfaceId)) return@runPlayer

                val pos = locationProvider(viewer.uuid) ?: return@runPlayer
                if (!pos.world.equals(spec.location.world, ignoreCase = true)) return@runPlayer
                if (spec.viewers == null) {
                    val dx = spec.location.x - pos.x
                    val dy = spec.location.y - pos.y
                    val dz = spec.location.z - pos.z
                    if (dx * dx + dy * dy + dz * dz > maxDistSq) return@runPlayer
                }

                val tick = engine.currentTick()
                val rendered = engine.templates.renderUncached(spec.text, RenderContext(viewer, tick))
                val state = stateAccessor(viewer) ?: return@runPlayer
                var spawned = false
                synchronized(state) {
                    if (state.closed || !isActive() || engine.viewers.get(viewer.uuid) !== viewer) {
                        return@synchronized
                    }
                    while (state.popups.size >= MAX_POPUPS_PER_VIEWER) {
                        val oldest = state.popups.removeAt(0)
                        viewer.untrackEntity(oldest.entityId)
                        engine.packetBackend.entities.destroy(viewer.uuid, intArrayOf(oldest.entityId))
                    }
                    val entityId = engine.packetBackend.nextEntityId()
                    viewer.trackEntity(entityId)
                    engine.packetBackend.entities.spawnDisplay(
                        viewer.uuid,
                        DisplayEntitySpec(
                            entityId = entityId,
                            uuid = UUID.randomUUID(),
                            kind = DisplayKind.TEXT,
                            x = spec.location.x,
                            y = spec.location.y,
                            z = spec.location.z,
                            yaw = spec.location.yaw,
                            pitch = spec.location.pitch,
                            metadata = DisplayMetadata.textDisplay(
                                text = rendered,
                                billboard = billboard,
                                scaleX = spec.scale,
                                scaleY = spec.scale,
                                scaleZ = spec.scale,
                                backgroundColor = spec.backgroundColor,
                                shadow = spec.shadow,
                                viewRange = viewRange,
                            ),
                        ),
                    )
                    state.popups.add(
                        ActivePopup(
                            entityId = entityId,
                            world = spec.location.world,
                            riseDistance = spec.riseDistance.toFloat(),
                            animateAtTick = tick + 1L,
                            expiresAtTick = tick + duration.toLong(),
                        ),
                    )
                    spawned = true
                }
                if (spawned) {
                    viewer.markDirty(surfaceId)
                }
            }
        }
    }

    fun tickPopups(
        viewer: ViewerSession,
        viewerState: HologramViewerState,
        pos: HologramSurface.ViewerPosition?,
        tick: Long,
    ) {
        val popups = viewerState.popups
        var i = popups.size - 1
        while (i >= 0) {
            val popup = popups[i]
            val wrongWorld = pos != null && !popup.world.equals(pos.world, ignoreCase = true)
            if (wrongWorld || tick >= popup.expiresAtTick) {
                viewer.untrackEntity(popup.entityId)
                engine.packetBackend.entities.destroy(viewer.uuid, intArrayOf(popup.entityId))
                popups.removeAt(i)
            } else if (!popup.animated) {
                if (tick >= popup.animateAtTick) {
                    popup.animated = true
                    val remaining = (popup.expiresAtTick - tick).toInt().coerceAtLeast(1)
                    engine.packetBackend.entities.updateMetadata(
                        viewer.uuid,
                        popup.entityId,
                        listOf(
                            MetadataEntry.IntVal(8, 0),
                            MetadataEntry.IntVal(9, remaining),
                            MetadataEntry.Vector3Val(11, 0f, popup.riseDistance, 0f),
                            MetadataEntry.Vector3Val(12, 0.01f, 0.01f, 0.01f),
                        ),
                    )
                } else {
                    viewer.markDirty(surfaceId)
                }
            }
            i--
        }
    }

    fun destroyAll(viewer: ViewerSession, popups: MutableList<ActivePopup>) {
        if (popups.isEmpty()) return
        val ids = IntArray(popups.size)
        for (i in popups.indices) {
            val id = popups[i].entityId
            ids[i] = id
            viewer.untrackEntity(id)
        }
        popups.clear()
        engine.packetBackend.entities.destroy(viewer.uuid, ids)
    }

    companion object {
        internal const val MAX_POPUPS_PER_VIEWER = 32
    }
}
