package dev.example.hardcorerespawn;

import dev.example.hardcorerespawn.worldcore.WorldLink;
import dev.example.worldcore.api.Durations;
import dev.example.worldcore.api.Notice;
import java.time.Clock;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDamageEvent.DamageCause;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

/**
 * Core behaviour. Everything here runs on the main server thread.
 *
 * <p>Lifecycle of a death:
 * <ol>
 *   <li>The player dies: a record with a future {@code respawnAt} is stored.
 *   <li>They respawn (vanilla hardcore puts them in spectator): the plugin
 *       makes sure they are in spectator and tells them how long to wait.
 *   <li>While waiting they are kept in spectator, including after
 *       reconnecting.
 *   <li>When the timer ends they are returned to the default gamemode and
 *       teleported to their respawn point.
 * </ol>
 */
final class RespawnManager {

    static final String BYPASS_PERMISSION = "hardcorerespawn.bypass";

    private final Plugin plugin;
    private final Server server;
    private final RecordService records;
    private final Clock clock;
    private final MiniMessage miniMessage = MiniMessage.miniMessage();
    private final WorldLink links;

    /** Players whose gamemode this plugin is changing right now. */
    private final Set<UUID> internalChanges = new HashSet<>();

    /**
     * Players being teleported just before they are released. Holds the
     * player object so that a reconnect is not mistaken for the old session.
     */
    private final Map<UUID, Player> releasing = new HashMap<>();

    /** When each recently released player can be hurt again. */
    private final Map<UUID, Long> graceUntil = new HashMap<>();

    private Settings settings;

    RespawnManager(
            Plugin plugin,
            RecordService records,
            Settings settings,
            Clock clock,
            WorldLink links
    ) {
        this.plugin = plugin;
        this.server = plugin.getServer();
        this.records = records;
        this.settings = settings;
        this.clock = clock;
        this.links = links;
    }

    Settings settings() {
        return settings;
    }

    /** Switches to new settings and applies them to the loaded worlds. */
    void applySettings(Settings newSettings) {
        this.settings = newSettings;
        server.getWorlds().forEach(this::handleWorldLoad);

        if (server.getWorlds().stream().noneMatch(this::isTracking)) {
            plugin.getLogger().warning("None of the loaded worlds are "
                    + "hardcore, so deaths are not being tracked. Set "
                    + "make-all-worlds-hardcore: true in this plugin's config "
                    + "to convert every world (permanent), enable hardcore in "
                    + "a world's level.dat, or set only-when-hardcore: false. "
                    + "hardcore=true in server.properties only applies to "
                    + "newly generated worlds.");
        }

        Settings.Rescue rescue = newSettings.rescue();
        if (rescue != null && (!rescue.item().isItem()
                || rescue.amount() > rescue.item().getMaxStackSize())) {
            plugin.getLogger().warning("Nobody can hold " + rescue.amount()
                    + " x " + rescue.item().getKey().getKey() + " in one hand,"
                    + " so rescuing will not work. Check rescue.item and"
                    + " rescue.amount.");
        }
    }

    /** The time all waits are measured against, in epoch millis. */
    long now() {
        return clock.millis();
    }

    PlayerRecord record(UUID id) {
        return records.get(id);
    }

    /** Players who still have to wait, soonest to respawn first. */
    List<PlayerRecord> waiting() {
        long now = clock.millis();
        return records.all().stream()
                .filter(record -> record.isLocked(now))
                .sorted(Comparator.comparingLong(PlayerRecord::respawnAt))
                .toList();
    }

    // ------------------------------------------------------------------
    // Event entry points
    // ------------------------------------------------------------------

    void handleWorldLoad(World world) {
        if (settings.makeAllWorldsHardcore() && !world.isHardcore()) {
            world.setHardcore(true);
            plugin.getLogger().info(
                    "Enabled hardcore on world '" + world.getName() + "'.");
        }
    }

    /**
     * Counts a death if Hardcore handles it.
     *
     * @return true if the death was counted, false if it was exempt or not tracked
     */
    boolean handleDeath(Player player) {
        if (!isTracking(player.getWorld())
                || player.hasPermission(BYPASS_PERMISSION)) {
            return false;
        }

        UUID id = player.getUniqueId();
        long now = clock.millis();
        PlayerRecord previous = records.get(id);
        if (previous != null
                && previous.hasPendingRespawn()
                && player.getGameMode() == GameMode.SPECTATOR) {
            // e.g. /kill or the void: they have not been returned to play
            // since their last death, so don't punish twice.
            return false;
        }

        EntityDamageEvent damage = player.getLastDamageCause();
        Player killer = links.attackers().killerOf(player);
        double multiplier = settings.penaltyMultiplier(
                damage == null ? null : damage.getCause(),
                killer != null && !killer.getUniqueId().equals(id));
        if (multiplier == 0) {
            plugin.getLogger().info(player.getName()
                    + " died, but this cause of death does not count.");
            return false;
        }

        PlayerRecord next = settings.policy().recordDeath(
                id, previous, now, multiplier);
        records.put(next);

        plugin.getLogger().info(player.getName() + " died (death #"
                + next.deaths() + "); " + (next.isOutOfLives()
                ? "out of lives."
                : "may respawn in " + remaining(next, now) + "."));
        return true;
    }

