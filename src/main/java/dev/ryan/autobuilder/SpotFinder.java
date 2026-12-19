package dev.ryan.autobuilder;

import baritone.api.BaritoneAPI;
import baritone.api.IBaritone;
import baritone.api.pathing.goals.GoalXZ;
import baritone.api.pathing.goals.GoalYLevel;
import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.ingame.HandledScreen;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.fluid.Fluids;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.Heightmap;

import java.util.Locale;
import java.util.function.Consumer;

/**
 * /rtp somewhere, make sure nobody is around and it's not ocean, dig down with Baritone,
 * then check the build area is solid rock (no caves, lava, water). Moves sideways or
 * re-teleports if the spot is bad.
 */
public class SpotFinder {
    private enum Step { IDLE, RTP, WAIT_TP, SETTLE, CHECK_SURFACE, DIG, CHECK_AREA, SHIFT }

    private final MinecraftClient mc = MinecraftClient.getInstance();
    private final Config cfg;
    private Step step = Step.IDLE;
    private int wait, timeout, rtpTries, shifts, w, h, l, targetY;
    private Vec3d beforeTp;
    private int lastMenuSync = -1, menuClicks;
    private Consumer<BlockPos> onFound;

    public SpotFinder(Config cfg) { this.cfg = cfg; }

    public String status() {
        return switch (step) {
            case RTP, WAIT_TP, SETTLE -> "Teleporting (try " + rtpTries + ")";
            case CHECK_SURFACE, CHECK_AREA -> "Checking spot";
            case DIG -> "Digging down to Y " + targetY;
            case SHIFT -> "Moving to a better spot";
            default -> "";
        };
    }

    /** True once we've started digging (before that, a nearby player just means /rtp again). */
    public boolean isDigging() { return step == Step.DIG || step == Step.CHECK_AREA || step == Step.SHIFT; }

    public boolean isActive() { return step != Step.IDLE; }

    /** size = schematic width/height/length. onFound gets the build corner. */
    public void start(int w, int h, int l, Consumer<BlockPos> onFound) {
        this.w = w; this.h = h; this.l = l; this.onFound = onFound;
        rtpTries = 0;
        step = Step.RTP;
        AutoBuilderMod.msg("§7Looking for a hidden spot " + w + "x" + h + "x" + l + "...");
    }

    public void stop() {
        step = Step.IDLE;
        try { baritone().getPathingBehavior().cancelEverything(); } catch (Throwable ignored) {}
    }

    private IBaritone baritone() { return BaritoneAPI.getProvider().getPrimaryBaritone(); }

    public void tick() {
        if (step == Step.IDLE || mc.player == null || mc.world == null) return;
        if (wait > 0) { wait--; return; }

        switch (step) {
            case RTP -> {
                if (++rtpTries > cfg.rtpAttempts) { fail("no good spot after " + cfg.rtpAttempts + " teleports"); return; }
                AutoBuilderMod.msg("§7/" + rtpCommand() + " (try " + rtpTries + ")");
                beforeTp = mc.player.getPos();
                lastMenuSync = -1; menuClicks = 0;
                mc.player.networkHandler.sendChatCommand(rtpCommand());
                step = Step.WAIT_TP; timeout = 20 * 40; wait = 10;
            }
            case WAIT_TP -> {
                clickRtpMenu();
                if (mc.player.getPos().distanceTo(beforeTp) > 200) {
                    if (mc.currentScreen instanceof HandledScreen<?>) mc.player.closeHandledScreen();
                    step = Step.SETTLE; wait = 60;           // let chunks load
                } else if (--timeout <= 0) {
                    AutoBuilderMod.msg("§eTeleport didn't happen, waiting for cooldown...");
                    rtpTries--;                              // don't count a cooldown as a try
                    step = Step.RTP; wait = cfg.rtpCooldownSeconds * 20;
                }
            }
            case SETTLE -> step = Step.CHECK_SURFACE;
            case CHECK_SURFACE -> {
                if (playerNearby()) { retryRtp("another player is nearby"); return; }
                String far = coordProblem();
                if (far != null) { retryRtp(far); return; }
                String base = baseNearby();
                if (base != null) { retryRtp(base); return; }
                BlockPos feet = mc.player.getBlockPos();
                int surface = mc.world.getTopY(Heightmap.Type.MOTION_BLOCKING, feet.getX(), feet.getZ());
                BlockState top = mc.world.getBlockState(new BlockPos(feet.getX(), surface - 1, feet.getZ()));
                if (!top.getFluidState().isEmpty()) { retryRtp("landed on water/lava"); return; }
                // Keep at least 12 blocks of rock above the top of the build.
                targetY = Math.min(cfg.hideY, surface - h - 12);
                int floor = mc.world.getBottomY() + 5;
                if (targetY < floor) targetY = floor;
                if (targetY + h + 12 > surface) { retryRtp("not deep enough here"); return; }
                shifts = 0;
                dig();
            }
            case DIG -> {
                if (baritone().getCustomGoalProcess().isActive()) { wait = 20; return; }
                if (Math.abs(mc.player.getBlockY() - targetY) > 2) {
                    retryRtp("couldn't dig down (Y " + mc.player.getBlockY() + ")"); return;
                }
                step = Step.CHECK_AREA; wait = 20;
            }
            case CHECK_AREA -> {
                if (playerNearby()) { retryRtp("another player is nearby"); return; }
                String base = baseNearby();
                if (base != null) { retryRtp(base + " underground"); return; }
                String bad = checkArea(mc.player.getBlockPos());
                if (bad == null) {
                    BlockPos corner = mc.player.getBlockPos();
                    AutoBuilderMod.msg("§aHidden spot found at " + corner.toShortString() + ". Write it down!");
                    step = Step.IDLE;
                    onFound.accept(corner);
                } else if (++shifts <= 3) {
                    AutoBuilderMod.msg("§7Spot no good (" + bad + "), moving over...");
                    BlockPos p = mc.player.getBlockPos();
                    int dx = (shifts % 2 == 0 ? 1 : -1) * (Math.max(w, l) + 2 * cfg.hideMargin + 8);
                    baritone().getCustomGoalProcess().setGoalAndPath(new GoalXZ(p.getX() + dx, p.getZ() + dx));
                    step = Step.SHIFT; wait = 20;
                } else retryRtp(bad);
            }
            case SHIFT -> {
                if (baritone().getCustomGoalProcess().isActive()) { wait = 20; return; }
                dig();
            }
            default -> {}
        }
    }

