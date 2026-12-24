package dev.worldforge.settle.mc;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import dev.worldforge.settle.Building;
import dev.worldforge.settle.Settlement;
import dev.worldforge.settle.Worker;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;

import java.util.Map;

/** /wfsettle found|list|info|build|cancel|assign|hauler|move|unassign|profession|priority|auto|disband. Приказы действуют на ближайшее к игроку поселение. */
public final class SettleCommands {
    private SettleCommands() {}

    private interface Order {
        String run(Colony c) throws Settlement.OrderException;
    }

    /** Оператор, владелец одиночного мира или правитель какого-либо поселения (его поселение проверяется в {@link #order}). */
    private static boolean op(CommandSourceStack s) {
        if (dev.worldforge.mod.WFPerm.trusted(s)) return true;
        return s.getEntity() instanceof net.minecraft.server.level.ServerPlayer p && SettleMod.ownsAny(p.getUUID().toString());
    }

    private static boolean creativeOrOperator(CommandSourceStack source) {
        return op(source) || source.getEntity() instanceof net.minecraft.server.level.ServerPlayer player && player.isCreative();
    }

    public static void register(CommandDispatcher<CommandSourceStack> d) {
        d.register(Commands.literal("wfsettle")
                .then(Commands.literal("found")
                        .then(Commands.argument("name", StringArgumentType.greedyString()).executes(c -> found(c.getSource(), StringArgumentType.getString(c, "name")))))
                .then(Commands.literal("list").executes(c -> list(c.getSource())))
                .then(Commands.literal("info").executes(c -> info(c.getSource())))
                .then(Commands.literal("sites").executes(c -> {
                    net.minecraft.server.level.ServerPlayer player;
                    try { player = c.getSource().getPlayer(); }
                    catch (com.mojang.brigadier.exceptions.CommandSyntaxException unavailable) { return 0; }
                    Colony colony = SettleMod.nearest(player.serverLevel(), player.getX(), player.getZ());
                    if (colony == null) return 0;
                    SettleViews.send(player, colony, "wf_settle:sites");
                    return 1;
                }))
                .then(Commands.literal("inspect")
                        .then(Commands.argument("x", IntegerArgumentType.integer())
                                .then(Commands.argument("y", IntegerArgumentType.integer())
                                        .then(Commands.argument("z", IntegerArgumentType.integer()).executes(c -> {
                                            var player = c.getSource().getPlayer();
                                            if (player == null) return 0;
                                            int x = IntegerArgumentType.getInteger(c, "x");
                                            int y = IntegerArgumentType.getInteger(c, "y");
                                            int z = IntegerArgumentType.getInteger(c, "z");
                                            Colony colony = SettleMod.nearest(player.serverLevel(), x, z);
                                            if (colony == null) return 0;
                                            Building selected = null;
                                            for (Building candidate : colony.s.buildings) {
                                                Colony.Site site = colony.sites.get(candidate.uid);
                                                int minX = site == null ? colony.worldX(candidate) - candidate.def.sizeX / 2 : site.x;
                                                int minY = site == null ? player.serverLevel().getMinBuildHeight() : site.y;
                                                int minZ = site == null ? colony.worldZ(candidate) - candidate.def.sizeZ / 2 : site.z;
                                                int sx = site == null ? candidate.def.sizeX : site.sx;
                                                int sy = site == null ? player.serverLevel().getMaxBuildHeight() - minY : site.sy;
                                                int sz = site == null ? candidate.def.sizeZ : site.sz;
                                                if (x >= minX && x < minX + sx && y >= minY && y < minY + sy
                                                        && z >= minZ && z < minZ + sz) { selected = candidate; break; }
                                            }
                                            if (selected == null) return 0;
                                            SettleViews.sendBuildingInfo((net.minecraft.server.level.ServerPlayer) player, colony, selected);
                                            return 1;
                                        })))))
                .then(Commands.literal("recruit")
                        .then(Commands.argument("template", StringArgumentType.word())
                                .executes(c -> recruit(c.getSource(), StringArgumentType.getString(c, "template")))))
                .then(Commands.literal("workers")
                        .then(Commands.literal("add")
                                .then(Commands.argument("count", IntegerArgumentType.integer(1, 1000))
                                        .executes(c -> order(c, colony -> {
                                            var player = c.getSource().getPlayer();
                                            if (player == null || !player.isCreative())
                                                throw new Settlement.OrderException("Ручное создание жителей доступно владельцу поселения в творческом режиме; в обычном режиме население растёт через жильё, еду и настроение.");
                                            int count = IntegerArgumentType.getInteger(c, "count");
                                            for (int i = 0; i < count; i++) colony.s.addWorker(null);
                                            return "Добавлено жителей: " + count + ". Канонические Character и физические тела будут материализованы штатной синхронизацией.";
                                        })))))
                .then(Commands.literal("custombuilding_json").requires(SettleCommands::creativeOrOperator)
                        .then(Commands.argument("request", StringArgumentType.word())
                                .then(Commands.argument("payload", StringArgumentType.greedyString()).executes(context -> {
                                    CommandSourceStack source = context.getSource();
                                    String request = StringArgumentType.getString(context, "request");
                                    try {
                                        String result = SettleMod.saveCustomBuilding(source.getServer(), StringArgumentType.getString(context, "payload"));
                                        SettleViews.sendEditorResult(source.getPlayerOrException(), request, true, result);
                                        return 1;
                                    } catch (Exception error) {
                                        SettleViews.sendEditorResult(source.getPlayerOrException(), request, false, error.getMessage());
                                        return 0;
                                    }
                                }))))
                .then(Commands.literal("custombuilding").requires(SettleCommands::creativeOrOperator)
                        .then(Commands.argument("id", StringArgumentType.word())
                                .then(Commands.argument("name", StringArgumentType.word())
                                        .then(Commands.argument("category", StringArgumentType.word())
                                                .then(Commands.argument("blueprint", StringArgumentType.word())
                                                        .then(Commands.argument("race", StringArgumentType.word())
                                                                .then(Commands.argument("culture", StringArgumentType.word())
                                                                        .then(Commands.argument("era", StringArgumentType.word())
                                                                                .then(Commands.argument("type", StringArgumentType.word())
                                                                                        .executes(context -> {
                                                                                            CommandSourceStack source = context.getSource();
                                                                                            String id = StringArgumentType.getString(context, "id");
                                                                                            String name = StringArgumentType.getString(context, "name").replace('_', ' ');
                                                                                            String category = StringArgumentType.getString(context, "category");
                                                                                            String blueprint = StringArgumentType.getString(context, "blueprint");
                                                                                            String race = StringArgumentType.getString(context, "race");
                                                                                            String culture = StringArgumentType.getString(context, "culture");
                                                                                            String era = StringArgumentType.getString(context, "era");
                                                                                            String type = StringArgumentType.getString(context, "type");
                                                                                            Map<String, Object> building = new java.util.LinkedHashMap<>();
                                                                                            building.put("name", name);
                                                                                            building.put("category", category);
                                                                                            building.put("structure_class", type);
                                                                                            building.put("blueprint", blueprint);
                                                                                            if (!race.equals("-")) building.put("race_compatibility", java.util.List.of(race));
                                                                                            if (!culture.equals("-")) building.put("culture_compatibility", java.util.List.of(culture));
                                                                                            if (!era.equals("-")) building.put("era_compatibility", java.util.List.of(era));
                                                                                            Map<String, Object> root = new java.util.LinkedHashMap<>();
                                                                                            root.put("buildings", Map.of(id, building));
                                                                                            try {
                                                                                                String result = SettleMod.saveCustomBuilding(source.getServer(), dev.worldforge.mod.Json.write(root));
                                                                                                source.sendSuccess(() -> Component.literal(result), true);
                                                                                                return 1;
                                                                                            } catch (Exception error) {
                                                                                                source.sendFailure(Component.literal("Здание не сохранено: " + error.getMessage()));
                                                                                                return 0;
                                                                                            }
                                                                                        })))))))))
                .then(Commands.literal("schem")
                        .then(Commands.literal("list").executes(c -> {
                            var names = SchemLibrary.names();
                            c.getSource().sendSuccess(() -> Component.literal("Схем: " + names.size() + (names.isEmpty() ? ". Положите .litematic/.schem/.nbt в " + SchemLibrary.worldDir(c.getSource().getServer()) + " и выполните /wfsettle schem reload" : " " + names)), false);
                            return names.size();
                        }))
                        .then(Commands.literal("reload").requires(SettleCommands::creativeOrOperator).executes(c -> {
                            var rep = SettleMod.reloadSchematics(c.getSource().getServer());
                            c.getSource().sendSuccess(() -> Component.literal("Схемы перечитаны: " + (rep.isEmpty() ? "файлов нет" : "\n" + String.join("\n", rep))), true);
                            return rep.size();
                        })))
                .then(Commands.literal("wand").requires(SettleCommands::creativeOrOperator)
                        .then(Commands.literal("select")
                                .then(Commands.argument("id", StringArgumentType.word()).executes(c -> {
                                    var player = c.getSource().getPlayerOrException();
                                    String id = StringArgumentType.getString(c, "id");
                                    if (SettleMod.DEFS == null || !SettleMod.DEFS.buildings.containsKey(id)) {
                                        c.getSource().sendFailure(Component.literal("Схема не найдена: " + id));
                                        return 0;
                                    }
                                    int changed = updateWandStacks(player, stack -> stack.getOrCreateTag().putString("def", id));
                                    if (changed == 0) {
                                        c.getSource().sendFailure(Component.literal("Положите молоток поселения в инвентарь."));
                                        return 0;
                                    }
                                    c.getSource().sendSuccess(() -> Component.literal("Выбрана схема: " + SettleMod.DEFS.buildings.get(id).name), false);
                                    return 1;
                                })))
                        .then(Commands.literal("height-step")
                                .then(Commands.argument("delta", IntegerArgumentType.integer(-8, 8)).executes(c -> {
                                    var player = c.getSource().getPlayerOrException();
                                    int delta = IntegerArgumentType.getInteger(c, "delta");
                                    int changed = updateWandStacks(player, stack -> {
                                        var tag = stack.getOrCreateTag();
                                        int next = Math.max(-64, Math.min(64, tag.getInt("height_offset") + delta));
                                        tag.putInt("height_offset", next);
                                    });
                                    if (changed == 0) {
                                        c.getSource().sendFailure(Component.literal("Положите молоток поселения в инвентарь."));
                                        return 0;
                                    }
                                    return changed;
                                }))))
                .then(Commands.literal("identity").requires(SettleCommands::op)
                        .then(Commands.literal("style")
                                .then(Commands.argument("id", StringArgumentType.word()).executes(c -> order(c, colony -> {
                                    String id = StringArgumentType.getString(c, "id");
                                    colony.architectureStyleId = id;
                                    return "Архитектурный стиль образования установлен: " + id
                                            + ". Расовая архитектура остаётся отдельным слоем.";
                                }))))
                        .then(Commands.literal("formation")
                                .then(Commands.argument("id", StringArgumentType.word()).executes(c -> order(c, colony -> {
                                    String id = StringArgumentType.getString(c, "id");
                                    colony.polityFormationId = id;
                                    return "Форма образования установлена: " + id
                                            + ". Политические постройки будут подбираться отдельно от расовых.";
                                }))))
                        .then(Commands.literal("show").executes(c -> order(c, colony ->
                                "Раса=" + colony.identityRace + ", культура=" + colony.identityCulture
                                        + ", правительство=" + colony.governmentId + ", форма=" + colony.polityFormationId
                                        + ", стиль=" + colony.architectureStyleId + ", тип=" + colony.settlementType))))
                .then(Commands.literal("construction").requires(SettleCommands::creativeOrOperator)
                        .then(Commands.literal("free").executes(c -> constructionMode(c, true)))
                        .then(Commands.literal("resources").executes(c -> constructionMode(c, false))))
                .then(Commands.literal("unittemplate").requires(SettleCommands::op)
                        .then(Commands.argument("uid", IntegerArgumentType.integer(1))
                                .then(Commands.argument("template", StringArgumentType.word())
                                        .executes(c -> order(c, colony -> {
                                            int uid = IntegerArgumentType.getInteger(c, "uid");
                                            String template = StringArgumentType.getString(c, "template");
                                            Building building = colony.s.building(uid);
                                            if (building == null) throw new Settlement.OrderException("Здание не найдено: " + uid);
                                            if (!template.equalsIgnoreCase("none") && !dev.worldforge.people.mc.NpcTemplateStore.ids(c.getSource().getServer()).contains(template))
                                                throw new Settlement.OrderException("Шаблон NPC не найден: " + template);
                                            building.setUnitTemplate(template);
                                            return "Производство здания #" + uid + ": " + (template.equalsIgnoreCase("none") ? "шаблон по умолчанию отключён" : "шаблон " + template);
                                        })))))
                .then(Commands.literal("unitcycle").requires(SettleCommands::op)
                        .then(Commands.argument("uid", IntegerArgumentType.integer(1))
                                .then(Commands.argument("seconds", com.mojang.brigadier.arguments.DoubleArgumentType.doubleArg(0.0D, 86400.0D))
                                        .executes(c -> order(c, colony -> {
                                            int uid = IntegerArgumentType.getInteger(c, "uid");
                                            double seconds = com.mojang.brigadier.arguments.DoubleArgumentType.getDouble(c, "seconds");
                                            Building building = colony.s.building(uid);
                                            if (building == null) throw new Settlement.OrderException("Здание не найдено: " + uid);
                                            building.setUnitCycle(seconds);
                                            return "Цикл производства здания #" + uid + ": " + (seconds == 0.0D ? "базовый из определения" : seconds + " сек.");
                                        })))))
                .then(Commands.literal("build").requires(SettleCommands::op)
                        .then(Commands.argument("def", StringArgumentType.word())
                                .suggests((c, b) -> SharedSuggestionProvider.suggest(SettleMod.DEFS == null ? java.util.List.of() : SettleMod.DEFS.buildings.keySet(), b))
                                .executes(c -> build(c, null, null))
                                .then(Commands.argument("dx", IntegerArgumentType.integer())
                                        .then(Commands.argument("dz", IntegerArgumentType.integer())
                                                .executes(c -> build(c, IntegerArgumentType.getInteger(c, "dx"), IntegerArgumentType.getInteger(c, "dz")))))))
                .then(Commands.literal("cancel").requires(SettleCommands::op)
                        .then(Commands.argument("uid", IntegerArgumentType.integer(1)).executes(c -> order(c, col -> {
                            int uid = IntegerArgumentType.getInteger(c, "uid");
                            col.s.cancel(uid);
                            col.map.removeBuilding(uid);
                            return "Отменено здание #" + uid;
                        }))))
                .then(Commands.literal("assign").requires(SettleCommands::op)
                        .then(Commands.argument("worker", IntegerArgumentType.integer(1))
                                .then(Commands.argument("uid", IntegerArgumentType.integer(1))
                                        .executes(c -> order(c, col -> {
                                            int w = IntegerArgumentType.getInteger(c, "worker"), uid = IntegerArgumentType.getInteger(c, "uid");
                                            col.s.assign(w, uid);
                                            return "Рабочий #" + w + " отправлен в здание #" + uid;
                                        }))
                                        .then(Commands.argument("role", StringArgumentType.word())
                                                .suggests((c, b) -> {
                                                    CommandSourceStack source = c.getSource();
                                                    Colony colony = SettleMod.nearest(source.getLevel(),
                                                            source.getPosition().x, source.getPosition().z);
                                                    if (colony == null) return b.buildFuture();
                                                    Building building = colony.s.building(
                                                            IntegerArgumentType.getInteger(c, "uid"));
                                                    if (building == null) return b.buildFuture();
                                                    java.util.Set<String> roles = new java.util.TreeSet<>(building.def.jobs.keySet());
                                                    if (building.state == Building.State.BUILDING) roles.add("builder");
                                                    return SharedSuggestionProvider.suggest(roles, b);
                                                })
                                                .executes(c -> order(c, col -> {
                                                    int w = IntegerArgumentType.getInteger(c, "worker"), uid = IntegerArgumentType.getInteger(c, "uid");
                                                    String role = StringArgumentType.getString(c, "role");
                                                    col.s.assign(w, uid, role);
                                                    return "Рабочий #" + w + " назначен на роль '" + role + "' в здании #" + uid;
                                                }))))))
                .then(Commands.literal("queue-builder").requires(SettleCommands::op)
                        .then(Commands.argument("worker", IntegerArgumentType.integer(1))
                                .then(Commands.argument("uid", IntegerArgumentType.integer(1))
                                        .executes(c -> order(c, col -> {
                                            int worker = IntegerArgumentType.getInteger(c, "worker");
                                            int uid = IntegerArgumentType.getInteger(c, "uid");
                                            Worker resident = col.s.worker(worker);
                                            Building target = col.s.building(uid);
                                            Colony.Site targetSite = col.sites.get(uid);
                                            if (resident == null || target == null || targetSite == null)
                                                throw new Settlement.OrderException("Рабочий или физическая площадка не найдены");
                                            Building oldJob = col.s.building(resident.building);
                                            if (resident.building != 0 && oldJob != null && oldJob.state == Building.State.DONE) {
                                                targetSite.borrowedWorkers.putIfAbsent(worker,
                                                        new Colony.Site.BorrowedAssignment(resident.building,
                                                                resident.assignedProfession, resident.status));
                                                resident.building = 0;
                                                resident.assignedProfession = "";
                                            }
                                            targetSite.releasedWorkers.remove(worker);
                                            col.s.queueBuilder(worker, uid, false);
                                            return "Рабочий #" + worker + " поставлен в очередь площадки #" + uid;
                                        })))))
                .then(Commands.literal("dequeue-builder").requires(SettleCommands::op)
                        .then(Commands.argument("worker", IntegerArgumentType.integer(1))
                                .then(Commands.argument("uid", IntegerArgumentType.integer(1))
                                        .executes(c -> order(c, col -> {
                                            int worker = IntegerArgumentType.getInteger(c, "worker");
                                            int uid = IntegerArgumentType.getInteger(c, "uid");
                                            return col.s.dequeueBuilder(worker, uid)
                                                    ? "Площадка #" + uid + " удалена из очереди рабочего #" + worker
                                                    : "Площадка #" + uid + " не была в очереди рабочего #" + worker;
                                        })))))
                .then(Commands.literal("assign-at").requires(SettleCommands::op)
                        .then(Commands.argument("x", IntegerArgumentType.integer(-30000000, 30000000))
                                .then(Commands.argument("y", IntegerArgumentType.integer(-2048, 4096))
                                        .then(Commands.argument("z", IntegerArgumentType.integer(-30000000, 30000000))
                                                .then(Commands.argument("workers", StringArgumentType.greedyString())
                                                        .executes(c -> order(c, col -> {
                                                            CommandSourceStack source = c.getSource();
                                                            if (!(source.getEntity() instanceof net.minecraft.server.level.ServerPlayer player))
                                                                throw new Settlement.OrderException("Назначение по физическому призраку доступно только игроку");
                                                            int x = IntegerArgumentType.getInteger(c, "x");
                                                            int y = IntegerArgumentType.getInteger(c, "y");
                                                            int z = IntegerArgumentType.getInteger(c, "z");
                                                            BlockPos pos = new BlockPos(x, y, z);
                                                            if (source.getPosition().distanceToSqr(pos.getCenter()) > 64.0D
                                                                    || !source.getLevel().isLoaded(pos))
                                                                throw new Settlement.OrderException("Физическая площадка вне досягаемости или чанк не загружен");
                                                            Building target = col.buildingAt(x, y, z);
                                                            Colony.Site site = target == null ? null : col.sites.get(target.uid);
                                                            if (target == null)
                                                                throw new Settlement.OrderException("Под курсором нет здания или строительного призрака");
                                                            boolean physicalConstruction = site != null && site.physicalPending;
                                                            if (target.state != Building.State.DONE && !physicalConstruction)
                                                                throw new Settlement.OrderException("Строительная площадка ещё не готова к физическому назначению");
                                                            String[] raw = StringArgumentType.getString(c, "workers").split(",", -1);
                                                            if (raw.length == 0 || raw.length > 200)
                                                                throw new Settlement.OrderException("Выберите от 1 до 200 рабочих");
                                                            java.util.LinkedHashSet<Integer> selected = new java.util.LinkedHashSet<>();
                                                            for (String token : raw) {
                                                                try {
                                                                    int id = Integer.parseInt(token);
                                                                    if (id <= 0 || !selected.add(id))
                                                                        throw new NumberFormatException();
                                                                } catch (NumberFormatException invalid) {
                                                                    throw new Settlement.OrderException("Список выбранных рабочих некорректен");
                                                                }
                                                            }
                                                            for (int id : selected) {
                                                                Worker resident = col.s.worker(id);
                                                                if (resident == null)
                                                                    throw new Settlement.OrderException("Рабочий #" + id + " не найден");
                                                                if (physicalConstruction) {
                                                                    if (!resident.canPerform("builder"))
                                                                        throw new Settlement.OrderException("Рабочий #" + id + " не может строить");
                                                                    if (resident.building != target.uid
                                                                            && !resident.constructionQueue.contains(target.uid)
                                                                            && resident.building != 0
                                                                            && resident.constructionQueue.size() >= Worker.MAX_CONSTRUCTION_SITES)
                                                                        throw new Settlement.OrderException("Очередь рабочего #" + id + " заполнена");
                                                                } else if (target.def.jobs.keySet().stream().noneMatch(resident::canPerform)) {
                                                                    throw new Settlement.OrderException("Рабочему #" + id + " не подходит ни одна работа в " + target.def.name);
                                                                }
                                                            }
                                                            for (int id : selected) {
                                                                Worker resident = col.s.worker(id);
                                                                if (physicalConstruction) {
                                                                    Building oldJob = col.s.building(resident.building);
                                                                    if (resident.building != 0 && oldJob != null
                                                                            && oldJob.state == Building.State.DONE) {
                                                                        site.borrowedWorkers.putIfAbsent(id,
                                                                                new Colony.Site.BorrowedAssignment(resident.building,
                                                                                        resident.assignedProfession, resident.status));
                                                                        resident.building = 0;
                                                                        resident.assignedProfession = "";
                                                                    }
                                                                    site.releasedWorkers.remove(id);
                                                                    col.s.queueBuilder(id, target.uid, false);
                                                                } else col.s.assign(id, target.uid);
                                                            }
                                                            return (physicalConstruction ? "Строители назначены на призрак «" : "Рабочие назначены в «")
                                                                    + target.def.name + "» #" + target.uid + ": " + selected.size();
                                                        })))))))
                .then(Commands.literal("urgent-builder").requires(SettleCommands::op)
                        .then(Commands.argument("worker", IntegerArgumentType.integer(1))
                                .then(Commands.argument("uid", IntegerArgumentType.integer(1))
                                        .executes(c -> order(c, col -> {
                                            int worker = IntegerArgumentType.getInteger(c, "worker");
                                            int uid = IntegerArgumentType.getInteger(c, "uid");
                                            Worker resident = col.s.worker(worker);
                                            Building target = col.s.building(uid);
                                            Colony.Site targetSite = col.sites.get(uid);
                                            if (resident == null || target == null || targetSite == null)
                                                throw new Settlement.OrderException("Рабочий или физическая площадка не найдены");
                                            int previousUid = resident.building;
                                            if (previousUid > 0 && previousUid != uid) {
                                                Colony.Site previousSite = col.sites.get(previousUid);
                                                if (previousSite != null) {
                                                    Colony.Site.BorrowedAssignment receipt = previousSite.borrowedWorkers.remove(worker);
                                                    if (receipt != null) targetSite.borrowedWorkers.putIfAbsent(worker, receipt);
                                                }
                                            }
                                            col.s.queueBuilder(worker, uid, true);
                                            return "Срочное перенаправление рабочего #" + worker + " на площадку #" + uid;
                                        })))))
                .then(Commands.literal("hauler").requires(SettleCommands::op)
                        .then(Commands.argument("worker", IntegerArgumentType.integer(1))
                                .then(Commands.argument("uid", IntegerArgumentType.integer(1)).executes(c -> order(c, col -> {
                                    int w = IntegerArgumentType.getInteger(c, "worker");
                                    int uid = IntegerArgumentType.getInteger(c, "uid");
                                    col.s.assignHauler(w, uid);
                                    return "Носильщик #" + w + " назначен на доставку ресурсов из здания #" + uid;
                                })))))
                .then(Commands.literal("move").requires(SettleCommands::op)
                        .then(Commands.argument("worker", IntegerArgumentType.integer(1))
                                .then(Commands.argument("x", com.mojang.brigadier.arguments.DoubleArgumentType.doubleArg(-100000, 100000))
                                        .then(Commands.argument("z", com.mojang.brigadier.arguments.DoubleArgumentType.doubleArg(-100000, 100000)).executes(c -> order(c, col -> {
                                            int w = IntegerArgumentType.getInteger(c, "worker");
                                            double x = com.mojang.brigadier.arguments.DoubleArgumentType.getDouble(c, "x");
                                            double z = com.mojang.brigadier.arguments.DoubleArgumentType.getDouble(c, "z");
                                            col.s.moveTo(w, x, z);
                                            return "Рабочий #" + w + " получил приказ перемещения";
                                        }))))))
                .then(Commands.literal("unassign").requires(SettleCommands::op)
                        .then(Commands.argument("worker", IntegerArgumentType.integer(1)).executes(c -> order(c, col -> {
                            int w = IntegerArgumentType.getInteger(c, "worker");
                            Worker current = col.s.worker(w);
                                            if (current != null && current.building > 0) {
                                                Colony.Site activeSite = col.sites.get(current.building);
                                                if (activeSite != null) activeSite.releasedWorkers.add(w);
                                            }
                                            for (Colony.Site site : col.sites.values()) site.borrowedWorkers.remove(w);
                                            col.workOrders.remove(w);
                                            col.s.unassign(w);
                                            return "Рабочий #" + w + " снят с объекта, очередь очищена, назначение освобождено";
                        }))))
                .then(Commands.literal("death").requires(SettleCommands::op)
                        .then(Commands.literal("replace")
                                .then(Commands.argument("dead_worker", IntegerArgumentType.integer(1))
                                        .then(Commands.argument("replacement_worker", IntegerArgumentType.integer(1))
                                                .executes(c -> order(c, col -> {
                                                    int deadId = IntegerArgumentType.getInteger(c, "dead_worker");
                                                    int replacementId = IntegerArgumentType.getInteger(c, "replacement_worker");
                                                    Settlement.WorkerDeath death = col.s.workerDeaths.stream()
                                                            .filter(row -> row.workerId() == deadId).findFirst()
                                                            .orElseThrow(() -> new Settlement.OrderException("Запись о гибели рабочего #" + deadId + " не найдена"));
                                                    Worker replacement = col.s.worker(replacementId);
                                                    if (replacement == null || !replacement.canPerform("builder")
                                                            || replacement.building != 0 || replacement.manualOrder
                                                            || replacement.manualFollow || replacement.manualHauler
                                                            || !replacement.lifeAction.isBlank() || col.workOrders.containsKey(replacementId))
                                                        throw new Settlement.OrderException("Замена должна быть живым свободным рабочим, способным строить");
                                                    Building target = col.s.building(death.buildingId());
                                                    if (target == null || target.state == Building.State.DONE)
                                                        throw new Settlement.OrderException("Исходная строительная площадка уже отсутствует или завершена");
                                                    col.s.queueBuilder(replacementId, target.uid, false);
                                                    return "Рабочий #" + replacementId + " добавлен в очередь площадки #" + target.uid
                                                            + ". Историческая запись о гибели #" + deadId + " сохранена.";
                                                }))))))
                .then(Commands.literal("deaths").requires(SettleCommands::op)
                        .then(Commands.literal("clear")
                                .then(Commands.argument("worker", IntegerArgumentType.integer(1)).executes(c -> order(c, col -> {
                                    int workerId = IntegerArgumentType.getInteger(c, "worker");
                                    if (!col.s.clearWorkerDeath(workerId))
                                        throw new Settlement.OrderException("Запись о гибели рабочего #" + workerId + " не найдена");
                                    return "Историческая запись о гибели рабочего #" + workerId + " очищена; это не создаёт нового жителя.";
                                })))))
                .then(Commands.literal("profession").requires(SettleCommands::op)
                        .then(Commands.argument("worker", IntegerArgumentType.integer(1))
                                .then(Commands.argument("prof", StringArgumentType.word())
                                        .suggests((c, b) -> SharedSuggestionProvider.suggest(SettleMod.DEFS == null ? java.util.List.of() : SettleMod.DEFS.professions.keySet(), b))
                                        .executes(c -> order(c, col -> {
                                            int w = IntegerArgumentType.getInteger(c, "worker");
                                            String p = StringArgumentType.getString(c, "prof");
                                            col.s.setProfession(w, p);
                                            return "Рабочий #" + w + " теперь " + col.s.defs.professionName(p);
                                        })))))
                .then(Commands.literal("clearance").requires(SettleCommands::op)
                        .then(Commands.literal("cancel")
                                .then(Commands.argument("site", IntegerArgumentType.integer(1))
                                        .then(Commands.argument("worker", IntegerArgumentType.integer(1))
                                                .executes(c -> order(c, colony -> {
                                                    int site = IntegerArgumentType.getInteger(c, "site");
                                                    int workerId = IntegerArgumentType.getInteger(c, "worker");
                                                    Colony.WorkOrder task = colony.workOrders.get(workerId);
                                                    if (task == null || !task.constructionAssist || task.constructionSiteUid != site)
                                                        throw new Settlement.OrderException("Задача расчистки не найдена или уже завершена");
                                                    colony.workOrders.remove(workerId);
                                                    Worker worker = colony.s.worker(workerId);
                                                    if (worker != null && worker.building == 0) {
                                                        worker.assignedProfession = "";
                                                        worker.status = "расчистка отменена; ожидает назначения";
                                                    }
                                                    return "Расчистка здания #" + site + " отменена для " + (worker == null ? ("рабочего #" + workerId) : worker.name);
                                                })))))
                        .then(Commands.literal("priority")
                                .then(Commands.argument("site", IntegerArgumentType.integer(1))
                                        .then(Commands.argument("worker", IntegerArgumentType.integer(1))
                                                .then(Commands.argument("value", IntegerArgumentType.integer(1, 9))
                                                        .executes(c -> order(c, colony -> {
                                                            int site = IntegerArgumentType.getInteger(c, "site");
                                                            int workerId = IntegerArgumentType.getInteger(c, "worker");
                                                            int value = IntegerArgumentType.getInteger(c, "value");
                                                            Colony.WorkOrder task = colony.workOrders.get(workerId);
                                                            if (task == null || !task.constructionAssist || task.constructionSiteUid != site)
                                                                throw new Settlement.OrderException("Задача расчистки не найдена или уже завершена");
                                                            task.priority = value;
                                                            return "Приоритет расчистки для рабочего #" + workerId + ": " + value;
                                                        }))))))
                        .then(Commands.literal("assign")
                                .then(Commands.argument("site", IntegerArgumentType.integer(1))
                                        .then(Commands.argument("from", IntegerArgumentType.integer(1))
                                                .then(Commands.argument("to", IntegerArgumentType.integer(1))
                                                        .executes(c -> order(c, colony -> {
                                                            int site = IntegerArgumentType.getInteger(c, "site");
                                                            int from = IntegerArgumentType.getInteger(c, "from");
                                                            int to = IntegerArgumentType.getInteger(c, "to");
                                                            Colony.WorkOrder task = colony.workOrders.get(from);
                                                            Worker previous = colony.s.worker(from), replacement = colony.s.worker(to);
                                                            if (task == null || !task.constructionAssist || task.constructionSiteUid != site)
                                                                throw new Settlement.OrderException("Исходная задача расчистки не найдена");
                                                            if (replacement == null || replacement.id == from)
                                                                throw new Settlement.OrderException("Новый исполнитель не найден");
                                                            if (replacement.building != 0 || replacement.manualOrder || replacement.manualFollow
                                                                    || replacement.manualHauler || colony.workOrders.containsKey(to)
                                                                    || (replacement.assignedProfession != null && !replacement.assignedProfession.isBlank()))
                                                                throw new Settlement.OrderException("Новый исполнитель занят или уже имеет задание");
                                                            String requiredRole = task.mode.equals("wood") ? "lumberjack" : "stonemason";
                                                            if (!replacement.canPerform(requiredRole))
                                                                throw new Settlement.OrderException("Рабочему не подходит профессия: требуется " + requiredRole);
                                                            colony.workOrders.remove(from);
                                                            colony.workOrders.put(to, task);
                                                            replacement.assignedProfession = requiredRole;
                                                            replacement.status = "расчищает площадку под постройку #" + site;
                                                            if (previous != null && previous.building == 0) {
                                                                previous.assignedProfession = "";
                                                                previous.status = "расчистка передана другому специалисту";
                                                            }
                                                            return "Расчистка здания #" + site + " передана рабочему " + replacement.name
                                                                    + "; сохранён прогресс " + task.clearanceProgress + "/" + task.clearanceRequiredTicks;
                                                        })))))))
                .then(Commands.literal("priority").requires(SettleCommands::op)
                        .then(Commands.argument("uid", IntegerArgumentType.integer(1))
                                .then(Commands.argument("n", IntegerArgumentType.integer(1, 9)).executes(c -> order(c, col -> {
                                    int uid = IntegerArgumentType.getInteger(c, "uid"), n = IntegerArgumentType.getInteger(c, "n");
                                    col.s.setPriority(uid, n);
                                    return "Приоритет здания #" + uid + ": " + n;
                                })))))
                .then(Commands.literal("pause").requires(SettleCommands::op)
                        .then(Commands.argument("uid", IntegerArgumentType.integer(1))
                                .then(Commands.argument("on", com.mojang.brigadier.arguments.BoolArgumentType.bool()).executes(c -> order(c, col -> {
                                    int uid = IntegerArgumentType.getInteger(c, "uid");
                                    boolean on = com.mojang.brigadier.arguments.BoolArgumentType.getBool(c, "on");
                                    col.s.setPaused(uid, on);
                                    return "Здание #" + uid + (on ? ": пауза" : ": работает");
                                })))))
                .then(Commands.literal("view")
                        .then(Commands.argument("kind", StringArgumentType.word()).suggests((c, b) -> SharedSuggestionProvider.suggest(java.util.List.of("panel", "hud"), b)).executes(c -> {
                            CommandSourceStack src = c.getSource();
                            Colony col = SettleMod.nearest(src.getLevel(), src.getPosition().x, src.getPosition().z);
                            if (col == null) { src.sendFailure(Component.literal("Рядом нет поселения")); return 0; }
                            net.minecraft.server.level.ServerPlayer sp = src.getPlayer();
                            if (sp == null) { src.sendFailure(Component.literal("Только для игрока")); return 0; }
                            String kind = StringArgumentType.getString(c, "kind");
                            SettleViews.send(sp, col, kind.equals("hud") ? SettleViews.HUD : SettleViews.PANEL);
                            return 1;
                        }).then(Commands.argument("city", StringArgumentType.word()).executes(c -> {
                            CommandSourceStack src = c.getSource();
                            Colony col = SettleMod.colony(StringArgumentType.getString(c, "city"));
                            if (col == null) { src.sendFailure(Component.literal("Нет такого поселения")); return 0; }
                            net.minecraft.server.level.ServerPlayer sp = src.getPlayer();
                            if (sp == null) { src.sendFailure(Component.literal("Только для игрока")); return 0; }
                            SettleViews.send(sp, col, StringArgumentType.getString(c, "kind").equals("hud") ? SettleViews.HUD : SettleViews.PANEL);
                            return 1;
                        }))))
                .then(Commands.literal("route").requires(SettleCommands::op)
                        .then(Commands.literal("add")
                                .then(Commands.argument("from", StringArgumentType.word())
                                        .then(Commands.argument("to", StringArgumentType.word())
                                                .then(Commands.argument("res", StringArgumentType.word())
                                                        .then(Commands.argument("rate", IntegerArgumentType.integer(1, 30)).executes(c -> {
                                                            String from = StringArgumentType.getString(c, "from");
                                                            String to = StringArgumentType.getString(c, "to");
                                                            String resource = StringArgumentType.getString(c, "res");
                                                            int rate = IntegerArgumentType.getInteger(c, "rate");
                                                            String payload = from + "|" + to + "|" + resource + "|" + rate;
                                                            return executeAdminMutation(c.getSource(), "settlement.route_add", from, payload, () -> {
                                                                try {
                                                                    java.util.Map<String, dev.worldforge.settle.Settlement> all = new java.util.LinkedHashMap<>();
                                                                    for (Colony x : SettleMod.COLONIES.values()) all.put(x.s.id, x.s);
                                                                    var route = SettleMod.NETWORK.add(all, from, to, resource, rate);
                                                                    return dev.worldforge.mod.api.ActionResult.ok("Маршрут #" + route.id + " открыт");
                                                                } catch (dev.worldforge.settle.TradeNetwork.TradeException ex) {
                                                                    return dev.worldforge.mod.api.ActionResult.fail(ex.getMessage());
                                                                }
                                                            });
                                                        }))))))
                        .then(Commands.literal("remove").then(Commands.argument("id", IntegerArgumentType.integer(1)).executes(c -> {
                            int id = IntegerArgumentType.getInteger(c, "id");
                            return executeAdminMutation(c.getSource(), "settlement.route_remove", Integer.toString(id), Integer.toString(id), () -> {
                                try {
                                    SettleMod.NETWORK.remove(id);
                                    return dev.worldforge.mod.api.ActionResult.ok("Маршрут закрыт");
                                } catch (dev.worldforge.settle.TradeNetwork.TradeException ex) {
                                    return dev.worldforge.mod.api.ActionResult.fail(ex.getMessage());
                                }
                            });
                        }))))
                .then(Commands.literal("priority-work").requires(SettleCommands::op)
                        .then(Commands.argument("worker", IntegerArgumentType.integer(1))
                                .then(Commands.argument("prof", com.mojang.brigadier.arguments.StringArgumentType.word())
                                        .then(Commands.argument("n", IntegerArgumentType.integer(0, 4)).executes(c -> order(c, col -> {
                                            col.s.setWorkPriority(IntegerArgumentType.getInteger(c, "worker"), com.mojang.brigadier.arguments.StringArgumentType.getString(c, "prof"), IntegerArgumentType.getInteger(c, "n"));
                                            return "Приоритет работы обновлён";
                                        }))))))
                .then(Commands.literal("tax").requires(SettleCommands::op)
                        .then(Commands.argument("level", IntegerArgumentType.integer(0, 3)).executes(c -> order(c, col -> {
                            col.s.setTax(IntegerArgumentType.getInteger(c, "level"));
                            return "Налог: " + Settlement.TAX_NAMES[col.s.taxLevel].toLowerCase();
                        }))))
                .then(Commands.literal("buy").requires(SettleCommands::op)
                        .then(Commands.argument("res", com.mojang.brigadier.arguments.StringArgumentType.word())
                                .then(Commands.argument("n", IntegerArgumentType.integer(1)).executes(c -> order(c, col -> {
                                    col.s.buy(com.mojang.brigadier.arguments.StringArgumentType.getString(c, "res"), IntegerArgumentType.getInteger(c, "n"));
                                    return "Куплено";
                                })))))
                .then(Commands.literal("sell").requires(SettleCommands::op)
                        .then(Commands.argument("res", com.mojang.brigadier.arguments.StringArgumentType.word())
                                .then(Commands.argument("n", IntegerArgumentType.integer(1)).executes(c -> order(c, col -> {
                                    col.s.sell(com.mojang.brigadier.arguments.StringArgumentType.getString(c, "res"), IntegerArgumentType.getInteger(c, "n"));
                                    return "Продано";
                                })))))
                .then(Commands.literal("trade-auto").requires(SettleCommands::op)
                        .then(Commands.argument("res", com.mojang.brigadier.arguments.StringArgumentType.word())
                                .then(Commands.argument("mode", com.mojang.brigadier.arguments.StringArgumentType.word())
                                        .then(Commands.argument("n", IntegerArgumentType.integer(0)).executes(c -> order(c, col -> {
                                            col.s.setAutoTrade(com.mojang.brigadier.arguments.StringArgumentType.getString(c, "res"), com.mojang.brigadier.arguments.StringArgumentType.getString(c, "mode"), IntegerArgumentType.getInteger(c, "n"));
                                            return "Правило торговли обновлено";
                                        }))))))
                .then(Commands.literal("auto").requires(SettleCommands::op)
                        .then(Commands.literal("on").executes(c -> order(c, col -> { col.s.auto = true; return "Автоназначение включено"; })))
                        .then(Commands.literal("off").executes(c -> order(c, col -> { col.s.auto = false; return "Автоназначение выключено"; }))))
                .then(Commands.literal("disband").requires(SettleCommands::op).executes(c -> order(c, col -> {
                    SettleMod.COLONIES.remove(col.s.id);
                    return "Поселение " + col.s.name + " распущено";
                })))));
    }

