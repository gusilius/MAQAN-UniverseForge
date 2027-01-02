package dev.worldforge.people.mc;

import dev.worldforge.people.Character;
import dev.worldforge.people.CharacterRegistry;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.Map;

/**
 * Creates a canonical wf_people Character backed by an original installed-mod Mob.
 * The EntityType, renderer, model, animation controller, equipment and native attributes
 * remain owned by the source mod. WorldForge stores identity/configuration metadata only.
 */
final class ModEntityNpcFactory {
    private ModEntityNpcFactory() {}

    /** Applies an edited profile to an existing bound Mob; it never creates or replaces an Entity. */
    static int update(ServerPlayer player, String rawUuid, String rawName, String profession,
                      String role, String behavior, String rawCulture, String rawTraits, int requestedAge,
                      String rawAttributes, String rawAbilities, String rawSkills,
                      String rawEquipment, String rawCombatStats, String rawVisualProfile, String rawAnimationMapping, String rawMorphWeights) {
        if (player == null || player.getServer() == null) return 0;
        dev.worldforge.people.mc.ExternalAbilityBridge.discover();
        final java.util.UUID uuid;
        try { uuid = java.util.UUID.fromString(rawUuid); }
        catch (RuntimeException invalid) {
            player.sendSystemMessage(Component.literal("Некорректный UUID NPC."));
            return 0;
        }
        Mob mob = null;
        for (var level : player.getServer().getAllLevels()) {
            Entity entity = level.getEntity(uuid);
            if (entity instanceof Mob candidate) { mob = candidate; break; }
        }
        if (mob == null || mob.level() != player.serverLevel() || mob.distanceToSqr(player) > 64.0D) {
            player.sendSystemMessage(Component.literal("NPC не найден рядом с игроком. Выберите существующего моба заново."));
            return 0;
        }
        String globalId = mob.getPersistentData().getString("wf_people_character");
        String owner = mob.getPersistentData().getString("wf_people_owner");
        if (globalId.isBlank() || !owner.equals(player.getUUID().toString())) {
            player.sendSystemMessage(Component.literal("Нет прав на редактирование этого NPC."));
            return 0;
        }
        var authority = PeopleMod.authority();
        var registry = authority.registryForGlobal(globalId);
        if (registry == null || !registry.entityBindingUuidsForGlobal(globalId).values().contains(uuid.toString())) {
            player.sendSystemMessage(Component.literal("Связь Mob ↔ Character не подтверждена; изменения отменены."));
            return 0;
        }
        String cleanName = rawName == null ? "" : rawName.trim();
        String cleanProfession = profession == null ? "none" : profession.trim().toLowerCase(java.util.Locale.ROOT);
        String cleanRole = role == null ? "" : role.trim().toLowerCase(java.util.Locale.ROOT);
        String cleanBehavior = behavior == null ? "" : behavior.trim().toLowerCase(java.util.Locale.ROOT);
        String cleanCulture = rawCulture == null || rawCulture.isBlank() ? "none" : rawCulture.trim();
        String cleanTraits = rawTraits == null || rawTraits.isBlank() ? "none" : rawTraits.trim();
        java.util.Set<String> parsedTraits = new java.util.TreeSet<>();
        if (!cleanTraits.equalsIgnoreCase("none")) {
            for (String token : cleanTraits.split(",", -1)) {
                String trait = token.trim();
                if (!trait.matches("[a-zA-Z0-9_.:-]{1,64}") || !parsedTraits.add(trait) || parsedTraits.size() > 64) {
                    player.sendSystemMessage(Component.literal("Некорректная, повторяющаяся или слишком длинная черта: " + trait));
                    return 0;
                }
            }
        }
        if (requestedAge < 1 || requestedAge > 120
                || !cleanCulture.matches("none|[a-zA-Z0-9_.-]{1,48}")
                || cleanName.isBlank() || cleanName.length() > 64
                || (!cleanProfession.equals("none") && PeopleMod.PROFESSIONS.get(cleanProfession) == null)
                || !cleanRole.matches("[a-z0-9_.-]{1,32}")
                || !java.util.Set.of("balanced", "aggressive", "defensive", "passive").contains(cleanBehavior)) {
            player.sendSystemMessage(Component.literal("Имя, профессия, роль или профиль поведения некорректны."));
            return 0;
        }
        final int[] stats = new int[5];
        String[] statParts = (rawAttributes == null ? "" : rawAttributes).split(",", -1);
        if (statParts.length != stats.length) {
            player.sendSystemMessage(Component.literal("Нужно указать пять характеристик."));
            return 0;
        }
        try {
            for (int i = 0; i < stats.length; i++) {
                stats[i] = Integer.parseInt(statParts[i].trim());
                if (stats[i] < 0 || stats[i] > 20) throw new NumberFormatException();
            }
        } catch (NumberFormatException invalid) {
            player.sendSystemMessage(Component.literal("Характеристики должны быть от 0 до 20."));
            return 0;
        }
        java.util.List<String> abilities = new java.util.ArrayList<>();
        if (rawAbilities != null && !rawAbilities.isBlank() && !rawAbilities.equalsIgnoreCase("none")) {
            for (String token : rawAbilities.split(",", -1)) {
                String id = token.trim();
                if (id.isBlank() || abilities.contains(id)
                        || dev.worldforge.people.CharacterAbilityCatalog.find(id).isEmpty()
                        || abilities.size() >= 64) {
                    player.sendSystemMessage(Component.literal("Способность неизвестна, повторяется или превышен лимит: " + id));
                    return 0;
                }
                abilities.add(id);
            }
        }
        final java.util.Map<String, Double> combatStats = parseCombatStats(rawCombatStats, player);
        if (combatStats == null) return 0;
        String visualProfile = rawVisualProfile == null ? "" : rawVisualProfile.trim();
        if (visualProfile.length() > 96
                || (!visualProfile.isBlank()
                && net.minecraft.resources.ResourceLocation.tryParse(visualProfile) == null)) {
            player.sendSystemMessage(Component.literal("Некорректный ID визуального профиля."));
            return 0;
        }
        final java.util.Map<String, Float> morphWeights;
        try {
            morphWeights = parseMorphWeights(rawMorphWeights);
        } catch (IllegalArgumentException invalid) {
            player.sendSystemMessage(Component.literal("Некорректные веса morph targets: " + invalid.getMessage()));
            return 0;
        }
        final java.util.Map<String, dev.worldforge.people.mc.client.NpcAnimationMapping.Playback> animationMappings;
        try {
            animationMappings = dev.worldforge.people.mc.client.NpcAnimationMapping.parsePlayback(rawAnimationMapping);
        } catch (IllegalArgumentException invalid) {
            player.sendSystemMessage(Component.literal("Некорректная привязка анимаций: " + invalid.getMessage()));
            return 0;
        }
        java.util.Map<String, Integer> skills = new java.util.TreeMap<>();
        if (rawSkills != null && !rawSkills.isBlank() && !rawSkills.equalsIgnoreCase("none")) {
            for (String token : rawSkills.split(",", -1)) {
                String[] pair = token.trim().split(":", -1);
                String skillId = pair.length == 2 ? pair[0].trim() : "";
                if (pair.length != 2 || skillId.isBlank()
                        || dev.worldforge.people.CharacterStats.skill(skillId) == null
                        || skills.containsKey(skillId)) {
                    player.sendSystemMessage(Component.literal("Неизвестный или повторяющийся навык: " + token));
                    return 0;
                }
                try {
                    int rank = Integer.parseInt(pair[1].trim());
                    if (rank < 0 || rank > dev.worldforge.people.PopulationSimulation.MAX_SKILL_RANK) throw new NumberFormatException();
                    skills.put(skillId, rank);
                } catch (NumberFormatException invalid) {
                    player.sendSystemMessage(Component.literal("Уровень навыка должен быть от 0 до 20."));
                    return 0;
                }
            }
        }
        java.util.Map<String, dev.worldforge.people.CharacterInventory.Item> equipment = new java.util.TreeMap<>();
        if (rawEquipment != null && !rawEquipment.isBlank() && !rawEquipment.equalsIgnoreCase("none")) {
            final java.util.List<String> equipmentEntries;
            try {
                equipmentEntries = splitEquipmentEntries(rawEquipment);
            } catch (IllegalArgumentException malformedList) {
                player.sendSystemMessage(Component.literal("Некорректный список экипировки: " + malformedList.getMessage()));
                return 0;
            }
            for (String token : equipmentEntries) {
                String[] pair = token.trim().split("=", 2);
                String slot = pair.length == 2 ? pair[0].trim().toLowerCase(java.util.Locale.ROOT) : "";
                String itemName = pair.length == 2 ? pair[1].trim() : "";
                if (pair.length != 2 || equipment.containsKey(slot)
                        || !java.util.Set.of("head", "chest", "legs", "feet", "mainhand", "offhand").contains(slot)) {
                    player.sendSystemMessage(Component.literal("Некорректный слот экипировки: " + token));
                    return 0;
                }
                // Optional SNBT payload: slot=namespace:item@{id:"namespace:item",Count:1b,tag:{...}}
                // Keeping the serialized stack lets custom names, enchantments, damage and mod data survive edits.
                String itemSpec = itemName;
                String stackData = "";
                int dataSeparator = itemName.indexOf('@');
                if (dataSeparator >= 0) {
                    itemSpec = itemName.substring(0, dataSeparator).trim();
                    String rawSnbt = itemName.substring(dataSeparator + 1).trim();
                    if (rawSnbt.isBlank() || rawSnbt.length() > 32_768) {
                        player.sendSystemMessage(Component.literal("Некорректные данные предмета: " + pair[1]));
                        return 0;
                    }
                    try {
                        net.minecraft.nbt.CompoundTag stackTag = net.minecraft.nbt.TagParser.parseTag(rawSnbt);
                        if (!stackTag.contains("id", net.minecraft.nbt.Tag.TAG_STRING)
                                || !stackTag.contains("Count", net.minecraft.nbt.Tag.TAG_ANY_NUMERIC)) {
                            player.sendSystemMessage(Component.literal("SNBT должен содержать строковый id и числовой Count."));
                            return 0;
                        }
                        net.minecraft.world.item.ItemStack decoded = net.minecraft.world.item.ItemStack.of(stackTag);
                        var decodedItemId = ForgeRegistries.ITEMS.getKey(decoded.getItem());
                        if (decoded.isEmpty() || decoded.getCount() != 1 || decodedItemId == null
                                || !decodedItemId.toString().equals(itemSpec)) {
                            player.sendSystemMessage(Component.literal("SNBT должен описывать ровно один предмет с указанным ID."));
                            return 0;
                        }
                        // Persist the normalized 1.20.1 ItemStack serialization, including tag/components
                        // represented by the target Forge version, rather than the untrusted input text.
                        stackData = decoded.save(new net.minecraft.nbt.CompoundTag()).toString();
                    } catch (Exception malformedSnbt) {
                        player.sendSystemMessage(Component.literal("Некорректный SNBT предмета: " + malformedSnbt.getMessage()));
                        return 0;
                    }
                }
                var itemId = net.minecraft.resources.ResourceLocation.tryParse(itemSpec);
                var item = itemId == null ? null : ForgeRegistries.ITEMS.getValue(itemId);
                if (item == null || item == net.minecraft.world.item.Items.AIR) {
                    player.sendSystemMessage(Component.literal("Предмет не найден: " + itemSpec));
                    return 0;
                }
                equipment.put(slot, new dev.worldforge.people.CharacterInventory.Item(itemId.toString(), 1, stackData));
            }
        }
        var professionDefinition = cleanProfession.equals("none") ? null : PeopleMod.PROFESSIONS.get(cleanProfession);
        if (professionDefinition != null) {
            for (var requirement : professionDefinition.requiredSkills.entrySet()) {
                if (skills.getOrDefault(requirement.getKey(), 0) < requirement.getValue()) {
                    player.sendSystemMessage(Component.literal("Профессия требует навык " + requirement.getKey()
                            + " уровня " + requirement.getValue()));
                    return 0;
                }
            }
        }
        for (String abilityId : abilities) {
            var ability = dev.worldforge.people.CharacterAbilityCatalog.find(abilityId).orElse(null);
            if (ability == null) {
                player.sendSystemMessage(Component.literal("Способность отсутствует в каталоге: " + abilityId));
                return 0;
            }
            for (var requirement : ability.requiredAttributes().entrySet()) {
                int index = java.util.Arrays.asList(dev.worldforge.people.CharacterStats.ATTRS).indexOf(requirement.getKey());
                if (index < 0 || stats[index] < requirement.getValue()) {
                    player.sendSystemMessage(Component.literal("Не хватает характеристики " + requirement.getKey()
                            + " для способности " + abilityId));
                    return 0;
                }
            }
            for (var requirement : ability.requiredSkills().entrySet()) {
                if (skills.getOrDefault(requirement.getKey(), 0) < requirement.getValue()) {
                    player.sendSystemMessage(Component.literal("Не хватает навыка " + requirement.getKey()
                            + " для способности " + abilityId));
                    return 0;
                }
            }
        }
        Character rollbackCharacter = null;
        String rollbackName = null;
        java.util.Map<String, Object> rollbackProps = null;
        String rollbackAbilityProjection = null;
        String rollbackExternalAbilityProjection = null;
        String rollbackCulture = null;
        java.util.Set<String> rollbackTraits = null;
        int rollbackBirthYear = 0;
        boolean durableProfileCommitted = false;
        try (var lease = authority.acquireGlobal(globalId)) {
            if (lease == null || !lease.get().alive) {
                player.sendSystemMessage(Component.literal("Канонический Character недоступен."));
                return 0;
            }
            Character character = lease.get();
            // Complete every level-dependent validation before mutating the canonical object.
            for (String abilityId : abilities) {
                var ability = dev.worldforge.people.CharacterAbilityCatalog.find(abilityId).orElse(null);
                if (ability == null || ability.requiredLevel() > dev.worldforge.people.CharacterDevelopment.level(character)) {
                    player.sendSystemMessage(Component.literal("Способность недоступна на текущем уровне: " + abilityId));
                    return 0;
                }
            }
            // Keep an in-memory rollback image until the forced WAL receipt is confirmed.
            // Character props are replaced, not mutated in-place, by the profile setters below.
            String previousName = character.name;
            String previousCulture = character.culture;
            java.util.Set<String> previousTraits = new java.util.TreeSet<>(character.traits);
            int previousBirthYear = character.birthYear;
            java.util.Map<String, Object> previousProps = deepCopyProperties(character.props);
            String previousAbilityProjection = mob.getPersistentData().getString("wf_people_character_abilities");
            String previousExternalAbilityProjection = mob.getPersistentData().getString("wf_people_external_abilities");
            rollbackCharacter = character;
            rollbackName = previousName;
            rollbackCulture = previousCulture;
            rollbackTraits = previousTraits;
            rollbackBirthYear = previousBirthYear;
            rollbackProps = previousProps;
            rollbackAbilityProjection = previousAbilityProjection;
            rollbackExternalAbilityProjection = previousExternalAbilityProjection;
            character.name = cleanName;
            character.culture = cleanCulture.equalsIgnoreCase("none") ? "" : cleanCulture;
            character.traits.clear();
            character.traits.addAll(parsedTraits);
            character.birthYear = PeopleMod.YEAR - requestedAge;
            for (int i = 0; i < stats.length; i++)
                character.props.put("stat." + dev.worldforge.people.CharacterStats.ATTRS[i], stats[i]);
            for (var skill : dev.worldforge.people.CharacterStats.allSkills())
                dev.worldforge.people.PopulationSimulation.setSkillRank(character, skill.id(), skills.getOrDefault(skill.id(), 0));
            for (String old : new java.util.ArrayList<>(dev.worldforge.people.CharacterDevelopment.abilities(character)))
                dev.worldforge.people.CharacterDevelopment.forgetAbility(character, old);
            for (String id : abilities) dev.worldforge.people.CharacterDevelopment.learnAbility(character, id);
            var definition = cleanProfession.equals("none") ? null : PeopleMod.PROFESSIONS.get(cleanProfession);
            if (definition != null) {
                dev.worldforge.people.PopulationSimulation.assignProfession(character, cleanProfession, PeopleMod.YEAR);
            } else {
                character.props.put("population.profession", "");
                dev.worldforge.people.PopulationSimulation.removeDuty(character, dev.worldforge.people.PopulationSimulation.Duty.WORKER);
                dev.worldforge.people.PopulationSimulation.removeDuty(character, dev.worldforge.people.PopulationSimulation.Duty.SPECIALIST);
            }
            dev.worldforge.people.CharacterInventory.replaceSnapshot(character,
                    dev.worldforge.people.CharacterInventory.items(character), equipment);
            character.props.put("npc.role", cleanRole);
            character.props.put("npc.behavior_profile", cleanBehavior);
            character.props.put("npc.combat_stats", new java.util.TreeMap<>(combatStats));
            if (visualProfile.isBlank()) character.props.remove("visual.model_profile");
            else character.props.put("visual.model_profile", visualProfile);
            String serializedAnimationMappings = dev.worldforge.people.mc.client.NpcAnimationMapping.serializePlayback(animationMappings);
            if (serializedAnimationMappings.isBlank()) character.props.remove("visual.animation_mapping");
            else character.props.put("visual.animation_mapping", serializedAnimationMappings);
            String serializedMorphWeights = serializeMorphWeights(morphWeights);
            if (serializedMorphWeights.isBlank()) {
                character.props.remove("visual.morph_weights");
                character.props.remove("visual.morph_genome");
            } else {
                character.props.put("visual.morph_weights", serializedMorphWeights);
                // An explicit editor change is a deliberate phenotype override: make both
                // alleles equal so later children inherit the newly selected appearance.
                character.props.put("visual.morph_genome", serializeHomozygousMorphGenome(morphWeights));
            }
            CharacterRegistry.recordCharacterMutation(character);
            MobCharacterAttributes.apply(mob, character);
            String abilityProjection = String.join(",", abilities);
            mob.getPersistentData().putString("wf_people_character_abilities", abilityProjection);
            mob.getPersistentData().putString("wf_people_external_abilities", abilityProjection);
            if (!PeopleMod.persistCharacter(character, player.getServer())) {
                character.name = previousName;
                character.culture = previousCulture;
                character.traits.clear();
                character.traits.addAll(previousTraits);
                character.birthYear = previousBirthYear;
                character.props.clear();
                character.props.putAll(deepCopyProperties(previousProps));
                mob.getPersistentData().putString("wf_people_character_abilities", previousAbilityProjection);
                mob.getPersistentData().putString("wf_people_external_abilities", previousExternalAbilityProjection);
                CharacterRegistry.recordCharacterMutation(character);
                MobCharacterAttributes.apply(mob, character);
                player.sendSystemMessage(Component.literal("WAL не подтвердил профиль. Изменения отменены в памяти; повторите сохранение после восстановления хранилища."));
                return 0;
            }
            durableProfileCommitted = true;
            // Reconcile the existing external-mob control projection too: the event handler
            // updates the current squad role/profile or refreshes a standalone control lease.
            if (net.minecraftforge.fml.ModList.get().isLoaded("wf_troops")) {
                String squadId = mob.getPersistentData().getCompound("wf_army_member").getString("squad");
                ExternalMobAdoptedEvent profileChanged = new ExternalMobAdoptedEvent(
                        mob, player.getUUID().toString(), globalId, squadId, cleanRole, cleanBehavior);
                net.minecraftforge.common.MinecraftForge.EVENT_BUS.post(profileChanged);
                if (!profileChanged.handled() || !profileChanged.accepted())
                    System.getLogger(ModEntityNpcFactory.class.getName()).log(System.Logger.Level.WARNING,
                            "Canonical NPC profile saved, but wf_troops did not refresh role/control projection for {0}: {1}",
                            uuid, profileChanged.rejectionReason());
            }
            CharacterProfileNet.broadcast(mob,
                    dev.worldforge.people.CharacterProfileSnapshot.capture(uuid.toString(), character, mob));
        } catch (RuntimeException failure) {
            // Failures before the forced WAL receipt must restore both the canonical record
            // and its live Mob projection. Once WAL is durable, never roll memory back behind it.
            if (!durableProfileCommitted && rollbackCharacter != null && rollbackProps != null) {
                rollbackCharacter.name = rollbackName;
                rollbackCharacter.culture = rollbackCulture;
                rollbackCharacter.traits.clear();
                if (rollbackTraits != null) rollbackCharacter.traits.addAll(rollbackTraits);
                rollbackCharacter.birthYear = rollbackBirthYear;
                rollbackCharacter.props.clear();
                rollbackCharacter.props.putAll(deepCopyProperties(rollbackProps));
                mob.getPersistentData().putString("wf_people_character_abilities", rollbackAbilityProjection);
                mob.getPersistentData().putString("wf_people_external_abilities", rollbackExternalAbilityProjection);
                CharacterRegistry.recordCharacterMutation(rollbackCharacter);
                try {
                    MobCharacterAttributes.apply(mob, rollbackCharacter);
                } catch (RuntimeException projectionFailure) {
                    failure.addSuppressed(projectionFailure);
                }
            }
            player.sendSystemMessage(Component.literal("Не удалось обновить NPC: " + failure.getMessage()));
            return 0;
        }
        player.sendSystemMessage(Component.literal("Профиль NPC обновлён и сохранён. Сущность не пересоздавалась."));
        return 1;
    }

