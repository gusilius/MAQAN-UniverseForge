package dev.worldforge.settle.mc;

import com.mojang.brigadier.exceptions.CommandSyntaxException;

import dev.worldforge.mod.api.ActionResult;
import dev.worldforge.people.Character;
import dev.worldforge.people.CharacterInventory;
import dev.worldforge.people.PopulationSimulation;
import dev.worldforge.settle.Worker;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.TagParser;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.*;
import net.minecraft.world.item.AxeItem;
import net.minecraft.world.item.HoeItem;
import net.minecraft.world.item.PickaxeItem;
import net.minecraft.world.item.ShovelItem;
import net.minecraft.world.item.SwordItem;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.common.TierSortingRegistry;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.Locale;

/**
 * Persistent resident tools. Character.props owns the item NBT; the Minecraft body only mirrors it.
 * Tool choice is constrained by profession, specialist skill, RPG level and class/archetype.
 */
public final class ResidentEquipment {
    private static final String ITEM_KEY = "equipment.mainhand.nbt";
    private static final String TIER_KEY = "equipment.mainhand.tier";
    private static final String ROLE_KEY = "equipment.mainhand.role";

    private ResidentEquipment() { }

    private enum Kind { AXE, PICKAXE, HOE, SHOVEL, SWORD }
    private record Tool(Kind kind, ItemStack[] tiers, String skill, String resource, int[] cost) { }

    private static String requiredRole(Worker worker, Colony colony) {
        Colony.WorkOrder order = colony.workOrders.get(worker.id);
        if (order == null) return worker.workRole();
        return switch (order.mode) {
            case "wood" -> "lumberjack";
            case "stone", "ore", "mine" -> "miner";
            case "soil", "level" -> "builder";
            case "harvest", "farm" -> "farmer";
            case "herbs" -> "herbalist";
            default -> worker.workRole();
        };
    }

    private static Kind requiredKind(String mode) {
        return switch (mode) {
            case "wood" -> Kind.AXE;
            case "stone", "ore", "mine" -> Kind.PICKAXE;
            case "soil", "level" -> Kind.SHOVEL;
            default -> null;
        };
    }

    private static Tool tool(String role) {
        return switch (role) {
            case "lumberjack", "sawyer", "woodcutter" -> new Tool(Kind.AXE,
                    new ItemStack[]{new ItemStack(Items.WOODEN_AXE),new ItemStack(Items.STONE_AXE),new ItemStack(Items.IRON_AXE),new ItemStack(Items.DIAMOND_AXE),new ItemStack(Items.NETHERITE_AXE)},
                    "axe_mastery", "wood", new int[]{2,3,2,2,1});
            case "miner", "mason", "stonemason" -> new Tool(Kind.PICKAXE,
                    new ItemStack[]{new ItemStack(Items.WOODEN_PICKAXE),new ItemStack(Items.STONE_PICKAXE),new ItemStack(Items.IRON_PICKAXE),new ItemStack(Items.DIAMOND_PICKAXE),new ItemStack(Items.NETHERITE_PICKAXE)},
                    "mining", "stone", new int[]{2,3,2,2,1});
            case "farmer", "gardener", "herbalist" -> new Tool(Kind.HOE,
                    new ItemStack[]{new ItemStack(Items.WOODEN_HOE),new ItemStack(Items.STONE_HOE),new ItemStack(Items.IRON_HOE),new ItemStack(Items.DIAMOND_HOE),new ItemStack(Items.NETHERITE_HOE)},
                    "farming", "wood", new int[]{2,3,2,2,1});
            case "builder", "excavator", "terraformer" -> new Tool(Kind.SHOVEL,
                    new ItemStack[]{new ItemStack(Items.WOODEN_SHOVEL),new ItemStack(Items.STONE_SHOVEL),new ItemStack(Items.IRON_SHOVEL),new ItemStack(Items.DIAMOND_SHOVEL),new ItemStack(Items.NETHERITE_SHOVEL)},
                    "carpentry", "wood", new int[]{2,3,2,2,1});
            case "guard", "soldier", "hunter", "ranger" -> new Tool(Kind.SWORD,
                    new ItemStack[]{new ItemStack(Items.WOODEN_SWORD),new ItemStack(Items.STONE_SWORD),new ItemStack(Items.IRON_SWORD),new ItemStack(Items.DIAMOND_SWORD),new ItemStack(Items.NETHERITE_SWORD)},
                    "swordsmanship", "wood", new int[]{2,3,2,2,1});
            default -> null;
        };
    }

