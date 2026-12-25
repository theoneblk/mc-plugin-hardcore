package dev.example.hardcorerespawn;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.example.hardcorerespawn.worldcore.WorldLink;
import dev.example.worldcore.api.Box;
import dev.example.worldcore.api.HistoryEvent;
import dev.example.worldcore.api.Key;
import dev.example.worldcore.api.Region;
import dev.example.worldcore.api.SaveQueue;
import dev.example.worldcore.api.WorldCore;
import dev.example.worldcore.testing.FakeWorldCore;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;
import org.bukkit.Chunk;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.ServicesManager;
import org.bukkit.scheduler.BukkitScheduler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Counted deaths are recorded in WorldCore's region history, once each. */
class DeathWorldCoreTest {

    private static final UUID ID = UUID.randomUUID();
    private static final long START = 1_000_000_000L;
    private static final Key DEATH = new Key("hardcorerespawn", "death");

    private final UUID worldId = UUID.randomUUID();
    private final UUID regionId = UUID.randomUUID();
    private final World world = mock(World.class);
    private final Server server = mock(Server.class);
    private final Plugin plugin = mock(Plugin.class);
    private final PluginManager plugins = mock(PluginManager.class);
    private final ServicesManager services = mock(ServicesManager.class);
    private final Clock clock = mock(Clock.class);
    private final FakeWorldCore core = new FakeWorldCore(() -> START);
    private final PlayerDeathEvent event = mock(PlayerDeathEvent.class);

    private RecordService records;
    private RespawnManager manager;
    private DeathListener listener;
    private AtomicReference<GameMode> mode;
    private Player player;

    @BeforeEach
    void setUp() throws Exception {
        BukkitScheduler scheduler = mock(BukkitScheduler.class);
        when(server.getScheduler()).thenReturn(scheduler);
        when(server.getWorlds()).thenReturn(List.of(world));
        when(server.getPluginManager()).thenReturn(plugins);
        when(server.getServicesManager()).thenReturn(services);
        when(world.getUID()).thenReturn(worldId);
        when(world.isHardcore()).thenReturn(true);
        when(world.getSpawnLocation()).thenReturn(new Location(world, 0.5, 64, 0.5));
        when(world.getChunkAtAsync(anyInt(), anyInt())).thenReturn(
                CompletableFuture.completedFuture(mock(Chunk.class)));
        when(plugin.getServer()).thenReturn(server);
        when(plugin.getName()).thenReturn("HardcoreRespawn");
        when(plugin.getLogger()).thenReturn(Logger.getLogger("test"));
        when(plugin.isEnabled()).thenReturn(true);
        when(clock.millis()).thenReturn(START);

        core.putRegion(new Region(regionId, worldId, false, "Ashen Downs",
                new Key("worldcore", "forest"), "worldcore", new Box(0, 0, 0, 127, 255, 127), 0,
                0L));
        when(services.load(WorldCore.class)).thenReturn(core);

        WorldLink links = WorldLink.connect(plugin);
        records = new RecordService(new InMemoryRecordStore(),
                new SaveQueue(ForkJoinPool.commonPool(), Logger.getLogger("test")), Logger.getLogger("test"));
        manager = new RespawnManager(plugin, records, SettingsTest.load(""), clock, links);
        listener = new DeathListener(manager, links);

        player = connect(GameMode.SURVIVAL, new Location(world, 10, 64, 20));
        when(event.getPlayer()).thenReturn(player);
    }

    @AfterEach
    void tearDown() {
        records.close();
    }

    private Player connect(GameMode initial, Location at) {
        Player p = mock(Player.class);
        AtomicReference<GameMode> current = new AtomicReference<>(initial);
        mode = current;
        when(p.getUniqueId()).thenReturn(ID);
        when(p.getName()).thenReturn("Steve");
        when(p.getWorld()).thenReturn(world);
        when(p.getLocation()).thenReturn(at);
        when(p.isOnline()).thenReturn(true);
        when(p.isConnected()).thenReturn(true);
        when(p.getGameMode()).thenAnswer(call -> current.get());
        doReturn(List.of(p)).when(server).getOnlinePlayers();
        when(server.getPlayer(ID)).thenReturn(p);
        return p;
    }

    private List<HistoryEvent> regionHistory() {
        return core.history(regionId, 10).join();
    }

    @Test
    void aCountedDeathIsRecordedOnceInTheRegionHistory() {
        listener.onDeath(event);
        assertEquals(List.of(new HistoryEvent(regionId, DEATH, START, "Steve", ID + ":" + START)),
                regionHistory());
    }

    @Test
    void aDeathThatIsNotCountedAgainIsNotRecordedAgain() {
        listener.onDeath(event);
        mode.set(GameMode.SPECTATOR);
        listener.onDeath(event);
        assertEquals(1, regionHistory().size());
    }

    @Test
    void cancelledDeathsNeverReachTheHandler() throws NoSuchMethodException {
        assertTrue(DeathListener.class.getMethod("onDeath", PlayerDeathEvent.class)
                .getAnnotation(EventHandler.class).ignoreCancelled());
    }

    @Test
    void aDeathInASafeRegionDoesNotCount() {
        Key safe = new Key("hardcorerespawn", "safe");
        core.setTag(regionId, safe, true);
        listener.onDeath(event);
        assertTrue(regionHistory().isEmpty());
        assertTrue(records.all().isEmpty());

        core.setTag(regionId, safe, false);
        listener.onDeath(event);
        assertEquals(1, records.all().size());
    }

    @Test
    void anExemptPlayerIsNotRecorded() {
        when(player.hasPermission(RespawnManager.BYPASS_PERMISSION)).thenReturn(true);
        listener.onDeath(event);
        assertTrue(regionHistory().isEmpty());
    }

    @Test
    void aDeathInAWorldThatIsNotHardcoreIsNotRecorded() {
        when(world.isHardcore()).thenReturn(false);
        listener.onDeath(event);
        assertTrue(regionHistory().isEmpty());
    }

    @Test
    void aDeathOutsideEveryRegionIsNotRecorded() {
        player = connect(GameMode.SURVIVAL, new Location(world, 300, 64, 20));
        when(event.getPlayer()).thenReturn(player);
        listener.onDeath(event);
        assertTrue(regionHistory().isEmpty());
        assertTrue(core.history(worldId, 10).join().isEmpty());
    }
}
