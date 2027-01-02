package dev.worldforge.origins;

import dev.worldforge.mod.Json;
import dev.worldforge.mod.api.DemoApi;
import dev.worldforge.mod.api.StatApi;

import java.util.*;

/**
 * Происхождение, класс и ремесло владельца (игрока "p:..." или NPC "n:..."). Раса выбирается один раз; класс - дерево ступеней:
 * базовый класс, затем улучшения по требованиям (уровень, характеристики, раса, флаги квестов); профессии копят опыт от работы и растут в рангах.
 * Бонусы отдаются в общую шину {@link StatApi}, так что прокачка и другие аддоны учитывают их, ничего не зная об этом аддоне.
 */
public final class Origins {
    public interface Hooks {
        /** Сводка владельца (level и характеристики). По умолчанию из общей шины. */
        default Map<String, Double> sheet(String owner) { return StatApi.sheet(owner); }
        default boolean flag(String owner, String flag) { return false; }
        /** Класс выбрал путь прокачки (архетип) - прокачка выдаст стартовый узел. */
        default void archetype(String owner, String archetype) {}
        /** Государство владельца (для переписи жителей) или "". */
        default String realmOf(String owner) { return ""; }
        /** Свойство государства (races - объявленный состав жителей «human:60,elf:30»). */
        default Object realmProp(String realm, String key) { return null; }
    }

    public static final class Build {
        public String race = "", cls = "";
        public final List<String> history = new ArrayList<>();
        public int retrainDay;
        public final Map<String, Integer> prof = new LinkedHashMap<>();
        /** Genetic overlays are deliberately small and persisted independently of datapack race IDs. */
        public final Map<String, Double> inheritedMods = new LinkedHashMap<>();
        public final List<String> lineage = new ArrayList<>();
        public final List<String> geneticTraits = new ArrayList<>();
        public final List<String> geneticAbilities = new ArrayList<>();
        /** Expressed optional-organ potential, keyed by stable organ IDs; values are 0..1. */
        public final Map<String, Double> organPotential = new LinkedHashMap<>();
        public String customRaceName = "";
        /** Explicit, validated phenotype choices for player-authored lineages. */
        public String bodyPlan = "", covering = "", locomotion = "", primarySense = "", habitat = "";
    }

    public static final int MAX_PROFESSIONS = 2, RETRAIN_DAYS = 30;
    /** A mixed-heritage birth is a 0.2% event, not the default result of a cross-race union. */
    public static final int MIXED_HERITAGE_ONE_IN = 500;
    /** Magical grafting is even rarer and must be explicitly invoked by a future spell system. */
    public static final int ARCANE_HERITAGE_ONE_IN = 1000;

    public final OriginDefs defs;
    private volatile OriginDefs.Snapshot activeDefs;
    private final Map<String, Build> builds = new LinkedHashMap<>();
    public Hooks hooks = new Hooks() {};
    public String lastError = "";

    public Origins(OriginDefs defs) { this.defs=Objects.requireNonNull(defs,"defs");this.activeDefs=defs.snapshot(); }
    public synchronized OriginDefs.Snapshot definitionSnapshot(){return activeDefs;}
    public synchronized void replaceDefinitions(OriginDefs.Snapshot snapshot){activeDefs=Objects.requireNonNull(snapshot,"snapshot");}

    /** Public access returns a detached value; callers cannot mutate canonical state through a getter. */
    public synchronized Build build(String owner) { return copy(builds.get(owner)); }

    /** Non-materializing detached lookup. */
    public synchronized Build peek(String owner) { return builds.containsKey(owner) ? copy(builds.get(owner)) : null; }

    private Build state(String owner) {
        Build value = builds.get(owner);
        return value == null ? new Build() : value;
    }

    private static Build copy(Build source) {
        Build out = new Build();
        if (source == null) return out;
        out.race = source.race;
        out.cls = source.cls;
        out.history.addAll(source.history);
        out.retrainDay = source.retrainDay;
        out.prof.putAll(source.prof);
        out.inheritedMods.putAll(source.inheritedMods);
        out.lineage.addAll(source.lineage);
        out.geneticTraits.addAll(source.geneticTraits);
        out.geneticAbilities.addAll(source.geneticAbilities);
        out.organPotential.putAll(source.organPotential);
        out.customRaceName = source.customRaceName;
        out.bodyPlan = source.bodyPlan; out.covering = source.covering; out.locomotion = source.locomotion;
        out.primarySense = source.primarySense; out.habitat = source.habitat;
        return out;
    }

    /** Регистрирует поставщика поправок и меток в общей шине. */
    public synchronized void publish() {
        StatApi.register("origins", this::mods);
        DemoApi.registerRaces("origins", this::races);
        DemoApi.registerRaceBatch("origins", this::races);
        StatApi.registerTags("origins", o -> {
            Build b = peek(o);
            Map<String, String> t = new LinkedHashMap<>();
            if (b == null) return t;
            if (!b.race.isEmpty()) t.put("race", b.race);
            if (!b.bodyPlan.isEmpty()) t.put("origin.body_plan", b.bodyPlan);
            if (!b.covering.isEmpty()) t.put("origin.covering", b.covering);
            if (!b.locomotion.isEmpty()) t.put("origin.locomotion", b.locomotion);
            if (!b.primarySense.isEmpty()) t.put("origin.primary_sense", b.primarySense);
            if (!b.habitat.isEmpty()) t.put("origin.habitat", b.habitat);
            if (!b.geneticTraits.isEmpty()) t.put("origin.genetic_traits", String.join("|", b.geneticTraits));
            if (!b.geneticAbilities.isEmpty()) t.put("origin.genetic_abilities", String.join("|", b.geneticAbilities));
            if (!b.organPotential.isEmpty()) {
                t.put("origin.organ_potential", encodeOrganPotential(b.organPotential));
                t.put("origin.organs", String.join("|", expressedOrgans(b)));
            }
            if (!b.cls.isEmpty()) { t.put("class", b.cls); t.put("class_tier", String.valueOf(activeDefs.classes().get(b.cls) == null ? 0 : activeDefs.classes().get(b.cls).tier())); }
            if (!b.prof.isEmpty()) t.put("profession", b.prof.keySet().iterator().next());
            return t;
        });
    }

    // ---------- демография ----------

    /**
     * Состав жителей государства. Если у государства задано свойство races ("human:60,elf:30") - оно; иначе перепись известных персонажей (игроки и NPC) с этим
     * государством. Каждая подраса засчитывается и своей расе, и всем предкам, поэтому доля «human» включает имперцев и знатных.
     */
    public synchronized Map<String, Double> races(String realm) {
        return races(List.of(realm)).getOrDefault(realm, Map.of());
    }

