package dev.hoardkeeper.query;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import dev.hoardkeeper.HoardkeeperMod;
import dev.hoardkeeper.store.SessionSnapshotCodec;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The container cache on disk: {@code <gameDir>/hoardkeeper/<serverSlug>/containers/<realmSlug>.json},
 * one file per realm holding every dimension seen there. The realm, not the dimension, is the file
 * key because the cache is cleared and refilled per connection and a query may ask about a dimension
 * the player is not standing in; one read at join covers all of them.
 *
 * <p>Pure: no Minecraft import. Reading never throws; a file that cannot be used is renamed to
 * {@code .bad} and counts as empty.
 */
public final class ContainerCacheFile {

    /** Bumped when the layout changes; a file with another number is set aside, not guessed at. */
    public static final int VERSION = 1;
    /** A file larger than this is not parsed. 20 000 entries come to about 6 MB. */
    static final long MAX_FILE_BYTES = 64L * 1024 * 1024;

    private static final Gson GSON = new GsonBuilder().create();

    private ContainerCacheFile() {
    }

    /** The file's JSON shape. Field names are the format; renaming one needs a new {@link #VERSION}. */
    static final class Doc {
        int version;
        List<Rec> containers = new ArrayList<>();
    }

    static final class Rec {
        String dimension;
        int[] pos;
        int[] secondaryPos;
        String kind;
        /** Item id to count, shulker contents already added on top as the cache holds them. */
        Map<String, Long> items;
        /** When the contents were last seen, epoch milliseconds. */
        long seenAt;
    }

    public static Path path(Path gameDir, String serverSlug, String realmSlug) {
        return gameDir.resolve("hoardkeeper").resolve(serverSlug).resolve("containers")
                .resolve(realmSlug + ".json");
    }

    /**
     * What to write: entries seen within {@code maxAgeMillis} of {@code nowMillis}, newest
     * {@code maxEntries} of them. Entries with an unknown time (0) are left out, since they could
     * never age out.
     */
    public static List<ContainerStore.Stored> prune(List<ContainerStore.Stored> all, long nowMillis,
                                                    long maxAgeMillis, int maxEntries) {
        List<ContainerStore.Stored> kept = new ArrayList<>();
        for (ContainerStore.Stored s : all) {
            long seen = s.entry().scannedAtMillis();
            if (seen > 0 && nowMillis - seen <= maxAgeMillis) {
                kept.add(s);
            }
        }
        if (kept.size() > maxEntries) {
            kept.sort(Comparator.comparingLong((ContainerStore.Stored s) -> s.entry().scannedAtMillis()).reversed());
            kept = new ArrayList<>(kept.subList(0, Math.max(0, maxEntries)));
        }
        return kept;
    }

    public static String toJson(List<ContainerStore.Stored> entries) {
        Doc doc = new Doc();
        doc.version = VERSION;
        for (ContainerStore.Stored s : entries) {
            ContainerStore.Entry e = s.entry();
            Rec r = new Rec();
            r.dimension = s.dimension();
            r.pos = new int[]{e.x(), e.y(), e.z()};
            r.secondaryPos = e.secondary();
            r.kind = e.kind();
            r.items = new java.util.TreeMap<>(e.items());
            r.seenAt = e.scannedAtMillis();
            doc.containers.add(r);
        }
        return GSON.toJson(doc);
    }

    /**
     * Parses a file's text, or returns {@code null} when it is not a version-{@value #VERSION}
     * document. Records that fail validation are skipped, the rest are kept.
     */
    public static List<ContainerStore.Stored> fromJson(String json) {
        Doc doc;
        try {
            doc = GSON.fromJson(json, Doc.class);
        } catch (RuntimeException e) {
            return null;
        }
        if (doc == null || doc.version != VERSION || doc.containers == null) {
            return null;
        }
        List<ContainerStore.Stored> out = new ArrayList<>();
        for (Rec r : doc.containers) {
            if (r == null || r.dimension == null || r.dimension.isBlank() || r.kind == null
                    || !SessionSnapshotCodec.isPos(r.pos) || r.seenAt <= 0) {
                continue;
            }
            Map<String, Long> items = new HashMap<>();
            if (r.items != null) {
                for (Map.Entry<String, Long> it : r.items.entrySet()) {
                    if (it.getKey() != null && it.getValue() != null && it.getValue() > 0) {
                        items.put(it.getKey(), it.getValue());
                    }
                }
            }
            out.add(new ContainerStore.Stored(r.dimension, new ContainerStore.Entry(r.pos[0], r.pos[1], r.pos[2],
                    SessionSnapshotCodec.isPos(r.secondaryPos) ? r.secondaryPos : null, r.kind,
                    Map.copyOf(items), r.seenAt)));
        }
        return out;
    }

    /**
     * Reads and prunes {@code file}. A missing file is empty. An unreadable, oversized, corrupt or
     * foreign-version file is renamed to {@code <name>.bad}, logged at WARN, and counts as empty.
     */
    public static List<ContainerStore.Stored> read(Path file, long nowMillis, long maxAgeMillis, int maxEntries) {
        if (!Files.isRegularFile(file)) {
            return List.of();
        }
        List<ContainerStore.Stored> parsed = null;
        try {
            if (Files.size(file) <= MAX_FILE_BYTES) {
                parsed = fromJson(Files.readString(file));
            }
        } catch (IOException | RuntimeException e) {
            HoardkeeperMod.LOGGER.warn("Could not read the container cache {}", file, e);
        }
        if (parsed == null) {
            setAside(file);
            return List.of();
        }
        return prune(parsed, nowMillis, maxAgeMillis, maxEntries);
    }

    private static void setAside(Path file) {
        Path bad = file.resolveSibling(file.getFileName() + ".bad");
        try {
            Files.move(file, bad, StandardCopyOption.REPLACE_EXISTING);
            HoardkeeperMod.LOGGER.warn("The container cache {} is unusable; moved to {} and starting empty", file, bad);
        } catch (IOException e) {
            HoardkeeperMod.LOGGER.warn("The container cache {} is unusable and could not be moved aside", file, e);
        }
    }
}
