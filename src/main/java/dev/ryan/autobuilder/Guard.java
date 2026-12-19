package dev.ryan.autobuilder;

import baritone.api.BaritoneAPI;
import baritone.api.IBaritone;
import baritone.api.process.IBaritoneProcess;
import baritone.api.process.PathingCommand;
import baritone.api.process.PathingCommandType;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.ingame.InventoryScreen;
import net.minecraft.entity.Entity;
import net.minecraft.entity.mob.HostileEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.text.Text;
import net.minecraft.util.Hand;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

import java.util.Locale;
import java.util.Map;

/** Totem in offhand, pearl away + eat when hurt, leave if a player shows up during a job. */
public class Guard {
    private enum Task { NONE, EAT, BUY_TOTEM, BUY, REPAIR }

    private final MinecraftClient mc = MinecraftClient.getInstance();
    private final Config cfg;
    private final AuctionBuyer totemBuyer;
    private Task task = Task.NONE;
    private int eatTicks, prevSlot = -1, pearlCooldown, totemRetry, wait;
    private Item eating;
    private boolean registered;
    private int playerCheck;
    private final Map<Item, Integer> retry = new java.util.HashMap<>();
    private Item buying;
    private int repairSlot = -1, repairTicks, repairCmdCooldown;

    /** Tells Baritone to hold still while we eat/throw/buy. */
    private final IBaritoneProcess pause = new IBaritoneProcess() {
        public boolean isActive() { return task != Task.NONE; }
        public PathingCommand onTick(boolean calcFailed, boolean safeToCancel) { return new PathingCommand(null, PathingCommandType.REQUEST_PAUSE); }
        public boolean isTemporary() { return true; }
        public void onLostControl() {}
        public double priority() { return 1000; }
        public String displayName0() { return "AutoBuild Guard"; }
    };

    public Guard(Config cfg) {
        this.cfg = cfg;
        this.totemBuyer = new AuctionBuyer(cfg);
    }

    /** True while the guard needs the player to itself. */
    public boolean busy() { return task != Task.NONE; }

    public void tick(BuildController job) {
        if (!cfg.guardEnabled || mc.player == null || mc.world == null || mc.player.isDead()) return;
        registerWithBaritone();
        if (pearlCooldown > 0) pearlCooldown--;
        if (totemRetry > 0) totemRetry--;

        // 1. Player nearby during a job -> leave.
        if (cfg.leaveOnPlayer && job.isRunning() && ++playerCheck >= 20) {   // once a second
            playerCheck = 0;
            PlayerEntity p = nearbyPlayer();
            if (p != null) {
                String name = p.getName().getString();
                job.stop();
                stopTasks();
                mc.getNetworkHandler().getConnection().disconnect(
                        Text.literal("AutoBuild: left because " + name + " came within " + cfg.leaveRadius + " blocks"));
                return;
            }
        }

        // 2. Low health -> pearl away if something is hurting us, then eat.
        float hp = mc.player.getHealth();
        if (hp <= cfg.dangerHealth && task != Task.EAT) {
            Entity threat = nearestThreat();
            if ((threat != null || mc.player.isOnFire() || mc.player.isInLava()) && pearlCooldown == 0) throwPearl(threat);
            if (startEating(true)) return;
        }

        switch (task) {
            case EAT -> { tickEat(); return; }
            case BUY_TOTEM -> {
                totemBuyer.tick();
                if (totemBuyer.isDone()) {
                    if (count(Items.TOTEM_OF_UNDYING) == 0) { AutoBuilderMod.msg("§eCouldn't buy a totem, will retry in 2 min."); totemRetry = 20 * 120; }
                    task = Task.NONE;
                }
                return;
            }
            case BUY -> {
                totemBuyer.tick();
                if (totemBuyer.isDone()) {
                    if (!totemBuyer.failedItems().isEmpty()) retry.put(buying, 20 * 180);
                    task = Task.NONE;
                }
                return;
            }
            case REPAIR -> { tickRepair(); return; }
            default -> {}
        }
        retry.replaceAll((k, v) -> v - 1);
        retry.values().removeIf(v -> v <= 0);
        if (repairCmdCooldown > 0) repairCmdCooldown--;
        if (wait > 0) { wait--; return; }

        // 3. Totem in offhand.
        if (cfg.autoTotem && !mc.player.getOffHandStack().isOf(Items.TOTEM_OF_UNDYING) && noScreen()) {
            int slot = find(Items.TOTEM_OF_UNDYING);
            if (slot >= 0) { swapToOffhand(slot); wait = 5; return; }
            if (cfg.buyTotems && totemRetry == 0 && !job.isBuyingOrFinding()) {
                AutoBuilderMod.msg("§7No totem left, buying one...");
                totemBuyer.start(Map.of(Items.TOTEM_OF_UNDYING, 1));
                task = Task.BUY_TOTEM;
                return;
            }
        }

        // 4. Hungry -> golden carrots.
        if (mc.player.getHungerManager().getFoodLevel() <= cfg.eatHunger && noScreen() && startEating(false)) return;

        boolean safe = !job.isBuyingOrFinding() && mc.player.getHealth() > cfg.dangerHealth + 4 && nearestThreat() == null;
        if (!safe || !noScreen()) return;

        // 5. Low on food -> buy golden carrots.
        if (cfg.autoBuyFood && count(Items.GOLDEN_CARROT) < cfg.foodMin && startBuy(Items.GOLDEN_CARROT, cfg.foodBuy)) return;

        // 6. Worn tools -> repair.
        if (cfg.autoRepair) checkTools();
    }

