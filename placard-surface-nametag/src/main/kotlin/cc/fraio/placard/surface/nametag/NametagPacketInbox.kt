package cc.fraio.placard.surface.nametag

import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean

internal class NametagPacketInbox {
    sealed interface Event {
        class Spawn(val entityId: Int, val entityUuid: UUID) : Event
        class DestroyOne(val entityId: Int) : Event
        class DestroyMany(val entityIds: IntArray) : Event
        class Passengers(val vehicleId: Int, val passengerIds: IntArray) : Event
    }

    private val queue = ConcurrentLinkedQueue<Event>()
    private val drainScheduled = AtomicBoolean(false)
    private val knownLock = Any()
    private val knownIds = PrimitiveIntSet(8)

    fun isEmpty(): Boolean = queue.isEmpty()

    fun enqueueSpawn(entityId: Int, entityUuid: UUID) {
        synchronized(knownLock) {
            knownIds.add(entityId)
        }
        queue.offer(Event.Spawn(entityId, entityUuid))
    }

    fun enqueueDestroy(entityIds: IntArray): Boolean {
        if (entityIds.isEmpty()) return false
        var singleId = 0
        var matchCount = 0
        var matched: IntArray? = null
        synchronized(knownLock) {
            if (knownIds.isEmpty()) return false
            for (eid in entityIds) {
                if (!knownIds.remove(eid)) continue
                when (matchCount) {
                    0 -> singleId = eid
                    1 -> {
                        val arr = IntArray(4)
                        arr[0] = singleId
                        arr[1] = eid
                        matched = arr
                    }
                    else -> {
                        var arr = matched!!
                        if (matchCount == arr.size) {
                            arr = arr.copyOf(arr.size * 2)
                            matched = arr
                        }
                        arr[matchCount] = eid
                    }
                }
                matchCount++
            }
        }
        if (matchCount == 0) return false
        val event = if (matchCount == 1) {
            Event.DestroyOne(singleId)
        } else {
            Event.DestroyMany(matched!!.copyOf(matchCount))
        }
        queue.offer(event)
        return true
    }

    fun enqueuePassengers(vehicleId: Int, passengerIds: IntArray): Boolean {
        val known = synchronized(knownLock) { knownIds.contains(vehicleId) }
        if (!known) return false
        queue.offer(Event.Passengers(vehicleId, passengerIds.copyOf()))
        return true
    }

    fun forgetKnown(entityId: Int) {
        synchronized(knownLock) {
            knownIds.remove(entityId)
        }
    }

    fun clearPendingAndKnown() {
        synchronized(knownLock) {
            knownIds.clear()
        }
        while (queue.poll() != null) {
            // discard stale events
        }
        drainScheduled.set(false)
    }

    fun markDrainScheduled(): Boolean = drainScheduled.compareAndSet(false, true)

    inline fun drain(consumer: (Event) -> Unit) {
        while (true) {
            while (true) {
                val event = pollNext() ?: break
                consumer(event)
            }
            clearDrainScheduled()
            if (isEmpty() || !markDrainScheduled()) {
                return
            }
        }
    }

    internal fun pollNext(): Event? = queue.poll()

    internal fun clearDrainScheduled() {
        drainScheduled.set(false)
    }
}

internal class PrimitiveIntSet(initialCapacity: Int = 8) {
    private var table: IntArray
    private var size: Int = 0
    private var hasZero: Boolean = false

    init {
        var cap = initialCapacity.coerceAtLeast(8) - 1
        cap = cap or (cap ushr 1)
        cap = cap or (cap ushr 2)
        cap = cap or (cap ushr 4)
        cap = cap or (cap ushr 8)
        cap = cap or (cap ushr 16)
        table = IntArray(cap + 1)
    }

    fun isEmpty(): Boolean = size == 0 && !hasZero

    fun contains(key: Int): Boolean {
        if (key == 0) return hasZero
        if (size == 0) return false
        val mask = table.size - 1
        var idx = mix(key) and mask
        while (true) {
            val k = table[idx]
            if (k == 0) return false
            if (k == key) return true
            idx = (idx + 1) and mask
        }
    }

    fun add(key: Int): Boolean {
        if (key == 0) {
            if (hasZero) return false
            hasZero = true
            return true
        }
        if (size >= (table.size * 3) ushr 2) {
            rehash(table.size shl 1)
        }
        val mask = table.size - 1
        var idx = mix(key) and mask
        while (true) {
            val k = table[idx]
            if (k == 0) {
                table[idx] = key
                size++
                return true
            }
            if (k == key) return false
            idx = (idx + 1) and mask
        }
    }

    fun remove(key: Int): Boolean {
        if (key == 0) {
            if (!hasZero) return false
            hasZero = false
            return true
        }
        if (size == 0) return false
        val mask = table.size - 1
        var idx = mix(key) and mask
        while (true) {
            val k = table[idx]
            if (k == 0) return false
            if (k == key) {
                table[idx] = 0
                size--
                var hole = idx
                var curr = (hole + 1) and mask
                while (true) {
                    val moved = table[curr]
                    if (moved == 0) break
                    val desired = mix(moved) and mask
                    val distToCurr = (curr - desired) and mask
                    val distToHole = (hole - desired) and mask
                    if (distToHole < distToCurr) {
                        table[hole] = moved
                        table[curr] = 0
                        hole = curr
                    }
                    curr = (curr + 1) and mask
                }
                return true
            }
            idx = (idx + 1) and mask
        }
    }

    fun clear() {
        if (size > 0) {
            table.fill(0)
            size = 0
        }
        hasZero = false
    }

    private fun rehash(newCapacity: Int) {
        val old = table
        val next = IntArray(newCapacity)
        val mask = newCapacity - 1
        for (k in old) {
            if (k == 0) continue
            var idx = mix(k) and mask
            while (next[idx] != 0) {
                idx = (idx + 1) and mask
            }
            next[idx] = k
        }
        table = next
    }

    private companion object {
        fun mix(x: Int): Int {
            val h = x * -1640531527
            return h xor (h ushr 16)
        }
    }
}

internal val EMPTY_INT_ARRAY = IntArray(0)

internal fun containsEntityId(ids: IntArray, targetId: Int): Boolean {
    for (id in ids) {
        if (id == targetId) return true
    }
    return false
}

internal fun filterOutEntityId(ids: IntArray, excludeId: Int): IntArray {
    var count = 0
    for (id in ids) {
        if (id != excludeId) count++
    }
    if (count == ids.size) return ids
    if (count == 0) return EMPTY_INT_ARRAY
    val out = IntArray(count)
    var w = 0
    for (id in ids) {
        if (id != excludeId) out[w++] = id
    }
    return out
}

internal fun appendEntityId(base: IntArray?, extraId: Int): IntArray {
    if (base == null || base.isEmpty()) return intArrayOf(extraId)
    val out = IntArray(base.size + 1)
    base.copyInto(out)
    out[base.size] = extraId
    return out
}
