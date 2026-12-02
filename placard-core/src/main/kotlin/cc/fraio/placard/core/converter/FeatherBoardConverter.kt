package cc.fraio.placard.core.converter

import org.spongepowered.configurate.ConfigurationNode
import java.nio.file.Files
import java.nio.file.Path

class FeatherBoardConverter : PluginConverter {
    override val id: String = "featherboard"
    override val pluginFolderName: String = "FeatherBoard"

    override fun convert(sourceDir: Path, targetDataDir: Path): ConversionResult {
        val boardsDir = sourceDir.resolve("scoreboards")
        if (!Files.isDirectory(boardsDir)) {
            return ConversionResult(id, errors = listOf("FeatherBoard scoreboards/ directory not found in ${sourceDir.toAbsolutePath()}"))
        }

        val files = Files.list(boardsDir).use { stream ->
            stream.filter { Files.isRegularFile(it) && (it.toString().endsWith(".yml") || it.toString().endsWith(".yaml")) }
                .sorted()
                .toList()
        }
        if (files.isEmpty()) {
            return ConversionResult(id, errors = listOf("No scoreboard YAML files found in ${boardsDir.toAbsolutePath()}"))
        }

        val warnings = mutableListOf<String>()

        val configPath = sourceDir.resolve("config.yml")
        val configRoot = if (Files.exists(configPath)) {
            runCatching { ConverterYaml.load(configPath) }.getOrElse {
                warnings += "Failed to parse FeatherBoard config.yml (${it.message}); using defaults."
                null
            }
        } else {
            null
        }

        val hideScore = configRoot?.node("tweaks", "hide-score")?.getBoolean(true) ?: true
        val globalAssigning = readAssigningMethod(configRoot?.node("assigning")) ?: "PERMISSION"
        if (configRoot?.node("resource-pack", "enabled")?.getBoolean(false) == true) {
            warnings += "FeatherBoard config.yml has resource-pack.enabled: true, which is not supported in Placard (skipped)."
        }

        val effectsDir = sourceDir.resolve("effects")
        if (Files.isDirectory(effectsDir)) {
            val hasCustomEffects = Files.list(effectsDir).use { stream ->
                stream.anyMatch { Files.isRegularFile(it) && (it.toString().endsWith(".yml") || it.toString().endsWith(".yaml")) }
            }
            if (hasCustomEffects) {
                warnings += "FeatherBoard custom effects (effects/*.yml) are not supported in Placard (skipped)."
            }
        }

        val animPath = targetDataDir.resolve("animations.yml")
        val animRoot = if (Files.exists(animPath)) {
            runCatching { ConverterYaml.load(animPath) }.getOrElse { ConverterYaml.newRoot(animPath) }
        } else {
            ConverterYaml.newRoot(animPath)
        }
        var animationCount = 0

        val profilePath = targetDataDir.resolve("profiles").resolve("imported_featherboard.yml")
        val out = ConverterYaml.newRoot(profilePath)
        out.node("id").set("imported_featherboard")
        out.node("priority").set(0)
        out.node("condition").set("true")

        val outBoards = out.node("sidebar", "boards")
        var fallbackPriority = files.size
        var importedBoards = 0

        for (file in files) {
            val boardId = ConverterYaml.sanitizeId(file.fileName.toString().substringBeforeLast('.'))
            val root = runCatching { ConverterYaml.load(file) }.getOrElse {
                warnings += "Skipped malformed FeatherBoard file '${file.fileName}': ${it.message}"
                continue
            }

            val settingsNode = root.node("settings")
            if (!settingsNode.node("enabled").virtual() && !settingsNode.node("enabled").getBoolean(true)) {
                warnings += "FeatherBoard '$boardId' is disabled (settings.enabled: false), skipped."
                continue
            }

            val linesNode = root.node("lines")
            if (linesNode.virtual() || (!linesNode.isMap && !linesNode.isList)) {
                warnings += "FeatherBoard file '${file.fileName}' has no valid 'lines' section (skipped)."
                continue
            }

            if (!root.node("images").virtual()) {
                warnings += "FeatherBoard '$boardId' defines resource-pack images, which are not supported in Placard (skipped)."
            }
            if (!root.node("fonts").virtual()) {
                warnings += "FeatherBoard '$boardId' defines custom resource-pack fonts, which are not supported in Placard (skipped)."
            }
            for (scriptKey in SCRIPT_SECTIONS) {
                if (!root.node(scriptKey).virtual()) {
                    warnings += "FeatherBoard '$boardId' uses '$scriptKey' JavaScript scripts, which are not supported in Placard (skipped)."
                }
            }

            val scalarSettings = buildMap<String, String> {
                if (settingsNode.isMap) {
                    for ((k, v) in settingsNode.childrenMap()) {
                        val key = k.toString()
                        if (key !in BEHAVIOUR_SETTINGS && !v.isList && !v.isMap) {
                            v.string?.let { put(key, it) }
                        }
                    }
                }
            }

            val boardPriority = if (!settingsNode.node("priority").virtual()) {
                settingsNode.node("priority").getInt(fallbackPriority--)
            } else {
                fallbackPriority--
            }

            val boardAssigning = readAssigningMethod(settingsNode.node("assigning")) ?: globalAssigning
            val boardCondition = resolveCondition(boardId, boardAssigning, warnings)

            val boardOut = outBoards.node(boardId)
            boardOut.node("priority").set(boardPriority)
            boardOut.node("condition").set(boardCondition)
            boardOut.node("number-format").set(if (hideScore) "blank" else "default")

            var title: String? = null
            val renderedLines = mutableListOf<String>()

            val topTitleNode = root.node("title")
            if (!topTitleNode.virtual()) {
                val (value, addedAnims) = convertLineNode(
                    node = topTitleNode,
                    boardId = boardId,
                    lineKey = "title",
                    settings = scalarSettings,
                    animRoot = animRoot,
                    warnings = warnings,
                )
                animationCount += addedAnims
                title = value
            }

            val lineEntries: List<Pair<String, ConfigurationNode>> = if (linesNode.isMap) {
                linesNode.childrenMap().entries.map { (k, v) -> k.toString() to v }
            } else {
                linesNode.childrenList().mapIndexed { idx, node -> "line_$idx" to node }
            }

            for ((lineKey, lineNode) in lineEntries) {
                val (lineValue, addedAnims) = convertLineNode(
                    node = lineNode,
                    boardId = boardId,
                    lineKey = lineKey,
                    settings = scalarSettings,
                    animRoot = animRoot,
                    warnings = warnings,
                )
                animationCount += addedAnims

                if (title == null && lineKey.equals("title", ignoreCase = true)) {
                    title = lineValue
                } else {
                    renderedLines += lineValue
                }
            }

            if (title == null) {
                title = if (renderedLines.isNotEmpty()) renderedLines.removeAt(0) else "<bold><gold>Placard</gold></bold>"
            }

            if (renderedLines.size > 15) {
                warnings += "FeatherBoard '$boardId' has ${renderedLines.size} lines; truncated to 15."
            }
            boardOut.node("title").set(title)
            boardOut.node("lines").setList(String::class.java, renderedLines.take(15))
            importedBoards++
        }

        if (importedBoards == 0) {
            return ConversionResult(id, warnings = warnings.distinct(), errors = listOf("No enabled/valid FeatherBoard scoreboards were imported."))
        }

        if (animationCount > 0) {
            ConverterYaml.save(animPath, animRoot)
        }
        ConverterYaml.save(profilePath, out)
        return ConversionResult(
            source = id,
            importedProfiles = listOf("imported_featherboard"),
            importedAnimations = animationCount,
            warnings = warnings.distinct(),
        )
    }