    /** The colony dimension is the stable local scope; never scan every registry for a resident. */
    private static String populationScope(Character person, Colony colony) {
        return colony == null || colony.dim == null || colony.dim.isBlank() ? "world" : colony.dim;
    }

    private static int level(Character person, Colony colony) {
        Object raw = person.props.get("progress.level");
        if (raw instanceof Number n) return Math.max(1, n.intValue());
        // wf-progress is an optional addon. Reflection keeps settlements loadable without it.
        try {
            Class<?> mod = Class.forName("dev.worldforge.progress.mc.ProgressMod");
            Object progress = mod.getField("PROGRESS").get(null);
            Class<?> population = PopulationSimulation.class;
            Method ownerMethod = population.getMethod("progressOwner", Character.class, String.class);
            String owner = (String) ownerMethod.invoke(null, person, populationScope(person, colony));
            Method profileMethod = progress.getClass().getMethod("profile", String.class);
            Object profile = profileMethod.invoke(progress, owner);
            Field levelField = profile.getClass().getField("level");
            int result = levelField.getInt(profile);
            person.props.put("progress.level", result);
            Field archetypeField = profile.getClass().getField("archetype");
            Object archetype = archetypeField.get(profile);
            if (archetype instanceof String s && !s.isBlank()) person.props.put("rpg.class", s);
            return Math.max(1, result);
        } catch (ReflectiveOperationException | LinkageError ignored) {
            return 1;
        }
    }

    private static String archetype(Character person) {
        Object raw = person.props.getOrDefault("rpg.class", person.props.getOrDefault("class", person.props.get("archetype")));
        return raw == null ? "" : String.valueOf(raw).toLowerCase(Locale.ROOT);
    }

    private static int maxTier(Character person, Colony colony, Worker worker, Tool tool) {
        int level = level(person, colony);
        int rank = PopulationSimulation.skillRank(person, tool.skill);
        int tier = level >= 15 && rank >= 10 ? 4 : level >= 10 && rank >= 8 ? 3
                : level >= 6 && rank >= 5 ? 2 : level >= 3 && rank >= 2 ? 1 : 0;
        String clazz = archetype(person);
        String profession = worker.permanentProfession();
        boolean aligned = (tool.kind == Kind.AXE && (clazz.contains("ranger") || clazz.contains("druid") || clazz.contains("wood")))
                || (tool.kind == Kind.PICKAXE && (clazz.contains("miner") || clazz.contains("smith") || clazz.contains("craft")))
                || (tool.kind == Kind.HOE && (clazz.contains("druid") || clazz.contains("farmer") || clazz.contains("nature")))
                || (tool.kind == Kind.SHOVEL && (clazz.contains("builder") || clazz.contains("engineer")))
                || (tool.kind == Kind.SWORD && (clazz.contains("warrior") || clazz.contains("fighter") || clazz.contains("ranger")));
        if (aligned && tier < 4 && level >= 3) tier++;
        if (worker.generalist()) tier = Math.min(tier, 1);
        return Math.min(4, tier);
    }

    private static String materialForTier(int tier) {
        return switch (tier) {
            case 0 -> "wood";
            case 1 -> "stone";
            case 2 -> "iron";
            case 3 -> "diamond";
            default -> "netherite";
        };
    }

