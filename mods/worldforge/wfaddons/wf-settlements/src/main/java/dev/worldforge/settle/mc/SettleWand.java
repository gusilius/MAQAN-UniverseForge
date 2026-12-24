package dev.worldforge.settle.mc;

import dev.worldforge.settle.Building;
import dev.worldforge.settle.Defs;
import dev.worldforge.settle.Settlement;
import dev.worldforge.mod.Json;
import dev.worldforge.mod.WFNet;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.event.TickEvent;

import java.util.ArrayList;
import java.util.List;

/**
 * Жезл поселения (нужен оператор): ПКМ по блоку - заложить выбранное здание в этой точке, Shift+ПКМ в воздухе - выбрать следующее,
 * ЛКМ по зданию - отменить стройку или снести. Выбор хранится в NBT предмета (def).
 */
public class SettleWand extends Item {
    public SettleWand(Properties props) { super(props); }

    private static List<String> ids() {
        Defs d = SettleMod.DEFS;
        return d == null ? new ArrayList<>() : new ArrayList<>(d.buildings.keySet());
    }

    static int heightOffset(ItemStack st) {
        return Math.max(-64, Math.min(64, st.hasTag() ? st.getTag().getInt("height_offset") : 0));
    }

    static String selected(ItemStack st) {
        List<String> ids = ids();
        if (ids.isEmpty()) return "";
        String cur = st.hasTag() ? st.getTag().getString("def") : "";
        return ids.contains(cur) ? cur : ids.get(0);
    }

    private static void say(Player p, String text, boolean error) {
        p.displayClientMessage(error ? Component.literal(text).withStyle(ChatFormatting.RED) : Component.literal(text), true);
    }

