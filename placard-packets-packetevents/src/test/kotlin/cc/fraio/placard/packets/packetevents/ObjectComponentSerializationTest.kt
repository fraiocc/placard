package cc.fraio.placard.packets.packetevents

import com.github.retrooper.packetevents.protocol.player.ClientVersion
import com.github.retrooper.packetevents.util.adventure.AdventureNBTSerializer
import net.kyori.adventure.key.Key
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.ObjectComponent
import net.kyori.adventure.text.`object`.ObjectContents
import net.kyori.adventure.text.`object`.PlayerHeadObjectContents
import net.kyori.adventure.text.`object`.SpriteObjectContents
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@Suppress("DEPRECATION")
class ObjectComponentSerializationTest {
    private val serializer = AdventureNBTSerializer(ClientVersion.V_1_21_11, false)

    @Test
    fun `round trips sprite object component`() {
        val original = Component.`object`(
            ObjectContents.sprite(Key.key("minecraft:items"), Key.key("minecraft:item/diamond")),
        )
        val nbt = serializer.serialize(original)
        val roundTripped = serializer.deserialize(nbt)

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
        val nbt = serializer.serialize(original)
        val roundTripped = serializer.deserialize(nbt)

        assertTrue(roundTripped is ObjectComponent, "Expected ObjectComponent but got $roundTripped")
        val contents = (roundTripped as ObjectComponent).contents()
        assertTrue(contents is PlayerHeadObjectContents)
        assertEquals("Steve", (contents as PlayerHeadObjectContents).name())
    }

    @Test
    fun `round trips sprite object component on 26_4`() {
        val serializer264 = AdventureNBTSerializer(ClientVersion.V_26_4, false)
        val original = Component.`object`(
            ObjectContents.sprite(Key.key("minecraft:items"), Key.key("minecraft:item/diamond")),
        )
        val nbt = serializer264.serialize(original)
        val roundTripped = serializer264.deserialize(nbt)

        assertTrue(roundTripped is ObjectComponent, "Expected ObjectComponent but got $roundTripped")
        val contents = (roundTripped as ObjectComponent).contents()
        assertTrue(contents is SpriteObjectContents)
        assertEquals(Key.key("minecraft:items"), (contents as SpriteObjectContents).atlas())
        assertEquals(Key.key("minecraft:item/diamond"), contents.sprite())
    }
}
