package cc.fraio.placard.core.config

import cc.fraio.placard.api.ConfigError
import cc.fraio.placard.api.text.IconDefinition
import cc.fraio.placard.core.text.FrameAnimation
import org.spongepowered.configurate.ConfigurationNode
import org.spongepowered.configurate.yaml.NodeStyle
import org.spongepowered.configurate.yaml.YamlConfigurationLoader
import java.nio.file.Files
import java.nio.file.Path

data class MessageColors(
    val primary: String = "#8fa8ff",
    val secondary: String = "#9ad1c4",
    val error: String = "#e58b8b",
)

data class MainConfig(
    val schemaVersion: Int = 2,
    val language: String = "en",
    val legacyAmpersandSupport: Boolean = true,
    val debug: Boolean = false,
    val updateChecker: Boolean = true,
    val headLoadingFallback: String = "<gray>[?]</gray>",
    val disabledModules: Set<String> = emptySet(),
    val surfaceIntervalsTicks: Map<String, Int> = mapOf(
        "nametag" to 1,
        "hologram" to 2,
        "sidebar" to 1,
        "tablist" to 1,
        "bossbar" to 1,
        "belowname" to 1,
    ),
    val colors: MessageColors = MessageColors(),
)

data class LoadedProfileData(
    val id: String,
    val priority: Int,
    val conditionExpression: String,
    val rawNode: ConfigurationNode,
)

data class LoadedConfigs(
    val main: MainConfig,
    val icons: List<IconDefinition>,
    val animations: List<FrameAnimation>,
    val profiles: List<LoadedProfileData>,
    val messages: Map<String, String>,
)

class ConfigLoader(private val dataDir: Path) {
    fun loadMainConfig(): MainConfig {
        ensureDirectories()
        return loadMainConfig(mutableListOf())
    }

    fun loadAll(): Pair<LoadedConfigs?, List<ConfigError>> {
        val errors = mutableListOf<ConfigError>()
        ensureDirectories()

        val main = loadMainConfig(errors)
        val icons = loadIcons(errors)
        val animations = loadAnimations(errors)
        val profiles = loadProfiles(errors)
        val messages = loadLang(main.language, errors)

        if (errors.isNotEmpty()) return null to errors
        return LoadedConfigs(main, icons, animations, profiles, messages) to emptyList()
    }

    private fun ensureDirectories() {
        Files.createDirectories(dataDir)
        Files.createDirectories(dataDir.resolve("profiles"))
        Files.createDirectories(dataDir.resolve("lang"))
        Files.createDirectories(dataDir.resolve("holograms"))
    }

    private fun yamlLoader(path: Path): YamlConfigurationLoader =
        YamlConfigurationLoader.builder()
            .path(path)
            .nodeStyle(NodeStyle.BLOCK)
            .build()

    private fun loadMainConfig(errors: MutableList<ConfigError>): MainConfig {
        val file = dataDir.resolve("config.yml")
        if (!Files.exists(file)) {
            writeDefaultMainConfig(file)
        }
        val root = runCatching { yamlLoader(file).load() }.getOrElse {
            errors += ConfigError("config.yml", "<root>", it.message ?: "Failed to parse YAML")
            return MainConfig()
        }

        var schema = root.node("schema-version").getInt(1)
        if (schema < 1) {
            errors += ConfigError("config.yml", "schema-version", "Must be >= 1")
        }
        if (schema == 1) {
            root.node("schema-version").set(2)
            if (root.node("legacy-ampersand").virtual()) root.node("legacy-ampersand").set(true)
            if (root.node("update-intervals", "nametag").virtual()) root.node("update-intervals", "nametag").set(1)
            if (root.node("update-intervals", "hologram").virtual()) root.node("update-intervals", "hologram").set(2)
            if (root.node("update-intervals", "sidebar").virtual()) root.node("update-intervals", "sidebar").set(1)
            if (root.node("update-intervals", "tablist").virtual()) root.node("update-intervals", "tablist").set(1)
            if (root.node("update-intervals", "bossbar").virtual()) root.node("update-intervals", "bossbar").set(1)
            if (root.node("update-intervals", "belowname").virtual()) root.node("update-intervals", "belowname").set(1)
            runCatching { yamlLoader(file).save(root) }
            schema = 2
        }

        val lang = root.node("language").getString("en") ?: "en"
        val legacy = root.node("legacy-ampersand").getBoolean(true)
        val debug = root.node("debug").getBoolean(false)
        val updateChecker = root.node("update-checker").getBoolean(true)
        val headFallback = root.node("head-loading-fallback").getString("<gray>[?]</gray>") ?: "<gray>[?]</gray>"
        val disabled = root.node("disabled-modules").getList(String::class.java, emptyList())?.toSet() ?: emptySet()

        val intervals = mutableMapOf(
            "nametag" to 1,
            "hologram" to 2,
            "sidebar" to 1,
            "tablist" to 1,
            "bossbar" to 1,
            "belowname" to 1,
        )
        val intervalsNode = root.node("update-intervals")
        for ((key, child) in intervalsNode.childrenMap()) {
            val k = key.toString()
            val v = child.getInt(-1)
            if (v < 1) {
                errors += ConfigError("config.yml", "update-intervals.$k", "Must be >= 1 tick")
            } else {
                intervals[k] = v
            }
        }

        val defaults = MessageColors()
        val colorsNode = root.node("colors")
        fun color(key: String, fallback: String): String {
            val value = colorsNode.node(key).getString(fallback) ?: fallback
            if (!HEX_COLOR.matches(value)) {
                errors += ConfigError("config.yml", "colors.$key", "Expected a #RRGGBB hex color")
                return fallback
            }
            return value
        }
        val colors = MessageColors(
            color("primary", defaults.primary),
            color("secondary", defaults.secondary),
            color("error", defaults.error),
        )

        return MainConfig(schema, lang, legacy, debug, updateChecker, headFallback, disabled, intervals, colors)
    }

