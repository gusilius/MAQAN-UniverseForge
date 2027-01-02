package dev.worldforge.troops;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class AttackPointPolicyTest {
    @Test
    void attackPointIsAppendedWithoutChangingLegacyOrderOrdinals() {
        Squads.Kind[] kinds = Squads.Kind.values();
        assertEquals("MOVE", kinds[0].name());
        assertEquals("ATTACK_MOVE", kinds[1].name());
        assertEquals("ATTACK", kinds[2].name());
        assertEquals("REFORM", kinds[9].name());
        assertEquals("ATTACK_POINT", kinds[10].name());
    }

    @Test
    void attackPointCarriesCoordinatesWithoutAnEntityUuid() {
        Squads.Order order = new Squads.Order(Squads.Kind.ATTACK_POINT, 120.5D, 68.0D, -44.25D, "");
        assertEquals(Squads.Kind.ATTACK_POINT, order.kind());
        assertEquals(120.5D, order.x());
        assertEquals(68.0D, order.y());
        assertEquals(-44.25D, order.z());
        assertTrue(order.target().isEmpty());
    }

    @Test
    void attackPointSupportsGroundAndExplicitAltitudeCoordinates() {
        Squads.Order ground = new Squads.Order(Squads.Kind.ATTACK_POINT, 30.0D, 40.0D, "");
        Squads.Order elevated = new Squads.Order(Squads.Kind.ATTACK_POINT, 30.0D, 72.0D, 40.0D, "");
        assertFalse(ground.hasAltitude());
        assertTrue(elevated.hasAltitude());
        assertEquals(72.0D, elevated.y());
    }
}
