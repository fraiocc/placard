package cc.fraio.placard.paper

import org.spongepowered.configurate.ConfigurationNode
import org.spongepowered.configurate.yaml.NodeStyle
import org.spongepowered.configurate.yaml.YamlConfigurationLoader
import java.nio.file.Files
import java.nio.file.Path

data class MotdVersionConfig(
    val enabled: Boolean = false,
    val text: String = "<red>1.21.11 - 26.x</red>",
    val forceShow: Boolean = false,
)

data class MotdEntry(
    val line1: String = "",
    val line2: String = "",
    val weight: Int = 1,
    val hover: List<String>? = null,
    val icon: String? = null,
    val version: MotdVersionConfig? = null,
    val contact: String? = null,
)

data class MotdMaintenanceConfig(
    val line1: String = "<center><red><bold>MAINTENANCE MODE</bold></red></center>",
    val line2: String = "<center><gray>We will be back shortly.</gray></center>",
    val versionText: String = "<red>Maintenance</red>",
    val hover: List<String> = listOf(
        "<red><bold>Server Maintenance</bold></red>",
        "<gray>Please check back soon.",
    ),
    val icon: String? = null,
    val contact: String? = null,
)

data class MotdConfig(
    val enabled: Boolean = false,
    val maintenance: Boolean = false,
    val hidePlayers: Boolean = false,
    val justXMore: Int = 0,
    val maxPlayers: Int = -1,
    val fakePlayersAdd: Int = 0,
    val icon: String = "",
    val contact: String = "",
    val version: MotdVersionConfig = MotdVersionConfig(),
    val hover: List<String> = emptyList(),
    val entries: List<MotdEntry> = emptyList(),
    val maintenanceMotd: MotdMaintenanceConfig = MotdMaintenanceConfig(),
) {
    companion object {
        fun loadOrCreate(dataDir: Path): MotdConfig {
            val file = dataDir.resolve("motd.yml")
            Files.createDirectories(dataDir.resolve("motd-icons"))
            if (!Files.exists(file)) {
                Files.writeString(file, defaultYaml())
            }
            val loader = YamlConfigurationLoader.builder()
                .path(file)
                .nodeStyle(NodeStyle.BLOCK)
                .build()
            val root = loader.load()
            return parse(root)
        }

        fun saveMaintenanceFlag(dataDir: Path, maintenance: Boolean) {
            val file = dataDir.resolve("motd.yml")
            if (!Files.exists(file)) {
                Files.writeString(file, defaultYaml())
            }
            val loader = YamlConfigurationLoader.builder()
                .path(file)
                .nodeStyle(NodeStyle.BLOCK)
                .build()
            val root = loader.load()
            root.node("maintenance").set(maintenance)
            loader.save(root)
        }

        fun parse(root: ConfigurationNode): MotdConfig {
            val enabled = root.node("enabled").getBoolean(false)
            val maintenance = root.node("maintenance").getBoolean(false)
            val hidePlayers = root.node("hide-players").getBoolean(false)
            val justXMore = root.node("just-x-more").getInt(0).coerceAtLeast(0)
            val maxPlayers = root.node("max-players").getInt(-1)
            val fakePlayersAdd = root.node("fake-players-add").getInt(0)
            val icon = root.node("icon").getString("")?.trim().orEmpty()
            val contact = root.node("contact").getString("")?.trim().orEmpty()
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
                    val entryContact = child.node("contact").string?.trim()?.takeIf { it.isNotEmpty() }
                    MotdEntry(l1, l2, weight, entryHover, entryIcon, entryVersion, entryContact)
                }
            } else {
                emptyList()
            }

            val mNode = root.node("maintenance-motd")
            val maintenanceMotd = MotdMaintenanceConfig(
                line1 = mNode.node("line1").getString("<center><red><bold>MAINTENANCE MODE</bold></red></center>")
                    ?: "<center><red><bold>MAINTENANCE MODE</bold></red></center>",
                line2 = mNode.node("line2").getString("<center><gray>We will be back shortly.</gray></center>")
                    ?: "<center><gray>We will be back shortly.</gray></center>",
                versionText = mNode.node("version-text").getString("<red>Maintenance</red>") ?: "<red>Maintenance</red>",
                hover = mNode.node("hover").getList(String::class.java, listOf(
                    "<red><bold>Server Maintenance</bold></red>",
                    "<gray>Please check back soon.",
                )) ?: emptyList(),
                icon = mNode.node("icon").string?.trim()?.takeIf { it.isNotEmpty() },
                contact = mNode.node("contact").string?.trim()?.takeIf { it.isNotEmpty() },
            )

            return MotdConfig(
                enabled = enabled,
                maintenance = maintenance,
                hidePlayers = hidePlayers,
                justXMore = justXMore,
                maxPlayers = maxPlayers,
                fakePlayersAdd = fakePlayersAdd,
                icon = icon,
                contact = contact,
                version = version,
                hover = hover,
                entries = entries,
                maintenanceMotd = maintenanceMotd,
            )
        }

        private fun parseVersion(node: ConfigurationNode): MotdVersionConfig =
            MotdVersionConfig(
                enabled = node.node("enabled").getBoolean(false),
                text = node.node("text").getString("<red>1.21.11 - 26.x</red>") ?: "<red>1.21.11 - 26.x</red>",
                forceShow = node.node("force-show").getBoolean(false),
            )

        fun defaultYaml(): String = """
            # Placard Server List MOTD configuration.
            # Supports MiniMessage, RGB gradients, shadows, <center>...</center>,
            # and 1.21.9+ atlas sprites (<icon:alias> or <sprite:atlas:sprite>).
            # Note: Player head object components are not supported by Minecraft in server list MOTD
            # and automatically use their icon fallback text.
            enabled: false
            maintenance: false

            hide-players: false
            just-x-more: 0
            max-players: -1
            fake-players-add: 0

            # Leave empty for default server-icon.png, set "random" to rotate PNGs from motd-icons/,
            # or set a filename inside motd-icons/ (must be 64x64 PNG).
            icon: ""

            # Optional Minecraft 26.4+ server list contact details (URL, Discord, or email).
            # Ignored automatically on pre-26.4 servers.
            contact: ""

            version:
              enabled: false
              text: "<red>1.21.11 - 26.x</red>"
              # When true, forces the client to display the version text in place of the player count.
              force-show: false

            hover:
              - "<gradient:#8fa8ff:#9ad1c4><bold>PLACARD</bold></gradient>"
              - "<gray>Online: <white><ph:online></white>/<white><ph:max_players></white>"
              - "<gray>TPS: <green><ph:tps></green>"

            entries:
              - weight: 1
                line1: "<center><icon:coin> <gradient:#8fa8ff:#9ad1c4><bold>PLACARD</bold></gradient> <sprite:minecraft:items:item/diamond></center>"
                line2: "<center><gray>1.21.9+ Native Sprite MOTD <dark_gray>•</dark_gray> <white><ph:online></white> online</gray></center>"
              - weight: 1
                line1: "<center><gold><bold>PLACARD SERVER</bold></gold></center>"
                line2: "<center><gray>Modern Paper & Folia <dark_gray>•</dark_gray> <green><ph:tps> TPS</green></gray></center>"
              - weight: 1
                line1: "<center><#ff9e64><bold>WEEKEND EVENT</bold></#ff9e64> <yellow>2x XP</yellow></center>"
                line2: "<center><gray>Join now and play with <white><ph:online></white> players!</gray></center>"
                hover:
                  - "<gold><bold>Weekend Event</bold></gold>"
                  - "<yellow>2x XP active right now!"
                version:
                  enabled: true
                  text: "<gold>EVENT 2x XP</gold>"
                  force-show: false

            maintenance-motd:
              line1: "<center><red><bold>MAINTENANCE MODE</bold></red></center>"
              line2: "<center><gray>We will be back shortly.</gray></center>"
              version-text: "<red>Maintenance</red>"
              icon: ""
              contact: ""
              hover:
                - "<red><bold>Server Maintenance</bold></red>"
                - "<gray>Please check back soon."
        """.trimIndent() + "\n"
    }
}
