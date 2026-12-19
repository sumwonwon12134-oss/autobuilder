package dev.ryan.autobuilder;

import baritone.api.BaritoneAPI;
import baritone.api.IBaritone;
import baritone.api.Settings;
import baritone.api.pathing.goals.GoalNear;
import baritone.api.process.IBuilderProcess;
import net.minecraft.block.*;
import net.minecraft.client.MinecraftClient;
import net.minecraft.item.Item;
import net.minecraft.item.Items;
import net.minecraft.state.property.Properties;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;

import java.util.*;

/** Runs the whole job: buy -> build (Baritone clears + places) -> buy more if it runs out -> redstone fixups. */
public class BuildController {
    public enum Phase { IDLE, PREP_BUY, BUY, BUILD, FIXUP, ENTITIES, SEAL_BUY, SEAL, SELL }

    private final MinecraftClient mc = MinecraftClient.getInstance();
    private final Config cfg;
    private final AuctionBuyer buyer;
    private final SpotFinder finder;
    public final TunnelTracker tunnel = new TunnelTracker();
    private boolean hidden;
    private Map<BlockPos, BlockState> sealBlocks;

    public SchematicData data;
    public BlockPos origin;
    public Phase phase = Phase.IDLE;
    private boolean buildStarted;
    private int wait, fixIndex, fixClicksLeft, buyRounds;
    private boolean walking;

    public BuildController(Config cfg) {
        this.cfg = cfg;
        this.buyer = new AuctionBuyer(cfg);
        this.finder = new SpotFinder(cfg);
    }

    private boolean hiddenStart;
    private int progressTimer;
    private float progress;
    public float fixProgress() { return data == null || data.fixups.isEmpty() ? 1 : fixIndex / (float) data.fixups.size(); }

    /** 0..1 share of schematic blocks placed (updated every 2 s while running). */
    public float progress() {
        if (data == null || origin == null || mc.world == null) return 0;
        if (progressTimer-- <= 0) {
            progressTimer = 40;
            int[] p = data.progress(mc.world, origin);
            progress = p[1] == 0 ? 1 : p[0] / (float) p[1];
        }
        return progress;
    }

    public String status() {
        if (finder.isActive()) return "Finding hidden spot: " + finder.status();
        return switch (phase) {
            case BUY -> buyOnlyMode ? "Buying: " + buyer.status() : "Buying from /ah: " + buyer.status();
            case BUILD -> "Building";
            case FIXUP -> "Setting redstone/crafters " + fixIndex + "/" + data.fixups.size();
            case ENTITIES -> "Placing entities " + entIndex + "/" + data.entities.size();
            case SEAL_BUY -> "Buying blocks to seal tunnel: " + buyer.status();
            case SEAL -> "Sealing tunnel (" + sealBlocks.size() + " blocks)";
            case PREP_BUY -> "Buying temporary blocks: " + buyer.status();
            case SELL -> "Selling leftovers (/sell round " + sellRound + ")";
            default -> data == null ? "No schematic loaded" : "Idle";
        };
    }

    public double spent() { return buyer.spent; }
    public boolean isFinding() { return finder.isActive(); }

    public boolean isRunning() { return phase != Phase.IDLE || finder.isDigging(); }
    public boolean isBuyingOrFinding() { return phase == Phase.BUY || phase == Phase.PREP_BUY || phase == Phase.SEAL_BUY || phase == Phase.SELL || finder.isActive(); }

    /** /rtp, dig down, find solid rock, then build there. */
    public void hide(Integer y) {
        if (data == null) { AutoBuilderMod.msg("§cLoad a schematic first: /autobuild load <file>"); return; }
        if (y != null) { cfg.hideY = y; cfg.save(); }
        applyBaritoneSettings();
        phase = Phase.IDLE;
        tunnel.reset();
        hidden = true;
        buyer.spent = 0; buyer.boughtTypes.clear();
        int shortTemp = cfg.tempBlocks - throwawayCount();
        if (shortTemp > 0) {
            AutoBuilderMod.msg("§7Buying " + shortTemp + " temporary blocks first...");
            buyer.start(Map.of(Items.COBBLESTONE, shortTemp));
            phase = Phase.PREP_BUY;
        } else startFinder();
    }

    private void startFinder() {
        phase = Phase.IDLE;
        var s = data.schematic;
        finder.start(s.widthX(), s.heightY(), s.lengthZ(), corner -> { hiddenStart = true; start(corner); });
    }