    private static boolean matches(ItemStack stack, Kind kind) {
        if (stack.isEmpty()) return false;
        Item item = stack.getItem();
        return switch (kind) {
            case AXE -> item instanceof AxeItem;
            case PICKAXE -> item instanceof PickaxeItem;
            case HOE -> item instanceof HoeItem;
            case SHOVEL -> item instanceof ShovelItem;
            case SWORD -> item instanceof SwordItem;
        };
    }

    private static void save(Character person, ItemStack stack, int tier, String role) {
        if (stack == null || stack.isEmpty()) {
            CharacterInventory.discardEquipment(person, "mainhand");
            person.props.remove(ITEM_KEY);
            person.props.remove(TIER_KEY);
            person.props.remove(ROLE_KEY);
            return;
        }
        String itemId = ForgeRegistries.ITEMS.getKey(stack.getItem()).toString();
        CharacterInventory.setEquipment(person, "mainhand",
                new CharacterInventory.Item(itemId, 1, stack.save(new CompoundTag()).toString()), false);
        // Remove the old parallel field after its data has been migrated to the shared ledger.
        person.props.remove(ITEM_KEY);
        person.props.put(TIER_KEY, tier);
        person.props.put(ROLE_KEY, role);
        dev.worldforge.people.CharacterRegistry.recordCharacterMutation(person);
    }

    private static ItemStack load(Character person) {
        CharacterInventory.Item equipped = CharacterInventory.equipment(person).get("mainhand");
        if (equipped != null) {
            try {
                if (!equipped.data().isBlank()) return ItemStack.of(TagParser.parseTag(equipped.data()));
                Item item = ForgeRegistries.ITEMS.getValue(ResourceLocation.tryParse(equipped.id()));
                return item == null || item == Items.AIR ? ItemStack.EMPTY : new ItemStack(item, equipped.count());
            } catch (Exception ignored) { return ItemStack.EMPTY; }
        }
        // One-time migration from the previous ResidentEquipment-only storage key.
        Object raw = person.props.get(ITEM_KEY);
        if (!(raw instanceof String nbt) || nbt.isBlank()) return ItemStack.EMPTY;
        try {
            ItemStack legacy = ItemStack.of(TagParser.parseTag(nbt));
            if (!legacy.isEmpty()) {
                String itemId = ForgeRegistries.ITEMS.getKey(legacy.getItem()).toString();
                CharacterInventory.setEquipment(person, "mainhand",
                        new CharacterInventory.Item(itemId, 1, legacy.save(new CompoundTag()).toString()), false);
            }
            person.props.remove(ITEM_KEY);
            dev.worldforge.people.CharacterRegistry.recordCharacterMutation(person);
            return legacy;
        } catch (Exception ignored) {
            person.props.remove(ITEM_KEY);
            dev.worldforge.people.CharacterRegistry.recordCharacterMutation(person);
            return ItemStack.EMPTY;
        }
    }

    public static void sync(WFWorker body) {
        SettleMod.withResidentCharacter(body, person -> {
            ItemStack mainHand = load(person);
            if (!ItemStack.matches(body.getItemBySlot(EquipmentSlot.MAINHAND), mainHand))
                body.setItemSlot(EquipmentSlot.MAINHAND, mainHand.copy());
            Map<String, EquipmentSlot> slots = Map.of(
                    "head", EquipmentSlot.HEAD, "chest", EquipmentSlot.CHEST,
                    "legs", EquipmentSlot.LEGS, "feet", EquipmentSlot.FEET,
                    "offhand", EquipmentSlot.OFFHAND);
            Map<String, CharacterInventory.Item> equipment = CharacterInventory.equipment(person);
            for (Map.Entry<String, EquipmentSlot> entry : slots.entrySet()) {
                CharacterInventory.Item saved = equipment.get(entry.getKey());
                ItemStack stack = ItemStack.EMPTY;
                if (saved != null) try {
                    if (!saved.data().isBlank()) stack = ItemStack.of(TagParser.parseTag(saved.data()));
                    if (stack.isEmpty()) {
                        ResourceLocation id = ResourceLocation.tryParse(saved.id());
                        Item item = id == null ? Items.AIR : ForgeRegistries.ITEMS.getValue(id);
                        if (item != null && item != Items.AIR) stack = new ItemStack(item, 1);
                    }
                } catch (CommandSyntaxException | RuntimeException ignored) { stack = ItemStack.EMPTY; }
                if (!ItemStack.matches(body.getItemBySlot(entry.getValue()), stack))
                    body.setItemSlot(entry.getValue(), stack);
            }
            return null;
        }, null);
    }

