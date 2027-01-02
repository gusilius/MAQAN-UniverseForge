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
    void acceptsConstructionSiteOrderForSelectedEntitiesAndWorldPosition() {
        OrderPacket packet = new OrderPacket(OrderPacket.CONSTRUCTION_SITE,
                List.of(UUID.randomUUID().toString(), UUID.randomUUID().toString()),
                0, 120.5D, -42.25D, "17", true, 68);
        assertTrue(packet.valid());
    }

    @Test
    void rejectsMalformedConstructionSiteOrders() {
        String id = UUID.randomUUID().toString();
        assertFalse(new OrderPacket(OrderPacket.CONSTRUCTION_SITE, List.of(id),
                0, Double.NaN, 0.0D, "17", false, 68).valid());
        assertFalse(new OrderPacket(OrderPacket.CONSTRUCTION_SITE, List.of(id),
                0, 30_000_001D, 0.0D, "17", false, 68).valid());
        assertFalse(new OrderPacket(OrderPacket.CONSTRUCTION_SITE, List.of(id),
                0, 0.0D, 0.0D, "0", false, 68).valid());
        assertFalse(new OrderPacket(OrderPacket.CONSTRUCTION_SITE, List.of(id),
                1, 0.0D, 0.0D, "17", false, 68).valid());
        assertFalse(new OrderPacket(OrderPacket.CONSTRUCTION_SITE, List.of(id),
                0, 0.0D, 0.0D, "17", false, 4097).valid());
    }

    @Test
    void acceptsExplicitThreeDimensionalMoveAndLegacyMove() {
        String id = UUID.randomUUID().toString();
        OrderPacket threeDimensional = new OrderPacket(OrderPacket.ORDER, List.of(id),
                Squads.Kind.MOVE.ordinal(), 120.5D, 180.0D, -42.25D,
                "", false, 0, UUID.randomUUID().toString());
        assertTrue(threeDimensional.valid());
        OrderPacket legacy = new OrderPacket(OrderPacket.ORDER, List.of(id),
                Squads.Kind.MOVE.ordinal(), 120.5D, -42.25D,
                "", false, 0);
        assertTrue(legacy.valid());
    }

    @Test
    void rejectsInvalidAltitudeForMove() {
        String id = UUID.randomUUID().toString();
        OrderPacket invalid = new OrderPacket(OrderPacket.ORDER, List.of(id),
                Squads.Kind.MOVE.ordinal(), 120.5D, Double.POSITIVE_INFINITY, -42.25D,
                "", false, 0, UUID.randomUUID().toString());
        assertFalse(invalid.valid());
        OrderPacket outOfBounds = new OrderPacket(OrderPacket.ORDER, List.of(id),
                Squads.Kind.MOVE.ordinal(), 120.5D, 4097.0D, -42.25D,
                "", false, 0, UUID.randomUUID().toString());
        assertFalse(outOfBounds.valid());
    }

    @Test
    void acceptsAttackPointCoordinatesWithoutTargetUuid() {
        String id = UUID.randomUUID().toString();
        OrderPacket packet = new OrderPacket(OrderPacket.ORDER, List.of(id),
                Squads.Kind.ATTACK_POINT.ordinal(), 120.5D, 68.0D, -42.25D,
                "", false, 0, UUID.randomUUID().toString());
        assertTrue(packet.valid());
    }

    @Test
    void rejectsAttackPointWithEntityTargetOrInvalidCoordinates() {
        String id = UUID.randomUUID().toString();
        assertFalse(new OrderPacket(OrderPacket.ORDER, List.of(id),
                Squads.Kind.ATTACK_POINT.ordinal(), 120.5D, 68.0D, -42.25D,
                UUID.randomUUID().toString(), false, 0).valid());
        assertFalse(new OrderPacket(OrderPacket.ORDER, List.of(id),
                Squads.Kind.ATTACK_POINT.ordinal(), Double.NaN, 68.0D, -42.25D,
                "", false, 0).valid());
        assertFalse(new OrderPacket(OrderPacket.ORDER, List.of(id),
                Squads.Kind.ATTACK_POINT.ordinal(), 120.5D, 4097.0D, -42.25D,
                "", false, 0).valid());
    }

    @Test
    void directFirePointAcceptsBoundedFiniteWorldCoordinates() {
        String unit = UUID.randomUUID().toString();
        assertTrue(new OrderPacket(OrderPacket.DIRECT_CONTROL, List.of(unit),
                OrderPacket.DIRECT_FIRE_POINT, 120.5D, 68.0D, -42.25D, "", false, 0).valid());
    }

    @Test
    void directFirePointRejectsInvalidCoordinatesTargetsAndFlags() {
        String unit = UUID.randomUUID().toString();
        assertFalse(new OrderPacket(OrderPacket.DIRECT_CONTROL, List.of(unit),
                OrderPacket.DIRECT_FIRE_POINT, Double.NaN, 68.0D, -42.25D, "", false, 0).valid());
        assertFalse(new OrderPacket(OrderPacket.DIRECT_CONTROL, List.of(unit),
                OrderPacket.DIRECT_FIRE_POINT, 30_000_001D, 68.0D, -42.25D, "", false, 0).valid());
        assertFalse(new OrderPacket(OrderPacket.DIRECT_CONTROL, List.of(unit),
                OrderPacket.DIRECT_FIRE_POINT, 120.5D, 4097.0D, -42.25D, "", false, 0).valid());
        assertFalse(new OrderPacket(OrderPacket.DIRECT_CONTROL, List.of(unit),
                OrderPacket.DIRECT_FIRE_POINT, 120.5D, 68.0D, -42.25D,
                UUID.randomUUID().toString(), false, 0).valid());
        assertFalse(new OrderPacket(OrderPacket.DIRECT_CONTROL, List.of(unit),
                OrderPacket.DIRECT_FIRE_POINT, 120.5D, 68.0D, -42.25D, "", false, 1).valid());
    }

    @Test
    void directMovementAcceptsOnlyKnownModifierFlags() {
        String id = UUID.randomUUID().toString();
        for (int flags : List.of(0, OrderPacket.DIRECT_SPRINT, OrderPacket.DIRECT_JUMP,
                OrderPacket.DIRECT_DODGE, OrderPacket.DIRECT_CROUCH, OrderPacket.DIRECT_MOVE_FLAGS)) {
            assertTrue(new OrderPacket(OrderPacket.DIRECT_CONTROL, List.of(id),
                    OrderPacket.DIRECT_MOVE, 1.0D, 90.0D, 0.0D, "", false, flags).valid(),
                    "Expected valid direct movement flags " + flags);
        }
        assertFalse(new OrderPacket(OrderPacket.DIRECT_CONTROL, List.of(id),
                OrderPacket.DIRECT_MOVE, 1.0D, 90.0D, 0.0D, "", false, 16).valid());
    }

    @Test
    void directActionFlagsAreNotAcceptedByAttackOrAbilityPackets() {
        String id = UUID.randomUUID().toString();
        assertFalse(new OrderPacket(OrderPacket.DIRECT_CONTROL, List.of(id),
                OrderPacket.DIRECT_ATTACK, 0, 0, 0, UUID.randomUUID().toString(), false,
                OrderPacket.DIRECT_SPRINT).valid());
        assertFalse(new OrderPacket(OrderPacket.DIRECT_CONTROL, List.of(id),
                OrderPacket.DIRECT_ABILITY, 0, 0, 0, "", false,
                OrderPacket.DIRECT_DODGE).valid());
    }

    @Test
    void directCombatActionsValidateTargetsAndInteractionCoordinates() {
        String unit = UUID.randomUUID().toString();
        String enemy = UUID.randomUUID().toString();
        assertTrue(new OrderPacket(OrderPacket.DIRECT_CONTROL, List.of(unit),
                OrderPacket.DIRECT_HEAVY, 0, 0, 0, enemy, false, 0).valid());
        assertTrue(new OrderPacket(OrderPacket.DIRECT_CONTROL, List.of(unit),
                OrderPacket.DIRECT_RANGED, 0, 0, 0, enemy, false, 0).valid());
        assertTrue(new OrderPacket(OrderPacket.DIRECT_CONTROL, List.of(unit),
                OrderPacket.DIRECT_PARRY, 0, 0, 0, "", false, 0).valid());
        assertTrue(new OrderPacket(OrderPacket.DIRECT_CONTROL, List.of(unit),
                OrderPacket.DIRECT_INTERACT, 0, 0, 0, "12,64,-8", false, 0).valid());
        assertFalse(new OrderPacket(OrderPacket.DIRECT_CONTROL, List.of(unit),
                OrderPacket.DIRECT_INTERACT, 0, 0, 0, "12,64", false, 0).valid());
        assertFalse(new OrderPacket(OrderPacket.DIRECT_CONTROL, List.of(unit),
                OrderPacket.DIRECT_HEAVY, 0, 0, 0, "not-a-uuid", false, 0).valid());
    }

    @Test
    void directMovementAcceptsShieldBlockFlag() {
        String unit = UUID.randomUUID().toString();
        assertTrue(new OrderPacket(OrderPacket.DIRECT_CONTROL, List.of(unit),
                OrderPacket.DIRECT_MOVE, 0.0D, 90.0D, 0.0D, "", false,
                OrderPacket.DIRECT_BLOCK).valid());
        assertFalse(new OrderPacket(OrderPacket.DIRECT_CONTROL, List.of(unit),
                OrderPacket.DIRECT_MOVE, 0.0D, 90.0D, 0.0D, "", false, 32).valid());
    }

    @Test
    void guardIsAStableSquadCommandKind() {
        assertEquals("GUARD", Squads.Kind.GUARD.name());
        assertNotEquals(Squads.Kind.HOLD, Squads.Kind.GUARD);
    }
}