    private static final List<Item> THROWAWAY = List.of(Items.COBBLESTONE, Items.COBBLED_DEEPSLATE, Items.DIRT, Items.NETHERRACK, Items.STONE);

    private int throwawayCount() {
        int n = 0;
        for (Item it : THROWAWAY) n += mc.player.getInventory().count(it);
        return n;
    }

    private IBaritone baritone() { return BaritoneAPI.getProvider().getPrimaryBaritone(); }
    private IBuilderProcess builder() { return baritone().getBuilderProcess(); }

    // ---------- commands ----------

    public void start(BlockPos at) {
        if (data == null) { AutoBuilderMod.msg("§cLoad a schematic first: /autobuild load <file>"); return; }
        origin = at;
        if (!finder.isActive() && !hiddenStart) {
            tunnel.reset(); hidden = false;
            buyer.spent = 0; buyer.boughtTypes.clear();
        }
        hiddenStart = false;
        var sz = data.schematic;
        tunnel.setBuildBox(new net.minecraft.util.math.BlockBox(at.getX(), at.getY(), at.getZ(),
                at.getX() + sz.widthX() - 1, at.getY() + sz.heightY() - 1, at.getZ() + sz.lengthZ() - 1));
        applyBaritoneSettings();
        buyRounds = 0; buildStarted = false;
        AutoBuilderMod.msg("§aStarting " + data.name + " at " + origin.toShortString());
        startBuying();
    }

    public void buyOnly() {
        if (data == null) { AutoBuilderMod.msg("§cLoad a schematic first."); return; }
        if (origin == null) origin = mc.player.getBlockPos();
        buyer.spent = 0;
        buyer.start(toBuy());
        phase = Phase.BUY; buildStarted = true; // don't start Baritone after
        buyOnlyMode = true;
    }
    private boolean buyOnlyMode;

    public void stop() {
        buyer.stop();
        finder.stop();
        try { baritone().getPathingBehavior().cancelEverything(); } catch (Throwable ignored) {}
        phase = Phase.IDLE; buyOnlyMode = false;
        AutoBuilderMod.msg("§7Stopped.");
    }

    /** "Item  have / need" lines, biggest first. */
    public List<String> materialLines() {
        List<String> out = new ArrayList<>();
        if (data == null || mc.world == null) return out;
        BlockPos o = origin != null ? origin : mc.player.getBlockPos();
        data.remaining(mc.world, o).entrySet().stream().sorted((a, b) -> b.getValue() - a.getValue()).forEach(e -> {
            int have = mc.player.getInventory().count(e.getKey());
            out.add((have >= e.getValue() ? "§a" : "§c") + e.getKey().getName().getString() + " §7" + have + " / " + e.getValue());
        });
        return out;
    }

    public void printMaterials() {
        if (data == null) { AutoBuilderMod.msg("§cLoad a schematic first."); return; }
        BlockPos o = origin != null ? origin : mc.player.getBlockPos();
        Map<Item, Integer> rem = data.remaining(mc.world, o);
        if (rem.isEmpty()) { AutoBuilderMod.msg("§aNothing missing."); return; }
        AutoBuilderMod.msg("§6Still needed (have / need):");
        rem.entrySet().stream().sorted((a, b) -> b.getValue() - a.getValue()).forEach(e ->
                AutoBuilderMod.msg(" §f" + e.getKey().getName().getString() + " §7" +
                        mc.player.getInventory().count(e.getKey()) + " / " + e.getValue()));
    }

    // ---------- tick ----------

