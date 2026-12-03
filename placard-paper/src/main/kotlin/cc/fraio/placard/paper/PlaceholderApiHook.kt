package cc.fraio.placard.paper

import cc.fraio.placard.api.placeholder.PlaceholderValue
import cc.fraio.placard.api.viewer.ViewerSession
import me.clip.placeholderapi.PlaceholderAPI
import net.kyori.adventure.text.minimessage.MiniMessage
import org.bukkit.Bukkit
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class PlaceholderApiHook {
    private val miniMessage = MiniMessage.miniMessage()
    private val cache = ConcurrentHashMap<UUID, ConcurrentHashMap<String, PlaceholderValue>>()

    fun resolve(viewer: ViewerSession, rawKey: String): PlaceholderValue? {
        val player = Bukkit.getPlayer(viewer.uuid) ?: return null
        if (!Bukkit.isOwnedByCurrentRegion(player)) {
            return cache[viewer.uuid]?.get(rawKey)
        }
        val token = "%$rawKey%"
        val result = runCatching { PlaceholderAPI.setPlaceholders(player, token) }.getOrNull()
            ?: return cache[viewer.uuid]?.get(rawKey)
        if (result == token) return null

        val hasLegacy = result.indexOf('§') >= 0 || result.indexOf('&') >= 0
        val value = if (hasLegacy) {
            PlaceholderValue(miniMessage.escapeTags(result), trustedMiniMessage = true)
        } else {
            PlaceholderValue(result, trustedMiniMessage = false)
        }
        cache.computeIfAbsent(viewer.uuid) { ConcurrentHashMap(4) }[rawKey] = value
        return value
    }

    fun clear(uuid: UUID) {
        cache.remove(uuid)
    }

    fun clearAll() {
        cache.clear()
    }
}
