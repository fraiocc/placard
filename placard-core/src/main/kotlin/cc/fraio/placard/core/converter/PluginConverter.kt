package cc.fraio.placard.core.converter

import org.spongepowered.configurate.ConfigurationNode
import org.spongepowered.configurate.yaml.NodeStyle
import org.spongepowered.configurate.yaml.YamlConfigurationLoader
import java.nio.file.Files
import java.nio.file.Path

data class ConversionResult(
    val source: String,
    val importedProfiles: List<String> = emptyList(),
    val importedHolograms: List<String> = emptyList(),
    val importedAnimations: Int = 0,
    val warnings: List<String> = emptyList(),
    val errors: List<String> = emptyList(),
)

interface PluginConverter {
    val id: String
    val pluginFolderName: String
    fun convert(sourceDir: Path, targetDataDir: Path): ConversionResult
}

object ConverterRegistry {
    private val converters: Map<String, PluginConverter> = listOf(
        TabConverter(),
        FeatherBoardConverter(),
        DecentHologramsConverter(),
        FancyHologramsConverter(),
    ).associateBy { it.id }

    fun ids(): List<String> = converters.keys.sorted()

    fun get(id: String): PluginConverter? = converters[id.lowercase()]
}

internal object ConverterYaml {
    fun load(path: Path): ConfigurationNode =
        YamlConfigurationLoader.builder()
            .path(path)
            .nodeStyle(NodeStyle.BLOCK)
            .build()
            .load()

    fun save(path: Path, root: ConfigurationNode) {
        Files.createDirectories(path.parent)
        YamlConfigurationLoader.builder()
            .path(path)
            .nodeStyle(NodeStyle.BLOCK)
            .build()
            .save(root)
    }

    fun newRoot(path: Path): ConfigurationNode =
        YamlConfigurationLoader.builder()
            .path(path)
            .nodeStyle(NodeStyle.BLOCK)
            .build()
            .createNode()

    fun sanitizeId(raw: String): String =
        raw.trim().replace(Regex("[^a-zA-Z0-9_-]"), "_").take(48).ifEmpty { "imported" }

    fun uniqueTargetPath(dir: Path, baseId: String, prefix: String): Path {
        val primary = dir.resolve("$baseId.yml")
        if (!Files.exists(primary)) return primary
        val prefixed = sanitizeId("${prefix}_$baseId")
        val second = dir.resolve("$prefixed.yml")
        if (!Files.exists(second)) return second
        var suffix = 2
        while (true) {
            val suffixStr = "_$suffix"
            val stem = prefixed.take((48 - suffixStr.length).coerceAtLeast(1))
            val candidate = dir.resolve("${stem}${suffixStr}.yml")
            if (!Files.exists(candidate)) return candidate
            suffix++
        }
    }

    fun parseColorArgb(raw: String): Int? {
        val trimmed = raw.trim().lowercase()
        if (trimmed == "transparent" || trimmed == "none") return 0
        if (trimmed == "default") return 0x40000000
        NAMED_COLORS[trimmed]?.let { return it }
        val hex = trimmed.removePrefix("#")
        return when (hex.length) {
            6 -> hex.toLongOrNull(16)?.let { (0xFF000000L or it).toInt() }
            8 -> hex.toLongOrNull(16)?.toInt()
            else -> null
        }
    }

    private val NAMED_COLORS = mapOf(
        "black" to 0xFF000000.toInt(),
        "dark_blue" to 0xFF0000AA.toInt(),
        "dark_green" to 0xFF00AA00.toInt(),
        "dark_aqua" to 0xFF00AAAA.toInt(),
        "dark_red" to 0xFFAA0000.toInt(),
        "dark_purple" to 0xFFAA00AA.toInt(),
        "gold" to 0xFFFFAA00.toInt(),
        "gray" to 0xFFAAAAAA.toInt(),
        "dark_gray" to 0xFF555555.toInt(),
        "blue" to 0xFF5555FF.toInt(),
        "green" to 0xFF55FF55.toInt(),
        "aqua" to 0xFF55FFFF.toInt(),
        "red" to 0xFFFF5555.toInt(),
        "light_purple" to 0xFFFF55FF.toInt(),
        "yellow" to 0xFFFFFF55.toInt(),
        "white" to 0xFFFFFFFF.toInt(),
    )
}
