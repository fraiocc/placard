package cc.fraio.placard.core

import cc.fraio.placard.api.Placard
import cc.fraio.placard.api.ReloadResult
import cc.fraio.placard.api.hologram.PopupSpec
import cc.fraio.placard.api.profile.Profile
import cc.fraio.placard.api.surface.Surface
import cc.fraio.placard.api.surface.SurfaceConfig
import cc.fraio.placard.api.viewer.ViewerCapabilities
import cc.fraio.placard.core.action.ActionRegistryImpl
import cc.fraio.placard.core.condition.ConditionRegistryImpl
import cc.fraio.placard.core.config.ConfigLoader
import cc.fraio.placard.core.config.MainConfig
import cc.fraio.placard.core.hologram.HologramRegistryImpl
import cc.fraio.placard.core.module.ModuleManagerImpl
import cc.fraio.placard.core.packet.PacketBackend
import cc.fraio.placard.core.placeholder.PlaceholderRegistryImpl
import cc.fraio.placard.core.profile.ProfileRegistryImpl
import cc.fraio.placard.core.profile.SimpleProfile
import cc.fraio.placard.core.scheduler.Scheduler
import cc.fraio.placard.core.storage.HologramStorage
import cc.fraio.placard.core.storage.PlayerSettings
import cc.fraio.placard.core.storage.PlayerStorage
import cc.fraio.placard.core.text.AnimationRegistryImpl
import cc.fraio.placard.core.text.IconRegistryImpl
import cc.fraio.placard.core.text.SkinLookupBackend
import cc.fraio.placard.core.text.SkinResolver
import cc.fraio.placard.core.text.TemplateEngine
import cc.fraio.placard.core.viewer.ViewerRegistryImpl
import cc.fraio.placard.core.viewer.ViewerSessionImpl
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.logging.Level
import java.util.logging.Logger

