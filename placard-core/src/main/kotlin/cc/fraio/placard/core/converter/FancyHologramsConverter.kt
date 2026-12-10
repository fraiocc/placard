package cc.fraio.placard.core.converter

import java.nio.file.Files
import java.nio.file.Path

class FancyHologramsConverter : PluginConverter {
    override val id: String = "fancyholograms"
    override val pluginFolderName: String = "FancyHolograms"

    override fun convert(sourceDir: Path, targetDataDir: Path): ConversionResult {
        val entries = collectHologramNodes(sourceDir)
        if (entries.isEmpty()) {
            return ConversionResult(
                id,
                errors = listOf("No FancyHolograms holograms.yml or holograms/*.yml found in ${sourceDir.toAbsolutePath()}"),
            )
        }

        val imported = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        val targetDir = targetDataDir.resolve("holograms")
        Files.createDirectories(targetDir)

        for ((rawKey, rawNode) in entries) {
            val holoId = ConverterYaml.sanitizeId(rawKey)
            val node = if (!rawNode.node("data").virtual() && rawNode.node("data").isMap) rawNode.node("data") else rawNode
            val type = (rawNode.node("type").string ?: node.node("type").string ?: "TEXT").uppercase()
            if (type != "TEXT") {
                warnings += "FancyHolograms '$holoId' has type '$type'; Placard only supports TEXT holograms (skipped)."
                continue
            }

            val locNode = if (!node.node("location").virtual()) node.node("location") else rawNode.node("location")
            if (locNode.virtual()) {
                warnings += "FancyHolograms '$holoId' has no location (skipped)."
                continue
            }

            val x = locNode.node("x").getDouble(0.0)
            val y = locNode.node("y").getDouble(64.0)
            val z = locNode.node("z").getDouble(0.0)
            if (!x.isFinite() || !y.isFinite() || !z.isFinite()) {
                warnings += "FancyHolograms '$holoId' has non-numeric coordinates (skipped)."
                continue
            }

            val linkedNpc = node.node("linkedNpc").string ?: node.node("linkedNpcName").string
            if (!linkedNpc.isNullOrBlank()) {
                warnings += "FancyHolograms '$holoId': linkedNpc ('$linkedNpc') is not supported in Placard (imported at static coordinates)."
            }

            val outPath = ConverterYaml.uniqueTargetPath(targetDir, holoId, "fh")
            val finalId = outPath.fileName.toString().substringBeforeLast('.')
            val out = ConverterYaml.newRoot(outPath)

            out.node("id").set(finalId)
            val visDist = node.node("visibility_distance").getDouble(-1.0)
            out.node("view-distance").set(if (visDist.isFinite() && visDist > 0.0) visDist else 48.0)

            when (node.node("visibility").getString("ALL")?.uppercase()) {
                "PERMISSION_NEEDED" -> out.node("condition").set("permission:fancyholograms.viewhologram.$holoId")
                "MANUAL" -> warnings += "FancyHolograms '$holoId': visibility 'MANUAL' is not supported in Placard (defaulted to always visible)."
            }

            val yaw = locNode.node("yaw").getFloat(0f)
            val pitch = locNode.node("pitch").getFloat(0f)
            out.node("location", "world").set(locNode.node("world").getString("world") ?: "world")
            out.node("location", "x").set(x)
            out.node("location", "y").set(y)
            out.node("location", "z").set(z)
            out.node("location", "yaw").set(if (yaw.isFinite()) yaw else 0f)
            out.node("location", "pitch").set(if (pitch.isFinite()) pitch else 0f)

            val lines = node.node("text").getList(String::class.java, emptyList()) ?: emptyList()
            out.node("lines").setList(String::class.java, lines)

            val style = out.node("style")
            val billboard = node.node("billboard").getString("CENTER")?.uppercase() ?: "CENTER"
            style.node("billboard").set(if (billboard in VALID_BILLBOARDS) billboard else "CENTER")

            val alignmentRaw = node.node("text_alignment").string ?: node.node("alignment").string ?: "CENTER"
            val alignment = alignmentRaw.uppercase()
            style.node("alignment").set(if (alignment in VALID_ALIGNMENTS) alignment else "CENTER")

            val sx = (if (!node.node("scale_x").virtual()) node.node("scale_x").getFloat(1f) else node.node("scale", "x").getFloat(1f))
                .let { if (it.isFinite()) it.coerceIn(0.05f, 64f) else 1f }
            val sy = (if (!node.node("scale_y").virtual()) node.node("scale_y").getFloat(1f) else node.node("scale", "y").getFloat(1f))
                .let { if (it.isFinite()) it.coerceIn(0.05f, 64f) else 1f }
            val sz = (if (!node.node("scale_z").virtual()) node.node("scale_z").getFloat(1f) else node.node("scale", "z").getFloat(1f))
                .let { if (it.isFinite()) it.coerceIn(0.05f, 64f) else 1f }
            style.node("scale", "x").set(sx)
            style.node("scale", "y").set(sy)
            style.node("scale", "z").set(sz)
            val tx = (if (!node.node("translation_x").virtual()) node.node("translation_x").getFloat(0f) else node.node("translation", "x").getFloat(0f))
                .let { if (it.isFinite()) it.coerceIn(-64f, 64f) else 0f }
            val ty = (if (!node.node("translation_y").virtual()) node.node("translation_y").getFloat(0f) else node.node("translation", "y").getFloat(0f))
                .let { if (it.isFinite()) it.coerceIn(-64f, 64f) else 0f }
            val tz = (if (!node.node("translation_z").virtual()) node.node("translation_z").getFloat(0f) else node.node("translation", "z").getFloat(0f))
                .let { if (it.isFinite()) it.coerceIn(-64f, 64f) else 0f }
            style.node("translation", "x").set(tx)
            style.node("translation", "y").set(ty)
            style.node("translation", "z").set(tz)

            val bgRaw = node.node("background").string?.trim()
            val useDefaultBg = bgRaw != null && bgRaw.equals("default", ignoreCase = true)
            val bgColor = if (useDefaultBg) 0x40000000 else (bgRaw?.let(ConverterYaml::parseColorArgb) ?: 0x40000000)
            style.node("background-color").set(bgColor)
            style.node("text-opacity").set(255)
            style.node("line-width").set(node.node("line_width").getInt(200).coerceIn(1, 2000))
            style.node("shadow").set(node.node("text_shadow").getBoolean(false))
            style.node("see-through").set(node.node("see_through").getBoolean(false))
            style.node("default-background").set(useDefaultBg)

            ConverterYaml.save(outPath, out)
            imported += finalId
        }

        return ConversionResult(
            source = id,
            importedHolograms = imported,
            warnings = warnings.distinct(),
        )
    }

