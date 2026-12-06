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
    void directPlayerPolicyNeverRunsAutonomously() {
        assertEquals(CommanderTactics.Action.NONE, CommanderTactics.evaluate(
                policy(CommandDelegation.Mode.PLAYER_DIRECT, 0, true, true),
                false, false, 0, 0, 50, 1, 1, 8).action());
    }
}