    /**
     * Splits equipment assignments on commas outside SNBT compounds and quoted strings.
     * SNBT itself commonly contains commas, so String.split(",") corrupts valid stacks.
     */

    private static java.util.Map<String, Float> parseMorphWeights(String raw) {
        java.util.Map<String, Float> result = new java.util.TreeMap<>();
        if (raw == null || raw.isBlank() || raw.equalsIgnoreCase("none")) return java.util.Map.of();
        if (raw.length() > 2048) throw new IllegalArgumentException("payload too long");
        for (String entry : raw.split(",", -1)) {
            String[] pair = entry.trim().split(":", -1);
            if (pair.length != 2 || !pair[0].trim().matches("[0-9]{1,3}"))
                throw new IllegalArgumentException("expected index:value");
            int index = Integer.parseInt(pair[0].trim());
            float value;
            try { value = Float.parseFloat(pair[1].trim()); }
            catch (NumberFormatException invalid) { throw new IllegalArgumentException("not a number"); }
            if (index >= 64 || !Float.isFinite(value) || value < -1.0F || value > 1.0F
                    || result.putIfAbsent(Integer.toString(index), value) != null)
                throw new IllegalArgumentException("index/value out of range or duplicate");
        }
        return java.util.Map.copyOf(result);
    }

    private static String serializeHomozygousMorphGenome(java.util.Map<String, Float> weights) {
        return weights.entrySet().stream().sorted(java.util.Map.Entry.comparingByKey())
                .map(entry -> entry.getKey() + ":" + Float.toString(entry.getValue())
                        + "/" + Float.toString(entry.getValue()))
                .collect(java.util.stream.Collectors.joining(","));
    }

