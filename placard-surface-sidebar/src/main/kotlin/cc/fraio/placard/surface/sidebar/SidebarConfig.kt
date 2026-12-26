package cc.fraio.placard.surface.sidebar

import cc.fraio.placard.api.condition.Condition
import cc.fraio.placard.api.surface.SurfaceConfig
import cc.fraio.placard.core.condition.ConditionRegistryImpl
import org.spongepowered.configurate.ConfigurationNode

data class SidebarBoard(
    val id: String,
    val priority: Int = 0,
    val condition: Condition = Condition { true },
    val title: String = "<bold><aqua>Placard</aqua></bold>",
    val lines: List<String> = emptyList(),
    val numberFormat: String = "blank",
)

data class SidebarConfig(
    val boards: List<SidebarBoard> = emptyList(),
) : SurfaceConfig {
    override val surfaceId: String = "sidebar"

    companion object {
        fun parse(node: ConfigurationNode, conditions: ConditionRegistryImpl): SidebarConfig? {
            if (!node.node("enabled").getBoolean(true)) return null
            val boardsNode = node.node("boards")
            if (!boardsNode.virtual() && boardsNode.isMap) {
                val boards = boardsNode.childrenMap().mapNotNull { (k, child) ->
                    if (!child.node("enabled").getBoolean(true)) return@mapNotNull null
                    parseBoard(k.toString(), child, conditions)
                }.sortedWith(compareByDescending<SidebarBoard> { it.priority }.thenBy { it.id })
                return SidebarConfig(boards)
            }
            if (!node.node("title").virtual() || !node.node("lines").virtual()) {
                val single = parseBoard("default", node, conditions)
                return SidebarConfig(listOf(single))
            }
            return SidebarConfig(emptyList())
        }

        private fun parseBoard(
            id: String,
            node: ConfigurationNode,
            conditions: ConditionRegistryImpl,
        ): SidebarBoard {
            val priority = node.node("priority").getInt(0)
            val condExpr = node.node("condition").getString("true") ?: "true"
            val title = node.node("title").getString("<bold><aqua>Placard</aqua></bold>") ?: ""
            val lines = node.node("lines").getList(String::class.java, emptyList()) ?: emptyList()
            val numberFormat = node.node("number-format").getString("blank") ?: "blank"
            return SidebarBoard(
                id = id,
                priority = priority,
                condition = conditions.parse(condExpr),
                title = title,
                lines = lines,
                numberFormat = numberFormat,
            )
        }
    }
}