    /**
     * One-pass realm census for trade, government and other demographic consumers.
     * Explicit realm race declarations override the Character census exactly as before.
     */
    public synchronized Map<String, Map<String, Double>> races(Collection<String> realms) {
        LinkedHashSet<String> requested = new LinkedHashSet<>();
        if (realms != null) for (String realm : realms) if (realm != null && !realm.isBlank()) requested.add(realm);
        Map<String, Map<String, Double>> counts = new LinkedHashMap<>();
        Map<String, Integer> population = new HashMap<>();
        for (String realm : requested) {
            Map<String, Double> declared = DemoApi.shares(DemoApi.parse(hooks.realmProp(realm, "races")));
            if (!declared.isEmpty()) {
                Map<String, Double> expanded = new LinkedHashMap<>(declared);
                for (var entry : declared.entrySet())
                    for (OriginDefs.Race race : activeDefs.raceChain(entry.getKey()))
                        if (!race.id().equals(entry.getKey())) expanded.merge(race.id(), entry.getValue(), Double::sum);
                counts.put(realm, expanded);
            }
        }
        // Only realms without an explicit demographic declaration need a population scan.
        Set<String> censusRealms = new HashSet<>(requested);
        censusRealms.removeAll(counts.keySet());
        if (!censusRealms.isEmpty()) {
            for (var entry : builds.entrySet()) {
                Build build = entry.getValue();
                if (build.race.isEmpty()) continue;
                String realm = hooks.realmOf(entry.getKey());
                if (realm == null || !censusRealms.contains(realm)) continue;
                population.merge(realm, 1, Integer::sum);
                Map<String, Double> realmCounts = counts.computeIfAbsent(realm, ignored -> new LinkedHashMap<>());
                for (OriginDefs.Race race : activeDefs.raceChain(build.race))
                    realmCounts.merge(race.id(), 1.0, Double::sum);
            }
        }
        Map<String, Map<String, Double>> result = new LinkedHashMap<>();
        for (String realm : requested) {
            Map<String, Double> values = counts.get(realm);
            if (values == null || values.isEmpty()) continue;
            int n = population.getOrDefault(realm, 0);
            if (n > 0) values.replaceAll((id, value) -> value / n);
            result.put(realm, Collections.unmodifiableMap(new LinkedHashMap<>(values)));
        }
        return Collections.unmodifiableMap(result);
    }

    /** Раса нового жителя государства: по долям состава (подрасы выбираются по весам внутри родителя). Нет состава - обычные веса рас. */
    public synchronized String pickRace(String realm, Random rng) {
        Map<String, Double> w = new LinkedHashMap<>();
        for (var e : DemoApi.shares(DemoApi.parse(hooks.realmProp(realm, "races"))).entrySet()) if (activeDefs.races().containsKey(e.getKey())) w.put(e.getKey(), e.getValue());
        if (w.isEmpty()) return "";
        double t = 0; for (double v : w.values()) t += v;
        double x = rng.nextDouble() * t;
        String pick = w.keySet().iterator().next();
        for (var e : w.entrySet()) { x -= e.getValue(); if (x < 0) { pick = e.getKey(); break; } }
        List<OriginDefs.Race> subs = new ArrayList<>();
        for (OriginDefs.Race r : activeDefs.races().values()) if (r.parent().equals(pick)) subs.add(r);
        if (subs.isEmpty() || rng.nextInt(3) == 0) return pick;
        int tot = 0; for (OriginDefs.Race r : subs) tot += Math.max(1, r.weight());
        int k = rng.nextInt(tot);
        for (OriginDefs.Race r : subs) { k -= Math.max(1, r.weight()); if (k < 0) return r.id(); }
        return pick;
    }

    // ---------- раса ----------

    public synchronized boolean setRace(String owner, String id) {
        if (owner == null || owner.isBlank()) throw new IllegalArgumentException("Пустой идентификатор владельца");
        if (!activeDefs.races().containsKey(id)) { lastError = "Нет такой расы."; return false; }
        Build existing = builds.get(owner);
        if (existing != null && !existing.race.isEmpty()) { lastError = "Раса уже выбрана."; return false; }
        try (var mutation = dev.worldforge.mod.api.WorldForgeApi.revisions().begin(
                dev.worldforge.mod.api.DomainMutationRevisions.Domain.ORIGINS)) {
            Build target = builds.computeIfAbsent(owner, ignored -> new Build());
            target.race = id;
            mutation.commit();
        }
        return true;
    }

    /**
     * Creates a player-authored race identity as a personal lineage over an existing species.
     * The canonical species ID is retained for compatibility; the custom name and bounded
     * biological adjustments are stored on this owner's Build and never pollute the global registry.
     */
    public synchronized boolean createCustomRace(String owner, String baseRace, String name,
                                                  Map<String, Double> adjustments,
                                                  List<String> traits, List<String> abilities) {
        if (owner == null || owner.isBlank()) throw new IllegalArgumentException("Пустой владелец");
        OriginDefs.Race base = activeDefs.races().get(baseRace);
        if (base == null) { lastError = "Неизвестный базовый вид."; return false; }
        String cleanName = name == null ? "" : name.trim();
        if (cleanName.length() < 3 || cleanName.length() > 40 || cleanName.chars().anyMatch(Character::isISOControl)) {
            lastError = "Имя собственного вида должно содержать от 3 до 40 символов."; return false;
        }
        Build current = builds.get(owner);
        if (current != null && !current.customRaceName.isEmpty()) {
            lastError = "Собственное происхождение уже создано; повторное создание запрещено."; return false;
        }
        if (current != null && !current.race.isEmpty() && !current.race.equals(baseRace)) {
            lastError = "Базовый вид должен совпадать с уже выбранной расой."; return false;
        }
        Map<String, Double> safeMods = new LinkedHashMap<>();
        if (adjustments != null) {
            if (adjustments.size() > 3) { lastError = "Можно выбрать не более трёх биологических поправок."; return false; }
            for (var entry : adjustments.entrySet()) {
                if (entry.getKey() == null || !entry.getKey().matches("[a-z0-9_]{2,48}")
                        || entry.getValue() == null || !Double.isFinite(entry.getValue())
                        || Math.abs(entry.getValue()) > 5.0) {
                    lastError = "Каждая собственная поправка должна быть в диапазоне от -5 до +5."; return false;
                }
                safeMods.put(entry.getKey(), entry.getValue());
            }
        }
        List<String> safeTraits = cleanCustomList(traits, 3, 48);
        List<String> safeAbilities = cleanCustomList(abilities, 2, 96);
        if (safeTraits == null || safeAbilities == null) {
            lastError = "Допускается до трёх признаков и двух способностей; текст не должен быть пустым или длиннее лимита.";
            return false;
        }
        try (var mutation = dev.worldforge.mod.api.WorldForgeApi.revisions().begin(
                dev.worldforge.mod.api.DomainMutationRevisions.Domain.ORIGINS)) {
            Build created = current == null ? new Build() : copy(current);
            created.race = baseRace;
            created.customRaceName = cleanName;
            created.inheritedMods.putAll(safeMods);
            created.geneticTraits.addAll(safeTraits);
            created.geneticAbilities.addAll(safeAbilities);
            created.lineage.add(owner);
            builds.put(owner, created);
            mutation.commit();
        }
        return true;
    }

    private static final Map<String, Set<String>> BIOLOGY_OPTIONS = Map.of(
            "body", Set.of("humanoid", "quadruped", "serpentine", "avian", "aquatic", "insectoid"),
            "cover", Set.of("skin", "fur", "scales", "feathers", "chitin", "stone", "smooth"),
            "move", Set.of("bipedal", "quadrupedal", "flight", "swimming", "burrowing", "slithering"),
            "sense", Set.of("sight", "darkvision", "echolocation", "scent", "vibration", "thermal"),
            "habitat", Set.of("temperate", "cold", "arid", "aquatic", "subterranean", "aerial"));

    private static boolean validBiology(String body, String cover, String move, String sense, String habitat) {
        return BIOLOGY_OPTIONS.get("body").contains(body) && BIOLOGY_OPTIONS.get("cover").contains(cover)
                && BIOLOGY_OPTIONS.get("move").contains(move) && BIOLOGY_OPTIONS.get("sense").contains(sense)
                && BIOLOGY_OPTIONS.get("habitat").contains(habitat)
                && (!body.equals("avian") || move.equals("flight"))
                && (!body.equals("aquatic") || move.equals("swimming"))
                && (!body.equals("serpentine") || move.equals("slithering"))
                && (!body.equals("insectoid") || !cover.equals("skin"));
    }

