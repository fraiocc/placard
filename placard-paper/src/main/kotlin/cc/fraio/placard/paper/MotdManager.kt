package cc.fraio.placard.paper

import cc.fraio.placard.api.text.IconDefinition
import cc.fraio.placard.core.PlacardEngine
import cc.fraio.placard.core.text.LegacyToMiniMessage
import com.destroystokyo.paper.event.server.PaperServerListPingEvent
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
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Bukkit
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.server.ServerListPingEvent
import org.bukkit.util.CachedServerIcon
import java.lang.invoke.MethodHandle
import java.lang.invoke.MethodHandles
import java.lang.invoke.MethodType
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.ThreadLocalRandom
import java.util.logging.Level
import java.util.logging.Logger
import kotlin.math.roundToInt

class MotdManager(
    private val dataDir: Path,
    private val engine: PlacardEngine,
    private val logger: Logger,
) : Listener {
    private val miniMessage = MiniMessage.miniMessage()
    // Vanilla server list hover sample & version strings only render 16 legacy colors, not Spigot §x hex sequences.
    private val legacySection = LegacyComponentSerializer.builder()
        .character('§')
        .build()

    @Volatile
    var config: MotdConfig = MotdConfig()
        private set

    @Volatile
    private var iconCache: Map<String, CachedServerIcon> = emptyMap()

    @Volatile
    private var iconList: List<CachedServerIcon> = emptyList()

    @Volatile
    private var tpsSupported: Boolean = true

    private val saveLock = Any()

    fun reload() {
        val loaded = runCatching { MotdConfig.loadOrCreate(dataDir) }.onFailure { err ->
            logger.log(Level.WARNING, "Failed to load motd.yml", err)
        }.getOrNull() ?: return
        config = loaded
        loadIcons()
    }

    fun setMaintenance(enabled: Boolean): Boolean {
        val current = config
        config = current.copy(maintenance = enabled)
        engine.scheduler.runAsync {
            synchronized(saveLock) {
                runCatching { MotdConfig.saveMaintenanceFlag(dataDir, enabled) }.onFailure { err ->
                    logger.log(Level.WARNING, "Failed to save maintenance state to motd.yml", err)
                }
            }
        }
        return enabled
    }

    private fun loadIcons() {
        val iconsDir = dataDir.resolve("motd-icons")
        if (!Files.isDirectory(iconsDir)) {
            iconCache = emptyMap()
            iconList = emptyList()
            return
        }
        val map = LinkedHashMap<String, CachedServerIcon>()
        runCatching {
            Files.list(iconsDir).use { stream ->
                stream.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".png", ignoreCase = true) }
                    .sorted()
                    .forEach { file ->
                        runCatching {
                            val icon = Bukkit.loadServerIcon(file.toFile())
                            map[file.fileName.toString().lowercase()] = icon
                        }.onFailure { err ->
                            logger.log(Level.WARNING, "Failed to load MOTD icon '${file.fileName}' (must be 64x64 PNG)", err)
                        }
                    }
            }
        }
        iconCache = map
        iconList = map.values.toList()
    }

    @EventHandler(priority = EventPriority.HIGH)
    fun onServerListPing(event: PaperServerListPingEvent) {
        val cfg = config
        if (!cfg.enabled) return

        val supportsSprites = event.client.protocolVersion >= PROTOCOL_1_21_9
        val online = (event.numPlayers + cfg.fakePlayersAdd).coerceAtLeast(0)
        val maxPlayers = when {
            cfg.justXMore > 0 -> online + cfg.justXMore
            cfg.maxPlayers >= 0 -> cfg.maxPlayers
            else -> event.maxPlayers
        }

        event.numPlayers = online
        event.maxPlayers = maxPlayers
        if (cfg.hidePlayers) {
            event.setHidePlayers(true)
        }

        val ctx = MotdPingContext(
            online = online,
            maxPlayers = maxPlayers,
            supportsSprites = supportsSprites,
            serverVersion = Bukkit.getMinecraftVersion(),
            tps = formatTps(),
        )

        if (cfg.maintenance) {
            val m = cfg.maintenanceMotd
            event.motd(renderTwoLines(m.line1, m.line2, ctx))
            event.version = renderLegacy(m.versionText, ctx)
            event.protocolVersion = -1
            if (!cfg.hidePlayers && m.hover.isNotEmpty()) {
                applyHover(event, m.hover, ctx)
            }
            resolveIcon(m.icon ?: cfg.icon)?.let { event.serverIcon = it }
            applyContact(event, m.contact ?: cfg.contact, ctx)
            return
        }

        val entry = pickEntry(cfg.entries)
        if (entry != null) {
            event.motd(renderTwoLines(entry.line1, entry.line2, ctx))
        }

        val hoverLines = entry?.hover ?: cfg.hover
        if (!cfg.hidePlayers && hoverLines.isNotEmpty()) {
            applyHover(event, hoverLines, ctx)
        }

        val versionCfg = entry?.version ?: cfg.version
        if (versionCfg.enabled) {
            event.version = renderLegacy(versionCfg.text, ctx)
            if (versionCfg.forceShow) {
                event.protocolVersion = -1
            }
        }

        resolveIcon(entry?.icon ?: cfg.icon)?.let { event.serverIcon = it }
        applyContact(event, entry?.contact ?: cfg.contact, ctx)
    }

    private fun pickEntry(entries: List<MotdEntry>): MotdEntry? {
        if (entries.isEmpty()) return null
        if (entries.size == 1) return entries[0]
        var totalWeight = 0
        for (i in entries.indices) {
            totalWeight += entries[i].weight
        }
        if (totalWeight <= 0) return entries[0]
        var roll = ThreadLocalRandom.current().nextInt(totalWeight)
        for (i in entries.indices) {
            roll -= entries[i].weight
            if (roll < 0) return entries[i]
        }
        return entries.last()
    }

    private fun resolveIcon(spec: String?): CachedServerIcon? {
        if (spec.isNullOrBlank()) return null
        if (spec.equals("random", ignoreCase = true)) {
            val list = iconList
            if (list.isEmpty()) return null
            return list[ThreadLocalRandom.current().nextInt(list.size)]
        }
        return iconCache[spec.lowercase()]
    }

    private fun applyContact(event: PaperServerListPingEvent, raw: String?, ctx: MotdPingContext) {
        if (raw.isNullOrBlank()) return
        val handle = SET_CONTACT_HANDLE ?: return
        val plain = PlainTextComponentSerializer.plainText()
            .serialize(deserializeMotd(raw, ctx.copy(supportsSprites = false)))
            .trim()
        if (plain.isEmpty()) return
        runCatching { handle.invoke(event, plain) }
    }

    private fun applyHover(
        event: PaperServerListPingEvent,
        lines: List<String>,
        ctx: MotdPingContext,
    ) {
        val listed = event.listedPlayers
        listed.clear()
        for (i in lines.indices) {
            val text = renderLegacy(lines[i], ctx)
            listed.add(PaperServerListPingEvent.ListedPlayerInfo(text, UUID(0L, i.toLong() + 1L)))
        }
    }

    private fun renderTwoLines(line1: String, line2: String, ctx: MotdPingContext): Component {
        val c1 = renderLine(line1, ctx)
        if (line2.isEmpty()) return c1
        val c2 = renderLine(line2, ctx)
        return Component.join(JoinConfiguration.newlines(), c1, c2)
    }

    internal fun renderLine(raw: String, ctx: MotdPingContext): Component {
        val trimmed = raw.trim()
        val centered = trimmed.startsWith("<center>", ignoreCase = true) && trimmed.endsWith("</center>", ignoreCase = true)
        val inner = if (centered) {
            trimmed.substring(8, trimmed.length - 9)
        } else {
            raw
        }
        val component = deserializeMotd(inner, ctx)
        if (!centered) return component
        val pad = computeCenterSpaces(component)
        if (pad <= 0) return component
        return Component.text(" ".repeat(pad)).append(component)
    }

    private fun renderLegacy(raw: String, ctx: MotdPingContext): String {
        val legacyCtx = if (!ctx.supportsSprites) {
            ctx
        } else {
            ctx.legacyCtx ?: ctx.copy(supportsSprites = false).also { ctx.legacyCtx = it }
        }
        return legacySection.serialize(deserializeMotd(raw, legacyCtx))
    }

    internal fun deserializeMotd(raw: String, ctx: MotdPingContext): Component {
        var text = if (engine.mainConfig.legacyAmpersandSupport) LegacyToMiniMessage.convert(raw) else raw
        text = PERCENT_PH.replace(text) { "<ph:${it.groupValues[1]}>" }
        val resolver = ctx.cachedResolver ?: buildResolver(ctx).also { ctx.cachedResolver = it }
        return miniMessage.deserialize(text, resolver)
    }

    private fun buildResolver(ctx: MotdPingContext): TagResolver =
        TagResolver.builder()
            .resolver(TagResolver.resolver("ph") { args, _ -> resolvePlaceholder(args, ctx) })
            .resolver(TagResolver.resolver("icon") { args, _ -> resolveMotdIcon(args, ctx) })
            .resolver(TagResolver.resolver("sprite") { args, _ -> resolveInlineSprite(args, ctx) })
            .build()

    private fun resolvePlaceholder(args: ArgumentQueue, ctx: MotdPingContext): Tag {
        if (!args.hasNext()) return Tag.selfClosingInserting(Component.empty())
        val key = args.pop().value().lowercase()
        val value = when (key) {
            "online" -> ctx.online.toString()
            "max_players", "max" -> ctx.maxPlayers.toString()
            "version" -> ctx.serverVersion
            "tps" -> ctx.tps
            else -> ""
        }
        return Tag.selfClosingInserting(Component.text(value))
    }

    private fun resolveMotdIcon(args: ArgumentQueue, ctx: MotdPingContext): Tag {
        if (!args.hasNext()) return Tag.selfClosingInserting(Component.empty())
        val alias = args.pop().value()
        val def = engine.icons.get(alias) ?: return Tag.selfClosingInserting(Component.empty())

        // Player head object components are not supported in server list MOTD; only atlas sprites are emitted on 1.21.9+.
        if (def !is IconDefinition.Sprite || !ctx.supportsSprites) {
            return Tag.selfClosingInserting(miniMessage.deserialize(def.fallback))
        }
        val atlasKey = parseKeyOrNull(def.atlas) ?: return Tag.selfClosingInserting(miniMessage.deserialize(def.fallback))
        val spriteKey = parseKeyOrNull(def.sprite) ?: return Tag.selfClosingInserting(miniMessage.deserialize(def.fallback))
        return Tag.selfClosingInserting(Component.`object`(ObjectContents.sprite(atlasKey, spriteKey)).color(NamedTextColor.WHITE))
    }

    private fun resolveInlineSprite(args: ArgumentQueue, ctx: MotdPingContext): Tag {
        if (!args.hasNext()) return Tag.selfClosingInserting(Component.empty())
        val parts = ArrayList<String>(4)
        while (args.hasNext()) {
            parts.add(args.pop().value())
        }
        if (!ctx.supportsSprites) {
            return Tag.selfClosingInserting(Component.empty())
        }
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

    private fun formatTps(): String {
        if (!tpsSupported) return "20.0"
        val tps = try {
            Bukkit.getTPS().firstOrNull()
        } catch (_: UnsupportedOperationException) {
            tpsSupported = false
            return "20.0"
        } catch (_: Throwable) {
            return "20.0"
        } ?: return "20.0"
        val clamped = tps.coerceIn(0.0, 20.0)
        return String.format(java.util.Locale.ROOT, "%.1f", clamped)
    }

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

    data class MotdPingContext(
        val online: Int,
        val maxPlayers: Int,
        val supportsSprites: Boolean,
        val serverVersion: String = "1.21.11",
        val tps: String = "20.0",
    ) {
        var cachedResolver: TagResolver? = null
        var legacyCtx: MotdPingContext? = null
    }

    companion object {
        const val PROTOCOL_1_21_9 = 773
        private const val MOTD_PIXEL_WIDTH = 270
        private const val SPACE_WIDTH = 4.0
        private val PERCENT_PH = Regex("%([a-zA-Z0-9_.:-]+)%")
        private val SET_CONTACT_HANDLE: MethodHandle? = runCatching {
            MethodHandles.publicLookup().findVirtual(
                ServerListPingEvent::class.java,
                "setContact",
                MethodType.methodType(Void.TYPE, String::class.java),
            )
        }.getOrNull()
    }
}
