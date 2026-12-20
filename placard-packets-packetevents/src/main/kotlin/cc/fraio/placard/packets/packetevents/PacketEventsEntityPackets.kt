package cc.fraio.placard.packets.packetevents

import cc.fraio.placard.core.packet.DisplayEntitySpec
import cc.fraio.placard.core.packet.DisplayKind
import cc.fraio.placard.core.packet.EntityPackets
import cc.fraio.placard.core.packet.InteractionSpec
import cc.fraio.placard.core.packet.MetadataEntry
import com.github.retrooper.packetevents.protocol.entity.data.EntityData
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes
import com.github.retrooper.packetevents.protocol.item.ItemStack
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes
import com.github.retrooper.packetevents.protocol.world.states.type.StateTypes
import com.github.retrooper.packetevents.util.Quaternion4f
import com.github.retrooper.packetevents.util.Vector3d
import com.github.retrooper.packetevents.util.Vector3f
import com.github.retrooper.packetevents.wrapper.PacketWrapper
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetPassengers
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity
import java.util.Collections
import java.util.Optional
import java.util.UUID

internal class PacketEventsEntityPackets(
    private val send: (UUID, PacketWrapper<*>) -> Unit,
    private val clientVersionLookup: (UUID) -> com.github.retrooper.packetevents.protocol.player.ClientVersion? = { null },
) : EntityPackets {
    override fun spawnDisplay(viewer: UUID, spec: DisplayEntitySpec) {
        val type = when (spec.kind) {
            DisplayKind.TEXT -> EntityTypes.TEXT_DISPLAY
            DisplayKind.ITEM -> EntityTypes.ITEM_DISPLAY
            DisplayKind.BLOCK -> EntityTypes.BLOCK_DISPLAY
        }
        val spawn = WrapperPlayServerSpawnEntity(
            spec.entityId,
            Optional.of(spec.uuid),
            type,
            Vector3d(spec.x, spec.y, spec.z),
            spec.pitch,
            spec.yaw,
            spec.yaw,
            0,
            ZERO_VELOCITY,
        )
        send(viewer, spawn)
        if (spec.metadata.isNotEmpty()) {
            updateMetadata(viewer, spec.entityId, spec.metadata)
        }
    }

    override fun spawnInteraction(viewer: UUID, spec: InteractionSpec) {
        val spawn = WrapperPlayServerSpawnEntity(
            spec.entityId,
            Optional.of(spec.uuid),
            EntityTypes.INTERACTION,
            Vector3d(spec.x, spec.y, spec.z),
            0f,
            0f,
            0f,
            0,
            Optional.empty(),
        )
        send(viewer, spawn)
        val meta = listOf(
            EntityData(8, EntityDataTypes.FLOAT, spec.width),
            EntityData(9, EntityDataTypes.FLOAT, spec.height),
            EntityData(10, EntityDataTypes.BOOLEAN, spec.responsive),
        )
        send(viewer, WrapperPlayServerEntityMetadata(spec.entityId, meta))
    }

    override fun updateMetadata(viewer: UUID, entityId: Int, metadata: List<MetadataEntry>) {
        if (metadata.isEmpty()) return
        var needsVersion = false
        for (i in metadata.indices) {
            if (metadata[i] is MetadataEntry.BlockStateVal) {
                needsVersion = true
                break
            }
        }
        val clientVersion = if (needsVersion) clientVersionLookup(viewer) else null
        val data = if (metadata.size == 1) {
            Collections.singletonList(toEntityData(metadata[0], clientVersion))
        } else {
            val list = ArrayList<EntityData<*>>(metadata.size)
            for (i in metadata.indices) {
                list.add(toEntityData(metadata[i], clientVersion))
            }
            list
        }
        send(viewer, WrapperPlayServerEntityMetadata(entityId, data))
    }

    private fun toEntityData(
        entry: MetadataEntry,
        clientVersion: com.github.retrooper.packetevents.protocol.player.ClientVersion?,
    ): EntityData<*> = when (entry) {
        is MetadataEntry.ByteVal -> EntityData(entry.index, EntityDataTypes.BYTE, entry.value)
        is MetadataEntry.IntVal -> EntityData(entry.index, EntityDataTypes.INT, entry.value)
        is MetadataEntry.FloatVal -> EntityData(entry.index, EntityDataTypes.FLOAT, entry.value)
        is MetadataEntry.ComponentVal -> EntityData(entry.index, EntityDataTypes.ADV_COMPONENT, entry.value)
        is MetadataEntry.Vector3Val -> EntityData(
            entry.index,
            EntityDataTypes.VECTOR3F,
            Vector3f(entry.x, entry.y, entry.z),
        )
        is MetadataEntry.QuaternionVal -> EntityData(
            entry.index,
            EntityDataTypes.QUATERNION,
            Quaternion4f(entry.x, entry.y, entry.z, entry.w),
        )
        is MetadataEntry.ItemVal -> {
            val normalized = normalizeKey(entry.itemKey)
            val itemType = ItemTypes.getByName(normalized) ?: ItemTypes.STONE
            EntityData(entry.index, EntityDataTypes.ITEMSTACK, ItemStack.builder().type(itemType).build())
        }
        is MetadataEntry.BlockStateVal -> {
            val normalized = normalizeKey(entry.blockKey)
            val stateType = StateTypes.getByName(normalized) ?: StateTypes.STONE
            val globalId = if (clientVersion != null) {
                stateType.createBlockState(clientVersion).globalId
            } else {
                stateType.createBlockState().globalId
            }
            EntityData(entry.index, EntityDataTypes.BLOCK_STATE, globalId)
        }
    }

    private fun normalizeKey(raw: String): String {
        val trimmed = raw.trim().lowercase()
        return if (':' in trimmed) trimmed else "minecraft:$trimmed"
    }

    override fun destroy(viewer: UUID, entityIds: IntArray) {
        if (entityIds.isEmpty()) return
        send(viewer, WrapperPlayServerDestroyEntities(*entityIds))
    }

    override fun setPassengers(viewer: UUID, vehicleId: Int, passengerIds: IntArray) {
        send(viewer, WrapperPlayServerSetPassengers(vehicleId, passengerIds))
    }

    private companion object {
        val ZERO_VELOCITY: Optional<Vector3d> = Optional.of(Vector3d.zero())
    }
}
