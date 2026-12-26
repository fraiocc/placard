package cc.fraio.placard.surface.nametag

import cc.fraio.placard.api.viewer.ViewerSession
import cc.fraio.placard.core.PlacardEngine
import cc.fraio.placard.core.packet.CollisionRule
import cc.fraio.placard.core.packet.NameTagVisibility
import cc.fraio.placard.core.packet.TeamAction
import cc.fraio.placard.core.packet.TeamSpec
import net.kyori.adventure.text.Component
import java.util.UUID

internal class NametagTeams(
    private val engine: PlacardEngine,
) {
    fun ensureVanillaTagHidden(
        viewer: ViewerSession,
        target: TargetPlayerState,
        entry: TrackedTarget,
        collision: CollisionRule,
    ) {
        if (entry.hideTeamSent) {
            if (entry.lastHideCollision != collision) {
                entry.lastHideCollision = collision
                engine.packetBackend.scoreboard.sendTeam(
                    viewer.uuid,
                    TeamSpec(
                        name = entry.hideTeamName(),
                        action = TeamAction.UPDATE,
                        visibility = NameTagVisibility.NEVER,
                        collision = collision,
                    ),
                )
            }
            return
        }
        entry.hideTeamSent = true
        entry.lastHideCollision = collision
        engine.packetBackend.scoreboard.sendTeam(
            viewer.uuid,
            TeamSpec(
                name = entry.hideTeamName(),
                action = TeamAction.CREATE,
                visibility = NameTagVisibility.NEVER,
                collision = collision,
                entries = listOf(target.name),
            ),
        )
        if (viewer.capabilities.supportsNameTagDistanceAttribute) {
            engine.packetBackend.attributes.sendEntityAttribute(
                viewer.uuid,
                entry.entityId,
                NAME_TAG_DISTANCE_ATTRIBUTE,
                HIDDEN_NAME_TAG_DISTANCE,
            )
        }
    }

    fun restoreVanillaTag(viewer: ViewerSession, entry: TrackedTarget) {
        if (removeHideTeam(viewer.uuid, entry) && viewer.capabilities.supportsNameTagDistanceAttribute) {
            engine.packetBackend.attributes.sendEntityAttribute(
                viewer.uuid,
                entry.entityId,
                NAME_TAG_DISTANCE_ATTRIBUTE,
                DEFAULT_NAME_TAG_DISTANCE,
            )
        }
    }

    fun applyTeamRender(
        viewer: ViewerSession,
        target: TargetPlayerState,
        entry: TrackedTarget,
        prefix: Component,
        suffix: Component,
        collision: CollisionRule,
    ) {
        val created = !entry.displayTeamSent
        if (!created &&
            (entry.lastTeamPrefix === prefix || entry.lastTeamPrefix == prefix) &&
            (entry.lastTeamSuffix === suffix || entry.lastTeamSuffix == suffix) &&
            entry.lastTeamCollision == collision
        ) {
            entry.lastTeamPrefix = prefix
            entry.lastTeamSuffix = suffix
            return
        }
        entry.displayTeamSent = true
        entry.lastTeamPrefix = prefix
        entry.lastTeamSuffix = suffix
        entry.lastTeamCollision = collision

        val action = if (created) TeamAction.CREATE else TeamAction.UPDATE
        engine.packetBackend.scoreboard.sendTeam(
            viewer.uuid,
            TeamSpec(
                name = entry.displayTeamName(),
                action = action,
                prefix = prefix,
                suffix = suffix,
                visibility = NameTagVisibility.ALWAYS,
                collision = collision,
                entries = if (created) listOf(target.name) else emptyList(),
            ),
        )
    }

    fun resetForEntityRespawn(viewer: UUID, entry: TrackedTarget) {
        removeHideTeam(viewer, entry)
    }

    fun removeHideTeam(viewer: UUID, entry: TrackedTarget): Boolean {
        if (!entry.hideTeamSent) return false
        entry.hideTeamSent = false
        entry.lastHideCollision = null
        engine.packetBackend.scoreboard.sendTeam(
            viewer,
            TeamSpec(name = entry.hideTeamName(), action = TeamAction.REMOVE),
        )
        return true
    }

    fun removeDisplayTeam(viewer: UUID, entry: TrackedTarget): Boolean {
        if (!entry.displayTeamSent) return false
        entry.displayTeamSent = false
        entry.lastTeamPrefix = null
        entry.lastTeamSuffix = null
        entry.lastTeamCollision = null
        engine.packetBackend.scoreboard.sendTeam(
            viewer,
            TeamSpec(name = entry.displayTeamName(), action = TeamAction.REMOVE),
        )
        return true
    }

    fun removeAllForEntry(viewer: UUID, entry: TrackedTarget) {
        removeHideTeam(viewer, entry)
        removeDisplayTeam(viewer, entry)
    }

    fun cleanupViewer(viewer: ViewerSession, tracked: NametagTrackedStore) {
        tracked.forEach { entry ->
            restoreVanillaTag(viewer, entry)
            removeDisplayTeam(viewer.uuid, entry)
        }
    }

    private companion object {
        const val NAME_TAG_DISTANCE_ATTRIBUTE = "minecraft:name_tag_distance"
        const val HIDDEN_NAME_TAG_DISTANCE = 0.0
        const val DEFAULT_NAME_TAG_DISTANCE = 64.0
    }
}
