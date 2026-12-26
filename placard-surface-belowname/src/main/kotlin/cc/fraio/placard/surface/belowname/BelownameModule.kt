package cc.fraio.placard.surface.belowname

import cc.fraio.placard.api.module.ModuleContext
import cc.fraio.placard.api.module.PlacardModule
import cc.fraio.placard.core.PlacardEngine

class BelownameModule : PlacardModule {
    override val id: String = "belowname"

    private var engine: PlacardEngine? = null
    private var surface: BelownameSurface? = null

    override fun enable(context: ModuleContext) {
        val placardEngine = context.placard as? PlacardEngine ?: return
        placardEngine.registerSurfaceConfigParser("belowname") { node ->
            BelownameConfig.parse(node, placardEngine.conditions)
        }
        val bn = BelownameSurface(placardEngine)
        engine = placardEngine
        surface = bn
        placardEngine.packetBackend.registerListener(bn)
        context.registerSurface(bn)
    }

    override fun disable() {
        val currentEngine = engine
        val currentSurface = surface
        surface = null
        engine = null
        if (currentEngine != null && currentSurface != null) {
            currentEngine.packetBackend.unregisterListener(currentSurface)
            currentEngine.unregisterSurface(id)
            currentEngine.unregisterSurfaceConfigParser(id)
            currentSurface.cleanupAll()
        }
    }

    override fun reload() {
        surface?.clearCaches()
    }
}