    /** Recruits one user-authored NPC from a completed, owned, staffed production building. */
    private static int recruit(CommandSourceStack source, String templateId) {
        net.minecraft.server.level.ServerPlayer player;
        try { player = source.getPlayerOrException(); }
        catch (Exception unavailable) { source.sendFailure(Component.literal("Найм доступен только игроку.")); return 0; }
        String owner = player.getUUID().toString();
        SettleMod.RecruitmentSite site = SettleMod.unitProductionSite(player.serverLevel(), owner, templateId,
                player.getX(), player.getZ());
        if (site == null) { source.sendFailure(Component.literal("Нет готового принадлежащего вам производственного здания с тренером и готовым юнитом по шаблону " + templateId)); return 0; }
        Colony colony = site.colony();
        if (SettleMod.actionsBlocked()) { source.sendFailure(Component.literal("Изменения поселений заблокированы до восстановления сохранения.")); return 0; }
        if (!colony.s.consumeUnitOutput(site.building().uid, templateId)) {
            source.sendFailure(Component.literal("Готовый юнит уже забран или отсутствует.")); return 0;
        }
        if (!SettleMod.persistActionMutation(source.getServer(), colony)) {
            colony.s.refundUnitOutput(site.building().uid, templateId);
            source.sendFailure(Component.literal("Не удалось сохранить списание юнита; найм остановлен.")); return 0;
        }
        String generatedName = templateId.replace('_', ' ') + " " + java.util.UUID.randomUUID().toString().substring(0, 8);
        boolean created = net.minecraftforge.fml.ModList.get().isLoaded("wf_people")
                && dev.worldforge.people.mc.PeopleMod.createProductionNpc(player, generatedName, templateId, site.spawn());
        if (!created) {
            if (colony.s.refundUnitOutput(site.building().uid, templateId)) SettleMod.persistActionMutation(source.getServer(), colony);
            source.sendFailure(Component.literal("NPC не создан. Производственный юнит возвращён в буфер здания, если сохранение доступно."));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("Нанят юнит по шаблону " + templateId + " из здания " + site.building().def.name), true);
        return 1;
    }
    /** Persisted admin/creative switch for testing the same construction pipeline with or without material costs. */
    private static int updateWandStacks(net.minecraft.server.level.ServerPlayer player,
                                         java.util.function.Consumer<net.minecraft.world.item.ItemStack> update) {
        int changed = 0;
        for (net.minecraft.world.item.ItemStack stack : player.getInventory().items) {
            if (stack.getItem() instanceof SettleWand) { update.accept(stack); changed++; }
        }
        for (net.minecraft.world.item.ItemStack stack : player.getInventory().offhand) {
            if (stack.getItem() instanceof SettleWand) { update.accept(stack); changed++; }
        }
        return changed;
    }

