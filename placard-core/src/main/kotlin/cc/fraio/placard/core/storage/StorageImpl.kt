package cc.fraio.placard.core.storage

import cc.fraio.placard.api.hologram.HologramDefinition
import cc.fraio.placard.api.hologram.HologramLocation
import cc.fraio.placard.api.hologram.HologramPage
import cc.fraio.placard.api.hologram.HologramSource
import cc.fraio.placard.api.hologram.HologramStyle
import cc.fraio.placard.core.condition.ConditionRegistryImpl
import cc.fraio.placard.core.scheduler.Scheduler
import org.spongepowered.configurate.yaml.NodeStyle
import org.spongepowered.configurate.yaml.YamlConfigurationLoader
import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import java.sql.DriverManager
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.logging.Level
import java.util.logging.Logger

class YamlHologramStorage(
    private val hologramsDir: Path,
    private val scheduler: Scheduler,
    private val conditions: ConditionRegistryImpl,
    private val logger: Logger = Logger.getLogger("Placard"),
) : HologramStorage {

    override fun loadAll(): CompletableFuture<List<HologramDefinition>> {
        val future = CompletableFuture<List<HologramDefinition>>()
        scheduler.runAsync {
            runCatching {
                Files.createDirectories(hologramsDir)
                val files = Files.list(hologramsDir).use { stream ->
                    stream.filter { Files.isRegularFile(it) && (it.toString().endsWith(".yml") || it.toString().endsWith(".yaml")) }
                        .sorted()
                        .toList()
                }
                files.mapNotNull { file ->
                    runCatching { loadFile(file) }
                        .onFailure { err ->
                            logger.log(Level.WARNING, "Failed to load hologram file ${file.fileName}", err)
                        }
                        .getOrNull()
                }
            }.onSuccess(future::complete).onFailure(future::completeExceptionally)
        }
        return future
    }

    override fun save(definition: HologramDefinition): CompletableFuture<Void> {
        val future = CompletableFuture<Void>()
        scheduler.runAsync {
            runCatching {
                Files.createDirectories(hologramsDir)
                val file = resolveHologramFile(definition.id)
                val loader = YamlConfigurationLoader.builder().path(file).nodeStyle(NodeStyle.BLOCK).build()
                val root = loader.createNode()
                root.node("id").set(definition.id)
                root.node("view-distance").set(definition.viewDistance)
                definition.conditionExpression?.let { root.node("condition").set(it) }
                definition.location?.let { loc ->
                    val locNode = root.node("location")
                    locNode.node("world").set(loc.world)
                    locNode.node("x").set(loc.x)
                    locNode.node("y").set(loc.y)
                    locNode.node("z").set(loc.z)
                    locNode.node("yaw").set(loc.yaw)
                    locNode.node("pitch").set(loc.pitch)
                }
                root.node("lines").setList(String::class.java, definition.lines)
                if (definition.pages.isNotEmpty()) {
                    val pagesNode = root.node("pages")
                    for (page in definition.pages) {
                        val entry = pagesNode.appendListNode()
                        entry.node("lines").setList(String::class.java, page.lines)
                        if (page.clickActions.isNotEmpty()) {
                            entry.node("click-actions").setList(String::class.java, page.clickActions)
                        }
                    }
                }
                if (definition.clickActions.isNotEmpty()) {
                    root.node("click-actions").setList(String::class.java, definition.clickActions)
                }
                if (definition.clickDistance != 6.0) {
                    root.node("click-distance").set(definition.clickDistance)
                }
                if (definition.hoverActions.isNotEmpty()) {
                    root.node("hover-actions").setList(String::class.java, definition.hoverActions)
                }
                if (definition.hoverLines.isNotEmpty()) {
                    root.node("hover-lines").setList(String::class.java, definition.hoverLines)
                }
                if (definition.hoverScale != 1.0f) {
                    root.node("hover-scale").set(definition.hoverScale)
                }
                if (definition.hoverDistance != 6.0) {
                    root.node("hover-distance").set(definition.hoverDistance)
                }
                val s = definition.style
                val styleNode = root.node("style")
                styleNode.node("billboard").set(s.billboard)
                styleNode.node("alignment").set(s.alignment)
                styleNode.node("scale", "x").set(s.scaleX)
                styleNode.node("scale", "y").set(s.scaleY)
                styleNode.node("scale", "z").set(s.scaleZ)
                styleNode.node("translation", "x").set(s.translationX)
                styleNode.node("translation", "y").set(s.translationY)
                styleNode.node("translation", "z").set(s.translationZ)
                styleNode.node("background-color").set(s.backgroundColor)
                styleNode.node("text-opacity").set(s.textOpacity)
                styleNode.node("line-width").set(s.lineWidth)
                styleNode.node("shadow").set(s.shadow)
                styleNode.node("see-through").set(s.seeThrough)
                styleNode.node("default-background").set(s.defaultBackground)
                loader.save(root)
            }.onSuccess { future.complete(null) }.onFailure(future::completeExceptionally)
        }
        return future
    }

    override fun delete(id: String): CompletableFuture<Boolean> {
        val future = CompletableFuture<Boolean>()
        scheduler.runAsync {
            runCatching {
                val deletedYml = Files.deleteIfExists(resolveHologramFile(id, "yml"))
                val deletedYaml = Files.deleteIfExists(resolveHologramFile(id, "yaml"))
                deletedYml || deletedYaml
            }.onSuccess(future::complete).onFailure(future::completeExceptionally)
        }
        return future
    }

    private fun resolveHologramFile(id: String, ext: String = "yml"): Path {
        require(id.isNotBlank() && !id.contains('/') && !id.contains('\\') && !id.contains("..")) {
            "Invalid hologram id: $id"
        }
        val base = hologramsDir.toAbsolutePath().normalize()
        val resolved = base.resolve("$id.$ext").normalize()
        require(resolved.startsWith(base)) { "Hologram path escapes storage directory: $id" }
        return resolved
    }

    private fun loadFile(file: Path): HologramDefinition? {
        val loader = YamlConfigurationLoader.builder().path(file).build()
        val root = loader.load()
        val id = root.node("id").getString(file.fileName.toString().substringBeforeLast('.')) ?: return null
        val locNode = root.node("location")
        val location = if (!locNode.virtual()) {
            val x = locNode.node("x").getDouble(0.0)
            val y = locNode.node("y").getDouble(64.0)
            val z = locNode.node("z").getDouble(0.0)
            val yaw = locNode.node("yaw").getFloat(0f)
            val pitch = locNode.node("pitch").getFloat(0f)
            if (x.isFinite() && y.isFinite() && z.isFinite()) {
                HologramLocation(
                    world = locNode.node("world").getString("world") ?: "world",
                    x = x,
                    y = y,
                    z = z,
                    yaw = if (yaw.isFinite()) yaw else 0f,
                    pitch = if (pitch.isFinite()) pitch else 0f,
                )
            } else {
                logger.warning("Skipping non-finite location for hologram '$id'")
                null
            }
        } else {
            null
        }
        val lines = root.node("lines").getList(String::class.java, emptyList()) ?: emptyList()
        val pages = if (!root.node("pages").virtual()) {
            root.node("pages").childrenList().mapNotNull { pageNode ->
                if (pageNode.isList) {
                    val pageLines = pageNode.getList(String::class.java, emptyList()) ?: emptyList()
                    HologramPage(pageLines)
                } else {
                    val pageLines = pageNode.node("lines").getList(String::class.java, emptyList()) ?: emptyList()
                    val pageActions = pageNode.node("click-actions").getList(String::class.java, emptyList()) ?: emptyList()
                    HologramPage(pageLines, pageActions)
                }
            }
        } else {
            emptyList()
        }
        val clickActions = root.node("click-actions").getList(String::class.java, emptyList()) ?: emptyList()
        val rawClickDist = root.node("click-distance").getDouble(6.0)
        val clickDistance = if (rawClickDist.isFinite()) rawClickDist.coerceIn(0.5, 32.0) else 6.0
        val hoverActions = root.node("hover-actions").getList(String::class.java, emptyList()) ?: emptyList()
        val hoverLines = root.node("hover-lines").getList(String::class.java, emptyList()) ?: emptyList()
        val hoverScale = finiteFloat(root.node("hover-scale").getFloat(1.0f), 1.0f).coerceIn(0.1f, 8.0f)
        val rawHoverDist = root.node("hover-distance").getDouble(6.0)
        val hoverDistance = if (rawHoverDist.isFinite()) rawHoverDist.coerceIn(0.5, 32.0) else 6.0
        val rawViewDist = root.node("view-distance").getDouble(48.0)
        val viewDistance = if (rawViewDist.isFinite()) rawViewDist.coerceIn(1.0, 256.0) else 48.0
        val condStr = root.node("condition").string
        val condition = condStr?.let { conditions.parse(it) }
        val styleNode = root.node("style")
        val style = if (!styleNode.virtual()) {
            HologramStyle(
                billboard = styleNode.node("billboard").getString("CENTER") ?: "CENTER",
                alignment = styleNode.node("alignment").getString("CENTER") ?: "CENTER",
                scaleX = finiteFloat(styleNode.node("scale", "x").getFloat(1f), 1f).coerceIn(0.05f, 64f),
                scaleY = finiteFloat(styleNode.node("scale", "y").getFloat(1f), 1f).coerceIn(0.05f, 64f),
                scaleZ = finiteFloat(styleNode.node("scale", "z").getFloat(1f), 1f).coerceIn(0.05f, 64f),
                translationX = finiteFloat(styleNode.node("translation", "x").getFloat(0f), 0f).coerceIn(-64f, 64f),
                translationY = finiteFloat(styleNode.node("translation", "y").getFloat(0f), 0f).coerceIn(-64f, 64f),
                translationZ = finiteFloat(styleNode.node("translation", "z").getFloat(0f), 0f).coerceIn(-64f, 64f),
                backgroundColor = styleNode.node("background-color").getInt(0x40000000),
                textOpacity = styleNode.node("text-opacity").getInt(255).coerceIn(0, 255),
                lineWidth = styleNode.node("line-width").getInt(200).coerceIn(1, 2000),
                shadow = styleNode.node("shadow").getBoolean(false),
                seeThrough = styleNode.node("see-through").getBoolean(false),
                defaultBackground = styleNode.node("default-background").getBoolean(false),
            )
        } else {
            HologramStyle()
        }
        return HologramDefinition(
            id = id,
            source = HologramSource.CONFIG,
            location = location,
            lines = lines,
            viewDistance = viewDistance,
            condition = condition,
            conditionExpression = condStr,
            style = style,
            clickActions = clickActions,
            clickDistance = clickDistance,
            hoverActions = hoverActions,
            hoverLines = hoverLines,
            hoverScale = hoverScale,
            hoverDistance = hoverDistance,
            pages = pages,
        )
    }

    private fun finiteFloat(value: Float, fallback: Float): Float =
        if (value.isFinite()) value else fallback
}

