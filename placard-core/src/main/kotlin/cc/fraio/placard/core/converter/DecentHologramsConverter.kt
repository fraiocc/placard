package cc.fraio.placard.core.converter

import java.nio.file.Files
import java.nio.file.Path

class DecentHologramsConverter : PluginConverter {
    override val id: String = "decentholograms"
    override val pluginFolderName: String = "DecentHolograms"

    override fun convert(sourceDir: Path, targetDataDir: Path): ConversionResult {
        val holosDir = sourceDir.resolve("holograms")
        if (!Files.isDirectory(holosDir)) {
            return ConversionResult(id, errors = listOf("DecentHolograms holograms/ directory not found in ${sourceDir.toAbsolutePath()}"))
        }

        val files = Files.list(holosDir).use { stream ->
            stream.filter { Files.isRegularFile(it) && (it.toString().endsWith(".yml") || it.toString().endsWith(".yaml")) }
                .sorted()
                .toList()
        }
        if (files.isEmpty()) {
            return ConversionResult(id, errors = listOf("No hologram YAML files found in ${holosDir.toAbsolutePath()}"))
        }

        val imported = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        val targetDir = targetDataDir.resolve("holograms")
        Files.createDirectories(targetDir)

        for (file in files) {
            val rawId = file.fileName.toString().substringBeforeLast('.')
            val holoId = ConverterYaml.sanitizeId(rawId)
            val root = runCatching { ConverterYaml.load(file) }.getOrElse {
                warnings += "Skipped malformed DecentHolograms file '${file.fileName}': ${it.message}"
                continue
            }

            if (!root.node("enabled").getBoolean(true)) {
                warnings += "DecentHolograms '$holoId' is disabled (skipped)."
                continue
            }

            val locStr = root.node("location").getString("") ?: ""
            val locParts = locStr.split(':')
            if (locParts.size < 4) {
                warnings += "DecentHolograms '$holoId' has invalid location '$locStr' (skipped)."
                continue
            }
            val world = locParts[0]
            val x = locParts[1].replace(',', '.').toDoubleOrNull()
            val y = locParts[2].replace(',', '.').toDoubleOrNull()
            val z = locParts[3].replace(',', '.').toDoubleOrNull()
            if (x == null || y == null || z == null || !x.isFinite() || !y.isFinite() || !z.isFinite()) {
                warnings += "DecentHolograms '$holoId' has non-numeric coordinates '$locStr' (skipped)."
                continue
            }

            val pages = root.node("pages").childrenList()
            if (pages.isEmpty()) {
                warnings += "DecentHolograms '$holoId' has no pages (skipped)."
                continue
            }
            if (pages.size > 1) {
                warnings += "DecentHolograms '$holoId' has ${pages.size} pages; Placard does not support multi-page holograms (only page 1 imported)."
            }

            val firstPage = pages.first()
            val lines = mutableListOf<String>()
            var hasPerLineOffset = false
            for (lineNode in firstPage.node("lines").childrenList()) {
                val content = lineNode.node("content").getString("") ?: ""
                if (lineNode.node("offsetX").getDouble(0.0) != 0.0 || lineNode.node("offsetZ").getDouble(0.0) != 0.0) {
                    hasPerLineOffset = true
                }
                val upper = content.trim().uppercase()
                if (upper.startsWith("#ICON:") || upper.startsWith("#ENTITY:") || upper.startsWith("#HEAD:") || upper.startsWith("#SMALLHEAD:")) {
                    warnings += "DecentHolograms '$holoId': unsupported item/entity line '$content' skipped (use <icon:...> in Placard)."
                    continue
                }
                lines += content
            }
            if (hasPerLineOffset) {
                warnings += "DecentHolograms '$holoId': per-line offsetX/offsetZ is not supported in Placard (ignored)."
            }

            val clickActions = mutableListOf<String>()
            val actionsNode = firstPage.node("actions")
            if (!actionsNode.virtual() && actionsNode.isMap) {
                val clickTypes = actionsNode.childrenMap().keys.map { it.toString().uppercase() }
                if (clickTypes.size > 1 || clickTypes.any { it != "RIGHT" }) {
                    warnings += "DecentHolograms '$holoId': Placard merges click types (${clickTypes.joinToString(", ")}) into a single click-actions list."
                }
                for ((_, actionListNode) in actionsNode.childrenMap()) {
                    val entries = actionListNode.getList(String::class.java, emptyList()) ?: emptyList()
                    for (entry in entries) {
                        convertAction(holoId, entry, clickActions, warnings)
                    }
                }
            }

            val outPath = ConverterYaml.uniqueTargetPath(targetDir, holoId, "dh")
            val finalId = outPath.fileName.toString().substringBeforeLast('.')
            val out = ConverterYaml.newRoot(outPath)
            out.node("id").set(finalId)
            val displayRange = root.node("display-range").getDouble(64.0)
            out.node("view-distance").set(if (displayRange.isFinite() && displayRange > 0.0) displayRange.coerceIn(1.0, 256.0) else 64.0)
            val perm = root.node("permission").getString("")?.trim().orEmpty()
            if (perm.isNotEmpty()) {
                out.node("condition").set("permission:$perm")
            }
            if (clickActions.isNotEmpty()) {
                out.node("click-actions").setList(String::class.java, clickActions.distinct())
            }
            out.node("location", "world").set(world)
            out.node("location", "x").set(x)
            out.node("location", "y").set(y)
            out.node("location", "z").set(z)
            val facing = root.node("facing").getFloat(0.0f)
            out.node("location", "yaw").set(if (facing.isFinite()) facing else 0.0f)
            out.node("location", "pitch").set(0.0f)
            out.node("lines").setList(String::class.java, lines)

            ConverterYaml.save(outPath, out)
            imported += finalId
        }

        return ConversionResult(
            source = id,
            importedHolograms = imported,
            warnings = warnings.distinct(),
        )
    }

    private fun convertAction(
        holoId: String,
        raw: String,
        out: MutableList<String>,
        warnings: MutableList<String>,
    ) {
        val trimmed = raw.trim()
        val colon = trimmed.indexOf(':')
        if (colon <= 0) {
            warnings += "DecentHolograms '$holoId': unsupported click action '$trimmed' (skipped)."
            return
        }
        val type = trimmed.substring(0, colon).trim().uppercase()
        val arg = trimmed.substring(colon + 1).trim()
        when (type) {
            "CONSOLE" -> out += "[command] ${arg.removePrefix("/")}"
            "COMMAND", "PLAYER" -> out += "[player_command] ${arg.removePrefix("/")}"
            "MESSAGE" -> out += "[message] $arg"
            else -> warnings += "DecentHolograms '$holoId': unsupported click action type '$type' (skipped)."
        }
    }
}