    public void tick() {
        if (finder.isActive() || phase == Phase.BUY || phase == Phase.BUILD || phase == Phase.FIXUP || phase == Phase.ENTITIES) tunnel.tick();
        if (finder.isActive()) { finder.tick(); return; }
        if (phase == Phase.IDLE || mc.player == null || mc.world == null) return;
        if (wait > 0) { wait--; return; }

        switch (phase) {
            case BUY -> {
                buyer.tick();
                if (!buyer.isDone()) return;
                if (buyOnlyMode) { AutoBuilderMod.msg("§aDone buying. Spent $" + AuctionBuyer.fmt(buyer.spent)); phase = Phase.IDLE; buyOnlyMode = false; return; }
                if (buyer.outOfSpace) AutoBuilderMod.msg("§eInventory full — building with what I have, will buy more after.");
                phase = Phase.BUILD; wait = 10;
                if (!buildStarted) { builder().build(data.name, data.schematic, origin); buildStarted = true; }
                else if (builder().isPaused()) builder().resume();
                else if (!builder().isActive()) builder().build(data.name, data.schematic, origin);
            }
            case BUILD -> {
                IBuilderProcess b = builder();
                if (b.isPaused()) {
                    // Baritone pauses when it runs out of a block.
                    Map<Item, Integer> need = toBuy();
                    need.keySet().removeAll(buyer.failedItems());
                    if (need.isEmpty() || ++buyRounds > 50) {
                        AutoBuilderMod.msg("§cBuild paused and I can't buy what's missing:");
                        printMaterials();
                        phase = Phase.IDLE; return;
                    }
                    startBuying();
                } else if (!b.isActive()) {
                    AutoBuilderMod.msg("§aBlocks placed. Setting redstone/note blocks...");
                    phase = Phase.FIXUP; fixIndex = 0; fixClicksLeft = -1; walking = false;
                } else wait = 20;
            }
            case FIXUP -> tickFixup();
            case ENTITIES -> tickEntities();
            case SEAL_BUY -> {
                buyer.tick();
                if (buyer.isDone()) startSealBuild();
            }
            case SEAL -> {
                IBuilderProcess b = builder();
                if (b.isPaused()) {
                    AutoBuilderMod.msg("§cRan out of blocks to seal the tunnel. Missing:");
                    sealShort().forEach((it, n) -> AutoBuilderMod.msg(" §f" + it.getName().getString() + " §7x" + n));
                    phase = Phase.IDLE;
                } else if (!b.isActive()) {
                    AutoBuilderMod.msg("§a§lTunnel sealed. §7" + sealBlocks.size() + " blocks put back. Base: "
                            + origin.toShortString() + (cfg.homeName.isEmpty() ? "" : " (/home " + cfg.homeName + ")"));
                    set(BaritoneAPI.getSettings(), "acceptablethrowawayitems", new ArrayList<>(THROWAWAY));
                    afterJob();
                } else wait = 20;
            }
            case PREP_BUY -> {
                buyer.tick();
                if (buyer.isDone()) startFinder();
            }
            case SELL -> tickSell();
            default -> {}
        }
    }

    // ---------- selling leftovers ----------
    private static final Set<Item> JUNK = Set.of(Items.COBBLESTONE, Items.COBBLED_DEEPSLATE, Items.DIRT, Items.GRAVEL,
            Items.TUFF, Items.ANDESITE, Items.DIORITE, Items.GRANITE, Items.DEEPSLATE, Items.STONE, Items.NETHERRACK,
            Items.SAND, Items.CALCITE, Items.SMOOTH_BASALT);
    private int sellRound, sellTimer;

    private void afterJob() {
        phase = Phase.IDLE;
        if (!cfg.sellLeftovers || sellableSlots().isEmpty()) return;
        AutoBuilderMod.msg("§7Selling leftover blocks with /sell...");
        phase = Phase.SELL; sellRound = 0; sellTimer = 0;
    }

    private boolean sellable(net.minecraft.item.ItemStack st) {
        if (st.isEmpty() || !(st.getItem() instanceof net.minecraft.item.BlockItem bi)) return false;
        if (bi.getBlock() instanceof net.minecraft.block.ShulkerBoxBlock || st.isOf(Items.ENDER_CHEST)) return false;
        return JUNK.contains(st.getItem()) || buyer.boughtTypes.contains(st.getItem());
    }

    /** Inventory indexes (0-35) holding things to sell. */
    private List<Integer> sellableSlots() {
        List<Integer> out = new ArrayList<>();
        for (int i = 0; i < 36; i++) if (sellable(mc.player.getInventory().getStack(i))) out.add(i);
        return out;
    }

    private void tickSell() {
        var screen = mc.currentScreen;
        if (!(screen instanceof net.minecraft.client.gui.screen.ingame.GenericContainerScreen gs)) {
            if (sellableSlots().isEmpty() || sellRound >= 5) {
                AutoBuilderMod.msg("§a§lAll done. §7Spent $" + AuctionBuyer.fmt(buyer.spent) + ", leftovers sold.");
                phase = Phase.IDLE; return;
            }
            if (sellTimer-- > 0) return;
            mc.player.networkHandler.sendChatCommand("sell");
            sellRound++; sellTimer = 60; wait = cfg.actionDelayTicks;
            return;
        }
        var h = gs.getScreenHandler();
        int chest = h.getRows() * 9;
        boolean moved = false;
        for (int s = chest; s < chest + 36 && s < h.slots.size(); s++) {
            if (!sellable(h.getSlot(s).getStack())) continue;
            boolean room = false;
            for (int c = 0; c < chest; c++) if (h.getSlot(c).getStack().isEmpty()) { room = true; break; }
            if (!room) break;
            mc.interactionManager.clickSlot(h.syncId, s, 0, net.minecraft.screen.slot.SlotActionType.QUICK_MOVE, mc.player);
            moved = true;
        }
        if (moved) { wait = cfg.actionDelayTicks; return; }
        mc.player.closeHandledScreen();   // closing the /sell chest sells what's in it
        sellTimer = 20; wait = 20;
    }

