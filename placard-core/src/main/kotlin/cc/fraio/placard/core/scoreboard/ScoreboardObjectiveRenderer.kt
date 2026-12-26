package cc.fraio.placard.core.scoreboard

import cc.fraio.placard.api.viewer.ViewerSession
import cc.fraio.placard.core.packet.ObjectiveAction
import cc.fraio.placard.core.packet.ObjectiveRenderType
import cc.fraio.placard.core.packet.ObjectiveSpec
import cc.fraio.placard.core.packet.ScoreNumberFormat
import cc.fraio.placard.core.packet.ScoreSpec
import cc.fraio.placard.core.packet.ScoreboardPackets
import net.kyori.adventure.text.Component
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

class ScoreboardObjectiveRenderer(
    private val scoreboard: ScoreboardPackets,
    val objectiveName: String,
    val displaySlot: Int,
) {
    class ViewerState {
        @Volatile
        var created: Boolean = false

        val needsDisplayResync = AtomicBoolean(false)

        var lastTitle: Component? = null
        var lastObjectiveFormat: ScoreNumberFormat? = null
        var lastRenderType: ObjectiveRenderType? = null
        var lastBatch: CachedScoreObjectiveBatch? = null

        fun markDisplayResyncIfCreated(): Boolean {
            if (!created) return false
            needsDisplayResync.set(true)
            return true
        }

        fun requestDisplayResync() {
            needsDisplayResync.set(true)
        }
    }

    fun onExternalConflict(
        state: ViewerState?,
        pluginHint: String?,
        viewer: ViewerSession?,
        surfaceId: String,
    ) {
        if (pluginHint == objectiveName) return
        if (state != null && state.markDisplayResyncIfCreated()) {
            viewer?.markDirty(surfaceId)
        }
    }

    fun ensureObjective(
        viewerUuid: UUID,
        state: ViewerState,
        title: Component,
        objectiveFormat: ScoreNumberFormat,
        renderType: ObjectiveRenderType = ObjectiveRenderType.INTEGER,
    ) {
        if (!state.created) {
            scoreboard.sendObjective(
                viewerUuid,
                ObjectiveSpec(objectiveName, ObjectiveAction.CREATE, title, objectiveFormat, renderType),
            )
            scoreboard.displayObjective(viewerUuid, objectiveName, displaySlot)
            state.created = true
            state.needsDisplayResync.set(false)
            state.lastTitle = title
            state.lastObjectiveFormat = objectiveFormat
            state.lastRenderType = renderType
            return
        }

        val titleChanged = state.lastTitle !== title && state.lastTitle != title
        val formatChanged = state.lastObjectiveFormat !== objectiveFormat && state.lastObjectiveFormat != objectiveFormat
        val renderTypeChanged = state.lastRenderType != renderType
        if (titleChanged || formatChanged || renderTypeChanged) {
            state.lastTitle = title
            state.lastObjectiveFormat = objectiveFormat
            state.lastRenderType = renderType
            scoreboard.sendObjective(
                viewerUuid,
                ObjectiveSpec(objectiveName, ObjectiveAction.UPDATE, title, objectiveFormat, renderType),
            )
        }
        if (state.needsDisplayResync.compareAndSet(true, false)) {
            scoreboard.displayObjective(viewerUuid, objectiveName, displaySlot)
        }
    }

    fun applyBatch(
        viewerUuid: UUID,
        state: ViewerState,
        batch: CachedScoreObjectiveBatch,
    ) {
        val prevBatch = state.lastBatch
        if (prevBatch === batch) return

        if (prevBatch != null && prevBatch.id == batch.prevBatchId && batch.deltaScores != null) {
            for (delta in batch.deltaScores) {
                scoreboard.sendScore(
                    viewerUuid,
                    ScoreSpec(
                        objective = objectiveName,
                        entry = delta.entry,
                        score = delta.score,
                        displayName = null,
                        numberFormat = delta.format,
                    ),
                )
            }
            batch.removedFromPrev?.forEach { removedName ->
                scoreboard.resetScore(viewerUuid, objectiveName, removedName)
            }
            state.lastBatch = batch
            return
        }

        for (i in batch.entries.indices) {
            val target = batch.entries[i]
            val score = batch.scores[i]
            val format = batch.formats[i]
            val prevIdx = prevBatch?.indexByUuid?.get(target.uuid)
            val changed = prevIdx == null ||
                prevBatch.scores[prevIdx] != score ||
                (prevBatch.formats[prevIdx] !== format && prevBatch.formats[prevIdx] != format)
            if (changed) {
                scoreboard.sendScore(
                    viewerUuid,
                    ScoreSpec(
                        objective = objectiveName,
                        entry = target.name,
                        score = score,
                        displayName = null,
                        numberFormat = format,
                    ),
                )
            }
        }

        if (prevBatch != null) {
            for (prevTarget in prevBatch.entries) {
                if (prevTarget.uuid !in batch.indexByUuid) {
                    scoreboard.resetScore(viewerUuid, objectiveName, prevTarget.name)
                }
            }
        }

        state.lastBatch = batch
    }

    fun removeIfCreated(
        viewerUuid: UUID,
        state: ViewerState,
    ): Boolean {
        if (!state.created) return false
        state.created = false
        state.needsDisplayResync.set(false)
        state.lastTitle = null
        state.lastObjectiveFormat = null
        state.lastRenderType = null
        state.lastBatch = null
        scoreboard.sendObjective(
            viewerUuid,
            ObjectiveSpec(objectiveName, ObjectiveAction.REMOVE, Component.empty()),
        )
        return true
    }
}
