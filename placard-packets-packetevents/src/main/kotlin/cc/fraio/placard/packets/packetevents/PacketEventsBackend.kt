package cc.fraio.placard.packets.packetevents

import cc.fraio.placard.api.viewer.ViewerCapabilities
import cc.fraio.placard.core.packet.AttributePackets
import cc.fraio.placard.core.packet.BossBarPackets
import cc.fraio.placard.core.packet.EntityPackets
import cc.fraio.placard.core.packet.PacketBackend
import cc.fraio.placard.core.packet.PacketListener
import cc.fraio.placard.core.packet.ScoreboardPackets
import cc.fraio.placard.core.packet.TabPackets
import com.github.retrooper.packetevents.PacketEvents
import com.github.retrooper.packetevents.event.PacketListenerAbstract
import com.github.retrooper.packetevents.event.PacketListenerCommon
import com.github.retrooper.packetevents.event.PacketListenerPriority
import com.github.retrooper.packetevents.event.PacketReceiveEvent
import com.github.retrooper.packetevents.event.PacketSendEvent
import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes
import com.github.retrooper.packetevents.protocol.packettype.PacketType
import com.github.retrooper.packetevents.protocol.player.ClientVersion
import com.github.retrooper.packetevents.protocol.player.InteractionHand
import com.github.retrooper.packetevents.protocol.player.User
import com.github.retrooper.packetevents.wrapper.PacketWrapper
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientInteractEntity
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerBossBar
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDisplayScoreboard
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfoUpdate
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerListHeaderAndFooter
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerScoreboardObjective
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetPassengers
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTeams
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateScore
import io.github.retrooper.packetevents.util.SpigotReflectionUtil
import org.bukkit.Bukkit
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.logging.Level
import java.util.logging.Logger

