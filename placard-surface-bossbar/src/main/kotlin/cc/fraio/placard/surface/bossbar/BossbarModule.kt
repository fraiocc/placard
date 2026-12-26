package cc.fraio.placard.surface.bossbar

import cc.fraio.placard.api.module.ModuleContext
import cc.fraio.placard.api.module.PlacardModule
import cc.fraio.placard.core.PlacardEngine

class BossbarModule : PlacardModule {
    override val id: String = "bossbar"

    private var engine: PlacardEngine? = null
    private var surface: BossbarSurface? = null

    override fun enable(context: ModuleContext) {
        val placardEngine = context.placard as? PlacardEngine ?: return
        placardEngine.registerSurfaceConfigParser("bossbar") { node ->
            BossbarConfig.parse(node, placardEngine.conditions)
        }
        val bossbar = BossbarSurface(placardEngine)
        engine = placardEngine
        surface = bossbar
        context.registerSurface(bossbar)
    }

    override fun disable() {
        val currentEngine = engine
        val currentSurface = surface
        if (currentEngine != null && currentSurface != null) {
            currentEngine.unregisterSurface(id)
            currentSurface.cleanupAll()
        }
        surface = null
        engine = null
    }

    override fun reload() {
        surface?.clearCaches()
    }
}