    private fun collectHologramNodes(sourceDir: Path): List<Pair<String, org.spongepowered.configurate.ConfigurationNode>> {
        val result = mutableListOf<Pair<String, org.spongepowered.configurate.ConfigurationNode>>()
        val singleFile = sourceDir.resolve("holograms.yml")
        if (Files.exists(singleFile)) {
            runCatching { ConverterYaml.load(singleFile) }.getOrNull()?.node("holograms")?.childrenMap()?.forEach { (k, v) ->
                result += k.toString() to v
            }
        }
        val holosDir = sourceDir.resolve("holograms")
        if (Files.isDirectory(holosDir)) {
            Files.list(holosDir).use { stream ->
                stream.filter { Files.isRegularFile(it) && (it.toString().endsWith(".yml") || it.toString().endsWith(".yaml")) }
                    .sorted()
                    .forEach { file ->
                        val id = file.fileName.toString().substringBeforeLast('.')
                        runCatching { ConverterYaml.load(file) }.getOrNull()?.let { result += id to it }
                    }
            }
        }
        return result
    }

    private companion object {
        val VALID_BILLBOARDS = setOf("CENTER", "FIXED", "HORIZONTAL", "VERTICAL")
        val VALID_ALIGNMENTS = setOf("CENTER", "LEFT", "RIGHT")
    }
}
