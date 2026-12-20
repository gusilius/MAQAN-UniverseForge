package dev.worldforge.troops;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CommanderTacticsTest {
    private static CommandDelegation.Policy policy(CommandDelegation.Mode mode,
            double leash, boolean engage, boolean retreat) {
        return new CommandDelegation.Policy("squad", mode, "commander", "hold-the-road",
                leash, engage, false, retreat);
    }

    @Test
    void delegatedCommanderEngagesThreatInsideResponsibilityRadius() {
        var decision = CommanderTactics.evaluate(policy(CommandDelegation.Mode.DELEGATED, 40, true, true),
                false, false, 0, 0, 2, 12, 0, 8);
        assertEquals(CommanderTactics.Action.ENGAGE, decision.action());
        assertEquals(12, decision.x());
    }

    @Test
    void superiorEnemyForceCausesOneFormationLevelRetreat() {
        var decision = CommanderTactics.evaluate(policy(CommandDelegation.Mode.AUTONOMOUS, 40, true, true),
                false, false, 0, 0, 20, 10, 0, 8);
        assertEquals(CommanderTactics.Action.RETREAT, decision.action());
        assertTrue(decision.x() < 0);
    }

    @Test
    void leashAndPlayerPriorityPreventAutonomousOverride() {
        var p = policy(CommandDelegation.Mode.AUTONOMOUS, 10, true, true);
        assertEquals(CommanderTactics.Action.NONE, CommanderTactics.evaluate(p,
                false, false, 0, 0, 2, 11, 0, 8).action());
        assertEquals(CommanderTactics.Action.NONE, CommanderTactics.evaluate(p,
                true, false, 0, 0, 2, 5, 0, 8).action());
        assertEquals(CommanderTactics.Action.NONE, CommanderTactics.evaluate(p,
                false, true, 0, 0, 2, 5, 0, 8).action());
    }

    @Test
    void lowMoraleMakesACommanderWithdrawBeforeTheFormationIsDestroyed() {
        var policy = policy(CommandDelegation.Mode.AUTONOMOUS, 40, true, true);
        var shaken = CommanderTactics.evaluate(policy, false, false,
                0, 0, 8, 10, 0, 8, 0.30);
        assertEquals(CommanderTactics.Action.RETREAT, shaken.action());
        var steady = CommanderTactics.evaluate(policy, false, false,
                0, 0, 8, 10, 0, 8, 0.90);
        assertEquals(CommanderTactics.Action.ENGAGE, steady.action());
    }

    @Test
    void playerOrdersAndResponsibilityLeashStillOverrideMoraleBasedDecisions() {
        var policy = policy(CommandDelegation.Mode.AUTONOMOUS, 12, true, true);
        assertEquals(CommanderTactics.Action.NONE, CommanderTactics.evaluate(policy,
                true, false, 0, 0, 20, 5, 0, 8, 0.10).action());
        assertEquals(CommanderTactics.Action.NONE, CommanderTactics.evaluate(policy,
                false, false, 0, 0, 20, 20, 0, 8, 0.10).action());
    }

    @Test
    void delegatedTacticsRequireTheCurrentlyAppointedCommander() {
        Squads squads = new Squads();
        Squads.Squad squad = squads.create("owner", "Guard", java.util.List.of("troop-1"));
        var policy = new CommandDelegation.Policy(squad.id, CommandDelegation.Mode.DELEGATED,
                "commander-1", "hold-the-road", 40, true, false, true);
        CommandDelegation delegation = new CommandDelegation();
        assertFalse(delegation.isAppointedCommander(squad, policy));
        squads.appointLeader(squad.id, "commander-1", false, 0);
        assertTrue(delegation.isAppointedCommander(squad, policy));
        var appointed = new CommandDelegation.Policy(policy.squadId(), policy.mode(),
                "commander-1", policy.objective(), policy.leashBlocks(),
                policy.allowEngagement(), policy.allowPursuit(), policy.allowRetreat());
        assertTrue(delegation.isAppointedCommander(squad, appointed));
        assertFalse(delegation.isAppointedCommander(squad,
                new CommandDelegation.Policy(policy.squadId(), policy.mode(), "other-commander",
                        policy.objective(), policy.leashBlocks(), true, false, true)));
        assertFalse(delegation.isAppointedCommander(squad,
                new CommandDelegation.Policy("another-squad", policy.mode(), "commander-1",
                        policy.objective(), policy.leashBlocks(), true, false, true)));
    }

    @Test
    void aiSkillControlsReactionCadenceWithoutChangingCombatStats() {
        assertEquals(24, CommanderTactics.decisionInterval(0, CommanderTactics.Action.ENGAGE));
        assertEquals(15, CommanderTactics.decisionInterval(50, CommanderTactics.Action.ENGAGE));
        assertEquals(6, CommanderTactics.decisionInterval(100, CommanderTactics.Action.ENGAGE));
        assertEquals(45, CommanderTactics.decisionInterval(50, CommanderTactics.Action.RETREAT));
        assertEquals(24, CommanderTactics.decisionInterval(-10, CommanderTactics.Action.ENGAGE));
        assertEquals(6, CommanderTactics.decisionInterval(120, CommanderTactics.Action.ENGAGE));
    }

    @Test
    void skillChangesThreatJudgementWithoutGivingTheSquadCombatBonuses() {
        var policy = policy(CommandDelegation.Mode.AUTONOMOUS, 40, true, true);
        var cautious = CommanderTactics.evaluate(policy, false, false,
                0, 0, 12, 10, 0, 8, 0.90, 0);
        var skilled = CommanderTactics.evaluate(policy, false, false,
                0, 0, 12, 10, 0, 8, 0.90, 100);
        assertEquals(CommanderTactics.Action.RETREAT, cautious.action());
        assertEquals(CommanderTactics.Action.ENGAGE, skilled.action());
        assertEquals(CommanderTactics.Action.NONE, CommanderTactics.evaluate(policy, false, false,
                0, 0, 12, 10, 0, 8, 0.90, 101).action());
    }

    @Test
    void canonicalCommanderProfileCombinesMartialTacticsCommandAndLeadership() {
        assertEquals(100, CommanderTactics.commanderSkill(20, 20, 20, 20));
        assertEquals(0, CommanderTactics.commanderSkill(0, 0, 0, 0));
        assertEquals(50, CommanderTactics.commanderSkill(10, 10, 10, 10));
        assertEquals(30, CommanderTactics.commanderSkill(20, 0, 0, 0));
        assertEquals(100, CommanderTactics.commanderSkill(40, 40, 40, 40));
    }

    @Test
    void flankPressureCanTriggerWithdrawalBeforeRawNumbersBecomeOverwhelming() {
        var policy = policy(CommandDelegation.Mode.AUTONOMOUS, 40, true, true);
        var decision = CommanderTactics.evaluate(policy, false, false,
                0, 0, 8, 10, 0, 8, 0.90, 100,
                7, 9, 1);
        assertEquals(CommanderTactics.Action.RETREAT, decision.action());
        assertTrue(decision.x() < 0);
    }

    @Test
    void immediatePriorityTargetIsUsedInsteadOfEnemyCentroid() {
        var policy = policy(CommandDelegation.Mode.DELEGATED, 40, true, true);
        var decision = CommanderTactics.evaluate(policy, false, false,
                0, 0, 4, 12, 0, 12, 0.90, 50,
                1, 3, 2);
        assertEquals(CommanderTactics.Action.ENGAGE, decision.action());
        assertEquals(3, decision.x());
        assertEquals(2, decision.z());
    }

    @Test
    void invalidFlankSnapshotCannotIssueAutonomousOrders() {
        var policy = policy(CommandDelegation.Mode.AUTONOMOUS, 40, true, true);
        assertEquals(CommanderTactics.Action.NONE, CommanderTactics.evaluate(policy,
                false, false, 0, 0, 4, 8, 0, 8, 0.90, 50,
                5, 2, 0).action());
    }

    @Test
    void armyCoordinationAssignsHoldFlankAndReserveByDistanceToThreat() {
        var positions = java.util.List.of(
                new CommanderTactics.SquadPosition("reserve", 30, 0),
                new CommanderTactics.SquadPosition("flank", 12, 0),
                new CommanderTactics.SquadPosition("hold", 4, 0));
        assertEquals(CommanderTactics.CoordinationRole.HOLD,
                CommanderTactics.coordinationAssignment(positions, "hold", 0, 0).role());
        assertEquals(CommanderTactics.CoordinationRole.FLANK,
                CommanderTactics.coordinationAssignment(positions, "flank", 0, 0).role());
        assertEquals(CommanderTactics.CoordinationRole.RESERVE,
                CommanderTactics.coordinationAssignment(positions, "reserve", 0, 0).role());
    }

    @Test
    void flankDestinationMovesToTheSideOfTheThreatAxis() {
        double[] left = CommanderTactics.flankDestination(0, 0, 10, 0, -1);
        double[] right = CommanderTactics.flankDestination(0, 0, 10, 0, 1);
        assertEquals(10, left[0]);
        assertEquals(10, right[0]);
        assertTrue(left[1] > 0);
        assertTrue(right[1] < 0);
    }

    @Test
    void coordinationRejectsMissingOrInvalidSquadPosition() {
        assertNull(CommanderTactics.coordinationAssignment(
                java.util.List.of(new CommanderTactics.SquadPosition("x", Double.NaN, 0)),
                "x", 0, 0));
        assertNull(CommanderTactics.coordinationAssignment(java.util.List.of(), "x", 0, 0));
    }

    @Test
    void directPlayerPolicyNeverRunsAutonomously() {
        assertEquals(CommanderTactics.Action.NONE, CommanderTactics.evaluate(
                policy(CommandDelegation.Mode.PLAYER_DIRECT, 0, true, true),
                false, false, 0, 0, 50, 1, 1, 8).action());
    }
}
