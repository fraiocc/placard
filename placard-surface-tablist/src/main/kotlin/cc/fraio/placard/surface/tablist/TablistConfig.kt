package cc.fraio.placard.surface.tablist

import cc.fraio.placard.api.condition.Condition
import cc.fraio.placard.api.surface.SurfaceConfig
import cc.fraio.placard.api.text.Template
import cc.fraio.placard.core.condition.ConditionRegistryImpl
import cc.fraio.placard.core.packet.ObjectiveRenderType
import cc.fraio.placard.core.text.TemplateEngine
import org.spongepowered.configurate.ConfigurationNode

enum class TabSortMode {
    NONE,
    ALPHABETICAL,
    PROFILE_PRIORITY,
    GROUP_WEIGHT,
    PLACEHOLDER,
}

data class TabObjectiveConfig(
    val condition: Condition = Condition { true },
    val value: String = "<ph:ping>",
    val numberFormat: String = "default",
    val renderType: ObjectiveRenderType = ObjectiveRenderType.INTEGER,
) {
    companion object {
        fun parse(node: ConfigurationNode, conditions: ConditionRegistryImpl? = null): TabObjectiveConfig? {
            if (node.virtual() || !node.node("enabled").getBoolean(true)) return null
            val condExpr = node.node("condition").getString("true") ?: "true"
            val value = node.node("value").string ?: node.node("number").string ?: "<ph:ping>"
            val fancyValue = node.node("fancy-value").string?.trim()
                ?: node.node("fancy-display").string?.trim()
                ?: ""
            val rawFormat = node.node("number-format").string?.trim().orEmpty()
            val numberFormat = when {
                rawFormat.isNotEmpty() -> rawFormat
                fancyValue.isNotEmpty() -> "fixed:$fancyValue"
                else -> "default"
            }
            val renderStr = node.node("render-type").getString("INTEGER") ?: "INTEGER"
            val renderType = ObjectiveRenderType.entries.firstOrNull {
                it.name.equals(renderStr.trim(), ignoreCase = true)
            } ?: ObjectiveRenderType.INTEGER
            val condition = conditions?.parse(condExpr) ?: Condition { true }
            return TabObjectiveConfig(
                condition = condition,
                value = value,
                numberFormat = numberFormat,
                renderType = renderType,
            )
        }
    }
}

data class TablistConfig(
    val header: List<String> = emptyList(),
    val footer: List<String> = emptyList(),
    val playerFormat: String = "",
    val sortMode: TabSortMode = TabSortMode.NONE,
    val sortPlaceholder: String = "",
    val objective: TabObjectiveConfig? = null,
    val layouts: List<TabLayoutConfig> = emptyList(),
) : SurfaceConfig {
    override val surfaceId: String = "tablist"
    val hasPlayerFormat: Boolean get() = playerFormat.isNotBlank()

    @Volatile
    private var compiledTemplates: CompiledHeaderFooter? = null

    internal fun compiledHeaderFooter(templates: TemplateEngine): CompiledHeaderFooter {
        val current = compiledTemplates
        if (current != null && current.engine === templates) return current
        val created = CompiledHeaderFooter(
            engine = templates,
            header = Array(header.size) { templates.compile(header[it]) },
            footer = Array(footer.size) { templates.compile(footer[it]) },
        )
        compiledTemplates = created
        return created
    }

    internal class CompiledHeaderFooter(
        val engine: TemplateEngine,
        val header: Array<Template>,
        val footer: Array<Template>,
    )

    companion object {
        fun parse(node: ConfigurationNode, conditions: ConditionRegistryImpl? = null): TablistConfig? {
            if (!node.node("enabled").getBoolean(true)) return null
            val header = node.node("header").getList(String::class.java, emptyList()) ?: emptyList()
            val footer = node.node("footer").getList(String::class.java, emptyList()) ?: emptyList()
            val format = node.node("player-format").getString("") ?: ""
            val sortStr = node.node("sort-mode").getString("NONE") ?: "NONE"
            val sortMode = TabSortMode.entries.firstOrNull { it.name.equals(sortStr, ignoreCase = true) } ?: TabSortMode.NONE
            val sortPh = node.node("sort-placeholder").getString("") ?: ""
            val objective = TabObjectiveConfig.parse(node.node("objective"), conditions)
            val layouts = TabLayoutConfig.parseAll(node.node("layouts"), conditions)
            return TablistConfig(header, footer, format, sortMode, sortPh, objective, layouts)
        }
    }
}
