package cc.fraio.placard.paper

import cc.fraio.placard.api.Placard
import cc.fraio.placard.api.PlacardProvider
import cc.fraio.placard.api.ReloadResult
import cc.fraio.placard.api.action.Action
import cc.fraio.placard.api.action.ActionContext
import cc.fraio.placard.api.text.RenderContext
import cc.fraio.placard.api.viewer.ViewerSession
import cc.fraio.placard.core.PlacardEngine
import cc.fraio.placard.core.config.ConfigMigrator
import cc.fraio.placard.core.scheduler.ScheduledTask
import cc.fraio.placard.core.storage.SqlitePlayerStorage
import cc.fraio.placard.core.storage.YamlHologramStorage
import cc.fraio.placard.packets.packetevents.PacketEventsBackend
import cc.fraio.placard.surface.belowname.BelownameModule
import cc.fraio.placard.surface.bossbar.BossbarModule
import cc.fraio.placard.surface.hologram.HologramModule
import cc.fraio.placard.surface.hologram.HologramSurface
import cc.fraio.placard.surface.nametag.NametagModule
import cc.fraio.placard.surface.nametag.TargetPlayerState
import cc.fraio.placard.surface.sidebar.SidebarModule
import cc.fraio.placard.surface.tablist.TablistModule
import net.kyori.adventure.key.Key
import net.kyori.adventure.sound.Sound
import org.bstats.bukkit.Metrics
import org.bukkit.Bukkit
import org.bukkit.GameMode
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.block.Action as BukkitInteractAction
import org.bukkit.event.player.PlayerChangedWorldEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.event.player.PlayerRespawnEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.plugin.ServicePriority
import org.bukkit.plugin.java.JavaPlugin
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class PlacardPlugin : JavaPlugin(), Listener {
    lateinit var engine: PlacardEngine
        private set

    private val packetBackend = PacketEventsBackend()
    private val viewerTimers = ConcurrentHashMap<UUID, ScheduledTask>()
    private val playerSnapshots = ConcurrentHashMap<UUID, TargetPlayerState>()
    private val viewerPositions = ConcurrentHashMap<UUID, HologramSurface.ViewerPosition>()
    private val playerPings = ConcurrentHashMap<UUID, Int>()
    private val permissionSnapshots = ConcurrentHashMap<UUID, ConcurrentHashMap<String, Boolean>>()
    private val activePermissionNodes = ConcurrentHashMap.newKeySet<String>()
    private lateinit var scheduler: PaperScheduler
    private var updateChecker: UpdateChecker? = null
    private var papiHook: PlaceholderApiHook? = null
    private var luckPermsHook: LuckPermsHook? = null
    private var proxyBridgeHook: ProxyBridgeHook? = null
    private lateinit var motdManager: MotdManager

    override fun onEnable() {
        if (!server.pluginManager.isPluginEnabled("packetevents") || !packetBackend.isAvailable()) {
            logger.severe("PacketEvents is required for Placard to run.")
            logger.severe("Download PacketEvents: https://modrinth.com/plugin/packetevents")
            server.pluginManager.disablePlugin(this)
            return
        }
        packetBackend.installHooks()

        val dataDir = dataFolder.toPath()
        scheduler = PaperScheduler(this)

        ConfigMigrator.migrateIfNeeded(dataDir, logger)
        val dbPath = if (ConfigMigrator.shouldUseNewSystem(dataDir)) {
            dataDir.resolve("database").resolve("placard.db")
        } else {
            dataDir.resolve("placard.db")
        }
        val playerStorage = SqlitePlayerStorage(dbPath, scheduler)

        engine = PlacardEngine(
            dataDir = dataDir,
            logger = logger,
            scheduler = scheduler,
            packetBackend = packetBackend,
            playerStorage = playerStorage,
            hologramStorageFactory = { conditions ->
                YamlHologramStorage(dataDir.resolve("holograms"), scheduler, conditions)
            },
            skinLookupBackend = PaperSkinLookupBackend(),
            permissionChecker = ::checkPermission,
            worldResolver = { viewer ->
                playerSnapshots[viewer.uuid]?.world
                    ?: Bukkit.getPlayer(viewer.uuid)?.takeIf { Bukkit.isOwnedByCurrentRegion(it) }?.world?.name
            },
        )

        BuiltinPlaceholders.registerAll(engine.placeholders, playerSnapshots::get, playerPings::get)
        BuiltinConditions.registerAll(
            registry = engine.conditions,
            snapshotLookup = playerSnapshots::get,
            rankLookup = { uuid -> luckPermsHook?.snapshot(uuid) },
            permissionChecker = ::checkPermission,
            serverNameLookup = { proxyBridgeHook?.snapshot?.serverName },
        )
        proxyBridgeHook = ProxyBridgeHook(this, engine).also { it.install() }
        engine.placeholders.isSameRegion = { viewer ->
            Bukkit.getPlayer(viewer.uuid)?.let(Bukkit::isOwnedByCurrentRegion) ?: false
        }
        registerBuiltinActions()
        engine.templates.audienceProvider = { viewer ->
            Bukkit.getPlayer(viewer.uuid)?.takeIf { Bukkit.isOwnedByCurrentRegion(it) }
        }
        if (server.pluginManager.isPluginEnabled("PlaceholderAPI")) {
            val hook = PlaceholderApiHook(engine::currentTick)
            papiHook = hook
            engine.placeholders.externalResolver = hook::resolve
            logger.info("Hooked into PlaceholderAPI.")
        }
        if (server.pluginManager.isPluginEnabled("MiniPlaceholders")) {
            val mpHook = MiniPlaceholdersHook()
            engine.templates.extraTagResolver = mpHook::resolverFor
            logger.info("Hooked into MiniPlaceholders.")
        }
        if (server.pluginManager.isPluginEnabled("LuckPerms")) {
            LuckPermsHook.tryCreate(engine)?.let { hook ->
                hook.install()
                luckPermsHook = hook
                logger.info("Hooked into LuckPerms.")
            }
        }

        server.servicesManager.register(Placard::class.java, engine, this, ServicePriority.Normal)
        PlacardProvider.register(engine)

        val initialMain = engine.loadMainConfig()
        engine.modules.register(NametagModule(playerSnapshots::get))
        engine.modules.register(HologramModule(viewerPositions::get))
        engine.modules.register(SidebarModule())
        engine.modules.register(TablistModule())
        engine.modules.register(BossbarModule())
        engine.modules.register(BelownameModule())
        engine.modules.discoverAndEnable(classLoader, initialMain.disabledModules)

        when (val res = engine.reload()) {
            is ReloadResult.Success -> logger.info("Loaded configuration in ${res.durationMillis}ms")
            is ReloadResult.Failure -> {
                for (err in res.errors) {
                    logger.severe("Config error in ${err.file} [${err.path}]: ${err.reason}")
                }
            }
        }

        motdManager = MotdManager(dataDir, engine, logger)
        motdManager.reload()
        server.pluginManager.registerEvents(this, this)
        server.pluginManager.registerEvents(motdManager, this)
        val messages = Messages(engine)
        PlacardCommands(this, engine, messages, motdManager).register()
        Metrics(this, BSTATS_PLUGIN_ID)
        detectConflictingPlugins()

        if (engine.mainConfig.updateChecker) {
            updateChecker = UpdateChecker(
                currentVersion = pluginMeta.version,
                scheduler = scheduler,
                logger = logger,
                messages = messages,
                debugEnabled = { engine.debugEnabled },
            ).also { it.checkAsync() }
        }

        scheduler.runGlobalTimer(1L, 1L) {
            engine.incrementTick()
        }
    }

    override fun onDisable() {
        server.servicesManager.unregisterAll(this)
        viewerTimers.values.forEach { it.cancel() }
        viewerTimers.clear()
        playerSnapshots.clear()
        viewerPositions.clear()
        playerPings.clear()
        permissionSnapshots.clear()
        activePermissionNodes.clear()
        papiHook?.clearAll()
        luckPermsHook?.uninstall()
        luckPermsHook = null
        proxyBridgeHook?.uninstall()
        proxyBridgeHook = null
        if (::engine.isInitialized) {
            PlacardProvider.unregister(engine)
            engine.shutdown()
        }
        if (::scheduler.isInitialized) {
            scheduler.shutdown()
        }
        if (packetBackend.isAvailable()) {
            packetBackend.uninstallHooks()
        }
        packetBackend.clearUsers()
    }

    @EventHandler
    fun onJoin(event: PlayerJoinEvent) {
        val player = event.player
        packetBackend.evictUser(player.uniqueId)
        updateChecker?.notifyIfOutdated(player)
        capturePlayerSnapshot(player)
        luckPermsHook?.refreshPlayer(player.uniqueId)
        proxyBridgeHook?.requestSyncIfNeeded(player)
        val caps = packetBackend.buildCapabilities(player.uniqueId)
        viewerTimers.remove(player.uniqueId)?.cancel()
        engine.handleViewerJoin(player.uniqueId, player.name, caps) { session ->
            if (!player.isOnline || engine.viewers.get(player.uniqueId) !== session) return@handleViewerJoin
            capturePlayerSnapshot(player)
            engine.placeholders.refreshEntitySnapshots(session)
            papiHook?.refreshPlayer(player)
            refreshPermissionSnapshots(player)
            startViewerTimer(player, session)
        }
    }

    private fun startViewerTimer(player: Player, session: ViewerSession) {
        viewerTimers.remove(player.uniqueId)?.cancel()
        lateinit var timerHandle: ScheduledTask
        val timerPeriod = computeTimerPeriod()
        var lastIntervals = engine.mainConfig.surfaceIntervalsTicks
        var localTick = 0L
        timerHandle = scheduler.runPlayerTimer(player.uniqueId, timerPeriod, timerPeriod) {
            if (!player.isOnline || engine.viewers.get(player.uniqueId) !== session) {
                timerHandle.cancel()
                viewerTimers.remove(player.uniqueId, timerHandle)
                return@runPlayerTimer
            }
            val intervals = engine.mainConfig.surfaceIntervalsTicks
            if (intervals !== lastIntervals) {
                lastIntervals = intervals
                val desiredPeriod = computeTimerPeriod()
                if (desiredPeriod != timerPeriod) {
                    timerHandle.cancel()
                    viewerTimers.remove(player.uniqueId, timerHandle)
                    startViewerTimer(player, session)
                    return@runPlayerTimer
                }
            }
            localTick += timerPeriod
            val surfaces = engine.registeredSurfaces()
            val hasDirty = session.hasDirty()
            if (!hasDirty) {
                var anyDue = false
                for (i in surfaces.indices) {
                    val interval = (intervals[surfaces[i].id] ?: 1).coerceAtLeast(1)
                    if (localTick % interval == 0L) {
                        anyDue = true
                        break
                    }
                }
                if (!anyDue) return@runPlayerTimer
            }
            capturePlayerSnapshot(player)
            engine.placeholders.refreshEntitySnapshots(session)
            papiHook?.refreshPlayer(player)
            refreshPermissionSnapshots(player)
            for (i in surfaces.indices) {
                val surface = surfaces[i]
                val interval = (intervals[surface.id] ?: 1).coerceAtLeast(1)
                val dirty = hasDirty && session.consumeDirty(surface.id)
                if (dirty || localTick % interval == 0L) {
                    try {
                        surface.tick(session)
                    } catch (err: Throwable) {
                        logger.log(java.util.logging.Level.WARNING, "Surface '${surface.id}' tick error", err)
                    }
                }
            }
        }
        viewerTimers.put(player.uniqueId, timerHandle)?.cancel()
        if (!player.isOnline || engine.viewers.get(player.uniqueId) !== session) {
            timerHandle.cancel()
            viewerTimers.remove(player.uniqueId, timerHandle)
        }
    }

    @EventHandler
    fun onQuit(event: PlayerQuitEvent) {
        val uuid = event.player.uniqueId
        viewerTimers.remove(uuid)?.cancel()
        playerSnapshots.remove(uuid)
        viewerPositions.remove(uuid)
        playerPings.remove(uuid)
        permissionSnapshots.remove(uuid)
        papiHook?.clear(uuid)
        luckPermsHook?.clear(uuid)
        engine.handleViewerQuit(uuid)
        packetBackend.evictUser(uuid)
    }

    private fun checkPermission(viewer: ViewerSession, perm: String): Boolean {
        val player = Bukkit.getPlayer(viewer.uuid) ?: return false
        if (Bukkit.isOwnedByCurrentRegion(player)) {
            val allowed = player.hasPermission(perm)
            if (perm in activePermissionNodes) {
                val map = permissionSnapshots.computeIfAbsent(viewer.uuid) { ConcurrentHashMap(4) }
                if (map[perm] != allowed) {
                    map[perm] = allowed
                }
            }
            return allowed
        }
        if (activePermissionNodes.size < MAX_ACTIVE_PERMISSION_NODES) {
            activePermissionNodes.add(perm)
        }
        return permissionSnapshots[viewer.uuid]?.get(perm) == true
    }

    private fun refreshPermissionSnapshots(player: Player) {
        if (activePermissionNodes.isEmpty()) return
        val map = permissionSnapshots.computeIfAbsent(player.uniqueId) {
            ConcurrentHashMap(maxOf(4, activePermissionNodes.size * 2))
        }
        for (perm in activePermissionNodes) {
            val allowed = player.hasPermission(perm)
            if (map[perm] != allowed) {
                map[perm] = allowed
            }
        }
    }

    private fun capturePlayerSnapshot(player: Player) {
        val uuid = player.uniqueId
        val ping = player.ping
        if (playerPings[uuid] != ping) {
            playerPings[uuid] = ping
        }
        val x = player.x
        val y = player.y
        val z = player.z
        val worldName = player.world.name
        if (engine.surface("hologram") != null) {
            val yawRad = Math.toRadians(player.yaw.toDouble())
            val pitchRad = Math.toRadians(player.pitch.toDouble())
            val cosPitch = kotlin.math.cos(pitchRad)
            val dirX = -cosPitch * kotlin.math.sin(yawRad)
            val dirY = -kotlin.math.sin(pitchRad)
            val dirZ = cosPitch * kotlin.math.cos(yawRad)
            val eyeY = y + player.eyeHeight
            val prevPos = viewerPositions[uuid]
            if (prevPos == null ||
                prevPos.world != worldName ||
                prevPos.x != x ||
                prevPos.y != y ||
                prevPos.z != z ||
                prevPos.eyeY != eyeY ||
                prevPos.dirX != dirX ||
                prevPos.dirY != dirY ||
                prevPos.dirZ != dirZ
            ) {
                viewerPositions[uuid] = HologramSurface.ViewerPosition(worldName, x, y, z, eyeY, dirX, dirY, dirZ)
            }
        }
        val entityId = player.entityId
        val sneaking = player.isSneaking
        val invisible = player.isInvisible
        val gameMode = player.gameMode.name
        val spectator = player.gameMode == GameMode.SPECTATOR
        val prev = playerSnapshots[uuid]
        if (prev != null &&
            prev.entityId == entityId &&
            prev.x == x &&
            prev.y == y &&
            prev.z == z &&
            prev.sneaking == sneaking &&
            prev.invisible == invisible &&
            prev.spectator == spectator &&
            prev.gameMode == gameMode &&
            prev.world == worldName
        ) {
            return
        }
        playerSnapshots[player.uniqueId] = TargetPlayerState(
            entityId = entityId,
            uuid = player.uniqueId,
            name = player.name,
            world = worldName,
            x = x,
            y = y,
            z = z,
            sneaking = sneaking,
            invisible = invisible,
            spectator = spectator,
            gameMode = gameMode,
        )
    }

    @EventHandler
    fun onWorldChange(event: PlayerChangedWorldEvent) {
        capturePlayerSnapshot(event.player)
        val session = engine.viewers.get(event.player.uniqueId) ?: return
        engine.reevaluateProfile(session)
        for (surface in engine.registeredSurfaces()) {
            session.markDirty(surface.id)
        }
    }

    @EventHandler
    fun onRespawn(event: PlayerRespawnEvent) {
        val player = event.player
        val uuid = player.uniqueId
        scheduler.runPlayer(uuid) {
            if (!player.isOnline) return@runPlayer
            capturePlayerSnapshot(player)
            engine.handleViewerRespawn(uuid)
        }
    }

    @EventHandler
    fun onPlayerInteract(event: PlayerInteractEvent) {
        val act = event.action
        val isClick = act == BukkitInteractAction.LEFT_CLICK_AIR ||
            act == BukkitInteractAction.LEFT_CLICK_BLOCK ||
            act == BukkitInteractAction.RIGHT_CLICK_AIR ||
            act == BukkitInteractAction.RIGHT_CLICK_BLOCK
        if (!isClick) return
        if (event.hand != null && event.hand != EquipmentSlot.HAND) return
        val holoSurface = engine.surface("hologram") as? HologramSurface ?: return
        capturePlayerSnapshot(event.player)
        holoSurface.handlePlayerClick(event.player.uniqueId)
    }

    private fun registerBuiltinActions() {
        engine.actions.register(object : Action {
            override val id: String = "message"
            override fun execute(viewer: ViewerSession, context: ActionContext) {
                val payload = context.arguments
                if (payload.isBlank()) return
                val component = engine.templates.compile(payload).render(RenderContext(viewer, engine.currentTick()))
                Bukkit.getPlayer(viewer.uuid)?.sendMessage(component)
            }
        })
        engine.actions.register(object : Action {
            override val id: String = "command"
            override fun execute(viewer: ViewerSession, context: ActionContext) {
                val payload = context.arguments.trim().removePrefix("/")
                if (payload.isBlank() || containsControlChars(payload)) return
                val cmd = replacePlayerPlaceholders(payload, sanitizeCommandArg(viewer.name))
                if (cmd.isBlank() || containsControlChars(cmd)) return
                scheduler.runGlobal {
                    Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd)
                }
            }
        })
        engine.actions.register(object : Action {
            override val id: String = "actionbar"
            override fun execute(viewer: ViewerSession, context: ActionContext) {
                val payload = context.arguments
                if (payload.isBlank()) return
                val component = engine.templates.compile(payload).render(RenderContext(viewer, engine.currentTick()))
                Bukkit.getPlayer(viewer.uuid)?.sendActionBar(component)
            }
        })
        engine.actions.register(object : Action {
            override val id: String = "sound"
            override fun execute(viewer: ViewerSession, context: ActionContext) {
                val parts = context.arguments.trim().split(SOUND_SPLIT_REGEX)
                val rawKey = parts.firstOrNull()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return
                val key = runCatching {
                    if (':' in rawKey) Key.key(rawKey) else Key.key("minecraft", rawKey)
                }.getOrNull() ?: return
                val volume = parts.getOrNull(1)?.toFloatOrNull()?.takeIf { it.isFinite() }?.coerceIn(0f, 10f) ?: 1.0f
                val pitch = parts.getOrNull(2)?.toFloatOrNull()?.takeIf { it.isFinite() }?.coerceIn(0.5f, 2.0f) ?: 1.0f
                Bukkit.getPlayer(viewer.uuid)?.playSound(Sound.sound(key, Sound.Source.MASTER, volume, pitch))
            }
        })
        engine.actions.register(object : Action {
            override val id: String = "player_command"
            override fun execute(viewer: ViewerSession, context: ActionContext) {
                val payload = context.arguments.trim().removePrefix("/")
                if (payload.isBlank() || containsControlChars(payload)) return
                val cmd = replacePlayerPlaceholders(payload, sanitizeCommandArg(viewer.name))
                if (cmd.isBlank() || containsControlChars(cmd)) return
                val player = Bukkit.getPlayer(viewer.uuid) ?: return
                if (Bukkit.isOwnedByCurrentRegion(player)) {
                    player.performCommand(cmd)
                } else {
                    scheduler.runPlayer(viewer.uuid) {
                        Bukkit.getPlayer(viewer.uuid)?.performCommand(cmd)
                    }
                }
            }
        })
    }

    private fun replacePlayerPlaceholders(input: String, playerName: String): String =
        input.replace("%player%", playerName)
            .replace("%player_name%", playerName)
            .replace("<ph:player_name>", playerName)

    private fun sanitizeCommandArg(raw: String): String =
        buildString(raw.length) {
            for (ch in raw) {
                if (ch > ' ' && ch != '\u007F') append(ch)
            }
        }

    private fun containsControlChars(raw: String): Boolean =
        raw.any { it == '\r' || it == '\n' || it == '\u0000' }

    private fun detectConflictingPlugins() {
        val suspects = listOf("TAB", "FancyHolograms", "DecentHolograms", "AnimatedScoreboard", "FeatherBoard")
        for (name in suspects) {
            if (server.pluginManager.isPluginEnabled(name)) {
                logger.warning("Detected '$name' enabled on this server. Disable overlapping features to avoid packet conflicts.")
            }
        }
    }

    private fun computeTimerPeriod(): Long {
        val surfaces = engine.registeredSurfaces()
        if (surfaces.isEmpty()) return 1L
        val intervals = engine.mainConfig.surfaceIntervalsTicks
        var g = 0L
        for (i in surfaces.indices) {
            val interval = (intervals[surfaces[i].id] ?: 1).coerceAtLeast(1).toLong()
            g = if (g == 0L) interval else gcd(g, interval)
            if (g == 1L) return 1L
        }
        return g.coerceAtLeast(1L)
    }

    private fun gcd(a: Long, b: Long): Long {
        var x = a
        var y = b
        while (y != 0L) {
            val t = x % y
            x = y
            y = t
        }
        return x
    }

    private companion object {
        const val BSTATS_PLUGIN_ID = 35807
        const val MAX_ACTIVE_PERMISSION_NODES = 256
        val SOUND_SPLIT_REGEX = Regex("\\s+")
    }
}
