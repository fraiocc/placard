package cc.fraio.placard.surface.nametag

import cc.fraio.placard.api.profile.Profile
import cc.fraio.placard.api.surface.Surface
import cc.fraio.placard.api.text.RenderContext
import cc.fraio.placard.api.viewer.ViewerSession
import cc.fraio.placard.core.PlacardEngine
import cc.fraio.placard.core.packet.BillboardMode
import cc.fraio.placard.core.packet.DisplayEntitySpec
import cc.fraio.placard.core.packet.DisplayKind
import cc.fraio.placard.core.packet.DisplayMetadata
import cc.fraio.placard.core.packet.NameTagVisibility
import cc.fraio.placard.core.packet.PacketListener
import cc.fraio.placard.core.packet.TeamAction
import cc.fraio.placard.core.packet.TeamSpec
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

class NametagSurface(
    private val engine: PlacardEngine,
    private val targetLookup: (UUID) -> TargetPlayerState? = defaultTargetLookup(),
) : Surface, PacketListener {
    override val id: String = "nametag"

    private val viewerLocks = ConcurrentHashMap<UUID, Any>()
    private val trackedTargets = ConcurrentHashMap<UUID, ConcurrentHashMap<Int, UUID>>()
    private val attachedTags = ConcurrentHashMap<UUID, ConcurrentHashMap<Int, AttachedNametag>>()
    private val realPassengers = ConcurrentHashMap<UUID, ConcurrentHashMap<Int, IntArray>>()
    private val hiddenTeams = ConcurrentHashMap<UUID, MutableSet<String>>()
    private val teamStates = ConcurrentHashMap<UUID, ConcurrentHashMap<String, TeamRenderState>>()
    private val renderedTagCache = ConcurrentHashMap<UUID, CachedNametag>()

    private fun viewerLock(uuid: UUID): Any = viewerLocks.computeIfAbsent(uuid) { Any() }

    override fun onViewerJoin(viewer: ViewerSession) {
        synchronized(viewerLock(viewer.uuid)) {
            trackedTargets.computeIfAbsent(viewer.uuid) { ConcurrentHashMap() }
            attachedTags.computeIfAbsent(viewer.uuid) { ConcurrentHashMap() }
            realPassengers.computeIfAbsent(viewer.uuid) { ConcurrentHashMap() }
            hiddenTeams.computeIfAbsent(viewer.uuid) { ConcurrentHashMap.newKeySet() }
            teamStates.computeIfAbsent(viewer.uuid) { ConcurrentHashMap() }
        }
    }

    override fun onViewerQuit(viewer: ViewerSession) {
        val lock = viewerLocks.remove(viewer.uuid) ?: Any()
        synchronized(lock) {
            cleanupViewer(viewer)
            trackedTargets.remove(viewer.uuid)
            attachedTags.remove(viewer.uuid)
            realPassengers.remove(viewer.uuid)
            hiddenTeams.remove(viewer.uuid)
            teamStates.remove(viewer.uuid)
        }
        renderedTagCache.remove(viewer.uuid)
    }

    override fun onProfileChange(viewer: ViewerSession, profile: Profile?) {
        viewer.markDirty(id)
    }

    override fun tick(viewer: ViewerSession) {
        val lock = viewerLocks[viewer.uuid] ?: return
        synchronized(lock) {
            tickLocked(viewer)
        }
    }

    private fun tickLocked(viewer: ViewerSession) {
        if (!viewer.isSurfaceEnabled(id)) {
            cleanupViewer(viewer)
            return
        }

        val config = viewer.activeProfile?.surfaceConfig(id) as? NametagConfig ?: NametagConfig()
        val tracked = trackedTargets[viewer.uuid] ?: return
        val attached = attachedTags[viewer.uuid] ?: return
        val viewerTeams = hiddenTeams[viewer.uuid]
        val viewerTeamStates = teamStates[viewer.uuid]
        val tick = engine.currentTick()
        val isDisplayMode = config.mode != NametagMode.TEAM && viewer.capabilities.supportsDisplayEntities

        for ((targetEntityId, targetUuid) in tracked) {
            if (targetUuid == viewer.uuid) continue
            val target = targetLookup(targetUuid)
            if (target == null || target.invisible || target.spectator || (config.hideWhenSneaking && target.sneaking)) {
                attached.remove(targetEntityId)?.let { destroyTag(viewer, targetEntityId, it) }
                if (!viewerTeamStates.isNullOrEmpty()) {
                    removeTeamIfPresent(viewer.uuid, viewerTeams, viewerTeamStates, displayTeamName(targetEntityId))
                }
                if (target == null && !viewerTeams.isNullOrEmpty()) {
                    removeTeamIfPresent(viewer.uuid, viewerTeams, viewerTeamStates, hideTeamName(targetEntityId))
                }
                continue
            }

            if (!isDisplayMode) {
                attached.remove(targetEntityId)?.let { destroyTag(viewer, targetEntityId, it) }
                if (!viewerTeams.isNullOrEmpty() &&
                    removeTeamIfPresent(viewer.uuid, viewerTeams, viewerTeamStates, hideTeamName(target.entityId))
                ) {
                    if (viewer.capabilities.supportsNameTagDistanceAttribute) {
                        engine.packetBackend.attributes.sendEntityAttribute(
                            viewer.uuid,
                            target.entityId,
                            "minecraft:name_tag_distance",
                            64.0,
                        )
                    }
                }
                updateTeamMode(viewer, target, config, tick)
                continue
            }

            if (!viewerTeamStates.isNullOrEmpty()) {
                removeTeamIfPresent(viewer.uuid, viewerTeams, viewerTeamStates, displayTeamName(target.entityId))
            }
            val existing = attached[targetEntityId]
            val rendered = renderLines(config.lines, viewer, targetUuid, tick)
            if (existing == null) {
                ensureVanillaTagHidden(viewer, target)
                spawnAndAttach(viewer, target, config, rendered)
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
        engine.scheduler.runPlayer(viewer) {
            val session = engine.viewers.get(viewer) ?: return@runPlayer
            val lock = viewerLocks[viewer] ?: return@runPlayer
            if (engine.viewers.get(entityUuid) == null && targetLookup(entityUuid) == null) return@runPlayer
            synchronized(lock) {
                trackedTargets[viewer]?.put(entityId, entityUuid)
            }
            session.markDirty(id)
        }
    }

    override fun onEntitiesDestroy(viewer: UUID, entityIds: IntArray) {
        val tracked = trackedTargets[viewer] ?: return
        if (entityIds.none { tracked.containsKey(it) }) return
        val copy = entityIds.copyOf()
        engine.scheduler.runPlayer(viewer) {
            val lock = viewerLocks[viewer] ?: return@runPlayer
            synchronized(lock) {
                val currentTracked = trackedTargets[viewer] ?: return@runPlayer
                val attached = attachedTags[viewer]
                val passengers = realPassengers[viewer]
                val teams = hiddenTeams[viewer]
                val states = teamStates[viewer]
                val toDestroy = mutableListOf<Int>()

                for (eid in copy) {
                    currentTracked.remove(eid)
                    passengers?.remove(eid)
                    attached?.remove(eid)?.let { tag ->
                        toDestroy.add(tag.displayEntityId)
                        engine.viewers.get(viewer)?.untrackEntity(tag.displayEntityId)
                    }
                    removeTeamIfPresent(viewer, teams, states, hideTeamName(eid))
                    removeTeamIfPresent(viewer, teams, states, displayTeamName(eid))
                }
                if (toDestroy.isNotEmpty()) {
                    engine.packetBackend.entities.destroy(viewer, toDestroy.toIntArray())
                }
            }
        }
    }

    override fun onPassengersSet(viewer: UUID, vehicleId: Int, passengerIds: IntArray) {
        val copy = passengerIds.copyOf()
        engine.scheduler.runPlayer(viewer) {
            if (engine.viewers.get(viewer) == null) return@runPlayer
            val lock = viewerLocks[viewer] ?: return@runPlayer
            synchronized(lock) {
                val attached = attachedTags[viewer]?.get(vehicleId)
                val filtered = if (attached != null) {
                    copy.filter { it != attached.displayEntityId }.toIntArray()
                } else {
                    copy
                }
                realPassengers[viewer]?.put(vehicleId, filtered)

                if (attached != null && !copy.contains(attached.displayEntityId)) {
                    engine.packetBackend.entities.setPassengers(viewer, vehicleId, filtered + attached.displayEntityId)
                }
            }
        }
    }

    private fun spawnAndAttach(
        viewer: ViewerSession,
        target: TargetPlayerState,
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
        attachedTags.computeIfAbsent(viewer.uuid) { ConcurrentHashMap() }[target.entityId] =
            AttachedNametag(displayId, rendered, target.sneaking, config.offsetX, config.offsetY, config.offsetZ)

        val currentReal = realPassengers[viewer.uuid]?.get(target.entityId) ?: intArrayOf()
        engine.packetBackend.entities.setPassengers(viewer.uuid, target.entityId, currentReal + displayId)
    }

    private fun ensureVanillaTagHidden(viewer: ViewerSession, target: TargetPlayerState) {
        val teamName = hideTeamName(target.entityId)
        val teams = hiddenTeams.computeIfAbsent(viewer.uuid) { ConcurrentHashMap.newKeySet() }
        if (teams.add(teamName)) {
            engine.packetBackend.scoreboard.sendTeam(
                viewer.uuid,
                TeamSpec(
                    name = teamName,
                    action = TeamAction.CREATE,
                    visibility = NameTagVisibility.NEVER,
                    entries = listOf(target.name),
                ),
            )
            if (viewer.capabilities.supportsNameTagDistanceAttribute) {
                engine.packetBackend.attributes.sendEntityAttribute(
                    viewer.uuid,
                    target.entityId,
                    "minecraft:name_tag_distance",
                    0.0,
                )
            }
        }
    }

    private fun updateTeamMode(
        viewer: ViewerSession,
        target: TargetPlayerState,
        config: NametagConfig,
        tick: Long,
    ) {
        val teamName = displayTeamName(target.entityId)
        val teams = hiddenTeams.computeIfAbsent(viewer.uuid) { ConcurrentHashMap.newKeySet() }
        val ctx = RenderContext(viewer, tick, target.uuid)
        val prefix = engine.templates.compile(config.prefix).render(ctx)
        val suffix = engine.templates.compile(config.suffix).render(ctx)
        val nextState = TeamRenderState(prefix, suffix, config.collision)
        val statesForViewer = teamStates.computeIfAbsent(viewer.uuid) { ConcurrentHashMap() }

        val created = teams.add(teamName)
        if (!created && statesForViewer[teamName] == nextState) return
        statesForViewer[teamName] = nextState

        val action = if (created) TeamAction.CREATE else TeamAction.UPDATE
        engine.packetBackend.scoreboard.sendTeam(
            viewer.uuid,
            TeamSpec(
                name = teamName,
                action = action,
                prefix = prefix,
                suffix = suffix,
                visibility = NameTagVisibility.ALWAYS,
                collision = config.collision,
                entries = if (action == TeamAction.CREATE) listOf(target.name) else emptyList(),
            ),
        )
    }

    private fun renderLines(lines: List<String>, viewer: ViewerSession, targetUuid: UUID, tick: Long): Component {
        if (lines.isEmpty()) return Component.empty()
        val supportsObjects = viewer.capabilities.supportsObjectComponents
        val cached = renderedTagCache[targetUuid]
        if (cached != null &&
            cached.tick == tick &&
            cached.supportsObjects == supportsObjects &&
            (cached.lines === lines || cached.lines == lines)
        ) {
            return cached.component
        }
        val ctx = RenderContext(viewer, tick, targetUuid)
        val rendered = if (lines.size == 1) {
            engine.templates.compile(lines[0]).render(ctx)
        } else {
            val parts = ArrayList<Component>(lines.size)
            for (line in lines) {
                parts.add(engine.templates.compile(line).render(ctx))
            }
            Component.join(JoinConfiguration.newlines(), parts)
        }
        val sameKey = cached != null && cached.supportsObjects == supportsObjects && (cached.lines === lines || cached.lines == lines)
        val stable = if (sameKey && cached.component == rendered) cached.component else rendered
        val cap = maxOf(MAX_TAG_CACHE_SIZE, engine.viewers.all().size * 2)
        if (renderedTagCache.size >= cap) {
            renderedTagCache.clear()
        }
        renderedTagCache[targetUuid] = CachedNametag(tick, lines, supportsObjects, stable)
        return stable
    }

    private fun hideTeamName(entityId: Int): String = "plcd_h_${entityId.toUInt().toString(16)}"

    private fun displayTeamName(entityId: Int): String = "plcd_t_${entityId.toUInt().toString(16)}"

    private fun removeTeamIfPresent(
        viewer: UUID,
        teams: MutableSet<String>?,
        states: MutableMap<String, TeamRenderState>?,
        teamName: String,
    ): Boolean {
        states?.remove(teamName)
        if (teams?.remove(teamName) == true) {
            engine.packetBackend.scoreboard.sendTeam(
                viewer,
                TeamSpec(name = teamName, action = TeamAction.REMOVE),
            )
            return true
        }
        return false
    }

    private fun destroyTag(viewer: ViewerSession, targetEntityId: Int, tag: AttachedNametag) {
        viewer.untrackEntity(tag.displayEntityId)
        engine.packetBackend.entities.destroy(viewer.uuid, intArrayOf(tag.displayEntityId))
        val currentReal = realPassengers[viewer.uuid]?.get(targetEntityId)
        if (currentReal != null) {
            engine.packetBackend.entities.setPassengers(viewer.uuid, targetEntityId, currentReal)
        }
    }

    private fun cleanupViewer(viewer: ViewerSession) {
        val attached = attachedTags[viewer.uuid]
        if (attached != null && attached.isNotEmpty()) {
            val ids = attached.values.map { it.displayEntityId }.toIntArray()
            ids.forEach(viewer::untrackEntity)
            attached.clear()
            engine.packetBackend.entities.destroy(viewer.uuid, ids)
        }
        val teams = hiddenTeams[viewer.uuid]
        if (teams != null) {
            for (teamName in teams) {
                engine.packetBackend.scoreboard.sendTeam(
                    viewer.uuid,
                    TeamSpec(name = teamName, action = TeamAction.REMOVE),
                )
            }
            teams.clear()
        }
        if (viewer.capabilities.supportsNameTagDistanceAttribute) {
            trackedTargets[viewer.uuid]?.keys?.forEach { targetEntityId ->
                engine.packetBackend.attributes.sendEntityAttribute(
                    viewer.uuid,
                    targetEntityId,
                    "minecraft:name_tag_distance",
                    64.0,
                )
            }
        }
        teamStates[viewer.uuid]?.clear()
    }

    private data class TeamRenderState(
        val prefix: Component,
        val suffix: Component,
        val collision: cc.fraio.placard.core.packet.CollisionRule,
    )

    private class AttachedNametag(
        val displayEntityId: Int,
        var lastText: Component,
        var wasSneaking: Boolean,
        var offsetX: Float,
        var offsetY: Float,
        var offsetZ: Float,
    )

    private class CachedNametag(
        val tick: Long,
        val lines: List<String>,
        val supportsObjects: Boolean,
        val component: Component,
    )

    private companion object {
        const val MAX_TAG_CACHE_SIZE = 4096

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
