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

    /** 0 = Eff V + Unbreaking III + Mending ... 3 = plain. -1 = Silk Touch (glass would drop). */
    static int toolQuality(ItemStack st) {
        if (level(st, Enchantments.SILK_TOUCH) > 0) return -1;
        int eff = level(st, Enchantments.EFFICIENCY), unb = level(st, Enchantments.UNBREAKING);
        boolean mend = level(st, Enchantments.MENDING) > 0;
        if (eff >= 5 && unb >= 3 && mend) return 0;
        if (eff >= 4 && mend) return 1;
        if (mend || eff >= 4) return 2;
        return 3;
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
        if (!hasTool(ItemTags.PICKAXES)) q.add(new Step(Items.NETHERITE_PICKAXE, 1, Items.DIAMOND_PICKAXE, Kit::toolQuality));
        if (!hasTool(ItemTags.AXES)) q.add(new Step(Items.NETHERITE_AXE, 1, Items.DIAMOND_AXE, Kit::toolQuality));
        if (!hasTool(ItemTags.SHOVELS)) q.add(new Step(Items.NETHERITE_SHOVEL, 1, Items.DIAMOND_SHOVEL, Kit::toolQuality));
        int[] want = {cfg.kitTotems, cfg.kitCarrots, cfg.kitPearls};
        Item[] items = {Items.TOTEM_OF_UNDYING, Items.GOLDEN_CARROT, Items.ENDER_PEARL};
        for (int i = 0; i < 3; i++) {
            int n = want[i] - count(items[i]);
            if (n > 0) q.add(new Step(items[i], n, null, null));
        }
        return q;
    }
}