    private static int constructionMode(CommandContext<CommandSourceStack> context, boolean free) {
        CommandSourceStack source = context.getSource();
        boolean trusted = dev.worldforge.mod.WFPerm.trusted(source);
        boolean creative = source.getEntity() instanceof net.minecraft.server.level.ServerPlayer player && player.isCreative();
        if (!trusted && !creative) {
            source.sendFailure(Component.literal("Переключатель стройки доступен только в творческом режиме или администратору."));
            return 0;
        }
        return order(context, colony -> {
            colony.constructionFree = free;
            colony.s.setCreativeConstructionBypass(free);
            return free
                    ? "Тестовый режим стройки включён: материалы не расходуются. Физическая стройка, рабочие, прогресс и этапы сохранены."
                    : "Ресурсный режим стройки включён: материалы снова требуются и проходят через штатное снабжение строителей.";
        });
    }

    private static int order(CommandContext<CommandSourceStack> c, Order o) {
        CommandSourceStack source = c.getSource();
        Colony colony = SettleMod.nearest(source.getLevel(), source.getPosition().x, source.getPosition().z);
        if (colony == null) {
            source.sendFailure(Component.literal("Рядом нет поселения. Основать: /wfsettle found <имя>"));
            return 0;
        }
        String actorId = source.getEntity() instanceof net.minecraft.server.level.ServerPlayer player
                ? player.getUUID().toString() : "console";
        String input = c.getInput();
        boolean creativeConstructionAdmin = (input.startsWith("wfsettle construction ")
                || input.startsWith("/wfsettle construction "))
                && source.getEntity() instanceof net.minecraft.server.level.ServerPlayer creativePlayer
                && creativePlayer.isCreative();
        boolean operator = dev.worldforge.mod.WFPerm.trusted(source) || creativeConstructionAdmin;
        if (!operator && !actorId.equals(colony.owner)) {
            source.sendFailure(Component.literal("Это поселение не ваше: приказы отдаёт его правитель"));
            return 0;
        }

        String requestId = "settlement:" + java.util.UUID.randomUUID();
        long minute = dev.worldforge.mod.api.WorldForgeApi.clock().worldMinute();
        var request = new dev.worldforge.mod.api.ActionExecutionService.Request(
                requestId, "settlement.command", actorId, colony.s.id, java.util.List.of(input), minute);
        try {
            var task = dev.worldforge.mod.api.WorldForgeApi.actionExecution().execute(request,
                    req -> {
                        Colony current = SettleMod.colony(req.targetId());
                        if (current == null) return "Поселение больше не существует";
                        if (SettleMod.actionsBlocked())
                            return "Все изменения поселений заблокированы после ошибки сохранения; требуется перезапуск и сверка";
                        if (!operator && !req.actorId().equals(current.owner))
                            return "Полномочия на это поселение изменились";
                        return null;
                    },
                    (req, attempt) -> {
                        Colony current = SettleMod.colony(req.targetId());
                        if (current == null) return dev.worldforge.mod.api.ActionResult.fail("Поселение больше не существует");
                        try {
                            String message = o.run(current);
                            if (!SettleMod.persistActionMutation(source.getServer(), current))
                                return dev.worldforge.mod.api.ActionResult.fail(
                                        "Приказ применён в памяти, но снимок поселения не сохранён; изменения заблокированы до сверки");
                            return dev.worldforge.mod.api.ActionResult.ok(message);
                        } catch (Settlement.OrderException ex) {
                            return dev.worldforge.mod.api.ActionResult.fail(ex.getMessage());
                        }
                    }, null, minute, dev.worldforge.mod.WorldForgeMod.actionExecutionFile(source.getServer()));
            if (task.status() == dev.worldforge.mod.api.ActionExecutionService.Status.SUCCEEDED) {
                String message = task.message();
                source.sendSuccess(() -> Component.literal(message), true);
                return 1;
            }
            source.sendFailure(Component.literal(task.message()));
            return 0;
        } catch (RuntimeException ex) {
            source.sendFailure(Component.literal("Не удалось выполнить приказ: " + ex.getMessage()));
            return 0;
        }
    }

