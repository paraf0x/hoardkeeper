package dev.hoardkeeper.api;

import net.minecraft.core.BlockPos;

import java.util.Map;

/**
 * One container Hoardkeeper has seen, as {@link HoardQuery} returns it. Immutable.
 *
 * @param pos             the block position; for a double chest the half the scanner files it under
 * @param kind            {@code chest}, {@code chest_double}, {@code trapped_chest},
 *                        {@code trapped_chest_double}, {@code barrel} or {@code shulker_box}
 * @param items           item id to count, read-only. A shulker box inside the container counts as
 *                        one {@code minecraft:shulker_box} and its contents are added on top.
 * @param scannedAtMillis when the contents were last seen, epoch milliseconds; 0 when unknown
 */
public record HoardContainer(BlockPos pos, String kind, Map<String, Long> items, long scannedAtMillis) {
}
