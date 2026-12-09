package dev.hoardkeeper.query;

import dev.hoardkeeper.HoardkeeperMod;
import dev.hoardkeeper.store.AtomicJson;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/**
 * Writes the container cache to one file, off the client thread. A change schedules a write
 * {@code debounceMillis} later; changes that arrive meanwhile ride along, so a screen refreshing four
 * times a second costs one write per interval. {@link #flush} writes now and waits.
 *
 * <p><b>Sequence guard.</b> {@link #bind} and {@link #unbind} bump a sequence number; every task
 * carries the number it was made under and does nothing when it no longer matches. A write queued
 * before a disconnect therefore cannot put the old world's data into the next world's file, and a
 * cleared cache cannot be resurrected by a task that was already waiting.
 *
 * <p>Pure: no Minecraft import.
 */
public final class ContainerCacheWriter {

    private static final long FLUSH_WAIT_SECONDS = 10;

    private final long debounceMillis;
    private final ScheduledExecutorService executor;

    private final Object lock = new Object();
    private long seq;
    private Path file;
    private Supplier<List<ContainerStore.Stored>> source;
    private ScheduledFuture<?> pending;

    public ContainerCacheWriter(long debounceMillis) {
        this.debounceMillis = debounceMillis;
        ScheduledThreadPoolExecutor ex = new ScheduledThreadPoolExecutor(1, r -> {
            Thread t = new Thread(r, "hoardkeeper-container-cache");
            t.setDaemon(true);
            return t;
        });
        ex.setRemoveOnCancelPolicy(true);
        this.executor = ex;
    }

    /**
     * Starts writing to {@code file}. {@code source} is called on the writer thread at write time and
     * returns what to write, or {@code null} to skip that write (persistence switched off).
     */
    public void bind(Path file, Supplier<List<ContainerStore.Stored>> source) {
        synchronized (lock) {
            seq++;
            cancelPending();
            this.file = file;
            this.source = source;
        }
    }

    /** Stops writing; whatever is queued is dropped. {@link #flush} first to keep it. */
    public void unbind() {
        synchronized (lock) {
            seq++;
            cancelPending();
            file = null;
            source = null;
        }
    }

    /** Something changed: write within the debounce interval. Cheap when a write is already queued. */
    public void markDirty() {
        synchronized (lock) {
            if (file == null || (pending != null && !pending.isDone())) {
                return;
            }
            long mine = seq;
            pending = executor.schedule(() -> writeIfCurrent(mine), debounceMillis, TimeUnit.MILLISECONDS);
        }
    }

    /** Writes the current state now and waits for it (bounded). Does nothing when unbound. */
    public void flush() {
        Future<?> done;
        synchronized (lock) {
            if (file == null) {
                return;
            }
            cancelPending();
            long mine = seq;
            done = executor.submit(() -> writeIfCurrent(mine));
        }
        try {
            done.get(FLUSH_WAIT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException e) {
            HoardkeeperMod.LOGGER.warn("Flushing the container cache did not finish", e);
        }
    }

    private void cancelPending() {
        if (pending != null) {
            pending.cancel(false);
            pending = null;
        }
    }

    private void writeIfCurrent(long mine) {
        Path target;
        Supplier<List<ContainerStore.Stored>> src;
        synchronized (lock) {
            if (mine != seq || file == null) {
                return;
            }
            target = file;
            src = source;
        }
        try {
            List<ContainerStore.Stored> entries = src.get();
            if (entries == null) {
                return;
            }
            // Re-checked after the snapshot: a disconnect that cleared the cache while this one was
            // being taken must not leave its half-empty answer on disk.
            synchronized (lock) {
                if (mine != seq) {
                    return;
                }
            }
            AtomicJson.writeText(target, ContainerCacheFile.toJson(entries));
        } catch (RuntimeException e) {
            HoardkeeperMod.LOGGER.warn("Could not write the container cache {}", target, e);
        }
    }
}
