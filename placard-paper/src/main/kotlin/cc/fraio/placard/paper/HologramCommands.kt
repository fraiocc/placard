package cc.fraio.placard.paper

import cc.fraio.placard.api.hologram.HologramDefinition
import cc.fraio.placard.api.hologram.HologramLocation
import cc.fraio.placard.api.hologram.HologramSource
import cc.fraio.placard.api.hologram.HologramStyle
import cc.fraio.placard.core.PlacardEngine
import com.mojang.brigadier.Command
import com.mojang.brigadier.arguments.BoolArgumentType
import com.mojang.brigadier.arguments.DoubleArgumentType
import com.mojang.brigadier.arguments.FloatArgumentType
import com.mojang.brigadier.arguments.IntegerArgumentType
import com.mojang.brigadier.arguments.StringArgumentType
import com.mojang.brigadier.context.CommandContext
import com.mojang.brigadier.builder.LiteralArgumentBuilder
import com.mojang.brigadier.builder.RequiredArgumentBuilder
import io.papermc.paper.command.brigadier.CommandSourceStack
import io.papermc.paper.command.brigadier.Commands
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.event.ClickEvent
import net.kyori.adventure.text.event.HoverEvent
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.command.CommandSender
import org.bukkit.entity.Player
import java.util.logging.Level

