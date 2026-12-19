package dev.ryan.autobuilder;

import net.minecraft.client.MinecraftClient;
import net.minecraft.enchantment.Enchantment;
import net.minecraft.enchantment.Enchantments;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.tag.ItemTags;
import net.minecraft.registry.tag.TagKey;

import java.util.*;
import java.util.function.ToIntFunction;

/** Starter kit: tools + supplies bought before a job, so it works from an empty inventory. */
final class Kit {
    record Step(Item item, int amount, Item fallback, ToIntFunction<ItemStack> quality) {}

    static int level(ItemStack st, RegistryKey<Enchantment> key) {
        for (var e : st.getEnchantments().getEnchantmentEntries())
            if (e.getKey().matchesKey(key)) return e.getIntValue();
        return 0;
    }

    /**
     * -1 = don't buy (Silk Touch, damaged, or below the required enchants in the config).
     * Every acceptable listing ranks the same, so the cheapest one is bought.
     */
    static int toolQuality(ItemStack st) {
        Config cfg = AutoBuilderMod.CONFIG;
        if (level(st, Enchantments.SILK_TOUCH) > 0) return -1;
        if (st.isDamageable() && st.getDamage() > 0) return -1;
        int eff = level(st, Enchantments.EFFICIENCY), unb = level(st, Enchantments.UNBREAKING);
        boolean mend = level(st, Enchantments.MENDING) > 0;
        if (eff < cfg.kitMinEfficiency || unb < cfg.kitMinUnbreaking || (cfg.kitRequireMending && !mend)) return -1;
        return 0; // all acceptable ones are equal; the cheapest wins
    }

    private static boolean hasTool(TagKey<Item> tag) {
        var inv = MinecraftClient.getInstance().player.getInventory();
        for (int i = 0; i < 36; i++) {
            ItemStack st = inv.getStack(i);
            if (st.isIn(tag) && level(st, Enchantments.SILK_TOUCH) == 0
                    && (st.isOf(Items.NETHERITE_PICKAXE) || st.isOf(Items.DIAMOND_PICKAXE) || st.isOf(Items.NETHERITE_AXE)
                    || st.isOf(Items.DIAMOND_AXE) || st.isOf(Items.NETHERITE_SHOVEL) || st.isOf(Items.DIAMOND_SHOVEL))) return true;
        }
        return false;
    }

    static int count(Item item) {
        var p = MinecraftClient.getInstance().player;
        return p.getInventory().count(item) + (p.getOffHandStack().isOf(item) ? p.getOffHandStack().getCount() : 0);
    }

    /** What's missing right now. */
    static Deque<Step> missing(Config cfg) {
        Deque<Step> q = new ArrayDeque<>();
        if (!hasTool(ItemTags.PICKAXES)) q.add(new Step(Items.DIAMOND_PICKAXE, 1, null, Kit::toolQuality));
        if (!hasTool(ItemTags.AXES)) q.add(new Step(Items.DIAMOND_AXE, 1, null, Kit::toolQuality));
        if (!hasTool(ItemTags.SHOVELS)) q.add(new Step(Items.DIAMOND_SHOVEL, 1, null, Kit::toolQuality));
        int[] want = {cfg.kitTotems, cfg.kitCarrots, cfg.kitPearls};
        Item[] items = {Items.TOTEM_OF_UNDYING, Items.GOLDEN_CARROT, Items.ENDER_PEARL};
        for (int i = 0; i < 3; i++) {
            int n = want[i] - count(items[i]);
            if (n > 0) q.add(new Step(items[i], n, null, null));
        }
        return q;
    }
}
