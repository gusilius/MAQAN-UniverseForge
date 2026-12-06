package dev.worldforge.tests;

import dev.worldforge.mod.*;
import dev.worldforge.people.Character;
import dev.worldforge.people.*;
import dev.worldforge.court.*;
import dev.worldforge.settle.ResidentLifeEvents;
import dev.worldforge.realms.Statecraft;

import java.nio.file.*;
import java.util.*;

public class CourtTest {
    static int fails;

    static void ok(boolean c, String what) { System.out.println((c ? "ok   " : "FAIL ") + what); if (!c) fails++; }

    static CourtSim build(String pack, long seed) throws Exception {
        MapData m = MapData.load("t", name -> {
            try (var zf = new java.util.zip.ZipFile(pack)) {
                var e = zf.getEntry("data/planets/worldforge_maps/game_of_thrones/" + name);
                return e == null ? null : zf.getInputStream(e).readAllBytes();
            }
        });
        TitleData d = m.titles;
        RoleDefs defs = PeopleTest.roles();
        NameBank names = PeopleTest.names();
        TitleEditor ed = new TitleEditor(d);
        CharacterRegistry reg = new CharacterRegistry();
        Courts.ensure(d, ed, reg, defs, names, seed, 300);
        CourtSim s = new CourtSim(d, ed, reg, defs, names, seed, 300);
        try (var st = Files.list(Paths.get("wf-court/src/main/resources/data/wf_court/wf_events"))) { for (Path p : (Iterable<Path>) st.sorted()::iterator) s.addEvent(Files.readString(p)); }
        return s;
    }