    void handleRespawn(Player player) {
        // Vanilla changes the gamemode after the respawn event, so act on the
        // next tick.
        server.getScheduler().runTask(plugin, () -> afterRespawn(player));
    }

    void handleJoin(Player player) {
        UUID id = player.getUniqueId();
        PlayerRecord record = records.get(id);
        if (record == null) {
            return;
        }

        if (!record.hasPendingRespawn()) {
            return;
        }

        long now = clock.millis();
        if (record.isLocked(now)) {
            lock(player, record, "still-dead");
            // force-gamemode or other plugins may act after the join event.
            server.getScheduler().runTask(plugin, () -> reassert(player));
        } else if (!player.isDead()) {
            release(player, true);
        }
        // A dead player whose timer has ended is released in afterRespawn().
    }

    /** True if a change to {@code newMode} for this player must be blocked. */
    boolean shouldBlockGameModeChange(UUID id, GameMode newMode) {
        if (newMode == GameMode.SPECTATOR
                || internalChanges.contains(id)) {
            return false;
        }
        return isLocked(id);
    }

    /** True if this player may not jump to, or look through, others. */
    boolean shouldBlockSpectating(UUID id) {
        return settings.blockSpectatorTeleport() && isLocked(id);
    }

    /**
     * True if this move should be undone because it enters a solid block.
     */
    boolean shouldBlockNoclip(Player player, Location from, Location to) {
        if (!settings.blockNoclip()
                || player.getGameMode() != GameMode.SPECTATOR
                || !isLocked(player.getUniqueId())
                // Looking at the block would load the chunk and stall the
                // server while a spectator outruns their view distance.
                || !to.isChunkLoaded()) {
            return false;
        }
        // If they are already inside a block, let them move so they can get out.
        return isInsideSolid(to) && !isInsideSolid(from);
    }

    /** True if a just-released player must not take this damage. */
    boolean shouldBlockDamage(UUID id, DamageCause cause) {
        Long until = graceUntil.get(id);
        return until != null
                && clock.millis() < until
                // Blocking these would leave them falling, or break /kill.
                && cause != DamageCause.VOID
                && cause != DamageCause.KILL
                && cause != DamageCause.SUICIDE;
    }

    /** Attacking gives up the protection, so it cannot be used to fight. */
    void endGrace(UUID id) {
        graceUntil.remove(id);
    }

    /** Runs once a second. */
    void tick() {
        long now = clock.millis();
        Settings current = settings;
        // More than a full period left means the clock was set back, which
        // must not make anyone invincible until it catches up.
        long grace = current.gracePeriod() == null
                ? 0 : current.gracePeriod().toMillis();
        graceUntil.values().removeIf(
                until -> until <= now || until > now + grace);

        Collection<? extends Player> online = server.getOnlinePlayers();
        Set<UUID> counted = new HashSet<>();
        for (Player player : online) {
            PlayerRecord record = records.get(player.getUniqueId());
            if (record == null
                    || !record.hasPendingRespawn()
                    || player.isDead()) {
                links.clearSidebar(player);
                continue;
            }
            PlayerRecord started = record.startedBy(now);
            if (started != record) {
                record = started;
                records.put(record);
            }

            if (record.isLocked(now)) {
                if (player.getGameMode() != GameMode.SPECTATOR) {
                    setGameMode(player, GameMode.SPECTATOR);
                }
                links.showSidebar(player, record.deaths(), record.isOutOfLives()
                        ? "Out of lives" : "Respawn in " + remaining(record, now));
                if (current.actionBar()
                        && player.getGameMode() == GameMode.SPECTATOR) {
                    String template = current.messages().get(
                            record.isOutOfLives()
                                    ? "action-bar-out-of-lives"
                                    : "action-bar");
                    if (!template.isBlank()) {
                        links.showCountdown(player, render(
                                template, record, remaining(record, now)));
                        counted.add(player.getUniqueId());
                    }
                }
            } else {
                release(player, true);
            }
        }

        // Anyone without a countdown this second must not keep an old one.
        for (Player player : online) {
            if (!counted.contains(player.getUniqueId())) {
                links.clearCountdown(player);
            }
        }
    }

    // ------------------------------------------------------------------
    // Rescue
    // ------------------------------------------------------------------

