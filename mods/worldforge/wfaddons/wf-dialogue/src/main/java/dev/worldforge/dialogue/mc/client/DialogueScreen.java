package dev.worldforge.dialogue.mc.client;

import dev.worldforge.dialogue.mc.DialogueNet;
import dev.worldforge.mod.client.WFUi;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

import java.util.ArrayList;
import java.util.List;

/** Экран диалога: тёмная панель внизу, имя говорящего, текст с переносом, нумерованные ответы. Рисуется как MapScreen, без виджетов. Esc закрывает. */
public class DialogueScreen extends Screen {
    private static final int PAD = 10, LINE = 10, MARGIN = 20;
    private long sessionId;
    private int revision;
    private String speaker, text;
    private byte mode;
    private List<String> choices;
    private final List<int[]> hits = new ArrayList<>();      // x1, y1, x2, y2, индекс ответа
    private int contentScroll;

    public DialogueScreen(DialogueNet.OpenView v) {
        super(Component.literal("Диалог"));
        update(v);
    }

    public long sessionId() { return sessionId; }

    public void update(DialogueNet.OpenView v) {
        sessionId = v.sessionId; revision = v.revision; speaker = v.speaker; text = v.text; mode = v.mode; choices = v.choices;
    }

    @Override
    public boolean isPauseScreen() { return false; }

    @Override
    public void onClose() {
        if (DialogueNet.CHANNEL != null) DialogueNet.CHANNEL.sendToServer(new DialogueNet.CloseReq(sessionId));
        super.onClose();
    }

    private List<String> labels() {
        if (mode == DialogueNet.MODE_CONTINUE) return List.of("Далее");
        if (mode == DialogueNet.MODE_END) return List.of("Закрыть");
        return choices;
    }

    private void pick(int i) {
        if (mode == DialogueNet.MODE_END) { onClose(); return; }
        if (DialogueNet.CHANNEL != null) DialogueNet.CHANNEL.sendToServer(new DialogueNet.Choose(sessionId, revision, i));
    }

    @Override
    public void render(GuiGraphics g, int mx, int my, float pt) {
        hits.clear();
        int[] fallback = {MARGIN, Math.max(4, height - 220), Math.max(1, width - MARGIN * 2), Math.min(210, Math.max(1, height - 8))};
        int[] root = WFUi.interfaceElementBounds("wf_dialogue", "root", width, height, fallback);
        g.enableScissor(root[0], root[1], root[0] + root[2], root[1] + root[3]);
        g.pose().pushPose();
        g.pose().translate(root[0], root[1], 0);
        int w = Math.max(1, root[2]), rootH = Math.max(1, root[3]), inner = Math.max(1, w - PAD * 2);
        List<FormattedCharSequence> body = font.split(Component.literal(text == null ? "" : text), inner);
        List<String> labels = labels();
        List<List<FormattedCharSequence>> opts = new ArrayList<>();
        int optH = 0;
        for (String label : labels) {
            List<FormattedCharSequence> lines = font.split(Component.literal(label), Math.max(1, inner - 28));
            opts.add(lines);
            optH += Math.max(1, lines.size()) * LINE + 4;
        }
        int headerH = PAD + LINE + 8;
        int contentH = body.size() * LINE + 8 + optH + PAD;
        int desiredH = headerH + contentH;
        int h = Math.max(Math.min(rootH, desiredH), Math.min(rootH, headerH + LINE + PAD));
        int x = 0, y = rootH - h;
        int viewportTop = y + headerH;
        int viewportBottom = y + h - PAD;
        int viewportH = Math.max(1, viewportBottom - viewportTop);
        int maxScroll = Math.max(0, contentH - viewportH);
        contentScroll = Math.max(0, Math.min(contentScroll, maxScroll));
        WFUi.overlay(g, x, y, w, h);
        int cy = y + PAD;
        g.drawString(font, WFUi.fitText(font, speaker == null ? "" : speaker, inner), x + PAD, cy, WFUi.GOLD);
        g.fill(x + PAD, cy + LINE, x + w - PAD, cy + LINE + 1, WFUi.LO);
        g.fill(x + PAD, cy + LINE + 1, x + w - PAD, cy + LINE + 2, WFUi.HI);
        cy += headerH;
        g.enableScissor(x + PAD, viewportTop, x + w - PAD, viewportBottom);
        int contentY = cy - contentScroll;
        for (FormattedCharSequence line : body) {
            if (contentY + LINE > viewportTop && contentY < viewportBottom)
                g.drawString(font, line, x + PAD, contentY, WFUi.TX);
            contentY += LINE;
        }
        contentY += 8;
        for (int i = 0; i < opts.size(); i++) {
            int optionH = Math.max(1, opts.get(i).size()) * LINE + 4;
            int visibleTop = contentY, visibleBottom = contentY + optionH;
            boolean hov = mx >= x + PAD && mx < x + w - PAD && my >= Math.max(viewportTop, visibleTop) && my < Math.min(viewportBottom, visibleBottom);
            if (hov && visibleBottom > viewportTop && visibleTop < viewportBottom)
                g.fill(x + PAD, visibleTop - 2, x + w - PAD, visibleBottom - 2, WFUi.HOVER);
            if (visibleBottom > viewportTop && visibleTop < viewportBottom) {
                WFUi.key(g, font, x + PAD + 3, contentY - 1, labels.size() == 1 ? "\\u21b5" : String.valueOf(i + 1));
                int ty = contentY;
                for (FormattedCharSequence line : opts.get(i)) {
                    if (ty + LINE > viewportTop && ty < viewportBottom)
                        g.drawString(font, line, x + PAD + 22, ty, hov ? WFUi.TX : WFUi.MUTED);
                    ty += LINE;
                }
                hits.add(new int[]{x + PAD, Math.max(viewportTop, visibleTop - 2),
                        x + w - PAD, Math.min(viewportBottom, visibleBottom - 2), i});
            }
            contentY += optionH;
        }
        g.disableScissor();
        if (maxScroll > 0) {
            String hint = "▲▼";
            g.drawString(font, hint, x + w - PAD - font.width(hint), y + h - PAD - LINE + 1, WFUi.MUTED);
        }
        super.render(g, mx, my, pt);
        g.pose().popPose();
        g.disableScissor();
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double delta) {
        contentScroll = Math.max(0, contentScroll - (int)Math.signum(delta) * LINE * 3);
        return true;
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        int[] fallback = {MARGIN, Math.max(4, height - 220), Math.max(1, width - MARGIN * 2), Math.min(210, Math.max(1, height - 8))};
        int[] root = WFUi.interfaceElementBounds("wf_dialogue", "root", width, height, fallback);
        mx -= root[0]; my -= root[1];
        if (button == 0) {
            for (int[] h : hits) {
                if (mx >= h[0] && mx < h[2] && my >= h[1] && my < h[3]) { pick(h[4]); return true; }
            }
        }
        return super.mouseClicked(mx, my, button);
    }

    @Override
    public boolean keyPressed(int key, int scan, int mods) {
        if (key >= 49 && key <= 57) {                       // GLFW_KEY_1..9
            int i = key - 49;
            if (i < labels().size()) { pick(i); return true; }
        }
        if ((key == 257 || key == 335 || key == 32) && labels().size() == 1) { pick(0); return true; }   // Enter, KP Enter, Space
        return super.keyPressed(key, scan, mods);
    }
}
