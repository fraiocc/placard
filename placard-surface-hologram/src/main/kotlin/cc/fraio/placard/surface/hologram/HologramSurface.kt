package cc.fraio.placard.surface.hologram

import cc.fraio.placard.api.hologram.HologramDefinition
import cc.fraio.placard.api.hologram.PopupSpec
import cc.fraio.placard.api.profile.Profile
import cc.fraio.placard.api.surface.Surface
import cc.fraio.placard.api.text.RenderContext
import cc.fraio.placard.api.viewer.ViewerSession
import cc.fraio.placard.core.PlacardEngine
import cc.fraio.placard.core.hologram.HologramRegistryImpl
import cc.fraio.placard.core.packet.DisplayEntitySpec
import cc.fraio.placard.core.packet.DisplayKind
import cc.fraio.placard.core.packet.DisplayMetadata
import cc.fraio.placard.core.packet.PacketListener
import org.bukkit.Bukkit
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class HologramSurface(
    private val engine: PlacardEngine,
    private val locationProvider: (UUID) -> ViewerPosition? = defaultLocationProvider(),
) : Surface, PacketListener {
    override val id: String = "hologram"

    @Volatile
    private var active: Boolean = true

    private val viewerStates = ConcurrentHashMap<UUID, HologramViewerState>()
    private val renderer = HologramRenderer(engine)
    private val attachments = HologramAttachments(engine, renderer)
    private val popups = HologramPopups(
        engine = engine,
        surfaceId = id,
        renderer = renderer,
        locationProvider = locationProvider,
        stateAccessor = ::getOrCreateState,
        isActive = { active },
    )
    private val interaction = HologramInteraction(
        engine = engine,
        surfaceId = id,
        renderer = renderer,
        locationProvider = locationProvider,
        viewerStates = viewerStates,
        isActive = { active },
        getPage = ::getPage,
        setPage = ::setPage,
        spawnPopup = ::spawnPopup,
    )

    override fun onViewerJoin(viewer: ViewerSession) {
        if (!active) return
        viewerStates.computeIfAbsent(viewer.uuid) { HologramViewerState() }
    }

    override fun onViewerQuit(viewer: ViewerSession) {
        val state = viewerStates.remove(viewer.uuid)
        if (state != null) {
            synchronized(state) {
                state.closed = true
                state.resetTracking()
                destroyAllFor(viewer, state.spawned)
                popups.destroyAll(viewer, state.popups)
                state.pageIndices.clear()
            }
        }
        interaction.clearViewer(viewer.uuid)
    }

    fun cleanupAll() {
        active = false
        for ((uuid, state) in viewerStates) {
            val viewer = engine.viewers.get(uuid)
            synchronized(state) {
                state.closed = true
                state.resetTracking()
                if (viewer != null) {
                    destroyAllFor(viewer, state.spawned)
                    popups.destroyAll(viewer, state.popups)
                } else {
                    state.spawned.clear()
                    state.popups.clear()
                }
                state.pageIndices.clear()
            }
        }
        viewerStates.clear()
        interaction.clearAll()
        renderer.clearCaches()
    }

    override fun onViewerRespawn(viewer: ViewerSession) {
        val state = viewerStates[viewer.uuid] ?: return
        synchronized(state) {
            if (state.closed) return
            for (entry in state.spawned.values) {
                viewer.untrackEntity(entry.displayEntityId)
                for (attId in entry.attachmentEntityIds) {
                    viewer.untrackEntity(attId)
                }
                entry.interactionEntityId?.let { inter ->
                    viewer.untrackEntity(inter)
                    interaction.removeTarget(viewer.uuid, inter)
                }
            }
            for (popup in state.popups) {
                viewer.untrackEntity(popup.entityId)
            }
            state.spawned.clear()
            state.popups.clear()
            state.resetTracking()
        }
        viewer.markDirty(id)
    }

    fun getPage(viewer: UUID, hologramId: String): Int {
        val state = viewerStates[viewer] ?: return 0
        val raw = synchronized(state) { state.pageIndices[hologramId] ?: 0 }
        val pages = engine.holograms.get(hologramId)?.pages ?: return 0
        return if (pages.isEmpty()) 0 else Math.floorMod(raw, pages.size)
    }

    fun setPage(viewer: UUID, hologramId: String, pageIndex: Int) {
        if (!active) return
        val session = engine.viewers.get(viewer) ?: return
        val def = engine.holograms.get(hologramId) ?: return
        if (def.pages.isEmpty()) return
        val clamped = Math.floorMod(pageIndex, def.pages.size)
        val state = getOrCreateState(session) ?: return
        synchronized(state) {
            if (state.closed || !active || engine.viewers.get(viewer) !== session) return
            state.pageIndices[hologramId] = clamped
        }
        session.markDirty(id)
    }

    fun spawnPopup(spec: PopupSpec) {
        popups.spawnPopup(spec)
    }

    override fun onProfileChange(viewer: ViewerSession, profile: Profile?) {
        viewer.markDirty(id)
    }

    fun clearCaches() {
        renderer.clearCaches()
    }

    override fun tick(viewer: ViewerSession) {
        if (!active || !viewer.capabilities.supportsDisplayEntities) return
        val viewerState = getOrCreateState(viewer) ?: return
        val hoverEntered = synchronized(viewerState) {
            if (viewerState.closed || !active || engine.viewers.get(viewer.uuid) !== viewer) return
            tickLocked(viewer, viewerState)
        }
        if (hoverEntered != null) {
            interaction.dispatchHoverEnter(viewer, hoverEntered)
        }
    }

    fun handlePlayerClick(viewerUuid: UUID): Boolean =
        interaction.handlePlayerClick(viewerUuid)

    fun attachClickInteraction(viewer: ViewerSession, hologramId: String, width: Float, height: Float) {
        if (!active) return
        val viewerState = viewerStates[viewer.uuid] ?: return
        synchronized(viewerState) {
            if (viewerState.closed || !active) return
            val spawned = viewerState.spawned[hologramId] ?: return
            val def = engine.holograms.get(hologramId) ?: return
            val loc = def.location ?: return
            interaction.attachLocked(viewer, spawned, def, loc, width, height, custom = true)
        }
    }

    override fun onInteractEntity(viewer: UUID, entityId: Int) {
        interaction.onInteractEntity(viewer, entityId)
    }

    private fun getOrCreateState(viewer: ViewerSession): HologramViewerState? {
        if (!active) return null
        viewerStates[viewer.uuid]?.let { return it }
        if (engine.viewers.get(viewer.uuid) !== viewer) return null
        return viewerStates.computeIfAbsent(viewer.uuid) { HologramViewerState() }
    }

    private fun tickLocked(viewer: ViewerSession, viewerState: HologramViewerState): HologramDefinition? {
        val tick = engine.currentTick()
        val pos = locationProvider(viewer.uuid)
        if (viewerState.popups.isNotEmpty()) {
            popups.tickPopups(viewer, viewerState, pos, tick)
        }
        val viewerMap = viewerState.spawned
        if (!viewer.isSurfaceEnabled(id)) {
            if (viewerMap.isNotEmpty()) destroyAllFor(viewer, viewerMap)
            viewerState.resetTracking()
            return null
        }
        if (pos == null) return null

        val worldHolograms = engine.holograms.nearby(pos.world, pos.x, pos.z)
        if (worldHolograms.isEmpty() && viewerMap.isEmpty()) {
            viewerState.resetTracking()
            viewerState.lastWorld = pos.world
            return null
        }

        val registryVersion = engine.holograms.version()
        val rendererGen = renderer.generation()
        val cellKey = HologramRegistryImpl.cellKey(pos.x, pos.z)
        val posUnchanged = viewerState.lastPos == pos
        val registryUnchanged = viewerState.lastRegistryVersion == registryVersion
        if (!registryUnchanged && viewerState.pageIndices.isNotEmpty()) {
            viewerState.pageIndices.keys.removeIf { engine.holograms.get(it) == null }
        }

        val hasLookDir = pos.dirX != 0.0 || pos.dirY != 0.0 || pos.dirZ != 0.0
        var hoveredDef: HologramDefinition? = null
        var hoverCondPassed: HashSet<String>? = null
        var hoverCondFailed: HashSet<String>? = null
        val nextHoverId: String?
        if (posUnchanged && registryUnchanged && !viewerState.lastHasDynamicHoverCondition) {
            nextHoverId = viewerState.hoveredHologramId
        } else {
            var hasDynamicHoverCond = false
            if (hasLookDir) {
                var bestDist = Double.MAX_VALUE
                for (def in worldHolograms) {
                    if (def.hoverActions.isEmpty() && def.hoverLines.isEmpty() && def.hoverScale == 1.0f) continue
                    val loc = def.location ?: continue
                    val isSpawned = viewerMap.containsKey(def.id)
                    if (!isSpawned && !interaction.isWithinViewDistance(pos, def, loc, isSpawned = false)) continue
                    val cond = def.condition
                    if (cond != null) {
                        hasDynamicHoverCond = true
                        if (!cond.evaluate(viewer)) {
                            (hoverCondFailed ?: HashSet<String>(4).also { hoverCondFailed = it }).add(def.id)
                            continue
                        }
                        (hoverCondPassed ?: HashSet<String>(4).also { hoverCondPassed = it }).add(def.id)
                    }
                    val hit = interaction.hitDistance(pos, def, loc, def.hoverDistance)
                    if (hit >= 0.0 && hit < bestDist) {
                        bestDist = hit
                        hoveredDef = def
                    }
                }
            }
            viewerState.lastHasDynamicHoverCondition = hasDynamicHoverCond
            nextHoverId = hoveredDef?.id
        }

        var ctx: RenderContext? = null
        for (def in worldHolograms) {
            val loc = def.location ?: continue
            val existing = viewerMap[def.id]
            val inRange = if (existing != null && posUnchanged && registryUnchanged) {
                true
            } else {
                interaction.isWithinViewDistance(pos, def, loc, existing != null)
            }
            val cond = def.condition
            val conditionMet = when {
                !inRange -> false
                cond == null -> true
                hoverCondFailed?.contains(def.id) == true -> false
                hoverCondPassed?.contains(def.id) == true -> true
                else -> cond.evaluate(viewer)
            }
            if (!conditionMet) {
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

            val isHovered = def.id == nextHoverId
            val rawActiveLines = renderer.resolveActiveLines(def, viewerState, current, isHovered)
            val parsedLines = if (current != null && current.lastParsedSourceLines === rawActiveLines) {
                current.lastParsedLines
            } else {
                null
            } ?: renderer.parseLines(rawActiveLines).also {
                if (current != null) {
                    current.lastParsedSourceLines = rawActiveLines
                    current.lastParsedLines = it
                }
            }
            val activeLines = parsedLines.textLines
            val activeAttachments = parsedLines.attachments
            val activeStyle = resolveActiveStyle(def, current, isHovered)

            if (current == null) {
                val renderCtx = ctx ?: RenderContext(viewer, tick).also { ctx = it }
                val initial = renderer.renderInitial(activeLines, renderCtx)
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
                        metadata = renderer.buildMetadata(initial.text, activeStyle, def.viewDistance),
                    ),
                )
                val spawned = SpawnedHologram(
                    displayEntityId = entityId,
                    interactionEntityId = null,
                    lastText = initial.text,
                    lastLocation = loc,
                    lastStyle = activeStyle,
                    lastViewDistance = def.viewDistance,
                    lastRawLines = activeLines,
                    compiled = initial.compiled,
                    lastLineComponents = initial.lineComponents,
                    lastDefinition = def,
                    lastParsedSourceLines = rawActiveLines,
                    lastParsedLines = parsedLines,
                )
                if (isHovered && def.hoverScale != 1.0f) {
                    spawned.cachedHoverSourceStyle = def.style
                    spawned.cachedHoverScale = def.hoverScale
                    spawned.cachedHoverStyle = activeStyle
                }
                if (def.pages.isNotEmpty() && !(isHovered && def.hoverLines.isNotEmpty())) {
                    val total = def.pages.size
                    val idx = Math.floorMod(viewerState.pageIndices[def.id] ?: 0, total)
                    spawned.cachedPageIndex = idx
                    spawned.cachedPageTotal = total
                    spawned.cachedPageRaw = def.pages[idx].lines
                    spawned.cachedPageLines = rawActiveLines
                }
                if (activeAttachments.isNotEmpty()) {
                    attachments.spawn(viewer, spawned, activeAttachments, loc, activeStyle, def.viewDistance, tick)
                }
                viewerMap[def.id] = spawned
                interaction.syncClickInteractionLocked(viewer, spawned, def, loc)
            } else {
                val comp = current.compiled
                val rendered = if (comp != null && comp.allStatic && comp.generation == rendererGen && current.lastRawLines === activeLines) {
                    current.lastText
                } else {
                    val renderCtx = ctx ?: RenderContext(viewer, tick).also { ctx = it }
                    renderer.renderLines(activeLines, renderCtx, current)
                }
                val viewDistanceChanged = current.lastViewDistance != def.viewDistance
                val styleChanged = current.lastStyle !== activeStyle && current.lastStyle != activeStyle
                if (viewDistanceChanged || styleChanged) {
                    current.lastText = rendered
                    current.lastStyle = activeStyle
                    current.lastViewDistance = def.viewDistance
                    engine.packetBackend.entities.updateMetadata(
                        viewer.uuid,
                        current.displayEntityId,
                        renderer.buildMetadata(rendered, activeStyle, def.viewDistance),
                    )
                } else if (current.lastText !== rendered && current.lastText != rendered) {
                    current.lastText = rendered
                    engine.packetBackend.entities.updateMetadata(
                        viewer.uuid,
                        current.displayEntityId,
                        DisplayMetadata.textOnly(rendered),
                    )
                }
                val attachmentsChanged = current.attachmentSpecs !== activeAttachments && current.attachmentSpecs != activeAttachments
                if (attachmentsChanged) {
                    attachments.destroy(viewer, current)
                    if (activeAttachments.isNotEmpty()) {
                        attachments.spawn(viewer, current, activeAttachments, loc, activeStyle, def.viewDistance, tick)
                    }
                } else if (current.attachmentSpecs.isNotEmpty()) {
                    if (styleChanged || viewDistanceChanged) {
                        attachments.updateInPlace(viewer, current, activeStyle, def.viewDistance, tick)
                    } else if (current.hasSpinningAttachment) {
                        attachments.tickSpin(viewer, current, activeStyle, tick)
                    }
                }
                if (current.lastDefinition !== def) {
                    current.lastDefinition = def
                    interaction.syncClickInteractionLocked(viewer, current, def, loc)
                }
            }
        }

        if (viewerMap.isNotEmpty() &&
            (!registryUnchanged ||
                !viewerState.lastWorld.equals(pos.world, ignoreCase = true) ||
                viewerState.lastCellKey != cellKey)
        ) {
            val iterator = viewerMap.entries.iterator()
            while (iterator.hasNext()) {
                val (holoId, spawned) = iterator.next()
                val def = engine.holograms.get(holoId)
                val loc = def?.location
                val outOfRange = def == null ||
                    loc == null ||
                    !loc.world.equals(pos.world, ignoreCase = true) ||
                    !interaction.isWithinViewDistance(pos, def, loc, isSpawned = true)
                if (outOfRange) {
                    iterator.remove()
                    destroySingle(viewer, spawned)
                }
            }
        }

        viewerState.lastRegistryVersion = registryVersion
        viewerState.lastPos = pos
        viewerState.lastWorld = pos.world
        viewerState.lastCellKey = cellKey

        val prevHoverId = viewerState.hoveredHologramId
        if (prevHoverId == nextHoverId) return null
        viewerState.hoveredHologramId = nextHoverId
        return hoveredDef
    }

    private fun resolveActiveStyle(
        def: HologramDefinition,
        current: SpawnedHologram?,
        isHovered: Boolean,
    ) = if (isHovered && def.hoverScale != 1.0f) {
        val cached = current?.takeIf {
            it.cachedHoverSourceStyle === def.style && it.cachedHoverScale == def.hoverScale
        }?.cachedHoverStyle
        cached ?: def.style.copy(
            scaleX = def.style.scaleX * def.hoverScale,
            scaleY = def.style.scaleY * def.hoverScale,
            scaleZ = def.style.scaleZ * def.hoverScale,
        ).also { scaled ->
            if (current != null) {
                current.cachedHoverSourceStyle = def.style
                current.cachedHoverScale = def.hoverScale
                current.cachedHoverStyle = scaled
            }
        }
    } else {
        def.style
    }

    private fun destroySingle(viewer: ViewerSession, spawned: SpawnedHologram) {
        val interId = spawned.interactionEntityId
        val attIds = spawned.attachmentEntityIds
        val total = 1 + (if (interId != null) 1 else 0) + attIds.size
        val ids = IntArray(total)
        var idx = 0
        ids[idx++] = spawned.displayEntityId
        viewer.untrackEntity(spawned.displayEntityId)
        if (interId != null) {
            interaction.removeTarget(viewer.uuid, interId)
            viewer.untrackEntity(interId)
            ids[idx++] = interId
        }
        for (attId in attIds) {
            viewer.untrackEntity(attId)
            ids[idx++] = attId
        }
        engine.packetBackend.entities.destroy(viewer.uuid, ids)
    }

    private fun destroyAllFor(viewer: ViewerSession, map: MutableMap<String, SpawnedHologram>) {
        if (map.isEmpty()) return
        var total = 0
        for (entry in map.values) {
            total += 1 + entry.attachmentEntityIds.size + (if (entry.interactionEntityId != null) 1 else 0)
        }
        val ids = IntArray(total)
        var idx = 0
        for (entry in map.values) {
            ids[idx++] = entry.displayEntityId
            viewer.untrackEntity(entry.displayEntityId)
            for (attId in entry.attachmentEntityIds) {
                ids[idx++] = attId
                viewer.untrackEntity(attId)
            }
            entry.interactionEntityId?.let { inter ->
                ids[idx++] = inter
                viewer.untrackEntity(inter)
                interaction.removeTarget(viewer.uuid, inter)
            }
        }
        map.clear()
        if (idx > 0) {
            engine.packetBackend.entities.destroy(viewer.uuid, ids)
        }
    }

    data class ViewerPosition(
        val world: String,
        val x: Double,
        val y: Double,
        val z: Double,
        val eyeY: Double = y + 1.62,
        val dirX: Double = 0.0,
        val dirY: Double = 0.0,
        val dirZ: Double = 0.0,
    )

    companion object {
        internal fun rayBoxDistance(
            ox: Double,
            oy: Double,
            oz: Double,
            dx: Double,
            dy: Double,
            dz: Double,
            minX: Double,
            minY: Double,
            minZ: Double,
            maxX: Double,
            maxY: Double,
            maxZ: Double,
            maxDist: Double,
        ): Double = HologramInteraction.rayBoxDistance(
            ox, oy, oz, dx, dy, dz, minX, minY, minZ, maxX, maxY, maxZ, maxDist,
        )

        fun defaultLocationProvider(): (UUID) -> ViewerPosition? = { uuid ->
            val player = Bukkit.getPlayer(uuid)
            player?.takeIf { Bukkit.isOwnedByCurrentRegion(it) }?.let {
                val eye = it.eyeLocation
                val dir = eye.direction
                ViewerPosition(it.world.name, it.x, it.y, it.z, eye.y, dir.x, dir.y, dir.z)
            }
        }
    }
}
