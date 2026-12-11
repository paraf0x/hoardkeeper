package dev.hoardkeeper.query;

import dev.hoardkeeper.capture.Totals;
import dev.hoardkeeper.model.ScannedContainer;
import dev.hoardkeeper.store.SessionSnapshotCodec;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The in-memory answer to "which containers do I know about near here". One entry per container,
 * keyed per dimension by block position; a double chest answers from both halves with one entry.
 *
 * <p>Pure: no Minecraft import. {@link LiveContainers} feeds it from opened screens and the measured
 * map and supplies the block check. Safe to read from one thread while another feeds it.
 */
public final class ContainerStore {

    /** What the world says about a block the store remembers as a container. */
    public enum Block { CONTAINER, GONE, UNKNOWN }

    /** Asks the world about a position. {@code UNKNOWN} means the chunk is not loaded. */
    @FunctionalInterface
    public interface BlockCheck {
        Block at(int x, int y, int z);
    }

    /**
     * The world check's answer for a remembered container. Only a chunk the client holds in full can
     * say the container is gone: a chunk it does not hold reads as air, and forgetting on that would
     * wipe every container the player walked away from.
     */
    public static Block verdict(boolean chunkHeld, boolean containerThere) {
        if (!chunkHeld) {
            return Block.UNKNOWN;
        }
        return containerThere ? Block.CONTAINER : Block.GONE;
    }

    /** One remembered container. {@code items} counts nested shulker contents and is read-only. */
    public record Entry(int x, int y, int z, int[] secondary, String kind, Map<String, Long> items,
                        long scannedAtMillis) {
    }

    /** Told when a container's cached contents change or the container is forgotten. */
    @FunctionalInterface
    public interface Listener {
        /** {@code removed}: the entry is gone from the store; otherwise it is new or its contents differ. */
        void changed(String dimension, Entry entry, boolean removed);
    }

    private final Map<String, Map<Long, Entry>> byDimension = new ConcurrentHashMap<>();
    private final java.util.List<Listener> listeners = new java.util.concurrent.CopyOnWriteArrayList<>();

    public void addListener(Listener l) {
        listeners.add(l);
    }

    public void removeListener(Listener l) {
        listeners.remove(l);
    }

    private void fire(String dimension, Entry e, boolean removed) {
        for (Listener l : listeners) {
            try {
                l.changed(dimension, e, removed);
            } catch (RuntimeException ex) {
                // a broken listener must not stop the cache
            }
        }
    }

    /** Stores {@code row}, replacing whatever was at its position. {@code atMillis} is the scan time. */
    public void put(String dimension, ScannedContainer row, long atMillis) {
        if (dimension == null || row == null || !SessionSnapshotCodec.isPos(row.pos)) {
            return;
        }
        Map<String, Long> totals = row.totals != null ? row.totals : Totals.of(row.items);
        Entry entry = new Entry(row.pos[0], row.pos[1], row.pos[2],
                SessionSnapshotCodec.isPos(row.secondaryPos) ? row.secondaryPos.clone() : null,
                row.kind, Map.copyOf(totals), atMillis);
        Map<Long, Entry> map = byDimension.computeIfAbsent(dimension, d -> new ConcurrentHashMap<>());
        Entry before = map.put(key(entry.x, entry.y, entry.z), entry);
        if (entry.secondary != null) {
            map.put(key(entry.secondary[0], entry.secondary[1], entry.secondary[2]), entry);
        }
        if (before == null || !before.items().equals(entry.items()) || !java.util.Objects.equals(before.kind(), entry.kind())) {
            fire(dimension, entry, false);
        }
    }

    /** Stores {@code row} unless the store already holds a newer entry at that position. */
    public void putIfNewer(String dimension, ScannedContainer row) {
        if (dimension == null || row == null || !SessionSnapshotCodec.isPos(row.pos)) {
            return;
        }
        Instant when = SessionSnapshotCodec.parseInstant(row.scannedAt);
        long millis = when == null ? 0 : when.toEpochMilli();
        Map<Long, Entry> map = byDimension.get(dimension);
        Entry existing = map == null ? null : map.get(key(row.pos[0], row.pos[1], row.pos[2]));
        if (existing == null || existing.scannedAtMillis() < millis) {
            put(dimension, row, millis);
        }
    }

