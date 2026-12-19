package cc.fraio.placard.surface.hologram

import cc.fraio.placard.api.module.ModuleContext
import cc.fraio.placard.api.module.PlacardModule
import cc.fraio.placard.core.PlacardEngine

import java.util.UUID

class HologramModule(
    private val locationProvider: (UUID) -> HologramSurface.ViewerPosition? = HologramSurface.defaultLocationProvider(),
) : PlacardModule {
    override val id: String = "hologram"

    private var engine: PlacardEngine? = null
    private var surface: HologramSurface? = null

    override fun enable(context: ModuleContext) {
        val placardEngine = context.placard as? PlacardEngine ?: return
        val holo = HologramSurface(placardEngine, locationProvider)
        engine = placardEngine
        surface = holo
        placardEngine.popupHandler = holo::spawnPopup
        placardEngine.packetBackend.registerListener(holo)
        context.registerSurface(holo)
    }

    override fun disable() {
        val currentEngine = engine
        val currentSurface = surface
        if (currentEngine != null && currentSurface != null) {
            currentEngine.popupHandler = null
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
