package dev.hoardkeeper.query;

import dev.hoardkeeper.model.ScannedContainer;
import dev.hoardkeeper.model.ScannedItem;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ContainerCacheFileTest {

    private static final String OW = "minecraft:overworld";
    private static final long DAY = 86_400_000L;
    private static final long NOW = 1_800_000_000_000L;

    private static ScannedContainer row(int x, int y, int z, String kind, int[] second, ScannedItem... items) {
        ScannedContainer c = new ScannedContainer();
        c.pos = new int[]{x, y, z};
        c.secondaryPos = second;
        c.kind = kind;
        c.items = new ArrayList<>(List.of(items));
        return c;
    }

    private static ScannedItem item(String id, int count, ScannedItem... inside) {
        ScannedItem it = new ScannedItem();
        it.id = id;
        it.count = count;
        if (inside.length > 0) {
            it.contents = List.of(inside);
        }
        return it;
    }

    private static ContainerStore.Stored stored(String dim, int x, long seenAt) {
        return new ContainerStore.Stored(dim, new ContainerStore.Entry(x, 64, 0, null, "chest",
                Map.of("minecraft:stone", 1L), seenAt));
    }

    @Test
    void roundTripKeepsPositionKindPartnerCountsAndTime() {
        ContainerStore store = new ContainerStore();
        store.put(OW, row(1, 64, 2, "chest_double", new int[]{2, 64, 2},
                item("minecraft:stone", 10)), NOW - 5);
        store.put("minecraft:the_nether", row(7, 30, 7, "shulker_box", null,
                item("minecraft:shulker_box", 1, item("minecraft:dirt", 64))), NOW - 9);

        List<ContainerStore.Stored> back = ContainerCacheFile.fromJson(ContainerCacheFile.toJson(store.snapshot()));

        assertNotNull(back);
        assertEquals(2, back.size());
        ContainerStore.Stored dbl = back.stream().filter(s -> s.dimension().equals(OW)).findFirst().orElseThrow();
        assertArrayEquals(new int[]{1, 64, 2}, new int[]{dbl.entry().x(), dbl.entry().y(), dbl.entry().z()});
        assertArrayEquals(new int[]{2, 64, 2}, dbl.entry().secondary());
        assertEquals("chest_double", dbl.entry().kind());
        assertEquals(Map.of("minecraft:stone", 10L), dbl.entry().items());
        assertEquals(NOW - 5, dbl.entry().scannedAtMillis());
        ContainerStore.Stored box = back.stream().filter(s -> s.dimension().endsWith("nether")).findFirst().orElseThrow();
        // shulker contents are counted on top of the box itself, as the cache holds them
        assertEquals(Map.of("minecraft:shulker_box", 1L, "minecraft:dirt", 64L), box.entry().items());
    }

    @Test
    void restoredDoubleChestAnswersFromBothHalvesWithOneEntry() {
        ContainerStore a = new ContainerStore();
        a.put(OW, row(1, 64, 2, "chest_double", new int[]{2, 64, 2}, item("minecraft:stone", 3)), NOW);
        ContainerStore b = new ContainerStore();
        for (ContainerStore.Stored s : ContainerCacheFile.fromJson(ContainerCacheFile.toJson(a.snapshot()))) {
            b.restore(s.dimension(), s.entry());
        }
        assertEquals(1, b.in(OW, 0, 0, 0, 5, 100, 5, null).size());
        assertEquals(1, b.snapshot().size());
    }

    @Test
    void restoreTellsNoListenerAndKeepsANewerEntry() {
        ContainerStore s = new ContainerStore();
        List<String> told = new ArrayList<>();
        s.addListener((d, e, removed) -> told.add(d));
        s.put(OW, row(1, 64, 0, "chest", null, item("minecraft:dirt", 2)), 5000);
        told.clear();

        s.restore(OW, new ContainerStore.Entry(1, 64, 0, null, "chest", Map.of("minecraft:stone", 9L), 1000));
        s.restore(OW, new ContainerStore.Entry(9, 64, 0, null, "chest", Map.of("minecraft:stone", 9L), 1000));

        assertTrue(told.isEmpty());
        assertEquals(Map.of("minecraft:dirt", 2L), s.snapshot().stream()
                .filter(x -> x.entry().x() == 1).findFirst().orElseThrow().entry().items());
        assertEquals(2, s.snapshot().size());
    }

    @Test
    void wrongVersionAndGarbageAreNotAccepted() {
        assertNull(ContainerCacheFile.fromJson("{\"version\":2,\"containers\":[]}"));
        assertNull(ContainerCacheFile.fromJson("{\"containers\":[]}"));
        assertNull(ContainerCacheFile.fromJson("not json {"));
        assertNull(ContainerCacheFile.fromJson(""));
    }

    @Test
    void invalidRecordsAreSkippedAndTheRestKept() {
        String json = "{\"version\":1,\"containers\":["
                + "{\"dimension\":\"minecraft:overworld\",\"pos\":[1,2,3],\"kind\":\"chest\",\"items\":{\"a\":4,\"b\":-1},\"seenAt\":5},"
                + "{\"dimension\":\"minecraft:overworld\",\"pos\":[1,2],\"kind\":\"chest\",\"seenAt\":5},"
                + "{\"pos\":[1,2,3],\"kind\":\"chest\",\"seenAt\":5},"
                + "{\"dimension\":\"minecraft:overworld\",\"pos\":[4,5,6],\"kind\":\"chest\",\"seenAt\":0}]}";
        List<ContainerStore.Stored> out = ContainerCacheFile.fromJson(json);
        assertNotNull(out);
        assertEquals(1, out.size());
        assertEquals(Map.of("a", 4L), out.get(0).entry().items());
    }

    @Test
    void pruneDropsOldAndUnknownTimeEntries() {
        List<ContainerStore.Stored> all = List.of(stored(OW, 1, NOW - 29 * DAY), stored(OW, 2, NOW - 31 * DAY),
                stored(OW, 3, 0));
        List<ContainerStore.Stored> kept = ContainerCacheFile.prune(all, NOW, 30 * DAY, 100);
        assertEquals(1, kept.size());
        assertEquals(1, kept.get(0).entry().x());
    }

    @Test
    void pruneCapsToTheNewestEntries() {
        List<ContainerStore.Stored> all = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            all.add(stored(OW, i, NOW - i * 1000L));
        }
        List<ContainerStore.Stored> kept = ContainerCacheFile.prune(all, NOW, 30 * DAY, 3);
        assertEquals(3, kept.size());
        assertTrue(kept.stream().allMatch(s -> s.entry().x() <= 2));
    }

    @Test
    void readOfAMissingFileIsEmptyAndLeavesNothingBehind(@TempDir Path dir) {
        assertTrue(ContainerCacheFile.read(dir.resolve("none.json"), NOW, 30 * DAY, 10).isEmpty());
        assertFalse(Files.exists(dir.resolve("none.json.bad")));
    }

    @Test
    void readPrunesWhatItLoads(@TempDir Path dir) throws IOException {
        Path f = dir.resolve("r.json");
        Files.writeString(f, ContainerCacheFile.toJson(List.of(stored(OW, 1, NOW - DAY), stored(OW, 2, NOW - 40 * DAY))));
        List<ContainerStore.Stored> out = ContainerCacheFile.read(f, NOW, 30 * DAY, 10);
        assertEquals(1, out.size());
        assertTrue(Files.exists(f));
    }

    @Test
    void corruptFileIsMovedToBadAndReadsEmpty(@TempDir Path dir) throws IOException {
        Path f = dir.resolve("r.json");
        Files.writeString(f, "{\"version\":1,\"containers\":[{");
        assertTrue(ContainerCacheFile.read(f, NOW, 30 * DAY, 10).isEmpty());
        assertFalse(Files.exists(f));
        assertEquals("{\"version\":1,\"containers\":[{", Files.readString(dir.resolve("r.json.bad")));
    }

    @Test
    void unknownVersionIsMovedToBad(@TempDir Path dir) throws IOException {
        Path f = dir.resolve("r.json");
        Files.writeString(f, "{\"version\":99,\"containers\":[]}");
        assertTrue(ContainerCacheFile.read(f, NOW, 30 * DAY, 10).isEmpty());
        assertTrue(Files.exists(dir.resolve("r.json.bad")));
    }

    @Test
    void pathFollowsTheServerDirectoryLayout() {
        assertEquals(Path.of("g", "hoardkeeper", "srv", "containers", "seed_1.json"),
                ContainerCacheFile.path(Path.of("g"), "srv", "seed_1"));
    }
}
