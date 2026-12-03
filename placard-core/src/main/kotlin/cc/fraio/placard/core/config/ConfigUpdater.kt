package cc.fraio.placard.core.config

import org.spongepowered.configurate.ConfigurationNode
import org.spongepowered.configurate.yaml.NodeStyle
import org.spongepowered.configurate.yaml.YamlConfigurationLoader
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.logging.Level
import java.util.logging.Logger

internal enum class SyncOutcome {
    CREATED,
    UNCHANGED,
    REPLACED_DEFAULT,
    MERGED_MISSING,
    SKIPPED_INVALID,
}

internal class ConfigUpdater(
    private val dataDir: Path,
    private val logger: Logger = Logger.getLogger("Placard"),
) {
    private val hashFile: Path = dataDir.resolve(".config-hashes")

    fun sync(
        path: Path,
        key: String,
        defaultContent: String,
        versionKey: String,
        targetVersion: Int,
    ): SyncOutcome {
        val normalizedDefault = normalize(defaultContent)
        val defaultHash = sha256(normalizedDefault)
        val hashes = loadHashes()

        if (!Files.exists(path)) {
            path.parent?.let(Files::createDirectories)
            Files.writeString(path, normalizedDefault)
            hashes[key] = defaultHash
            saveHashes(hashes)
            return SyncOutcome.CREATED
        }

        val currentContent = runCatching { normalize(Files.readString(path)) }.getOrNull()
            ?: return SyncOutcome.SKIPPED_INVALID
        val currentHash = sha256(currentContent)
        val recordedHash = hashes[key]

        if (currentHash == defaultHash) {
            if (recordedHash != defaultHash) {
                hashes[key] = defaultHash
                saveHashes(hashes)
            }
            return SyncOutcome.UNCHANGED
        }

        if (recordedHash != null && currentHash == recordedHash) {
            Files.writeString(path, normalizedDefault)
            hashes[key] = defaultHash
            saveHashes(hashes)
            return SyncOutcome.REPLACED_DEFAULT
        }

        val existingLoader = YamlConfigurationLoader.builder()
            .path(path)
            .nodeStyle(NodeStyle.BLOCK)
            .build()
        val existingRoot = runCatching { existingLoader.load() }.getOrNull()
            ?: return SyncOutcome.SKIPPED_INVALID
        val defaultRoot = runCatching {
            YamlConfigurationLoader.builder()
                .source { normalizedDefault.reader().buffered() }
                .build()
                .load()
        }.getOrNull() ?: return SyncOutcome.SKIPPED_INVALID

        var changed = mergeMissing(existingRoot, defaultRoot, skipKey = versionKey)
        val versionNode = existingRoot.node(versionKey)
        val existingVersion = versionNode.getInt(0)
        if (versionNode.virtual() || existingVersion in 1 until targetVersion) {
            versionNode.set(targetVersion)
            changed = true
        }

        if (!changed) return SyncOutcome.UNCHANGED

        runCatching { existingLoader.save(existingRoot) }
            .onFailure { logger.log(Level.WARNING, "Failed to save merged config ${path.fileName}", it) }
        return SyncOutcome.MERGED_MISSING
    }

    private fun mergeMissing(
        target: ConfigurationNode,
        defaults: ConfigurationNode,
        skipKey: String?,
    ): Boolean {
        if (!defaults.isMap) return false
        var added = false
        for ((k, defaultChild) in defaults.childrenMap()) {
            val keyStr = k.toString()
            if (skipKey != null && keyStr == skipKey) continue
            val targetChild = target.node(k)
            if (targetChild.virtual()) {
                targetChild.from(defaultChild)
                added = true
            } else if (targetChild.isMap && defaultChild.isMap) {
                if (mergeMissing(targetChild, defaultChild, skipKey = null)) {
                    added = true
                }
            }
        }
        return added
    }

    private fun loadHashes(): MutableMap<String, String> {
        val map = LinkedHashMap<String, String>()
        if (!Files.exists(hashFile)) return map
        runCatching {
            for (line in Files.readAllLines(hashFile)) {
                val sep = line.indexOf('=')
                if (sep > 0) {
                    map[line.substring(0, sep)] = line.substring(sep + 1)
                }
            }
        }.onFailure { logger.log(Level.WARNING, "Failed to read config hashes", it) }
        return map
    }

    private fun saveHashes(hashes: Map<String, String>) {
        runCatching {
            Files.createDirectories(dataDir)
            val body = hashes.entries.joinToString("\n") { "${it.key}=${it.value}" } + "\n"
            Files.writeString(hashFile, body)
        }.onFailure { logger.log(Level.WARNING, "Failed to write config hashes", it) }
    }

    private fun normalize(text: String): String = text.replace("\r\n", "\n")

    private fun sha256(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return buildString(digest.size * 2) {
            for (b in digest) {
                append(HEX[(b.toInt() ushr 4) and 0xF])
                append(HEX[b.toInt() and 0xF])
            }
        }
    }

    private companion object {
        const val HEX = "0123456789abcdef"
    }
}