    private static int executeAdminMutation(CommandSourceStack source, String actionId, String target,
                                              String payload, java.util.function.Supplier<dev.worldforge.mod.api.ActionResult> operation) {
        return executeAdminMutation(source, actionId, target, payload, false, operation);
    }

    private static int executeAdminMutation(CommandSourceStack source, String actionId, String target,
                                              String payload, boolean allowPlayerFounding,
                                              java.util.function.Supplier<dev.worldforge.mod.api.ActionResult> operation) {
        String actor = source.getEntity() instanceof net.minecraft.server.level.ServerPlayer player
                ? player.getUUID().toString() : "console";
        long minute = dev.worldforge.mod.api.WorldForgeApi.clock().worldMinute();
        String requestId = "settlement-admin:" + java.util.UUID.randomUUID();
        try {
            var task = dev.worldforge.mod.api.WorldForgeApi.actionExecution().execute(
                    new dev.worldforge.mod.api.ActionExecutionService.Request(
                            requestId, actionId, actor, target, java.util.List.of(payload), minute),
                    req -> {
                        if (source.getEntity() instanceof net.minecraft.server.level.ServerPlayer player
                                && source.getServer().getPlayerList().getPlayer(player.getUUID()) == null)
                            return "Игрок отключился до исполнения команды";
                        Colony targetColony = SettleMod.colony(req.targetId());
                        if (SettleMod.actionsBlocked())
                            return "Все изменения поселений заблокированы после ошибки сохранения; требуется перезапуск и сверка";
                        boolean mayFound = allowPlayerFounding && source.getEntity() instanceof net.minecraft.server.level.ServerPlayer;
                        return op(source) || mayFound ? null : "Для этой операции нужны права владельца поселения или оператора";
                    },
                    (req, attempt) -> {
                        dev.worldforge.mod.api.ActionResult result = operation.get();
                        if (!result.ok) return result;
                        if (!SettleMod.persistActionMutation(source.getServer()))
                            return dev.worldforge.mod.api.ActionResult.fail(
                                    "Операция применена в памяти, но снимок поселений не сохранён; изменения заблокированы до сверки");
                        return result;
                    }, null, minute, dev.worldforge.mod.WorldForgeMod.actionExecutionFile(source.getServer()));
            if (task.status() == dev.worldforge.mod.api.ActionExecutionService.Status.SUCCEEDED) {
                source.sendSuccess(() -> Component.literal(task.message()), true);
                return 1;
            }
            source.sendFailure(Component.literal(task.message()));
            return 0;
        } catch (RuntimeException ex) {
            source.sendFailure(Component.literal("Не удалось выполнить команду поселения: " + ex.getMessage()));
            return 0;
        }
    }

