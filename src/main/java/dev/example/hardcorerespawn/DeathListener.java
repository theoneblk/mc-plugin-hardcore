package dev.example.hardcorerespawn;

import com.destroystokyo.paper.event.player.PlayerStartSpectatingEntityEvent;
import dev.example.hardcorerespawn.worldcore.WorldLink;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerGameModeChangeEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.world.WorldLoadEvent;

/** Forwards Bukkit events to {@link RespawnManager}. */
final class DeathListener implements Listener {

    private final RespawnManager manager;
    private final WorldLink links;

    DeathListener(RespawnManager manager, WorldLink links) {
        this.manager = manager;
        this.links = links;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        // Only check when the player crosses into a new block.
        if (event.hasExplicitlyChangedBlock()
                && manager.shouldBlockNoclip(
                        event.getPlayer(), event.getFrom(), event.getTo())) {
            event.setCancelled(true);
        }
    }

    /** The spectator hotbar menu, which teleports to any online player. */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        if (event.getCause() == PlayerTeleportEvent.TeleportCause.SPECTATE
                && manager.shouldBlockSpectating(
                        event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    /** Clicking an entity to see through its eyes. */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onStartSpectating(PlayerStartSpectatingEntityEvent event) {
        if (manager.shouldBlockSpectating(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent event) {
        if (event.getEntity() instanceof Player player
                && manager.shouldBlockDamage(
                        player.getUniqueId(), event.getCause())) {
            event.setCancelled(true);
        }
    }

    /** Attacking with a pet or TNT ends the grace too. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onAttack(EntityDamageEvent event) {
        if (links.attackers().responsible(event) instanceof Player player
                && !player.equals(event.getEntity())) {
            manager.endGrace(player.getUniqueId());
        }
    }

    /**
     * A cancelled death leaves the player alive, so it must not count. The
     * location is read first, while the player is still where they died.
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent event) {
        Player player = event.getPlayer();
        Location where = player.getLocation();
        if (!links.isSafe(where) && manager.handleDeath(player)) {
            links.recordDeath(player, where, manager.now());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRespawn(PlayerRespawnEvent event) {
        // Leaving the End also fires this event, but nobody died.
        if (event.getRespawnReason()
                != PlayerRespawnEvent.RespawnReason.END_PORTAL) {
            manager.handleRespawn(event.getPlayer());
        }
    }

    @EventHandler
    public void onWorldLoad(WorldLoadEvent event) {
        manager.handleWorldLoad(event.getWorld());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        manager.handleJoin(event.getPlayer());
    }

    /**
     * Stops anything (force-gamemode, /gamemode, other plugins) from taking a
     * waiting player out of spectator mode. Use /hcr revive to override.
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onGameModeChange(PlayerGameModeChangeEvent event) {
        if (manager.shouldBlockGameModeChange(
                event.getPlayer().getUniqueId(),
                event.getNewGameMode())) {
            event.setCancelled(true);
        }
    }
}
