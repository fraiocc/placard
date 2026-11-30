package cc.fraio.placard.packets.packetevents

import cc.fraio.placard.core.packet.AttributePackets
import com.github.retrooper.packetevents.protocol.attribute.Attributes
import com.github.retrooper.packetevents.wrapper.PacketWrapper
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateAttributes
import java.util.UUID

internal class PacketEventsAttributePackets(
    private val send: (UUID, PacketWrapper<*>) -> Unit,
) : AttributePackets {
    override fun sendEntityAttribute(viewer: UUID, entityId: Int, attributeKey: String, value: Double) {
        val attr = Attributes.getByName(attributeKey) ?: return
        val prop = WrapperPlayServerUpdateAttributes.Property(attr, value, emptyList())
        send(viewer, WrapperPlayServerUpdateAttributes(entityId, listOf(prop)))
    }
}