    /** Assigns a coherent, finite phenotype to an already-created personal lineage. */
    public synchronized boolean setCustomBiology(String owner, String body, String cover,
                                                  String move, String sense, String habitat) {
        Build current = builds.get(owner);
        if (current == null || current.customRaceName.isEmpty()) {
            lastError = "Сначала создайте собственный вид."; return false;
        }
        String[] values = {body, cover, move, sense, habitat};
        String[] keys = {"body", "cover", "move", "sense", "habitat"};
        for (int i = 0; i < values.length; i++) {
            if (values[i] == null || !BIOLOGY_OPTIONS.get(keys[i]).contains(values[i])) {
                lastError = "Недопустимое значение биологического параметра: " + keys[i]; return false;
            }
        }
        if (!validBiology(body, cover, move, sense, habitat)) {
            lastError = "Несовместимое сочетание строения тела, покрова и передвижения."; return false;
        }
        try (var mutation = dev.worldforge.mod.api.WorldForgeApi.revisions().begin(
                dev.worldforge.mod.api.DomainMutationRevisions.Domain.ORIGINS)) {
            current.bodyPlan = body; current.covering = cover; current.locomotion = move;
            current.primarySense = sense; current.habitat = habitat;
            mutation.commit();
        }
        return true;
    }

    private static List<String> cleanCustomList(List<String> values, int max, int length) {
        if (values == null) return List.of();
        if (values.size() > max) return null;
        List<String> out = new ArrayList<>();
        for (String value : values) {
            if (value == null || value.isBlank() || value.trim().length() > length
                    || value.chars().anyMatch(Character::isISOControl)) return null;
            out.add(value.trim());
        }
        return List.copyOf(out);
    }

    /**
     * Called by the existing relationship/birth flow after a child has actually been born.
     * Returns false for an ordinary child; the caller should then use its normal race assignment.
     * Only 1 in 500 births receives a stable, mixed genetic overlay.
     */
    public synchronized boolean inheritChild(String childOwner, String firstParent, String secondParent, long seed) {
        if (childOwner == null || childOwner.isBlank() || firstParent == null || secondParent == null
                || firstParent.isBlank() || secondParent.isBlank() || firstParent.equals(secondParent))
            throw new IllegalArgumentException("Для наследования нужны два разных родителя и владелец ребёнка");
        Build existingChild = builds.get(childOwner);
        Build a = builds.get(firstParent), b = builds.get(secondParent);
        if (a == null || b == null || a.race.isEmpty() || b.race.isEmpty()
                || !activeDefs.races().containsKey(a.race) || !activeDefs.races().containsKey(b.race)) {
            lastError = "У обоих родителей должны быть определённые расы."; return false;
        }
        Random rng = new Random(seed);
        if (rng.nextInt(MIXED_HERITAGE_ONE_IN) != 0) return false;
        Build child = existingChild == null ? new Build() : copy(existingChild);
        if (child.race.isEmpty()) child.race = rng.nextBoolean() ? a.race : b.race;
        child.lineage.add(firstParent); child.lineage.add(secondParent);
        inheritFromParent(child, a, firstParent, rng);
        inheritFromParent(child, b, secondParent, rng);
        child.customRaceName = "Смешанное наследие: " + activeDefs.races().get(child.race).name();
        try (var mutation = dev.worldforge.mod.api.WorldForgeApi.revisions().begin(
                dev.worldforge.mod.api.DomainMutationRevisions.Domain.ORIGINS)) {
            builds.put(childOwner, child);
            mutation.commit();
        }
        return true;
    }

    /**
     * Applies the ordinary biological inheritance pass for every registered birth.
     * The rare mixed-race overlay above remains independent; this method transfers a
     * coherent structural phenotype and small inherited trait/ability fragments into
     * the canonical Origins.Build so StatApi and published tags see the result.
     */
    public synchronized boolean inheritBiologyFromParents(String childOwner, String firstParent,
                                                            String secondParent, long seed) {
        if (childOwner == null || childOwner.isBlank() || firstParent == null || firstParent.isBlank()
                || secondParent == null || secondParent.isBlank() || firstParent.equals(secondParent))
            throw new IllegalArgumentException("Для биологического наследования нужны два разных родителя");
        Build first = builds.get(firstParent), second = builds.get(secondParent);
        if (first == null && second == null) return false;
        if (builds.containsKey(childOwner)) {
            Build existing = builds.get(childOwner);
            // A rare mixed-heritage Build may already have been created by inheritChild.
            // Do not replace its race/progression; only fill missing biological fields.
            if (!existing.bodyPlan.isEmpty()) return false;
        }
        Random rng = new Random(seed ^ 0x6A09E667F3BCC909L);
        Build child = builds.containsKey(childOwner) ? copy(builds.get(childOwner)) : new Build();
        Build raceSource = first != null && second != null
                ? (rng.nextBoolean() ? first : second) : (first != null ? first : second);
        if (child.race.isEmpty()) child.race = raceSource.race;

        // Structural biology is inherited as one validated package. Never average or
        // combine body plans: incompatible parents contribute one complete viable profile.
        Build source = chooseCompatiblePhenotype(first, second, child.race, rng);
        if (child.bodyPlan.isEmpty() && source != null) {
            child.bodyPlan = source.bodyPlan;
            child.covering = source.covering;
            child.locomotion = source.locomotion;
            child.primarySense = source.primarySense;
            child.habitat = source.habitat;
            child.lineage.add("phenotype:" + (source == first ? firstParent : secondParent));
        }
        if (!child.lineage.contains(firstParent)) child.lineage.add(firstParent);
        if (!child.lineage.contains(secondParent)) child.lineage.add(secondParent);
        inheritOptionalOrgans(child, first, second, rng);
        inheritSmallFragments(child, first, rng);
        inheritSmallFragments(child, second, rng);
        try (var mutation = dev.worldforge.mod.api.WorldForgeApi.revisions().begin(
                dev.worldforge.mod.api.DomainMutationRevisions.Domain.ORIGINS)) {
            builds.put(childOwner, child);
            mutation.commit();
        }
        return true;
    }

    private static final Map<String, Set<String>> ORGAN_BODY_COMPATIBILITY = Map.of(
            "wings", Set.of("avian", "humanoid", "insectoid"),
            "tail", Set.of("humanoid", "mammalian", "avian", "aquatic", "serpentine", "insectoid"),
            "horns", Set.of("humanoid", "mammalian", "avian", "serpentine"),
            "extra_arms", Set.of("humanoid", "insectoid"),
            "fins", Set.of("aquatic"),
            "antennae", Set.of("insectoid"),
            "tusks", Set.of("humanoid", "mammalian", "serpentine")
    );

    /** Validates and stores an optional organ's expressed developmental potential. */
    public synchronized boolean setOrganPotential(String owner, String organ, double value) {
        Build current = builds.get(owner);
        Set<String> compatible = ORGAN_BODY_COMPATIBILITY.get(organ);
        if (current == null || compatible == null || !Double.isFinite(value) || value < 0.0D || value > 1.0D
                || !compatible.contains(current.bodyPlan)) {
            lastError = "Орган несовместим с биологическим планом или имеет недопустимое значение.";
            return false;
        }
        try (var mutation = dev.worldforge.mod.api.WorldForgeApi.revisions().begin(
                dev.worldforge.mod.api.DomainMutationRevisions.Domain.ORIGINS)) {
            if (value < 0.0001D) current.organPotential.remove(organ);
            else current.organPotential.put(organ, value);
            mutation.commit();
        }
        return true;
    }

