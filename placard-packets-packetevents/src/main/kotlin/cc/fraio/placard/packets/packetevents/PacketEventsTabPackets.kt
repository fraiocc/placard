package cc.fraio.placard.packets.packetevents

import cc.fraio.placard.core.packet.TabPackets
import cc.fraio.placard.core.packet.TabPlayerUpdate
import com.github.retrooper.packetevents.protocol.player.GameMode
import com.github.retrooper.packetevents.protocol.player.UserProfile
import com.github.retrooper.packetevents.wrapper.PacketWrapper
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfoUpdate
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerListHeaderAndFooter
import net.kyori.adventure.text.Component
import java.util.EnumSet
import java.util.UUID

internal class PacketEventsTabPackets(
    private val send: (UUID, PacketWrapper<*>) -> Unit,
) : TabPackets {
    override fun sendHeaderFooter(viewer: UUID, header: Component, footer: Component) {
        send(viewer, WrapperPlayServerPlayerListHeaderAndFooter(header, footer))
    }

    override fun sendPlayerDisplayName(viewer: UUID, target: UUID, displayName: Component?) {
        val info = WrapperPlayServerPlayerInfoUpdate.PlayerInfo(
            UserProfile(target, null),
            true,
            0,
            GameMode.SURVIVAL,
            displayName,
            null,
        )
        send(
            viewer,
            WrapperPlayServerPlayerInfoUpdate(
                EnumSet.of(WrapperPlayServerPlayerInfoUpdate.Action.UPDATE_DISPLAY_NAME),
                listOf(info),
            ),
        )
    }

    override fun sendPlayerListOrder(viewer: UUID, target: UUID, listOrder: Int) {
        val info = WrapperPlayServerPlayerInfoUpdate.PlayerInfo(
            UserProfile(target, null),
            true,
            0,
            GameMode.SURVIVAL,
            null,
            null,
            listOrder,
        )
        send(
            viewer,
            WrapperPlayServerPlayerInfoUpdate(
                EnumSet.of(WrapperPlayServerPlayerInfoUpdate.Action.UPDATE_LIST_ORDER),
                listOf(info),
            ),
        )
    }

    override fun sendPlayerInfoBatch(viewer: UUID, updates: List<TabPlayerUpdate>) {
        if (updates.isEmpty()) return
        val nameEntries = mutableListOf<WrapperPlayServerPlayerInfoUpdate.PlayerInfo>()
        val orderEntries = mutableListOf<WrapperPlayServerPlayerInfoUpdate.PlayerInfo>()
        val bothEntries = mutableListOf<WrapperPlayServerPlayerInfoUpdate.PlayerInfo>()

        for (u in updates) {
            val info = WrapperPlayServerPlayerInfoUpdate.PlayerInfo(
                UserProfile(u.target, null),
                true,
                0,
                GameMode.SURVIVAL,
                u.displayName,
                null,
                u.listOrder,
            )
            when {
                u.updateDisplayName && u.updateListOrder -> bothEntries += info
                u.updateDisplayName -> nameEntries += info
                u.updateListOrder -> orderEntries += info
            }
        }

        if (bothEntries.isNotEmpty()) {
            send(
                viewer,
                WrapperPlayServerPlayerInfoUpdate(
                    EnumSet.of(
                        WrapperPlayServerPlayerInfoUpdate.Action.UPDATE_DISPLAY_NAME,
                        WrapperPlayServerPlayerInfoUpdate.Action.UPDATE_LIST_ORDER,
                    ),
                    bothEntries,
                ),
            )
        }
        if (nameEntries.isNotEmpty()) {
            send(
                viewer,
                WrapperPlayServerPlayerInfoUpdate(
                    EnumSet.of(WrapperPlayServerPlayerInfoUpdate.Action.UPDATE_DISPLAY_NAME),
                    nameEntries,
                ),
            )
        }
        if (orderEntries.isNotEmpty()) {
            send(
                viewer,
                WrapperPlayServerPlayerInfoUpdate(
                    EnumSet.of(WrapperPlayServerPlayerInfoUpdate.Action.UPDATE_LIST_ORDER),
                    orderEntries,
                ),
            )
        }
    }
}
