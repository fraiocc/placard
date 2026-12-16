package cc.fraio.placard.velocity

import org.spongepowered.configurate.ConfigurationNode
import org.spongepowered.configurate.yaml.NodeStyle
import org.spongepowered.configurate.yaml.YamlConfigurationLoader
import java.nio.file.Files
import java.nio.file.Path

data class VelocitySpriteIcon(
    val alias: String,
    val atlas: String,
    val sprite: String,
    val fallback: String,
)

data class VelocityMotdVersionConfig(
    val enabled: Boolean = false,
    val text: String = "<red>1.21.11 - 26.x</red>",
    val forceShow: Boolean = false,
)

data class VelocityMotdEntry(
    val line1: String = "",
    val line2: String = "",
    val weight: Int = 1,
    val hover: List<String>? = null,
    val icon: String? = null,
    val version: VelocityMotdVersionConfig? = null,
)

data class VelocityMaintenanceConfig(
    val line1: String = "<center><red><bold>MAINTENANCE MODE</bold></red></center>",
    val line2: String = "<center><gray>We will be back shortly.</gray></center>",
    val versionText: String = "<red>Maintenance</red>",
    val blockJoin: Boolean = false,
    val kickMessage: String = "<red><bold>Server Maintenance</bold></red>\n<gray>Please check back shortly.",
    val hover: List<String> = listOf(
        "<red><bold>Server Maintenance</bold></red>",
        "<gray>Please check back soon.",
    ),
    val icon: String? = null,
)

