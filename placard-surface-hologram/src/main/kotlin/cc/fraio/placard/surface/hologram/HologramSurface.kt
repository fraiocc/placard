package cc.fraio.placard.surface.hologram

import cc.fraio.placard.api.action.ActionContext
import cc.fraio.placard.api.hologram.HologramDefinition
import cc.fraio.placard.api.hologram.HologramLocation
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
                state.hoveredHologramId = null
                destroyAllFor(viewer, state.spawned)
                destroyAllPopups(viewer, state.popups)
                state.pageIndices.clear()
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
                    destroyAllPopups(viewer, state.popups)
                } else {
                    state.spawned.clear()
                    state.popups.clear()
                }
                state.pageIndices.clear()
            }
        }
        viewerStates.clear()
        interactionTargets.clear()
        lastClickNanos.clear()
        renderer.clearCaches()
    }

    override fun onViewerRespawn(viewer: ViewerSession) {
        val state = viewerStates[viewer.uuid] ?: return
        synchronized(state) {
            for (entry in state.spawned.values) {
                viewer.untrackEntity(entry.displayEntityId)
                for (attId in entry.attachmentEntityIds) {
                    viewer.untrackEntity(attId)
                }
                entry.interactionEntityId?.let { inter ->
                    viewer.untrackEntity(inter)
                    interactionTargets[viewer.uuid]?.remove(inter)
                }
            }
            for (popup in state.popups) {
                viewer.untrackEntity(popup.entityId)
            }
            state.spawned.clear()
            state.popups.clear()
            state.hoveredHologramId = null
            state.lastRegistryVersion = -1L
            state.lastPos = null
            state.lastWorld = ""
            state.lastCellKey = Long.MIN_VALUE
        }
        viewer.markDirty(id)
    }

    fun getPage(viewer: UUID, hologramId: String): Int {
        val state = viewerStates[viewer] ?: return 0
        return synchronized(state) { state.pageIndices[hologramId] ?: 0 }
    }

    fun setPage(viewer: UUID, hologramId: String, pageIndex: Int) {
        val session = engine.viewers.get(viewer) ?: return
        val def = engine.holograms.get(hologramId) ?: return
        if (def.pages.isEmpty()) return
        val clamped = Math.floorMod(pageIndex, def.pages.size)
        val state = viewerStates.computeIfAbsent(viewer) { HologramViewerState() }
        synchronized(state) {
            state.pageIndices[hologramId] = clamped
        }
        session.markDirty(id)
    }

    fun spawnPopup(spec: PopupSpec) {
        val viewerFilter = spec.viewers
        val targets = if (viewerFilter != null) {
            viewerFilter.mapNotNull { engine.viewers.get(it) }
        } else {
            engine.viewers.all()
        }
        val duration = spec.durationTicks.coerceIn(2, 200)
        val maxDistSq = spec.viewDistance * spec.viewDistance
        val viewRange = if (spec.viewDistance.isFinite() && spec.viewDistance > 64.0) {
            (spec.viewDistance / 64.0).toFloat()
        } else {
            1.0f
        }
        val billboard = renderer.parseBillboard(spec.billboard)
        val template = engine.templates.compile(spec.text)

        for (viewer in targets) {
            engine.scheduler.runPlayer(viewer.uuid) {
                if (engine.viewers.get(viewer.uuid) !== viewer) return@runPlayer
                if (!viewer.capabilities.supportsDisplayEntities) return@runPlayer
                if (spec.viewers == null) {
                    val pos = locationProvider(viewer.uuid) ?: return@runPlayer
                    if (!pos.world.equals(spec.location.world, ignoreCase = true)) return@runPlayer
                    val dx = spec.location.x - pos.x
                    val dy = spec.location.y - pos.y
                    val dz = spec.location.z - pos.z
                    if (dx * dx + dy * dy + dz * dz > maxDistSq) return@runPlayer
                }
                val tick = engine.currentTick()
                val rendered = template.render(RenderContext(viewer, tick))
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
                val state = viewerStates.computeIfAbsent(viewer.uuid) { HologramViewerState() }
                synchronized(state) {
                    state.popups.add(
                        ActivePopup(
                            entityId = entityId,
                            spec = spec,
                            rendered = rendered,
                            billboard = billboard,
                            viewRange = viewRange,
                            animateAtTick = tick + 1L,
                            expiresAtTick = tick + duration.toLong(),
                        ),
                    )
                }
                viewer.markDirty(id)
            }
        }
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
        val hoverEntered = synchronized(viewerState) {
            tickLocked(viewer, viewerState)
        }
        if (hoverEntered != null) {
            dispatchHoverEnter(viewer, hoverEntered)
        }
    }

    private fun tickLocked(viewer: ViewerSession, viewerState: HologramViewerState): HologramDefinition? {
        val tick = engine.currentTick()
        if (viewerState.popups.isNotEmpty()) {
            tickPopups(viewer, viewerState, tick)
        }
        val viewerMap = viewerState.spawned
        if (!viewer.isSurfaceEnabled(id)) {
            if (viewerMap.isNotEmpty()) destroyAllFor(viewer, viewerMap)
            viewerState.hoveredHologramId = null
            viewerState.lastPos = null
            viewerState.lastRegistryVersion = -1L
            return null
        }

        val pos = locationProvider(viewer.uuid) ?: return null
        if (viewerState.popups.isNotEmpty() &&
            viewerState.lastWorld.isNotEmpty() &&
            !viewerState.lastWorld.equals(pos.world, ignoreCase = true)
        ) {
            destroyAllPopups(viewer, viewerState.popups)
        }
        val worldHolograms = engine.holograms.nearby(pos.world, pos.x, pos.z)
        if (worldHolograms.isEmpty() && viewerMap.isEmpty()) {
            viewerState.hoveredHologramId = null
            viewerState.lastPos = null
            viewerState.lastRegistryVersion = -1L
            return null
        }
        val registryVersion = engine.holograms.version()
        val rendererGen = renderer.generation()
        val cellKey = HologramRegistryImpl.cellKey(pos.x, pos.z)
        var ctx: RenderContext? = null

        val posUnchanged = viewerState.lastPos == pos
        val registryUnchanged = viewerState.lastRegistryVersion == registryVersion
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
                    val cond = def.condition
                    if (cond != null) {
                        hasDynamicHoverCond = true
                        if (!cond.evaluate(viewer)) {
                            (hoverCondFailed ?: HashSet<String>(4).also { hoverCondFailed = it }).add(def.id)
                            continue
                        }
                        (hoverCondPassed ?: HashSet<String>(4).also { hoverCondPassed = it }).add(def.id)
                    }
                    val hit = hitDistance(pos, def, loc, def.hoverDistance)
                    if (hit >= 0.0 && hit < bestDist) {
                        bestDist = hit
                        hoveredDef = def
                    }
                }
            }
            viewerState.lastHasDynamicHoverCondition = hasDynamicHoverCond
            nextHoverId = hoveredDef?.id
        }

        for (def in worldHolograms) {
            val loc = def.location ?: continue
            val existing = viewerMap[def.id]

            val inRange = if (existing != null && posUnchanged && registryUnchanged) {
                true
            } else {
                val dx = loc.x - pos.x
                val dy = loc.y - pos.y
                val dz = loc.z - pos.z
                val distSq = dx * dx + dy * dy + dz * dz
                val maxDist = if (existing == null) def.viewDistance else def.viewDistance + HYSTERESIS_BLOCKS
                distSq <= maxDist * maxDist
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
            val baseLines = activePageLines(def, viewerState, current)
            val rawActiveLines = if (isHovered && def.hoverLines.isNotEmpty()) def.hoverLines else baseLines
            val cachedParsed = if (current != null && current.lastParsedSourceLines === rawActiveLines) {
                current.lastParsedLines
            } else {
                null
            }
            val parsedLines = cachedParsed ?: renderer.parseLines(rawActiveLines).also {
                if (current != null) {
                    current.lastParsedSourceLines = rawActiveLines
                    current.lastParsedLines = it
                }
            }
            val activeLines = parsedLines.textLines
            val activeAttachments = parsedLines.attachments
            val activeStyle = if (isHovered && def.hoverScale != 1.0f) {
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
                    lastParsedSourceLines = rawActiveLines,
                    lastParsedLines = parsedLines,
                )
                if (activeAttachments.isNotEmpty()) {
                    spawnAttachments(viewer, spawned, activeAttachments, loc, activeStyle, def.viewDistance, tick)
                }
                viewerMap[def.id] = spawned
                if (hasAnyClickActions(def)) {
                    attachClickInteractionLocked(viewer, spawned, def, loc, renderer.interactionWidth(def), renderer.interactionHeight(def))
                }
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
                    destroyAttachments(viewer, current)
                    if (activeAttachments.isNotEmpty()) {
                        spawnAttachments(viewer, current, activeAttachments, loc, activeStyle, def.viewDistance, tick)
                    }
                } else if (current.attachmentSpecs.isNotEmpty()) {
                    if (styleChanged || viewDistanceChanged) {
                        updateAttachmentsInPlace(viewer, current, activeStyle, def.viewDistance, tick)
                    } else {
                        tickAttachmentSpin(viewer, current, activeStyle, tick)
                    }
                }
                if (hasAnyClickActions(def)) {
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
        viewerState.lastPos = pos
        viewerState.lastWorld = pos.world
        viewerState.lastCellKey = cellKey

        val prevHoverId = viewerState.hoveredHologramId
        if (prevHoverId == nextHoverId) return null
        viewerState.hoveredHologramId = nextHoverId
        return hoveredDef
    }

    private fun hitDistance(
        pos: ViewerPosition,
        def: HologramDefinition,
        loc: HologramLocation,
        maxDistance: Double,
    ): Double {
        val dx = loc.x - pos.x
        val dy = loc.y - pos.y
        val dz = loc.z - pos.z
        val bound = maxDistance + 2.0
        if (dx * dx + dy * dy + dz * dz > bound * bound) return -1.0
        val halfW = renderer.interactionWidth(def) * 0.5
        val height = renderer.interactionHeight(def).toDouble()
        val cx = loc.x + def.style.translationX
        val cy = loc.y + def.style.translationY
        val cz = loc.z + def.style.translationZ
        return rayBoxDistance(
            pos.x, pos.eyeY, pos.z,
            pos.dirX, pos.dirY, pos.dirZ,
            cx - halfW, cy, cz - halfW,
            cx + halfW, cy + height, cz + halfW,
            maxDistance,
        )
    }

    private fun dispatchHoverEnter(viewer: ViewerSession, entered: HologramDefinition) {
        if (engine.viewers.get(viewer.uuid) !== viewer) return
        if (entered.hoverActions.isEmpty()) return
        runCatching {
            engine.actions.get("hologram_hover")?.execute(viewer, ActionContext(id, entered.id))
        }.onFailure { err ->
            engine.logger.log(java.util.logging.Level.WARNING, "Hologram hover hook failed for '${entered.id}'", err)
        }
        for (raw in entered.hoverActions) {
            val (actionId, payload) = renderer.parseClickAction(raw) ?: continue
            runCatching {
                engine.actions.get(actionId)?.execute(viewer, ActionContext(id, entered.id, payload))
            }.onFailure { err ->
                engine.logger.log(java.util.logging.Level.WARNING, "Hologram hover action '$actionId' failed for '${entered.id}'", err)
            }
        }
    }

    fun handlePlayerClick(viewerUuid: UUID): Boolean {
        val session = engine.viewers.get(viewerUuid) ?: return false
        if (!session.isSurfaceEnabled(id)) return false
        val pos = locationProvider(viewerUuid) ?: return false
        if (pos.dirX == 0.0 && pos.dirY == 0.0 && pos.dirZ == 0.0) return false

        val nearby = engine.holograms.nearby(pos.world, pos.x, pos.z)
        if (nearby.isEmpty()) return false

        var bestDef: HologramDefinition? = null
        var bestDist = Double.MAX_VALUE
        for (def in nearby) {
            if (!hasAnyClickActions(def)) continue
            val loc = def.location ?: continue
            if (def.condition?.evaluate(session) == false) continue
            val hit = hitDistance(pos, def, loc, def.clickDistance)
            if (hit >= 0.0 && hit < bestDist) {
                bestDist = hit
                bestDef = def
            }
        }
        val target = bestDef ?: return false
        if (!tryAcquireClickCooldown(viewerUuid)) return false
        executeClickActions(session, target)
        return true
    }

    private fun tryAcquireClickCooldown(viewer: UUID): Boolean {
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
        return allowed
    }

    private fun executeClickActions(session: ViewerSession, def: HologramDefinition) {
        runCatching {
            engine.actions.get("hologram_click")?.execute(session, ActionContext(id, def.id))
        }.onFailure { err ->
            engine.logger.log(java.util.logging.Level.WARNING, "Hologram click hook failed for '${def.id}'", err)
        }
        val viewerState = viewerStates[session.uuid]
        val actions = if (viewerState != null) {
            synchronized(viewerState) { activeClickActions(def, viewerState) }
        } else {
            def.clickActions
        }
        for (raw in actions) {
            val (actionId, payload) = renderer.parseClickAction(raw) ?: continue
            when (actionId) {
                "next_page" -> {
                    if (def.pages.isNotEmpty()) {
                        val cur = getPage(session.uuid, def.id)
                        setPage(session.uuid, def.id, cur + 1)
                    }
                    continue
                }
                "prev_page" -> {
                    if (def.pages.isNotEmpty()) {
                        val cur = getPage(session.uuid, def.id)
                        setPage(session.uuid, def.id, cur - 1)
                    }
                    continue
                }
                "page" -> {
                    if (def.pages.isNotEmpty()) {
                        val requested = payload.trim().toIntOrNull()
                        if (requested != null) {
                            setPage(session.uuid, def.id, (requested - 1).coerceIn(0, def.pages.size - 1))
                        }
                    }
                    continue
                }
                "popup" -> {
                    val loc = def.location
                    if (loc != null && payload.isNotBlank()) {
                        spawnPopup(
                            PopupSpec(
                                location = loc.copy(y = loc.y + 0.5),
                                text = payload,
                                viewers = setOf(session.uuid),
                            ),
                        )
                    }
                    continue
                }
            }
            runCatching {
                engine.actions.get(actionId)?.execute(session, ActionContext(id, def.id, payload))
            }.onFailure { err ->
                engine.logger.log(java.util.logging.Level.WARNING, "Hologram click action '$actionId' failed for '${def.id}'", err)
            }
        }
    }

    private fun hasAnyClickActions(def: HologramDefinition): Boolean =
        def.clickActions.isNotEmpty() || def.pages.any { it.clickActions.isNotEmpty() }

    private fun activeClickActions(def: HologramDefinition, viewerState: HologramViewerState): List<String> {
        if (def.pages.isNotEmpty()) {
            val idx = Math.floorMod(viewerState.pageIndices[def.id] ?: 0, def.pages.size)
            val pageActions = def.pages[idx].clickActions
            if (pageActions.isNotEmpty()) return pageActions
        }
        return def.clickActions
    }

    private fun activePageLines(
        def: HologramDefinition,
        viewerState: HologramViewerState,
        current: SpawnedHologram?,
    ): List<String> {
        if (def.pages.isEmpty()) return def.lines
        val total = def.pages.size
        val idx = Math.floorMod(viewerState.pageIndices[def.id] ?: 0, total)
        val raw = def.pages[idx].lines
        if (current != null &&
            current.cachedPageIndex == idx &&
            current.cachedPageTotal == total &&
            current.cachedPageRaw === raw
        ) {
            current.cachedPageLines?.let { return it }
        }
        var needsSub = false
        for (i in raw.indices) {
            if (raw[i].contains("holo_page")) {
                needsSub = true
                break
            }
        }
        val resolved = if (!needsSub) {
            raw
        } else {
            val pageStr = (idx + 1).toString()
            val totalStr = total.toString()
            raw.map { line ->
                if (!line.contains("holo_page")) line
                else line
                    .replace("<ph:holo_page>", pageStr)
                    .replace("%holo_page%", pageStr)
                    .replace("<ph:holo_pages>", totalStr)
                    .replace("%holo_pages%", totalStr)
            }
        }
        if (current != null) {
            current.cachedPageIndex = idx
            current.cachedPageTotal = total
            current.cachedPageRaw = raw
            current.cachedPageLines = resolved
        }
        return resolved
    }

    private fun tickPopups(viewer: ViewerSession, viewerState: HologramViewerState, tick: Long) {
        val popups = viewerState.popups
        var i = popups.size - 1
        while (i >= 0) {
            val popup = popups[i]
            if (tick >= popup.expiresAtTick) {
                viewer.untrackEntity(popup.entityId)
                engine.packetBackend.entities.destroy(viewer.uuid, intArrayOf(popup.entityId))
                popups.removeAt(i)
            } else if (!popup.animated && tick >= popup.animateAtTick) {
                popup.animated = true
                val remaining = (popup.expiresAtTick - tick).toInt().coerceAtLeast(1)
                engine.packetBackend.entities.updateMetadata(
                    viewer.uuid,
                    popup.entityId,
                    DisplayMetadata.textDisplay(
                        text = popup.rendered,
                        billboard = popup.billboard,
                        translationY = popup.spec.riseDistance.toFloat(),
                        scaleX = 0.01f,
                        scaleY = 0.01f,
                        scaleZ = 0.01f,
                        backgroundColor = popup.spec.backgroundColor,
                        shadow = popup.spec.shadow,
                        viewRange = popup.viewRange,
                        interpolationDelay = 0,
                        interpolationDuration = remaining,
                    ),
                )
            }
            i--
        }
    }

    private fun destroyAllPopups(viewer: ViewerSession, popups: MutableList<ActivePopup>) {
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
        if (!tryAcquireClickCooldown(viewer)) return
        engine.scheduler.runPlayer(viewer) {
            if (engine.viewers.get(viewer) !== session) return@runPlayer
            if (interactionTargets[viewer]?.get(entityId) != hologramId) return@runPlayer
            val def = engine.holograms.get(hologramId) ?: return@runPlayer
            if (def.condition?.evaluate(session) == false) return@runPlayer
            executeClickActions(session, def)
        }
    }

    private fun spawnAttachments(
        viewer: ViewerSession,
        spawned: SpawnedHologram,
        specs: List<DisplayAttachmentSpec>,
        loc: HologramLocation,
        style: cc.fraio.placard.api.hologram.HologramStyle,
        viewDistance: Double,
        tick: Long,
    ) {
        val ids = IntArray(specs.size)
        val rot = ((tick % 40L).toFloat() / 40f) * (Math.PI * 2.0).toFloat()
        for (i in specs.indices) {
            val spec = specs[i]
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
        spawned.lastSpinTick = tick
    }

    private fun updateAttachmentsInPlace(
        viewer: ViewerSession,
        spawned: SpawnedHologram,
        style: cc.fraio.placard.api.hologram.HologramStyle,
        viewDistance: Double,
        tick: Long,
    ) {
        val specs = spawned.attachmentSpecs
        val ids = spawned.attachmentEntityIds
        val rot = ((tick % 40L).toFloat() / 40f) * (Math.PI * 2.0).toFloat()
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

    private fun tickAttachmentSpin(
        viewer: ViewerSession,
        spawned: SpawnedHologram,
        style: cc.fraio.placard.api.hologram.HologramStyle,
        tick: Long,
    ) {
        if (spawned.lastSpinTick == tick) return
        spawned.lastSpinTick = tick
        val specs = spawned.attachmentSpecs
        val ids = spawned.attachmentEntityIds
        val rot = ((tick % 40L).toFloat() / 40f) * (Math.PI * 2.0).toFloat()
        var itemSpinMeta: List<cc.fraio.placard.core.packet.MetadataEntry>? = null
        for (i in specs.indices) {
            val spec = specs[i]
            if (!spec.spin || i >= ids.size) continue
            val meta = if (spec.kind == DisplayKind.BLOCK) {
                DisplayMetadata.spinOnlyBlock(
                    rotYRadians = rot,
                    baseX = style.translationX + spec.xOffset,
                    baseY = style.translationY + spec.yOffset,
                    baseZ = style.translationZ,
                    halfScaleX = spec.scale * style.scaleX * 0.5f,
                    halfScaleZ = spec.scale * style.scaleZ * 0.5f,
                )
            } else {
                itemSpinMeta ?: DisplayMetadata.spinOnly(rot).also { itemSpinMeta = it }
            }
            engine.packetBackend.entities.updateMetadata(viewer.uuid, ids[i], meta)
        }
    }

    private fun destroyAttachments(viewer: ViewerSession, spawned: SpawnedHologram) {
        val ids = spawned.attachmentEntityIds
        if (ids.isEmpty()) return
        for (id in ids) viewer.untrackEntity(id)
        engine.packetBackend.entities.destroy(viewer.uuid, ids)
        spawned.attachmentEntityIds = IntArray(0)
        spawned.attachmentSpecs = emptyList()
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
            interactionTargets[viewer.uuid]?.remove(interId)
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
        val ids = ArrayList<Int>(map.size * 2)
        for (entry in map.values) {
            ids.add(entry.displayEntityId)
            viewer.untrackEntity(entry.displayEntityId)
            for (attId in entry.attachmentEntityIds) {
                ids.add(attId)
                viewer.untrackEntity(attId)
            }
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

    private class ActivePopup(
        val entityId: Int,
        val spec: PopupSpec,
        val rendered: net.kyori.adventure.text.Component,
        val billboard: cc.fraio.placard.core.packet.BillboardMode,
        val viewRange: Float,
        val animateAtTick: Long,
        val expiresAtTick: Long,
        var animated: Boolean = false,
    )

    private class HologramViewerState(
        val spawned: HashMap<String, SpawnedHologram> = HashMap(2),
        val pageIndices: HashMap<String, Int> = HashMap(2),
        val popups: ArrayList<ActivePopup> = ArrayList(2),
        var lastRegistryVersion: Long = -1L,
        var lastHasDynamicHoverCondition: Boolean = false,
        var lastPos: ViewerPosition? = null,
        var lastWorld: String = "",
        var lastCellKey: Long = Long.MIN_VALUE,
        var hoveredHologramId: String? = null,
    )

    companion object {
        private const val HYSTERESIS_BLOCKS = 4.0
        private const val CLICK_COOLDOWN_NANOS = 250_000_000L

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
        ): Double {
            var tMin = 0.0
            var tMax = maxDist

            if (dx == 0.0) {
                if (ox < minX || ox > maxX) return -1.0
            } else {
                val inv = 1.0 / dx
                var t1 = (minX - ox) * inv
                var t2 = (maxX - ox) * inv
                if (t1 > t2) { val tmp = t1; t1 = t2; t2 = tmp }
                if (t1 > tMin) tMin = t1
                if (t2 < tMax) tMax = t2
                if (tMin > tMax) return -1.0
            }

            if (dy == 0.0) {
                if (oy < minY || oy > maxY) return -1.0
            } else {
                val inv = 1.0 / dy
                var t1 = (minY - oy) * inv
                var t2 = (maxY - oy) * inv
                if (t1 > t2) { val tmp = t1; t1 = t2; t2 = tmp }
                if (t1 > tMin) tMin = t1
                if (t2 < tMax) tMax = t2
                if (tMin > tMax) return -1.0
            }

            if (dz == 0.0) {
                if (oz < minZ || oz > maxZ) return -1.0
            } else {
                val inv = 1.0 / dz
                var t1 = (minZ - oz) * inv
                var t2 = (maxZ - oz) * inv
                if (t1 > t2) { val tmp = t1; t1 = t2; t2 = tmp }
                if (t1 > tMin) tMin = t1
                if (t2 < tMax) tMax = t2
                if (tMin > tMax) return -1.0
            }

            return if (tMax >= 0.0 && tMin <= maxDist) tMin else -1.0
        }

        fun defaultLocationProvider(): (UUID) -> ViewerPosition? = { uuid ->
            val player = Bukkit.getPlayer(uuid)
            player?.let {
                val eye = it.eyeLocation
                val dir = eye.direction
                ViewerPosition(it.world.name, it.x, it.y, it.z, eye.y, dir.x, dir.y, dir.z)
            }
        }
    }
}
