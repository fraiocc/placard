package cc.fraio.placard.core.scheduler

import java.util.UUID

interface ScheduledTask {
    fun cancel()
    val isCancelled: Boolean
}

interface Scheduler {
    fun runPlayer(uuid: UUID, task: () -> Unit)
    fun runGlobal(task: () -> Unit)
    fun runAt(world: String, x: Double, y: Double, z: Double, task: () -> Unit)
    fun runAsync(task: () -> Unit)
    fun runPlayerTimer(uuid: UUID, delayTicks: Long, periodTicks: Long, task: () -> Unit): ScheduledTask
    fun runGlobalTimer(delayTicks: Long, periodTicks: Long, task: () -> Unit): ScheduledTask
}
