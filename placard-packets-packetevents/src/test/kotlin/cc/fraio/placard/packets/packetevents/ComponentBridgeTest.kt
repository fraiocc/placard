package cc.fraio.placard.packets.packetevents

import net.kyori.adventure.key.Key
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.ObjectComponent
import net.kyori.adventure.text.`object`.ObjectContents
import net.kyori.adventure.text.`object`.PlayerHeadObjectContents
import net.kyori.adventure.text.`object`.SpriteObjectContents
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ComponentBridgeTest {
    private val bridge = PacketEventsComponentBridge()

    @Test
    fun `round trips sprite object component`() {
        val original = Component.`object`(
            ObjectContents.sprite(Key.key("minecraft:items"), Key.key("minecraft:item/diamond")),
        )
        val nbt = bridge.toBackend(original)
        val roundTripped = bridge.fromBackend(nbt)

        assertTrue(roundTripped is ObjectComponent, "Expected ObjectComponent but got $roundTripped")
        val contents = (roundTripped as ObjectComponent).contents()
        assertTrue(contents is SpriteObjectContents)
        assertEquals(Key.key("minecraft:items"), (contents as SpriteObjectContents).atlas())
        assertEquals(Key.key("minecraft:item/diamond"), contents.sprite())
    }

    @Test
    fun `round trips player head object component`() {
        val original = Component.`object`(
            ObjectContents.playerHead().name("Steve").hat(true).build(),
        )
        val nbt = bridge.toBackend(original)
        val roundTripped = bridge.fromBackend(nbt)

        assertTrue(roundTripped is ObjectComponent, "Expected ObjectComponent but got $roundTripped")
        val contents = (roundTripped as ObjectComponent).contents()
        assertTrue(contents is PlayerHeadObjectContents)
        assertEquals("Steve", (contents as PlayerHeadObjectContents).name())
    }
}