    private void dig() {
        baritone().getCustomGoalProcess().setGoalAndPath(new GoalYLevel(targetY));
        step = Step.DIG; wait = 20;
    }

    private void retryRtp(String why) {
        AutoBuilderMod.msg("§7" + why + " — teleporting again.");
        try { baritone().getPathingBehavior().cancelEverything(); } catch (Throwable ignored) {}
        step = Step.RTP; wait = cfg.rtpCooldownSeconds * 20;
    }

    private void fail(String why) {
        AutoBuilderMod.msg("§cCouldn't find a spot: " + why);
        step = Step.IDLE;
    }

    /** null = coords OK. */
    private String coordProblem() {
        if (cfg.minCoord <= 0) return null;
        int x = Math.abs(mc.player.getBlockX()), z = Math.abs(mc.player.getBlockZ());
        boolean ok = cfg.minCoordBothAxes ? (x >= cfg.minCoord && z >= cfg.minCoord) : (x >= cfg.minCoord || z >= cfg.minCoord);
        return ok ? null : "too close to spawn (" + mc.player.getBlockX() + ", " + mc.player.getBlockZ() + "), need ±" + cfg.minCoord;
    }

    private static final java.util.Set<net.minecraft.block.entity.BlockEntityType<?>> PLAYER_MADE = java.util.Set.of(
            net.minecraft.block.entity.BlockEntityType.CHEST, net.minecraft.block.entity.BlockEntityType.TRAPPED_CHEST,
            net.minecraft.block.entity.BlockEntityType.BARREL, net.minecraft.block.entity.BlockEntityType.FURNACE,
            net.minecraft.block.entity.BlockEntityType.BLAST_FURNACE, net.minecraft.block.entity.BlockEntityType.SMOKER,
            net.minecraft.block.entity.BlockEntityType.HOPPER, net.minecraft.block.entity.BlockEntityType.DROPPER,
            net.minecraft.block.entity.BlockEntityType.DISPENSER, net.minecraft.block.entity.BlockEntityType.SHULKER_BOX,
            net.minecraft.block.entity.BlockEntityType.ENDER_CHEST, net.minecraft.block.entity.BlockEntityType.BED,
            net.minecraft.block.entity.BlockEntityType.SIGN, net.minecraft.block.entity.BlockEntityType.HANGING_SIGN,
            net.minecraft.block.entity.BlockEntityType.BANNER, net.minecraft.block.entity.BlockEntityType.BEACON,
            net.minecraft.block.entity.BlockEntityType.BREWING_STAND, net.minecraft.block.entity.BlockEntityType.ENCHANTING_TABLE,
            net.minecraft.block.entity.BlockEntityType.CRAFTER, net.minecraft.block.entity.BlockEntityType.COMPARATOR,
            net.minecraft.block.entity.BlockEntityType.JUKEBOX, net.minecraft.block.entity.BlockEntityType.CONDUIT);

    /** null = no base nearby. Counts player-made block entities + frames/armor stands in loaded chunks. */
    private String baseNearby() {
        int cx = mc.player.getBlockX() >> 4, cz = mc.player.getBlockZ() >> 4, r = cfg.baseCheckChunks, count = 0;
        BlockPos first = null;
        for (int x = cx - r; x <= cx + r; x++)
            for (int z = cz - r; z <= cz + r; z++) {
                var chunk = mc.world.getChunkManager().getWorldChunk(x, z);
                if (chunk == null) continue;
                for (var be : chunk.getBlockEntities().values()) {
                    if (!PLAYER_MADE.contains(be.getType())) continue;
                    // Our own build area doesn't exist yet here, so anything counts.
                    count++;
                    if (first == null) first = be.getPos();
                }
            }
        for (var e : mc.world.getEntities()) {
            if (e instanceof net.minecraft.entity.decoration.ArmorStandEntity
                    || e instanceof net.minecraft.entity.decoration.ItemFrameEntity
                    || e instanceof net.minecraft.entity.vehicle.ChestMinecartEntity && e.getY() > 40) {
                if (e.squaredDistanceTo(mc.player) < (r * 16.0) * (r * 16.0)) { count++; if (first == null) first = e.getBlockPos(); }
            }
        }
        return count >= cfg.baseBlockLimit ? "base nearby (" + count + " player blocks, e.g. at " + first.toShortString() + ")" : null;
    }

