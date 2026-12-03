package cc.fraio.placard.surface.tablist

import cc.fraio.placard.api.surface.SurfaceConfig
import org.spongepowered.configurate.ConfigurationNode

enum class TabSortMode {
    NONE,
    ALPHABETICAL,
    PROFILE_PRIORITY,
    PLACEHOLDER,
}

data class TablistConfig(
    val header: List<String> = emptyList(),
    val footer: List<String> = emptyList(),
    val playerFormat: String = "<ph:player_name>",
    val sortMode: TabSortMode = TabSortMode.NONE,
    val sortPlaceholder: String = "",
) : SurfaceConfig {
    override val surfaceId: String = "tablist"

    companion object {
        fun parse(node: ConfigurationNode): TablistConfig? {
            if (!node.node("enabled").getBoolean(true)) return null
            val header = node.node("header").getList(String::class.java, emptyList()) ?: emptyList()
            val footer = node.node("footer").getList(String::class.java, emptyList()) ?: emptyList()
            val format = node.node("player-format").getString("<ph:player_name>") ?: "<ph:player_name>"
            val sortStr = node.node("sort-mode").getString("NONE") ?: "NONE"
            val sortMode = TabSortMode.entries.firstOrNull { it.name.equals(sortStr, ignoreCase = true) } ?: TabSortMode.NONE
            val sortPh = node.node("sort-placeholder").getString("") ?: ""
            return TablistConfig(header, footer, format, sortMode, sortPh)
        }
    }
}
