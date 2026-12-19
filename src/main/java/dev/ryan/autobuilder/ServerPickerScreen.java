package dev.ryan.autobuilder;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.multiplayer.ConnectScreen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.client.network.MultiplayerServerListPinger;
import net.minecraft.client.network.ServerAddress;
import net.minecraft.client.network.ServerInfo;
import net.minecraft.text.Text;

import java.util.ArrayList;
import java.util.List;

/** Pings each saved server, shows ping + players, joins the one you pick (or the best). */
public class ServerPickerScreen extends Screen {
    private final Screen parent;
    private final MultiplayerServerListPinger pinger = new MultiplayerServerListPinger();
    private final List<ServerInfo> infos = new ArrayList<>();
    private TextFieldWidget addField;

    public ServerPickerScreen(Screen parent) {
        super(Text.literal("AutoBuilder servers"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        Config cfg = AutoBuilderMod.CONFIG;
        if (infos.size() != cfg.servers.size()) {
            infos.clear();
            for (Config.ServerEntry e : cfg.servers) {
                ServerInfo info = new ServerInfo(e.name, e.address, ServerInfo.ServerType.OTHER);
                info.ping = -2;
                infos.add(info);
                Thread t = new Thread(() -> {
                    try { pinger.add(info, () -> {}, () -> {}); } catch (Exception ex) { info.ping = -1; }
                }, "AutoBuilder ping");
                t.setDaemon(true);
                t.start();
            }
        }

        int w = Math.min(360, width - 40), x = (width - w) / 2, y = 40;
        for (int i = 0; i < infos.size(); i++) {
            ServerInfo info = infos.get(i);
            int idx = i;
            addDrawableChild(ButtonWidget.builder(Text.literal("Join"), b -> join(info))
                    .dimensions(x + w - 84, y + i * 24, 50, 20).build());
            addDrawableChild(ButtonWidget.builder(Text.literal("§cX"), b -> {
                cfg.servers.remove(idx); cfg.save(); infos.clear(); clearAndInit();
            }).dimensions(x + w - 30, y + i * 24, 30, 20).build());
        }

        int by = y + infos.size() * 24 + 10;
        addField = new TextFieldWidget(textRenderer, x, by, w - 84, 20, Text.empty());
        addField.setPlaceholder(Text.literal("§8add server address, e.g. na.example.net"));
        addDrawableChild(addField);
        addDrawableChild(ButtonWidget.builder(Text.literal("Add"), b -> {
            String a = addField.getText().trim();
            if (!a.isEmpty()) { cfg.servers.add(new Config.ServerEntry(a, a)); cfg.save(); infos.clear(); clearAndInit(); }
        }).dimensions(x + w - 80, by, 80, 20).build());

        by += 30;
        addDrawableChild(ButtonWidget.builder(Text.literal("§aJoin best (lowest ping)"), b -> {
            ServerInfo best = best();
            if (best != null) join(best);
        }).dimensions(x, by, w / 2 - 2, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("Ping again"), b -> { infos.clear(); clearAndInit(); })
                .dimensions(x + w / 2 + 2, by, w / 4 - 4, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("Back"), b -> close())
                .dimensions(x + w / 2 + w / 4 + 2, by, w / 4 - 2, 20).build());
    }

    /** Lowest ping wins (that's the closest region); fewer players breaks ties. */
    private ServerInfo best() {
        ServerInfo best = null;
        for (ServerInfo s : infos) {
            if (s.ping < 0) continue;
            if (best == null || s.ping < best.ping - 15
                    || (Math.abs(s.ping - best.ping) <= 15 && online(s) < online(best))) best = s;
        }
        return best;
    }

    private static int online(ServerInfo s) { return s.players == null ? Integer.MAX_VALUE : s.players.online(); }

    private void join(ServerInfo info) {
        pinger.cancel();
        ConnectScreen.connect(parent, client, ServerAddress.parse(info.address), info, false, null);
    }

    @Override
    public void tick() { pinger.tick(); }

    @Override
    public void render(DrawContext ctx, int mouseX, int mouseY, float delta) {
        super.render(ctx, mouseX, mouseY, delta);
        ctx.drawCenteredTextWithShadow(textRenderer, "§b§lPick a server", width / 2, 16, 0xFFFFFF);
        int w = Math.min(360, width - 40), x = (width - w) / 2, y = 40;
        ServerInfo best = best();
        for (int i = 0; i < infos.size(); i++) {
            ServerInfo s = infos.get(i);
            String ping = s.ping == -2 ? "§7pinging..." : s.ping < 0 ? "§coffline" :
                    (s.ping < 80 ? "§a" : s.ping < 160 ? "§e" : "§c") + s.ping + " ms";
            String players = s.players == null ? "" : " §7" + s.players.online() + " online";
            String star = s == best ? "§6★ " : "";
            ctx.drawText(textRenderer, star + "§f" + s.name, x, y + i * 24 + 2, 0xFFFFFF, true);
            ctx.drawText(textRenderer, ping + players + " §8" + s.address, x, y + i * 24 + 12, 0xFFFFFF, false);
        }
    }

    @Override
    public void removed() { pinger.cancel(); }

    @Override
    public void close() { client.setScreen(parent); }
}
