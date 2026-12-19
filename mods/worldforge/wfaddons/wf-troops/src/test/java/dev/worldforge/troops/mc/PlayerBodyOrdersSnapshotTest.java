package dev.worldforge.troops.mc;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class PlayerBodyOrdersSnapshotTest {
    @Test
    void moveOrderRoundTripsWithoutTransientPathState() {
        PlayerBodyOrders.Order source = new PlayerBodyOrders.Order(
                PlayerBodyOrders.Kind.MOVE, 128.5D, -42.25D, null, null);
        CompoundTag saved = PlayerBodyOrders.writeSnapshot(source);

        PlayerBodyOrders.Order restored = PlayerBodyOrders.readSnapshot(saved);

        assertNotNull(restored);
        assertEquals(PlayerBodyOrders.Kind.MOVE, restored.kind);
        assertEquals(128.5D, restored.x);
        assertEquals(-42.25D, restored.z);
        assertTrue(restored.path.isEmpty());
        assertEquals(Long.MIN_VALUE, restored.lastPathTick);
    }

    @Test
    void attackAndFollowKeepTheirCanonicalTargetUuid() {
        UUID target = UUID.randomUUID();
        for (PlayerBodyOrders.Kind kind : new PlayerBodyOrders.Kind[]{
                PlayerBodyOrders.Kind.ATTACK, PlayerBodyOrders.Kind.FOLLOW}) {
            PlayerBodyOrders.Order restored = PlayerBodyOrders.readSnapshot(
                    PlayerBodyOrders.writeSnapshot(
                            new PlayerBodyOrders.Order(kind, 0, 0, target, null)));
            assertNotNull(restored);
            assertEquals(kind, restored.kind);
            assertEquals(target, restored.target);
        }
    }

    @Test
    void patrolKeepsBothEndpointsAndDirection() {
        PlayerBodyOrders.Order source = new PlayerBodyOrders.Order(
                PlayerBodyOrders.Kind.PATROL, 20.0D, 30.0D, null, null, 1.0D, 2.0D);
        source.patrolReverse = true;

        PlayerBodyOrders.Order restored = PlayerBodyOrders.readSnapshot(
                PlayerBodyOrders.writeSnapshot(source));

        assertNotNull(restored);
        assertEquals(20.0D, restored.x);
        assertEquals(30.0D, restored.z);
        assertEquals(1.0D, restored.anchorX);
        assertEquals(2.0D, restored.anchorZ);
        assertTrue(restored.patrolReverse);
    }

    @Test
    void chopAndBuildKeepTheirTargetBlock() {
        BlockPos block = new BlockPos(12, 70, -9);
        for (PlayerBodyOrders.Kind kind : new PlayerBodyOrders.Kind[]{
                PlayerBodyOrders.Kind.CHOP, PlayerBodyOrders.Kind.BUILD}) {
            PlayerBodyOrders.Order restored = PlayerBodyOrders.readSnapshot(
                    PlayerBodyOrders.writeSnapshot(
                            new PlayerBodyOrders.Order(kind, 0, 0, null, block)));
            assertNotNull(restored);
            assertEquals(kind, restored.kind);
            assertEquals(block, restored.block);
        }
    }

    @Test
    void rejectsUnknownOrMalformedSnapshotsInsteadOfRestoringAnUnsafeOrder() {
        assertNull(PlayerBodyOrders.readSnapshot(new CompoundTag()));
        CompoundTag invalid = new CompoundTag();
        invalid.putInt("version", 1);
        invalid.putString("kind", "NOT_AN_ORDER");
        assertNull(PlayerBodyOrders.readSnapshot(invalid));

        CompoundTag noTarget = new CompoundTag();
        noTarget.putInt("version", 1);
        noTarget.putString("kind", "ATTACK");
        assertNull(PlayerBodyOrders.readSnapshot(noTarget));
    }
}
