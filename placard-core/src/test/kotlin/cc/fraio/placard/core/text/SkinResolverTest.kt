package cc.fraio.placard.core.text

import cc.fraio.placard.core.scheduler.ScheduledTask
import cc.fraio.placard.core.scheduler.Scheduler
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.util.UUID

class SkinResolverTest {
    private val immediateScheduler = object : Scheduler {
        override fun runPlayer(uuid: UUID, task: () -> Unit) = task()
        override fun runGlobal(task: () -> Unit) = task()
        override fun runAt(world: String, x: Double, y: Double, z: Double, task: () -> Unit) = task()
        override fun runAsync(task: () -> Unit) = task()
        override fun runPlayerTimer(uuid: UUID, delayTicks: Long, periodTicks: Long, task: () -> Unit): ScheduledTask = noopTask
        override fun runGlobalTimer(delayTicks: Long, periodTicks: Long, task: () -> Unit): ScheduledTask = noopTask
        private val noopTask = object : ScheduledTask {
            override fun cancel() {}
            override val isCancelled: Boolean = false
        }
    }

    @Test
    fun `negative cache prevents repeated lookups until ttl expires`() {
        var now = 1_000L
        var calls = 0
        val backend = object : SkinLookupBackend {
            override fun lookupByName(name: String): SkinProfile? {
                calls++
                return null
            }

            override fun lookupByUuid(uuid: UUID): SkinProfile? = null
        }

        val resolver = SkinResolver(
            scheduler = immediateScheduler,
            lookupBackend = backend,
            negativeCacheTtlMillis = 60_000L,
            clockMillis = { now },
        )

        assertNull(resolver.resolveOrSchedule("missing_player"))
        assertNull(resolver.resolveOrSchedule("missing_player"))
        assertEquals(1, calls)

        now += 61_000L
        assertNull(resolver.resolveOrSchedule("missing_player"))
        assertEquals(2, calls)
    }

    @Test
    fun `backend exceptions populate negative cache`() {
        var calls = 0
        val backend = object : SkinLookupBackend {
            override fun lookupByName(name: String): SkinProfile? {
                calls++
                error("simulated network error")
            }

            override fun lookupByUuid(uuid: UUID): SkinProfile? = null
        }

        val resolver = SkinResolver(
            scheduler = immediateScheduler,
            lookupBackend = backend,
            negativeCacheTtlMillis = 60_000L,
            clockMillis = { 1_000L },
        )

        assertNull(resolver.resolveOrSchedule("flaky_player"))
        assertNull(resolver.resolveOrSchedule("flaky_player"))
        assertEquals(1, calls)
    }
}
