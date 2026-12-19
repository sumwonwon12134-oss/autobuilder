package dev.ryan.autobuilder;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.nio.file.Files;
import java.nio.file.Path;

public class Config {
    /** Max price per single item. 0 = no cap (always buy cheapest). */
    public double maxUnitPrice = 0;
    /** Stop buying once this much has been spent in one job. 0 = no limit. */
    public double maxTotalSpend = 0;
    /** How many /ah pages to compare before buying. */
    public int pagesToScan = 5;
    /** Bumped when defaults change so old config files get the new values. */
    public int configVersion;
    /** Ticks to wait between GUI actions (20 ticks = 1s). */
    public int actionDelayTicks = 8;
    /** Command used to random-teleport (no slash). */
    public String rtpCommand = "rtp";
    /** If /rtp opens a menu, click the item whose name contains this. */
    public String rtpMenuChoice = "overworld";
    /** Region to /rtp into: "NA West", "NA East", "EU", "Asia", or "Any". */
    public String rtpRegion = "NA West";
    /** Buy this many cheap blocks (cobblestone) for Baritone to pillar/bridge/block lava with. */
    public int tempBlocks = 64;
    /** When the job is done, sell leftover bought blocks and dug-up junk with /sell. */
    public boolean sellLeftovers = true;
    /** How many /rtp tries before giving up. */
    public int rtpAttempts = 20;
    /** Only accept spots this far from 0,0 (e.g. 130000 = beyond ±130,000). 0 = off. */
    public int minCoord = 130000;
    /** true = both X and Z must be past minCoord; false = either one. */
    public boolean minCoordBothAxes = true;
    /** Look for player bases within this many chunks (16 blocks each). */
    public int baseCheckChunks = 6;
    /** Teleport again if at least this many player-made things are nearby. */
    public int baseBlockLimit = 4;
    /** Seconds to wait between /rtp tries (server cooldown). */
    public int rtpCooldownSeconds = 15;
    /** Y level to dig down to for hidden builds (bedrock is at -64). */
    public int hideY = -50;
    /** Blocks of solid rock required around the build on every side. */
    public int hideMargin = 4;
    /** Reject a spot if more than this % of the area around it is cave air. */
    public int hideMaxAirPercent = 8;
    /** Leave if another player is within this many blocks. */
    public int hidePlayerRadius = 150;

    // ---- guard ----
    public boolean guardEnabled = true;
    /** Keep a totem in the offhand; buy one from /ah if none left. */
    public boolean autoTotem = true;
    public boolean buyTotems = true;
    /** At or below this health (2 = one heart) escape with a pearl if something is attacking, then eat. */
    public float dangerHealth = 8;
    /** Eat golden carrots when hunger drops to this (20 = full). */
    public int eatHunger = 14;
    /** Disconnect if another player comes near while a build/buy job is running. */
    public boolean leaveOnPlayer = true;
    public int leaveRadius = 64;
    /** Player names that won't make you leave. */
    public java.util.List<String> friends = new java.util.ArrayList<>();

    // ---- tunnel / supplies ----
    /** After a hidden build, put back every block that was dug out to get there. */
    public boolean sealTunnel = true;
    /** /sethome name used inside the hidden base before sealing ("" = don't). */
    public String homeName = "base";
    /** Buy golden carrots when you have fewer than foodMin. */
    public boolean autoBuyFood = true;
    public int foodMin = 16;
    public int foodBuy = 64;
    /** Fix pickaxes/shovels/axes when durability drops below this %. */
    public boolean autoRepair = true;
    public int repairBelowPercent = 20;
    /** If your rank has a repair command (e.g. "repair"), it's used first. */
    public String repairCommand = "";

    // ---- starter kit (bought before each job if missing) ----
    public boolean buyStarterKit = true;
    public int kitTotems = 2;
    public int kitCarrots = 64;
    public int kitPearls = 16;
    /** Tools must have at least these enchants (and never Silk Touch) or they won't be bought. */
    public int kitMinEfficiency = 5;
    public int kitMinUnbreaking = 3;
    public boolean kitRequireMending = true;
    /** Never buy damaged tools/armor from /ah. */
    public boolean requireFullDurability = true;

    // ---- servers ----
    public static class ServerEntry {
        public String name, address;
        public ServerEntry() {}
        public ServerEntry(String n, String a) { name = n; address = a; }
    }
    /** Servers shown in the picker. Add your own in the menu. */
    public java.util.List<ServerEntry> servers = new java.util.ArrayList<>(java.util.List.of(
            new ServerEntry("DonutSMP (main, US)", "donutsmp.net"),
            new ServerEntry("DonutSMP play", "play.donutsmp.net"),
            new ServerEntry("DonutSMP Asia", "asia.donutsmp.net")));

    /** Bottom-right slot of /ah that goes to the next page. */
    public int nextPageSlot = 53;
    /** Number of listing slots on an /ah page (top 5 rows). */
    public int listingSlots = 45;

    private static final Path FILE = FabricLoader.getInstance().getConfigDir().resolve("autobuilder.json");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    public static Config load() {
        try {
            if (Files.exists(FILE)) {
                Config c = GSON.fromJson(Files.readString(FILE), Config.class);
                if (c.configVersion < 2) { c.pagesToScan = Math.max(c.pagesToScan, 5); c.configVersion = 2; c.save(); }
                if (c.configVersion < 3) { c.minCoord = 130000; c.minCoordBothAxes = true; c.configVersion = 3; c.save(); }
                return c;
            }
        } catch (Exception ignored) {}
        Config c = new Config();
        c.configVersion = 3;
        c.save();
        return c;
    }

    public void save() {
        try { Files.writeString(FILE, GSON.toJson(this)); } catch (Exception ignored) {}
    }
}