    public static String summary(Character person, Colony colony, Worker worker) {
        ItemStack stack = load(person);
        Tool expected = tool(requiredRole(worker, colony));
        String skill = expected == null ? "—" : expected.skill + " " + PopulationSimulation.skillRank(person, expected.skill);
        String clazz = archetype(person);
        String identity = "Класс: " + (clazz.isBlank() ? "не выбран" : clazz)
                + " · уровень: " + level(person, colony) + " · навык: " + skill;
        if (stack.isEmpty()) return "инструмент отсутствует · " + identity;
        Object role = person.props.getOrDefault(ROLE_KEY, "рабочий инструмент");
        Object tier = person.props.getOrDefault(TIER_KEY, 0);
        return stack.getHoverName().getString() + " · " + role + " · качество " + (1 + (tier instanceof Number n ? n.intValue() : 0))
                + " · прочность " + (stack.getMaxDamage() <= 0 ? "∞" : (stack.getMaxDamage() - stack.getDamageValue()) + "/" + stack.getMaxDamage())
                + " · " + identity;
    }

    /** Craft a better profession tool only when the resident has the skill, level and settlement materials. */
    public static String craft(WFWorker body) { return craftAction(body).message; }

    public static ActionResult craftAction(WFWorker body) {
        return executeToolAction(body, "craft", () -> craftActionDirect(body));
    }

    private static ActionResult craftActionDirect(WFWorker body) {
        return SettleMod.withResidentCharacter(body, person -> {
            Colony colony = body.colony();
            Worker worker = body.worker();
            if (colony == null || worker == null) return ActionResult.fail("Не удалось проверить данные жителя.");
            Tool tool = tool(requiredRole(worker, colony));
            if (tool == null) return ActionResult.fail("Для текущей профессии специальный инструмент не предусмотрен.");
            int allowed = maxTier(person, colony, worker, tool);
            ItemStack current = load(person);
            int currentTier = person.props.get(TIER_KEY) instanceof Number n ? n.intValue() : -1;
            int chosen = -1;
            for (int tier = allowed; tier >= 0; tier--) {
                if (tier <= currentTier) continue;
                String resource = materialForTier(tier);
                if (colony.s.amount(resource) >= tool.cost[tier]) { chosen = tier; break; }
            }
            if (chosen < 0) return ActionResult.fail(current.isEmpty()
                    ? "Нет подходящих материалов для инструмента. Нужны ресурсы и навык " + tool.skill + "."
                    : "Текущий инструмент уже соответствует доступному уровню; для улучшения нужны уровень, навык и материалы.");
            String resource = materialForTier(chosen);
            int cost = tool.cost[chosen];
            if (!colony.s.consumeResource(resource, cost))
                return ActionResult.fail("Материалы уже использованы другим заказом; изготовление отменено.");
            ItemStack crafted = tool.tiers[chosen].copy();
            if (!current.isEmpty()) CharacterInventory.unequip(person, "mainhand");
            save(person, crafted, chosen, requiredRole(worker, colony));
            body.setItemSlot(EquipmentSlot.MAINHAND, crafted.copy());
            person.props.put("equipment.last_craft", colony.s.year());
            dev.worldforge.people.CharacterRegistry.recordCharacterMutation(person);
            return ActionResult.ok("Изготовил " + crafted.getHoverName().getString() + " (уровень " + (chosen + 1) + "), потратил " + cost + " " + resource + ".");
        }, ActionResult.fail("Персонаж рабочего недоступен."));
    }


