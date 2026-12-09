package dev.hoardkeeper.query;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ContainerCacheWriterTest {

    private static List<ContainerStore.Stored> one(int x) {
        return List.of(new ContainerStore.Stored("minecraft:overworld", new ContainerStore.Entry(x, 64, 0, null,
                "chest", Map.of("minecraft:stone", 1L), 1000)));
    }

    private static void waitUntil(java.util.function.BooleanSupplier c) throws InterruptedException {
        long end = System.currentTimeMillis() + 5000;
        while (!c.getAsBoolean() && System.currentTimeMillis() < end) {
            Thread.sleep(10);
        }
        assertTrue(c.getAsBoolean(), "condition not reached in 5 s");
    }

    @Test
    void manyChangesInOneIntervalMakeOneWrite(@TempDir Path dir) throws Exception {
        ContainerCacheWriter w = new ContainerCacheWriter(150);
        AtomicInteger writes = new AtomicInteger();
        w.bind(dir.resolve("a.json"), () -> {
            writes.incrementAndGet();
            return one(1);
        });
        for (int i = 0; i < 50; i++) {
            w.markDirty();
        }
        assertFalse(Files.exists(dir.resolve("a.json")), "nothing is written before the interval ends");
        waitUntil(() -> Files.exists(dir.resolve("a.json")));
        Thread.sleep(400);
        assertEquals(1, writes.get());
        w.unbind();
    }

    @Test
    void aChangeAfterAWriteSchedulesAnother(@TempDir Path dir) throws Exception {
        ContainerCacheWriter w = new ContainerCacheWriter(50);
        AtomicInteger writes = new AtomicInteger();
        w.bind(dir.resolve("a.json"), () -> {
            writes.incrementAndGet();
            return one(1);
        });
        w.markDirty();
        waitUntil(() -> writes.get() == 1);
        Thread.sleep(100);
        w.markDirty();
        waitUntil(() -> writes.get() == 2);
        w.unbind();
    }

    @Test
    void flushWritesNowWithoutWaitingForTheInterval(@TempDir Path dir) throws IOException {
        ContainerCacheWriter w = new ContainerCacheWriter(60_000);
        w.bind(dir.resolve("a.json"), () -> one(4));
        w.markDirty();
        w.flush();
        List<ContainerStore.Stored> back = ContainerCacheFile.fromJson(Files.readString(dir.resolve("a.json")));
        assertEquals(1, back.size());
        assertEquals(4, back.get(0).entry().x());
        w.unbind();
    }

    @Test
    void aWriteQueuedBeforeUnbindNeverLands(@TempDir Path dir) throws Exception {
        ContainerCacheWriter w = new ContainerCacheWriter(100);
        AtomicInteger writes = new AtomicInteger();
        w.bind(dir.resolve("old.json"), () -> {
            writes.incrementAndGet();
            return one(1);
        });
        w.markDirty();
        w.unbind();
        Thread.sleep(400);
        assertEquals(0, writes.get());
        assertFalse(Files.exists(dir.resolve("old.json")));
    }

    @Test
    void aWriteQueuedForTheOldFileDoesNotTouchTheNewOne(@TempDir Path dir) throws Exception {
        ContainerCacheWriter w = new ContainerCacheWriter(100);
        w.bind(dir.resolve("old.json"), () -> one(1));
        w.markDirty();
        w.bind(dir.resolve("new.json"), () -> one(2));
        Thread.sleep(400);
        assertFalse(Files.exists(dir.resolve("old.json")));
        assertFalse(Files.exists(dir.resolve("new.json")), "rebinding does not by itself write");
        w.unbind();
    }

    @Test
    void aSnapshotTakenWhileTheCacheIsClearedIsDropped(@TempDir Path dir) throws Exception {
        ContainerCacheWriter w = new ContainerCacheWriter(10);
        java.util.concurrent.CountDownLatch inSnapshot = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        w.bind(dir.resolve("a.json"), () -> {
            inSnapshot.countDown();
            try {
                release.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return one(1);
        });
        w.markDirty();
        assertTrue(inSnapshot.await(5, java.util.concurrent.TimeUnit.SECONDS));
        w.unbind();
        release.countDown();
        Thread.sleep(300);
        assertFalse(Files.exists(dir.resolve("a.json")));
    }

    @Test
    void aNullSnapshotSkipsTheWrite(@TempDir Path dir) {
        ContainerCacheWriter w = new ContainerCacheWriter(10);
        w.bind(dir.resolve("a.json"), () -> null);
        w.markDirty();
        w.flush();
        assertFalse(Files.exists(dir.resolve("a.json")));
        w.unbind();
    }

    @Test
    void unboundWriterIgnoresEverything(@TempDir Path dir) {
        ContainerCacheWriter w = new ContainerCacheWriter(10);
        w.markDirty();
        w.flush();
        assertEquals(0, dir.toFile().list().length);
    }

    @Test
    void writeLeavesNoTmpFileBehind(@TempDir Path dir) throws IOException {
        ContainerCacheWriter w = new ContainerCacheWriter(10);
        w.bind(dir.resolve("sub").resolve("a.json"), () -> one(1));
        w.markDirty();
        w.flush();
        try (var files = Files.list(dir.resolve("sub"))) {
            assertEquals(List.of("a.json"), files.map(p -> p.getFileName().toString()).toList());
        }
        w.unbind();
    }
}
