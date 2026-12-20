package cc.fraio.placard.velocity

import com.velocitypowered.api.event.Subscribe
import com.velocitypowered.api.event.connection.DisconnectEvent
import com.velocitypowered.api.event.connection.PluginMessageEvent
import com.velocitypowered.api.event.player.ServerPostConnectEvent
import com.velocitypowered.api.proxy.ProxyServer
import com.velocitypowered.api.proxy.ServerConnection
import com.velocitypowered.api.proxy.messages.MinecraftChannelIdentifier
import com.velocitypowered.api.proxy.server.RegisteredServer
import com.velocitypowered.api.scheduler.ScheduledTask
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class VelocityBridge(
    private val plugin: Any,
    private val server: ProxyServer,
) {
    @Volatile
    private var lastSignature: String = ""
    @Volatile
    private var periodicTask: ScheduledTask? = null
    private val broadcastScheduled = AtomicBoolean(false)
    private val broadcastLock = Any()

    fun register() {
        server.channelRegistrar.register(CHANNEL)
        periodicTask = server.scheduler.buildTask(plugin, Runnable { broadcastIfChanged() })
            .repeat(2L, TimeUnit.SECONDS)
            .schedule()
    }

    fun unregister() {
        periodicTask?.cancel()
        periodicTask = null
        runCatching { server.channelRegistrar.unregister(CHANNEL) }
    }

    @Subscribe
    fun onPluginMessage(event: PluginMessageEvent) {
        if (event.identifier != CHANNEL) return
        // Block any spoofed client-originated messages on the bridge channel.
        if (event.source !is ServerConnection) {
            event.result = PluginMessageEvent.ForwardResult.handled()
            return
        }
        val conn = event.source as ServerConnection
        event.result = PluginMessageEvent.ForwardResult.handled()
        sendSnapshotTo(conn.server)
    }

    @Subscribe
    fun onServerPostConnect(event: ServerPostConnectEvent) {
        scheduleBroadcast()
    }

    @Subscribe
    fun onDisconnect(event: DisconnectEvent) {
        if (event.loginStatus == DisconnectEvent.LoginStatus.SUCCESSFUL_LOGIN) {
            scheduleBroadcast()
        }
    }

    private fun scheduleBroadcast() {
        if (!broadcastScheduled.compareAndSet(false, true)) return
        server.scheduler.buildTask(plugin, Runnable {
            broadcastScheduled.set(false)
            broadcastIfChanged()
        }).delay(250L, TimeUnit.MILLISECONDS).schedule()
    }

    fun broadcastIfChanged() {
        val networkOnline = server.playerCount
        val networkMax = server.configuration.showMaxPlayers
        val allServers = server.allServers
        synchronized(broadcastLock) {
            val sig = buildSignature(networkOnline, networkMax, allServers)
            if (sig == lastSignature) return
            lastSignature = sig
        }
        broadcastSnapshot(networkOnline, networkMax, allServers)
    }

    fun broadcastAll() {
        val networkOnline = server.playerCount
        val networkMax = server.configuration.showMaxPlayers
        val allServers = server.allServers
        synchronized(broadcastLock) {
            lastSignature = buildSignature(networkOnline, networkMax, allServers)
        }
        broadcastSnapshot(networkOnline, networkMax, allServers)
    }

    private fun broadcastSnapshot(
        networkOnline: Int,
        networkMax: Int,
        allServers: Collection<RegisteredServer>,
    ) {
        val counts = LinkedHashMap<String, Int>(allServers.size)
        for (srv in allServers) {
            counts[srv.serverInfo.name] = srv.playersConnected.size
        }
        for (srv in allServers) {
            if (srv.playersConnected.isEmpty()) continue
            val payload = encodeSnapshot(srv.serverInfo.name, networkOnline, networkMax, counts)
            srv.sendPluginMessage(CHANNEL, payload)
        }
    }

    private fun sendSnapshotTo(target: RegisteredServer) {
        if (target.playersConnected.isEmpty()) return
        val networkOnline = server.playerCount
        val networkMax = server.configuration.showMaxPlayers
        val allServers = server.allServers
        val counts = LinkedHashMap<String, Int>(allServers.size)
        for (srv in allServers) {
            counts[srv.serverInfo.name] = srv.playersConnected.size
        }
        val payload = encodeSnapshot(target.serverInfo.name, networkOnline, networkMax, counts)
        target.sendPluginMessage(CHANNEL, payload)
    }

    private fun buildSignature(
        networkOnline: Int,
        networkMax: Int,
        allServers: Collection<RegisteredServer>,
    ): String {
        val sb = StringBuilder(64)
        sb.append(networkOnline).append('/').append(networkMax).append(':')
        for (srv in allServers) {
            sb.append(srv.serverInfo.name).append('=').append(srv.playersConnected.size).append(',')
        }
        return sb.toString()
    }

    companion object {
        val CHANNEL: MinecraftChannelIdentifier = MinecraftChannelIdentifier.create("placard", "bridge")
        const val PROTOCOL_VERSION: Byte = 1

        fun encodeSnapshot(
            serverName: String,
            networkOnline: Int,
            networkMax: Int,
            serverCounts: Map<String, Int>,
        ): ByteArray {
            val out = ByteArrayOutputStream(128)
            DataOutputStream(out).use { data ->
                data.writeByte(PROTOCOL_VERSION.toInt())
                data.writeUTF(serverName)
                data.writeInt(networkOnline)
                data.writeInt(networkMax)
                data.writeShort(serverCounts.size.coerceAtMost(Short.MAX_VALUE.toInt()))
                var written = 0
                for ((name, count) in serverCounts) {
                    if (written >= Short.MAX_VALUE.toInt()) break
                    data.writeUTF(name)
                    data.writeInt(count)
                    written++
                }
            }
            return out.toByteArray()
        }
    }
}
