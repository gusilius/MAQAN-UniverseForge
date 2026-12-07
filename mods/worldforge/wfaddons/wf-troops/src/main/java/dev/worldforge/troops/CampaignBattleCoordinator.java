package dev.worldforge.troops;

import dev.worldforge.army.ArmyEngine;

import java.util.*;

/**
 * Owns strategic encounter offers until an explicit player decision is made.
 * It deliberately does not launch a physical battle or calculate casualties.
 */
public final class CampaignBattleCoordinator {
    private final Map<String, ArmyEngine.TacticalEncounter> encounters = new LinkedHashMap<>();
    private final Map<String, CampaignBattleDecision> decisions = new LinkedHashMap<>();

    /**
     * Registers an encounter once. Repeated strategic ticks refresh the immutable snapshot
     * only while the decision remains pending; a changed snapshot under the same ID is rejected.
     */
    public synchronized CampaignBattleDecision offer(ArmyEngine.TacticalEncounter encounter) {
        Objects.requireNonNull(encounter, "encounter");
        CampaignBattleDecision existing = decisions.get(encounter.id());
        if (existing != null) {
            ArmyEngine.TacticalEncounter prior = encounters.get(encounter.id());
            if (!sameSnapshot(prior, encounter))
                throw new IllegalStateException("campaign encounter snapshot changed while awaiting player choice: "
                        + encounter.id());
            return existing;
        }
        String initiator = encounter.defenderA()
                ? encounter.sideBRealms().values().stream().sorted().findFirst().orElseThrow()
                : encounter.sideARealms().values().stream().sorted().findFirst().orElseThrow();
        String defender = encounter.defenderA()
                ? encounter.sideARealms().values().stream().sorted().findFirst().orElseThrow()
                : encounter.sideBRealms().values().stream().sorted().findFirst().orElseThrow();
        CampaignBattleDecision decision = new CampaignBattleDecision(encounter.id(), initiator, defender);
        encounters.put(encounter.id(), encounter);
        decisions.put(encounter.id(), decision);
        return decision;
    }

    public synchronized CampaignBattleDecision choose(String encounterId, CampaignBattleDecision.Choice choice) {
        CampaignBattleDecision decision = decisions.get(encounterId);
        if (decision == null) throw new IllegalArgumentException("unknown or expired campaign encounter: " + encounterId);
        decision.choose(choice);
        return decision;
    }

    public synchronized ArmyEngine.TacticalEncounter encounter(String encounterId) {
        return encounters.get(encounterId);
    }

    public synchronized CampaignBattleDecision decision(String encounterId) {
        return decisions.get(encounterId);
    }

    public synchronized List<CampaignBattleDecision> pending() {
        return decisions.values().stream().filter(CampaignBattleDecision::pending).toList();
    }

    public synchronized void complete(String encounterId) {
        CampaignBattleDecision decision = decisions.get(encounterId);
        if (decision == null || decision.pending())
            throw new IllegalStateException("only a decided campaign encounter can be completed");
        decisions.remove(encounterId);
        encounters.remove(encounterId);
    }

    public synchronized void clear() {
        encounters.clear();
        decisions.clear();
    }

    private static boolean sameSnapshot(ArmyEngine.TacticalEncounter a, ArmyEngine.TacticalEncounter b) {
        return a != null && a.id().equals(b.id()) && a.day() == b.day() && a.location() == b.location()
                && a.warId().equals(b.warId()) && a.sideAArmyIds().equals(b.sideAArmyIds())
                && a.sideBArmyIds().equals(b.sideBArmyIds()) && a.sideARosters().equals(b.sideARosters())
                && a.sideBRosters().equals(b.sideBRosters()) && a.sideARealms().equals(b.sideARealms())
                && a.sideBRealms().equals(b.sideBRealms()) && a.defenderA() == b.defenderA()
                && Double.compare(a.centerX(), b.centerX()) == 0 && Double.compare(a.centerZ(), b.centerZ()) == 0;
    }
}
