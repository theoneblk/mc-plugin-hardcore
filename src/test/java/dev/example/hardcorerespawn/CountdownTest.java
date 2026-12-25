package dev.example.hardcorerespawn;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.example.hardcorerespawn.worldcore.WorldLink;
import dev.example.worldcore.api.SaveQueue;
import dev.example.worldcore.testing.FakeAttackers;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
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
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The countdown on the action bar is set while a player waits and cleared once they do not. */
class CountdownTest {

    private static final UUID ID = UUID.randomUUID();
    private static final long START = 1_000_000_000L;

    private final Clock clock = mock(Clock.class);
    private final Server server = mock(Server.class);
    private final Plugin plugin = mock(Plugin.class);
    private final World world = mock(World.class);
    private final Location spawn = new Location(world, 0.5, 64, 0.5);
    private final CompletableFuture<Boolean> teleport = new CompletableFuture<>();
    private final List<String> calls = new ArrayList<>();
    private final WorldLink link = mock(WorldLink.class);

    private RecordService records;
    private RespawnManager manager;
    private AtomicReference<GameMode> mode;
    private Player player;

    @BeforeEach
    void setUp() throws Exception {
        when(link.attackers()).thenReturn(new FakeAttackers());
        doAnswer(call -> calls.add("record")).when(link)
                .recordDeath(any(), any(), anyLong());
        doAnswer(call -> calls.add("show")).when(link).showCountdown(any(), any());
        doAnswer(call -> calls.add("clear")).when(link).clearCountdown(any());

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
    }

    private void setTime(long millis) {
        when(clock.millis()).thenReturn(millis);
        when(clock.instant()).thenReturn(Instant.ofEpochMilli(millis));
    }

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
        when(p.teleportAsync(any(Location.class))).thenAnswer(call -> teleport);
        doReturn(List.of(p)).when(server).getOnlinePlayers();
        when(server.getPlayer(ID)).thenReturn(p);
        return p;
    }

    private Player rescuerHolding(Material item, int amount) {
        ItemStack held = mock(ItemStack.class);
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

    /** Dies and comes back to the spectator screen, as vanilla hardcore does. */
    private void dieAndRespawn() {
        manager.handleDeath(player);
        mode.set(GameMode.SPECTATOR);
        manager.handleRespawn(player);
    }

    private void tickAndExpectOnly(String... expected) {
        calls.clear();
        manager.tick();
        assertEquals(List.of(expected), calls);
    }

    @Test
    void waitingPlayerGetsTheCountdown() {
        dieAndRespawn();
        calls.clear();
        manager.tick();
        assertEquals("show", calls.get(0));
        assertEquals(1, calls.size());
    }

    @Test
    void countdownIsClearedWhenTheWaitEnds() {
        dieAndRespawn();
        manager.tick();
        calls.clear();
        setTime(records.get(ID).respawnAt());
        manager.tick();
        verify(link).clearSidebar(player);
        assertTrue(calls.contains("clear"));
        assertFalse(calls.contains("show"));
    }

    @Test
    void countdownIsClearedOnRescue() {
        use("rescue: {enabled: true}");
        dieAndRespawn();
        manager.tick();
        calls.clear();
        Player alex = rescuerHolding(Material.TOTEM_OF_UNDYING, 2);
        assertEquals(RespawnManager.RescueResult.DONE, manager.rescue(alex, ID));
        assertTrue(calls.contains("clear"));
        assertFalse(calls.contains("show"));
    }

    @Test
    void countdownIsClearedWhenAnAdminEndsTheWait() {
        dieAndRespawn();
        manager.tick();
        calls.clear();
        assertTrue(manager.revive(ID));
        assertTrue(calls.contains("clear"));
        assertFalse(calls.contains("show"));
    }

    @Test
    void countdownIsClearedWhenTheActionBarIsSwitchedOff() {
        use("action-bar: false");
        dieAndRespawn();
        tickAndExpectOnly("clear");
    }

    @Test
    void sidebarShowsPermanentLockEvenWithoutActionBar() {
        use("action-bar: false\nmax-lives: 1");
        dieAndRespawn();
        manager.tick();
        verify(link).showSidebar(player, 1, "Out of lives");
    }

    @Test
    void countdownIsClearedWhenTheTemplateIsBlank() {
        use("messages: {action-bar: \" \"}");
        dieAndRespawn();
        tickAndExpectOnly("clear");
    }

    @Test
    void playerWhoIsNotWaitingIsClearedEachTick() {
        tickAndExpectOnly("clear");
    }

    @Test
    void deadPlayerIsClearedEachTick() {
        dieAndRespawn();
        manager.tick();
        when(player.isDead()).thenReturn(true);
        tickAndExpectOnly("clear");
    }

    @Test
    void countdownStopsWhenThePlayerIsNoLongerWaiting() {
        dieAndRespawn();
        manager.tick();
        calls.clear();
        manager.reset(ID);
        // The wait is over but the release is still travelling, so the tick
        // clears again. Clearing twice is harmless.
        calls.clear();
        manager.tick();
        assertTrue(calls.contains("clear"));
        assertFalse(calls.contains("show"));
    }
}
