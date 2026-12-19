package dev.ryan.autobuilder;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.text.Text;
import net.minecraft.util.Util;

import java.io.File;
import java.util.*;

/** Main menu: schematic list on the left, controls + progress + materials on the right. */
public class AutoBuildScreen extends Screen {
    private static int scroll;
    private static List<String> materials = new ArrayList<>();
    private List<File> files = new ArrayList<>();
    private int rowsShown;

    public AutoBuildScreen() { super(Text.literal("AutoBuilder")); }

    static File schematicDir() {
        File d = new File(net.minecraft.client.MinecraftClient.getInstance().runDirectory, "schematics");
        d.mkdirs();
        return d;
    }

    @Override
    protected void init() {
        Config cfg = AutoBuilderMod.CONFIG;
        BuildController job = AutoBuilderMod.CONTROLLER;

        // ---- left: schematic files ----
        File[] list = schematicDir().listFiles(f -> {
            String n = f.getName().toLowerCase(Locale.ROOT);
            return f.isFile() && (n.endsWith(".litematic") || n.endsWith(".schem") || n.endsWith(".schematic"));
        });
        files = list == null ? new ArrayList<>() : new ArrayList<>(Arrays.asList(list));
        files.sort(Comparator.comparing(f -> f.getName().toLowerCase(Locale.ROOT)));

        int lx = 12, lw = 150, top = 56;
        rowsShown = Math.max(1, (height - top - 40) / 22);
        scroll = Math.max(0, Math.min(scroll, files.size() - rowsShown));
        for (int i = 0; i < rowsShown && scroll + i < files.size(); i++) {
            File f = files.get(scroll + i);
            String name = f.getName();
            boolean loaded = job.data != null && job.data.name.equals(name);
            String label = (loaded ? "§a▶ " : "") + (name.length() > 22 ? name.substring(0, 21) + "…" : name);
            addDrawableChild(ButtonWidget.builder(Text.literal(label), b -> {
                AutoBuilderMod.load(name);
                materials = job.materialLines();
                clearAndInit();
            }).dimensions(lx, top + i * 22, lw, 20).build());
        }
        addDrawableChild(ButtonWidget.builder(Text.literal("Open folder"), b -> Util.getOperatingSystem().open(schematicDir()))
                .dimensions(lx, height - 30, 73, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("Refresh"), b -> clearAndInit())
                .dimensions(lx + 77, height - 30, 73, 20).build());

        // ---- right: controls ----
        int rx = lx + lw + 16, rw = width - rx - 12, bw = (rw - 12) / 4;
        int y = 56 + 34;
        addDrawableChild(ButtonWidget.builder(Text.literal("Build here"), b -> { job.start(client.player.getBlockPos()); close(); })
                .dimensions(rx, y, bw, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("Hide & build"), b -> { job.hide(null); close(); })
                .dimensions(rx + (bw + 4), y, bw, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("Buy only"), b -> { job.buyOnly(); close(); })
                .dimensions(rx + 2 * (bw + 4), y, bw, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("§cStop"), b -> { job.stop(); AutoBuilderMod.GUARD.stopTasks(); })
                .dimensions(rx + 3 * (bw + 4), y, bw, 20).build());

        y += 24;
        toggle(rx, y, bw, "Guard", cfg.guardEnabled, () -> cfg.guardEnabled = !cfg.guardEnabled);
        toggle(rx + (bw + 4), y, bw, "Auto totem", cfg.autoTotem, () -> cfg.autoTotem = !cfg.autoTotem);
        toggle(rx + 2 * (bw + 4), y, bw, "Buy totems", cfg.buyTotems, () -> cfg.buyTotems = !cfg.buyTotems);
        toggle(rx + 3 * (bw + 4), y, bw, "Leave on player", cfg.leaveOnPlayer, () -> cfg.leaveOnPlayer = !cfg.leaveOnPlayer);

        y += 24;
        toggle(rx, y, bw, "Seal tunnel", cfg.sealTunnel, () -> cfg.sealTunnel = !cfg.sealTunnel);
        toggle(rx + (bw + 4), y, bw, "Buy food", cfg.autoBuyFood, () -> cfg.autoBuyFood = !cfg.autoBuyFood);
        toggle(rx + 2 * (bw + 4), y, bw, "Auto repair", cfg.autoRepair, () -> cfg.autoRepair = !cfg.autoRepair);
        addDrawableChild(ButtonWidget.builder(Text.literal("RTP: §b" + cfg.rtpRegion), b -> {
            List<String> regions = List.of("NA West", "NA East", "EU", "Asia", "Any");
            cfg.rtpRegion = regions.get((regions.indexOf(cfg.rtpRegion) + 1) % regions.size());
            cfg.save(); clearAndInit();
        }).dimensions(rx + 3 * (bw + 4), y, bw, 20).build());

        y += 36;  // labels drawn above the fields
        field(rx, y, bw, cfg.maxUnitPrice == 0 ? "" : AuctionBuyer.fmt(cfg.maxUnitPrice), "no cap", v -> cfg.maxUnitPrice = v);
        field(rx + (bw + 4), y, bw, cfg.maxTotalSpend == 0 ? "" : AuctionBuyer.fmt(cfg.maxTotalSpend), "no limit", v -> cfg.maxTotalSpend = v);
        field(rx + 2 * (bw + 4), y, bw, String.valueOf(cfg.hideY), "-50", v -> cfg.hideY = (int) Math.max(-60, Math.min(300, v)));
        field(rx + 3 * (bw + 4), y, bw, String.valueOf((int) cfg.dangerHealth), "8", v -> cfg.dangerHealth = (float) Math.max(1, Math.min(19, v)));

        y += 26;
        addDrawableChild(ButtonWidget.builder(Text.literal("Check materials"), b -> materials = job.materialLines())
                .dimensions(rx, y, bw * 2 + 4, 20).build());
    }

