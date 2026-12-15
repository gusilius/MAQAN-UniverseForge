package dev.worldforge.people.mc;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import dev.worldforge.people.Character;
import dev.worldforge.people.CharacterAccessService;
import dev.worldforge.people.CharacterDevelopment;
import dev.worldforge.people.CharacterInventory;
import dev.worldforge.people.PopulationSimulation;
import dev.worldforge.people.CharacterRegistry;
import dev.worldforge.people.CharacterStats;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Mob;

import java.util.Map;
import java.util.UUID;

/**
 * Server-authoritative edits for an existing canonical Character and its original Mob.
 * The commands intentionally edit the same Character record used by the dossier; they
 * never create a replacement NPC or swap the physical EntityType.
 */
final class CharacterProfileCommands {
    private CharacterProfileCommands() {}

    static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        var setStat = Commands.literal("setstat")
                .then(Commands.argument("character", StringArgumentType.word())
                        .then(Commands.argument("attribute", StringArgumentType.word())
                                .then(Commands.argument("value", IntegerArgumentType.integer(0, 20))
                                        .executes(context -> setStat(context.getSource(),
                                                StringArgumentType.getString(context, "character"),
                                                StringArgumentType.getString(context, "attribute"),
                                                IntegerArgumentType.getInteger(context, "value"))))));

        var ability = Commands.literal("ability")
                .then(Commands.argument("action", StringArgumentType.word())
                        .suggests((context, builder) -> {
                            builder.suggest("add");
                            builder.suggest("remove");
                            return builder.buildFuture();
                        })
                        .then(Commands.argument("character", StringArgumentType.word())
                                .then(Commands.argument("ability_id", StringArgumentType.word())
                                        .executes(context -> ability(context.getSource(),
                                                StringArgumentType.getString(context, "action"),
                                                StringArgumentType.getString(context, "character"),
                                                StringArgumentType.getString(context, "ability_id"))))));

        var visualProfile = Commands.literal("visualprofile")
                .then(Commands.argument("character", StringArgumentType.word())
                        .then(Commands.argument("profile", StringArgumentType.word())
                                .executes(context -> visualProfile(context.getSource(),
                                        StringArgumentType.getString(context, "character"),
                                        StringArgumentType.getString(context, "profile")))));

        var setSkill = Commands.literal("setskill")
                .then(Commands.argument("character", StringArgumentType.word())
                        .then(Commands.argument("skill", StringArgumentType.word())
                                .then(Commands.argument("rank", IntegerArgumentType.integer(0, PopulationSimulation.MAX_SKILL_RANK))
                                        .executes(context -> setSkill(context.getSource(),
                                                StringArgumentType.getString(context, "character"),
                                                StringArgumentType.getString(context, "skill"),
                                                IntegerArgumentType.getInteger(context, "rank"))))));

        var setProfession = Commands.literal("setprofession")
                .then(Commands.argument("character", StringArgumentType.word())
                        .then(Commands.argument("profession", StringArgumentType.word())
                                .executes(context -> setProfession(context.getSource(),
                                        StringArgumentType.getString(context, "character"),
                                        StringArgumentType.getString(context, "profession")))));

        var equip = Commands.literal("equip")
                .then(Commands.argument("character", StringArgumentType.word())
                        .then(Commands.argument("slot", StringArgumentType.word())
                                .then(Commands.argument("item", StringArgumentType.word())
                                        .executes(context -> equipment(context.getSource(),
                                                StringArgumentType.getString(context, "character"),
                                                StringArgumentType.getString(context, "slot"),
                                                StringArgumentType.getString(context, "item"), true)))));

        var unequip = Commands.literal("unequip")
                .then(Commands.argument("character", StringArgumentType.word())
                        .then(Commands.argument("slot", StringArgumentType.word())
                                .executes(context -> equipment(context.getSource(),
                                        StringArgumentType.getString(context, "character"),
                                        StringArgumentType.getString(context, "slot"), "", false))));

