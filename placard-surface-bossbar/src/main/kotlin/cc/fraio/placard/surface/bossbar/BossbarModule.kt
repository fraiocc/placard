package cc.fraio.placard.surface.bossbar

import cc.fraio.placard.api.module.ModuleContext
import cc.fraio.placard.api.module.PlacardModule
import cc.fraio.placard.core.PlacardEngine

class BossbarModule : PlacardModule {
    override val id: String = "bossbar"

    private var engine: PlacardEngine? = null

    override fun enable(context: ModuleContext) {
        val placardEngine = context.placard as? PlacardEngine ?: return
        placardEngine.registerSurfaceConfigParser("bossbar") { node ->
            BossbarConfig.parse(node, placardEngine.conditions)
        }
        engine = placardEngine
        context.registerSurface(BossbarSurface(placardEngine))
    }

    override fun disable() {
        engine?.unregisterSurface(id)
        engine = null
    }

    override fun reload() {}
}