    enum RescueResult {
        DISABLED, RESCUER_IS_DEAD, NOT_WAITING, OUT_OF_LIVES, CANNOT_PAY, DONE
    }

    /**
     * Lets one player end another's wait by paying with the item in their
     * main hand. Nothing is taken unless the rescue succeeds.
     */
    RescueResult rescue(Player rescuer, UUID targetId) {
        Settings.Rescue rules = settings.rescue();
        if (rules == null) {
            return RescueResult.DISABLED;
        }
        if (rescuer.isDead()
                || rescuer.getGameMode() == GameMode.SPECTATOR
                || isLocked(rescuer.getUniqueId())) {
            return RescueResult.RESCUER_IS_DEAD;
        }
        if (!isLocked(targetId)) {
            return RescueResult.NOT_WAITING;
        }
        PlayerRecord target = records.get(targetId);
        if (target.isOutOfLives() && !rules.outOfLives()) {
            return RescueResult.OUT_OF_LIVES;
        }

        // Only the held item counts, so nobody loses a special one by
        // accident.
        ItemStack held = rescuer.getInventory().getItemInMainHand();
        if (held.getType() != rules.item()
                || held.getAmount() < rules.amount()) {
            return RescueResult.CANNOT_PAY;
        }
        held.setAmount(held.getAmount() - rules.amount());
        rescuer.getInventory().setItemInMainHand(held);

        plugin.getLogger().info(
                rescuer.getName() + " rescued " + links.nameOf(targetId) + ".");
        Player online = server.getPlayer(targetId);
        if (online != null) {
            String template = settings.messages().get("rescued");
            if (!template.isBlank()) {
                links.publish(Notice.answer(online).chat(miniMessage.deserialize(template,
                        Placeholder.unparsed("rescuer", rescuer.getName()))));
            }
        }
        revive(targetId);
        return RescueResult.DONE;
    }

    // ------------------------------------------------------------------
    // Admin operations
    // ------------------------------------------------------------------

    /** Ends a player's wait immediately. Returns false if none was pending. */
    boolean revive(UUID id) {
        PlayerRecord record = records.get(id);
        if (record == null || !record.hasPendingRespawn()) {
            return false;
        }
        records.put(record.ready(clock.millis()));
        releaseIfAlive(id);
        return true;
    }

    /** Forgets a player's deaths and ends any wait. */
    void reset(UUID id) {
        PlayerRecord record = records.get(id);
        if (record == null) {
            return;
        }
        if (!record.hasPendingRespawn()) {
            records.remove(id);
            return;
        }

        long now = clock.millis();
        // Keep a "ready" record so an offline player is still returned to
        // normal play when they next join.
        records.put(record.withDeaths(0, now).ready(now));
        releaseIfAlive(id);
    }

    void setDeaths(UUID id, int deaths) {
        PlayerRecord record = records.get(id);
        PlayerRecord updated = record == null
                ? new PlayerRecord(id, deaths, clock.millis(), 0L)
                : record.withDeaths(deaths, clock.millis());

        if (deaths == 0 && !updated.hasPendingRespawn()) {
            records.remove(id);
        } else {
            records.put(updated);
        }
    }

    // ------------------------------------------------------------------
    // Internals
    // ------------------------------------------------------------------

    private boolean isLocked(UUID id) {
        PlayerRecord record = records.get(id);
        return record != null && record.isLocked(clock.millis());
    }

    /** Releases the player if they are online and not dead. */
    private void releaseIfAlive(UUID id) {
        Player online = server.getPlayer(id);
        if (online != null && !online.isDead()) {
            release(online, true);
        }
    }

    private static boolean isInsideSolid(Location location) {
        Block feet = location.getBlock();
        Block head = location.clone().add(0, 1, 0).getBlock();
        return !feet.isPassable() || !head.isPassable();
    }

    /**
     * Hardcore is a per-world flag (stored in level.dat), so check the world
     * the player is in rather than the server-wide setting.
     */
    private boolean isTracking(World world) {
        return !settings.onlyWhenHardcore() || world.isHardcore();
    }

    private void afterRespawn(Player player) {
        if (!player.isOnline()) {
            return;
        }

        PlayerRecord record = records.get(player.getUniqueId());
        long now = clock.millis();

        if (record != null && record.isLocked(now)) {
            lock(player, record, "died");
            return;
        }

        boolean pending = record != null && record.hasPendingRespawn();
        if (!pending && !isTracking(player.getWorld())) {
            return;
        }

        // Not (or no longer) waiting. Vanilla hardcore has just put the
        // player into spectator, so undo that.
        if (player.getGameMode() == GameMode.SPECTATOR) {
            release(player, false);
        } else if (pending) {
            finishRelease(player);
        }
    }

