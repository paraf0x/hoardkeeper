package dev.hoardkeeper.api;

import dev.hoardkeeper.query.LiveContainers;
import net.minecraft.core.BlockPos;

import java.util.List;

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
 * <p>Sources: containers opened by hand in this session, and the persisted measured map of the
 * current dimension. The cache is cleared on disconnect.
 */
public final class HoardQuery {

    /** Bumped only for a breaking change to this class or {@link HoardContainer}. */
    public static final int API_VERSION = 1;

    private HoardQuery() {
    }

    /**
     * Containers within {@code radius} blocks (straight-line distance) of {@code center}, nearest
     * first. Empty when nothing is cached, there is no world, or {@code dimension} is not the
     * current one and nothing was seen there this session.
     *
     * @param dimension a dimension id such as {@code minecraft:overworld}
     */
    public static List<HoardContainer> containersNear(String dimension, BlockPos center, int radius) {
        return LiveContainers.get().containersNear(dimension, center, radius);
    }
}
