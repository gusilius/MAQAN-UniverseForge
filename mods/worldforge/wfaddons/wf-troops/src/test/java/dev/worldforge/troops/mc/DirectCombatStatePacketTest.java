package dev.worldforge.troops.mc;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class DirectCombatStatePacketTest {
    @Test
    void snapshotClampsInvalidValuesAndBoundsLists() {
        var packet = new DirectCombatStatePacket(UUID.randomUUID().toString(),
                Float.NaN, 0.0F, -10.0D, 100.0D, 200.0D, 100.0D,
                List.of(-4, 10, 20, 30, 40),
                List.of("one", "two", "three", "four", "five"),
                List.of("a", "b", "c", "d", "e", "f", "g", "h", "i"),
                "bow", "archer");
        assertEquals(0.0F, packet.health());
        assertEquals(1.0F, packet.maxHealth());
        assertEquals(0.0D, packet.stamina());
        assertEquals(100.0D, packet.mana());
        assertEquals(4, packet.cooldowns().size());
        assertEquals(4, packet.abilities().size());
        assertEquals(8, packet.effects().size());
    }

    @Test
    void malformedUnitIdCannotBecomeHudSubject() {
        var packet = new DirectCombatStatePacket("not-a-uuid", 10, 20,
                50, 100, 0, 0, List.of(), List.of(), List.of(), "", "");
        assertEquals("", packet.unitId());
    }

    @Test
    void snapshotsAreImmutableAndDoNotRetainCallerLists() {
        var abilities = new java.util.ArrayList<>(List.of("fire", "heal"));
        var packet = new DirectCombatStatePacket(UUID.randomUUID().toString(),
                10, 20, 50, 100, 25, 100, List.of(0, 20), abilities,
                List.of(), "staff", "mage");
        abilities.clear();
        assertEquals(List.of("fire", "heal"), packet.abilities());
        assertThrows(UnsupportedOperationException.class, () -> packet.abilities().add("other"));
    }
}
