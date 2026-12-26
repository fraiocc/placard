package cc.fraio.placard.surface.tablist

import cc.fraio.placard.api.viewer.ViewerSession
import cc.fraio.placard.core.PlacardEngine
import cc.fraio.placard.core.viewer.ViewerSessionImpl

internal object TabPlayerSorter {
    private val ALPHABETICAL_COMPARATOR = Comparator<ViewerSession> { a, b ->
        lowerNameOf(a).compareTo(lowerNameOf(b))
    }

    private val PRIORITY_COMPARATOR = compareByDescending<PriorityEntry> { it.priority }
        .thenBy { it.lowerName }

    private val SCORED_COMPARATOR = compareByDescending<ScoredEntry> { it.score }
        .thenBy { it.lowerName }

    fun lowerNameOf(session: ViewerSession): String =
        (session as? ViewerSessionImpl)?.nameLower ?: session.name.lowercase()

    fun sort(
        all: Collection<ViewerSession>,
        config: TablistConfig,
        engine: PlacardEngine,
        preserveOrderWhenNone: Boolean,
    ): List<ViewerSession> = when (config.sortMode) {
        TabSortMode.NONE -> if (preserveOrderWhenNone) {
            if (all is List<*>) {
                @Suppress("UNCHECKED_CAST")
                all as List<ViewerSession>
            } else {
                all.toList()
            }
        } else {
            sortAlphabetical(all)
        }
        TabSortMode.ALPHABETICAL -> sortAlphabetical(all)
        TabSortMode.PROFILE_PRIORITY -> {
            val indexed = ArrayList<PriorityEntry>(all.size)
            for (session in all) {
                indexed.add(PriorityEntry(session, session.activeProfile?.priority ?: Int.MIN_VALUE, lowerNameOf(session)))
            }
            indexed.sortWith(PRIORITY_COMPARATOR)
            val result = ArrayList<ViewerSession>(indexed.size)
            for (entry in indexed) result.add(entry.session)
            result
        }
        TabSortMode.GROUP_WEIGHT -> sortByNumericPlaceholder(all, "group_weight", engine)
        TabSortMode.PLACEHOLDER -> {
            val phKey = config.sortPlaceholder.trim()
                .removePrefix("<ph:")
                .removeSuffix(">")
                .removePrefix("%")
                .removeSuffix("%")
                .trim()
            if (phKey.isEmpty()) sortAlphabetical(all) else sortByNumericPlaceholder(all, phKey, engine)
        }
    }

    private fun sortAlphabetical(all: Collection<ViewerSession>): List<ViewerSession> {
        val sorted = ArrayList<ViewerSession>(all)
        sorted.sortWith(ALPHABETICAL_COMPARATOR)
        return sorted
    }

    private fun sortByNumericPlaceholder(
        all: Collection<ViewerSession>,
        phKey: String,
        engine: PlacardEngine,
    ): List<ViewerSession> {
        val scored = ArrayList<ScoredEntry>(all.size)
        for (session in all) {
            val score = engine.placeholders.resolve(session, phKey)?.text?.toDoubleOrNull()?.takeIf { it.isFinite() } ?: 0.0
            scored.add(ScoredEntry(session, score, lowerNameOf(session)))
        }
        scored.sortWith(SCORED_COMPARATOR)
        val result = ArrayList<ViewerSession>(scored.size)
        for (entry in scored) result.add(entry.session)
        return result
    }

    private class PriorityEntry(
        val session: ViewerSession,
        val priority: Int,
        val lowerName: String,
    )

    private class ScoredEntry(
        val session: ViewerSession,
        val score: Double,
        val lowerName: String,
    )
}
