package dev.ryan.autobuilder;

import baritone.api.schematic.ISchematic;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.item.Item;
import net.minecraft.item.Items;
import net.minecraft.registry.Registries;
import net.minecraft.util.math.BlockBox;
import net.minecraft.util.math.BlockPos;

import java.util.*;

/**
 * Remembers every block that gets broken around the player (the tunnel), with what it was,
 * so it can be put back exactly afterwards. Blocks inside the build itself are ignored.
 */
public class TunnelTracker {
    private static final int R = 3;
    private final MinecraftClient mc = MinecraftClient.getInstance();
    private final Map<BlockPos, BlockState> seen = new HashMap<>();
    /** Broken position -> what it was originally. */
    public final LinkedHashMap<BlockPos, BlockState> broken = new LinkedHashMap<>();
    private BlockBox exclude;

    public void reset() { seen.clear(); broken.clear(); exclude = null; }
    public void setBuildBox(BlockBox box) { exclude = box; }

    /** Call every tick while digging/building. */
    public void tick() {
        if (mc.player == null || mc.world == null) return;
        BlockPos c = mc.player.getBlockPos();
        BlockPos.Mutable p = new BlockPos.Mutable();
        for (int x = -R; x <= R; x++)
            for (int y = -R; y <= R + 1; y++)
                for (int z = -R; z <= R; z++) {
                    p.set(c.getX() + x, c.getY() + y, c.getZ() + z);
                    BlockState now = mc.world.getBlockState(p);
                    BlockPos key = p.toImmutable();
                    BlockState before = seen.put(key, now);
                    if (before == null || before == now) continue;
                    if (exclude != null && exclude.contains(key)) continue;
                    // Temporary glass placed where there was air/water -> remember to remove it.
                    if (now.isOf(Blocks.GLASS) && !before.isOf(Blocks.GLASS)) {
                        broken.putIfAbsent(key, before.getFluidState().isEmpty() ? before : Blocks.AIR.getDefaultState());
                        continue;
                    }
                    if (!now.isAir()) continue;
                    if (before.isAir() || !before.getFluidState().isEmpty()) continue;
                    broken.putIfAbsent(key, before);
                }
        if (seen.size() > 200_000) seen.clear();
    }

    /** What to put back: same block, but ores become plain stone/deepslate and loose stuff becomes dirt. */
    public static BlockState refill(BlockState original) {
        if (original.isAir()) return Blocks.AIR.getDefaultState();   // was empty: just remove our glass
        String id = Registries.BLOCK.getId(original.getBlock()).getPath();
        if (id.contains("ore") || id.equals("spawner") || id.contains("infested")) {
            return id.contains("deepslate") ? Blocks.DEEPSLATE.getDefaultState() : Blocks.STONE.getDefaultState();
        }
        if (original.isOf(Blocks.SHORT_GRASS) || original.isOf(Blocks.TALL_GRASS) || !original.isOpaqueFullCube())
            return Blocks.AIR.getDefaultState(); // plants, torches etc.: leave the spot empty
        return original.getBlock().getDefaultState();
    }

    /** Cheaper stand-ins if the exact block can't be bought. */
    public static List<Item> fallbacks(Item item) {
        if (item == Items.DEEPSLATE) return List.of(Items.COBBLED_DEEPSLATE, Items.TUFF);
        if (item == Items.STONE) return List.of(Items.COBBLESTONE, Items.ANDESITE);
        if (item == Items.GRASS_BLOCK) return List.of(Items.DIRT);
        if (item == Items.NETHERRACK) return List.of(Items.COBBLESTONE);
        return List.of(Items.STONE, Items.DIRT, Items.COBBLESTONE);
    }

    /** Baritone schematic that only cares about the tunnel blocks. */
    public static class SealSchematic implements ISchematic {
        public final BlockPos min;
        private final int w, h, l;
        private final Map<BlockPos, BlockState> want; // relative pos -> block

        public SealSchematic(Map<BlockPos, BlockState> absolute) {
            int x0 = Integer.MAX_VALUE, y0 = x0, z0 = x0, x1 = Integer.MIN_VALUE, y1 = x1, z1 = x1;
            for (BlockPos p : absolute.keySet()) {
                x0 = Math.min(x0, p.getX()); y0 = Math.min(y0, p.getY()); z0 = Math.min(z0, p.getZ());
                x1 = Math.max(x1, p.getX()); y1 = Math.max(y1, p.getY()); z1 = Math.max(z1, p.getZ());
            }
            min = new BlockPos(x0, y0, z0);
            w = x1 - x0 + 1; h = y1 - y0 + 1; l = z1 - z0 + 1;
            want = new HashMap<>();
            absolute.forEach((p, s) -> want.put(p.subtract(min), s));
        }

        @Override public boolean inSchematic(int x, int y, int z, BlockState current) { return want.containsKey(new BlockPos(x, y, z)); }
        @Override public BlockState desiredState(int x, int y, int z, BlockState current, List<BlockState> approxPlaceable) {
            BlockState s = want.get(new BlockPos(x, y, z));
            return s != null ? s : current;
        }
        @Override public int widthX() { return w; }
        @Override public int heightY() { return h; }
        @Override public int lengthZ() { return l; }
    }
}
