package cc.fraio.placard.surface.hologram

import cc.fraio.placard.api.action.ActionContext
import cc.fraio.placard.api.hologram.HologramDefinition
import cc.fraio.placard.api.hologram.HologramLocation
import cc.fraio.placard.api.profile.Profile
import cc.fraio.placard.api.surface.Surface
import cc.fraio.placard.api.text.RenderContext
import cc.fraio.placard.api.viewer.ViewerSession
import cc.fraio.placard.core.PlacardEngine
import cc.fraio.placard.core.hologram.HologramRegistryImpl
import cc.fraio.placard.core.packet.DisplayEntitySpec
import cc.fraio.placard.core.packet.DisplayKind
import cc.fraio.placard.core.packet.DisplayMetadata
import cc.fraio.placard.core.packet.InteractionSpec
import cc.fraio.placard.core.packet.PacketListener
import org.bukkit.Bukkit
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class HologramSurface(
    private val engine: PlacardEngine,
    private val locationProvider: (UUID) -> ViewerPosition? = defaultLocationProvider(),
) : Surface, PacketListener {
    override val id: String = "hologram"

    private val viewerStates = ConcurrentHashMap<UUID, HologramViewerState>()
    private val interactionTargets = ConcurrentHashMap<UUID, ConcurrentHashMap<Int, String>>()
    private val lastClickNanos = ConcurrentHashMap<UUID, Long>()
    private val renderer = HologramRenderer(engine)

    override fun onViewerJoin(viewer: ViewerSession) {
        viewerStates.computeIfAbsent(viewer.uuid) { HologramViewerState() }
    }

    override fun onViewerQuit(viewer: ViewerSession) {
        val state = viewerStates.remove(viewer.uuid)
        if (state != null) {
            synchronized(state) {
                destroyAllFor(viewer, state.spawned)
            }
        }
        interactionTargets.remove(viewer.uuid)
        lastClickNanos.remove(viewer.uuid)
    }

    fun cleanupAll() {
        for ((uuid, state) in viewerStates) {
            val viewer = engine.viewers.get(uuid)
            synchronized(state) {
                if (viewer != null) {
                    destroyAllFor(viewer, state.spawned)
                } else {
                    state.spawned.clear()
                }
            }
        }
        viewerStates.clear()
        interactionTargets.clear()
        lastClickNanos.clear()
    }

    override fun onViewerRespawn(viewer: ViewerSession) {
        val state = viewerStates[viewer.uuid] ?: return
        synchronized(state) {
            for (entry in state.spawned.values) {
                viewer.untrackEntity(entry.displayEntityId)
                entry.interactionEntityId?.let { inter ->
                    viewer.untrackEntity(inter)
                    interactionTargets[viewer.uuid]?.remove(inter)
                }
            }
            state.spawned.clear()
            state.lastRegistryVersion = -1L
            state.lastWorld = ""
            state.lastCellKey = Long.MIN_VALUE
        }
        viewer.markDirty(id)
    }

    override fun onProfileChange(viewer: ViewerSession, profile: Profile?) {
        viewer.markDirty(id)
    }

    fun clearCaches() {
        renderer.clearCaches()
    }

    override fun tick(viewer: ViewerSession) {
        if (!viewer.capabilities.supportsDisplayEntities) return
        val viewerState = viewerStates[viewer.uuid] ?: run {
            if (engine.viewers.get(viewer.uuid) !== viewer) return
            viewerStates.computeIfAbsent(viewer.uuid) { HologramViewerState() }
        }
        synchronized(viewerState) {
            tickLocked(viewer, viewerState)
        }
    }

    private fun tickLocked(viewer: ViewerSession, viewerState: HologramViewerState) {
        val viewerMap = viewerState.spawned
        if (!viewer.isSurfaceEnabled(id)) {
            if (viewerMap.isNotEmpty()) destroyAllFor(viewer, viewerMap)
            return
        }

        val pos = locationProvider(viewer.uuid) ?: return
        val worldHolograms = engine.holograms.nearby(pos.world, pos.x, pos.z)
        if (worldHolograms.isEmpty() && viewerMap.isEmpty()) return
        val registryVersion = engine.holograms.version()
        val rendererGen = renderer.generation()
        val cellKey = HologramRegistryImpl.cellKey(pos.x, pos.z)
        val tick = engine.currentTick()
        var ctx: RenderContext? = null

        for (def in worldHolograms) {
            val loc = def.location ?: continue
            val existing = viewerMap[def.id]

            val dx = loc.x - pos.x
            val dy = loc.y - pos.y
            val dz = loc.z - pos.z
            val distSq = dx * dx + dy * dy + dz * dz

            val maxDist = if (existing == null) def.viewDistance else def.viewDistance + HYSTERESIS_BLOCKS
            val inRange = distSq <= maxDist * maxDist

            if (!inRange || def.condition?.evaluate(viewer) == false) {
                if (existing != null) {
                    destroySingle(viewer, existing)
                    viewerMap.remove(def.id)
                }
                continue
            }

            var current = existing
            if (current != null && current.lastLocation !== loc && current.lastLocation != loc) {
                destroySingle(viewer, current)
                viewerMap.remove(def.id)
                current = null
            }
            if (current == null) {
                val renderCtx = ctx ?: RenderContext(viewer, tick).also { ctx = it }
                val initial = renderer.renderInitial(def, renderCtx)
                val entityId = engine.packetBackend.nextEntityId()
                viewer.trackEntity(entityId)
                engine.packetBackend.entities.spawnDisplay(
                    viewer.uuid,
                    DisplayEntitySpec(
                        entityId = entityId,
                        uuid = UUID.randomUUID(),
                        kind = DisplayKind.TEXT,
                        x = loc.x,
                        y = loc.y,
                        z = loc.z,
                        yaw = loc.yaw,
                        pitch = loc.pitch,
                        metadata = renderer.buildMetadata(initial.text, def.style, def.viewDistance),
                    ),
                )
                val spawned = SpawnedHologram(
                    displayEntityId = entityId,
                    interactionEntityId = null,
                    lastText = initial.text,
                    lastLocation = loc,
                    lastStyle = def.style,
                    lastViewDistance = def.viewDistance,
                    lastRawLines = def.lines,
                    compiled = initial.compiled,
                    lastLineComponents = initial.lineComponents,
                )
                viewerMap[def.id] = spawned
                if (def.clickActions.isNotEmpty()) {
                    attachClickInteractionLocked(viewer, spawned, def, loc, renderer.interactionWidth(def), renderer.interactionHeight(def))
                }
            } else {
                val comp = current.compiled
                val rendered = if (comp != null && comp.allStatic && comp.generation == rendererGen && current.lastRawLines === def.lines) {
                    current.lastText
                } else {
                    val renderCtx = ctx ?: RenderContext(viewer, tick).also { ctx = it }
                    renderer.renderLines(def, renderCtx, current)
                }
                val viewDistanceChanged = current.lastViewDistance != def.viewDistance
                if (viewDistanceChanged || (current.lastStyle !== def.style && current.lastStyle != def.style)) {
                    current.lastText = rendered
                    current.lastStyle = def.style
                    current.lastViewDistance = def.viewDistance
                    engine.packetBackend.entities.updateMetadata(
                        viewer.uuid,
                        current.displayEntityId,
                        renderer.buildMetadata(rendered, def.style, def.viewDistance),
                    )
                } else if (current.lastText !== rendered && current.lastText != rendered) {
                    current.lastText = rendered
                    engine.packetBackend.entities.updateMetadata(
                        viewer.uuid,
                        current.displayEntityId,
                        DisplayMetadata.textOnly(rendered),
                    )
                }
                if (def.clickActions.isNotEmpty()) {
                    val translationChanged = current.lastInteractionTx != def.style.translationX ||
                        current.lastInteractionTy != def.style.translationY ||
                        current.lastInteractionTz != def.style.translationZ
                    val targetWidth = renderer.interactionWidth(def)
                    val targetHeight = renderer.interactionHeight(def)
                    if (current.interactionEntityId == null) {
                        attachClickInteractionLocked(viewer, current, def, loc, targetWidth, targetHeight)
                    } else if (translationChanged ||
                        current.lastInteractionWidth != targetWidth ||
                        current.lastInteractionHeight != targetHeight
                    ) {
                        detachClickInteraction(viewer, current)
                        attachClickInteractionLocked(viewer, current, def, loc, targetWidth, targetHeight)
                    }
                } else if (current.interactionEntityId != null) {
                    detachClickInteraction(viewer, current)
                }
            }
        }

        if (viewerMap.isNotEmpty() &&
            (viewerState.lastRegistryVersion != registryVersion ||
                viewerState.lastWorld != pos.world ||
                viewerState.lastCellKey != cellKey)
        ) {
            val iterator = viewerMap.entries.iterator()
            while (iterator.hasNext()) {
                val (holoId, spawned) = iterator.next()
                val def = engine.holograms.get(holoId)
                val loc = def?.location
                val outOfRange = if (def == null || loc == null || !loc.world.equals(pos.world, ignoreCase = true)) {
                    true
                } else {
                    val dx = loc.x - pos.x
                    val dy = loc.y - pos.y
                    val dz = loc.z - pos.z
                    val maxDist = def.viewDistance + HYSTERESIS_BLOCKS
                    dx * dx + dy * dy + dz * dz > maxDist * maxDist
                }
                if (outOfRange) {
                    iterator.remove()
                    destroySingle(viewer, spawned)
                }
            }
        }
        viewerState.lastRegistryVersion = registryVersion
        viewerState.lastWorld = pos.world
        viewerState.lastCellKey = cellKey
    }

    fun attachClickInteraction(viewer: ViewerSession, hologramId: String, width: Float, height: Float) {
        val viewerState = viewerStates[viewer.uuid] ?: return
        synchronized(viewerState) {
            val spawned = viewerState.spawned[hologramId] ?: return
            val def = engine.holograms.get(hologramId) ?: return
            val loc = def.location ?: return
            attachClickInteractionLocked(viewer, spawned, def, loc, width, height)
        }
    }

    private fun attachClickInteractionLocked(
        viewer: ViewerSession,
        spawned: SpawnedHologram,
        def: HologramDefinition,
        loc: HologramLocation,
        width: Float,
        height: Float,
    ) {
        if (spawned.interactionEntityId != null) return

        val interId = engine.packetBackend.nextEntityId()
        viewer.trackEntity(interId)
        engine.packetBackend.entities.spawnInteraction(
            viewer.uuid,
            InteractionSpec(
                entityId = interId,
                uuid = UUID.randomUUID(),
                x = loc.x + def.style.translationX,
                y = loc.y + def.style.translationY,
                z = loc.z + def.style.translationZ,
                width = width,
                height = height,
            ),
        )
        spawned.interactionEntityId = interId
        spawned.lastInteractionWidth = width
        spawned.lastInteractionHeight = height
        spawned.lastInteractionTx = def.style.translationX
        spawned.lastInteractionTy = def.style.translationY
        spawned.lastInteractionTz = def.style.translationZ
        interactionTargets.computeIfAbsent(viewer.uuid) { ConcurrentHashMap(4) }[interId] = def.id
    }

    private fun detachClickInteraction(viewer: ViewerSession, spawned: SpawnedHologram) {
        val interId = spawned.interactionEntityId ?: return
        spawned.interactionEntityId = null
        spawned.lastInteractionWidth = 0f
        spawned.lastInteractionHeight = 0f
        interactionTargets[viewer.uuid]?.remove(interId)
        viewer.untrackEntity(interId)
        engine.packetBackend.entities.destroy(viewer.uuid, intArrayOf(interId))
    }

    override fun onInteractEntity(viewer: UUID, entityId: Int) {
        val hologramId = interactionTargets[viewer]?.get(entityId) ?: return
        val session = engine.viewers.get(viewer) ?: return
        val now = System.nanoTime()
        var allowed = false
        lastClickNanos.compute(viewer) { _, prev ->
            if (prev == null || now - prev >= CLICK_COOLDOWN_NANOS) {
                allowed = true
                now
            } else {
                prev
            }
        }
        if (!allowed) return
        engine.scheduler.runPlayer(viewer) {
            if (engine.viewers.get(viewer) !== session) return@runPlayer
            if (interactionTargets[viewer]?.get(entityId) != hologramId) return@runPlayer
            val def = engine.holograms.get(hologramId) ?: return@runPlayer
            if (def.condition?.evaluate(session) == false) return@runPlayer
            runCatching {
                engine.actions.get("hologram_click")?.execute(session, ActionContext(id, hologramId))
            }.onFailure { err ->
                engine.logger.log(java.util.logging.Level.WARNING, "Hologram click hook failed for '$hologramId'", err)
            }
            for (raw in def.clickActions) {
                val (actionId, payload) = renderer.parseClickAction(raw) ?: continue
                runCatching {
                    engine.actions.get(actionId)?.execute(session, ActionContext(id, hologramId, payload))
                }.onFailure { err ->
                    engine.logger.log(java.util.logging.Level.WARNING, "Hologram click action '$actionId' failed for '$hologramId'", err)
                }
            }
        }
    }

    private fun destroySingle(viewer: ViewerSession, spawned: SpawnedHologram) {
        val interId = spawned.interactionEntityId
        val ids = if (interId != null) {
            interactionTargets[viewer.uuid]?.remove(interId)
            viewer.untrackEntity(interId)
            viewer.untrackEntity(spawned.displayEntityId)
            intArrayOf(spawned.displayEntityId, interId)
        } else {
            viewer.untrackEntity(spawned.displayEntityId)
            intArrayOf(spawned.displayEntityId)
        }
        engine.packetBackend.entities.destroy(viewer.uuid, ids)
    }

    private fun destroyAllFor(viewer: ViewerSession, map: MutableMap<String, SpawnedHologram>) {
        if (map.isEmpty()) return
        val ids = ArrayList<Int>(map.size)
        for (entry in map.values) {
            ids.add(entry.displayEntityId)
            viewer.untrackEntity(entry.displayEntityId)
            entry.interactionEntityId?.let { inter ->
                ids.add(inter)
                viewer.untrackEntity(inter)
                interactionTargets[viewer.uuid]?.remove(inter)
            }
        }
        map.clear()
        if (ids.isNotEmpty()) {
            engine.packetBackend.entities.destroy(viewer.uuid, ids.toIntArray())
        }
    }

    data class ViewerPosition(val world: String, val x: Double, val y: Double, val z: Double)

    private class HologramViewerState(
        val spawned: HashMap<String, SpawnedHologram> = HashMap(2),
        var lastRegistryVersion: Long = -1L,
        var lastWorld: String = "",
        var lastCellKey: Long = Long.MIN_VALUE,
    )

    companion object {
        private const val HYSTERESIS_BLOCKS = 4.0
        private const val CLICK_COOLDOWN_NANOS = 250_000_000L

        fun defaultLocationProvider(): (UUID) -> ViewerPosition? = { uuid ->
            val player = Bukkit.getPlayer(uuid)
            player?.let { ViewerPosition(it.world.name, it.x, it.y, it.z) }
        }
    }
}
