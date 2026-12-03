package cc.fraio.placard.surface.nametag

import cc.fraio.placard.api.surface.SurfaceConfig
import cc.fraio.placard.core.packet.CollisionRule
import org.spongepowered.configurate.ConfigurationNode

enum class NametagMode {
    DISPLAY,
    TEAM,
}

data class NametagConfig(
    val mode: NametagMode = NametagMode.DISPLAY,
    val lines: List<String> = listOf("<ph:player_name>"),
    val offsetX: Float = 0f,
    val offsetY: Float = 0.25f,
    val offsetZ: Float = 0f,
    val prefix: String = "",
    val suffix: String = "",
    val collision: CollisionRule = CollisionRule.ALWAYS,
    val hideWhenSneaking: Boolean = false,
) : SurfaceConfig {
    override val surfaceId: String = "nametag"

    companion object {
        fun parse(node: ConfigurationNode): NametagConfig? {
            if (!node.node("enabled").getBoolean(true)) return null
            val modeStr = node.node("mode").getString("DISPLAY")?.uppercase() ?: "DISPLAY"
            val mode = runCatching { NametagMode.valueOf(modeStr) }.getOrDefault(NametagMode.DISPLAY)
            val lines = node.node("lines").getList(String::class.java, listOf("<ph:player_name>"))
                ?: listOf("<ph:player_name>")
            val offsetNode = node.node("offset")
            val ox = offsetNode.node("x").getFloat(0f)
            val oy = offsetNode.node("y").getFloat(0.25f)
            val oz = offsetNode.node("z").getFloat(0f)
            val prefix = node.node("prefix").getString("") ?: ""
            val suffix = node.node("suffix").getString("") ?: ""
            val collisionStr = node.node("collision").getString("ALWAYS")?.uppercase() ?: "ALWAYS"
            val collision = runCatching { CollisionRule.valueOf(collisionStr) }.getOrDefault(CollisionRule.ALWAYS)
            val hideSneak = node.node("hide-when-sneaking").getBoolean(false)
            return NametagConfig(
                mode = mode,
                lines = lines,
                offsetX = ox,
                offsetY = oy,
                offsetZ = oz,
                prefix = prefix,
                suffix = suffix,
                collision = collision,
                hideWhenSneaking = hideSneak,
            )
        }
    }
}
