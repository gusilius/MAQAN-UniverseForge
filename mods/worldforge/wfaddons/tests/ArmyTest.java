package dev.worldforge.tests;

import dev.worldforge.mod.*;
import dev.worldforge.war.*;
import dev.worldforge.army.*;
import dev.worldforge.mod.api.TreasuryApi;
import dev.worldforge.mod.api.WorldForgeApi;
import dev.worldforge.mod.economy.TreasuryService;

import java.nio.file.*;
import java.util.*;

public class ArmyTest {
    static int fails;

    static void ok(boolean c, String what) { System.out.println((c ? "ok   " : "FAIL ") + what); if (!c) fails++; }

    static boolean fails(Runnable r) { try { r.run(); return false; } catch (TitleEditor.EditException e) { return true; } }

    static ArmyEngine fresh(String pack, String[] ids) throws Exception {
        TreasuryApi.resetForTests();
        MapData m = MapData.load("t", name -> {
            try (var zf = new java.util.zip.ZipFile(pack)) {
                var e = zf.getEntry("data/planets/worldforge_maps/game_of_thrones/" + name);
                return e == null ? null : zf.getInputStream(e).readAllBytes();
            }
        });
        TitleData d = m.titles;
        WarEngine w = new WarEngine(new TitleEditor(d));
        w.loadCasusBelli(Files.readString(Path.of("wf-war/src/main/resources/data/wf_war/wf_war/base.json")));
        List<String> free = new ArrayList<>();
        for (TitleData.Realm r : d.realmList()) if (r.overlordId == null && !r.titleKeys.isEmpty()) free.add(r.id);
        for (String id : free) { d.realms.get(id).props.remove("allies"); d.realms.get(id).props.remove("enemies"); }
        ArmyEngine e = new ArmyEngine(w);
        // пара соседей с наибольшим числом баронств
        String best = null, bb = null; int bs = -1;
        for (String a : free) for (String b : w.adjacency().getOrDefault(a, Set.of())) {
            if (!free.contains(b)) continue;
            int s = Math.min(e.baroniesOf(a).size(), e.baroniesOf(b).size());
            if (s > bs) { bs = s; best = a; bb = b; }
        }
        ids[0] = best; ids[1] = bb;
        return e;
    }