    private static void inheritOptionalOrgans(Build child, Build first, Build second, Random rng) {
        Set<String> organs = new TreeSet<>();
        if (first != null) organs.addAll(first.organPotential.keySet());
        if (second != null) organs.addAll(second.organPotential.keySet());
        for (String organ : organs) {
            Set<String> compatible = ORGAN_BODY_COMPATIBILITY.get(organ);
            if (compatible == null || !compatible.contains(child.bodyPlan)) continue;
            double a = first == null ? 0.0D : first.organPotential.getOrDefault(organ, 0.0D);
            double b = second == null ? 0.0D : second.organPotential.getOrDefault(organ, 0.0D);
            // Each parent independently contributes one expressed allele. A small
            // developmental threshold prevents trace values from creating an organ.
            double inheritedA = rng.nextBoolean() ? a : 0.0D;
            double inheritedB = rng.nextBoolean() ? b : 0.0D;
            double expressed = Math.max(inheritedA, inheritedB);
            if (expressed >= 0.25D) child.organPotential.put(organ, Math.min(1.0D, expressed));
        }
    }

    private static List<String> expressedOrgans(Build build) {
        List<String> result = new ArrayList<>();
        for (var entry : build.organPotential.entrySet())
            if (entry.getValue() >= 0.25D) result.add(entry.getKey());
        Collections.sort(result);
        return result;
    }

    private static String encodeOrganPotential(Map<String, Double> organs) {
        List<String> keys = new ArrayList<>(organs.keySet());
        Collections.sort(keys);
        List<String> values = new ArrayList<>();
        for (String key : keys) values.add(key + ":" + Double.toString(organs.get(key)));
        return String.join("|", values);
    }

    private static Build chooseCompatiblePhenotype(Build first, Build second, String inheritedRace, Random rng) {
        boolean firstValid = hasValidPhenotype(first);
        boolean secondValid = hasValidPhenotype(second);
        if (!firstValid && !secondValid) return null;
        if (firstValid && !secondValid) return first;
        if (secondValid && !firstValid) return second;
        // Prefer a phenotype whose canonical race matches the selected child's race.
        boolean firstMatches = Objects.equals(first.race, inheritedRace);
        boolean secondMatches = Objects.equals(second.race, inheritedRace);
        if (firstMatches != secondMatches) return firstMatches ? first : second;
        // Different body plans are not blended. A complete parental package is selected.
        if (!Objects.equals(first.bodyPlan, second.bodyPlan)) return rng.nextBoolean() ? first : second;
        return rng.nextBoolean() ? first : second;
    }

    private static boolean hasValidPhenotype(Build build) {
        return build != null && validBiology(build.bodyPlan, build.covering, build.locomotion,
                build.primarySense, build.habitat);
    }

    private static void inheritSmallFragments(Build child, Build parent, Random rng) {
        if (parent == null) return;
        if (!parent.geneticTraits.isEmpty() && rng.nextBoolean()) {
            String trait = parent.geneticTraits.get(rng.nextInt(parent.geneticTraits.size()));
            if (!child.geneticTraits.contains(trait)) child.geneticTraits.add(trait);
        }
        if (!parent.geneticAbilities.isEmpty() && rng.nextBoolean()) {
            String ability = parent.geneticAbilities.get(rng.nextInt(parent.geneticAbilities.size()));
            if (!child.geneticAbilities.contains(ability)) child.geneticAbilities.add(ability);
        }
        if (!parent.inheritedMods.isEmpty() && rng.nextBoolean()) {
            List<Map.Entry<String, Double>> mods = new ArrayList<>(parent.inheritedMods.entrySet());
            Map.Entry<String, Double> inherited = mods.get(rng.nextInt(mods.size()));
            child.inheritedMods.merge(inherited.getKey(), inherited.getValue() * 0.5D, Double::sum);
        }
    }

    private void inheritFromParent(Build child, Build parent, String parentOwner, Random rng) {
        List<OriginDefs.Race> chain = activeDefs.raceChain(parent.race);
        if (chain.isEmpty()) return;
        List<Map.Entry<String, Double>> stats = new ArrayList<>();
        LinkedHashMap<String, String> abilities = new LinkedHashMap<>();
        for (OriginDefs.Race race : chain) {
            for (var stat : race.mods().entrySet()) stats.add(stat);
            abilities.putAll(race.innate());
        }
        // Previously inherited traits can pass to another generation, but only as a single
        // small fragment. The 1-in-500 birth gate remains the outer gate for this whole block.
        stats.addAll(parent.inheritedMods.entrySet());
        if (!parent.geneticTraits.isEmpty() && rng.nextBoolean())
            child.geneticTraits.add(parent.geneticTraits.get(rng.nextInt(parent.geneticTraits.size())));
        if (!parent.geneticAbilities.isEmpty() && rng.nextBoolean())
            child.geneticAbilities.add(parent.geneticAbilities.get(rng.nextInt(parent.geneticAbilities.size())));
        // Structural phenotype was already inherited by the ordinary birth pass.
        // Rare mixed heritage must not overwrite that validated biological package.
        if (!stats.isEmpty()) {
            Map.Entry<String, Double> stat = stats.get(rng.nextInt(stats.size()));
            double inherited = stat.getValue() * (0.20 + rng.nextDouble() * 0.20);
            if (Math.abs(inherited) > 0.0001) child.inheritedMods.merge(stat.getKey(), inherited, Double::sum);
            child.geneticTraits.add("Наследие " + activeDefs.races().get(parent.race).name() + ": " + stat.getKey());
        }
        if (!abilities.isEmpty()) {
            List<String> keys = new ArrayList<>(abilities.keySet());
            String key = keys.get(rng.nextInt(keys.size()));
            child.geneticAbilities.add(abilities.get(key) + " (родитель " + parentOwner + ")");
        }
    }

    /**
     * Future spell systems may call this after a successful ritual. The donor race contributes
     * one weak stat and one inherited ability; the ritual succeeds only once in 1,000 attempts.
     */
    public synchronized boolean weaveHeritage(String owner, String donorRace, long seed) {
        Build target = builds.get(owner);
        OriginDefs.Race donor = activeDefs.races().get(donorRace);
        if (target == null || target.race.isEmpty() || donor == null || target.geneticTraits.contains("arcane:" + donorRace)) {
            lastError = "Нужен существующий носитель и известная раса-донор."; return false;
        }
        Random rng = new Random(seed);
        if (rng.nextInt(ARCANE_HERITAGE_ONE_IN) != 0) return false;
        try (var mutation = dev.worldforge.mod.api.WorldForgeApi.revisions().begin(
                dev.worldforge.mod.api.DomainMutationRevisions.Domain.ORIGINS)) {
            if (!donor.mods().isEmpty()) {
                List<Map.Entry<String, Double>> stats = new ArrayList<>(donor.mods().entrySet());
                var stat = stats.get(rng.nextInt(stats.size()));
                target.inheritedMods.merge(stat.getKey(), stat.getValue() * 0.15, Double::sum);
            }
            if (!donor.innate().isEmpty()) {
                List<String> keys = new ArrayList<>(donor.innate().keySet());
                String key = keys.get(rng.nextInt(keys.size()));
                target.geneticAbilities.add(donor.innate().get(key) + " (магическое наследие " + donor.name() + ")");
            }
            target.geneticTraits.add("arcane:" + donorRace);
            if (target.customRaceName.isEmpty()) target.customRaceName = "Преображённое наследие: " + activeDefs.races().get(target.race).name();
            mutation.commit();
        }
        return true;
    }

    public synchronized void resetRace(String owner) {
        Build existing = builds.get(owner);
        if (existing == null || existing.race.isEmpty()) return;
        try (var mutation = dev.worldforge.mod.api.WorldForgeApi.revisions().begin(
                dev.worldforge.mod.api.DomainMutationRevisions.Domain.ORIGINS)) {
            existing.race = "";
            mutation.commit();
        }
    }

