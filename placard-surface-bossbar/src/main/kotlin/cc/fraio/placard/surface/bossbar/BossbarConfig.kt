package cc.fraio.placard.surface.bossbar

import cc.fraio.placard.api.condition.Condition
import cc.fraio.placard.api.surface.SurfaceConfig
import cc.fraio.placard.core.condition.ConditionRegistryImpl
import cc.fraio.placard.core.packet.BossBarFlag
import org.spongepowered.configurate.ConfigurationNode

data class BossbarDefinition(
    val id: String,
    val priority: Int = 0,
    val condition: Condition = Condition { true },
    val text: String = "",
    val progress: String = "1.0",
    val color: String = "PURPLE",
    val overlay: String = "PROGRESS",
    val flags: Set<BossBarFlag> = emptySet(),
)

data class BossbarConfig(
    val bars: List<BossbarDefinition> = emptyList(),
) : SurfaceConfig {
    override val surfaceId: String = "bossbar"

    companion object {
        fun parse(node: ConfigurationNode, conditions: ConditionRegistryImpl): BossbarConfig? {
            if (!node.node("enabled").getBoolean(true)) return null
            val barsNode = node.node("bars")
            if (!barsNode.virtual() && barsNode.isMap) {
                val bars = barsNode.childrenMap().mapNotNull { (k, child) ->
                    if (!child.node("enabled").getBoolean(true)) return@mapNotNull null
                    parseBar(k.toString(), child, conditions)
                }.sortedWith(compareByDescending<BossbarDefinition> { it.priority }.thenBy { it.id })
                return BossbarConfig(bars)
            }
            if (!node.node("text").virtual() || !node.node("title").virtual()) {
                return BossbarConfig(listOf(parseBar("default", node, conditions)))
            }
            return BossbarConfig(emptyList())
        }

        private fun parseBar(
            id: String,
            node: ConfigurationNode,
            conditions: ConditionRegistryImpl,
        ): BossbarDefinition {
            val priority = node.node("priority").getInt(0)
            val condExpr = node.node("condition").getString("true") ?: "true"
            val text = node.node("text").string ?: node.node("title").string ?: ""
            val progress = node.node("progress").string ?: "1.0"
            val color = node.node("color").getString("PURPLE") ?: "PURPLE"
            val overlay = node.node("overlay").string ?: node.node("style").string ?: "PROGRESS"
            val flags = parseFlags(node)
            return BossbarDefinition(
                id = id,
                priority = priority,
                condition = conditions.parse(condExpr),
                text = text,
                progress = progress,
                color = color,
                overlay = overlay,
                flags = flags,
            )
        }

        private fun parseFlags(node: ConfigurationNode): Set<BossBarFlag> {
            val flags = mutableSetOf<BossBarFlag>()
            val listNode = node.node("flags")
            if (!listNode.virtual() && listNode.isList) {
                val raw = listNode.getList(String::class.java, emptyList()) ?: emptyList()
                for (entry in raw) {
                    when (entry.trim().uppercase()) {
                        "DARKEN_SCREEN", "DARKEN_SKY" -> flags += BossBarFlag.DARKEN_SCREEN
                        "PLAY_BOSS_MUSIC", "BOSS_MUSIC" -> flags += BossBarFlag.PLAY_BOSS_MUSIC
                        "CREATE_WORLD_FOG", "CREATE_FOG", "FOG" -> flags += BossBarFlag.CREATE_WORLD_FOG
                    }
                }
            }
            if (node.node("darken-sky").getBoolean(false)) flags += BossBarFlag.DARKEN_SCREEN
            if (node.node("play-boss-music").getBoolean(false)) flags += BossBarFlag.PLAY_BOSS_MUSIC
            if (node.node("create-fog").getBoolean(false)) flags += BossBarFlag.CREATE_WORLD_FOG
            return flags
        }
    }
}