    private void startBuying() {
        Map<Item, Integer> need = toBuy();
        buyer.start(need);
        phase = Phase.BUY;
        if (!need.isEmpty()) AutoBuilderMod.msg("§7Buying " + need.size() + " item types from /ah...");
    }

    /** Missing blocks minus what's already in inventory. */
    private Map<Item, Integer> toBuy() {
        Map<Item, Integer> out = new LinkedHashMap<>();
        data.remaining(mc.world, origin).forEach((it, n) -> {
            int short_ = n - mc.player.getInventory().count(it);
            if (short_ > 0) out.put(it, short_);
        });
        int shortTemp = cfg.tempBlocks - throwawayCount();
        if (shortTemp > 0) out.merge(Items.COBBLESTONE, shortTemp, Integer::sum);
        return out;
    }

    // ---------- tunnel sealing ----------

    private void beginSeal() {
        if (!cfg.homeName.isEmpty()) mc.player.networkHandler.sendChatCommand("sethome " + cfg.homeName);
        sealBlocks = new LinkedHashMap<>();
        tunnel.broken.forEach((pos, st) -> {
            BlockState r = TunnelTracker.refill(st);
            if (r != null && r.getBlock().asItem() != net.minecraft.item.Items.AIR) sealBlocks.put(pos, r);
        });
        if (sealBlocks.isEmpty()) return;
        AutoBuilderMod.msg("§7Sealing the tunnel: " + sealBlocks.size() + " blocks to put back.");
        buyer.start(sealShort());
        phase = Phase.SEAL_BUY;
    }

    /** Seal blocks still needed minus inventory. */
    private Map<Item, Integer> sealShort() {
        Map<Item, Integer> need = new LinkedHashMap<>();
        sealBlocks.forEach((pos, st) -> {
            if (mc.world.getBlockState(pos).getBlock() != st.getBlock()) need.merge(st.getBlock().asItem(), 1, Integer::sum);
        });
        need.replaceAll((it, n) -> n - mc.player.getInventory().count(it));
        need.values().removeIf(n -> n <= 0);
        return need;
    }

    private void startSealBuild() {
        // Anything we couldn't buy: use a look-alike that's in the inventory.
        Map<Item, Integer> left = new HashMap<>();
        for (BlockState st : sealBlocks.values()) left.putIfAbsent(st.getBlock().asItem(), 0);
        left.replaceAll((it, z) -> mc.player.getInventory().count(it));
        for (var e : sealBlocks.entrySet()) {
            Item it = e.getValue().getBlock().asItem();
            if (left.merge(it, -1, Integer::sum) >= 0) continue;
            for (Item alt : TunnelTracker.fallbacks(it)) {
                int have = left.computeIfAbsent(alt, a -> mc.player.getInventory().count(a));
                if (have > 0) {
                    left.put(alt, have - 1);
                    e.setValue(net.minecraft.block.Block.getBlockFromItem(alt).getDefaultState());
                    break;
                }
            }
        }
        List<Item> fill = new ArrayList<>();
        for (BlockState st : sealBlocks.values()) if (!fill.contains(st.getBlock().asItem())) fill.add(st.getBlock().asItem());
        set(BaritoneAPI.getSettings(), "acceptablethrowawayitems", fill); // pillar up with the same blocks
        var seal = new TunnelTracker.SealSchematic(sealBlocks);
        builder().build("seal", seal, seal.min);
        phase = Phase.SEAL; wait = 20;
    }

    // ---------- redstone / note block fixups ----------

