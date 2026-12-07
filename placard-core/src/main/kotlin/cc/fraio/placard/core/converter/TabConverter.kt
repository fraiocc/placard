package cc.fraio.placard.core.converter

import org.spongepowered.configurate.ConfigurationNode
import java.nio.file.Files
import java.nio.file.Path

class TabConverter : PluginConverter {
    override val id: String = "tab"
    override val pluginFolderName: String = "TAB"

    override fun convert(sourceDir: Path, targetDataDir: Path): ConversionResult {
        val configPath = sourceDir.resolve("config.yml")
        if (!Files.exists(configPath)) {
            return ConversionResult(id, errors = listOf("TAB config.yml not found in ${sourceDir.toAbsolutePath()}"))
        }

        val configRoot = runCatching { ConverterYaml.load(configPath) }.getOrElse {
            return ConversionResult(id, errors = listOf("Failed to read TAB config.yml: ${it.message}"))
        }

        val warnings = mutableListOf<String>()
        val importedAnimations = importAnimations(sourceDir.resolve("animations.yml"), targetDataDir, warnings)

        val unsupportedSections = listOf(
            "global-playerlist" to "TAB global-playerlist is not supported in Placard (skipped).",
            "ping-spoof" to "TAB ping-spoof is not supported in Placard (skipped).",
            "per-world-playerlist" to "TAB per-world-playerlist is not supported in Placard (skipped).",
        )
        for ((section, message) in unsupportedSections) {
            if (configRoot.node(section, "enabled").getBoolean(false)) {
                warnings += message
            }
        }

        val groupsRoot = sourceDir.resolve("groups.yml").takeIf(Files::exists)?.let {
            runCatching { ConverterYaml.load(it) }.getOrElse { err ->
                warnings += "Failed to read TAB groups.yml: ${err.message}"
                null
            }
        }

        val importedProfiles = mutableListOf("imported_tab")
        val profilePath = targetDataDir.resolve("profiles").resolve("imported_tab.yml")
        val out = ConverterYaml.newRoot(profilePath)
        out.node("id").set("imported_tab")
        out.node("priority").set(0)
        out.node("condition").set("true")

        val defaultGroup = groupsRoot?.node("_DEFAULT_")
        convertNametag(configRoot, defaultGroup, defaultGroup, out, warnings)
        convertSidebar(configRoot, out, warnings)
        convertTablist(configRoot, defaultGroup, defaultGroup, out, warnings)
        convertBossbar(configRoot, out, warnings)
        convertBelowname(configRoot, out, warnings)

        ConverterYaml.save(profilePath, out)

        if (groupsRoot != null && groupsRoot.isMap) {
            val extraGroups = groupsRoot.childrenMap().entries.filter { it.key.toString() != "_DEFAULT_" }
            var groupPriority = 10 + extraGroups.size
            for ((rawKey, groupNode) in extraGroups) {
                val rawGroupName = rawKey.toString().trim()
                if (rawGroupName.isEmpty() || !groupNode.isMap) continue
                val safeGroup = ConverterYaml.sanitizeId(rawGroupName)
                val groupProfileId = "imported_tab_$safeGroup"
                val groupPath = targetDataDir.resolve("profiles").resolve("$groupProfileId.yml")
                val gOut = ConverterYaml.newRoot(groupPath)
                gOut.node("id").set(groupProfileId)
                gOut.node("priority").set(groupPriority--)
                gOut.node("condition").set("group:${rawGroupName.lowercase()}")

                convertNametag(configRoot, groupNode, defaultGroup, gOut, warnings)
                convertSidebar(configRoot, gOut, warnings)
                convertTablist(configRoot, groupNode, defaultGroup, gOut, warnings)
                convertBossbar(configRoot, gOut, warnings)
                convertBelowname(configRoot, gOut, warnings)

                ConverterYaml.save(groupPath, gOut)
                importedProfiles += groupProfileId
            }
        }

        return ConversionResult(
            source = id,
            importedProfiles = importedProfiles,
            importedAnimations = importedAnimations,
            warnings = warnings.distinct(),
        )
    }

