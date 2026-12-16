package dev.worldforge.people.mc;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import dev.worldforge.mod.EditorManager;
import dev.worldforge.mod.MapData;
import dev.worldforge.mod.TitleData;
import dev.worldforge.people.Character;
import dev.worldforge.people.CharacterRegistry;
import dev.worldforge.people.CharacterAccessService;
import dev.worldforge.people.Courts;
import dev.worldforge.people.Role;
import dev.worldforge.people.Succession;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;

/** /wfpeople court <государство> | org | who | kill <id> (права 2). */
final class PeopleCommands {
    private PeopleCommands() {}

    static void register(CommandDispatcher<CommandSourceStack> d) {
        d.register(Commands.literal("wfpeople")
                .then(Commands.literal("spawn")
                        .then(Commands.argument("name", StringArgumentType.string())
                                .executes(c -> spawnOwned(c.getSource(),
                                        StringArgumentType.getString(c, "name"), 4))
                                .then(Commands.argument("count", IntegerArgumentType.integer(1, 1000))
                                        .executes(c -> spawnOwned(c.getSource(),
                                                StringArgumentType.getString(c, "name"),
                                                IntegerArgumentType.getInteger(c, "count"))))))
                .then(Commands.literal("create")
                        .then(Commands.argument("name", StringArgumentType.string())
                                .then(Commands.argument("profession", StringArgumentType.word())
                                        .executes(c -> spawnOwned(c.getSource(),
                                                StringArgumentType.getString(c, "name"), 1,
                                                StringArgumentType.getString(c, "profession")))
                                        .then(Commands.argument("count", IntegerArgumentType.integer(1, 100))
                                                .executes(c -> spawnOwned(c.getSource(),
                                                        StringArgumentType.getString(c, "name"),
                                                        IntegerArgumentType.getInteger(c, "count"),
                                                        StringArgumentType.getString(c, "profession")))
                                                .then(Commands.argument("gender", StringArgumentType.word())
                                                        .then(Commands.argument("culture", StringArgumentType.word())
                                                                .then(Commands.argument("traits", StringArgumentType.word())
                                                                        .then(Commands.argument("age", IntegerArgumentType.integer(1, 120))
                                                                                .then(Commands.argument("origin", StringArgumentType.word())
                                                                                        .executes(c -> spawnOwned(c.getSource(),
                                                                                                StringArgumentType.getString(c, "name"),
                                                                                                IntegerArgumentType.getInteger(c, "count"),
                                                                                                StringArgumentType.getString(c, "profession"),
                                                                                                StringArgumentType.getString(c, "gender"),
                                                                                                StringArgumentType.getString(c, "culture"),
                                                                                                StringArgumentType.getString(c, "traits"),
                                                                                                IntegerArgumentType.getInteger(c, "age"),
                                                                                                StringArgumentType.getString(c, "origin"))))))))))))
                .then(Commands.literal("createvisual")
                        .then(Commands.argument("name", StringArgumentType.string())
                                .then(Commands.argument("profession", StringArgumentType.word())
                                        .then(Commands.argument("gender", StringArgumentType.word())
                                                .then(Commands.argument("culture", StringArgumentType.word())
                                                        .then(Commands.argument("traits", StringArgumentType.word())
                                                                .then(Commands.argument("age", IntegerArgumentType.integer(1, 120))
                                                                        .then(Commands.argument("origin", StringArgumentType.word())
                                                                                .then(Commands.argument("profile", StringArgumentType.word())
                                                                                        .executes(c -> spawnOwned(c.getSource(),
                                                                                                StringArgumentType.getString(c, "name"), 1,
                                                                                                StringArgumentType.getString(c, "profession"),
                                                                                                StringArgumentType.getString(c, "gender"),
                                                                                                StringArgumentType.getString(c, "culture"),
                                                                                                StringArgumentType.getString(c, "traits"),
                                                                                                IntegerArgumentType.getInteger(c, "age"),
                                                                                                StringArgumentType.getString(c, "origin"),
                                                                                                StringArgumentType.getString(c, "profile"))))))))))))
                .then(Commands.literal("createentity")
                        .then(Commands.argument("name", StringArgumentType.string())
                                .then(Commands.argument("profession", StringArgumentType.word())
                                        .then(Commands.argument("gender", StringArgumentType.word())
                                                .then(Commands.argument("culture", StringArgumentType.word())
                                                        .then(Commands.argument("traits", StringArgumentType.word())
                                                                .then(Commands.argument("age", IntegerArgumentType.integer(1, 120))
                                                                        .then(Commands.argument("origin", StringArgumentType.word())
                                                                                .then(Commands.argument("entity_type", StringArgumentType.word())
                                                                                        .executes(c -> ModEntityNpcFactory.create(
                                                                                                c.getSource(),
                                                                                                StringArgumentType.getString(c, "name"),
                                                                                                StringArgumentType.getString(c, "profession"),
                                                                                                StringArgumentType.getString(c, "gender"),
                                                                                                StringArgumentType.getString(c, "culture"),
                                                                                                StringArgumentType.getString(c, "traits"),
                                                                                                IntegerArgumentType.getInteger(c, "age"),
                                                                                                StringArgumentType.getString(c, "origin"),
                                                                                                StringArgumentType.getString(c, "entity_type")))
                                                                                        .then(Commands.argument("squad", StringArgumentType.word())
                                                                                                .then(Commands.argument("role", StringArgumentType.word())
                                                                                                        .then(Commands.argument("profile", StringArgumentType.word())
                                                                                                                .executes(c -> ModEntityNpcFactory.create(
                                                                                                                        c.getSource(),
                                                                                                                        StringArgumentType.getString(c, "name"),
                                                                                                                        StringArgumentType.getString(c, "profession"),
                                                                                                                        StringArgumentType.getString(c, "gender"),
                                                                                                                        StringArgumentType.getString(c, "culture"),
                                                                                                                        StringArgumentType.getString(c, "traits"),
                                                                                                                        IntegerArgumentType.getInteger(c, "age"),
                                                                                                                        StringArgumentType.getString(c, "origin"),
                                                                                                                        StringArgumentType.getString(c, "entity_type"),
                                                                                                                        StringArgumentType.getString(c, "squad"),
                                                                                                                        StringArgumentType.getString(c, "role"),
                                                                                                                        StringArgumentType.getString(c, "profile")))
                                                                                                        .then(Commands.argument("attributes", StringArgumentType.word())
                                                                                                                .then(Commands.argument("abilities", StringArgumentType.word())
                                                                                                                        .executes(c -> ModEntityNpcFactory.create(
                                                                                                                                c.getSource(),
                                                                                                                                StringArgumentType.getString(c, "name"),
                                                                                                                                StringArgumentType.getString(c, "profession"),
                                                                                                                                StringArgumentType.getString(c, "gender"),
                                                                                                                                StringArgumentType.getString(c, "culture"),
                                                                                                                                StringArgumentType.getString(c, "traits"),
                                                                                                                                IntegerArgumentType.getInteger(c, "age"),
                                                                                                                                StringArgumentType.getString(c, "origin"),
                                                                                                                                StringArgumentType.getString(c, "entity_type"),
                                                                                                                                StringArgumentType.getString(c, "squad"),
                                                                                                                                StringArgumentType.getString(c, "role"),
                                                                                                                                StringArgumentType.getString(c, "profile"),
                                                                                                                                StringArgumentType.getString(c, "attributes"),
                                                                                                                                StringArgumentType.getString(c, "abilities")))
                                                                                                                .then(Commands.argument("skills", StringArgumentType.word())
                                                                                                                        .then(Commands.argument("equipment", StringArgumentType.word())
                                                                                                                                .executes(c -> ModEntityNpcFactory.create(
                                                                                                                                        c.getSource(),
                                                                                                                                        StringArgumentType.getString(c, "name"),
                                                                                                                                        StringArgumentType.getString(c, "profession"),
                                                                                                                                        StringArgumentType.getString(c, "gender"),
                                                                                                                                        StringArgumentType.getString(c, "culture"),
                                                                                                                                        StringArgumentType.getString(c, "traits"),
                                                                                                                                        IntegerArgumentType.getInteger(c, "age"),
                                                                                                                                        StringArgumentType.getString(c, "origin"),
                                                                                                                                        StringArgumentType.getString(c, "entity_type"),
                                                                                                                                        StringArgumentType.getString(c, "squad"),
                                                                                                                                        StringArgumentType.getString(c, "role"),
                                                                                                                                        StringArgumentType.getString(c, "profile"),
                                                                                                                                        StringArgumentType.getString(c, "attributes"),
                                                                                                                                        StringArgumentType.getString(c, "abilities"),
                                                                                                                                        StringArgumentType.getString(c, "skills"),
                                                                                                                                        StringArgumentType.getString(c, "equipment") + "|wfcombat|none")))))))))))))))))))
                .then(Commands.literal("template")
                        .then(Commands.literal("save")
                                .then(Commands.argument("id", StringArgumentType.word())
                                        .then(Commands.argument("entity_type", StringArgumentType.word())
                                                .then(Commands.argument("profession", StringArgumentType.word())
                                                        .then(Commands.argument("role", StringArgumentType.word())
                                                                .then(Commands.argument("profile", StringArgumentType.word())
                                                                        .then(Commands.argument("attributes", StringArgumentType.word())
                                                                                .then(Commands.argument("abilities", StringArgumentType.word())
                                                                                        .then(Commands.argument("skills", StringArgumentType.word())
                                                                                                .then(Commands.argument("equipment", StringArgumentType.word())
                                                                                                        .executes(c -> saveNpcTemplate(c.getSource(),
                                                                                                                StringArgumentType.getString(c, "id"),
                                                                                                                StringArgumentType.getString(c, "entity_type"),
                                                                                                                StringArgumentType.getString(c, "profession"),
                                                                                                                StringArgumentType.getString(c, "role"),
                                                                                                                StringArgumentType.getString(c, "profile"),
                                                                                                                StringArgumentType.getString(c, "attributes"),
                                                                                                                StringArgumentType.getString(c, "abilities"),
                                                                                                                StringArgumentType.getString(c, "skills"),
                                                                                                                StringArgumentType.getString(c, "equipment") + "|wfcombat|none")))))))))))))
                        .then(Commands.literal("list").executes(c -> listNpcTemplates(c.getSource())))
                        .then(Commands.literal("delete").then(Commands.argument("id", StringArgumentType.word())
                                .executes(c -> deleteNpcTemplate(c.getSource(), StringArgumentType.getString(c, "id"))))))
                .then(Commands.literal("createfromtemplate")
                        .then(Commands.argument("name", StringArgumentType.string())
                                .then(Commands.argument("id", StringArgumentType.word())
                                        .executes(c -> createFromTemplate(c.getSource(),
                                                StringArgumentType.getString(c, "name"), StringArgumentType.getString(c, "id"), "none"))
                                        .then(Commands.argument("squad", StringArgumentType.word())
                                                .executes(c -> createFromTemplate(c.getSource(),
                                                        StringArgumentType.getString(c, "name"), StringArgumentType.getString(c, "id"),
                                                        StringArgumentType.getString(c, "squad")))))))
                .then(Commands.literal("edit")
                        .executes(c -> openLookedAtNpc(c.getSource())))
                .then(Commands.literal("professions").executes(c -> listProfessions(c.getSource())))
                .then(Commands.literal("court").requires(s -> s.hasPermission(2)).then(Commands.argument("realm", StringArgumentType.greedyString()).executes(c -> court(c.getSource(), StringArgumentType.getString(c, "realm")))))
                .then(Commands.literal("org").requires(s -> s.hasPermission(2)).then(Commands.argument("id", StringArgumentType.word()).then(Commands.argument("org", StringArgumentType.word()).executes(c -> setOrg(c.getSource(), StringArgumentType.getString(c, "id"), StringArgumentType.getString(c, "org"))))))
                .then(Commands.literal("who").requires(s -> s.hasPermission(2)).executes(c -> who(c.getSource())))
                .then(Commands.literal("kill").requires(s -> s.hasPermission(2)).then(Commands.argument("id", StringArgumentType.word()).executes(c -> kill(c.getSource(), StringArgumentType.getString(c, "id"))))));
    }


    /** Opens the canonical editor for the original Mob under the player's crosshair. */
    private static int openLookedAtNpc(CommandSourceStack source) throws CommandSyntaxException {
        ServerPlayer player = source.getPlayerOrException();
        var level = player.serverLevel();
        Vec3 eye = player.getEyePosition();
        Vec3 direction = player.getLookAngle().normalize();
        net.minecraft.world.entity.Mob selected = null;
        double bestAlong = 6.0D;
        for (net.minecraft.world.entity.Mob mob : level.getEntitiesOfClass(
                net.minecraft.world.entity.Mob.class, player.getBoundingBox().inflate(6.0D),
                candidate -> candidate.isAlive()
                        && !candidate.getPersistentData().getString("wf_people_character").isBlank())) {
            Vec3 delta = mob.getBoundingBox().getCenter().subtract(eye);
            double along = delta.dot(direction);
            if (along < 0.0D || along > 6.0D || along >= bestAlong) continue;
            double perpendicular = delta.subtract(direction.scale(along)).lengthSqr();
            if (perpendicular > 0.65D * 0.65D) continue;
            String globalId = mob.getPersistentData().getString("wf_people_character");
            String owner = mob.getPersistentData().getString("wf_people_owner");
            if (!owner.equals(player.getUUID().toString())) continue;
            CharacterRegistry registry = PeopleMod.authority().registryForGlobal(globalId);
            if (registry == null || !registry.entityBindingUuidsForGlobal(globalId)
                    .values().contains(mob.getUUID().toString())) continue;
            bestAlong = along;
            selected = mob;
        }
        if (selected == null) {
            source.sendFailure(Component.literal("Наведитесь на своего управляемого NPC в пределах 6 блоков."));
            return 0;
        }
        net.minecraft.world.entity.Mob selectedMob = selected;
        CharacterProfileNet.openNpcEditor(player, selectedMob.getUUID());
        source.sendSuccess(() -> Component.literal("Открываю профиль NPC " + selectedMob.getUUID()), false);
        return 1;
    }

    private static int saveNpcTemplate(CommandSourceStack source, String id, String entityType,
                                        String profession, String role, String profile, String attributes,
                                        String abilities, String skills, String equipmentWithCombat) {
        String equipment = equipmentWithCombat == null ? "none" : equipmentWithCombat;
        String combatStats = "none";
        int marker = equipment.lastIndexOf("|wfcombat|");
        if (marker >= 0) {
            combatStats = equipment.substring(marker + 10);
            equipment = equipment.substring(0, marker);
            if (equipment.isBlank()) equipment = "none";
        }
        try {
            ServerPlayer player = source.getPlayerOrException();
            if (!player.isCreative()) { source.sendFailure(Component.literal("Сохранять шаблоны может только игрок в Creative.")); return 0; }
            var entityId = net.minecraft.resources.ResourceLocation.tryParse(entityType);
            if (entityId == null || net.minecraftforge.registries.ForgeRegistries.ENTITY_TYPES.getValue(entityId) == null) {
                source.sendFailure(Component.literal("Неизвестный EntityType: " + entityType)); return 0;
            }
            if (!profession.equals("none") && PeopleMod.PROFESSIONS.get(profession) == null) {
                source.sendFailure(Component.literal("Неизвестная профессия: " + profession)); return 0;
            }
            if (!role.matches("[a-z0-9_.-]{1,32}") || !java.util.Set.of("balanced", "aggressive", "defensive", "passive").contains(profile)) {
                source.sendFailure(Component.literal("Некорректная роль или профиль поведения.")); return 0;
            }
            java.util.Map<String, Object> payload = new java.util.LinkedHashMap<>();
            payload.put("entity_type", entityId.toString()); payload.put("profession", profession);
            payload.put("role", role); payload.put("profile", profile); payload.put("attributes", attributes);
            payload.put("abilities", abilities); payload.put("skills", skills); payload.put("equipment", equipment);
            payload.put("combat_stats", combatStats);
            NpcTemplateStore.save(source.getServer(), id, payload);
            source.sendSuccess(() -> Component.literal("Шаблон NPC сохранён: " + id), true);
            return 1;
        } catch (Exception failure) { source.sendFailure(Component.literal("Не удалось сохранить шаблон: " + failure.getMessage())); return 0; }
    }

    private static int listNpcTemplates(CommandSourceStack source) {
        var ids = NpcTemplateStore.ids(source.getServer());
        source.sendSuccess(() -> Component.literal(ids.isEmpty() ? "Шаблонов NPC пока нет." : "Шаблоны NPC: " + String.join(", ", ids)), false);
        return ids.size();
    }

    private static int deleteNpcTemplate(CommandSourceStack source, String id) {
        boolean deleted = NpcTemplateStore.delete(source.getServer(), id);
        if (deleted) source.sendSuccess(() -> Component.literal("Шаблон удалён: " + id), true);
        else source.sendFailure(Component.literal("Шаблон не найден: " + id));
        return deleted ? 1 : 0;
    }

    private static int createFromTemplate(CommandSourceStack source, String name, String id, String squad) {
        java.util.Map<String, Object> template = NpcTemplateStore.get(source.getServer(), id);
        if (template.isEmpty()) { source.sendFailure(Component.literal("Шаблон не найден: " + id)); return 0; }
        return ModEntityNpcFactory.create(source, name,
                String.valueOf(template.getOrDefault("profession", "none")), "m", "none", "none", 25,
                "template:" + id, String.valueOf(template.get("entity_type")), squad,
                String.valueOf(template.getOrDefault("role", "general")),
                String.valueOf(template.getOrDefault("profile", "balanced")),
                String.valueOf(template.getOrDefault("attributes", "5,5,5,5,5")),
                String.valueOf(template.getOrDefault("abilities", "none")),
                String.valueOf(template.getOrDefault("skills", "none")),
                String.valueOf(template.getOrDefault("equipment", "none")),
                String.valueOf(template.getOrDefault("combat_stats", "none")), null);
    }

    /**
     * Creative NPC authoring: creates canonical Characters and their physical WFNpc bodies.
     * No political title, settlement or pre-existing village is required. The same Character
     * registry/WAL and body binding path is used as for generated people.
     */
    private static int spawnOwned(CommandSourceStack source,String requestedName,int count) throws CommandSyntaxException {
        return spawnOwned(source, requestedName, count, "none");
    }

    /** Creates a canonical wf_people Character with the requested mod-defined profession and permanent player ownership. */
    private static int spawnOwned(CommandSourceStack source,String requestedName,int count,String requestedProfession) throws CommandSyntaxException {
        return spawnOwned(source, requestedName, count, requestedProfession, "m", "none", "none");
    }

    /** Creates a fully configured canonical Character and its owned physical body. */
    private static int spawnOwned(CommandSourceStack source, String requestedName, int count,
                                  String requestedProfession, String requestedGender,
                                  String requestedCulture, String requestedTraits) throws CommandSyntaxException {
        return spawnOwned(source, requestedName, count, requestedProfession, requestedGender,
                requestedCulture, requestedTraits, 25, "creative_spawn");
    }

    private static int spawnOwned(CommandSourceStack source, String requestedName, int count,
                                  String requestedProfession, String requestedGender,
                                  String requestedCulture, String requestedTraits,
                                  int requestedAge, String requestedOrigin) throws CommandSyntaxException {
        return spawnOwned(source, requestedName, count, requestedProfession, requestedGender,
                requestedCulture, requestedTraits, requestedAge, requestedOrigin, "");
    }

    private static int spawnOwned(CommandSourceStack source, String requestedName, int count,
                                  String requestedProfession, String requestedGender,
                                  String requestedCulture, String requestedTraits,
                                  int requestedAge, String requestedOrigin,
                                  String requestedProfile) throws CommandSyntaxException {
        ServerPlayer player=source.getPlayerOrException();
        if(!player.isCreative()){
            source.sendFailure(Component.literal("Создание произвольных NPC доступно в творческом режиме."));
            return 0;
        }
        String baseName=requestedName==null?"":requestedName.trim();
        if(baseName.isBlank()||baseName.length()>64){
            source.sendFailure(Component.literal("Имя NPC должно содержать от 1 до 64 символов."));
            return 0;
        }
        var level=player.serverLevel();
        CharacterRegistry registry=PeopleMod.registryFor(level);
        if(registry==null||!PeopleMod.playerRegistryAvailable()){
            source.sendFailure(Component.literal("Реестр персонажей этого измерения не готов; NPC не создавались."));
            return 0;
        }
        List<WFNpc> prepared=new ArrayList<>(count);
        List<Character> characters=new ArrayList<>(count);
        String owner=player.getUUID().toString();
        String profession = requestedProfession == null ? "none" : requestedProfession.trim().toLowerCase(java.util.Locale.ROOT);
        if (!profession.equals("none") && PeopleMod.PROFESSIONS.get(profession) == null) {
            source.sendFailure(Component.literal("Неизвестная профессия wf_people: " + profession
                    + ". Проверьте определения профессий из датапаков."));
            return 0;
        }
        String gender = requestedGender == null ? "m" : requestedGender.trim().toLowerCase(java.util.Locale.ROOT);
        String culture = requestedCulture == null ? "none" : requestedCulture.trim();
        String traits = requestedTraits == null ? "none" : requestedTraits.trim();
        String origin = requestedOrigin == null ? "creative_spawn" : requestedOrigin.trim().toLowerCase(java.util.Locale.ROOT);
        String visualProfile = requestedProfile == null ? "" : requestedProfile.trim().toLowerCase(java.util.Locale.ROOT);
        if (!visualProfile.isEmpty() && !visualProfile.matches("[a-z0-9_.-]{1,64}:[a-z0-9_./-]{1,192}")) {
            source.sendFailure(Component.literal("Некорректный ID визуального профиля модели."));
            return 0;
        }
        if (!java.util.Set.of("m", "f", "x").contains(gender)
                || !culture.matches("[a-zA-Z0-9_.-]{1,48}")
                || !traits.matches("[a-zA-Z0-9_.,-]{1,256}")
                || !origin.matches("[a-z0-9_.-]{1,48}")
                || requestedAge < 1 || requestedAge > 120) {
            source.sendFailure(Component.literal("Пол m/f/x; культура и происхождение — ID; возраст 1–120; черты — ID через запятую."));
            return 0;
        }
        for(int i=0;i<count;i++){
            int ring=i/12;
            double angle=(i%12)*Math.PI/6.0+ring*0.37;
            double radius=2.5+ring*2.0;
            int x=(int)Math.floor(player.getX()+Math.cos(angle)*radius);
            int z=(int)Math.floor(player.getZ()+Math.sin(angle)*radius);
            if(!isChunkLoaded(level, new BlockPos(x,level.getMinBuildHeight()+1,z))){
                for(WFNpc body:prepared)body.discard();
                source.sendFailure(Component.literal("Создание отменено: зона появления выходит за загруженные чанки."));
                return 0;
            }
            int y=level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,x,z);
            if(y<=level.getMinBuildHeight()+1||y>=level.getMaxBuildHeight()-2){
                for(WFNpc body:prepared)body.discard();
                source.sendFailure(Component.literal("Не найдена безопасная поверхность для NPC."));
                return 0;
            }
            String name=count==1?baseName:baseName+" "+(i+1);
            Character character=registry.create(name,"","","m",PeopleMod.YEAR);
            character.gender = gender;
            if (!culture.equalsIgnoreCase("none")) character.culture = culture;
            if (!traits.equalsIgnoreCase("none")) {
                for (String trait : traits.split(",")) {
                    String normalized = trait.trim();
                    if (!normalized.isEmpty()) character.traits.add(normalized);
                }
            }
            character.props.put("npc.owner_uuid",owner);
            character.props.put("npc.origin",origin);
            if (!visualProfile.isEmpty()) character.props.put("visual.model_profile", visualProfile);
            // A player-created command unit is an adult, canonical wf_people person.
            // Its skills/profession are stored on Character, not on a vanilla mob.
            character.birthYear = PeopleMod.YEAR - requestedAge;
            character.props.put("population.command", "follow_command");
            if (!profession.equals("none")) {
                var definition = PeopleMod.PROFESSIONS.get(profession);
                for (var requirement : definition.requiredSkills.entrySet())
                    dev.worldforge.people.PopulationSimulation.setSkillRank(character,
                            requirement.getKey(), requirement.getValue());
                dev.worldforge.people.PopulationSimulation.assignProfession(
                        character, PeopleMod.PROFESSIONS, profession, PeopleMod.YEAR);
            }
            CharacterRegistry.recordCharacterMutation(character);
            WFNpc body=PeopleMod.NPC.get().create(level);
            if(body==null){
                character.alive=false;
                PeopleMod.persistCharacter(character,source.getServer());
                for(WFNpc old:prepared)old.discard();
                source.sendFailure(Component.literal("Не удалось создать тело NPC; операция остановлена."));
                return 0;
            }
            body.moveTo(x+0.5,y,z+0.5,player.getYRot(),0);
            body.bind(character);
            body.setOwnerId(owner);
            body.setControllerId(owner);
            body.setPost(x,z);
            if(!registry.bindEntity(character.id,"npc",body.getUUID().toString())){
                body.discard();
                character.alive=false;
                PeopleMod.persistCharacter(character,source.getServer());
                for(WFNpc old:prepared)old.discard();
                source.sendFailure(Component.literal("Не удалось закрепить тело за Character; операция остановлена."));
                return 0;
            }
            characters.add(character);
            prepared.add(body);
        }
        int spawned=0;
        for(int i=0;i<prepared.size();i++){
            WFNpc body=prepared.get(i);
            Character character=characters.get(i);
            if(!level.addFreshEntity(body)){
                body.discard();
                registry.unbindEntity(character.id,"npc",body.getUUID().toString());
                character.alive=false;
                CharacterRegistry.recordCharacterMutation(character);
                for(int j=i+1;j<prepared.size();j++){
                    prepared.get(j).discard();
                    Character pending=characters.get(j);
                    registry.unbindEntity(pending.id,"npc",prepared.get(j).getUUID().toString());
                    pending.alive=false;
                    CharacterRegistry.recordCharacterMutation(pending);
                }
                for(int j=0;j<characters.size();j++)PeopleMod.persistCharacter(characters.get(j),source.getServer());
                source.sendFailure(Component.literal("Мир отклонил создание NPC; незаспавненные записи помечены недействующими."));
                return spawned;
            }
            spawned++;
        }
        boolean durable=true;
        for(Character character:characters)durable&=PeopleMod.persistCharacter(character,source.getServer());
        if(!durable){
            source.sendFailure(Component.literal("NPC появились, но WAL не подтвердил все записи. Не продолжайте массовое создание до проверки сохранения."));
            return spawned;
        }
        final int spawnedCount=spawned;
        source.sendSuccess(()->Component.literal("Создано NPC: "+spawnedCount+" · Character ID и тела связаны · владелец: "+player.getGameProfile().getName()),true);
        return spawnedCount;
    }

    /** Checks only an already-present FULL chunk; never requests chunk generation/loading. */
    private static boolean isChunkLoaded(net.minecraft.world.level.LevelReader level, BlockPos pos) {
        return level.getChunk(pos.getX() >> 4, pos.getZ() >> 4,
                net.minecraft.world.level.chunk.ChunkStatus.FULL, false) != null;
    }

    private static int listProfessions(CommandSourceStack source) {
        var definitions = PeopleMod.PROFESSIONS.all();
        if (definitions.isEmpty()) {
            source.sendFailure(Component.literal("Каталог профессий wf_people пуст. Проверьте загрузку JSON-определений датапаков."));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("Профессии wf_people (используйте ID в /wfpeople create):"), false);
        for (var profession : definitions) {
            source.sendSuccess(() -> Component.literal(profession.id + " — " + profession.name
                    + " [" + profession.category + "]"), false);
        }
        return definitions.size();
    }

    private static void say(CommandSourceStack s, String line) {
        s.sendSuccess(() -> Component.literal(line), false);
    }

    private static MapData map(CommandSourceStack s) {
        MapData m = EditorManager.dataFor(s.getLevel());
        if (m == null || m.titles == null) {
            s.sendFailure(Component.literal("В этом измерении нет политической карты"));
            return null;
        }
        return m;
    }

    private static int court(CommandSourceStack s, String q) {
        MapData m = map(s);
        if (m == null) return 0;
        CharacterRegistry reg = PeopleMod.registry(m);
        TitleData.Realm r = m.titles.findRealm(q);
        if (r == null) {
            s.sendFailure(Component.literal("Нет государства '" + q + "'"));
            return 0;
        }
        say(s, "Двор: " + r.name);
        int n = 0;
        for (Role role : PeopleMod.ROLES.all()) {
            if (!role.per.equals("realm")) continue;
            for (String holderId : reg.holderIds(role.id, Courts.realmPlace(r.id))) {
                try (CharacterAccessService.Lease holderLease = reg.acquire(holderId)) {
                    if (holderLease == null) continue;
                    Character c = holderLease.get();
                    n++;
                    String extra = "";
                    if (!c.spouse.isEmpty()) {
                        try (CharacterAccessService.Lease spouseLease = reg.acquire(c.spouse)) {
                            if (spouseLease != null) extra += ", супруг(а): " + PeopleMod.label(spouseLease.get());
                        }
                    }
                    if (!c.children.isEmpty()) extra += ", детей: " + c.children.size();
                    say(s, role.name + ": " + c.name + (c.house.isEmpty() ? "" : " " + c.house) + " [" + c.id + "], " + (PeopleMod.YEAR - c.birthYear) + " лет" + extra);
                }
            }
        }
        if (n == 0) say(s, "(пусто)");
        return n;
    }

    private static int who(CommandSourceStack s) throws CommandSyntaxException {
        MapData m = map(s);
        if (m == null) return 0;
        ServerPlayer p = s.getPlayerOrException();
        Vec3 eye = p.getEyePosition(), look = p.getLookAngle();
        WFNpc best = null;
        double bestScore = -1e9;
        for (WFNpc n : p.serverLevel().getEntitiesOfClass(WFNpc.class, p.getBoundingBox().inflate(32))) {
            Vec3 to = n.position().add(0, 1, 0).subtract(eye);
            double dist = to.length();
            double dot = dist < 1e-6 ? 1 : look.dot(to.scale(1 / dist));
            double score = (dot > 0.95 ? 1000 : 0) - dist;               // сначала тот, на кого смотрим, иначе ближайший
            if (score > bestScore) { bestScore = score; best = n; }
        }
        if (best == null) {
            s.sendFailure(Component.literal("Рядом нет людей (32 блока)"));
            return 0;
        }
        CharacterRegistry reg = PeopleMod.registry(m);
        try (CharacterAccessService.Lease characterLease = reg.acquire(best.characterId())) {
            if (characterLease == null) {
                s.sendFailure(Component.literal("Тело без персонажа (id '" + best.characterId() + "')"));
                return 0;
            }
            describe(s, m.titles, reg, characterLease.get());
            return 1;
        }
    }

    private static void describe(CommandSourceStack s, TitleData d, CharacterRegistry reg, Character c) {
        say(s, PeopleMod.label(c) + " [" + c.id + "]" + (c.alive ? "" : " (мёртв)"));
        say(s, "Пол: " + c.gender + ", возраст: " + (PeopleMod.YEAR - c.birthYear) + ", культура: " + c.culture + ", дом: " + (c.house.isEmpty() ? "-" : c.house));
        for (Character.Post po : c.posts) {
            Role r = PeopleMod.ROLES.get(po.role);
            say(s, "Должность: " + (r == null ? po.role : r.name) + " @ " + placeName(d, po.place));
        }
        if (!c.spouse.isEmpty()) {
            try (CharacterAccessService.Lease spouseLease = reg.acquire(c.spouse)) {
                if (spouseLease != null) say(s, "Супруг(а): " + PeopleMod.label(spouseLease.get()));
            }
        }
        if (!c.children.isEmpty()) say(s, "Детей: " + c.children.size());
        if (!c.traits.isEmpty()) say(s, "Черты: " + String.join(", ", c.traits));
    }

    private static String placeName(TitleData d, String place) {
        try {
            if (place.startsWith("realm:")) {
                TitleData.Realm r = d.realms.get(place.substring(6));
                if (r != null) return r.name;
            } else if (place.startsWith("title:")) {
                TitleData.Title t = d.get(Integer.parseInt(place.substring(6)));
                if (t != null) return t.name;
            }
        } catch (NumberFormatException ignored) { }
        return place;
    }

    private static int kill(CommandSourceStack s, String id) {
        return mutate(s, "people.character_death", id, "kill:" + id, () -> killDirect(s, id));
    }

    private static int killDirect(CommandSourceStack s, String id) {
        MapData m = map(s);
        if (m == null) return 0;
        CharacterRegistry reg = PeopleMod.registry(m);
        try (CharacterAccessService.Lease targetLease = reg.acquire(id)) {
            Character c = targetLease == null ? null : targetLease.get();
            if (c == null || !c.alive) {
                s.sendFailure(Component.literal(c == null ? "Нет персонажа " + id : c.name + " уже мёртв"));
                return 0;
            }
            String name = PeopleMod.label(c);
            List<Succession.Result> res;
            try {
                res = Succession.onDeath(reg, PeopleMod.ROLES, m.titles, EditorManager.editorFor(m), PeopleMod.NAMES, PeopleMod.seed(m), id, PeopleMod.YEAR, PeopleMod.LAW);
            } catch (RuntimeException ex) {
                s.sendFailure(Component.literal("Ошибка: " + ex.getMessage()));
                return 0;
            }
            say(s, name + " умер(ла)");
            List<String> heirs = new ArrayList<>();
            for (Succession.Result r : res) {
                heirs.add(r.heir.name + (r.heir.house.isEmpty() ? "" : " " + r.heir.house) + " [" + r.heir.id + "] -> " + placeName(m.titles, r.place) + (r.usurper ? " (узурпатор)" : ""));
            }
            for (String h : heirs) say(s, "Наследник: " + h);
            int refill = Courts.ensure(m.titles, EditorManager.editorFor(m), reg, PeopleMod.ROLES, PeopleMod.NAMES, PeopleMod.seed(m), PeopleMod.YEAR);
            if (refill > 0) say(s, "Освободившиеся должности заполнены: новых людей " + refill);
            return 1;
        }
    }

    /** /wfpeople org <id> <организация|none>: делает персонажа представителем организации (диалог wf_orders:master). */
    private static int mutate(CommandSourceStack source, String actionId, String target, String payload,
                               java.util.function.IntSupplier action) {
        String actor = source.getEntity() instanceof ServerPlayer player
                ? player.getUUID().toString() : source.getTextName();
        long minute = dev.worldforge.mod.api.WorldForgeApi.clock().worldMinute();
        String requestId = "people:" + java.util.UUID.nameUUIDFromBytes(
                (actor + ":" + source.getServer().getTickCount() + ":" + actionId + ":" + target + ":" + payload)
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var request = new dev.worldforge.mod.api.ActionExecutionService.Request(
                requestId, actionId, actor, target, List.of(payload), minute);
        try {
            var task = dev.worldforge.mod.api.WorldForgeApi.actionExecution().execute(request,
                    req -> source.hasPermission(2) ? null : "Недостаточно полномочий для изменения персонажа",
                    (req, attempt) -> action.getAsInt() == 1
                            ? dev.worldforge.mod.api.ActionResult.ok("Изменение персонажа выполнено")
                            : dev.worldforge.mod.api.ActionResult.fail("Изменение персонажа отклонено"),
                    null, minute, dev.worldforge.mod.WorldForgeMod.actionExecutionFile(source.getServer()));
            if (task.status() == dev.worldforge.mod.api.ActionExecutionService.Status.FAILED)
                source.sendFailure(Component.literal(task.message()));
            return task.status() == dev.worldforge.mod.api.ActionExecutionService.Status.SUCCEEDED ? 1 : 0;
        } catch (RuntimeException ex) {
            source.sendFailure(Component.literal("Не удалось выполнить изменение персонажа: " + ex.getMessage()));
            return 0;
        }
    }

    private static int setOrg(CommandSourceStack s, String id, String org) {
        return mutate(s, "people.assign_organization", id, "org:" + org, () -> setOrgDirect(s, id, org));
    }

    private static int setOrgDirect(CommandSourceStack s, String id, String org) {
        try (CharacterAccessService.Lease lease = PeopleMod.authority().acquireGlobal(id)) {
            if (lease == null) { s.sendFailure(Component.literal("Нет персонажа " + id)); return 0; }
            Character character = lease.get();
            if (org.equals("none")) character.props.remove("org");
            else character.props.put("org", org);
            CharacterRegistry.recordCharacterMutation(character);
            if (!PeopleMod.persistCharacter(character, s.getServer())) {
                s.sendFailure(Component.literal("Изменение не подтверждено WAL; повторите команду позже."));
                return 0;
            }
            String name = character.name;
            s.sendSuccess(() -> Component.literal(name + (org.equals("none")
                    ? ": больше не представитель" : ": представитель " + org)), true);
            return 1;
        }
    }
}
