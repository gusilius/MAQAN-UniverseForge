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
    @Test
    void createMergeAndSplitPreserveMixedCanonicalMembership() {
        Squads squads = new Squads();
        Squads.MemberRef npc = new Squads.MemberRef(Squads.MemberKind.CHARACTER, "npc-global");
        Squads.MemberRef worker = new Squads.MemberRef(Squads.MemberKind.WORKER, "colony:7");
        Squads.Squad first = squads.createMixed("owner", "Mixed", java.util.List.of("soldier-a"), java.util.List.of(npc));
        Squads.Squad second = squads.createMixed("owner", "Workers", java.util.List.of("soldier-b"), java.util.List.of(worker));

        assertTrue(squads.merge(first.id, second.id));
        assertEquals(4, squads.memberCount(first));
        assertEquals(2, first.members.size(), "only military entities enter the troop executor projection");
        assertNull(squads.get(second.id));

        Squads.Squad separated = squads.splitRoster(first.id, java.util.List.of(worker,
                new Squads.MemberRef(Squads.MemberKind.TROOP, "soldier-a")));
        assertNotNull(separated);
        assertEquals(2, squads.memberCount(separated));
        assertEquals(2, squads.memberCount(first));
        assertTrue(separated.members.contains("soldier-a"));
        assertFalse(first.members.contains("soldier-a"));
        assertTrue(squads.rosterOf(separated.id).contains(worker));
    }

    @Test
    void mixedCreateRejectsForeignOwnerWithoutChangingExistingSquads() {
        Squads squads = new Squads();
        Squads.MemberRef npc = new Squads.MemberRef(Squads.MemberKind.CHARACTER, "owned-by-other");
        Squads.Squad foreign = squads.create("other", "Foreign", java.util.List.of("soldier-x"));
        assertTrue(squads.addMember(foreign.id, npc));

        assertThrows(IllegalStateException.class, () -> squads.createMixed(
                "owner", "Invalid", java.util.List.of("soldier-y"), java.util.List.of(npc)));
        assertEquals(java.util.List.of("soldier-x"), foreign.members);
        assertEquals(java.util.List.of(npc), squads.rosterOf(foreign.id).stream()
                .filter(member -> member.kind() != Squads.MemberKind.TROOP).toList());
    }

    @Test
    void directSelectionReclaimsEveryFullySelectedSquadButNotPartialSquads() {
        Squads squads = new Squads();
        Squads.Squad first = squads.create("owner", "First", java.util.List.of("a", "b"));
        Squads.Squad second = squads.create("owner", "Second", java.util.List.of("c", "d"));
        Squads.Squad third = squads.create("owner", "Third", java.util.List.of("e", "f"));
        dev.worldforge.troops.CommandDelegation delegation = new dev.worldforge.troops.CommandDelegation();
        for (Squads.Squad squad : java.util.List.of(first, second, third)) {
            assertTrue(delegation.assign(squad.id, dev.worldforge.troops.CommandDelegation.Mode.DELEGATED,
                    "commander-" + squad.id, "guard", 48, true, false, true));
        }

        java.util.List<String> fullSelection =
                squads.fullySelectedSquadIds("owner", java.util.List.of("a", "b", "c", "d", "a"));
        assertEquals(java.util.List.of(first.id, second.id), fullSelection);
        for (String squadId : fullSelection) assertTrue(delegation.reclaim(squadId));

        assertEquals(dev.worldforge.troops.CommandDelegation.Mode.PLAYER_DIRECT,
                delegation.get(first.id).mode());
        assertEquals(dev.worldforge.troops.CommandDelegation.Mode.PLAYER_DIRECT,
                delegation.get(second.id).mode());
        assertEquals(dev.worldforge.troops.CommandDelegation.Mode.DELEGATED,
                delegation.get(third.id).mode(),
                "a squad outside the selection must retain its delegated authority");

        assertEquals(java.util.List.of(first.id),
                squads.fullySelectedSquadIds("owner", java.util.List.of("a", "b", "c")));
    }

    @Test
    void lockedFormationSurvivesSaveReloadAndSquadSplit() {
        Squads squads = new Squads();
        Squads.Squad original = squads.create("owner", "Line", java.util.List.of("a", "b", "c", "d"));
        original.formation = Formations.Type.LINE;
        original.formationLocked = true;
        original.yaw = 90.0D;

        Squads restored = new Squads();
        restored.fromJson(squads.toJson());
        Squads.Squad loaded = restored.get(original.id);
        assertNotNull(loaded);
        assertEquals(Formations.Type.LINE, loaded.formation);
        assertTrue(loaded.formationLocked);
        assertEquals(90.0D, loaded.yaw);

        Squads.Squad separated = restored.split(loaded, java.util.List.of("a", "b"));
        assertNotNull(separated);
        assertTrue(separated.formationLocked);
        assertEquals(Formations.Type.LINE, separated.formation);
        assertTrue(loaded.formationLocked,
                "the remaining squad must retain its own anchored formation");
    }

    @Test
    void formationSpacingSurvivesSaveReloadSplitAndMergeCompatibility() {
        Squads squads = new Squads();
        Squads.Squad compact = squads.create("owner", "Compact", java.util.List.of("a", "b"));
        compact.formation = Formations.Type.LINE;
        compact.formationSpacing = 1.42D;
        compact.formationLocked = true;

        Squads restored = new Squads();
        restored.fromJson(squads.toJson());
        Squads.Squad loaded = restored.get(compact.id);
        assertEquals(1.42D, loaded.formationSpacing, 1.0e-9D);

        Squads.Squad separated = restored.split(loaded, java.util.List.of("a"));
        assertNotNull(separated);
        assertEquals(1.42D, separated.formationSpacing, 1.0e-9D);
        assertEquals(1.42D, loaded.formationSpacing, 1.0e-9D);

        Squads legacy = new Squads();
        legacy.fromJson("{\"v\":\"wf-squads/1\",\"counter\":2,\"squads\":["
                + "{\"id\":\"s1\",\"owner\":\"owner\",\"members\":[\"a\"]}]}");
        assertEquals(1.7D, legacy.get("s1").formationSpacing, 1.0e-9D,
                "old saves retain the historical default spacing");
    }

    @Test
    void formationLockDefaultsOffForLegacySquadSaves() {
        Squads squads = new Squads();
        squads.fromJson("{\"v\":\"wf-squads/1\",\"counter\":2,\"squads\":["
                + "{\"id\":\"s1\",\"owner\":\"owner\",\"members\":[\"a\",\"b\"]}]}");
        assertNotNull(squads.get("s1"));
        assertFalse(squads.get("s1").formationLocked);
    }

    @Test
    void stableFormationSlotsSurviveReloadSplitAndMergeWithoutCollisions() {
        Squads squads = new Squads();
        Squads.Squad first = squads.create("owner", "First", java.util.List.of("a", "b", "c"));
        Squads.Squad second = squads.create("owner", "Second", java.util.List.of("d", "e"));
        Squads.MemberRef npc = new Squads.MemberRef(Squads.MemberKind.CHARACTER, "npc-global");
        Squads.MemberRef worker = new Squads.MemberRef(Squads.MemberKind.WORKER, "colony:worker-7");
        assertTrue(squads.addMember(first.id, npc));
        assertTrue(squads.addMember(first.id, worker));

        int a = squads.ensureFormationSlot(first.id,
                new Squads.MemberRef(Squads.MemberKind.TROOP, "a"));
        int b = squads.ensureFormationSlot(first.id,
                new Squads.MemberRef(Squads.MemberKind.TROOP, "b"));
        int n = squads.ensureFormationSlot(first.id, npc);
        int w = squads.ensureFormationSlot(first.id, worker);
        assertEquals(a, squads.ensureFormationSlot(first.id,
                new Squads.MemberRef(Squads.MemberKind.TROOP, "a")));
        assertEquals(4, java.util.Set.of(a, b, n, w).size());

        Squads restored = new Squads();
        restored.fromJson(squads.toJson());
        assertEquals(a, restored.ensureFormationSlot(first.id,
                new Squads.MemberRef(Squads.MemberKind.TROOP, "a")));
        assertEquals(n, restored.ensureFormationSlot(first.id, npc));
        assertEquals(w, restored.ensureFormationSlot(first.id, worker));

        Squads.Squad separated = restored.splitRoster(first.id, java.util.List.of(worker,
                new Squads.MemberRef(Squads.MemberKind.TROOP, "a")));
        assertNotNull(separated);
        assertEquals(a, restored.ensureFormationSlot(separated.id,
                new Squads.MemberRef(Squads.MemberKind.TROOP, "a")));
        assertEquals(w, restored.ensureFormationSlot(separated.id, worker));
        assertEquals(b, restored.ensureFormationSlot(first.id,
                new Squads.MemberRef(Squads.MemberKind.TROOP, "b")));

        int d = restored.ensureFormationSlot(second.id,
                new Squads.MemberRef(Squads.MemberKind.TROOP, "d"));
        assertTrue(restored.merge(first.id, second.id));
        Squads.Squad merged = restored.get(first.id);
        assertNotNull(merged);
        int mergedD = restored.ensureFormationSlot(first.id,
                new Squads.MemberRef(Squads.MemberKind.TROOP, "d"));
        assertEquals(b, restored.ensureFormationSlot(first.id,
                new Squads.MemberRef(Squads.MemberKind.TROOP, "b")));
        assertEquals(n, restored.ensureFormationSlot(first.id, npc));
        assertNotEquals(b, mergedD, "merged member must not collide with retained squad slots");
        assertNotEquals(n, mergedD, "merged member must not collide with NPC slot");
        assertEquals(5, merged.formationSlots.size(),
                "normalizing a merged canonical roster assigns stable slots to every participant");
        assertEquals(5, new java.util.HashSet<>(merged.formationSlots.values()).size(),
                "all merged participants must own distinct persistent slots");
        assertEquals(a, restored.ensureFormationSlot(separated.id,
                new Squads.MemberRef(Squads.MemberKind.TROOP, "a")));
        assertEquals(w, restored.ensureFormationSlot(separated.id, worker));
        assertEquals(merged.formationSlots.size(),
                new java.util.HashSet<>(merged.formationSlots.values()).size(),
                "merged squad slots must not overlap");
    }

    @Test
    void formationArrivalRequiresEveryMemberToReachTheirOwnSlot() {
        java.util.List<double[]> targets = java.util.List.of(
                new double[]{0.0, 0.0}, new double[]{2.0, 0.0}, new double[]{4.0, 0.0});
        java.util.List<double[]> aligned = java.util.List.of(
                new double[]{0.2, 0.1}, new double[]{2.1, 0.1}, new double[]{3.9, -0.1});
        assertTrue(Formations.allArrived(targets, aligned, 0.5));

        java.util.List<double[]> oneStraggler = java.util.List.of(
                new double[]{0.0, 0.0}, new double[]{2.0, 0.0}, new double[]{12.0, 0.0});
        assertFalse(Formations.allArrived(targets, oneStraggler, 1.25),
                "one distant member must keep the formation in reform state");
        assertFalse(Formations.allArrived(targets, aligned.subList(0, 2), 0.5),
                "partial loaded roster cannot confirm whole formation arrival");
        assertFalse(Formations.allArrived(targets,
                java.util.List.of(new double[]{0.0, 0.0}, new double[]{Double.NaN, 0.0},
                        new double[]{4.0, 0.0}), 0.5),
                "invalid coordinates cannot complete a formation");
    }

    @Test
    void lineCombatLeashAllowsLocalContactButPreventsLongPursuit() {
        assertTrue(Formations.withinLeash(0, 0, 3, 4, 5),
                "targets on the formation's local combat perimeter remain engageable");
        assertFalse(Formations.withinLeash(0, 0, 5.01, 0, 5),
                "a target beyond the leash must not pull a soldier out of formation");
        assertFalse(Formations.withinLeash(Double.NaN, 0, 0, 0, 5));
        assertFalse(Formations.withinLeash(0, 0, 0, 0, -1));
    }

    @Test
    void splitAndMergePreserveActiveOrdersWithoutSilentlyOverwritingConflicts() {
        Squads squads = new Squads();
        Squads.Squad source = squads.create("owner", "Mixed", java.util.List.of("a", "b"));
        source.queue.addLast(new Squads.Order(Squads.Kind.MOVE, 12, 18, ""));
        source.queue.addLast(new Squads.Order(Squads.Kind.ATTACK_MOVE, 24, 30, ""));
        Squads.MemberRef npc = new Squads.MemberRef(Squads.MemberKind.CHARACTER, "npc");
        assertTrue(squads.addMember(source.id, npc));

        Squads.Squad separated = squads.splitRoster(source.id, java.util.List.of(npc));
        assertNotNull(separated);
        assertEquals(java.util.List.copyOf(source.queue), java.util.List.copyOf(separated.queue),
                "split members inherit the active order and queued route");

        Squads.Squad idle = squads.create("owner", "Reinforcements", java.util.List.of("c"));
        assertTrue(squads.merge(source.id, idle.id));
        assertEquals(java.util.List.copyOf(source.queue),
                java.util.List.copyOf(squads.get(source.id).queue),
                "merging an idle squad must not clear the recipient's order queue");

        Squads.Squad conflicting = squads.create("owner", "Conflicting", java.util.List.of("d"));
        conflicting.queue.addLast(new Squads.Order(Squads.Kind.RETREAT, 0, 0, ""));
        int originalSize = squads.memberCount(squads.get(source.id));
        assertFalse(squads.merge(source.id, conflicting.id),
                "conflicting active orders must require an explicit player decision");
        assertEquals(originalSize, squads.memberCount(squads.get(source.id)),
                "rejected merge must not partially mutate either roster");
        assertNotNull(squads.get(conflicting.id));
    }

    @Test
    void mergeRejectsDifferentPersistentFormationAndCommanderWithoutMutation() {
        Squads squads = new Squads();
        Squads.Squad first = squads.create("owner", "First", java.util.List.of("a"));
        Squads.Squad second = squads.create("owner", "Second", java.util.List.of("b"));
        first.formationLocked = true;
        first.formation = Formations.Type.LINE;
        first.cx = 10;
        first.yaw = 90;
        second.formationLocked = true;
        second.formation = Formations.Type.WEDGE;
        second.cx = 100;
        second.yaw = 180;

        assertFalse(squads.merge(first.id, second.id));
        assertEquals(1, squads.memberCount(first));
        assertEquals(1, squads.memberCount(second));
        assertEquals(Formations.Type.LINE, first.formation);
        assertEquals(Formations.Type.WEDGE, second.formation);

        first.formationLocked = false;
        second.formationLocked = false;
        assertTrue(squads.appointLeader(first.id, "commander-a", false, 2));
        assertTrue(squads.appointLeader(second.id, "commander-b", false, 3));
        assertFalse(squads.merge(first.id, second.id),
                "two distinct appointed commanders cannot be silently collapsed into one");
        assertEquals("commander-a", first.leaderCharacterId);
        assertEquals("commander-b", second.leaderCharacterId);
    }

    @Test
    void invalidPersistedFormationSlotDoesNotExhaustAvailableSlots() {
        Squads squads = new Squads();
        Squads.Squad squad = squads.create("owner", "Line", java.util.List.of("a", "b"));
        squad.formationSlots.put("TROOP:legacy-corrupt", Squads.MAX_SIZE + 500);
        int allocated = squads.ensureFormationSlot(squad.id,
                new Squads.MemberRef(Squads.MemberKind.TROOP, "b"));
        assertEquals(1, allocated,
                "out-of-range persisted values must not block the first valid slot");
        assertEquals(Squads.MAX_SIZE + 500, squad.formationSlots.get("TROOP:legacy-corrupt"),
                "the allocator must ignore corrupt legacy data without rewriting unrelated identities");
    }


    @Test
    void partialSelectionOverlayRetainsCanonicalFormationSlots() {
        Squads squads = new Squads();
        Squads.Squad canonical = squads.create("owner", "Company", java.util.List.of("a", "b", "c", "d"));
        int a = squads.ensureFormationSlot(canonical.id,
                new Squads.MemberRef(Squads.MemberKind.TROOP, "a"));
        int b = squads.ensureFormationSlot(canonical.id,
                new Squads.MemberRef(Squads.MemberKind.TROOP, "b"));
        int cSlot = squads.ensureFormationSlot(canonical.id,
                new Squads.MemberRef(Squads.MemberKind.TROOP, "c"));
        int d = squads.ensureFormationSlot(canonical.id,
                new Squads.MemberRef(Squads.MemberKind.TROOP, "d"));

        Squads.Squad overlay = squads.commandUnits("owner", java.util.List.of("a", "c"),
                new Squads.Order(Squads.Kind.MOVE, 20, 30, ""), false);
        assertNotNull(overlay);
        assertTrue(overlay.transientSelection);
        assertEquals(2, overlay.members.size());
        assertEquals(4, overlay.formationSlots.size(),
                "temporary selection reserves unselected canonical members' slots");
        assertEquals(a, squads.ensureFormationSlot(overlay.id,
                new Squads.MemberRef(Squads.MemberKind.TROOP, "a")));
        assertEquals(b, squads.ensureFormationSlot(overlay.id,
                new Squads.MemberRef(Squads.MemberKind.TROOP, "b")));
        assertEquals(cSlot, squads.ensureFormationSlot(overlay.id,
                new Squads.MemberRef(Squads.MemberKind.TROOP, "c")));
        assertEquals(d, squads.ensureFormationSlot(overlay.id,
                new Squads.MemberRef(Squads.MemberKind.TROOP, "d")));
        assertEquals(java.util.List.of("a", "b", "c", "d"), canonical.members,
                "temporary selection must not change permanent membership");
    }


    @Test
    void mixedPartialOverlayReservesCanonicalSlotsAndAllocatesStandaloneMember() {
        Squads squads = new Squads();
        Squads.Squad canonical = squads.create("owner", "Mixed", java.util.List.of("a", "b"));
        Squads.MemberRef npc = new Squads.MemberRef(Squads.MemberKind.CHARACTER, "npc-canonical");
        assertTrue(squads.addMember(canonical.id, npc));
        int a = squads.ensureFormationSlot(canonical.id,
                new Squads.MemberRef(Squads.MemberKind.TROOP, "a"));
        int b = squads.ensureFormationSlot(canonical.id,
                new Squads.MemberRef(Squads.MemberKind.TROOP, "b"));
        int n = squads.ensureFormationSlot(canonical.id, npc);
        Squads.MemberRef standalone = new Squads.MemberRef(Squads.MemberKind.EXTERNAL_MOB, "mob-standalone");

        Squads.Squad overlay = squads.commandMixedUnits("owner", java.util.List.of("a"),
                java.util.List.of(standalone), java.util.Map.of(standalone, "physical-mob"),
                new Squads.Order(Squads.Kind.MOVE, 24, 32, ""), false);

        assertNotNull(overlay);
        assertTrue(overlay.transientSelection);
        assertEquals(2, overlay.roster.size());
        assertEquals(4, overlay.formationSlots.size(),
                "overlay must reserve every canonical source slot and allocate one standalone slot");
        assertEquals(a, squads.ensureFormationSlot(overlay.id,
                new Squads.MemberRef(Squads.MemberKind.TROOP, "a")));
        assertEquals(b, squads.ensureFormationSlot(overlay.id,
                new Squads.MemberRef(Squads.MemberKind.TROOP, "b")));
        assertEquals(n, squads.ensureFormationSlot(overlay.id, npc));
        assertEquals(4, new java.util.HashSet<>(overlay.formationSlots.values()).size(),
                "selected and reserved slots must remain collision-free");
        assertEquals(java.util.List.of("a", "b"), canonical.members);
        assertTrue(squads.rosterOf(canonical.id).contains(npc),
                "temporary mixed selection must not rewrite canonical membership");
    }

    @Test
    void multiSquadBattleGroupIsOneTemporaryControllerAndKeepsBaseSquads() {
        Squads squads = new Squads();
        Squads.Squad first = squads.create("owner", "First", java.util.List.of("a", "b"));
        Squads.Squad second = squads.create("owner", "Second", java.util.List.of("c", "d"));
        first.formation = dev.worldforge.troops.Formations.Type.LINE;
        second.formation = dev.worldforge.troops.Formations.Type.BLOCK;
        first.formationColumns = 2;
        second.formationColumns = 1;

        Squads.Squad group = squads.commandBattleGroup("owner",
                java.util.List.of("a", "b", "c", "d"),
                new Squads.Order(Squads.Kind.REFORM, 40, 50, ""));

        assertNotNull(group);
        assertTrue(group.transientSelection);
        assertEquals(java.util.List.of("a", "b", "c", "d"), group.members);
        assertSame(first, squads.squadOf("a"));
        assertSame(second, squads.squadOf("c"));
        assertEquals(dev.worldforge.troops.Formations.Type.LINE, first.formation);
        assertEquals(dev.worldforge.troops.Formations.Type.BLOCK, second.formation);
        assertTrue(squads.controlledMembers(first).isEmpty());
        assertTrue(squads.controlledMembers(second).isEmpty());

        group.deploymentSlots.put("a", new double[]{39.5D, 50.5D, 64.0D});
        group.deploymentSlots.put("c", new double[]{41.5D, 50.5D, 64.0D});
        assertEquals(2, group.deploymentSlots.size());
        assertFalse(squads.toJson().contains(group.id),
                "ephemeral battle groups must never be persisted as duplicate permanent squads");
    }

    @Test
    void commandUnitsCombinesMultipleFullySelectedSquadsIntoOneTemporaryController() {
        Squads squads = new Squads();
        Squads.Squad first = squads.create("owner", "First", java.util.List.of("a", "b"));
        Squads.Squad second = squads.create("owner", "Second", java.util.List.of("c", "d"));
        Squads.Order order = new Squads.Order(Squads.Kind.MOVE, 32, 48, "");

        Squads.Squad group = squads.commandUnits("owner",
                java.util.List.of("a", "b", "c", "d"), order, false);

        assertNotNull(group);
        assertTrue(group.transientSelection,
                "a multi-squad selection must have one temporary command authority");
        assertEquals(java.util.List.of("a", "b", "c", "d"), group.members);
        assertEquals(order, group.current());
        assertTrue(squads.controlledMembers(first).isEmpty(),
                "permanent controller must not compete with the temporary group");
        assertTrue(squads.controlledMembers(second).isEmpty(),
                "second permanent controller must also yield command authority");
        assertSame(first, squads.squadOf("a"));
        assertSame(second, squads.squadOf("c"));
        assertFalse(squads.toJson().contains(group.id),
                "temporary controller must not be persisted as a new permanent squad");
    }

    @Test
    void temporaryBattleGroupAppearsInOwnerSnapshotWithExactRecipientsAndOrigins() {
        Squads squads = new Squads();
        Squads.Squad first = squads.create("owner", "First company", java.util.List.of("a", "b"));
        Squads.Squad second = squads.create("owner", "Second company", java.util.List.of("c", "d"));

        Squads.Squad group = squads.commandBattleGroup("owner",
                java.util.List.of("a", "c", "d"),
                new Squads.Order(Squads.Kind.MOVE, 20, 30, ""));
        String snapshot = squads.viewCardsJson("owner");

        assertTrue(group.transientSelection);
        assertTrue(snapshot.contains("\"transient\":true"));
        assertTrue(snapshot.contains("\"state\":\"ACCEPTED\""));
        assertTrue(snapshot.contains("\"id\":\"a\""));
        assertTrue(snapshot.contains("\"id\":\"c\""));
        assertTrue(snapshot.contains("\"source\":\"First company\""));
        assertTrue(snapshot.contains("\"source\":\"Second company\""));
        assertFalse(squads.viewCardsJson("another-owner").contains(group.id));
        assertTrue(squads.controlledMembers(first).isEmpty());
        assertTrue(squads.controlledMembers(second).isEmpty());
        assertSame(first, squads.squadOf("a"));
        assertSame(second, squads.squadOf("c"));
    }

    @Test
    void completedTemporaryGroupRemainsVisibleButLeavesExecutionLoop() {
        Squads squads = new Squads();
        Squads.Squad permanent = squads.create("owner", "Company", java.util.List.of("a", "b"));
        Squads.Squad group = squads.commandBattleGroup("owner", java.util.List.of("a", "b"),
                new Squads.Order(Squads.Kind.MOVE, 20, 30, ""));

        squads.completeCurrent(group.id);

        assertTrue(group.finishedTransient);
        assertEquals("COMPLETED", group.executionState);
        assertTrue(squads.viewCardsJson("owner").contains(group.id),
                "terminal feedback remains visible until the next explicit command selection");
        assertFalse(squads.executionSquads().contains(group),
                "completed overlays must not keep consuming controller budget");
        assertTrue(squads.controlledMembers(permanent).isEmpty(),
                "completed temporary recipients remain detached until a permanent squad order");
    }

    @Test
    void playerBodyCanOnlyJoinAnEphemeralMixedCommandAndNeverCanonicalRoster() {
        Squads squads = new Squads();
        Squads.Squad canonical = squads.create("owner", "Company", java.util.List.of("troop-1"));
        Squads.MemberRef player = new Squads.MemberRef(Squads.MemberKind.PLAYER_BODY,
                "00000000-0000-0000-0000-000000000021");
        assertFalse(squads.addMember(canonical.id, player),
                "the physical player body must never become permanent squad membership");

        Squads.Squad overlay = squads.commandMixedUnits("owner", java.util.List.of("troop-1"),
                java.util.List.of(player), java.util.Map.of(player, player.id()),
                new Squads.Order(Squads.Kind.MOVE, 20, 30, ""), false);
        assertNotNull(overlay);
        assertTrue(overlay.transientSelection);
        assertTrue(overlay.roster.contains(player));
        assertFalse(squads.rosterOf(canonical.id).contains(player));
        assertTrue(squads.controlledRosterMembers(canonical).isEmpty());

        squads.completeCurrent(overlay.id);

        assertTrue(overlay.finishedTransient);
        assertFalse(squads.rosterOf(canonical.id).contains(player));
        assertEquals(1, squads.memberCount(canonical));
    }

    @Test
    void rejectedCharacterParticipantIsTerminalForMixedOrderQueue() {
        Squads squads = new Squads();
        Squads.Squad squad = squads.create("owner", "Mixed", java.util.List.of("troop-1"));
        Squads.MemberRef character = new Squads.MemberRef(Squads.MemberKind.CHARACTER, "character-1");
        assertTrue(squads.addMember(squad.id, character));
        long generation = squad.orderGeneration();
        squads.setParticipantFeedback(squad.id, character, generation,
                new Squads.ParticipantFeedback("REJECTED", "player unavailable", true, false, true, -1.0D));
        assertTrue(squads.nonTroopParticipantsComplete(squad, Squads.Kind.MOVE));
    }

    @Test
    void mixedTransientGroupOwnsTypedRecipientsAndRestoresCanonicalControl() {
        Squads squads = new Squads();
        Squads.MemberRef character = new Squads.MemberRef(Squads.MemberKind.CHARACTER, "char-global-1");
        Squads.MemberRef worker = new Squads.MemberRef(Squads.MemberKind.WORKER, "colony-2:worker-7");
        Squads.MemberRef external = new Squads.MemberRef(Squads.MemberKind.EXTERNAL_MOB,
                "00000000-0000-0000-0000-000000000007");
        Squads.Squad canonical = squads.createMixed("owner", "Mixed", java.util.List.of("troop-1"),
                java.util.List.of(character, worker, external));
        java.util.Map<Squads.MemberRef, String> physical = java.util.Map.of(
                character, "00000000-0000-0000-0000-000000000011",
                worker, "00000000-0000-0000-0000-000000000012",
                external, external.id());

        Squads.Squad overlay = squads.commandBattleGroup("owner", java.util.List.of("troop-1"),
                java.util.List.of(character, worker, external), physical,
                new Squads.Order(Squads.Kind.MOVE, 40, 50, ""));

        assertTrue(overlay.transientSelection);
        assertEquals(4, overlay.roster.size());
        assertEquals(java.util.Set.of("troop-1"), java.util.Set.copyOf(canonical.members));
        assertEquals(4, squads.controlledRosterMembers(overlay).size());
        assertTrue(squads.controlledRosterMembers(canonical).isEmpty());
        String snapshot = squads.viewCardsJson("owner");
        assertTrue(snapshot.contains("CHARACTER"));
        assertTrue(snapshot.contains("WORKER"));
        assertTrue(snapshot.contains("EXTERNAL_MOB"));
        assertTrue(snapshot.contains("00000000-0000-0000-0000-000000000011"));
        assertTrue(snapshot.contains("colony-2:worker-7"));

        squads.completeCurrent(overlay.id);

        assertTrue(overlay.finishedTransient);
        assertEquals("COMPLETED", overlay.executionState);
        assertEquals(4, squads.controlledRosterMembers(canonical).size());
        assertTrue(squads.controlledRosterMembers(overlay).isEmpty());
        assertEquals(4, canonical.roster.size());
    }

    @Test
    void transientBattleGroupCanBeReplacedByNewSelectionWithoutChangingCanonicalRoster() {
        Squads squads = new Squads();
        Squads.Squad canonical = squads.create("owner", "Company", java.util.List.of("a", "b", "c"));
        Squads.Squad first = squads.commandBattleGroup("owner", java.util.List.of("a", "b"),
                new Squads.Order(Squads.Kind.REFORM, 10, 10, ""));
        assertNotNull(first);
        Squads.Squad second = squads.commandBattleGroup("owner", java.util.List.of("b", "c"),
                new Squads.Order(Squads.Kind.REFORM, 20, 20, ""));
        assertNotNull(second);
        assertEquals(java.util.List.of("a", "b", "c"), canonical.members);
        assertSame(canonical, squads.squadOf("a"));
        assertSame(canonical, squads.squadOf("b"));
        assertSame(canonical, squads.squadOf("c"));
        assertTrue(squads.controlledMembers(canonical).isEmpty());
        assertEquals(java.util.Set.of("b", "c"), new java.util.HashSet<>(second.members));
    }

    @Test
    void removingMixedMemberReleasesOnlyItsCanonicalFormationSlot() {
        Squads squads = new Squads();
        Squads.Squad squad = squads.create("owner", "Mixed", java.util.List.of("soldier"));
        Squads.MemberRef npc = new Squads.MemberRef(Squads.MemberKind.CHARACTER, "npc");
        Squads.MemberRef worker = new Squads.MemberRef(Squads.MemberKind.WORKER, "colony:worker");
        assertTrue(squads.addMember(squad.id, npc));
        assertTrue(squads.addMember(squad.id, worker));
        int npcSlot = squads.ensureFormationSlot(squad.id, npc);
        int workerSlot = squads.ensureFormationSlot(squad.id, worker);

        assertTrue(squads.removeMember(squad.id, npc));
        assertFalse(squad.formationSlots.containsKey("CHARACTER:npc"));
        assertEquals(workerSlot, squads.ensureFormationSlot(squad.id, worker));
        assertEquals(npcSlot, squads.ensureFormationSlot(squad.id,
                new Squads.MemberRef(Squads.MemberKind.CHARACTER, "replacement")),
                "the allocator reuses the first released slot without shifting others");
        assertNotEquals(npcSlot, workerSlot);
        assertTrue(squad.members.contains("soldier"));
        assertTrue(squad.roster.contains(worker));
    }


    @Test
    void duplicatePersistedFormationSlotsAreRepairedInRosterOrder() {
        Squads squads = new Squads();
        Squads.Squad squad = squads.create("owner", "Line", java.util.List.of("a", "b", "c"));
        squad.formationSlots.put("TROOP:a", 2);
        squad.formationSlots.put("TROOP:b", 2);
        squad.formationSlots.put("TROOP:c", 5);

        assertEquals(2, squads.ensureFormationSlot(squad.id,
                new Squads.MemberRef(Squads.MemberKind.TROOP, "a")));
        assertEquals(0, squads.ensureFormationSlot(squad.id,
                new Squads.MemberRef(Squads.MemberKind.TROOP, "b")),
                "later duplicate must receive first free slot");
        assertEquals(5, squads.ensureFormationSlot(squad.id,
                new Squads.MemberRef(Squads.MemberKind.TROOP, "c")),
                "unrelated valid slots must remain unchanged");
        assertEquals(3, new java.util.HashSet<>(squad.formationSlots.values()).size());
    }

    @Test
    void capturedFortTransfersOnlyItsSurvivingMembersAndPreservesMixedFieldSquad() {
        Squads squads = new Squads();
        Squads.Squad field = squads.create("defender-player", "Mixed field company",
                java.util.List.of("guard-a", "guard-b", "field-soldier"));
        field.realm = "realm-defender";
        Squads.MemberRef worker = new Squads.MemberRef(Squads.MemberKind.WORKER, "colony:worker-1");
        assertTrue(squads.addMember(field.id, worker));
        int oldSlot = squads.ensureFormationSlot(field.id,
                new Squads.MemberRef(Squads.MemberKind.TROOP, "guard-a"));
        int fieldSlot = squads.ensureFormationSlot(field.id,
                new Squads.MemberRef(Squads.MemberKind.TROOP, "field-soldier"));

        int changed = squads.transferTroopSquads(
                java.util.List.of("guard-a", "guard-b"), "fort:7", "realm-attacker");
        assertEquals(1, changed);
        Squads.Squad transferred = squads.squadOf("guard-a");
        assertNotNull(transferred);
        assertNotSame(field, transferred);
        assertEquals("fort:7", transferred.owner);
        assertEquals("realm-attacker", transferred.realm);
        assertEquals(java.util.List.of("guard-a", "guard-b"), transferred.members);
        assertEquals(oldSlot, squads.ensureFormationSlot(transferred.id,
                new Squads.MemberRef(Squads.MemberKind.TROOP, "guard-a")));

        assertEquals(java.util.List.of("field-soldier"), field.members);
        assertEquals(java.util.Set.of(worker,
                new Squads.MemberRef(Squads.MemberKind.TROOP, "field-soldier")),
                new java.util.HashSet<>(squads.rosterOf(field.id)),
                "the remaining field soldier and worker must stay in the original mixed squad");
        assertEquals(fieldSlot, squads.ensureFormationSlot(field.id,
                new Squads.MemberRef(Squads.MemberKind.TROOP, "field-soldier")));

        Squads restored = new Squads();
        restored.fromJson(squads.toJson());
        assertEquals("fort:7", restored.squadOf("guard-a").owner);
        assertEquals("realm-attacker", restored.squadOf("guard-b").realm);
        assertEquals("defender-player", restored.squadOf("field-soldier").owner);
        assertTrue(restored.rosterOf(field.id).contains(worker));
    }

    @Test
    void completeCapturedSquadTransfersInPlaceWithoutChangingItsFormation() {
        Squads squads = new Squads();
        Squads.Squad guards = squads.create("old-owner", "Gate guards",
                java.util.List.of("guard-1", "guard-2"));
        guards.realm = "old-realm";
        guards.formation = Formations.Type.LINE;
        guards.formationLocked = true;
        int slot = squads.ensureFormationSlot(guards.id,
                new Squads.MemberRef(Squads.MemberKind.TROOP, "guard-1"));

        assertEquals(1, squads.transferTroopSquads(
                java.util.List.of("guard-1", "guard-2"), "fort:3", "new-realm"));
        assertSame(guards, squads.squadOf("guard-1"));
        assertEquals("fort:3", guards.owner);
        assertEquals("new-realm", guards.realm);
        assertEquals(Formations.Type.LINE, guards.formation);
        assertTrue(guards.formationLocked);
        assertEquals(slot, squads.ensureFormationSlot(guards.id,
                new Squads.MemberRef(Squads.MemberKind.TROOP, "guard-1")));
    }



    @Test
    void externalMobModelIdentityAndMixedRosterSurviveRepeatedSaveReload() {
        Squads squads = new Squads();
        Squads.Squad squad = squads.create("owner", "Cross-mod company", java.util.List.of("vanilla-soldier"));
        Squads.MemberRef zombie = new Squads.MemberRef(Squads.MemberKind.EXTERNAL_MOB,
                "8d4e4d3b-0d3c-4d2b-9a6f-efc02a2f5e71");
        Squads.MemberRef modded = new Squads.MemberRef(Squads.MemberKind.EXTERNAL_MOB,
                "2c7a9b81-6e54-4c0d-9f31-1b4a6d8e2f90");
        assertTrue(squads.addMember(squad.id, zombie));
        assertTrue(squads.addMember(squad.id, modded));
        squad.formation = Formations.Type.WEDGE;
        squad.formationLocked = true;
        int zombieSlot = squads.ensureFormationSlot(squad.id, zombie);
        int moddedSlot = squads.ensureFormationSlot(squad.id, modded);
        squad.queue.addLast(new Squads.Order(Squads.Kind.MOVE, 42, 64, ""));

        Squads firstReload = new Squads();
        firstReload.fromJson(squads.toJson());
        Squads.Squad first = firstReload.get(squad.id);
        assertNotNull(first);
        assertTrue(firstReload.rosterOf(squad.id).containsAll(java.util.List.of(zombie, modded)));
        assertEquals(zombieSlot, firstReload.ensureFormationSlot(squad.id, zombie));
        assertEquals(moddedSlot, firstReload.ensureFormationSlot(squad.id, modded));
        assertTrue(first.formationLocked);
        assertEquals(Formations.Type.WEDGE, first.formation);
        assertEquals(Squads.Kind.MOVE, first.current().kind());

        Squads secondReload = new Squads();
        secondReload.fromJson(firstReload.toJson());
        assertTrue(secondReload.rosterOf(squad.id).containsAll(java.util.List.of(zombie, modded)));
        assertEquals(zombieSlot, secondReload.ensureFormationSlot(squad.id, zombie));
        assertEquals(moddedSlot, secondReload.ensureFormationSlot(squad.id, modded));
        assertEquals(1, secondReload.get(squad.id).members.size(),
                "external model identities must never leak into the physical TroopEntity projection");
    }

    @Test
    void externalMobRosterIdentityAndOrdersSurviveSquadSaveReload() {
        Squads squads = new Squads();
        Squads.Squad squad = squads.create("owner", "Modded company", java.util.List.of("soldier-1"));
        Squads.MemberRef mob = new Squads.MemberRef(Squads.MemberKind.EXTERNAL_MOB,
                "8d4e4d3b-0d3c-4d2b-9a6f-efc02a2f5e71");
        assertTrue(squads.addMember(squad.id, mob));
        squad.queue.addLast(new Squads.Order(Squads.Kind.ATTACK, 0, 0,
                "3b4a2b7e-1d8c-4c6d-a0b8-5ef18d12a8b2"));

        Squads restored = new Squads();
        restored.fromJson(squads.toJson());
        Squads.Squad loaded = restored.get(squad.id);
        assertNotNull(loaded);
        assertTrue(restored.rosterOf(squad.id).contains(mob));
        assertEquals(Squads.Kind.ATTACK, loaded.current().kind());
        assertEquals("3b4a2b7e-1d8c-4c6d-a0b8-5ef18d12a8b2", loaded.current().target());

        assertTrue(restored.removeMember(squad.id, mob));
        assertFalse(restored.rosterOf(squad.id).contains(mob));
        assertEquals(1, loaded.members.size(),
                "releasing the external mob must not remove the native troop from the squad");
    }


    @Test
    void rosterBulkMutationsInvalidateSlotsAndPruneRemovedIdentities() {
        Squads squads = new Squads();
        Squads.Squad squad = squads.create("owner", "Roster", java.util.List.of("a", "b", "c", "d"));
        java.util.Map<String, Integer> original = new java.util.LinkedHashMap<>();
        for (String id : java.util.List.of("a", "b", "c", "d")) {
            original.put(id, squads.ensureFormationSlot(squad.id,
                    new Squads.MemberRef(Squads.MemberKind.TROOP, id)));
        }

        squad.roster.removeIf(member -> member.id().equals("b"));
        assertEquals(-1, squads.formationSlot(squad.id,
                new Squads.MemberRef(Squads.MemberKind.TROOP, "b")));
        int replacement = squads.ensureFormationSlot(squad.id,
                new Squads.MemberRef(Squads.MemberKind.TROOP, "replacement"));
        assertEquals(original.get("b"), replacement,
                "bulk removal must release the removed member's lowest stable slot");

        squad.roster.subList(0, 1).clear();
        int remaining = squads.ensureFormationSlot(squad.id,
                new Squads.MemberRef(Squads.MemberKind.TROOP, "replacement-2"));
        assertEquals(original.get("a"), remaining,
                "sub-list mutations must invalidate roster slots too");

        squad.roster.replaceAll(member -> member.kind() == Squads.MemberKind.TROOP
                && member.id().equals("c")
                ? new Squads.MemberRef(Squads.MemberKind.TROOP, "c-replaced") : member);
        assertEquals(-1, squads.formationSlot(squad.id,
                new Squads.MemberRef(Squads.MemberKind.TROOP, "c")));
        assertTrue(squads.formationSlot(squad.id,
                new Squads.MemberRef(Squads.MemberKind.TROOP, "c-replaced")) >= 0);
        assertEquals(squad.roster.size(), new java.util.HashSet<>(squad.formationSlots.values()).size(),
                "all surviving roster identities must own unique canonical slots");
    }

    @Test
    void terminalDeathReceiptSurvivesLaterOrdersAndWorldReload() {
        Squads squads = new Squads();
        Squads.Squad squad = squads.create("owner", "Front", java.util.List.of("fallen", "survivor"));
        squads.command(squad.id, Squads.Order.move(10, 20), false);
        assertTrue(squads.recordTroopTerminalReceipt("fallen", "DEAD", "Погиб на позиции"));
        long deathGeneration = squad.orderGeneration();
        squads.remove("fallen");

        // A later order advances the active command generation but must not erase
        // the historical death receipt for a member no longer in the live roster.
        squads.command(squad.id, Squads.Order.move(30, 40), false);
        String saved = squads.toJson();
        Squads restored = new Squads();
        restored.fromJson(saved);

        Squads.Squad loaded = restored.get(squad.id);
        assertNotNull(loaded);
        assertFalse(loaded.members.contains("fallen"));
        Squads.MemberRef fallen = new Squads.MemberRef(Squads.MemberKind.TROOP, "fallen");
        Squads.ParticipantFeedback receipt = loaded.participantFeedback.get(fallen);
        assertNotNull(receipt);
        assertEquals("DEAD", receipt.state());
        assertEquals("Погиб на позиции", receipt.reason());
        assertEquals(deathGeneration, receipt.generation());
        assertTrue(receipt.generation() < loaded.orderGeneration(),
                "historical death receipt must retain the command generation in which death occurred");
    }

    @Test
    void mixedBattleGroupUsesItsOwnPresetAndRetainsItWhenReissued() {
        Squads squads = new Squads();
        Squads.Squad first = squads.create("owner", "First", java.util.List.of("a", "b"));
        Squads.Squad second = squads.create("owner", "Second", java.util.List.of("c", "d"));
        first.formation = Formations.Type.LINE;
        first.formationSpacing = 1.35D;
        first.formationRankSpacing = 2.2D;
        first.formationColumns = 2;
        first.formationDepthScale = 1.4D;
        first.formationFrontSpan = 4.0D;
        first.yaw = 80.0D;
        second.formation = Formations.Type.WEDGE;
        second.formationSpacing = 2.1D;
        second.formationRankSpacing = 3.4D;
        second.formationColumns = 4;
        second.formationDepthScale = 2.2D;
        second.formationFrontSpan = 12.0D;
        second.yaw = -80.0D;

        Squads.Order firstOrder = new Squads.Order(Squads.Kind.MOVE, 20, 30, "");
        Squads.Squad group = squads.commandBattleGroup("owner",
                java.util.List.of("a", "b", "c", "d"), firstOrder);
        assertNotNull(group);
        assertTrue(group.transientSelection);
        assertEquals(Formations.Type.BLOCK, group.formation,
                "a new mixed group must not inherit whichever source preset was iterated first");
        assertEquals(1.7D, group.formationSpacing, 1.0e-9D);
        assertEquals(1.7D, group.formationRankSpacing, 1.0e-9D);
        assertEquals(0, group.formationColumns);
        assertEquals(1.0D, group.formationDepthScale, 1.0e-9D);
        assertEquals(0.0D, group.formationFrontSpan, 1.0e-9D);
        assertEquals(0.0D, group.yaw, 1.0e-8D,
                "opposing source facings must use a stable circular-mean fallback");

        group.formation = Formations.Type.LINE;
        group.formationSpacing = 1.48D;
        group.formationRankSpacing = 2.65D;
        group.formationColumns = 5;
        group.formationDepthScale = 1.85D;
        group.formationFrontSpan = 10.5D;
        group.formationLocked = true;
        group.yaw = 123.0D;
        group.cx = 42.0D;
        group.cz = 64.0D;

        Squads.Squad reissued = squads.commandBattleGroup("owner",
                java.util.List.of("a", "b", "c", "d"),
                new Squads.Order(Squads.Kind.GUARD, 45, 65, ""));
        assertNotNull(reissued);
        assertNotSame(group, reissued);
        assertEquals(Formations.Type.LINE, reissued.formation);
        assertEquals(1.48D, reissued.formationSpacing, 1.0e-9D);
        assertEquals(2.65D, reissued.formationRankSpacing, 1.0e-9D);
        assertEquals(5, reissued.formationColumns);
        assertEquals(1.85D, reissued.formationDepthScale, 1.0e-9D);
        assertEquals(10.5D, reissued.formationFrontSpan, 1.0e-9D);
        assertTrue(reissued.formationLocked);
        assertEquals(123.0D, reissued.yaw, 1.0e-9D);
        assertEquals(42.0D, reissued.cx, 1.0e-9D);
        assertEquals(64.0D, reissued.cz, 1.0e-9D);
        assertEquals(java.util.List.of("a", "b"), first.members);
        assertEquals(java.util.List.of("c", "d"), second.members);
    }

    @Test
    void narrowingMixedBattleGroupKeepsExistingMemberSlots() {
        Squads squads = new Squads();
        Squads.Squad first = squads.create("owner", "First", java.util.List.of("a", "b"));
        Squads.Squad second = squads.create("owner", "Second", java.util.List.of("c", "d"));
        Squads.Squad whole = squads.commandBattleGroup("owner",
                java.util.List.of("a", "b", "c", "d"),
                new Squads.Order(Squads.Kind.MOVE, 10, 10, ""));
        assertNotNull(whole);
        whole.formationSlots.put("TROOP:a", 2);
        whole.formationSlots.put("TROOP:b", 5);
        whole.formationSlots.put("TROOP:c", 9);
        whole.formationSlots.put("TROOP:d", 12);

        Squads.Squad narrowed = squads.commandBattleGroup("owner",
                java.util.List.of("a", "c"),
                new Squads.Order(Squads.Kind.GUARD, 12, 12, ""));
        assertNotNull(narrowed);
        assertEquals(2, narrowed.formationSlots.get("TROOP:a"));
        assertEquals(9, narrowed.formationSlots.get("TROOP:c"));
        assertFalse(narrowed.formationSlots.containsKey("TROOP:b"));
        assertFalse(narrowed.formationSlots.containsKey("TROOP:d"));

        Squads.Squad repeated = squads.commandBattleGroup("owner",
                java.util.List.of("a", "c"),
                new Squads.Order(Squads.Kind.HOLD, 12, 12, ""));
        assertNotNull(repeated);
        assertEquals(2, repeated.formationSlots.get("TROOP:a"));
        assertEquals(9, repeated.formationSlots.get("TROOP:c"));
        assertEquals(java.util.List.of("a", "b"), first.members);
        assertEquals(java.util.List.of("c", "d"), second.members);
    }

    @Test
    void savedMixedTemporaryGroupRestoresOnlyAfterEveryMemberResolves() {
        String troopId = "00000000-0000-0000-0000-000000000101";
        String characterId = "character-global-101";
        String characterEntityId = "00000000-0000-0000-0000-000000000102";
        Squads original = new Squads();
        Squads.MemberRef character = new Squads.MemberRef(Squads.MemberKind.CHARACTER, characterId);
        Squads.Squad canonical = original.createMixed("owner", "Canonical",
                java.util.List.of(troopId), java.util.List.of(character));
        Squads.Squad temporary = original.commandBattleGroup("owner", java.util.List.of(troopId),
                java.util.List.of(character), java.util.Map.of(character, characterEntityId),
                new Squads.Order(Squads.Kind.REFORM, 12, 18, ""));
        assertNotNull(temporary);
        temporary.formation = Formations.Type.LINE;
        temporary.formationSpacing = 1.55D;
        temporary.formationRankSpacing = 2.4D;
        temporary.formationDepthScale = 1.8D;
        temporary.formationFrontSpan = 9.0D;
        temporary.yaw = 37.0D;
        temporary.formationSlots.put("TROOP:" + troopId, 3);
        temporary.formationSlots.put("CHARACTER:" + characterId, 7);

        Squads restored = new Squads();
        restored.fromJson(original.toJson().replace("\"transientLayouts\":[]",
                "\"transientLayouts\":" + original.toJson().substring(
                        original.toJson().indexOf("\"transientLayouts\":[") + 18,
                        original.toJson().lastIndexOf("]}"))));
        // The source's durable snapshot is the authoritative fixture; it contains the
        // canonical roster plus the temporary layout, but not a persistent overlay squad.
        restored.fromJson(original.toJson());
        assertEquals(0, restored.allIncludingTransient().stream().filter(group -> group.transientSelection).count());
        assertEquals(0, restored.restorePendingTransientGroups(member ->
                member.kind() == Squads.MemberKind.TROOP ? troopId : ""));
        assertEquals(0, restored.allIncludingTransient().stream().filter(group -> group.transientSelection).count());
    }

    @Test
    void savedTemporaryGroupRestoresAsOneOverlayWhenAllMembersAreLoaded() {
        String troopId = "00000000-0000-0000-0000-000000000201";
        String characterId = "character-global-201";
        String characterEntityId = "00000000-0000-0000-0000-000000000202";
        Squads original = new Squads();
        Squads.MemberRef character = new Squads.MemberRef(Squads.MemberKind.CHARACTER, characterId);
        original.createMixed("owner", "Canonical", java.util.List.of(troopId), java.util.List.of(character));
        Squads.Squad temporary = original.commandBattleGroup("owner", java.util.List.of(troopId),
                java.util.List.of(character), java.util.Map.of(character, characterEntityId),
                new Squads.Order(Squads.Kind.REFORM, 12, 18, ""));
        assertNotNull(temporary);
        temporary.formation = Formations.Type.LINE;
        temporary.formationSpacing = 1.55D;
        temporary.formationRankSpacing = 2.4D;
        temporary.formationDepthScale = 1.8D;
        temporary.formationFrontSpan = 9.0D;
        temporary.yaw = 37.0D;
        temporary.formationSlots.put("TROOP:" + troopId, 3);
        temporary.formationSlots.put("CHARACTER:" + characterId, 7);

        Squads restored = new Squads();
        restored.fromJson(original.toJson());
        java.util.Map<Squads.MemberRef, String> physical = java.util.Map.of(character, characterEntityId);
        assertEquals(1, restored.restorePendingTransientGroups(member ->
                member.kind() == Squads.MemberKind.TROOP ? troopId : physical.getOrDefault(member, "")));
        java.util.List<Squads.Squad> groups = restored.allIncludingTransient().stream()
                .filter(group -> group.transientSelection).toList();
        assertEquals(1, groups.size());
        Squads.Squad group = groups.get(0);
        assertEquals(2, group.roster.size());
        assertEquals(Formations.Type.LINE, group.formation);
        assertEquals(1.55D, group.formationSpacing, 1.0e-9D);
        assertEquals(2.4D, group.formationRankSpacing, 1.0e-9D);
        assertEquals(1.8D, group.formationDepthScale, 1.0e-9D);
        assertEquals(9.0D, group.formationFrontSpan, 1.0e-9D);
        assertEquals(37.0D, group.yaw, 1.0e-9D);
        assertEquals(3, group.formationSlots.get("TROOP:" + troopId));
        assertEquals(7, group.formationSlots.get("CHARACTER:" + characterId));
        assertEquals(1, restored.allIncludingTransient().stream().filter(groupEntry -> !groupEntry.transientSelection).count());
        assertEquals(canonicalRosterSize(restored, "owner"), 2);
    }

    private static int canonicalRosterSize(Squads squads, String owner) {
        return (int) squads.all().stream().filter(group -> !group.transientSelection
                && owner.equals(group.owner)).mapToInt(group -> group.roster.size()).sum();
    }

    @Test
    void restoringSameTransientCheckpointTwiceDoesNotDuplicateOverlay() {
        String troopId = "00000000-0000-0000-0000-000000000301";
        String characterId = "character-global-301";
        String characterEntityId = "00000000-0000-0000-0000-000000000302";
        Squads source = new Squads();
        Squads.MemberRef character = new Squads.MemberRef(Squads.MemberKind.CHARACTER, characterId);
        source.createMixed("owner", "Canonical", java.util.List.of(troopId), java.util.List.of(character));
        Squads.Squad overlay = source.commandBattleGroup("owner", java.util.List.of(troopId),
                java.util.List.of(character), java.util.Map.of(character, characterEntityId),
                new Squads.Order(Squads.Kind.REFORM, 2, 3, ""));
        assertNotNull(overlay);
        Squads restored = new Squads();
        restored.fromJson(source.toJson());
        java.util.function.Function<Squads.MemberRef, String> resolver = member ->
                member.kind() == Squads.MemberKind.TROOP ? troopId : characterEntityId;
        assertEquals(1, restored.restorePendingTransientGroups(resolver));
        assertEquals(0, restored.restorePendingTransientGroups(resolver));
        assertEquals(1, restored.allIncludingTransient().stream().filter(group -> group.transientSelection
                && !group.finishedTransient).count());
    }

    @Test
    void duplicatePhysicalUuidRejectsWholeTransientRestore() {
        String troopId = "00000000-0000-0000-0000-000000000401";
        String characterId = "character-global-401";
        Squads source = new Squads();
        Squads.MemberRef character = new Squads.MemberRef(Squads.MemberKind.CHARACTER, characterId);
        source.createMixed("owner", "Canonical", java.util.List.of(troopId), java.util.List.of(character));
        Squads.Squad overlay = source.commandBattleGroup("owner", java.util.List.of(troopId),
                java.util.List.of(character), java.util.Map.of(character, troopId),
                new Squads.Order(Squads.Kind.REFORM, 2, 3, ""));
        assertNotNull(overlay);
        Squads restored = new Squads();
        restored.fromJson(source.toJson());
        assertEquals(0, restored.restorePendingTransientGroups(member -> troopId));
        assertEquals(0, restored.allIncludingTransient().stream().filter(group -> group.transientSelection
                && !group.finishedTransient).count());
        assertEquals(1, restored.allIncludingTransient().stream().filter(group -> !group.transientSelection).count());
    }

    @Test
    void physicalRecipientUuidCannotBeBoundToTwoCanonicalMembers() {
        Squads squads = new Squads();
        Squads.MemberRef first = new Squads.MemberRef(Squads.MemberKind.CHARACTER, "character-a");
        Squads.MemberRef second = new Squads.MemberRef(Squads.MemberKind.WORKER, "worker-b");
        Squads.Squad a = squads.createMixed("owner", "A", java.util.List.of("troop-a", "troop-a2"), java.util.List.of(first));
        Squads.Squad b = squads.createMixed("owner", "B", java.util.List.of("troop-b", "troop-b2"), java.util.List.of(second));
        String physical = "00000000-0000-0000-0000-000000000501";
        assertTrue(squads.bindRecipient(first, physical));
        assertFalse(squads.bindRecipient(second, physical));
        assertTrue(squads.bindRecipient(second, "00000000-0000-0000-0000-000000000502"));
        assertEquals(physical, squads.recipientEntityId(a, first));
        assertEquals("00000000-0000-0000-0000-000000000502", squads.recipientEntityId(b, second));
    }
}
