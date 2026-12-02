package cc.fraio.placard.surface.belowname

import cc.fraio.placard.api.text.RenderContext
import cc.fraio.placard.api.text.Template
import cc.fraio.placard.api.viewer.ViewerSession
import cc.fraio.placard.core.PlacardEngine
import cc.fraio.placard.core.packet.ScoreNumberFormat
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.TextComponent
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

internal class BelownameBatchCache(
    private val engine: PlacardEngine,
) {
    private val batchCache = ConcurrentHashMap<BatchKey, CachedBelownameBatch>()
    private val buildingBatch = AtomicBoolean(false)

    @Volatile
    private var hotBatch: CachedBelownameBatch? = null

    fun invalidate() {
        hotBatch = null
        batchCache.clear()
    }

    fun getBatch(
        viewer: ViewerSession,
        config: BelownameConfig,
        compiledNumber: Template,
        staticFormat: ScoreNumberFormat?,
        fixedFormatTemplate: Template?,
        supportsObjects: Boolean,
        supportsNumberFormat: Boolean,
        tick: Long,
    ): CachedBelownameBatch {
        val hot = hotBatch
        if (hot != null && hot.matches(config, supportsObjects, supportsNumberFormat)) {
            if (hot.tick == tick) return hot
            if (!buildingBatch.compareAndSet(false, true)) return hot
            return try {
                val rebuilt = buildBatch(
                    viewer, config, compiledNumber, staticFormat, fixedFormatTemplate,
                    supportsObjects, supportsNumberFormat, tick, hot,
                )
                hotBatch = rebuilt
                batchCache[BatchKey(config.number, config.numberFormat, supportsObjects, supportsNumberFormat)] = rebuilt
                rebuilt
            } finally {
                buildingBatch.set(false)
            }
        }

        val key = BatchKey(config.number, config.numberFormat, supportsObjects, supportsNumberFormat)
        val fast = batchCache[key]
        if (fast != null && fast.tick == tick) {
            hotBatch = fast
            return fast
        }
        if (fast != null && !buildingBatch.compareAndSet(false, true)) {
            return fast
        }
        if (fast != null) {
            return try {
                val rebuilt = buildBatch(
                    viewer, config, compiledNumber, staticFormat, fixedFormatTemplate,
                    supportsObjects, supportsNumberFormat, tick, fast,
                )
                batchCache[key] = rebuilt
                hotBatch = rebuilt
                rebuilt
            } finally {
                buildingBatch.set(false)
            }
        }

        if (batchCache.size >= 64) {
            batchCache.clear()
        }
        val created = checkNotNull(
            batchCache.compute(key) { _, existing ->
                if (existing != null && existing.tick == tick) {
                    return@compute existing
                }
                buildBatch(
                    viewer, config, compiledNumber, staticFormat, fixedFormatTemplate,
                    supportsObjects, supportsNumberFormat, tick, existing,
                )
            },
        )
        hotBatch = created
        return created
    }

    private fun buildBatch(
        viewer: ViewerSession,
        config: BelownameConfig,
        compiledNumber: Template,
        staticFormat: ScoreNumberFormat?,
        fixedFormatTemplate: Template?,
        supportsObjects: Boolean,
        supportsNumberFormat: Boolean,
        tick: Long,
        existing: CachedBelownameBatch?,
    ): CachedBelownameBatch {
        val entries = engine.viewers.all().toList()
        val scores = IntArray(entries.size)
        val formats = arrayOfNulls<ScoreNumberFormat>(entries.size)
        val defaultFormat = if (!supportsNumberFormat) ScoreNumberFormat.Default else (staticFormat ?: ScoreNumberFormat.Default)

        for (i in entries.indices) {
            val target = entries[i]
            val targetCtx = RenderContext(viewer, tick, target.uuid)
            scores[i] = parseScore(compiledNumber.render(targetCtx))
            formats[i] = if (supportsNumberFormat && fixedFormatTemplate != null) {
                ScoreNumberFormat.Fixed(fixedFormatTemplate.render(targetCtx))
            } else {
                defaultFormat
            }
        }

        @Suppress("UNCHECKED_CAST")
        val resolvedFormats = formats as Array<ScoreNumberFormat>
        if (existing != null && sameBatchContent(existing, entries, scores, resolvedFormats)) {
            existing.tick = tick
            return existing
        }

        val indexByUuid = HashMap<UUID, Int>(entries.size * 2)
        for (i in entries.indices) {
            indexByUuid[entries[i].uuid] = i
        }
        return CachedBelownameBatch(
            tick = tick,
            numberSpec = config.number,
            numberFormatSpec = config.numberFormat,
            supportsObjects = supportsObjects,
            supportsNumberFormat = supportsNumberFormat,
            entries = entries,
            scores = scores,
            formats = resolvedFormats,
            indexByUuid = indexByUuid,
        )
    }

    private fun sameBatchContent(
        existing: CachedBelownameBatch,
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
        val plain = buildString { appendPlainText(component, this) }.trim()
        val parsed = plain.replace(',', '.').toDoubleOrNull()
        if (parsed == null || !parsed.isFinite()) return 0
        return parsed.roundToInt()
    }

    private fun appendPlainText(component: Component, out: StringBuilder) {
        if (component is TextComponent) {
            out.append(component.content())
        }
        for (child in component.children()) {
            appendPlainText(child, out)
        }
    }

    private data class BatchKey(
        val numberSpec: String,
        val numberFormatSpec: String,
        val supportsObjects: Boolean,
        val supportsNumberFormat: Boolean,
    )
}

internal class CachedBelownameBatch(
    @Volatile var tick: Long,
    val numberSpec: String,
    val numberFormatSpec: String,
    val supportsObjects: Boolean,
    val supportsNumberFormat: Boolean,
    val entries: List<ViewerSession>,
    val scores: IntArray,
    val formats: Array<ScoreNumberFormat>,
    val indexByUuid: Map<UUID, Int>,
) {
    fun matches(config: BelownameConfig, supportsObjects: Boolean, supportsNumberFormat: Boolean): Boolean =
        this.supportsObjects == supportsObjects &&
            this.supportsNumberFormat == supportsNumberFormat &&
            (this.numberSpec === config.number || this.numberSpec == config.number) &&
            (this.numberFormatSpec === config.numberFormat || this.numberFormatSpec == config.numberFormat)
}
