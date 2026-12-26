package cc.fraio.placard.surface.tablist

import cc.fraio.placard.api.viewer.ViewerSession
import cc.fraio.placard.core.PlacardEngine
import cc.fraio.placard.core.packet.TabPlayerUpdate
import cc.fraio.placard.core.packet.TeamAction
import cc.fraio.placard.core.packet.TeamSpec
import java.util.UUID

internal class TabPlayerListRenderer(
    private val engine: PlacardEngine,
    private val batchCache: TablistBatchCache,
) {
    class ViewerState(
        var lastBatch: CachedRenderedBatch? = null,
        var lastSortTeams: MutableMap<UUID, String>? = null,
    )

    fun tick(
        viewer: ViewerSession,
        config: TablistConfig,
        state: ViewerState,
        pending: MutableSet<UUID>,
        tick: Long,
    ) {
        val useListOrder = config.sortMode != TabSortMode.NONE && viewer.capabilities.supportsListOrder
        val nametagOwnsTeams = viewer.isSurfaceEnabled("nametag") && viewer.activeProfile?.surfaceConfig("nametag") != null
        val useLegacySortTeams = config.sortMode != TabSortMode.NONE && !viewer.capabilities.supportsListOrder && !nametagOwnsTeams
        if (!useLegacySortTeams) {
            clearSortTeams(viewer.uuid, state)
        }

        if (!config.hasPlayerFormat && config.sortMode == TabSortMode.NONE) {
            resetPlayerInfo(viewer, state)
            state.lastBatch = null
            drainAll(pending)
            return
        }

        val batch = batchCache.getRenderedBatch(viewer, config, viewer.capabilities.supportsObjectComponents, tick)
        val prevBatch = state.lastBatch

        if (prevBatch === batch && pending.isEmpty()) {
            return
        }

        if (prevBatch === batch && pending.isNotEmpty()) {
            val hasFormat = batch.names.isNotEmpty()
            if (!hasFormat && !useListOrder) {
                drainAll(pending)
                return
            }
            val resyncUpdates = ArrayList<TabPlayerUpdate>(pending.size)
            val total = batch.entries.size
            val iter = pending.iterator()
            while (iter.hasNext()) {
                val targetUuid = iter.next()
                iter.remove()
                val idx = batch.indexByUuid[targetUuid] ?: continue
                resyncUpdates += TabPlayerUpdate(
                    target = targetUuid,
                    displayName = if (hasFormat) batch.names[idx] else null,
                    updateDisplayName = hasFormat,
                    listOrder = if (useListOrder) total - idx else 0,
                    updateListOrder = useListOrder,
                )
            }
            if (resyncUpdates.isNotEmpty()) {
                engine.packetBackend.tab.sendPlayerInfoBatch(viewer.uuid, resyncUpdates)
            }
            return
        }

        if (prevBatch == null && !useLegacySortTeams) {
            val full = batch.fullUpdates(useListOrder)
            if (full.isNotEmpty()) {
                engine.packetBackend.tab.sendPlayerInfoBatch(viewer.uuid, full)
            }
            if (pending.isNotEmpty()) {
                for (entry in batch.entries) {
                    pending.remove(entry.uuid)
                }
            }
            state.lastBatch = batch
            return
        }

        if (prevBatch != null && prevBatch.id == batch.prevBatchId && pending.isEmpty() && !useLegacySortTeams) {
            val delta = batch.deltaUpdates(useListOrder)
            if (delta != null) {
                if (delta.isNotEmpty()) {
                    engine.packetBackend.tab.sendPlayerInfoBatch(viewer.uuid, delta)
                }
                state.lastBatch = batch
                return
            }
        }

        val entries = batch.entries
        val names = batch.names
        val total = entries.size
        val prevTotal = prevBatch?.entries?.size ?: 0
        val prevHadOrder = prevBatch != null && prevBatch.sortMode != TabSortMode.NONE && viewer.capabilities.supportsListOrder
        val hasFormat = names.isNotEmpty()
        val prevHasFormat = prevBatch != null && prevBatch.names.isNotEmpty()
        val nameReset = prevHasFormat && !hasFormat
        val orderReset = prevHadOrder && !useListOrder

        val updates = ArrayList<TabPlayerUpdate>()
        var legacyTeamCreates: ArrayList<Pair<String, String>>? = null

        for (i in entries.indices) {
            val target = entries[i]
            val displayName = if (hasFormat) names[i] else null
            val forced = pending.remove(target.uuid)
            val prevIdx = prevBatch?.indexByUuid?.get(target.uuid)
            val prevName = if (prevHasFormat && prevIdx != null) prevBatch.names[prevIdx] else null
            val nameChanged = (hasFormat && (forced || prevName == null || (prevName !== displayName && prevName != displayName))) ||
                (nameReset && prevIdx != null)

            var orderChanged = false
            var newOrder = 0
            if (useListOrder) {
                newOrder = total - i
                val prevOrder = if (prevIdx != null && prevHadOrder) prevTotal - prevIdx else Int.MIN_VALUE
                if (forced || prevOrder != newOrder) {
                    orderChanged = true
                }
            } else if (orderReset && prevIdx != null) {
                newOrder = 0
                orderChanged = true
            } else if (useLegacySortTeams) {
                val teamName = "plcd_s_${i.toString().padStart(4, '0')}"
                val sortTeams = state.lastSortTeams ?: HashMap<UUID, String>().also { state.lastSortTeams = it }
                val prevTeam = sortTeams[target.uuid]
                if (prevTeam != teamName) {
                    if (prevTeam != null) {
                        engine.packetBackend.scoreboard.sendTeam(
                            viewer.uuid,
                            TeamSpec(name = prevTeam, action = TeamAction.REMOVE),
                        )
                    }
                    sortTeams[target.uuid] = teamName
                    if (legacyTeamCreates == null) legacyTeamCreates = ArrayList(4)
                    legacyTeamCreates.add(teamName to target.name)
                }
            }

            if (nameChanged || orderChanged) {
                updates += TabPlayerUpdate(
                    target = target.uuid,
                    displayName = if (nameChanged) displayName else null,
                    updateDisplayName = nameChanged,
                    listOrder = newOrder,
                    updateListOrder = orderChanged,
                )
            }
        }

        pruneOfflineSortTeams(viewer.uuid, state, batch)
        if (legacyTeamCreates != null) {
            for ((teamName, playerName) in legacyTeamCreates) {
                engine.packetBackend.scoreboard.sendTeam(
                    viewer.uuid,
                    TeamSpec(
                        name = teamName,
                        action = TeamAction.CREATE,
                        entries = listOf(playerName),
                    ),
                )
            }
        }

        if (updates.isNotEmpty()) {
            engine.packetBackend.tab.sendPlayerInfoBatch(viewer.uuid, updates)
        }

        state.lastBatch = batch
    }

    fun clear(viewer: ViewerSession, state: ViewerState, pending: MutableSet<UUID>) {
        resetPlayerInfo(viewer, state)
        state.lastBatch = null
        drainAll(pending)
        clearSortTeams(viewer.uuid, state)
    }

    fun clearForLayout(viewerUuid: UUID, state: ViewerState) {
        if (state.lastBatch != null) {
            state.lastBatch = null
            clearSortTeams(viewerUuid, state)
        }
    }

    fun clearSortTeams(viewerUuid: UUID, state: ViewerState) {
        val sortTeams = state.lastSortTeams ?: return
        if (sortTeams.isEmpty()) return
        for (oldTeam in sortTeams.values) {
            engine.packetBackend.scoreboard.sendTeam(
                viewerUuid,
                TeamSpec(name = oldTeam, action = TeamAction.REMOVE),
            )
        }
        sortTeams.clear()
    }

    private fun resetPlayerInfo(viewer: ViewerSession, state: ViewerState) {
        val prevBatch = state.lastBatch ?: return
        val prevEntries = prevBatch.entries
        if (prevEntries.isEmpty()) return
        val resetNames = prevBatch.names.isNotEmpty()
        val resetOrder = prevBatch.sortMode != TabSortMode.NONE && viewer.capabilities.supportsListOrder
        if (!resetNames && !resetOrder) return
        val resetUpdates = prevEntries.map { target ->
            TabPlayerUpdate(
                target = target.uuid,
                displayName = null,
                updateDisplayName = resetNames,
                listOrder = 0,
                updateListOrder = resetOrder,
            )
        }
        engine.packetBackend.tab.sendPlayerInfoBatch(viewer.uuid, resetUpdates)
    }

    private fun pruneOfflineSortTeams(viewerUuid: UUID, state: ViewerState, batch: CachedRenderedBatch) {
        val sortTeams = state.lastSortTeams ?: return
        if (sortTeams.isEmpty()) return
        val iterator = sortTeams.entries.iterator()
        while (iterator.hasNext()) {
            val (uuid, teamName) = iterator.next()
            if (uuid !in batch.indexByUuid) {
                iterator.remove()
                engine.packetBackend.scoreboard.sendTeam(
                    viewerUuid,
                    TeamSpec(name = teamName, action = TeamAction.REMOVE),
                )
            }
        }
    }

    private fun drainAll(pending: MutableSet<UUID>) {
        val iter = pending.iterator()
        while (iter.hasNext()) {
            iter.next()
            iter.remove()
        }
    }
}
