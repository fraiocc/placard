package cc.fraio.placard.surface.nametag

import cc.fraio.placard.api.text.RenderContext
import cc.fraio.placard.api.viewer.ViewerSession
import cc.fraio.placard.core.PlacardEngine
import cc.fraio.placard.core.packet.CollisionRule
import cc.fraio.placard.core.packet.NameTagVisibility
import cc.fraio.placard.core.packet.TeamAction
import cc.fraio.placard.core.packet.TeamSpec
import net.kyori.adventure.text.Component
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

internal class NametagTeams(
    private val engine: PlacardEngine,
) {
    private val hiddenTeams = ConcurrentHashMap<UUID, MutableSet<String>>()
    private val teamStates = ConcurrentHashMap<UUID, ConcurrentHashMap<String, TeamRenderState>>()

    fun initViewer(uuid: UUID) {
        hiddenTeams.computeIfAbsent(uuid) { ConcurrentHashMap.newKeySet() }
        teamStates.computeIfAbsent(uuid) { ConcurrentHashMap() }
    }

    fun removeViewer(uuid: UUID) {
        hiddenTeams.remove(uuid)
        teamStates.remove(uuid)
    }

    fun hasActiveDisplayTeams(viewerUuid: UUID): Boolean =
        !teamStates[viewerUuid].isNullOrEmpty()

    fun hasAnyTeams(viewerUuid: UUID): Boolean =
        !hiddenTeams[viewerUuid].isNullOrEmpty()

    fun ensureVanillaTagHidden(viewer: ViewerSession, target: TargetPlayerState) {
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

    fun updateTeamMode(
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

    fun removeHideTeam(viewer: UUID, entityId: Int): Boolean =
        removeTeamIfPresent(viewer, hideTeamName(entityId))

    fun removeDisplayTeam(viewer: UUID, entityId: Int): Boolean =
        removeTeamIfPresent(viewer, displayTeamName(entityId))

    fun removeAllForEntity(viewer: UUID, entityId: Int) {
        removeTeamIfPresent(viewer, hideTeamName(entityId))
        removeTeamIfPresent(viewer, displayTeamName(entityId))
    }

    fun cleanupViewer(viewer: ViewerSession, trackedEntityIds: Collection<Int>?) {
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
            trackedEntityIds?.forEach { targetEntityId ->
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

    private fun removeTeamIfPresent(viewer: UUID, teamName: String): Boolean {
        teamStates[viewer]?.remove(teamName)
        if (hiddenTeams[viewer]?.remove(teamName) == true) {
            engine.packetBackend.scoreboard.sendTeam(
                viewer,
                TeamSpec(name = teamName, action = TeamAction.REMOVE),
            )
            return true
        }
        return false
    }

    private fun hideTeamName(entityId: Int): String = "plcd_h_${entityId.toUInt().toString(16)}"

    private fun displayTeamName(entityId: Int): String = "plcd_t_${entityId.toUInt().toString(16)}"

    private data class TeamRenderState(
        val prefix: Component,
        val suffix: Component,
        val collision: CollisionRule,
    )
}
