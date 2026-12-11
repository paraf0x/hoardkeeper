package dev.hoardkeeper.query;

import dev.hoardkeeper.HoardkeeperConfig;
import dev.hoardkeeper.HoardkeeperMod;
import dev.hoardkeeper.api.HoardContainer;
import dev.hoardkeeper.measured.MeasuredMapFiles;
import dev.hoardkeeper.measured.MeasuredMapProjector;
import dev.hoardkeeper.measured.MeasuredMapStore;
import dev.hoardkeeper.model.ScannedContainer;
import dev.hoardkeeper.realm.RealmKey;
import dev.hoardkeeper.scan.ScanController;
import dev.hoardkeeper.store.ScanStorage;
import net.fabricmc.loader.api.FabricLoader;
import dev.hoardkeeper.scan.ContainerCandidate;
import dev.hoardkeeper.scan.ContainerDiscovery;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.chunk.status.ChunkStatus;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * The Minecraft side of {@link dev.hoardkeeper.api.HoardQuery}: feeds {@link ContainerStore} from
 * what the player opens and from the measured map, and checks it against the world on every query.
 *
 * <p>Client thread only, except the measured-map read, which runs on a background thread and is
 * folded in on the next query.
 */
public final class LiveContainers {

    private static final LiveContainers INSTANCE = new LiveContainers();
    /** The measured map's file is looked at no more often than this. */
    private static final long SEED_RECHECK_MILLIS = 5_000;

    public static LiveContainers get() {
        return INSTANCE;
    }

    /** A change reaches the file this long after it happens; more changes in that time share the write. */
    static final long WRITE_DEBOUNCE_MILLIS = 3_000;

    private final ContainerStore store = new ContainerStore();
    private final ContainerCacheWriter writer = new ContainerCacheWriter(WRITE_DEBOUNCE_MILLIS);
    /** The file the store is bound to (server, realm), or null before a level exists. */
    private Path boundFile;

    private CompletableFuture<List<ScannedContainer>> seeding;
    private String seedingDimension;
    private Path seededFile;
    private long seededSize = -1;
    private long seededModified = -1;
    private long lastSeedCheck;

    private LiveContainers() {
        // Every change the cache reports (new, different, forgotten) schedules a write. A refresh
        // that only moves the time is scheduled in record().
        store.addListener((dim, e, removed) -> writer.markDirty());
    }

    /**
     * Binds the cache to this connection's file and loads what an earlier session left there. Runs
     * on the join and again every tick (a path compare), because the realm key can arrive after
     * the join event and a proxy switch changes it mid-connection. A change of file flushes the old
     * one first. Client thread.
     */
    public void tick(Minecraft mc) {
        HoardkeeperConfig config = HoardkeeperMod.config();
        Path file = config.persistContainerCache ? fileFor(mc) : null;
        if (java.util.Objects.equals(file, boundFile)) {
            return;
        }
        if (boundFile != null) {
            writer.flush();
            writer.unbind();
            store.clear();
        }
        boundFile = file;
        if (file == null) {
            return;
        }
        long now = System.currentTimeMillis();
        for (ContainerStore.Stored s : ContainerCacheFile.read(file, now,
                config.containerCacheMaxAgeDays * 86_400_000L, config.containerCacheMaxEntries)) {
            store.restore(s.dimension(), s.entry());
        }
        writer.bind(file, this::snapshotForDisk);
    }

    private static Path fileFor(Minecraft mc) {
        if (mc == null || mc.level == null || mc.player == null) {
            return null;
        }
        // No realm yet means no login packet yet. An invented realm would file this world's containers
        // under another's name, so the cache stays memory-only until the key arrives (see RealmKey).
        String realm = RealmKey.get().current();
        if (realm == null) {
            return null;
        }
        return ContainerCacheFile.path(FabricLoader.getInstance().getGameDir(),
                ScanStorage.slug(ScanController.serverAddress(mc)), ScanStorage.slug(realm));
    }

    /** Runs on the writer thread. {@code null} skips the write while persistence is switched off. */
    private List<ContainerStore.Stored> snapshotForDisk() {
        HoardkeeperConfig config = HoardkeeperMod.config();
        if (!config.persistContainerCache) {
            return null;
        }
        return ContainerCacheFile.prune(store.snapshot(), System.currentTimeMillis(),
                config.containerCacheMaxAgeDays * 86_400_000L, config.containerCacheMaxEntries);
    }

    /** The client is closing: what is queued goes to disk now. */
    public void shutdown() {
        writer.flush();
    }

    private final java.util.Map<java.util.function.Consumer<dev.hoardkeeper.api.HoardChange>, ContainerStore.Listener> bridges =
            new java.util.concurrent.ConcurrentHashMap<>();

