package cc.fraio.placard.surface.nametag

import cc.fraio.placard.api.profile.Profile
import cc.fraio.placard.api.surface.Surface
import cc.fraio.placard.api.viewer.ViewerSession
import cc.fraio.placard.core.PlacardEngine
import cc.fraio.placard.core.packet.BillboardMode
import cc.fraio.placard.core.packet.CollisionRule
import cc.fraio.placard.core.packet.DisplayEntitySpec
import cc.fraio.placard.core.packet.DisplayKind
import cc.fraio.placard.core.packet.DisplayMetadata
import cc.fraio.placard.core.packet.PacketListener
import net.kyori.adventure.text.Component
import org.bukkit.Bukkit
import org.bukkit.GameMode
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class TargetPlayerState(
    val entityId: Int,
    val uuid: UUID,
    val name: String,
    val x: Double,
    val y: Double,
    val z: Double,
    val sneaking: Boolean,
    val invisible: Boolean,
    val spectator: Boolean,
    val world: String = "",
    val gameMode: String = "SURVIVAL",
)

internal class TrackedTarget(
    val entityId: Int,
    var targetUuid: UUID,
) {
    var displayEntityId: Int = -1
    var lastText: Component? = null
    var wasSneaking: Boolean = false
    var offsetX: Float = 0f
    var offsetY: Float = 0f
    var offsetZ: Float = 0f
    var lastAppliedConfig: NametagConfig? = null
    var realPassengers: IntArray? = null
    var hideTeamSent: Boolean = false
    var lastHideCollision: CollisionRule? = null
    var displayTeamSent: Boolean = false
    var lastTeamPrefix: Component? = null
    var lastTeamSuffix: Component? = null
    var lastTeamCollision: CollisionRule? = null
    var targetSlot: NametagRenderCache.TargetRenderSlot? = null

    val hasAttached: Boolean
        get() = displayEntityId != -1

    fun hideTeamName(): String = targetSlot?.hideTeamName
        ?: "plcd_h_${entityId.toUInt().toString(16)}"

    fun displayTeamName(): String = targetSlot?.displayTeamName
        ?: "plcd_t_${entityId.toUInt().toString(16)}"
}

