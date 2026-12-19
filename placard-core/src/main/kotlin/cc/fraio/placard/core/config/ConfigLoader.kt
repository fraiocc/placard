package cc.fraio.placard.core.config

import cc.fraio.placard.api.ConfigError
import cc.fraio.placard.api.text.IconDefinition
import cc.fraio.placard.core.text.FrameAnimation
import org.spongepowered.configurate.BasicConfigurationNode
import org.spongepowered.configurate.ConfigurationNode
import org.spongepowered.configurate.yaml.NodeStyle
import org.spongepowered.configurate.yaml.YamlConfigurationLoader
import java.nio.file.Files
import java.nio.file.Path
import java.util.logging.Logger

data class MessageColors(
    val primary: String = "#8fa8ff",
    val secondary: String = "#9ad1c4",
    val error: String = "#e58b8b",
)

data class MainConfig(
    val schemaVersion: Int = ConfigLoader.CURRENT_SCHEMA_VERSION,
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
    val useNewConfigSystem: Boolean = true,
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

class ConfigLoader(
    private val dataDir: Path,
    private val logger: Logger = Logger.getLogger("Placard"),
) {
    private val updater = ConfigUpdater(dataDir, logger)

    fun loadMainConfig(): MainConfig {
        ConfigMigrator.migrateIfNeeded(dataDir, logger)
        val useNew = ConfigMigrator.shouldUseNewSystem(dataDir)
        ensureDirectories(useNew)
        return loadMainConfig(mutableListOf(), useNew)
    }

    fun loadAll(): Pair<LoadedConfigs?, List<ConfigError>> {
        val errors = mutableListOf<ConfigError>()
        ConfigMigrator.migrateIfNeeded(dataDir, logger)
        val useNew = ConfigMigrator.shouldUseNewSystem(dataDir)
        ensureDirectories(useNew)

        val main = loadMainConfig(errors, useNew)
        val icons = loadIcons(errors)
        val animations = loadAnimations(errors)
        val profiles = loadProfiles(errors, main.useNewConfigSystem)
        val messages = loadLang(main.language, errors, main.useNewConfigSystem)

        if (errors.isNotEmpty()) return null to errors
        return LoadedConfigs(main, icons, animations, profiles, messages) to emptyList()
    }

    private fun ensureDirectories(useNewSystem: Boolean) {
        Files.createDirectories(dataDir)
        Files.createDirectories(dataDir.resolve("profiles"))
        Files.createDirectories(dataDir.resolve(if (useNewSystem) "translations" else "lang"))
        if (useNewSystem) {
            Files.createDirectories(dataDir.resolve("database"))
        }
        Files.createDirectories(dataDir.resolve("holograms"))
    }

    private fun yamlLoader(path: Path): YamlConfigurationLoader =
        YamlConfigurationLoader.builder()
            .path(path)
            .nodeStyle(NodeStyle.BLOCK)
            .build()

    private fun loadMainConfig(errors: MutableList<ConfigError>, useNewSystem: Boolean): MainConfig {
        val file = dataDir.resolve("config.yml")
        if (useNewSystem) {
            updater.sync(file, "config.yml", defaultNewMainConfigYaml(), "schema-version", CURRENT_SCHEMA_VERSION)
        } else {
            updater.sync(file, "config.yml", legacyMainConfigYaml(), "schema-version", LEGACY_SCHEMA_VERSION)
        }
        val root = runCatching { yamlLoader(file).load() }.getOrElse {
            errors += ConfigError("config.yml", "<root>", it.message ?: "Failed to parse YAML")
            return MainConfig(useNewConfigSystem = useNewSystem)
        }

        val schema = root.node("schema-version").getInt(1)
        if (schema < 1) {
            errors += ConfigError("config.yml", "schema-version", "Must be >= 1")
        }

        val effectiveNew = root.node("use-new-config-system").getBoolean(useNewSystem)
        val lang = readString(root, "general", "language", "language", "en")
        val legacy = readBoolean(root, "formatting", "legacy-ampersand", "legacy-ampersand", true)
        val debug = readBoolean(root, "general", "debug", "debug", false)
        val updateChecker = readBoolean(root, "general", "update-checker", "update-checker", true)
        val headFallback = readString(root, "formatting", "head-loading-fallback", "head-loading-fallback", "<gray>[?]</gray>")

        val disabledNode = if (!root.node("modules", "disabled").virtual()) {
            root.node("modules", "disabled")
        } else {
            root.node("disabled-modules")
        }
        val disabled = disabledNode.getList(String::class.java, emptyList())?.toSet() ?: emptySet()

        val intervals = mutableMapOf(
            "nametag" to 1,
            "hologram" to 2,
            "sidebar" to 1,
            "tablist" to 1,
            "bossbar" to 1,
            "belowname" to 1,
        )
        val intervalsNode = if (!root.node("performance", "update-intervals").virtual()) {
            root.node("performance", "update-intervals")
        } else {
            root.node("update-intervals")
        }
        val intervalsPrefix = if (!root.node("performance", "update-intervals").virtual()) "performance.update-intervals" else "update-intervals"
        for ((key, child) in intervalsNode.childrenMap()) {
            val k = key.toString()
            val v = child.getInt(-1)
            if (v < 1) {
                errors += ConfigError("config.yml", "$intervalsPrefix.$k", "Must be >= 1 tick")
            } else {
                intervals[k] = v
            }
        }

        val defaults = MessageColors()
        val colorsNode = if (!root.node("formatting", "colors").virtual()) {
            root.node("formatting", "colors")
        } else {
            root.node("colors")
        }
        val colorsPrefix = if (!root.node("formatting", "colors").virtual()) "formatting.colors" else "colors"
        fun color(key: String, fallback: String): String {
            val value = colorsNode.node(key).getString(fallback) ?: fallback
            if (!HEX_COLOR.matches(value)) {
                errors += ConfigError("config.yml", "$colorsPrefix.$key", "Expected a #RRGGBB hex color")
                return fallback
            }
            return value
        }
        val colors = MessageColors(
            color("primary", defaults.primary),
            color("secondary", defaults.secondary),
            color("error", defaults.error),
        )

        return MainConfig(schema, lang, legacy, debug, updateChecker, headFallback, disabled, intervals, colors, effectiveNew)
    }

    private fun readString(root: ConfigurationNode, section: String, nestedKey: String, legacyKey: String, default: String): String {
        val nested = root.node(section, nestedKey)
        if (!nested.virtual()) return nested.getString(default) ?: default
        return root.node(legacyKey).getString(default) ?: default
    }

    private fun readBoolean(root: ConfigurationNode, section: String, nestedKey: String, legacyKey: String, default: Boolean): Boolean {
        val nested = root.node(section, nestedKey)
        if (!nested.virtual()) return nested.getBoolean(default)
        return root.node(legacyKey).getBoolean(default)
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

    private fun loadProfiles(errors: MutableList<ConfigError>, useNewSystem: Boolean): List<LoadedProfileData> {
        val dir = dataDir.resolve("profiles")
        val profileDirs = Files.list(dir).use { stream ->
            stream.filter { Files.isDirectory(it) && Files.exists(it.resolve("profile.yml")) }
                .sorted()
                .toList()
        }
        val flatFiles = Files.list(dir).use { stream ->
            stream.filter { Files.isRegularFile(it) && (it.toString().endsWith(".yml") || it.toString().endsWith(".yaml")) }
                .sorted()
                .toList()
        }

        if (profileDirs.isEmpty() && flatFiles.isEmpty()) {
            if (useNewSystem) {
                val defaultDir = dir.resolve("default")
                writeDefaultModularProfile(defaultDir)
                return loadProfileDirectories(listOf(defaultDir), errors)
            } else {
                val defaultProfile = dir.resolve("default.yml")
                writeDefaultProfile(defaultProfile)
                return loadProfileFiles(listOf(defaultProfile), errors)
            }
        }

        val loadedById = LinkedHashMap<String, LoadedProfileData>()
        if (useNewSystem) {
            for (p in loadProfileDirectories(profileDirs, errors)) {
                loadedById[p.id] = p
            }
            for (p in loadProfileFiles(flatFiles, errors)) {
                loadedById.putIfAbsent(p.id, p)
            }
        } else {
            for (p in loadProfileFiles(flatFiles, errors)) {
                loadedById[p.id] = p
            }
            for (p in loadProfileDirectories(profileDirs, errors)) {
                loadedById.putIfAbsent(p.id, p)
            }
        }
        return loadedById.values.toList()
    }

    private fun loadProfileDirectories(dirs: List<Path>, errors: MutableList<ConfigError>): List<LoadedProfileData> {
        val result = mutableListOf<LoadedProfileData>()
        for (dir in dirs) {
            val dirName = dir.fileName.toString()
            val profileFile = dir.resolve("profile.yml")
            val meta = runCatching { yamlLoader(profileFile).load() }.getOrElse {
                errors += ConfigError("profiles/$dirName/profile.yml", "<root>", it.message ?: "Failed to parse YAML")
                continue
            }
            val id = meta.node("id").getString(dirName)?.trim()?.takeIf { it.isNotEmpty() } ?: dirName
            val priority = meta.node("priority").getInt(0)
            val cond = meta.node("condition").getString("true") ?: "true"
            val surfacesNode = meta.node("surfaces")

            val merged = BasicConfigurationNode.root()
            merged.node("id").set(id)
            merged.node("priority").set(priority)
            merged.node("condition").set(cond)

            for ((surfaceId, candidates) in MODULAR_SURFACE_FILES) {
                val surfaceFile = candidates.firstNotNullOfOrNull { name ->
                    val path = dir.resolve(name)
                    if (Files.isRegularFile(path)) path else null
                }
                val toggleNode = when (surfaceId) {
                    "sidebar" -> if (!surfacesNode.node("scoreboard").virtual()) {
                        surfacesNode.node("scoreboard")
                    } else {
                        surfacesNode.node("sidebar")
                    }
                    else -> surfacesNode.node(surfaceId)
                }
                val hasToggle = !toggleNode.virtual()
                val toggleEnabled = toggleNode.getBoolean(true)

                if (surfaceFile != null) {
                    val surfaceRoot = runCatching { yamlLoader(surfaceFile).load() }.getOrElse {
                        errors += ConfigError("profiles/$dirName/${surfaceFile.fileName}", "<root>", it.message ?: "Failed to parse YAML")
                        continue
                    }
                    val target = merged.node(surfaceId)
                    target.from(surfaceRoot)
                    if (hasToggle) {
                        target.node("enabled").set(toggleEnabled)
                    }
                } else if (hasToggle && !toggleEnabled) {
                    merged.node(surfaceId, "enabled").set(false)
                }
            }

            result += LoadedProfileData(id, priority, cond, merged)
        }
        return result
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

    private fun loadLang(language: String, errors: MutableList<ConfigError>, useNewSystem: Boolean): Map<String, String> {
        val folderName = if (useNewSystem) "translations" else "lang"
        val safeLanguage = if (SAFE_LANG_CODE.matches(language)) {
            language
        } else {
            errors += ConfigError("config.yml", if (useNewSystem) "general.language" else "language", "Invalid language code '$language'")
            DEFAULT_LANGUAGE
        }
        val langDir = dataDir.resolve(folderName).toAbsolutePath().normalize()
        for (code in BUNDLED_LANGUAGES) {
            val target = langDir.resolve("$code.yml")
            bundledLang(code)?.let { text ->
                updater.sync(target, "$folderName/$code.yml", text, "config-version", CURRENT_LANG_VERSION)
            }
        }
        val map = mutableMapOf<String, String>()
        for (code in listOf(DEFAULT_LANGUAGE, safeLanguage).distinct()) {
            bundledLang(code)?.let { text ->
                runCatching { flattenMessages("", yamlLoader(text).load(), map) }
            }
        }
        val file = langDir.resolve("$safeLanguage.yml").normalize()
        if (file.startsWith(langDir) && Files.exists(file)) {
            val root = runCatching { yamlLoader(file).load() }.getOrElse {
                errors += ConfigError("$folderName/$safeLanguage.yml", "<root>", it.message ?: "Failed to parse YAML")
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
            if (prefix != "config-version") {
                node.string?.let { out[prefix] = it }
            }
            return
        }
        for ((k, child) in node.childrenMap()) {
            val next = if (prefix.isEmpty()) k.toString() else "$prefix.$k"
            flattenMessages(next, child, out)
        }
    }

    private fun defaultNewMainConfigYaml(): String =
        """
        # Placard Configuration
        schema-version: $CURRENT_SCHEMA_VERSION

        # Modular configuration layout:
        #   - profiles/<name>/profile.yml + per-surface YAML files (tablist.yml, scoreboard.yml, ...)
        #   - database/placard.db
        #   - translations/<lang>.yml
        use-new-config-system: true

        general:
          # Active translation file in translations/<language>.yml (bundled: en, tr)
          language: en
          # Enable verbose diagnostic logging
          debug: false
          # Check GitHub / Modrinth for newer Placard releases on startup
          update-checker: true

        formatting:
          # Convert legacy & and &#RRGGBB codes to MiniMessage automatically
          legacy-ampersand: true
          # Placeholder shown while a player head texture is still loading
          head-loading-fallback: "<gray>[?]</gray>"
          # Command message accent palette (#RRGGBB)
          colors:
            primary: "#8fa8ff"
            secondary: "#9ad1c4"
            error: "#e58b8b"

        modules:
          # Surface modules to disable completely (nametag, belowname, hologram, sidebar, tablist, bossbar)
          disabled: []

        performance:
          # Per-surface update intervals in server ticks (20 ticks = 1 second)
          update-intervals:
            nametag: 1
            hologram: 2
            sidebar: 1
            tablist: 1
            bossbar: 1
            belowname: 1
        """.trimIndent() + "\n"

    private fun legacyMainConfigYaml(): String =
        """
        schema-version: $LEGACY_SCHEMA_VERSION
        # Set to true and restart/reload to back up old files to .old/ and migrate to the modular layout
        use-new-config-system: false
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
        """.trimIndent() + "\n"

    private fun writeDefaultIcons(path: Path) {
        Files.writeString(path, DefaultIcons.yaml())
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

    fun createProfile(id: String, useNewSystem: Boolean): Boolean {
        if (!isValidProfileId(id)) return false
        val profilesDir = dataDir.resolve("profiles")
        Files.createDirectories(profilesDir)
        val dirTarget = profilesDir.resolve(id)
        val ymlTarget = profilesDir.resolve("$id.yml")
        val yamlTarget = profilesDir.resolve("$id.yaml")
        if (Files.exists(dirTarget) || Files.exists(ymlTarget) || Files.exists(yamlTarget)) {
            return false
        }
        if (useNewSystem) {
            writeDefaultModularProfile(dirTarget, id, priority = 10, condition = "permission:placard.profile.$id")
        } else {
            writeDefaultProfile(ymlTarget, id, priority = 10, condition = "permission:placard.profile.$id")
        }
        return true
    }

    fun deleteProfile(id: String): Boolean {
        if (!SAFE_PROFILE_ID.matches(id)) return false
        val profilesDir = dataDir.resolve("profiles").toAbsolutePath().normalize()
        var deleted = false

        val dirTarget = profilesDir.resolve(id).normalize()
        if (dirTarget.startsWith(profilesDir) && Files.isDirectory(dirTarget)) {
            Files.walk(dirTarget).use { stream ->
                stream.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
            }
            deleted = true
        }
        for (ext in listOf("yml", "yaml")) {
            val fileTarget = profilesDir.resolve("$id.$ext").normalize()
            if (fileTarget.startsWith(profilesDir) && Files.isRegularFile(fileTarget)) {
                Files.deleteIfExists(fileTarget)
                deleted = true
            }
        }
        return deleted
    }

    private fun writeDefaultModularProfile(
        dir: Path,
        id: String = "default",
        priority: Int = 0,
        condition: String = "true",
    ) {
        Files.createDirectories(dir)
        Files.writeString(
            dir.resolve("profile.yml"),
            """
            # Profile metadata, matching condition, and per-surface toggles.
            # Higher priority profiles win when multiple profiles match a player.
            #
            # Condition examples:
            #   "true"                                    -> matches everyone
            #   "permission:group.vip"                    -> requires permission
            #   "group:vip" / "in_group:vip,mvp"          -> LuckPerms group (or group.<name> perm)
            #   "weight:>=50"                             -> LuckPerms primary group weight
            #   "world:lobby,arena_*"                     -> world name or wildcard
            #   "server:survival"                         -> Velocity backend server name
            #   "gamemode:survival,adventure"             -> player gamemode
            #   "%health% < 10 and not sneaking"          -> placeholder comparisons
            # Combine with: and (&&), or (||), not (!), and parentheses (...)
            id: $id
            priority: $priority
            condition: "$condition"

            # Toggle individual surfaces for this profile.
            # Each surface reads its settings from the matching YAML file in this folder:
            #   nametag.yml, scoreboard.yml, tablist.yml, bossbar.yml, belowname.yml
            surfaces:
              nametag: true
              scoreboard: true
              tablist: true
              bossbar: false
              belowname: false
            """.trimIndent() + "\n",
        )
        Files.writeString(
            dir.resolve("nametag.yml"),
            """
            # Nametag surface configuration (toggle on/off in profile.yml -> surfaces.nametag)
            # mode: DISPLAY (virtual text_display, multi-line, RGB & sprites) | TEAM (vanilla prefix/suffix)
            mode: DISPLAY
            # collision: ALWAYS | NEVER | PUSH_OTHER_TEAMS | PUSH_OWN_TEAM
            collision: ALWAYS
            hide-when-sneaking: false
            offset:
              x: 0.0
              y: 0.25
              z: 0.0
            lines:
              - "<icon:self_head> <gradient:#8fa8ff:#9ad1c4><ph:player_name></gradient>"
            # Used when mode is TEAM:
            prefix: ""
            suffix: ""
            """.trimIndent() + "\n",
        )
        Files.writeString(
            dir.resolve("scoreboard.yml"),
            """
            # Scoreboard (sidebar) surface configuration (toggle on/off in profile.yml -> surfaces.scoreboard)
            # Higher priority matching board wins. Up to 15 lines per board.
            # number-format: blank | default | fixed:<template> (1.20.3+ ScoreNumberFormat)
            boards:
              default:
                enabled: true
                priority: 0
                condition: "true"
                title: "<gradient:#8fa8ff:#9ad1c4><bold>PLACARD</bold></gradient>"
                number-format: blank
                lines:
                  - "<gray>Player: <white><ph:player_name></white>"
                  - "<gray>Online: <green><ph:online></green>"
                  - "<gray>Ping: <yellow><ph:ping>ms</yellow>"
                  - "<gray>World: <aqua><ph:world></aqua>"
                  - ""
                  - "<icon:coin> <gold>Placard</gold>"
              arena:
                enabled: false
                priority: 10
                condition: "world:arena_*"
                title: "<red><bold>ARENA</bold></red>"
                number-format: blank
                lines:
                  - "<gray>HP: <red><ph:health>/<ph:max_health></red>"
                  - "<gray>Ping: <yellow><ph:ping>ms</yellow>"
            """.trimIndent() + "\n",
        )
        Files.writeString(
            dir.resolve("tablist.yml"),
            """
            # Tablist surface configuration (toggle on/off in profile.yml -> surfaces.tablist)
            # sort-mode: NONE | ALPHABETICAL | PROFILE_PRIORITY | GROUP_WEIGHT | PLACEHOLDER
            sort-mode: ALPHABETICAL
            # Used only when sort-mode is PLACEHOLDER (e.g. "%vault_eco_balance%" or "level"):
            sort-placeholder: ""

            header:
              - ""
              - "<gradient:#8fa8ff:#9ad1c4><bold>PLACARD</bold></gradient>"
              - "<gray>Online: <white><ph:online></white>"
              - ""
            footer:
              - ""
              - "<gray>Ping: <yellow><ph:ping>ms</yellow>"
              - ""

            # Optional: format for each player entry in the tablist.
            # Leave empty ("") to keep vanilla / other plugin tablist names untouched.
            player-format: "<icon:self_head> <white><ph:player_name></white>"

            # Playerlist objective (scoreboard slot 0, shown to the right of player names):
            # render-type: INTEGER | HEARTS
            objective:
              enabled: false
              condition: "true"
              value: "<ph:ping>"
              fancy-value: "<gray><ph:ping>ms"
              number-format: ""
              render-type: INTEGER

            # Custom tablist grid layout (1..80 slots; up to 4 columns x 20 rows).
            # Any slot not assigned in fixed-slots or groups is displayed as a clean blank slot.
            layouts:
              default:
                enabled: false
                priority: 0
                condition: "true"
                # direction: COLUMNS (top-to-bottom per column) | ROWS (left-to-right)
                direction: COLUMNS
                slots: 80
                # default-skin: "" | self | player:<name> | texture:<base64>
                default-skin: ""
                empty-slot-ping: 1000
                remaining-players-text: "<gray>... and <ph:remaining> more"
                fixed-slots:
                  1: "<gold><bold>SERVER INFO</bold></gold>"
                  2: "<gray>Online: <white><ph:online></white>"
                  3: ""
                  61:
                    text: "<aqua><bold>YOUR STATS</bold></aqua>"
                    skin: "self"
                    ping: 0
                  62: "<gray>Ping: <yellow><ph:ping>ms</yellow>"
                groups:
                  players:
                    condition: "true"
                    slots: ["21-60"]
                    format: "<white><ph:player_name></white>"
            """.trimIndent() + "\n",
        )
        Files.writeString(
            dir.resolve("bossbar.yml"),
            """
            # Bossbar surface configuration (toggle on/off in profile.yml -> surfaces.bossbar)
            # color:   PINK | BLUE | RED | GREEN | YELLOW | PURPLE | WHITE
            # overlay: PROGRESS | NOTCHED_6 | NOTCHED_10 | NOTCHED_12 | NOTCHED_20
            # flags:   DARKEN_SCREEN | PLAY_BOSS_MUSIC | CREATE_WORLD_FOG
            bars:
              welcome:
                enabled: true
                priority: 10
                condition: "true"
                text: "<gold>Welcome <white><ph:player_name></white>!"
                progress: "1.0"
                color: "YELLOW"
                overlay: "PROGRESS"
                flags: []
              event:
                enabled: false
                priority: 20
                condition: "world:event"
                text: "<light_purple><bold>EVENT ACTIVE</bold></light_purple>"
                progress: "1.0"
                color: "PURPLE"
                overlay: "NOTCHED_10"
                flags: []
            """.trimIndent() + "\n",
        )
        Files.writeString(
            dir.resolve("belowname.yml"),
            """
            # Belowname surface configuration (toggle on/off in profile.yml -> surfaces.belowname)
            # Displays a numeric score + label below player nametags (scoreboard slot 2).
            condition: "true"
            number: "<ph:health>"
            text: "<red>HP</red>"
            # Optional 1.20.3+ ScoreNumberFormat.Fixed template (overrides raw number display):
            fancy-display: "<red><ph:health> HP</red>"
            # Optional direct format override: "" | default | blank | fixed:<template>
            number-format: ""
            """.trimIndent() + "\n",
        )
    }

    private fun writeDefaultProfile(
        path: Path,
        id: String = "default",
        priority: Int = 0,
        condition: String = "true",
    ) {
        Files.writeString(
            path,
            """
            id: $id
            priority: $priority
            condition: "$condition"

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

    companion object {
        const val LEGACY_SCHEMA_VERSION = 3
        const val CURRENT_SCHEMA_VERSION = 4
        const val CURRENT_LANG_VERSION = 7
        private const val DEFAULT_LANGUAGE = "en"
        val HEX_COLOR = Regex("^#[0-9a-fA-F]{6}$")
        private val SAFE_LANG_CODE = Regex("^[a-zA-Z0-9_-]{1,32}$")
        val SAFE_PROFILE_ID = Regex("^[a-zA-Z0-9_-]{1,48}$")
        private val RESERVED_PROFILE_IDS = setOf("create", "delete", "reset", "list")
        val BUNDLED_LANGUAGES = listOf("en", "tr")

        fun isValidProfileId(id: String): Boolean =
            SAFE_PROFILE_ID.matches(id) && id.lowercase() !in RESERVED_PROFILE_IDS
        private val MODULAR_SURFACE_FILES = linkedMapOf(
            "nametag" to listOf("nametag.yml", "nametag.yaml"),
            "sidebar" to listOf("scoreboard.yml", "scoreboard.yaml", "sidebar.yml", "sidebar.yaml"),
            "tablist" to listOf("tablist.yml", "tablist.yaml"),
            "bossbar" to listOf("bossbar.yml", "bossbar.yaml"),
            "belowname" to listOf("belowname.yml", "belowname.yaml"),
        )
    }
}
