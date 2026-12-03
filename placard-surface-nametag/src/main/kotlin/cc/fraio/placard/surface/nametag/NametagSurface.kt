package cc.fraio.placard.surface.nametag

import cc.fraio.placard.api.profile.Profile
import cc.fraio.placard.api.surface.Surface
import cc.fraio.placard.api.text.RenderContext
import cc.fraio.placard.api.viewer.ViewerSession
import cc.fraio.placard.core.PlacardEngine
import cc.fraio.placard.core.packet.BillboardMode
import cc.fraio.placard.core.packet.CollisionRule
import cc.fraio.placard.core.packet.DisplayEntitySpec
import cc.fraio.placard.core.packet.DisplayKind
import cc.fraio.placard.core.packet.DisplayMetadata
import cc.fraio.placard.core.packet.PacketListener
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.JoinConfiguration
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
)

internal class AttachedNametag(
    val displayEntityId: Int,
    var lastText: Component,
    var wasSneaking: Boolean,
    var offsetX: Float,
    var offsetY: Float,
    var offsetZ: Float,
)

internal class TrackedTarget(
    val entityId: Int,
    var targetUuid: UUID,
) {
    var attached: AttachedNametag? = null
    var realPassengers: IntArray? = null
    var hideTeamSent: Boolean = false
    var displayTeamSent: Boolean = false
    var lastTeamPrefix: Component? = null
    var lastTeamSuffix: Component? = null
    var lastTeamCollision: CollisionRule? = null
    var targetSlot: NametagSurface.TargetRenderSlot? = null

    private var cachedHideTeam: String? = null
    private var cachedDisplayTeam: String? = null

    fun hideTeamName(): String = cachedHideTeam
        ?: "plcd_h_${entityId.toUInt().toString(16)}".also { cachedHideTeam = it }

    fun displayTeamName(): String = cachedDisplayTeam
        ?: "plcd_t_${entityId.toUInt().toString(16)}".also { cachedDisplayTeam = it }
}

