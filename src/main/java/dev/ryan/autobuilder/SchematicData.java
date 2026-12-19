package dev.ryan.autobuilder;

import baritone.api.BaritoneAPI;
import baritone.api.schematic.IStaticSchematic;
import baritone.api.schematic.format.ISchematicFormat;
import net.minecraft.block.*;
import net.minecraft.block.enums.BedPart;
import net.minecraft.block.enums.DoubleBlockHalf;
import net.minecraft.block.enums.SlabType;
import net.minecraft.item.Item;
import net.minecraft.item.Items;
import net.minecraft.nbt.*;
import net.minecraft.state.property.Properties;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.*;

/** A loaded schematic: blocks (via Baritone's parser) + sign text + redstone settings to fix up. */
public class SchematicData {
    public final String name;
    public final IStaticSchematic schematic;
    /** Relative pos -> 4 lines of front text. */
    public final Map<BlockPos, String[]> signs = new HashMap<>();
    /** Relative pos -> crafter slots (0-8) that should be disabled. */
    public final Map<BlockPos, Set<Integer>> crafters = new HashMap<>();
    /** Water sources and waterlogged blocks, placed after everything else (bottom first). */
    public final List<BlockPos> waters = new ArrayList<>();
    /** Hoppers and crafters to empty after the build. */
    public final List<BlockPos> containers = new ArrayList<>();
    /** Minecarts, armor stands, item frames to place after the blocks. */
    public final List<EntitySpot> entities = new ArrayList<>();

    public record EntitySpot(net.minecraft.util.math.Vec3d rel, net.minecraft.entity.EntityType<?> type, Item item, net.minecraft.util.math.Direction facing) {}

    /** Relative positions of repeaters, comparators, note blocks, levers. */
    public final List<BlockPos> fixups = new ArrayList<>();

    private SchematicData(String name, IStaticSchematic schematic) {
        this.name = name;
        this.schematic = schematic;
    }

    public static SchematicData load(File file) throws Exception {
        ISchematicFormat fmt = BaritoneAPI.getProvider().getSchematicSystem().getByFile(file)
                .orElseThrow(() -> new IllegalArgumentException("Unsupported schematic format: " + file.getName()));
        IStaticSchematic s;
        try (InputStream in = new FileInputStream(file)) { s = fmt.parse(in); }
        SchematicData d = new SchematicData(file.getName(), s);

        for (int x = 0; x < s.widthX(); x++)
            for (int y = 0; y < s.heightY(); y++)
                for (int z = 0; z < s.lengthZ(); z++) {
                    BlockState st = get(s, x, y, z);
                    if (st == null) continue;
                    Block b = st.getBlock();
                    if (b instanceof HopperBlock || b instanceof CrafterBlock) d.containers.add(new BlockPos(x, y, z));
                    if (isWater(st)) d.waters.add(new BlockPos(x, y, z));
                    if (b instanceof RepeaterBlock || b instanceof ComparatorBlock
                            || b instanceof NoteBlock || b instanceof LeverBlock || b instanceof CrafterBlock)
                        d.fixups.add(new BlockPos(x, y, z));
                }

        d.waters.sort(Comparator.comparingInt(BlockPos::getY));
        try { d.readSigns(file); } catch (Exception e) {
            AutoBuilderMod.msg("§eCouldn't read sign text from schematic: " + e.getMessage());
        }
        return d;
    }

    /**
     * Safe block lookup. Multi-region litematics have gaps that belong to no region; Baritone
     * throws for those, so treat them as "nothing here".
     */
    public static BlockState get(IStaticSchematic s, int x, int y, int z) {
        try { return s.getDirect(x, y, z); }
        catch (RuntimeException e) { return null; }
    }
    public BlockState get(int x, int y, int z) { return get(schematic, x, y, z); }

    // ---------- water ----------

    /** A still water source, or a block that should be waterlogged. */
    public static boolean isWater(BlockState st) {
        if (st.contains(Properties.WATERLOGGED)) return st.get(Properties.WATERLOGGED);
        return st.getBlock() == Blocks.WATER && st.getFluidState().isStill();
    }