    private fun loadIcons(errors: MutableList<ConfigError>): List<IconDefinition> {
        val file = dataDir.resolve("icons.yml")
        if (!Files.exists(file)) {
            writeDefaultIcons(file)
        }
        val root = runCatching { yamlLoader(file).load() }.getOrElse {
            errors += ConfigError("icons.yml", "<root>", it.message ?: "Failed to parse YAML")
            return emptyList()
        }

        val result = mutableListOf<IconDefinition>()
        for ((key, node) in root.node("icons").childrenMap()) {
            val alias = key.toString()
            val type = node.node("type").getString("")?.lowercase() ?: ""
            val fallback = node.node("fallback").getString("[$alias]") ?: "[$alias]"
            when (type) {
                "sprite" -> {
                    val atlas = node.node("atlas").getString("minecraft:items") ?: "minecraft:items"
                    val sprite = node.node("sprite").getString("") ?: ""
                    if (sprite.isBlank()) {
                        errors += ConfigError("icons.yml", "icons.$alias.sprite", "Sprite key must not be blank")
                    } else {
                        result += IconDefinition.Sprite(alias, atlas, sprite, fallback)
                    }
                }
                "head" -> {
                    val source = node.node("source").getString("") ?: ""
                    val hat = node.node("hat").getBoolean(true)
                    if (source.isBlank()) {
                        errors += ConfigError("icons.yml", "icons.$alias.source", "Head source must not be blank")
                    } else {
                        result += IconDefinition.Head(alias, source, hat, fallback)
                    }
                }
                else -> errors += ConfigError("icons.yml", "icons.$alias.type", "Expected 'sprite' or 'head', got '$type'")
            }
        }
        return result
    }

    private fun loadAnimations(errors: MutableList<ConfigError>): List<FrameAnimation> {
        val file = dataDir.resolve("animations.yml")
        if (!Files.exists(file)) {
            writeDefaultAnimations(file)
        }
        val root = runCatching { yamlLoader(file).load() }.getOrElse {
            errors += ConfigError("animations.yml", "<root>", it.message ?: "Failed to parse YAML")
            return emptyList()
        }

        val result = mutableListOf<FrameAnimation>()
        for ((key, node) in root.node("animations").childrenMap()) {
            val id = key.toString()
            val interval = node.node("interval").getInt(10)
            val frames = node.node("frames").getList(String::class.java, emptyList()) ?: emptyList()
            if (interval < 1) {
                errors += ConfigError("animations.yml", "animations.$id.interval", "Must be >= 1 tick")
            } else if (frames.isEmpty()) {
                errors += ConfigError("animations.yml", "animations.$id.frames", "Must contain at least one frame")
            } else {
                result += FrameAnimation(id, interval, frames)
            }
        }
        return result
    }

    private fun loadProfiles(errors: MutableList<ConfigError>): List<LoadedProfileData> {
        val dir = dataDir.resolve("profiles")
        val files = Files.list(dir).use { stream ->
            stream.filter { it.toString().endsWith(".yml") || it.toString().endsWith(".yaml") }.toList()
        }
        if (files.isEmpty()) {
            val defaultProfile = dir.resolve("default.yml")
            writeDefaultProfile(defaultProfile)
            return loadProfileFiles(listOf(defaultProfile), errors)
        }
        return loadProfileFiles(files, errors)
    }

    private fun loadProfileFiles(files: List<Path>, errors: MutableList<ConfigError>): List<LoadedProfileData> {
        val result = mutableListOf<LoadedProfileData>()
        for (file in files) {
            val name = file.fileName.toString()
            val root = runCatching { yamlLoader(file).load() }.getOrElse {
                errors += ConfigError("profiles/$name", "<root>", it.message ?: "Failed to parse YAML")
                continue
            }
            val id = root.node("id").getString(name.substringBeforeLast('.')) ?: name.substringBeforeLast('.')
            val priority = root.node("priority").getInt(0)
            val cond = root.node("condition").getString("true") ?: "true"
            result += LoadedProfileData(id, priority, cond, root)
        }
        return result
    }