    private static int found(CommandSourceStack s, String name) {
        if (SettleMod.DEFS == null) {
            s.sendFailure(Component.literal("Сервер ещё не готов"));
            return 0;
        }
        ServerLevel level = s.getLevel();
        BlockPos pos = BlockPos.containing(s.getPosition());
        String payload = level.dimension().location() + "|" + pos + "|" + name.trim();
        String foundingOperationId = "player:found:" + java.util.UUID.randomUUID();
        return executeAdminMutation(s, "settlement.found", level.dimension().location().toString(), payload, true, () -> {
            Colony colony = SettleMod.found(level, name.trim(), pos, foundingOperationId);
            if (s.getEntity() instanceof net.minecraft.server.level.ServerPlayer player)
                colony.owner = player.getUUID().toString();
            return dev.worldforge.mod.api.ActionResult.ok(
                    "Основано поселение " + colony.s.name + " (" + colony.s.id + ") в " + colony.cx + ", " + colony.cz
                            + ": 4 рабочих, дерево 60, еда 40, камень 10");
        });
    }
    private static int list(CommandSourceStack s) {
        String dim = s.getLevel().dimension().location().toString();
        int n = 0;
        for (Colony c : SettleMod.COLONIES.values()) {
            if (!c.dim.equals(dim)) continue;
            n++;
            String line = c.s.id + ": " + c.s.name + " | центр " + c.cx + ", " + c.cz + " | рабочих " + c.s.workers.size() + " | зданий " + c.s.buildings.size();
            s.sendSuccess(() -> Component.literal(line), false);
        }
        if (n == 0) s.sendSuccess(() -> Component.literal("В этом измерении нет поселений"), false);
        return n;
    }