    private void toggle(int x, int y, int w, String name, boolean on, Runnable flip) {
        addDrawableChild(ButtonWidget.builder(Text.literal(name + ": " + (on ? "§aON" : "§cOFF")), b -> {
            flip.run(); AutoBuilderMod.CONFIG.save(); clearAndInit();
        }).dimensions(x, y, w, 20).build());
    }

    private void field(int x, int y, int w, String value, String hint, java.util.function.DoubleConsumer set) {
        TextFieldWidget f = new TextFieldWidget(textRenderer, x, y, w, 18, Text.empty());
        f.setText(value);
        f.setPlaceholder(Text.literal("§8" + hint));
        f.setChangedListener(s -> {
            String t = s.trim();
            if (t.isEmpty()) { set.accept(0); AutoBuilderMod.CONFIG.save(); return; }
            boolean neg = t.startsWith("-");
            double v = AuctionBuyer.parse(neg ? t.substring(1) : t);
            if (v >= 0) { set.accept(neg ? -v : v); AutoBuilderMod.CONFIG.save(); }
        });
        addDrawableChild(f);
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double h, double v) {
        if (mx < 170) { scroll -= (int) Math.signum(v); clearAndInit(); return true; }
        return super.mouseScrolled(mx, my, h, v);
    }

    @Override
    public void render(DrawContext ctx, int mouseX, int mouseY, float delta) {
        super.render(ctx, mouseX, mouseY, delta);
        BuildController job = AutoBuilderMod.CONTROLLER;
        ctx.drawCenteredTextWithShadow(textRenderer, "§b§lAutoBuilder", width / 2, 8, 0xFFFFFF);

        // progress bar across the top
        drawProgress(ctx, textRenderer, 12, 24, width - 24, job);

        int lx = 12, rx = lx + 150 + 16;
        ctx.drawText(textRenderer, "§eSchematics §7(" + files.size() + ")", lx, 44, 0xFFFFFF, true);
        if (files.isEmpty()) ctx.drawText(textRenderer, "§7Drop files in the folder", lx, 60, 0xFFFFFF, true);
        else if (files.size() > rowsShown) ctx.drawText(textRenderer, "§8scroll for more", lx, height - 42, 0xFFFFFF, false);

        String info = job.data == null ? "§7Pick a schematic on the left" :
                "§f" + job.data.name + " §7" + job.data.schematic.widthX() + "x" + job.data.schematic.heightY() + "x" + job.data.schematic.lengthZ()
                        + ", " + job.data.signs.size() + " signs, " + job.data.crafters.size() + " crafters";
        ctx.drawText(textRenderer, info, rx, 44, 0xFFFFFF, true);
        if (job.origin != null) ctx.drawText(textRenderer, "§7Build corner: §f" + job.origin.toShortString(), rx, 58, 0xFFFFFF, true);
        if (job.spent() > 0) ctx.drawText(textRenderer, "§7Spent: §6$" + AuctionBuyer.fmt(job.spent()), rx, 72, 0xFFFFFF, true);

        int bw = (width - rx - 12 - 12) / 4, y = 56 + 34 + 24 + 24 + 36 - 11;
        String[] labels = {"Max $ per item", "Budget", "Hide at Y", "Danger HP"};
        for (int i = 0; i < 4; i++) ctx.drawText(textRenderer, "§7" + labels[i], rx + i * (bw + 4), y, 0xFFFFFF, false);

        int my = 56 + 34 + 24 + 24 + 36 + 26 + 26;
        if (!materials.isEmpty()) {
            ctx.drawText(textRenderer, "§eStill needed §7(have / need)", rx, my, 0xFFFFFF, true);
            int cols = 2, colW = (width - rx - 12) / cols, rows = Math.max(1, (height - my - 16) / 11);
            for (int i = 0; i < materials.size() && i < rows * cols; i++)
                ctx.drawText(textRenderer, materials.get(i), rx + (i / rows) * colW, my + 13 + (i % rows) * 11, 0xFFFFFF, false);
            if (materials.size() > rows * cols)
                ctx.drawText(textRenderer, "§8+" + (materials.size() - rows * cols) + " more", rx, height - 12, 0xFFFFFF, false);
        } else if (job.data != null) {
            ctx.drawText(textRenderer, "§7Press Check materials to see what's missing.", rx, my, 0xFFFFFF, false);
        }
    }

    /** Shared by the menu and the on-screen HUD. */
    static void drawProgress(DrawContext ctx, net.minecraft.client.font.TextRenderer tr, int x, int y, int w, BuildController job) {
        float p = job.phase == BuildController.Phase.FIXUP ? job.fixProgress() : job.progress();
        int h = 12;
        ctx.fill(x - 1, y - 1, x + w + 1, y + h + 1, 0xFF000000);
        ctx.fill(x, y, x + w, y + h, 0xFF333333);
        int color = job.phase == BuildController.Phase.FIXUP ? 0xFFE0A020
                : job.phase == BuildController.Phase.BUY || job.isFinding() ? 0xFF3080E0 : 0xFF30C050;
        ctx.fill(x, y, x + (int) (w * Math.min(1, p)), y + h, color);
        String label = job.status() + (job.data != null && job.origin != null ? "  §f" + (int) (p * 100) + "%" : "");
        ctx.drawCenteredTextWithShadow(tr, label, x + w / 2, y + 2, 0xFFFFFF);
    }

    @Override
    public boolean shouldPause() { return false; }
}
