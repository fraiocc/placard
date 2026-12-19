package cc.fraio.placard.core.config

import org.spongepowered.configurate.BasicConfigurationNode
import org.spongepowered.configurate.ConfigurationNode
import org.spongepowered.configurate.yaml.NodeStyle
import org.spongepowered.configurate.yaml.YamlConfigurationLoader
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.logging.Level
import java.util.logging.Logger

object ConfigMigrator {
    private val BACKUP_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss")
    private val DB_FILES = listOf("placard.db", "placard.db-wal", "placard.db-shm")
    private val SURFACE_FILE_MAP = linkedMapOf(
        "nametag" to "nametag.yml",
        "sidebar" to "scoreboard.yml",
        "tablist" to "tablist.yml",
        "bossbar" to "bossbar.yml",
        "belowname" to "belowname.yml",
    )

    fun shouldUseNewSystem(dataDir: Path): Boolean {
        val configFile = dataDir.resolve("config.yml")
        if (!Files.exists(configFile)) return true
        val root = runCatching { yamlLoader(configFile).load() }.getOrNull() ?: return false
        return root.node("use-new-config-system").getBoolean(false)
    }

    fun migrateIfNeeded(dataDir: Path, logger: Logger): Boolean {
        val configFile = dataDir.resolve("config.yml")
        if (!Files.exists(configFile)) return false

        val root = runCatching { yamlLoader(configFile).load() }.getOrNull() ?: return false
        if (!root.node("use-new-config-system").getBoolean(false)) return false

        val schemaVersion = root.node("schema-version").getInt(1)
        val hasLegacyLang = Files.isDirectory(dataDir.resolve("lang"))
        val hasLegacyDb = DB_FILES.any { Files.exists(dataDir.resolve(it)) }
        val hasLegacyProfiles = hasLegacyProfileFiles(dataDir.resolve("profiles"))
        val isLegacyConfig = schemaVersion < ConfigLoader.CURRENT_SCHEMA_VERSION || root.node("general").virtual()

        if (!isLegacyConfig && !hasLegacyLang && !hasLegacyDb && !hasLegacyProfiles) {
            return false
        }

        val timestamp = LocalDateTime.now().format(BACKUP_FORMAT)
        val backupDir = dataDir.resolve(".old").resolve(timestamp)
        runCatching {
            backupDirectory(dataDir, backupDir)
        }.onFailure { err ->
            logger.log(Level.SEVERE, "Failed to back up legacy Placard config to $backupDir; aborting migration.", err)
            return false
        }

        migrateMainConfig(root, configFile, logger)
        migrateLangToTranslations(dataDir, logger)
        migrateDatabaseFiles(dataDir, logger)
        migrateFlatProfiles(dataDir, logger)
        runCatching { Files.deleteIfExists(dataDir.resolve(".config-hashes")) }

        logger.info("Migrated Placard configuration to the new modular layout. Backup saved to .old/$timestamp/")
        return true
    }

    private fun hasLegacyProfileFiles(profilesDir: Path): Boolean {
        if (!Files.isDirectory(profilesDir)) return false
        return Files.list(profilesDir).use { stream ->
            stream.anyMatch { Files.isRegularFile(it) && isYaml(it) }
        }
    }

    private fun backupDirectory(dataDir: Path, backupDir: Path) {
        Files.createDirectories(backupDir)
        Files.list(dataDir).use { stream ->
            for (entry in stream.toList()) {
                if (entry.fileName.toString() == ".old") continue
                copyRecursively(entry, backupDir.resolve(entry.fileName))
            }
        }
    }

