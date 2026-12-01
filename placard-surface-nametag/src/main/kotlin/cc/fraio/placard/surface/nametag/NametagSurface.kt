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
)

class NametagSurface(
    private val engine: PlacardEngine,
    private val targetLookup: (UUID) -> TargetPlayerState? = defaultTargetLookup(),
) : Surface, PacketListener {
    override val id: String = "nametag"

    private val trackedTargets = ConcurrentHashMap<UUID, ConcurrentHashMap<Int, UUID>>()
    private val attachedTags = ConcurrentHashMap<UUID, ConcurrentHashMap<Int, AttachedNametag>>()
    private val realPassengers = ConcurrentHashMap<UUID, ConcurrentHashMap<Int, IntArray>>()
    private val hiddenTeams = ConcurrentHashMap<UUID, MutableSet<String>>()
    private val teamStates = ConcurrentHashMap<UUID, ConcurrentHashMap<String, TeamRenderState>>()

    override fun onViewerJoin(viewer: ViewerSession) {
        trackedTargets.computeIfAbsent(viewer.uuid) { ConcurrentHashMap() }
        attachedTags.computeIfAbsent(viewer.uuid) { ConcurrentHashMap() }
        realPassengers.computeIfAbsent(viewer.uuid) { ConcurrentHashMap() }
        hiddenTeams.computeIfAbsent(viewer.uuid) { ConcurrentHashMap.newKeySet() }
        teamStates.computeIfAbsent(viewer.uuid) { ConcurrentHashMap() }
    }

    override fun onViewerQuit(viewer: ViewerSession) {
        cleanupViewer(viewer)
        trackedTargets.remove(viewer.uuid)
        attachedTags.remove(viewer.uuid)
        realPassengers.remove(viewer.uuid)
        hiddenTeams.remove(viewer.uuid)
        teamStates.remove(viewer.uuid)
    }

    override fun onProfileChange(viewer: ViewerSession, profile: Profile?) {
        viewer.markDirty(id)
    }

    override fun tick(viewer: ViewerSession) {
        if (!viewer.isSurfaceEnabled(id)) {
            cleanupViewer(viewer)
            return
        }

        val config = viewer.activeProfile?.surfaceConfig(id) as? NametagConfig ?: NametagConfig()
        val tracked = trackedTargets[viewer.uuid] ?: return
        val attached = attachedTags[viewer.uuid] ?: return
        val tick = engine.currentTick()

        for ((targetEntityId, targetUuid) in tracked) {
            if (targetUuid == viewer.uuid) continue
            val target = targetLookup(targetUuid)
            if (target == null || target.invisible || target.spectator || (config.hideWhenSneaking && target.sneaking)) {
                attached.remove(targetEntityId)?.let { destroyTag(viewer, targetEntityId, it) }
                continue
            }

            if (config.mode == NametagMode.TEAM || !viewer.capabilities.supportsDisplayEntities) {
                attached.remove(targetEntityId)?.let { destroyTag(viewer, targetEntityId, it) }
                updateTeamMode(viewer, target, config, tick)
                continue
            }

            ensureVanillaTagHidden(viewer, target)
            val rendered = renderLines(config.lines, viewer, targetUuid, tick)
            val existing = attached[targetEntityId]
            if (existing == null) {
                spawnAndAttach(viewer, target, config, rendered)
            } else if (
                existing.lastText != rendered ||
                existing.wasSneaking != target.sneaking ||
                existing.offsetX != config.offsetX ||
                existing.offsetY != config.offsetY ||
                existing.offsetZ != config.offsetZ
            ) {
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
            }
        }
    }

    override fun onEntitySpawn(viewer: UUID, entityId: Int, entityUuid: UUID) {
        if (entityUuid == viewer) return
        engine.scheduler.runPlayer(viewer) {
            if (engine.viewers.get(entityUuid) == null && targetLookup(entityUuid) == null) return@runPlayer
            trackedTargets.computeIfAbsent(viewer) { ConcurrentHashMap() }[entityId] = entityUuid
            val session = engine.viewers.get(viewer) ?: return@runPlayer
            session.markDirty(id)
        }
    }

    override fun onEntitiesDestroy(viewer: UUID, entityIds: IntArray) {
        val copy = entityIds.copyOf()
        engine.scheduler.runPlayer(viewer) {
            val tracked = trackedTargets[viewer] ?: return@runPlayer
            val attached = attachedTags[viewer]
            val passengers = realPassengers[viewer]
            val toDestroy = mutableListOf<Int>()

            for (eid in copy) {
                tracked.remove(eid)
                passengers?.remove(eid)
                attached?.remove(eid)?.let { tag ->
                    toDestroy.add(tag.displayEntityId)
                    engine.viewers.get(viewer)?.untrackEntity(tag.displayEntityId)
                }
            }
            if (toDestroy.isNotEmpty()) {
                engine.packetBackend.entities.destroy(viewer, toDestroy.toIntArray())
            }
        }
    }

    override fun onPassengersSet(viewer: UUID, vehicleId: Int, passengerIds: IntArray) {
        val attached = attachedTags[viewer]?.get(vehicleId)
        val filtered = if (attached != null) {
            passengerIds.filter { it != attached.displayEntityId }.toIntArray()
        } else {
            passengerIds
        }
        realPassengers.computeIfAbsent(viewer) { ConcurrentHashMap() }[vehicleId] = filtered

        if (attached != null && !passengerIds.contains(attached.displayEntityId)) {
            val merged = filtered + attached.displayEntityId
            engine.scheduler.runPlayer(viewer) {
                engine.packetBackend.entities.setPassengers(viewer, vehicleId, merged)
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
        val teamName = "plcd_h_${target.name}".take(16)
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
        val teamName = "plcd_t_${target.name}".take(16)
        val teams = hiddenTeams.computeIfAbsent(viewer.uuid) { ConcurrentHashMap.newKeySet() }
        val subject = engine.viewers.get(target.uuid) ?: viewer
        val ctx = RenderContext(subject, tick, target.uuid)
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
        val subject = engine.viewers.get(targetUuid) ?: viewer
        val ctx = RenderContext(subject, tick, targetUuid)
        return Component.join(
            JoinConfiguration.newlines(),
            lines.map { engine.templates.compile(it).render(ctx) },
        )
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
                )
            }
        }
    }
}