    public static void main(String[] a) throws Exception {
        String[] ids = new String[2];
        WorldAiDifficulty.set(WorldAiDifficulty.Level.NORMAL);
        ok(ArmyEngine.aiAcceptableEnemyPower(100, 100), "normal AI evaluates equal strength as an acceptable engagement");
        WorldAiDifficulty.set(WorldAiDifficulty.Level.VERY_EASY);
        ok(!ArmyEngine.aiAcceptableEnemyPower(100, 100), "very easy AI avoids an even-strength engagement");
        WorldAiDifficulty.set(WorldAiDifficulty.Level.EXPERT);
        ok(ArmyEngine.aiAcceptableEnemyPower(100, 110), "expert AI accepts a calculated engagement against a modestly stronger enemy");
        ok(!ArmyEngine.aiAcceptableEnemyPower(100, 130), "expert AI still rejects an overwhelming enemy force");
        ok(!ArmyEngine.aiAcceptableEnemyPower(Double.NaN, 1), "invalid army strength is rejected by AI assessment");
        WorldAiDifficulty.set(WorldAiDifficulty.Level.NORMAL);
        ArmyEngine e = fresh(a[0], ids);
        e.ai = false;
        String A = ids[0], B = ids[1];
        System.out.println("пара: " + A + " (" + e.baroniesOf(A).size() + " баронств) против " + B + " (" + e.baroniesOf(B).size() + ")");
        ok(e.baroniesOf(A).size() > 3 && e.baroniesOf(B).size() > 3, "у государств есть баронства");
        ok(e.capital(A) != 0, "есть столица");
        long dayBeforeInvalidTicks = e.war.day;
        e.tick(Double.NaN);
        e.tick(Double.POSITIVE_INFINITY);
        e.tick(Double.NEGATIVE_INFINITY);
        e.tick(-1);
        e.tick(0);
        ok(e.war.day == dayBeforeInvalidTicks, "невалидный шаг времени армии не двигает календарь");
        boolean oversizedTickRejected = false;
        try { e.tick(3651); } catch (IllegalArgumentException ex) { oversizedTickRejected = true; }
        ok(oversizedTickRejected && e.war.day == dayBeforeInvalidTicks, "чрезмерный шаг времени отклоняется без зависания");
        ArmyEngine clock = fresh(a[0], ids); clock.ai = false;
        long clockStart = clock.war.day;
        clock.tick(0.4);
        ok(clock.war.day == clockStart, "дробный шаг меньше суток пока не продвигает день");
        ArmyEngine clockReload = new ArmyEngine(clock.war);
        clockReload.fromJson(clock.toJson());
        clockReload.tick(0.6);
        ok(clock.war.day == clockStart + 1, "дробные шаги накапливаются и сохраняются между загрузками");

        // набор
        double p0 = e.pool(A);
        Army ar = e.raise(A, "levy", 50);
        ar.commander = "Marshal";
        ar.setCommanderGlobalId("11111111-1111-4111-8111-111111111111");
        ok(ar.men() == 50 && e.pool(A) == p0 - 50, "ополчение берётся из запаса");
        ArmyEngine scenarioEngine = fresh(a[0], ids); scenarioEngine.ai = false;
        String scenarioRealm = ids[1], otherRealm = ids[0];
        double scenarioGold = scenarioEngine.gold(scenarioRealm), scenarioPool = scenarioEngine.pool(scenarioRealm);
        int scenarioLocation = scenarioEngine.baroniesOf(scenarioRealm).get(0);
        Army scenarioArmy = scenarioEngine.createScenarioArmy(scenarioRealm, scenarioLocation, "Admin Test Army", Map.of("levy", 75, "archer", 25));
        ok(scenarioArmy.realm.equals(scenarioRealm) && scenarioArmy.location == scenarioLocation
                        && scenarioArmy.men() == 100 && scenarioArmy.count("archer") == 25,
                "admin scenario army is created at the exact selected enemy barony with a mixed roster");
        ok(scenarioEngine.gold(scenarioRealm) == scenarioGold && scenarioEngine.pool(scenarioRealm) == scenarioPool,
                "admin scenario placement does not debit campaign treasury or levy reserves");
        ok(fails(() -> scenarioEngine.createScenarioArmy(scenarioRealm, scenarioEngine.baroniesOf(otherRealm).get(0), "Invalid", Map.of("levy", 10))),
                "admin scenario placement rejects a barony owned by another realm");
        ok(Math.abs(e.gold(A) - ArmyEngine.START_GOLD) < 1e-8, "new realm receives its opening treasury balance exactly once");
        ok(fails(() -> e.raise(A, "levy", 1_000_000)), "нельзя набрать больше запаса");
        double g0 = e.gold(A);
        WorldForgeApi.clock().reset();
        WorldForgeApi.clock().advance(dev.worldforge.mod.api.GameClock.TICKS_PER_DAY * 3 + dev.worldforge.mod.api.GameClock.TICKS_PER_DAY / 2);
        e.raise(A, "archer", 20);
        ok(TreasuryService.current().journal().get(TreasuryService.current().journal().size() - 1).worldMinute() == 5040L,
                "army treasury journal timestamps use canonical world minutes, not the local war-day counter");
        ok(e.gold(A) < g0, "профессионалы стоят золота");
        ok(Math.abs(TreasuryService.current().balance("realm:" + A) - e.gold(A) * 5.0) < 1e-8,
                "army recruitment posts its debit to the canonical silver treasury");
        ok(fails(() -> e.raise(A, "knight", 100_000)), "не хватает золота");
        ok(fails(() -> e.hire("missing_realm", "cavalry", 10)), "нельзя нанимать войско государству без земель");
        Army merc = e.hire(A, "cavalry", 10);
        ok(merc.mercenary && merc != ar, "наёмники отдельной армией");
        ok(e.armiesOf(A).size() == 2 && ar.count("archer") == 20, "армии: войско и наёмники");
        Army separated = e.split(ar.id, "archer", 20, A);
        ok(separated.commanderGlobalId.equals(ar.commanderGlobalId),
                "army split preserves canonical commander UUID without retaining a Character reference");
        boolean malformedCommanderRejected = false;
        try { separated.setCommanderGlobalId("not-a-global-id"); }
        catch (IllegalArgumentException expected) { malformedCommanderRejected = true; }
        ok(malformedCommanderRejected && separated.commanderGlobalId.equals(ar.commanderGlobalId),
                "malformed commander identity is rejected without corrupting the army");
        e.merge(ar.id, separated.id, A);
        ok(ar.count("archer") == 20 && ar.commanderGlobalId.equals("11111111-1111-4111-8111-111111111111"),
                "split+merge restore roster and canonical commander identity");
        ok(fails(() -> e.merge(ar.id, merc.id, A)), "наёмников с войском не сливают");

        // движение
        int far = e.baroniesOf(B).get(0);
        List<Integer> path = e.route(ar.location, far);
        ok(!path.isEmpty(), "путь до вражеского баронства: " + path.size() + " шагов");
        ok(fails(() -> e.move(ar.id, far, B)), "чужой армией командовать нельзя");
        War w = e.war.declare(A, B, "conquest", List.of(e.war.goalCandidates(B).get(0).id));
        double score0 = w.score;
        e.move(ar.id, far, A);
        int days = 0;
        while (ar.moving() && days < 200) { e.tick(1); days++; }
        ok(ar.location == far && days >= path.size() / 2, "армия дошла за " + days + " дн.");

        // осада
        e.tick(1);
        ok(ar.siegeTitle == far, "армия на земле врага осаждает");
        for (int i = 0; i < 40 && (ar.siegeTitle != far || !ar.lastEvent.contains("требуется тактический штурм")); i++) e.tick(1);
        ok(ar.siegeTitle == far && ar.lastEvent.contains("требуется тактический штурм"),
                "осада достигает готовности и ожидает отдельного тактического штурма");
        ok(w.occupied.get(far) == null && w.score == score0,
                "стратегическая осада не захватывает баронство и не начисляет очки без результата тактического штурма");

        // снабжение: в чужих землях припасы тают, дома восстанавливаются
        ArmyEngine sp = fresh(a[0], ids);
        sp.ai = false;
        Army foe = sp.raise(ids[0], "levy", 30); foe.location = sp.baroniesOf(ids[1]).get(0);
        sp.invalidate();
        foe.supply = 1.0; int men0 = foe.men();
        double mor0 = foe.morale;
        int dd = 0;
        while (foe.supply > 0 && dd < 60) { sp.tick(1); dd++; }
        ok(dd > 5 && dd < 50, "припасы в чужой земле кончились за " + dd + " дн.");
        ok(foe.supply == 0 || foe.men() < men0, "армия потеряла припасы");
        for (int i = 0; i < 20; i++) sp.tick(1);
        ok(foe.men() < men0 || sp.armies.get(foe.id) == null, "без припасов идут потери: " + men0 + " -> " + (sp.armies.get(foe.id) == null ? 0 : foe.men()));
        Army home = sp.raise(ids[0], "levy", 20); home.location = sp.baroniesOf(ids[0]).get(0); home.supply = 0.2; ok(home != foe, "отдельная армия дома");
        sp.tick(4);
        ok(home.supply == 1.0, "в своих землях припасы возвращаются");

        // торговые договоры
        ArmyEngine tp = fresh(a[0], ids);
        tp.ai = false;
        ok(tp.proposePact(ids[0], ids[1]) == null && tp.hasPact(ids[1], ids[0]), "договор заключён");
        ok(fails(() -> tp.proposePact(ids[1], ids[0])), "второй раз нельзя");
        double tg0 = tp.gold(ids[0]), tg1 = tp.gold(ids[1]);
        double base0 = ArmyEngine.INCOME_PER_BARONY * tp.baroniesOf(ids[0]).size();
        tp.tick(10);
        ok(tp.gold(ids[0]) > tg0 + base0 * 10 + 1 && tp.gold(ids[1]) > tg1, "оба получают золото сверх обычного: " + tg0 + " -> " + tp.gold(ids[0]));
        ok(tp.partners(ids[0]).contains(ids[1]) && tp.pactIncome(ids[0]) > 0, "партнёры и доход видны");
        ArmyEngine tb = new ArmyEngine(tp.war); tb.fromJson(tp.toJson());
        ok(tb.hasPact(ids[0], ids[1]), "договор сохраняется");
        tp.war.declare(ids[0], ids[1], "conquest", List.of(tp.war.goalCandidates(ids[1]).get(0).id));
        tp.tick(1);
        ok(!tp.hasPact(ids[0], ids[1]), "война рвёт договор");
        ok(tp.proposePact(ids[0], ids[1]) != null, "во время войны договор не заключить");

        // бой: кавалерия против лучников
        ArmyEngine t = fresh(a[0], ids);
        t.ai = false;
        t.war.declare(ids[0], ids[1], "conquest", List.of(t.war.goalCandidates(ids[1]).get(0).id));
        Army cav = t.raise(ids[0], "levy", 10); cav.units.clear(); cav.add("cavalry", 100); cav.location = t.capital(ids[0]);
        Army arch = t.raise(ids[1], "levy", 10); arch.units.clear(); arch.add("archer", 100); arch.location = cav.location;
        t.tick(1);
        ok(cav.men() > arch.men(), "конница бьёт лучников: " + cav.men() + " против " + arch.men());
        ok(t.war.wars.values().iterator().next().score != 0, "бой изменил счёт");
        ArmyEngine.CampaignBattle campaignBattle = t.latestBattle();
        ok(campaignBattle != null && campaignBattle.sideAArmyIds().contains(cav.id)
                        && campaignBattle.sideBArmyIds().contains(arch.id),
                "strategic battle publishes stable army identities for tactical handoff");
        ok(campaignBattle != null && campaignBattle.sideARosters().get(cav.id).getOrDefault("cavalry", 0) == 100
                        && campaignBattle.sideBRosters().get(arch.id).getOrDefault("archer", 0) == 100,
                "campaign battle preserves both original army compositions before casualties");
        ArmyEngine battleReload = new ArmyEngine(t.war);
        battleReload.fromJson(t.toJson());
        ok(battleReload.latestBattle() != null && battleReload.latestBattle().id().equals(campaignBattle.id()),
                "campaign battle handoff record survives save and reload");

        // Custom datapacks may define counters outside the Rust v1 numeric envelope.
        // This must choose Java before native ownership, never fail halfway through the tick.
        ArmyEngine customCombat = fresh(a[0], ids);
        customCombat.ai = false;
        customCombat.war.declare(ids[0], ids[1], "conquest",
                List.of(customCombat.war.goalCandidates(ids[1]).get(0).id));
        UnitType baseSpear = customCombat.types.get("spear");
        customCombat.types.put("spear", new UnitType(baseSpear.id, baseSpear.name,
                baseSpear.attack, baseSpear.defense, baseSpear.speed, baseSpear.siege,
                baseSpear.cost, baseSpear.upkeep, baseSpear.levy, Map.of("cavalry", 150.0)));
        Army customA = customCombat.raise(ids[0], "levy", 10);
        customA.units.clear(); customA.add("spear", 100); customA.location = customCombat.capital(ids[0]);
        Army customB = customCombat.raise(ids[1], "levy", 10);
        customB.units.clear(); customB.add("cavalry", 100); customB.location = customA.location;
        customCombat.tick(1);
        ok(customCombat.events.stream().anyMatch(x -> x.contains("Битва за")),
                "custom unit counter outside Rust v1 envelope safely uses Java fallback");

        // ИИ: полная война без игроков
        ArmyEngine ai = fresh(a[0], ids);
        War aw = ai.war.declare(ids[0], ids[1], "conquest", List.of(ai.war.goalCandidates(ids[1]).get(0).id));
        int day = 0;
        while (aw.active && day < 1500) { ai.tick(1); day++; }
        System.out.println("AI_WAR_DIAGNOSTIC active=" + aw.active + " day=" + day
                + " sides=" + aw.sides + " armies=" + ai.armies.values().stream()
                .map(x -> x.realm + ":" + x.men() + "@" + x.location + (x.moving() ? "->" + x.path : ""))
                .toList() + " pools=" + aw.sides.keySet().stream().map(r -> r + ":" + ai.pool(r)).toList()
                + " capitals=" + aw.sides.keySet().stream().map(r -> r + ":" + ai.capital(r)).toList()
                + " armyState=" + ai.armies.values().stream().map(x -> x.realm + "#" + x.id + ":loc=" + x.location
                + ":path=" + x.path + ":event=" + x.lastEvent + ":power=" + x.power(ai.types)).toList()
                + " score=" + aw.sides.keySet().stream().map(r -> r + ":" + aw.scoreFor(aw.sides.get(r))).toList()
                + " goals=" + aw.goals + " recentEvents=" + ai.events.stream().skip(Math.max(0, ai.events.size()-12)).toList()
                + " events=" + ai.events.size());
        ok(ai.events.size() > 5, "ИИ воевал: событий " + ai.events.size());
        boolean siegeReadyForTacticalAssault = ai.armies.values().stream().anyMatch(army ->
                army.siegeTitle != 0 && army.lastEvent.contains("требуется тактический штурм"));
        ok(!aw.active || Math.abs(aw.score) > 0 || siegeReadyForTacticalAssault,
                "война не застыла: есть мирное соглашение, военный счёт или осада, переданная на тактический штурм "
                        + "(день " + day + ", активна=" + aw.active + ", счёт " + Math.round(aw.score)
                        + ", tacticalSiegeReady=" + siegeReadyForTacticalAssault + ")");
        ai.events.stream().limit(8).forEach(System.out::println);

        // сохранение
        String js = ai.toJson();
        ArmyEngine back = new ArmyEngine(ai.war);
        back.fromJson(js);
        ok(back.armies.size() == ai.armies.size() && back.toJson().equals(js), "сохранение и загрузка совпадают");
        ok(!js.contains("\"gold\"") && js.contains("wf-army/5"),
                "new army snapshots persist canonical commander UUIDs without duplicate local gold");
        ArmyEngine commanderReload = fresh(a[0], ids);
        commanderReload.ai = false;
        Army commanderArmy = commanderReload.raise(ids[0], "levy", 5);
        commanderArmy.setCommanderGlobalId("22222222-2222-4222-8222-222222222222");
        ArmyEngine commanderRestored = new ArmyEngine(commanderReload.war);
        commanderRestored.fromJson(commanderReload.toJson());
        ok(commanderRestored.army(commanderArmy.id).commanderGlobalId.equals(commanderArmy.commanderGlobalId),
                "canonical commander UUID survives army save/reload");
        @SuppressWarnings("unchecked")
        Map<String, Object> wf3Root = (Map<String, Object>) Json.parse(commanderReload.toJson());
        wf3Root.put("format", "wf-army/3");
        for (Object row : (List<?>) wf3Root.get("armies"))
            ((Map<String, Object>) row).remove("commanderGlobalId");
        ArmyEngine wf3Reload = new ArmyEngine(commanderReload.war);
        wf3Reload.fromJson(Json.write(wf3Root));
        ok(wf3Reload.army(commanderArmy.id).commanderGlobalId.isEmpty(),
                "legacy wf-army/3 snapshots migrate with an empty canonical commander UUID");
        @SuppressWarnings("unchecked")
        Map<String, Object> legacyRoot = (Map<String, Object>) Json.parse(js);
        legacyRoot.put("format", "wf-army/1");
        legacyRoot.put("gold", Map.of("legacy-army-realm", 17.0));
        ArmyEngine legacyReload = new ArmyEngine(ai.war);
        legacyReload.fromJson(Json.write(legacyRoot));
        ok(Math.abs(legacyReload.gold("legacy-army-realm") - 17.0) < 1e-8,
                "wf-army/1 legacy gold migrates into the shared treasury on first access");
        String upgradedLegacySave = legacyReload.toJson();
        ok(upgradedLegacySave.contains("wf-army/5") && !upgradedLegacySave.contains("\"gold\"")
                        && Math.abs(legacyReload.gold("legacy-army-realm") - 17.0) < 1e-8,
                "legacy army save upgrades without persisting or importing its gold balance twice");

        // Physical troop return -> strategic roster uses one durable operation receipt per entity UUID.
        ArmyEngine rosterTx = fresh(a[0], ids);
        rosterTx.ai = false;
        Army rosterArmy = rosterTx.raise(ids[0], "levy", 20);
        int rosterBefore = rosterArmy.count("levy");
        String returnOperation = "troop-return:11111111-1111-4111-8111-111111111111";
        ok(rosterTx.applyRosterDeltaOnce(returnOperation, rosterArmy.id, Map.of("levy", 10))
                        && rosterArmy.count("levy") == rosterBefore + 10,
                "first physical-troop return applies its manpower delta");
        ok(!rosterTx.applyRosterDeltaOnce(returnOperation, rosterArmy.id, Map.of("levy", 10))
                        && rosterArmy.count("levy") == rosterBefore + 10,
                "replaying the same troop return does not duplicate manpower");
        boolean rosterCollision = false;
        try { rosterTx.applyRosterDeltaOnce(returnOperation, rosterArmy.id, Map.of("levy", 20)); }
        catch (IllegalStateException expected) { rosterCollision = true; }
        ok(rosterCollision && rosterArmy.count("levy") == rosterBefore + 10,
                "reusing a troop return id with a different payload fails closed");
        boolean rosterUnderflow = false;
        try { rosterTx.applyRosterDeltaOnce("troop-return:22222222-2222-4222-8222-222222222222",
                rosterArmy.id, Map.of("levy", -1000)); }
        catch (IllegalArgumentException expected) { rosterUnderflow = true; }
        ok(rosterUnderflow && rosterArmy.count("levy") == rosterBefore + 10,
                "invalid roster deltas are rejected before any partial manpower mutation");
        String rosterSnapshot = rosterTx.toJson();
        ArmyEngine rosterReload = new ArmyEngine(rosterTx.war);
        rosterReload.fromJson(rosterSnapshot);
        ok(!rosterReload.applyRosterDeltaOnce(returnOperation, rosterArmy.id, Map.of("levy", 10))
                        && rosterReload.army(rosterArmy.id).count("levy") == rosterBefore + 10,
                "troop return idempotency receipts survive army save/reload");
        ok(rosterReload.hasRosterOperation(returnOperation),
                "physical return receipt can tombstone a late-loaded troop entity after restart");
        rosterReload.disband(rosterArmy.id, A);
        ok(!rosterReload.armies.containsKey(rosterArmy.id) && rosterReload.hasRosterOperation(returnOperation),
                "physical return tombstone survives disbanding its source army");

        // Strategic recruitment is staged in the army snapshot before payment or roster mutation.
        ArmyEngine transactions = fresh(a[0], ids);
        transactions.ai = false;
        double treasuryBefore = transactions.gold(ids[0]);
        String recruitmentRequest = "test-army-recruitment-request-001";
        String pendingId = transactions.stageRecruitment(recruitmentRequest, "hire", ids[0], "archer", 10);
        ok(transactions.pendingRecruitmentIds().contains(pendingId),
                "army recruitment intent exists before money or units are changed");
        String pendingSnapshot = transactions.toJson();
        ArmyEngine pendingReload = new ArmyEngine(transactions.war);
        pendingReload.fromJson(pendingSnapshot);
        ok(pendingReload.pendingRecruitmentIds().contains(pendingId),
                "pending recruitment intent survives army save/reload");
        Army hired = pendingReload.completePendingRecruitment(pendingId);
        double treasuryAfterHire = pendingReload.gold(ids[0]);
        int hiredCount = hired.count("archer");
        Army replayedHire = pendingReload.completePendingRecruitment(pendingId);
        ok(replayedHire.id == hired.id && replayedHire.count("archer") == hiredCount
                        && Math.abs(pendingReload.gold(ids[0]) - treasuryAfterHire) < 1e-8,
                "replaying a completed recruitment reuses its receipt and never charges twice");
        ArmyEngine hiredReload = new ArmyEngine(pendingReload.war);
        hiredReload.fromJson(pendingReload.toJson());
        ok(hiredReload.pendingRecruitmentIds().isEmpty()
                        && hiredReload.completePendingRecruitment(pendingId).id == hired.id,
                "completed recruitment receipt survives a second restart");
        boolean recruitmentCollision = false;
        try { hiredReload.stageRecruitment(recruitmentRequest, "hire", ids[0], "knight", 10); }
        catch (IllegalStateException expected) { recruitmentCollision = true; }
        ok(recruitmentCollision, "reusing a recruitment request ID with a different payload fails closed");
        ok(treasuryAfterHire < treasuryBefore,
                "hiring commits the canonical TreasuryLedger debit");

        // Autonomous AI recruitment uses the same intent/debit/receipt protocol as player orders.
        ArmyEngine autonomous = fresh(a[0], ids);
        autonomous.ai = false;
        String autonomousRequest = "ai-crash-recovery-request-001";
        String[] durableArmySnapshot = {""};
        String[] durableTreasurySnapshot = {""};
        int[] autonomousCheckpoints = {0};
        boolean[] autonomousBlocked = {false};
        autonomous.installPersistenceBridge(new ArmyEngine.PersistenceBridge() {
            @Override public boolean actionsBlocked() { return autonomousBlocked[0]; }
            @Override public boolean persist() {
                autonomousCheckpoints[0]++;
                if (autonomousCheckpoints[0] == 1) {
                    durableArmySnapshot[0] = autonomous.toJson(); // PREPARED intent reaches disk first
                    durableTreasurySnapshot[0] = TreasuryService.current().toJson();
                    return true;
                }
                if (autonomousCheckpoints[0] == 2) {
                    durableTreasurySnapshot[0] = TreasuryService.current().toJson(); // debit saved; army snapshot deliberately fails
                    autonomousBlocked[0] = true;
                    return false;
                }
                return false;
            }
        });
        boolean autonomousCheckpointFailed = false;
        try { autonomous.recruitWithPersistence(autonomousRequest, "hire", ids[0], "archer", 10); }
        catch (TitleEditor.EditException expected) { autonomousCheckpointFailed = true; }
        ok(autonomousCheckpointFailed && autonomousBlocked[0] && autonomousCheckpoints[0] == 2
                        && durableArmySnapshot[0].contains("pendingRecruitments"),
                "autonomous recruitment persists its intent before the treasury debit and fails closed on the final army checkpoint");
        double debitCommittedBeforeRestart = autonomous.gold(ids[0]);
        TreasuryService.replace(dev.worldforge.mod.economy.TreasuryLedger.fromJson(durableTreasurySnapshot[0]));
        ArmyEngine autonomousRestart = new ArmyEngine(autonomous.war);
        autonomousRestart.fromJson(durableArmySnapshot[0]);
        String autonomousPendingId = autonomousRestart.pendingRecruitmentIds().get(0);
        Army autonomousRecovered = autonomousRestart.completePendingRecruitment(autonomousPendingId);
        ok(autonomousRecovered.count("archer") == 10
                        && Math.abs(autonomousRestart.gold(ids[0]) - debitCommittedBeforeRestart) < 1e-8
                        && autonomousRestart.pendingRecruitmentIds().isEmpty(),
                "restart replays an autonomous recruitment after a committed Treasury debit without charging twice");
        ArmyEngine autonomousSecondRestart = new ArmyEngine(autonomousRestart.war);
        autonomousSecondRestart.fromJson(autonomousRestart.toJson());
        ok(autonomousSecondRestart.completePendingRecruitment(autonomousPendingId).id == autonomousRecovered.id,
                "autonomous recruitment receipt remains idempotent after its recovered army is saved and reloaded");

        String aiRequestA = ArmyEngine.autonomousRecruitmentRequestId(412, "realm:north", "raise", "levy");
        String aiRequestSameDaySecondWar = ArmyEngine.autonomousRecruitmentRequestId(412, "realm:north", "raise", "levy");
        String aiRequestNextDay = ArmyEngine.autonomousRecruitmentRequestId(413, "realm:north", "raise", "levy");
        String aiRequestOtherRealm = ArmyEngine.autonomousRecruitmentRequestId(412, "realm:south", "raise", "levy");
        ok(aiRequestA.equals(aiRequestSameDaySecondWar)
                        && !aiRequestA.equals(aiRequestNextDay)
                        && !aiRequestA.equals(aiRequestOtherRealm),
                "autonomous recruitment identity is stable across campaigns on one realm/day but isolated by day and realm");
        String mergeOrderId = ArmyEngine.autonomousArmyActionRequestId(
                412, "realm:north", "merge", 7, 9, 0, 0, "");
        String reverseMergeOrderId = ArmyEngine.autonomousArmyActionRequestId(
                412, "realm:north", "merge", 9, 7, 0, 0, "");
        String otherMergeOrderId = ArmyEngine.autonomousArmyActionRequestId(
                412, "realm:north", "merge", 7, 10, 0, 0, "");
        String moveOrderId = ArmyEngine.autonomousArmyActionRequestId(
                412, "realm:north", "move", 7, 0, 100, 200, "стоит");
        String replayMoveOrderId = ArmyEngine.autonomousArmyActionRequestId(
                412, "realm:north", "move", 7, 0, 100, 200, "стоит");
        String replannedMoveOrderId = ArmyEngine.autonomousArmyActionRequestId(
                412, "realm:north", "move", 7, 0, 100, 201, "стоит");
        String afterBattleMoveOrderId = ArmyEngine.autonomousArmyActionRequestId(
                412, "realm:north", "move", 7, 0, 100, 200, "победила в битве");
        ok(mergeOrderId.equals(reverseMergeOrderId) && !mergeOrderId.equals(otherMergeOrderId),
                "AI merge identity is symmetric for the same army pair and isolated for another pair");
        ok(moveOrderId.equals(replayMoveOrderId) && !moveOrderId.equals(replannedMoveOrderId)
                        && !moveOrderId.equals(afterBattleMoveOrderId),
                "AI movement identity replays the same route but changes when target or post-battle state changes");

        ArmyEngine autonomousOrders = fresh(a[0], ids);
        autonomousOrders.ai = false;
        Army autonomousArmy = autonomousOrders.raise(ids[0], "levy", 20);
        int autonomousTarget = autonomousOrders.baroniesOf(ids[1]).get(0);
        String autonomousMoveRequest = ArmyEngine.autonomousArmyActionRequestId(
                412, ids[0], "move", autonomousArmy.id, 0,
                autonomousArmy.location, autonomousTarget, autonomousArmy.lastEvent);
        boolean firstAutonomousMove = autonomousOrders.moveOnce(
                autonomousMoveRequest, autonomousArmy.id, autonomousTarget, ids[0]);
        List<Integer> autonomousPath = new ArrayList<>(autonomousArmy.path);
        boolean replayAutonomousMove = autonomousOrders.moveOnce(
                autonomousMoveRequest, autonomousArmy.id, autonomousTarget, ids[0]);
        ArmyEngine autonomousOrdersReload = new ArmyEngine(autonomousOrders.war);
        autonomousOrdersReload.fromJson(autonomousOrders.toJson());
        boolean reloadAutonomousMove = autonomousOrdersReload.moveOnce(
                autonomousMoveRequest, autonomousArmy.id, autonomousTarget, ids[0]);
        ok(firstAutonomousMove && !replayAutonomousMove && !reloadAutonomousMove
                        && autonomousOrdersReload.army(autonomousArmy.id).path.equals(autonomousPath)
                        && autonomousOrdersReload.hasArmyActionReceipt(autonomousMoveRequest),
                "AI movement receipt survives save/reload and a repeated route never rewrites the path");

        // Split, merge and disband are request-idempotent composition operations.
        Army splitSource = hiredReload.raise(ids[0], "levy", 30);
        String splitRequest = "test-army-split-request-001";
        Army detached = hiredReload.splitOnce(splitRequest, splitSource.id, "levy", 10, ids[0]);
        int parentAfterSplit = splitSource.count("levy");
        Army splitReplay = hiredReload.splitOnce(splitRequest, splitSource.id, "levy", 10, ids[0]);
        ok(splitReplay.id == detached.id && splitSource.count("levy") == parentAfterSplit
                        && detached.count("levy") == 10,
                "split replay returns the same new army without detaching units twice");
        ArmyEngine splitReload = new ArmyEngine(hiredReload.war);
        splitReload.fromJson(hiredReload.toJson());
        ok(splitReload.splitOnce(splitRequest, splitSource.id, "levy", 10, ids[0]).id == detached.id,
                "split result identity survives save/reload");
        int combinedBefore = splitReload.army(splitSource.id).men();
        Army merged = splitReload.mergeOnce("test-army-merge-request-001",
                splitSource.id, detached.id, ids[0]);
        Army mergedReplay = splitReload.mergeOnce("test-army-merge-request-001",
                splitSource.id, detached.id, ids[0]);
        ok(mergedReplay.id == merged.id && merged.men() == combinedBefore + detached.men()
                        && !splitReload.armies.containsKey(detached.id),
                "merge replay is idempotent and preserves the combined roster");
        Army toDisband = splitReload.splitOnce("test-army-disband-split-001",
                merged.id, "levy", 5, ids[0]);
        double poolBeforeDisband = splitReload.pool(ids[0]);
        ok(splitReload.disbandOnce("test-army-disband-request-001", toDisband.id, ids[0]),
                "first disband applies the operation");
        ok(!splitReload.disbandOnce("test-army-disband-request-001", toDisband.id, ids[0])
                        && !splitReload.armies.containsKey(toDisband.id)
                        && splitReload.pool(ids[0]) >= poolBeforeDisband,
                "disband replay does not restore levy manpower twice");

        System.out.println(fails == 0 ? "ALL OK" : fails + " FAILED");
        if (fails > 0) System.exit(1);
    }
}