    private static int info(CommandSourceStack s) {
        Colony c = SettleMod.nearest(s.getLevel(), s.getPosition().x, s.getPosition().z);
        if (c == null) {
            s.sendFailure(Component.literal("Рядом нет поселения"));
            return 0;
        }
        Settlement st = c.s;
        send(s, "== " + st.name + " (" + st.id + ") | центр " + c.cx + ", " + c.cz + " | жилья " + st.housing() + " | авто " + (st.auto ? "да" : "нет"));
        StringBuilder sb = new StringBuilder("Склад:");
        for (Map.Entry<String, Double> e : st.stock.entrySet()) {
            sb.append(' ').append(st.defs.resourceNames.getOrDefault(e.getKey(), e.getKey())).append(' ').append(Math.round(e.getValue())).append('/').append(Math.round(st.capacity(e.getKey()))).append(';');
        }
        send(s, sb.toString());
        for (Building b : st.buildings) {
            send(s, "  здание #" + b.uid + " " + b.def.name + " [" + b.state.name().toLowerCase() + "] смещение " + b.x + ", " + b.z + " приоритет " + b.priority + " - " + b.status);
        }
        for (Worker w : st.workers) {
            send(s, "  рабочий #" + w.id + " " + w.name + " (" + st.defs.professionName(w.profession) + ") " + (w.building == 0 ? "" : "-> #" + w.building + " ") + w.status);
        }
        int from = Math.max(0, st.log.size() - 5);
        for (int i = from; i < st.log.size(); i++) send(s, "  > " + st.log.get(i));
        return 1;
    }