    private static String serializeMorphWeights(java.util.Map<String, Float> weights) {
        return weights.entrySet().stream().sorted(java.util.Map.Entry.comparingByKey())
                .map(entry -> entry.getKey() + ":" + Float.toString(entry.getValue()))
                .collect(java.util.stream.Collectors.joining(","));
    }

    private static java.util.Map<String, Double> parseCombatStats(String raw, ServerPlayer player) {
        java.util.Map<String, Double> values = new java.util.TreeMap<>();
        if (raw == null || raw.isBlank() || raw.equalsIgnoreCase("none")) return values;
        java.util.Set<String> allowed = java.util.Set.of("max_health", "attack_damage", "armor",
                "armor_toughness", "knockback_resistance", "movement_speed", "follow_range",
                "mana_max", "mana_regen", "stamina_max", "stamina_regen");
        for (String token : raw.split(",", -1)) {
            String[] pair = token.trim().split(":", -1);
            String key = pair.length == 2 ? pair[0].trim().toLowerCase(java.util.Locale.ROOT) : "";
            if (!allowed.contains(key) || values.containsKey(key)) {
                player.sendSystemMessage(Component.literal("Неизвестный или повторяющийся боевой параметр: " + token));
                return null;
            }
            try {
                double value = Double.parseDouble(pair[1].trim());
                double max = key.equals("movement_speed") ? 2.0D : key.equals("knockback_resistance") ? 1.0D
                        : key.endsWith("_regen") ? 1000.0D : 100000.0D;
                if (!Double.isFinite(value) || value < 0.0D || value > max
                        || (key.equals("max_health") && value < 1.0D)) throw new NumberFormatException();
                values.put(key, value);
            } catch (NumberFormatException invalid) {
                player.sendSystemMessage(Component.literal("Некорректное значение " + key + ": " + pair[1]));
                return null;
            }
        }
        return java.util.Map.copyOf(values);
    }