    private fun readAssigningMethod(node: ConfigurationNode?): String? {
        if (node == null || node.virtual()) return null
        val raw = if (node.isList) {
            node.getList(String::class.java, emptyList())?.firstOrNull()
        } else {
            node.string
        }
        return raw?.trim()?.takeIf { it.isNotEmpty() && !it.equals("global", ignoreCase = true) }
    }

    private fun resolveCondition(boardId: String, assigning: String, warnings: MutableList<String>): String {
        if (boardId == "default") return "true"
        return when (assigning.uppercase()) {
            "PERMISSION" -> "permission:featherboard.group.$boardId"
            "WORLD" -> "world:$boardId"
            "GROUP" -> {
                warnings += "FeatherBoard '$boardId' uses GROUP assigning; mapped to 'permission:group.$boardId' (verify with your permission plugin)."
                "permission:group.$boardId"
            }
            else -> {
                warnings += "FeatherBoard '$boardId' uses assigning '$assigning', which has no direct Placard equivalent (defaulted to 'permission:featherboard.group.$boardId')."
                "permission:featherboard.group.$boardId"
            }
        }
    }

    private fun convertLineNode(
        node: ConfigurationNode,
        boardId: String,
        lineKey: String,
        settings: Map<String, String>,
        animRoot: ConfigurationNode,
        warnings: MutableList<String>,
    ): Pair<String, Int> {
        if (!node.isMap) {
            val scalar = node.string ?: return "" to 0
            return (convertFrame(scalar, boardId, settings, warnings) ?: "") to 0
        }

        if (node.node("random").getBoolean(false)) {
            warnings += "FeatherBoard '$boardId' line '$lineKey' uses random: true; Placard plays animation frames sequentially."
        }

        val framesNode = when {
            !node.node("frames").virtual() -> node.node("frames")
            !node.node("text").virtual() -> node.node("text")
            else -> null
        }
        val rawFrames = framesNode?.getList(String::class.java, emptyList()) ?: emptyList()
        val interval = node.node("interval").getInt(20).coerceAtLeast(1)
        val convertedFrames = rawFrames.mapNotNull { convertFrame(it, boardId, settings, warnings) }

        return when {
            convertedFrames.isEmpty() -> "" to 0
            convertedFrames.size == 1 -> convertedFrames.first() to 0
            else -> {
                val animId = ConverterYaml.sanitizeId("fb_${boardId}_$lineKey")
                val animNode = animRoot.node("animations", animId)
                animNode.node("interval").set(interval)
                animNode.node("frames").setList(String::class.java, convertedFrames)
                "<anim:$animId>" to 1
            }
        }
    }