    private static boolean op(Player p) { return p instanceof ServerPlayer sp && dev.worldforge.mod.WFPerm.trusted(sp); }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack st = player.getItemInHand(hand);
        if (!level.isClientSide && SettleMod.DEFS != null) {
            if (!op(player)) {
                say(player, "Нужны права оператора", true);
            } else {
                List<String> ids = ids();
                if (ids.isEmpty()) return InteractionResultHolder.sidedSuccess(st, false);
                String cur = selected(st);
                if (player.isShiftKeyDown()) {
                    cur = ids.get((ids.indexOf(cur) + 1) % ids.size());
                    st.getOrCreateTag().putString("def", cur);
                }
                Defs.Building d = SettleMod.DEFS.buildings.get(cur);
                say(player, "Здание: " + d.name + " (" + cur + ", " + d.sizeX + "x" + d.sizeZ + ")", false);
            }
        }
        return InteractionResultHolder.sidedSuccess(st, level.isClientSide);
    }

    @Override
    public InteractionResult useOn(UseOnContext ctx) {
        Level level = ctx.getLevel();
        Player pl = ctx.getPlayer();
        if (!(level instanceof ServerLevel sl) || pl == null || SettleMod.DEFS == null) return InteractionResult.sidedSuccess(level.isClientSide);
        if (!op(pl)) {
            say(pl, "Нужны права оператора", true);
            return InteractionResult.FAIL;
        }
        BlockPos pos = ctx.getClickedPos();
        ServerPlayer sp = (ServerPlayer) pl;
        ItemStack wand = ctx.getItemInHand();
        // Right-clicking an existing physical footprint inspects it instead of
        // accidentally creating a second blueprint on top of the current building.
        Colony existingColony = SettleMod.nearest(sl, pos.getX(), pos.getZ());
        if (existingColony != null && !ctx.isSecondaryUseActive()) {
            for (Building existing : existingColony.s.buildings) {
                Colony.Site site = existingColony.sites.get(existing.uid);
                int minX = site == null ? existingColony.worldX(existing) - existing.def.sizeX / 2 : site.x;
                int minY = site == null ? sl.getMinBuildHeight() : site.y;
                int minZ = site == null ? existingColony.worldZ(existing) - existing.def.sizeZ / 2 : site.z;
                int sx = site == null ? existing.def.sizeX : site.sx;
                int sy = site == null ? sl.getMaxBuildHeight() - minY : site.sy;
                int sz = site == null ? existing.def.sizeZ : site.sz;
                if (pos.getX() < minX || pos.getX() >= minX + sx
                        || pos.getY() < minY || pos.getY() >= minY + sy
                        || pos.getZ() < minZ || pos.getZ() >= minZ + sz) continue;
                SettleViews.sendBuildingInfo(sp, existingColony, existing);
                return InteractionResult.SUCCESS;
            }
        }
        if (ctx.isSecondaryUseActive()) {
            int rotation = Math.floorMod(wand.getOrCreateTag().getInt("rotation") + 1, 4);
            wand.getOrCreateTag().putInt("rotation", rotation);
            say(pl, "Поворот схемы: " + (rotation * 90) + "° · ПКМ для размещения", false);
            return InteractionResult.SUCCESS;
        }
        Colony c = SettleMod.nearest(sl, pos.getX(), pos.getZ());
        if (c == null) {
            say(pl, "Нет поселения: /wfsettle found <имя>", true);
            return InteractionResult.FAIL;
        }
        String def = selected(wand);
        int rotation = Math.floorMod(wand.getOrCreateTag().getInt("rotation"), 4);
        // Anchor to the exact surface face the player targeted. Heightmap-only placement
        // silently ignored elevated terraces, slabs and upper faces of uneven terrain.
        int baseY = pos.getY() + (ctx.getClickedFace() == net.minecraft.core.Direction.UP ? 1 : 0)
                + heightOffset(wand);
        String payload = def + "|" + pos.getX() + "|" + baseY + "|" + pos.getZ() + "|" + rotation;
        var task = executeWandAction(sp, c, "settlement.wand_place", payload,
                (req, attempt) -> {
                    try {
                        Building building = c.s.place(def, pos.getX() - c.cx, pos.getZ() - c.cz);
                        if (!BuildingSite.initializeSite(sl, c, building, pos.getX(), baseY, pos.getZ(), rotation)) {
                            c.s.cancel(building.uid);
                            return dev.worldforge.mod.api.ActionResult.fail(
                                    "Участок недоступен: чанк не загружен, защищённый блок или пересечение с другой площадкой");
                        }
                        if (!SettleMod.persistActionMutation(sp.server, c)) {
                            // Roll back both halves of the in-memory placement. A failed durable
                            // snapshot must never leave an orphan Colony.Site or a phantom building.
                            c.sites.remove(building.uid);
                            c.s.cancel(building.uid);
                            return dev.worldforge.mod.api.ActionResult.fail(
                                    "Сохранение площадки не удалось; здание и физическая площадка откачены. Изменения поселения заблокированы до сверки");
                        }
                        return dev.worldforge.mod.api.ActionResult.ok("Площадка «" + building.def.name
                                + "» #" + building.uid + " · схема " + rotation * 90 + "° · ожидает бригаду и материалы");
                    } catch (Settlement.OrderException ex) {
                        return dev.worldforge.mod.api.ActionResult.fail(ex.getMessage());
                    }
                });
        say(pl, task.message(), task.status() != dev.worldforge.mod.api.ActionExecutionService.Status.SUCCEEDED);
        return task.status() == dev.worldforge.mod.api.ActionExecutionService.Status.SUCCEEDED
                ? InteractionResult.SUCCESS : InteractionResult.FAIL;
    }

    private static dev.worldforge.mod.api.ActionExecutionService.Task executeWandAction(
            ServerPlayer player, Colony colony, String actionId, String payload,
            dev.worldforge.mod.api.ActionExecutionService.Executor executor) {
        long minute = dev.worldforge.mod.api.WorldForgeApi.clock().worldMinute();
        String actor = player.getUUID().toString();
        String dimension = player.serverLevel().dimension().location().toString();
        String requestId = "settle-wand:" + java.util.UUID.nameUUIDFromBytes(
                (actor + ":" + player.server.getTickCount() + ":" + dimension + ":" + actionId + ":" + payload)
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var request = new dev.worldforge.mod.api.ActionExecutionService.Request(
                requestId, actionId, actor, colony.s.id, List.of(payload), minute);
        return dev.worldforge.mod.api.WorldForgeApi.actionExecution().execute(request,
                req -> {
                    if (player.server.getPlayerList().getPlayer(player.getUUID()) == null)
                        return "Игрок отключился до исполнения приказа";
                    if (!dev.worldforge.mod.WFPerm.trusted(player)) return "Нужны права оператора";
                    Colony current = SettleMod.colony(req.targetId());
                    if (current != colony || !dimension.equals(current.dim))
                        return "Поселение или измерение изменились до исполнения приказа";
                    if (SettleMod.actionsBlocked())
                        return "Все изменения поселений заблокированы после ошибки сохранения; требуется перезапуск и сверка";
                    return null;
                }, executor, null, minute, dev.worldforge.mod.WorldForgeMod.actionExecutionFile(player.server));
    }

    private static void syncPreview(ServerPlayer player, ItemStack stack) {
        if (SettleMod.DEFS == null) return;
        String id = selected(stack);
        Defs.Building definition = SettleMod.DEFS.buildings.get(id);
        if (definition == null) return;
        int rotation = Math.floorMod(stack.getOrCreateTag().getInt("rotation"), 4);
        Blueprints.Plan plan = Blueprints.rotate(Blueprints.get(player.serverLevel(), definition), rotation);
        String dimension = player.serverLevel().dimension().location().toString();
        int heightOffset = heightOffset(stack);
        String signature = id + "|" + rotation + "|" + heightOffset + "|" + dimension + "|"
                + (plan == null ? "missing" : plan.sx() + "x" + plan.sy() + "x" + plan.sz()
                + "|" + plan.blocks().hashCode() + "|" + plan.error());
        var tag = stack.getOrCreateTag();
        if (signature.equals(tag.getString("wf_preview_sig"))) return;
        tag.putString("wf_preview_sig", signature);
        java.util.Map<String, Object> payload = new java.util.LinkedHashMap<>();
        payload.put("dimension", dimension); payload.put("def", id); payload.put("rotation", rotation);
        payload.put("height_offset", heightOffset);
        payload.put("sx", plan == null ? 0 : plan.sx()); payload.put("sy", plan == null ? 0 : plan.sy());
        payload.put("sz", plan == null ? 0 : plan.sz()); payload.put("error", plan == null ? "Чертёж не загружен" : plan.error());
        java.util.List<Object> cells = new java.util.ArrayList<>();
        if (plan != null && plan.valid()) for (Blueprints.Entry entry : plan.blocks()) {
            java.util.Map<String, Object> cell = new java.util.LinkedHashMap<>();
            cell.put("x", entry.x()); cell.put("y", entry.y()); cell.put("z", entry.z());
            cell.put("state", entry.state().toString()); cells.add(cell);
        }
        payload.put("blocks", cells);
        WFNet.sendView(player, "wf_settle:preview", Json.write(payload));
    }

    /** Жезл не ломает блоки в творческом режиме (ЛКМ - это приказ). */
    @Override
    public boolean canAttackBlock(BlockState state, Level level, BlockPos pos, Player player) { return false; }

    /** ЛКМ жезлом по зданию отменяет его. */
    public static final class Events {
        /**
         * When the RTS selection is retained and the player clicks an existing physical
         * building ghost with the settlement wand, send a server-authoritative assignment
         * command instead of creating a second overlapping site.
         */
        /** Inspect only a real registered physical site; ordinary block interaction remains untouched. */
        @SubscribeEvent
        public void inspectPhysicalBuilding(PlayerInteractEvent.LeftClickBlock event) {
            if (event.getLevel().isClientSide || !(event.getEntity() instanceof ServerPlayer player)
                    || !(event.getLevel() instanceof ServerLevel level)) return;
            BlockPos pos = event.getPos();
            Colony colony = SettleMod.nearest(level, pos.getX(), pos.getZ());
            if (colony == null) return;
            for (Building building : colony.s.buildings) {
                Colony.Site site = colony.sites.get(building.uid);
                if (site == null) continue;
                if (pos.getX() < site.x || pos.getX() >= site.x + site.sx
                        || pos.getY() < site.y || pos.getY() >= site.y + site.sy
                        || pos.getZ() < site.z || pos.getZ() >= site.z + site.sz) continue;
                SettleViews.sendBuildingInfo(player, colony, building);
                event.setCanceled(true);
                return;
            }
        }

        @SubscribeEvent
        public void assignSelectedBuilders(PlayerInteractEvent.RightClickBlock event) {
            if (!event.getLevel().isClientSide || !(event.getItemStack().getItem() instanceof SettleWand)) return;
            List<Integer> selected = selectedRtsWorkers();
            if (selected.isEmpty()) return;
            BlockPos pos = event.getPos();
            String ids = selected.stream().distinct().limit(200).map(String::valueOf)
                    .collect(java.util.stream.Collectors.joining(","));
            String command = "wfsettle assign-at " + pos.getX() + " " + pos.getY() + " " + pos.getZ() + " " + ids;
            try {
                Class<?> views = Class.forName("dev.worldforge.mod.client.ClientViews");
                views.getMethod("command", String.class).invoke(null, command);
                event.setCanceled(true);
                event.setCancellationResult(InteractionResult.SUCCESS);
            } catch (ReflectiveOperationException | LinkageError ignored) {
                // wf_rts/client view bridge is optional; without it normal wand placement remains available.
            }
        }

        private static List<Integer> selectedRtsWorkers() {
            if (!net.minecraftforge.fml.ModList.get().isLoaded("wf_rts")) return List.of();
            try {
                // The unified RTS/Total War command screen is the normal selection owner
                // when wf_troops is installed; standalone RtsHud is the fallback.
                if (net.minecraftforge.fml.ModList.get().isLoaded("wf_troops")) {
                    Class<?> screen = Class.forName("dev.worldforge.troops.mc.client.CommandScreen");
                    Object value = screen.getMethod("selectedSettlementWorkerIds").invoke(null);
                    if (value instanceof List<?> raw) {
                        List<Integer> ids = new ArrayList<>();
                        for (Object item : raw) if (item instanceof Number n && n.intValue() > 0) ids.add(n.intValue());
                        if (!ids.isEmpty()) return ids.stream().distinct().limit(200).toList();
                    }
                }
                Class<?> client = Class.forName("dev.worldforge.rts.mc.client.RtsClient");
                Object value = client.getMethod("selectedWorkerIds").invoke(null);
                if (!(value instanceof List<?> raw)) return List.of();
                List<Integer> ids = new ArrayList<>();
                for (Object item : raw) if (item instanceof Number n && n.intValue() > 0) ids.add(n.intValue());
                return ids.stream().distinct().limit(200).toList();
            } catch (ReflectiveOperationException | LinkageError ignored) {
                return List.of();
            }
        }

        @SubscribeEvent
        public void previewTick(TickEvent.PlayerTickEvent event) {
            if (event.phase != TickEvent.Phase.END || !(event.player instanceof ServerPlayer player)
                    || player.tickCount % 10 != 0) return;
            ItemStack stack = player.getMainHandItem().getItem() instanceof SettleWand
                    ? player.getMainHandItem()
                    : player.getOffhandItem().getItem() instanceof SettleWand ? player.getOffhandItem() : ItemStack.EMPTY;
            if (!stack.isEmpty()) syncPreview(player, stack);
        }

        @SubscribeEvent
        public void leftClick(PlayerInteractEvent.LeftClickBlock e) {
            if (!(e.getItemStack().getItem() instanceof SettleWand)) return;
            e.setCanceled(true);
            if (!(e.getLevel() instanceof ServerLevel sl) || SettleMod.DEFS == null) return;
            if (e.getAction() != PlayerInteractEvent.LeftClickBlock.Action.START) return;
            Player pl = e.getEntity();
            if (!op(pl)) return;
            BlockPos pos = e.getPos();
            Colony c = SettleMod.nearest(sl, pos.getX(), pos.getZ());
            Building b = c == null ? null : c.buildingAt(pos.getX(), pos.getZ());
            if (b == null) {
                say(pl, "Здесь нет здания", true);
                return;
            }
            ServerPlayer sp = (ServerPlayer) pl;
            String payload = Integer.toString(b.uid);
            var task = executeWandAction(sp, c, "settlement.wand_cancel", payload,
                    (req, attempt) -> {
                        try {
                            String name = b.def.name;
                            c.s.cancel(b.uid);
                            if (!SettleMod.persistActionMutation(sp.server, c))
                                return dev.worldforge.mod.api.ActionResult.fail("Изменение поселения не сохранено; дальнейшие изменения заблокированы до сверки");
                            return dev.worldforge.mod.api.ActionResult.ok("Отменено: " + name);
                        } catch (Settlement.OrderException ex) {
                            return dev.worldforge.mod.api.ActionResult.fail(ex.getMessage());
                        }
                    });
            say(pl, task.message(), task.status() != dev.worldforge.mod.api.ActionExecutionService.Status.SUCCEEDED);
        }
    }
}
