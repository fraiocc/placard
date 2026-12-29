package cc.fraio.placard.packets.packetevents

import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerBossBar
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDisplayScoreboard
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfoRemove
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfoUpdate
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerListHeaderAndFooter
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerResetScore
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerScoreboardObjective
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetPassengers
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTeams
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateAttributes
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateScore
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PacketRoutingTest {
    @Test
    fun `routes text-bearing packets through full Netty pipeline`() {
        assertTrue(PacketEventsBackend.shouldRouteThroughPipeline(WrapperPlayServerPlayerListHeaderAndFooter::class.java))
        assertTrue(PacketEventsBackend.shouldRouteThroughPipeline(WrapperPlayServerPlayerInfoUpdate::class.java))
        assertTrue(PacketEventsBackend.shouldRouteThroughPipeline(WrapperPlayServerScoreboardObjective::class.java))
        assertTrue(PacketEventsBackend.shouldRouteThroughPipeline(WrapperPlayServerUpdateScore::class.java))
        assertTrue(PacketEventsBackend.shouldRouteThroughPipeline(WrapperPlayServerTeams::class.java))
        assertTrue(PacketEventsBackend.shouldRouteThroughPipeline(WrapperPlayServerBossBar::class.java))
        assertTrue(PacketEventsBackend.shouldRouteThroughPipeline(WrapperPlayServerEntityMetadata::class.java))
    }

    @Test
    fun `keeps structural non-text packets silent to avoid hook feedback loops`() {
        assertFalse(PacketEventsBackend.shouldRouteThroughPipeline(WrapperPlayServerSpawnEntity::class.java))
        assertFalse(PacketEventsBackend.shouldRouteThroughPipeline(WrapperPlayServerDestroyEntities::class.java))
        assertFalse(PacketEventsBackend.shouldRouteThroughPipeline(WrapperPlayServerSetPassengers::class.java))
        assertFalse(PacketEventsBackend.shouldRouteThroughPipeline(WrapperPlayServerDisplayScoreboard::class.java))
        assertFalse(PacketEventsBackend.shouldRouteThroughPipeline(WrapperPlayServerPlayerInfoRemove::class.java))
        assertFalse(PacketEventsBackend.shouldRouteThroughPipeline(WrapperPlayServerResetScore::class.java))
        assertFalse(PacketEventsBackend.shouldRouteThroughPipeline(WrapperPlayServerUpdateAttributes::class.java))
    }
}