class NametagSurface(
    private val engine: PlacardEngine,
    private val targetLookup: (UUID) -> TargetPlayerState? = defaultTargetLookup(),
) : Surface, PacketListener {
    override val id: String = "nametag"

    private val viewerStates = ConcurrentHashMap<UUID, ViewerState>()
    private val targetRenderCache = ConcurrentHashMap<UUID, TargetRenderSlot>()
    private val teams = NametagTeams(engine)
    @Volatile
    private var cacheGeneration: Long = 0L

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
        targetRenderCache.remove(viewer.uuid)?.invalidated = true
    }

    override fun onProfileChange(viewer: ViewerSession, profile: Profile?) {
        viewer.markDirty(id)
    }

    fun clearCaches() {
        cacheGeneration++
        targetRenderCache.clear()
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
        val generation = cacheGeneration
        val isDisplayMode = config.mode != NametagMode.TEAM && viewer.capabilities.supportsDisplayEntities
        val compiled = config.compiled(engine.templates)
        val entries = state.trackedSnapshot()

        for (i in entries.indices) {
            val entry = entries[i]
            val targetUuid = entry.targetUuid
            if (targetUuid == viewer.uuid) continue
            val slot = resolveSlot(entry, targetUuid, generation)
            val target = resolveTarget(slot, targetUuid, tick)
            if (target == null || target.invisible || target.spectator || (config.hideWhenSneaking && target.sneaking)) {
                entry.attached?.let {
                    entry.attached = null
                    destroyTag(viewer, entry, it)
                }
                if (entry.displayTeamSent) {
                    teams.removeDisplayTeam(viewer.uuid, entry)
                }
                if (target == null && entry.hideTeamSent) {
                    teams.removeHideTeam(viewer.uuid, entry)
                }
                continue
            }

            if (!isDisplayMode) {
                entry.attached?.let {
                    entry.attached = null
                    destroyTag(viewer, entry, it)
                }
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
                val teamSnap = renderTeam(slot, config, compiled, viewer, targetUuid, tick)
                teams.updateTeamMode(viewer, target, entry, config, teamSnap.prefix, teamSnap.suffix)
                continue
            }

            if (entry.displayTeamSent) {
                teams.removeDisplayTeam(viewer.uuid, entry)
            }
            val existing = entry.attached
            val rendered = renderLines(slot, config, compiled, viewer, targetUuid, tick)
            if (existing == null) {
                teams.ensureVanillaTagHidden(viewer, target, entry)
                spawnAndAttach(viewer, target, entry, config, rendered)
            } else {
                val styleChanged = existing.wasSneaking != target.sneaking ||
                    existing.offsetX != config.offsetX ||
                    existing.offsetY != config.offsetY ||
                    existing.offsetZ != config.offsetZ
                if (styleChanged) {
                    existing.lastText = rendered
                    existing.wasSneaking = target.sneaking
                    existing.offsetX = config.offsetX
                    existing.offsetY = config.offsetY
                    existing.offsetZ = config.offsetZ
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
                    engine.packetBackend.entities.updateMetadata(viewer.uuid, existing.displayEntityId, meta)
                } else if (existing.lastText !== rendered && existing.lastText != rendered) {
                    existing.lastText = rendered
                    engine.packetBackend.entities.updateMetadata(
                        viewer.uuid,
                        existing.displayEntityId,
                        DisplayMetadata.textOnly(rendered),
                    )
                }
            }
        }
    }

    override fun onEntitySpawn(viewer: UUID, entityId: Int, entityUuid: UUID) {
        if (entityUuid == viewer) return
        val state = viewerStates[viewer] ?: return
        engine.scheduler.runPlayer(viewer) {
            val session = engine.viewers.get(viewer) ?: return@runPlayer
            if (engine.viewers.get(entityUuid) == null && targetLookup(entityUuid) == null) return@runPlayer
            synchronized(state) {
                if (viewerStates[viewer] !== state) return@runPlayer
                val existing = state.tracked[entityId]
                if (existing != null) {
                    if (existing.targetUuid != entityUuid) {
                        existing.targetUuid = entityUuid
                        existing.targetSlot = null
                    }
                } else {
                    state.tracked[entityId] = TrackedTarget(entityId, entityUuid)
                    state.invalidateSnapshot()
                }
                state.trackedIds.add(entityId)
            }
            session.markDirty(id)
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
                val session = engine.viewers.get(viewer)
                var removedAny = false
                for (eid in copy) {
                    state.trackedIds.remove(eid)
                    val entry = state.tracked.remove(eid) ?: continue
                    removedAny = true
                    entry.attached?.let { tag ->
                        if (toDestroy == null) toDestroy = ArrayList(4)
                        toDestroy.add(tag.displayEntityId)
                        session?.untrackEntity(tag.displayEntityId)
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
                val attached = entry.attached
                val filtered = if (attached != null) {
                    copy.filter { it != attached.displayEntityId }.toIntArray()
                } else {
                    copy
                }
                entry.realPassengers = filtered

                if (attached != null && !copy.contains(attached.displayEntityId)) {
                    engine.packetBackend.entities.setPassengers(viewer, vehicleId, filtered + attached.displayEntityId)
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
        entry.attached = AttachedNametag(displayId, rendered, target.sneaking, config.offsetX, config.offsetY, config.offsetZ)

        val currentReal = entry.realPassengers
        val passengers = if (currentReal == null || currentReal.isEmpty()) {
            intArrayOf(displayId)
        } else {
            currentReal + displayId
        }
        engine.packetBackend.entities.setPassengers(viewer.uuid, target.entityId, passengers)
    }

    private fun resolveSlot(entry: TrackedTarget, targetUuid: UUID, generation: Long): TargetRenderSlot {
        val current = entry.targetSlot
        if (current != null && !current.invalidated && current.generation == generation) {
            return current
        }
        val slot = targetRenderCache.computeIfAbsent(targetUuid) { TargetRenderSlot(generation) }
        entry.targetSlot = slot
        return slot
    }

    private fun resolveTarget(slot: TargetRenderSlot, targetUuid: UUID, tick: Long): TargetPlayerState? {
        if (tick <= 0L) return targetLookup(targetUuid)
        if (slot.snapshotTick == tick) return slot.snapshotState
        val fresh = targetLookup(targetUuid)
        slot.snapshotState = fresh
        slot.snapshotTick = tick
        return fresh
    }

    private fun renderTeam(
        slot: TargetRenderSlot,
        config: NametagConfig,
        compiled: NametagConfig.CompiledTemplates,
        viewer: ViewerSession,
        targetUuid: UUID,
        tick: Long,
    ): TeamSnapshot {
        val supportsObjects = viewer.capabilities.supportsObjectComponents
        val prev = slot.team
        if (prev != null &&
            prev.tick == tick &&
            prev.supportsObjects == supportsObjects &&
            prev.prefixRaw == config.prefix &&
            prev.suffixRaw == config.suffix
        ) {
            return prev
        }
        val ctx = RenderContext(viewer, tick, targetUuid)
        val rawPrefix = compiled.prefix.render(ctx)
        val rawSuffix = compiled.suffix.render(ctx)
        if (prev != null &&
            prev.supportsObjects == supportsObjects &&
            prev.prefixRaw == config.prefix &&
            prev.suffixRaw == config.suffix
        ) {
            val samePrefix = prev.prefix === rawPrefix || prev.prefix == rawPrefix
            val sameSuffix = prev.suffix === rawSuffix || prev.suffix == rawSuffix
            if (samePrefix && sameSuffix) {
                prev.tick = tick
                return prev
            }
            val next = TeamSnapshot(
                tick = tick,
                prefixRaw = config.prefix,
                suffixRaw = config.suffix,
                supportsObjects = supportsObjects,
                prefix = if (samePrefix) prev.prefix else rawPrefix,
                suffix = if (sameSuffix) prev.suffix else rawSuffix,
            )
            slot.team = next
            return next
        }
        val next = TeamSnapshot(tick, config.prefix, config.suffix, supportsObjects, rawPrefix, rawSuffix)
        slot.team = next
        return next
    }

    private fun renderLines(
        slot: TargetRenderSlot,
        config: NametagConfig,
        compiled: NametagConfig.CompiledTemplates,
        viewer: ViewerSession,
        targetUuid: UUID,
        tick: Long,
    ): Component {
        val templates = compiled.lines
        if (templates.isEmpty()) return Component.empty()
        val lines = config.lines
        val supportsObjects = viewer.capabilities.supportsObjectComponents
        val prev = slot.display
        if (prev != null &&
            prev.tick == tick &&
            prev.supportsObjects == supportsObjects &&
            (prev.lines === lines || prev.lines == lines)
        ) {
            return prev.component
        }
        val ctx = RenderContext(viewer, tick, targetUuid)
        val matchingPrev = if (prev != null &&
            prev.supportsObjects == supportsObjects &&
            (prev.lines === lines || prev.lines == lines)
        ) {
            prev
        } else {
            null
        }
        if (templates.size == 1) {
            val rendered = templates[0].render(ctx)
            if (matchingPrev != null && (matchingPrev.component === rendered || matchingPrev.component == rendered)) {
                matchingPrev.tick = tick
                return matchingPrev.component
            }
            slot.display = DisplaySnapshot(tick, lines, supportsObjects, rendered, emptyArray())
            return rendered
        }
        if (matchingPrev != null && matchingPrev.lineComponents.size == templates.size) {
            val prevParts = matchingPrev.lineComponents
            var firstChanged = -1
            var firstChangedComponent: Component? = null
            for (i in templates.indices) {
                val rendered = templates[i].render(ctx)
                if (rendered !== prevParts[i]) {
                    firstChanged = i
                    firstChangedComponent = rendered
                    break
                }
            }
            if (firstChanged == -1) {
                matchingPrev.tick = tick
                return matchingPrev.component
            }
            val parts = Array(templates.size) { i ->
                when {
                    i < firstChanged -> prevParts[i]
                    i == firstChanged -> firstChangedComponent ?: templates[i].render(ctx)
                    else -> templates[i].render(ctx)
                }
            }
            val joined = Component.join(JoinConfiguration.newlines(), parts.asList())
            if (matchingPrev.component == joined) {
                matchingPrev.tick = tick
                return matchingPrev.component
            }
            slot.display = DisplaySnapshot(tick, lines, supportsObjects, joined, parts)
            return joined
        }
        val parts = Array(templates.size) { i -> templates[i].render(ctx) }
        val joined = Component.join(JoinConfiguration.newlines(), parts.asList())
        slot.display = DisplaySnapshot(tick, lines, supportsObjects, joined, parts)
        return joined
    }

    private fun destroyTag(viewer: ViewerSession, entry: TrackedTarget, tag: AttachedNametag) {
        viewer.untrackEntity(tag.displayEntityId)
        engine.packetBackend.entities.destroy(viewer.uuid, intArrayOf(tag.displayEntityId))
        val currentReal = entry.realPassengers
        if (currentReal != null) {
            engine.packetBackend.entities.setPassengers(viewer.uuid, entry.entityId, currentReal)
        }
    }

    private fun cleanupViewer(viewer: ViewerSession, state: ViewerState) {
        var ids: MutableList<Int>? = null
        for (entry in state.tracked.values) {
            val tag = entry.attached ?: continue
            entry.attached = null
            viewer.untrackEntity(tag.displayEntityId)
            if (ids == null) ids = ArrayList(state.tracked.size)
            ids.add(tag.displayEntityId)
        }
        val destroyIds = ids
        if (destroyIds != null && destroyIds.isNotEmpty()) {
            engine.packetBackend.entities.destroy(viewer.uuid, destroyIds.toIntArray())
        }
        teams.cleanupViewer(viewer, state.tracked.values)
    }

    private class ViewerState {
        val tracked = HashMap<Int, TrackedTarget>()
        val trackedIds: MutableSet<Int> = ConcurrentHashMap.newKeySet()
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

    internal class TargetRenderSlot(
        val generation: Long,
    ) {
        @Volatile
        var invalidated: Boolean = false

        @Volatile
        var snapshotTick: Long = -1L

        @Volatile
        var snapshotState: TargetPlayerState? = null

        @Volatile
        var display: DisplaySnapshot? = null

        @Volatile
        var team: TeamSnapshot? = null
    }

    internal class TeamSnapshot(
        @Volatile var tick: Long,
        val prefixRaw: String,
        val suffixRaw: String,
        val supportsObjects: Boolean,
        val prefix: Component,
        val suffix: Component,
    )

    internal class DisplaySnapshot(
        @Volatile var tick: Long,
        val lines: List<String>,
        val supportsObjects: Boolean,
        val component: Component,
        val lineComponents: Array<Component>,
    )

    private companion object {
        fun defaultTargetLookup(): (UUID) -> TargetPlayerState? = { uuid ->
            val p = Bukkit.getPlayer(uuid)
            p?.let {
                TargetPlayerState(
                    entityId = it.entityId,
                    uuid = it.uniqueId,
                    name = it.name,
                    x = it.location.x,
                    y = it.location.y,
                    z = it.location.z,
                    sneaking = it.isSneaking,
                    invisible = it.isInvisible,
                    spectator = it.gameMode == GameMode.SPECTATOR,
                    world = it.world.name,
                )
            }
        }
    }
}
