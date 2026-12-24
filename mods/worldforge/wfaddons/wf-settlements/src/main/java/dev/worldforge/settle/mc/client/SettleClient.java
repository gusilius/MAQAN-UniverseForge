package dev.worldforge.settle.mc.client;

import dev.worldforge.mod.Json;
import dev.worldforge.mod.client.ClientViews;
import dev.worldforge.settle.Defs;
import dev.worldforge.settle.Settlement;
import dev.worldforge.settle.mc.SettleViews;
import net.minecraft.client.Minecraft;

import java.util.List;
import java.util.Map;

/** Клиентская сторона окон поселения: разобрать присланное и открыть экран либо обновить уже открытый. */
public final class SettleClient {
    private SettleClient() {}

    public static void register() {
        ClientViews.register(SettleViews.PANEL, SettleClient::open);
        ClientViews.register(SettleViews.EDITOR_RESULT, SettleClient::editorResult);
        ClientViews.register("wf_settle:preview", SettlePreviewRenderer::accept);
        net.minecraftforge.common.MinecraftForge.EVENT_BUS.addListener(SettleClient::onMouseScroll);
    }

    private static void onMouseScroll(net.minecraftforge.client.event.InputEvent.MouseScrollingEvent event) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || event.getScrollDelta() == 0.0D) return;
        boolean holdingWand = mc.player.getMainHandItem().getItem() instanceof dev.worldforge.settle.mc.SettleWand
                || mc.player.getOffhandItem().getItem() instanceof dev.worldforge.settle.mc.SettleWand;
        if (!holdingWand) return;
        ClientViews.command("wfsettle wand height-step " + (event.getScrollDelta() > 0.0D ? 1 : -1));
        event.setCanceled(true);
    }

    @SuppressWarnings("unchecked")
    private static void editorResult(String payload) {
        try {
            Map<String, Object> result = (Map<String, Object>) Json.parse(payload);
            Minecraft mc = Minecraft.getInstance();
            SettleScreen.applyCustomBuildingResult(
                    String.valueOf(result.get("request")), Boolean.TRUE.equals(result.get("success")),
                    String.valueOf(result.getOrDefault("message", "Ответ сервера получен.")));
        } catch (RuntimeException error) {
            dev.worldforge.settle.mc.SettleMod.LOGGER.warn("wf_settle: invalid editor response: {}", error.toString());
        }
    }

    @SuppressWarnings("unchecked")
    private static String formatDuration(long seconds) {
        long safe = Math.max(0L, seconds);
        long hours = safe / 3600L;
        long minutes = (safe % 3600L) / 60L;
        long rest = safe % 60L;
        return hours > 0 ? hours + "ч " + minutes + "м"
                : minutes > 0 ? minutes + "м " + rest + "с" : rest + "с";
    }

    private static void open(String payload) {
        try {
            Map<String, Object> m = (Map<String, Object>) Json.parse(payload);
            Defs d = new Defs();
            for (Object o : (List<Object>) m.get("defs")) d.add((String) o);
            Settlement s = Settlement.fromJson((String) m.get("s"), d);
            List<dev.worldforge.settle.CityRow> cities = m.get("cities") == null ? List.of() : dev.worldforge.settle.CityRow.fromJson((String) m.get("cities"));
            dev.worldforge.settle.TradeNetwork net = m.get("routes") == null ? new dev.worldforge.settle.TradeNetwork() : dev.worldforge.settle.TradeNetwork.fromJson((String) m.get("routes"));
            dev.worldforge.settle.SettlementMap map = m.get("map") instanceof String json ? dev.worldforge.settle.SettlementMap.fromJson(json) : new dev.worldforge.settle.SettlementMap();
            List<dev.worldforge.settle.ResidentRow> residents = m.get("residents") instanceof String json
                    ? dev.worldforge.settle.ResidentRow.fromJson(json) : List.of();
            java.util.List<java.util.Map<String, Object>> workerDeaths = new java.util.ArrayList<>();
            if (m.get("worker_deaths") instanceof List<?> deathRows) for (Object rawDeath : deathRows) {
                if (!(rawDeath instanceof Map<?, ?> death) || !(death.get("worker_id") instanceof Number id)) continue;
                java.util.Map<String, Object> row = new java.util.LinkedHashMap<>();
                row.put("worker_id", id.intValue());
                row.put("name", death.get("name") instanceof String value ? value : "Рабочий");
                row.put("building", death.get("building") instanceof Number value ? value.intValue() : 0);
                row.put("reason", death.get("reason") instanceof String value ? value : "death:unknown");
                row.put("world_minute", death.get("world_minute") instanceof Number value ? value.longValue() : 0L);
                workerDeaths.add(row);
            }
            java.util.Map<Integer, String> constructionStatus = new java.util.LinkedHashMap<>();
            java.util.Map<Integer, java.util.List<java.util.Map<String, Object>>> clearanceTasks = new java.util.LinkedHashMap<>();
            java.util.List<java.util.Map<String, Object>> worldClearance = new java.util.ArrayList<>();
            java.util.List<java.util.Map<String, Object>> worldBuilders = new java.util.ArrayList<>();
            if (m.get("construction_sites") instanceof List<?> sites) for (Object raw : sites) {
                if (!(raw instanceof Map<?, ?> row) || !(row.get("uid") instanceof Number uid)) continue;
                int placed = row.get("placed") instanceof Number n ? n.intValue() : 0;
                int total = row.get("total") instanceof Number n ? n.intValue() : 0;
                int builders = row.get("builders") instanceof Number n ? n.intValue() : 0;
                String waiting = row.get("waiting") instanceof String value ? value : "";
                double throughput = row.get("blocks_per_second") instanceof Number n ? Math.max(0.0D, n.doubleValue()) : 0.0D;
                double eta = row.get("eta_seconds") instanceof Number n ? n.doubleValue() : -1.0D;
                String blocked = row.get("blocked_reason") instanceof String value ? value : "";
                String etaText = eta >= 0.0D && Double.isFinite(eta)
                        ? " · осталось ~" + formatDuration((long) Math.ceil(eta))
                        : total > placed ? " · ожидает рабочего/чанк" : "";
                String status = (total > 0 ? placed + "/" + total + " блоков" : "физическая схема не загружена")
                        + " · строителей " + builders
                        + (throughput > 0.0D ? String.format(java.util.Locale.ROOT, " · %.1f блок/с", throughput) : "")
                        + etaText
                        + (waiting.isBlank() ? "" : " · " + waiting)
                        + (blocked.isBlank() ? "" : " · " + blocked);
                java.util.List<String> details = new java.util.ArrayList<>();
                if (row.get("crew") instanceof List<?> crew) for (Object memberRaw : crew) {
                    if (!(memberRaw instanceof Map<?, ?> member)) continue;
                    String name = member.get("name") instanceof String value ? value : "Строитель";
                    String state = member.get("status") instanceof String value ? value : "";
                    details.add("Строитель: " + name + (state.isBlank() ? "" : " · " + state));
                    if (member.get("x") instanceof Number wx && member.get("y") instanceof Number wy
                            && member.get("z") instanceof Number wz) {
                        java.util.Map<String, Object> builder = new java.util.LinkedHashMap<>();
                        builder.put("worker", name);
                        builder.put("worker_uuid", member.get("worker_uuid"));
                        builder.put("role", member.get("profession"));
                        builder.put("x", wx); builder.put("y", wy); builder.put("z", wz);
                        builder.put("target_x", member.get("target_x"));
                        builder.put("target_y", member.get("target_y"));
                        builder.put("target_z", member.get("target_z"));
                        worldBuilders.add(builder);
                    }
                }
                java.util.List<java.util.Map<String, Object>> buildingTasks = new java.util.ArrayList<>();
                if (row.get("clearance") instanceof List<?> tasks) for (Object taskRaw : tasks) {
                    if (!(taskRaw instanceof Map<?, ?> task)) continue;
                    String name = task.get("name") instanceof String value ? value : "Рабочий";
                    String role = task.get("role") instanceof String value ? value : "специалист";
                    String mode = task.get("mode") instanceof String value ? value : "расчистка";
                    int progress = task.get("progress") instanceof Number n ? Math.max(0, Math.min(100, n.intValue())) : 0;
                    String coords = task.get("x") instanceof Number px && task.get("y") instanceof Number py
                            && task.get("z") instanceof Number pz ? " · " + px.intValue() + " " + py.intValue() + " " + pz.intValue() : "";
                    String taskStatus = task.get("status") instanceof String value ? value : "";
                    String block = task.get("block") instanceof String value ? value : "блок";
                    int priority = task.get("priority") instanceof Number n ? n.intValue() : 5;
                    java.util.Map<String, Object> taskView = new java.util.LinkedHashMap<>();
                    taskView.put("worker_id", task.get("worker_id")); taskView.put("worker_uuid", task.get("worker_uuid")); taskView.put("name", name);
                    taskView.put("profession", task.get("profession") instanceof String value ? value : role);
                    taskView.put("block", block); taskView.put("progress", progress); taskView.put("priority", priority);
                    taskView.put("x", task.get("x")); taskView.put("y", task.get("y")); taskView.put("z", task.get("z"));
                    taskView.put("status", taskStatus);
                    taskView.put("replacement_candidates", task.get("replacement_candidates"));
                    buildingTasks.add(taskView);
                    details.add("Расчистка: " + name + " · " + role + " · " + block + " · " + progress
                            + "% · приоритет " + priority + (taskStatus.isBlank() ? "" : " · " + taskStatus));
                    if (task.get("x") instanceof Number px && task.get("y") instanceof Number py
                            && task.get("z") instanceof Number pz)
                    {
                        java.util.Map<String, Object> marker = new java.util.LinkedHashMap<>();
                        marker.put("x", px.intValue()); marker.put("y", py.intValue()); marker.put("z", pz.intValue());
                        marker.put("worker", name); marker.put("role", role); marker.put("mode", mode);
                        marker.put("progress", progress);
                        marker.put("priority", priority);
                        marker.put("block", block);
                        marker.put("worker_x", task.get("worker_x"));
                        marker.put("worker_y", task.get("worker_y"));
                        marker.put("worker_z", task.get("worker_z"));
                        marker.put("worker_id", task.get("worker_id"));
                        marker.put("worker_uuid", task.get("worker_uuid"));
                        marker.put("site_uid", uid.intValue());
                        worldClearance.add(marker);
                    }
                }
                buildingTasks.sort(java.util.Comparator.comparingInt((java.util.Map<String, Object> task) ->
                        task.get("priority") instanceof Number n ? n.intValue() : 5).reversed());
                clearanceTasks.put(uid.intValue(), java.util.List.copyOf(buildingTasks));
                if (!details.isEmpty()) status += " · " + String.join(" | ", details);
                constructionStatus.put(uid.intValue(), status);
            }
            // Optional RTS bridge: settlements must remain loadable without wf-troops installed.
            try {
                Class<?> commandMode = Class.forName("dev.worldforge.troops.mc.client.CommandMode");
                commandMode.getMethod("setConstructionClearanceMarkers", java.util.List.class)
                        .invoke(null, worldClearance);
                commandMode.getMethod("setConstructionBuilderMarkers", java.util.List.class)
                        .invoke(null, worldBuilders);
            } catch (ReflectiveOperationException | LinkageError ignored) {
                // The settlement panel remains fully usable when the optional RTS addon is absent.
            }
            Minecraft mc = Minecraft.getInstance();
            if (mc.screen instanceof SettleScreen sc) {
                sc.setModel(s); sc.setCities(cities, net); sc.setMap(map); sc.setResidents(residents);
                sc.setConstructionMode(Boolean.TRUE.equals(m.get("construction_free")));
                sc.setConstructionStatus(constructionStatus); sc.setClearanceTasks(clearanceTasks);
                sc.setWorkerDeaths(workerDeaths);
                sc.setSchematics(m.get("schematics") instanceof List<?> names ? names.stream().map(String::valueOf).toList() : List.of());
                sc.setIdentityOptions(m.get("race_options") instanceof List<?> races ? races.stream().map(String::valueOf).toList() : List.of(), m.get("culture_options") instanceof List<?> cultures ? cultures.stream().map(String::valueOf).toList() : List.of());
                sc.setNpcTemplates(m.get("npc_templates") instanceof List<?> ids ? ids.stream().map(String::valueOf).toList() : List.of());
            } else {
                SettleScreen sc = new SettleScreen(s, ClientViews::command);
                sc.setCities(cities, net); sc.setMap(map); sc.setResidents(residents);
                sc.setConstructionMode(Boolean.TRUE.equals(m.get("construction_free")));
                sc.setConstructionStatus(constructionStatus); sc.setClearanceTasks(clearanceTasks);
                sc.setWorkerDeaths(workerDeaths);
                sc.setSchematics(m.get("schematics") instanceof List<?> names ? names.stream().map(String::valueOf).toList() : List.of());
                sc.setIdentityOptions(m.get("race_options") instanceof List<?> races ? races.stream().map(String::valueOf).toList() : List.of(), m.get("culture_options") instanceof List<?> cultures ? cultures.stream().map(String::valueOf).toList() : List.of());
                sc.setNpcTemplates(m.get("npc_templates") instanceof List<?> ids ? ids.stream().map(String::valueOf).toList() : List.of());
                mc.setScreen(sc);
            }
        } catch (RuntimeException e) {
            dev.worldforge.settle.mc.SettleMod.LOGGER.error("wf_settle: не удалось открыть окно: {}", e.toString());
        }
    }
}
