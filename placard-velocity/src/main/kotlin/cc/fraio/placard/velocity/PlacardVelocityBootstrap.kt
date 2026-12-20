package cc.fraio.placard.velocity

import com.velocitypowered.api.event.Subscribe
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent
import com.velocitypowered.api.command.SimpleCommand
import com.velocitypowered.api.proxy.ProxyServer
import net.kyori.adventure.text.minimessage.MiniMessage
import org.slf4j.Logger
import java.nio.file.Path

internal class PlacardVelocityBootstrap(
    private val plugin: Any,
    private val server: ProxyServer,
    private val logger: Logger,
    private val dataDir: Path,
) {
    private val miniMessage = MiniMessage.miniMessage()
    private lateinit var motdManager: VelocityMotdManager
    private lateinit var bridge: VelocityBridge

    fun start() {
        motdManager = VelocityMotdManager(plugin, server, dataDir, logger)
        motdManager.reload()
        server.eventManager.register(plugin, motdManager)

        bridge = VelocityBridge(plugin, server)
        bridge.register()
        server.eventManager.register(plugin, bridge)
        server.eventManager.register(plugin, this)

        val meta = server.commandManager.metaBuilder("vplacard")
            .aliases("placardproxy")
            .plugin(plugin)
            .build()
        server.commandManager.register(meta, VelocityCommand())

        logger.info("Placard Velocity companion enabled (MOTD + network placeholder bridge).")
    }

    @Subscribe
    fun onProxyShutdown(event: ProxyShutdownEvent) {
        if (::bridge.isInitialized) {
            bridge.unregister()
        }
    }

    private inner class VelocityCommand : SimpleCommand {
        override fun hasPermission(invocation: SimpleCommand.Invocation): Boolean =
            invocation.source().hasPermission("placard.velocity.admin")

        override fun execute(invocation: SimpleCommand.Invocation) {
            val source = invocation.source()
            val args = invocation.arguments()
            when (args.firstOrNull()?.lowercase()) {
                "reload" -> {
                    motdManager.reload()
                    bridge.broadcastAll()
                    source.sendMessage(miniMessage.deserialize("<#8fa8ff><bold>Placard</bold></#8fa8ff> <dark_gray>|</dark_gray> <gray>Velocity MOTD reloaded and network counts synced.</gray>"))
                }
                "maintenance" -> {
                    val target = when (args.getOrNull(1)?.lowercase()) {
                        "on", "true", "enable" -> true
                        "off", "false", "disable" -> false
                        null, "toggle" -> !motdManager.config.maintenance
                        else -> {
                            source.sendMessage(miniMessage.deserialize("<#8fa8ff><bold>Placard</bold></#8fa8ff> <dark_gray>|</dark_gray> <gray>Usage: /vplacard <reload|maintenance [on|off|toggle]></gray>"))
                            return
                        }
                    }
                    val next = motdManager.setMaintenance(target)
                    val state = if (next) "<#9ad1c4>on</#9ad1c4>" else "<#e58b8b>off</#e58b8b>"
                    source.sendMessage(miniMessage.deserialize("<#8fa8ff><bold>Placard</bold></#8fa8ff> <dark_gray>|</dark_gray> <gray>Proxy maintenance mode $state.</gray>"))
                }
                else -> {
                    source.sendMessage(miniMessage.deserialize("<#8fa8ff><bold>Placard</bold></#8fa8ff> <dark_gray>|</dark_gray> <gray>Usage: /vplacard <reload|maintenance [on|off|toggle]></gray>"))
                }
            }
        }

        override fun suggest(invocation: SimpleCommand.Invocation): List<String> {
            val args = invocation.arguments()
            return when (args.size) {
                0, 1 -> listOf("reload", "maintenance").filter { it.startsWith(args.firstOrNull().orEmpty(), ignoreCase = true) }
                2 -> if (args[0].equals("maintenance", ignoreCase = true)) {
                    listOf("on", "off", "toggle").filter { it.startsWith(args[1], ignoreCase = true) }
                } else {
                    emptyList()
                }
                else -> emptyList()
            }
        }
    }
}