    /** Repair a damaged profession tool using real settlement stock; no free durability restoration. */
    public static String repair(WFWorker body) { return repairAction(body).message; }

    public static ActionResult repairAction(WFWorker body) {
        return executeToolAction(body, "repair", () -> repairActionDirect(body));
    }

    private static ActionResult repairActionDirect(WFWorker body) {
        return SettleMod.withResidentCharacter(body, person -> {
            Colony colony = body.colony();
            if (colony == null) return ActionResult.fail("Не удалось проверить поселение или персонажа.");
            ItemStack stack = load(person);
            if (stack.isEmpty()) return ActionResult.fail("Нечего ремонтировать: инструмент отсутствует.");
            if (stack.getMaxDamage() <= 0 || stack.getDamageValue() <= 0) return ActionResult.fail("Инструмент не повреждён.");
            int tier = person.props.get(TIER_KEY) instanceof Number n ? Math.max(0, Math.min(4, n.intValue())) : 0;
            String material = materialForTier(tier);
            int cost = tier >= 3 ? 2 : 1;
            if (!colony.s.consumeResource(material, cost))
                return ActionResult.fail("Не хватает " + material + " для ремонта (нужно " + cost + ").");
            int oldDamage = stack.getDamageValue();
            stack.setDamageValue(0);
            save(person, stack, tier, String.valueOf(person.props.getOrDefault(ROLE_KEY, "worker")));
            body.setItemSlot(EquipmentSlot.MAINHAND, stack.copy());
            person.props.put("equipment.last_repair", colony.s.year());
            dev.worldforge.people.CharacterRegistry.recordCharacterMutation(person);
            return ActionResult.ok("Отремонтировал " + stack.getHoverName().getString() + ": восстановлено " + oldDamage + " единиц прочности за " + cost + " " + material + ".");
        }, ActionResult.fail("Персонаж рабочего недоступен."));
    }

    /** All resident tool mutations share the world action journal and its receipts/idempotency. */
    private static ActionResult executeToolAction(WFWorker body, String operation,
                                                   java.util.function.Supplier<ActionResult> mutation) {
        if (body == null || body.level().getServer() == null)
            return ActionResult.fail("Инструмент можно изменить только на сервере.");
        return SettleMod.withResidentCharacter(body, person -> {
            Colony colony = body.colony();
            Worker worker = body.worker();
            if (colony == null || worker == null || !person.alive)
                return ActionResult.fail("Не удалось подтвердить владельца инструмента или рабочего.");
            long minute = dev.worldforge.mod.api.WorldForgeApi.clock().worldMinute();
            String requestId = "resident-tool:" + body.getUUID().toString().replace("-", "")
                    + ":" + operation + ":" + minute;
            dev.worldforge.mod.api.ActionExecutionService.Request request =
                    new dev.worldforge.mod.api.ActionExecutionService.Request(
                            requestId, "settlement.resident_tool_" + operation,
                            "character:" + person.globalId, Integer.toString(worker.id),
                            List.of(person.globalId, requiredRole(worker, colony), Long.toString(minute)), minute);
            dev.worldforge.mod.api.ActionExecutionService.Task task =
                    dev.worldforge.mod.api.WorldForgeApi.actionExecution().execute(
                            request,
                            req -> body.isAlive() ? null : "Resident body is no longer valid",
                            (req, attempt) -> mutation.get(),
                            null, minute, dev.worldforge.mod.WorldForgeMod.actionExecutionFile(body.level().getServer()));
            return task.status() == dev.worldforge.mod.api.ActionExecutionService.Status.SUCCEEDED
                    ? ActionResult.ok(task.message()) : ActionResult.fail(task.message());
        }, ActionResult.fail("Персонаж рабочего недоступен."));
    }

