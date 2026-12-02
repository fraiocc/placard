package cc.fraio.placard.surface.belowname

import cc.fraio.placard.api.condition.Condition
import cc.fraio.placard.api.surface.SurfaceConfig
import cc.fraio.placard.core.condition.ConditionRegistryImpl
import org.spongepowered.configurate.ConfigurationNode

data class BelownameConfig(
    val condition: Condition = Condition { true },
    val number: String = "<ph:health>",
    val text: String = "<red>HP</red>",
    val numberFormat: String = "default",
) : SurfaceConfig {
    override val surfaceId: String = "belowname"

    companion object {
        fun parse(node: ConfigurationNode, conditions: ConditionRegistryImpl): BelownameConfig? {
            if (!node.node("enabled").getBoolean(true)) return null
            val condExpr = node.node("condition").getString("true") ?: "true"
            val number = node.node("number").string ?: "<ph:health>"
            val text = node.node("text").string ?: node.node("title").string ?: "<red>HP</red>"
            val fancyDisplay = node.node("fancy-display").string?.trim().orEmpty()
            val rawFormat = node.node("number-format").string?.trim().orEmpty()
            val numberFormat = when {
                rawFormat.isNotEmpty() -> rawFormat
                fancyDisplay.isNotEmpty() -> "fixed:$fancyDisplay"
                else -> "default"
            }
            return BelownameConfig(
                condition = conditions.parse(condExpr),
                number = number,
                text = text,
                numberFormat = numberFormat,
            )
        }
    }
}
