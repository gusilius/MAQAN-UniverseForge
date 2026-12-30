package dev.worldforge.troops.mc;

import dev.worldforge.troops.TroopDefs;
import net.minecraft.world.entity.Mob;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

final class ExternalMobAdapterSpiTest {
    private static final class ProbeAdapter implements ExternalMobProfileAdapterRegistry.Adapter {
        private final String id;
        private ProbeAdapter(String id) { this.id = id; }
        @Override public String id() { return id; }
        @Override public boolean supports(Mob mob) { return false; }
        @Override public void apply(Mob mob, TroopDefs.EntityProduct product, Map<String, Object> extensionData) {}
        @Override public Set<String> capabilities(Mob mob) { return Set.of(); }
    }

    @Test
    void adapterIdsMustBeNamespacedAndUnique() {
        ProbeAdapter adapter = new ProbeAdapter("test:spi_probe");
        ExternalMobProfileAdapterRegistry.register(adapter);
        try {
            assertTrue(ExternalMobProfileAdapterRegistry.registeredAdapterIds().contains("test:spi_probe"));
            assertThrows(IllegalStateException.class,
                    () -> ExternalMobProfileAdapterRegistry.register(new ProbeAdapter("test:spi_probe")));
            assertThrows(IllegalArgumentException.class,
                    () -> ExternalMobProfileAdapterRegistry.register(new ProbeAdapter("not-namespaced")));
        } finally {
            ExternalMobProfileAdapterRegistry.unregister("test:spi_probe");
        }
        assertFalse(ExternalMobProfileAdapterRegistry.registeredAdapterIds().contains("test:spi_probe"));
    }

    @Test
    void explicitCommandCanClaimAnyUnownedMobButNeverStealsOrOverridesUnsupportedOwnership() {
        assertTrue(ExternalMobController.mayAdoptForDirectCommand("", "", "", "player-a"));
        assertTrue(ExternalMobController.mayAdoptForDirectCommand("player-a", "controlled", "", "player-a"));
        assertFalse(ExternalMobController.mayAdoptForDirectCommand("player-b", "controlled", "", "player-a"));
        assertFalse(ExternalMobController.mayAdoptForDirectCommand("", "unsupported", "", "player-a"));
        assertFalse(ExternalMobController.mayAdoptForDirectCommand("", "", "squad-foreign", "player-a"));
        assertFalse(ExternalMobController.mayAdoptForDirectCommand("", "", "", ""));
    }

    @Test
    void universalCommandCapabilityIsIndependentOfOptionalAdapters() {
        // The contract is deliberately based on Minecraft Mob's native navigation
        // rather than a mod ID or a provider being installed.
        assertFalse(ExternalMobProfileAdapterRegistry.supportsUniversalCommands(null));
    }

    @Test
    void nullMobNeverAdvertisesCompatibleAdapters() {
        assertTrue(ExternalMobProfileAdapterRegistry.availableAdapters(null).isEmpty());
        assertTrue(ExternalMobProfileAdapterRegistry.detectCapabilities(null, Map.of()).isEmpty());
    }
    @Test
    void nativeCombatDetectionDoesNotTreatUnrelatedAttackNamedGoalsAsCombat() {
        assertTrue(ExternalMobController.isRecognizedNativeCombatGoalName("MeleeAttackGoal"));
        assertTrue(ExternalMobController.isRecognizedNativeCombatGoalName("RangedBowAttackGoal"));
        assertTrue(ExternalMobController.isRecognizedNativeCombatGoalName("SpellAttackGoal"));
        assertFalse(ExternalMobController.isRecognizedNativeCombatGoalName("AvoidAttackGoal"));
        assertFalse(ExternalMobController.isRecognizedNativeCombatGoalName("NearestAttackableTargetGoal"));
        assertFalse(ExternalMobController.isRecognizedNativeCombatGoalName("AttackAnimationGoal"));
        assertFalse(ExternalMobController.isRecognizedNativeCombatGoalName(null));
    }