data class VelocityMotdConfig(
    val enabled: Boolean = true,
    val maintenance: Boolean = false,
    val hidePlayers: Boolean = false,
    val justXMore: Int = 0,
    val maxPlayers: Int = -1,
    val fakePlayersAdd: Int = 0,
    val legacyAmpersandSupport: Boolean = true,
    val icon: String = "",
    val version: VelocityMotdVersionConfig = VelocityMotdVersionConfig(),
    val hover: List<String> = emptyList(),
    val entries: List<VelocityMotdEntry> = emptyList(),
    val maintenanceMotd: VelocityMaintenanceConfig = VelocityMaintenanceConfig(),
    val spriteIcons: Map<String, VelocitySpriteIcon> = emptyMap(),
) {
    companion object {
        fun loadOrCreate(dataDir: Path): VelocityMotdConfig {
            Files.createDirectories(dataDir.resolve("motd-icons"))
            val motdFile = dataDir.resolve("motd.yml")
            if (!Files.exists(motdFile)) {
                Files.writeString(motdFile, defaultMotdYaml())
            }
            val iconsFile = dataDir.resolve("icons.yml")
            if (!Files.exists(iconsFile)) {
                Files.writeString(iconsFile, defaultIconsYaml())
            }

            val motdRoot = yamlLoader(motdFile).load()
            val iconsRoot = yamlLoader(iconsFile).load()
            val icons = parseIcons(iconsRoot)
            return parseMotd(motdRoot, icons)
        }

        fun saveMaintenanceFlag(dataDir: Path, maintenance: Boolean) {
            val motdFile = dataDir.resolve("motd.yml")
            if (!Files.exists(motdFile)) {
                Files.writeString(motdFile, defaultMotdYaml())
            }
            val loader = yamlLoader(motdFile)
            val root = loader.load()
            root.node("maintenance").set(maintenance)
            loader.save(root)
        }

        private fun yamlLoader(path: Path): YamlConfigurationLoader =
            YamlConfigurationLoader.builder()
                .path(path)
                .nodeStyle(NodeStyle.BLOCK)
                .build()

        private fun parseIcons(root: ConfigurationNode): Map<String, VelocitySpriteIcon> {
            val iconsNode = root.node("icons")
            if (iconsNode.virtual() || !iconsNode.isMap) return emptyMap()
            val out = LinkedHashMap<String, VelocitySpriteIcon>()
            for ((key, child) in iconsNode.childrenMap()) {
                val type = child.node("type").getString("sprite")?.lowercase() ?: "sprite"
                val alias = key.toString()
                val fallback = child.node("fallback").getString("") ?: ""
                if (type == "sprite") {
                    val atlas = child.node("atlas").getString("minecraft:items") ?: "minecraft:items"
                    val sprite = child.node("sprite").string?.trim().orEmpty()
                    if (sprite.isNotEmpty()) {
                        out[alias] = VelocitySpriteIcon(alias, atlas, sprite, fallback)
                    }
                } else if (type == "head" && fallback.isNotEmpty()) {
                    out[alias] = VelocitySpriteIcon(alias, "", "", fallback)
                }
            }
            return out
        }

        private fun parseMotd(root: ConfigurationNode, icons: Map<String, VelocitySpriteIcon>): VelocityMotdConfig {
            val enabled = root.node("enabled").getBoolean(true)
            val maintenance = root.node("maintenance").getBoolean(false)
            val hidePlayers = root.node("hide-players").getBoolean(false)
            val justXMore = root.node("just-x-more").getInt(0).coerceAtLeast(0)
            val maxPlayers = root.node("max-players").getInt(-1)
            val fakePlayersAdd = root.node("fake-players-add").getInt(0)
            val legacyAmp = root.node("legacy-ampersand").getBoolean(true)
            val icon = root.node("icon").getString("")?.trim().orEmpty()
            val version = parseVersion(root.node("version"))
            val hover = root.node("hover").getList(String::class.java, emptyList()) ?: emptyList()

            val entriesNode = root.node("entries")
            val entries = if (!entriesNode.virtual() && entriesNode.isList) {
                entriesNode.childrenList().mapNotNull { child ->
                    val l1 = child.node("line1").string ?: ""
                    val l2 = child.node("line2").string ?: ""
                    if (l1.isEmpty() && l2.isEmpty()) return@mapNotNull null
                    val weight = child.node("weight").getInt(1).coerceAtLeast(1)
                    val entryHover = if (child.node("hover").virtual()) {
                        null
                    } else {
                        child.node("hover").getList(String::class.java, emptyList()) ?: emptyList()
                    }
                    val entryIcon = child.node("icon").string?.trim()?.takeIf { it.isNotEmpty() }
                    val entryVersion = if (child.node("version").virtual()) null else parseVersion(child.node("version"))
                    VelocityMotdEntry(l1, l2, weight, entryHover, entryIcon, entryVersion)
                }
            } else {
                emptyList()
            }

            val mNode = root.node("maintenance-motd")
            val maintenanceMotd = VelocityMaintenanceConfig(
                line1 = mNode.node("line1").getString("<center><red><bold>MAINTENANCE MODE</bold></red></center>")
                    ?: "<center><red><bold>MAINTENANCE MODE</bold></red></center>",
                line2 = mNode.node("line2").getString("<center><gray>We will be back shortly.</gray></center>")
                    ?: "<center><gray>We will be back shortly.</gray></center>",
                versionText = mNode.node("version-text").getString("<red>Maintenance</red>") ?: "<red>Maintenance</red>",
                blockJoin = mNode.node("block-join").getBoolean(false),
                kickMessage = mNode.node("kick-message").getString("<red><bold>Server Maintenance</bold></red>\n<gray>Please check back shortly.")
                    ?: "<red><bold>Server Maintenance</bold></red>\n<gray>Please check back shortly.",
                hover = mNode.node("hover").getList(String::class.java, listOf(
                    "<red><bold>Server Maintenance</bold></red>",
                    "<gray>Please check back soon.",
                )) ?: emptyList(),
                icon = mNode.node("icon").string?.trim()?.takeIf { it.isNotEmpty() },
            )

            return VelocityMotdConfig(
                enabled = enabled,
                maintenance = maintenance,
                hidePlayers = hidePlayers,
                justXMore = justXMore,
                maxPlayers = maxPlayers,
                fakePlayersAdd = fakePlayersAdd,
                legacyAmpersandSupport = legacyAmp,
                icon = icon,
                version = version,
                hover = hover,
                entries = entries,
                maintenanceMotd = maintenanceMotd,
                spriteIcons = icons,
            )
        }

        private fun parseVersion(node: ConfigurationNode): VelocityMotdVersionConfig =
            VelocityMotdVersionConfig(
                enabled = node.node("enabled").getBoolean(false),
                text = node.node("text").getString("<red>1.21.11 - 26.x</red>") ?: "<red>1.21.11 - 26.x</red>",
                forceShow = node.node("force-show").getBoolean(false),
            )

        private fun defaultIconsYaml(): String = """
            icons:
              coin:
                type: sprite
                atlas: "minecraft:items"
                sprite: "minecraft:item/gold_nugget"
                fallback: "<gold>[C]</gold>"
        """.trimIndent() + "\n"

        private fun defaultMotdYaml(): String = """
            # Placard Velocity Proxy MOTD configuration.
            # Supports MiniMessage, RGB gradients, <center>...</center>,
            # and 1.21.9+ atlas sprites (<icon:alias> or <sprite:atlas:sprite>).
            # Placeholders: <ph:online>, <ph:network_online>, <ph:max_players>, <ph:server_online:<name>>
            enabled: true
            maintenance: false
            legacy-ampersand: true

            hide-players: false
            just-x-more: 1
            max-players: -1
            fake-players-add: 0

            # Leave empty for default server-icon.png, set "random" to rotate PNGs from motd-icons/,
            # or set a filename inside motd-icons/ (must be 64x64 PNG).
            icon: ""

            version:
              enabled: false
              text: "<aqua>1.21.11 - 26.x</aqua>"
              force-show: false

            hover:
              - "<gradient:#8fa8ff:#9ad1c4><bold>PLACARD NETWORK</bold></gradient>"
              - "<gray>Online: <white><ph:online></white>/<white><ph:max_players></white>"

            entries:
              - weight: 1
                line1: "<center><icon:coin> <gradient:#8fa8ff:#9ad1c4><bold>PLACARD NETWORK</bold></gradient> <sprite:minecraft:items:item/diamond></center>"
                line2: "<center><gray>1.21.9+ Native Sprite MOTD <dark_gray>•</dark_gray> <white><ph:online></white> online</gray></center>"
              - weight: 1
                line1: "<center><gold><bold>PLACARD NETWORK</bold></gold></center>"
                line2: "<center><gray>Modern Paper & Folia Network <dark_gray>•</dark_gray> <white><ph:online></white> online</gray></center>"

            maintenance-motd:
              line1: "<center><red><bold>MAINTENANCE MODE</bold></red></center>"
              line2: "<center><gray>We will be back shortly.</gray></center>"
              version-text: "<red>Maintenance</red>"
              block-join: false
              kick-message: "<red><bold>Server Maintenance</bold></red>\n<gray>Please check back shortly."
              hover:
                - "<red><bold>Server Maintenance</bold></red>"
                - "<gray>Please check back soon."
        """.trimIndent() + "\n"
    }
}
