package cc.fraio.placard.surface.nametag

import cc.fraio.placard.api.module.ModuleContext
import cc.fraio.placard.api.module.PlacardModule
import cc.fraio.placard.core.PlacardEngine
import java.util.UUID

class NametagModule(
    private val targetLookup: ((UUID) -> TargetPlayerState?)? = null,
) : PlacardModule {
    override val id: String = "nametag"

    private var engine: PlacardEngine? = null
    private var surface: NametagSurface? = null

    override fun enable(context: ModuleContext) {
        val placardEngine = context.placard as? PlacardEngine ?: return
        placardEngine.registerSurfaceConfigParser("nametag", NametagConfig::parse)
        val nametag = if (targetLookup != null) {
            NametagSurface(placardEngine, targetLookup)
        } else {
            NametagSurface(placardEngine)
        }
        engine = placardEngine
        surface = nametag
        placardEngine.packetBackend.registerListener(nametag)
        context.registerSurface(nametag)
    }

    override fun disable() {
        val currentEngine = engine
        val currentSurface = surface
        if (currentEngine != null && currentSurface != null) {
            currentSurface.cleanupAll()
            currentEngine.packetBackend.unregisterListener(currentSurface)
            currentEngine.unregisterSurface(id)
        }
        surface = null
        engine = null
    }

    override fun reload() {
        surface?.clearCaches()
    }
}
