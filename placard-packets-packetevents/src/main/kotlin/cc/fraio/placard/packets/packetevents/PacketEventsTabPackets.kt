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
import java.util.Collections
import java.util.EnumSet
import java.util.UUID

internal class PacketEventsTabPackets(
    private val send: (UUID, PacketWrapper<*>) -> Unit,
    private val supportsListOrder: (UUID) -> Boolean = { true },
) : TabPackets {
    override fun sendHeaderFooter(viewer: UUID, header: Component, footer: Component) {
        send(viewer, WrapperPlayServerPlayerListHeaderAndFooter(header, footer))
    }

    override fun sendPlayerInfoBatch(viewer: UUID, updates: List<TabPlayerUpdate>) {
        if (updates.isEmpty()) return
        val allowOrder = supportsListOrder(viewer)

        var singleMask = -1
        for (i in updates.indices) {
            val m = actionMask(updates[i], allowOrder)
            if (m == 0) continue
            if (singleMask == -1) {
                singleMask = m
            } else if (singleMask != m) {
                singleMask = -2
                break
            }
        }
        if (singleMask == -1) return

        if (singleMask > 0) {
            val list = ArrayList<WrapperPlayServerPlayerInfoUpdate.PlayerInfo>(updates.size)
            for (i in updates.indices) {
                val u = updates[i]
                if (actionMask(u, allowOrder) == 0) continue
                list += toPlayerInfo(u)
            }
            send(viewer, WrapperPlayServerPlayerInfoUpdate(ACTION_SETS[singleMask], list))
            return
        }

        val buckets = arrayOfNulls<ArrayList<WrapperPlayServerPlayerInfoUpdate.PlayerInfo>>(8)
        for (i in updates.indices) {
            val u = updates[i]
            val mask = actionMask(u, allowOrder)
            if (mask == 0) continue
            val bucket = buckets[mask] ?: ArrayList<WrapperPlayServerPlayerInfoUpdate.PlayerInfo>().also { buckets[mask] = it }
            bucket += toPlayerInfo(u)
        }
        for (mask in 1..7) {
            val list = buckets[mask] ?: continue
            send(viewer, WrapperPlayServerPlayerInfoUpdate(ACTION_SETS[mask], list))
        }
    }

    private fun actionMask(u: TabPlayerUpdate, allowOrder: Boolean): Int {
        var mask = 0
        if (u.updateDisplayName) mask = mask or 1
        if (allowOrder && u.updateListOrder) mask = mask or 2
        if (u.updateLatency) mask = mask or 4
        return mask
    }

    private fun toPlayerInfo(u: TabPlayerUpdate): WrapperPlayServerPlayerInfoUpdate.PlayerInfo =
        WrapperPlayServerPlayerInfoUpdate.PlayerInfo(
            UserProfile(u.target, null),
            true,
            u.latency,
            GameMode.SURVIVAL,
            u.displayName,
            null,
            u.listOrder,
        )

    override fun addFakeEntries(viewer: UUID, entries: List<TabFakeEntry>) {
        if (entries.isEmpty()) return
        val infos = ArrayList<WrapperPlayServerPlayerInfoUpdate.PlayerInfo>(entries.size)
        for (entry in entries) {
            val props = if (!entry.textureValue.isNullOrBlank()) {
                Collections.singletonList(TextureProperty("textures", entry.textureValue, entry.textureSignature))
            } else {
                Collections.emptyList()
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
        val actions = if (supportsListOrder(viewer)) ADD_FAKE_ACTIONS else ADD_FAKE_ACTIONS_LEGACY
        send(
            viewer,
            WrapperPlayServerPlayerInfoUpdate(actions, infos),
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
        send(viewer, WrapperPlayServerPlayerInfoUpdate(LISTED_ACTIONS, infos))
    }

    private companion object {
        val ACTION_SETS: Array<EnumSet<WrapperPlayServerPlayerInfoUpdate.Action>> = Array(8) { mask ->
            val set = EnumSet.noneOf(WrapperPlayServerPlayerInfoUpdate.Action::class.java)
            if ((mask and 1) != 0) set.add(WrapperPlayServerPlayerInfoUpdate.Action.UPDATE_DISPLAY_NAME)
            if ((mask and 2) != 0) set.add(WrapperPlayServerPlayerInfoUpdate.Action.UPDATE_LIST_ORDER)
            if ((mask and 4) != 0) set.add(WrapperPlayServerPlayerInfoUpdate.Action.UPDATE_LATENCY)
            set
        }
        val ADD_FAKE_ACTIONS: EnumSet<WrapperPlayServerPlayerInfoUpdate.Action> = EnumSet.of(
            WrapperPlayServerPlayerInfoUpdate.Action.ADD_PLAYER,
            WrapperPlayServerPlayerInfoUpdate.Action.UPDATE_LISTED,
            WrapperPlayServerPlayerInfoUpdate.Action.UPDATE_LATENCY,
            WrapperPlayServerPlayerInfoUpdate.Action.UPDATE_DISPLAY_NAME,
            WrapperPlayServerPlayerInfoUpdate.Action.UPDATE_LIST_ORDER,
        )
        val ADD_FAKE_ACTIONS_LEGACY: EnumSet<WrapperPlayServerPlayerInfoUpdate.Action> = EnumSet.of(
            WrapperPlayServerPlayerInfoUpdate.Action.ADD_PLAYER,
            WrapperPlayServerPlayerInfoUpdate.Action.UPDATE_LISTED,
            WrapperPlayServerPlayerInfoUpdate.Action.UPDATE_LATENCY,
            WrapperPlayServerPlayerInfoUpdate.Action.UPDATE_DISPLAY_NAME,
        )
        val LISTED_ACTIONS: EnumSet<WrapperPlayServerPlayerInfoUpdate.Action> = EnumSet.of(
            WrapperPlayServerPlayerInfoUpdate.Action.UPDATE_LISTED,
        )
    }
}
