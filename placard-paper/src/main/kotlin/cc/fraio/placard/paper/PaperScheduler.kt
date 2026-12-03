package cc.fraio.placard.paper

import cc.fraio.placard.core.scheduler.ScheduledTask
import cc.fraio.placard.core.scheduler.Scheduler
import io.papermc.paper.threadedregions.scheduler.ScheduledTask as PaperScheduledTask
import org.bukkit.Bukkit
import org.bukkit.plugin.Plugin
import java.util.UUID
import kotlin.math.floor

class PaperScheduler(
    private val plugin: Plugin,
) : Scheduler {

    override fun runPlayer(uuid: UUID, task: () -> Unit) {
        if (!plugin.isEnabled) return
        val player = Bukkit.getPlayer(uuid) ?: return
        player.scheduler.run(plugin, { _ -> task() }, null)
    }

    override fun runGlobal(task: () -> Unit) {
        if (!plugin.isEnabled) return
        Bukkit.getGlobalRegionScheduler().run(plugin) { _ -> task() }
    }

    override fun runAt(world: String, x: Double, y: Double, z: Double, task: () -> Unit) {
        if (!plugin.isEnabled) return
        val bukkitWorld = Bukkit.getWorld(world) ?: return
        val chunkX = floor(x).toInt() shr 4
        val chunkZ = floor(z).toInt() shr 4
        Bukkit.getRegionScheduler().run(plugin, bukkitWorld, chunkX, chunkZ) { _ -> task() }
    }

    override fun runAsync(task: () -> Unit) {
        if (!plugin.isEnabled) return
        Bukkit.getAsyncScheduler().runNow(plugin) { _ -> task() }
    }

    override fun runPlayerTimer(uuid: UUID, delayTicks: Long, periodTicks: Long, task: () -> Unit): ScheduledTask {
        if (!plugin.isEnabled) return CancelledTask
        val player = Bukkit.getPlayer(uuid) ?: return CancelledTask
        val handle = player.scheduler.runAtFixedRate(
            plugin,
            { _ -> task() },
            null,
            delayTicks.coerceAtLeast(1L),
            periodTicks.coerceAtLeast(1L),
        ) ?: return CancelledTask
        return PaperTaskHandle(handle)
    }

    override fun runGlobalTimer(delayTicks: Long, periodTicks: Long, task: () -> Unit): ScheduledTask {
        if (!plugin.isEnabled) return CancelledTask
        val handle = Bukkit.getGlobalRegionScheduler().runAtFixedRate(
            plugin,
            { _ -> task() },
            delayTicks.coerceAtLeast(1L),
            periodTicks.coerceAtLeast(1L),
        )
        return PaperTaskHandle(handle)
    }

    fun shutdown() {
        Bukkit.getGlobalRegionScheduler().cancelTasks(plugin)
        Bukkit.getAsyncScheduler().cancelTasks(plugin)
    }

    private class PaperTaskHandle(private val delegate: PaperScheduledTask) : ScheduledTask {
        override fun cancel() {
            delegate.cancel()
        }

        override val isCancelled: Boolean
            get() = delegate.isCancelled
    }

    private object CancelledTask : ScheduledTask {
        override fun cancel() {}
        override val isCancelled: Boolean = true
    }
}
