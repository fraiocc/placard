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
    private val compiledBoards = ConcurrentHashMap<SidebarBoard, CompiledBoard>(4)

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

    fun clearCaches() {
        compiledBoards.clear()
        for (state in states.values) {
            synchronized(state) {
                state.lastBoard = null
                state.lastCompiled = null
            }
        }
    }

    fun cleanupAll() {
        val snapshot = states.entries.toList()
        states.clear()
        compiledBoards.clear()
        for ((uuid, state) in snapshot) {
            synchronized(state) {
                if (state.created) {
                    state.created = false
                    engine.packetBackend.scoreboard.sendObjective(
                        uuid,
                        ObjectiveSpec(OBJECTIVE_NAME, ObjectiveAction.REMOVE, Component.empty()),
                    )
                }
            }
        }
    }

    override fun onExternalScoreboardConflict(viewer: UUID, pluginHint: String?) {
        if (pluginHint == OBJECTIVE_NAME) return
        var resync = false
        states[viewer]?.let { state ->
            synchronized(state) {
                if (state.created) {
                    state.needsDisplayResync = true
                    resync = true
                }
            }
        }
        if (resync) {
            engine.viewers.get(viewer)?.markDirty(id)
        }
    }

    override fun tick(viewer: ViewerSession) {
        val state = states[viewer.uuid] ?: run {
            if (engine.viewers.get(viewer.uuid) !== viewer) return
            states.computeIfAbsent(viewer.uuid) { SidebarState() }
        }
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

            val sameBoard = state.lastBoard === board && state.lastCompiled != null
            val compiled = if (sameBoard) {
                state.lastCompiled!!
            } else {
                compiledBoard(board).also {
                    state.lastBoard = board
                    state.lastCompiled = it
                }
            }
            val compiledLines = compiled.lines
            val lineCount = compiledLines.size
            if (sameBoard &&
                compiled.allStatic &&
                state.created &&
                !state.needsDisplayResync &&
                state.lastLineCount == lineCount
            ) {
                return
            }

            val ctx = RenderContext(viewer, engine.currentTick())
            val renderedTitle = compiled.title.render(ctx)
            val fixedTemplate = compiled.fixedFormatTemplate
            val numberFormat = if (!viewer.capabilities.supportsNumberFormat) {
                ScoreNumberFormat.Default
            } else {
                compiled.staticNumberFormat ?: if (fixedTemplate != null) {
                    val renderedFixed = fixedTemplate.render(ctx)
                    val prevFixed = state.lastNumberFormat as? ScoreNumberFormat.Fixed
                    if (prevFixed != null && prevFixed.text === renderedFixed) {
                        prevFixed
                    } else {
                        ScoreNumberFormat.Fixed(renderedFixed)
                    }
                } else {
                    ScoreNumberFormat.Blank
                }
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
                val objFormatChanged = state.lastNumberFormat !== numberFormat && state.lastNumberFormat != numberFormat
                if (titleChanged || objFormatChanged) {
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

            val formatChanged = state.lastLineFormat !== numberFormat && state.lastLineFormat != numberFormat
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

    private fun compiledBoard(board: SidebarBoard): CompiledBoard {
        compiledBoards[board]?.let { return it }
        if (compiledBoards.size >= 64) compiledBoards.clear()
        val trimmed = board.numberFormat.trim()
        val staticFormat: ScoreNumberFormat?
        val fixedTemplate: Template?
        if (trimmed.startsWith("fixed:", ignoreCase = true)) {
            staticFormat = null
            fixedTemplate = engine.templates.compile(trimmed.substringAfter(':'))
        } else {
            fixedTemplate = null
            staticFormat = when {
                trimmed.equals("default", ignoreCase = true) -> ScoreNumberFormat.Default
                else -> ScoreNumberFormat.Blank
            }
        }
        val count = minOf(board.lines.size, MAX_LINES)
        val compiledTitle = engine.templates.compile(board.title)
        val compiledLines = Array(count) { engine.templates.compile(board.lines[it]) }
        val allStatic = compiledTitle.isStatic &&
            (fixedTemplate == null || fixedTemplate.isStatic) &&
            compiledLines.all { it.isStatic }
        val created = CompiledBoard(
            title = compiledTitle,
            lines = compiledLines,
            staticNumberFormat = staticFormat,
            fixedFormatTemplate = fixedTemplate,
            allStatic = allStatic,
        )
        return compiledBoards.putIfAbsent(board, created) ?: created
    }

    private class CompiledBoard(
        val title: Template,
        val lines: Array<Template>,
        val staticNumberFormat: ScoreNumberFormat?,
        val fixedFormatTemplate: Template?,
        val allStatic: Boolean,
    )

    private class SidebarState(
        var created: Boolean = false,
        var needsDisplayResync: Boolean = false,
        var lastBoard: SidebarBoard? = null,
        var lastCompiled: CompiledBoard? = null,
        var lastTitle: Component? = null,
        var lastNumberFormat: ScoreNumberFormat? = null,
        var lastLineFormat: ScoreNumberFormat? = null,
        val lastLines: Array<Component?> = arrayOfNulls(MAX_LINES),
        var lastLineCount: Int = 0,
    )

    private companion object {
        const val OBJECTIVE_NAME = "placard_sb"
        const val SIDEBAR_SLOT = 1
        const val MAX_LINES = 15
        val LINE_ENTRIES = Array(MAX_LINES) { "plcd_l_$it" }
    }
}