    public static void main(String[] a) throws Exception {
        WorldAiDifficulty.set(WorldAiDifficulty.Level.EASY);
        double easyChoiceWeight = CourtSim.difficultyWeightedAiOption(4.0);
        WorldAiDifficulty.set(WorldAiDifficulty.Level.EXPERT);
        double expertChoiceWeight = CourtSim.difficultyWeightedAiOption(4.0);
        ok(expertChoiceWeight > easyChoiceWeight && easyChoiceWeight > 1.0,
                "global difficulty improves consistency toward higher-authored-value court decisions");
        ok(CourtSim.difficultyWeightedAiOption(0.0) == 0.0
                        && CourtSim.difficultyWeightedAiOption(Double.NaN) == 0.0,
                "invalid court AI weights cannot poison weighted choice totals");
        WorldAiDifficulty.set(WorldAiDifficulty.Level.NORMAL);
        CourtSim s = build(a[0], 7);
        int courtPopulationBeforeRepeat = s.reg.size();
        int repeatCourtCreations = Courts.ensure(s.d, s.ed, s.reg, s.defs, s.names, 7, 300);
        ok(repeatCourtCreations == 0 && s.reg.size() == courtPopulationBeforeRepeat,
                "repeated court reconciliation is idempotent and does not duplicate canonical people");
        ok(s.events.size() >= 10, "события загружены из файлов: " + s.events.size());

        // Autonomous polities must enter the same map realm registry and ordinary court office,
        // not remain invisible to diplomacy/council consumers behind a parallel runtime list.
        TitleData.Realm emergent = new TitleData.Realm();
        emergent.id = "emergent-court-test";
        emergent.name = "Тестовое автономное княжество";
        emergent.props.put("emergence.virtual", true);
        s.d.registerRealmProjection(emergent);
        Character emergentRuler = s.reg.create("Автономный правитель", "Дом Теста", "north", "m", 270);
        s.reg.appoint(emergentRuler.id, s.defs.ruler().id, Courts.realmPlace(emergent.id));
        ok(s.d.realmList().contains(emergent) && s.d.realms.get(emergent.id) == emergent
                        && s.ruler(emergent.id) == emergentRuler,
                "emergent polity and canonical ruler are visible to the existing CourtSim realm office");
        List<Object> clientRealmSnapshot = dev.worldforge.mod.RealmProjectionCodec.encode(s.d);
        ok(s.d.removeRealmProjection(emergent.id) && !s.d.realms.containsKey(emergent.id)
                        && !s.d.realmList().contains(emergent),
                "runtime polity projection can be reconciled without leaving a stale realm in the map registry");
        dev.worldforge.mod.RealmProjectionCodec.apply(s.d, clientRealmSnapshot);
        TitleData.Realm restoredEmergent = s.d.realms.get(emergent.id);
        ok(restoredEmergent != null && Boolean.TRUE.equals(restoredEmergent.props.get("emergence.virtual"))
                        && s.d.realmList().contains(restoredEmergent),
                "server realm projection payload restores autonomous countries into the client political map registry");
        s.d.removeRealmProjection(emergent.id);

        // Statecraft mirrors the map's feudal hierarchy, and must release contracts when
        // the authoritative visible map relationship is removed.
        Statecraft political = new Statecraft();
        political.syncMapTitles("court-test", s.d);
        TitleData.Realm mapVassal = s.d.realmList().stream()
                .filter(r -> r.overlordId != null && !r.overlordId.isBlank()).findFirst().orElse(null);
        if (mapVassal == null) {
            List<TitleData.Realm> freeForContract = s.d.realmList().stream()
                    .filter(r -> r.overlordId == null && !r.titleKeys.isEmpty()).toList();
            if (freeForContract.size() >= 2) {
                s.ed.setOverlord(freeForContract.get(1).id, freeForContract.get(0).id, "vassal");
                mapVassal = freeForContract.get(1);
            }
        }
        // Re-import after creating a synthetic test relationship above.
        political.syncMapTitles("court-test", s.d);
        boolean vassalContractImported = mapVassal != null
                && political.vassalage(mapVassal.id) != null
                && political.vassalage(mapVassal.id).liegeRealm.equals(mapVassal.overlordId);
        ok(vassalContractImported, "map vassal hierarchy imports into the canonical Statecraft contract");
        if (mapVassal != null) {
            ok(political.releaseVassal(mapVassal.id) && political.vassalage(mapVassal.id) == null,
                    "releasing a canonical feudal contract removes its tribute obligation");
            s.ed.setOverlord(mapVassal.id, null, null);
            political.syncMapTitles("court-test", s.d);
            ok(political.vassalage(mapVassal.id) == null,
                    "a released map relationship does not recreate a stale tribute contract");
        }

        // Court and settlement clocks share one CharacterRegistry. A birth resolved by either
        // subsystem must be visible to the other so the same mother cannot give birth twice.
        boolean sharedBirthGuard = false;
        for (long seed = 1; seed <= 100 && !sharedBirthGuard; seed++) {
            CharacterRegistry family = new CharacterRegistry();
            Character mother = family.create("Мать", "Дом", "north", "f", 270);
            Character father = family.create("Отец", "Дом", "north", "m", 270);
            family.marry(mother.id, father.id, 300);
            CourtSim familyCourt = new CourtSim(s.d, null, family, s.defs, s.names, seed, 300);
            familyCourt.day = 364;
            familyCourt.tick(1); // first annual pass may begin a pregnancy
            if (!mother.children.isEmpty()) continue;
            familyCourt.tick(365); // the gestation window must elapse before the birth event
            if (mother.children.isEmpty()) continue;
            int childrenAfterCourt = mother.children.size();
            ok(((Number) mother.props.get("family.last_birth_year")).intValue() == familyCourt.year(),
                    "court birth publishes the actual shared family-year marker");
            ResidentLifeEvents.yearly(family, 301);
            ok(mother.children.size() == childrenAfterCourt,
                    "settlement family pass does not duplicate a birth already resolved by court simulation");
            sharedBirthGuard = true;
        }
        ok(sharedBirthGuard, "shared court/settlement family lifecycle produces a reproducible annual birth for integration testing");

        // A virtual court may be attached before WorldSim creates its first residents.
        // Empty years must not consume the one-time population lifecycle initialization.
        CharacterRegistry delayedRegistry = new CharacterRegistry();
        CourtSim delayedCourt = new CourtSim(s.d, null, delayedRegistry, s.defs, s.names, 29L, 300);
        delayedCourt.tick(365);
        boolean deferredWhileEmpty = !delayedCourt.populationLifecycleInitialized();
        delayedRegistry.create("Первый житель", "Дом", "north", "m", 300);
        delayedCourt.tick(1);
        String delayedSave = delayedCourt.toJson();
        CourtSim delayedReload = new CourtSim(s.d, null, delayedRegistry, s.defs, s.names, 30L, 300);
        delayedReload.fromJson(delayedSave);
        ok(deferredWhileEmpty && delayedCourt.populationLifecycleInitialized()
                        && delayedReload.populationLifecycleInitialized()
                        && delayedReload.toJson().equals(delayedSave),
                "court defers its first annual population pass until canonical residents exist and persists that initialization");

        // совет
        String realm = null;
        for (TitleData.Realm r : s.d.realmList()) if (!r.subjectIds.isEmpty()) { realm = r.id; break; }
        if (realm == null) realm = s.d.realmList().get(0).id;
        var seats = Council.seats(s.reg, s.defs, realm);
        ok(seats.size() == 4 && seats.stream().allMatch(x -> x.occupied()), "в совете 4 места, все заняты (кастелян - по баронствам)");
        var eff = s.council(realm);
        ok(eff.containsKey("income_pct") && eff.containsKey("levy_pct"), "эффекты совета: " + eff);
        Character steward = s.reg.holder("steward", Courts.realmPlace(realm));
        double before = s.council(realm).get("income_pct");
        steward.props.put("stat.stewardship", 20);
        ok(s.council(realm).get("income_pct") > before, "лучший управляющий даёт больший доход");
        s.syncProps();
        ok(s.d.realms.get(realm).props.get("council.income_pct") instanceof Number, "эффекты записаны в свойства государства");
        Character rulerForPolicy = s.ruler(realm);
        ok(rulerForPolicy != null
                        && s.d.realms.get(realm).props.get("politics.ruler_martial") instanceof Number
                        && ((Number) s.d.realms.get(realm).props.get("politics.ruler_martial")).doubleValue()
                        == CharacterStats.value(rulerForPolicy, "martial") / 20.0,
                "CourtSim publishes ruler attributes from the canonical Character Registry for realm policy decisions");
        ok(s.d.realms.get(realm).props.get("politics.ruler_trait_greedy") instanceof Number,
                "ruler personality traits are projected onto the shared realm property bus");
        ok(s.d.realms.get(realm).props.get("politics.ruler_drive_power") instanceof Number
                        && s.d.realms.get(realm).props.get("politics.ruler_temperament_ambition") instanceof Number,
                "ruler motivations and temperament are projected for strategic policy systems");

        // мнения
        Character a1 = s.ruler(realm), b1 = steward;
        int o0 = s.opinion(b1.id, a1.id);
        s.opinions.add(b1.id, a1.id, "Тест", -30, s.year() + 3);
        ok(s.opinion(b1.id, a1.id) == o0 - 30, "поправка мнения учитывается");
        s.opinions.expire(s.year() + 3);
        ok(s.opinion(b1.id, a1.id) == o0, "поправка истекает");
        ok(!s.opinions.of(s.reg, b1.id, a1.id, s.year()).reasons.isEmpty() || o0 == 0, "причины мнения перечислены");

        // козни
        Character v = s.reg.holder("chancellor", Courts.realmPlace(realm));
        Scheme sc = s.startScheme(a1.id, v.id, Scheme.Kind.MURDER);
        ok(s.schemeChance(sc) >= 0.05 && s.schemeChance(sc) <= 0.95, "шанс козней ограничен диапазоном 5–95%: " + Math.round(s.schemeChance(sc) * 100) + "%");
        boolean tooMany = false;
        s.startScheme(a1.id, steward.id, Scheme.Kind.BEFRIEND);
        try { s.startScheme(a1.id, b1.id, Scheme.Kind.SWAY); } catch (TitleEditor.EditException e) { tooMany = true; }
        ok(tooMany, "не больше двух козней");
        s.tick(120);
        ok(s.schemes.isEmpty() && s.news.stream().anyMatch(x -> x.contains("Козни")), "козни завершились и попали в новости");

        // смерть и наследование
        CourtSim t = build(a[0], 11);
        String r2 = t.d.realmList().get(1).id;
        Character old = t.ruler(r2);
        t.die(old, "умер");
        Character neu = t.ruler(r2);
        ok(neu != null && neu != old && neu.alive, "у государства новый правитель после смерти");
        // A child heir receives an automatically selected adult regent from the same court.
        CourtSim minorCourt = build(a[0], 111);
        String minorRealm = minorCourt.d.realmList().get(0).id;
        Character formerRuler = minorCourt.ruler(minorRealm);
        Character childHeir = minorCourt.reg.create("Малолетний наследник", "Тест", "north", "m", minorCourt.year() - 8);
        Character adultRegent = minorCourt.reg.holder("chancellor", Courts.realmPlace(minorRealm));
        formerRuler.children.add(childHeir.id); childHeir.father = formerRuler.id;
        var politicalRevisionBeforeSuccession = dev.worldforge.mod.api.WorldForgeApi.revisions()
                .snapshot().orElseThrow()
                .revision(dev.worldforge.mod.api.DomainMutationRevisions.Domain.REALMS_POLITICS);
        Succession.onDeath(minorCourt.reg, minorCourt.defs, minorCourt.d, minorCourt.ed, minorCourt.names,
                112L, formerRuler.id, minorCourt.year(), "primogeniture");
        var politicalRevisionAfterSuccession = dev.worldforge.mod.api.WorldForgeApi.revisions()
                .snapshot().orElseThrow()
                .revision(dev.worldforge.mod.api.DomainMutationRevisions.Domain.REALMS_POLITICS);
        ok(politicalRevisionAfterSuccession == politicalRevisionBeforeSuccession + 1,
                "one canonical succession operation advances REALMS_POLITICS exactly once");
        // Replace every existing ruler post before appointing the fixture heir; appoint() is
        // additive by design and must not leave two sovereigns in the same court.
        String rulerRole = minorCourt.defs.ruler().id;
        String rulerPlace = Courts.realmPlace(minorRealm);
        for (Character existingRuler : new ArrayList<>(minorCourt.reg.holders(rulerRole, rulerPlace)))
            minorCourt.reg.dismiss(existingRuler.id, rulerRole, rulerPlace);
        minorCourt.reg.appoint(childHeir.id, rulerRole, rulerPlace);
        minorCourt.d.realms.get(minorRealm).ruler = childHeir.name;
        minorCourt.regencies.clear();
        List<String> expectedRegentIds = minorCourt.regencyCandidates(minorRealm);
        ok(!expectedRegentIds.isEmpty(), "the test court has at least one eligible adult regent");
        if (!expectedRegentIds.isEmpty()) {
            try (var lease = minorCourt.reg.acquire(expectedRegentIds.get(0))) {
                if (lease != null) adultRegent = lease.get();
            }
        }
        minorCourt.tick(30);
        ok(minorCourt.regency(minorRealm) != null
                        && minorCourt.regency(minorRealm).heir.equals(childHeir.id)
                        && minorCourt.regency(minorRealm).regent.equals(adultRegent.id),
                "underage sovereign receives a regent from the existing adult court");
        String regencySave = minorCourt.toJson();
        CourtSim minorReload = build(a[0], 112);
        minorReload.fromJson(regencySave);
        ok(minorReload.regency(minorRealm) != null
                        && minorReload.regency(minorRealm).regent.equals(adultRegent.id)
                        && minorReload.toJson().equals(regencySave),
                "regency appointment survives deterministic court save/load");
        String[] regencyView = minorCourt.viewJson(minorRealm);
        CourtSim clientCourt = new CourtSim(minorCourt.d, null, minorCourt.reg, minorCourt.defs,
                minorCourt.names, minorCourt.seed, minorCourt.startYear);
        clientCourt.fromJson(regencyView[1]);
        ok(clientCourt.regency(minorRealm) != null
                        && clientCourt.regency(minorRealm).crisis == minorCourt.regency(minorRealm).crisis
                        && clientCourt.regency(minorRealm).crisisStage == minorCourt.regency(minorRealm).crisisStage,
                "court client snapshot retains regency crisis pressure and stage");
        boolean rejectedRegent = false;
        try { minorCourt.appointRegent(minorRealm, childHeir.id); }
        catch (TitleEditor.EditException expected) { rejectedRegent = true; }
        ok(rejectedRegent, "underage ruler cannot appoint themself as regent");
        Object regencyProjection = minorCourt.d.realms.get(minorRealm).props.get("politics.regency.active");
        Object regentProjection = minorCourt.d.realms.get(minorRealm).props.get("politics.regency.regent");
        ok(regencyProjection instanceof Number active && active.intValue() == 1
                        && adultRegent.globalId.equals(regentProjection),
                "active regency and its canonical regent UUID are published to the shared realm projection");
        Object supportProjection = minorCourt.d.realms.get(minorRealm).props.get("politics.regency.council_support");
        ok(supportProjection instanceof Number votes && votes.intValue() >= 0 && votes.intValue() <= 4
                        && minorCourt.regencyCouncilSupport(minorRealm, adultRegent) == votes.intValue(),
                "regent council backing is derived from the existing four canonical council seats");
        for (Council.Seat seat : Council.seats(minorCourt.reg, minorCourt.defs, minorRealm))
            if (seat.occupied() && !seat.holderId.equals(adultRegent.id))
                minorCourt.opinions.add(seat.holderId, adultRegent.id, "Противостояние регенту", -100, minorCourt.year() + 10);
        minorCourt.tick(30);
        ok(minorCourt.regency(minorRealm).crisis >= 8
                        && minorCourt.regency(minorRealm).crisisStage == 0,
                "divided council gradually increases regency crisis pressure without an instant coup");
        String crisisSave = minorCourt.toJson();
        CourtSim crisisReload = build(a[0], 113);
        crisisReload.fromJson(crisisSave);
        ok(crisisReload.regency(minorRealm).crisis == minorCourt.regency(minorRealm).crisis,
                "regency crisis pressure persists through save/load");
        for (int i = 0; i < 20 && minorCourt.regency(minorRealm).crisisStage < 1; i++) minorCourt.tick(30);
        ok(minorCourt.regency(minorRealm).crisisStage >= 1,
                "sustained opposition from the existing royal council escalates into a visible regency crisis");
        int crisisBeforeCompromise = minorCourt.regency(minorRealm).crisis;
        for (Council.Seat seat : Council.seats(minorCourt.reg, minorCourt.defs, minorRealm))
            if (seat.occupied() && !seat.holderId.equals(adultRegent.id))
                minorCourt.opinions.add(seat.holderId, adultRegent.id, "Поддержка компромисса", 100, minorCourt.year() + 10);
        ok(minorCourt.negotiateRegencyCrisis(minorRealm)
                        && minorCourt.regency(minorRealm).crisis < crisisBeforeCompromise,
                "a council-backed compromise reduces regency crisis pressure through the canonical court");
        childHeir.birthYear = minorCourt.year() - 17;
        minorCourt.tick(30);
        ok(minorCourt.regency(minorRealm) == null
                        && ((Number) minorCourt.d.realms.get(minorRealm).props.get("politics.regency.active")).intValue() == 0,
                "regency ends automatically when the sovereign reaches adulthood");
        TitleData.Title highestRealmTitle = null;
        for (String key : t.d.realms.get(r2).titleKeys) {
            TitleData.Title candidate = t.d.findTitle(key);
            if (candidate != null && (highestRealmTitle == null || candidate.tier > highestRealmTitle.tier))
                highestRealmTitle = candidate;
        }
        Object holderId = highestRealmTitle == null ? null : highestRealmTitle.props.get("holderCharacterId");
        ok(highestRealmTitle != null && neu.globalId.equals(holderId),
                "succession publishes the heir's canonical Character UUID to the realm's highest political title");
        ok(t.news.stream().anyMatch(x -> x.contains("Наследует")), "сообщение о наследовании");

        // события для игрока
        CourtSim u = build(a[0], 21);
        String hr = u.d.realmList().get(2).id;
        u.humans.add(hr);
        for (int i = 0; i < 400 && u.pending.stream().noneMatch(p -> p.realm.equals(hr)); i++) u.tick(30);
        ok(u.pending.stream().anyMatch(p -> p.realm.equals(hr)), "игрок получил событие");
        var p0 = u.pending.stream().filter(p -> p.realm.equals(hr)).findFirst().get();
        ok(!u.text(p0).isEmpty() && !u.text(p0).contains("{"), "текст события подставлен: " + u.text(p0));
        u.choose(p0.id, 0);
        ok(u.pending.stream().noneMatch(p -> p.id == p0.id), "ответ закрывает событие");

        // фракции: недовольный вассал
        CourtSim fz = build(a[0], 5);
        List<String> free = new ArrayList<>();
        for (TitleData.Realm r : fz.d.realmList()) if (r.overlordId == null && !r.titleKeys.isEmpty() && r.subjectIds.isEmpty()) free.add(r.id);
        String liege = free.get(0), v1 = free.get(1), v2 = free.get(2);
        fz.ed.setOverlord(v1, liege, "vassal"); fz.ed.setOverlord(v2, liege, "vassal");
        List<String> rebels = new ArrayList<>();
        fz.hooks = new CourtSim.Hooks() { @Override public void independence(String r, String l) { rebels.add(r); } };
        for (String vv : List.of(v1, v2)) fz.opinions.add(fz.ruler(vv).id, fz.ruler(liege).id, "Обида", -100, 0);
        fz.tick(30);
        ok(fz.factions.size() == 1 && fz.factions.values().iterator().next().members.size() == 2, "недовольные вассалы собрались во фракцию");
        fz.syncProps();
        Object publishedFactionPressure = fz.d.realms.get(liege).props.get("politics.faction_pressure");
        Object publishedFactionCount = fz.d.realms.get(liege).props.get("politics.faction_count");
        ok(publishedFactionPressure instanceof Number pressure && pressure.doubleValue() > 0
                        && publishedFactionCount instanceof Number count && count.intValue() == 1,
                "CourtSim publishes its actual faction pressure to the shared realm property bus");
        double pw = fz.factions.values().iterator().next().power;
        ok(pw > 0 && pw < 1, "мощь фракции " + Math.round(pw * 100) + "%");

        CourtSim contractLow = build(a[0], 51);
        contractLow.ed.setOverlord(v1, liege, "vassal");
        contractLow.opinions.add(contractLow.ruler(v1).id, contractLow.ruler(liege).id, "Обида", -30, 0);
        contractLow.d.realms.get(v1).props.put("politics.vassal_loyalty", 0);
        contractLow.tick(30);
        ok(contractLow.factions.size() == 1,
                "low feudal contract loyalty can organize a faction before ruler opinion becomes deeply hostile");

        CourtSim contractHigh = build(a[0], 52);
        contractHigh.ed.setOverlord(v1, liege, "vassal");
        contractHigh.opinions.add(contractHigh.ruler(v1).id, contractHigh.ruler(liege).id, "Обида", -30, 0);
        contractHigh.d.realms.get(v1).props.put("politics.vassal_loyalty", 100);
        contractHigh.tick(30);
        ok(contractHigh.factions.isEmpty(),
                "high contractual loyalty moderates faction recruitment under the same ruler opinion");

        CourtSim liberty = build(a[0], 53);
        liberty.ed.setOverlord(v1, liege, "vassal"); liberty.ed.setOverlord(v2, liege, "vassal");
        liberty.opinions.add(liberty.ruler(v1).id, liberty.ruler(liege).id, "Налоговые злоупотребления", -35, 0);
        liberty.opinions.add(liberty.ruler(v2).id, liberty.ruler(liege).id, "Налоговые злоупотребления", -35, 0);
        List<String> conceded = new ArrayList<>();
        liberty.hooks = new CourtSim.Hooks() {
            @Override public boolean vassalDemands(String l, List<String> members) {
                if (!l.equals(liege)) return false;
                conceded.addAll(members);
                return true;
            }
        };
        liberty.tick(30);
        ok(liberty.factions.size() == 1 && "demands".equals(liberty.factions.values().iterator().next().type),
                "moderately dissatisfied vassals form a liberty faction before demanding independence");
        for (int i = 0; i < 200 && conceded.isEmpty(); i++) liberty.tick(30);
        ok(conceded.size() == 2 && liberty.factions.isEmpty(),
                "successful liberty ultimatum is resolved by the political-domain adapter, not converted into secession");

        int fid = fz.factions.values().iterator().next().id;
        for (int i = 0; i < 200 && rebels.isEmpty(); i++) fz.tick(30);
        ok(rebels.size() == 2, "фракция предъявила ультиматум: " + rebels.size() + " мятежников");
        ok(fz.factions.isEmpty(), "после ультиматума фракция распущена");
        // умиротворение и подавление
        CourtSim fy = build(a[0], 5);
        fy.ed.setOverlord(v1, liege, "vassal"); fy.ed.setOverlord(v2, liege, "vassal");
        fy.opinions.add(fy.ruler(v1).id, fy.ruler(liege).id, "Обида", -100, 0);
        fy.tick(30);
        ok(fy.factions.size() == 1, "одна фракция у одного вассала");
        int before1 = fy.opinion(fy.ruler(v1).id, fy.ruler(liege).id);
        fy.appease(liege, v1);
        ok(fy.opinion(fy.ruler(v1).id, fy.ruler(liege).id) == before1 + 20, "дары улучшают мнение на 20");
        int tries = 0;
        while (!fy.factions.isEmpty() && tries++ < 30) { try { fy.crush(liege, fy.factions.keySet().iterator().next()); } catch (TitleEditor.EditException e) { break; } }
        ok(fy.factions.isEmpty(), "заговор удалось подавить за " + tries + " попыток");

        // долгая симуляция: ИИ, жизнь, фракции без исключений
        CourtSim w = build(a[0], 33);
        int before0 = w.reg.size();
        List<String> struck = new ArrayList<>();
        w.hooks = new CourtSim.Hooks() { @Override public void independence(String realm, String liege) { struck.add(realm + "<" + liege); } };
        w.tick(365 * 60);
        ok(w.reg.size() > before0, "за 60 лет родились люди: " + before0 + " -> " + w.reg.size());
        ok(w.news.size() > 20, "новостей " + w.news.size());
        int deadRulers = 0, living = 0;
        for (TitleData.Realm r : w.d.realmList()) { Character c = w.ruler(r.id); if (c != null && c.alive) living++; }
        ok(living == w.d.realmList().size(), "после 60 лет у всех государств живой правитель");
        System.out.println("фракции: " + w.factions.size() + ", восстаний: " + struck.size());
        w.news.stream().skip(Math.max(0, w.news.size() - 5)).forEach(System.out::println);

        // срез двора для клиента
        CourtSim vs = build(a[0], 41);
        String vr = vs.d.realmList().get(3).id;
        vs.humans.add(vr);
        for (int i = 0; i < 400 && vs.pending.stream().noneMatch(p -> p.realm.equals(vr)); i++) vs.tick(30);
        String[] view = vs.viewJson(vr);
        CharacterRegistry creg = new CharacterRegistry();
        creg.fromJson(view[0]);
        ok(creg.size() < vs.reg.size() / 5, "срез мал: " + creg.size() + " из " + vs.reg.size());
        CourtSim cs = new CourtSim(vs.d, null, creg, vs.defs, new NameBank(), 0L, 300);
        for (String ev : vs.eventSources()) cs.addEvent(ev);
        cs.fromJson(view[1]);
        ok(Council.seats(creg, cs.defs, vr).size() == 4 && Council.seats(creg, cs.defs, vr).stream().allMatch(x -> x.occupied()), "на клиенте совет собирается");
        ok(cs.pending.stream().anyMatch(p -> p.realm.equals(vr) && !cs.text(p).isEmpty()), "на клиенте видно событие");
        ok(cs.ruler(vr) != null && cs.opinion(cs.ruler(vs.d.realmList().get(4).id).id, cs.ruler(vr).id) == vs.opinion(cs.ruler(vs.d.realmList().get(4).id).id, cs.ruler(vr).id), "мнения на клиенте те же");

        // сохранение
        String js = w.toJson();
        CourtSim x = build(a[0], 33);
        x.fromJson(js);
        ok(x.toJson().equals(js), "сохранение и загрузка двора совпадают");
        // A geography-only map may have thousands of unowned titles. They must not
        // receive castellan/villager offices until a realm actually owns their provinces.
        CourtSim unownedMap = build(a[0], 47);
        for (TitleData.Realm unownedRealm : unownedMap.d.realmList()) unownedRealm.titleKeys.clear();
        unownedMap.d.recompute();
        CharacterRegistry unownedRegistry = new CharacterRegistry();
        int unownedCreated = Courts.ensure(unownedMap.d, unownedMap.ed, unownedRegistry,
                unownedMap.defs, unownedMap.names, 47, 300);
        boolean phantomTitleOffice = unownedRegistry.all().stream()
                .flatMap(person -> person.posts.stream())
                .anyMatch(post -> post.place.startsWith("title:"));
        boolean realmCouncilPresent = unownedMap.d.realmList().stream().allMatch(realmEntry ->
                !unownedRegistry.holders(unownedMap.defs.ruler().id, Courts.realmPlace(realmEntry.id)).isEmpty());
        ok(unownedCreated > 0 && !phantomTitleOffice && realmCouncilPresent,
                "unowned map titles do not generate phantom county/barony people while sovereign realm offices remain active");

        System.out.println(fails == 0 ? "ALL OK" : fails + " FAILED");
        if (fails > 0) System.exit(1);
    }
}