    @Test
    void nativeCombatYieldCannotBypassAttackFormationAnchor() {
        assertTrue(ExternalMobController.isCombatEngagementWithinAnchor(
                0.0D, 0.0D, 8.0D, 2.0D, 1.0D, 3.0D, 2.0D));
        assertFalse(ExternalMobController.isCombatEngagementWithinAnchor(
                0.0D, 0.0D, 8.0D, 2.0D, 1.0D, 9.0D, 0.0D));
        assertFalse(ExternalMobController.isCombatEngagementWithinAnchor(
                0.0D, 0.0D, 8.0D, 9.0D, 0.0D, 2.0D, 1.0D));
    }

    @Test
    void defensiveOrdersOnlyKeepHostileNonAlliedNativeTargets() {
        assertTrue(ExternalMobController.CommandGoal.isDefensiveOrder(Squads.Kind.HOLD));
        assertTrue(ExternalMobController.CommandGoal.isDefensiveOrder(Squads.Kind.GUARD));
        assertTrue(ExternalMobController.CommandGoal.isDefensiveOrder(Squads.Kind.FOLLOW));
        assertFalse(ExternalMobController.CommandGoal.isDefensiveOrder(Squads.Kind.ATTACK));
        assertFalse(ExternalMobController.CommandGoal.isDefensiveOrder(Squads.Kind.MOVE));
        assertTrue(ExternalMobController.CommandGoal.shouldClearNativeDefensiveTarget(true, true));
        assertTrue(ExternalMobController.CommandGoal.shouldClearNativeDefensiveTarget(false, false));
        assertFalse(ExternalMobController.CommandGoal.shouldClearNativeDefensiveTarget(false, true));
    }

    @Test
    void defensiveNativeCombatMustStayNearItsProtectedAnchor() {
        double radius = ExternalMobController.CommandGoal.defensiveEngagementRadius("infantry");
        assertTrue(ExternalMobController.CommandGoal.isCombatEngagementWithinAnchor(
                0.0D, 0.0D, radius, 2.0D, 1.0D, 3.0D, 2.0D));
        assertFalse(ExternalMobController.CommandGoal.isCombatEngagementWithinAnchor(
                0.0D, 0.0D, radius, 2.0D, 1.0D, 13.0D, 0.0D));
        assertFalse(ExternalMobController.CommandGoal.isCombatEngagementWithinAnchor(
                0.0D, 0.0D, radius, 13.0D, 0.0D, 2.0D, 1.0D));
    }

    @Test
    void defensiveLeashDetectsNativeMovementOutsideProtectedRadius() {
        assertFalse(ExternalMobController.CommandGoal.outsideDefensiveLeash(
                0.0D, 0.0D, 3.0D, 4.0D, 6.0D));
        assertTrue(ExternalMobController.CommandGoal.outsideDefensiveLeash(
                0.0D, 0.0D, 7.0D, 0.0D, 6.0D));
        assertTrue(ExternalMobController.CommandGoal.outsideDefensiveLeash(
                4.0D, -2.0D, 4.0D, 5.0D, 6.0D));
    }

    @Test
    void defensiveLeashRadiusRejectsTargetsBeyondAnchor() {
        assertTrue(ExternalMobController.CommandGoal.outsideDefensiveLeash(
                10.0D, -10.0D, 17.0D, -10.0D, 6.0D));
        assertFalse(ExternalMobController.CommandGoal.outsideDefensiveLeash(
                10.0D, -10.0D, 15.0D, -14.0D, 6.0D));
    } {
        assertTrue(ExternalMobController.CommandGoal.outsideDefensiveLeash(
                10.0D, -10.0D, 17.0D, -10.0D, 6.0D));
        assertFalse(ExternalMobController.CommandGoal.outsideDefensiveLeash(
                10.0D, -10.0D, 15.0D, -14.0D, 6.0D));
    }

}