    /**
     * Containers with a block in the inclusive box, ordered by position. A double chest is in the
     * box when either half is: a box scan reads it through the half inside, so the box's query has
     * to count it too.
     */
    public List<Entry> in(String dimension, int minX, int minY, int minZ, int maxX, int maxY, int maxZ, BlockCheck check) {
        Map<Long, Entry> map = byDimension.get(dimension);
        if (map == null) {
            return List.of();
        }
        Set<Entry> seen = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        List<Entry> hits = new ArrayList<>();
        for (Entry e : map.values()) {
            if (!seen.add(e)) {
                continue;
            }
            boolean primary = inBox(e.x, e.y, e.z, minX, minY, minZ, maxX, maxY, maxZ);
            boolean secondary = e.secondary != null
                    && inBox(e.secondary[0], e.secondary[1], e.secondary[2], minX, minY, minZ, maxX, maxY, maxZ);
            if (!primary && !secondary) {
                continue;
            }
            if (check != null && check.at(e.x, e.y, e.z) == Block.GONE) {
                remove(dimension, e.x, e.y, e.z);
                continue;
            }
            hits.add(e);
        }
        hits.sort(Comparator.comparingInt(Entry::x).thenComparingInt(Entry::y).thenComparingInt(Entry::z));
        return List.copyOf(hits);
    }

    private static boolean inBox(int x, int y, int z, int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        return x >= minX && x <= maxX && y >= minY && y <= maxY && z >= minZ && z <= maxZ;
    }

    /** Containers within {@code radius} blocks (Euclidean) of the centre, nearest first. */
    public List<Entry> near(String dimension, int cx, int cy, int cz, int radius) {
        return nearValidated(dimension, cx, cy, cz, radius, null);
    }

    /**
     * Like {@link #near}, but asks {@code check} about every hit first and forgets the ones whose
     * block is {@link Block#GONE}. {@code null} skips the check.
     */
    public List<Entry> nearValidated(String dimension, int cx, int cy, int cz, int radius, BlockCheck check) {
        Map<Long, Entry> map = byDimension.get(dimension);
        if (map == null || radius < 0) {
            return List.of();
        }
        long r2 = (long) radius * radius;
        Set<Entry> seen = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        List<Entry> hits = new ArrayList<>();
        for (Entry e : map.values()) {
            if (!seen.add(e)) {
                continue;
            }
            if (dist2(e, cx, cy, cz) > r2) {
                continue;
            }
            if (check != null && check.at(e.x, e.y, e.z) == Block.GONE) {
                remove(dimension, e.x, e.y, e.z);
                continue;
            }
            hits.add(e);
        }
        hits.sort(Comparator.comparingLong((Entry e) -> dist2(e, cx, cy, cz))
                .thenComparingInt(Entry::x).thenComparingInt(Entry::y).thenComparingInt(Entry::z));
        return List.copyOf(hits);
    }

    /** Forgets the container that owns the block at this position (either half of a double chest). */
    public void remove(String dimension, int x, int y, int z) {
        Map<Long, Entry> map = byDimension.get(dimension);
        if (map == null) {
            return;
        }
        Entry e = map.remove(key(x, y, z));
        if (e == null) {
            return;
        }
        map.remove(key(e.x, e.y, e.z));
        if (e.secondary != null) {
            map.remove(key(e.secondary[0], e.secondary[1], e.secondary[2]));
        }
        fire(dimension, e, true);
    }

    public void clear() {
        byDimension.clear();
    }

    /** An entry together with the dimension it lives in. */
    public record Stored(String dimension, Entry entry) {
    }

    /** Every remembered container once (a double chest is one), in no particular order. */
    public List<Stored> snapshot() {
        List<Stored> out = new ArrayList<>();
        for (Map.Entry<String, Map<Long, Entry>> dim : byDimension.entrySet()) {
            Set<Entry> seen = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
            for (Entry e : dim.getValue().values()) {
                if (seen.add(e)) {
                    out.add(new Stored(dim.getKey(), e));
                }
            }
        }
        return out;
    }

    /**
     * Files an entry read back from disk. Unlike {@link #put} it tells no listener (a consumer asks
     * after joining) and it never replaces an entry at the same position that is at least as new.
     */
    public void restore(String dimension, Entry entry) {
        if (dimension == null || entry == null) {
            return;
        }
        Map<Long, Entry> map = byDimension.computeIfAbsent(dimension, d -> new ConcurrentHashMap<>());
        Entry existing = map.get(key(entry.x, entry.y, entry.z));
        if (existing != null && existing.scannedAtMillis() >= entry.scannedAtMillis()) {
            return;
        }
        map.put(key(entry.x, entry.y, entry.z), entry);
        if (entry.secondary != null) {
            map.put(key(entry.secondary[0], entry.secondary[1], entry.secondary[2]), entry);
        }
    }

    private static long dist2(Entry e, int cx, int cy, int cz) {
        long dx = e.x - cx;
        long dy = e.y - cy;
        long dz = e.z - cz;
        return dx * dx + dy * dy + dz * dz;
    }

    private static long key(int x, int y, int z) {
        return ((long) x & 0x3FFFFFFL) << 38 | ((long) y & 0xFFFL) | ((long) z & 0x3FFFFFFL) << 12;
    }
}
