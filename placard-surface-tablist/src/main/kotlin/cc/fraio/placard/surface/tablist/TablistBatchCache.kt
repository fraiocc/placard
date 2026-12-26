package cc.fraio.placard.surface.tablist

import cc.fraio.placard.api.text.RenderContext
import cc.fraio.placard.api.text.Template
import cc.fraio.placard.api.viewer.ViewerSession
import cc.fraio.placard.core.PlacardEngine
import cc.fraio.placard.core.packet.TabPlayerUpdate
import net.kyori.adventure.text.Component
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

internal class TablistBatchCache(
    private val engine: PlacardEngine,
    private val surfaceId: String = "tablist",
) {
    private val renderedNameCache = ConcurrentHashMap<NameVariantKey, ConcurrentHashMap<UUID, CachedName>>()
    private val sortedListCache = ConcurrentHashMap<SortCacheKey, CachedOrder>()
    private val slots = ConcurrentHashMap<RenderedBatchKey, BatchSlot>()
    private val generation = AtomicLong(0L)
    private val nextBatchId = AtomicLong(0L)

    @Volatile
    private var hotSlot: BatchSlot? = null

    fun markStale() {
        generation.incrementAndGet()
        sortedListCache.clear()
    }

    fun invalidateBatches() {
        generation.incrementAndGet()
        hotSlot = null
        sortedListCache.clear()
        slots.clear()
    }

    fun onViewerQuit(uuid: UUID) {
        for (variantMap in renderedNameCache.values) {
            variantMap.remove(uuid)
        }
        markStale()
    }

    fun clearAll() {
        renderedNameCache.clear()
        invalidateBatches()
    }

    fun getRenderedBatch(
        viewer: ViewerSession,
        config: TablistConfig,
        supportsObjects: Boolean,
        tick: Long,
    ): CachedRenderedBatch {
        val currentGen = generation.get()

        val hot = hotSlot
        if (hot != null && hot.matches(config, supportsObjects)) {
            val pub = hot.published
            if (pub != null) {
                if (pub.generation == currentGen && pub.tick == tick) return pub.batch
                scheduleAsyncRebuild(hot, viewer, config, supportsObjects, tick, pub.batch, currentGen)
                return hot.published?.batch ?: pub.batch
            }
        }

        val key = RenderedBatchKey(config.sortMode, config.sortPlaceholder, config.playerFormat, supportsObjects)
        var slot = slots[key]
        if (slot == null) {
            if (slots.size >= MAX_CACHE_KEYS) {
                slots.clear()
                hotSlot = null
            }
            val created = BatchSlot(config.sortMode, config.sortPlaceholder, config.playerFormat, supportsObjects)
            slot = slots.putIfAbsent(key, created) ?: created
        }

        val pub = slot.published
        if (pub != null) {
            hotSlot = slot
            if (pub.generation == currentGen && pub.tick == tick) return pub.batch
            scheduleAsyncRebuild(slot, viewer, config, supportsObjects, tick, pub.batch, currentGen)
            return slot.published?.batch ?: pub.batch
        }

        synchronized(slot) {
            val again = slot.published
            if (again != null && again.generation == generation.get() && again.tick == tick) {
                hotSlot = slot
                return again.batch
            }
            val buildGen = generation.get()
            val built = buildRenderedBatch(viewer, config, supportsObjects, tick, again?.batch)
            if (generation.get() == buildGen) {
                slot.published = PublishedBatch(built, tick, buildGen)
                hotSlot = slot
            }
            return built
        }
    }

    private fun scheduleAsyncRebuild(
        slot: BatchSlot,
        viewer: ViewerSession,
        config: TablistConfig,
        supportsObjects: Boolean,
        tick: Long,
        existing: CachedRenderedBatch,
        gen: Long,
    ) {
        if (!slot.building.compareAndSet(false, true)) return
        try {
            engine.scheduler.runAsync {
                try {
                    val rebuilt = buildRenderedBatch(viewer, config, supportsObjects, tick, existing)
                    if (generation.get() == gen) {
                        slot.published = PublishedBatch(rebuilt, tick, gen)
                        hotSlot = slot
                        if (rebuilt !== existing) {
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

    private fun buildRenderedBatch(
        viewer: ViewerSession,
        config: TablistConfig,
        supportsObjects: Boolean,
        tick: Long,
        existing: CachedRenderedBatch?,
    ): CachedRenderedBatch {
        val entries = getSortedEntries(config, tick)
        val names = if (config.hasPlayerFormat) {
            val compiledFormat = engine.templates.compile(config.playerFormat)
            val variantMap = variantNameCache(config.playerFormat, supportsObjects)
            val cacheCap = maxOf(MIN_NAME_CACHE_SIZE, entries.size * 2)
            ArrayList<Component>(entries.size).also { list ->
                for (target in entries) {
                    list.add(getRenderedPlayerName(viewer, target, compiledFormat, variantMap, tick, cacheCap))
                }
            }
        } else {
            emptyList()
        }
        if (existing != null && existing.sortMode == config.sortMode && sameBatchContent(existing, entries, names)) {
            return existing
        }

        val indexByUuid = HashMap<UUID, Int>((entries.size * 4) / 3 + 1)
        for (i in entries.indices) {
            indexByUuid[entries[i].uuid] = i
        }
        val prevId = existing?.id ?: -1L
        val deltaWithOrder = if (existing != null && config.sortMode != TabSortMode.NONE) {
            computeDelta(existing, entries, names, includeOrder = true)
        } else {
            null
        }
        val deltaNoOrder = if (existing != null) {
            computeDelta(existing, entries, names, includeOrder = false)
        } else {
            null
        }
        return CachedRenderedBatch(
            id = nextBatchId.incrementAndGet(),
            prevBatchId = prevId,
            sortMode = config.sortMode,
            sortPlaceholder = config.sortPlaceholder,
            format = config.playerFormat,
            supportsObjects = supportsObjects,
            entries = entries,
            names = names,
            indexByUuid = indexByUuid,
            deltaWithOrder = deltaWithOrder,
            deltaNoOrder = deltaNoOrder,
        )
    }

    private fun computeDelta(
        prev: CachedRenderedBatch,
        entries: List<ViewerSession>,
        names: List<Component>,
        includeOrder: Boolean,
    ): List<TabPlayerUpdate> {
        val total = entries.size
        val prevTotal = prev.entries.size
        val prevHadOrder = prev.sortMode != TabSortMode.NONE && includeOrder
        val hasFormat = names.isNotEmpty()
        val prevHasFormat = prev.names.isNotEmpty()
        val updates = ArrayList<TabPlayerUpdate>()
        for (i in entries.indices) {
            val target = entries[i]
            val displayName = if (hasFormat) names[i] else null
            val prevIdx = prev.indexByUuid[target.uuid]
            val prevName = if (prevHasFormat && prevIdx != null) prev.names[prevIdx] else null
            val nameChanged = hasFormat && (prevName == null || (prevName !== displayName && prevName != displayName))
            var orderChanged = false
            var newOrder = 0
            if (includeOrder) {
                newOrder = total - i
                val prevOrder = if (prevIdx != null && prevHadOrder) prevTotal - prevIdx else Int.MIN_VALUE
                if (prevOrder != newOrder) {
                    orderChanged = true
                }
            }
            if (nameChanged || orderChanged) {
                updates.add(
                    TabPlayerUpdate(
                        target = target.uuid,
                        displayName = if (nameChanged) displayName else null,
                        updateDisplayName = nameChanged,
                        listOrder = newOrder,
                        updateListOrder = orderChanged,
                    ),
                )
            }
        }
        return updates
    }

    private fun sameBatchContent(
        existing: CachedRenderedBatch,
        entries: List<ViewerSession>,
        names: List<Component>,
    ): Boolean {
        if (existing.entries.size != entries.size || existing.names.size != names.size) return false
        for (i in entries.indices) {
            if (existing.entries[i].uuid != entries[i].uuid) return false
            if (names.isNotEmpty() && existing.names[i] !== names[i] && existing.names[i] != names[i]) return false
        }
        return true
    }

    private fun variantNameCache(format: String, supportsObjects: Boolean): ConcurrentHashMap<UUID, CachedName> {
        val key = NameVariantKey(format, supportsObjects)
        renderedNameCache[key]?.let { return it }
        if (renderedNameCache.size >= MAX_NAME_VARIANTS) {
            renderedNameCache.clear()
        }
        return renderedNameCache.computeIfAbsent(key) { ConcurrentHashMap() }
    }

    private fun getRenderedPlayerName(
        viewer: ViewerSession,
        target: ViewerSession,
        compiledFormat: Template,
        variantMap: ConcurrentHashMap<UUID, CachedName>,
        tick: Long,
        cacheCap: Int,
    ): Component {
        val cached = variantMap[target.uuid]
        if (cached != null && cached.tick == tick) {
            return cached.component
        }
        val rendered = compiledFormat.render(RenderContext(viewer, tick, target.uuid))
        val component = if (cached != null && (cached.component === rendered || cached.component == rendered)) {
            cached.component
        } else {
            rendered
        }
        if (variantMap.size >= cacheCap) {
            variantMap.clear()
        }
        variantMap[target.uuid] = CachedName(tick, component)
        return component
    }

    private fun getSortedEntries(config: TablistConfig, tick: Long): List<ViewerSession> {
        val key = SortCacheKey(config.sortMode, config.sortPlaceholder)
        val cached = sortedListCache[key]
        if (cached != null && cached.tick == tick) {
            return cached.entries
        }
        val sorted = TabPlayerSorter.sort(engine.viewers.all(), config, engine, preserveOrderWhenNone = true)
        sortedListCache[key] = CachedOrder(tick, sorted)
        return sorted
    }

    private class PublishedBatch(
        val batch: CachedRenderedBatch,
        val tick: Long,
        val generation: Long,
    )

    private class BatchSlot(
        val sortMode: TabSortMode,
        val sortPlaceholder: String,
        val format: String,
        val supportsObjects: Boolean,
    ) {
        val building = AtomicBoolean(false)

        @Volatile
        var published: PublishedBatch? = null

        fun matches(config: TablistConfig, supportsObjects: Boolean): Boolean =
            this.supportsObjects == supportsObjects &&
                this.sortMode == config.sortMode &&
                (this.format === config.playerFormat || this.format == config.playerFormat) &&
                (this.sortPlaceholder === config.sortPlaceholder || this.sortPlaceholder == config.sortPlaceholder)
    }

    private data class NameVariantKey(
        val format: String,
        val supportsObjects: Boolean,
    )

    private class CachedName(
        val tick: Long,
        val component: Component,
    )

    private data class SortCacheKey(
        val sortMode: TabSortMode,
        val sortPlaceholder: String,
    )

    private class CachedOrder(val tick: Long, val entries: List<ViewerSession>)

    private data class RenderedBatchKey(
        val sortMode: TabSortMode,
        val sortPlaceholder: String,
        val format: String,
        val supportsObjects: Boolean,
    )

    private companion object {
        const val MAX_CACHE_KEYS = 64
        const val MAX_NAME_VARIANTS = 32
        const val MIN_NAME_CACHE_SIZE = 4096
    }
}

internal class CachedRenderedBatch(
    val id: Long,
    val prevBatchId: Long,
    val sortMode: TabSortMode,
    val sortPlaceholder: String,
    val format: String,
    val supportsObjects: Boolean,
    val entries: List<ViewerSession>,
    val names: List<Component>,
    val indexByUuid: Map<UUID, Int>,
    private val deltaWithOrder: List<TabPlayerUpdate>? = null,
    private val deltaNoOrder: List<TabPlayerUpdate>? = null,
) {
    @Volatile
    private var cachedFullWithOrder: List<TabPlayerUpdate>? = null

    @Volatile
    private var cachedFullNoOrder: List<TabPlayerUpdate>? = null

    fun deltaUpdates(includeOrder: Boolean): List<TabPlayerUpdate>? =
        if (includeOrder) deltaWithOrder else deltaNoOrder

    fun fullUpdates(includeOrder: Boolean): List<TabPlayerUpdate> {
        val existing = if (includeOrder) cachedFullWithOrder else cachedFullNoOrder
        if (existing != null) return existing
        val hasFormat = names.isNotEmpty()
        if (!hasFormat && !includeOrder) {
            val empty = emptyList<TabPlayerUpdate>()
            cachedFullNoOrder = empty
            return empty
        }
        val total = entries.size
        val built = ArrayList<TabPlayerUpdate>(total)
        for (i in entries.indices) {
            built.add(
                TabPlayerUpdate(
                    target = entries[i].uuid,
                    displayName = if (hasFormat) names[i] else null,
                    updateDisplayName = hasFormat,
                    listOrder = if (includeOrder) total - i else 0,
                    updateListOrder = includeOrder,
                ),
            )
        }
        if (includeOrder) cachedFullWithOrder = built else cachedFullNoOrder = built
        return built
    }
}