    private void reassert(Player player) {
        if (!player.isOnline()) {
            return;
        }
        PlayerRecord record = records.get(player.getUniqueId());
        if (record != null
                && record.isLocked(clock.millis())
                && player.getGameMode() != GameMode.SPECTATOR) {
            setGameMode(player, GameMode.SPECTATOR);
        }
    }

    private void lock(Player player, PlayerRecord record, String messageKey) {
        if (player.getGameMode() != GameMode.SPECTATOR) {
            setGameMode(player, GameMode.SPECTATOR);
        }
        send(player, record.isOutOfLives() ? "out-of-lives" : messageKey,
                record);
    }

    /**
     * Returns a player to normal play.
     *
     * <p>When teleporting, they stay in spectator until they have arrived.
     * Otherwise they could fall or suffocate wherever they had flown to while
     * the destination chunk loads. The respawn stays pending until then, so a
     * player who disconnects halfway is released when they next join.
     */
    private void release(Player player, boolean teleport) {
        UUID id = player.getUniqueId();
        links.clearCountdown(player);
        links.clearSidebar(player);
        if (releasing.get(id) == player) {
            return;
        }

        if (!teleport || !settings.teleportOnRelease()) {
            finishRelease(player);
            return;
        }

        releasing.put(id, player);
        Location bed = player.getRespawnLocation();
        CompletableFuture<Location> target = bed != null
                ? CompletableFuture.completedFuture(bed)
                : SafeSpawn.find(
                        server.getRespawnWorld(), server.getSpawnRadius());
        target.thenCompose(spot -> player.isConnected()
                ? player.teleportAsync(spot)
                : CompletableFuture.completedFuture(false)
        ).whenComplete((arrived, error) -> {
            releasing.remove(id, player);
            if (!plugin.isEnabled() || !player.isConnected()) {
                return; // still pending; released on the next join
            }
            PlayerRecord record = records.get(id);
            if (record == null
                    || !record.hasPendingRespawn()
                    || record.isLocked(clock.millis())) {
                return;
            }
            if (error != null || !Boolean.TRUE.equals(arrived)) {
                plugin.getLogger().log(Level.WARNING, "Could not teleport "
                        + player.getName() + " to their respawn point; "
                        + "releasing them where they are.", error);
            }
            finishRelease(player);
        });
    }

    private void finishRelease(Player player) {
        PlayerRecord record = records.get(player.getUniqueId());
        boolean wasPending = record != null && record.hasPendingRespawn();
        boolean wasSpectator = player.getGameMode() == GameMode.SPECTATOR;

        if (wasSpectator) {
            setGameMode(player, server.getDefaultGameMode());
            // Until the next autosave the player file still says spectator.
            // Save it before forgetting the wait, or a crash in between would
            // leave them a spectator that nothing releases.
            player.saveData();
        }
        clearPending(player.getUniqueId());
        boolean wasHeld = wasSpectator || wasPending;
        if (wasHeld) {
            send(player, "respawned", record);
        }
        if (wasHeld && wasPending && settings.gracePeriod() != null) {
            long grace = settings.gracePeriod().toMillis();
            graceUntil.put(player.getUniqueId(), clock.millis() + grace);
            send(player, "grace", record, Durations.formatMillis(grace));
        }
    }

    /** Ends the pending state; keeps the record only if it holds deaths. */
    private void clearPending(UUID id) {
        PlayerRecord record = records.get(id);
        if (record == null || !record.hasPendingRespawn()) {
            return;
        }
        if (record.deaths() == 0) {
            records.remove(id);
        } else {
            records.put(record.cleared());
        }
    }

    private void setGameMode(Player player, GameMode mode) {
        UUID id = player.getUniqueId();
        boolean added = internalChanges.add(id);
        try {
            player.setGameMode(mode);
        } finally {
            if (added) {
                internalChanges.remove(id);
            }
        }
    }

    private void send(Player player, String key, PlayerRecord record) {
        send(player, key, record, remaining(record, clock.millis()));
    }

    private void send(
            Player player, String key, PlayerRecord record, String time) {
        String template = settings.messages().get(key);
        if (template == null || template.isBlank()) {
            return;
        }
        links.publish(Notice.answer(player).chat(render(template, record, time)));
    }

    private static String remaining(PlayerRecord record, long now) {
        if (record != null && record.isOutOfLives()) {
            return "until revived";
        }
        return Durations.formatMillis(
                record == null ? 0 : record.remainingMillis(now));
    }

    private Component render(
            String template, PlayerRecord record, String time) {
        int count = record == null ? 0 : record.deaths();
        int maxLives = settings.policy().maxLives();
        String lives = maxLives == 0
                ? "unlimited" : String.valueOf(Math.max(0, maxLives - count));
        return miniMessage.deserialize(template, TagResolver.resolver(
                Placeholder.unparsed("time", time),
                Placeholder.unparsed("lives", lives),
                Placeholder.unparsed("count", String.valueOf(count))
        ));
    }
}