class SqlitePlayerStorage(
    dbPath: Path,
    private val scheduler: Scheduler,
) : PlayerStorage {
    private val connection: Connection
    private val selectStmt: java.sql.PreparedStatement
    private val upsertStmt: java.sql.PreparedStatement
    private val deleteStmt: java.sql.PreparedStatement

    init {
        dbPath.parent?.let(Files::createDirectories)
        connection = DriverManager.getConnection("jdbc:sqlite:${dbPath.toAbsolutePath()}")
        connection.createStatement().use { stmt ->
            stmt.execute("PRAGMA journal_mode=WAL")
            stmt.execute("PRAGMA synchronous=NORMAL")
            stmt.execute("PRAGMA busy_timeout=5000")
            stmt.executeUpdate(
                """
                CREATE TABLE IF NOT EXISTS player_settings (
                    uuid TEXT PRIMARY KEY,
                    profile_override TEXT,
                    disabled_surfaces TEXT NOT NULL DEFAULT ''
                )
                """.trimIndent(),
            )
        }
        selectStmt = connection.prepareStatement(
            "SELECT profile_override, disabled_surfaces FROM player_settings WHERE uuid = ?",
        )
        upsertStmt = connection.prepareStatement(
            """
            INSERT INTO player_settings (uuid, profile_override, disabled_surfaces)
            VALUES (?, ?, ?)
            ON CONFLICT(uuid) DO UPDATE SET
                profile_override = excluded.profile_override,
                disabled_surfaces = excluded.disabled_surfaces
            """.trimIndent(),
        )
        deleteStmt = connection.prepareStatement("DELETE FROM player_settings WHERE uuid = ?")
    }

    override fun load(uuid: UUID): CompletableFuture<PlayerSettings> {
        val future = CompletableFuture<PlayerSettings>()
        scheduler.runAsync {
            runCatching {
                synchronized(connection) {
                    if (connection.isClosed) return@runCatching PlayerSettings(uuid)
                    selectStmt.setString(1, uuid.toString())
                    selectStmt.executeQuery().use { rs ->
                        if (!rs.next()) {
                            PlayerSettings(uuid)
                        } else {
                            val override = rs.getString("profile_override")
                            val disabledRaw = rs.getString("disabled_surfaces")
                            val disabled = if (disabledRaw.isNullOrEmpty()) {
                                emptySet()
                            } else {
                                disabledRaw.split(',').filter { it.isNotBlank() }.toSet()
                            }
                            PlayerSettings(uuid, override, disabled)
                        }
                    }
                }
            }.onSuccess(future::complete).onFailure(future::completeExceptionally)
        }
        return future
    }

    override fun save(settings: PlayerSettings): CompletableFuture<Void> {
        val future = CompletableFuture<Void>()
        scheduler.runAsync {
            runCatching {
                saveSync(settings)
                null
            }.onSuccess { future.complete(null) }.onFailure(future::completeExceptionally)
        }
        return future
    }

    override fun saveSync(settings: PlayerSettings) {
        synchronized(connection) {
            if (connection.isClosed) return
            if (settings.profileOverride == null && settings.disabledSurfaces.isEmpty()) {
                deleteStmt.setString(1, settings.uuid.toString())
                deleteStmt.executeUpdate()
                return
            }
            upsertStmt.setString(1, settings.uuid.toString())
            upsertStmt.setString(2, settings.profileOverride)
            upsertStmt.setString(3, settings.disabledSurfaces.joinToString(","))
            upsertStmt.executeUpdate()
        }
    }

    override fun close() {
        synchronized(connection) {
            runCatching { selectStmt.close() }
            runCatching { upsertStmt.close() }
            runCatching { deleteStmt.close() }
            if (!connection.isClosed) connection.close()
        }
    }
}