    private static void send(CommandSourceStack s, String line) { s.sendSuccess(() -> Component.literal(line), false); }

    private static int build(CommandContext<CommandSourceStack> c, Integer dx, Integer dz) {
        String def = StringArgumentType.getString(c, "def");
        CommandSourceStack s = c.getSource();
        int px = (int) Math.floor(s.getPosition().x), pz = (int) Math.floor(s.getPosition().z);
        return order(c, col -> {
            int x = dx != null ? dx : px - col.cx, z = dz != null ? dz : pz - col.cz;   // без аргументов - там, где стоит игрок
            ServerLevel lv = col.level(c.getSource().getServer());
            if (lv != null) col.captureTerrain(lv, x - 16, z - 16, x + 16, z + 16);
            dev.worldforge.settle.Defs.Building definition = SettleMod.DEFS.buildings.get(def);
            if (definition != null && !col.s.defs.isIdentityCompatible(def, col.identityRace, null,
                    col.identityCulture, col.governmentId, col.settlementType,
                    col.polityFormationId, col.architectureStyleId)) {
                throw new Settlement.OrderException("Постройка '" + definition.name
                        + "' несовместима с идентичностью образования. Выберите подходящий вариант каталога "
                        + "или измените стиль/форму образования.");
            }
            if (definition != null && !col.map.cells().isEmpty())
                col.map.validatePlacement(definition.category, x, z, definition.sizeX, definition.sizeZ);
            Building b = col.s.place(def, x, z);
            if (!col.map.cells().isEmpty()) col.map.planBuilding(b);
            return "Заложено: " + b.def.name + " #" + b.uid + " (смещение " + x + ", " + z + ")";
        });
    }
}
