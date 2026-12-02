package cc.fraio.placard.surface.hologram

import cc.fraio.placard.api.action.ActionContext
import cc.fraio.placard.api.hologram.HologramDefinition
import cc.fraio.placard.api.hologram.HologramLocation
import cc.fraio.placard.api.hologram.HologramStyle
import cc.fraio.placard.api.profile.Profile
import cc.fraio.placard.api.surface.Surface
import cc.fraio.placard.api.text.RenderContext
import cc.fraio.placard.api.text.Template
import cc.fraio.placard.api.viewer.ViewerSession
import cc.fraio.placard.core.PlacardEngine
import cc.fraio.placard.core.packet.BillboardMode
import cc.fraio.placard.core.packet.DisplayEntitySpec
import cc.fraio.placard.core.packet.DisplayKind
import cc.fraio.placard.core.packet.DisplayMetadata
import cc.fraio.placard.core.packet.InteractionSpec
import cc.fraio.placard.core.packet.PacketListener
import cc.fraio.placard.core.packet.TextAlignment
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.JoinConfiguration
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

    override fun onViewerJoin(viewer: ViewerSession) {
        viewerStates.computeIfAbsent(viewer.uuid) { HologramViewerState() }
        interactionTargets.computeIfAbsent(viewer.uuid) { ConcurrentHashMap() }
    }

    override fun onViewerQuit(viewer: ViewerSession) {
        destroyAllFor(viewer)
        viewerStates.remove(viewer.uuid)
        interactionTargets.remove(viewer.uuid)
    }

    override fun onProfileChange(viewer: ViewerSession, profile: Profile?) {
        viewer.markDirty(id)
    }

    override fun tick(viewer: ViewerSession) {
        if (!viewer.capabilities.supportsDisplayEntities) return
        val viewerState = viewerStates.computeIfAbsent(viewer.uuid) { HologramViewerState() }
        val viewerMap = viewerState.spawned
        if (!viewer.isSurfaceEnabled(id)) {
            if (viewerMap.isNotEmpty()) destroyAllFor(viewer)
            return
        }

        val pos = locationProvider(viewer.uuid) ?: return
        val worldHolograms = engine.holograms.inWorld(pos.world)
        val registryVersion = engine.holograms.version()
        val tick = engine.currentTick()
        val ctx = RenderContext(viewer, tick)

        for (def in worldHolograms) {
            val loc = def.location ?: continue
            val existing = viewerMap[def.id]

            val dx = loc.x - pos.x
            val dy = loc.y - pos.y
            val dz = loc.z - pos.z
            val distSq = dx * dx + dy * dy + dz * dz

            val maxDist = if (existing == null) def.viewDistance else def.viewDistance + HYSTERESIS_BLOCKS
            val inRange = distSq <= maxDist * maxDist
            val conditionPassed = def.condition?.evaluate(viewer) != false

            if (!inRange || !conditionPassed) {
                if (existing != null) {
                    destroySingle(viewer, existing)
                    viewerMap.remove(def.id)
                }
                continue
            }

            if (existing != null && existing.lastLocation != loc) {
                destroySingle(viewer, existing)
                viewerMap.remove(def.id)
            }
            val current = viewerMap[def.id]
            val rendered = renderLines(def, ctx, current)
            if (current == null) {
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
                        metadata = buildMetadata(rendered, def.style),
                    ),
                )
                val compiled = Array(def.lines.size) { engine.templates.compile(def.lines[it]) }
                viewerMap[def.id] = SpawnedHologram(
                    displayEntityId = entityId,
                    interactionEntityId = null,
                    lastText = rendered,
                    lastLocation = loc,
                    lastStyle = def.style,
                    lastRawLines = def.lines,
                    compiledLines = compiled,
                    lastLineComponents = arrayOfNulls(def.lines.size),
                    allStatic = compiled.all { it.isStatic },
                )
                if (def.clickActions.isNotEmpty()) {
                    attachClickInteraction(viewer, def.id, interactionWidth(def), interactionHeight(def))
                }
            } else {
                if (current.lastStyle != def.style) {
                    current.lastText = rendered
                    current.lastStyle = def.style
                    engine.packetBackend.entities.updateMetadata(
                        viewer.uuid,
                        current.displayEntityId,
                        buildMetadata(rendered, def.style),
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
                    val targetWidth = interactionWidth(def)
                    val targetHeight = interactionHeight(def)
                    val translationChanged = current.lastInteractionTx != def.style.translationX ||
                        current.lastInteractionTy != def.style.translationY ||
                        current.lastInteractionTz != def.style.translationZ
                    if (current.interactionEntityId == null) {
                        attachClickInteraction(viewer, def.id, targetWidth, targetHeight)
                    } else if (current.lastInteractionWidth != targetWidth || current.lastInteractionHeight != targetHeight || translationChanged) {
                        detachClickInteraction(viewer, current)
                        attachClickInteraction(viewer, def.id, targetWidth, targetHeight)
                    }
                } else if (current.interactionEntityId != null) {
                    detachClickInteraction(viewer, current)
                }
            }
        }

        if (viewerMap.isNotEmpty() &&
            (viewerState.lastRegistryVersion != registryVersion || viewerState.lastWorld != pos.world)
        ) {
            val iterator = viewerMap.entries.iterator()
            while (iterator.hasNext()) {
                val (holoId, spawned) = iterator.next()
                if (engine.holograms.get(holoId) == null ||
                    !spawned.lastLocation.world.equals(pos.world, ignoreCase = true)
                ) {
                    iterator.remove()
                    destroySingle(viewer, spawned)
                }
            }
        }
        viewerState.lastRegistryVersion = registryVersion
        viewerState.lastWorld = pos.world
    }

    fun attachClickInteraction(viewer: ViewerSession, hologramId: String, width: Float, height: Float) {
        val spawned = viewerStates[viewer.uuid]?.spawned?.get(hologramId) ?: return
        val def = engine.holograms.get(hologramId) ?: return
        val loc = def.location ?: return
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
        interactionTargets.computeIfAbsent(viewer.uuid) { ConcurrentHashMap() }[interId] = hologramId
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
        engine.scheduler.runPlayer(viewer) {
            engine.actions.get("hologram_click")?.execute(session, ActionContext(id, hologramId))
            val def = engine.holograms.get(hologramId) ?: return@runPlayer
            for (raw in def.clickActions) {
                val (actionId, payload) = parseClickAction(raw) ?: continue
                engine.actions.get(actionId)?.execute(session, ActionContext(id, hologramId, payload))
            }
        }
    }

    private fun interactionWidth(def: HologramDefinition): Float =
        1.5f * def.style.scaleX.coerceAtLeast(0.1f)

    private fun interactionHeight(def: HologramDefinition): Float =
        (0.35f * def.lines.size.coerceAtLeast(1)) * def.style.scaleY.coerceAtLeast(0.1f)

    private fun parseClickAction(raw: String): Pair<String, String>? {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("[")) return null
        val close = trimmed.indexOf(']')
        if (close <= 1) return null
        val actionId = trimmed.substring(1, close).trim().lowercase()
        if (actionId.isEmpty()) return null
        val payload = trimmed.substring(close + 1).trim()
        return actionId to payload
    }

    private fun renderLines(
        def: HologramDefinition,
        ctx: RenderContext,
        existing: SpawnedHologram?,
    ): Component {
        val rawLines = def.lines
        if (rawLines.isEmpty()) return Component.empty()
        if (existing == null) {
            if (rawLines.size == 1) return engine.templates.compile(rawLines[0]).render(ctx)
            val components = ArrayList<Component>(rawLines.size)
            for (line in rawLines) {
                components.add(engine.templates.compile(line).render(ctx))
            }
            return Component.join(JoinConfiguration.newlines(), components)
        }
        if (existing.lastRawLines === rawLines && existing.allStatic) {
            return existing.lastText
        }
        if (existing.lastRawLines !== rawLines && existing.lastRawLines != rawLines) {
            existing.lastRawLines = rawLines
            val compiled = Array(rawLines.size) { engine.templates.compile(rawLines[it]) }
            existing.compiledLines = compiled
            existing.lastLineComponents = arrayOfNulls(rawLines.size)
            existing.allStatic = compiled.all { it.isStatic }
        }
        val compiled = existing.compiledLines
        val lastParts = existing.lastLineComponents
        if (compiled.size == 1) {
            val rendered = compiled[0].render(ctx)
            if (lastParts[0] === rendered) return existing.lastText
            lastParts[0] = rendered
            return rendered
        }
        var changed = false
        for (i in compiled.indices) {
            val rendered = compiled[i].render(ctx)
            if (lastParts[i] !== rendered) {
                lastParts[i] = rendered
                changed = true
            }
        }
        if (!changed) return existing.lastText
        val list = ArrayList<Component>(compiled.size)
        for (i in compiled.indices) {
            list.add(lastParts[i]!!)
        }
        return Component.join(JoinConfiguration.newlines(), list)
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

    private fun destroyAllFor(viewer: ViewerSession) {
        val map = viewerStates[viewer.uuid]?.spawned ?: return
        val ids = mutableListOf<Int>()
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

    private fun buildMetadata(text: Component, style: HologramStyle) = DisplayMetadata.textDisplay(
        text = text,
        billboard = runCatching { BillboardMode.valueOf(style.billboard.uppercase()) }.getOrDefault(BillboardMode.CENTER),
        translationX = style.translationX,
        translationY = style.translationY,
        translationZ = style.translationZ,
        scaleX = style.scaleX,
        scaleY = style.scaleY,
        scaleZ = style.scaleZ,
        lineWidth = style.lineWidth,
        backgroundColor = style.backgroundColor,
        textOpacity = style.textOpacity.coerceIn(0, 255).toByte(),
        shadow = style.shadow,
        seeThrough = style.seeThrough,
        defaultBackground = style.defaultBackground,
        alignment = runCatching { TextAlignment.valueOf(style.alignment.uppercase()) }.getOrDefault(TextAlignment.CENTER),
    )

    private class HologramViewerState(
        val spawned: ConcurrentHashMap<String, SpawnedHologram> = ConcurrentHashMap(),
        var lastRegistryVersion: Long = -1L,
        var lastWorld: String = "",
    )

    private class SpawnedHologram(
        val displayEntityId: Int,
        var interactionEntityId: Int?,
        var lastText: Component,
        var lastLocation: HologramLocation,
        var lastStyle: HologramStyle,
        var lastRawLines: List<String> = emptyList(),
        var compiledLines: Array<Template> = emptyArray(),
        var lastLineComponents: Array<Component?> = emptyArray(),
        var allStatic: Boolean = false,
        var lastInteractionWidth: Float = 0f,
        var lastInteractionHeight: Float = 0f,
        var lastInteractionTx: Float = 0f,
        var lastInteractionTy: Float = 0f,
        var lastInteractionTz: Float = 0f,
    )

    companion object {
        private const val HYSTERESIS_BLOCKS = 4.0

        fun defaultLocationProvider(): (UUID) -> ViewerPosition? = { uuid ->
            val player = Bukkit.getPlayer(uuid)
            player?.let { ViewerPosition(it.world.name, it.location.x, it.location.y, it.location.z) }
        }
    }
}
