package cc.fraio.placard.paper

import cc.fraio.placard.core.text.SkinLookupBackend
import cc.fraio.placard.core.text.SkinProfile
import com.destroystokyo.paper.profile.PlayerProfile
import org.bukkit.Bukkit
import java.util.UUID

class PaperSkinLookupBackend : SkinLookupBackend {
    override fun lookupImmediate(key: String): SkinProfile? {
        val online = parseUuidOrNull(key)?.let { Bukkit.getPlayer(it) }
            ?: Bukkit.getPlayerExact(key)
        return online?.let { fromProfile(it.playerProfile) }
    }

    private fun parseUuidOrNull(key: String): UUID? {
        if (key.length != 36 || key[8] != '-' || key[13] != '-' || key[18] != '-' || key[23] != '-') {
            return null
        }
        return runCatching { UUID.fromString(key) }.getOrNull()
    }

    override fun lookupByName(name: String): SkinProfile? {
        if (!isValidMinecraftName(name)) return null
        val online = Bukkit.getPlayerExact(name)
        if (online != null) {
            return fromProfile(online.playerProfile)
        }
        val profile = Bukkit.createProfile(name)
        return if (profile.complete(true)) fromProfile(profile) else null
    }

    private fun isValidMinecraftName(name: String): Boolean {
        if (name.isEmpty() || name.length > 16) return false
        for (i in name.indices) {
            val c = name[i]
            val ok = (c in 'a'..'z') || (c in 'A'..'Z') || (c in '0'..'9') || c == '_'
            if (!ok) return false
        }
        return true
    }

    override fun lookupByUuid(uuid: UUID): SkinProfile? {
        val online = Bukkit.getPlayer(uuid)
        if (online != null) {
            return fromProfile(online.playerProfile)
        }
        val profile = Bukkit.createProfile(uuid)
        return if (profile.complete(true)) fromProfile(profile) else null
    }

    private fun fromProfile(profile: PlayerProfile): SkinProfile {
        val textures = profile.properties.firstOrNull { it.name == "textures" }
        return SkinProfile(
            name = profile.name,
            uuid = profile.id,
            textureValue = textures?.value,
            textureSignature = textures?.signature,
        )
    }
}
