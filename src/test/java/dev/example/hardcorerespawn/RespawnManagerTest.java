package dev.example.hardcorerespawn;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.destroystokyo.paper.event.player.PlayerStartSpectatingEntityEvent;
import dev.example.hardcorerespawn.RespawnManager.RescueResult;
import dev.example.hardcorerespawn.worldcore.WorldLink;
import dev.example.worldcore.api.SaveQueue;
import dev.example.worldcore.testing.FakeAttackers;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;
import org.bukkit.Chunk;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.damage.DamageSource;
import org.bukkit.entity.Player;
import org.bukkit.entity.Wolf;
import org.bukkit.event.EventHandler;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDamageEvent.DamageCause;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class RespawnManagerTest {

    private static final UUID ID = UUID.randomUUID();
    private static final long START = 1_000_000_000L;

    private final Clock clock = mock(Clock.class);
    private final Server server = mock(Server.class);
    private final Plugin plugin = mock(Plugin.class);
    private final WorldLink link = mock(WorldLink.class);
    private final World world = mock(World.class);
    private final Location spawn = new Location(world, 0.5, 64, 0.5);
    private CompletableFuture<Boolean> teleport = new CompletableFuture<>();

    private RecordService records;
    private RespawnManager manager;
    private DeathListener listener;
    private AtomicReference<GameMode> mode;
    private Player player;

    @BeforeEach
    void setUp() throws Exception {
        when(link.attackers()).thenReturn(new FakeAttackers());
        BukkitScheduler scheduler = mock(BukkitScheduler.class);
        when(scheduler.runTask(any(Plugin.class), any(Runnable.class)))
                .thenAnswer(call -> {
                    call.<Runnable>getArgument(1).run();
                    return null;
                });
        when(server.getScheduler()).thenReturn(scheduler);
        when(server.getWorlds()).thenReturn(List.of(world));
        when(server.getRespawnWorld()).thenReturn(world);
        when(server.getDefaultGameMode()).thenReturn(GameMode.SURVIVAL);
        when(world.isHardcore()).thenReturn(true);
        when(world.getSpawnLocation()).thenReturn(spawn);
        when(world.getChunkAtAsync(anyInt(), anyInt())).thenReturn(
                CompletableFuture.completedFuture(mock(Chunk.class)));
        when(plugin.getServer()).thenReturn(server);
        when(plugin.getLogger()).thenReturn(Logger.getLogger("test"));
        when(plugin.isEnabled()).thenReturn(true);
        setTime(START);

        records = new RecordService(new InMemoryRecordStore(),
                new SaveQueue(ForkJoinPool.commonPool(), Logger.getLogger("test")), Logger.getLogger("test"));
        use("");
        player = connect(GameMode.SURVIVAL);
    }

    @AfterEach
    void tearDown() {
        records.close();
    }

    private void use(String yaml) {
        manager = new RespawnManager(
                plugin, records, SettingsTest.load(yaml), clock, link);
        listener = new DeathListener(manager, link);
    }

    private void setTime(long millis) {
        when(clock.millis()).thenReturn(millis);
        when(clock.instant()).thenReturn(Instant.ofEpochMilli(millis));
    }

    /** A new session for the same account. */
    private Player connect(GameMode initial) {
        Player p = mock(Player.class);
        AtomicReference<GameMode> current = new AtomicReference<>(initial);
        mode = current;
        when(p.getUniqueId()).thenReturn(ID);
        when(p.getName()).thenReturn("Steve");
        when(p.getWorld()).thenReturn(world);
        when(p.isOnline()).thenReturn(true);
        when(p.isConnected()).thenReturn(true);
        when(p.getGameMode()).thenAnswer(call -> current.get());
        doAnswer(call -> {
            current.set(call.getArgument(0));
            return null;
        }).when(p).setGameMode(any());
        when(p.teleportAsync(any(Location.class)))
                .thenAnswer(call -> teleport);
        doReturn(List.of(p)).when(server).getOnlinePlayers();
        when(server.getPlayer(ID)).thenReturn(p);
        return p;
    }

    private void dieAndRespawn() {
        manager.handleDeath(player);
        mode.set(GameMode.SPECTATOR); // vanilla hardcore
        manager.handleRespawn(player);
    }

    private void finishWait() {
        setTime(records.get(ID).respawnAt());
    }

    @Test
    void releasedOnlyAfterTheTeleportHasFinished() {
        dieAndRespawn();
        manager.tick();
        verify(player, never()).teleportAsync(any(Location.class));

        finishWait();
        manager.tick();
        manager.tick(); // still travelling: must not teleport again
        verify(player, times(1)).teleportAsync(spawn);
        assertEquals(GameMode.SPECTATOR, mode.get());
        assertTrue(records.get(ID).hasPendingRespawn());

        teleport.complete(true);
        assertEquals(GameMode.SURVIVAL, mode.get());
        assertFalse(records.get(ID).hasPendingRespawn());
        assertEquals(1, records.get(ID).deaths());
    }

    @Test
    void failedTeleportStillReleases() {
        dieAndRespawn();
        finishWait();
        manager.tick();
        teleport.completeExceptionally(new IllegalStateException("no chunk"));
        assertEquals(GameMode.SURVIVAL, mode.get());
        assertFalse(records.get(ID).hasPendingRespawn());
    }

    @Test
    void reconnectingMidTeleportReleasesTheNewSession() {
        dieAndRespawn();
        finishWait();
        manager.tick();
        Player old = player;
        CompletableFuture<Boolean> oldTeleport = teleport;
        when(old.isConnected()).thenReturn(false);

        teleport = new CompletableFuture<>();
        player = connect(GameMode.SPECTATOR);
        manager.handleJoin(player);
        oldTeleport.complete(true);
        verify(old, never()).setGameMode(GameMode.SURVIVAL);
        assertTrue(records.get(ID).hasPendingRespawn());

        teleport.complete(true);
        assertEquals(GameMode.SURVIVAL, mode.get());
        assertFalse(records.get(ID).hasPendingRespawn());
    }

    @Test
    void forceGamemodeRejoinAfterTheWaitStillTeleports() {
        dieAndRespawn();
        finishWait();
        player = connect(GameMode.SURVIVAL);
        manager.handleJoin(player);
        teleport.complete(true);
        verify(player).teleportAsync(spawn);
        verify(link, times(2)).publish(argThat(notice -> notice.players().contains(player)));
        assertFalse(records.get(ID).hasPendingRespawn());
    }

    @Test
    void anOldConfigCannotTurnSpectatorEnforcementOff() {
        use("enforce-spectator: false");
        dieAndRespawn();
        player = connect(GameMode.SURVIVAL);
        manager.handleJoin(player);
        assertEquals(GameMode.SPECTATOR, mode.get());
        assertTrue(manager.shouldBlockGameModeChange(ID, GameMode.SURVIVAL));
    }

    @Test
    void killingAWaitingSpectatorIsNotAnotherDeath() {
        dieAndRespawn();
        PlayerRecord before = records.get(ID);
        setTime(START + 1_000);
        manager.handleDeath(player);
        assertEquals(before, records.get(ID));
    }

    @Test
    void dyingWhileBeingReleasedIsNotAnotherDeath() {
        dieAndRespawn();
        finishWait();
        manager.tick(); // the teleport has started but not finished
        dieAndRespawn(); // e.g. they had flown into the void
        assertEquals(1, records.get(ID).deaths());
        teleport.complete(true);
        assertEquals(GameMode.SURVIVAL, mode.get());
        assertFalse(records.get(ID).hasPendingRespawn());
    }

    @Test
    void settingTheClockBackDoesNotLengthenTheWait() {
        dieAndRespawn();
        long corrected = START - Duration.ofDays(1).toMillis();
        setTime(corrected);
        manager.tick();
        assertEquals(Duration.ofMinutes(5).toMillis(),
                records.get(ID).remainingMillis(corrected));
    }

    @Test
    void playersWithoutABedGoToTheServersRespawnWorld() {
        World other = mock(World.class);
        Location otherSpawn = new Location(other, 5.5, 70, 5.5);
        when(other.getSpawnLocation()).thenReturn(otherSpawn);
        when(other.getChunkAtAsync(anyInt(), anyInt())).thenReturn(
                CompletableFuture.completedFuture(mock(Chunk.class)));
        when(server.getRespawnWorld()).thenReturn(other);
        dieAndRespawn();
        finishWait();
        manager.tick();
        verify(player).teleportAsync(otherSpawn);
    }

    @Test
    void warnsOnReloadWhenNoDeathsCanBeTracked() {
        Logger logger = mock(Logger.class);
        when(plugin.getLogger()).thenReturn(logger);
        manager.applySettings(SettingsTest.load(""));
        verify(logger, never()).warning(any(String.class));

        when(world.isHardcore()).thenReturn(false);
        manager.applySettings(SettingsTest.load("only-when-hardcore: false"));
        verify(logger, never()).warning(any(String.class));
        manager.applySettings(SettingsTest.load(""));
        verify(logger).warning(any(String.class));
    }

    @Test
    void cancelledDeathsAreIgnored() throws NoSuchMethodException {
        assertTrue(DeathListener.class
                .getMethod("onDeath", PlayerDeathEvent.class)
                .getAnnotation(EventHandler.class).ignoreCancelled());
    }

    @Test
    void leavingTheEndDoesNotEndVoluntarySpectating() {
        mode.set(GameMode.SPECTATOR);
        PlayerRespawnEvent event = mock(PlayerRespawnEvent.class);
        when(event.getPlayer()).thenReturn(player);
        when(event.getRespawnReason()).thenReturn(
                PlayerRespawnEvent.RespawnReason.END_PORTAL);
        listener.onRespawn(event);
        assertEquals(GameMode.SPECTATOR, mode.get());
    }

    @Test
    void bypassPlayersRespawnNormally() {
        when(player.hasPermission(RespawnManager.BYPASS_PERMISSION))
                .thenReturn(true);
        dieAndRespawn();
        assertNull(records.get(ID));
        assertEquals(GameMode.SURVIVAL, mode.get());
    }

    @Test
    void waitingPlayersAreForcedBackIntoSpectator() {
        dieAndRespawn();
        player = connect(GameMode.SURVIVAL);
        manager.handleJoin(player);
        assertEquals(GameMode.SPECTATOR, mode.get());
        assertTrue(manager.shouldBlockGameModeChange(ID, GameMode.CREATIVE));
        assertFalse(manager.shouldBlockGameModeChange(ID, GameMode.SPECTATOR));
    }

    @Test
    void resetEndsTheWaitAndForgetsThePlayer() {
        dieAndRespawn();
        manager.reset(ID);
        teleport.complete(true);
        assertEquals(GameMode.SURVIVAL, mode.get());
        assertNull(records.get(ID));
    }

    @Test
    void waitingListsOnlyLockedPlayersSoonestFirst() {
        PlayerRecord late = new PlayerRecord(
                UUID.randomUUID(), 2, START, START + 9_000);
        PlayerRecord soon = new PlayerRecord(
                UUID.randomUUID(), 1, START, START + 1_000);
        records.put(late);
        records.put(soon);
        records.put(new PlayerRecord(UUID.randomUUID(), 1, 1L, 0L));
        assertEquals(List.of(soon, late), manager.waiting());
    }

    @Test
    void applyingSettingsMakesWorldsHardcoreOnlyWhenAsked() {
        when(world.isHardcore()).thenReturn(false);
        manager.applySettings(SettingsTest.load(""));
        verify(world, never()).setHardcore(true);
        manager.applySettings(
                SettingsTest.load("make-all-worlds-hardcore: true"));
        verify(world).setHardcore(true);
    }

    @Test
    void spectatorTeleportIsBlockedOnlyWhenEnabledAndWaiting() {
        use("block-spectator-teleport: true");
        assertFalse(spectateTeleportCancelled());
        dieAndRespawn();
        assertTrue(spectateTeleportCancelled());

        PlayerStartSpectatingEntityEvent look =
                new PlayerStartSpectatingEntityEvent(player, player, player);
        listener.onStartSpectating(look);
        assertTrue(look.isCancelled());

        use("");
        assertFalse(spectateTeleportCancelled());
    }

    private boolean spectateTeleportCancelled() {
        PlayerTeleportEvent event = new PlayerTeleportEvent(
                player, spawn, spawn,
                PlayerTeleportEvent.TeleportCause.SPECTATE);
        listener.onTeleport(event);
        return event.isCancelled();
    }

    @Test
    void secondDeathWaitsLonger() {
        dieAndRespawn();
        finishWait();
        manager.tick();
        teleport.complete(true);
        long now = clock.millis();
        manager.handleDeath(player);
        assertEquals(2, records.get(ID).deaths());
        assertEquals(now + Duration.ofMinutes(15).toMillis(),
                records.get(ID).respawnAt());
    }

    private EntityDamageEvent damage(
            Player victim, DamageCause cause, Player attacker) {
        DamageSource source = mock(DamageSource.class);
        when(source.getCausingEntity()).thenReturn(attacker);
        EntityDamageEvent event = mock(EntityDamageEvent.class);
        when(event.getEntity()).thenReturn(victim);
        when(event.getCause()).thenReturn(cause);
        when(event.getDamageSource()).thenReturn(source);
        return event;
    }

    private boolean isHurtBy(DamageCause cause) {
        EntityDamageEvent event = damage(player, cause, null);
        listener.onDamage(event);
        return mockingDetails(event).getInvocations().stream()
                .noneMatch(i -> i.getMethod().getName().equals("setCancelled"));
    }

    private void release() {
        dieAndRespawn();
        finishWait();
        manager.tick();
        teleport.complete(true);
    }

    @Test
    void graceProtectsUntilItRunsOut() {
        use("grace-period: 10s");
        release();
        assertFalse(isHurtBy(DamageCause.ENTITY_ATTACK));
        assertTrue(isHurtBy(DamageCause.VOID));
        assertTrue(isHurtBy(DamageCause.KILL));
        setTime(clock.millis() + 10_000);
        assertTrue(isHurtBy(DamageCause.ENTITY_ATTACK));
    }

    /** It used to overflow, which stopped every waiting player from being released. */
    @Test
    void aVeryLongGraceDoesNotStopTheTick() {
        use("grace-period: 10000000000000000");
        manager.tick();
        release();
        assertFalse(isHurtBy(DamageCause.ENTITY_ATTACK));
    }

    @Test
    void attackingEndsGrace() {
        use("grace-period: 10s");
        release();
        listener.onAttack(damage(player, DamageCause.PROJECTILE, player));
        assertFalse(isHurtBy(DamageCause.ENTITY_ATTACK)); // hit only themself
        listener.onAttack(damage(
                mock(Player.class), DamageCause.ENTITY_ATTACK, player));
        assertTrue(isHurtBy(DamageCause.ENTITY_ATTACK));
    }

    @Test
    void attackingWithAPetEndsGrace() {
        use("grace-period: 10s");
        release();
        EntityDamageEvent bite = damage(mock(Player.class), DamageCause.ENTITY_ATTACK, null);
        Wolf pet = mock(Wolf.class);
        when(pet.getOwner()).thenReturn(player);
        when(bite.getDamageSource().getCausingEntity()).thenReturn(pet);
        listener.onAttack(bite);
        assertTrue(isHurtBy(DamageCause.ENTITY_ATTACK));
    }

    @Test
    void graceCanBeDisabled() {
        use("grace-period: off");
        release();
        assertTrue(isHurtBy(DamageCause.ENTITY_ATTACK));
    }

    @Test
    void pvpDeathsUseThePvpMultiplier() {
        use("cause-multipliers: {pvp: 0.5}");
        Player killer = mock(Player.class);
        when(killer.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.getKiller()).thenReturn(killer);
        manager.handleDeath(player);
        assertEquals(150_000, records.get(ID).remainingMillis(START));
    }

    @Test
    void ownArrowIsNotPvp() {
        use("cause-multipliers: {pvp: 0.5}");
        when(player.getKiller()).thenReturn(player);
        manager.handleDeath(player);
        assertEquals(300_000, records.get(ID).remainingMillis(START));
    }

    @Test
    void zeroMultiplierDoesNotCountAndRespawnsNormally() {
        use("cause-multipliers: {kill: 0}");
        EntityDamageEvent kill = damage(player, DamageCause.KILL, null);
        when(player.getLastDamageCause()).thenReturn(kill);
        dieAndRespawn();
        assertNull(records.get(ID));
        assertEquals(GameMode.SURVIVAL, mode.get());
    }

    @Test
    void outOfLivesUntilRevivedWhichGivesOneMoreLife() {
        use("max-lives: 1");
        dieAndRespawn();
        setTime(START + Duration.ofDays(400).toMillis());
        manager.tick();
        assertEquals(GameMode.SPECTATOR, mode.get());
        assertTrue(manager.shouldBlockGameModeChange(ID, GameMode.SURVIVAL));
        assertEquals(1, manager.waiting().size());

        assertTrue(manager.revive(ID));
        teleport.complete(true);
        assertEquals(GameMode.SURVIVAL, mode.get());
        // 400 days out of the game must not have reset the count.
        assertEquals(1, manager.settings().policy()
                .currentDeaths(records.get(ID), clock.millis()));
        manager.handleDeath(player);
        assertTrue(records.get(ID).isOutOfLives());
    }

    @Test
    void deathCountSetByAnAdminIsNotImmediatelyForgotten() {
        records.put(new PlayerRecord(ID, 1, 1L, 0L));
        manager.setDeaths(ID, 5);
        manager.handleDeath(player);
        assertEquals(6, records.get(ID).deaths());
    }

    private final ItemStack held = mock(ItemStack.class);

    private Player rescuerHolding(Material item, int amount) {
        when(held.getType()).thenReturn(item);
        when(held.getAmount()).thenReturn(amount);
        PlayerInventory inventory = mock(PlayerInventory.class);
        when(inventory.getItemInMainHand()).thenReturn(held);
        Player rescuer = mock(Player.class);
        when(rescuer.getUniqueId()).thenReturn(UUID.randomUUID());
        when(rescuer.getName()).thenReturn("Alex");
        when(rescuer.getGameMode()).thenReturn(GameMode.SURVIVAL);
        when(rescuer.getInventory()).thenReturn(inventory);
        return rescuer;
    }

    private void assertRefused(RescueResult expected, Player rescuer) {
        PlayerRecord before = records.get(ID);
        assertEquals(expected, manager.rescue(rescuer, ID));
        verify(held, never()).setAmount(anyInt());
        assertEquals(before, records.get(ID));
    }

    @Test
    void rescueTakesTheItemAndReleasesThePlayer() {
        use("{max-lives: 1, rescue: {enabled: true, item: diamond, amount: 3}}");
        dieAndRespawn();
        Player alex = rescuerHolding(Material.DIAMOND, 5);
        assertEquals(RescueResult.DONE, manager.rescue(alex, ID));
        verify(held).setAmount(2);
        teleport.complete(true);
        assertEquals(GameMode.SURVIVAL, mode.get());
        assertEquals(1, records.get(ID).deaths());
    }

    @Test
    void rescuingTwiceOnlyCostsOnce() {
        use("rescue: {enabled: true}");
        dieAndRespawn();
        Player alex = rescuerHolding(Material.TOTEM_OF_UNDYING, 2);
        manager.rescue(alex, ID);
        // Still travelling, so still pending, but no longer waiting.
        assertEquals(RescueResult.NOT_WAITING, manager.rescue(alex, ID));
        verify(held, times(1)).setAmount(anyInt());
    }

    @Test
    void refusedRescuesCostNothing() {
        Player alex = rescuerHolding(Material.TOTEM_OF_UNDYING, 1);
        dieAndRespawn();
        assertRefused(RescueResult.DISABLED, alex);

        use("rescue: {enabled: true, amount: 2}");
        assertRefused(RescueResult.CANNOT_PAY, alex);
        use("rescue: {enabled: true, item: diamond}");
        assertRefused(RescueResult.CANNOT_PAY, alex);

        use("rescue: {enabled: true}");
        when(alex.getGameMode()).thenReturn(GameMode.SPECTATOR);
        assertRefused(RescueResult.RESCUER_IS_DEAD, alex);
        assertRefused(RescueResult.RESCUER_IS_DEAD, player); // themself

        when(alex.getGameMode()).thenReturn(GameMode.SURVIVAL);
        finishWait();
        assertRefused(RescueResult.NOT_WAITING, alex);
    }

    @Test
    void finalDeathCanBeExcludedFromRescue() {
        use("{max-lives: 1, rescue: {enabled: true, out-of-lives: false}}");
        dieAndRespawn();
        assertRefused(RescueResult.OUT_OF_LIVES,
                rescuerHolding(Material.TOTEM_OF_UNDYING, 1));
    }

    @Test
    void waitingPlayerCannotRescueEvenOutsideSpectator() {
        use("rescue: {enabled: true}");
        dieAndRespawn();
        Player alex = rescuerHolding(Material.TOTEM_OF_UNDYING, 1);
        records.put(new PlayerRecord(
                alex.getUniqueId(), 1, START, START + 60_000));
        assertRefused(RescueResult.RESCUER_IS_DEAD, alex);
    }

    @Test
    void playerFileIsSavedBeforeTheWaitIsForgotten() {
        AtomicReference<GameMode> savedMode = new AtomicReference<>();
        doAnswer(call -> {
            savedMode.set(mode.get());
            assertTrue(records.get(ID).hasPendingRespawn());
            return null;
        }).when(player).saveData();
        release();
        assertEquals(GameMode.SURVIVAL, savedMode.get());
        assertFalse(records.get(ID).hasPendingRespawn());
    }

    @Test
    void settingTheClockBackEndsGrace() {
        use("grace-period: 10s");
        release();
        manager.tick();
        assertFalse(isHurtBy(DamageCause.ENTITY_ATTACK));
        setTime(clock.millis() - Duration.ofHours(1).toMillis());
        manager.tick();
        assertTrue(isHurtBy(DamageCause.ENTITY_ATTACK));
    }

    private boolean moveCancelled(Location from, Location to) {
        PlayerMoveEvent event = new PlayerMoveEvent(player, from, to);
        listener.onMove(event);
        return event.isCancelled();
    }

    @Test
    void waitingPlayersCannotEnterSolidBlocks() {
        Block air = mock(Block.class);
        when(air.isPassable()).thenReturn(true);
        when(world.getBlockAt(any(Location.class))).thenAnswer(call ->
                call.<Location>getArgument(0).getBlockX() == 1
                        ? mock(Block.class) : air);
        when(world.isChunkLoaded(anyInt(), anyInt())).thenReturn(true);
        Location wall = new Location(world, 1, 64, 0);
        assertFalse(moveCancelled(spawn, wall));

        dieAndRespawn();
        assertTrue(moveCancelled(spawn, wall));
        assertFalse(moveCancelled(wall, wall.clone().add(0, 1, 0)));
        assertFalse(moveCancelled(spawn, spawn.clone().add(0, 0, 1)));
        assertFalse(moveCancelled(wall, wall.clone().add(0.5, 0, 0)));
    }

    @Test
    void movingDoesNotLoadChunks() {
        dieAndRespawn();
        when(world.isChunkLoaded(anyInt(), anyInt())).thenReturn(false);
        assertFalse(moveCancelled(spawn, new Location(world, 1, 64, 0)));
        verify(world, never()).getBlockAt(any(Location.class));
    }
}