    private fun convertNametag(
        configRoot: ConfigurationNode,
        groupNode: ConfigurationNode?,
        defaultGroup: ConfigurationNode?,
        out: ConfigurationNode,
        warnings: MutableList<String>,
    ) {
        val teamsNode = configRoot.node("scoreboard-teams")
        if (!teamsNode.node("enabled").getBoolean(true)) return

        val unlimited = teamsNode.node("unlimited-nametag-mode", "enabled").getBoolean(false)
        val prefix = convertTabText(groupNode?.node("tagprefix")?.string ?: defaultGroup?.node("tagprefix")?.getString("") ?: "", warnings)
        val suffix = convertTabText(groupNode?.node("tagsuffix")?.string ?: defaultGroup?.node("tagsuffix")?.getString("") ?: "", warnings)
        val above = convertTabText(groupNode?.node("abovename")?.string ?: defaultGroup?.node("abovename")?.getString("") ?: "", warnings)
        val below = convertTabText(groupNode?.node("belowname")?.string ?: defaultGroup?.node("belowname")?.getString("") ?: "", warnings)

        val nametag = out.node("nametag")
        nametag.node("mode").set(if (unlimited) "DISPLAY" else "TEAM")
        val antiCollision = teamsNode.node("anti-override").getBoolean(false)
        val collisionEnabled = teamsNode.node("enable-collision").getBoolean(true)
        nametag.node("collision").set(if (collisionEnabled) "ALWAYS" else "NEVER")
        if (antiCollision) {
            warnings += "TAB scoreboard-teams.anti-override has no direct equivalent in Placard (skipped)."
        }

        if (unlimited) {
            val lines = buildList {
                if (above.isNotBlank()) add(above)
                add("${prefix}<ph:player_name>${suffix}".trim())
                if (below.isNotBlank()) add(below)
            }
            nametag.node("lines").setList(String::class.java, lines)
            nametag.node("offset", "x").set(0.0)
            nametag.node("offset", "y").set(0.25)
            nametag.node("offset", "z").set(0.0)
        } else {
            nametag.node("prefix").set(prefix)
            nametag.node("suffix").set(suffix)
        }
    }

    private fun convertSidebar(
        configRoot: ConfigurationNode,
        out: ConfigurationNode,
        warnings: MutableList<String>,
    ) {
        val sbNode = configRoot.node("scoreboard")
        if (!sbNode.node("enabled").getBoolean(false)) return

        val boardsNode = sbNode.node("scoreboards")
        if (boardsNode.virtual() || !boardsNode.isMap) return

        val outBoards = out.node("sidebar", "boards")
        var priority = boardsNode.childrenMap().size
        for ((key, board) in boardsNode.childrenMap()) {
            val boardId = ConverterYaml.sanitizeId(key.toString())
            val target = outBoards.node(boardId)
            target.node("priority").set(priority--)
            val condRaw = board.node("display-condition").getString("") ?: ""
            target.node("condition").set(convertTabCondition(condRaw, warnings))
            target.node("title").set(convertTabText(board.node("title").getString("") ?: "", warnings))
            val rawLines = board.node("lines").getList(String::class.java, emptyList()) ?: emptyList()
            if (rawLines.size > 15) {
                warnings += "TAB scoreboard '$boardId' has ${rawLines.size} lines; Minecraft sidebar supports max 15 lines."
            }
            target.node("lines").setList(String::class.java, rawLines.take(15).map { convertTabText(it, warnings) })
            target.node("number-format").set("blank")
        }
    }

