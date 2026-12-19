package dev.ryan.autobuilder;

import net.minecraft.client.MinecraftClient;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.tag.ItemTags;
import net.minecraft.screen.slot.SlotActionType;

/** Hotbar helpers that never push a tool out of the hotbar (Baritone only mines with hotbar tools). */
final class Inv {
    static boolean isTool(ItemStack st) {
        return st.isIn(ItemTags.PICKAXES) || st.isIn(ItemTags.AXES) || st.isIn(ItemTags.SHOVELS)
                || st.isIn(ItemTags.HOES) || st.isIn(ItemTags.SWORDS);
    }

    /** Hotbar slot safe to overwrite: empty first, then anything that isn't a tool. */
    static int freeHotbarSlot() {
        var inv = MinecraftClient.getInstance().player.getInventory();
        for (int i = 8; i >= 0; i--) if (inv.getStack(i).isEmpty()) return i;
        for (int i = 8; i >= 0; i--) if (!isTool(inv.getStack(i))) return i;
        return 8;
    }

    /** Puts the item in the main hand. Returns false if you don't have it. */
    static boolean hold(Item item) {
        var mc = MinecraftClient.getInstance();
        var inv = mc.player.getInventory();
        for (int i = 0; i < 9; i++) if (inv.getStack(i).isOf(item)) { inv.selectedSlot = i; return true; }
        for (int i = 9; i < 36; i++) if (inv.getStack(i).isOf(item)) {
            int slot = freeHotbarSlot();
            var h = mc.player.playerScreenHandler;
            mc.interactionManager.clickSlot(h.syncId, i, slot, SlotActionType.SWAP, mc.player);
            inv.selectedSlot = slot;
            return true;
        }
        return false;
    }
}
