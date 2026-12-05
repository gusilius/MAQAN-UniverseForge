package dev.worldforge.troops;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SquadRosterTest {
    @Test
    void mixedRosterUsesStableTypedIdentitiesAndSurvivesReload() {
        Squads squads = new Squads();
        Squads.Squad squad = squads.create("owner", "Company", java.util.List.of("troop-1", "troop-2"));

        assertTrue(squads.addMember(squad.id,
                new Squads.MemberRef(Squads.MemberKind.CHARACTER, "character-global-id")));
        assertTrue(squads.addMember(squad.id,
                new Squads.MemberRef(Squads.MemberKind.WORKER, "worker-stable-id")));
        assertFalse(squads.addMember(squad.id,
                new Squads.MemberRef(Squads.MemberKind.CHARACTER, "character-global-id")));

        String saved = squads.toJson();
        Squads restored = new Squads();
        restored.fromJson(saved);

        assertEquals(4, restored.memberCount(restored.get(squad.id)));
        assertTrue(restored.rosterOf(squad.id).contains(
                new Squads.MemberRef(Squads.MemberKind.CHARACTER, "character-global-id")));
        assertTrue(restored.rosterOf(squad.id).contains(
                new Squads.MemberRef(Squads.MemberKind.WORKER, "worker-stable-id")));
        assertEquals(2, restored.get(squad.id).members.size(),
                "legacy troop executor projection must remain troop-only");
    }

    @Test
    void legacySquadSaveMigratesTroopsIntoTypedRoster() {
        Squads squads = new Squads();
        squads.fromJson("{\"v\":\"wf-squads/1\",\"counter\":2,\"squads\":["
                + "{\"id\":\"s1\",\"owner\":\"owner\",\"members\":[\"a\",\"b\"]}]}");

        assertEquals(2, squads.memberCount(squads.get("s1")));
        assertEquals(2L, squads.rosterOf("s1").stream()
                .filter(member -> member.kind() == Squads.MemberKind.TROOP).count());
    }

    @Test
    void characterOnlySquadRemainsAfterTroopRemoval() {
        Squads squads = new Squads();
        Squads.Squad squad = squads.create("owner", "Company", java.util.List.of("troop-1"));
        Squads.MemberRef character =
                new Squads.MemberRef(Squads.MemberKind.CHARACTER, "character-id");
        assertTrue(squads.addMember(squad.id, character));

        squads.remove("troop-1");

        assertNotNull(squads.get(squad.id));
        assertEquals(java.util.List.of(character), squads.rosterOf(squad.id));
    }
}
