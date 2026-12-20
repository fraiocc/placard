package cc.fraio.placard.paper

import cc.fraio.placard.api.ReloadResult
import cc.fraio.placard.api.text.RenderContext
import cc.fraio.placard.core.PlacardEngine
import cc.fraio.placard.core.config.ConfigLoader
import cc.fraio.placard.core.converter.ConverterRegistry
import com.mojang.brigadier.Command
import com.mojang.brigadier.arguments.StringArgumentType
import com.mojang.brigadier.builder.LiteralArgumentBuilder
import io.papermc.paper.command.brigadier.CommandSourceStack
import io.papermc.paper.command.brigadier.Commands
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.minimessage.MiniMessage
import org.bukkit.Bukkit
import org.bukkit.entity.Player
import org.bukkit.plugin.java.JavaPlugin
import java.util.logging.Level

class PlacardCommands(
    private val plugin: JavaPlugin,
    private val engine: PlacardEngine,
    private val messages: Messages,
    private val motdManager: MotdManager? = null,
) {
    private val miniMessage = MiniMessage.miniMessage()

    fun register() {
        plugin.lifecycleManager.registerEventHandler(LifecycleEvents.COMMANDS) { event ->
            event.registrar().register(buildRoot().build(), "Placard main command", listOf("plcd"))
        }
    }

    private fun buildRoot(): LiteralArgumentBuilder<CommandSourceStack> =
        Commands.literal("placard")
            .requires { it.sender.hasPermission("placard.command") }
            .then(reloadNode())
            .then(profileNode())
            .then(HologramCommands(engine, messages).buildNode())
            .then(popupNode())
            .then(toggleNode())
            .then(previewNode())
            .then(iconNode())
            .then(importNode())
            .then(maintenanceNode())
            .then(dumpNode())
            .then(debugNode())

    private fun popupNode(): LiteralArgumentBuilder<CommandSourceStack> =
        Commands.literal("popup")
            .requires { it.sender.hasPermission("placard.command.hologram") }
            .then(
                Commands.argument("duration", com.mojang.brigadier.arguments.IntegerArgumentType.integer(2, 200))
                    .suggests { _, b ->
                        listOf("20", "30", "40", "60").forEach(b::suggest)
                        b.buildFuture()
                    }
                    .then(
                        Commands.argument("text", StringArgumentType.greedyString()).executes { ctx ->
                            val player = ctx.source.sender as? Player ?: run {
                                messages.send(ctx.source.sender, "player-only")
                                return@executes Command.SINGLE_SUCCESS
                            }
                            val duration = com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "duration")
                            val text = StringArgumentType.getString(ctx, "text")
                            val loc = player.location
                            if (engine.popupHandler == null) {
                                messages.send(player, "unknown-command")
                                return@executes Command.SINGLE_SUCCESS
                            }
                            engine.spawnPopup(
                                cc.fraio.placard.api.hologram.PopupSpec(
                                    location = cc.fraio.placard.api.hologram.HologramLocation(
                                        loc.world.name,
                                        loc.x,
                                        loc.y + 1.8,
                                        loc.z,
                                    ),
                                    text = text,
                                    durationTicks = duration,
                                ),
                            )
                            messages.send(player, "popup.spawned", "duration" to duration)
                            Command.SINGLE_SUCCESS
                        },
                    ),
            )

    private fun reloadNode(): LiteralArgumentBuilder<CommandSourceStack> =
        Commands.literal("reload")
            .requires { it.sender.hasPermission("placard.command.reload") }
            .executes { ctx ->
                val sender = ctx.source.sender
                when (val result = engine.reload()) {
                    is ReloadResult.Success -> {
                        motdManager?.reload()
                        messages.send(sender, "reload.success", "duration" to result.durationMillis)
                    }
                    is ReloadResult.Failure -> {
                        messages.send(sender, "reload.failure")
                        for (err in result.errors) {
                            messages.send(
                                sender,
                                "reload.entry",
                                "file" to err.file,
                                "path" to err.path,
                                "reason" to err.reason,
                            )
                        }
                    }
                }
                Command.SINGLE_SUCCESS
            }

    private fun profileNode(): LiteralArgumentBuilder<CommandSourceStack> =
        Commands.literal("profile")
            .requires { it.sender.hasPermission("placard.command.profile") }
            .then(
                Commands.literal("list").executes { ctx ->
                    val all = engine.profiles.all()
                    messages.send(ctx.source.sender, "profile.list-header", "count" to all.size)
                    for (p in all) {
                        messages.send(ctx.source.sender, "profile.list-entry", "id" to p.id, "priority" to p.priority)
                    }
                    Command.SINGLE_SUCCESS
                },
            )
            .then(
                Commands.literal("create")
                    .requires { it.sender.hasPermission("placard.command.profile.manage") }
                    .then(
                    Commands.argument("name", StringArgumentType.word())
                        .executes { ctx ->
                            val sender = ctx.source.sender
                            val name = StringArgumentType.getString(ctx, "name")
                            if (!ConfigLoader.isValidProfileId(name)) {
                                messages.send(sender, "profile.invalid-id", "id" to name)
                                return@executes Command.SINGLE_SUCCESS
                            }
                            if (engine.profiles.get(name) != null || !engine.createProfile(name)) {
                                messages.send(sender, "profile.exists", "id" to name)
                                return@executes Command.SINGLE_SUCCESS
                            }
                            messages.send(sender, "profile.created", "id" to name)
                            Command.SINGLE_SUCCESS
                        },
                ),
            )
            .then(
                Commands.literal("delete")
                    .requires { it.sender.hasPermission("placard.command.profile.manage") }
                    .then(
                    Commands.argument("name", StringArgumentType.word())
                        .suggests { _, builder ->
                            engine.profiles.all().map { it.id }.sorted().forEach(builder::suggest)
                            builder.buildFuture()
                        }
                        .executes { ctx ->
                            val sender = ctx.source.sender
                            val name = StringArgumentType.getString(ctx, "name")
                            if (!ConfigLoader.isValidProfileId(name)) {
                                messages.send(sender, "profile.invalid-id", "id" to name)
                                return@executes Command.SINGLE_SUCCESS
                            }
                            if (!engine.deleteProfile(name)) {
                                messages.send(sender, "profile.unknown", "id" to name)
                                return@executes Command.SINGLE_SUCCESS
                            }
                            messages.send(sender, "profile.deleted", "id" to name)
                            Command.SINGLE_SUCCESS
                        },
                ),
            )
            .then(
                Commands.argument("profile", StringArgumentType.word())
                    .suggests { _, builder ->
                        builder.suggest("reset")
                        engine.profiles.all().map { it.id }.sorted().forEach(builder::suggest)
                        builder.buildFuture()
                    }
                    .executes { ctx ->
                        val player = ctx.source.sender as? Player ?: run {
                            messages.send(ctx.source.sender, "player-only")
                            return@executes Command.SINGLE_SUCCESS
                        }
                        val targetId = StringArgumentType.getString(ctx, "profile")
                        val session = engine.viewers.get(player.uniqueId) ?: return@executes Command.SINGLE_SUCCESS
                        if (targetId.equals("reset", ignoreCase = true)) {
                            engine.setProfileOverride(player.uniqueId, null, persist = true)
                            messages.send(player, "profile.cleared")
                        } else if (engine.profiles.get(targetId) == null) {
                            messages.send(player, "profile.unknown", "id" to targetId)
                            return@executes Command.SINGLE_SUCCESS
                        } else {
                            engine.setProfileOverride(player.uniqueId, targetId, persist = true)
                            messages.send(player, "profile.switched", "id" to targetId)
                        }
                        Command.SINGLE_SUCCESS
                    },
            )

    private fun toggleNode(): LiteralArgumentBuilder<CommandSourceStack> =
        Commands.literal("toggle")
            .requires { it.sender.hasPermission("placard.command.toggle") }
            .then(
                Commands.argument("surface", StringArgumentType.word())
                    .suggests { _, b ->
                        engine.registeredSurfaces().forEach { b.suggest(it.id) }
                        b.buildFuture()
                    }
                    .executes { ctx ->
                        val player = ctx.source.sender as? Player ?: run {
                            messages.send(ctx.source.sender, "player-only")
                            return@executes Command.SINGLE_SUCCESS
                        }
                        val surfaceId = StringArgumentType.getString(ctx, "surface")
                        if (engine.surface(surfaceId) == null) {
                            messages.send(player, "toggle.unknown", "surface" to surfaceId)
                            return@executes Command.SINGLE_SUCCESS
                        }
                        val session = engine.viewers.get(player.uniqueId) ?: return@executes Command.SINGLE_SUCCESS
                        val next = !session.isSurfaceEnabled(surfaceId)
                        engine.setSurfaceEnabled(player.uniqueId, surfaceId, next, persist = true)
                        val state = messages.get(if (next) "state.enabled" else "state.disabled")
                        messages.send(player, "toggle.changed", "surface" to surfaceId, "state" to state)
                        Command.SINGLE_SUCCESS
                    },
            )

    private fun previewNode(): LiteralArgumentBuilder<CommandSourceStack> =
        Commands.literal("preview")
            .requires { it.sender.hasPermission("placard.command.preview") }
            .then(
                Commands.argument("template", StringArgumentType.greedyString()).executes { ctx ->
                    val player = ctx.source.sender as? Player ?: run {
                        messages.send(ctx.source.sender, "player-only")
                        return@executes Command.SINGLE_SUCCESS
                    }
                    val session = engine.viewers.get(player.uniqueId) ?: return@executes Command.SINGLE_SUCCESS
                    val raw = StringArgumentType.getString(ctx, "template").take(MAX_PREVIEW_LENGTH)
                    val rendered = engine.templates.renderUncached(raw, RenderContext(session, engine.currentTick()))
                    player.sendMessage(rendered)
                    Command.SINGLE_SUCCESS
                },
            )

    private fun iconNode(): LiteralArgumentBuilder<CommandSourceStack> =
        Commands.literal("icon")
            .requires { it.sender.hasPermission("placard.command.icon") }
            .then(
                Commands.literal("list").executes { ctx ->
                    val all = engine.icons.all()
                    messages.send(ctx.source.sender, "icon.header", "count" to all.size)
                    all.forEach { icon ->
                        messages.send(
                            ctx.source.sender,
                            "icon.entry",
                            "alias" to icon.alias,
                            "fallback" to miniMessage.deserialize(icon.fallback),
                        )
                    }
                    Command.SINGLE_SUCCESS
                },
            )
            .then(
                Commands.literal("preview").then(
                    Commands.argument("alias", StringArgumentType.word())
                        .suggests { _, b ->
                            engine.icons.all().forEach { b.suggest(it.alias) }
                            b.buildFuture()
                        }
                        .executes { ctx ->
                            val player = ctx.source.sender as? Player ?: run {
                                messages.send(ctx.source.sender, "player-only")
                                return@executes Command.SINGLE_SUCCESS
                            }
                            val session = engine.viewers.get(player.uniqueId) ?: return@executes Command.SINGLE_SUCCESS
                            val alias = StringArgumentType.getString(ctx, "alias")
                            val icon = engine.templates.renderUncached(
                                "<icon:$alias>",
                                RenderContext(session, engine.currentTick()),
                            )
                            player.sendMessage(
                                Component.text("$alias: ", NamedTextColor.WHITE).append(icon),
                            )
                            Command.SINGLE_SUCCESS
                        },
                ),
            )

    private fun importNode(): LiteralArgumentBuilder<CommandSourceStack> =
        Commands.literal("import")
            .requires { it.sender.hasPermission("placard.command.import") }
            .then(
                Commands.argument("source", StringArgumentType.word())
                    .suggests { _, b ->
                        ConverterRegistry.ids().forEach(b::suggest)
                        b.buildFuture()
                    }
                    .executes { ctx ->
                        val sender = ctx.source.sender
                        val sourceId = StringArgumentType.getString(ctx, "source").lowercase()
                        val converter = ConverterRegistry.get(sourceId)
                        if (converter == null) {
                            messages.send(sender, "import.unknown", "source" to sourceId, "available" to ConverterRegistry.ids().joinToString(", "))
                            return@executes Command.SINGLE_SUCCESS
                        }
                        val pluginsDir = plugin.dataFolder.toPath().toAbsolutePath().parent
                        if (pluginsDir == null) {
                            messages.send(sender, "import.failed", "source" to converter.pluginFolderName)
                            return@executes Command.SINGLE_SUCCESS
                        }
                        val sourceDir = pluginsDir.resolve(converter.pluginFolderName)
                        messages.send(sender, "import.started", "source" to converter.pluginFolderName)
                        engine.scheduler.runAsync {
                            val result = runCatching { converter.convert(sourceDir, engine.dataDir) }.getOrElse { err ->
                                engine.logger.log(Level.WARNING, "Failed to import from ${converter.pluginFolderName}", err)
                                cc.fraio.placard.core.converter.ConversionResult(
                                    source = converter.id,
                                    errors = listOf(err.message ?: err::class.simpleName.orEmpty()),
                                )
                            }
                            val deliver: () -> Unit = {
                                if (result.errors.isNotEmpty()) {
                                    messages.send(sender, "import.failed", "source" to converter.pluginFolderName)
                                    for (err in result.errors) {
                                        messages.send(sender, "import.error", "message" to err)
                                    }
                                } else {
                                    messages.send(
                                        sender,
                                        "import.done",
                                        "source" to converter.pluginFolderName,
                                        "profiles" to result.importedProfiles.size,
                                        "holograms" to result.importedHolograms.size,
                                        "animations" to result.importedAnimations,
                                    )
                                    for (warn in result.warnings) {
                                        messages.send(sender, "import.warning", "message" to warn)
                                    }
                                    messages.send(sender, "import.reload-hint")
                                }
                            }
                            if (sender is Player) {
                                engine.scheduler.runPlayer(sender.uniqueId, deliver)
                            } else {
                                engine.scheduler.runGlobal(deliver)
                            }
                        }
                        Command.SINGLE_SUCCESS
                    },
            )

    private fun dumpNode(): LiteralArgumentBuilder<CommandSourceStack> =
        Commands.literal("dump")
            .requires { it.sender.hasPermission("placard.command.dump") }
            .executes { ctx ->
                val sender = ctx.source.sender
                val modules = engine.modules.loadedModules().joinToString(", ") {
                    "${it.id}(${if (engine.modules.isEnabled(it.id)) "on" else "off"})"
                }
                messages.send(sender, "dump.title")
                messages.send(
                    sender,
                    "dump.version",
                    "version" to plugin.pluginMeta.version,
                    "java" to System.getProperty("java.version"),
                )
                messages.send(sender, "dump.server", "server" to "${Bukkit.getName()} ${Bukkit.getMinecraftVersion()}")
                messages.send(sender, "dump.modules", "modules" to modules)
                messages.send(
                    sender,
                    "dump.counts",
                    "viewers" to engine.viewers.all().size,
                    "profiles" to engine.profiles.all().size,
                    "holograms" to engine.holograms.all().size,
                    "icons" to engine.icons.all().size,
                )
                Command.SINGLE_SUCCESS
            }

    private fun maintenanceNode(): LiteralArgumentBuilder<CommandSourceStack> =
        Commands.literal("maintenance")
            .requires { it.sender.hasPermission("placard.command.maintenance") }
            .executes { ctx ->
                val mgr = motdManager ?: return@executes Command.SINGLE_SUCCESS
                val next = mgr.setMaintenance(!mgr.config.maintenance)
                val state = messages.get(if (next) "state.on" else "state.off")
                messages.send(ctx.source.sender, "maintenance.changed", "state" to state)
                Command.SINGLE_SUCCESS
            }
            .then(
                Commands.argument("state", StringArgumentType.word())
                    .suggests { _, builder ->
                        builder.suggest("on")
                        builder.suggest("off")
                        builder.suggest("toggle")
                        builder.buildFuture()
                    }
                    .executes { ctx ->
                        val mgr = motdManager ?: return@executes Command.SINGLE_SUCCESS
                        val arg = StringArgumentType.getString(ctx, "state").lowercase()
                        val target = when (arg) {
                            "on", "true", "enable" -> true
                            "off", "false", "disable" -> false
                            "toggle" -> !mgr.config.maintenance
                            else -> {
                                messages.send(ctx.source.sender, "help")
                                return@executes Command.SINGLE_SUCCESS
                            }
                        }
                        val next = mgr.setMaintenance(target)
                        val state = messages.get(if (next) "state.on" else "state.off")
                        messages.send(ctx.source.sender, "maintenance.changed", "state" to state)
                        Command.SINGLE_SUCCESS
                    },
            )

    private fun debugNode(): LiteralArgumentBuilder<CommandSourceStack> =
        Commands.literal("debug")
            .requires { it.sender.hasPermission("placard.command.debug") }
            .executes { ctx ->
                val next = !engine.debugEnabled
                engine.debugEnabled = next
                val state = messages.get(if (next) "state.on" else "state.off")
                messages.send(ctx.source.sender, "debug.changed", "state" to state)
                Command.SINGLE_SUCCESS
            }

    private companion object {
        const val MAX_PREVIEW_LENGTH = 512
    }
}
