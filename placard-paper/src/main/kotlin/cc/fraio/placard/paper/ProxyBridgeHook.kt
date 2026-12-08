package cc.fraio.placard.paper

import cc.fraio.placard.api.placeholder.PlaceholderProvider
import cc.fraio.placard.api.placeholder.PlaceholderValue
import cc.fraio.placard.api.placeholder.ThreadAffinity
import cc.fraio.placard.api.viewer.ViewerSession
import cc.fraio.placard.core.PlacardEngine
import org.bukkit.Bukkit
import org.bukkit.entity.Player
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.plugin.messaging.PluginMessageListener
import java.io.ByteArrayInputStream
import java.io.DataInputStream

data class NetworkSnapshot(
    val serverName: String,
    val networkOnline: Int,
    val networkMax: Int,
    val serverCounts: Map<String, Int>,
) {
    val serverNameValue: PlaceholderValue = PlaceholderValue(serverName)
    val networkOnlineValue: PlaceholderValue = PlaceholderValue(networkOnline.toString())
    val networkMaxValue: PlaceholderValue = PlaceholderValue(networkMax.toString())
    val serverCountValues: Map<String, PlaceholderValue> = serverCounts.mapValues { PlaceholderValue(it.value.toString()) }
}

class ProxyBridgeHook(
    private val plugin: JavaPlugin,
    private val engine: PlacardEngine,
) : PluginMessageListener {
    @Volatile
    var snapshot: NetworkSnapshot? = null
        private set

    private val proxyEnabled: Boolean = detectProxyMode()

    fun install() {
        if (proxyEnabled) {
            plugin.server.messenger.registerIncomingPluginChannel(plugin, CHANNEL, this)
            plugin.server.messenger.registerOutgoingPluginChannel(plugin, CHANNEL)
        }

        val reg = engine.placeholders
        reg.register(globalProvider("network_online") {
            snapshot?.networkOnlineValue ?: PlaceholderValue(Bukkit.getOnlinePlayers().size.toString())
        })
        reg.register(globalProvider("network_max") {
            snapshot?.networkMaxValue ?: PlaceholderValue(Bukkit.getMaxPlayers().toString())
        })
        reg.register(globalProvider("server") {
            snapshot?.serverNameValue ?: EMPTY_VALUE
        })
        reg.register(object : PlaceholderProvider {
            override val id: String = "server_online"
            override val affinity: ThreadAffinity = ThreadAffinity.ANY
            override val perViewer: Boolean = false
            override fun resolve(viewer: ViewerSession, args: String): PlaceholderValue {
                if (args.isBlank()) return ZERO_VALUE
                return snapshot?.serverCountValues?.get(args.lowercase()) ?: ZERO_VALUE
            }
        })
    }

    fun requestSyncIfNeeded(player: Player) {
        if (!proxyEnabled || snapshot != null) return
        runCatching {
            player.sendPluginMessage(plugin, CHANNEL, SYNC_REQUEST)
        }
    }

    fun uninstall() {
        if (proxyEnabled) {
            plugin.server.messenger.unregisterIncomingPluginChannel(plugin, CHANNEL, this)
            plugin.server.messenger.unregisterOutgoingPluginChannel(plugin, CHANNEL)
        }
        snapshot = null
    }

    override fun onPluginMessageReceived(channel: String, player: Player, message: ByteArray) {
        if (!proxyEnabled || channel != CHANNEL || message.isEmpty()) return
        val decoded = decodeSnapshot(message) ?: return
        val prevServer = snapshot?.serverName
        snapshot = decoded
        if (prevServer != decoded.serverName) {
            for (viewer in engine.viewers.all()) {
                engine.scheduler.runPlayer(viewer.uuid) {
                    if (engine.viewers.get(viewer.uuid) === viewer) {
                        engine.reevaluateProfile(viewer)
                    }
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun detectProxyMode(): Boolean = runCatching {
        val spigotBungee = Bukkit.spigot().spigotConfig.getBoolean("settings.bungeecord", false)
        if (spigotBungee) return true
        val paperGlobal = Bukkit.spigot().paperConfig.getBoolean("proxies.velocity.enabled", false)
        if (paperGlobal) return true
        val velocityFile = plugin.server.worldContainer.toPath().resolve("config").resolve("paper-global.yml")
        if (java.nio.file.Files.isRegularFile(velocityFile)) {
            val content = java.nio.file.Files.readString(velocityFile)
            val velocitySection = content.substringAfter("velocity:", "")
            if (velocitySection.isNotEmpty() && Regex("(?m)^\\s+enabled:\\s*true\\b").containsMatchIn(velocitySection.take(256))) {
                return true
            }
        }
        false
    }.getOrDefault(false)

    private fun globalProvider(id: String, fn: () -> PlaceholderValue): PlaceholderProvider =
        object : PlaceholderProvider {
            override val id: String = id
            override val affinity: ThreadAffinity = ThreadAffinity.ANY
            override val perViewer: Boolean = false
            override fun resolve(viewer: ViewerSession, args: String): PlaceholderValue = fn()
        }

    companion object {
        const val CHANNEL = "placard:bridge"
        private const val PROTOCOL_VERSION: Byte = 1
        private val SYNC_REQUEST = byteArrayOf(1)
        private val EMPTY_VALUE = PlaceholderValue("")
        private val ZERO_VALUE = PlaceholderValue("0")

        fun decodeSnapshot(bytes: ByteArray): NetworkSnapshot? = runCatching {
            DataInputStream(ByteArrayInputStream(bytes)).use { data ->
                if (data.readByte() != PROTOCOL_VERSION) return null
                val serverName = data.readUTF()
                val networkOnline = data.readInt().coerceAtLeast(0)
                val networkMax = data.readInt().coerceAtLeast(0)
                val countSize = data.readUnsignedShort().coerceAtMost(512)
                val counts = HashMap<String, Int>(countSize)
                for (i in 0 until countSize) {
                    val name = data.readUTF().lowercase()
                    val count = data.readInt().coerceAtLeast(0)
                    counts[name] = count
                }
                NetworkSnapshot(serverName, networkOnline, networkMax, counts)
            }
        }.getOrNull()
    }
}