    private fun loadLang(language: String, errors: MutableList<ConfigError>): Map<String, String> {
        val langDir = dataDir.resolve("lang")
        for (code in BUNDLED_LANGUAGES) {
            val target = langDir.resolve("$code.yml")
            if (!Files.exists(target)) {
                bundledLang(code)?.let { Files.writeString(target, it) }
            }
        }
        val map = mutableMapOf<String, String>()
        for (code in listOf(DEFAULT_LANGUAGE, language).distinct()) {
            bundledLang(code)?.let { text ->
                runCatching { flattenMessages("", yamlLoader(text).load(), map) }
            }
        }
        val file = langDir.resolve("$language.yml")
        if (Files.exists(file)) {
            val root = runCatching { yamlLoader(file).load() }.getOrElse {
                errors += ConfigError("lang/$language.yml", "<root>", it.message ?: "Failed to parse YAML")
                return map
            }
            flattenMessages("", root, map)
        }
        return map
    }

    private fun bundledLang(code: String): String? =
        ConfigLoader::class.java.getResourceAsStream("/lang/$code.yml")?.use { String(it.readAllBytes(), Charsets.UTF_8) }

    private fun yamlLoader(text: String): YamlConfigurationLoader =
        YamlConfigurationLoader.builder().source { text.reader().buffered() }.build()

    private fun flattenMessages(prefix: String, node: ConfigurationNode, out: MutableMap<String, String>) {
        if (!node.isMap) {
            node.string?.let { out[prefix] = it }
            return
        }
        for ((k, child) in node.childrenMap()) {
            val next = if (prefix.isEmpty()) k.toString() else "$prefix.$k"
            flattenMessages(next, child, out)
        }
    }

    private fun writeDefaultMainConfig(path: Path) {
        Files.writeString(
            path,
            """
            schema-version: 2
            language: en
            legacy-ampersand: true
            debug: false
            update-checker: true
            head-loading-fallback: "<gray>[?]</gray>"
            disabled-modules: []
            update-intervals:
              nametag: 1
              hologram: 2
              sidebar: 1
              tablist: 1
              bossbar: 1
              belowname: 1
            colors:
              primary: "#8fa8ff"
              secondary: "#9ad1c4"
              error: "#e58b8b"
            """.trimIndent() + "\n",
        )
    }

    private fun writeDefaultIcons(path: Path) {
        Files.writeString(
            path,
            """
            icons:
              coin:
                type: sprite
                atlas: "minecraft:items"
                sprite: "minecraft:item/gold_nugget"
                fallback: "<gold>[C]</gold>"
              self_head:
                type: head
                source: "<ph:player_name>"
                hat: true
                fallback: "<gray>[H]</gray>"
            """.trimIndent() + "\n",
        )
    }

    private fun writeDefaultAnimations(path: Path) {
        Files.writeString(
            path,
            """
            animations:
              sparkle:
                interval: 10
                frames:
                  - "<gold>*</gold>"
                  - "<yellow>+</yellow>"
            """.trimIndent() + "\n",
        )
    }

    private fun writeDefaultProfile(path: Path) {
        Files.writeString(
            path,
            """
            id: default
            priority: 0
            condition: "true"

            nametag:
              mode: DISPLAY
              offset:
                x: 0.0
                y: 0.25
                z: 0.0
              lines:
                - "<icon:self_head> <gradient:#8fa8ff:#9ad1c4><ph:player_name></gradient>"

            sidebar:
              title: "<gradient:#8fa8ff:#9ad1c4><bold>PLACARD</bold></gradient>"
              lines:
                - "<gray>Player: <white><ph:player_name></white>"
                - "<gray>Online: <green><ph:online></green>"
                - "<gray>Ping: <yellow><ph:ping>ms</yellow>"
                - "<gray>World: <aqua><ph:world></aqua>"
                - ""
                - "<icon:coin> <gold>Placard</gold>"

            tablist:
              sort-mode: ALPHABETICAL
              header:
                - ""
                - "<gradient:#8fa8ff:#9ad1c4><bold>PLACARD</bold></gradient>"
                - "<gray>Online: <white><ph:online></white>"
                - ""
              footer:
                - ""
                - "<gray>Ping: <yellow><ph:ping>ms</yellow>"
                - ""
              player-format: "<icon:self_head> <white><ph:player_name></white>"

            bossbar:
              enabled: false
              bars:
                welcome:
                  priority: 10
                  condition: "true"
                  text: "<gold>Welcome <white><ph:player_name></white>!"
                  progress: "1.0"
                  color: "YELLOW"
                  overlay: "PROGRESS"

            belowname:
              enabled: false
              condition: "true"
              number: "<ph:health>"
              text: "<red>HP</red>"
              fancy-display: "<red><ph:health> HP</red>"
            """.trimIndent() + "\n",
        )
    }

    private companion object {
        const val DEFAULT_LANGUAGE = "en"
        val HEX_COLOR = Regex("^#[0-9a-fA-F]{6}$")
        val BUNDLED_LANGUAGES = listOf("en", "tr")
    }
}
