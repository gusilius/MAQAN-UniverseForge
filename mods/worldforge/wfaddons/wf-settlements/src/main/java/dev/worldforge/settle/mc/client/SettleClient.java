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
    private static int siteSyncTicks;
    private static boolean leftMouseWasDown;
    private SettleClient() {}

    public static void register() {
        ClientViews.register(SettleViews.PANEL, SettleClient::open);
        ClientViews.register(SettleViews.EDITOR_RESULT, SettleClient::editorResult);
        ClientViews.register("wf_settle:building_info", SettleClient::openBuildingInfo);
        ClientViews.register("wf_settle:preview", SettlePreviewRenderer::accept);
        ClientViews.register("wf_settle:sites", SettlePreviewRenderer::acceptSites);
        net.minecraftforge.common.MinecraftForge.EVENT_BUS.addListener(SettleClient::onMouseScroll);
        net.minecraftforge.common.MinecraftForge.EVENT_BUS.addListener(SettleClient::onClientTick);
        net.minecraftforge.common.MinecraftForge.EVENT_BUS.addListener(SettleClient::renderSiteTooltip);
    }

    private static void onClientTick(net.minecraftforge.event.TickEvent.ClientTickEvent event) {
        if (event.phase != net.minecraftforge.event.TickEvent.Phase.END) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) {
            siteSyncTicks = 0; leftMouseWasDown = false; return;
        }
        if (mc.screen == null) {
            SettlePreviewRenderer.updateHover();
            boolean down = org.lwjgl.glfw.GLFW.glfwGetMouseButton(mc.getWindow().getWindow(),
                    org.lwjgl.glfw.GLFW.GLFW_MOUSE_BUTTON_LEFT) == org.lwjgl.glfw.GLFW.GLFW_PRESS;
            if (down && !leftMouseWasDown) SettlePreviewRenderer.clickHoveredSite();
            leftMouseWasDown = down;
        } else {
            leftMouseWasDown = false;
            SettlePreviewRenderer.updateHover();
        }
        if (++siteSyncTicks >= 40) {
            siteSyncTicks = 0;
            // Keep the site snapshot fresh while RTS CommandScreen is open too;
            // construction orders must not depend on having recently been in first person.
            ClientViews.command("wfsettle sites");
        }
    }

    private static void renderSiteTooltip(net.minecraftforge.client.event.RenderGuiOverlayEvent.Post event) {
        if (event.getOverlay() != net.minecraftforge.client.gui.overlay.VanillaGuiOverlay.HOTBAR.type()) return;
        SettlePreviewRenderer.Site site = SettlePreviewRenderer.hoveredSite();
        if (site == null || Minecraft.getInstance().screen != null) return;
        var g = event.getGuiGraphics();
        int x = 10, y = 10, width = 214, height = 56;
        g.fill(x, y, x + width, y + height, 0xC0182028);
        g.renderOutline(x, y, width, height, 0xFFD0B477);
        g.drawString(Minecraft.getInstance().font, site.name() + "  #" + site.uid(), x + 7, y + 6, 0xFFFFD477);
        g.drawString(Minecraft.getInstance().font, "Готовность: " + site.progress() + "% · блоки "
                + site.placed() + "/" + site.total(), x + 7, y + 20, 0xFFE6E6E6);
        g.drawString(Minecraft.getInstance().font, "Рабочие: " + site.builders()
                + (site.paused() ? " · пауза" : ""), x + 7, y + 34, 0xFFB8D89A);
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
    private static void openBuildingInfo(String payload) {
        try {
            Map<String, Object> data = (Map<String, Object>) Json.parse(payload);
            Minecraft.getInstance().setScreen(new BuildingInfoScreen(data));
        } catch (RuntimeException error) {
            dev.worldforge.settle.mc.SettleMod.LOGGER.warn("wf_settle: invalid building info: {}", error.toString());
        }
    }

    private static final class BuildingInfoScreen extends net.minecraft.client.gui.screens.Screen {
        private final Map<String, Object> data;
        private int panelX, panelY, panelW, panelH;
        private BuildingInfoScreen(Map<String, Object> data) {
            super(net.minecraft.network.chat.Component.literal("Информация о здании"));
            this.data = Map.copyOf(data);
        }
        private String value(String key, String fallback) {
            Object value = data.get(key);
            return value == null ? fallback : String.valueOf(value);
        }
        private int number(String key) { return data.get(key) instanceof Number n ? n.intValue() : 0; }
        @Override public boolean isPauseScreen() { return false; }
        @Override public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
            if (keyCode == org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE) { this.onClose(); return true; }
            return super.keyPressed(keyCode, scanCode, modifiers);
        }
        @Override public void render(net.minecraft.client.gui.GuiGraphics g, int mx, int my, float pt) {
            this.renderBackground(g);
            panelW = Math.min(360, this.width - 24);
            panelH = Math.min(250, this.height - 24);
            panelX = (this.width - panelW) / 2; panelY = (this.height - panelH) / 2;
            g.fill(panelX, panelY, panelX + panelW, panelY + panelH, 0xF0182028);
            g.renderOutline(panelX, panelY, panelW, panelH, 0xFFD0B477);
            int x = panelX + 12, y = panelY + 12;
            g.drawString(this.font, value("name", "Здание") + "  #" + value("uid", "?"), x, y, 0xFFFFD477);
            y += 20;
            g.drawString(this.font, "Состояние: " + value("state", "—"), x, y, 0xFFE6E6E6); y += 14;
            g.drawString(this.font, "Работа: " + number("progress") + "% · блоки: "
                    + number("placed") + "/" + number("total"), x, y, 0xFFE6E6E6); y += 14;
            g.drawString(this.font, "Бригада: " + number("crew_count") + "/" + number("builders_required"), x, y, 0xFFE6E6E6); y += 16;
            if (data.get("crew") instanceof List<?> crew) for (Object raw : crew) {
                if (!(raw instanceof Map<?, ?> worker)) continue;
                String name = String.valueOf(worker.containsKey("name") ? worker.get("name") : "Рабочий");
                String status = String.valueOf(worker.containsKey("status") ? worker.get("status") : "");
                g.drawString(this.font, this.font.plainSubstrByWidth(name + " · " + status, panelW - 24),
                        x + 4, y, Boolean.TRUE.equals(worker.get("alive")) ? 0xFFB8D89A : 0xFFFF7777);
                y += 12;
                if (y > panelY + panelH - 55) break;
            }
            if (data.get("clearance") instanceof List<?> clearance) {
                y += 4;
                g.drawString(this.font, "Расчистка площадки:", x, y, 0xFFFFC36B); y += 12;
                for (Object raw : clearance) {
                    if (!(raw instanceof Map<?, ?> task)) continue;
                    String worker = String.valueOf(task.containsKey("name") ? task.get("name") : "Рабочий");
                    String role = String.valueOf(task.containsKey("profession") ? task.get("profession") : "специалист");
                    String mode = String.valueOf(task.containsKey("mode") ? task.get("mode") : "работа");
                    int progress = task.get("progress") instanceof Number n ? n.intValue() : 0;
                    String line = worker + " · " + role + " · " + mode + " · " + progress + "%";
                    g.drawString(this.font, this.font.plainSubstrByWidth(line, panelW - 24),
                            x + 4, y, 0xFFE6D0AA);
                    y += 12;
                    if (y > panelY + panelH - 74) break;
                }
            }
            if (data.get("available_builders") instanceof List<?> available && !available.isEmpty()) {
                y += 4;
                g.drawString(this.font, "Свободные строители (клик — в очередь):", x, y, 0xFFB8D89A); y += 12;
                int shown = 0;
                for (Object raw : available) {
                    if (!(raw instanceof Map<?, ?> worker)) continue;
                    String name = String.valueOf(worker.containsKey("name") ? worker.get("name") : "Рабочий");
                    int id = worker.get("id") instanceof Number n ? n.intValue() : 0;
                    String role = String.valueOf(worker.containsKey("profession") ? worker.get("profession") : "builder");
                    String label = "[" + id + "] " + name + " · " + role;
                    g.drawString(this.font, this.font.plainSubstrByWidth(label, panelW - 24),
                            x + 4, y, 0xFFB8D89A);
                    y += 12;
                    if (++shown >= 4 || y > panelY + panelH - 76) break;
                }
            }
            String waiting = value("material_wait", "");
            if (!waiting.isBlank()) { y += 3; g.drawString(this.font, "Ожидание: " + waiting, x, y, 0xFFFFA45C); }
            String status = value("status", "");
            if (!status.isBlank()) g.drawString(this.font, this.font.plainSubstrByWidth(status, panelW - 24),
                    x, panelY + panelH - 36, 0xFFBFC8D0);
            int actionX = panelX + panelW - 152, actionY = panelY + panelH - 24;
            g.fill(actionX, actionY - 3, actionX + 72, actionY + 13, 0xFF344C3C);
            g.renderOutline(actionX, actionY - 3, 72, 16, 0xFF9FBF8C);
            g.drawCenteredString(this.font, Boolean.TRUE.equals(data.get("paused")) ? "Продолжить" : "Пауза",
                    actionX + 36, actionY, 0xFFFFFFFF);
            g.drawString(this.font, "Закрыть", panelX + panelW - 68, actionY, 0xFFD0B477);
            super.render(g, mx, my, pt);
        }
        @Override public boolean mouseClicked(double mx, double my, int button) {
            if (button == 0 && (mx < panelX || mx >= panelX + panelW || my < panelY || my >= panelY + panelH)) {
                this.onClose(); return true;
            }
            if (button == 0 && data.get("available_builders") instanceof List<?> available
                    && mx >= panelX + 12 && mx < panelX + panelW - 12
                    && my >= panelY + 94 && my < panelY + panelH - 54) {
                int row = (int) ((my - (panelY + 94)) / 12.0D);
                if (row >= 0 && row < available.size() && available.get(row) instanceof Map<?, ?> worker
                        && worker.get("id") instanceof Number id) {
                    int uid = number("uid");
                    ClientViews.command("wfsettle queue-builder " + id.intValue() + " " + uid);
                    ClientViews.command("wfsettle inspect " + (number("x") + number("sx") / 2) + " "
                            + (number("y") + Math.max(0, number("sy") / 2)) + " "
                            + (number("z") + number("sz") / 2));
                    return true;
                }
            }
            if (button == 0 && mx >= panelX + panelW - 152 && mx < panelX + panelW - 80
                    && my >= panelY + panelH - 27) {
                int uid = number("uid");
                boolean paused = Boolean.TRUE.equals(data.get("paused"));
                ClientViews.command("wfsettle pause " + uid + " " + !paused);
                ClientViews.command("wfsettle inspect " + (number("x") + number("sx") / 2) + " "
                        + (number("y") + Math.max(0, number("sy") / 2)) + " "
                        + (number("z") + number("sz") / 2));
                return true;
            }
            if (button == 0 && mx >= panelX + panelW - 76 && my >= panelY + panelH - 27) {
                this.onClose(); return true;
            }
            return super.mouseClicked(mx, my, button);
        }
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
            SettlePreviewRenderer.acceptSites(payload);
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
