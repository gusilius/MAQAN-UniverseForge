package dev.worldforge.troops;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CommandDelegationTest {
    @Test
    void delegatedCommanderReceivesOnlyPermittedTacticalActions() {
        CommandDelegation delegation = new CommandDelegation();
        assertTrue(delegation.assign("squad-1", CommandDelegation.Mode.DELEGATED,
                "commander-1", "hold-the-bridge", 36, true, false, true));

        assertFalse(delegation.acceptsInheritedOrder("squad-1"));
        assertTrue(delegation.mayIssue("squad-1", "commander-1",
                CommandDelegation.Action.ENGAGE_VISIBLE_THREAT));
        assertFalse(delegation.mayIssue("squad-1", "commander-1",
                CommandDelegation.Action.PURSUE));
        assertTrue(delegation.mayIssue("squad-1", "commander-1",
                CommandDelegation.Action.RETREAT));
        assertFalse(delegation.mayIssue("squad-1", "other-commander",
                CommandDelegation.Action.RETREAT));
        assertFalse(delegation.mayIssue("squad-1", "commander-1",
                CommandDelegation.Action.CHANGE_OBJECTIVE));
    }

    @Test
    void autonomousCommanderCanChangeObjectiveButDirectPlayerSquadCanNotBeOverridden() {
        CommandDelegation delegation = new CommandDelegation();
        assertTrue(delegation.assign("autonomous", CommandDelegation.Mode.AUTONOMOUS,
                "captain-7", "secure-the-road", 64, true, true, true));
        assertTrue(delegation.mayIssue("autonomous", "captain-7",
                CommandDelegation.Action.CHANGE_OBJECTIVE));

        assertTrue(delegation.acceptsInheritedOrder("player-controlled"));
        assertFalse(delegation.mayIssue("player-controlled", "captain-7",
                CommandDelegation.Action.ENGAGE_VISIBLE_THREAT));
    }

    @Test
    void delegatedPoliciesSurviveSaveAndCanBeReclaimedByPlayer() {
        CommandDelegation source = new CommandDelegation();
        assertTrue(source.assign("squad-2", CommandDelegation.Mode.DELEGATED,
                "commander-2", "guard-the-flank", 48, true, false, true));

        CommandDelegation restored = new CommandDelegation();
        restored.fromJson(source.toJson());
        assertEquals(CommandDelegation.Mode.DELEGATED, restored.get("squad-2").mode());
        assertEquals(48.0D, restored.get("squad-2").leashBlocks());
        assertFalse(restored.get("squad-2").allowPursuit());
        assertTrue(restored.reclaim("squad-2"));
        assertTrue(restored.acceptsInheritedOrder("squad-2"));
    }

    @Test
    void perSquadSkillPersistsAndLegacyPoliciesDefaultToBalancedSkill() {
        CommandDelegation source = new CommandDelegation();
        assertTrue(source.assign("skilled", CommandDelegation.Mode.AUTONOMOUS,
                "captain", "hold-the-road", 48, true, false, true, 87));
        CommandDelegation restored = new CommandDelegation();
        restored.fromJson(source.toJson());
        assertEquals(87, restored.get("skilled").skill());

        restored.fromJson("{\"format\":\"wf-command-delegation/1\",\"policies\":["
                + "{\"squad\":\"legacy\",\"mode\":\"DELEGATED\",\"commander\":\"captain\","
                + "\"objective\":\"hold\",\"leash\":20,\"engage\":true,\"pursue\":false,\"retreat\":true}]}");
        assertEquals(50, restored.get("legacy").skill());
    }

    @Test
    void invalidSkillCannotBeStored() {
        CommandDelegation delegation = new CommandDelegation();
        assertFalse(delegation.assign("squad", CommandDelegation.Mode.AUTONOMOUS,
                "captain", "hold", 20, true, false, true, -1));
        assertFalse(delegation.assign("squad", CommandDelegation.Mode.AUTONOMOUS,
                "captain", "hold", 20, true, false, true, 101));
    }

    @Test
    void invalidDelegationCannotCreateAnUnboundedCommandLeash() {
        CommandDelegation delegation = new CommandDelegation();
        assertFalse(delegation.assign("squad", CommandDelegation.Mode.DELEGATED,
                "commander", "objective", Double.NaN, true, true, true));
        assertFalse(delegation.assign("squad", CommandDelegation.Mode.DELEGATED,
                "commander", "objective", 100_001, true, true, true));
        assertFalse(delegation.assign("squad", CommandDelegation.Mode.DELEGATED,
                "", "objective", 12, true, true, true));
    }
}
