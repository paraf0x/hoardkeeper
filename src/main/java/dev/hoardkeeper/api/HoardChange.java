package dev.hoardkeeper.api;

import net.minecraft.core.BlockPos;

/**
 * A cached container changed. Look up the new contents with {@link HoardQuery#containersIn}.
 *
 * @param pos     the container's block position
 * @param removed true when the container left the cache; false when it is new or its contents changed
 */
public record HoardChange(String dimension, BlockPos pos, boolean removed) {
}
