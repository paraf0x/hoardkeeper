package dev.hoardkeeper.api;

import dev.hoardkeeper.query.LiveContainers;
import net.minecraft.core.BlockPos;

import java.util.List;
import java.util.function.Consumer;

/**
 * Read-only question to the container cache: what is in the chests, barrels and shulker boxes near
 * a point. Stable since {@link #API_VERSION} 1 (Hoardkeeper 1.1.0); other mods may call it, from the
 * client thread only.
 *
 * <p>The answer follows the screen. While a container is open, items taken out show up within a
 * quarter of a second. An entry whose block is no longer a container is dropped as soon as its chunk
 * is loaded; entries in unloaded chunks are returned as last seen, so check
 * {@link HoardContainer#scannedAtMillis()} if age matters.
 *
 * <p>Sources: containers opened by hand, containers the scanner reads (as each is read, since
 * Hoardkeeper 1.3.0), the persisted measured map of the current dimension, and the
 * container cache file of the realm (since Hoardkeeper 1.2.0). The file is read when a world is joined,
 * before the first tick, so a query right after the join already answers for every dimension of that
 * realm. The in-memory cache is cleared on disconnect and written to the file first.
 * Entries restored from the file tell no change listener; query after joining.
 */
public final class HoardQuery {

    /** Bumped only for a breaking change to this class or {@link HoardContainer}. */
    public static final int API_VERSION = 1;

    private HoardQuery() {
    }

    /**
     * Containers within {@code radius} blocks (straight-line distance) of {@code center}, nearest
     * first. Empty when nothing is cached, there is no world, or {@code dimension} is not the
     * current one and nothing was seen there, this session or earlier.
     *
     * @param dimension a dimension id such as {@code minecraft:overworld}
     */
    public static List<HoardContainer> containersNear(String dimension, BlockPos center, int radius) {
        return LiveContainers.get().containersNear(dimension, center, radius);
    }

    /**
     * Containers with a block inside {@code box} (inclusive), ordered by x, y, z; a double chest is
     * inside when either half is (since 1.3.0; before, only its {@code pos}). Same sources and same
     * dropping of vanished blocks as {@link #containersNear}.
     */
    public static List<HoardContainer> containersIn(String dimension, net.minecraft.world.level.levelgen.structure.BoundingBox box) {
        return LiveContainers.get().containersIn(dimension, box);
    }

    /** {@link #containersIn(String, net.minecraft.world.level.levelgen.structure.BoundingBox)} for an AABB: blocks whose cell overlaps it. */
    public static List<HoardContainer> containersIn(String dimension, net.minecraft.world.phys.AABB box) {
        if (box == null) {
            return List.of();
        }
        return containersIn(dimension, new net.minecraft.world.level.levelgen.structure.BoundingBox(
                (int) Math.floor(box.minX), (int) Math.floor(box.minY), (int) Math.floor(box.minZ),
                (int) Math.ceil(box.maxX) - 1, (int) Math.ceil(box.maxY) - 1, (int) Math.ceil(box.maxZ) - 1));
    }

    /**
     * Registers {@code listener}, called when a cached container is new, its contents or kind change, or it
     * is dropped (broken block, or a chunk check that found no container). Called on the thread that made
     * the change, in practice the client thread; keep it short. An exception in a listener is swallowed.
     * Nothing fires for the clear on disconnect or for entries restored from the file.
     */
    public static void addChangeListener(Consumer<HoardChange> listener) {
        LiveContainers.get().addChangeListener(listener);
    }

    public static void removeChangeListener(Consumer<HoardChange> listener) {
        LiveContainers.get().removeChangeListener(listener);
    }
}
