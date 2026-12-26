package cc.fraio.placard.surface.nametag

import cc.fraio.placard.api.surface.SurfaceConfig
import cc.fraio.placard.api.text.Template
import cc.fraio.placard.core.packet.CollisionRule
import cc.fraio.placard.core.text.TemplateEngine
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

    @Volatile
    private var compiledTemplates: CompiledTemplates? = null

    internal fun compiled(templates: TemplateEngine, generation: Long = 0L): CompiledTemplates {
        val current = compiledTemplates
        if (current != null && current.engine === templates && current.generation == generation) {
            return current
        }
        val lineTemplates = Array(lines.size) { templates.compile(lines[it]) }
        val prefixTemplate = templates.compile(prefix)
        val suffixTemplate = templates.compile(suffix)
        val created = CompiledTemplates(
            engine = templates,
            generation = generation,
            lines = lineTemplates,
            prefix = prefixTemplate,
            suffix = suffixTemplate,
            allLinesStatic = lineTemplates.all { it.isStatic },
            teamStatic = prefixTemplate.isStatic && suffixTemplate.isStatic,
        )
        compiledTemplates = created
        return created
    }

    internal class CompiledTemplates(
        val engine: TemplateEngine,
        val generation: Long,
        val lines: Array<Template>,
        val prefix: Template,
        val suffix: Template,
        val allLinesStatic: Boolean,
        val teamStatic: Boolean,
    )

    companion object {
        fun parse(node: ConfigurationNode): NametagConfig? {
            if (!node.node("enabled").getBoolean(true)) return null
            val modeStr = node.node("mode").getString("DISPLAY") ?: "DISPLAY"
            val mode = NametagMode.entries.firstOrNull { it.name.equals(modeStr, ignoreCase = true) } ?: NametagMode.DISPLAY
            val lines = node.node("lines").getList(String::class.java, listOf("<ph:player_name>"))
                ?: listOf("<ph:player_name>")
            val offsetNode = node.node("offset")
            val ox = offsetNode.node("x").getFloat(0f).let { if (it.isFinite()) it else 0f }
            val oy = offsetNode.node("y").getFloat(0.25f).let { if (it.isFinite()) it else 0.25f }
            val oz = offsetNode.node("z").getFloat(0f).let { if (it.isFinite()) it else 0f }
            val prefix = node.node("prefix").getString("") ?: ""
            val suffix = node.node("suffix").getString("") ?: ""
            val collisionStr = node.node("collision").getString("ALWAYS") ?: "ALWAYS"
            val collision = CollisionRule.entries.firstOrNull { it.name.equals(collisionStr, ignoreCase = true) } ?: CollisionRule.ALWAYS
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