    public void stopTasks() {
        if (task == Task.EAT) finishEat();
        if (task == Task.BUY_TOTEM || task == Task.BUY) totemBuyer.stop();
        if (task == Task.REPAIR) { repairTicks = 1_000_000; tickRepair(); }
        task = Task.NONE;
    }

    // ---------- buying / repairing ----------

    private boolean startBuy(Item item, int amount) {
        if (retry.containsKey(item) || mc.player.getInventory().getEmptySlot() == -1) return false;
        AutoBuilderMod.msg("§7Buying " + amount + "x " + item.getName().getString() + "...");
        buying = item;
        totemBuyer.start(Map.of(item, amount));
        task = Task.BUY;
        return true;
    }

    private static boolean isTool(ItemStack st) {
        return st.isDamageable() && (st.isIn(net.minecraft.registry.tag.ItemTags.PICKAXES)
                || st.isIn(net.minecraft.registry.tag.ItemTags.SHOVELS) || st.isIn(net.minecraft.registry.tag.ItemTags.AXES));
    }

    private static boolean hasMending(ItemStack st) {
        for (var e : st.getEnchantments().getEnchantments())
            if (e.matchesKey(net.minecraft.enchantment.Enchantments.MENDING)) return true;
        return false;
    }

    private void checkTools() {
        for (int i = 0; i < 36; i++) {
            ItemStack st = mc.player.getInventory().getStack(i);
            if (!isTool(st)) continue;
            int left = st.getMaxDamage() - st.getDamage();
            if (left * 100 > st.getMaxDamage() * cfg.repairBelowPercent) continue;

            if (!cfg.repairCommand.isEmpty() && repairCmdCooldown == 0) {
                if (i < 9) mc.player.getInventory().selectedSlot = i;
                else { var h = mc.player.playerScreenHandler; mc.interactionManager.clickSlot(h.syncId, i, mc.player.getInventory().selectedSlot, SlotActionType.SWAP, mc.player); }
                mc.player.networkHandler.sendChatCommand(cfg.repairCommand);
                AutoBuilderMod.msg("§7/" + cfg.repairCommand + " on " + st.getName().getString());
                repairCmdCooldown = 20 * 300; wait = 20;
                return;
            }
            if (hasMending(st)) {
                if (count(Items.EXPERIENCE_BOTTLE) < 4) { startBuy(Items.EXPERIENCE_BOTTLE, 64); return; }
                // Tool goes to the offhand (totem takes its slot), throw bottles at our feet, swap back.
                repairSlot = i;
                var h = mc.player.playerScreenHandler;
                mc.interactionManager.clickSlot(h.syncId, screenSlot(i), 40, SlotActionType.SWAP, mc.player);
                prevSlot = mc.player.getInventory().selectedSlot;
                repairTicks = 0;
                task = Task.REPAIR;
                AutoBuilderMod.msg("§7Repairing " + st.getName().getString() + " with XP bottles...");
                return;
            }
            // No mending: get a fresh one (the worn one is kept as a spare).
            if (mc.player.getInventory().count(st.getItem()) < 2 && startBuy(st.getItem(), 1)) return;
        }
    }

    private void tickRepair() {
        ItemStack tool = mc.player.getOffHandStack();
        boolean done = !isTool(tool) || tool.getDamage() == 0 || ++repairTicks > 20 * 30
                || mc.player.getHealth() <= cfg.dangerHealth || nearestThreat() != null;
        if (!done && repairTicks % 4 == 0) {
            if (!selectHotbar(Items.EXPERIENCE_BOTTLE)) done = true;
            else {
                mc.player.setPitch(90);
                mc.interactionManager.interactItem(mc.player, Hand.MAIN_HAND);
            }
        }
        if (done) {
            var h = mc.player.playerScreenHandler;
            mc.interactionManager.clickSlot(h.syncId, screenSlot(repairSlot), 40, SlotActionType.SWAP, mc.player);
            if (prevSlot >= 0) mc.player.getInventory().selectedSlot = prevSlot;
            prevSlot = -1;
            task = Task.NONE;
            wait = 10;
        }
    }

    // ---------- eating ----------

