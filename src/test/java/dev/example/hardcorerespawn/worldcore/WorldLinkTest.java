package dev.example.hardcorerespawn.worldcore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.example.worldcore.api.ApiVersion;
import dev.example.worldcore.api.Box;
import dev.example.worldcore.api.HistoryEvent;
import dev.example.worldcore.api.Key;
import dev.example.worldcore.api.Region;
import dev.example.worldcore.api.WorldCore;
import dev.example.worldcore.testing.FakeWorldCore;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.ServicesManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class WorldLinkTest {

    private static final Key COUNTDOWN = new Key("hardcorerespawn", "countdown");
    private static final long NOW = 1_000_000L;

    private final UUID playerId = UUID.randomUUID();
    private final UUID worldId = UUID.randomUUID();
    private final UUID regionId = UUID.randomUUID();
    private final World world = mock(World.class);
    private final Plugin plugin = mock(Plugin.class);
    private final Server server = mock(Server.class);
    private final ServicesManager services = mock(ServicesManager.class);
    private final Logger logger = mock(Logger.class);
    private final Player player = mock(Player.class);
    private final FakeWorldCore core = new FakeWorldCore();

    @BeforeEach
    void setUp() {
        when(world.getUID()).thenReturn(worldId);
        when(plugin.getServer()).thenReturn(server);
        when(plugin.getLogger()).thenReturn(logger);
        when(plugin.getName()).thenReturn("HardcoreRespawn");
        when(server.getServicesManager()).thenReturn(services);
        when(player.getUniqueId()).thenReturn(playerId);
        when(player.getName()).thenReturn("Steve");
        core.putRegion(region());
    }

    private Region region() {
        return new Region(regionId, worldId, false, "Ashen Downs",
                new Key("worldcore", "forest"), "worldcore", new Box(0, 0, 0, 127, 255, 127), 0,
                0L);
    }

    private WorldLink connect(WorldCore service) {
        when(services.load(WorldCore.class)).thenReturn(service);
        return WorldLink.connect(plugin);
    }

    private Location insideRegion() {
        return new Location(world, 10, 64, 20);
    }

    @Test
    void connectsToACompatibleService() {
        assertNotNull(connect(core));
    }

    @Test
    void refusesWhenWorldCoreIsNotRunning() {
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> connect(null));

        assertTrue(e.getMessage().contains("not running"));
    }

    @Test
    void refusesAnIncompatibleWorldCore() {
        WorldCore older = mock(WorldCore.class);
        when(older.apiVersion()).thenReturn("0.9.0");

        IllegalStateException e = assertThrows(IllegalStateException.class, () -> connect(older));

        assertTrue(e.getMessage().contains("0.9.0"));
        assertTrue(e.getMessage().contains(ApiVersion.CURRENT));
    }

    @Test
    void refusesANamespaceHeldByAnotherPlugin() {
        Plugin other = mock(Plugin.class);
        when(other.getName()).thenReturn("HardcoreRespawn");
        when(other.isEnabled()).thenReturn(true);
        core.claim(other);

        IllegalStateException e = assertThrows(IllegalStateException.class, () -> connect(core));

        assertTrue(e.getMessage().contains("hardcorerespawn"));
    }

    @Test
    void deathIsRecordedInTheBaseRegionHistory() {
        connect(core).recordDeath(player, insideRegion(), NOW);
        List<HistoryEvent> events = core.history(regionId, 10).join();
        assertEquals(List.of(new HistoryEvent(regionId, new Key("hardcorerespawn", "death"), NOW,
                "Steve", playerId + ":" + NOW)), events);
    }

    @Test
    void nothingIsRecordedOutsideAnyRegion() {
        connect(core).recordDeath(player, new Location(world, 200, 64, 20), NOW);
        assertTrue(core.history(regionId, 10).join().isEmpty());
        assertTrue(core.history(worldId, 10).join().isEmpty());
    }

    @Test
    void nothingIsRecordedWithoutAWorld() {
        connect(core).recordDeath(player, new Location(null, 10, 64, 20), NOW);
        assertTrue(core.history(regionId, 10).join().isEmpty());
    }

    @Test
    void sidebarPrioritizesRespawnStatusAndClearsAfterRelease() {
        WorldLink link = connect(core);
        link.showSidebar(player, 2, "Respawn in 5s");
        assertEquals(List.of(Component.text("Respawn in 5s"), Component.text("Deaths: 2")),
                core.sidebar().section(COUNTDOWN, playerId).orElseThrow().lines());
        link.clearSidebar(player);
        assertTrue(core.sidebar().section(COUNTDOWN, playerId).isEmpty());
    }

    @Test
    void countdownLineIsSetAndCleared() {
        WorldLink link = connect(core);
        Component text = Component.text("Respawning in 5s");
        link.showCountdown(player, text);
        assertEquals(Optional.of(text), core.actionBar().line(COUNTDOWN, playerId));
        link.clearCountdown(player);
        assertEquals(Optional.empty(), core.actionBar().line(COUNTDOWN, playerId));
    }

    @Test
    void aWorldCoreFailureDoesNotEscapeAndIsLoggedOncePerOperation() {
        WorldCore broken = mock(WorldCore.class);
        when(broken.apiVersion()).thenReturn(ApiVersion.CURRENT);
        when(broken.baseRegion(any(UUID.class), anyInt(), anyInt()))
                .thenThrow(new IllegalStateException("region lookup failed"));
        when(broken.actionBar()).thenThrow(new IllegalStateException("action bar failed"));
        WorldLink link = connect(broken);

        for (int second = 0; second < 3; second++) {
            link.recordDeath(player, insideRegion(), NOW);
            link.showCountdown(player, Component.text("x"));
            link.clearCountdown(player);
        }

        verify(logger).log(eq(Level.WARNING), contains("record"), any(IllegalStateException.class));
        verify(logger).log(eq(Level.WARNING), contains("show the countdown"),
                any(IllegalStateException.class));
        verify(logger).log(eq(Level.WARNING), contains("clear the countdown"),
                any(IllegalStateException.class));
    }
}
