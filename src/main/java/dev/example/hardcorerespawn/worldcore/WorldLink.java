package dev.example.hardcorerespawn.worldcore;

import dev.example.worldcore.api.ApiVersion;
import dev.example.worldcore.api.Attackers;
import dev.example.worldcore.api.BackupPart;
import dev.example.worldcore.api.FailureLog;
import dev.example.worldcore.api.HistoryEvent;
import dev.example.worldcore.api.Key;
import dev.example.worldcore.api.Namespace;
import dev.example.worldcore.api.Notice;
import dev.example.worldcore.api.Region;
import dev.example.worldcore.api.WorldCore;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/**
 * Records counted deaths in WorldCore's region history, shows the countdown on WorldCore's
 * shared action bar, and looks up player names.
 *
 * <p>A WorldCore failure is logged once per kind and then swallowed, so it never stops a death
 * or a respawn.
 */
public final class WorldLink {

    private static final String NAMESPACE = "hardcorerespawn";
    private static final Key DEATH = new Key(NAMESPACE, "death");
    private static final Key COUNTDOWN = new Key(NAMESPACE, "countdown");

    private final WorldCore core;
    private final Namespace namespace;
    private final FailureLog failures;

    private WorldLink(WorldCore core, Namespace namespace, Logger logger) {
        this.core = core;
        this.namespace = namespace;
        this.failures = new FailureLog(logger);
    }

    /**
     * Connects to WorldCore, which {@code depend} in plugin.yml enables first.
     *
     * @param plugin this plugin
     * @return the link
     * @throws IllegalStateException if WorldCore did not start, its API version is
     *     incompatible, or it refuses this plugin the {@code hardcorerespawn} namespace
     */
    public static WorldLink connect(Plugin plugin) {
        WorldCore service = WorldCore.connect(plugin, ApiVersion.CURRENT);
        Namespace namespace = service.claim(plugin);
        return new WorldLink(service, namespace, plugin.getLogger());
    }

    /**
     * Records a counted death in the history of the base region at the location. Nothing is
     * recorded if there is no region there.
     *
     * @param player the player who died
     * @param location where they died
     * @param now the time of the death, in epoch milliseconds
     */
    public void recordDeath(Player player, Location location, long now) {
        failures.run("record a death", () -> {
            if (location.getWorld() == null) {
                return;
            }
            Region region = core.baseRegion(location.getWorld().getUID(),
                    location.getBlockX(), location.getBlockZ()).orElse(null);
            if (region == null) {
                return;
            }
            namespace.record(new HistoryEvent(region.id(), DEATH, now, player.getName(),
                    player.getUniqueId() + ":" + now));
        });
    }

    public void showSidebar(Player player, int deaths, String status) {
        failures.run("show the sidebar", () -> core.sidebar().setSection(COUNTDOWN, player.getUniqueId(),
                Component.text("Hardcore", NamedTextColor.RED),
                List.of(Component.text(status), Component.text("Deaths: " + deaths))));
    }

    public void clearSidebar(Player player) {
        failures.run("clear the sidebar", () -> core.sidebar().clearSection(COUNTDOWN, player.getUniqueId()));
    }

    /**
     * Shows the countdown on the player's action bar.
     *
     * @param player the waiting player
     * @param text the countdown text
     */
    public void showCountdown(Player player, Component text) {
        failures.run("show the countdown", () -> core.actionBar().setLine(COUNTDOWN, player.getUniqueId(), text));
    }

    /**
     * Removes the countdown from the player's action bar, if this plugin set one.
     *
     * @param player the player
     */
    public void clearCountdown(Player player) {
        failures.run("clear the countdown", () -> core.actionBar().clearLine(COUNTDOWN, player.getUniqueId()));
    }

    /** Who is behind damage, a kill or an explosion. */
    public Attackers attackers() {
        return core.attackers();
    }

    /** The name a player last joined with, or their id if it is not known. */
    public String nameOf(UUID player) {
        return core.playerName(player).orElseGet(player::toString);
    }

    /** Finds a player who has joined this server, ignoring case. */
    public Optional<UUID> playerId(String name) {
        return core.playerId(name);
    }

    /** Adds the plugin's database to WorldCore's backups. */
    public void includeInBackup(Plugin plugin, BackupPart part) {
        core.includeInBackup(plugin, part);
    }

    /** Tells players something; WorldCore decides who sees it. */
    public void publish(Notice notice) {
        failures.run("publish a notice", () -> core.publish(notice));
    }
}
