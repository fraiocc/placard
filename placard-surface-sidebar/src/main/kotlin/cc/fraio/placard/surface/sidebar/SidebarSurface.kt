package cc.fraio.placard.surface.sidebar

import cc.fraio.placard.api.profile.Profile
import cc.fraio.placard.api.surface.Surface
import cc.fraio.placard.api.text.RenderContext
import cc.fraio.placard.api.viewer.ViewerSession
import cc.fraio.placard.core.PlacardEngine
import cc.fraio.placard.core.packet.ObjectiveAction
import cc.fraio.placard.core.packet.ObjectiveSpec
import cc.fraio.placard.core.packet.PacketListener
import cc.fraio.placard.core.packet.ScoreNumberFormat
import cc.fraio.placard.core.packet.ScoreSpec
import net.kyori.adventure.text.Component
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class SidebarSurface(
    private val engine: PlacardEngine,
) : Surface, PacketListener {
    override val id: String = "sidebar"

    private val states = ConcurrentHashMap<UUID, SidebarState>()

    override fun onViewerJoin(viewer: ViewerSession) {
        states.computeIfAbsent(viewer.uuid) { SidebarState() }
    }

    override fun onViewerQuit(viewer: ViewerSession) {
        val state = states.remove(viewer.uuid) ?: return
        synchronized(state) {
            if (state.created) {
                state.created = false
                engine.packetBackend.scoreboard.sendObjective(
                    viewer.uuid,
                    ObjectiveSpec(OBJECTIVE_NAME, ObjectiveAction.REMOVE, Component.empty()),
                )
            }
        }
    }

    override fun onProfileChange(viewer: ViewerSession, profile: Profile?) {
        states[viewer.uuid]?.let { state ->
            synchronized(state) {
                state.needsDisplayResync = true
            }
        }
        viewer.markDirty(id)
    }

    override fun onExternalScoreboardConflict(viewer: UUID, pluginHint: String?) {
        if (pluginHint == OBJECTIVE_NAME) return
        states[viewer]?.let { state ->
            synchronized(state) {
                if (state.created) {
                    state.needsDisplayResync = true
                }
            }
        }
    }

    override fun tick(viewer: ViewerSession) {
        val state = states.computeIfAbsent(viewer.uuid) { SidebarState() }
        synchronized(state) {
            if (!viewer.isSurfaceEnabled(id)) {
                removeIfCreated(viewer, state)
                return
            }

            val config = viewer.activeProfile?.surfaceConfig(id) as? SidebarConfig
            val board = config?.boards?.firstOrNull { it.condition.evaluate(viewer) }
            if (board == null) {
                removeIfCreated(viewer, state)
                return
            }

            val ctx = RenderContext(viewer, engine.currentTick())
            val renderedTitle = engine.templates.compile(board.title).render(ctx)
            val lineCount = minOf(board.lines.size, MAX_LINES)
            val renderedLines = ArrayList<Component>(lineCount)
            for (i in 0 until lineCount) {
                renderedLines.add(engine.templates.compile(board.lines[i]).render(ctx))
            }
            val numberFormat = resolveNumberFormat(board.numberFormat, viewer, ctx)

            if (!state.created) {
                engine.packetBackend.scoreboard.sendObjective(
                    viewer.uuid,
                    ObjectiveSpec(OBJECTIVE_NAME, ObjectiveAction.CREATE, renderedTitle, numberFormat),
                )
                engine.packetBackend.scoreboard.displayObjective(viewer.uuid, OBJECTIVE_NAME, SIDEBAR_SLOT)
                state.created = true
                state.needsDisplayResync = false
                state.lastTitle = renderedTitle
                state.lastNumberFormat = numberFormat
            } else {
                val titleChanged = state.lastTitle !== renderedTitle && state.lastTitle != renderedTitle
                if (titleChanged || state.lastNumberFormat != numberFormat) {
                    state.lastTitle = renderedTitle
                    state.lastNumberFormat = numberFormat
                    engine.packetBackend.scoreboard.sendObjective(
                        viewer.uuid,
                        ObjectiveSpec(OBJECTIVE_NAME, ObjectiveAction.UPDATE, renderedTitle, numberFormat),
                    )
                }
                if (state.needsDisplayResync) {
                    state.needsDisplayResync = false
                    engine.packetBackend.scoreboard.displayObjective(viewer.uuid, OBJECTIVE_NAME, SIDEBAR_SLOT)
                }
            }

            val formatChanged = state.lastLineFormat != numberFormat
            state.lastLineFormat = numberFormat

            for (i in renderedLines.indices) {
                val lineComp = renderedLines[i]
                val prev = state.lastLines.getOrNull(i)
                if (formatChanged || (prev !== lineComp && prev != lineComp)) {
                    engine.packetBackend.scoreboard.sendScore(
                        viewer.uuid,
                        ScoreSpec(
                            objective = OBJECTIVE_NAME,
                            entry = lineEntry(i),
                            score = MAX_LINES - i,
                            displayName = lineComp,
                            numberFormat = numberFormat,
                        ),
                    )
                }
            }

            for (i in renderedLines.size until state.lastLines.size) {
                engine.packetBackend.scoreboard.resetScore(viewer.uuid, OBJECTIVE_NAME, lineEntry(i))
            }

            state.lastLines = renderedLines
        }
    }

    private fun resolveNumberFormat(spec: String, viewer: ViewerSession, ctx: RenderContext): ScoreNumberFormat {
        if (!viewer.capabilities.supportsNumberFormat) return ScoreNumberFormat.Default
        val trimmed = spec.trim()
        return when {
            trimmed.equals("blank", ignoreCase = true) -> ScoreNumberFormat.Blank
            trimmed.equals("default", ignoreCase = true) -> ScoreNumberFormat.Default
            trimmed.startsWith("fixed:", ignoreCase = true) -> {
                val raw = trimmed.substringAfter(':')
                ScoreNumberFormat.Fixed(engine.templates.compile(raw).render(ctx))
            }
            else -> ScoreNumberFormat.Blank
        }
    }

    private fun removeIfCreated(viewer: ViewerSession, state: SidebarState) {
        if (!state.created) return
        state.created = false
        state.needsDisplayResync = false
        state.lastTitle = null
        state.lastNumberFormat = null
        state.lastLineFormat = null
        state.lastLines = emptyList()
        engine.packetBackend.scoreboard.sendObjective(
            viewer.uuid,
            ObjectiveSpec(OBJECTIVE_NAME, ObjectiveAction.REMOVE, Component.empty()),
        )
    }

    private fun lineEntry(index: Int): String = "plcd_l_$index"

    private class SidebarState(
        var created: Boolean = false,
        var needsDisplayResync: Boolean = false,
        var lastTitle: Component? = null,
        var lastNumberFormat: ScoreNumberFormat? = null,
        var lastLineFormat: ScoreNumberFormat? = null,
        var lastLines: List<Component> = emptyList(),
    )

    private companion object {
        const val OBJECTIVE_NAME = "placard_sb"
        const val SIDEBAR_SLOT = 1
        const val MAX_LINES = 15
    }
}
