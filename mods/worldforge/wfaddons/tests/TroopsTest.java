package dev.worldforge.tests;

import dev.worldforge.troops.*;
import java.nio.file.*;
import java.util.*;

public class TroopsTest {
    static int fails = 0;
    static int checks = 0;
    static void check(boolean ok, String msg) {
        checks++;
        if (!ok) { fails++; System.out.println("FAIL #" + checks + " " + msg); }
    }

    public static void main(String[] a) throws Exception {
        TroopDefs d = new TroopDefs();
        d.load(Files.readString(Path.of("wf-troops/src/main/resources/data/wf_troops/wf_troops/units.json")));
        check(d.units.size() == 31, "31 боевой архетип, включая восемь новых специализированных подразделений: " + d.units.size());
        check(d.recruitmentBuildings.size() == d.units.size()
                && d.units.values().stream().allMatch(u -> !d.recruitmentCost(u).isEmpty()),
                "каждый архетип имеет здание создания и стоимость снабжения");
        check("archery_range".equals(d.recruitmentBuilding(d.units.get("longbowman")))
                && "stable".equals(d.recruitmentBuilding(d.units.get("horse_archer")))
                && "siege_workshop".equals(d.recruitmentBuilding(d.units.get("trebuchet")))
                && "barracks".equals(d.recruitmentBuilding(d.units.get("footman"))),
                "стрелки, конница, осадные и линейные войска привязаны к профильным зданиям");
        check(d.recruitmentCost(d.units.get("knight")).getOrDefault("iron", 0) > 0
                && d.recruitmentCost(d.units.get("field_medic")).getOrDefault("cloth", 0) > 0,
                "экипировка элитных и вспомогательных войск расходует профильные ресурсы");
        check(d.units.get("halberdier") != null && d.units.get("greatsword") != null
                && d.units.get("longbowman") != null && d.units.get("lancer") != null,
                "добавлены специализированные пехотные и стрелковые ветви");
        check(d.units.get("horse_archer").role().equals("cavalry") && d.units.get("horse_archer").range() >= 6,
                "конный лучник сохраняет кавалерийскую классификацию и дальний бой");
        check(d.units.get("banner_guard").aura() > 0 && d.units.get("field_medic").heal() > 0
                && d.units.get("ballista").siege() > 0 && d.units.get("trebuchet").siege() > d.units.get("ballista").siege(),
                "знаменосцы, медики и осадные специализации имеют отдельные параметры");
        check(d.validate().isEmpty(), "валидация " + d.validate());
        TroopDefs overrideDefs = new TroopDefs();
        overrideDefs.load(Files.readString(Path.of("wf-troops/src/main/resources/data/wf_troops/wf_troops/units.json")));
        Map<String, Object> incompleteOverride = new LinkedHashMap<>();
        incompleteOverride.put("id", "footman");
        incompleteOverride.put("name", "Пехотинец без снабжения");
        incompleteOverride.put("role", "melee");
        incompleteOverride.put("hp", 25);
        incompleteOverride.put("speed", 1);
        overrideDefs.add(incompleteOverride);
        check(!overrideDefs.recruitmentBuildings.containsKey("footman")
                && !overrideDefs.recruitmentCosts.containsKey("footman")
                && overrideDefs.validate().stream().anyMatch(x -> x.contains("footman") && x.contains("здание найма"))
                && overrideDefs.validate().stream().anyMatch(x -> x.contains("footman") && x.contains("стоимость найма")),
                "переопределение архетипа не наследует устаревшие здание и стоимость найма");
        String beforeMalformedOverride = overrideDefs.units.get("footman").name();
        boolean malformedOverrideRejected = false;
        try {
            overrideDefs.load("{\"units\":[{\"id\":\"new_unit\",\"role\":\"melee\"},{");
        } catch (RuntimeException expected) { malformedOverrideRejected = true; }
        check(malformedOverrideRejected && !overrideDefs.units.containsKey("new_unit")
                && overrideDefs.units.get("footman").name().equals(beforeMalformedOverride),
                "ошибочный JSON не оставляет частично применённые архетипы");
        check(TroopProgression.rank(0) == 0 && TroopProgression.rank(100) == 1
                && TroopProgression.rank(300) == 2 && TroopProgression.rank(700) == 3
                && TroopProgression.rank(1500) == 4, "пять ступеней индивидуальной военной выучки");
        check(TroopProgression.addXp(99, 1) == 100
                && TroopProgression.addXp(TroopProgression.MAX_XP - 1, 100) == TroopProgression.MAX_XP,
                "боевой опыт повышает ранг и безопасно ограничивается");
        check(TroopProgression.damageMultiplier(4) > TroopProgression.damageMultiplier(0)
                && TroopProgression.healthMultiplier(4) > TroopProgression.healthMultiplier(0)
                && TroopProgression.armorBonus(4) > TroopProgression.armorBonus(0),
                "ветеранские ранги повышают боевые характеристики");
        boolean negativeXpRejected = false;
        try { TroopProgression.addXp(0, -1); } catch (IllegalArgumentException expected) { negativeXpRejected = true; }
        check(negativeXpRejected, "отрицательный боевой опыт отклоняется");
        TroopDefs bad = new TroopDefs();
        bad.add(new HashMap<>(Map.of("id", "x", "role", "wizard", "hp", 0)));
        check(bad.validate().size() >= 2, "ошибки данных");
        TroopDefs incompleteRecruitment = new TroopDefs();
        incompleteRecruitment.add(new HashMap<>(Map.of("id", "unassigned", "role", "melee", "hp", 20, "speed", 1)));
        check(incompleteRecruitment.validate().stream().anyMatch(x -> x.contains("здание найма"))
                && incompleteRecruitment.validate().stream().anyMatch(x -> x.contains("стоимость найма")),
                "валидация отклоняет архетипы без здания и стоимости найма");
        TroopDefs nonFinite = new TroopDefs();
        nonFinite.add(new HashMap<>(Map.of("id", "nan_unit", "role", "melee", "hp", Double.NaN, "speed", Double.POSITIVE_INFINITY)));
        check(nonFinite.validate().stream().anyMatch(x -> x.contains("здоровье"))
                && nonFinite.validate().stream().anyMatch(x -> x.contains("скорость")),
                "валидация отклоняет NaN и бесконечные характеристики");

        // mixed civilian + military command routing
        MixedOrders.Plan mixedMove = MixedOrders.plan(Squads.Kind.MOVE, true, true);
        check(mixedMove.commandTroops() && mixedMove.workers() == MixedOrders.WorkerAction.MOVE,
                "one move order routes independently to selected workers and troops");
        MixedOrders.Plan mixedAttack = MixedOrders.plan(Squads.Kind.ATTACK, true, true);
        check(mixedAttack.commandTroops() && mixedAttack.workers() == MixedOrders.WorkerAction.NONE,
                "direct attack never turns civilian workers into combat units");
        MixedOrders.Plan mixedHold = MixedOrders.plan(Squads.Kind.HOLD, true, true);
        check(mixedHold.commandTroops() && mixedHold.workers() == MixedOrders.WorkerAction.HOLD,
                "hold order reaches both military and civilian selection");
        MixedOrders.Plan workerOnly = MixedOrders.plan(Squads.Kind.MOVE, true, false);
        check(!workerOnly.commandTroops() && workerOnly.workers() == MixedOrders.WorkerAction.MOVE,
                "worker-only selection receives movement without creating a military squad");
        check(MixedOrders.plan(Squads.Kind.STOP, true, true).workers() == MixedOrders.WorkerAction.STOP,
                "stop order is routed to both selected unit categories");
        check(MixedOrders.plan(Squads.Kind.FOLLOW, true, true).workers() == MixedOrders.WorkerAction.FOLLOW,
                "follow order remains a follow command for selected residents, not a move to world origin");
        check(MixedOrders.plan(Squads.Kind.RETREAT, true, true).workers() == MixedOrders.WorkerAction.STOP,
                "military retreat never sends civilian workers to world origin");

        // appointed commander / hero leadership
        check(Leadership.aura(8, true, false, 0) == 20,
                "appointed commander adds command aura to the unit's native aura");
        check(Leadership.aura(0, true, true, 4) == 22,
                "hero leadership combines appointment, hero status and skill rank");
        check(Leadership.commandCapacity(false, 0) == 20
                        && Leadership.commandCapacity(true, 5) == 50,
                "hero and leadership rank increase command capacity");
        check(Leadership.moraleMultiplier(true, 5) > Leadership.moraleMultiplier(false, 0),
                "hero leadership improves squad morale");

        // field supply and operational readiness
        OperationalSupply.State supply = new OperationalSupply.State();
        OperationalSupply.Report emptySupply = OperationalSupply.step(supply, 10, 1);
        check(emptySupply.status() == OperationalSupply.Status.LOW
                        && emptySupply.shortage() == 10 && supply.readiness < 1,
                "unsupplied squads lose readiness according to ration deficit");
        OperationalSupply.deliver(supply, 20);
        OperationalSupply.Report supplied = OperationalSupply.step(supply, 10, 1);
        check(supplied.status() == OperationalSupply.Status.SUPPLIED
                        && supplied.consumed() == 10 && supply.rations == 10,
                "delivered field rations cover squad demand and leave a reserve");
        check(OperationalSupply.combatMultiplier(supply) > 0.65
                        && OperationalSupply.movementMultiplier(supply) > 0.70,
                "readiness controls combat and movement effectiveness");
        boolean invalidSupplyRejected = false;
        try { OperationalSupply.deliver(supply, Double.NaN); }
        catch (IllegalArgumentException expected) { invalidSupplyRejected = true; }
        check(invalidSupplyRejected, "invalid supply deliveries are rejected");

        // campaign operations state machine
        CampaignOperation operation = new CampaignOperation("op-1", "owner", CampaignOperation.Objective.SIEGE, 120, -40);
        check(operation.assign("s1", "owner") && !operation.assign("s2", "enemy"),
                "operation accepts only friendly assigned squads");
        check(operation.waypoint(20, 10) && operation.waypoint(60, -10) && operation.start(),
                "operation assembles assigned squads along explicit waypoints");
        check(!operation.advance(0.3) && operation.phase == CampaignOperation.Phase.RESUPPLYING,
                "operation pauses its advance below the supply readiness threshold");
        check(operation.advance(0.9) && operation.engage() && operation.hold(),
                "operation transitions from advance to engagement and tactical hold");
        check(operation.complete("objective secured") && operation.terminal(),
                "operation records a terminal outcome exactly once");

        // строи
        for (Formations.Type t : Formations.Type.values()) {
            for (int n : new int[]{1, 5, 17, 40}) {
                List<Formations.Slot> s = Formations.slots(t, n, 1.5);
                check(s.size() == n, t + " мест " + n);
                Set<String> uniq = new HashSet<>();
                for (Formations.Slot x : s) uniq.add(Math.round(x.x() * 100) + ":" + Math.round(x.z() * 100));
                if (t != Formations.Type.LOOSE) check(uniq.size() == n, t + " без наложений " + n);
            }
        }
        List<Formations.Slot> line = Formations.slots(Formations.Type.LINE, 5, 2);
        check(line.stream().allMatch(s -> s.z() == 0), "шеренга в одну линию");
        List<double[]> p0 = Formations.place(Formations.slots(Formations.Type.COLUMN, 4, 2), 100, 100, 0);
        check(Math.abs(p0.get(0)[0] - p0.get(2)[0]) < 1e-9 && Math.abs(p0.get(0)[1] - p0.get(2)[1]) > 1, "колонна вытянута по курсу");
        double yaw = Formations.yawTo(0, 0, 10, 0);
        check(Math.abs(yaw - (-90)) < 1e-6, "yaw на восток " + yaw);
        List<String> roles = List.of("ranged", "melee", "cavalry", "melee", "ranged");
        List<Formations.Slot> sl = Formations.slots(Formations.Type.BLOCK, 5, 1.5);
        int[] as = Formations.assign(roles, sl, null);
        check(new HashSet<>(Arrays.asList(Arrays.stream(as).boxed().toArray())).size() == 5, "места уникальны");
        check(sl.get(as[1]).z() >= sl.get(as[0]).z(), "ближний бой впереди стрелков");
        check(Math.abs(sl.get(as[2]).x()) >= Math.abs(sl.get(as[1]).x())
                        && Math.abs(sl.get(as[2]).x()) >= Math.abs(sl.get(as[0]).x()),
                "автоматическая расстановка выводит кавалерию на фланг");
        List<String> extendedRoles = List.of("siege", "support", "ranged", "melee", "cavalry");
        int[] extended = Formations.assign(extendedRoles, sl, null);
        check(new HashSet<>(Arrays.stream(extended).boxed().toList()).size() == extendedRoles.size(),
                "расширенные тактические роли сохраняют уникальные UUID-слоты");
        check(sl.get(extended[0]).z() <= sl.get(extended[2]).z()
                        && sl.get(extended[1]).z() <= sl.get(extended[2]).z(),
                "осадная техника и поддержка не вытесняют стрелков на переднюю линию");

        // отряды
        Squads sq = new Squads();
        Squads.Squad s1 = sq.create("p1", "Гвардия", List.of("a", "b", "c", "d", "e", "f"));
        check(sq.squadOf("c") == s1, "членство");
        Squads.Squad part = sq.commandUnits("p1", List.of("a", "b"), Squads.Order.move(10, 20), false);
        check(part != s1 && part.transientSelection && part.members.size() == 2 && s1.members.size() == 6,
                "частичное RTS-выделение не меняет постоянный состав");
        check(part.current().kind() == Squads.Kind.MOVE && sq.squadOf("a") == s1
                        && sq.controlledMembers(s1).equals(List.of("c", "d", "e", "f")),
                "временный приказ перехватывает только выбранных бойцов");
        Squads.Squad all = sq.commandUnits("p1", s1.members, Squads.Order.of(Squads.Kind.HOLD), false);
        check(all == s1 && s1.current().kind() == Squads.Kind.HOLD && sq.controlledMembers(s1).size() == 6,
                "выбор полного отряда сохраняет постоянную идентичность");
        check(sq.commandUnits("p2", List.of("a"), Squads.Order.move(0, 0), false) == null, "чужие солдаты не слушаются");
        Squads.Squad mix = sq.commandUnits("p1", List.of("a", "c"), Squads.Order.move(1, 1), false);
        check(mix.transientSelection && mix.members.size() == 2 && sq.squadOf("a") == s1
                        && sq.squadOf("c") == s1 && sq.controlledMembers(s1).size() == 4,
                "смешанный временный выбор не объединяет постоянный состав");
        check(sq.all().stream().allMatch(s -> !s.members.isEmpty()), "пустые отряды удалены");
        sq.command(mix.id, Squads.Order.move(5, 5), true);
        check(mix.queue.size() == 2, "очередь приказов (Shift)");
        sq.completeCurrent(mix.id);
        check(mix.queue.size() == 1, "приказ выполнен");
        sq.command(mix.id, Squads.Order.of(Squads.Kind.STOP), false);
        check(mix.current() != null && mix.current().kind() == Squads.Kind.STOP && sq.controlledMembers(s1).size() == 4, "стоп сохраняется до серверного исполнения");
        sq.completeCurrent(mix.id);
        check(sq.get(mix.id) == null && sq.controlledMembers(s1).size() == 4
                        && s1.detachedMembers.containsAll(List.of("a", "c")),
                "частичный приказ оставляет бойцов на новой позиции и исключает возврат в старые слоты");
        check(sq.all().stream().noneMatch(s -> s.transientSelection), "временные выборки не попадают в публичный каталог постоянных отрядов");
        Squads.Squad reform = sq.commandUnits("p1", List.of("a", "b"),
                new Squads.Order(Squads.Kind.REFORM, 30, 40, ""), false);
        check(reform != null && reform.transientSelection && reform.current().kind() == Squads.Kind.REFORM
                        && sq.squadOf("a") == s1 && s1.members.size() == 6,
                "перестроение является временным приказом без дробления постоянного отряда");
        sq.completeCurrent(reform.id);
        check(sq.get(reform.id) == null && sq.controlledMembers(s1).size() == 3
                        && s1.detachedMembers.containsAll(List.of("a", "b", "c")),
                "завершённое перестроение сохраняет новую позицию частично выбранных бойцов");
        sq.command(s1.id, Squads.Order.move(50, 60), false);
        check(s1.detachedMembers.isEmpty() && sq.controlledMembers(s1).size() == 6,
                "новый общий приказ постоянному отряду возвращает всех бойцов под общий строй");
        Squads.Squad big = sq.create("p1", "Толпа", new ArrayList<>(java.util.stream.IntStream.range(0, 60).mapToObj(i -> "u" + i).toList()));
        check(big.members.size() == Squads.MAX_SIZE, "лимит отряда");
        sq.remove("u0");
        check(!big.members.contains("u0"), "смерть удаляет из отряда");
        check(!sq.merge(s1.id, mix.id), "временная RTS-выборка не может участвовать в постоянном слиянии");
        Squads duplicateInput = new Squads();
        Squads.Squad uniqueSquad = duplicateInput.create("p1", "Unique", Arrays.asList("x", "x", "", null, "y"));
        check(uniqueSquad.members.equals(List.of("x", "y")), "создание отряда удаляет дубликаты и пустые UUID");
        Squads partialMerge = new Squads();
        Squads.Squad receiver = partialMerge.create("p1", "Receiver", java.util.stream.IntStream.range(0, 39).mapToObj(i -> "r" + i).toList());
        Squads.Squad donor = partialMerge.create("p1", "Donor", List.of("d1", "d2", "d3"));
        donor.initial = 6;
        check(partialMerge.merge(receiver.id, donor.id) && receiver.members.size() == 40
                && donor.members.equals(List.of("d2", "d3")) && receiver.initial == 41 && donor.initial == 4,
                "частичное слияние переносит только доступных бойцов и пропорциональные потери");
        check(!partialMerge.merge(receiver.id, donor.id), "слияние полного отряда отклоняется без потери бойцов");

        Squads planMerge = new Squads();
        Squads.Squad receiverPlan = planMerge.create("p1", "Receiver plan", List.of("r1", "r2"));
        Squads.Squad donorPlan = planMerge.create("p1", "Donor plan", List.of("d1", "d2"));
        planMerge.command(donorPlan.id, Squads.Order.move(80, 90), false);
        long receiverEpoch = receiverPlan.orderGeneration();
        planMerge.setParticipantFeedback(receiverPlan.id,
                new Squads.MemberRef(Squads.MemberKind.TROOP, "r1"), receiverEpoch,
                new Squads.ParticipantFeedback("COMPLETED", "", true, false, false, 0));
        check(planMerge.merge(receiverPlan.id, donorPlan.id)
                        && receiverPlan.current() != null && receiverPlan.current().x() == 80
                        && receiverPlan.orderGeneration() > receiverEpoch
                        && receiverPlan.participantFeedback.isEmpty(),
                "слияние принимает план донора и инвалидирует обратную связь прежнего приказа");
        Squads splitEpochs = new Squads();
        Squads.Squad mixedSource = splitEpochs.create("p1", "Mixed source", List.of("troop-a", "troop-b"));
        Squads.MemberRef character = new Squads.MemberRef(Squads.MemberKind.CHARACTER, "character-a");
        Squads.MemberRef worker = new Squads.MemberRef(Squads.MemberKind.WORKER, "worker-a");
        Squads.MemberRef external = new Squads.MemberRef(Squads.MemberKind.EXTERNAL_MOB, "external-a");
        check(splitEpochs.addMember(mixedSource.id, character)
                        && splitEpochs.addMember(mixedSource.id, worker)
                        && splitEpochs.addMember(mixedSource.id, external),
                "смешанный канонический состав допускает все типы участников");
        splitEpochs.command(mixedSource.id, Squads.Order.move(32, 48), false);
        long splitGeneration = mixedSource.orderGeneration();
        mixedSource.recipientEntities.put(character, "body-character");
        mixedSource.recipientEntities.put(worker, "body-worker");
        mixedSource.recipientEntities.put(external, "body-external");
        mixedSource.dispatchedParticipantOrders.put(character, "MOVE:32:48");
        splitEpochs.setParticipantFeedback(mixedSource.id, character, splitGeneration,
                new Squads.ParticipantFeedback("EXECUTING", "", true, true, false, 6));
        splitEpochs.setParticipantFeedback(mixedSource.id, worker, splitGeneration,
                new Squads.ParticipantFeedback("WAITING", "chunk", false, false, false, -1));
        splitEpochs.setParticipantFeedback(mixedSource.id, external, splitGeneration,
                new Squads.ParticipantFeedback("EXECUTING", "", true, true, false, 8));
        Squads.Squad splitTarget = splitEpochs.splitRoster(mixedSource.id, List.of(character, worker, external));
        check(splitTarget != null && splitTarget.orderGeneration() == splitGeneration
                        && mixedSource.orderGeneration() == splitGeneration
                        && splitTarget.current() != null && splitTarget.current().kind() == Squads.Kind.MOVE,
                "обе части сохраняют активный план и независимый контекст поколения");
        check(splitTarget.roster.containsAll(List.of(character, worker, external))
                        && mixedSource.roster.equals(List.of(new Squads.MemberRef(Squads.MemberKind.TROOP, "troop-a"),
                                new Squads.MemberRef(Squads.MemberKind.TROOP, "troop-b"))),
                "разделение перемещает только выбранные типизированные идентификаторы");
        check(splitTarget.recipientEntities.get(character).equals("body-character")
                        && splitTarget.recipientEntities.get(worker).equals("body-worker")
                        && splitTarget.recipientEntities.get(external).equals("body-external")
                        && splitTarget.participantFeedback.get(character).generation() == splitGeneration
                        && splitTarget.participantFeedback.get(worker).state().equals("WAITING")
                        && splitTarget.participantFeedback.get(external).generation() == splitGeneration
                        && splitTarget.dispatchedParticipantOrders.containsKey(character),
                "разделение переносит адреса тел, статусы и отметки диспетчеризации");
        splitEpochs.setParticipantFeedback(splitTarget.id, character, splitGeneration - 1,
                new Squads.ParticipantFeedback("COMPLETED", "late", true, false, false, 0));
        check(splitTarget.participantFeedback.get(character).state().equals("EXECUTING"),
                "старое подтверждение не принимается новой частью отряда");
        splitEpochs.setParticipantFeedback(mixedSource.id, character, splitGeneration,
                new Squads.ParticipantFeedback("COMPLETED", "old owner", true, false, false, 0));
        check(!mixedSource.participantFeedback.containsKey(character),
                "старый владелец больше не принимает подтверждения перемещённого участника");
        check(!splitEpochs.claimParticipantOrder(mixedSource.id, character, "MOVE:32:48"),
                "старый владелец не может повторно отправить приказ перемещённому участнику");

        String json = sq.toJson();
        Squads sq2 = new Squads();
        sq2.fromJson(json);
        check(sq2.all().size() == sq.all().size() && sq2.get(s1.id).members.equals(s1.members), "сохранение/загрузка");
        Squads detachedPersistence = new Squads();
        Squads.Squad detachedSquad = detachedPersistence.create("owner", "Detached", List.of("d-a", "d-b", "d-c"));
        Squads.Squad detachedOrder = detachedPersistence.commandUnits("owner", List.of("d-a"),
                Squads.Order.move(9, 12), false);
        detachedPersistence.completeCurrent(detachedOrder.id);
        Squads detachedRestored = new Squads();
        detachedRestored.fromJson(detachedPersistence.toJson());
        Squads.Squad restoredDetached = detachedRestored.get(detachedSquad.id);
        check(restoredDetached != null && restoredDetached.detachedMembers.contains("d-a")
                        && detachedRestored.controlledMembers(restoredDetached).equals(List.of("d-b", "d-c")),
                "частичный приказ сохраняет новое положение и detached-состояние после загрузки");
        detachedRestored.command(restoredDetached.id, Squads.Order.move(20, 25), false);
        check(restoredDetached.detachedMembers.isEmpty()
                        && detachedRestored.controlledMembers(restoredDetached).size() == 3,
                "общий приказ после загрузки снова собирает постоянный отряд");
        check(sq2.create("p1", "", List.of("zz")).id.compareTo("s") > 0 && sq2.get("s" + 99) == null, "счётчик продолжается");
        check(sq.viewJson("p1").startsWith("[{"), "view");

        Squads damaged = new Squads();
        damaged.fromJson("{\"counter\":2,\"squads\":[null,7,{\"id\":\"s1\",\"name\":\"bad\",\"owner\":\"p1\",\"members\":[\"u1\",\"u1\",null,\"u2\",7],\"cx\":1e999,\"morale\":-4},{\"id\":\"s2\",\"name\":\"\"},{\"id\":\"s3\",\"owner\":\"p1\",\"members\":[\"u1\",\"u3\"]}]}");
        check(damaged.all().size() == 2 && damaged.get("s1").members.equals(List.of("u1", "u2"))
                && damaged.get("s3").members.equals(List.of("u3"))
                && damaged.get("s1").cx == 0 && damaged.get("s1").morale == 0,
                "загрузка повреждённых отрядов фильтрует записи и дубли UUID, сохраняя неповреждённые бойцовские записи");
        String escaped = damaged.create("p1", "Guard \"North\\Wing\n", List.of("u4")).name;
        Squads escapedRoundTrip = new Squads();
        escapedRoundTrip.fromJson(damaged.toJson());
        check(escaped.equals(escapedRoundTrip.get("s4").name), "сериализация и обратная загрузка экранируют кавычки, слеши и переводы строк");
        Squads orderPersistence = new Squads();
        Squads.Squad ordered = orderPersistence.create("p1", "Persistent", List.of("unit-a"));
        orderPersistence.command(ordered.id, Squads.Order.move(12.5, -7.25), false);
        long firstGeneration = ordered.orderGeneration();
        orderPersistence.command(ordered.id, Squads.Order.move(13.5, -8.25), false);
        check(ordered.orderGeneration() == firstGeneration + 1
                        && ordered.current().x() == 13.5,
                "каждый новый немедленный приказ получает новое поколение");
        firstGeneration = ordered.orderGeneration();
        Squads.MemberRef generationMember = new Squads.MemberRef(Squads.MemberKind.TROOP, "unit-a");
        orderPersistence.setParticipantFeedback(ordered.id, generationMember, firstGeneration,
                new Squads.ParticipantFeedback("EXECUTING", "", true, true, false, 4));
        orderPersistence.command(ordered.id,
                new Squads.Order(Squads.Kind.ATTACK, 0, 0, "00000000-0000-0000-0000-000000000001"), true);
        check(ordered.orderGeneration() == firstGeneration,
                "добавление команды в очередь не меняет поколение активного приказа");
        orderPersistence.setParticipantFeedback(ordered.id, generationMember, firstGeneration,
                new Squads.ParticipantFeedback("COMPLETED", "ответ активного приказа", true, false, false, 0));
        check(ordered.participantFeedback.get(generationMember).state().equals("COMPLETED"),
                "очередь не инвалидирует подтверждение ещё активного приказа");
        orderPersistence.completeCurrent(ordered.id);
        long secondGeneration = ordered.orderGeneration();
        check(secondGeneration > firstGeneration && ordered.current().kind() == Squads.Kind.ATTACK,
                "переход к следующей команде повышает поколение");
        orderPersistence.setParticipantFeedback(ordered.id, generationMember, firstGeneration,
                new Squads.ParticipantFeedback("COMPLETED", "late", true, false, false, 0));
        check(!ordered.participantFeedback.containsKey(generationMember),
                "поздний ответ после перехода очереди отбрасывается");
        orderPersistence.setParticipantFeedback(ordered.id, generationMember, secondGeneration,
                new Squads.ParticipantFeedback("EXECUTING", "", true, true, false, 2));
        check(ordered.participantFeedback.get(generationMember).generation() == secondGeneration,
                "ответ актуального поколения принимается и маркируется");
        Squads orderRestored = new Squads();
        orderRestored.fromJson(orderPersistence.toJson());
        check(orderRestored.get(ordered.id).orderGeneration() == secondGeneration,
                "поколение активного приказа сохраняется и восстанавливается");
        check(orderRestored.get(ordered.id).queue.size() == 1
                && orderRestored.get(ordered.id).current().kind() == Squads.Kind.ATTACK
                && orderRestored.get(ordered.id).current().target().endsWith("0001"),
                "сохранение и восстановление активного приказа и очереди отряда");

        Squads completion = new Squads();
        Squads.Squad mixedCompletion = completion.create("owner", "Mixed completion", List.of("soldier-a"));
        Squads.MemberRef completionNpc = new Squads.MemberRef(Squads.MemberKind.CHARACTER, "npc-a");
        Squads.MemberRef completionWorker = new Squads.MemberRef(Squads.MemberKind.WORKER, "worker-a");
        Squads.MemberRef completionMob = new Squads.MemberRef(Squads.MemberKind.EXTERNAL_MOB, "mob-a");
        completion.addMember(mixedCompletion.id, completionNpc);
        completion.addMember(mixedCompletion.id, completionWorker);
        completion.addMember(mixedCompletion.id, completionMob);
        completion.command(mixedCompletion.id, Squads.Order.move(40, 50), false);
        long moveGeneration = mixedCompletion.orderGeneration();
        completion.setParticipantFeedback(mixedCompletion.id, completionNpc, moveGeneration,
                new Squads.ParticipantFeedback("COMPLETED", "", true, false, false, 0));
        completion.setParticipantFeedback(mixedCompletion.id, completionWorker, moveGeneration,
                new Squads.ParticipantFeedback("EXECUTING", "", true, true, false, 5));
        completion.setParticipantFeedback(mixedCompletion.id, completionMob, moveGeneration,
                new Squads.ParticipantFeedback("COMPLETED", "", true, false, false, 0));
        check(!completion.nonTroopParticipantsComplete(mixedCompletion, Squads.Kind.MOVE),
                "смешанный приказ MOVE ждёт незавершённого рабочего");
        completion.setParticipantFeedback(mixedCompletion.id, completionWorker, moveGeneration,
                new Squads.ParticipantFeedback("COMPLETED", "", true, false, false, 0));
        check(completion.nonTroopParticipantsComplete(mixedCompletion, Squads.Kind.MOVE),
                "смешанный MOVE завершён только после подтверждения всех трёх адаптеров");
        completion.command(mixedCompletion.id, new Squads.Order(Squads.Kind.ATTACK, 0, 0,
                "00000000-0000-0000-0000-000000000001"), false);
        long attackGeneration = mixedCompletion.orderGeneration();
        completion.setParticipantFeedback(mixedCompletion.id, completionNpc, attackGeneration,
                new Squads.ParticipantFeedback("COMPLETED", "", true, false, false, 0));
        completion.setParticipantFeedback(mixedCompletion.id, completionMob, attackGeneration,
                new Squads.ParticipantFeedback("COMPLETED", "", true, false, false, 0));
        completion.setParticipantFeedback(mixedCompletion.id, completionWorker, attackGeneration,
                new Squads.ParticipantFeedback("IDLE", "Рабочий не боевой участник", true, false, false, -1));
        check(completion.nonTroopParticipantsComplete(mixedCompletion, Squads.Kind.ATTACK),
                "ATTACK не блокируется рабочим, которому боевой приказ не назначается");
        completion.setParticipantFeedback(mixedCompletion.id, completionMob, attackGeneration,
                new Squads.ParticipantFeedback("WAITING", "чанк выгружен", false, false, false, -1));
        check(!completion.nonTroopParticipantsComplete(mixedCompletion, Squads.Kind.ATTACK),
                "выгруженный внешний моб не считается завершившим приказ");
        Squads damagedOrders = new Squads();
        damagedOrders.fromJson("{\"squads\":[{\"id\":\"s1\",\"owner\":\"p1\",\"members\":[\"u1\"],\"queue\":[null,7,{\"kind\":\"UNKNOWN\"},{\"kind\":\"MOVE\",\"x\":4,\"z\":5}]}]}");
        check(damagedOrders.get("s1").queue.size() == 1 && damagedOrders.get("s1").current().x() == 4,
                "повреждённая команда не скрывает последующие корректные команды");

        // commander Character ID persistence
        Squads ledSquads = new Squads();
        Squads.Squad ledSquad = ledSquads.create("owner", "Vanguard", List.of("unit-commander", "unit-guard"));
        check(ledSquads.appointLeader(ledSquad.id, "c42", true, 7)
                        && ledSquad.leaderCharacterId.equals("c42") && ledSquad.leaderHero && ledSquad.leadershipRank == 7,
                "squad commander references the canonical character id and hero progression");
        check(!ledSquads.appointLeader(ledSquad.id, "invalid id", false, 0),
                "invalid commander character ids are rejected");
        Squads ledRestored = new Squads();
        ledRestored.fromJson(ledSquads.toJson());
        Squads.Squad loadedLeader = ledRestored.get(ledSquad.id);
        check(loadedLeader != null && loadedLeader.leaderCharacterId.equals("c42")
                        && loadedLeader.leaderHero && loadedLeader.leadershipRank == 7,
                "commander identity and hero leadership survive save/load");
        check(ledRestored.appointLeader(ledSquad.id, "", false, 0)
                        && loadedLeader.leaderCharacterId.isEmpty() && !loadedLeader.leaderHero,
                "commander can be safely relieved from command");

        // выделение
        UnitSelection sel = new UnitSelection();
        List<UnitSelection.Screen> sc = List.of(
                new UnitSelection.Screen("a", "footman", 100, 100, 10, true), new UnitSelection.Screen("b", "footman", 130, 100, 10, true),
                new UnitSelection.Screen("c", "archer", 300, 200, 10, true), new UnitSelection.Screen("d", "footman", 500, 500, 10, false));
        check(sel.click(sc, 101, 99, false, 0) && sel.selected().equals(Set.of("a")), "клик");
        sel.click(sc, 131, 100, true, 1000);
        check(sel.selected().equals(Set.of("a", "b")), "shift добавляет");
        sel.click(sc, 131, 100, true, 2000);
        check(sel.selected().equals(Set.of("a")), "shift убирает");
        sel.click(sc, 300, 200, false, 5000); sel.click(sc, 300, 200, false, 5200);
        check(sel.selected().equals(Set.of("c")), "двойной клик по единственному типу");
        sel.click(sc, 100, 100, false, 9000); sel.click(sc, 100, 100, false, 9200);
        check(sel.selected().equals(Set.of("a", "b")), "двойной клик - все того же типа на экране (невидимых нет) " + sel.selected());
        check(!sel.click(sc, 700, 700, false, 20000) && sel.selected().isEmpty(), "клик в пустоту снимает выбор");
        UnitSelection missReset = new UnitSelection();
        missReset.click(sc, 100, 100, false, 0);
        missReset.click(sc, 700, 700, false, 100);
        missReset.click(sc, 100, 100, false, 200);
        check(missReset.selected().equals(Set.of("a")), "клик в пустоту сбрасывает последовательность двойного клика");
        check(sel.box(sc, 50, 50, 350, 250, false) == 3, "рамка");
        check(!UnitSelection.isBox(10, 10, 12, 13) && UnitSelection.isBox(10, 10, 40, 40), "малая рамка - клик");
        sel.saveGroup(0);
        check(!sel.recallGroup(0, Set.of("a", "c")), "нулевая группа не используется");
        sel.saveGroup(1); sel.clear();
        check(sel.recallGroup(1, Set.of("a", "c")) && sel.selected().equals(Set.of("a", "c")), "группа 1, павшие убраны");
        UnitSelection clockSelection = new UnitSelection();
        clockSelection.click(sc, 100, 100, false, 1000);
        clockSelection.click(sc, 100, 100, false, 900);
        check(clockSelection.selected().equals(Set.of("a")), "откат системного времени не считается двойным кликом");
        List<UnitSelection.Screen> mixedScreens = Arrays.asList(
                new UnitSelection.Screen("valid", "worker", 10, 10, 5, true),
                new UnitSelection.Screen("bad-x", "worker", Double.NaN, 10, 5, true),
                new UnitSelection.Screen("bad-radius", "worker", 10, 10, Double.POSITIVE_INFINITY, true),
                new UnitSelection.Screen("", "worker", 10, 10, 5, true),
                null);
        UnitSelection guardedSelection = new UnitSelection();
        check(guardedSelection.click(mixedScreens, 10, 10, false, 10)
                && guardedSelection.selected().equals(Set.of("valid")), "выбор игнорирует повреждённые и пустые экранные сущности");
        check(!guardedSelection.click(mixedScreens, Double.NaN, 10, false, 11)
                && guardedSelection.selected().equals(Set.of("valid")), "некорректная позиция курсора не меняет выбор");
        guardedSelection.set(Arrays.asList("valid", null, "", "valid"));
        check(guardedSelection.selected().equals(Set.of("valid")), "установка выбора фильтрует пустые идентификаторы");
        guardedSelection.saveGroup(1);
        guardedSelection.retain(Set.of());
        check(guardedSelection.recallGroup(1, Set.of("valid")) == false, "очистка живых сущностей очищает и состав групп");

        // проекция
        double[] vp = Projection.mul(Projection.perspective(70, 16 / 9.0, 0.05, 512), Projection.view(0, 30));
        double[] pt = Projection.project(vp, 0, -5, 10, 1600, 900);
        check(pt[2] > 0, "точка перед камерой");
        double[] inv = Projection.invert(vp);
        check(inv != null, "обратимость");
        double[] dir = Projection.ray(inv, pt[0], pt[1], 1600, 900);
        double[] hit = Projection.hitPlane(dir, -5);
        check(hit != null && Math.abs(hit[0]) < 1e-3 && Math.abs(hit[2] - 10) < 1e-2, "луч попадает в точку на земле " + Arrays.toString(hit));
        check(Projection.project(vp, 0, 0, -10, 1600, 900)[2] < 0, "позади камеры");

        // камера
        CameraRig cam = new CameraRig();
        cam.start(100, 100, 0, CameraRig.View.SKY);
        double[] pos = cam.position(64);
        check(pos[1] > 64 + 30 && Math.abs(pos[0] - 100) < 1e-9 && pos[2] < 100, "камера сверху и позади фокуса " + Arrays.toString(pos));
        double bz = cam.fz; cam.pan(1, 0, 0.05, false);
        check(cam.fz > bz && Math.abs(cam.fx - 100) < 1e-6, "W двигает вперёд по курсу (yaw 0 -> +Z)");
        double bx = cam.fx; cam.pan(0, 1, 0.05, false);
        check(cam.fx < bx, "D двигает вправо (yaw 0 -> -X)");
        cam.yaw = 90; bx = cam.fx; cam.pan(1, 0, 0.05, false);
        check(cam.fx < bx, "yaw 90: вперёд = -X");
        double d1 = cam.zoom; cam.zoomBy(3);
        check(cam.zoom < d1 && cam.zoom >= CameraRig.MIN_ZOOM, "приближение");
        cam.zoomBy(-100); check(cam.zoom == CameraRig.MAX_ZOOM, "потолок высоты");
        cam.zoomBy(500); check(cam.zoom == CameraRig.MIN_ZOOM, "пол высоты");
        cam.setZoom(31); check(cam.zoom == 31, "ползунок задаёт точную дистанцию камеры");
        cam.setZoom(1000); check(cam.zoom == CameraRig.MAX_ZOOM, "ползунок ограничен максимальной дистанцией");
        cam.setZoom(Double.NaN); check(cam.zoom == CameraRig.MAX_ZOOM, "некорректное значение дистанции игнорируется");
        cam.focusOn(1000, 1000); cam.clamp(0, 0);
        check(Math.hypot(cam.fx, cam.fz) <= cam.effectiveLeash() + 1e-6, "привязь к игроку с учётом радиуса текущего режима камеры");
        cam.rotate(400, 500); check(cam.pitch == CameraRig.MAX_PITCH && Math.abs(cam.yaw) < 360, "поворот и наклон ограничены");
        cam.cycle(); for (int i = 0; i < 100; i++) cam.updateTransition(0.1);
        check(cam.view == CameraRig.View.TACTICS && Math.abs(cam.pitch - CameraRig.View.TACTICS.pitch) < 1e-6, "плавный переход со стратегической камеры на изометрическую");
        cam.cycle(); for (int i = 0; i < 100; i++) cam.updateTransition(0.1);
        check(cam.view == CameraRig.View.FREE && Math.abs(cam.pitch - CameraRig.View.FREE.pitch) < 1e-6, "плавный переход на свободную камеру");
        cam.cycle(); for (int i = 0; i < 100; i++) cam.updateTransition(0.1);
        check(cam.view == CameraRig.View.TOP_DOWN && Math.abs(cam.pitch - CameraRig.View.TOP_DOWN.pitch) < 1e-6, "переход к виду сверху без сброса состояния отрядов");
        double[] es = CameraRig.edgeScroll(2, 300, 1600, 900);
        check(es[0] == -1 && es[1] == 0, "скролл у левого края");
        check(CameraRig.edgeScroll(800, 450, 1600, 900)[0] == 0, "в центре не скроллит");
        CameraRig c2 = new CameraRig(); c2.start(0, 0, 0, CameraRig.View.SKY); double[] cp = c2.position(10);
        double[] vp2 = Projection.mul(Projection.perspective(70, 16 / 9.0, 0.05, 512), Projection.view(0, CameraRig.View.SKY.pitch));
        check(vp2 != null && cp[1] > 10, "положение камеры над землёй");

        // призрак здания
        BuildGhost.Def farm = new BuildGhost.Def("farm", "Ферма", "food", 5, 5, Map.of("wood", 15, "stone", 4), "");
        List<BuildGhost.Rect> taken = List.of(new BuildGhost.Rect(100, 100, 5, 5));
        check(BuildGhost.check(farm, 100, 100, 100, 100, taken, Map.of()).equals("Место занято"), "занято");
        check(BuildGhost.check(farm, 104, 100, 100, 100, taken, Map.of()).equals("Место занято"), "почти вплотную пересекает");
        check(BuildGhost.check(farm, 105, 100, 100, 100, taken, Map.of()).isEmpty(), "вплотную можно");
        check(!BuildGhost.check(farm, 400, 100, 100, 100, taken, Map.of()).isEmpty(), "слишком далеко");
        check(BuildGhost.missing(farm, Map.of("wood", 20)).equals("stone 4"), "нехватка материалов " + BuildGhost.missing(farm, Map.of("wood", 20)));
        check(BuildGhost.missing(farm, Map.of("wood", 20, "stone", 9)).isEmpty(), "материалов хватает");
        check(Arrays.equals(BuildGhost.offset(130, 90, 100, 100), new int[]{30, -10}), "смещение от центра поселения");
        check(BuildGhost.corners(10, 10, 4, 6).length == 4, "4 угла");
        List<BuildGhost.Def> parsed = BuildGhost.parseDefs(dev.worldforge.mod.Json.parse("[{\"id\":\"hut\",\"name\":\"Хижина\",\"category\":\"housing\",\"size\":[3,4],\"cost\":{\"wood\":8}}]"));
        check(parsed.size() == 1 && parsed.get(0).sz() == 4 && parsed.get(0).cost().get("wood") == 8, "разбор списка зданий");

        // призыв из армии и жалованье
        check(d.validate().isEmpty() && d.armyMap.size() == 7 && "scout".equals(d.armyMap.get("scout")), "army_map includes the canonical scout mapping " + d.armyMap);
        Map<String, Integer> army = new LinkedHashMap<>(); army.put("levy", 400); army.put("spear", 95); army.put("archer", 30); army.put("siege", 5);
        Muster.Plan pl = Muster.plan(army, 50, d.armyTypes());
        check(pl.total() == 50 && pl.soldiers().get("levy_spear") == 40 && pl.soldiers().get("pikeman") == 9 && pl.soldiers().get("archer") == 1, "план призыва " + pl.soldiers());
        check(pl.menTaken().get("levy") == 400 && pl.menTaken().get("spear") == 90 && !pl.menTaken().containsKey("siege"), "снято людей " + pl.menTaken());
        check(Muster.plan(Map.of("siege", 100), 10, d.armyTypes()).soldiers().get("ram") == 10, "осадные расчёты призываются как тараны");
        check(Muster.plan(Map.of("spear", 9), 10, d.armyTypes()).total() == 0, "меньше SCALE людей - никого");
        Map<String, Integer> back = Muster.back(Map.of("pikeman", 5, "levy_spear", 3), d.armyTypes());
        check(back.get("spear") == 50 && back.get("levy") == 30, "возврат выживших " + back);
        Map<String, String> collidingMap = new LinkedHashMap<>();
        collidingMap.put("levy", "pikeman");
        collidingMap.put("spear", "pikeman");
        Map<String, Integer> collidingArmy = new LinkedHashMap<>();
        collidingArmy.put("levy", 20);
        collidingArmy.put("spear", 10);
        Muster.Plan sourcePlan = Muster.plan(collidingArmy, 3, collidingMap);
        check(sourcePlan.soldiers().get("pikeman") == 3
                        && sourcePlan.allocations().get(0).armyUnitId().equals("levy")
                        && sourcePlan.allocations().get(2).armyUnitId().equals("spear"),
                "deployment plan keeps the exact strategic source for each physical soldier");
        check(Muster.back("pikeman", "spear", collidingMap).equals(Map.of("spear", 10)),
                "a physical soldier returns to its exact original strategic type");
        boolean ambiguousLegacyReturn = false;
        try { Muster.back(Map.of("pikeman", 1), collidingMap); }
        catch (IllegalStateException expected) { ambiguousLegacyReturn = true; }
        check(ambiguousLegacyReturn, "legacy troop without strategic origin fails closed on ambiguous reverse mapping");
        check(Muster.upkeep(d, Map.of("footman", 10, "knight", 2)) == 5.0, "жалованье " + Muster.upkeep(d, Map.of("footman", 10, "knight", 2)));
        int desertTotal = 0; Random rr = new Random(1);
        for (int i = 0; i < 400; i++) desertTotal += Muster.deserters(10, rr).size();
        check(Math.abs(desertTotal / 4000.0 - Muster.DESERT_CHANCE) < 0.05, "дезертирство около четверти " + desertTotal);

        // мораль
        double m = 1.0;
        for (int i = 0; i < 40; i++) m = Morale.step(m, 1.0, 0, 0, false, false, 0.5);
        check(m > 0.99, "спокойный полный отряд держит мораль " + m);
        m = Morale.step(1.0, 0.6, 0.4, 2, false, true, 0.5);
        check(m < 0.55, "потеря 40% бьёт по духу сразу " + m);
        double mm = 1.0; boolean rt = false; int rounds = 0;
        for (int i = 0; i < 80 && !rt; i++) { mm = Morale.step(mm, 0.4, i % 4 == 0 ? 0.08 : 0, 3, false, true, 0.5); rt = Morale.routed(rt, mm, true); rounds++; }
        check(rt, "под натиском с потерями отряд бежит (шаг " + rounds + ", мораль " + mm + ")");
        check(Morale.routed(true, 0.4, false), "ещё не оправился (0.4 < 0.55)");
        check(Morale.routed(true, 0.7, true), "враги рядом - не оправился");
        check(!Morale.routed(true, 0.7, false), "оправился");
        check(!Morale.routed(false, 0.3, true), "не бежал, мораль выше порога");
        double withLeader = 0, without = 0;
        for (int i = 0; i < 60; i++) { withLeader = Morale.step(i == 0 ? 0.5 : withLeader, 0.7, 0, 1.5, true, true, 0.5); without = Morale.step(i == 0 ? 0.5 : without, 0.7, 0, 1.5, false, true, 0.5); }
        check(withLeader > without, "командир удерживает мораль выше " + withLeader + " > " + without);
        check(Morale.damage(1, false) == 1.0 && Morale.damage(0.2, false) < 0.7 && Morale.damage(1, true) > 1.1, "множитель урона");
        double[] fl = Morale.flee(100, 100, 100, 130, 40);
        check(Math.abs(fl[0] - 100) < 1e-6 && fl[1] < 100 - 39, "бегут от врага " + Arrays.toString(fl));
        double[] hp = {10, 20, 5, 15}, mx = {20, 20, 20, 20};
        double[] hl = Morale.healPlan(hp, mx, 2, 3);
        check(hl[2] == 3 && hl[0] == 3 && hl[1] == 0 && hl[3] == 0, "лечит самых раненных, не больше двух " + Arrays.toString(hl));
        check(Arrays.stream(Morale.healPlan(new double[]{20, 20}, new double[]{20, 20}, 3, 3)).sum() == 0, "здоровым лечение не нужно");
        check(d.units.get("healer").heal() > 0 && d.units.get("sergeant").aura() >= 12, "лекарь лечит, сержант даёт ауру");
        Squads sm = new Squads();
        Squads.Squad ms = sm.create("p", "M", List.of("a", "b", "c", "d"));
        check(ms.initial == 4, "начальный состав");
        ms.morale = 0.3; ms.routed = true;
        Squads sm2 = new Squads(); sm2.fromJson(sm.toJson());
        Squads.Squad ms2 = sm2.get(ms.id);
        check(ms2 != null && ms2.initial == 4 && Math.abs(ms2.morale - 0.3) < 1e-9 && ms2.routed,
                "состав и мораль сохраняются: restored=" + (ms2 != null)
                        + ", initial=" + (ms2 == null ? -1 : ms2.initial)
                        + ", morale=" + (ms2 == null ? -1 : ms2.morale)
                        + ", routed=" + (ms2 != null && ms2.routed)
                        + ", json=" + sm.toJson());
        Squads.Squad part2 = sm.commandUnits("p", List.of("a"), Squads.Order.move(1, 1), false);
        check(part2.morale == 0.3 && part2.routed && ms.initial == 4 && ms.members.size() == 4
                        && sm.squadOf("a") == ms && sm.controlledMembers(ms).size() == 3,
                "временный RTS-приказ наследует мораль и не меняет постоянный состав");

        Squads patrols=new Squads();
        Squads.Squad patrol=patrols.create("p","Patrol",List.of("u1","u2"));
        patrol.cx=10;patrol.cz=20;
        patrols.command(patrol.id,new Squads.Order(Squads.Kind.PATROL,30,40,""),false);
        check(patrol.patrolOriginX==10&&patrol.patrolOriginZ==20,
                "патруль фиксирует исходную позицию отряда");
        patrols.completeCurrent(patrol.id);
        Squads.Order returnLeg = patrol.queue.peekFirst();
        System.out.println("PATROL_DEBUG returning=" + patrol.patrolReturning
                + " queueSize=" + patrol.queue.size()
                + " firstKind=" + (returnLeg == null ? "null" : returnLeg.kind().name())
                + " firstX=" + (returnLeg == null ? "null" : Double.toString(returnLeg.x()))
                + " firstZ=" + (returnLeg == null ? "null" : Double.toString(returnLeg.z()))
                + " originX=" + patrol.patrolOriginX + " originZ=" + patrol.patrolOriginZ);
        check(returnLeg != null && returnLeg.kind() == Squads.Kind.PATROL
                        && returnLeg.x() == 10 && returnLeg.z() == 20 && patrol.patrolReturning,
                "PATROL_RETURN_LEG must target saved origin (ASCII diagnostics above)");
        String patrolJson=patrols.toJson();
        Squads patrolRestore=new Squads();patrolRestore.fromJson(patrolJson);
        Squads.Squad restoredPatrol=patrolRestore.get(patrol.id);
        System.out.println("PATROL_RESTORE_DEBUG exists="+(restoredPatrol!=null)
                +" jsonHasReturning="+patrolJson.contains("\"patrolReturning\":true")
                +" returning="+(restoredPatrol!=null&&restoredPatrol.patrolReturning)
                +" originX="+(restoredPatrol==null?"null":Double.toString(restoredPatrol.patrolOriginX))
                +" originZ="+(restoredPatrol==null?"null":Double.toString(restoredPatrol.patrolOriginZ))
                +" queueSize="+(restoredPatrol==null?-1:restoredPatrol.queue.size()));
        check(restoredPatrol!=null&&restoredPatrol.patrolReturning
                        &&restoredPatrol.patrolOriginX==10&&restoredPatrol.patrolOriginZ==20,
                "PATROL_RESTORE_STATE must preserve returning and origin");
        patrolRestore.completeCurrent(patrol.id);
        Squads.Order nextLeg=restoredPatrol==null?null:restoredPatrol.queue.peekFirst();
        System.out.println("PATROL_NEXT_DEBUG returning="+(restoredPatrol!=null&&restoredPatrol.patrolReturning)
                +" kind="+(nextLeg==null?"null":nextLeg.kind().name())
                +" x="+(nextLeg==null?"null":Double.toString(nextLeg.x()))
                +" z="+(nextLeg==null?"null":Double.toString(nextLeg.z())));
        check(nextLeg!=null&&nextLeg.kind()==Squads.Kind.PATROL&&nextLeg.x()==30
                        &&nextLeg.z()==40&&!restoredPatrol.patrolReturning,
                "PATROL_NEXT_LEG must return to destination after origin");

        // укрепления
        Forts fs = new Forts();
        Forts.Fort fort = fs.create("Тестовая", "p1", "", "minecraft:overworld", 100, 100, 16, 2);
        check(fort.wallMax == 200 + 160 + 100 && fort.wall == fort.wallMax, "стена по размеру " + fort.wallMax);
        check(fort.hostileTo("p2", "red") && !fort.hostileTo("p1", "") && !fort.hostileTo("p2", ""), "враждебность: частные владельцы мирные, государства враждебны");
        Forts.Fort testFort = fs.create("Тестовая осада", "wf_ai_test_bot_player", "wf_ai_test:player",
                "minecraft:overworld", 0, 0, 18, 4);
        check(testFort.hostileTo("player", "wf_ai_test:player")
                        && !testFort.hostileTo("wf_ai_test_bot_player", "wf_ai_test:player")
                        && !testFort.hostileTo("player", "campaign:player"),
                "изолированный бой различает стороны, не меняя правила обычных миров");
        Forts.Fort bandit = fs.create("Лагерь", "", "", "minecraft:overworld", 0, 0, 10, 1);
        check(bandit.hostileTo("p1", "") && bandit.hostileTo("p9", "red"), "бандитский лагерь враждебен всем");
        Forts.Fort realmFort = fs.create("Замок", "p1", "red", "minecraft:overworld", 0, 0, 12, 3);
        check(!realmFort.hostileTo("p3", "red") && realmFort.hostileTo("p3", "blue") && realmFort.hostileTo("p3", ""), "замок государства");
        Forts.Tick tk = fs.tick(fort, 0, 5, 4, true, 1);
        check(tk.towerDps() == 2 * Forts.TOWER_DPS && !tk.captured() && fort.garrison == 4, "башни стреляют по врагам рядом " + tk.towerDps());
        check(fs.tick(fort, 0, 0, 4, false, 1).towerDps() == 0, "врагов нет - башни молчат");
        check(fs.tick(fort, 0, 5, 0, true, 1).towerDps() == 2 * Forts.TOWER_DPS * Forts.TOWER_BLIND, "без гарнизона башни слепнут");
        double w0 = fort.wall; fs.tick(fort, 14 * 3, 5, 4, true, 1);
        check(Math.abs(fort.wall - (w0 - 42)) < 1e-6, "три тарана бьют стену " + fort.wall);
        int secs = 0; boolean fellOnce = false;
        while (!fort.breached() && secs < 600) { Forts.Tick x = fs.tick(fort, 42, 5, 4, true, 1); fellOnce |= x.wallFell(); secs++; }
        check(fort.breached() && fellOnce && secs > 5 && secs < 40, "стена рухнет за разумное время: " + secs + " с");
        for (int i = 0; i < 100; i++) fs.tick(fort, 0, 5, 3, true, 1);
        check(fort.capture == 0 && fort.wall > 0, "пока есть защитники - захвата нет, стену они починили");
        fs.damageWall(fort, fort.wallMax);
        check(fort.breached(), "стена снова разрушена");
        boolean cap = false; int cs = 0;
        for (; cs < 60 && !cap; cs++) cap = fs.tick(fort, 0, 5, 0, true, 1).captured();
        check(cap && cs >= Forts.CAPTURE_SECONDS - 1 && cs <= Forts.CAPTURE_SECONDS + 2, "захват за ~20 с без защитников: " + cs);
        fs.capture(fort, "p2", "blue");
        check(fort.owner.equals("p2") && fort.realm.equals("blue") && fort.wall >= fort.wallMax * 0.25 && !fort.hostileTo("p2", "blue"), "новый владелец");
        Forts.Fort rep = fs.create("Ремонт", "p1", "", "minecraft:overworld", 0, 0, 10, 0); fs.damageWall(rep, 100);
        for (int i = 0; i < 12; i++) fs.tick(rep, 0, 0, 5, false, 1);
        check(rep.wall > rep.wallMax - 100, "защитники чинят стену, когда не бьют " + rep.wall);
        Forts fs2 = new Forts(); fs2.fromJson(fs.toJson());
        check(fs2.all().size() == fs.all().size() && fs2.get(fort.id).owner.equals("p2") && Math.abs(fs2.get(rep.id).wall - rep.wall) < 1e-6, "укрепления сохраняются");
        check(fs2.create("Новая", "", "", "minecraft:overworld", 0, 0, 5, 0).id > rep.id, "счётчик id продолжается");
        check(d.units.get("ram").siege() > d.units.get("footman").siege() && d.units.get("footman").siege() > 0 && d.units.get("archer").siege() == 0, "осадный урон: таран > пехота > стрелки");

        // войны государств
        check(Wars.atWar("red", "blue,green", "blue", "") && Wars.atWar("blue", "", "red", "x, blue") && !Wars.atWar("red", "green", "blue", "") , "война по списку врагов");
        check(!Wars.atWar("red", "red", "red", "red") && !Wars.atWar("", "red", "red", "") && !Wars.atWar("red", null, "blue", null), "не воюют: одно государство, без государства, пустые списки");
        check(Wars.listed(" a , b ", "b") && !Wars.listed("ab", "b"), "разбор списка");

        System.out.println(fails == 0 ? "ALL OK" : fails + " FAIL");
        if (fails > 0) System.exit(1);
    }
}
