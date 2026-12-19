package dev.ryan.autobuilder;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.ingame.HandledScreen;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.LoreComponent;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.text.Text;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Buys items from DonutSMP's /ah. Clicking a listing buys it instantly, so every click is
 * re-checked (same item, same price, under the cap) right before it happens.
 */
public class AuctionBuyer {
    private enum Step { NEXT_ITEM, OPEN, SCAN, GOTO_PAGE, BUY, AFTER_BUY, DONE }

    private static final Pattern NUM = Pattern.compile("([0-9][0-9,]*(?:\\.[0-9]+)?)\\s*([kKmMbBtT]?)");

    private final MinecraftClient mc = MinecraftClient.getInstance();
    private final Config cfg;
    private final Deque<Item> queue = new ArrayDeque<>();
    private final Map<Item, Integer> want = new HashMap<>();
    private final Set<Item> failed = new LinkedHashSet<>();

    private Step step = Step.DONE;
    private Item item;
    private int wait, timeout, page, bestPage, bestSlot, failsThisItem, countBefore;
    private double bestUnit, bestTotal;
    private int bestTier;

    /**
     * Lower is better. Needing more than one: full stack > covers the need > partial stack > single.
     * Needing one: any listing is fine. Price only decides between listings of the same tier.
     */
    private int tier(ItemStack st) {
        int need = Math.max(1, want.getOrDefault(item, 1));
        if (need == 1 || st.getMaxCount() == 1) return 0;
        if (st.getCount() == st.getMaxCount()) return 0;          // full stack
        if (st.getCount() >= Math.min(need, st.getMaxCount())) return 1; // covers what we need
        if (st.getCount() > 1) return 2;                         // partial stack
        return 3;                                                // single
    }    public double spent;
    /** Every item type this buyer has bought (cleared per job). */
    public final Set<Item> boughtTypes = new HashSet<>();
    public boolean outOfSpace;

    public AuctionBuyer(Config cfg) { this.cfg = cfg; }

    /** Optional per-item quality ranking (lower = better, -1 = never buy). Overrides the stack rule. */
    private Map<Item, java.util.function.ToIntFunction<ItemStack>> quality = Map.of();

    public void start(Map<Item, Integer> amounts, Map<Item, java.util.function.ToIntFunction<ItemStack>> quality) {
        start(amounts);
        this.quality = quality;
    }

    /** amounts = how many more of each item to get. */
    public void start(Map<Item, Integer> amounts) {
        quality = Map.of();
        queue.clear(); want.clear(); failed.clear();
        outOfSpace = false;
        amounts.forEach((it, n) -> { if (n > 0) { queue.add(it); want.put(it, n); } });
        step = queue.isEmpty() ? Step.DONE : Step.NEXT_ITEM;
    }

    public String status() {
        if (step == Step.DONE || item == null) return "";
        return item.getName().getString() + " (" + Math.max(0, want.getOrDefault(item, 0)) + " left, " + queue.size() + " more items)";
    }

    public boolean isDone() { return step == Step.DONE; }
    public Set<Item> failedItems() { return failed; }
    public void stop() { step = Step.DONE; closeScreen(); }