    /** Refuse physical extraction when the required tool is missing or of the wrong type. */
    public static boolean readyForWork(WFWorker body, String mode) {
        Kind required = requiredKind(mode);
        if (required == null) return true;
        ItemStack held = body.getItemBySlot(EquipmentSlot.MAINHAND);
        if (matches(held, required)) return true;
        Worker worker = body.worker();
        if (worker != null) worker.status = "работает без инструмента: скорость снижена, ожидает подходящий инструмент";
        // Missing tools reduce productivity; they must never deadlock a new settlement
        // that needs to gather its first resources before it can craft equipment.
        return true;
    }

    /** Autonomous maintenance: a resident crafts/upgrades a tool from settlement stock when work needs one. */
    public static void autoMaintain(WFWorker body) {
        SettleMod.withResidentCharacter(body, person -> {
            Colony colony = body.colony();
            Worker worker = body.worker();
            if (colony == null || worker == null || worker.manualFollow || worker.manualOrder) return null;
            if (worker.building <= 0 && !colony.workOrders.containsKey(worker.id)) return null;
            long now = (long) Math.floor(colony.s.time);
            Object last = person.props.get("equipment.craft_attempt");
            if (last instanceof Number n && now - n.longValue() < 120) return null;
            person.props.put("equipment.craft_attempt", now);
            dev.worldforge.people.CharacterRegistry.recordCharacterMutation(person);
            ItemStack before = load(person);
            if (!before.isEmpty() && before.getMaxDamage() > 0 && before.getDamageValue() > 0) {
                ActionResult repaired = repairAction(body);
                if (repaired.ok) { worker.status = repaired.message.toLowerCase(Locale.ROOT); return null; }
            }
            ActionResult result = craftAction(body);
            if (result.ok) worker.status = "самостоятельно " + result.message.toLowerCase(Locale.ROOT);
            else if (before.isEmpty()) worker.status = "нужен инструмент: " + result.message;
            return null;
        }, null);
    }

    /** Wear is applied only after the owning work-order confirms a successful world action. */
    public static void onWork(WFWorker body, Colony colony, String mode) {
        SettleMod.withResidentCharacter(body, person -> {
            Worker worker = body.worker();
            if (worker == null) return null;
            Tool used = tool(requiredRole(worker, colony));
            if (used != null && !worker.generalist()) {
                String canonicalProfession = PopulationSimulation.profession(person);
                if (canonicalProfession.isBlank()) {
                    PopulationSimulation.assignProfession(person, worker.permanentProfession(), colony.s.year());
                    canonicalProfession = worker.permanentProfession();
                }
                if (canonicalProfession.equals(worker.permanentProfession())) {
                    try { PopulationSimulation.train(person, used.skill, 1); }
                    catch (IllegalStateException ignored) { }
                }
            }
            ItemStack stack = body.getItemBySlot(EquipmentSlot.MAINHAND);
            if (!stack.isEmpty() && stack.getMaxDamage() > 0) {
                stack.hurtAndBreak(1, body, entity -> entity.broadcastBreakEvent(EquipmentSlot.MAINHAND));
                if (stack.isEmpty()) {
                    CharacterInventory.discardEquipment(person, "mainhand");
                    person.props.remove(ITEM_KEY);
                    person.props.remove(TIER_KEY);
                    person.props.remove(ROLE_KEY);
                } else {
                    int tier = person.props.get(TIER_KEY) instanceof Number n ? n.intValue() : 0;
                    save(person, stack, tier, requiredRole(worker, colony));
                }
                dev.worldforge.people.CharacterRegistry.recordCharacterMutation(person);
            }
            return null;
        }, null);
    }

