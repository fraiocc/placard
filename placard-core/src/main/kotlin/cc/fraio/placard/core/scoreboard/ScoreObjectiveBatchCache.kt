package cc.fraio.placard.core.scoreboard

import cc.fraio.placard.api.text.RenderContext
import cc.fraio.placard.api.text.Template
import cc.fraio.placard.api.viewer.ViewerSession
import cc.fraio.placard.core.PlacardEngine
import cc.fraio.placard.core.packet.ScoreNumberFormat
import cc.fraio.placard.core.text.plainText
import net.kyori.adventure.text.Component
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

class ScoreObjectiveBatchCache(
    private val engine: PlacardEngine,
    private val surfaceId: String? = null,
) {
    private val slots = ConcurrentHashMap<BatchKey, BatchSlot>()
    private val generation = AtomicLong(0L)
    private val nextBatchId = AtomicLong(0L)

    @Volatile
    private var hotSlot: BatchSlot? = null

    @Volatile
    private var lastScore: ParsedScore? = null

    fun markStale() {
        generation.incrementAndGet()
    }

    fun invalidate() {
        generation.incrementAndGet()
        hotSlot = null
        slots.clear()
    }

    fun getBatch(
        viewer: ViewerSession,
        valueSpec: String,
        numberFormatSpec: String,
        compiledValue: Template,
        staticFormat: ScoreNumberFormat?,
        fixedFormatTemplate: Template?,
        supportsObjects: Boolean,
        supportsNumberFormat: Boolean,
        tick: Long,
    ): CachedScoreObjectiveBatch {
        val currentGen = generation.get()
        val isStatic = compiledValue.isStatic && (fixedFormatTemplate == null || fixedFormatTemplate.isStatic)
        val rosterVer = if (isStatic) engine.viewers.rosterVersion() else -1L

        val hot = hotSlot
        if (hot != null && hot.matches(valueSpec, numberFormatSpec, supportsObjects, supportsNumberFormat)) {
            val pub = hot.published
            if (pub != null) {
                if (isFresh(pub, currentGen, tick, isStatic, rosterVer)) return pub.batch
                scheduleAsyncRebuild(
                    slot = hot,
                    viewer = viewer,
                    compiledValue = compiledValue,
                    staticFormat = staticFormat,
                    fixedFormatTemplate = fixedFormatTemplate,
                    supportsNumberFormat = supportsNumberFormat,
                    tick = tick,
                    existing = pub.batch,
                    gen = currentGen,
                )
                return hot.published?.batch ?: pub.batch
            }
        }

        val key = BatchKey(valueSpec, numberFormatSpec, supportsObjects, supportsNumberFormat)
        var slot = slots[key]
        if (slot == null) {
            if (slots.size >= MAX_CACHE_KEYS) {
                slots.clear()
                hotSlot = null
            }
            val created = BatchSlot(valueSpec, numberFormatSpec, supportsObjects, supportsNumberFormat)
            slot = slots.putIfAbsent(key, created) ?: created
        }

        val pub = slot.published
        if (pub != null) {
            hotSlot = slot
            if (isFresh(pub, currentGen, tick, isStatic, rosterVer)) return pub.batch
            scheduleAsyncRebuild(
                slot = slot,
                viewer = viewer,
                compiledValue = compiledValue,
                staticFormat = staticFormat,
                fixedFormatTemplate = fixedFormatTemplate,
                supportsNumberFormat = supportsNumberFormat,
                tick = tick,
                existing = pub.batch,
                gen = currentGen,
            )
            return slot.published?.batch ?: pub.batch
        }

        synchronized(slot) {
            val again = slot.published
            if (again != null && isFresh(again, generation.get(), tick, isStatic, engine.viewers.rosterVersion())) {
                hotSlot = slot
                return again.batch
            }
            val buildGen = generation.get()
            val buildRosterVer = engine.viewers.rosterVersion()
            val built = buildBatch(
                viewer = viewer,
                compiledValue = compiledValue,
                staticFormat = staticFormat,
                fixedFormatTemplate = fixedFormatTemplate,
                supportsNumberFormat = supportsNumberFormat,
                tick = tick,
                existing = again?.batch,
            )
            if (generation.get() == buildGen) {
                slot.published = PublishedBatch(built, tick, buildGen, buildRosterVer)
                hotSlot = slot
            }
            return built
        }
    }

    private fun isFresh(
        pub: PublishedBatch,
        currentGen: Long,
        tick: Long,
        isStatic: Boolean,
        rosterVer: Long,
    ): Boolean {
        if (pub.generation != currentGen) return false
        return if (isStatic) pub.rosterVersion == rosterVer else pub.tick == tick
    }

    private fun scheduleAsyncRebuild(
        slot: BatchSlot,
        viewer: ViewerSession,
        compiledValue: Template,
        staticFormat: ScoreNumberFormat?,
        fixedFormatTemplate: Template?,
        supportsNumberFormat: Boolean,
        tick: Long,
        existing: CachedScoreObjectiveBatch,
        gen: Long,
    ) {
        if (!slot.building.compareAndSet(false, true)) return
        try {
            engine.scheduler.runAsync {
                try {
                    val rosterVer = engine.viewers.rosterVersion()
                    val rebuilt = buildBatch(
                        viewer = viewer,
                        compiledValue = compiledValue,
                        staticFormat = staticFormat,
                        fixedFormatTemplate = fixedFormatTemplate,
                        supportsNumberFormat = supportsNumberFormat,
                        tick = tick,
                        existing = existing,
                    )
                    if (generation.get() == gen) {
                        slot.published = PublishedBatch(rebuilt, tick, gen, rosterVer)
                        hotSlot = slot
                        if (rebuilt !== existing && surfaceId != null) {
                            for (online in engine.viewers.all()) {
                                online.markDirty(surfaceId)
                            }
                        }
                    }
                } finally {
                    slot.building.set(false)
                }
            }
        } catch (t: Throwable) {
            slot.building.set(false)
            throw t
        }
    }

    private fun buildBatch(
        viewer: ViewerSession,
        compiledValue: Template,
        staticFormat: ScoreNumberFormat?,
        fixedFormatTemplate: Template?,
        supportsNumberFormat: Boolean,
        tick: Long,
        existing: CachedScoreObjectiveBatch?,
    ): CachedScoreObjectiveBatch {
        val allViewers = engine.viewers.all()
        val entries: List<ViewerSession> = if (allViewers is List<*>) {
            @Suppress("UNCHECKED_CAST")
            allViewers as List<ViewerSession>
        } else {
            allViewers.toList()
        }
        val scores = IntArray(entries.size)
        val formats = arrayOfNulls<ScoreNumberFormat>(entries.size)
        val defaultFormat = if (!supportsNumberFormat) ScoreNumberFormat.Default else (staticFormat ?: ScoreNumberFormat.Default)

        for (i in entries.indices) {
            val target = entries[i]
            val targetCtx = RenderContext(viewer, tick, target.uuid)
            scores[i] = parseScore(compiledValue.render(targetCtx))
            formats[i] = if (supportsNumberFormat && fixedFormatTemplate != null) {
                val renderedComp = fixedFormatTemplate.render(targetCtx)
                val prevIdx = existing?.indexByUuid?.get(target.uuid)
                val prevFmt = if (prevIdx != null) existing.formats[prevIdx] as? ScoreNumberFormat.Fixed else null
                if (prevFmt != null && prevFmt.text === renderedComp) prevFmt else ScoreNumberFormat.Fixed(renderedComp)
            } else {
                defaultFormat
            }
        }

        @Suppress("UNCHECKED_CAST")
        val resolvedFormats = formats as Array<ScoreNumberFormat>
        if (existing != null && sameBatchContent(existing, entries, scores, resolvedFormats)) {
            return existing
        }

        val indexByUuid = HashMap<UUID, Int>((entries.size * 4) / 3 + 1)
        for (i in entries.indices) {
            indexByUuid[entries[i].uuid] = i
        }
        val deltaScores: List<ScoreObjectiveDelta>?
        val removedFromPrev: List<String>?
        if (existing != null) {
            val changed = ArrayList<ScoreObjectiveDelta>()
            for (i in entries.indices) {
                val target = entries[i]
                val score = scores[i]
                val format = resolvedFormats[i]
                val prevIdx = existing.indexByUuid[target.uuid]
                val isChanged = prevIdx == null ||
                    existing.scores[prevIdx] != score ||
                    (existing.formats[prevIdx] !== format && existing.formats[prevIdx] != format)
                if (isChanged) {
                    changed.add(ScoreObjectiveDelta(target.name, score, format))
                }
            }
            val removed = ArrayList<String>()
            for (prevTarget in existing.entries) {
                if (prevTarget.uuid !in indexByUuid) {
                    removed.add(prevTarget.name)
                }
            }
            deltaScores = changed
            removedFromPrev = removed
        } else {
            deltaScores = null
            removedFromPrev = null
        }

        return CachedScoreObjectiveBatch(
            id = nextBatchId.incrementAndGet(),
            prevBatchId = existing?.id ?: -1L,
            entries = entries,
            scores = scores,
            formats = resolvedFormats,
            indexByUuid = indexByUuid,
            deltaScores = deltaScores,
            removedFromPrev = removedFromPrev,
        )
    }

    private fun sameBatchContent(
        existing: CachedScoreObjectiveBatch,
        entries: List<ViewerSession>,
        scores: IntArray,
        formats: Array<ScoreNumberFormat>,
    ): Boolean {
        if (existing.entries.size != entries.size) return false
        for (i in entries.indices) {
            if (existing.entries[i].uuid != entries[i].uuid) return false
            if (existing.scores[i] != scores[i]) return false
            if (existing.formats[i] !== formats[i] && existing.formats[i] != formats[i]) return false
        }
        return true
    }

    private fun parseScore(component: Component): Int {
        val prev = lastScore
        if (prev != null && prev.component === component) return prev.score
        val trimmed = component.plainText().trim()
        val result = trimmed.toIntOrNull() ?: run {
            val normalized = if (trimmed.indexOf(',') >= 0) trimmed.replace(',', '.') else trimmed
            val parsed = normalized.toDoubleOrNull()
            if (parsed == null || !parsed.isFinite()) 0 else parsed.roundToInt()
        }
        lastScore = ParsedScore(component, result)
        return result
    }

    private class ParsedScore(val component: Component, val score: Int)

    private class PublishedBatch(
        val batch: CachedScoreObjectiveBatch,
        val tick: Long,
        val generation: Long,
        val rosterVersion: Long,
    )

    private class BatchSlot(
        val valueSpec: String,
        val numberFormatSpec: String,
        val supportsObjects: Boolean,
        val supportsNumberFormat: Boolean,
    ) {
        val building = AtomicBoolean(false)

        @Volatile
        var published: PublishedBatch? = null

        fun matches(
            valueSpec: String,
            numberFormatSpec: String,
            supportsObjects: Boolean,
            supportsNumberFormat: Boolean,
        ): Boolean =
            this.supportsObjects == supportsObjects &&
                this.supportsNumberFormat == supportsNumberFormat &&
                (this.valueSpec === valueSpec || this.valueSpec == valueSpec) &&
                (this.numberFormatSpec === numberFormatSpec || this.numberFormatSpec == numberFormatSpec)
    }

    private data class BatchKey(
        val valueSpec: String,
        val numberFormatSpec: String,
        val supportsObjects: Boolean,
        val supportsNumberFormat: Boolean,
    )

    private companion object {
        const val MAX_CACHE_KEYS = 64
    }
}

class ScoreObjectiveDelta(
    val entry: String,
    val score: Int,
    val format: ScoreNumberFormat,
)

class CachedScoreObjectiveBatch(
    val id: Long,
    val prevBatchId: Long,
    val entries: List<ViewerSession>,
    val scores: IntArray,
    val formats: Array<ScoreNumberFormat>,
    val indexByUuid: Map<UUID, Int>,
    val deltaScores: List<ScoreObjectiveDelta>? = null,
    val removedFromPrev: List<String>? = null,
)
