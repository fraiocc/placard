package cc.fraio.placard.packets.packetevents

import cc.fraio.placard.core.packet.TabFakeEntry
import cc.fraio.placard.core.packet.TabPackets
import cc.fraio.placard.core.packet.TabPlayerUpdate
import com.github.retrooper.packetevents.protocol.player.GameMode
import com.github.retrooper.packetevents.protocol.player.TextureProperty
import com.github.retrooper.packetevents.protocol.player.UserProfile
import com.github.retrooper.packetevents.wrapper.PacketWrapper
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfoRemove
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

    override fun sendPlayerInfoBatch(viewer: UUID, updates: List<TabPlayerUpdate>) {
        if (updates.isEmpty()) return
        val grouped = HashMap<Int, MutableList<WrapperPlayServerPlayerInfoUpdate.PlayerInfo>>(4)

        for (u in updates) {
            var mask = 0
            if (u.updateDisplayName) mask = mask or 1
            if (u.updateListOrder) mask = mask or 2
            if (u.updateLatency) mask = mask or 4
            if (mask == 0) continue

            val info = WrapperPlayServerPlayerInfoUpdate.PlayerInfo(
                UserProfile(u.target, null),
                true,
                u.latency,
                GameMode.SURVIVAL,
                u.displayName,
                null,
                u.listOrder,
            )
            grouped.computeIfAbsent(mask) { mutableListOf() } += info
        }

        for ((mask, list) in grouped) {
            val actions = EnumSet.noneOf(WrapperPlayServerPlayerInfoUpdate.Action::class.java)
            if ((mask and 1) != 0) actions += WrapperPlayServerPlayerInfoUpdate.Action.UPDATE_DISPLAY_NAME
            if ((mask and 2) != 0) actions += WrapperPlayServerPlayerInfoUpdate.Action.UPDATE_LIST_ORDER
            if ((mask and 4) != 0) actions += WrapperPlayServerPlayerInfoUpdate.Action.UPDATE_LATENCY
            send(viewer, WrapperPlayServerPlayerInfoUpdate(actions, list))
        }
    }

    override fun addFakeEntries(viewer: UUID, entries: List<TabFakeEntry>) {
        if (entries.isEmpty()) return
        val infos = ArrayList<WrapperPlayServerPlayerInfoUpdate.PlayerInfo>(entries.size)
        for (entry in entries) {
            val props = if (!entry.textureValue.isNullOrBlank()) {
                mutableListOf(TextureProperty("textures", entry.textureValue, entry.textureSignature))
            } else {
                mutableListOf()
            }
            val profile = UserProfile(entry.uuid, entry.name, props)
            infos += WrapperPlayServerPlayerInfoUpdate.PlayerInfo(
                profile,
                true,
                entry.latency,
                GameMode.SURVIVAL,
                entry.displayName,
                null,
                entry.listOrder,
            )
        }
        send(
            viewer,
            WrapperPlayServerPlayerInfoUpdate(
                EnumSet.of(
                    WrapperPlayServerPlayerInfoUpdate.Action.ADD_PLAYER,
                    WrapperPlayServerPlayerInfoUpdate.Action.UPDATE_LISTED,
                    WrapperPlayServerPlayerInfoUpdate.Action.UPDATE_LATENCY,
                    WrapperPlayServerPlayerInfoUpdate.Action.UPDATE_DISPLAY_NAME,
                    WrapperPlayServerPlayerInfoUpdate.Action.UPDATE_LIST_ORDER,
                ),
                infos,
            ),
        )
    }

    override fun removeFakeEntries(viewer: UUID, uuids: List<UUID>) {
        if (uuids.isEmpty()) return
        send(viewer, WrapperPlayServerPlayerInfoRemove(uuids))
    }

    override fun setPlayersListed(viewer: UUID, targets: List<UUID>, listed: Boolean) {
        if (targets.isEmpty()) return
        val infos = ArrayList<WrapperPlayServerPlayerInfoUpdate.PlayerInfo>(targets.size)
        for (target in targets) {
            infos += WrapperPlayServerPlayerInfoUpdate.PlayerInfo(
                UserProfile(target, null),
                listed,
                0,
                GameMode.SURVIVAL,
                null,
                null,
            )
        }
        send(
            viewer,
            WrapperPlayServerPlayerInfoUpdate(
                EnumSet.of(WrapperPlayServerPlayerInfoUpdate.Action.UPDATE_LISTED),
                infos,
            ),
        )
    }
}