class NametagSurface(
    private val engine: PlacardEngine,
    private val targetLookup: (UUID) -> TargetPlayerState? = defaultTargetLookup(),
) : Surface, PacketListener {
    override val id: String = "nametag"

    private val viewerStates = ConcurrentHashMap<UUID, ViewerState>()
    private val renderCache = NametagRenderCache(targetLookup)
    private val teams = NametagTeams(engine)

    override fun onViewerJoin(viewer: ViewerSession) {
        viewerStates.computeIfAbsent(viewer.uuid) { ViewerState() }
    }

    override fun onViewerQuit(viewer: ViewerSession) {
        val state = viewerStates.remove(viewer.uuid)
        if (state != null) {
            synchronized(state) {
                cleanupViewer(viewer, state)
                state.tracked.clear()
                state.trackedIds.clear()
                state.invalidateSnapshot()
            }
        }
        renderCache.invalidateTarget(viewer.uuid)
    }

    override fun onViewerRespawn(viewer: ViewerSession) {
        val state = viewerStates[viewer.uuid] ?: return
        synchronized(state) {
            for (entry in state.tracked.values) {
                val displayId = entry.displayEntityId
                if (displayId != -1) {
                    entry.displayEntityId = -1
                    entry.lastText = null
                    entry.lastAppliedConfig = null
                    viewer.untrackEntity(displayId)
                }
                teams.removeAllForEntry(viewer.uuid, entry)
            }
            state.tracked.clear()
            state.trackedIds.clear()
            state.invalidateSnapshot()
        }
        viewer.markDirty(id)
    }

    override fun onProfileChange(viewer: ViewerSession, profile: Profile?) {
        viewer.markDirty(id)
    }

    fun clearCaches() {
        renderCache.clear()
    }

    fun cleanupAll() {
        for ((uuid, state) in viewerStates) {
            val viewer = engine.viewers.get(uuid)
            synchronized(state) {
                if (viewer != null) {
                    cleanupViewer(viewer, state)
                }
                state.tracked.clear()
                state.trackedIds.clear()
                state.invalidateSnapshot()
            }
        }
        viewerStates.clear()
        renderCache.clear()
    }

    override fun tick(viewer: ViewerSession) {
        val state = viewerStates[viewer.uuid] ?: return
        synchronized(state) {
            tickLocked(viewer, state)
        }
    }

    private fun tickLocked(viewer: ViewerSession, state: ViewerState) {
        if (!viewer.isSurfaceEnabled(id)) {
            cleanupViewer(viewer, state)
            return
        }

        val config = viewer.activeProfile?.surfaceConfig(id) as? NametagConfig
        if (config == null) {
            cleanupViewer(viewer, state)
            return
        }
        if (state.tracked.isEmpty()) return

        val tick = engine.currentTick()
        val generation = renderCache.currentGeneration()
        val isDisplayMode = config.mode != NametagMode.TEAM && viewer.capabilities.supportsDisplayEntities
        val compiled = config.compiled(engine.templates)
        val viewerWorld = targetLookup(viewer.uuid)?.world?.takeIf { it.isNotEmpty() }
        val entries = state.trackedSnapshot()
        var removedCrossWorld = false

        for (i in entries.indices) {
            val entry = entries[i]
            val targetUuid = entry.targetUuid
            if (targetUuid == viewer.uuid) continue
            val existingSlot = entry.targetSlot
            val slot = if (existingSlot != null && !existingSlot.invalidated && existingSlot.generation == generation) {
                existingSlot
            } else {
                if (engine.viewers.get(targetUuid) == null && targetLookup(targetUuid) == null) {
                    if (entry.hasAttached) destroyTag(viewer, entry)
                    teams.removeAllForEntry(viewer.uuid, entry)
                    state.tracked.remove(entry.entityId)
                    state.trackedIds.remove(entry.entityId)
                    removedCrossWorld = true
                    continue
                }
                renderCache.resolveSlot(entry, targetUuid, generation)
            }
            val target = renderCache.resolveTarget(slot, targetUuid, tick)
            if (target == null) {
                if (entry.hasAttached) destroyTag(viewer, entry)
                teams.removeAllForEntry(viewer.uuid, entry)
                state.tracked.remove(entry.entityId)
                state.trackedIds.remove(entry.entityId)
                renderCache.invalidateTarget(targetUuid)
                removedCrossWorld = true
                continue
            }
            if (viewerWorld != null && target.world !== viewerWorld && target.world.isNotEmpty() && !target.world.equals(viewerWorld, ignoreCase = true)) {
                if (entry.hasAttached) destroyTag(viewer, entry)
                teams.removeAllForEntry(viewer.uuid, entry)
                state.tracked.remove(entry.entityId)
                state.trackedIds.remove(entry.entityId)
                removedCrossWorld = true
                continue
            }
            if (target.invisible || target.spectator || (config.hideWhenSneaking && target.sneaking)) {
                if (entry.hasAttached) destroyTag(viewer, entry)
                if (entry.displayTeamSent) {
                    teams.removeDisplayTeam(viewer.uuid, entry)
                }
                if (!isDisplayMode) {
                    teams.ensureVanillaTagHidden(viewer, target, entry, config.collision)
                }
                continue
            }

            if (!isDisplayMode) {
                val teamSnap = renderCache.renderTeam(slot, config, compiled, viewer, targetUuid, tick)
                if (entry.displayTeamSent &&
                    !entry.hasAttached &&
                    !entry.hideTeamSent &&
                    entry.lastTeamPrefix === teamSnap.prefix &&
                    entry.lastTeamSuffix === teamSnap.suffix &&
                    entry.lastTeamCollision == config.collision
                ) {
                    continue
                }
                if (entry.hasAttached) destroyTag(viewer, entry)
                if (entry.hideTeamSent && teams.removeHideTeam(viewer.uuid, entry)) {
                    if (viewer.capabilities.supportsNameTagDistanceAttribute) {
                        engine.packetBackend.attributes.sendEntityAttribute(
                            viewer.uuid,
                            target.entityId,
                            "minecraft:name_tag_distance",
                            64.0,
                        )
                    }
                }
                teams.updateTeamMode(viewer, target, entry, config, teamSnap.prefix, teamSnap.suffix)
                continue
            }

            val rendered = renderCache.renderLines(slot, config, compiled, viewer, targetUuid, tick)
            if (entry.displayEntityId != -1 &&
                entry.lastAppliedConfig === config &&
                entry.lastText === rendered &&
                entry.wasSneaking == target.sneaking
            ) {
                continue
            }
            if (entry.displayTeamSent) {
                teams.removeDisplayTeam(viewer.uuid, entry)
            }
            teams.ensureVanillaTagHidden(viewer, target, entry, config.collision)
            if (entry.displayEntityId == -1) {
                spawnAndAttach(viewer, target, entry, config, rendered)
            } else {
                val styleChanged = entry.wasSneaking != target.sneaking ||
                    entry.offsetX != config.offsetX ||
                    entry.offsetY != config.offsetY ||
                    entry.offsetZ != config.offsetZ
                entry.lastAppliedConfig = config
                if (styleChanged) {
                    entry.lastText = rendered
                    entry.wasSneaking = target.sneaking
                    entry.offsetX = config.offsetX
                    entry.offsetY = config.offsetY
                    entry.offsetZ = config.offsetZ
                    val opacity: Byte = if (target.sneaking) 100 else -1
                    val meta = DisplayMetadata.textDisplay(
                        text = rendered,
                        billboard = BillboardMode.CENTER,
                        translationX = config.offsetX,
                        translationY = config.offsetY,
                        translationZ = config.offsetZ,
                        textOpacity = opacity,
                        seeThrough = !target.sneaking,
                    )
                    engine.packetBackend.entities.updateMetadata(viewer.uuid, entry.displayEntityId, meta)
                } else if (entry.lastText !== rendered && entry.lastText != rendered) {
                    entry.lastText = rendered
                    engine.packetBackend.entities.updateMetadata(
                        viewer.uuid,
                        entry.displayEntityId,
                        DisplayMetadata.textOnly(rendered),
                    )
                }
            }
        }
        if (removedCrossWorld) {
            state.invalidateSnapshot()
        }
    }

    override fun onEntitySpawn(viewer: UUID, entityId: Int, entityUuid: UUID) {
        if (entityUuid == viewer) return
        val session = engine.viewers.get(viewer) ?: return
        if (engine.viewers.get(entityUuid) == null && targetLookup(entityUuid) == null) return
        val state = viewerStates[viewer] ?: run {
            val created = viewerStates.computeIfAbsent(viewer) { ViewerState() }
            if (engine.viewers.get(viewer) == null) {
                viewerStates.remove(viewer, created)
                return
            }
            created
        }
        var needsPlayerThreadCleanup = false
        synchronized(state) {
            if (viewerStates[viewer] !== state) return
            val existing = state.tracked[entityId]
            if (existing == null) {
                state.tracked[entityId] = TrackedTarget(entityId, entityUuid)
                state.trackedIds.add(entityId)
                state.invalidateSnapshot()
            } else if (!existing.hasAttached && existing.targetUuid == entityUuid) {
                state.trackedIds.add(entityId)
            } else {
                needsPlayerThreadCleanup = true
            }
        }
        if (!needsPlayerThreadCleanup) {
            session.markDirty(id)
            return
        }
        engine.scheduler.runPlayer(viewer) {
            val currentSession = engine.viewers.get(viewer) ?: run {
                viewerStates.remove(viewer, state)
                return@runPlayer
            }
            if (engine.viewers.get(entityUuid) == null && targetLookup(entityUuid) == null) return@runPlayer
            synchronized(state) {
                if (viewerStates[viewer] !== state) return@runPlayer
                val existing = state.tracked[entityId]
                if (existing != null) {
                    if (existing.hasAttached) destroyTag(currentSession, existing)
                    if (existing.targetUuid != entityUuid) {
                        teams.removeAllForEntry(viewer, existing)
                        state.tracked[entityId] = TrackedTarget(entityId, entityUuid)
                        state.invalidateSnapshot()
                    }
                } else {
                    state.tracked[entityId] = TrackedTarget(entityId, entityUuid)
                    state.invalidateSnapshot()
                }
                state.trackedIds.add(entityId)
            }
            currentSession.markDirty(id)
        }
    }

    override fun onEntitiesDestroy(viewer: UUID, entityIds: IntArray) {
        val state = viewerStates[viewer] ?: return
        if (entityIds.none { state.trackedIds.contains(it) }) return
        val copy = entityIds.copyOf()
        engine.scheduler.runPlayer(viewer) {
            synchronized(state) {
                if (viewerStates[viewer] !== state) return@runPlayer
                var toDestroy: MutableList<Int>? = null
                var removedAny = false
                val session = engine.viewers.get(viewer)
                for (eid in copy) {
                    state.trackedIds.remove(eid)
                    val entry = state.tracked.remove(eid) ?: continue
                    removedAny = true
                    val displayId = entry.displayEntityId
                    if (displayId != -1) {
                        entry.displayEntityId = -1
                        entry.lastText = null
                        entry.lastAppliedConfig = null
                        if (toDestroy == null) toDestroy = ArrayList(4)
                        toDestroy.add(displayId)
                        session?.untrackEntity(displayId)
                    }
                    teams.removeAllForEntry(viewer, entry)
                }
                if (removedAny) {
                    state.invalidateSnapshot()
                }
                val destroyList = toDestroy
                if (destroyList != null && destroyList.isNotEmpty()) {
                    engine.packetBackend.entities.destroy(viewer, destroyList.toIntArray())
                }
            }
        }
    }

    override fun onPassengersSet(viewer: UUID, vehicleId: Int, passengerIds: IntArray) {
        val state = viewerStates[viewer] ?: return
        if (!state.trackedIds.contains(vehicleId)) return
        val copy = passengerIds.copyOf()
        engine.scheduler.runPlayer(viewer) {
            if (engine.viewers.get(viewer) == null) return@runPlayer
            synchronized(state) {
                if (viewerStates[viewer] !== state) return@runPlayer
                val entry = state.tracked[vehicleId] ?: return@runPlayer
                val displayId = entry.displayEntityId
                val filtered = if (displayId != -1) {
                    copy.filter { it != displayId }.toIntArray()
                } else {
                    copy
                }
                entry.realPassengers = filtered

                if (displayId != -1 && !copy.contains(displayId)) {
                    engine.packetBackend.entities.setPassengers(viewer, vehicleId, filtered + displayId)
                }
            }
        }
    }

    private fun spawnAndAttach(
        viewer: ViewerSession,
        target: TargetPlayerState,
        entry: TrackedTarget,
        config: NametagConfig,
        rendered: Component,
    ) {
        val displayId = engine.packetBackend.nextEntityId()
        viewer.trackEntity(displayId)
        val opacity: Byte = if (target.sneaking) 100 else -1
        engine.packetBackend.entities.spawnDisplay(
            viewer.uuid,
            DisplayEntitySpec(
                entityId = displayId,
                uuid = UUID.randomUUID(),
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

        val currentReal = entry.realPassengers
        val passengers = if (currentReal == null || currentReal.isEmpty()) {
            intArrayOf(displayId)
        } else {
            currentReal + displayId
        }
        engine.packetBackend.entities.setPassengers(viewer.uuid, target.entityId, passengers)
    }

    private fun destroyTag(viewer: ViewerSession, entry: TrackedTarget) {
        val displayId = entry.displayEntityId
        if (displayId == -1) return
        entry.displayEntityId = -1
        entry.lastText = null
        entry.lastAppliedConfig = null
        viewer.untrackEntity(displayId)
        engine.packetBackend.entities.destroy(viewer.uuid, intArrayOf(displayId))
        val currentReal = entry.realPassengers
        if (currentReal != null) {
            engine.packetBackend.entities.setPassengers(viewer.uuid, entry.entityId, currentReal)
        }
    }

    private fun cleanupViewer(viewer: ViewerSession, state: ViewerState) {
        var ids: MutableList<Int>? = null
        for (entry in state.tracked.values) {
            val displayId = entry.displayEntityId
            if (displayId == -1) continue
            entry.displayEntityId = -1
            entry.lastText = null
            entry.lastAppliedConfig = null
            viewer.untrackEntity(displayId)
            if (ids == null) ids = ArrayList(state.tracked.size)
            ids.add(displayId)
        }
        val destroyIds = ids
        if (destroyIds != null && destroyIds.isNotEmpty()) {
            engine.packetBackend.entities.destroy(viewer.uuid, destroyIds.toIntArray())
        }
        teams.cleanupViewer(viewer, state.tracked.values)
    }

    private class ViewerState {
        val tracked = HashMap<Int, TrackedTarget>(4)
        val trackedIds: MutableSet<Int> = ConcurrentHashMap.newKeySet(4)
        private var snapshot: Array<TrackedTarget>? = null

        fun trackedSnapshot(): Array<TrackedTarget> {
            val current = snapshot
            if (current != null) return current
            val created = tracked.values.toTypedArray()
            snapshot = created
            return created
        }

        fun invalidateSnapshot() {
            snapshot = null
        }
    }

    private companion object {
        fun defaultTargetLookup(): (UUID) -> TargetPlayerState? = { uuid ->
            val p = Bukkit.getPlayer(uuid)
            p?.let {
                TargetPlayerState(
                    entityId = it.entityId,
                    uuid = it.uniqueId,
                    name = it.name,
                    x = it.x,
                    y = it.y,
                    z = it.z,
                    sneaking = it.isSneaking,
                    invisible = it.isInvisible,
                    spectator = it.gameMode == GameMode.SPECTATOR,
                    world = it.world.name,
                )
            }
        }
    }
}
