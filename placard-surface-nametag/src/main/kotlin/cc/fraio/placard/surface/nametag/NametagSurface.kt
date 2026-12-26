package cc.fraio.placard.surface.nametag

import cc.fraio.placard.api.profile.Profile
import cc.fraio.placard.api.surface.Surface
import cc.fraio.placard.api.viewer.ViewerSession
import cc.fraio.placard.core.PlacardEngine
import cc.fraio.placard.core.packet.PacketListener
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

class NametagSurface(
    private val engine: PlacardEngine,
    private val targetLookup: (UUID) -> TargetPlayerState? = defaultTargetLookup(),
) : Surface, PacketListener {
    override val id: String = "nametag"

    private val viewerStates = ConcurrentHashMap<UUID, ViewerState>()
    private val renderCache = NametagRenderCache(targetLookup)
    private val displays = NametagDisplayController(engine)
    private val teams = NametagTeams(engine)

    override fun onViewerJoin(viewer: ViewerSession) {
        viewerStates.computeIfAbsent(viewer.uuid) { ViewerState() }
    }

    override fun onViewerQuit(viewer: ViewerSession) {
        val state = viewerStates.remove(viewer.uuid)
        if (state != null) {
            synchronized(state) {
                state.inbox.clearPendingAndKnown()
                state.tracked.forEach { entry ->
                    val displayId = entry.displayEntityId
                    if (displayId != -1) {
                        entry.displayEntityId = -1
                        viewer.untrackEntity(displayId)
                    }
                }
                state.tracked.clear()
                state.hasActiveVisuals = false
                state.lastWorld = null
            }
        }
        renderCache.invalidateTarget(viewer.uuid)
    }

    override fun onViewerRespawn(viewer: ViewerSession) {
        val state = viewerStates[viewer.uuid] ?: return
        synchronized(state) {
            state.inbox.clearPendingAndKnown()
            resetClientEntitiesLocked(viewer, state, clearKnown = false)
            state.lastWorld = null
        }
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
                state.inbox.clearPendingAndKnown()
                if (viewer != null) {
                    cleanupViewer(viewer, state)
                }
                state.tracked.clear()
                state.hasActiveVisuals = false
                state.lastWorld = null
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
        val viewerWorld = targetLookup(viewer.uuid)?.world?.takeIf { it.isNotEmpty() }
        val prevWorld = state.lastWorld
        if (viewerWorld != null && prevWorld != null && prevWorld != viewerWorld) {
            resetClientEntitiesLocked(viewer, state, clearKnown = state.inbox.isEmpty())
        }
        if (viewerWorld != null) {
            state.lastWorld = viewerWorld
        }

        if (!state.inbox.isEmpty()) {
            drainInboxLocked(viewer, state)
        }

        if (!viewer.isSurfaceEnabled(id)) {
            if (state.hasActiveVisuals) cleanupViewer(viewer, state)
            return
        }

        val config = viewer.activeProfile?.surfaceConfig(id) as? NametagConfig
        if (config == null) {
            if (state.hasActiveVisuals) cleanupViewer(viewer, state)
            return
        }
        if (state.tracked.isEmpty()) return

        val tick = engine.currentTick()
        val generation = renderCache.currentGeneration()
        val isDisplayMode = config.mode != NametagMode.TEAM && viewer.capabilities.supportsDisplayEntities
        val compiled = config.compiled(engine.templates, generation)
        val entries = state.tracked.snapshot()

        for (i in entries.indices) {
            val entry = entries[i]
            val targetUuid = entry.targetUuid
            val existingSlot = entry.targetSlot
            val slot = if (existingSlot != null && !existingSlot.invalidated && existingSlot.generation == generation) {
                existingSlot
            } else if (tick > 0L && engine.viewers.get(targetUuid) != null) {
                renderCache.resolveSlot(entry, targetUuid, generation)
            } else {
                null
            }
            val target = renderCache.resolveTarget(targetUuid)
            if (target == null) {
                removeTrackedEntryLocked(viewer, state, entry)
                renderCache.invalidateTarget(targetUuid)
                continue
            }
            if (target.entityId != entry.entityId) {
                removeTrackedEntryLocked(viewer, state, entry)
                continue
            }
            if (viewerWorld != null && target.world !== viewerWorld && target.world.isNotEmpty() && target.world != viewerWorld) {
                removeTrackedEntryLocked(viewer, state, entry)
                continue
            }

            if (target.invisible || target.spectator || (config.hideWhenSneaking && target.sneaking)) {
                if (entry.hasAttached) displays.destroyTag(viewer, entry)
                if (entry.displayTeamSent) teams.removeDisplayTeam(viewer.uuid, entry)
                teams.ensureVanillaTagHidden(viewer, target, entry, config.collision)
                state.hasActiveVisuals = true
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
                if (entry.hasAttached) displays.destroyTag(viewer, entry)
                if (entry.hideTeamSent) teams.restoreVanillaTag(viewer, entry)
                teams.applyTeamRender(viewer, target, entry, teamSnap.prefix, teamSnap.suffix, config.collision)
                state.hasActiveVisuals = true
                continue
            }

            if (compiled.lines.isEmpty()) {
                if (entry.hasAttached) displays.destroyTag(viewer, entry)
                if (entry.displayTeamSent) teams.removeDisplayTeam(viewer.uuid, entry)
                teams.ensureVanillaTagHidden(viewer, target, entry, config.collision)
                state.hasActiveVisuals = true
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
            if (entry.displayTeamSent) teams.removeDisplayTeam(viewer.uuid, entry)
            teams.ensureVanillaTagHidden(viewer, target, entry, config.collision)
            if (entry.displayEntityId == -1) {
                displays.spawnAndAttach(viewer, target, entry, config, rendered)
            } else {
                displays.updateDisplay(viewer, target, entry, config, rendered)
            }
            state.hasActiveVisuals = true
        }
    }

    override fun onEntitySpawn(viewer: UUID, entityId: Int, entityUuid: UUID) {
        if (entityUuid == viewer) return
        if (engine.viewers.get(viewer) == null) return
        if (engine.viewers.get(entityUuid) == null && targetLookup(entityUuid) == null) return
        val state = viewerStates[viewer] ?: run {
            val created = viewerStates.computeIfAbsent(viewer) { ViewerState() }
            if (engine.viewers.get(viewer) == null) {
                viewerStates.remove(viewer, created)
                return
            }
            created
        }
        state.inbox.enqueueSpawn(entityId, entityUuid)
        scheduleDrain(viewer, state)
    }

    override fun onEntitiesDestroy(viewer: UUID, entityIds: IntArray) {
        val state = viewerStates[viewer] ?: return
        if (state.inbox.enqueueDestroy(entityIds)) {
            scheduleDrain(viewer, state)
        }
    }

    override fun onPassengersSet(viewer: UUID, vehicleId: Int, passengerIds: IntArray) {
        val state = viewerStates[viewer] ?: return
        if (state.inbox.enqueuePassengers(vehicleId, passengerIds)) {
            scheduleDrain(viewer, state)
        }
    }

    private fun scheduleDrain(viewer: UUID, state: ViewerState) {
        if (!state.inbox.markDrainScheduled()) return
        engine.scheduler.runPlayer(viewer) {
            val session = engine.viewers.get(viewer) ?: run {
                viewerStates.remove(viewer, state)
                return@runPlayer
            }
            val spawned = synchronized(state) {
                if (viewerStates[viewer] !== state) return@runPlayer
                drainInboxLocked(session, state)
            }
            if (spawned) {
                session.markDirty(id)
            }
        }
    }

    private fun drainInboxLocked(viewer: ViewerSession, state: ViewerState): Boolean {
        var spawned = false
        var toDestroy: MutableList<Int>? = null
        state.inbox.drain { event ->
            when (event) {
                is NametagPacketInbox.Event.Spawn -> {
                    val entityId = event.entityId
                    val entityUuid = event.entityUuid
                    if (engine.viewers.get(entityUuid) == null && targetLookup(entityUuid) == null) {
                        if (state.inbox.isEmpty()) state.inbox.forgetKnown(entityId)
                        return@drain
                    }
                    val existing = state.tracked[entityId]
                    if (existing == null) {
                        state.tracked.put(TrackedTarget(entityId, entityUuid))
                        spawned = true
                    } else if (existing.targetUuid != entityUuid) {
                        if (existing.hasAttached) displays.destroyTag(viewer, existing)
                        teams.removeAllForEntry(viewer.uuid, existing)
                        state.tracked.put(TrackedTarget(entityId, entityUuid))
                        spawned = true
                    } else {
                        if (existing.hasAttached) displays.destroyTag(viewer, existing)
                        teams.resetForEntityRespawn(viewer.uuid, existing)
                        existing.realPassengers = null
                        spawned = true
                    }
                }
                is NametagPacketInbox.Event.DestroyOne -> {
                    val displayId = detachAndRemoveTracked(viewer, state, event.entityId)
                    if (displayId != -1) {
                        val list = toDestroy ?: ArrayList<Int>(4).also { toDestroy = it }
                        list.add(displayId)
                    }
                }
                is NametagPacketInbox.Event.DestroyMany -> {
                    for (eid in event.entityIds) {
                        val displayId = detachAndRemoveTracked(viewer, state, eid)
                        if (displayId != -1) {
                            val list = toDestroy ?: ArrayList<Int>(4).also { toDestroy = it }
                            list.add(displayId)
                        }
                    }
                }
                is NametagPacketInbox.Event.Passengers -> {
                    val entry = state.tracked[event.vehicleId] ?: return@drain
                    val displayId = entry.displayEntityId
                    val incoming = event.passengerIds
                    val filtered = if (displayId != -1) filterOutEntityId(incoming, displayId) else incoming
                    entry.realPassengers = filtered
                    if (displayId != -1 && !containsEntityId(incoming, displayId)) {
                        engine.packetBackend.entities.setPassengers(
                            viewer.uuid,
                            event.vehicleId,
                            appendEntityId(filtered, displayId),
                        )
                    }
                }
            }
        }
        val destroyList = toDestroy
        if (destroyList != null && destroyList.isNotEmpty()) {
            engine.packetBackend.entities.destroy(viewer.uuid, destroyList.toIntArray())
        }
        return spawned
    }

    private fun detachAndRemoveTracked(viewer: ViewerSession, state: ViewerState, entityId: Int): Int {
        val entry = state.tracked.remove(entityId) ?: return -1
        val displayId = entry.displayEntityId
        if (displayId != -1) {
            entry.displayEntityId = -1
            entry.lastText = null
            entry.lastAppliedConfig = null
            viewer.untrackEntity(displayId)
        }
        teams.removeAllForEntry(viewer.uuid, entry)
        return displayId
    }

    private fun removeTrackedEntryLocked(viewer: ViewerSession, state: ViewerState, entry: TrackedTarget) {
        if (entry.hasAttached) displays.destroyTag(viewer, entry)
        teams.removeAllForEntry(viewer.uuid, entry)
        state.tracked.remove(entry.entityId)
        state.inbox.forgetKnown(entry.entityId)
    }

    private fun resetClientEntitiesLocked(viewer: ViewerSession, state: ViewerState, clearKnown: Boolean) {
        state.tracked.forEach { entry ->
            val displayId = entry.displayEntityId
            if (displayId != -1) {
                entry.displayEntityId = -1
                entry.lastText = null
                entry.lastAppliedConfig = null
                viewer.untrackEntity(displayId)
            }
            teams.removeAllForEntry(viewer.uuid, entry)
            if (clearKnown) state.inbox.forgetKnown(entry.entityId)
        }
        state.tracked.clear()
        state.hasActiveVisuals = false
    }

    private fun cleanupViewer(viewer: ViewerSession, state: ViewerState) {
        if (state.tracked.isEmpty()) {
            state.hasActiveVisuals = false
            return
        }
        var ids: MutableList<Int>? = null
        var hasTeam = false
        state.tracked.forEach { entry ->
            if (entry.displayTeamSent || entry.hideTeamSent) hasTeam = true
            val displayId = entry.displayEntityId
            if (displayId != -1) {
                entry.displayEntityId = -1
                entry.lastText = null
                entry.lastAppliedConfig = null
                viewer.untrackEntity(displayId)
                val list = ids ?: ArrayList<Int>(state.tracked.size()).also { ids = it }
                list.add(displayId)
            }
        }
        val destroyIds = ids
        if (destroyIds != null && destroyIds.isNotEmpty()) {
            engine.packetBackend.entities.destroy(viewer.uuid, destroyIds.toIntArray())
        }
        if (hasTeam) {
            teams.cleanupViewer(viewer, state.tracked)
        }
        state.hasActiveVisuals = false
    }

    private class ViewerState {
        val inbox = NametagPacketInbox()
        val tracked = NametagTrackedStore(8)
        var lastWorld: String? = null
        var hasActiveVisuals: Boolean = false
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
                    gameMode = it.gameMode.name,
                )
            }
        }
    }
}
