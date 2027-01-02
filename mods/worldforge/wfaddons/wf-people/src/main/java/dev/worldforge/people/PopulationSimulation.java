package dev.worldforge.people;

import java.util.*;

/**
 * Shared population domain for every person in a WorldForge world.
 *
 * A Character remains the only identity. Profession, population duty, RPG profile,
 * military command and Minecraft body are projections/references of that identity,
 * never independent people. This class is deliberately free of Minecraft classes.
 */
public final class PopulationSimulation {
    private static final int DEFAULT_WORLD_DAY_BATCH_SIZE = 256;
    private static final class WorldDayCursor {
        final long targetDay;
        final long fallbackDay;
        final int year;
        final long membershipResetGeneration;
        long membershipAppendGeneration;
        int snapshotSize;
        int nextIndex;
        boolean complete;
        boolean catchUpPass;
        WorldDayCursor(long targetDay, long fallbackDay, int year, long membershipResetGeneration,
                       long membershipAppendGeneration, int snapshotSize, int nextIndex, boolean catchUpPass) {
            this.targetDay = targetDay;
            this.fallbackDay = fallbackDay;
            this.year = year;
            this.membershipResetGeneration = membershipResetGeneration;
            this.membershipAppendGeneration = membershipAppendGeneration;
            this.snapshotSize = snapshotSize;
            this.nextIndex = nextIndex;
            this.catchUpPass = catchUpPass;
        }
    }
    /** Read-only scheduler progress for diagnostics; does not advance or mutate the cursor. */
    public record WorldDayProgress(long targetDay, long membershipGeneration,
                                   int nextIndex, boolean catchUpPass) { }
    private static final Map<CharacterRegistry, WorldDayCursor> WORLD_DAY_CURSORS = new WeakHashMap<>();
    public static final int MAX_NEED = 100;
    public static final int SKILL_XP_PER_RANK = 100;
    public static final int MAX_SKILL_RANK = 20;

    public enum Need {
        HUNGER("hunger"), REST("rest"), SAFETY("safety"),
        SOCIAL("social"), PURPOSE("purpose"), LEISURE("leisure");
        private final String key;
        Need(String key) { this.key = key; }
    }
    public enum Duty { WORKER, SPECIALIST, SOLDIER, HERO }
    public enum LifeStage { INFANT, CHILD, ADOLESCENT, ADULT, ELDER }
    public enum Intent {
        EAT("eat"), REST("rest"), SEEK_SAFETY("seek_safety"), SOCIALIZE("socialize"),
        WORK("work"), TRAIN("train"), PATROL("patrol"), FOLLOW_COMMAND("follow_command"), IDLE("idle");
        private final String key;
        Intent(String key) { this.key = key; }
    }

    private static final String PROFESSION = "population.profession";
    private static final String PROFESSION_HISTORY = "population.profession_history";
    private static final String DUTIES = "population.duties";
    private static final String NEEDS = "population.needs";
    private static final String SKILLS = "population.skills";
    private static final String TRAINING = "population.training";
    private static final String TRAINING_TARGET = "population.training_target";
    private static final String LAST_INTENT = "population.last_intent";

    private PopulationSimulation() { }

    /** Canonical owner key understood by wf-progress for NPC profiles. */
    public static String progressOwner(Character character, String populationScopeId) {
        Objects.requireNonNull(character, "character");
        // Keep validating the adapter's scope argument for API compatibility, but identity no longer
        // depends on a map/settlement scope. A Character keeps one RPG profile while moving.
        Objects.requireNonNull(populationScopeId, "populationScopeId");
        if (populationScopeId.isBlank()) throw new IllegalArgumentException("population scope id is required");
        try {
            return "n:" + UUID.fromString(character.globalId);
        } catch (RuntimeException ex) {
            throw new IllegalStateException("Character has no valid immutable global UUID", ex);
        }
    }

