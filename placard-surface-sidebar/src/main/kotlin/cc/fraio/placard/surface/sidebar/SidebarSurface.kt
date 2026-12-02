package cc.fraio.placard.surface.sidebar

import cc.fraio.placard.api.profile.Profile
import cc.fraio.placard.api.surface.Surface
import cc.fraio.placard.api.text.RenderContext
import cc.fraio.placard.api.text.Template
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
                state.lastBoard = null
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

            if (state.lastBoard !== board) {
                state.lastBoard = board
                state.compiledTitle = engine.templates.compile(board.title)
                val count = minOf(board.lines.size, MAX_LINES)
                state.compiledLines = Array(count) { engine.templates.compile(board.lines[it]) }
                val trimmed = board.numberFormat.trim()
                if (trimmed.startsWith("fixed:", ignoreCase = true)) {
                    state.staticNumberFormat = null
                    state.fixedFormatTemplate = engine.templates.compile(trimmed.substringAfter(':'))
                } else {
                    state.fixedFormatTemplate = null
                    state.staticNumberFormat = when {
                        trimmed.equals("default", ignoreCase = true) -> ScoreNumberFormat.Default
                        else -> ScoreNumberFormat.Blank
                    }
                }
            }

            val compiledTitle = state.compiledTitle ?: return
            val ctx = RenderContext(viewer, engine.currentTick())
            val renderedTitle = compiledTitle.render(ctx)
            val compiledLines = state.compiledLines
            val lineCount = compiledLines.size
            val fixedTemplate = state.fixedFormatTemplate
            val numberFormat = if (!viewer.capabilities.supportsNumberFormat) {
                ScoreNumberFormat.Default
            } else {
                state.staticNumberFormat
                    ?: fixedTemplate?.let { ScoreNumberFormat.Fixed(it.render(ctx)) }
                    ?: ScoreNumberFormat.Blank
            }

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

            val lastLines = state.lastLines
            for (i in 0 until lineCount) {
                val lineComp = compiledLines[i].render(ctx)
                val prev = if (i < state.lastLineCount) lastLines[i] else null
                if (formatChanged || (prev !== lineComp && prev != lineComp)) {
                    lastLines[i] = lineComp
                    engine.packetBackend.scoreboard.sendScore(
                        viewer.uuid,
                        ScoreSpec(
                            objective = OBJECTIVE_NAME,
                            entry = LINE_ENTRIES[i],
                            score = MAX_LINES - i,
                            displayName = lineComp,
                            numberFormat = numberFormat,
                        ),
                    )
                }
            }

            for (i in lineCount until state.lastLineCount) {
                lastLines[i] = null
                engine.packetBackend.scoreboard.resetScore(viewer.uuid, OBJECTIVE_NAME, LINE_ENTRIES[i])
            }

            state.lastLineCount = lineCount
        }
    }

    private fun removeIfCreated(viewer: ViewerSession, state: SidebarState) {
        if (!state.created) return
        state.created = false
        state.needsDisplayResync = false
        state.lastTitle = null
        state.lastNumberFormat = null
        state.lastLineFormat = null
        state.lastLines.fill(null, 0, state.lastLineCount)
        state.lastLineCount = 0
        engine.packetBackend.scoreboard.sendObjective(
            viewer.uuid,
            ObjectiveSpec(OBJECTIVE_NAME, ObjectiveAction.REMOVE, Component.empty()),
        )
    }

    private class SidebarState(
        var created: Boolean = false,
        var needsDisplayResync: Boolean = false,
        var lastTitle: Component? = null,
        var lastNumberFormat: ScoreNumberFormat? = null,
        var lastLineFormat: ScoreNumberFormat? = null,
        val lastLines: Array<Component?> = arrayOfNulls(MAX_LINES),
        var lastLineCount: Int = 0,
        var lastBoard: SidebarBoard? = null,
        var compiledTitle: Template? = null,
        var compiledLines: Array<Template> = emptyArray(),
        var staticNumberFormat: ScoreNumberFormat? = null,
        var fixedFormatTemplate: Template? = null,
    )

    private companion object {
        const val OBJECTIVE_NAME = "placard_sb"
        const val SIDEBAR_SLOT = 1
        const val MAX_LINES = 15
        val LINE_ENTRIES = Array(MAX_LINES) { "plcd_l_$it" }
    }
}
