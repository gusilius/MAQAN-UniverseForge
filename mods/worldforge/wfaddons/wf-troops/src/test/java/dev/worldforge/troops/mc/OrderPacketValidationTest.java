package dev.worldforge.troops.mc;

import dev.worldforge.troops.Squads;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class OrderPacketValidationTest {
    @Test
    void acceptsGuardPostWithFiniteWorldCoordinates() {
        OrderPacket packet = new OrderPacket(OrderPacket.PLAYER_BODY,
                List.of(UUID.randomUUID().toString()), 0, 120.5D, -42.25D,
                "", false, OrderPacket.BODY_GUARD);
        assertTrue(packet.valid());
    }

    @Test
    void rejectsGuardPostWithNonFiniteOrOutOfWorldCoordinates() {
        String player = UUID.randomUUID().toString();
        assertFalse(new OrderPacket(OrderPacket.PLAYER_BODY, List.of(player), 0,
                Double.NaN, 0.0D, "", false, OrderPacket.BODY_GUARD).valid());
        assertFalse(new OrderPacket(OrderPacket.PLAYER_BODY, List.of(player), 0,
                30_000_001D, 0.0D, "", false, OrderPacket.BODY_GUARD).valid());
    }

    @Test
    void guardIsAStableSquadCommandKind() {
        assertEquals("GUARD", Squads.Kind.GUARD.name());
        assertNotEquals(Squads.Kind.HOLD, Squads.Kind.GUARD);
    }
}
