package dev.worldforge.troops;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CampaignBattleDecisionTest {
    private static CampaignBattleDecision pending() {
        return new CampaignBattleDecision("campaign:42:war:7", "realm-a", "realm-b");
    }

    @Test
    void encounterWaitsForExplicitChoiceAndDoesNotAutoStart() {
        CampaignBattleDecision decision = pending();
        assertTrue(decision.pending());
        assertNull(decision.choice());
        assertEquals(CampaignBattleDecision.State.PENDING, decision.state());
    }

    @Test
    void attackIsAnExplicitTacticalChoice() {
        CampaignBattleDecision decision = pending();
        assertTrue(decision.choose(CampaignBattleDecision.Choice.ATTACK));
        assertEquals(CampaignBattleDecision.State.TACTICAL, decision.state());
        assertEquals(CampaignBattleDecision.Choice.ATTACK, decision.choice());
    }

    @Test
    void autoResolveAndRetreatAreDistinctChoices() {
        CampaignBattleDecision auto = pending();
        auto.choose(CampaignBattleDecision.Choice.AUTO_RESOLVE);
        assertEquals(CampaignBattleDecision.State.AUTO_RESOLVED, auto.state());

        CampaignBattleDecision retreat = pending();
        retreat.choose(CampaignBattleDecision.Choice.RETREAT);
        assertEquals(CampaignBattleDecision.State.WITHDRAWN, retreat.state());
    }

    @Test
    void sameChoiceReplayIsIdempotentAndConflictingChoiceFails() {
        CampaignBattleDecision decision = pending();
        assertTrue(decision.choose(CampaignBattleDecision.Choice.RETREAT));
        assertFalse(decision.choose(CampaignBattleDecision.Choice.RETREAT));
        assertThrows(IllegalStateException.class,
                () -> decision.choose(CampaignBattleDecision.Choice.ATTACK));
    }

    @Test
    void rejectsInvalidEncounterIdentity() {
        assertThrows(IllegalArgumentException.class,
                () -> new CampaignBattleDecision(" ", "realm-a", "realm-b"));
        assertThrows(IllegalArgumentException.class,
                () -> new CampaignBattleDecision("id", "realm-a", "realm-a"));
    }
}
