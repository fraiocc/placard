package cc.fraio.placard.surface.hologram

import cc.fraio.placard.api.action.ActionContext
import cc.fraio.placard.api.hologram.HologramDefinition
import cc.fraio.placard.api.hologram.HologramLocation
import cc.fraio.placard.api.hologram.PopupSpec
import cc.fraio.placard.api.viewer.ViewerSession
import cc.fraio.placard.core.PlacardEngine
import cc.fraio.placard.core.packet.InteractionSpec
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.logging.Level
import kotlin.math.abs
import kotlin.math.sqrt

internal class HologramInteraction(
    private val engine: PlacardEngine,
    private val surfaceId: String,
    private val renderer: HologramRenderer,
    private val locationProvider: (UUID) -> HologramSurface.ViewerPosition?,
    private val viewerStates: ConcurrentHashMap<UUID, HologramViewerState>,
    private val isActive: () -> Boolean,
    private val getPage: (UUID, String) -> Int,
    private val setPage: (UUID, String, Int) -> Unit,
    private val spawnPopup: (PopupSpec) -> Unit,
) {
    private val interactionTargets = ConcurrentHashMap<UUID, ConcurrentHashMap<Int, String>>()
    private val lastClickNanos = ConcurrentHashMap<UUID, Long>()

    fun clearViewer(viewerUuid: UUID) {
        interactionTargets.remove(viewerUuid)
        lastClickNanos.remove(viewerUuid)
    }

    fun clearAll() {
        interactionTargets.clear()
        lastClickNanos.clear()
    }

    fun removeTarget(viewerUuid: UUID, interactionEntityId: Int) {
        interactionTargets[viewerUuid]?.remove(interactionEntityId)
    }

    fun hasAnyClickActions(def: HologramDefinition): Boolean =
        def.clickActions.isNotEmpty() || def.pages.any { it.clickActions.isNotEmpty() }

    fun isWithinViewDistance(
        pos: HologramSurface.ViewerPosition,
        def: HologramDefinition,
        loc: HologramLocation,
        isSpawned: Boolean,
    ): Boolean {
        if (!def.viewDistance.isFinite() || def.viewDistance <= 0.0) return false
        val dx = loc.x - pos.x
        val dy = loc.y - pos.y
        val dz = loc.z - pos.z
        val maxDist = if (isSpawned) def.viewDistance + HYSTERESIS_BLOCKS else def.viewDistance
        return dx * dx + dy * dy + dz * dz <= maxDist * maxDist
    }

    fun hitDistance(
        pos: HologramSurface.ViewerPosition,
        def: HologramDefinition,
        loc: HologramLocation,
        maxDistance: Double,
    ): Double {
        if (!maxDistance.isFinite() || maxDistance <= 0.0) return -1.0
        val halfW = renderer.interactionWidth(def) * 0.5
        val height = renderer.interactionHeight(def).toDouble()
        val halfH = height * 0.5
        val cx = loc.x + def.style.translationX
        val cy = loc.y + def.style.translationY
        val cz = loc.z + def.style.translationZ
        val dx = cx - pos.x
        val dy = (cy + halfH) - pos.eyeY
        val dz = cz - pos.z
        val boundingRadius = sqrt(halfW * halfW * 2.0 + halfH * halfH)
        val bound = maxDistance + boundingRadius
        if (dx * dx + dy * dy + dz * dz > bound * bound) return -1.0
        return rayBoxDistance(
            pos.x, pos.eyeY, pos.z,
            pos.dirX, pos.dirY, pos.dirZ,
            cx - halfW, cy, cz - halfW,
            cx + halfW, cy + height, cz + halfW,
            maxDistance,
        )
    }

    fun syncClickInteractionLocked(
        viewer: ViewerSession,
        spawned: SpawnedHologram,
        def: HologramDefinition,
        loc: HologramLocation,
    ) {
        if (spawned.hasCustomInteraction) return
        if (hasAnyClickActions(def)) {
            val translationChanged = spawned.lastInteractionTx != def.style.translationX ||
                spawned.lastInteractionTy != def.style.translationY ||
                spawned.lastInteractionTz != def.style.translationZ
            val targetWidth = renderer.interactionWidth(def)
            val targetHeight = renderer.interactionHeight(def)
            if (spawned.interactionEntityId == null) {
                attachLocked(viewer, spawned, def, loc, targetWidth, targetHeight, custom = false)
            } else if (translationChanged ||
                spawned.lastInteractionWidth != targetWidth ||
                spawned.lastInteractionHeight != targetHeight
            ) {
                detachLocked(viewer, spawned)
                attachLocked(viewer, spawned, def, loc, targetWidth, targetHeight, custom = false)
            }
        } else if (spawned.interactionEntityId != null) {
            detachLocked(viewer, spawned)
        }
    }

    fun attachLocked(
        viewer: ViewerSession,
        spawned: SpawnedHologram,
        def: HologramDefinition,
        loc: HologramLocation,
        width: Float,
        height: Float,
        custom: Boolean = false,
    ) {
        if (!width.isFinite() || width <= 0f || !height.isFinite() || height <= 0f) return
        if (spawned.interactionEntityId != null) {
            if (!custom) return
            detachLocked(viewer, spawned)
        }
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
        spawned.hasCustomInteraction = custom
        spawned.lastInteractionWidth = width
        spawned.lastInteractionHeight = height
        spawned.lastInteractionTx = def.style.translationX
        spawned.lastInteractionTy = def.style.translationY
        spawned.lastInteractionTz = def.style.translationZ
        interactionTargets.computeIfAbsent(viewer.uuid) { ConcurrentHashMap(4) }[interId] = def.id
    }

    fun detachLocked(viewer: ViewerSession, spawned: SpawnedHologram) {
        val interId = spawned.interactionEntityId ?: return
        spawned.interactionEntityId = null
        spawned.hasCustomInteraction = false
        spawned.lastInteractionWidth = 0f
        spawned.lastInteractionHeight = 0f
        interactionTargets[viewer.uuid]?.remove(interId)
        viewer.untrackEntity(interId)
        engine.packetBackend.entities.destroy(viewer.uuid, intArrayOf(interId))
    }

    fun dispatchHoverEnter(viewer: ViewerSession, entered: HologramDefinition) {
        if (!isActive() || engine.viewers.get(viewer.uuid) !== viewer) return
        if (entered.hoverActions.isEmpty()) return
        dispatchActions(viewer, entered, entered.hoverActions, "hologram_hover", "hover")
    }

    fun handlePlayerClick(viewerUuid: UUID): Boolean {
        if (!isActive()) return false
        val session = engine.viewers.get(viewerUuid) ?: return false
        if (!session.isSurfaceEnabled(surfaceId)) return false
        if (!session.capabilities.supportsDisplayEntities) return false
        val pos = locationProvider(viewerUuid) ?: return false
        if (pos.dirX == 0.0 && pos.dirY == 0.0 && pos.dirZ == 0.0) return false

        val nearby = engine.holograms.nearby(pos.world, pos.x, pos.z)
        if (nearby.isEmpty()) return false

        val viewerState = viewerStates[viewerUuid]
        var bestDef: HologramDefinition? = null
        var bestActions: List<String> = emptyList()
        var bestDist = Double.MAX_VALUE
        for (def in nearby) {
            if (!hasAnyClickActions(def)) continue
            val loc = def.location ?: continue
            val isSpawned = viewerState != null && synchronized(viewerState) { viewerState.spawned.containsKey(def.id) }
            if (!isSpawned && !isWithinViewDistance(pos, def, loc, isSpawned = false)) continue
            val actions = resolveClickActions(session, def)
            if (actions.isEmpty()) continue
            if (def.condition?.evaluate(session) == false) continue
            val hit = hitDistance(pos, def, loc, def.clickDistance)
            if (hit >= 0.0 && hit < bestDist) {
                bestDist = hit
                bestDef = def
                bestActions = actions
            }
        }
        val target = bestDef ?: return false
        if (!tryAcquireClickCooldown(viewerUuid)) return false
        dispatchActions(session, target, bestActions, "hologram_click", "click")
        return true
    }

    fun onInteractEntity(viewer: UUID, entityId: Int) {
        if (!isActive()) return
        val hologramId = interactionTargets[viewer]?.get(entityId) ?: return
        val session = engine.viewers.get(viewer) ?: return
        engine.scheduler.runPlayer(viewer) {
            if (!isActive() || engine.viewers.get(viewer) !== session) return@runPlayer
            if (!session.isSurfaceEnabled(surfaceId)) return@runPlayer
            if (!session.capabilities.supportsDisplayEntities) return@runPlayer
            if (interactionTargets[viewer]?.get(entityId) != hologramId) return@runPlayer
            val def = engine.holograms.get(hologramId) ?: return@runPlayer
            val loc = def.location ?: return@runPlayer
            val pos = locationProvider(viewer) ?: return@runPlayer
            if (!pos.world.equals(loc.world, ignoreCase = true)) return@runPlayer
            if (!isWithinClickDistance(pos, def, loc)) return@runPlayer
            if (def.condition?.evaluate(session) == false) return@runPlayer
            val actions = resolveClickActions(session, def)
            if (actions.isEmpty()) return@runPlayer
            if (!tryAcquireClickCooldown(viewer)) return@runPlayer
            dispatchActions(session, def, actions, "hologram_click", "click")
        }
    }

    private fun isWithinClickDistance(
        pos: HologramSurface.ViewerPosition,
        def: HologramDefinition,
        loc: HologramLocation,
    ): Boolean {
        val maxDist = def.clickDistance
        if (!maxDist.isFinite() || maxDist <= 0.0) return false
        val halfW = renderer.interactionWidth(def) * 0.5
        val height = renderer.interactionHeight(def).toDouble()
        val cx = loc.x + def.style.translationX
        val cy = loc.y + def.style.translationY
        val cz = loc.z + def.style.translationZ
        val nx = pos.x.coerceIn(cx - halfW, cx + halfW)
        val ny = pos.eyeY.coerceIn(cy, cy + height)
        val nz = pos.z.coerceIn(cz - halfW, cz + halfW)
        val dx = pos.x - nx
        val dy = pos.eyeY - ny
        val dz = pos.z - nz
        return dx * dx + dy * dy + dz * dz <= maxDist * maxDist
    }

    private fun resolveClickActions(session: ViewerSession, def: HologramDefinition): List<String> {
        val viewerState = viewerStates[session.uuid]
        return if (viewerState != null) {
            synchronized(viewerState) { activeClickActions(def, viewerState) }
        } else {
            def.clickActions
        }
    }

    private fun activeClickActions(def: HologramDefinition, viewerState: HologramViewerState): List<String> {
        if (def.pages.isNotEmpty()) {
            val idx = Math.floorMod(viewerState.pageIndices[def.id] ?: 0, def.pages.size)
            val pageActions = def.pages[idx].clickActions
            if (pageActions.isNotEmpty()) return pageActions
        }
        return def.clickActions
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

    private fun dispatchActions(
        session: ViewerSession,
        def: HologramDefinition,
        rawActions: List<String>,
        hookId: String,
        kindLabel: String,
    ) {
        runCatching {
            engine.actions.get(hookId)?.execute(session, ActionContext(surfaceId, def.id))
        }.onFailure { err ->
            engine.logger.log(Level.WARNING, "Hologram $kindLabel hook failed for '${def.id}'", err)
        }
        for (raw in rawActions) {
            val (actionId, payload) = renderer.parseClickAction(raw) ?: continue
            when (actionId) {
                "next_page" -> {
                    if (def.pages.isNotEmpty()) {
                        setPage(session.uuid, def.id, getPage(session.uuid, def.id) + 1)
                    }
                    continue
                }
                "prev_page" -> {
                    if (def.pages.isNotEmpty()) {
                        setPage(session.uuid, def.id, getPage(session.uuid, def.id) - 1)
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
                engine.actions.get(actionId)?.execute(session, ActionContext(surfaceId, def.id, payload))
            }.onFailure { err ->
                engine.logger.log(Level.WARNING, "Hologram $kindLabel action '$actionId' failed for '${def.id}'", err)
            }
        }
    }

    companion object {
        internal const val HYSTERESIS_BLOCKS = 4.0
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
            if (!ox.isFinite() || !oy.isFinite() || !oz.isFinite() ||
                !dx.isFinite() || !dy.isFinite() || !dz.isFinite() ||
                !minX.isFinite() || !minY.isFinite() || !minZ.isFinite() ||
                !maxX.isFinite() || !maxY.isFinite() || !maxZ.isFinite() ||
                !maxDist.isFinite() || maxDist < 0.0
            ) {
                return -1.0
            }

            val lenSq = dx * dx + dy * dy + dz * dz
            if (lenSq <= 0.0 || !lenSq.isFinite()) return -1.0
            val ndx: Double
            val ndy: Double
            val ndz: Double
            if (abs(lenSq - 1.0) > 1e-6) {
                val invLen = 1.0 / sqrt(lenSq)
                ndx = dx * invLen
                ndy = dy * invLen
                ndz = dz * invLen
            } else {
                ndx = dx
                ndy = dy
                ndz = dz
            }

            var tMin = 0.0
            var tMax = maxDist

            if (ndx == 0.0) {
                if (ox < minX || ox > maxX) return -1.0
            } else {
                val inv = 1.0 / ndx
                var t1 = (minX - ox) * inv
                var t2 = (maxX - ox) * inv
                if (t1 > t2) { val tmp = t1; t1 = t2; t2 = tmp }
                if (t1 > tMin) tMin = t1
                if (t2 < tMax) tMax = t2
                if (tMin > tMax) return -1.0
            }

            if (ndy == 0.0) {
                if (oy < minY || oy > maxY) return -1.0
            } else {
                val inv = 1.0 / ndy
                var t1 = (minY - oy) * inv
                var t2 = (maxY - oy) * inv
                if (t1 > t2) { val tmp = t1; t1 = t2; t2 = tmp }
                if (t1 > tMin) tMin = t1
                if (t2 < tMax) tMax = t2
                if (tMin > tMax) return -1.0
            }

            if (ndz == 0.0) {
                if (oz < minZ || oz > maxZ) return -1.0
            } else {
                val inv = 1.0 / ndz
                var t1 = (minZ - oz) * inv
                var t2 = (maxZ - oz) * inv
                if (t1 > t2) { val tmp = t1; t1 = t2; t2 = tmp }
                if (t1 > tMin) tMin = t1
                if (t2 < tMax) tMax = t2
                if (tMin > tMax) return -1.0
            }

            return if (tMax >= 0.0 && tMin <= maxDist) tMin else -1.0
        }
    }
}
