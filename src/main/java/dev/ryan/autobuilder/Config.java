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
    public int pagesToScan = 2;
    /** Ticks to wait between GUI actions (20 ticks = 1s). */
    public int actionDelayTicks = 8;
    /** Bottom-right slot of /ah that goes to the next page. */
    public int nextPageSlot = 53;
    /** Number of listing slots on an /ah page (top 5 rows). */
    public int listingSlots = 45;

    private static final Path FILE = FabricLoader.getInstance().getConfigDir().resolve("autobuilder.json");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    public static Config load() {
        try {
            if (Files.exists(FILE)) return GSON.fromJson(Files.readString(FILE), Config.class);
        } catch (Exception ignored) {}
        Config c = new Config();
        c.save();
        return c;
    }

    public void save() {
        try { Files.writeString(FILE, GSON.toJson(this)); } catch (Exception ignored) {}
    }
}