    // ---------- классы ----------

    private String reqProblem(OriginDefs.ClassDef c, String owner) {
        Build b = state(owner);
        Map<String, Double> sh = hooks.sheet(owner);
        double lv = sh.getOrDefault("level", 1.0);
        if (lv < c.minLevel()) return "Нужен уровень " + c.minLevel() + ".";
        for (var e : c.reqStat().entrySet()) if (sh.getOrDefault(e.getKey(), 0.0) < e.getValue()) return "Нужно: " + e.getKey() + " " + e.getValue() + ".";
        if (!activeDefs.raceOk(b.race, c.reqRaces())) return "Только для: " + String.join(", ", c.reqRaces()) + ".";
        for (String f : c.reqFlags()) if (!hooks.flag(owner, f)) return "Нужно выполнить: " + f + ".";
        for (String f : c.banFlags()) if (hooks.flag(owner, f)) return "Несовместимо с вашим состоянием: " + f + ".";
        for (var e : c.reqProf().entrySet()) {
            OriginDefs.Profession required = activeDefs.professions().get(e.getKey());
            if (required == null) return "Требуемая профессия временно отсутствует: " + e.getKey() + ".";
            if (rank(owner, e.getKey()) < e.getValue())
                return "Нужна профессия «" + required.name() + "», звание не ниже " + (e.getValue() + 1) + "-го.";
        }
        if (!c.exclusive().isEmpty()) for (String h : b.history) { var o = activeDefs.classes().get(h); if (o != null && o.exclusive().equals(c.exclusive()) && !o.id().equals(c.id())) return "Несовместимо с выбранным путём: " + o.name() + ".";}
        return null;
    }

    /** Классы, на которые можно перейти или которые видны как цель. Значение - причина отказа или null, если можно сейчас. */
    public synchronized Map<OriginDefs.ClassDef, String> options(String owner) {
        Build b = state(owner);
        Map<OriginDefs.ClassDef, String> out = new LinkedHashMap<>();
        for (OriginDefs.ClassDef c : activeDefs.classes().values()) {
            boolean visible = b.cls.isEmpty() ? c.from().isEmpty() : activeDefs.isParent(c, b.cls);
            if (visible) out.put(c, reqProblem(c, owner));
        }
        return out;
    }

    public synchronized boolean chooseClass(String owner, String id) {
        OriginDefs.ClassDef c = activeDefs.classes().get(id);
        Build b = state(owner);
        if (c == null) { lastError = "Нет такого класса."; return false; }
        if (b.cls.isEmpty() ? !c.from().isEmpty() : !activeDefs.isParent(c, b.cls)) { lastError = "Этот класс не следует из вашего."; return false; }
        String why = reqProblem(c, owner);
        if (why != null) { lastError = why; return false; }
        try (var mutation = dev.worldforge.mod.api.WorldForgeApi.revisions().begin(
                dev.worldforge.mod.api.DomainMutationRevisions.Domain.ORIGINS)) {
            Build target = copy(builds.get(owner));
            target.cls = id; target.history.add(id);
            if (!c.archetype().isEmpty()) hooks.archetype(owner, c.archetype());
            builds.put(owner, target);
            mutation.commit();
        }
        return true;
    }

    /** Переобучение: снимает последний выбранный класс и возвращает к предыдущему. Раз в RETRAIN_DAYS дней. Возвращает снятый класс или null. */
    public synchronized String retrain(String owner, int day) {
        Build b = state(owner);
        if (b.history.isEmpty()) { lastError = "Нечего менять."; return null; }
        if (day - b.retrainDay < RETRAIN_DAYS && b.retrainDay > 0) { lastError = "Переучиваться можно раз в " + RETRAIN_DAYS + " дней (ещё " + (RETRAIN_DAYS - (day - b.retrainDay)) + ")."; return null; }
        try (var mutation = dev.worldforge.mod.api.WorldForgeApi.revisions().begin(
                dev.worldforge.mod.api.DomainMutationRevisions.Domain.ORIGINS)) {
            String gone = b.history.remove(b.history.size() - 1);
            b.cls = b.history.isEmpty() ? "" : b.history.get(b.history.size() - 1);
            b.retrainDay = Math.max(1, day);
            mutation.commit();
            return gone;
        }
    }

    // ---------- профессии ----------

    public synchronized String canLearn(String owner, String id) {
        OriginDefs.Profession p = activeDefs.professions().get(id);
        Build b = state(owner);
        if (p == null) return "Нет такой профессии.";
        if (b.prof.containsKey(id)) return "Уже освоена.";
        if (!p.from().isEmpty()) {
            int pr = rank(owner, p.from());
            OriginDefs.Profession prerequisite = activeDefs.professions().get(p.from());
            if (prerequisite == null) return "Определение требуемой профессии временно отсутствует: " + p.from() + ".";
            if (pr < 0) return "Сначала освойте: " + prerequisite.name() + ".";
            if (pr < p.minRank()) {
                if (prerequisite.ranks().isEmpty()) return "У требуемой профессии временно отсутствуют звания: " + p.from() + ".";
                int requiredRank = Math.max(0, Math.min(prerequisite.ranks().size() - 1, p.minRank()));
                return "Нужно звание «" + prerequisite.ranks().get(requiredRank).name() + "» в профессии " + prerequisite.name() + ".";
            }
        } else if (rootCount(b) >= MAX_PROFESSIONS) return "Можно владеть не более " + MAX_PROFESSIONS + " профессиями.";
        Map<String, Double> sh = hooks.sheet(owner);
        for (var e : p.reqStat().entrySet()) if (sh.getOrDefault(e.getKey(), 0.0) < e.getValue()) return "Нужно: " + e.getKey() + " " + e.getValue() + ".";
        if (!activeDefs.raceOk(b.race, p.reqRaces())) return "Эта профессия не для вашей расы.";
        if (!p.reqClasses().isEmpty() && b.history.stream().noneMatch(p.reqClasses()::contains)) {
            List<String> requiredClasses = new ArrayList<>();
            for (String requiredId : p.reqClasses()) {
                OriginDefs.ClassDef required = activeDefs.classes().get(requiredId);
                requiredClasses.add(required == null ? requiredId + " (определение временно отсутствует)" : required.name());
            }
            return "Нужен класс: " + String.join(" / ", requiredClasses) + ".";
        }
        if (!p.exclusive().isEmpty()) for (String x : b.prof.keySet()) { var o = activeDefs.professions().get(x); if (o != null && o.exclusive().equals(p.exclusive())) return "Несовместимо с освоенным: " + o.name() + ".";}
        return null;
    }

    private int rootCount(Build b) { int n = 0; for (String id : b.prof.keySet()) { var p = activeDefs.professions().get(id); if (p != null && p.from().isEmpty()) n++; } return n; }

    public synchronized boolean learn(String owner, String id) {
        String why = canLearn(owner, id);
        if (why != null) { lastError = why; return false; }
        try (var mutation = dev.worldforge.mod.api.WorldForgeApi.revisions().begin(
                dev.worldforge.mod.api.DomainMutationRevisions.Domain.ORIGINS)) {
            builds.computeIfAbsent(owner, ignored -> new Build()).prof.put(id, 0);
            mutation.commit();
        }
        return true;
    }

    public synchronized void drop(String owner, String id) {
        Build b = builds.get(owner);
        if (b == null || !b.prof.containsKey(id)) return;
        boolean dependent = b.prof.keySet().stream().anyMatch(x -> { var p = activeDefs.professions().get(x); return p != null && p.from().equals(id); });
        try (var mutation = dev.worldforge.mod.api.WorldForgeApi.revisions().begin(
                dev.worldforge.mod.api.DomainMutationRevisions.Domain.ORIGINS)) {
            b.prof.remove(id);
            b.prof.keySet().removeIf(x -> { var p = activeDefs.professions().get(x); return p != null && p.from().equals(id); });
            if (dependent || !b.prof.containsKey(id)) mutation.commit();
        }
    }

