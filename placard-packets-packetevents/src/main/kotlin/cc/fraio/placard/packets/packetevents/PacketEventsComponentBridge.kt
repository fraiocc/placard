package cc.fraio.placard.packets.packetevents

import cc.fraio.placard.core.packet.ComponentBridge
import com.github.retrooper.packetevents.protocol.nbt.NBT
import com.github.retrooper.packetevents.protocol.player.ClientVersion
import com.github.retrooper.packetevents.util.adventure.AdventureNBTSerializer
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer

class PacketEventsComponentBridge(
    clientVersion: ClientVersion = ClientVersion.V_1_21_11,
) : ComponentBridge<NBT> {
    private val nbtSerializer = AdventureNBTSerializer(clientVersion, false)

    @Suppress("DEPRECATION")
    override fun toBackend(component: Component): NBT =
        nbtSerializer.serialize(component)

    @Suppress("DEPRECATION")
    fun fromBackend(nbt: NBT): Component =
        nbtSerializer.deserialize(nbt)

    override fun toJson(component: Component): String =
        GsonComponentSerializer.gson().serialize(component)
}
