package dev.ryan.autobuilder;

import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import dev.ryan.autobuilder.mixin.SignEditScreenAccessor;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.text.ClickEvent;
import net.minecraft.text.HoverEvent;
import org.lwjgl.glfw.GLFW;
import net.minecraft.client.gui.screen.ingame.AbstractSignEditScreen;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;

import java.io.File;
import java.util.Arrays;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommandManager.argument;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommandManager.literal;

public class AutoBuilderMod implements ClientModInitializer {
    public static Config CONFIG;
    public static BuildController CONTROLLER;
    public static Guard GUARD;
    /** Text for the next sign you place by hand (/autobuild signtext a|b|c|d). */
    private static String[] manualSignText;
    private static AbstractSignEditScreen pendingSign;
    private static KeyBinding menuKey;
    private static boolean openMenu;

    @Override
    public void onInitializeClient() {
        CONFIG = Config.load();
        CONTROLLER = new BuildController(CONFIG);
        GUARD = new Guard(CONFIG);

        menuKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.autobuilder.menu", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_K, "category.autobuilder"));

        HudRenderCallback.EVENT.register((ctx, tick) -> {
            var mc = MinecraftClient.getInstance();
            if (mc.player == null || mc.options.hudHidden || mc.currentScreen instanceof AutoBuildScreen) return;
            if (!CONTROLLER.isRunning() && !CONTROLLER.isFinding()) return;
            int w = 220;
            AutoBuildScreen.drawProgress(ctx, mc.textRenderer, (ctx.getScaledWindowWidth() - w) / 2, 4, w, CONTROLLER);
        });

        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            while (menuKey.wasPressed()) mc.setScreen(new AutoBuildScreen());
            if (openMenu && mc.currentScreen == null) { openMenu = false; mc.setScreen(new AutoBuildScreen()); }
            if (pendingSign != null) fillSign(mc);
            try {
                GUARD.tick(CONTROLLER);
                if (!GUARD.busy()) CONTROLLER.tick();
            }
            catch (NoClassDefFoundError e) { msg("§cBaritone (API jar) isn't installed."); CONTROLLER.phase = BuildController.Phase.IDLE; }
            catch (RuntimeException e) {
                // Never take the game down: report, stop the job, keep playing.
                msg("§cAutoBuilder hit an error and stopped: " + e);
                e.printStackTrace();
                try { CONTROLLER.stop(); GUARD.stopTasks(); } catch (RuntimeException ignored) {}
            }
        });

        ScreenEvents.AFTER_INIT.register((mc, screen, w, h) -> {
            if (screen instanceof AbstractSignEditScreen s) pendingSign = s;
            if (screen instanceof net.minecraft.client.gui.screen.TitleScreen
                    || screen instanceof net.minecraft.client.gui.screen.multiplayer.MultiplayerScreen) {
                net.fabricmc.fabric.api.client.screen.v1.Screens.getButtons(screen).add(
                        net.minecraft.client.gui.widget.ButtonWidget.builder(Text.literal("AutoBuilder servers"),
                                b -> mc.setScreen(new ServerPickerScreen(screen))).dimensions(4, 4, 120, 20).build());
            }
        });

        ClientCommandRegistrationCallback.EVENT.register((d, reg) -> d.register(literal("autobuild")
                .executes(c -> { openMenu = true; return 1; })
                .then(literal("menu").executes(c -> { openMenu = true; return 1; }))
                .then(literal("list").executes(c -> { listFiles(); return 1; }))
                .then(literal("load").then(argument("file", StringArgumentType.greedyString()).executes(c -> {
                    load(StringArgumentType.getString(c, "file")); return 1; })))
                .then(literal("start").executes(c -> { CONTROLLER.start(MinecraftClient.getInstance().player.getBlockPos()); return 1; })
                        .then(argument("x", IntegerArgumentType.integer()).then(argument("y", IntegerArgumentType.integer())
                                .then(argument("z", IntegerArgumentType.integer()).executes(c -> {
                                    CONTROLLER.start(new BlockPos(IntegerArgumentType.getInteger(c, "x"),
                                            IntegerArgumentType.getInteger(c, "y"), IntegerArgumentType.getInteger(c, "z")));
                                    return 1; })))))
                .then(literal("hide").executes(c -> { CONTROLLER.hide(null); return 1; })
                        .then(argument("y", IntegerArgumentType.integer(-60, 300)).executes(c -> {
                            CONTROLLER.hide(IntegerArgumentType.getInteger(c, "y")); return 1; })))
                .then(literal("guard")
                        .then(literal("on").executes(c -> { CONFIG.guardEnabled = true; CONFIG.save(); msg("§aGuard on."); return 1; }))
                        .then(literal("off").executes(c -> { CONFIG.guardEnabled = false; CONFIG.save(); GUARD.stopTasks(); msg("§eGuard off."); return 1; })))
                .then(literal("friend").then(argument("name", StringArgumentType.word()).executes(c -> {
                    String n = StringArgumentType.getString(c, "name");
                    if (CONFIG.friends.removeIf(f -> f.equalsIgnoreCase(n))) msg("§eRemoved " + n + " from friends.");
                    else { CONFIG.friends.add(n); msg("§a" + n + " won't make you leave."); }
                    CONFIG.save(); return 1; })))
                .then(literal("stop").executes(c -> { CONTROLLER.stop(); GUARD.stopTasks(); return 1; }))
                .then(literal("materials").executes(c -> { CONTROLLER.printMaterials(); return 1; }))
                .then(literal("buy").executes(c -> { CONTROLLER.buyOnly(); return 1; }))
                .then(literal("cap").then(argument("price", DoubleArgumentType.doubleArg(0)).executes(c -> {
                    CONFIG.maxUnitPrice = DoubleArgumentType.getDouble(c, "price"); CONFIG.save();
                    msg(CONFIG.maxUnitPrice == 0 ? "§aPrice cap off." : "§aMax price per item: $" + AuctionBuyer.fmt(CONFIG.maxUnitPrice));
                    return 1; })))
                .then(literal("budget").then(argument("total", DoubleArgumentType.doubleArg(0)).executes(c -> {
                    CONFIG.maxTotalSpend = DoubleArgumentType.getDouble(c, "total"); CONFIG.save();
                    msg(CONFIG.maxTotalSpend == 0 ? "§aBudget off." : "§aMax spend per build: $" + AuctionBuyer.fmt(CONFIG.maxTotalSpend));
                    return 1; })))
                .then(literal("signtext").then(argument("lines", StringArgumentType.greedyString()).executes(c -> {
                    manualSignText = Arrays.copyOf(StringArgumentType.getString(c, "lines").split("\\|", 4), 4);
                    msg("§aNext sign you place gets that text. Use | between lines.");
                    return 1; })))
        ));
    }

    /** Clickable list of schematic files in chat. */
    private static void listFiles() {
        File[] fs = AutoBuildScreen.schematicDir().listFiles(File::isFile);
        if (fs == null || fs.length == 0) { msg("§7No files in " + AutoBuildScreen.schematicDir().getPath()); return; }
        Arrays.sort(fs);
        msg("§eClick a schematic to load it:");
        var p = MinecraftClient.getInstance().player;
        for (File f : fs) {
            String n = f.getName();
            p.sendMessage(Text.literal("  §b▶ " + n).styled(st -> st
                    .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/autobuild load " + n))
                    .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Text.literal("Load " + n)))), false);
        }
    }

    public static void load(String name) {
        File dir = new File(MinecraftClient.getInstance().runDirectory, "schematics");
        File f = new File(dir, name);
        if (!f.exists()) for (String ext : new String[]{".litematic", ".schem", ".schematic"}) {
            if (new File(dir, name + ext).exists()) { f = new File(dir, name + ext); break; }
        }
        if (!f.exists()) { msg("§cNot found: " + f.getPath()); return; }
        try {
            CONTROLLER.data = SchematicData.load(f);
            CONTROLLER.origin = null;
            var s = CONTROLLER.data.schematic;
            msg("§aLoaded " + f.getName() + " (" + s.widthX() + "x" + s.heightY() + "x" + s.lengthZ() + ", "
                    + CONTROLLER.data.signs.size() + " signs). Stand where the corner goes and run /autobuild start");
        } catch (NoClassDefFoundError e) {
            msg("§cBaritone (API jar) isn't installed.");
        } catch (Exception e) {
            msg("§cCouldn't load: " + e.getMessage());
        }
    }

    /** Fills a sign edit screen with schematic text (or /autobuild signtext) and closes it, which sends the text. */
    private static void fillSign(MinecraftClient mc) {
        AbstractSignEditScreen screen = pendingSign;
        pendingSign = null;
        if (mc.currentScreen != screen) return;
        SignEditScreenAccessor acc = (SignEditScreenAccessor) screen;
        if (!acc.autobuilder$isFront()) return;
        BlockPos pos = acc.autobuilder$getBlockEntity().getPos();

        String[] text = null;
        BuildController c = CONTROLLER;
        if (c.data != null && c.origin != null && c.phase != BuildController.Phase.IDLE)
            text = c.data.signs.get(pos.subtract(c.origin));
        if (text == null && manualSignText != null) { text = manualSignText; manualSignText = null; }
        if (text == null) {
            if (c.phase != BuildController.Phase.IDLE) screen.close(); // blank sign during a build: don't block Baritone
            return;
        }
        String[] msgs = acc.autobuilder$getMessages();
        for (int i = 0; i < 4 && i < msgs.length; i++) msgs[i] = text[i] == null ? "" : text[i];
        screen.close();
    }

    public static void msg(String s) {
        var p = MinecraftClient.getInstance().player;
        if (p != null) p.sendMessage(Text.literal("§8[§bAutoBuild§8] §r" + s), false);
    }
}
