package dev.example.hardcorerespawn;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;

/** Finds where to put players who have no bed or respawn anchor. */
final class SafeSpawn {

    /** Keeps a huge spawn-protection from loading thousands of chunks. */
    static final int MAX_RADIUS = 32;

    private static final Set<Material> HARMFUL = EnumSet.of(
            Material.FIRE, Material.SOUL_FIRE, Material.CAMPFIRE,
            Material.SOUL_CAMPFIRE, Material.MAGMA_BLOCK, Material.CACTUS,
            Material.SWEET_BERRY_BUSH, Material.WITHER_ROSE,
            Material.POWDER_SNOW, Material.COBWEB, Material.NETHER_PORTAL,
            Material.END_PORTAL);

    private SafeSpawn() {
    }

    /**
     * The world spawn, or if that is not safe, the closest safe place on the
     * surface of the spawn protection area. Falls back to the world spawn if
     * there is none. Chunks load off the main thread; Paper completes the
     * result on it.
     *
     * @param protection the server's spawn-protection radius, 0 if disabled
     */
    static CompletableFuture<Location> find(World world, int protection) {
        Location spawn = world.getSpawnLocation();
        int radius = Math.clamp(protection, 0, MAX_RADIUS);
        return load(world, spawn, 0).thenCompose(ignored -> {
            // Under a ceiling the "surface" would be the Nether's roof.
            if (radius == 0 || world.hasCeiling()
                    || isSafe(world, spawn.getBlockX(), spawn.getBlockY(),
                            spawn.getBlockZ())) {
                return CompletableFuture.completedFuture(centered(spawn));
            }
            return load(world, spawn, radius)
                    .thenApply(loaded -> closest(world, spawn, radius));
        });
    }

    private static CompletableFuture<Void> load(
            World world, Location center, int radius) {
        List<CompletableFuture<?>> chunks = new ArrayList<>();
        int x = center.getBlockX();
        int z = center.getBlockZ();
        for (int cx = (x - radius) >> 4; cx <= (x + radius) >> 4; cx++) {
            for (int cz = (z - radius) >> 4; cz <= (z + radius) >> 4; cz++) {
                chunks.add(world.getChunkAtAsync(cx, cz));
            }
        }
        return CompletableFuture.allOf(
                chunks.toArray(CompletableFuture[]::new));
    }

    private static Location closest(World world, Location spawn, int radius) {
        Location best = null;
        double bestDistance = Double.MAX_VALUE;
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                int x = spawn.getBlockX() + dx;
                int z = spawn.getBlockZ() + dz;
                int y = world.getHighestBlockYAt(
                        x, z, HeightMap.MOTION_BLOCKING_NO_LEAVES) + 1;
                // Height counts too: prefer the ground beside a tower to
                // the top of it.
                double dy = y - spawn.getBlockY();
                double distance = dx * dx + dy * dy + dz * dz;
                if (distance < bestDistance && isSafe(world, x, y, z)) {
                    best = new Location(world, x, y, z,
                            spawn.getYaw(), spawn.getPitch());
                    bestDistance = distance;
                }
            }
        }
        return centered(best == null ? spawn : best);
    }

    private static boolean isSafe(World world, int x, int y, int z) {
        Block ground = world.getBlockAt(x, y - 1, z);
        return ground.isSolid()
                && !HARMFUL.contains(ground.getType())
                && isFree(world.getBlockAt(x, y, z))
                && isFree(world.getBlockAt(x, y + 1, z))
                && world.getWorldBorder().isInside(
                        new Location(world, x + 0.5, y, z + 0.5));
    }

    private static boolean isFree(Block block) {
        return block.isPassable()
                && !block.isLiquid()
                && !HARMFUL.contains(block.getType());
    }

    /** The middle of the block, so players do not clip into its neighbours. */
    private static Location centered(Location block) {
        Location result = block.clone();
        result.setX(block.getBlockX() + 0.5);
        result.setZ(block.getBlockZ() + 0.5);
        return result;
    }
}