class PlacardEngine(
    val dataDir: Path,
    val logger: Logger,
    val scheduler: Scheduler,
    val packetBackend: PacketBackend,
    val playerStorage: PlayerStorage,
    hologramStorageFactory: (ConditionRegistryImpl) -> HologramStorage,
    skinLookupBackend: SkinLookupBackend?,
    permissionChecker: (cc.fraio.placard.api.viewer.ViewerSession, String) -> Boolean,
    worldResolver: (cc.fraio.placard.api.viewer.ViewerSession) -> String?,
) : Placard {
    constructor(
        dataDir: Path,
        logger: Logger,
        scheduler: Scheduler,
        packetBackend: PacketBackend,
        playerStorage: PlayerStorage,
        hologramStorage: HologramStorage,
        skinLookupBackend: SkinLookupBackend?,
        permissionChecker: (cc.fraio.placard.api.viewer.ViewerSession, String) -> Boolean,
        worldResolver: (cc.fraio.placard.api.viewer.ViewerSession) -> String?,
    ) : this(
        dataDir = dataDir,
        logger = logger,
        scheduler = scheduler,
        packetBackend = packetBackend,
        playerStorage = playerStorage,
        hologramStorageFactory = { hologramStorage },
        skinLookupBackend = skinLookupBackend,
        permissionChecker = permissionChecker,
        worldResolver = worldResolver,
    )

    override val icons = IconRegistryImpl(logger)
    override val animations = AnimationRegistryImpl()
    override val placeholders = PlaceholderRegistryImpl()
    override val conditions = ConditionRegistryImpl(placeholders, permissionChecker, worldResolver)
    override val actions = ActionRegistryImpl()
    override val profiles = ProfileRegistryImpl()
    override val holograms = HologramRegistryImpl()
    override val viewers = ViewerRegistryImpl()

    val hologramStorage: HologramStorage = hologramStorageFactory(conditions)
    val skinResolver = SkinResolver(scheduler, skinLookupBackend)
    override val templates = TemplateEngine(icons, animations, placeholders, conditions, skinResolver, viewers::get, viewers::all)

    private val surfaces = ConcurrentHashMap<String, Surface>()
    @Volatile
    private var surfaceSnapshot: List<Surface> = emptyList()
    private val pendingJoins = ConcurrentHashMap<UUID, ViewerSessionImpl>()
    private val surfaceConfigParsers = ConcurrentHashMap<String, (org.spongepowered.configurate.ConfigurationNode) -> SurfaceConfig?>()
    private val configLoader = ConfigLoader(dataDir, logger)
    private val tickCounter = AtomicLong(0L)

    @Volatile
    var mainConfig: MainConfig = MainConfig()
        private set

    @Volatile
    var debugEnabled: Boolean = false

    @Volatile
    var messages: Map<String, String> = emptyMap()
        private set

    override val modules = ModuleManagerImpl(this, logger) { surface ->
        surfaces[surface.id] = surface
        surfaceSnapshot = surfaces.values.toList()
    }

    override fun currentTick(): Long = tickCounter.get()

    fun createProfile(id: String): Boolean {
        if (!configLoader.createProfile(id, mainConfig.useNewConfigSystem)) return false
        reload()
        return true
    }

    fun deleteProfile(id: String): Boolean {
        if (!configLoader.deleteProfile(id)) return false
        reload()
        return true
    }

    override fun setProfileOverride(viewer: UUID, profileId: String?, persist: Boolean): Boolean {
        val session = viewers.get(viewer) ?: return false
        if (profileId != null && profiles.get(profileId) == null) return false
        session.profileOverride = profileId
        if (persist) {
            session.persistedProfileOverride = profileId
            if (session.settingsLoaded) {
                savePlayerSettingsAsync(session)
            }
        }
        scheduler.runPlayer(viewer) {
            if (viewers.get(viewer) === session) {
                reevaluateProfile(session)
            }
        }
        return true
    }

    override fun setSurfaceEnabled(viewer: UUID, surfaceId: String, enabled: Boolean, persist: Boolean): Boolean {
        val session = viewers.get(viewer) ?: return false
        session.setSurfaceEnabled(surfaceId, enabled, persist = persist)
        session.markDirty(surfaceId)
        if (persist && session.settingsLoaded) {
            savePlayerSettingsAsync(session)
        }
        return true
    }

    private fun savePlayerSettingsAsync(session: ViewerSessionImpl) {
        playerStorage.save(
            PlayerSettings(
                uuid = session.uuid,
                profileOverride = session.persistedProfileOverride,
                disabledSurfaces = session.persistedDisabledSurfacesSnapshot(),
            ),
        ).exceptionally { err ->
            logger.log(Level.WARNING, "Failed to save player settings for ${session.uuid}", err)
            null
        }
    }

    override fun refreshViewer(viewer: UUID) {
        val session = viewers.get(viewer) ?: return
        scheduler.runPlayer(viewer) {
            if (viewers.get(viewer) !== session) return@runPlayer
            reevaluateProfile(session, force = true)
            for (surface in surfaceSnapshot) {
                session.markDirty(surface.id)
            }
        }
    }

    fun incrementTick(): Long = tickCounter.incrementAndGet()

    fun registeredSurfaces(): List<Surface> = surfaceSnapshot

    fun surface(id: String): Surface? = surfaces[id]

    fun unregisterSurface(id: String) {
        if (surfaces.remove(id) != null) {
            surfaceSnapshot = surfaces.values.toList()
        }
    }

    fun loadMainConfig(): MainConfig {
        val loaded = configLoader.loadMainConfig()
        mainConfig = loaded
        debugEnabled = loaded.debug
        return loaded
    }

    fun registerSurfaceConfigParser(
        surfaceId: String,
        parser: (org.spongepowered.configurate.ConfigurationNode) -> SurfaceConfig?,
    ) {
        surfaceConfigParsers[surfaceId] = parser
    }

    fun unregisterSurfaceConfigParser(surfaceId: String) {
        surfaceConfigParsers.remove(surfaceId)
    }

    private val reloadLock = Any()

    override fun reload(): ReloadResult = synchronized(reloadLock) {
        val start = System.nanoTime()
        val (loaded, errors) = configLoader.loadAll()
        if (loaded == null) {
            return@synchronized ReloadResult.Failure(errors)
        }

        val nextProfiles = loaded.profiles.map { p ->
            val parsedSurfaces = mutableMapOf<String, SurfaceConfig>()
            for ((surfaceId, parser) in surfaceConfigParsers) {
                val node = p.rawNode.node(surfaceId)
                if (!node.virtual()) {
                    runCatching { parser(node) }
                        .onFailure { err ->
                            logger.log(Level.WARNING, "Failed to parse '$surfaceId' in profile '${p.id}'", err)
                        }
                        .getOrNull()
                        ?.let { parsedSurfaces[surfaceId] = it }
                }
            }
            SimpleProfile(
                id = p.id,
                priority = p.priority,
                condition = conditions.parse(p.conditionExpression),
                surfaces = parsedSurfaces,
            )
        }

        mainConfig = loaded.main
        debugEnabled = loaded.main.debug
        messages = loaded.messages
        templates.legacyAmpersandSupport = loaded.main.legacyAmpersandSupport
        templates.headLoadingFallback = loaded.main.headLoadingFallback
        templates.clearCache()
        placeholders.clearActiveEntityKeys()

        icons.replaceAll(loaded.icons)
        animations.replaceAll(loaded.animations)
        profiles.replaceAll(nextProfiles)

        hologramStorage.loadAll()
            .thenAccept { loadedHolograms ->
                holograms.replaceConfigHolograms(loadedHolograms)
                for (viewer in viewers.all()) {
                    viewer.markDirty("hologram")
                }
            }
            .exceptionally { err ->
                logger.log(Level.WARNING, "Failed to load holograms", err)
                null
            }

        modules.reloadAll()

        for (viewer in viewers.all()) {
            scheduler.runPlayer(viewer.uuid) {
                if (viewers.get(viewer.uuid) === viewer) {
                    reevaluateProfile(viewer, force = true)
                }
            }
        }

        val elapsedMs = (System.nanoTime() - start) / 1_000_000L
        ReloadResult.Success(elapsedMs)
    }

    fun handleViewerJoin(
        uuid: UUID,
        name: String,
        capabilities: ViewerCapabilities,
        onReady: (ViewerSessionImpl) -> Unit = {},
    ): ViewerSessionImpl {
        val session = ViewerSessionImpl(uuid, name, capabilities)
        pendingJoins[uuid] = session

        playerStorage.load(uuid)
            .exceptionally { err ->
                logger.log(Level.WARNING, "Failed to load player settings for $uuid", err)
                PlayerSettings(uuid)
            }
            .thenAccept { settings ->
                scheduler.runPlayer(uuid) {
                    if (!pendingJoins.remove(uuid, session)) return@runPlayer
                    if (session.profileOverride == null) {
                        session.profileOverride = settings.profileOverride
                    }
                    if (session.persistedProfileOverride == null) {
                        session.persistedProfileOverride = settings.profileOverride
                    }
                    val currentDisabled = session.disabledSurfacesSnapshot()
                    for (surfaceId in settings.disabledSurfaces) {
                        if (surfaceId !in currentDisabled) {
                            session.setSurfaceEnabled(surfaceId, false, persist = true)
                        }
                    }
                    session.settingsLoaded = true
                    viewers.add(session)
                    for (surface in surfaceSnapshot) {
                        runCatching { surface.onViewerJoin(session) }.onFailure { err ->
                            logger.log(Level.WARNING, "Surface '${surface.id}' join error for ${session.uuid}", err)
                        }
                    }
                    reevaluateProfile(session)
                    onReady(session)
                }
            }
        return session
    }

    fun handleViewerQuit(uuid: UUID): CompletableFuture<Void> {
        pendingJoins.remove(uuid)
        val session = viewers.remove(uuid) ?: return CompletableFuture.completedFuture(null)
        for (surface in surfaceSnapshot) {
            runCatching { surface.onViewerQuit(session) }.onFailure { err ->
                logger.log(Level.WARNING, "Surface '${surface.id}' quit error for $uuid", err)
            }
        }
        val tracked = session.drainTrackedEntities()
        if (tracked.isNotEmpty()) {
            packetBackend.entities.destroy(uuid, tracked)
        }
        placeholders.clearViewer(uuid)
        templates.evictViewer(uuid)
        if (!session.settingsLoaded) {
            return CompletableFuture.completedFuture(null)
        }
        return playerStorage.save(
            PlayerSettings(
                uuid = uuid,
                profileOverride = session.persistedProfileOverride,
                disabledSurfaces = session.persistedDisabledSurfacesSnapshot(),
            ),
        )
    }

    fun handleViewerRespawn(uuid: UUID) {
        val session = viewers.get(uuid) ?: return
        for (surface in surfaceSnapshot) {
            runCatching { surface.onViewerRespawn(session) }.onFailure { err ->
                logger.log(Level.WARNING, "Surface '${surface.id}' respawn error for $uuid", err)
            }
        }
    }

    fun reevaluateProfile(viewer: ViewerSessionImpl, force: Boolean = false) {
        val next: Profile? = profiles.selectFor(viewer, viewer.profileOverride)
        if (force || viewer.activeProfile !== next) {
            viewer.activeProfile = next
            for (surface in surfaceSnapshot) {
                runCatching { surface.onProfileChange(viewer, next) }.onFailure { err ->
                    logger.log(Level.WARNING, "Surface '${surface.id}' profile change error for ${viewer.uuid}", err)
                }
            }
        }
    }

    @Volatile
    var popupHandler: ((PopupSpec) -> Unit)? = null

    override fun spawnPopup(spec: PopupSpec) {
        popupHandler?.invoke(spec)
    }

    fun shutdown() {
        pendingJoins.clear()
        for (viewer in viewers.all()) {
            val session = viewers.remove(viewer.uuid) ?: continue
            for (surface in surfaceSnapshot) {
                runCatching { surface.onViewerQuit(session) }.onFailure { err ->
                    logger.log(Level.WARNING, "Surface '${surface.id}' shutdown quit error for ${viewer.uuid}", err)
                }
            }
            val tracked = session.drainTrackedEntities()
            if (tracked.isNotEmpty()) {
                packetBackend.entities.destroy(viewer.uuid, tracked)
            }
            placeholders.clearViewer(viewer.uuid)
            templates.evictViewer(viewer.uuid)
            if (!session.settingsLoaded) continue
            runCatching {
                playerStorage.saveSync(
                    PlayerSettings(
                        uuid = viewer.uuid,
                        profileOverride = session.persistedProfileOverride,
                        disabledSurfaces = session.persistedDisabledSurfacesSnapshot(),
                    ),
                )
            }.onFailure { err ->
                logger.log(Level.WARNING, "Failed to save player settings for ${viewer.uuid} on shutdown", err)
            }
        }
        modules.disableAll()
        templates.clearCache()
        placeholders.clearActiveEntityKeys()
        playerStorage.close()
    }
}