    private static java.util.List<String> splitEquipmentEntries(String input) {
        if (input == null) throw new IllegalArgumentException("Missing equipment list");
        if (input.length() > 196_608) throw new IllegalArgumentException("Equipment list exceeds size limit");
        java.util.List<String> entries = new java.util.ArrayList<>();
        StringBuilder token = new StringBuilder();
        java.util.ArrayDeque<java.lang.Character> nesting = new java.util.ArrayDeque<>();
        boolean quoted = false;
        boolean escaped = false;
        for (int i = 0; i < input.length(); i++) {
            char ch = input.charAt(i);
            if (quoted) {
                token.append(ch);
                if (escaped) escaped = false;
                else if (ch == '\\') escaped = true;
                else if (ch == '"') quoted = false;
                continue;
            }
            if (ch == '"') {
                quoted = true;
                token.append(ch);
            } else if (ch == '{' || ch == '[') {
                nesting.push(ch);
                token.append(ch);
                if (nesting.size() > 512) throw new IllegalArgumentException("SNBT nesting is too deep");
            } else if (ch == '}' || ch == ']') {
                char expected = ch == '}' ? '{' : '[';
                if (nesting.isEmpty() || nesting.pop() != expected)
                    throw new IllegalArgumentException("Mismatched SNBT closing delimiter");
                token.append(ch);
            } else if (ch == ',' && nesting.isEmpty()) {
                if (!token.toString().isBlank()) entries.add(token.toString().trim());
                token.setLength(0);
            } else {
                token.append(ch);
            }
        }
        if (quoted || !nesting.isEmpty())
            throw new IllegalArgumentException("Unclosed quote or SNBT delimiter");
        if (!token.toString().isBlank()) entries.add(token.toString().trim());
        return entries;
    }