    public void addChangeListener(java.util.function.Consumer<dev.hoardkeeper.api.HoardChange> l) {
        ContainerStore.Listener bridge = (dim, e, removed) -> l.accept(new dev.hoardkeeper.api.HoardChange(dim,
                new BlockPos(e.x(), e.y(), e.z()), removed));
        if (bridges.putIfAbsent(l, bridge) == null) {
            store.addListener(bridge);
        }
    }

    public void removeChangeListener(java.util.function.Consumer<dev.hoardkeeper.api.HoardChange> l) {
        ContainerStore.Listener bridge = bridges.remove(l);
        if (bridge != null) {
            store.removeListener(bridge);
        }
    }

    public ContainerStore store() {
        return store;
    }

    /** A container's contents as the player sees them right now (open screen or just closed). */
    public void record(ScannedContainer row, String dimension) {
        store.put(dimension, row, System.currentTimeMillis());
        writer.markDirty();
    }

    /** The connection ended: write what is cached, then forget it. Nothing fires for the clear. */
    public void clear() {
        writer.flush();
        writer.unbind();
        boundFile = null;
        store.clear();
        seeding = null;
        seedingDimension = null;
        seededFile = null;
        seededSize = -1;
        seededModified = -1;
        lastSeedCheck = 0;
    }

    public List<HoardContainer> containersNear(String dimension, BlockPos center, int radius) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || dimension == null || center == null) {
            return List.of();
        }
        return convert(store.nearValidated(dimension, center.getX(), center.getY(), center.getZ(), radius,
                prepare(mc, dimension)));
    }

    public List<HoardContainer> containersIn(String dimension, net.minecraft.world.level.levelgen.structure.BoundingBox box) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || dimension == null || box == null) {
            return List.of();
        }
        return convert(store.in(dimension, box.minX(), box.minY(), box.minZ(), box.maxX(), box.maxY(), box.maxZ(),
                prepare(mc, dimension)));
    }

    private static List<HoardContainer> convert(List<ContainerStore.Entry> hits) {
        List<HoardContainer> out = new ArrayList<>(hits.size());
        for (ContainerStore.Entry e : hits) {
            out.add(new HoardContainer(new BlockPos(e.x(), e.y(), e.z()), e.kind(), e.items(),
                    e.scannedAtMillis()));
        }
        return List.copyOf(out);
    }

    /** Seeds from the map when needed and returns the world check for {@code dimension} (null elsewhere). */
    private ContainerStore.BlockCheck prepare(Minecraft mc, String dimension) {
        ClientLevel level = mc.level;
        String current = level == null ? null : level.dimension().identifier().toString();
        boolean here = dimension.equals(current);
        if (here) {
            seed(mc, dimension);
        }
        return !here ? null : (x, y, z) -> {
            // Not level.hasChunkAt: ClientLevel.hasChunk answers true for every chunk, loaded or not,
            // and an unloaded chunk reads as air. Asking the chunk cache is the real test.
            boolean held = level.getChunkSource().getChunk(x >> 4, z >> 4, ChunkStatus.FULL, false) != null;
            if (!held) {
                return ContainerStore.Block.UNKNOWN;
            }
            ContainerCandidate c = new ContainerDiscovery(HoardkeeperMod.config()).candidateAt(level, new BlockPos(x, y, z));
            return ContainerStore.verdict(true, c != null);
        };
    }

    /** Folds a finished map read in, then starts another when the map file changed under us. */
    private void seed(Minecraft mc, String dimension) {
        if (seeding != null && seeding.isDone()) {
            if (!seeding.isCompletedExceptionally() && dimension.equals(seedingDimension)) {
                for (ScannedContainer row : seeding.join()) {
                    store.putIfNewer(dimension, row);
                }
            }
            seeding = null;
        }
        long now = System.currentTimeMillis();
        if (seeding != null || now - lastSeedCheck < SEED_RECHECK_MILLIS) {
            return;
        }
        lastSeedCheck = now;
        Path dir = MeasuredMapProjector.dirFor(mc);
        if (dir == null) {
            return;
        }
        Path file = MeasuredMapFiles.containers(dir);
        long size = 0;
        long modified = 0;
        try {
            if (Files.isRegularFile(file)) {
                size = Files.size(file);
                modified = Files.getLastModifiedTime(file).toMillis();
            }
        } catch (IOException e) {
            HoardkeeperMod.LOGGER.debug("Could not stat {} for the container query", file, e);
            return;
        }
        boolean changed = !file.equals(seededFile) || size != seededSize || modified != seededModified;
        // Our own observations append to this file after they went into the store; reading them
        // back would change nothing.
        if (!changed || (file.equals(seededFile) && MeasuredMapStore.isOwnContentUpdate(file, size, modified))) {
            seededFile = file;
            seededSize = size;
            seededModified = modified;
            return;
        }
        seededFile = file;
        seededSize = size;
        seededModified = modified;
        seedingDimension = dimension;
        MeasuredMapStore mapStore = new MeasuredMapStore(dir);
        seeding = CompletableFuture.supplyAsync(mapStore::rows);
    }
}
