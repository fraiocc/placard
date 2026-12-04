package cc.fraio.placard.paper

import cc.fraio.placard.api.placeholder.PlaceholderValue
import cc.fraio.placard.api.viewer.ViewerSession
import me.clip.placeholderapi.PlaceholderAPI
import net.kyori.adventure.text.minimessage.MiniMessage
import org.bukkit.Bukkit
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class PlaceholderApiHook(
    private val currentTick: () -> Long = { -1L },
) {
    private val miniMessage = MiniMessage.miniMessage()
    private val cache = ConcurrentHashMap<UUID, ConcurrentHashMap<String, CachedPapiEntry>>()
    private val tokenCache = ConcurrentHashMap<String, String>(64)

    fun resolve(viewer: ViewerSession, rawKey: String): PlaceholderValue? {
        val tick = currentTick()
        val viewerCache = cache[viewer.uuid]
        val existing = viewerCache?.get(rawKey)
        if (existing != null && tick >= 0L && existing.tick == tick) {
            return existing.value
        }

        val player = Bukkit.getPlayer(viewer.uuid) ?: return null
        if (!Bukkit.isOwnedByCurrentRegion(player)) {
            return existing?.value
        }
        val token = tokenCache.computeIfAbsent(rawKey) { "%$it%" }
        val result = runCatching { PlaceholderAPI.setPlaceholders(player, token) }.getOrNull()
            ?: return existing?.value
        if (result == token) {
            if (tick >= 0L) {
                val map = viewerCache ?: cache.computeIfAbsent(viewer.uuid) { ConcurrentHashMap(4) }
                map[rawKey] = CachedPapiEntry(tick, null)
            }
            return null
        }

        val hasLegacy = result.indexOf('§') >= 0 || result.indexOf('&') >= 0
        val value = if (existing?.value != null && existing.value.text == result && !hasLegacy) {
            existing.value
        } else if (hasLegacy) {
            PlaceholderValue(miniMessage.escapeTags(result), trustedMiniMessage = true)
        } else {
            PlaceholderValue(result, trustedMiniMessage = false)
        }
        val map = viewerCache ?: cache.computeIfAbsent(viewer.uuid) { ConcurrentHashMap(4) }
        map[rawKey] = CachedPapiEntry(tick, value)
        return value
    }

    fun clear(uuid: UUID) {
        cache.remove(uuid)
    }

    fun clearAll() {
        cache.clear()
        tokenCache.clear()
    }

    private class CachedPapiEntry(
        val tick: Long,
        val value: PlaceholderValue?,
    )
}