        dispatcher.register(Commands.literal("wfpeople")
                .requires(source -> source.hasPermission(2))
                .then(setStat)
                .then(ability)
                .then(visualProfile)
                .then(setSkill)
                .then(setProfession)
                .then(equip)
                .then(unequip));
    }

    private static int setSkill(CommandSourceStack source, String globalId, String skillId, int rank) {
        if (CharacterStats.skill(skillId) == null) {
            source.sendFailure(Component.literal("Неизвестный навык: " + skillId));
            return 0;
        }
        try (CharacterAccessService.Lease lease = PeopleMod.authority().acquireGlobal(globalId)) {
            if (lease == null) { source.sendFailure(Component.literal("Персонаж не найден: " + globalId)); return 0; }
            Character character = lease.get();
            PopulationSimulation.setSkillRank(character, skillId, rank);
            if (!persistAndApply(source, character)) return 0;
            source.sendSuccess(() -> Component.literal("Навык " + skillId + " установлен: " + rank + "/"
                    + PopulationSimulation.MAX_SKILL_RANK + " у " + character.name), false);
            return 1;
        }
    }

    private static int setProfession(CommandSourceStack source, String globalId, String professionId) {
        if (!professionId.matches("[A-Za-z0-9_.:-]{1,96}")) {
            source.sendFailure(Component.literal("Некорректный ID профессии.")); return 0;
        }
        try (CharacterAccessService.Lease lease = PeopleMod.authority().acquireGlobal(globalId)) {
            if (lease == null) { source.sendFailure(Component.literal("Персонаж не найден: " + globalId)); return 0; }
            Character character = lease.get();
            try {
                PopulationSimulation.assignProfession(character, PeopleMod.PROFESSIONS, professionId, PeopleMod.YEAR);
            } catch (RuntimeException invalid) {
                source.sendFailure(Component.literal("Профессию изменить не удалось: " + invalid.getMessage()));
                return 0;
            }
            if (!persistAndApply(source, character)) return 0;
            source.sendSuccess(() -> Component.literal("Профессия " + professionId + " назначена " + character.name), false);
            return 1;
        }
    }

    private static int equipment(CommandSourceStack source, String globalId, String slot, String itemId, boolean equip) {
        try (CharacterAccessService.Lease lease = PeopleMod.authority().acquireGlobal(globalId)) {
            if (lease == null) { source.sendFailure(Component.literal("Персонаж не найден: " + globalId)); return 0; }
            Character character = lease.get();
            boolean changed;
            try {
                changed = equip ? CharacterInventory.equip(character, slot, itemId)
                        : CharacterInventory.unequip(character, slot);
            } catch (RuntimeException invalid) {
                source.sendFailure(Component.literal("Экипировку изменить не удалось: " + invalid.getMessage()));
                return 0;
            }
            if (!changed) { source.sendFailure(Component.literal("Операция с экипировкой не выполнена: проверь слот и наличие предмета в инвентаре.")); return 0; }
            if (!persistAndApply(source, character)) return 0;
            source.sendSuccess(() -> Component.literal((equip ? "Экипирован слот " : "Снят предмет из слота ")
                    + slot + " у " + character.name), false);
            return 1;
        }
    }

    private static int setStat(CommandSourceStack source, String globalId, String attribute, int value) {
        if (!java.util.Arrays.asList(CharacterStats.ATTRS).contains(attribute)) {
            source.sendFailure(Component.literal("Неизвестная характеристика: " + attribute));
            return 0;
        }
        try (CharacterAccessService.Lease lease = PeopleMod.authority().acquireGlobal(globalId)) {
            if (lease == null) {
                source.sendFailure(Component.literal("Персонаж не найден: " + globalId));
                return 0;
            }
            Character character = lease.get();
            character.props.put("stat." + attribute, value);
            CharacterRegistry.recordCharacterMutation(character);
            if (!persistAndApply(source, character)) return 0;
            source.sendSuccess(() -> Component.literal("Характеристика " + attribute + " персонажа "
                    + character.name + " установлена: " + value + "/20"), false);
            return 1;
        }
    }

    private static int ability(CommandSourceStack source, String action, String globalId, String abilityId) {
        if (!abilityId.matches("[A-Za-z0-9_.:-]{1,96}")) {
            source.sendFailure(Component.literal("Некорректный ID способности."));
            return 0;
        }
        try (CharacterAccessService.Lease lease = PeopleMod.authority().acquireGlobal(globalId)) {
            if (lease == null) {
                source.sendFailure(Component.literal("Персонаж не найден: " + globalId));
                return 0;
            }
            Character character = lease.get();
            boolean changed;
            try {
                if ("add".equalsIgnoreCase(action)) {
                    var definition = dev.worldforge.people.CharacterAbilityCatalog.find(abilityId);
                    if (definition.isEmpty()) {
                        source.sendFailure(Component.literal("Способность не зарегистрирована: " + abilityId));
                        return 0;
                    }
                    if (!dev.worldforge.people.CharacterAbilityCatalog.canLearn(character, definition.get())) {
                        source.sendFailure(Component.literal("Не выполнены требования способности: " + definition.get().name()));
                        return 0;
                    }
                    changed = CharacterDevelopment.learnAbility(character, abilityId);
                } else if ("remove".equalsIgnoreCase(action)) {
                    changed = CharacterDevelopment.forgetAbility(character, abilityId);
                } else {
                    source.sendFailure(Component.literal("Действие должно быть add или remove."));
                    return 0;
                }
            } catch (IllegalArgumentException invalid) {
                source.sendFailure(Component.literal("Не удалось изменить способность: " + invalid.getMessage()));
                return 0;
            }
            if (!changed) {
                source.sendFailure(Component.literal("Способность уже имеет требуемое состояние: " + abilityId));
                return 0;
            }
            if (!persistAndApply(source, character)) return 0;
            source.sendSuccess(() -> Component.literal(("add".equalsIgnoreCase(action) ? "Добавлена" : "Удалена")
                    + " способность " + abilityId + " у " + character.name), false);
            return 1;
        }
    }

    private static int visualProfile(CommandSourceStack source, String globalId, String profile) {
        if (!profile.matches("[A-Za-z0-9_.:-]{1,96}")) {
            source.sendFailure(Component.literal("Некорректный ID визуального профиля."));
            return 0;
        }
        try (CharacterAccessService.Lease lease = PeopleMod.authority().acquireGlobal(globalId)) {
            if (lease == null) {
                source.sendFailure(Component.literal("Персонаж не найден: " + globalId));
                return 0;
            }
            Character character = lease.get();
            character.props.put("visual.model_profile", profile);
            CharacterRegistry.recordCharacterMutation(character);
            if (!PeopleMod.persistCharacter(character, source.getServer())) {
                source.sendFailure(Component.literal("Изменение модели не подтверждено сохранением Character."));
                return 0;
            }
            publishProfile(source, character);
            source.sendSuccess(() -> Component.literal("Визуальный профиль " + profile
                    + " назначен персонажу " + character.name + ". Физическая сущность не заменялась."), false);
            return 1;
        }
    }

    /** Publish one canonical projection to the editor and clients tracking every loaded physical binding. */
    private static void publishProfile(CommandSourceStack source, Character character) {
        CharacterRegistry registry = PeopleMod.authority().registryForGlobal(character.globalId);
        boolean sentToViewer = false;
        if (registry != null) {
            Map<String, String> bindings = registry.entityBindingUuidsForGlobal(character.globalId);
            for (String rawUuid : bindings.values()) {
                final UUID uuid;
                try { uuid = UUID.fromString(rawUuid); }
                catch (IllegalArgumentException malformed) { continue; }
                for (ServerLevel level : source.getServer().getAllLevels()) {
                    var entity = level.getEntity(uuid);
                    if (!(entity instanceof Mob mob)) continue;
                    // The canonical Character remains authoritative; update every loaded original body in place.
                    MobCharacterAttributes.apply(mob, character);
                    mob.getPersistentData().putString("wf_people_character_abilities",
                            String.join(",", CharacterDevelopment.abilities(character)));
                    dev.worldforge.people.CharacterProfileSnapshot snapshot =
                            dev.worldforge.people.CharacterProfileSnapshot.capture(mob.getUUID().toString(), character);
                    CharacterProfileNet.broadcast(mob, snapshot);
                    if (source.getEntity() instanceof net.minecraft.server.level.ServerPlayer viewer
                            && viewer.level() == mob.level() && viewer.distanceToSqr(mob) <= 64.0D) {
                        CharacterProfileNet.send(viewer, snapshot);
                        sentToViewer = true;
                    }
                }
            }
        }
        if (!sentToViewer && source.getEntity() instanceof net.minecraft.server.level.ServerPlayer viewer)
            CharacterProfileNet.send(viewer,
                    dev.worldforge.people.CharacterProfileSnapshot.capture("", character));
    }

    private static boolean persistAndApply(CommandSourceStack source, Character character) {
        if (!PeopleMod.persistCharacter(character, source.getServer())) {
            source.sendFailure(Component.literal("Изменение не подтверждено сохранением Character; физический моб не обновлён."));
            return false;
        }
        publishProfile(source, character);
        // Unloaded bodies restore from their canonical Character when they next join.
        // The canonical record is already persisted; no replacement Entity is created.
        return true;
    }
}
