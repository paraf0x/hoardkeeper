package dev.hoardkeeper.query;

import dev.hoardkeeper.HoardkeeperConfig;
import dev.hoardkeeper.HoardkeeperMod;
import dev.hoardkeeper.api.HoardContainer;
import dev.hoardkeeper.measured.MeasuredMapFiles;
import dev.hoardkeeper.measured.MeasuredMapProjector;
import dev.hoardkeeper.measured.MeasuredMapStore;
import dev.hoardkeeper.model.ScannedContainer;
import dev.hoardkeeper.scan.ContainerCandidate;
import dev.hoardkeeper.scan.ContainerDiscovery;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;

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

    private final ContainerStore store = new ContainerStore();

    private CompletableFuture<List<ScannedContainer>> seeding;
    private String seedingDimension;
    private Path seededFile;
    private long seededSize = -1;
    private long seededModified = -1;
    private long lastSeedCheck;

    private LiveContainers() {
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
    }

    public void clear() {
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
            BlockPos pos = new BlockPos(x, y, z);
            if (!level.hasChunkAt(pos)) {
                return ContainerStore.Block.UNKNOWN;
            }
            ContainerCandidate c = new ContainerDiscovery(HoardkeeperMod.config()).candidateAt(level, pos);
            return c == null ? ContainerStore.Block.GONE : ContainerStore.Block.CONTAINER;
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