class HologramCommands(
    private val engine: PlacardEngine,
    private val messages: Messages,
) {
    fun buildNode(): LiteralArgumentBuilder<CommandSourceStack> =
        Commands.literal("hologram")
            .requires { it.sender.hasPermission("placard.command.hologram") }
            .then(listNode())
            .then(createNode())
            .then(cloneNode())
            .then(editNode())
            .then(removeNode())

    private fun listNode(): LiteralArgumentBuilder<CommandSourceStack> =
        Commands.literal("list").executes { ctx ->
            val sender = ctx.source.sender
            val all = engine.holograms.all()
            messages.send(sender, "hologram.list-header", "count" to all.size)
            for (h in all) {
                val loc = h.location?.let { "${it.world} (${it.x.toInt()}, ${it.y.toInt()}, ${it.z.toInt()})" }
                    ?: engine.messages["hologram.location-entity"].orEmpty()
                val base = messages.get("hologram.list-entry", "id" to h.id, "location" to loc)
                if (sender is Player && h.location != null) {
                    val tpBtn = messages.get("hologram.tp-button")
                        .clickEvent(ClickEvent.runCommand("/placard hologram edit ${h.id} teleport"))
                        .hoverEvent(HoverEvent.showText(messages.get("hologram.tp-hover", "id" to h.id)))
                    sender.sendMessage(base.append(Component.space()).append(tpBtn))
                } else {
                    sender.sendMessage(base)
                }
            }
            Command.SINGLE_SUCCESS
        }

    private fun cloneNode(): LiteralArgumentBuilder<CommandSourceStack> =
        Commands.literal("clone").then(
            Commands.argument("source", StringArgumentType.word())
                .suggests { _, b ->
                    engine.holograms.all().map { it.id }.sorted().forEach(b::suggest)
                    b.buildFuture()
                }
                .then(
                    Commands.argument("new_id", StringArgumentType.word()).executes { ctx ->
                        val player = ctx.source.sender as? Player ?: run {
                            messages.send(ctx.source.sender, "player-only")
                            return@executes Command.SINGLE_SUCCESS
                        }
                        val sourceId = StringArgumentType.getString(ctx, "source")
                        val newId = StringArgumentType.getString(ctx, "new_id")
                        val source = engine.holograms.get(sourceId)
                        if (source == null) {
                            messages.send(player, "hologram.unknown", "id" to sourceId)
                            return@executes Command.SINGLE_SUCCESS
                        }
                        if (!VALID_ID.matches(newId)) {
                            messages.send(player, "hologram.invalid-id", "id" to newId)
                            return@executes Command.SINGLE_SUCCESS
                        }
                        if (engine.holograms.get(newId) != null) {
                            messages.send(player, "hologram.exists", "id" to newId)
                            return@executes Command.SINGLE_SUCCESS
                        }
                        val loc = player.location
                        val cloned = source.copy(
                            id = newId,
                            source = HologramSource.CONFIG,
                            location = HologramLocation(loc.world.name, loc.x, loc.y + 1.5, loc.z, loc.yaw, loc.pitch),
                        )
                        engine.holograms.register(cloned)
                        saveHologram(cloned)
                        refreshHologramsNow()
                        messages.send(player, "hologram.cloned", "source" to sourceId, "id" to newId)
                        Command.SINGLE_SUCCESS
                    },
                ),
        )

    private fun createNode(): LiteralArgumentBuilder<CommandSourceStack> =
        Commands.literal("create").then(
            Commands.argument("id", StringArgumentType.word()).then(
                Commands.argument("text", StringArgumentType.greedyString()).executes { ctx ->
                    val player = ctx.source.sender as? Player ?: run {
                        messages.send(ctx.source.sender, "player-only")
                        return@executes Command.SINGLE_SUCCESS
                    }
                    val id = StringArgumentType.getString(ctx, "id")
                    if (!VALID_ID.matches(id)) {
                        messages.send(player, "hologram.invalid-id", "id" to id)
                        return@executes Command.SINGLE_SUCCESS
                    }
                    if (engine.holograms.get(id) != null) {
                        messages.send(player, "hologram.exists", "id" to id)
                        return@executes Command.SINGLE_SUCCESS
                    }
                    val text = StringArgumentType.getString(ctx, "text")
                    val loc = player.location
                    val def = HologramDefinition(
                        id = id,
                        source = HologramSource.CONFIG,
                        location = HologramLocation(loc.world.name, loc.x, loc.y + 1.5, loc.z, loc.yaw, loc.pitch),
                        lines = listOf(text),
                    )
                    engine.holograms.register(def)
                    saveHologram(def)
                    refreshHologramsNow()
                    messages.send(player, "hologram.created", "id" to id)
                    Command.SINGLE_SUCCESS
                },
            ),
        )

    private fun editNode(): LiteralArgumentBuilder<CommandSourceStack> =
        Commands.literal("edit").then(
            Commands.argument("id", StringArgumentType.word())
                .suggests { _, b ->
                    engine.holograms.all().map { it.id }.sorted().forEach(b::suggest)
                    b.buildFuture()
                }
                .then(Commands.literal("setline").then(setLineArgument()))
                .then(addLineNode())
                .then(removeLineNode())
                .then(addPageNode())
                .then(removePageNode())
                .then(moveHereNode())
                .then(rotationNode())
                .then(viewDistanceNode())
                .then(clickActionNode())
                .then(clickDistanceNode())
                .then(hoverActionNode())
                .then(hoverDistanceNode())
                .then(hoverScaleNode())
                .then(hoverLineNode())
                .then(scaleNode())
                .then(backgroundNode())
                .then(billboardNode())
                .then(alignmentNode())
                .then(opacityNode())
                .then(lineWidthNode())
                .then(shadowNode())
                .then(seeThroughNode())
                .then(defaultBackgroundNode())
                .then(translationNode())
                .then(insertLineNode())
                .then(teleportNode())
                .then(infoNode())
                .then(setLineArgument()),
        )

    private fun addPageNode(): LiteralArgumentBuilder<CommandSourceStack> =
        Commands.literal("addpage").then(
            Commands.argument("text", StringArgumentType.greedyString()).executes { ctx ->
                val id = StringArgumentType.getString(ctx, "id")
                val text = StringArgumentType.getString(ctx, "text")
                var totalPages = 0
                var limitHit = false
                if (updateHologram(ctx.source.sender, id) { existing ->
                    val nextPages = if (existing.pages.isEmpty()) {
                        listOf(
                            cc.fraio.placard.api.hologram.HologramPage(existing.lines),
                            cc.fraio.placard.api.hologram.HologramPage(listOf(text)),
                        )
                    } else {
                        if (existing.pages.size >= 32) {
                            limitHit = true
                            return@updateHologram existing
                        }
                        existing.pages + cc.fraio.placard.api.hologram.HologramPage(listOf(text))
                    }
                    totalPages = nextPages.size
                    existing.copy(pages = nextPages)
                }) {
                    if (limitHit) {
                        messages.send(ctx.source.sender, "hologram.invalid-page", "page" to 33, "id" to id)
                    } else {
                        messages.send(ctx.source.sender, "hologram.page-added", "page" to totalPages, "id" to id)
                    }
                }
                Command.SINGLE_SUCCESS
            },
        )

    private fun removePageNode(): LiteralArgumentBuilder<CommandSourceStack> =
        Commands.literal("removepage").then(
            Commands.argument("page", IntegerArgumentType.integer(1, 32))
                .suggests { ctx, b ->
                    val id = optionalId(ctx)
                    val count = engine.holograms.get(id ?: "")?.pages?.size ?: 1
                    (1..count.coerceAtLeast(1)).forEach { b.suggest(it) }
                    b.buildFuture()
                }
                .executes { ctx ->
                    val id = StringArgumentType.getString(ctx, "id")
                    val pageNum = IntegerArgumentType.getInteger(ctx, "page")
                    var removed = false
                    if (updateHologram(ctx.source.sender, id) { existing ->
                        if (pageNum !in 1..existing.pages.size) return@updateHologram existing
                        removed = true
                        val remaining = existing.pages.toMutableList().apply { removeAt(pageNum - 1) }
                        existing.copy(pages = remaining)
                    }) {
                        if (removed) {
                            messages.send(ctx.source.sender, "hologram.page-removed", "page" to pageNum, "id" to id)
                        } else {
                            messages.send(ctx.source.sender, "hologram.invalid-page", "page" to pageNum, "id" to id)
                        }
                    }
                    Command.SINGLE_SUCCESS
                },
        )

    private fun setLineArgument(): RequiredArgumentBuilder<CommandSourceStack, Int> =
        Commands.argument("line", IntegerArgumentType.integer(1, MAX_LINES))
            .suggests { ctx, b ->
                val id = optionalId(ctx)
                val count = engine.holograms.get(id ?: "")?.lines?.size ?: 1
                (1..count.coerceAtLeast(1)).forEach { b.suggest(it) }
                b.buildFuture()
            }
            .then(
                Commands.argument("text", StringArgumentType.greedyString())
                    .suggests { ctx, b ->
                        val id = optionalId(ctx)
                        val lineIdx = runCatching { IntegerArgumentType.getInteger(ctx, "line") - 1 }.getOrNull()
                        val current = if (id != null && lineIdx != null) {
                            engine.holograms.get(id)?.lines?.getOrNull(lineIdx)
                        } else {
                            null
                        }
                        if (!current.isNullOrEmpty()) b.suggest(current)
                        b.buildFuture()
                    }
                    .executes { ctx ->
                        val id = StringArgumentType.getString(ctx, "id")
                        val lineIdx = IntegerArgumentType.getInteger(ctx, "line") - 1
                        val text = StringArgumentType.getString(ctx, "text")
                        setHologramLine(ctx.source.sender, id, lineIdx, text)
                        Command.SINGLE_SUCCESS
                    },
            )

    private fun addLineNode(): LiteralArgumentBuilder<CommandSourceStack> =
        Commands.literal("addline").then(
            Commands.argument("text", StringArgumentType.greedyString())
                .suggests { _, b ->
                    b.suggest("<#9ad1c4>New line</#9ad1c4>")
                    b.suggest("<gradient:#8fa8ff:#9ad1c4>Title</gradient>")
                    engine.icons.all().map { it.alias }.sorted().forEach { b.suggest("<icon:$it> ") }
                    b.buildFuture()
                }
                .executes { ctx ->
                    val id = StringArgumentType.getString(ctx, "id")
                    val text = StringArgumentType.getString(ctx, "text")
                    val existing = engine.holograms.get(id)
                    if (existing == null) {
                        messages.send(ctx.source.sender, "hologram.unknown", "id" to id)
                        return@executes Command.SINGLE_SUCCESS
                    }
                    if (existing.lines.size >= MAX_LINES) {
                        messages.send(ctx.source.sender, "hologram.line-limit", "max" to MAX_LINES)
                        return@executes Command.SINGLE_SUCCESS
                    }
                    var newSize = 0
                    if (updateHologram(ctx.source.sender, id) { current ->
                        val next = current.copy(lines = current.lines + text)
                        newSize = next.lines.size
                        next
                    }) {
                        messages.send(ctx.source.sender, "hologram.line-added", "line" to newSize, "id" to id)
                    }
                    Command.SINGLE_SUCCESS
                },
        )

    private fun removeLineNode(): LiteralArgumentBuilder<CommandSourceStack> =
        Commands.literal("removeline").then(
            Commands.argument("line", IntegerArgumentType.integer(1, MAX_LINES))
                .suggests { ctx, b ->
                    val id = optionalId(ctx)
                    val count = engine.holograms.get(id ?: "")?.lines?.size ?: 1
                    (1..count.coerceAtLeast(1)).forEach { b.suggest(it) }
                    b.buildFuture()
                }
                .executes { ctx ->
                    val id = StringArgumentType.getString(ctx, "id")
                    val lineIdx = IntegerArgumentType.getInteger(ctx, "line") - 1
                    val existing = engine.holograms.get(id)
                    if (existing == null) {
                        messages.send(ctx.source.sender, "hologram.unknown", "id" to id)
                        return@executes Command.SINGLE_SUCCESS
                    }
                    if (lineIdx !in existing.lines.indices) {
                        messages.send(ctx.source.sender, "hologram.line-missing", "line" to lineIdx + 1)
                        return@executes Command.SINGLE_SUCCESS
                    }
                    if (updateHologram(ctx.source.sender, id) { current ->
                        current.copy(lines = current.lines.filterIndexed { i, _ -> i != lineIdx })
                    }) {
                        messages.send(ctx.source.sender, "hologram.line-removed", "line" to lineIdx + 1, "id" to id)
                    }
                    Command.SINGLE_SUCCESS
                },
        )

    private fun moveHereNode(): LiteralArgumentBuilder<CommandSourceStack> =
        Commands.literal("movehere").executes { ctx ->
            val player = ctx.source.sender as? Player ?: run {
                messages.send(ctx.source.sender, "player-only")
                return@executes Command.SINGLE_SUCCESS
            }
            val id = StringArgumentType.getString(ctx, "id")
            val loc = player.location
            if (updateHologram(player, id) { existing ->
                existing.copy(location = HologramLocation(loc.world.name, loc.x, loc.y + 1.5, loc.z, loc.yaw, loc.pitch))
            }) {
                messages.send(player, "hologram.moved", "id" to id)
            }
            Command.SINGLE_SUCCESS
        }

    private fun rotationNode(): LiteralArgumentBuilder<CommandSourceStack> =
        Commands.literal("rotation").then(
            Commands.argument("yaw", FloatArgumentType.floatArg(-180f, 360f))
                .suggests { _, b -> listOf("0", "90", "180", "-90").forEach(b::suggest); b.buildFuture() }
                .then(
                    Commands.argument("pitch", FloatArgumentType.floatArg(-90f, 90f))
                        .suggests { _, b -> listOf("0", "45", "-45").forEach(b::suggest); b.buildFuture() }
                        .executes { ctx ->
                            val id = StringArgumentType.getString(ctx, "id")
                            val yaw = FloatArgumentType.getFloat(ctx, "yaw")
                            val pitch = FloatArgumentType.getFloat(ctx, "pitch")
                            var updated = false
                            if (updateHologram(ctx.source.sender, id) { existing ->
                                val loc = existing.location ?: return@updateHologram existing
                                updated = true
                                existing.copy(location = loc.copy(yaw = yaw, pitch = pitch))
                            }) {
                                if (updated) {
                                    messages.send(
                                        ctx.source.sender,
                                        "hologram.style-set",
                                        "property" to messages.get("hologram.property.rotation"),
                                        "id" to id,
                                        "value" to "$yaw $pitch",
                                    )
                                } else {
                                    messages.send(ctx.source.sender, "hologram.unknown", "id" to id)
                                }
                            }
                            Command.SINGLE_SUCCESS
                        },
                ),
        )

    private fun viewDistanceNode(): LiteralArgumentBuilder<CommandSourceStack> =
        Commands.literal("viewdistance").then(
            Commands.argument("blocks", DoubleArgumentType.doubleArg(4.0, 256.0))
                .suggests { _, b ->
                    listOf("16", "32", "48", "64", "96").forEach(b::suggest)
                    b.buildFuture()
                }
                .executes { ctx ->
                    val id = StringArgumentType.getString(ctx, "id")
                    val dist = DoubleArgumentType.getDouble(ctx, "blocks")
                    if (updateHologram(ctx.source.sender, id) { it.copy(viewDistance = dist) }) {
                        messages.send(ctx.source.sender, "hologram.style-set", "property" to messages.get("hologram.property.view-distance"), "id" to id, "value" to dist)
                    }
                    Command.SINGLE_SUCCESS
                },
        )

    private fun clickActionNode(): LiteralArgumentBuilder<CommandSourceStack> =
        actionListNode(
            literal = "clickaction",
            propertyKey = "hologram.property.click-actions",
            getter = { it.clickActions },
            setter = { def, list -> def.copy(clickActions = list) },
        )

    private fun hoverActionNode(): LiteralArgumentBuilder<CommandSourceStack> =
        actionListNode(
            literal = "hoveraction",
            propertyKey = "hologram.property.hover-actions",
            getter = { it.hoverActions },
            setter = { def, list -> def.copy(hoverActions = list) },
        )

    private fun actionListNode(
        literal: String,
        propertyKey: String,
        getter: (HologramDefinition) -> List<String>,
        setter: (HologramDefinition, List<String>) -> HologramDefinition,
    ): LiteralArgumentBuilder<CommandSourceStack> =
        Commands.literal(literal)
            .then(
                Commands.literal("add").then(
                    Commands.argument("action", StringArgumentType.greedyString())
                        .suggests { _, b ->
                            ACTION_SUGGESTIONS.forEach(b::suggest)
                            b.buildFuture()
                        }
                        .executes { ctx ->
                            val id = StringArgumentType.getString(ctx, "id")
                            val raw = StringArgumentType.getString(ctx, "action").trim()
                            var count = 0
                            if (updateHologram(ctx.source.sender, id) { cur ->
                                val next = getter(cur) + raw
                                count = next.size
                                setter(cur, next)
                            }) {
                                messages.send(ctx.source.sender, "hologram.style-set", "property" to messages.get(propertyKey), "id" to id, "value" to count)
                            }
                            Command.SINGLE_SUCCESS
                        },
                ),
            )
            .then(
                Commands.literal("remove").then(
                    Commands.argument("index", IntegerArgumentType.integer(1, MAX_LINES))
                        .suggests { ctx, b ->
                            val id = optionalId(ctx)
                            val count = engine.holograms.get(id ?: "")?.let(getter)?.size ?: 0
                            (1..count).forEach { b.suggest(it) }
                            b.buildFuture()
                        }
                        .executes { ctx ->
                            val id = StringArgumentType.getString(ctx, "id")
                            val idx = IntegerArgumentType.getInteger(ctx, "index") - 1
                            val existing = engine.holograms.get(id)
                            if (existing == null) {
                                messages.send(ctx.source.sender, "hologram.unknown", "id" to id)
                                return@executes Command.SINGLE_SUCCESS
                            }
                            val list = getter(existing)
                            if (idx !in list.indices) {
                                messages.send(ctx.source.sender, "hologram.line-missing", "line" to idx + 1)
                                return@executes Command.SINGLE_SUCCESS
                            }
                            var count = 0
                            if (updateHologram(ctx.source.sender, id) { cur ->
                                val next = getter(cur).toMutableList().apply { if (idx in indices) removeAt(idx) }
                                count = next.size
                                setter(cur, next)
                            }) {
                                messages.send(ctx.source.sender, "hologram.style-set", "property" to messages.get(propertyKey), "id" to id, "value" to count)
                            }
                            Command.SINGLE_SUCCESS
                        },
                ),
            )
            .then(
                Commands.literal("clear").executes { ctx ->
                    val id = StringArgumentType.getString(ctx, "id")
                    if (updateHologram(ctx.source.sender, id) { setter(it, emptyList()) }) {
                        messages.send(ctx.source.sender, "hologram.style-set", "property" to messages.get(propertyKey), "id" to id, "value" to 0)
                    }
                    Command.SINGLE_SUCCESS
                },
            )

    private fun clickDistanceNode(): LiteralArgumentBuilder<CommandSourceStack> =
        Commands.literal("clickdistance").then(
            Commands.argument("blocks", DoubleArgumentType.doubleArg(0.5, 32.0))
                .suggests { _, b ->
                    listOf("3.0", "6.0", "10.0", "16.0").forEach(b::suggest)
                    b.buildFuture()
                }
                .executes { ctx ->
                    val id = StringArgumentType.getString(ctx, "id")
                    val dist = DoubleArgumentType.getDouble(ctx, "blocks")
                    if (updateHologram(ctx.source.sender, id) { it.copy(clickDistance = dist) }) {
                        messages.send(ctx.source.sender, "hologram.style-set", "property" to messages.get("hologram.property.click-distance"), "id" to id, "value" to dist)
                    }
                    Command.SINGLE_SUCCESS
                },
        )

    private fun hoverDistanceNode(): LiteralArgumentBuilder<CommandSourceStack> =
        Commands.literal("hoverdistance").then(
            Commands.argument("blocks", DoubleArgumentType.doubleArg(0.5, 32.0))
                .suggests { _, b ->
                    listOf("3.0", "6.0", "10.0", "16.0").forEach(b::suggest)
                    b.buildFuture()
                }
                .executes { ctx ->
                    val id = StringArgumentType.getString(ctx, "id")
                    val dist = DoubleArgumentType.getDouble(ctx, "blocks")
                    if (updateHologram(ctx.source.sender, id) { it.copy(hoverDistance = dist) }) {
                        messages.send(ctx.source.sender, "hologram.style-set", "property" to messages.get("hologram.property.hover-distance"), "id" to id, "value" to dist)
                    }
                    Command.SINGLE_SUCCESS
                },
        )

    private fun hoverScaleNode(): LiteralArgumentBuilder<CommandSourceStack> =
        Commands.literal("hoverscale").then(
            Commands.argument("scale", FloatArgumentType.floatArg(0.1f, 8.0f))
                .suggests { _, b ->
                    listOf("1.0", "1.1", "1.15", "1.25", "1.5").forEach(b::suggest)
                    b.buildFuture()
                }
                .executes { ctx ->
                    val id = StringArgumentType.getString(ctx, "id")
                    val scale = FloatArgumentType.getFloat(ctx, "scale")
                    if (updateHologram(ctx.source.sender, id) { it.copy(hoverScale = scale) }) {
                        messages.send(ctx.source.sender, "hologram.style-set", "property" to messages.get("hologram.property.hover-scale"), "id" to id, "value" to scale)
                    }
                    Command.SINGLE_SUCCESS
                },
        )

    private fun hoverLineNode(): LiteralArgumentBuilder<CommandSourceStack> =
        Commands.literal("hoverline")
            .then(
                Commands.literal("add").then(
                    Commands.argument("text", StringArgumentType.greedyString())
                        .suggests { _, b ->
                            b.suggest("<gold>▶ Click to join!</gold>")
                            b.suggest("<gradient:#8fa8ff:#9ad1c4>Hovered</gradient>")
                            b.buildFuture()
                        }
                        .executes { ctx ->
                            val id = StringArgumentType.getString(ctx, "id")
                            val text = StringArgumentType.getString(ctx, "text")
                            var count = 0
                            if (updateHologram(ctx.source.sender, id) { cur ->
                                val next = cur.hoverLines + text
                                count = next.size
                                cur.copy(hoverLines = next)
                            }) {
                                messages.send(ctx.source.sender, "hologram.style-set", "property" to messages.get("hologram.property.hover-lines"), "id" to id, "value" to count)
                            }
                            Command.SINGLE_SUCCESS
                        },
                ),
            )
            .then(
                Commands.literal("set").then(
                    Commands.argument("line", IntegerArgumentType.integer(1, MAX_LINES))
                        .suggests { ctx, b ->
                            val id = optionalId(ctx)
                            val count = engine.holograms.get(id ?: "")?.hoverLines?.size ?: 1
                            (1..count.coerceAtLeast(1)).forEach { b.suggest(it) }
                            b.buildFuture()
                        }
                        .then(
                            Commands.argument("text", StringArgumentType.greedyString())
                                .executes { ctx ->
                                    val id = StringArgumentType.getString(ctx, "id")
                                    val idx = IntegerArgumentType.getInteger(ctx, "line") - 1
                                    val text = StringArgumentType.getString(ctx, "text")
                                    if (updateHologram(ctx.source.sender, id) { cur ->
                                        val next = cur.hoverLines.toMutableList()
                                        while (next.size <= idx) next.add("")
                                        next[idx] = text
                                        cur.copy(hoverLines = next)
                                    }) {
                                        messages.send(ctx.source.sender, "hologram.style-set", "property" to messages.get("hologram.property.hover-lines"), "id" to id, "value" to (idx + 1))
                                    }
                                    Command.SINGLE_SUCCESS
                                },
                        ),
                ),
            )
            .then(
                Commands.literal("remove").then(
                    Commands.argument("line", IntegerArgumentType.integer(1, MAX_LINES))
                        .suggests { ctx, b ->
                            val id = optionalId(ctx)
                            val count = engine.holograms.get(id ?: "")?.hoverLines?.size ?: 0
                            (1..count).forEach { b.suggest(it) }
                            b.buildFuture()
                        }
                        .executes { ctx ->
                            val id = StringArgumentType.getString(ctx, "id")
                            val idx = IntegerArgumentType.getInteger(ctx, "line") - 1
                            val existing = engine.holograms.get(id)
                            if (existing == null) {
                                messages.send(ctx.source.sender, "hologram.unknown", "id" to id)
                                return@executes Command.SINGLE_SUCCESS
                            }
                            if (idx !in existing.hoverLines.indices) {
                                messages.send(ctx.source.sender, "hologram.line-missing", "line" to idx + 1)
                                return@executes Command.SINGLE_SUCCESS
                            }
                            var count = 0
                            if (updateHologram(ctx.source.sender, id) { cur ->
                                val next = cur.hoverLines.toMutableList().apply { if (idx in indices) removeAt(idx) }
                                count = next.size
                                cur.copy(hoverLines = next)
                            }) {
                                messages.send(ctx.source.sender, "hologram.style-set", "property" to messages.get("hologram.property.hover-lines"), "id" to id, "value" to count)
                            }
                            Command.SINGLE_SUCCESS
                        },
                ),
            )
            .then(
                Commands.literal("clear").executes { ctx ->
                    val id = StringArgumentType.getString(ctx, "id")
                    if (updateHologram(ctx.source.sender, id) { it.copy(hoverLines = emptyList()) }) {
                        messages.send(ctx.source.sender, "hologram.style-set", "property" to messages.get("hologram.property.hover-lines"), "id" to id, "value" to 0)
                    }
                    Command.SINGLE_SUCCESS
                },
            )

    private fun scaleNode(): LiteralArgumentBuilder<CommandSourceStack> =
        Commands.literal("scale").then(
            Commands.argument("x", FloatArgumentType.floatArg(0.1f, 20f))
                .suggests { _, b ->
                    listOf("0.5", "1.0", "1.5", "2.0", "3.0").forEach(b::suggest)
                    b.buildFuture()
                }
                .executes { ctx ->
                    val id = StringArgumentType.getString(ctx, "id")
                    val s = FloatArgumentType.getFloat(ctx, "x")
                    if (updateStyle(ctx.source.sender, id) { it.copy(scaleX = s, scaleY = s, scaleZ = s) }) {
                        messages.send(ctx.source.sender, "hologram.style-set", "property" to messages.get("hologram.property.scale"), "id" to id, "value" to s)
                    }
                    Command.SINGLE_SUCCESS
                }
                .then(
                    Commands.argument("y", FloatArgumentType.floatArg(0.1f, 20f))
                        .suggests { _, b ->
                            listOf("0.5", "1.0", "1.5", "2.0").forEach(b::suggest)
                            b.buildFuture()
                        }
                        .then(
                            Commands.argument("z", FloatArgumentType.floatArg(0.1f, 20f))
                                .suggests { _, b ->
                                    listOf("0.5", "1.0", "1.5", "2.0").forEach(b::suggest)
                                    b.buildFuture()
                                }
                                .executes { ctx ->
                                    val id = StringArgumentType.getString(ctx, "id")
                                    val sx = FloatArgumentType.getFloat(ctx, "x")
                                    val sy = FloatArgumentType.getFloat(ctx, "y")
                                    val sz = FloatArgumentType.getFloat(ctx, "z")
                                    if (updateStyle(ctx.source.sender, id) { it.copy(scaleX = sx, scaleY = sy, scaleZ = sz) }) {
                                        messages.send(ctx.source.sender, "hologram.style-set", "property" to messages.get("hologram.property.scale"), "id" to id, "value" to "$sx $sy $sz")
                                    }
                                    Command.SINGLE_SUCCESS
                                },
                        ),
                ),
        )

    private fun backgroundNode(): LiteralArgumentBuilder<CommandSourceStack> =
        Commands.literal("background").then(
            Commands.argument("color", StringArgumentType.word())
                .suggests { _, b ->
                    listOf("transparent", "default", "#000000", "#80000000", "#C0101010", "#AA0B132B").forEach(b::suggest)
                    b.buildFuture()
                }
                .executes { ctx ->
                    val id = StringArgumentType.getString(ctx, "id")
                    val raw = StringArgumentType.getString(ctx, "color")
                    val argb = parseArgb(raw)
                    if (argb == null) {
                        messages.send(ctx.source.sender, "hologram.background-invalid", "value" to raw)
                        return@executes Command.SINGLE_SUCCESS
                    }
                    val isDefault = raw.equals("default", ignoreCase = true)
                    if (updateStyle(ctx.source.sender, id) { it.copy(backgroundColor = argb, defaultBackground = isDefault) }) {
                        messages.send(ctx.source.sender, "hologram.style-set", "property" to messages.get("hologram.property.background"), "id" to id, "value" to raw)
                    }
                    Command.SINGLE_SUCCESS
                },
        )

    private fun billboardNode(): LiteralArgumentBuilder<CommandSourceStack> =
        Commands.literal("billboard").then(
            Commands.argument("mode", StringArgumentType.word())
                .suggests { _, b ->
                    listOf("CENTER", "FIXED", "HORIZONTAL", "VERTICAL").forEach(b::suggest)
                    b.buildFuture()
                }
                .executes { ctx ->
                    val id = StringArgumentType.getString(ctx, "id")
                    val mode = StringArgumentType.getString(ctx, "mode").uppercase()
                    if (mode !in BILLBOARDS) {
                        messages.send(ctx.source.sender, "hologram.billboard-invalid", "value" to mode)
                        return@executes Command.SINGLE_SUCCESS
                    }
                    if (updateStyle(ctx.source.sender, id) { it.copy(billboard = mode) }) {
                        messages.send(ctx.source.sender, "hologram.style-set", "property" to messages.get("hologram.property.billboard"), "id" to id, "value" to mode)
                    }
                    Command.SINGLE_SUCCESS
                },
        )

    private fun alignmentNode(): LiteralArgumentBuilder<CommandSourceStack> =
        Commands.literal("alignment").then(
            Commands.argument("align", StringArgumentType.word())
                .suggests { _, b ->
                    listOf("CENTER", "LEFT", "RIGHT").forEach(b::suggest)
                    b.buildFuture()
                }
                .executes { ctx ->
                    val id = StringArgumentType.getString(ctx, "id")
                    val align = StringArgumentType.getString(ctx, "align").uppercase()
                    if (align !in ALIGNMENTS) {
                        messages.send(ctx.source.sender, "hologram.alignment-invalid", "value" to align)
                        return@executes Command.SINGLE_SUCCESS
                    }
                    if (updateStyle(ctx.source.sender, id) { it.copy(alignment = align) }) {
                        messages.send(ctx.source.sender, "hologram.style-set", "property" to messages.get("hologram.property.alignment"), "id" to id, "value" to align)
                    }
                    Command.SINGLE_SUCCESS
                },
        )

    private fun opacityNode(): LiteralArgumentBuilder<CommandSourceStack> =
        Commands.literal("opacity").then(
            Commands.argument("value", IntegerArgumentType.integer(0, 255))
                .suggests { _, b ->
                    listOf("255", "200", "150", "100", "50").forEach(b::suggest)
                    b.buildFuture()
                }
                .executes { ctx ->
                    val id = StringArgumentType.getString(ctx, "id")
                    val op = IntegerArgumentType.getInteger(ctx, "value")
                    if (updateStyle(ctx.source.sender, id) { it.copy(textOpacity = op) }) {
                        messages.send(ctx.source.sender, "hologram.style-set", "property" to messages.get("hologram.property.opacity"), "id" to id, "value" to op)
                    }
                    Command.SINGLE_SUCCESS
                },
        )

    private fun lineWidthNode(): LiteralArgumentBuilder<CommandSourceStack> =
        Commands.literal("linewidth").then(
            Commands.argument("pixels", IntegerArgumentType.integer(20, 1000))
                .suggests { _, b ->
                    listOf("100", "150", "200", "300", "400").forEach(b::suggest)
                    b.buildFuture()
                }
                .executes { ctx ->
                    val id = StringArgumentType.getString(ctx, "id")
                    val lw = IntegerArgumentType.getInteger(ctx, "pixels")
                    if (updateStyle(ctx.source.sender, id) { it.copy(lineWidth = lw) }) {
                        messages.send(ctx.source.sender, "hologram.style-set", "property" to messages.get("hologram.property.line-width"), "id" to id, "value" to lw)
                    }
                    Command.SINGLE_SUCCESS
                },
        )

    private fun shadowNode(): LiteralArgumentBuilder<CommandSourceStack> =
        Commands.literal("shadow").then(
            Commands.argument("enabled", BoolArgumentType.bool())
                .executes { ctx ->
                    val id = StringArgumentType.getString(ctx, "id")
                    val enabled = BoolArgumentType.getBool(ctx, "enabled")
                    if (updateStyle(ctx.source.sender, id) { it.copy(shadow = enabled) }) {
                        messages.send(ctx.source.sender, "hologram.style-set", "property" to messages.get("hologram.property.shadow"), "id" to id, "value" to enabled)
                    }
                    Command.SINGLE_SUCCESS
                },
        )

    private fun seeThroughNode(): LiteralArgumentBuilder<CommandSourceStack> =
        Commands.literal("seethrough").then(
            Commands.argument("enabled", BoolArgumentType.bool())
                .executes { ctx ->
                    val id = StringArgumentType.getString(ctx, "id")
                    val enabled = BoolArgumentType.getBool(ctx, "enabled")
                    if (updateStyle(ctx.source.sender, id) { it.copy(seeThrough = enabled) }) {
                        messages.send(ctx.source.sender, "hologram.style-set", "property" to messages.get("hologram.property.see-through"), "id" to id, "value" to enabled)
                    }
                    Command.SINGLE_SUCCESS
                },
        )

    private fun defaultBackgroundNode(): LiteralArgumentBuilder<CommandSourceStack> =
        Commands.literal("defaultbackground").then(
            Commands.argument("enabled", BoolArgumentType.bool())
                .executes { ctx ->
                    val id = StringArgumentType.getString(ctx, "id")
                    val enabled = BoolArgumentType.getBool(ctx, "enabled")
                    if (updateStyle(ctx.source.sender, id) { it.copy(defaultBackground = enabled) }) {
                        messages.send(ctx.source.sender, "hologram.style-set", "property" to messages.get("hologram.property.default-background"), "id" to id, "value" to enabled)
                    }
                    Command.SINGLE_SUCCESS
                },
        )

    private fun translationNode(): LiteralArgumentBuilder<CommandSourceStack> =
        Commands.literal("translation").then(
            Commands.argument("x", FloatArgumentType.floatArg(-20f, 20f))
                .suggests { _, b -> listOf("0", "0.5", "-0.5").forEach(b::suggest); b.buildFuture() }
                .then(
                    Commands.argument("y", FloatArgumentType.floatArg(-20f, 20f))
                        .suggests { _, b -> listOf("0", "0.5", "1.0", "-0.5").forEach(b::suggest); b.buildFuture() }
                        .then(
                            Commands.argument("z", FloatArgumentType.floatArg(-20f, 20f))
                                .suggests { _, b -> listOf("0", "0.5", "-0.5").forEach(b::suggest); b.buildFuture() }
                                .executes { ctx ->
                                    val id = StringArgumentType.getString(ctx, "id")
                                    val tx = FloatArgumentType.getFloat(ctx, "x")
                                    val ty = FloatArgumentType.getFloat(ctx, "y")
                                    val tz = FloatArgumentType.getFloat(ctx, "z")
                                    if (updateStyle(ctx.source.sender, id) { it.copy(translationX = tx, translationY = ty, translationZ = tz) }) {
                                        messages.send(ctx.source.sender, "hologram.style-set", "property" to messages.get("hologram.property.translation"), "id" to id, "value" to "$tx $ty $tz")
                                    }
                                    Command.SINGLE_SUCCESS
                                },
                        ),
                ),
        )

    private fun insertLineNode(): LiteralArgumentBuilder<CommandSourceStack> =
        Commands.literal("insertline").then(
            Commands.argument("line", IntegerArgumentType.integer(1, MAX_LINES))
                .suggests { ctx, b ->
                    val id = optionalId(ctx)
                    val count = ((engine.holograms.get(id ?: "")?.lines?.size ?: 0) + 1).coerceAtMost(MAX_LINES)
                    (1..count).forEach { b.suggest(it) }
                    b.buildFuture()
                }
                .then(
                    Commands.argument("text", StringArgumentType.greedyString())
                        .executes { ctx ->
                            val id = StringArgumentType.getString(ctx, "id")
                            val lineIdx = IntegerArgumentType.getInteger(ctx, "line") - 1
                            val text = StringArgumentType.getString(ctx, "text")
                            val existing = engine.holograms.get(id)
                            if (existing == null) {
                                messages.send(ctx.source.sender, "hologram.unknown", "id" to id)
                                return@executes Command.SINGLE_SUCCESS
                            }
                            if (existing.lines.size >= MAX_LINES) {
                                messages.send(ctx.source.sender, "hologram.line-limit", "max" to MAX_LINES)
                                return@executes Command.SINGLE_SUCCESS
                            }
                            var insertedAt = 0
                            val updated = updateHologram(ctx.source.sender, id) { current ->
                                val list = current.lines.toMutableList()
                                insertedAt = lineIdx.coerceIn(0, list.size)
                                list.add(insertedAt, text)
                                current.copy(lines = list)
                            }
                            if (updated) {
                                messages.send(ctx.source.sender, "hologram.line-inserted", "line" to insertedAt + 1, "id" to id)
                            }
                            Command.SINGLE_SUCCESS
                        },
                ),
        )

    private fun teleportNode(): LiteralArgumentBuilder<CommandSourceStack> =
        Commands.literal("teleport").executes { ctx ->
            val player = ctx.source.sender as? Player ?: run {
                messages.send(ctx.source.sender, "player-only")
                return@executes Command.SINGLE_SUCCESS
            }
            val id = StringArgumentType.getString(ctx, "id")
            val existing = engine.holograms.get(id)
            val loc = existing?.location
            val world = loc?.let { Bukkit.getWorld(it.world) }
            if (loc == null || world == null) {
                messages.send(player, "hologram.teleport-failed", "id" to id)
                return@executes Command.SINGLE_SUCCESS
            }
            player.teleportAsync(Location(world, loc.x, loc.y, loc.z, loc.yaw, loc.pitch))
            messages.send(player, "hologram.teleported", "id" to id)
            Command.SINGLE_SUCCESS
        }

    private fun infoNode(): LiteralArgumentBuilder<CommandSourceStack> =
        Commands.literal("info").executes { ctx ->
            val id = StringArgumentType.getString(ctx, "id")
            val h = engine.holograms.get(id)
            if (h == null) {
                messages.send(ctx.source.sender, "hologram.unknown", "id" to id)
                return@executes Command.SINGLE_SUCCESS
            }
            val s = h.style
            val sender = ctx.source.sender
            messages.send(sender, "hologram.info.title", "id" to h.id)
            messages.send(
                sender,
                "hologram.info.style",
                "billboard" to s.billboard,
                "alignment" to s.alignment,
                "scale" to "${s.scaleX},${s.scaleY},${s.scaleZ}",
            )
            messages.send(
                sender,
                "hologram.info.colors",
                "background" to when {
                    s.defaultBackground -> "default"
                    s.backgroundColor == 0 -> "transparent"
                    else -> String.format("#%08X", s.backgroundColor)
                },
                "opacity" to s.textOpacity,
                "shadow" to s.shadow,
                "see-through" to s.seeThrough,
            )
            messages.send(
                sender,
                "hologram.info.size",
                "line-width" to s.lineWidth,
                "view-distance" to h.viewDistance,
                "lines" to h.lines.size,
            )
            Command.SINGLE_SUCCESS
        }

    private fun removeNode(): LiteralArgumentBuilder<CommandSourceStack> =
        Commands.literal("remove").then(
            Commands.argument("id", StringArgumentType.word())
                .suggests { _, b ->
                    engine.holograms.all().map { it.id }.sorted().forEach(b::suggest)
                    b.buildFuture()
                }
                .executes { ctx ->
                    val id = StringArgumentType.getString(ctx, "id")
                    val existing = engine.holograms.get(id)
                    if (existing != null && engine.holograms.unregister(id)) {
                        if (existing.source == HologramSource.CONFIG) {
                            engine.hologramStorage.delete(id).exceptionally { err ->
                                engine.logger.log(Level.WARNING, "Failed to delete hologram '$id'", err)
                                false
                            }
                        }
                        refreshHologramsNow()
                        messages.send(ctx.source.sender, "hologram.removed", "id" to id)
                    } else {
                        messages.send(ctx.source.sender, "hologram.unknown", "id" to id)
                    }
                    Command.SINGLE_SUCCESS
                },
        )

    private fun updateHologram(
        sender: CommandSender,
        id: String,
        transform: (HologramDefinition) -> HologramDefinition,
    ): Boolean {
        val existing = engine.holograms.get(id)
        if (existing == null) {
            messages.send(sender, "hologram.unknown", "id" to id)
            return false
        }
        val updated = transform(existing)
        if (updated === existing) return true
        engine.holograms.register(updated)
        if (updated.source == HologramSource.CONFIG) {
            saveHologram(updated)
        }
        refreshHologramsNow()
        return true
    }

    private fun saveHologram(definition: HologramDefinition) {
        engine.hologramStorage.save(definition).exceptionally { err ->
            engine.logger.log(Level.WARNING, "Failed to save hologram '${definition.id}'", err)
            null
        }
    }

    private fun updateStyle(
        sender: CommandSender,
        id: String,
        transform: (HologramStyle) -> HologramStyle,
    ): Boolean = updateHologram(sender, id) { it.copy(style = transform(it.style)) }

    private fun parseArgb(raw: String): Int? {
        if (raw.equals("transparent", ignoreCase = true)) return 0
        if (raw.equals("default", ignoreCase = true)) return 0x40000000
        val hex = raw.removePrefix("#")
        return when (hex.length) {
            6 -> hex.toLongOrNull(16)?.let { (0xFF000000L or it).toInt() }
            8 -> hex.toLongOrNull(16)?.toInt()
            else -> null
        }
    }

    private fun setHologramLine(sender: CommandSender, id: String, lineIdx: Int, text: String) {
        if (updateHologram(sender, id) { existing ->
            val updatedLines = existing.lines.toMutableList()
            while (updatedLines.size <= lineIdx) updatedLines.add("")
            updatedLines[lineIdx] = text
            existing.copy(lines = updatedLines)
        }) {
            messages.send(sender, "hologram.line-updated", "line" to lineIdx + 1, "id" to id)
        }
    }

    private fun optionalId(ctx: CommandContext<CommandSourceStack>): String? =
        runCatching { StringArgumentType.getString(ctx, "id") }.getOrNull()

    private fun refreshHologramsNow() {
        val surface = engine.surface("hologram") ?: return
        for (viewer in engine.viewers.all()) {
            engine.scheduler.runPlayer(viewer.uuid) {
                surface.tick(viewer)
            }
        }
    }

    private companion object {
        const val MAX_LINES = 64
        val VALID_ID = Regex("^[a-zA-Z0-9_-]{1,48}$")
        val BILLBOARDS = setOf("CENTER", "FIXED", "HORIZONTAL", "VERTICAL")
        val ALIGNMENTS = setOf("CENTER", "LEFT", "RIGHT")
        val ACTION_SUGGESTIONS = listOf(
            "[message] <gold>Hello!",
            "[actionbar] <aqua>Click to interact!",
            "[sound] ui.button.click 0.8 1.2",
            "[command] say %player% clicked",
            "[player_command] spawn",
            "[next_page]",
            "[prev_page]",
            "[page] 1",
            "[popup] <gold>+100 XP!",
        )
    }
}