    private void tickFixup() {
        if (fixIndex >= data.fixups.size()) {
            if (!data.entities.isEmpty()) {
                AutoBuilderMod.msg("§7Placing " + data.entities.size() + " minecarts/armor stands/item frames...");
                phase = Phase.ENTITIES; entIndex = 0; entTries = 0; walking = false;
                return;
            }
            finishBuild();
            return;
        }
        BlockPos rel = data.fixups.get(fixIndex);
        BlockPos pos = origin.add(rel);
        BlockState want = data.schematic.getDirect(rel.getX(), rel.getY(), rel.getZ());
        BlockState have = mc.world.getBlockState(pos);

        if (have.getBlock() != want.getBlock()) { nextFix(); return; }
        if (want.getBlock() instanceof CrafterBlock) { tickCrafter(pos, rel); return; }
        if (fixClicksLeft < 0) fixClicksLeft = clicksNeeded(want, have);
        if (fixClicksLeft == 0) { nextFix(); return; }

        if (mc.player.getEyePos().squaredDistanceTo(Vec3d.ofCenter(pos)) > 16) {
            var goals = baritone().getCustomGoalProcess();
            if (!walking) { goals.setGoalAndPath(new GoalNear(pos, 2)); walking = true; wait = 5; }
            else if (!goals.isActive()) { AutoBuilderMod.msg("§eCan't reach " + pos.toShortString()); nextFix(); }
            return;
        }
        if (walking) { baritone().getPathingBehavior().cancelEverything(); walking = false; }

        mc.player.setSneaking(false);
        mc.interactionManager.interactBlock(mc.player, Hand.MAIN_HAND,
                new BlockHitResult(Vec3d.ofCenter(pos), Direction.UP, pos, false));
        mc.player.swingHand(Hand.MAIN_HAND);
        fixClicksLeft--;
        wait = 4;
    }

    private boolean walkTo(BlockPos pos) {
        if (mc.player.getEyePos().squaredDistanceTo(Vec3d.ofCenter(pos)) <= 16) {
            if (walking) { baritone().getPathingBehavior().cancelEverything(); walking = false; }
            return true;
        }
        var goals = baritone().getCustomGoalProcess();
        if (!walking) { goals.setGoalAndPath(new GoalNear(pos, 2)); walking = true; wait = 5; }
        else if (!goals.isActive()) { AutoBuilderMod.msg("§eCan't reach " + pos.toShortString()); nextFix(); }
        return false;
    }

    /** Opens the crafter and turns grid slots on/off to match the schematic. */
    private void tickCrafter(BlockPos pos, BlockPos rel) {
        Set<Integer> want = data.crafters.getOrDefault(rel, Set.of());
        if (mc.player.currentScreenHandler instanceof net.minecraft.screen.CrafterScreenHandler h) {
            for (int i = 0; i < 9; i++) {
                boolean shouldDisable = want.contains(i);
                // Only empty slots can be toggled.
                if (h.isSlotDisabled(i) != shouldDisable && h.getSlot(i).getStack().isEmpty()) {
                    h.setSlotEnabled(i, !shouldDisable);
                    mc.interactionManager.slotChangedState(i, h.syncId, !shouldDisable);
                    wait = 2;
                    return;                                   // one slot per tick
                }
            }
            mc.player.closeHandledScreen();
            nextFix(); wait = 4;
            return;
        }
        if (want.isEmpty()) { nextFix(); return; }            // new crafters start with every slot on
        if (!walkTo(pos)) return;
        if (fixClicksLeft < 0) {                               // open it once
            mc.player.setSneaking(false);
            mc.interactionManager.interactBlock(mc.player, Hand.MAIN_HAND,
                    new BlockHitResult(Vec3d.ofCenter(pos), Direction.UP, pos, false));
            fixClicksLeft = 40;                                // ticks to wait for the menu
        } else if (--fixClicksLeft <= 0) { AutoBuilderMod.msg("§eCrafter at " + pos.toShortString() + " didn't open"); nextFix(); }
    }

    private void finishBuild() {
        AutoBuilderMod.msg("§a§lBuild finished! §7Spent $" + AuctionBuyer.fmt(buyer.spent));
        phase = Phase.IDLE;
        if (hidden && cfg.sealTunnel && !tunnel.broken.isEmpty()) beginSeal();
        if (phase == Phase.IDLE) afterJob();
    }

    // ---------- entities (minecarts, armor stands, item frames) ----------
    private int entIndex, entTries;