    public void tick() {
        if (step == Step.DONE || mc.player == null) return;
        if (wait > 0) { wait--; return; }

        switch (step) {
            case NEXT_ITEM -> {
                closeScreen();
                if (mc.player.getInventory().getEmptySlot() == -1) { outOfSpace = true; finish(); return; }
                if (cfg.maxTotalSpend > 0 && spent >= cfg.maxTotalSpend) {
                    AutoBuilderMod.msg("§cSpend limit reached ($" + fmt(spent) + ").");
                    failed.addAll(queue); finish(); return;
                }
                item = queue.poll();
                if (item == null) { finish(); return; }
                failsThisItem = 0; queryIdx = 0;
                beginSearch();
            }
            case OPEN -> {
                if (isAuctionOpen()) { page = 1; bestSlot = -1; bestUnit = Double.MAX_VALUE; bestTier = 9; step = Step.SCAN; wait = cfg.actionDelayTicks; }
                else if (--timeout <= 0) { searchFailed("/ah didn't open" + (mc.currentScreen != null ? " (saw '" + mc.currentScreen.getTitle().getString() + "')" : "")); }
            }
            case SCAN -> {
                // The menu briefly closes/reopens when listings refresh: give it a moment.
                if (!isAuctionOpen()) { if (++closedTicks > 40) searchFailed("/ah closed"); return; }
                closedTicks = 0;
                ScreenHandler h = handler();
                for (int s = 0; s < cfg.listingSlots && s < h.slots.size(); s++) {
                    ItemStack st = h.getSlot(s).getStack();
                    if (st.isEmpty() || st.getItem() != item) continue;
                    if (cfg.requireFullDurability && st.isDamageable() && st.getDamage() > 0) continue;
                    double total = price(st);
                    if (total <= 0) continue;
                    double unit = total / st.getCount();
                    if (cfg.maxUnitPrice > 0 && unit > cfg.maxUnitPrice) continue;
                    var q = quality.get(item);
                    int tier = q != null ? q.applyAsInt(st) : tier(st);
                    if (tier < 0) continue;
                    if (tier < bestTier || (tier == bestTier && unit < bestUnit)) {
                        bestTier = tier; bestUnit = unit; bestTotal = total; bestPage = page; bestSlot = s;
                    }
                }
                if (page < cfg.pagesToScan && hasNextPage()) {
                    click(cfg.nextPageSlot); page++; wait = cfg.actionDelayTicks;
                } else if (bestSlot < 0) {
                    searchFailed(cfg.maxUnitPrice > 0 ? "no good listing under $" + fmt(cfg.maxUnitPrice) + " each" : "no good listings found");
                } else if (bestPage == page) {
                    step = Step.BUY;
                } else {                                  // reopen and walk to the right page
                    beginSearch(); step = Step.GOTO_PAGE;
                }
            }
            case GOTO_PAGE -> {
                if (!isAuctionOpen()) { if (--timeout <= 0) giveUp("/ah didn't reopen"); return; }
                if (page == 0) { page = 1; wait = cfg.actionDelayTicks; return; }
                if (page < bestPage) { click(cfg.nextPageSlot); page++; wait = cfg.actionDelayTicks; }
                else step = Step.BUY;
            }
            case BUY -> {
                if (!isAuctionOpen()) { retry(); return; }
                ItemStack st = handler().getSlot(bestSlot).getStack();
                double total = st.getItem() == item ? price(st) : -1;
                // Listing moved or price changed since the scan: rescan instead of buying blind.
                if (st.isEmpty() || total <= 0 || Math.abs(total / st.getCount() - bestUnit) > 1e-6) { retry(); return; }
                if (cfg.maxTotalSpend > 0 && spent + total > cfg.maxTotalSpend) {
                    AutoBuilderMod.msg("§cNext buy would pass the spend limit."); failed.addAll(queue); failed.add(item); finish(); return;
                }
                countBefore = mc.player.getInventory().count(item);
                click(bestSlot);
                bestTotal = total;
                step = Step.AFTER_BUY; wait = cfg.actionDelayTicks * 2;
            }
            case AFTER_BUY -> {
                confirmIfAsked();
                int got = mc.player.getInventory().count(item) - countBefore;
                if (got > 0) {
                    spent += bestTotal;
                    boughtTypes.add(item);
                    AutoBuilderMod.msg("§aBought " + got + "x " + item.getName().getString() + " for $" + fmt(bestTotal) + " (total $" + fmt(spent) + ")");
                    int left = want.merge(item, -got, Integer::sum);
                    failsThisItem = 0;
                    if (left > 0 && mc.player.getInventory().getEmptySlot() == -1) { outOfSpace = true; finish(); }
                    else if (left > 0) { closeScreen(); beginSearch(); }
                    else step = Step.NEXT_ITEM;
                } else retry();
            }
            default -> {}
        }
    }

    // ---------- helpers ----------

    private int queryIdx, closedTicks;

    /** Search words to try in order: full name (no apostrophes), then its most distinctive word. */
    static List<String> queries(Item item) {
        String full = item.getName().getString().replace("'", "").replaceAll("\\s+", " ").trim();
        List<String> q = new ArrayList<>();
        q.add(full);
        String longest = "";
        for (String w : full.split(" ")) if (w.length() > longest.length()) longest = w;
        if (!longest.equalsIgnoreCase(full)) q.add(longest);
        String id = net.minecraft.registry.Registries.ITEM.getId(item).getPath();
        if (!q.contains(id)) q.add(id);
        return q;
    }

