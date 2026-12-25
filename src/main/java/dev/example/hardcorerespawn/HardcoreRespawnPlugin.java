package dev.example.hardcorerespawn;

import dev.example.hardcorerespawn.worldcore.WorldLink;
import dev.example.worldcore.api.ConfigFile;
import dev.example.worldcore.api.Database;
import dev.example.worldcore.api.SaveQueue;
import dev.example.worldcore.api.StorageException;
import dev.example.worldcore.api.WorldCore;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.concurrent.TimeUnit;
import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Hardcore mode with timed respawns.
 *
 * <p>Players who die are held in spectator mode for a configurable time that
 * grows with their death count, then returned to normal play.
 */
public final class HardcoreRespawnPlugin extends JavaPlugin {

    private static final long SAVE_RETRY_SECONDS = 30;

    private WorldLink worldLink;
    private RecordService records;

    @Override
    public void onEnable() {
        worldLink = WorldCore.connectOrDisable(this, () -> WorldLink.connect(this));
        if (worldLink == null) {
            return;
        }

        Settings settings = ConfigFile.loadOrDisable(this, () -> Settings.load(this));
        if (settings == null) {
            return;
        }

        RecordStore store = null;
        try {
            Path folder = getDataFolder().toPath();
            Path file = Database.fileFor(this);
            Files.createDirectories(file.getParent());
            Path legacy = folder.resolve("data.mv.db");
            if (!Files.notExists(legacy)) {
                Files.move(legacy, file.resolveSibling("hardcorerespawn.mv.db"));
            }
            store = new H2RecordStore(file);
            records = new RecordService(store, new SaveQueue(this), getLogger());
        } catch (IOException | StorageException e) {
            getLogger().severe("Could not start storage: " + e.getMessage());
            if (store != null) {
                store.close();
            }
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        worldLink.includeInBackup(records::backUpTo);
        RespawnManager manager = new RespawnManager(
                this, records, settings, Clock.systemUTC(), worldLink);
        manager.applySettings(settings);

        getServer().getPluginManager()
                .registerEvents(new DeathListener(manager, worldLink), this);

        PluginCommand command = getCommand("hardcorerespawn");
        if (command != null) {
            RespawnCommand executor = new RespawnCommand(this, manager, worldLink);
            command.setExecutor(executor);
            command.setTabCompleter(executor);
        }

        getServer().getScheduler()
                .runTaskTimer(this, manager::tick, 20L, 20L);

        // Not tied to server ticks. The server cancels it on disable.
        RecordService service = records;
        getServer().getAsyncScheduler().runAtFixedRate(
                this, task -> service.retryUnsaved(),
                SAVE_RETRY_SECONDS, SAVE_RETRY_SECONDS, TimeUnit.SECONDS);

        getLogger().info("HardcoreRespawn enabled.");
    }

    @Override
    public void onDisable() {
        if (records != null) {
            records.close();
            records = null;
        }
    }
}