    /**
     * WAL rollback snapshot must not share nested mutable maps/lists with Character.props:
     * skill and inventory writers mutate those containers in place.
     */
    private static java.util.Map<String, Object> deepCopyProperties(java.util.Map<String, Object> source) {
        java.util.Map<String, Object> copy = new java.util.LinkedHashMap<>();
        source.forEach((key, value) -> copy.put(key, deepCopyProperty(value)));
        return copy;
    }

    private static Object deepCopyProperty(Object value) {
        if (value instanceof java.util.Map<?, ?> map) {
            java.util.Map<Object, Object> copy = new java.util.LinkedHashMap<>();
            map.forEach((key, nested) -> copy.put(key, deepCopyProperty(nested)));
            return copy;
        }
        if (value instanceof java.util.List<?> list) {
            java.util.List<Object> copy = new java.util.ArrayList<>(list.size());
            for (Object nested : list) copy.add(deepCopyProperty(nested));
            return copy;
        }
        if (value instanceof java.util.Set<?> set) {
            java.util.Set<Object> copy = new java.util.LinkedHashSet<>();
            for (Object nested : set) copy.add(deepCopyProperty(nested));
            return copy;
        }
        return value;
    }

    static int create(CommandSourceStack source, String requestedName, String requestedProfession,
                      String requestedGender, String requestedCulture, String requestedTraits,
                      int requestedAge, String requestedOrigin, String rawEntityType) {
        return create(source, requestedName, requestedProfession, requestedGender, requestedCulture,
                requestedTraits, requestedAge, requestedOrigin, rawEntityType, "", "general", "balanced");
    }

    static int create(CommandSourceStack source, String requestedName, String requestedProfession,
                      String requestedGender, String requestedCulture, String requestedTraits,
                      int requestedAge, String requestedOrigin, String rawEntityType,
                      String squadId, String requestedRole, String requestedProfile) {
        return create(source, requestedName, requestedProfession, requestedGender, requestedCulture,
                requestedTraits, requestedAge, requestedOrigin, rawEntityType, squadId, requestedRole,
                requestedProfile, "5,5,5,5,5", "");
    }

    static int create(CommandSourceStack source, String requestedName, String requestedProfession,
                      String requestedGender, String requestedCulture, String requestedTraits,
                      int requestedAge, String requestedOrigin, String rawEntityType,
                      String squadId, String requestedRole, String requestedProfile,
                      String rawAttributes, String rawAbilities) {
        return create(source, requestedName, requestedProfession, requestedGender, requestedCulture, requestedTraits,
                requestedAge, requestedOrigin, rawEntityType, squadId, requestedRole, requestedProfile,
                rawAttributes, rawAbilities, "", "");
    }

    static int create(CommandSourceStack source, String requestedName, String requestedProfession,
                      String requestedGender, String requestedCulture, String requestedTraits,
                      int requestedAge, String requestedOrigin, String rawEntityType,
                      String squadId, String requestedRole, String requestedProfile,
                      String rawAttributes, String rawAbilities, String rawSkills, String rawEquipment) {
        String equipment = rawEquipment == null ? "none" : rawEquipment;
        String combatStats = "none";
        int marker = equipment.lastIndexOf("|wfcombat|");
        if (marker >= 0) {
            combatStats = equipment.substring(marker + 10);
            equipment = equipment.substring(0, marker);
            if (equipment.isBlank()) equipment = "none";
        }
        return create(source, requestedName, requestedProfession, requestedGender, requestedCulture, requestedTraits,
                requestedAge, requestedOrigin, rawEntityType, squadId, requestedRole, requestedProfile,
                rawAttributes, rawAbilities, rawSkills, equipment, combatStats, null);
    }

