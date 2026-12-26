package cc.fraio.placard.surface.tablist

import cc.fraio.placard.api.text.Template
import cc.fraio.placard.core.text.SkinProfile
import cc.fraio.placard.core.text.TemplateEngine

internal class CompiledFixedSlot(
    val visualIndex: Int,
    val template: Template,
    val ping: Int,
    val skinSpec: String?,
    val staticSkin: SkinProfile?,
)

internal class CompiledGroup(
    val config: LayoutGroupConfig,
    val visualSlots: IntArray,
    val formatTemplate: Template?,
    val overflowTemplate: Template?,
)

internal class CompiledLayout(
    val templates: TemplateEngine,
    val fixedSlots: Array<CompiledFixedSlot>,
    val groups: Array<CompiledGroup>,
    val defaultStaticSkin: SkinProfile?,
    val allFixedStatic: Boolean,
)

internal object TabLayoutCompiler {
    const val REMAINING_SENTINEL = "\u0000REM\u0000"

    fun compile(layout: TabLayoutConfig, templates: TemplateEngine): CompiledLayout {
        val cached = layout.compiledCache
        if (cached != null && cached.templates === templates) return cached

        var allStatic = true
        val fixed = ArrayList<CompiledFixedSlot>(layout.fixedSlots.size)
        for ((logicalSlot, spec) in layout.fixedSlots) {
            if (logicalSlot !in 0 until layout.slotCount) continue
            val compiledTemplate = templates.compile(spec.text)
            if (!compiledTemplate.isStatic) allStatic = false
            val staticSkin = parseStaticTextureSkin(spec.skin)
            if (spec.skin != null && staticSkin == null) allStatic = false
            fixed.add(
                CompiledFixedSlot(
                    visualIndex = layout.visualIndex(logicalSlot),
                    template = compiledTemplate,
                    ping = spec.ping ?: layout.emptySlotPing,
                    skinSpec = spec.skin,
                    staticSkin = staticSkin,
                ),
            )
        }

        val groups = Array(layout.groups.size) { i ->
            val g = layout.groups[i]
            val overflowTemplate = g.overflowText?.let { raw ->
                val normalized = raw
                    .replace("<ph:remaining>", REMAINING_SENTINEL)
                    .replace("%remaining%", REMAINING_SENTINEL)
                templates.compile(normalized)
            }
            CompiledGroup(
                config = g,
                visualSlots = IntArray(g.slots.size) { s -> layout.visualIndex(g.slots[s]) },
                formatTemplate = g.format?.let { templates.compile(it) },
                overflowTemplate = overflowTemplate,
            )
        }

        val defaultStaticSkin = parseStaticTextureSkin(layout.defaultSkin)
        if (layout.defaultSkin != null && defaultStaticSkin == null) allStatic = false

        val compiled = CompiledLayout(
            templates = templates,
            fixedSlots = fixed.toTypedArray(),
            groups = groups,
            defaultStaticSkin = defaultStaticSkin,
            allFixedStatic = allStatic,
        )
        layout.compiledCache = compiled
        return compiled
    }

    fun parseStaticTextureSkin(spec: String?): SkinProfile? {
        val trimmed = spec?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (!trimmed.startsWith("texture:", ignoreCase = true)) return null
        val payload = trimmed.substringAfter(':').trim()
        val idx = payload.indexOf(':')
        return if (idx >= 0) {
            SkinProfile(null, null, payload.substring(0, idx), payload.substring(idx + 1))
        } else {
            SkinProfile(null, null, payload, null)
        }
    }
}
