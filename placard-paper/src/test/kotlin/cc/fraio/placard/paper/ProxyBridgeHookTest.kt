package cc.fraio.placard.paper

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream

class ProxyBridgeHookTest {
    @Test
    fun decodeSnapshotRoundTripsValidPayloadAndCachesPlaceholderValues() {
        val payload = encode(
            version = 1,
            serverName = "survival",
            networkOnline = 250,
            networkMax = 1000,
            counts = mapOf("Lobby" to 80, "Survival" to 170),
        )

        val snap = ProxyBridgeHook.decodeSnapshot(payload)
        assertNotNull(snap)
        assertEquals("survival", snap!!.serverName)
        assertEquals(250, snap.networkOnline)
        assertEquals(1000, snap.networkMax)
        assertEquals(80, snap.serverCounts["lobby"])
        assertEquals(170, snap.serverCounts["survival"])
        assertEquals("80", snap.serverCountValues["lobby"]?.text)
        assertEquals("170", snap.serverCountValues["survival"]?.text)
        assertEquals("250", snap.networkOnlineValue.text)
    }

    @Test
    fun decodeSnapshotRejectsUnknownProtocolVersion() {
        val payload = encode(version = 99, serverName = "lobby", networkOnline = 1, networkMax = 10, counts = emptyMap())
        assertNull(ProxyBridgeHook.decodeSnapshot(payload))
    }

    @Test
    fun decodeSnapshotRejectsTruncatedPayload() {
        assertNull(ProxyBridgeHook.decodeSnapshot(byteArrayOf(1, 0, 5)))
    }

    private fun encode(
        version: Int,
        serverName: String,
        networkOnline: Int,
        networkMax: Int,
        counts: Map<String, Int>,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).use { data ->
            data.writeByte(version)
            data.writeUTF(serverName)
            data.writeInt(networkOnline)
            data.writeInt(networkMax)
            data.writeShort(counts.size)
            for ((name, count) in counts) {
                data.writeUTF(name)
                data.writeInt(count)
            }
        }
        return out.toByteArray()
    }
}
