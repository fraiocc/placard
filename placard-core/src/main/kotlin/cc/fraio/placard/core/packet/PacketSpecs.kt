package cc.fraio.placard.core.packet

import net.kyori.adventure.text.Component
import java.util.UUID

enum class DisplayKind {
    TEXT,
    ITEM,
    BLOCK,
}

data class DisplayEntitySpec(
    val entityId: Int,
    val uuid: UUID,
    val kind: DisplayKind,
    val x: Double,
    val y: Double,
    val z: Double,
    val yaw: Float = 0f,
    val pitch: Float = 0f,
    val metadata: List<MetadataEntry> = emptyList(),
)

data class InteractionSpec(
    val entityId: Int,
    val uuid: UUID,
    val x: Double,
    val y: Double,
    val z: Double,
    val width: Float,
    val height: Float,
    val responsive: Boolean = true,
)

sealed interface MetadataEntry {
    val index: Int

    data class ByteVal(override val index: Int, val value: Byte) : MetadataEntry
    data class IntVal(override val index: Int, val value: Int) : MetadataEntry
    data class FloatVal(override val index: Int, val value: Float) : MetadataEntry
    data class ComponentVal(override val index: Int, val value: Component) : MetadataEntry
    data class Vector3Val(override val index: Int, val x: Float, val y: Float, val z: Float) : MetadataEntry
    data class QuaternionVal(override val index: Int, val x: Float, val y: Float, val z: Float, val w: Float) : MetadataEntry
    data class ItemVal(override val index: Int, val itemKey: String) : MetadataEntry
    data class BlockStateVal(override val index: Int, val blockKey: String) : MetadataEntry
}

enum class TeamAction {
    CREATE,
    UPDATE,
    REMOVE,
    ADD_ENTITIES,
    REMOVE_ENTITIES,
}

enum class NameTagVisibility {
    ALWAYS,
    HIDE_FOR_OTHER_TEAMS,
    HIDE_FOR_OWN_TEAM,
    NEVER,
}

enum class CollisionRule {
    ALWAYS,
    PUSH_OTHER_TEAMS,
    PUSH_OWN_TEAM,
    NEVER,
}

data class TeamSpec(
    val name: String,
    val action: TeamAction,
    val displayName: Component? = null,
    val prefix: Component? = null,
    val suffix: Component? = null,
    val visibility: NameTagVisibility = NameTagVisibility.ALWAYS,
    val collision: CollisionRule = CollisionRule.ALWAYS,
    val entries: List<String> = emptyList(),
)

enum class ObjectiveAction {
    CREATE,
    UPDATE,
    REMOVE,
}

enum class ObjectiveRenderType {
    INTEGER,
    HEARTS,
}

data class ObjectiveSpec(
    val name: String,
    val action: ObjectiveAction,
    val displayName: Component,
    val numberFormat: ScoreNumberFormat = ScoreNumberFormat.Default,
    val renderType: ObjectiveRenderType = ObjectiveRenderType.INTEGER,
)

sealed interface ScoreNumberFormat {
    data object Default : ScoreNumberFormat
    data object Blank : ScoreNumberFormat
    data class Fixed(val text: Component) : ScoreNumberFormat
}

data class ScoreSpec(
    val objective: String,
    val entry: String,
    val score: Int,
    val displayName: Component? = null,
    val numberFormat: ScoreNumberFormat = ScoreNumberFormat.Default,
)

data class TabPlayerUpdate(
    val target: UUID,
    val displayName: Component? = null,
    val updateDisplayName: Boolean = false,
    val listOrder: Int = 0,
    val updateListOrder: Boolean = false,
    val latency: Int = 0,
    val updateLatency: Boolean = false,
)

data class TabFakeEntry(
    val uuid: UUID,
    val name: String,
    val displayName: Component,
    val latency: Int = 0,
    val listOrder: Int = 0,
    val textureValue: String? = null,
    val textureSignature: String? = null,
)

enum class BossBarColor {
    PINK,
    BLUE,
    RED,
    GREEN,
    YELLOW,
    PURPLE,
    WHITE,
}

enum class BossBarOverlay {
    PROGRESS,
    NOTCHED_6,
    NOTCHED_10,
    NOTCHED_12,
    NOTCHED_20,
}

enum class BossBarFlag {
    DARKEN_SCREEN,
    PLAY_BOSS_MUSIC,
    CREATE_WORLD_FOG,
}

data class BossBarSpec(
    val uuid: UUID,
    val title: Component,
    val progress: Float,
    val color: BossBarColor,
    val overlay: BossBarOverlay,
    val flags: Set<BossBarFlag> = emptySet(),
)

interface PacketListener {
    fun onEntitySpawn(viewer: UUID, entityId: Int, entityUuid: UUID) {}
    fun onEntitiesDestroy(viewer: UUID, entityIds: IntArray) {}
    fun onPassengersSet(viewer: UUID, vehicleId: Int, passengerIds: IntArray) {}
    fun onInteractEntity(viewer: UUID, entityId: Int) {}
    fun onExternalScoreboardConflict(viewer: UUID, pluginHint: String?) {}
    fun onExternalBelowNameConflict(viewer: UUID, pluginHint: String?) {}
    fun onExternalPlayerListObjectiveConflict(viewer: UUID, pluginHint: String?) {}
    fun onPlayerInfoAdded(viewer: UUID, targets: List<UUID>) {}
}
