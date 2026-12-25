package dev.example.hardcorerespawn;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.bukkit.Chunk;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.WorldBorder;
import org.bukkit.block.Block;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The world is flat stone up to y=63, with the spawn on top of it. */
class SafeSpawnTest {

    private final World world = mock(World.class);
    private final WorldBorder border = mock(WorldBorder.class);
    private final Map<String, Material> changed = new HashMap<>();
    private final Map<String, Integer> surface = new HashMap<>();

    @BeforeEach
    void setUp() {
        when(world.getSpawnLocation())
                .thenReturn(new Location(world, 0, 64, 0, 90, 0));
        when(world.getWorldBorder()).thenReturn(border);
        when(border.isInside(any())).thenReturn(true);
        when(world.getChunkAtAsync(anyInt(), anyInt())).thenReturn(
                CompletableFuture.completedFuture(mock(Chunk.class)));
        when(world.getHighestBlockYAt(anyInt(), anyInt(),
                any(HeightMap.class))).thenAnswer(call -> surface.getOrDefault(
                        call.getArgument(0) + "," + call.getArgument(1), 63));
        when(world.getBlockAt(anyInt(), anyInt(), anyInt()))
                .thenAnswer(call -> block(call.getArgument(0),
                        call.getArgument(1), call.getArgument(2)));
    }

    private Block block(int x, int y, int z) {
        Material type = changed.getOrDefault(x + "," + y + "," + z,
                y <= 63 ? Material.STONE : Material.AIR);
        boolean solid = type == Material.STONE || type == Material.MAGMA_BLOCK;
        Block block = mock(Block.class);
        when(block.getType()).thenReturn(type);
        when(block.isSolid()).thenReturn(solid);
        when(block.isPassable()).thenReturn(!solid);
        when(block.isLiquid()).thenReturn(type == Material.LAVA);
        return block;
    }

    private void set(int x, int y, int z, Material type) {
        changed.put(x + "," + y + "," + z, type);
    }

    /** Fills every column up to {@code radius} blocks away. */
    private void fill(int radius, int y, Material type) {
        for (int x = -radius; x <= radius; x++) {
            for (int z = -radius; z <= radius; z++) {
                set(x, y, z, type);
            }
        }
    }

    private Location find(int protection) {
        return SafeSpawn.find(world, protection).join();
    }

    private static Location at(World world, double x, double y, double z) {
        return new Location(world, x, y, z, 90, 0);
    }

    @Test
    void aSafeWorldSpawnIsUsedAsItIs() {
        assertEquals(at(world, 0.5, 64, 0.5), find(16));
        verify(world, times(1)).getChunkAtAsync(anyInt(), anyInt());
    }

    @Test
    void aSpawnInsideABuildMovesToTheGroundBesideIt() {
        fill(1, 64, Material.STONE);
        for (int y = 65; y <= 80; y++) {
            fill(1, y, Material.STONE);
        }
        for (int x = -1; x <= 1; x++) {
            for (int z = -1; z <= 1; z++) {
                surface.put(x + "," + z, 80);
            }
        }
        Location found = find(16);
        assertEquals(64, found.getY());
        assertEquals(2, Math.max(Math.abs(found.getBlockX()),
                Math.abs(found.getBlockZ())));
    }

    @Test
    void harmfulPlacesAreSkipped() {
        fill(2, 63, Material.MAGMA_BLOCK);
        set(3, 64, 0, Material.LAVA);
        set(-3, 64, 0, Material.FIRE);
        set(0, 65, 3, Material.STONE);
        assertEquals(at(world, 0.5, 64, -2.5), find(16));
    }

    @Test
    void neverLeavesTheProtectedArea() {
        fill(3, 63, Material.MAGMA_BLOCK);
        assertEquals(at(world, 0.5, 64, 0.5), find(3));
        assertEquals(64, find(4).getY());
        assertEquals(4, Math.max(Math.abs(find(4).getBlockX()),
                Math.abs(find(4).getBlockZ())));
    }

    @Test
    void withoutSpawnProtectionTheWorldSpawnIsUsed() {
        fill(1, 63, Material.MAGMA_BLOCK);
        assertEquals(at(world, 0.5, 64, 0.5), find(0));
        verify(world, never()).getHighestBlockYAt(
                anyInt(), anyInt(), any(HeightMap.class));
    }

    @Test
    void placesOutsideTheWorldBorderAreSkipped() {
        set(0, 63, 0, Material.MAGMA_BLOCK);
        when(border.isInside(any())).thenAnswer(
                call -> call.<Location>getArgument(0).getX() > 1);
        assertEquals(at(world, 1.5, 64, 0.5), find(16));
    }

    @Test
    void aHugeProtectedAreaIsNotLoadedWhole() {
        set(0, 63, 0, Material.MAGMA_BLOCK);
        find(100_000);
        verify(world, times(1 + 25)).getChunkAtAsync(anyInt(), anyInt());
    }
}