    /** Baritone's view: water spots are "don't care" so it never tries to place (or stalls on) water. */
    public baritone.api.schematic.ISchematic withoutWater() {
        IStaticSchematic s = schematic;
        return new baritone.api.schematic.ISchematic() {
            @Override public boolean inSchematic(int x, int y, int z, BlockState current) {
                BlockState w = get(s, x, y, z);
                if (w == null) return false;                       // gap between regions
                try { if (!s.inSchematic(x, y, z, current)) return false; } catch (RuntimeException e) { return false; }
                return w.getBlock() != Blocks.WATER;
            }
            @Override public BlockState desiredState(int x, int y, int z, BlockState current, List<BlockState> approx) {
                try { return s.desiredState(x, y, z, current, approx); }
                catch (RuntimeException e) { return current; }
            }
            @Override public int widthX() { return s.widthX(); }
            @Override public int heightY() { return s.heightY(); }
            @Override public int lengthZ() { return s.lengthZ(); }
        };
    }

    // ---------- materials ----------

    /** Item needed to place this state, or null if nothing to buy. */
    public static Item itemFor(BlockState st) {
        Block b = st.getBlock();
        if (st.isAir() || b instanceof FluidBlock) return null;
        if (st.contains(Properties.DOUBLE_BLOCK_HALF) && st.get(Properties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.UPPER) return null;
        if (st.contains(Properties.BED_PART) && st.get(Properties.BED_PART) == BedPart.HEAD) return null;
        if (b instanceof PistonHeadBlock) return null;
        if (b == Blocks.REDSTONE_WIRE) return Items.REDSTONE;
        if (b == Blocks.TRIPWIRE) return Items.STRING;
        Item it = b.asItem();
        return it == Items.AIR ? null : it;
    }

    static int countFor(BlockState st) {
        return st.contains(Properties.SLAB_TYPE) && st.get(Properties.SLAB_TYPE) == SlabType.DOUBLE ? 2 : 1;
    }

    /** Blocks still missing in the world (not counting what's in inventory). */
    public Map<Item, Integer> remaining(World world, BlockPos origin) { return remaining(world, origin, -1); }

    /** Lowest layer (relative Y) that still has missing blocks, or -1 if none. */
    public int lowestIncompleteLayer(World world, BlockPos origin) {
        BlockPos.Mutable p = new BlockPos.Mutable();
        for (int y = 0; y < schematic.heightY(); y++)
            for (int x = 0; x < schematic.widthX(); x++)
                for (int z = 0; z < schematic.lengthZ(); z++) {
                    BlockState want = get(x, y, z);
                    if (want == null || itemFor(want) == null) continue;
                    p.set(origin.getX() + x, origin.getY() + y, origin.getZ() + z);
                    if (world.getBlockState(p).getBlock() != want.getBlock()) return y;
                }
        return -1;
    }

    /** layer = only that relative Y (blocks only, no entities); -1 = everything. */
    public Map<Item, Integer> remaining(World world, BlockPos origin, int layer) {
        Map<Item, Integer> need = new LinkedHashMap<>();
        BlockPos.Mutable p = new BlockPos.Mutable();
        for (int x = 0; x < schematic.widthX(); x++)
            for (int y = 0; y < schematic.heightY(); y++)
                for (int z = 0; z < schematic.lengthZ(); z++) {
                    if (layer >= 0 && y != layer) continue;
                    BlockState want = get(x, y, z);
                    if (want == null) continue;
                    Item it = itemFor(want);
                    if (it == null) continue;
                    p.set(origin.getX() + x, origin.getY() + y, origin.getZ() + z);
                    if (world.getBlockState(p).getBlock() == want.getBlock()) continue;
                    need.merge(it, countFor(want), Integer::sum);
                }
        if (layer >= 0) return need;
        for (EntitySpot e : entities) {
            var at = new net.minecraft.util.math.Vec3d(origin.getX(), origin.getY(), origin.getZ()).add(e.rel());
            if (!entityPresent(world, at, e.type())) need.merge(e.item(), 1, Integer::sum);
        }
        return need;
    }

    /** {blocks already right, total blocks} — air in the schematic isn't counted. */
    public int[] progress(World world, BlockPos origin) {
        int done = 0, total = 0;
        BlockPos.Mutable p = new BlockPos.Mutable();
        for (int x = 0; x < schematic.widthX(); x++)
            for (int y = 0; y < schematic.heightY(); y++)
                for (int z = 0; z < schematic.lengthZ(); z++) {
                    BlockState want = get(x, y, z);
                    if (want == null || want.isAir()) continue;
                    total++;
                    p.set(origin.getX() + x, origin.getY() + y, origin.getZ() + z);
                    if (world.getBlockState(p).getBlock() == want.getBlock()) done++;
                }
        return new int[]{done, total};
    }

    // ---------- sign text ----------

    private void readSigns(File file) throws Exception {
        NbtCompound root;
        try (InputStream in = new FileInputStream(file)) {
            root = NbtIo.readCompressed(in, NbtSizeTracker.ofUnlimitedBytes());
        }
        String n = file.getName().toLowerCase(Locale.ROOT);
        if (n.endsWith(".litematic")) readLitematicSigns(root);
        else if (n.endsWith(".schem")) readSpongeSigns(root);
        // .schematic (MCEdit) is pre-1.13 and has no modern sign text; skipped.
    }

    private void readLitematicSigns(NbtCompound root) {
        NbtCompound regions = Nbt.comp(root, "Regions");
        if (regions == null) return;
        // Baritone places the overall min corner of all regions at the origin.
        int gx = Integer.MAX_VALUE, gy = Integer.MAX_VALUE, gz = Integer.MAX_VALUE;
        Map<String, int[]> mins = new HashMap<>();
        for (String key : regions.getKeys()) {
            NbtCompound r = Nbt.comp(regions, key);
            NbtCompound pos = Nbt.comp(r, "Position"), size = Nbt.comp(r, "Size");
            int[] m = {
                    Nbt.i(pos, "x") + Math.min(0, Nbt.i(size, "x") + 1),
                    Nbt.i(pos, "y") + Math.min(0, Nbt.i(size, "y") + 1),
                    Nbt.i(pos, "z") + Math.min(0, Nbt.i(size, "z") + 1)};
            mins.put(key, m);
            gx = Math.min(gx, m[0]); gy = Math.min(gy, m[1]); gz = Math.min(gz, m[2]);
        }
        for (String key : regions.getKeys()) {
            NbtCompound r = Nbt.comp(regions, key);
            NbtList tes = Nbt.list(r, "TileEntities");
            if (tes == null) tes = new NbtList();
            int[] m = mins.get(key);
            NbtList ents = Nbt.list(r, "Entities");
            if (ents != null) for (int i = 0; i < ents.size(); i++)
                if (ents.get(i) instanceof NbtCompound e) addEntity(m[0] - gx, m[1] - gy, m[2] - gz, e);
            for (int i = 0; i < tes.size(); i++) {
                if (!(tes.get(i) instanceof NbtCompound te)) continue;
                BlockPos rel = new BlockPos(m[0] - gx + Nbt.i(te, "x"), m[1] - gy + Nbt.i(te, "y"), m[2] - gz + Nbt.i(te, "z"));
                addBlockEntity(rel, te);
            }
        }
    }

    private void readSpongeSigns(NbtCompound root) {
        NbtCompound s = Nbt.comp(root, "Schematic") != null ? Nbt.comp(root, "Schematic") : root; // v3 vs v2
        NbtList tes = Nbt.list(Nbt.comp(s, "Blocks"), "BlockEntities");                       // v3
        if (tes == null) tes = Nbt.list(s, "BlockEntities");                                    // v2
        NbtList ents = Nbt.list(s, "Entities");
        if (ents != null) {
            // v2 entity positions are world-relative to the paste offset; v3 to the schematic origin.
            int[] off = Nbt.comp(root, "Schematic") == null ? Nbt.ints(s, "Offset") : null;
            for (int i = 0; i < ents.size(); i++) {
                if (!(ents.get(i) instanceof NbtCompound e)) continue;
                NbtCompound data = Nbt.comp(e, "Data") != null ? Nbt.comp(e, "Data") : e;
                if (Nbt.str(data, "id") == null && Nbt.str(e, "Id") != null) data.putString("id", Nbt.str(e, "Id"));
                if (Nbt.list(data, "Pos") == null && Nbt.list(e, "Pos") != null) data.put("Pos", Nbt.list(e, "Pos"));
                // Use the offset only if the raw position isn't already inside the schematic.
                NbtList ps = Nbt.list(data, "Pos");
                boolean inside = ps != null && ps.size() >= 3 && insideBounds(ps);
                if (!inside && off != null && off.length == 3) addEntity(-off[0], -off[1], -off[2], data);
                else addEntity(0, 0, 0, data);
            }
        }
        if (tes == null) return;
        for (int i = 0; i < tes.size(); i++) {
            if (!(tes.get(i) instanceof NbtCompound te)) continue;
            int[] p = Nbt.ints(te, "Pos");
            if (p == null || p.length < 3) continue;
            NbtCompound data = Nbt.comp(te, "Data") != null ? Nbt.comp(te, "Data") : te;
            addBlockEntity(new BlockPos(p[0], p[1], p[2]), data);
        }
    }

    private boolean insideBounds(NbtList ps) {
        double[] d = new double[3];
        for (int i = 0; i < 3; i++) d[i] = ps.get(i) instanceof AbstractNbtNumber n ? n.doubleValue() : -1;
        return d[0] >= -1 && d[1] >= -1 && d[2] >= -1
                && d[0] <= schematic.widthX() + 1 && d[1] <= schematic.heightY() + 1 && d[2] <= schematic.lengthZ() + 1;
    }

    private void addEntity(double ox, double oy, double oz, NbtCompound e) {
        String id = Nbt.str(e, "id");
        if (id == null) id = Nbt.str(e, "Id");
        NbtList pos = Nbt.list(e, "Pos");
        if (id == null || pos == null || pos.size() < 3) return;
        var type = net.minecraft.entity.EntityType.get(id).orElse(null);
        if (type == null) return;
        Item item = switch (net.minecraft.registry.Registries.ENTITY_TYPE.getId(type).getPath()) {
            case "minecart" -> Items.MINECART;
            case "chest_minecart" -> Items.CHEST_MINECART;
            case "hopper_minecart" -> Items.HOPPER_MINECART;
            case "tnt_minecart" -> Items.TNT_MINECART;
            case "furnace_minecart" -> Items.FURNACE_MINECART;
            case "armor_stand" -> Items.ARMOR_STAND;
            case "item_frame" -> Items.ITEM_FRAME;
            case "glow_item_frame" -> Items.GLOW_ITEM_FRAME;
            default -> null;
        };
        if (item == null) return;
        double[] d = new double[3];
        for (int i = 0; i < 3; i++) d[i] = pos.get(i) instanceof AbstractNbtNumber n ? n.doubleValue() : 0;
        var facing = net.minecraft.util.math.Direction.byId(Nbt.i(e, "Facing"));
        entities.add(new EntitySpot(new net.minecraft.util.math.Vec3d(d[0] + ox, d[1] + oy, d[2] + oz), type, item, facing));
    }

    /** Is the entity already there in the world? */
    public static boolean entityPresent(World world, net.minecraft.util.math.Vec3d at, net.minecraft.entity.EntityType<?> type) {
        var box = new net.minecraft.util.math.Box(at, at).expand(0.8);
        return !world.getOtherEntities(null, box, en -> en.getType() == type).isEmpty();
    }

    private void addBlockEntity(BlockPos rel, NbtCompound te) {
        int[] disabled = Nbt.ints(te, "disabled_slots");
        if (disabled != null && disabled.length > 0) {
            Set<Integer> set = new HashSet<>();
            for (int i : disabled) if (i >= 0 && i < 9) set.add(i);
            crafters.put(rel, set);
            return;
        }
        addSign(rel, te);
    }

    private void addSign(BlockPos rel, NbtCompound te) {
        String[] lines = new String[]{"", "", "", ""};
        boolean any = false;
        NbtList msgs = Nbt.list(Nbt.comp(te, "front_text"), "messages");   // 1.20+
        if (msgs != null) {
            for (int i = 0; i < Math.min(4, msgs.size()); i++) {
                lines[i] = Nbt.plainText(msgs.get(i));
                any |= !lines[i].isEmpty();
            }
        } else {
            for (int i = 0; i < 4; i++) {                                    // pre-1.20
                NbtElement e = te.get("Text" + (i + 1));
                if (e != null) { lines[i] = Nbt.plainText(e); any |= !lines[i].isEmpty(); }
            }
        }
        if (any) signs.put(rel, lines);
    }
}