    private void tickEntities() {
        if (entIndex >= data.entities.size()) { finishBuild(); return; }
        SchematicData.EntitySpot e = data.entities.get(entIndex);
        Vec3d at = new Vec3d(origin.getX(), origin.getY(), origin.getZ()).add(e.rel());
        if (SchematicData.entityPresent(mc.world, at, e.type()) || entTries > 5) {
            if (entTries > 5) AutoBuilderMod.msg("§eCouldn't place " + e.item().getName().getString() + " at " + BlockPos.ofFloored(at).toShortString());
            entIndex++; entTries = 0; walking = false; return;
        }
        BlockPos bp = BlockPos.ofFloored(at);
        if (!walkTo(bp)) return;
        if (!holdItem(e.item())) {
            AutoBuilderMod.msg("§eNo " + e.item().getName().getString() + " in inventory, skipping.");
            entIndex++; return;
        }
        BlockHitResult hit;
        String path = net.minecraft.registry.Registries.ENTITY_TYPE.getId(e.type()).getPath();
        if (path.endsWith("minecart")) {
            BlockPos rail = mc.world.getBlockState(bp).isIn(net.minecraft.registry.tag.BlockTags.RAILS) ? bp : bp.down();
            hit = new BlockHitResult(Vec3d.ofCenter(rail), Direction.UP, rail, false);
        } else if (path.contains("item_frame")) {
            Direction f = e.facing();
            BlockPos wall = bp.offset(f.getOpposite());
            hit = new BlockHitResult(Vec3d.ofCenter(wall).add(Vec3d.of(f.getVector()).multiply(0.5)), f, wall, false);
        } else { // armor stand: on top of the block below, at the exact spot
            BlockPos below = BlockPos.ofFloored(at.x, at.y - 0.01, at.z).down();
            if (mc.world.getBlockState(BlockPos.ofFloored(at)).isAir()) below = BlockPos.ofFloored(at).down();
            hit = new BlockHitResult(new Vec3d(at.x, below.getY() + 1, at.z), Direction.UP, below, false);
        }
        mc.player.setSneaking(false);
        mc.interactionManager.interactBlock(mc.player, Hand.MAIN_HAND, hit);
        mc.player.swingHand(Hand.MAIN_HAND);
        entTries++;
        wait = 10;
    }

    /** Puts the item in the main hand (swaps it into the current hotbar slot if needed). */
    private boolean holdItem(Item item) {
        var inv = mc.player.getInventory();
        for (int i = 0; i < 9; i++) if (inv.getStack(i).isOf(item)) { inv.selectedSlot = i; return true; }
        for (int i = 9; i < 36; i++) if (inv.getStack(i).isOf(item)) {
            var h = mc.player.playerScreenHandler;
            mc.interactionManager.clickSlot(h.syncId, i, inv.selectedSlot, net.minecraft.screen.slot.SlotActionType.SWAP, mc.player);
            return true;
        }
        return false;
    }

    private void nextFix() { fixIndex++; fixClicksLeft = -1; walking = false; }

    private static int clicksNeeded(BlockState want, BlockState have) {
        Block b = want.getBlock();
        if (b instanceof RepeaterBlock) return Math.floorMod(want.get(Properties.DELAY) - have.get(Properties.DELAY), 4);
        if (b instanceof ComparatorBlock) return want.get(Properties.COMPARATOR_MODE) != have.get(Properties.COMPARATOR_MODE) ? 1 : 0;
        if (b instanceof NoteBlock) return Math.floorMod(want.get(Properties.NOTE) - have.get(Properties.NOTE), 25);
        if (b instanceof LeverBlock) return want.get(Properties.POWERED) != have.get(Properties.POWERED) ? 1 : 0;
        return 0;
    }

    // ---------- baritone setup ----------

    @SuppressWarnings({"unchecked", "rawtypes"})
    private void applyBaritoneSettings() {
        Settings s = BaritoneAPI.getSettings();
        set(s, "allowbreak", true);
        set(s, "allowplace", true);
        set(s, "allowinventory", true);      // pull blocks from main inventory into hotbar
        set(s, "buildignoreexisting", false); // clear blocks that don't match (digs out the area)
        set(s, "itemsaver", true);
        set(s, "acceptablethrowawayitems", new ArrayList<>(THROWAWAY)); // temporary blocks            // never break a tool; the guard repairs it
        // Properties set by clicking or by neighbours; my fixup pass handles the clicked ones.
        set(s, "buildignoreproperties", new ArrayList<>(List.of(
                "delay", "mode", "note", "powered", "power", "lit", "triggered", "locked",
                "north", "south", "east", "west", "up", "down", "instrument")));
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void set(Settings s, String key, Object value) {
        try {
            Settings.Setting setting = s.byLowerName.get(key);
            if (setting != null) setting.value = value;
        } catch (Throwable ignored) {}
    }
}
