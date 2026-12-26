package cc.fraio.placard.paper

import cc.fraio.placard.api.placeholder.PlaceholderValue
import cc.fraio.placard.api.viewer.ViewerSession
import me.clip.placeholderapi.PlaceholderAPI
import net.kyori.adventure.text.minimessage.MiniMessage
import org.bukkit.Bukkit
import org.bukkit.entity.Player
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class PlaceholderApiHook(
    private val currentTick: () -> Long = { -1L },
) {
    private val miniMessage = MiniMessage.miniMessage()
    private val cache = ConcurrentHashMap<UUID, ConcurrentHashMap<String, CachedPapiEntry>>()
    private val tokenCache = ConcurrentHashMap<String, String>(64)
    private val activeKeys = ConcurrentHashMap.newKeySet<String>()

    fun resolve(viewer: ViewerSession, rawKey: String): PlaceholderValue? {
        val tick = currentTick()
        val viewerCache = cache[viewer.uuid]
        val existing = viewerCache?.get(rawKey)
        if (existing != null && tick >= 0L && existing.tick == tick) {
            return existing.value
        }

        val player = Bukkit.getPlayer(viewer.uuid) ?: return null
        if (!Bukkit.isOwnedByCurrentRegion(player)) {
            if (activeKeys.size < MAX_ACTIVE_KEYS) {
                activeKeys.add(rawKey)
            }
            return existing?.value
        }
        return evaluateAndCache(player, viewer.uuid, viewerCache, rawKey, existing, tick)
    }

    fun refreshPlayer(player: Player) {
        if (activeKeys.isEmpty()) return
        val uuid = player.uniqueId
        val tick = currentTick()
        var viewerCache = cache[uuid]
        for (rawKey in activeKeys) {
            val existing = viewerCache?.get(rawKey)
            if (existing != null && tick >= 0L && existing.tick == tick) continue
            evaluateAndCache(player, uuid, viewerCache, rawKey, existing, tick)
            if (viewerCache == null) {
                viewerCache = cache[uuid]
            }
        }
    }

    private fun evaluateAndCache(
        player: Player,
        uuid: UUID,
        viewerCache: ConcurrentHashMap<String, CachedPapiEntry>?,
        rawKey: String,
        existing: CachedPapiEntry?,
        tick: Long,
    ): PlaceholderValue? {
        val token = tokenCache[rawKey] ?: "%$rawKey%".also {
            if (tokenCache.size < MAX_TOKEN_CACHE_SIZE) {
                tokenCache.putIfAbsent(rawKey, it)
            }
        }
        val result = runCatching { PlaceholderAPI.setPlaceholders(player, token) }.getOrNull()
            ?: return existing?.value
        if (result == token) {
            if (tick >= 0L) {
                if (existing != null && existing.rawResult == null) {
                    existing.tick = tick
                } else {
                    putViewerEntry(uuid, viewerCache, rawKey, CachedPapiEntry(tick, null, null))
                }
            }
            return null
        }

        if (existing?.value != null && existing.rawResult == result) {
            existing.tick = tick
            return existing.value
        }

        val hasLegacy = result.indexOf('§') >= 0 || result.indexOf('&') >= 0
        val value = if (hasLegacy) {
            PlaceholderValue(miniMessage.escapeTags(result), trustedMiniMessage = true)
        } else {
            PlaceholderValue(result, trustedMiniMessage = false)
        }
        putViewerEntry(uuid, viewerCache, rawKey, CachedPapiEntry(tick, result, value))
        return value
    }

    private fun putViewerEntry(
        uuid: UUID,
        existingMap: ConcurrentHashMap<String, CachedPapiEntry>?,
        key: String,
        entry: CachedPapiEntry,
    ) {
        val map = existingMap ?: cache.computeIfAbsent(uuid) { ConcurrentHashMap(4) }
        if (map.size >= MAX_VIEWER_ENTRIES && !map.containsKey(key)) {
            map.clear()
        }
        map[key] = entry
    }

    fun clear(uuid: UUID) {
        cache.remove(uuid)
    }

    fun clearActiveKeys() {
        activeKeys.clear()
    }

    fun clearAll() {
        cache.clear()
        tokenCache.clear()
        activeKeys.clear()
    }

    private class CachedPapiEntry(
        @Volatile var tick: Long,
        val rawResult: String?,
        val value: PlaceholderValue?,
    )

    private companion object {
        const val MAX_TOKEN_CACHE_SIZE = 512
        const val MAX_VIEWER_ENTRIES = 256
        const val MAX_ACTIVE_KEYS = 256
    }
}