    private void beginSearch() {
        closeScreen();
        List<String> qs = queries(item);
        String q = qs.get(Math.min(queryIdx, qs.size() - 1));
        mc.player.networkHandler.sendChatCommand("ah " + q);
        step = Step.OPEN; timeout = 60; page = 0; closedTicks = 0;
        wait = cfg.actionDelayTicks;
    }

    /** Search didn't work: try the next search words before giving up. */
    private void searchFailed(String why) {
        if (queryIdx < queries(item).size() - 1) {
            queryIdx++;
            AutoBuilderMod.msg("§7" + why + " — searching '" + queries(item).get(queryIdx) + "' instead");
            beginSearch();
            return;
        }
        giveUp(why);
    }

    private void retry() {
        if (++failsThisItem >= 3) { giveUp("purchase didn't go through (out of money or listing sold)"); return; }
        beginSearch();
    }

    private void giveUp(String why) {
        AutoBuilderMod.msg("§eSkipping " + item.getName().getString() + ": " + why);
        failed.add(item);
        step = Step.NEXT_ITEM; wait = cfg.actionDelayTicks;
    }

    private void finish() { closeScreen(); step = Step.DONE; }

    /** DonutSMP's /ah: titled "Auction..." — search results may be titled differently, so also accept a 6-row chest menu. */
    private boolean isAuctionOpen() {
        if (!(mc.currentScreen instanceof HandledScreen<?> hs)) return false;
        String t = hs.getTitle().getString().toLowerCase(Locale.ROOT);
        if (t.contains("auction") || t.contains("search") || t.contains("results")) return true;
        if (t.contains("confirm") || t.contains("sell")) return false;
        return mc.player.currentScreenHandler instanceof net.minecraft.screen.GenericContainerScreenHandler g && g.getRows() == 6;
    }

    private ScreenHandler handler() { return mc.player.currentScreenHandler; }

    private boolean hasNextPage() {
        ScreenHandler h = handler();
        return cfg.nextPageSlot < h.slots.size() && h.getSlot(cfg.nextPageSlot).getStack().isOf(Items.ARROW);
    }

    private void click(int slot) {
        ScreenHandler h = handler();
        mc.interactionManager.clickSlot(h.syncId, slot, 0, SlotActionType.PICKUP, mc.player);
    }

    /** If the server pops a confirm screen, click the green/lime pane. */
    private void confirmIfAsked() {
        if (!(mc.currentScreen instanceof HandledScreen<?> hs)) return;
        if (!hs.getTitle().getString().toLowerCase(Locale.ROOT).contains("confirm")) return;
        ScreenHandler h = handler();
        for (int s = 0; s < h.slots.size(); s++) {
            ItemStack st = h.getSlot(s).getStack();
            if (st.isOf(Items.LIME_STAINED_GLASS_PANE) || st.isOf(Items.GREEN_STAINED_GLASS_PANE)) { click(s); return; }
        }
    }

    private void closeScreen() {
        if (mc.player != null && mc.currentScreen instanceof HandledScreen<?>) mc.player.closeHandledScreen();
    }

    /** Reads the listing price from the item's hover text. Returns -1 if none found. */
    static double price(ItemStack st) {
        LoreComponent lore = st.get(DataComponentTypes.LORE);
        if (lore == null) return -1;
        List<String> lines = new ArrayList<>();
        for (Text t : lore.lines()) lines.add(t.getString());
        for (String l : lines) if (l.toLowerCase(Locale.ROOT).contains("price")) { double v = parse(l); if (v > 0) return v; }
        for (String l : lines) if (l.contains("$")) { double v = parse(l.substring(l.indexOf('$'))); if (v > 0) return v; }
        return -1;
    }

    static double parse(String s) {
        Matcher m = NUM.matcher(s);
        if (!m.find()) return -1;
        double v = Double.parseDouble(m.group(1).replace(",", ""));
        return switch (m.group(2).toLowerCase(Locale.ROOT)) {
            case "k" -> v * 1e3; case "m" -> v * 1e6; case "b" -> v * 1e9; case "t" -> v * 1e12; default -> v;
        };
    }

    static String fmt(double v) {
        if (v >= 1e9) return String.format("%.2fB", v / 1e9);
        if (v >= 1e6) return String.format("%.2fM", v / 1e6);
        if (v >= 1e3) return String.format("%.2fK", v / 1e3);
        return String.format("%.2f", v);
    }
}
