package cc.fraio.placard.velocity

import com.velocitypowered.api.event.ResultedEvent
import com.velocitypowered.api.event.Subscribe
import com.velocitypowered.api.event.connection.LoginEvent
import com.velocitypowered.api.event.proxy.ProxyPingEvent
import com.velocitypowered.api.proxy.ProxyServer
import com.velocitypowered.api.proxy.server.ServerPing
import com.velocitypowered.api.util.Favicon
import net.kyori.adventure.key.Key
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.JoinConfiguration
import net.kyori.adventure.text.ObjectComponent
import net.kyori.adventure.text.TextComponent
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextDecoration
import net.kyori.adventure.text.minimessage.MiniMessage
import net.kyori.adventure.text.minimessage.tag.Tag
import net.kyori.adventure.text.minimessage.tag.resolver.ArgumentQueue
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
import net.kyori.adventure.text.`object`.ObjectContents
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer
import org.slf4j.Logger
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.ThreadLocalRandom
import kotlin.math.roundToInt

class VelocityMotdManager(
    private val plugin: Any,
    private val server: ProxyServer,
    private val dataDir: Path,
    private val logger: Logger,
) {
    private val miniMessage = MiniMessage.miniMessage()
    private val legacySection = LegacyComponentSerializer.builder()
        .character('§')
        .build()

    @Volatile
    var config: VelocityMotdConfig = VelocityMotdConfig()
        private set

    @Volatile
    private var iconCache: Map<String, Favicon> = emptyMap()

    @Volatile
    private var iconList: List<Favicon> = emptyList()

    fun reload() {
        val loaded = runCatching { VelocityMotdConfig.loadOrCreate(dataDir) }.onFailure { err ->
            logger.warn("Failed to load Velocity motd.yml", err)
        }.getOrNull() ?: return
        config = loaded
        loadIcons()
    }

    private val saveLock = Any()

    fun setMaintenance(enabled: Boolean): Boolean {
        config = config.copy(maintenance = enabled)
        server.scheduler.buildTask(plugin, Runnable {
            synchronized(saveLock) {
                runCatching { VelocityMotdConfig.saveMaintenanceFlag(dataDir, enabled) }.onFailure { err ->
                    logger.warn("Failed to save maintenance state to motd.yml", err)
                }
            }
        }).schedule()
        return enabled
    }

    private fun loadIcons() {
        val iconsDir = dataDir.resolve("motd-icons")
        if (!Files.isDirectory(iconsDir)) {
            iconCache = emptyMap()
            iconList = emptyList()
            return
        }
        val map = LinkedHashMap<String, Favicon>()
        runCatching {
            Files.list(iconsDir).use { stream ->
                stream.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".png", ignoreCase = true) }
                    .sorted()
                    .forEach { file ->
                        runCatching {
                            map[file.fileName.toString().lowercase()] = Favicon.create(file)
                        }.onFailure { err ->
                            logger.warn("Failed to load MOTD icon '{}' (must be 64x64 PNG)", file.fileName, err)
                        }
                    }
            }
        }
        iconCache = map
        iconList = map.values.toList()
    }

    @Subscribe
    fun onProxyPing(event: ProxyPingEvent) {
        val cfg = config
        if (!cfg.enabled) return

        val supportsSprites = event.connection.protocolVersion.protocol >= PROTOCOL_1_21_9
        val ping = event.ping
        val baseOnline = ping.players.map { it.online }.orElse(server.playerCount)
        val baseMax = ping.players.map { it.max }.orElse(server.configuration.showMaxPlayers)
        val online = (baseOnline + cfg.fakePlayersAdd).coerceAtLeast(0)
        val maxPlayers = when {
            cfg.justXMore > 0 -> online + cfg.justXMore
            cfg.maxPlayers >= 0 -> cfg.maxPlayers
            else -> baseMax
        }

        val ctx = PingContext(
            online = online,
            maxPlayers = maxPlayers,
            supportsSprites = supportsSprites,
            cfg = cfg,
        )

        val builder = ping.asBuilder()
        if (cfg.hidePlayers) {
            builder.nullPlayers()
        } else {
            builder.onlinePlayers(online)
            builder.maximumPlayers(maxPlayers)
        }

        if (cfg.maintenance) {
            val m = cfg.maintenanceMotd
            builder.description(renderTwoLines(m.line1, m.line2, ctx))
            builder.version(ServerPing.Version(-1, renderLegacy(m.versionText, ctx)))
            if (!cfg.hidePlayers && m.hover.isNotEmpty()) {
                builder.clearSamplePlayers()
                builder.samplePlayers(*buildSamplePlayers(m.hover, ctx))
            }
            resolveIcon(m.icon ?: cfg.icon)?.let { builder.favicon(it) }
            event.ping = builder.build()
            return
        }

        val entry = pickEntry(cfg.entries)
        if (entry != null) {
            builder.description(renderTwoLines(entry.line1, entry.line2, ctx))
        }

        val hoverLines = entry?.hover ?: cfg.hover
        if (!cfg.hidePlayers && hoverLines.isNotEmpty()) {
            builder.clearSamplePlayers()
            builder.samplePlayers(*buildSamplePlayers(hoverLines, ctx))
        }

        val versionCfg = entry?.version ?: cfg.version
        if (versionCfg.enabled) {
            val proto = if (versionCfg.forceShow) -1 else ping.version.protocol
            builder.version(ServerPing.Version(proto, renderLegacy(versionCfg.text, ctx)))
        }

        resolveIcon(entry?.icon ?: cfg.icon)?.let { builder.favicon(it) }
        event.ping = builder.build()
    }

    @Subscribe
    fun onLogin(event: LoginEvent) {
        val cfg = config
        if (!cfg.enabled || !cfg.maintenance || !cfg.maintenanceMotd.blockJoin) return
        if (event.player.hasPermission("placard.maintenance.bypass")) return
        val kick = deserializeMotd(
            cfg.maintenanceMotd.kickMessage,
            PingContext(server.playerCount, server.configuration.showMaxPlayers, supportsSprites = false, cfg = cfg),
        )
        event.result = ResultedEvent.ComponentResult.denied(kick)
    }

    private fun pickEntry(entries: List<VelocityMotdEntry>): VelocityMotdEntry? {
        if (entries.isEmpty()) return null
        if (entries.size == 1) return entries[0]
        var total = 0
        for (i in entries.indices) total += entries[i].weight
        if (total <= 0) return entries[0]
        var roll = ThreadLocalRandom.current().nextInt(total)
        for (i in entries.indices) {
            roll -= entries[i].weight
            if (roll < 0) return entries[i]
        }
        return entries.last()
    }

    private fun resolveIcon(spec: String?): Favicon? {
        if (spec.isNullOrBlank()) return null
        if (spec.equals("random", ignoreCase = true)) {
            val list = iconList
            if (list.isEmpty()) return null
            return list[ThreadLocalRandom.current().nextInt(list.size)]
        }
        return iconCache[spec.lowercase()]
    }

    private fun buildSamplePlayers(lines: List<String>, ctx: PingContext): Array<ServerPing.SamplePlayer> =
        Array(lines.size) { i ->
            ServerPing.SamplePlayer(renderLegacy(lines[i], ctx), UUID(0L, i.toLong() + 1L))
        }

    private fun renderTwoLines(line1: String, line2: String, ctx: PingContext): Component {
        val c1 = renderLine(line1, ctx)
        if (line2.isEmpty()) return c1
        val c2 = renderLine(line2, ctx)
        return Component.join(JoinConfiguration.newlines(), c1, c2)
    }

    private fun renderLine(raw: String, ctx: PingContext): Component {
        val trimmed = raw.trim()
        val centered = trimmed.startsWith("<center>", ignoreCase = true) && trimmed.endsWith("</center>", ignoreCase = true)
        val inner = if (centered) trimmed.substring(8, trimmed.length - 9) else raw
        val component = deserializeMotd(inner, ctx)
        if (!centered) return component
        val pad = computeCenterSpaces(component)
        if (pad <= 0) return component
        return Component.text(" ".repeat(pad)).append(component)
    }

    private fun renderLegacy(raw: String, ctx: PingContext): String {
        val legacyCtx = if (!ctx.supportsSprites) {
            ctx
        } else {
            ctx.legacyCtx ?: ctx.copy(supportsSprites = false).also { ctx.legacyCtx = it }
        }
        return legacySection.serialize(deserializeMotd(raw, legacyCtx))
    }

    private fun deserializeMotd(raw: String, ctx: PingContext): Component {
        var text = if (ctx.cfg.legacyAmpersandSupport) convertLegacyAmpersand(raw) else raw
        text = PERCENT_PH.replace(text) { "<ph:${it.groupValues[1]}>" }
        val resolver = ctx.cachedResolver ?: TagResolver.builder()
            .resolver(TagResolver.resolver("ph") { args, _ -> resolvePlaceholder(args, ctx) })
            .resolver(TagResolver.resolver("icon") { args, _ -> resolveIconTag(args, ctx) })
            .resolver(TagResolver.resolver("sprite") { args, _ -> resolveSpriteTag(args, ctx) })
            .build()
            .also { ctx.cachedResolver = it }
        return miniMessage.deserialize(text, resolver)
    }

    private fun resolvePlaceholder(args: ArgumentQueue, ctx: PingContext): Tag {
        if (!args.hasNext()) return Tag.selfClosingInserting(Component.empty())
        val first = args.pop().value().lowercase()
        val second = if (args.hasNext()) args.pop().value() else null
        val value = when (first) {
            "online", "network_online" -> ctx.online.toString()
            "max_players", "network_max", "max" -> ctx.maxPlayers.toString()
            "server_online" -> {
                if (second.isNullOrBlank()) "0"
                else server.getServer(second).map { it.playersConnected.size.toString() }.orElse("0")
            }
            else -> ""
        }
        return Tag.selfClosingInserting(Component.text(value))
    }

    private fun resolveIconTag(args: ArgumentQueue, ctx: PingContext): Tag {
        if (!args.hasNext()) return Tag.selfClosingInserting(Component.empty())
        val alias = args.pop().value()
        val def = ctx.cfg.spriteIcons[alias] ?: return Tag.selfClosingInserting(Component.empty())
        if (!ctx.supportsSprites || def.sprite.isEmpty()) {
            return Tag.selfClosingInserting(miniMessage.deserialize(def.fallback))
        }
        val atlasKey = parseKeyOrNull(def.atlas) ?: return Tag.selfClosingInserting(miniMessage.deserialize(def.fallback))
        val spriteKey = parseKeyOrNull(def.sprite) ?: return Tag.selfClosingInserting(miniMessage.deserialize(def.fallback))
        return Tag.selfClosingInserting(Component.`object`(ObjectContents.sprite(atlasKey, spriteKey)).color(NamedTextColor.WHITE))
    }

    private fun resolveSpriteTag(args: ArgumentQueue, ctx: PingContext): Tag {
        if (!args.hasNext()) return Tag.selfClosingInserting(Component.empty())
        val parts = ArrayList<String>(4)
        while (args.hasNext()) parts.add(args.pop().value())
        if (!ctx.supportsSprites) return Tag.selfClosingInserting(Component.empty())
        val (atlasRaw, spriteRaw) = when (parts.size) {
            1 -> "minecraft:blocks" to parts[0]
            2 -> parts[0] to parts[1]
            3 -> "${parts[0]}:${parts[1]}" to parts[2]
            else -> "${parts[0]}:${parts[1]}" to "${parts[2]}:${parts[3]}"
        }
        val atlasKey = parseKeyOrNull(atlasRaw) ?: return Tag.selfClosingInserting(Component.empty())
        val spriteKey = parseKeyOrNull(spriteRaw) ?: return Tag.selfClosingInserting(Component.empty())
        return Tag.selfClosingInserting(Component.`object`(ObjectContents.sprite(atlasKey, spriteKey)).color(NamedTextColor.WHITE))
    }

    private fun parseKeyOrNull(raw: String): Key? =
        runCatching { Key.key(raw) }.getOrNull()

    private fun computeCenterSpaces(component: Component): Int {
        val pixelWidth = computePixelWidth(component, inheritedBold = false)
        if (pixelWidth <= 0) return 0
        val remaining = MOTD_PIXEL_WIDTH - pixelWidth
        if (remaining <= 0) return 0
        return (remaining / 2.0 / SPACE_WIDTH).roundToInt().coerceAtLeast(0)
    }

    private fun computePixelWidth(component: Component, inheritedBold: Boolean): Int {
        val boldState = component.decoration(TextDecoration.BOLD)
        val bold = when (boldState) {
            TextDecoration.State.TRUE -> true
            TextDecoration.State.FALSE -> false
            TextDecoration.State.NOT_SET -> inheritedBold
        }
        var width = when (component) {
            is TextComponent -> {
                var w = 0
                val text = component.content()
                for (i in text.indices) {
                    val ch = text[i]
                    w += charWidth(ch) + 1 + if (bold && ch != ' ') 1 else 0
                }
                w
            }
            is ObjectComponent -> 9
            else -> 0
        }
        for (child in component.children()) {
            width += computePixelWidth(child, bold)
        }
        return width
    }

    private fun charWidth(ch: Char): Int = when (ch) {
        '!', '.', ',', ':', ';', 'i', '|', '\'' -> 1
        '`', 'l' -> 2
        ' ', 'I', 't', '[', ']', '"' -> 3
        'f', 'k', '<', '>', '(', ')', '{', '}' -> 4
        '@', '~' -> 6
        else -> 5
    }

    private fun convertLegacyAmpersand(input: String): String {
        if (input.indexOf('&') < 0 && input.indexOf('§') < 0) return input
        val sb = StringBuilder(input.length + 16)
        var i = 0
        val n = input.length
        while (i < n) {
            val c = input[i]
            if ((c == '&' || c == '§') && i + 1 < n) {
                val next = input[i + 1]
                if (next == '#' && i + 7 < n && isHexRange(input, i + 2, 6)) {
                    sb.append("<#").append(input, i + 2, i + 8).append('>')
                    i += 8
                    continue
                }
                if ((next == 'x' || next == 'X') && i + 13 < n && isLegacyHexSequence(input, i)) {
                    sb.append("<#")
                    for (k in 0 until 6) sb.append(input[i + 3 + k * 2])
                    sb.append('>')
                    i += 14
                    continue
                }
                val tag = LEGACY_TAGS[next.lowercaseChar()]
                if (tag != null) {
                    sb.append(tag)
                    i += 2
                    continue
                }
            }
            sb.append(c)
            i++
        }
        return sb.toString()
    }

    private fun isHexRange(s: String, start: Int, count: Int): Boolean {
        for (j in start until start + count) {
            val ch = s[j]
            val ok = (ch in '0'..'9') || (ch in 'a'..'f') || (ch in 'A'..'F')
            if (!ok) return false
        }
        return true
    }

    private fun isLegacyHexSequence(s: String, start: Int): Boolean {
        for (k in 0 until 6) {
            val sep = s[start + 2 + k * 2]
            if (sep != '&' && sep != '§') return false
            val ch = s[start + 3 + k * 2]
            val ok = (ch in '0'..'9') || (ch in 'a'..'f') || (ch in 'A'..'F')
            if (!ok) return false
        }
        return true
    }

    private data class PingContext(
        val online: Int,
        val maxPlayers: Int,
        val supportsSprites: Boolean,
        val cfg: VelocityMotdConfig,
    ) {
        var cachedResolver: TagResolver? = null
        var legacyCtx: PingContext? = null
    }

    companion object {
        const val PROTOCOL_1_21_9 = 773
        private const val MOTD_PIXEL_WIDTH = 270
        private const val SPACE_WIDTH = 4.0
        private val PERCENT_PH = Regex("%([a-zA-Z0-9_.:-]+)%")
        private val LEGACY_TAGS = mapOf(
            '0' to "<black>", '1' to "<dark_blue>", '2' to "<dark_green>", '3' to "<dark_aqua>",
            '4' to "<dark_red>", '5' to "<dark_purple>", '6' to "<gold>", '7' to "<gray>",
            '8' to "<dark_gray>", '9' to "<blue>", 'a' to "<green>", 'b' to "<aqua>",
            'c' to "<red>", 'd' to "<light_purple>", 'e' to "<yellow>", 'f' to "<white>",
            'k' to "<obfuscated>", 'l' to "<bold>", 'm' to "<strikethrough>",
            'n' to "<underlined>", 'o' to "<italic>", 'r' to "<reset>",
        )
    }
}