    static int create(CommandSourceStack source, String requestedName, String requestedProfession,
                      String requestedGender, String requestedCulture, String requestedTraits,
                      int requestedAge, String requestedOrigin, String rawEntityType,
                      String squadId, String requestedRole, String requestedProfile,
                      String rawAttributes, String rawAbilities, String rawSkills, String rawEquipment,
                      BlockPos requestedSpawn) {
        return create(source, requestedName, requestedProfession, requestedGender, requestedCulture,
                requestedTraits, requestedAge, requestedOrigin, rawEntityType, squadId, requestedRole,
                requestedProfile, rawAttributes, rawAbilities, rawSkills, rawEquipment, "none", requestedSpawn);
    }

    static int create(CommandSourceStack source, String requestedName, String requestedProfession,
                      String requestedGender, String requestedCulture, String requestedTraits,
                      int requestedAge, String requestedOrigin, String rawEntityType,
                      String squadId, String requestedRole, String requestedProfile,
                      String rawAttributes, String rawAbilities, String rawSkills, String rawEquipment,
                      String rawCombatStats, BlockPos requestedSpawn) {
        ServerPlayer player;
        try { player = source.getPlayerOrException(); }
        catch (Exception unavailable) {
            source.sendFailure(Component.literal("Создание модового NPC доступно только игроку."));
            return 0;
        }
        boolean productionSpawn = requestedOrigin != null && requestedOrigin.startsWith("production:");
        if (!player.isCreative() && !productionSpawn) {
            source.sendFailure(Component.literal("Создание модовых NPC доступно в творческом режиме."));
            return 0;
        }
        String name = requestedName == null ? "" : requestedName.trim();
        if (name.isBlank() || name.length() > 64) {
            source.sendFailure(Component.literal("Имя должно содержать от 1 до 64 символов."));
            return 0;
        }
        var id = net.minecraft.resources.ResourceLocation.tryParse(rawEntityType);
        if (id == null) {
            source.sendFailure(Component.literal("Некорректный ID EntityType."));
            return 0;
        }
        var type = ForgeRegistries.ENTITY_TYPES.getValue(id);
        if (type == null) {
            source.sendFailure(Component.literal("EntityType не зарегистрирован: " + id));
            return 0;
        }
        var level = player.serverLevel();
        Entity created;
        try { created = type.create(level); }
        catch (RuntimeException failure) {
            source.sendFailure(Component.literal("Мод не смог создать выбранную сущность: "
                    + failure.getClass().getSimpleName()));
            return 0;
        }
        if (!(created instanceof Mob mob)) {
            if (created != null) created.discard();
            source.sendFailure(Component.literal("Выбранная сущность не является Mob с навигацией. Она доступна только как визуальная модель, но не как управляемый NPC."));
            return 0;
        }
        String profession = requestedProfession == null ? "none"
                : requestedProfession.trim().toLowerCase(java.util.Locale.ROOT);
        if (!profession.equals("none") && PeopleMod.PROFESSIONS.get(profession) == null) {
            mob.discard();
            source.sendFailure(Component.literal("Неизвестная профессия: " + profession));
            return 0;
        }
        String gender = requestedGender == null ? "m" : requestedGender.trim().toLowerCase(java.util.Locale.ROOT);
        String culture = requestedCulture == null ? "none" : requestedCulture.trim();
        String traits = requestedTraits == null ? "none" : requestedTraits.trim();
        String origin = requestedOrigin == null ? "mod_entity" : requestedOrigin.trim().toLowerCase(java.util.Locale.ROOT);
        if (!java.util.Set.of("m", "f", "x").contains(gender)
                || !culture.matches("[a-zA-Z0-9_.-]{1,48}")
                || !traits.matches("[a-zA-Z0-9_.,-]{1,256}")
                || !origin.matches("[a-z0-9_.:-]{1,80}")
                || requestedAge < 1 || requestedAge > 120) {
            mob.discard();
            source.sendFailure(Component.literal("Некорректные параметры пола, культуры, черт, происхождения или возраста."));
            return 0;
        }
        // Validate all deep-configuration input before allocating a canonical Character.
        // A malformed stat/ability must never leave an orphaned living record in the registry.
        final int[] parsedAttributes = new int[dev.worldforge.people.CharacterStats.ATTRS.length];
        String[] statValues = (rawAttributes == null ? "" : rawAttributes).split(",", -1);
        if (statValues.length != parsedAttributes.length) {
            mob.discard();
            source.sendFailure(Component.literal("Нужно указать пять характеристик через запятую."));
            return 0;
        }
        try {
            for (int i = 0; i < statValues.length; i++) {
                parsedAttributes[i] = Integer.parseInt(statValues[i].trim());
                if (parsedAttributes[i] < 0 || parsedAttributes[i] > 20) throw new NumberFormatException();
            }
        } catch (NumberFormatException invalid) {
            mob.discard();
            source.sendFailure(Component.literal("Характеристики должны быть целыми числами от 0 до 20."));
            return 0;
        }
        dev.worldforge.people.mc.ExternalAbilityBridge.discover();
        String abilityList = rawAbilities == null ? "" : rawAbilities.trim();
        final java.util.List<String> parsedAbilities = new java.util.ArrayList<>();
        if (!abilityList.isBlank() && !abilityList.equalsIgnoreCase("none")) {
            String[] selectedAbilities = abilityList.split(",", -1);
            if (selectedAbilities.length > 64) {
                mob.discard();
                source.sendFailure(Component.literal("Можно назначить не более 64 способностей."));
                return 0;
            }
            java.util.Set<String> uniqueAbilities = new java.util.HashSet<>();
            for (String rawAbility : selectedAbilities) {
                String ability = rawAbility.trim();
                if (!ability.matches("[A-Za-z0-9_./:-]{1,128}") || !uniqueAbilities.add(ability)) {
                    mob.discard();
                    source.sendFailure(Component.literal("Некорректный или повторяющийся ID способности."));
                    return 0;
                }
                parsedAbilities.add(ability);
            }
        }

        final java.util.Map<String, Double> parsedCombatStats = parseCombatStats(rawCombatStats, player);
        if (parsedCombatStats == null) { mob.discard(); return 0; }
        final java.util.Map<String, Integer> parsedSkills = new java.util.TreeMap<>();
        String skillsRaw = rawSkills == null ? "" : rawSkills.trim();
        if (!skillsRaw.isBlank() && !skillsRaw.equalsIgnoreCase("none")) {
            for (String pair : skillsRaw.split(",", -1)) {
                String[] parts = pair.trim().split(":", -1);
                if (parts.length != 2 || dev.worldforge.people.CharacterStats.skill(parts[0]) == null || parsedSkills.containsKey(parts[0])) {
                    mob.discard(); source.sendFailure(Component.literal("Навык должен иметь формат skill_id:0..20 и существовать в каталоге.")); return 0;
                }
                try { int rank = Integer.parseInt(parts[1]); if (rank < 0 || rank > dev.worldforge.people.PopulationSimulation.MAX_SKILL_RANK) throw new NumberFormatException(); parsedSkills.put(parts[0], rank); }
                catch (NumberFormatException invalid) { mob.discard(); source.sendFailure(Component.literal("Уровень навыка должен быть от 0 до 20.")); return 0; }
            }
            if (parsedSkills.size() > 64) { mob.discard(); source.sendFailure(Component.literal("Слишком много навыков в профиле.")); return 0; }
        }
        final java.util.Map<String, dev.worldforge.people.CharacterInventory.Item> parsedEquipment = new java.util.TreeMap<>();
        String equipmentRaw = rawEquipment == null ? "" : rawEquipment.trim();
        if (!equipmentRaw.isBlank() && !equipmentRaw.equalsIgnoreCase("none")) {
            for (String pair : equipmentRaw.split(",", -1)) {
                String[] parts = pair.trim().split("=", 2);
                if (parts.length != 2 || parsedEquipment.containsKey(parts[0])
                        || !java.util.Set.of("head", "chest", "legs", "feet", "mainhand", "offhand").contains(parts[0])) {
                    mob.discard(); source.sendFailure(Component.literal("Экипировка: slot=item_id; допустимы head/chest/legs/feet/mainhand/offhand.")); return 0;
                }
                var itemId = net.minecraft.resources.ResourceLocation.tryParse(parts[1]);
                var item = itemId == null ? null : ForgeRegistries.ITEMS.getValue(itemId);
                if (item == null) { mob.discard(); source.sendFailure(Component.literal("Предмет экипировки не найден: " + parts[1])); return 0; }
                parsedEquipment.put(parts[0], new dev.worldforge.people.CharacterInventory.Item(itemId.toString(), 1, ""));
            }
            if (parsedEquipment.size() > 6) { mob.discard(); source.sendFailure(Component.literal("Слишком много слотов экипировки.")); return 0; }
        }

        java.util.Map<String, Integer> effectiveSkills = new java.util.TreeMap<>();
        var professionDefinition = profession.equals("none") ? null : PeopleMod.PROFESSIONS.get(profession);
        if (professionDefinition != null) effectiveSkills.putAll(professionDefinition.requiredSkills);
        effectiveSkills.putAll(parsedSkills);
        for (String ability : parsedAbilities) {
            var definition = dev.worldforge.people.CharacterAbilityCatalog.find(ability).orElse(null);
            if (definition == null) { mob.discard(); source.sendFailure(Component.literal("Способность отсутствует в каталоге: " + ability)); return 0; }
            if (definition.requiredLevel() > 1) { mob.discard(); source.sendFailure(Component.literal("Способность требует уровень персонажа " + definition.requiredLevel() + ": " + ability)); return 0; }
            for (var requirement : definition.requiredAttributes().entrySet()) {
                int index = java.util.Arrays.asList(dev.worldforge.people.CharacterStats.ATTRS).indexOf(requirement.getKey());
                if (index < 0 || parsedAttributes[index] < requirement.getValue()) {
                    mob.discard(); source.sendFailure(Component.literal("Не хватает характеристики " + requirement.getKey() + " для способности " + ability)); return 0;
                }
            }
            for (var requirement : definition.requiredSkills().entrySet()) {
                if (effectiveSkills.getOrDefault(requirement.getKey(), 0) < requirement.getValue()) {
                    mob.discard(); source.sendFailure(Component.literal("Не хватает навыка " + requirement.getKey() + " для способности " + ability)); return 0;
                }
            }
        }

        CharacterRegistry registry = PeopleMod.registryFor(level);
        if (registry == null || !PeopleMod.playerRegistryAvailable()) {
            mob.discard();
            source.sendFailure(Component.literal("Реестр Character не готов; моб не создан."));
            return 0;
        }
        BlockPos originPos = requestedSpawn == null ? player.blockPosition() : requestedSpawn;
        int x = requestedSpawn == null
                ? originPos.getX() + (player.getDirection().getStepX() * 2) : originPos.getX();
        int z = requestedSpawn == null
                ? originPos.getZ() + (player.getDirection().getStepZ() * 2) : originPos.getZ();
        BlockPos sample = new BlockPos(x, level.getMinBuildHeight() + 1, z);
        if (level.getChunkSource().getChunkNow(sample.getX() >> 4, sample.getZ() >> 4) == null) {
            mob.discard();
            source.sendFailure(Component.literal("Чанк точки появления не загружен."));
            return 0;
        }
        int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
        if (y <= level.getMinBuildHeight() + 1 || y >= level.getMaxBuildHeight() - 2) {
            mob.discard();
            source.sendFailure(Component.literal("Не найдена безопасная точка появления."));
            return 0;
        }

        Character character = registry.create(name, "", "", gender, PeopleMod.YEAR);
        character.gender = gender;
        if (!culture.equalsIgnoreCase("none")) character.culture = culture;
        if (!traits.equalsIgnoreCase("none")) {
            for (String trait : traits.split(",")) if (!trait.isBlank()) character.traits.add(trait.trim());
        }
        character.birthYear = PeopleMod.YEAR - requestedAge;
        String owner = player.getUUID().toString();
        character.props.put("npc.owner_uuid", owner);
        character.props.put("npc.origin", origin);
        character.props.put("npc.entity_type", id.toString());
        character.props.put("npc.visual_source", "forge_entity_renderer");
        character.props.put("npc.control_profile", "worldforge");
        character.props.put("npc.combat_stats", new java.util.TreeMap<>(parsedCombatStats));
        character.props.put("population.command", "follow_command");
        if (!profession.equals("none")) {
            var definition = PeopleMod.PROFESSIONS.get(profession);
            for (var requirement : definition.requiredSkills.entrySet())
                dev.worldforge.people.PopulationSimulation.setSkillRank(character,
                        requirement.getKey(), requirement.getValue());
            dev.worldforge.people.PopulationSimulation.assignProfession(
                    character, PeopleMod.PROFESSIONS, profession, PeopleMod.YEAR);
        }
        // Deep NPC authoring: persist the five canonical stats and learned abilities
        // on the same Character record, without changing the source mob's native attributes.
        for (int i = 0; i < parsedAttributes.length; i++)
            character.props.put("stat." + dev.worldforge.people.CharacterStats.ATTRS[i], parsedAttributes[i]);
        for (Map.Entry<String, Integer> skill : parsedSkills.entrySet())
            dev.worldforge.people.PopulationSimulation.setSkillRank(character, skill.getKey(), skill.getValue());
        if (!parsedEquipment.isEmpty())
            dev.worldforge.people.CharacterInventory.replaceSnapshot(character,
                    dev.worldforge.people.CharacterInventory.items(character), parsedEquipment);
        for (String ability : parsedAbilities)
            dev.worldforge.people.CharacterDevelopment.learnAbility(character, ability);
        CharacterRegistry.recordCharacterMutation(character);

        mob.moveTo(x + 0.5D, y, z + 0.5D, player.getYRot(), 0.0F);
        mob.setPersistenceRequired();
        mob.getPersistentData().putString("wf_people_character", character.globalId);
        mob.getPersistentData().putString("wf_people_owner", owner);
        mob.getPersistentData().putString("wf_people_entity_type", id.toString());
        // Apply the canonical stat sheet to the original species through additive modifiers.
        // The source mod's base attributes, renderer and AI remain intact.
        MobCharacterAttributes.apply(mob, parsedAttributes);
        MobCharacterAttributes.applyEquipment(mob, character);
        MobCharacterAttributes.applyAbilities(mob, parsedAbilities);
        String abilityProjection = String.join(",", parsedAbilities);
        mob.getPersistentData().putString("wf_people_character_abilities", abilityProjection);
        mob.getPersistentData().putString("wf_people_external_abilities", abilityProjection);
        if (!registry.bindEntity(character.id, "npc", mob.getUUID().toString())) {
            character.alive = false;
            CharacterRegistry.recordCharacterMutation(character);
            PeopleMod.persistCharacter(character, source.getServer());
            mob.discard();
            source.sendFailure(Component.literal("Не удалось связать Character с модовым мобом."));
            return 0;
        }
        if (!level.addFreshEntity(mob)) {
            registry.unbindEntity(character.id, "npc", mob.getUUID().toString());
            character.alive = false;
            CharacterRegistry.recordCharacterMutation(character);
            PeopleMod.persistCharacter(character, source.getServer());
            mob.discard();
            source.sendFailure(Component.literal("Мир отклонил создание моба; запись Character отменена."));
            return 0;
        }
        if (!PeopleMod.persistCharacter(character, source.getServer())) {
            source.sendFailure(Component.literal("Моб создан, но сохранение Character не подтверждено. Не повторяйте создание до проверки журнала."));
            return 0;
        }
        // Optional wf-troops integration is event-driven: wf-people remains the sole
        // owner of Character identity and does not link against the military addon.
        String safeSquad = squadId == null || squadId.equalsIgnoreCase("none") ? "" : squadId.trim();
        String safeRole = requestedRole == null ? "general" : requestedRole.trim().toLowerCase(java.util.Locale.ROOT);
        String safeProfile = requestedProfile == null ? "balanced" : requestedProfile.trim().toLowerCase(java.util.Locale.ROOT);
        if (!safeSquad.isEmpty() && (!safeSquad.matches("[a-zA-Z0-9_.:-]{1,48}")
                || !safeRole.matches("[a-z0-9_.-]{1,32}")
                || !java.util.Set.of("balanced", "aggressive", "defensive", "passive").contains(safeProfile))) {
            registry.unbindEntity(character.id, "npc", mob.getUUID().toString());
            character.alive = false;
            CharacterRegistry.recordCharacterMutation(character);
            PeopleMod.persistCharacter(character, source.getServer());
            mob.discard();
            source.sendFailure(Component.literal("Некорректный отряд, роль или профиль управления."));
            return 0;
        }
        // Keep role and behavior on the canonical Character, not only entity NBT.
        character.props.put("npc.role", safeRole);
        character.props.put("npc.behavior_profile", safeProfile);
        CharacterRegistry.recordCharacterMutation(character);
        if (!PeopleMod.persistCharacter(character, source.getServer())) {
            registry.unbindEntity(character.id, "npc", mob.getUUID().toString());
            character.alive = false;
            CharacterRegistry.recordCharacterMutation(character);
            PeopleMod.persistCharacter(character, source.getServer());
            mob.discard();
            source.sendFailure(Component.literal("Профиль роли не подтверждён сохранением Character."));
            return 0;
        }
        ExternalMobAdoptedEvent adoption = new ExternalMobAdoptedEvent(
                mob, owner, character.globalId, safeSquad, safeRole, safeProfile);
        net.minecraftforge.common.MinecraftForge.EVENT_BUS.post(adoption);
        if (net.minecraftforge.fml.ModList.get().isLoaded("wf_troops")
                && (!adoption.handled() || !adoption.accepted())) {
            registry.unbindEntity(character.id, "npc", mob.getUUID().toString());
            character.alive = false;
            CharacterRegistry.recordCharacterMutation(character);
            PeopleMod.persistCharacter(character, source.getServer());
            mob.discard();
            source.sendFailure(Component.literal(adoption.rejectionReason().isBlank()
                    ? "Мод отрядов не подтвердил включение NPC. Создание отменено."
                    : adoption.rejectionReason() + " Создание отменено."));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("Создан модовый NPC " + id
                + " · Character " + character.globalId
                + " · профессия " + profession
                + (safeSquad.isEmpty() ? "" : " · отряд " + safeSquad + " · роль " + safeRole)
                + " · исходная модель и AI сущности сохранены."), true);
        return 1;
    }
}
