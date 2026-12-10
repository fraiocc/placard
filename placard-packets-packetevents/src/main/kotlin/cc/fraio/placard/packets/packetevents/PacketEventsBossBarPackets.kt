package cc.fraio.placard.packets.packetevents

import cc.fraio.placard.core.packet.BossBarColor
import cc.fraio.placard.core.packet.BossBarFlag
import cc.fraio.placard.core.packet.BossBarOverlay
import cc.fraio.placard.core.packet.BossBarPackets
import cc.fraio.placard.core.packet.BossBarSpec
import com.github.retrooper.packetevents.wrapper.PacketWrapper
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerBossBar
import net.kyori.adventure.bossbar.BossBar
import net.kyori.adventure.text.Component
import java.util.EnumSet
import java.util.UUID

internal class PacketEventsBossBarPackets(
    private val send: (UUID, PacketWrapper<*>) -> Unit,
) : BossBarPackets {
    override fun add(viewer: UUID, spec: BossBarSpec) {
        val packet = WrapperPlayServerBossBar(spec.uuid, WrapperPlayServerBossBar.Action.ADD)
        packet.title = spec.title
        packet.health = safeProgress(spec.progress)
        packet.color = mapColor(spec.color)
        packet.overlay = mapOverlay(spec.overlay)
        packet.flags = mapFlags(spec.flags)
        send(viewer, packet)
    }

    override fun remove(viewer: UUID, uuid: UUID) {
        send(viewer, WrapperPlayServerBossBar(uuid, WrapperPlayServerBossBar.Action.REMOVE))
    }

    override fun updateTitle(viewer: UUID, uuid: UUID, title: Component) {
        val packet = WrapperPlayServerBossBar(uuid, WrapperPlayServerBossBar.Action.UPDATE_TITLE)
        packet.title = title
        send(viewer, packet)
    }

    override fun updateProgress(viewer: UUID, uuid: UUID, progress: Float) {
        val packet = WrapperPlayServerBossBar(uuid, WrapperPlayServerBossBar.Action.UPDATE_HEALTH)
        packet.health = safeProgress(progress)
        send(viewer, packet)
    }

    private fun safeProgress(value: Float): Float =
        if (value.isFinite()) value.coerceIn(0f, 1f) else 1f

    override fun updateStyle(viewer: UUID, uuid: UUID, color: BossBarColor, overlay: BossBarOverlay) {
        val packet = WrapperPlayServerBossBar(uuid, WrapperPlayServerBossBar.Action.UPDATE_STYLE)
        packet.color = mapColor(color)
        packet.overlay = mapOverlay(overlay)
        send(viewer, packet)
    }

    override fun updateFlags(viewer: UUID, uuid: UUID, flags: Set<BossBarFlag>) {
        val packet = WrapperPlayServerBossBar(uuid, WrapperPlayServerBossBar.Action.UPDATE_FLAGS)
        packet.flags = mapFlags(flags)
        send(viewer, packet)
    }

    private fun mapColor(color: BossBarColor): BossBar.Color = when (color) {
        BossBarColor.PINK -> BossBar.Color.PINK
        BossBarColor.BLUE -> BossBar.Color.BLUE
        BossBarColor.RED -> BossBar.Color.RED
        BossBarColor.GREEN -> BossBar.Color.GREEN
        BossBarColor.YELLOW -> BossBar.Color.YELLOW
        BossBarColor.PURPLE -> BossBar.Color.PURPLE
        BossBarColor.WHITE -> BossBar.Color.WHITE
    }

    private fun mapOverlay(overlay: BossBarOverlay): BossBar.Overlay = when (overlay) {
        BossBarOverlay.PROGRESS -> BossBar.Overlay.PROGRESS
        BossBarOverlay.NOTCHED_6 -> BossBar.Overlay.NOTCHED_6
        BossBarOverlay.NOTCHED_10 -> BossBar.Overlay.NOTCHED_10
        BossBarOverlay.NOTCHED_12 -> BossBar.Overlay.NOTCHED_12
        BossBarOverlay.NOTCHED_20 -> BossBar.Overlay.NOTCHED_20
    }

    private fun mapFlags(flags: Set<BossBarFlag>): EnumSet<BossBar.Flag> {
        if (flags.isEmpty()) return FLAG_SETS[0]
        var mask = 0
        for (flag in flags) {
            mask = mask or when (flag) {
                BossBarFlag.DARKEN_SCREEN -> 1
                BossBarFlag.PLAY_BOSS_MUSIC -> 2
                BossBarFlag.CREATE_WORLD_FOG -> 4
            }
        }
        return FLAG_SETS[mask]
    }

    private companion object {
        val FLAG_SETS: Array<EnumSet<BossBar.Flag>> = Array(8) { mask ->
            val set = EnumSet.noneOf(BossBar.Flag::class.java)
            if ((mask and 1) != 0) set.add(BossBar.Flag.DARKEN_SCREEN)
            if ((mask and 2) != 0) set.add(BossBar.Flag.PLAY_BOSS_MUSIC)
            if ((mask and 4) != 0) set.add(BossBar.Flag.CREATE_WORLD_FOG)
            set
        }
    }
}
