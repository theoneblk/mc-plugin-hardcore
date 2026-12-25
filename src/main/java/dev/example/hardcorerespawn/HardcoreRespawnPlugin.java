package dev.example.hardcorerespawn;

import dev.example.hardcorerespawn.worldcore.WorldLink;
import dev.example.worldcore.api.ConfigException;
import dev.example.worldcore.api.ConfigFile;
import dev.example.worldcore.api.StorageException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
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
        try {
            worldLink = WorldLink.connect(this);
        } catch (IllegalStateException e) {
            getLogger().severe(e.getMessage() + " Disabling " + getName() + ".");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        Settings settings;
        try {
            ConfigFile.Loaded<Settings> loaded = Settings.load(this);
            loaded.warnings().forEach(warning -> getLogger().warning("config.yml: " + warning));
            settings = loaded.settings();
        } catch (ConfigException e) {
            e.errors().forEach(error -> getLogger().severe("config.yml: " + error));
            getLogger().severe("Fix config.yml and restart. " + getName() + " is disabled.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        RecordStore store = null;
        ExecutorService writer = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "HardcoreRespawn-DB");
            thread.setDaemon(true);
            return thread;
        });
        try {
            Path folder = getDataFolder().toPath();
            Path data = Files.createDirectories(folder.resolve("data"));
            Path legacy = folder.resolve("data.mv.db");
            if (!Files.notExists(legacy)) {
                Files.move(legacy, data.resolve("hardcorerespawn.mv.db"));
            }
            store = new H2RecordStore(data.resolve("hardcorerespawn"));
            records = new RecordService(store, writer, getLogger());
        } catch (IOException | StorageException e) {
            getLogger().severe("Could not start storage: " + e.getMessage());
            writer.shutdown();
            if (store != null) {
                store.close();
            }
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        worldLink.includeInBackup(this, records::backUpTo);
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
