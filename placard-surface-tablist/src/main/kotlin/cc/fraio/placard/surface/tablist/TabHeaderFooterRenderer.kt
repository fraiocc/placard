package cc.fraio.placard.surface.tablist

import cc.fraio.placard.api.text.RenderContext
import cc.fraio.placard.api.text.Template
import cc.fraio.placard.api.viewer.ViewerSession
import cc.fraio.placard.core.PlacardEngine
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.JoinConfiguration
import java.util.UUID

internal class TabHeaderFooterRenderer(
    private val engine: PlacardEngine,
) {
    class ViewerState(
        var sentToClient: Boolean = false,
        var lastConfig: TablistConfig? = null,
        var compiledHeader: Array<Template> = emptyArray(),
        var compiledFooter: Array<Template> = emptyArray(),
        var lastHeaderLines: Array<Component?> = emptyArray(),
        var lastFooterLines: Array<Component?> = emptyArray(),
        var lastHeader: Component? = null,
        var lastFooter: Component? = null,
    )

    fun onProfileChange(state: ViewerState) {
        state.lastConfig = null
        state.lastHeaderLines = emptyArray()
        state.lastFooterLines = emptyArray()
    }

    fun clearCache(state: ViewerState) {
        state.lastConfig = null
    }

    fun tick(viewer: ViewerSession, config: TablistConfig, state: ViewerState, tick: Long) {
        var ctx: RenderContext? = null
        val configChanged = state.lastConfig !== config
        if (configChanged) {
            state.lastConfig = config
            val compiled = config.compiledHeaderFooter(engine.templates)
            state.compiledHeader = compiled.header
            state.compiledFooter = compiled.footer
            state.lastHeaderLines = arrayOfNulls(compiled.header.size)
            state.lastFooterLines = arrayOfNulls(compiled.footer.size)
        }

        val forceJoin = configChanged || !state.sentToClient
        val nextHeader = renderLinesIfChanged(state.compiledHeader, state.lastHeaderLines, forceJoin) {
            ctx ?: RenderContext(viewer, tick).also { ctx = it }
        }
        val nextFooter = renderLinesIfChanged(state.compiledFooter, state.lastFooterLines, forceJoin) {
            ctx ?: RenderContext(viewer, tick).also { ctx = it }
        }
        if (nextHeader != null || nextFooter != null) {
            val resolvedHeader = nextHeader ?: state.lastHeader ?: Component.empty()
            val resolvedFooter = nextFooter ?: state.lastFooter ?: Component.empty()
            val headerDiff = !state.sentToClient || (state.lastHeader !== resolvedHeader && state.lastHeader != resolvedHeader)
            val footerDiff = !state.sentToClient || (state.lastFooter !== resolvedFooter && state.lastFooter != resolvedFooter)
            if (headerDiff || footerDiff) {
                state.lastHeader = resolvedHeader
                state.lastFooter = resolvedFooter
                state.sentToClient = true
                engine.packetBackend.tab.sendHeaderFooter(viewer.uuid, resolvedHeader, resolvedFooter)
            }
        }
    }

    fun clear(viewerUuid: UUID, state: ViewerState) {
        if (state.sentToClient) {
            state.sentToClient = false
            state.lastHeader = null
            state.lastFooter = null
            state.lastHeaderLines = emptyArray()
            state.lastFooterLines = emptyArray()
            state.lastConfig = null
            engine.packetBackend.tab.sendHeaderFooter(viewerUuid, Component.empty(), Component.empty())
        } else {
            state.lastConfig = null
        }
    }

    private fun renderLinesIfChanged(
        templates: Array<Template>,
        lastLines: Array<Component?>,
        forceJoin: Boolean,
        ctxProvider: () -> RenderContext,
    ): Component? {
        if (templates.isEmpty()) {
            return if (forceJoin) Component.empty() else null
        }
        if (templates.size == 1) {
            if (!forceJoin && templates[0].isStatic && lastLines[0] != null) return null
            val rendered = templates[0].render(ctxProvider())
            if (!forceJoin && (lastLines[0] === rendered || lastLines[0] == rendered)) return null
            lastLines[0] = rendered
            return rendered
        }
        var changed = forceJoin
        for (i in templates.indices) {
            if (!forceJoin && templates[i].isStatic && lastLines[i] != null) continue
            val rendered = templates[i].render(ctxProvider())
            if (lastLines[i] !== rendered && lastLines[i] != rendered) {
                lastLines[i] = rendered
                changed = true
            }
        }
        if (!changed) return null
        val list = ArrayList<Component>(templates.size)
        for (i in templates.indices) {
            list.add(lastLines[i] ?: Component.empty())
        }
        return Component.join(JoinConfiguration.newlines(), list)
    }
}
