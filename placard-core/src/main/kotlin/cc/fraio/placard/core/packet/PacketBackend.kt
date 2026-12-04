package cc.fraio.placard.core.packet

import net.kyori.adventure.text.Component
import java.util.UUID

interface PacketBackend {
    val entities: EntityPackets
    val scoreboard: ScoreboardPackets
    val tab: TabPackets
    val attributes: AttributePackets
    val bossbars: BossBarPackets

    fun nextEntityId(): Int
    fun registerListener(listener: PacketListener)
    fun unregisterListener(listener: PacketListener)
}

interface EntityPackets {
    fun spawnDisplay(viewer: UUID, spec: DisplayEntitySpec)
    fun spawnInteraction(viewer: UUID, spec: InteractionSpec)
    fun updateMetadata(viewer: UUID, entityId: Int, metadata: List<MetadataEntry>)
    fun destroy(viewer: UUID, entityIds: IntArray)
    fun setPassengers(viewer: UUID, vehicleId: Int, passengerIds: IntArray)
}

interface ScoreboardPackets {
    fun sendTeam(viewer: UUID, spec: TeamSpec)
    fun sendObjective(viewer: UUID, spec: ObjectiveSpec)
    fun displayObjective(viewer: UUID, objective: String, slot: Int = 1)
    fun sendScore(viewer: UUID, spec: ScoreSpec)
    fun resetScore(viewer: UUID, objective: String, entry: String)
}

interface TabPackets {
    fun sendHeaderFooter(viewer: UUID, header: Component, footer: Component)
    fun sendPlayerInfoBatch(viewer: UUID, updates: List<TabPlayerUpdate>)
    fun addFakeEntries(viewer: UUID, entries: List<TabFakeEntry>) {}
    fun removeFakeEntries(viewer: UUID, uuids: List<UUID>) {}
    fun setPlayersListed(viewer: UUID, targets: List<UUID>, listed: Boolean) {}
}

interface AttributePackets {
    fun sendEntityAttribute(viewer: UUID, entityId: Int, attributeKey: String, value: Double)
}

interface BossBarPackets {
    fun add(viewer: UUID, spec: BossBarSpec)
    fun remove(viewer: UUID, uuid: UUID)
    fun updateTitle(viewer: UUID, uuid: UUID, title: Component)
    fun updateProgress(viewer: UUID, uuid: UUID, progress: Float)
    fun updateStyle(viewer: UUID, uuid: UUID, color: BossBarColor, overlay: BossBarOverlay)
    fun updateFlags(viewer: UUID, uuid: UUID, flags: Set<BossBarFlag>)
}
