package cc.fraio.placard.paper

import cc.fraio.placard.api.placeholder.PlaceholderValue
import cc.fraio.placard.api.viewer.ViewerSession
import me.clip.placeholderapi.PlaceholderAPI
import net.kyori.adventure.text.minimessage.MiniMessage
import org.bukkit.Bukkit

class PlaceholderApiHook {
    private val miniMessage = MiniMessage.miniMessage()

    fun resolve(viewer: ViewerSession, rawKey: String): PlaceholderValue? {
        val player = Bukkit.getPlayer(viewer.uuid) ?: return null
        val token = "%$rawKey%"
        val result = PlaceholderAPI.setPlaceholders(player, token)
        if (result == token) return null

        val hasLegacy = result.indexOf('§') >= 0 || result.indexOf('&') >= 0
        if (hasLegacy) {
            return PlaceholderValue(miniMessage.escapeTags(result), trustedMiniMessage = true)
        }
        return PlaceholderValue(result, trustedMiniMessage = false)
    }
}