    private fun convertFrame(
        raw: String,
        boardId: String,
        settings: Map<String, String>,
        warnings: MutableList<String>,
    ): String? {
        var text = SETTING_TAG.replace(raw) { match ->
            val key = match.groupValues[1].trim()
            settings[key] ?: run {
                warnings += "FeatherBoard '$boardId': unresolved setting '{{ setting:$key }}' left empty."
                ""
            }
        }

        val metaMatch = FRAME_METADATA_PREFIX.find(text)
        if (metaMatch != null) {
            val tokens = metaMatch.groupValues[1].split('|').map { it.trim() }.filter { it.isNotEmpty() }
            if (tokens.any { it.equals("disabled", ignoreCase = true) }) {
                return null
            }
            for (token in tokens) {
                val lower = token.lowercase()
                when {
                    lower.startsWith("font:") -> warnings += "FeatherBoard '$boardId' uses custom font metadata '|$token|', which was stripped."
                    lower == "hide" || lower == "visible:false" -> warnings += "FeatherBoard '$boardId' uses frame visibility metadata '|$token|', which was stripped."
                    lower.startsWith("score:") || lower.all { it.isDigit() } -> warnings += "FeatherBoard '$boardId' uses per-frame score metadata '|$token|', which was stripped."
                }
            }
            text = text.substring(metaMatch.range.last + 1)
        }

        if (INLINE_SCRIPT_TAG.containsMatchIn(text)) {
            warnings += "FeatherBoard '$boardId' uses inline script tags (<% ... %>), which are not supported in Placard (stripped)."
            text = INLINE_SCRIPT_TAG.replace(text, "")
        }

        if (IMAGE_OR_OFFSET_TAG.containsMatchIn(text)) {
            warnings += "FeatherBoard '$boardId' uses {{ image:... }} / {{ offset:... }} resource-pack tags, which are not supported in Placard (stripped)."
            text = IMAGE_OR_OFFSET_TAG.replace(text, "")
        }

        val afterEffects = EFFECT_TAG.replace(text, "")
        if (afterEffects != text) {
            warnings += "FeatherBoard '$boardId' uses custom effect tags (<scroll>/<glow>/<multiply>/etc.) which were stripped."
            text = afterEffects
        }

        return CURLY_PLACEHOLDER.replace(text) { match ->
            val name = match.groupValues[1].lowercase()
            BUILTIN_MAP[name] ?: run {
                if (name.startsWith("placeholderapi_")) {
                    "%${name.removePrefix("placeholderapi_")}%"
                } else {
                    warnings += "FeatherBoard '$boardId': unmapped placeholder '{$name}' converted to '%$name%' (verify with PlaceholderAPI)."
                    "%$name%"
                }
            }
        }
    }

    private companion object {
        val SETTING_TAG = Regex("\\{\\{\\s*setting:([a-zA-Z0-9-]+)\\s*}}")
        val IMAGE_OR_OFFSET_TAG = Regex("\\{\\{\\s*(?:image|offset):[^}]+}}", RegexOption.IGNORE_CASE)
        val INLINE_SCRIPT_TAG = Regex("<%.*?%>", RegexOption.DOT_MATCHES_ALL)
        val FRAME_METADATA_PREFIX = Regex("^\\|((?:(?:score:-?\\d+|-?\\d+|hide|show|visible:(?:true|false)|static|disabled|font:[a-z0-9_.-]+:[a-z0-9_.-]+)\\|)+)", RegexOption.IGNORE_CASE)
        val CURLY_PLACEHOLDER = Regex("(?<!\\{)\\{([a-zA-Z0-9_.-]+)}(?!})")
        val EFFECT_TAG = Regex("</?(scroll|glow|pulse|wave|fade|delay|repeat|multiply|whenempty|script)[^>]*>", RegexOption.IGNORE_CASE)

        val SCRIPT_SECTIONS = listOf("script-pre", "script-post", "compile-script-pre", "compile-script-post")
        val BEHAVIOUR_SETTINGS = setOf(
            "priority",
            "assigning",
            "fallback",
            "enabled",
            "include-in-debug",
            "reset-on-override",
            "prevent-override",
        )

        val BUILTIN_MAP = mapOf(
            "player" to "<ph:player_name>",
            "playername" to "<ph:player_name>",
            "onlineplayers" to "<ph:online>",
            "ping" to "<ph:ping>",
            "world" to "<ph:world>",
            "health" to "<ph:health>",
            "maxhealth" to "<ph:max_health>",
            "level" to "<ph:level>",
            "x" to "<ph:x>",
            "y" to "<ph:y>",
            "z" to "<ph:z>",
        )
    }
}