    private fun copyRecursively(source: Path, target: Path) {
        if (Files.isDirectory(source)) {
            Files.createDirectories(target)
            Files.list(source).use { stream ->
                for (child in stream.toList()) {
                    copyRecursively(child, target.resolve(child.fileName))
                }
            }
        } else if (Files.isRegularFile(source)) {
            target.parent?.let(Files::createDirectories)
            Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun migrateMainConfig(root: ConfigurationNode, configFile: Path, logger: Logger) {
        val lang = readString(root, "general", "language", "language", "en")
        val debug = readBoolean(root, "general", "debug", "debug", false)
        val updateChecker = readBoolean(root, "general", "update-checker", "update-checker", true)
        val legacyAmp = readBoolean(root, "formatting", "legacy-ampersand", "legacy-ampersand", true)
        val headFallback = readString(root, "formatting", "head-loading-fallback", "head-loading-fallback", "<gray>[?]</gray>")

        val disabledNode = if (!root.node("modules", "disabled").virtual()) {
            root.node("modules", "disabled")
        } else {
            root.node("disabled-modules")
        }
        val disabled = disabledNode.getList(String::class.java, emptyList()) ?: emptyList()

        val intervalsNode = if (!root.node("performance", "update-intervals").virtual()) {
            root.node("performance", "update-intervals")
        } else {
            root.node("update-intervals")
        }
        val intervals = linkedMapOf(
            "nametag" to intervalsNode.node("nametag").getInt(1).coerceAtLeast(1),
            "hologram" to intervalsNode.node("hologram").getInt(2).coerceAtLeast(1),
            "sidebar" to intervalsNode.node("sidebar").getInt(1).coerceAtLeast(1),
            "tablist" to intervalsNode.node("tablist").getInt(1).coerceAtLeast(1),
            "bossbar" to intervalsNode.node("bossbar").getInt(1).coerceAtLeast(1),
            "belowname" to intervalsNode.node("belowname").getInt(1).coerceAtLeast(1),
        )

        val colorsNode = if (!root.node("formatting", "colors").virtual()) {
            root.node("formatting", "colors")
        } else {
            root.node("colors")
        }
        val primary = colorsNode.node("primary").getString("#8fa8ff") ?: "#8fa8ff"
        val secondary = colorsNode.node("secondary").getString("#9ad1c4") ?: "#9ad1c4"
        val error = colorsNode.node("error").getString("#e58b8b") ?: "#e58b8b"

        val disabledBlock = if (disabled.isEmpty()) {
            "  disabled: []"
        } else {
            "  disabled:\n" + disabled.joinToString("\n") { "    - \"${escapeYaml(it)}\"" }
        }

        val rendered = """
            # Placard Configuration
            schema-version: ${ConfigLoader.CURRENT_SCHEMA_VERSION}

            # Modular configuration layout:
            #   - profiles/<name>/profile.yml + per-surface YAML files (tablist.yml, scoreboard.yml, ...)
            #   - database/placard.db
            #   - translations/<lang>.yml
            use-new-config-system: true

            general:
              language: $lang
              debug: $debug
              update-checker: $updateChecker

            formatting:
              legacy-ampersand: $legacyAmp
              head-loading-fallback: "${escapeYaml(headFallback)}"
              colors:
                primary: "$primary"
                secondary: "$secondary"
                error: "$error"

            modules:
            __DISABLED__

            performance:
              update-intervals:
                nametag: ${intervals["nametag"]}
                hologram: ${intervals["hologram"]}
                sidebar: ${intervals["sidebar"]}
                tablist: ${intervals["tablist"]}
                bossbar: ${intervals["bossbar"]}
                belowname: ${intervals["belowname"]}
        """.trimIndent().replace("__DISABLED__", disabledBlock) + "\n"

        runCatching { Files.writeString(configFile, rendered) }
            .onFailure { logger.log(Level.WARNING, "Failed to write migrated config.yml", it) }
    }

    private fun migrateLangToTranslations(dataDir: Path, logger: Logger) {
        val oldLang = dataDir.resolve("lang")
        if (!Files.isDirectory(oldLang)) return
        val translations = dataDir.resolve("translations")
        Files.createDirectories(translations)
        runCatching {
            Files.list(oldLang).use { stream ->
                for (file in stream.toList()) {
                    if (!Files.isRegularFile(file)) continue
                    val target = translations.resolve(file.fileName)
                    if (!Files.exists(target)) {
                        Files.copy(file, target, StandardCopyOption.REPLACE_EXISTING)
                    }
                    Files.deleteIfExists(file)
                }
            }
            deleteDirectoryIfEmpty(oldLang)
        }.onFailure { logger.log(Level.WARNING, "Failed to migrate lang/ to translations/", it) }
    }

    private fun migrateDatabaseFiles(dataDir: Path, logger: Logger) {
        val dbDir = dataDir.resolve("database")
        val existing = DB_FILES.map { dataDir.resolve(it) }.filter { Files.exists(it) }
        if (existing.isEmpty()) return
        Files.createDirectories(dbDir)
        for (source in existing) {
            val target = dbDir.resolve(source.fileName)
            if (Files.exists(target)) continue
            runCatching {
                Files.move(source, target, StandardCopyOption.REPLACE_EXISTING)
            }.onFailure { err ->
                logger.log(
                    Level.WARNING,
                    "Could not move ${source.fileName} to database/ (likely in use); restart server to complete database move.",
                    err,
                )
            }
        }
    }

    private fun migrateFlatProfiles(dataDir: Path, logger: Logger) {
        val profilesDir = dataDir.resolve("profiles")
        if (!Files.isDirectory(profilesDir)) return
        val flatFiles = Files.list(profilesDir).use { stream ->
            stream.filter { Files.isRegularFile(it) && isYaml(it) }.sorted().toList()
        }
        for (file in flatFiles) {
            runCatching {
                val root = yamlLoader(file).load()
                val fallbackId = file.fileName.toString().substringBeforeLast('.')
                val rawId = root.node("id").getString(fallbackId)?.trim()?.takeIf { it.isNotEmpty() } ?: fallbackId
                val id = if (ConfigLoader.isValidProfileId(rawId)) rawId else fallbackId
                val priority = root.node("priority").getInt(0)
                val condition = root.node("condition").getString("true") ?: "true"

                val normalizedProfiles = profilesDir.toAbsolutePath().normalize()
                val profileDir = normalizedProfiles.resolve(id).normalize()
                if (!profileDir.startsWith(normalizedProfiles) || profileDir == normalizedProfiles) {
                    logger.warning("Skipping legacy profile ${file.fileName}: unsafe profile id '$rawId'")
                    continue
                }
                Files.createDirectories(profileDir)

                val surfaceEnabled = linkedMapOf<String, Boolean>()
                for ((surfaceId, fileName) in SURFACE_FILE_MAP) {
                    val surfaceNode = if (surfaceId == "sidebar" && root.node("sidebar").virtual() && !root.node("scoreboard").virtual()) {
                        root.node("scoreboard")
                    } else {
                        root.node(surfaceId)
                    }
                    val profileKey = if (surfaceId == "sidebar") "scoreboard" else surfaceId
                    if (surfaceNode.virtual()) {
                        surfaceEnabled[profileKey] = false
                        continue
                    }
                    val enabled = surfaceNode.node("enabled").getBoolean(true)
                    surfaceEnabled[profileKey] = enabled

                    val copy = BasicConfigurationNode.root()
                    copy.from(surfaceNode)
                    copy.removeChild("enabled")
                    yamlLoader(profileDir.resolve(fileName)).save(copy)
                }

                val profileYaml = buildString {
                    appendLine("# Profile metadata, matching condition, and per-surface toggles.")
                    appendLine("# Higher priority profiles win when multiple profiles match a player.")
                    appendLine("#")
                    appendLine("# Condition examples:")
                    appendLine("#   \"true\"                           -> matches everyone")
                    appendLine("#   \"permission:group.vip\"           -> requires permission")
                    appendLine("#   \"group:vip\" / \"in_group:vip,mvp\" -> LuckPerms group (or group.<name> perm)")
                    appendLine("#   \"weight:>=50\"                    -> LuckPerms primary group weight")
                    appendLine("#   \"world:lobby,arena_*\"            -> world name or wildcard")
                    appendLine("#   \"server:survival\"                -> Velocity backend server name")
                    appendLine("#   \"%health% < 10 and not sneaking\" -> placeholder comparisons")
                    appendLine("# Combine with: and (&&), or (||), not (!), and parentheses (...)")
                    appendLine("id: \"${escapeYaml(id)}\"")
                    appendLine("priority: $priority")
                    appendLine("condition: \"${escapeYaml(condition)}\"")
                    appendLine()
                    appendLine("# Toggle individual surfaces for this profile (nametag.yml, scoreboard.yml, tablist.yml, bossbar.yml, belowname.yml).")
                    appendLine("surfaces:")
                    for ((key, enabled) in surfaceEnabled) {
                        appendLine("  $key: $enabled")
                    }
                }
                Files.writeString(profileDir.resolve("profile.yml"), profileYaml)
                Files.deleteIfExists(file)
            }.onFailure { err ->
                logger.log(Level.WARNING, "Failed to migrate legacy profile ${file.fileName}", err)
            }
        }
    }

    private fun moveWithFallback(source: Path, target: Path) {
        try {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: Exception) {
            Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING)
            Files.delete(source)
        }
    }

    private fun deleteDirectoryIfEmpty(dir: Path) {
        val empty = Files.list(dir).use { !it.findFirst().isPresent }
        if (empty) Files.deleteIfExists(dir)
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

    private fun isYaml(path: Path): Boolean {
        val name = path.fileName.toString().lowercase()
        return name.endsWith(".yml") || name.endsWith(".yaml")
    }

    private fun escapeYaml(raw: String): String =
        raw.replace("\\", "\\\\").replace("\"", "\\\"")

    private fun yamlLoader(path: Path): YamlConfigurationLoader =
        YamlConfigurationLoader.builder()
            .path(path)
            .nodeStyle(NodeStyle.BLOCK)
            .build()
}