    public synchronized int rank(String owner, String id) {
        Integer xp = state(owner).prof.get(id);
        OriginDefs.Profession p = activeDefs.professions().get(id);
        if (xp == null || p == null) return -1;
        int r = 0;
        for (int i = 0; i < p.ranks().size(); i++) if (xp >= p.ranks().get(i).xp()) r = i;
        return r;
    }

    /** Работа по профессии (units - единиц выполненной работы). Возвращает новый ранг, если он вырос, иначе -1. */
    public synchronized int work(String owner, String id, int units) {
        Build b = state(owner);
        if (!b.prof.containsKey(id) || units <= 0) return -1;
        int before = rank(owner, id);
        int previousXp = b.prof.get(id);
        int nextXp = (int) Math.min(Integer.MAX_VALUE, (long) previousXp + (long) units);
        if (nextXp == previousXp) return -1;
        try (var mutation = dev.worldforge.mod.api.WorldForgeApi.revisions().begin(
                dev.worldforge.mod.api.DomainMutationRevisions.Domain.ORIGINS)) {
            b.prof.put(id, nextXp);
            int after = rank(owner, id);
            mutation.commit();
            return after > before ? after : -1;
        }
    }

    // ---------- поправки ----------

    public synchronized Map<String, Double> mods(String owner) {
        Build b = peek(owner);
        Map<String, Double> out = new LinkedHashMap<>();
        if (b == null) return out;
        double lv = hooks.sheet(owner).getOrDefault("level", 1.0);
        for (OriginDefs.Race r : activeDefs.raceChain(b.race)) {
            r.mods().forEach((k, v) -> out.merge(k, v, Double::sum));
            for (var e : activeDefs.perksOf(r.id()).entrySet()) if (e.getKey() <= lv) e.getValue().forEach((k, v) -> out.merge(k, v, Double::sum));
        }
        for (String h : b.history) {
            OriginDefs.ClassDef c = activeDefs.classes().get(h);
            if (c == null) continue;
            c.mods().forEach((k, v) -> out.merge(k, v, Double::sum));
            for (var e : c.perks().entrySet()) if (e.getKey() <= lv) e.getValue().forEach((k, v) -> out.merge(k, v, Double::sum));
        }
        for (var e : b.prof.entrySet()) {
            OriginDefs.Profession p = activeDefs.professions().get(e.getKey());
            if (p == null) continue;
            int rk = rank(owner, e.getKey());
            for (int i = 0; i <= rk; i++) p.ranks().get(i).mods().forEach((k, v) -> out.merge(k, v, Double::sum));
        }
        b.inheritedMods.forEach((k, v) -> out.merge(k, v, Double::sum));
        // Feed phenotype effects through the existing StatApi provider, not a second controller.
        switch (b.locomotion) {
            case "flight" -> out.merge("flight_control", 0.10, Double::sum);
            case "swimming" -> out.merge("swim_speed", 0.15, Double::sum);
            case "burrowing" -> out.merge("digging_speed", 0.10, Double::sum);
            case "quadrupedal" -> out.merge("movement_speed", 0.05, Double::sum);
            case "slithering" -> out.merge("movement_speed", 0.03, Double::sum);
            default -> { }
        }
        switch (b.primarySense) {
            case "darkvision" -> out.merge("dark_vision", 1.0, Double::sum);
            case "echolocation" -> out.merge("perception_range", 0.10, Double::sum);
            case "scent" -> out.merge("tracking", 0.10, Double::sum);
            case "vibration" -> out.merge("ground_sense", 1.0, Double::sum);
            case "thermal" -> out.merge("thermal_sense", 1.0, Double::sum);
            default -> { }
        }
        if (b.covering.equals("scales") || b.covering.equals("chitin") || b.covering.equals("stone"))
            out.merge("natural_armor", b.covering.equals("stone") ? 2.0 : 1.0, Double::sum);
        for (OriginDefs.Synergy y : activeSynergies(owner)) y.mods().forEach((k, v) -> out.merge(k, v, Double::sum));
        return out;
    }

    /** Переплетения, условия которых сейчас выполнены. */
    public synchronized List<OriginDefs.Synergy> activeSynergies(String owner) {
        List<OriginDefs.Synergy> l = new ArrayList<>();
        Build b = peek(owner);
        if (b == null) return l;
        for (OriginDefs.Synergy y : activeDefs.synergies().values()) {
            if (!y.races().isEmpty() && !activeDefs.raceOk(b.race, y.races())) continue;
            if (!y.classes().isEmpty() && b.history.stream().noneMatch(y.classes()::contains)) continue;
            boolean ok = true;
            for (var e : y.profs().entrySet()) if (rank(owner, e.getKey()) < e.getValue()) { ok = false; break; }
            if (!ok) continue;
            for (String f : y.flags()) if (!hooks.flag(owner, f)) { ok = false; break; }
            if (ok) l.add(y);
        }
        return l;
    }

    // ---------- NPC ----------

    /** Происхождение NPC по сиду. hint - id профессии или группа ("craft", "trade", "military"...); level - для выбора класса. */
    public synchronized Build assign(String owner, long seed, String hint, int level) { return assign(owner, seed, hint, level, ""); }

    /** То же, но раса берётся из состава жителей государства realm (если он известен). */
    public synchronized Build assign(String owner, long seed, String hint, int level, String realm) {
        Build existing = builds.get(owner);
        if (existing != null) return copy(existing); // Repeated NPC population passes preserve progression and expose only a detached value.
        if (owner == null || owner.isBlank()) throw new IllegalArgumentException("Пустой идентификатор владельца");
        Random rng = new Random(seed);
        Build b = new Build();
        try (var mutation = dev.worldforge.mod.api.WorldForgeApi.revisions().begin(
                dev.worldforge.mod.api.DomainMutationRevisions.Domain.ORIGINS)) {
        String forced = realm.isEmpty() ? "" : pickRace(realm, rng);
        int total = 0;
        for (OriginDefs.Race r : activeDefs.races().values()) total += Math.max(1, r.weight());
        if (!forced.isEmpty()) b.race = forced;
        else if (total > 0) {
            int pick = rng.nextInt(total);
            for (OriginDefs.Race r : activeDefs.races().values()) { pick -= Math.max(1, r.weight()); if (pick < 0) { b.race = r.id(); break; } }
        }
        List<OriginDefs.Profession> cand = new ArrayList<>();
        for (OriginDefs.Profession p : activeDefs.professions().values()) if (p.id().equals(hint) || p.group().equals(hint)) cand.add(p);
        if (!cand.isEmpty()) {
            OriginDefs.Profession p = cand.get(rng.nextInt(cand.size()));
            if (p.from().isEmpty() && activeDefs.raceOk(b.race, p.reqRaces())) b.prof.put(p.id(), p.ranks().get(Math.min(p.ranks().size() - 1, level / 12)).xp());
        }
        List<OriginDefs.ClassDef> bases = new ArrayList<>();
        for (OriginDefs.ClassDef c : activeDefs.classes().values()) if (c.from().isEmpty() && activeDefs.raceOk(b.race, c.reqRaces())) bases.add(c);
        if (level >= 5 && !bases.isEmpty()) {
            OriginDefs.ClassDef c = bases.get(rng.nextInt(bases.size()));
            b.cls = c.id(); b.history.add(c.id());
            if (!c.archetype().isEmpty()) hooks.archetype(owner, c.archetype());
            for (int tier = 2; tier <= 3; tier++) {
                List<OriginDefs.ClassDef> next = new ArrayList<>();
                for (OriginDefs.ClassDef n : activeDefs.classes().values()) if (activeDefs.isParent(n, b.cls) && n.minLevel() <= level && activeDefs.raceOk(b.race, n.reqRaces()) && n.reqFlags().isEmpty()) next.add(n);
                if (next.isEmpty()) break;
                OriginDefs.ClassDef n = next.get(rng.nextInt(next.size()));
                b.cls = n.id(); b.history.add(n.id());
            }
        }
        builds.put(owner, b);
        mutation.commit();
        return copy(b);
        }
    }