    private boolean startEating(boolean emergency) {
        if (task == Task.EAT || !mc.player.canConsume(emergency)) return false;
        Item food = null;
        if (emergency) for (Item it : new Item[]{Items.ENCHANTED_GOLDEN_APPLE, Items.GOLDEN_APPLE})
            if (find(it) >= 0) { food = it; break; }
        if (food == null && find(Items.GOLDEN_CARROT) >= 0) food = Items.GOLDEN_CARROT;
        if (food == null) return false;
        if (mc.currentScreen != null) mc.player.closeHandledScreen();
        if (task == Task.BUY_TOTEM || task == Task.BUY) totemBuyer.stop();
        if (task == Task.REPAIR) { repairTicks = 1_000_000; tickRepair(); }
        prevSlot = mc.player.getInventory().selectedSlot;
        if (!selectHotbar(food)) return false;
        eating = food;
        eatTicks = 0;
        task = Task.EAT;
        return true;
    }

    private void tickEat() {
        mc.options.useKey.setPressed(true);
        if (!mc.player.isUsingItem() && eatTicks % 5 == 0)
            mc.interactionManager.interactItem(mc.player, Hand.MAIN_HAND);
        // Golden carrots/apples take 32 ticks; keep going until full or out of food.
        if (++eatTicks > 40) {
            finishEat();
            if (mc.player.getHealth() <= cfg.dangerHealth || mc.player.getHungerManager().getFoodLevel() <= cfg.eatHunger) startEating(mc.player.getHealth() <= cfg.dangerHealth);
        }
    }

    private void finishEat() {
        mc.options.useKey.setPressed(false);
        if (prevSlot >= 0) mc.player.getInventory().selectedSlot = prevSlot;
        prevSlot = -1;
        task = Task.NONE;
    }

    // ---------- pearl ----------

    private void throwPearl(Entity threat) {
        int saved = mc.player.getInventory().selectedSlot;
        if (!selectHotbar(Items.ENDER_PEARL)) return;
        ItemStack pearl = mc.player.getMainHandStack();
        if (mc.player.getItemCooldownManager().isCoolingDown(pearl)) { mc.player.getInventory().selectedSlot = saved; return; }
        float yaw;
        if (threat != null) {
            Vec3d away = mc.player.getPos().subtract(threat.getPos());
            yaw = (float) (MathHelper.atan2(away.z, away.x) * 180 / Math.PI) - 90;
        } else yaw = mc.player.getYaw() + 180;
        mc.player.setYaw(yaw);
        mc.player.setPitch(-35);  // about the longest throw
        mc.interactionManager.interactItem(mc.player, Hand.MAIN_HAND);
        mc.player.getInventory().selectedSlot = saved;
        pearlCooldown = 25;
        AutoBuilderMod.msg("§cLow health — pearled away.");
    }

    // ---------- helpers ----------

    private Entity nearestThreat() {
        Entity best = null;
        double bestD = 8 * 8;
        for (Entity e : mc.world.getEntities()) {
            if (e == mc.player || !(e instanceof HostileEntity || e instanceof PlayerEntity)) continue;
            double d = e.squaredDistanceTo(mc.player);
            if (d < bestD) { bestD = d; best = e; }
        }
        return best;
    }

    private PlayerEntity nearbyPlayer() {
        double r = (double) cfg.leaveRadius * cfg.leaveRadius;
        for (PlayerEntity p : mc.world.getPlayers()) {
            if (p == mc.player) continue;
            String n = p.getName().getString().toLowerCase(Locale.ROOT);
            if (cfg.friends.stream().anyMatch(f -> f.equalsIgnoreCase(n))) continue;
            if (p.squaredDistanceTo(mc.player) <= r) return p;
        }
        return null;
    }

    private boolean noScreen() { return mc.currentScreen == null || mc.currentScreen instanceof InventoryScreen; }

    /** Inventory index (0-8 hotbar, 9-35 main) or -1. */
    private int find(Item item) {
        for (int i = 0; i < 36; i++) if (mc.player.getInventory().getStack(i).isOf(item)) return i;
        return -1;
    }

    private int count(Item item) { return mc.player.getInventory().count(item) + (mc.player.getOffHandStack().isOf(item) ? 1 : 0); }

    private static int screenSlot(int invIndex) { return invIndex < 9 ? 36 + invIndex : invIndex; }

    private void swapToOffhand(int invIndex) {
        var h = mc.player.playerScreenHandler;
        mc.interactionManager.clickSlot(h.syncId, screenSlot(invIndex), 40, SlotActionType.SWAP, mc.player);
    }

    /** Puts the item in the hand: uses its hotbar slot, or swaps it into hotbar slot 9. */
    private boolean selectHotbar(Item item) {
        int i = find(item);
        if (i < 0) return false;
        if (i >= 9) {
            var h = mc.player.playerScreenHandler;
            mc.interactionManager.clickSlot(h.syncId, i, 8, SlotActionType.SWAP, mc.player);
            i = 8;
        }
        mc.player.getInventory().selectedSlot = i;
        return true;
    }

    private void registerWithBaritone() {
        if (registered) return;
        try {
            IBaritone b = BaritoneAPI.getProvider().getPrimaryBaritone();
            b.getPathingControlManager().registerProcess(pause);
        } catch (Throwable ignored) {}
        registered = true;
    }
}
