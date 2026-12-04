package cc.fraio.placard.packets.packetevents

import cc.fraio.placard.core.packet.CollisionRule
import cc.fraio.placard.core.packet.NameTagVisibility
import cc.fraio.placard.core.packet.ObjectiveAction
import cc.fraio.placard.core.packet.ObjectiveRenderType
import cc.fraio.placard.core.packet.ObjectiveSpec
import cc.fraio.placard.core.packet.ScoreNumberFormat
import cc.fraio.placard.core.packet.ScoreSpec
import cc.fraio.placard.core.packet.ScoreboardPackets
import cc.fraio.placard.core.packet.TeamAction
import cc.fraio.placard.core.packet.TeamSpec
import com.github.retrooper.packetevents.protocol.score.BlankScoreFormat
import com.github.retrooper.packetevents.protocol.score.FixedScoreFormat
import com.github.retrooper.packetevents.protocol.score.ScoreFormat
import com.github.retrooper.packetevents.wrapper.PacketWrapper
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDisplayScoreboard
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerResetScore
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerScoreboardObjective
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTeams
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateScore
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import java.util.UUID

internal class PacketEventsScoreboardPackets(
    private val send: (UUID, PacketWrapper<*>) -> Unit,
) : ScoreboardPackets {
    override fun sendTeam(viewer: UUID, spec: TeamSpec) {
        val mode = when (spec.action) {
            TeamAction.CREATE -> WrapperPlayServerTeams.TeamMode.CREATE
            TeamAction.UPDATE -> WrapperPlayServerTeams.TeamMode.UPDATE
            TeamAction.REMOVE -> WrapperPlayServerTeams.TeamMode.REMOVE
            TeamAction.ADD_ENTITIES -> WrapperPlayServerTeams.TeamMode.ADD_ENTITIES
            TeamAction.REMOVE_ENTITIES -> WrapperPlayServerTeams.TeamMode.REMOVE_ENTITIES
        }
        val info = if (spec.action == TeamAction.CREATE || spec.action == TeamAction.UPDATE) {
            WrapperPlayServerTeams.ScoreBoardTeamInfo(
                spec.displayName ?: Component.empty(),
                spec.prefix ?: Component.empty(),
                spec.suffix ?: Component.empty(),
                mapVisibility(spec.visibility),
                mapCollision(spec.collision),
                NamedTextColor.WHITE,
                WrapperPlayServerTeams.OptionData.NONE,
            )
        } else {
            null
        }
        send(viewer, WrapperPlayServerTeams(spec.name, mode, info, spec.entries))
    }

    override fun sendObjective(viewer: UUID, spec: ObjectiveSpec) {
        val mode = when (spec.action) {
            ObjectiveAction.CREATE -> WrapperPlayServerScoreboardObjective.ObjectiveMode.CREATE
            ObjectiveAction.UPDATE -> WrapperPlayServerScoreboardObjective.ObjectiveMode.UPDATE
            ObjectiveAction.REMOVE -> WrapperPlayServerScoreboardObjective.ObjectiveMode.REMOVE
        }
        val renderType = when (spec.renderType) {
            ObjectiveRenderType.INTEGER -> WrapperPlayServerScoreboardObjective.RenderType.INTEGER
            ObjectiveRenderType.HEARTS -> WrapperPlayServerScoreboardObjective.RenderType.HEARTS
        }
        send(
            viewer,
            WrapperPlayServerScoreboardObjective(
                spec.name,
                mode,
                spec.displayName,
                renderType,
                mapScoreFormat(spec.numberFormat),
            ),
        )
    }

    override fun displayObjective(viewer: UUID, objective: String, slot: Int) {
        send(viewer, WrapperPlayServerDisplayScoreboard(slot, objective))
    }

    override fun sendScore(viewer: UUID, spec: ScoreSpec) {
        send(
            viewer,
            WrapperPlayServerUpdateScore(
                spec.entry,
                WrapperPlayServerUpdateScore.Action.CREATE_OR_UPDATE_ITEM,
                spec.objective,
                spec.score,
                spec.displayName,
                mapScoreFormat(spec.numberFormat),
            ),
        )
    }

    override fun resetScore(viewer: UUID, objective: String, entry: String) {
        send(viewer, WrapperPlayServerResetScore(entry, objective))
    }

    private fun mapVisibility(v: NameTagVisibility): WrapperPlayServerTeams.NameTagVisibility = when (v) {
        NameTagVisibility.ALWAYS -> WrapperPlayServerTeams.NameTagVisibility.ALWAYS
        NameTagVisibility.HIDE_FOR_OTHER_TEAMS -> WrapperPlayServerTeams.NameTagVisibility.HIDE_FOR_OTHER_TEAMS
        NameTagVisibility.HIDE_FOR_OWN_TEAM -> WrapperPlayServerTeams.NameTagVisibility.HIDE_FOR_OWN_TEAM
        NameTagVisibility.NEVER -> WrapperPlayServerTeams.NameTagVisibility.NEVER
    }

    private fun mapCollision(c: CollisionRule): WrapperPlayServerTeams.CollisionRule = when (c) {
        CollisionRule.ALWAYS -> WrapperPlayServerTeams.CollisionRule.ALWAYS
        CollisionRule.PUSH_OTHER_TEAMS -> WrapperPlayServerTeams.CollisionRule.PUSH_OTHER_TEAMS
        CollisionRule.PUSH_OWN_TEAM -> WrapperPlayServerTeams.CollisionRule.PUSH_OWN_TEAM
        CollisionRule.NEVER -> WrapperPlayServerTeams.CollisionRule.NEVER
    }

    private fun mapScoreFormat(format: ScoreNumberFormat): ScoreFormat? = when (format) {
        ScoreNumberFormat.Default -> null
        ScoreNumberFormat.Blank -> BlankScoreFormat.INSTANCE
        is ScoreNumberFormat.Fixed -> FixedScoreFormat(format.text)
    }
}