    // ---------- вид и сохранение ----------

    private static String p2(int rk, OriginDefs.Profession p) { return p.ranks().get(Math.max(0, rk)).name(); }

    public int today;

    public synchronized String viewJson(String owner) {
        Build b = state(owner);
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("race", b.race); root.put("class", b.cls); root.put("history", new ArrayList<Object>(b.history));
        root.put("raceDisplayName", b.customRaceName);
        root.put("lineage", new ArrayList<Object>(b.lineage));
        root.put("geneticTraits", new ArrayList<Object>(b.geneticTraits));
        root.put("geneticAbilities", new ArrayList<Object>(b.geneticAbilities));
        root.put("biology", biologyJson(b));
        List<Object> opts = new ArrayList<>();
        for (var e : options(owner).entrySet()) opts.add(new LinkedHashMap<String, Object>(Map.of("id", e.getKey().id(), "name", e.getKey().name(), "desc", e.getKey().desc(), "tier", e.getKey().tier(), "why", e.getValue() == null ? "" : e.getValue())));
        root.put("options", opts);
        List<Object> pr = new ArrayList<>();
        for (var e : b.prof.entrySet()) {
            OriginDefs.Profession p = activeDefs.professions().get(e.getKey());
            if (p == null) continue;
            int rk = rank(owner, e.getKey());
            pr.add(new LinkedHashMap<String, Object>(Map.of("id", p.id(), "name", p.name(), "rank", p.ranks().get(rk).name(), "xp", e.getValue(), "next", rk + 1 < p.ranks().size() ? p.ranks().get(rk + 1).xp() : 0)));
        }
        root.put("professions", pr);
        Map<String, Object> mm = new LinkedHashMap<>();
        for (var e : mods(owner).entrySet()) mm.put(e.getKey(), Math.round(e.getValue() * 100) / 100.0);
        root.put("mods", mm);
        // деревья: все классы, расы и профессии со состоянием и причиной отказа
        List<Object> ct = new ArrayList<>();
        Map<OriginDefs.ClassDef, String> opt = options(owner);
        for (OriginDefs.ClassDef c : activeDefs.classes().values()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", c.id()); m.put("name", c.name()); m.put("tier", c.tier()); m.put("from", c.from()); m.put("also", new ArrayList<Object>(c.alsoFrom())); m.put("desc", c.desc());
            m.put("excl", c.exclusive());
            String st = b.history.contains(c.id()) ? (b.cls.equals(c.id()) ? "current" : "taken") : opt.containsKey(c) ? (opt.get(c) == null ? "open" : "blocked") : "far";
            m.put("state", st);
            m.put("why", opt.get(c) == null ? "" : opt.get(c));
            Map<String, Object> md = new LinkedHashMap<>();
            for (var e : c.mods().entrySet()) md.put(e.getKey(), e.getValue());
            m.put("mods", md);
            ct.add(m);
        }
        root.put("classTree", ct);
        List<Object> syn = new ArrayList<>();
        for (OriginDefs.Synergy y : activeSynergies(owner)) syn.add(new LinkedHashMap<String, Object>(Map.of("id", y.id(), "name", y.name(), "desc", y.desc())));
        root.put("synergies", syn);
        List<Object> rt = new ArrayList<>();
        for (OriginDefs.Race r : activeDefs.races().values()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.id()); m.put("name", r.name()); m.put("parent", r.parent()); m.put("desc", r.desc()); m.put("color", r.color());
            m.put("chosen", r.id().equals(b.race)); m.put("innate", new LinkedHashMap<String, Object>(r.innate()));
            rt.add(m);
        }
        root.put("raceTree", rt);
        List<Object> pt = new ArrayList<>();
        for (OriginDefs.Profession pr2 : activeDefs.professions().values()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", pr2.id()); m.put("name", pr2.name()); m.put("from", pr2.from()); m.put("desc", pr2.desc()); m.put("group", pr2.group());
            boolean has = b.prof.containsKey(pr2.id());
            String why = has ? null : canLearn(owner, pr2.id());
            m.put("state", has ? "learned" : why == null ? "open" : "blocked");
            m.put("why", why == null ? "" : why);
            m.put("rank", has ? p2(rank(owner, pr2.id()), pr2) : "");
            pt.add(m);
        }
        root.put("profTree", pt);
        root.put("retrainIn", b.retrainDay > 0 ? Math.max(0, RETRAIN_DAYS - (today - b.retrainDay)) : 0);
        return Json.write(root);
    }

    private static Map<String, Object> biologyJson(Build b) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("body", b.bodyPlan); out.put("cover", b.covering); out.put("move", b.locomotion);
        out.put("sense", b.primarySense); out.put("habitat", b.habitat);
        return out;
    }

    public synchronized String toJson() { return toJson(builds); }

    private static String toJson(Map<String, Build> source) {
        Map<String, Object> root = new LinkedHashMap<>();
        for (var e : source.entrySet()) {
            Build b = e.getValue();
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("race", b.race); m.put("class", b.cls); m.put("history", new ArrayList<Object>(b.history)); m.put("retrain", b.retrainDay); m.put("prof", new LinkedHashMap<String, Object>(b.prof));
            m.put("inheritedMods", new LinkedHashMap<String, Object>(b.inheritedMods));
            m.put("lineage", new ArrayList<Object>(b.lineage));
            m.put("geneticTraits", new ArrayList<Object>(b.geneticTraits));
            m.put("geneticAbilities", new ArrayList<Object>(b.geneticAbilities));
            m.put("organPotential", new LinkedHashMap<String, Double>(b.organPotential));
            m.put("raceDisplayName", b.customRaceName);
            m.put("biology", biologyJson(b));
            root.put(e.getKey(), m);
        }
        return Json.write(root);
    }

    private static void readStringList(Object raw, List<String> target, String owner, String label) {
        if (raw == null) return;
        if (!(raw instanceof List<?> values) || values.size() > 16)
            throw new IllegalArgumentException("Повреждена " + label + ": " + owner);
        Set<String> unique = new HashSet<>();
        for (Object value : values) {
            if (!(value instanceof String item) || item.isBlank() || item.length() > 512 || !unique.add(item))
                throw new IllegalArgumentException("Некорректная " + label + ": " + owner);
            target.add(item);
        }
    }

    private static String biologyValue(Map<?, ?> map, String key, String fallback) {
        Object value = map.get(key);
        if (value == null) return fallback;
        if (!(value instanceof String text)) throw new IllegalArgumentException("Некорректное поле биологии: " + key);
        return text;
    }

    public synchronized void fromJson(String json) {
        // Build and validate an isolated snapshot before replacing live progression.
        Object parsed = Json.parse(json == null ? "" : json);
        if (!(parsed instanceof Map<?, ?> root))
            throw new IllegalArgumentException("Сохранение происхождения должно быть объектом");
        Map<String, Build> loaded = new LinkedHashMap<>();
        for (var entry : root.entrySet()) {
            if (!(entry.getKey() instanceof String owner) || owner.isBlank())
                throw new IllegalArgumentException("Некорректный идентификатор владельца");
            if (!(entry.getValue() instanceof Map<?, ?> data))
                throw new IllegalArgumentException("Повреждена запись происхождения: " + owner);
            Build b = new Build();
            Object race = data.get("race"), cls = data.get("class");
            if (race != null && !(race instanceof String) || cls != null && !(cls instanceof String))
                throw new IllegalArgumentException("Некорректная раса или класс: " + owner);
            b.race = race == null ? "" : (String) race;
            b.cls = cls == null ? "" : (String) cls;
            Object inherited = data.get("inheritedMods");
            if (inherited != null && !(inherited instanceof Map<?, ?>))
                throw new IllegalArgumentException("Повреждены наследуемые характеристики: " + owner);
            if (inherited instanceof Map<?, ?> values) for (var item : values.entrySet()) {
                if (!(item.getKey() instanceof String key) || key.isBlank() || !(item.getValue() instanceof Number value)
                        || !Double.isFinite(value.doubleValue()) || Math.abs(value.doubleValue()) > 10000)
                    throw new IllegalArgumentException("Некорректная наследуемая характеристика: " + owner);
                b.inheritedMods.put(key, value.doubleValue());
            }
            readStringList(data.get("lineage"), b.lineage, owner, "родословная");
            readStringList(data.get("geneticTraits"), b.geneticTraits, owner, "генетические признаки");
            readStringList(data.get("geneticAbilities"), b.geneticAbilities, owner, "наследуемые способности");
            Object organs = data.get("organPotential");
            if (organs != null && !(organs instanceof Map<?, ?>))
                throw new IllegalArgumentException("Повреждён генетический потенциал органов: " + owner);
            if (organs instanceof Map<?, ?> organValues) {
                if (organValues.size() > ORGAN_BODY_COMPATIBILITY.size())
                    throw new IllegalArgumentException("Слишком много генетических органов: " + owner);
                for (var item : organValues.entrySet()) {
                    if (!(item.getKey() instanceof String organ) || !ORGAN_BODY_COMPATIBILITY.containsKey(organ)
                            || !(item.getValue() instanceof Number value) || !Double.isFinite(value.doubleValue())
                            || value.doubleValue() < 0.0D || value.doubleValue() > 1.0D)
                        throw new IllegalArgumentException("Некорректный генетический орган: " + owner);
                    b.organPotential.put(organ, value.doubleValue());
                }
            }
            Object displayName = data.get("raceDisplayName");
            if (displayName != null && !(displayName instanceof String))
                throw new IllegalArgumentException("Некорректное имя наследия: " + owner);
            b.customRaceName = displayName == null ? "" : (String) displayName;
            Object biology = data.get("biology");
            if (biology != null) {
                if (!(biology instanceof Map<?, ?> phenotype))
                    throw new IllegalArgumentException("Повреждён биологический профиль: " + owner);
                b.bodyPlan = biologyValue(phenotype, "body", ""); b.covering = biologyValue(phenotype, "cover", "");
                b.locomotion = biologyValue(phenotype, "move", ""); b.primarySense = biologyValue(phenotype, "sense", "");
                b.habitat = biologyValue(phenotype, "habitat", "");
                boolean any = !b.bodyPlan.isEmpty() || !b.covering.isEmpty() || !b.locomotion.isEmpty()
                        || !b.primarySense.isEmpty() || !b.habitat.isEmpty();
                if (any && (b.bodyPlan.isEmpty() || b.covering.isEmpty() || b.locomotion.isEmpty()
                        || b.primarySense.isEmpty() || b.habitat.isEmpty()
                        || !validBiology(b.bodyPlan, b.covering, b.locomotion, b.primarySense, b.habitat)))
                    throw new IllegalArgumentException("Недопустимый биологический профиль: " + owner);
            }
            for (String organ : b.organPotential.keySet()) {
                if (!b.bodyPlan.isEmpty() && !ORGAN_BODY_COMPATIBILITY.get(organ).contains(b.bodyPlan))
                    throw new IllegalArgumentException("Орган несовместим с биологическим планом: " + owner + "/" + organ);
            }
            // A datapack may temporarily remove an ID. Preserve it as dormant progression
            // instead of rejecting the entire world save; it can become active again on a later reload.
            Object retrain = data.get("retrain");
            if (retrain != null && !(retrain instanceof Number))
                throw new IllegalArgumentException("Некорректный день переобучения: " + owner);
            b.retrainDay = retrain == null ? 0 : ((Number) retrain).intValue();
            if (b.retrainDay < 0) throw new IllegalArgumentException("Отрицательный день переобучения: " + owner);

            Object history = data.get("history");
            if (history != null && !(history instanceof List<?>))
                throw new IllegalArgumentException("Повреждена история классов: " + owner);
            if (history instanceof List<?> items) {
                String previous = "";
                Set<String> unique = new HashSet<>();
                for (Object item : items) {
                    if (!(item instanceof String id) || !unique.add(id))
                        throw new IllegalArgumentException("Повреждена или повторяется ступень класса: " + owner);
                    OriginDefs.ClassDef def = activeDefs.classes().get(id);
                    // Unknown historical class IDs are retained as dormant entries. Known
                    // adjacent definitions must still form a valid progression edge.
                    if (def != null && (previous.isEmpty() ? !def.from().isEmpty() : activeDefs.classes().containsKey(previous) && !activeDefs.isParent(def, previous)))
                        throw new IllegalArgumentException("Нарушена последовательность классов: " + owner + " / " + id);
                    b.history.add(id);
                    previous = id;
                }
            }
            String lastClass = b.history.isEmpty() ? "" : b.history.get(b.history.size() - 1);
            if (!lastClass.equals(b.cls))
                throw new IllegalArgumentException("Текущий класс не совпадает с историей: " + owner);

            Object professions = data.get("prof");
            if (professions != null && !(professions instanceof Map<?, ?>))
                throw new IllegalArgumentException("Повреждены профессии: " + owner);
            if (professions instanceof Map<?, ?> values) for (var p : values.entrySet()) {
                if (!(p.getKey() instanceof String id) || id.isBlank() || !(p.getValue() instanceof Number xp)
                        || xp.longValue() < 0 || xp.longValue() > Integer.MAX_VALUE)
                    throw new IllegalArgumentException("Некорректная профессия: " + owner);
                // Keep removed profession IDs and XP dormant; a later datapack can restore them.
                b.prof.put(id, xp.intValue());
            }
            int roots = 0;
            Set<String> exclusive = new HashSet<>();
            for (String id : b.prof.keySet()) {
                OriginDefs.Profession def = activeDefs.professions().get(id);
                if (def == null) continue; // Removed definition: retain XP without interpreting obsolete rules.
                if (!def.from().isEmpty() && !b.prof.containsKey(def.from()))
                    throw new IllegalArgumentException("Специализация без основной профессии: " + owner + " / " + id);
                if (def.from().isEmpty()) roots++;
                if (!def.exclusive().isEmpty() && !exclusive.add(def.exclusive()))
                    throw new IllegalArgumentException("Взаимоисключающие профессии: " + owner);
            }
            if (roots > MAX_PROFESSIONS)
                throw new IllegalArgumentException("Превышен лимит основных профессий: " + owner);
            loaded.put(owner, b);
        }
        if (toJson().equals(toJson(loaded))) return;
        try (var mutation = dev.worldforge.mod.api.WorldForgeApi.revisions().begin(
                dev.worldforge.mod.api.DomainMutationRevisions.Domain.ORIGINS)) {
            builds.clear();
            builds.putAll(loaded);
            mutation.commit();
        }
    }
}