    /** Previous per-map key, used only to migrate existing progression saves. */
    public static String legacyProgressOwner(Character character, String populationScopeId) {
        Objects.requireNonNull(character, "character");
        String rawScope = Objects.requireNonNull(populationScopeId, "populationScopeId").trim().toLowerCase(Locale.ROOT);
        if (rawScope.isEmpty()) throw new IllegalArgumentException("population scope id is required");
        String scope = rawScope.matches("[a-z0-9_.:-]{1,64}") ? rawScope
                : UUID.nameUUIDFromBytes(rawScope.getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
        return "n:" + scope + ":" + character.id;
    }

    /** Immutable copy used by the shared RPG progression adapter. */
    public static Map<String, Integer> skillRanksSnapshot(Character character) {
        Map<String, Integer> copy = new TreeMap<>();
        for (var entry : readMapProp(character, SKILLS).entrySet()) {
            if (entry.getValue() instanceof Number n) copy.put(entry.getKey(), clamp(n.intValue(), 0, MAX_SKILL_RANK));
        }
        return Collections.unmodifiableMap(copy);
    }

    /** Imports ranks from the shared RPG progression profile into this Character's canonical skill store. */
    public static void syncSkillRanks(Character character, Map<String, Integer> ranks) {
        try (CharacterRegistry.MutationBatch ignored = CharacterRegistry.beginMutationBatch()) {
            syncSkillRanksBatched(character, ranks);
        }
    }

    private static void syncSkillRanksBatched(Character character, Map<String, Integer> ranks) {
        Objects.requireNonNull(character, "character");
        Map<String, Object> next = new TreeMap<>();
        for (var entry : ranks.entrySet()) {
            String id = normalizeId(entry.getKey(), "skill");
            next.put(id, clamp(entry.getValue(), 0, MAX_SKILL_RANK));
        }
        Map<String, Object> target = mapProp(character, SKILLS);
        if (target.equals(next)) return;
        target.clear();
        target.putAll(next);
        CharacterRegistry.recordCharacterMutation(character);
    }

    public static int age(Character character, int year) {
        return Math.max(0, year - character.birthYear);
    }

    public static LifeStage lifeStage(Character character, int year) {
        int age = age(character, year);
        if (age < 6) return LifeStage.INFANT;
        if (age < 13) return LifeStage.CHILD;
        if (age < 18) return LifeStage.ADOLESCENT;
        if (age < 60) return LifeStage.ADULT;
        return LifeStage.ELDER;
    }

    public static boolean canWork(Character character, int year) {
        LifeStage stage = lifeStage(character, year);
        return character.alive && (stage == LifeStage.ADOLESCENT || stage == LifeStage.ADULT || stage == LifeStage.ELDER);
    }

    public static String profession(Character character) {
        Object value = character.props.get(PROFESSION);
        return value == null ? "" : String.valueOf(value);
    }

    /**
     * Changes the current profession without deleting previous skill ranks.
     * Profession IDs are stable data identifiers, not localized display names.
     */
    public static void assignProfession(Character character, ProfessionDefs definitions, String professionId, int year) {
        Objects.requireNonNull(definitions, "definitions");
        ProfessionDef definition = definitions.get(professionId);
        if (definition == null) throw new IllegalArgumentException("Unknown profession: " + professionId);
        if (!canWork(character, year)) throw new IllegalStateException(character.name + " is not old enough or able to work");
        for (Map.Entry<String, Integer> requirement : definition.requiredSkills.entrySet()) {
            if (skillRank(character, requirement.getKey()) < requirement.getValue())
                throw new IllegalStateException("Requires skill " + requirement.getKey() + " rank " + requirement.getValue());
        }
        try (CharacterRegistry.MutationBatch ignored = CharacterRegistry.beginMutationBatch()) {
            assignProfession(character, definition.id, year);
            removeDuty(character, Duty.WORKER);
            removeDuty(character, Duty.SPECIALIST);
            addDuty(character, definition.duty);
        }
    }

    /** Low-level migration/admin path; prefer the catalog-validated overload. */
    public static void assignProfession(Character character, String professionId, int year) {
        try (CharacterRegistry.MutationBatch ignored = CharacterRegistry.beginMutationBatch()) {
            assignProfessionBatched(character, professionId, year);
        }
    }

    private static void assignProfessionBatched(Character character, String professionId, int year) {
        requireAlive(character);
        String next = normalizeId(professionId, "profession");
        String previous = profession(character);
        if (previous.equals(next)) return;
        if (!previous.isEmpty()) {
            List<Object> history = listProp(character, PROFESSION_HISTORY);
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("id", previous);
            entry.put("ended_year", year);
            history.add(entry);
        }
        if (previous.equals(next) && Objects.equals(character.props.get("population.profession_started_year"), year)) return;
        character.props.put(PROFESSION, next);
        character.props.put("population.profession_started_year", year);
        CharacterRegistry.recordCharacterMutation(character);
    }

    public static List<String> professionHistory(Character character) {
        List<String> result = new ArrayList<>();
        Object raw = character.props.get(PROFESSION_HISTORY);
        if (raw instanceof List<?> list) for (Object item : list) {
            if (item instanceof Map<?, ?> map && map.get("id") instanceof String id) result.add(id);
        }
        return Collections.unmodifiableList(result);
    }

    private static final String PROFESSION_CERTIFICATES = "population.profession_certificates";

    /** Immutable proof of a qualification issued by a guild, school, academy or authorized examiner. */
    public record ProfessionCertificate(String professionId, String qualification, String issuerId, int issuedYear) { }

    /**
     * Issues a durable career certificate only after the catalog qualification and all practical
     * requirements have been met. The issuer is an institution/examiner ID, not a second identity.
     */
    public static boolean issueProfessionCertificate(Character character, ProfessionDefs definitions,
                                                       String professionId, String issuerId, int year) {
        Objects.requireNonNull(definitions, "definitions");
        requireAlive(character);
        String id = normalizeId(professionId, "profession");
        String issuer = normalizeId(issuerId, "certificate issuer");
        if (!id.equals(profession(character)))
            throw new IllegalStateException("Certificate profession must match the current profession");
        ProfessionDef definition = definitions.get(id);
        if (definition == null) throw new IllegalArgumentException("Unknown profession: " + id);
        String qualification = definition.qualification(character);
        if (!"journeyman".equals(qualification) && !"expert".equals(qualification) && !"master".equals(qualification))
            throw new IllegalStateException("Professional qualification and practical requirements are not satisfied");
        try (CharacterRegistry.MutationBatch ignored = CharacterRegistry.beginMutationBatch()) {
            List<Object> certificates = listProp(character, PROFESSION_CERTIFICATES);
            for (Object raw : certificates) {
                if (raw instanceof Map<?, ?> row && id.equals(row.get("profession_id"))) return false;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("profession_id", id);
            row.put("qualification", qualification);
            row.put("issuer_id", issuer);
            row.put("issued_year", year);
            certificates.add(row);
            CharacterRegistry.recordCharacterMutation(character);
            return true;
        }
    }

    /** Returns a stable immutable view of certificates stored on the canonical Character. */
    public static List<ProfessionCertificate> professionCertificates(Character character) {
        List<ProfessionCertificate> result = new ArrayList<>();
        Object raw = character.props.get(PROFESSION_CERTIFICATES);
        if (raw instanceof List<?> rows) for (Object item : rows) {
            if (!(item instanceof Map<?, ?> row)) continue;
            Object profession = row.get("profession_id"), qualification = row.get("qualification");
            Object issuer = row.get("issuer_id"), year = row.get("issued_year");
            if (profession instanceof String p && qualification instanceof String q
                    && issuer instanceof String i && year instanceof Number y)
                result.add(new ProfessionCertificate(p, q, i, y.intValue()));
        }
        return Collections.unmodifiableList(result);
    }

    public static boolean hasProfessionCertificate(Character character, String professionId) {
        String id = normalizeId(professionId, "profession");
        for (ProfessionCertificate certificate : professionCertificates(character))
            if (id.equals(certificate.professionId())) return true;
        return false;
    }

    /** Duties are orthogonal tags: one person may be a specialist and a soldier in reserve. */
    public static void addDuty(Character character, Duty duty) {
        try (CharacterRegistry.MutationBatch ignored = CharacterRegistry.beginMutationBatch()) {
            addDutyBatched(character, duty);
        }
    }

    private static void addDutyBatched(Character character, Duty duty) {
        requireAlive(character);
        List<Object> duties = listProp(character, DUTIES);
        if (!duties.contains(duty.name().toLowerCase(Locale.ROOT))) {
            duties.add(duty.name().toLowerCase(Locale.ROOT));
            CharacterRegistry.recordCharacterMutation(character);
        }
    }

    public static void removeDuty(Character character, Duty duty) {
        try (CharacterRegistry.MutationBatch ignored = CharacterRegistry.beginMutationBatch()) {
            removeDutyBatched(character, duty);
        }
    }

    private static void removeDutyBatched(Character character, Duty duty) {
        if (listProp(character, DUTIES).remove(duty.name().toLowerCase(Locale.ROOT)))
            CharacterRegistry.recordCharacterMutation(character);
    }

    public static boolean hasDuty(Character character, Duty duty) {
        Object raw = character.props.get(DUTIES);
        return raw instanceof List<?> list && list.contains(duty.name().toLowerCase(Locale.ROOT));
    }

    public static void promoteToHero(Character character) { addDuty(character, Duty.HERO); }

    public static void setCommand(Character character, String commandId) {
        try (CharacterRegistry.MutationBatch ignored = CharacterRegistry.beginMutationBatch()) {
            setCommandBatched(character, commandId);
        }
    }

    private static void setCommandBatched(Character character, String commandId) {
        requireAlive(character);
        Object previous = character.props.get("population.command");
        if (commandId == null || commandId.isBlank()) {
            if (character.props.remove("population.command") != null) CharacterRegistry.recordCharacterMutation(character);
        } else {
            String next = normalizeId(commandId, "command");
            if (!Objects.equals(previous, next)) {
                character.props.put("population.command", next);
                CharacterRegistry.recordCharacterMutation(character);
            }
        }
    }

    public static Set<String> duties(Character character) {
        TreeSet<String> result = new TreeSet<>();
        Object raw = character.props.get(DUTIES);
        if (raw instanceof List<?> list) for (Object item : list) if (item instanceof String s) result.add(s);
        return Collections.unmodifiableSet(result);
    }

    /** Needs are shared by civilian, specialist, soldier and hero AI; values are deficits (0=met, 100=critical). */
    public static int need(Character character, Need need) {
        return need(readMapProp(character, NEEDS), need);
    }

    public static void setNeed(Character character, Need need, int deficit) {
        try (CharacterRegistry.MutationBatch ignored = CharacterRegistry.beginMutationBatch()) {
            setNeedBatched(character, need, deficit);
        }
    }

    private static void setNeedBatched(Character character, Need need, int deficit) {
        Objects.requireNonNull(need, "need");
        Map<String, Object> needs = mapProp(character, NEEDS);
        int next = clamp(deficit, 0, MAX_NEED);
        if (need(needs, need) != next) {
            setNeed(needs, need, next);
            CharacterRegistry.recordCharacterMutation(character);
        }
    }

    public static void changeNeed(Character character, Need need, int delta) {
        try (CharacterRegistry.MutationBatch ignored = CharacterRegistry.beginMutationBatch()) {
            changeNeedBatched(character, need, delta);
        }
    }

    private static void changeNeedBatched(Character character, Need need, int delta) {
        Objects.requireNonNull(character, "character");
        Objects.requireNonNull(need, "need");
        Map<String, Object> needs = mapProp(character, NEEDS);
        int previous = need(needs, need);
        int next = clamp(previous + delta, 0, MAX_NEED);
        if (previous == next) return;
        setNeed(needs, need, next);
        CharacterRegistry.recordCharacterMutation(character);
    }

    private static int need(Map<String, Object> needs, Need need) {
        Object value = needs.get(need.key);
        return value instanceof Number n ? clamp(n.intValue(), 0, MAX_NEED) : 0;
    }

    private static void setNeed(Map<String, Object> needs, Need need, int deficit) {
        needs.put(need.key, clamp(deficit, 0, MAX_NEED));
    }

    /** Skill history is retained across profession changes; training never creates another Character. */
    public static int skillRank(Character character, String skillId) {
        String id = normalizeId(skillId, "skill");
        Object value = readMapProp(character, SKILLS).get(id);
        return value instanceof Number n ? clamp(n.intValue(), 0, MAX_SKILL_RANK) : 0;
    }

    public static long trainingXp(Character character, String skillId) {
        String id = normalizeId(skillId, "skill");
        Object value = readMapProp(character, TRAINING).get(id);
        return value instanceof Number n ? Math.max(0, n.longValue()) : 0;
    }

    private static final String PROFESSION_PRACTICE = "population.profession_practice";

    /** Counts completed, profession-owned physical actions; duplicate calls should be avoided by the work-order owner. */
    public static int professionPracticeCount(Character character, String professionId, String actionId) {
        String profession = normalizeId(professionId, "profession");
        String action = normalizeId(actionId, "action");
        Object value = readMapProp(character, PROFESSION_PRACTICE).get(profession + ":" + action);
        return value instanceof Number number ? Math.max(0, number.intValue()) : 0;
    }

    /** Records one completed practical action on the canonical character profile and WAL mutation stream. */
    public static int recordProfessionPractice(Character character, String professionId, String actionId) {
        requireAlive(character);
        String profession = normalizeId(professionId, "profession");
        String action = normalizeId(actionId, "action");
        if (!profession.equals(profession(character)))
            throw new IllegalStateException("Practical work must match the character's current profession");
        try (CharacterRegistry.MutationBatch ignored = CharacterRegistry.beginMutationBatch()) {
            Map<String, Object> practice = mapProp(character, PROFESSION_PRACTICE);
            String key = profession + ":" + action;
            Object raw = practice.get(key);
            int previous = raw instanceof Number number ? Math.max(0, number.intValue()) : 0;
            int next = previous == Integer.MAX_VALUE ? previous : previous + 1;
            if (next != previous) {
                practice.put(key, next);
                CharacterRegistry.recordCharacterMutation(character);
            }
            return next;
        }
    }

    public static void setTrainingXp(Character character, String skillId, long xp) {
        try (CharacterRegistry.MutationBatch ignored = CharacterRegistry.beginMutationBatch()) {
            setTrainingXpBatched(character, skillId, xp);
        }
    }

    private static void setTrainingXpBatched(Character character, String skillId, long xp) {
        requireAlive(character);
        if (xp < 0) throw new IllegalArgumentException("Training XP cannot be negative");
        Map<String, Object> training = mapProp(character, TRAINING);
        String id = normalizeId(skillId, "skill");
        if (!Objects.equals(training.get(id), xp)) {
            training.put(id, xp);
            CharacterRegistry.recordCharacterMutation(character);
        }
    }

    public static void setSkillRank(Character character, String skillId, int rank) {
        try (CharacterRegistry.MutationBatch ignored = CharacterRegistry.beginMutationBatch()) {
            setSkillRankBatched(character, skillId, rank);
        }
    }

    private static void setSkillRankBatched(Character character, String skillId, int rank) {
        requireAlive(character);
        Map<String, Object> skills = mapProp(character, SKILLS);
        String id = normalizeId(skillId, "skill");
        int next = clamp(rank, 0, MAX_SKILL_RANK);
        if (!Objects.equals(skills.get(id), next)) {
            skills.put(id, next);
            CharacterRegistry.recordCharacterMutation(character);
        }
    }

    /** Adds training XP and returns the number of ranks gained. */
    public static int train(Character character, String skillId, long xp) {
        try (CharacterRegistry.MutationBatch ignored = CharacterRegistry.beginMutationBatch()) {
            return trainBatched(character, skillId, xp);
        }
    }

    private static int trainBatched(Character character, String skillId, long xp) {
        requireAlive(character);
        String profession = profession(character);
        if ("laborer".equals(profession) || "general_worker".equals(profession))
            throw new IllegalStateException("General workers do not gain specialist profession ranks");
        String id = normalizeId(skillId, "skill");
        if (xp <= 0) throw new IllegalArgumentException("Training XP must be positive");
        int rank = skillRank(character, id);
        long banked = trainingXp(character, id);
        if (rank >= MAX_SKILL_RANK) return 0;
        long sum = xp > Long.MAX_VALUE - banked ? Long.MAX_VALUE : banked + xp;
        long total = Math.min((long) (MAX_SKILL_RANK - rank) * SKILL_XP_PER_RANK, sum);
        int gained = (int) (total / SKILL_XP_PER_RANK);
        int nextRank = Math.min(MAX_SKILL_RANK, rank + gained);
        long remaining = nextRank >= MAX_SKILL_RANK ? 0L : total % SKILL_XP_PER_RANK;
        Map<String, Object> skills = mapProp(character, SKILLS);
        Map<String, Object> training = mapProp(character, TRAINING);
        if (nextRank != rank || !Objects.equals(training.get(id), remaining)) {
            skills.put(id, nextRank);
            training.put(id, remaining);
            CharacterRegistry.recordCharacterMutation(character);
        }
        return nextRank - rank;
    }

    public static void setTrainingTarget(Character character, String skillId) {
        try (CharacterRegistry.MutationBatch ignored = CharacterRegistry.beginMutationBatch()) {
            setTrainingTargetBatched(character, skillId);
        }
    }

    private static void setTrainingTargetBatched(Character character, String skillId) {
        requireAlive(character);
        String next = normalizeId(skillId, "skill");
        if (!Objects.equals(character.props.get(TRAINING_TARGET), next)) {
            character.props.put(TRAINING_TARGET, next);
            CharacterRegistry.recordCharacterMutation(character);
        }
    }

    public static String trainingTarget(Character character) {
        Object value = character.props.get(TRAINING_TARGET);
        return value == null ? "" : String.valueOf(value);
    }

    /**
     * Deterministic priority AI. It emits an intent only; settlement, troop and quest
     * systems execute that intent using their own authoritative resources and rules.
     */
    public static Intent decide(Character character, int year) {
        if (character == null || !character.alive) return Intent.IDLE;
        return decide(character, year, readMapProp(character, NEEDS));
    }

    private static Intent decide(Character character, int year, Map<String, Object> needs) {
        if (need(needs, Need.HUNGER) >= 70) return Intent.EAT;
        if (need(needs, Need.REST) >= 70) return Intent.REST;
        if (need(needs, Need.SAFETY) >= 70) return Intent.SEEK_SAFETY;
        if (need(needs, Need.SOCIAL) >= 70) return Intent.SOCIALIZE;

        LifeStage stage = lifeStage(character, year);
        if (stage == LifeStage.INFANT || stage == LifeStage.CHILD) return Intent.IDLE;
        if (stage == LifeStage.ADOLESCENT && need(needs, Need.PURPOSE) >= 45) return Intent.TRAIN;

        if (need(needs, Need.PURPOSE) >= 65) {
            return trainingTarget(character).isEmpty() ? Intent.WORK : Intent.TRAIN;
        }
        if (hasDuty(character, Duty.HERO) && !String.valueOf(character.props.getOrDefault("population.command", "")).isBlank()) return Intent.FOLLOW_COMMAND;
        if (hasDuty(character, Duty.SOLDIER)) return Intent.PATROL;
        if (!trainingTarget(character).isEmpty()) return Intent.TRAIN;
        if (canWork(character, year) && !profession(character).isEmpty()) return Intent.WORK;
        if (hasDuty(character, Duty.SPECIALIST) || hasDuty(character, Duty.WORKER)) return Intent.WORK;
        if (hasDuty(character, Duty.HERO)) return Intent.FOLLOW_COMMAND;
        return Intent.IDLE;
    }

    static Intent intentFromKey(String key) {
        for (Intent intent : Intent.values()) if (intent.key.equals(key)) return intent;
        throw new IllegalArgumentException("Unknown population intent: " + key);
    }

    /** Applies a validated Rust proposal inside the caller's single Character mutation batch. */
    static void applyComputedResult(Character character, Map<String, Integer> nextNeeds, String intentKey,
                                    long simulatedDays, int lastSimulatedYear,long lastWorldDay) {
        requireAlive(character);
        Intent intent = intentFromKey(intentKey);
        Map<String, Object> needs = mapProp(character, NEEDS);
        Map<String, Object> replacement = new LinkedHashMap<>(nextNeeds);
        boolean changed = false;
        if (!needs.equals(replacement)) { needs.clear(); needs.putAll(replacement); changed = true; }
        if (!Objects.equals(character.props.get(LAST_INTENT), intent.key)) {
            character.props.put(LAST_INTENT, intent.key); changed = true;
        }
        Object rawDays = character.props.get("population.simulated_days");
        long currentDays = persistedNonNegativeLong(rawDays);
        if (currentDays != simulatedDays || !(rawDays instanceof String)) {
            character.props.put("population.simulated_days", Long.toString(simulatedDays)); changed = true;
        }
        if (!Objects.equals(character.props.get("population.last_simulated_year"), lastSimulatedYear)) {
            character.props.put("population.last_simulated_year", lastSimulatedYear); changed = true;
        }
        Object rawWorldDay = character.props.get("population.last_simulated_world_day");
        if (persistedNonNegativeLong(rawWorldDay) != lastWorldDay || !(rawWorldDay instanceof String)) {
            character.props.put("population.last_simulated_world_day", Long.toString(lastWorldDay)); changed = true;
        }
        if (changed) CharacterRegistry.recordCharacterMutation(character);
    }

    /** Records the chosen intent for UI/other addons; it does not spend food or move entities. */
    public static Intent updateIntent(Character character, int year) {
        try (CharacterRegistry.MutationBatch ignored = CharacterRegistry.beginMutationBatch()) {
            return updateIntentBatched(character, year);
        }
    }

    private static Intent updateIntentBatched(Character character, int year) {
        Map<String, Object> needs = mapProp(character, NEEDS);
        Intent intent = character == null || !character.alive ? Intent.IDLE : decide(character, year, needs);
        LifeStage stage = character == null ? LifeStage.INFANT : lifeStage(character, year);
        if (character != null) {
            String nextStage = stage.name().toLowerCase(Locale.ROOT);
            int nextAge = age(character, year);
            boolean changed = !Objects.equals(character.props.get(LAST_INTENT), intent.key)
                    || !Objects.equals(character.props.get("population.age_years"), nextAge)
                    || !Objects.equals(character.props.get("population.life_stage"), nextStage);
            character.props.put(LAST_INTENT, intent.key);
            character.props.put("population.age_years", nextAge);
            character.props.put("population.life_stage", nextStage);
            if (changed) CharacterRegistry.recordCharacterMutation(character);
        }
        return intent;
    }

    public static Intent lastIntent(Character character) {
        Object raw = character.props.get(LAST_INTENT);
        if (!(raw instanceof String s)) return Intent.IDLE;
        try { return Intent.valueOf(s.toUpperCase(Locale.ROOT)); }
        catch (IllegalArgumentException ignored) { return Intent.IDLE; }
    }

    /** Applies the need changes of a completed action. Call only after the owning system confirms success. */
    public static void completeIntent(Character character, Intent intent) {
        requireAlive(character);
        try (CharacterRegistry.MutationBatch ignored = CharacterRegistry.beginMutationBatch()) {
        switch (Objects.requireNonNull(intent, "intent")) {
            case EAT -> changeNeed(character, Need.HUNGER, -70);
            case REST -> changeNeed(character, Need.REST, -70);
            case SEEK_SAFETY -> changeNeed(character, Need.SAFETY, -55);
            case SOCIALIZE -> changeNeed(character, Need.SOCIAL, -60);
            case WORK -> { changeNeed(character, Need.PURPOSE, -20); changeNeed(character, Need.REST, 8); changeNeed(character, Need.HUNGER, 6); }
            case TRAIN -> { changeNeed(character, Need.PURPOSE, -12); changeNeed(character, Need.REST, 5); }
            case PATROL -> { changeNeed(character, Need.SAFETY, -20); changeNeed(character, Need.REST, 10); }
            case FOLLOW_COMMAND -> { changeNeed(character, Need.PURPOSE, -20); changeNeed(character, Need.REST, 8); }
            case IDLE -> { }
        }
        }
    }

    /** Applies a completed action and marks the canonical Character dirty within its lease. */
    public static void completeIntent(CharacterAccessService.Lease lease, Intent intent) {
        Objects.requireNonNull(lease, "lease");
        completeIntent(lease.get(), intent);
        lease.markDirty();
    }

    /** Stores a death cause and year while preserving the Character and family graph. */
    public static List<Character.Post> die(CharacterRegistry registry, String characterId, int year, String cause) {
        try (CharacterAccessService.Lease lease = registry.access().acquire(characterId)) {
            if (lease == null) throw new IllegalArgumentException("No character " + characterId);
            Character character = lease.get();
            if (!character.alive) return List.of();
            try (CharacterRegistry.MutationBatch ignored = CharacterRegistry.beginMutationBatch()) {
                character.props.put("population.death_year", year);
                character.props.put("population.death_cause", cause == null || cause.isBlank() ? "unknown" : cause);
                CharacterRegistry.recordCharacterMutation(character);
                List<Character.Post> dismissed = registry.kill(characterId);
                lease.markDirty();
                return dismissed;
            }
        }
    }

    /** Daily hook used by PeopleMod. Aging is calendar-derived; AI intents are refreshed, but actions remain externally owned. */
    public static void advance(CharacterRegistry registry, long elapsedDays, int year) {
        Objects.requireNonNull(registry, "registry");
        try (CharacterRegistry.MutationBatch ignored = CharacterRegistry.beginMutationBatch()) {
            advanceBatched(registry, elapsedDays, year, -1L);
        }
    }

    /**
     * Resumable Java fallback. Processes at most maxCharacters from the append-only registry view
     * and preserves each Character's durable receipt, so interruption/restart safely resumes.
     * Returns true only when the complete current registry membership has been visited.
     */
    /** Returns the current bounded-scheduler cursor for diagnostics, or null before first work. */
    public static WorldDayProgress worldDayProgress(CharacterRegistry registry) {
        Objects.requireNonNull(registry, "registry");
        synchronized (WORLD_DAY_CURSORS) {
            WorldDayCursor cursor = WORLD_DAY_CURSORS.get(registry);
            return cursor == null ? null : new WorldDayProgress(cursor.targetDay,
                    cursor.membershipResetGeneration, cursor.nextIndex, cursor.catchUpPass);
        }
    }

    public static boolean advanceToWorldDayBatch(CharacterRegistry registry, long targetWorldDay,
                                                    long fallbackStartDay, int year, int maxCharacters) {
        Objects.requireNonNull(registry, "registry");
        if (targetWorldDay < 0 || fallbackStartDay < 0 || targetWorldDay < fallbackStartDay)
            throw new IllegalArgumentException("invalid world-day range");
        if (maxCharacters < 1) throw new IllegalArgumentException("maxCharacters must be positive");
        synchronized (WORLD_DAY_CURSORS) {
            long resetGeneration = registry.membershipResetGeneration();
            long appendGeneration = registry.membershipAppendGeneration();
            int currentSize = registry.size();
            WorldDayCursor cursor = WORLD_DAY_CURSORS.get(registry);
            if (cursor != null && cursor.membershipResetGeneration == resetGeneration
                    && appendGeneration > cursor.membershipAppendGeneration) {
                // New IDs are appended only; extend the logical boundary without replaying
                // the acknowledged prefix or rebuilding a population-sized snapshot.
                cursor.snapshotSize = currentSize;
                cursor.membershipAppendGeneration = appendGeneration;
                cursor.complete = false;
            }
            if (cursor != null && cursor.complete && cursor.fallbackDay == fallbackStartDay
                    && cursor.year == year && cursor.membershipResetGeneration == resetGeneration
                    && cursor.targetDay == targetWorldDay) return true;
            if (cursor == null || cursor.fallbackDay != fallbackStartDay || cursor.year != year
                    || cursor.membershipResetGeneration != resetGeneration) {
                cursor = new WorldDayCursor(targetWorldDay, fallbackStartDay, year, resetGeneration,
                        appendGeneration, currentSize, 0, false);
            } else if (cursor.targetDay != targetWorldDay) {
                if (cursor.nextIndex >= cursor.snapshotSize) {
                    cursor = new WorldDayCursor(targetWorldDay, fallbackStartDay, year, resetGeneration,
                            appendGeneration, currentSize, 0, false);
                } else {
                    cursor = new WorldDayCursor(targetWorldDay, fallbackStartDay, year, resetGeneration,
                            appendGeneration, cursor.snapshotSize, cursor.nextIndex, true);
                }
            }
            if (cursor.nextIndex >= cursor.snapshotSize) {
                if (cursor.catchUpPass) {
                    cursor = new WorldDayCursor(targetWorldDay, fallbackStartDay, year, resetGeneration,
                            appendGeneration, cursor.snapshotSize, 0, false);
                } else {
                    cursor.complete = true;
                    WORLD_DAY_CURSORS.put(registry, cursor);
                    return true;
                }
            }
            int pageEnd = (int) Math.min((long) cursor.snapshotSize, (long) cursor.nextIndex + maxCharacters);
            List<String> page = registry.idPage(cursor.nextIndex, pageEnd - cursor.nextIndex);
            try (CharacterRegistry.MutationBatch ignored = CharacterRegistry.beginMutationBatch()) {
                for (String characterId : page) {
                    cursor.nextIndex++;
                    CharacterAccessService.Lease lease = registry.access().acquire(characterId);
                    if (lease == null) continue;
                    try (lease) {
                        Character character = lease.get();
                        if (!character.alive) continue;
                        int currentAge = age(character, year);
                        String nextStage = lifeStage(character, year).name().toLowerCase(Locale.ROOT);
                        boolean stageChanged = !Objects.equals(character.props.get("population.age_years"), currentAge)
                                || !Objects.equals(character.props.get("population.life_stage"), nextStage);
                        registry.applyLifeStageResult(character, currentAge, nextStage, year);
                        Object raw = character.props.get("population.last_simulated_world_day");
                        long previous = raw == null ? fallbackStartDay : persistedNonNegativeLong(raw);
                        if (previous < targetWorldDay) {
                            advanceCharacterBatched(character, targetWorldDay - previous, year, targetWorldDay);
                            lease.markDirty();
                        } else if (stageChanged) lease.markDirty();
                    }
                }
            }
            if (registry.membershipResetGeneration() != resetGeneration) {
                WORLD_DAY_CURSORS.remove(registry);
                return false;
            }
            boolean complete = cursor.nextIndex >= cursor.snapshotSize;
            if (complete && cursor.catchUpPass) {
                WORLD_DAY_CURSORS.put(registry,
                        new WorldDayCursor(targetWorldDay, fallbackStartDay, year, resetGeneration,
                                cursor.membershipAppendGeneration, cursor.snapshotSize, 0, false));
                return false;
            }
            cursor.complete = complete;
            // Keep the append generation tied to snapshotSize. If an append raced this
            // batch, the next call must observe it and extend the boundary.
            WORLD_DAY_CURSORS.put(registry, cursor);
            return complete;
        }
    }

    /** Exclusive Java fallback with per-Character durable world-day receipts. */
    public static void advanceToWorldDay(CharacterRegistry registry,long targetWorldDay,long fallbackStartDay,int year) {
        Objects.requireNonNull(registry,"registry");
        if(targetWorldDay<0||fallbackStartDay<0)throw new IllegalArgumentException("world days cannot be negative");
        if(targetWorldDay<fallbackStartDay)throw new IllegalArgumentException("targetWorldDay cannot precede fallbackStartDay");
        try(CharacterRegistry.MutationBatch ignored=CharacterRegistry.beginMutationBatch()){
            for(int offset=0;offset<registry.size();offset+=128){
                for(String characterId:registry.idPage(offset,128)){
                    try(CharacterAccessService.Lease lease=registry.access().acquire(characterId)){
                        if(lease==null)continue;
                        Character character=lease.get();if(!character.alive)continue;
                        int currentAge=age(character,year);
                        String nextStage=lifeStage(character,year).name().toLowerCase(Locale.ROOT);
                        boolean stageChanged=!Objects.equals(character.props.get("population.age_years"),currentAge)
                                ||!Objects.equals(character.props.get("population.life_stage"),nextStage);
                        registry.applyLifeStageResult(character,currentAge,nextStage,year);
                        Object raw=character.props.get("population.last_simulated_world_day");
                        long previous=raw==null?fallbackStartDay:persistedNonNegativeLong(raw);
                        if(previous<targetWorldDay){
                            advanceCharacterBatched(character,targetWorldDay-previous,year,targetWorldDay);
                            lease.markDirty();
                        }else if(stageChanged)lease.markDirty();
                    }
                }
            }
        }
    }

    private static void advanceBatched(CharacterRegistry registry,long elapsedDays,int year,long worldDay) {
        if(elapsedDays<0)throw new IllegalArgumentException("elapsedDays cannot be negative");
        if(elapsedDays==0)return;
        for(int offset=0;offset<registry.size();offset+=128){
            for(String characterId:registry.idPage(offset,128)){
                try(CharacterAccessService.Lease lease=registry.access().acquire(characterId)){
                    if(lease==null)continue;
                    Character character=lease.get();if(!character.alive)continue;
                    int currentAge=age(character,year);
                    String nextStage=lifeStage(character,year).name().toLowerCase(Locale.ROOT);
                    boolean stageChanged=!Objects.equals(character.props.get("population.age_years"),currentAge)
                            ||!Objects.equals(character.props.get("population.life_stage"),nextStage);
                    registry.applyLifeStageResult(character,currentAge,nextStage,year);
                    advanceCharacterBatched(character,elapsedDays,year,worldDay);
                    if(stageChanged||elapsedDays>0)lease.markDirty();
                }
            }
        }
    }

    private static void advanceCharacterBatched(Character character,long elapsedDays,int year,long worldDay){
        if(elapsedDays<=0)return;
        int hungerDrift=drift(10,elapsedDays),restDrift=drift(6,elapsedDays),socialDrift=drift(2,elapsedDays);
        int purposeDrift=drift(1,elapsedDays),leisureDrift=drift(3,elapsedDays);
        Map<String,Object> needs=mapProp(character,NEEDS);
        setNeed(needs,Need.HUNGER,need(needs,Need.HUNGER)+hungerDrift);
        setNeed(needs,Need.REST,need(needs,Need.REST)+restDrift);
        setNeed(needs,Need.SOCIAL,need(needs,Need.SOCIAL)+socialDrift);
        setNeed(needs,Need.PURPOSE,need(needs,Need.PURPOSE)+purposeDrift);
        setNeed(needs,Need.LEISURE,need(needs,Need.LEISURE)+leisureDrift);
        Intent intent=decide(character,year,needs);
        LifeStage stage=lifeStage(character,year);
        character.props.put(LAST_INTENT,intent.key);
        character.props.put("population.age_years",age(character,year));
        character.props.put("population.life_stage",stage.name().toLowerCase(Locale.ROOT));
        Object previous=character.props.get("population.simulated_days");
        long simulated=persistedNonNegativeLong(previous);
        long nextSimulated=elapsedDays>Long.MAX_VALUE-simulated?Long.MAX_VALUE:simulated+elapsedDays;
        character.props.put("population.simulated_days",Long.toString(nextSimulated));
        character.props.put("population.last_simulated_year",year);
        if(worldDay>=0)character.props.put("population.last_simulated_world_day",Long.toString(worldDay));
        CharacterRegistry.recordCharacterMutation(character);
    }

    /** Exact non-negative long reader for durable decimal-string counters; accepts legacy JSON numbers. */
    static long persistedNonNegativeLong(Object raw) {
        if (raw instanceof String text) {
            try { return Math.max(0L, Long.parseLong(text)); }
            catch (NumberFormatException ignored) { return 0L; }
        }
        if (raw instanceof Number number) {
            if (number instanceof Double || number instanceof Float) {
                double value = number.doubleValue();
                if (!Double.isFinite(value) || value < 0 || value != Math.rint(value)) return 0L;
                if (value >= 0x1.0p63) return Long.MAX_VALUE;
                return (long) value;
            }
            return Math.max(0L, number.longValue());
        }
        return 0L;
    }

    private static void requireAlive(Character character) {
        Objects.requireNonNull(character, "character");
        if (!character.alive) throw new IllegalStateException(character.name + " is dead");
    }

    private static String normalizeId(String value, String label) {
        if (value == null) throw new IllegalArgumentException(label + " id is required");
        String id = value.trim().toLowerCase(Locale.ROOT);
        if (!id.matches("[a-z0-9_.:-]{1,64}")) throw new IllegalArgumentException("Invalid " + label + " id: " + value);
        return id;
    }

    /** Read-only property access. Missing maps stay absent; queries must never mutate Character state. */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> readMapProp(Character character, String key) {
        Object raw = character.props.get(key);
        return raw instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> mapProp(Character character, String key) {
        Object raw = character.props.get(key);
        if (raw instanceof Map<?, ?> map) return (Map<String, Object>) map;
        Map<String, Object> created = new LinkedHashMap<>();
        character.props.put(key, created);
        return created;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> listProp(Character character, String key) {
        Object raw = character.props.get(key);
        if (raw instanceof List<?> list) return (List<Object>) list;
        List<Object> created = new ArrayList<>();
        character.props.put(key, created);
        return created;
    }

    private static int drift(int perDay, long days) {
        return (int) Math.min(MAX_NEED, (long) perDay * Math.min(days, MAX_NEED));
    }

    private static int clamp(int value, int min, int max) { return Math.max(min, Math.min(max, value)); }
}