class PacketEventsBackend(
    private val logger: Logger = Logger.getLogger("Placard"),
) : PacketBackend {
    private val listeners = CopyOnWriteArrayList<PacketListener>()
    private val userCache = java.util.concurrent.ConcurrentHashMap<UUID, User>()
    private val fallbackEntityId = AtomicInteger(1_500_000_000)
    private var registeredHook: PacketListenerCommon? = null

    override val entities: EntityPackets = PacketEventsEntityPackets(::send) { viewer ->
        userFor(viewer)?.clientVersion
    }
    override val scoreboard: ScoreboardPackets = PacketEventsScoreboardPackets(::send)
    override val tab: TabPackets = PacketEventsTabPackets(::send) { viewer ->
        userFor(viewer)?.clientVersion?.isNewerThanOrEquals(ClientVersion.V_1_21_2) ?: true
    }
    override val attributes: AttributePackets = PacketEventsAttributePackets(::send)
    override val bossbars: BossBarPackets = PacketEventsBossBarPackets(::send)

    fun isAvailable(): Boolean =
        runCatching { PacketEvents.getAPI() != null }.getOrDefault(false)

    fun installHooks() {
        uninstallHooks()
        registeredHook = PacketEvents.getAPI().eventManager.registerListener(
            object : PacketListenerAbstract(PacketListenerPriority.MONITOR) {
                override fun onPacketSend(event: PacketSendEvent) {
                    val type = event.packetType
                    if (type !== PacketType.Play.Server.SPAWN_ENTITY &&
                        type !== PacketType.Play.Server.DESTROY_ENTITIES &&
                        type !== PacketType.Play.Server.SET_PASSENGERS &&
                        type !== PacketType.Play.Server.DISPLAY_SCOREBOARD &&
                        type !== PacketType.Play.Server.PLAYER_INFO_UPDATE
                    ) {
                        return
                    }
                    if (event.isCancelled || listeners.isEmpty()) return
                    val uuid = event.user.uuid ?: return
                    try {
                        when (type) {
                            PacketType.Play.Server.SPAWN_ENTITY -> {
                                val packet = WrapperPlayServerSpawnEntity(event)
                                if (packet.entityType != EntityTypes.PLAYER) return
                                val entityUuid = packet.uuid.orElse(null) ?: return
                                for (i in listeners.indices) {
                                    listeners[i].onEntitySpawn(uuid, packet.entityId, entityUuid)
                                }
                            }
                            PacketType.Play.Server.DESTROY_ENTITIES -> {
                                val packet = WrapperPlayServerDestroyEntities(event)
                                val ids = packet.entityIds
                                for (i in listeners.indices) {
                                    listeners[i].onEntitiesDestroy(uuid, ids)
                                }
                            }
                            PacketType.Play.Server.SET_PASSENGERS -> {
                                val packet = WrapperPlayServerSetPassengers(event)
                                val entityId = packet.entityId
                                val passengers = packet.passengers
                                for (i in listeners.indices) {
                                    listeners[i].onPassengersSet(uuid, entityId, passengers)
                                }
                            }
                            PacketType.Play.Server.DISPLAY_SCOREBOARD -> {
                                val packet = WrapperPlayServerDisplayScoreboard(event)
                                val name = packet.scoreName
                                when (packet.position) {
                                    0 -> for (i in listeners.indices) listeners[i].onExternalPlayerListObjectiveConflict(uuid, name)
                                    1 -> for (i in listeners.indices) listeners[i].onExternalScoreboardConflict(uuid, name)
                                    2 -> for (i in listeners.indices) listeners[i].onExternalBelowNameConflict(uuid, name)
                                }
                            }
                            PacketType.Play.Server.PLAYER_INFO_UPDATE -> {
                                val buf = event.byteBuf
                                if (ByteBufHelper.readableBytes(buf) > 0) {
                                    val idx = ByteBufHelper.readerIndex(buf)
                                    val actionMask = ByteBufHelper.readByte(buf).toInt()
                                    ByteBufHelper.readerIndex(buf, idx)
                                    if ((actionMask and 0x01) == 0) return
                                }
                                val packet = WrapperPlayServerPlayerInfoUpdate(event)
                                if (WrapperPlayServerPlayerInfoUpdate.Action.ADD_PLAYER in packet.actions) {
                                    val targets = packet.entries.mapNotNull { it.profileId }
                                    if (targets.isNotEmpty()) {
                                        for (i in listeners.indices) {
                                            listeners[i].onPlayerInfoAdded(uuid, targets)
                                        }
                                    }
                                }
                            }
                        }
                    } catch (err: Throwable) {
                        logger.log(Level.FINE, "PacketEvents send hook error for $type", err)
                    }
                }

                override fun onPacketReceive(event: PacketReceiveEvent) {
                    if (event.packetType !== PacketType.Play.Client.INTERACT_ENTITY) return
                    if (event.isCancelled || listeners.isEmpty()) return
                    val uuid = event.user.uuid ?: return
                    try {
                        val packet = WrapperPlayClientInteractEntity(event)
                        val shouldTrigger = when (packet.action) {
                            WrapperPlayClientInteractEntity.InteractAction.ATTACK -> true
                            WrapperPlayClientInteractEntity.InteractAction.INTERACT -> packet.hand == InteractionHand.MAIN_HAND
                            else -> false
                        }
                        if (shouldTrigger) {
                            val entityId = packet.entityId
                            for (i in listeners.indices) {
                                listeners[i].onInteractEntity(uuid, entityId)
                            }
                        }
                    } catch (err: Throwable) {
                        logger.log(Level.FINE, "PacketEvents receive hook error for ${event.packetType}", err)
                    }
                }
            },
        )
    }

    fun uninstallHooks() {
        registeredHook?.let { PacketEvents.getAPI().eventManager.unregisterListener(it) }
        registeredHook = null
    }

    override fun nextEntityId(): Int =
        runCatching { SpigotReflectionUtil.generateEntityId() }
            .getOrElse { fallbackEntityId.incrementAndGet() }

    fun buildCapabilities(viewer: UUID): ViewerCapabilities {
        val cv = userFor(viewer)?.clientVersion ?: ClientVersion.V_1_21_11
        return ViewerCapabilities(
            protocolVersion = cv.protocolVersion,
            supportsObjectComponents = cv.isNewerThanOrEquals(ClientVersion.V_1_21_9),
            supportsDisplayEntities = cv.isNewerThanOrEquals(ClientVersion.V_1_19_4),
            supportsNumberFormat = cv.isNewerThanOrEquals(ClientVersion.V_1_20_3),
            supportsListOrder = cv.isNewerThanOrEquals(ClientVersion.V_1_21_2),
            supportsNameTagDistanceAttribute = cv.isNewerThanOrEquals(ClientVersion.V_26_2),
        )
    }

    override fun registerListener(listener: PacketListener) {
        listeners.add(listener)
    }

    override fun unregisterListener(listener: PacketListener) {
        listeners.remove(listener)
    }

    fun evictUser(uuid: UUID) {
        userCache.remove(uuid)
    }

    fun clearUsers() {
        userCache.clear()
    }

    internal fun userFor(uuid: UUID): User? {
        userCache[uuid]?.let { cached ->
            if (cached.connectionState != null) return cached
            userCache.remove(uuid, cached)
        }
        val player = Bukkit.getPlayer(uuid) ?: return null
        val user = PacketEvents.getAPI().playerManager.getUser(player) ?: return null
        userCache[uuid] = user
        return user
    }

    internal fun send(viewer: UUID, wrapper: PacketWrapper<*>) {
        val user = userFor(viewer) ?: return
        if (shouldRouteThroughPipeline(wrapper)) {
            user.sendPacket(wrapper)
        } else {
            user.sendPacketSilently(wrapper)
        }
    }

    internal companion object {
        internal fun shouldRouteThroughPipeline(wrapper: PacketWrapper<*>): Boolean =
            shouldRouteThroughPipeline(wrapper.javaClass)

        internal fun shouldRouteThroughPipeline(wrapperClass: Class<out PacketWrapper<*>>): Boolean =
            wrapperClass == WrapperPlayServerPlayerListHeaderAndFooter::class.java ||
                wrapperClass == WrapperPlayServerPlayerInfoUpdate::class.java ||
                wrapperClass == WrapperPlayServerScoreboardObjective::class.java ||
                wrapperClass == WrapperPlayServerUpdateScore::class.java ||
                wrapperClass == WrapperPlayServerTeams::class.java ||
                wrapperClass == WrapperPlayServerBossBar::class.java ||
                wrapperClass == WrapperPlayServerEntityMetadata::class.java
    }
}