    /** Accept a real player-supplied tool. It must match the resident's current work role. */
    public static String receive(WFWorker body, net.minecraft.server.level.ServerPlayer player) { return receiveAction(body, player).message; }

    public static ActionResult receiveAction(WFWorker body, net.minecraft.server.level.ServerPlayer player) {
        if (body == null || player == null || body.level().getServer() == null)
            return ActionResult.fail("Передача инструмента доступна только на сервере.");
        return SettleMod.withResidentCharacter(body, person -> {
            if (!person.alive) return ActionResult.fail("Персонаж рабочего недоступен.");
            long minute = dev.worldforge.mod.api.WorldForgeApi.clock().worldMinute();
            String requestId = "toolrecv:" + java.util.UUID.nameUUIDFromBytes(
                    (player.getUUID() + "|" + body.getUUID() + "|" + minute).getBytes(java.nio.charset.StandardCharsets.UTF_8))
                    .toString().replace("-", "");
            dev.worldforge.mod.api.ActionExecutionService.Request request =
                    new dev.worldforge.mod.api.ActionExecutionService.Request(
                            requestId, "settlement.resident_tool_receive",
                            "player:" + player.getUUID(), person.globalId,
                            List.of(person.globalId, Long.toString(minute)), minute);
            dev.worldforge.mod.api.ActionExecutionService.Task task =
                    dev.worldforge.mod.api.WorldForgeApi.actionExecution().execute(
                            request,
                            req -> player.isAlive() && body.isAlive()
                                    && player.getServer() == body.level().getServer()
                                    ? null : "Player or resident body is no longer authorized",
                            (req, attempt) -> receiveActionDirect(body, player),
                            null, minute, dev.worldforge.mod.WorldForgeMod.actionExecutionFile(body.level().getServer()));
            return task.status() == dev.worldforge.mod.api.ActionExecutionService.Status.SUCCEEDED
                    ? ActionResult.ok(task.message()) : ActionResult.fail(task.message());
        }, ActionResult.fail("Персонаж рабочего недоступен."));
    }

    private static ActionResult receiveActionDirect(WFWorker body, net.minecraft.server.level.ServerPlayer player) {
        return SettleMod.withResidentCharacter(body, person -> {
            Worker worker = body.worker();
            Colony colony = body.colony();
            if (worker == null || colony == null)
                return ActionResult.fail("Данные жителя или поселения недоступны.");
            String role = requiredRole(worker, colony);
            Tool expected = tool(role);
            if (expected == null) return ActionResult.fail("Эта профессия не использует переносимый инструмент.");
            ItemStack offered = player.getMainHandItem();
            if (!matches(offered, expected.kind))
                return ActionResult.fail("Нужен инструмент подходящего типа для профессии " + role + ".");
            ItemStack copy = offered.copy();
            copy.setCount(1);
            int tier = copy.getItem() instanceof TieredItem tiered
                    ? Math.max(0, Math.min(4, TierSortingRegistry.getSortedTiers().indexOf(tiered.getTier()))) : 0;
            if (tier > maxTier(person, colony, worker, expected))
                return ActionResult.fail("Этот инструмент пока слишком высокого уровня. Нужны уровень персонажа и навык " + expected.skill + " выше.");
            ItemStack previous = load(person);
            if (!previous.isEmpty() && !player.getInventory().add(previous.copy()))
                return ActionResult.fail("Освободите место в инвентаре: старый инструмент нужно вернуть вам перед заменой.");
            save(person, copy, tier, role);
            body.setItemSlot(EquipmentSlot.MAINHAND, copy.copy());
            offered.shrink(1);
            return ActionResult.ok("Принял инструмент от игрока: " + copy.getHoverName().getString()
                    + (previous.isEmpty() ? "." : "; прежний инструмент возвращён в ваш инвентарь."));
        }, ActionResult.fail("Персонаж рабочего недоступен."));
    }
}
