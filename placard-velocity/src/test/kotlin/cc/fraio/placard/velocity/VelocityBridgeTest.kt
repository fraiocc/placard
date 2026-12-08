package cc.fraio.placard.velocity

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.DataInputStream

class VelocityBridgeTest {
    @Test
    fun encodeSnapshotWritesExpectedBinaryLayout() {
        val bytes = VelocityBridge.encodeSnapshot(
            serverName = "lobby",
            networkOnline = 142,
            networkMax = 500,
            serverCounts = linkedMapOf("lobby" to 42, "survival" to 100),
        )

        DataInputStream(ByteArrayInputStream(bytes)).use { data ->
            assertEquals(VelocityBridge.PROTOCOL_VERSION, data.readByte())
            assertEquals("lobby", data.readUTF())
            assertEquals(142, data.readInt())
            assertEquals(500, data.readInt())
            assertEquals(2, data.readUnsignedShort())
            assertEquals("lobby", data.readUTF())
            assertEquals(42, data.readInt())
            assertEquals("survival", data.readUTF())
            assertEquals(100, data.readInt())
        }
    }

    @Test
    fun encodeSnapshotHandlesEmptyServerMap() {
        val bytes = VelocityBridge.encodeSnapshot("hub", 0, 100, emptyMap())

        DataInputStream(ByteArrayInputStream(bytes)).use { data ->
            assertEquals(VelocityBridge.PROTOCOL_VERSION, data.readByte())
            assertEquals("hub", data.readUTF())
            assertEquals(0, data.readInt())
            assertEquals(100, data.readInt())
            assertEquals(0, data.readUnsignedShort())
        }
    }
}
