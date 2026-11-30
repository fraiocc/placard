package cc.fraio.placard.paper

import cc.fraio.placard.core.text.SkinLookupBackend
import cc.fraio.placard.core.text.SkinProfile
import com.destroystokyo.paper.profile.PlayerProfile
import org.bukkit.Bukkit
import java.util.UUID

class PaperSkinLookupBackend : SkinLookupBackend {
    override fun lookupImmediate(key: String): SkinProfile? {
        val online = runCatching { UUID.fromString(key) }.getOrNull()?.let { Bukkit.getPlayer(it) }
            ?: Bukkit.getPlayerExact(key)
        return online?.let { fromProfile(it.playerProfile) }
    }

    override fun lookupByName(name: String): SkinProfile? {
        val online = Bukkit.getPlayerExact(name)
        if (online != null) {
            return fromProfile(online.playerProfile)
        }
        val profile = Bukkit.createProfile(name)
        return if (profile.complete(true)) {
            fromProfile(profile)
        } else {
            SkinProfile(name = name, uuid = null, textureValue = null)
        }
    }

    override fun lookupByUuid(uuid: UUID): SkinProfile? {
        val online = Bukkit.getPlayer(uuid)
        if (online != null) {
            return fromProfile(online.playerProfile)
        }
        val profile = Bukkit.createProfile(uuid)
        return if (profile.complete(true)) {
            fromProfile(profile)
        } else {
            SkinProfile(name = null, uuid = uuid, textureValue = null)
        }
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