    private fun convertTablist(
        configRoot: ConfigurationNode,
        groupNode: ConfigurationNode?,
        defaultGroup: ConfigurationNode?,
        out: ConfigurationNode,
        warnings: MutableList<String>,
    ) {
        val tablist = out.node("tablist")
        val hfNode = configRoot.node("header-footer")
        if (hfNode.node("enabled").getBoolean(false)) {
            var header = hfNode.node("header").getList(String::class.java, emptyList()) ?: emptyList()
            var footer = hfNode.node("footer").getList(String::class.java, emptyList()) ?: emptyList()

            val designsNode = hfNode.node("designs")
            if (header.isEmpty() && footer.isEmpty() && !designsNode.virtual() && designsNode.isMap) {
                val designs = designsNode.childrenMap()
                val chosenKey = if (designs.containsKey("default")) "default" else designs.keys.firstOrNull()?.toString()
                if (chosenKey != null) {
                    val design = designsNode.node(chosenKey)
                    header = design.node("header").getList(String::class.java, emptyList()) ?: emptyList()
                    footer = design.node("footer").getList(String::class.java, emptyList()) ?: emptyList()
                }
                if (designs.size > 1) {
                    warnings += "TAB header-footer.designs has ${designs.size} designs; only '${chosenKey ?: "default"}' was imported."
                }
            }

            tablist.node("header").setList(String::class.java, header.map { convertTabText(it, warnings) })
            tablist.node("footer").setList(String::class.java, footer.map { convertTabText(it, warnings) })
            if (!hfNode.node("per-world").virtual() && hfNode.node("per-world").childrenMap().isNotEmpty()) {
                warnings += "TAB header-footer.per-world entries were not split into separate profiles; create world-conditioned profiles in Placard if needed."
            }
        }

        val tabPrefix = convertTabText(groupNode?.node("tabprefix")?.string ?: defaultGroup?.node("tabprefix")?.getString("") ?: "", warnings)
        val tabSuffix = convertTabText(groupNode?.node("tabsuffix")?.string ?: defaultGroup?.node("tabsuffix")?.getString("") ?: "", warnings)
        val customName = convertTabText(
            groupNode?.node("customtabname")?.string ?: defaultGroup?.node("customtabname")?.getString("<ph:player_name>") ?: "<ph:player_name>",
            warnings,
        )
        tablist.node("player-format").set("${tabPrefix}${customName}${tabSuffix}".trim())

        val sortingTypes = configRoot.node("scoreboard-teams", "sorting-types")
            .getList(String::class.java, emptyList()) ?: emptyList()
        val firstRaw = sortingTypes.firstOrNull()?.trim() ?: ""
        val firstUpper = firstRaw.uppercase()
        when {
            firstUpper.startsWith("PLACEHOLDER:") -> {
                val ph = firstRaw.substringAfter(':').substringBefore(':')
                tablist.node("sort-mode").set("PLACEHOLDER")
                tablist.node("sort-placeholder").set(ph)
            }
            firstUpper.startsWith("GROUPS:") -> {
                tablist.node("sort-mode").set("GROUP_WEIGHT")
            }
            firstUpper.isNotEmpty() -> tablist.node("sort-mode").set("ALPHABETICAL")
            else -> tablist.node("sort-mode").set("NONE")
        }

        val poNode = configRoot.node("playerlist-objective")
        if (!poNode.virtual() && poNode.node("enabled").getBoolean(false)) {
            val obj = tablist.node("objective")
            obj.node("enabled").set(true)
            val displayCond = poNode.node("display-condition").getString("")?.trim().orEmpty()
            val disableCond = poNode.node("disable-condition").getString("")?.trim().orEmpty()
            val condExpr = when {
                displayCond.isNotEmpty() -> convertTabCondition(displayCond, warnings)
                disableCond.isNotEmpty() -> {
                    val converted = convertTabCondition(disableCond, warnings)
                    if (converted == "true") "true" else "not ($converted)"
                }
                else -> "true"
            }
            obj.node("condition").set(condExpr)
            val value = convertTabText(poNode.node("value").getString("<ph:ping>") ?: "<ph:ping>", warnings)
            obj.node("value").set(value)
            val fancy = poNode.node("fancy-value").string?.trim().orEmpty()
            if (fancy.isNotEmpty()) {
                obj.node("fancy-value").set(convertTabText(fancy, warnings))
            }
            val renderType = poNode.node("render-type").getString("INTEGER")?.trim()?.uppercase() ?: "INTEGER"
            obj.node("render-type").set(if (renderType == "HEARTS") "HEARTS" else "INTEGER")
        }

        val layoutRoot = configRoot.node("layout")
        if (!layoutRoot.virtual() && layoutRoot.node("enabled").getBoolean(false)) {
            val layoutsNode = layoutRoot.node("layouts")
            if (!layoutsNode.virtual() && layoutsNode.isMap) {
                val direction = layoutRoot.node("direction").getString("COLUMNS")?.trim()?.uppercase() ?: "COLUMNS"
                val emptyPing = layoutRoot.node("empty-slot-ping-value").getInt(1000)
                val enableRemaining = layoutRoot.node("enable-remaining-players-text").getBoolean(true)
                val remainingRaw = layoutRoot.node("remaining-players-text").getString("... and %s more") ?: "... and %s more"
                val remainingText = if (enableRemaining) {
                    convertTabText(remainingRaw.replace("%s", "<ph:remaining>"), warnings)
                } else {
                    null
                }
                val defaultSkinRaw = layoutRoot.node("default-skin").string?.trim().orEmpty()
                val defaultSkin = convertTabSkin(defaultSkinRaw, warnings)

                val outLayouts = tablist.node("layouts")
                var priority = layoutsNode.childrenMap().size
                for ((key, srcLayout) in layoutsNode.childrenMap()) {
                    val layoutId = ConverterYaml.sanitizeId(key.toString())
                    val dst = outLayouts.node(layoutId)
                    dst.node("priority").set(priority--)
                    val condRaw = srcLayout.node("condition").getString("") ?: ""
                    dst.node("condition").set(convertTabCondition(condRaw, warnings))
                    dst.node("direction").set(if (direction == "ROWS") "ROWS" else "COLUMNS")
                    dst.node("empty-slot-ping").set(emptyPing)
                    if (defaultSkin != null) {
                        dst.node("default-skin").set(defaultSkin)
                    }

                    val fixedList = srcLayout.node("fixed-slots").getList(String::class.java, emptyList()) ?: emptyList()
                    if (fixedList.isNotEmpty()) {
                        val fixedOut = dst.node("fixed-slots")
                        for (raw in fixedList) {
                            val parts = raw.split('|')
                            val slot = parts.getOrNull(0)?.trim()?.toIntOrNull() ?: continue
                            val text = convertTabText(parts.getOrNull(1) ?: "", warnings)
                            val skin = convertTabSkin(parts.getOrNull(2)?.trim().orEmpty(), warnings)
                            val ping = parts.getOrNull(3)?.trim()?.toIntOrNull()
                            val slotNode = fixedOut.node(slot.toString())
                            if (skin == null && ping == null) {
                                slotNode.set(text)
                            } else {
                                slotNode.node("text").set(text)
                                if (skin != null) slotNode.node("skin").set(skin)
                                if (ping != null) slotNode.node("ping").set(ping)
                            }
                        }
                    }

                    val srcGroups = srcLayout.node("groups")
                    if (!srcGroups.virtual() && srcGroups.isMap) {
                        val groupsOut = dst.node("groups")
                        for ((gKey, gNode) in srcGroups.childrenMap()) {
                            val gId = ConverterYaml.sanitizeId(gKey.toString())
                            val gDst = groupsOut.node(gId)
                            val gCond = gNode.node("condition").getString("") ?: ""
                            gDst.node("condition").set(convertTabCondition(gCond, warnings))
                            val slots = gNode.node("slots").childrenList().mapNotNull { it.string }
                            gDst.node("slots").setList(String::class.java, slots)
                            if (remainingText != null) {
                                gDst.node("overflow-text").set(remainingText)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun convertTabSkin(raw: String, warnings: MutableList<String>): String? {
        if (raw.isBlank()) return null
        val lower = raw.lowercase()
        return when {
            lower.startsWith("mineskin:") -> {
                warnings += "TAB mineskin '$raw' is not fetched automatically; replace with texture:<base64> or player:<name>."
                null
            }
            lower.startsWith("player:") -> raw
            lower.startsWith("texture:") -> raw
            lower == "self" || lower == "%player%" -> "self"
            else -> raw
        }
    }

    private fun convertBossbar(
        configRoot: ConfigurationNode,
        out: ConfigurationNode,
        warnings: MutableList<String>,
    ) {
        val bbNode = configRoot.node("bossbar")
        if (!bbNode.node("enabled").getBoolean(false)) return

        val barsNode = bbNode.node("bars")
        if (barsNode.virtual() || !barsNode.isMap) return

        val outBars = out.node("bossbar", "bars")
        var priority = barsNode.childrenMap().size
        for ((key, bar) in barsNode.childrenMap()) {
            val barId = ConverterYaml.sanitizeId(key.toString())
            if (bar.node("announcement-bar").getBoolean(false)) {
                warnings += "TAB bossbar '$barId' is an announcement-bar; timed announcements are not supported in Placard (skipped)."
                continue
            }
            val target = outBars.node(barId)
            target.node("priority").set(priority--)
            val condRaw = bar.node("display-condition").getString("") ?: ""
            target.node("condition").set(convertTabCondition(condRaw, warnings))
            target.node("text").set(convertTabText(bar.node("text").getString("") ?: "", warnings))
            target.node("progress").set(convertTabText(bar.node("progress").getString("100") ?: "100", warnings))
            target.node("color").set(convertTabText(bar.node("color").getString("PURPLE") ?: "PURPLE", warnings))
            target.node("overlay").set(convertTabText(bar.node("style").getString("PROGRESS") ?: "PROGRESS", warnings))
        }
    }

    private fun convertBelowname(
        configRoot: ConfigurationNode,
        out: ConfigurationNode,
        warnings: MutableList<String>,
    ) {
        val bnNode = configRoot.node("belowname-objective").takeIf { !it.virtual() }
            ?: configRoot.node("belowname-number").takeIf { !it.virtual() }
            ?: return
        if (!bnNode.node("enabled").getBoolean(false)) return

        val target = out.node("belowname")
        target.node("enabled").set(true)
        val condRaw = bnNode.node("display-condition").getString("") ?: ""
        target.node("condition").set(convertTabCondition(condRaw, warnings))
        val number = convertTabText(bnNode.node("number").getString("<ph:health>") ?: "<ph:health>", warnings)
        val text = convertTabText(bnNode.node("text").getString("<red>HP</red>") ?: "<red>HP</red>", warnings)
        target.node("number").set(number)
        target.node("text").set(text)
        val fancy = bnNode.node("fancy-display-players").string
            ?: bnNode.node("fancy-display-default").string
            ?: ""
        if (fancy.isNotBlank()) {
            target.node("fancy-display").set(convertTabText(fancy, warnings))
        }
    }

    private fun importAnimations(
        animationsPath: Path,
        targetDataDir: Path,
        warnings: MutableList<String>,
    ): Int {
        if (!Files.exists(animationsPath)) return 0
        val src = runCatching { ConverterYaml.load(animationsPath) }.getOrElse {
            warnings += "Failed to read TAB animations.yml: ${it.message}"
            return 0
        }
        val targetPath = targetDataDir.resolve("animations.yml")
        val targetRoot = if (Files.exists(targetPath)) {
            runCatching { ConverterYaml.load(targetPath) }.getOrElse { ConverterYaml.newRoot(targetPath) }
        } else {
            ConverterYaml.newRoot(targetPath)
        }

        var count = 0
        for ((key, node) in src.childrenMap()) {
            val animId = ConverterYaml.sanitizeId(key.toString())
            val intervalMs = node.node("change-interval").getInt(500)
            val texts = node.node("texts").getList(String::class.java, emptyList()) ?: emptyList()
            if (texts.isEmpty()) continue
            val ticks = (intervalMs / 50).coerceAtLeast(1)
            val dest = targetRoot.node("animations", animId)
            dest.node("interval").set(ticks)
            dest.node("frames").setList(String::class.java, texts.map { convertTabText(it, warnings) })
            count++
        }
        if (count > 0) {
            ConverterYaml.save(targetPath, targetRoot)
        }
        return count
    }

    private fun convertTabCondition(raw: String, warnings: MutableList<String>): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return "true"
        if (trimmed.startsWith("permission:", ignoreCase = true)) {
            return "permission:${trimmed.substringAfter(':').trim()}"
        }
        if (trimmed.startsWith("world=", ignoreCase = true)) {
            return "world:${trimmed.substringAfter('=').trim()}"
        }
        warnings += "TAB display-condition '$trimmed' could not be translated automatically; defaulted to 'true'."
        return "true"
    }

    private fun convertTabText(raw: String, warnings: MutableList<String>): String {
        var text = TAB_GRADIENT_REGEX.replace(raw) { "<gradient:${it.groupValues[1]}:${it.groupValues[3]}>${it.groupValues[2]}</gradient>" }
        text = TAB_ANIMATION_REGEX.replace(text) { "<anim:${ConverterYaml.sanitizeId(it.groupValues[1])}>" }
        if (TAB_CONDITION_REGEX.containsMatchIn(text)) {
            warnings += "TAB conditional placeholder (%condition:...% / %rel_condition:...%) has no built-in equivalent in Placard (use <cond:...>)."
        }
        text = PERCENT_PLACEHOLDER.replace(text) { match ->
            val key = match.groupValues[1]
            val lower = key.lowercase()
            BUILTIN_MAP[lower] ?: run {
                if (lower in TAB_ONLY_PLACEHOLDERS || TAB_ONLY_PREFIXES.any { lower.startsWith(it) }) {
                    warnings += "TAB placeholder '%$key%' has no built-in equivalent in Placard (install PlaceholderAPI or replace it)."
                }
                match.value
            }
        }
        return text
    }

    private companion object {
        val TAB_GRADIENT_REGEX = Regex("<(#[0-9a-fA-F]{6})>(.*?)</(#[0-9a-fA-F]{6})>")
        val TAB_ANIMATION_REGEX = Regex("%animation:([^%]+)%")
        val TAB_CONDITION_REGEX = Regex("%(?:rel_)?condition:([^%]+)%")
        val PERCENT_PLACEHOLDER = Regex("%([a-zA-Z0-9_.:-]+)%")

        val BUILTIN_MAP = mapOf(
            "player" to "<ph:player_name>",
            "uuid" to "<ph:player_uuid>",
            "ping" to "<ph:ping>",
            "world" to "<ph:world>",
            "online" to "<ph:online>",
            "health" to "<ph:health>",
            "xpos" to "<ph:x>",
            "ypos" to "<ph:y>",
            "zpos" to "<ph:z>",
        )

        val TAB_ONLY_PLACEHOLDERS = setOf(
            "worldonline", "time", "date", "staffonline", "nonstaffonline",
            "memory-used", "memory-max", "memory-used-gb", "memory-max-gb",
            "player-version", "player-version-id",
            "luckperms-prefix", "luckperms-suffix", "luckperms-prefixes", "luckperms-suffixes",
            "vault-prefix", "vault-suffix", "displayname", "group", "vanished", "bedrock",
            "tps", "mspt", "deaths", "server", "serveronline", "gamemode",
        )

        val TAB_ONLY_PREFIXES = listOf(
            "bossbar_announce_time_",
            "online_",
            "playerlist-group_",
            "tab_",
            "rel_tab_",
        )
    }
}