    private boolean playerNearby() {
        for (PlayerEntity p : mc.world.getPlayers())
            if (p != mc.player && p.squaredDistanceTo(mc.player) < (double) cfg.hidePlayerRadius * cfg.hidePlayerRadius) return true;
        return false;
    }

    /** null = good. Checks the build box plus a margin of rock on every side. */
    private String checkArea(BlockPos corner) {
        int m = cfg.hideMargin, air = 0, total = 0;
        BlockPos.Mutable p = new BlockPos.Mutable();
        for (int x = -m; x < w + m; x++)
            for (int y = -m; y < h + m; y++)
                for (int z = -m; z < l + m; z++) {
                    p.set(corner.getX() + x, corner.getY() + y, corner.getZ() + z);
                    if (!mc.world.isChunkLoaded(p.getX() >> 4, p.getZ() >> 4)) return "area not loaded";
                    BlockState st = mc.world.getBlockState(p);
                    if (st.getFluidState().isOf(Fluids.LAVA) || st.getFluidState().isOf(Fluids.FLOWING_LAVA)) return "lava nearby";
                    if (!st.getFluidState().isEmpty()) return "water nearby";
                    if (st.isOf(net.minecraft.block.Blocks.SPAWNER) || st.isOf(net.minecraft.block.Blocks.CHEST)
                            || st.isOf(net.minecraft.block.Blocks.RAIL)) return "dungeon/mineshaft nearby";
                    total++;
                    if (st.isAir()) air++;
                }
        // Our own dig tunnel adds a little air; anything more is a cave people walk through.
        if (total > 0 && air * 100 / total > cfg.hideMaxAirPercent) return "cave nearby";
        return null;
    }

    /** e.g. "rtp west" — DonutSMP takes the region as an argument. */
    private String rtpCommand() {
        String arg = switch (cfg.rtpRegion) {
            case "NA West" -> "west";
            case "NA East" -> "east";
            case "EU" -> "eu west";
            case "Asia" -> "asia";
            default -> "";
        };
        return arg.isEmpty() ? cfg.rtpCommand : cfg.rtpCommand + " " + arg;
    }

    /** Does an item name (+ hover text) match the chosen region? */
    static boolean matchesRegion(String text, String region) {
        String t = text.toLowerCase(Locale.ROOT), r = region.toLowerCase(Locale.ROOT);
        boolean na = t.contains("na") || t.contains("us") || t.contains("america") || t.contains("north");
        return switch (r) {
            case "na west" -> t.contains("west") && !t.contains("eu") && (na || !t.contains("asia"));
            case "na east" -> t.contains("east") && !t.contains("eu") && !t.contains("asia");
            case "eu" -> t.contains("eu");
            case "asia" -> t.contains("asia");
            default -> false;
        };
    }

    /**
     * DonutSMP's /rtp can open menus (region, then dimension). On each new menu click the
     * chosen region if it's there, otherwise Overworld, otherwise a grass block.
     */
    private void clickRtpMenu() {
        if (!(mc.currentScreen instanceof HandledScreen<?>) || menuClicks >= 3) return;
        ScreenHandler hnd = mc.player.currentScreenHandler;
        if (hnd.syncId == lastMenuSync) return;
        int region = -1, world = -1, grass = -1;
        int top = hnd.slots.size() - 36; // skip the player's own inventory
        for (int s = 0; s < top; s++) {
            ItemStack st = hnd.getSlot(s).getStack();
            if (st.isEmpty()) continue;
            StringBuilder text = new StringBuilder(st.getName().getString());
            var lore = st.get(net.minecraft.component.DataComponentTypes.LORE);
            if (lore != null) lore.lines().forEach(l -> text.append(' ').append(l.getString()));
            if (region < 0 && matchesRegion(text.toString(), cfg.rtpRegion)) region = s;
            if (world < 0 && st.getName().getString().toLowerCase(Locale.ROOT).contains(cfg.rtpMenuChoice.toLowerCase(Locale.ROOT))) world = s;
            if (grass < 0 && st.isOf(Items.GRASS_BLOCK)) grass = s;
        }
        int pick = region >= 0 ? region : world >= 0 ? world : grass;
        if (pick < 0) return;
        mc.interactionManager.clickSlot(hnd.syncId, pick, 0, SlotActionType.PICKUP, mc.player);
        lastMenuSync = hnd.syncId;
        menuClicks++;
        timeout = Math.max(timeout, 20 * 30);
    }
}
