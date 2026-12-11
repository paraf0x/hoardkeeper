package dev.hoardkeeper.query;

import dev.hoardkeeper.model.ScannedContainer;
import dev.hoardkeeper.model.ScannedItem;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ContainerStoreTest {

    private static final String OW = "minecraft:overworld";

    private static ScannedItem item(String id, int count, ScannedItem... inside) {
        ScannedItem it = new ScannedItem();
        it.id = id;
        it.count = count;
        if (inside.length > 0) {
            it.contents = List.of(inside);
        }
        return it;
    }

    private static ScannedContainer row(int x, int y, int z, String kind, String at, ScannedItem... items) {
        ScannedContainer c = new ScannedContainer();
        c.pos = new int[]{x, y, z};
        c.kind = kind;
        c.scannedAt = at;
        c.items = new ArrayList<>(List.of(items));
        return c;
    }

    @Test
    void nearReturnsOnlyContainersInsideTheSphereNearestFirst() {
        ContainerStore s = new ContainerStore();
        s.put(OW, row(10, 64, 0, "chest", "2026-12-08T10:00:00Z", item("minecraft:stone", 5)), 1000);
        s.put(OW, row(3, 64, 0, "barrel", "2026-12-08T10:00:00Z", item("minecraft:dirt", 1)), 1000);
        s.put(OW, row(100, 64, 0, "chest", "2026-12-08T10:00:00Z", item("minecraft:dirt", 1)), 1000);

        List<ContainerStore.Entry> near = s.near(OW, 0, 64, 0, 20);

        assertEquals(2, near.size());
        assertEquals(3, near.get(0).x());
        assertEquals(10, near.get(1).x());
    }

    @Test
    void radiusIsEuclideanNotACube() {
        ContainerStore s = new ContainerStore();
        s.put(OW, row(9, 64, 9, "chest", null, item("minecraft:stone", 1)), 1);
        assertEquals(0, s.near(OW, 0, 64, 0, 12).size());   // distance 12.73
        assertEquals(1, s.near(OW, 0, 64, 0, 13).size());
    }

    @Test
    void otherDimensionsAreSeparate() {
        ContainerStore s = new ContainerStore();
        s.put("minecraft:the_nether", row(1, 64, 1, "chest", null, item("minecraft:stone", 1)), 1);
        assertTrue(s.near(OW, 0, 64, 0, 50).isEmpty());
        assertEquals(1, s.near("minecraft:the_nether", 0, 64, 0, 50).size());
    }

    @Test
    void countsFlattenNestedShulkerContents() {
        ContainerStore s = new ContainerStore();
        s.put(OW, row(1, 64, 1, "chest", null,
                item("minecraft:shulker_box", 1, item("minecraft:stone_bricks", 64), item("minecraft:stone_bricks", 30)),
                item("minecraft:stone_bricks", 6)), 1);
        Map<String, Long> items = s.near(OW, 0, 64, 0, 10).get(0).items();
        assertEquals(100L, items.get("minecraft:stone_bricks"));
        assertEquals(1L, items.get("minecraft:shulker_box"));
    }

    @Test
    void newerWriteReplacesOlderAndTakenItemsDisappear() {
        ContainerStore s = new ContainerStore();
        s.put(OW, row(1, 64, 1, "shulker_box", null, item("minecraft:stone", 64), item("minecraft:dirt", 8)), 1000);
        s.put(OW, row(1, 64, 1, "shulker_box", null, item("minecraft:dirt", 8)), 2000);
        ContainerStore.Entry e = s.near(OW, 0, 64, 0, 10).get(0);
        assertNull(e.items().get("minecraft:stone"));
        assertEquals(2000, e.scannedAtMillis());
    }

    @Test
    void seedNeverOverwritesNewerLiveData() {
        ContainerStore s = new ContainerStore();
        s.put(OW, row(1, 64, 1, "chest", null, item("minecraft:dirt", 1)), java.time.Instant.parse("2026-12-08T11:00:00Z").toEpochMilli());
        s.putIfNewer(OW, row(1, 64, 1, "chest", "2026-12-08T10:00:00Z", item("minecraft:stone", 9)));
        assertEquals(Map.of("minecraft:dirt", 1L), s.near(OW, 0, 64, 0, 10).get(0).items());
    }

    @Test
    void seedFillsAnEmptySlotAndReadsTheRowTimestamp() {
        ContainerStore s = new ContainerStore();
        s.putIfNewer(OW, row(1, 64, 1, "chest", "2026-12-08T10:00:00Z", item("minecraft:stone", 9)));
        assertEquals(java.time.Instant.parse("2026-12-08T10:00:00Z").toEpochMilli(),
                s.near(OW, 0, 64, 0, 10).get(0).scannedAtMillis());
    }

    @Test
    void doubleChestIsOneEntryFromEitherHalf() {
        ContainerStore s = new ContainerStore();
        ScannedContainer c = row(1, 64, 1, "chest_double", null, item("minecraft:dirt", 3));
        c.secondaryPos = new int[]{2, 64, 1};
        s.put(OW, c, 1);
        assertEquals(1, s.near(OW, 0, 64, 0, 10).size());
        s.remove(OW, 2, 64, 1);
        assertTrue(s.near(OW, 0, 64, 0, 10).isEmpty());
    }

    @Test
    void rowsWithoutPositionAreIgnored() {
        ContainerStore s = new ContainerStore();
        ScannedContainer c = row(1, 64, 1, "chest", null);
        c.pos = null;
        s.put(OW, c, 1);
        assertTrue(s.near(OW, 0, 64, 0, 100).isEmpty());
    }

    @Test
    void validatorDropsEntriesWhoseBlockIsGone() {
        ContainerStore s = new ContainerStore();
        s.put(OW, row(1, 64, 1, "chest", null, item("minecraft:dirt", 3)), 1);
        s.put(OW, row(2, 64, 2, "chest", null, item("minecraft:dirt", 3)), 1);
        // chunk at x=1 is loaded and empty; x=2 is not loaded
        List<ContainerStore.Entry> kept = s.nearValidated(OW, 0, 64, 0, 10,
                (x, y, z) -> x == 1 ? ContainerStore.Block.GONE : ContainerStore.Block.UNKNOWN);
        assertEquals(1, kept.size());
        assertEquals(2, kept.get(0).x());
        // the dropped entry stays dropped
        assertEquals(1, s.near(OW, 0, 64, 0, 10).size());
    }

    @Test
    void clearForgetsEverything() {
        ContainerStore s = new ContainerStore();
        s.put(OW, row(1, 64, 1, "chest", null, item("minecraft:dirt", 3)), 1);
        s.clear();
        assertTrue(s.near(OW, 0, 64, 0, 10).isEmpty());
    }

    @Test
    void returnedItemMapsCannotBeChanged() {
        ContainerStore s = new ContainerStore();
        s.put(OW, row(1, 64, 1, "chest", null, item("minecraft:dirt", 3)), 1);
        Map<String, Long> m = s.near(OW, 0, 64, 0, 10).get(0).items();
        assertThrows(UnsupportedOperationException.class, () -> m.put("x", 1L));
    }

    @Test
    void inReturnsContainersInsideTheBoxOnly() {
        ContainerStore s = new ContainerStore();
        s.put(OW, row(1, 64, 1, "chest", null, item("minecraft:dirt", 1)), 1);
        s.put(OW, row(5, 64, 5, "chest", null, item("minecraft:dirt", 1)), 1);
        s.put(OW, row(9, 64, 9, "chest", null, item("minecraft:dirt", 1)), 1);
        List<ContainerStore.Entry> hit = s.in(OW, 1, 60, 1, 5, 70, 5, null);
        assertEquals(List.of(1, 5), hit.stream().map(ContainerStore.Entry::x).toList());
    }

    @Test
    void listenersHearNewChangedAndRemovedButNotIdenticalWrites() {
        ContainerStore s = new ContainerStore();
        List<String> log = new ArrayList<>();
        s.addListener((dim, e, removed) -> log.add((removed ? "removed " : "changed ") + e.x()));
        s.put(OW, row(1, 64, 1, "chest", null, item("minecraft:dirt", 1)), 1);
        s.put(OW, row(1, 64, 1, "chest", null, item("minecraft:dirt", 1)), 2);   // same contents
        s.put(OW, row(1, 64, 1, "chest", null, item("minecraft:dirt", 2)), 3);
        s.remove(OW, 1, 64, 1);
        s.remove(OW, 1, 64, 1);
        assertEquals(List.of("changed 1", "changed 1", "removed 1"), log);
    }

    @Test
    void validatorRemovalFiresRemoved() {
        ContainerStore s = new ContainerStore();
        List<Boolean> log = new ArrayList<>();
        s.put(OW, row(1, 64, 1, "chest", null, item("minecraft:dirt", 1)), 1);
        s.addListener((dim, e, removed) -> log.add(removed));
        s.nearValidated(OW, 0, 64, 0, 10, (x, y, z) -> ContainerStore.Block.GONE);
        assertEquals(List.of(true), log);
    }

    @Test
    void aBrokenListenerDoesNotStopTheStore() {
        ContainerStore s = new ContainerStore();
        s.addListener((dim, e, removed) -> { throw new IllegalStateException("x"); });
        s.put(OW, row(1, 64, 1, "chest", null, item("minecraft:dirt", 1)), 1);
        assertEquals(1, s.near(OW, 0, 64, 0, 10).size());
    }

    @Test
    void onlyAChunkTheClientHoldsCanSayAContainerIsGone() {
        // A chunk the client does not hold reads as air; that must never forget a container.
        assertEquals(ContainerStore.Block.UNKNOWN, ContainerStore.verdict(false, false));
        assertEquals(ContainerStore.Block.UNKNOWN, ContainerStore.verdict(false, true));
        assertEquals(ContainerStore.Block.GONE, ContainerStore.verdict(true, false));
        assertEquals(ContainerStore.Block.CONTAINER, ContainerStore.verdict(true, true));
    }

    @Test
    void inKeepsEntriesWhoseChunkIsNotHeld() {
        ContainerStore s = new ContainerStore();
        s.put(OW, row(124, -60, 5, "chest", null, item("minecraft:oak_planks", 100)), 1);
        // The player is 3000 blocks away: the chunk is gone from the client, the block reads as air.
        ContainerStore.BlockCheck away = (x, y, z) -> ContainerStore.verdict(false, false);
        assertEquals(1, s.in(OW, 112, -64, 0, 130, -50, 20, away).size());
        assertEquals(1, s.nearValidated(OW, 124, -60, 5, 16, away).size());
        assertEquals(1, s.snapshot().size());
    }

    @Test
    void inFindsADoubleChestByEitherHalf() {
        // A box scan reads a double chest whose east half is in the box; the box's stock must then
        // count it too, or the scan reads a chest nobody's query ever sees.
        ContainerStore s = new ContainerStore();
        ScannedContainer pair = row(1, 60, 0, "double_chest", null, item("minecraft:stone", 9));
        pair.secondaryPos = new int[]{2, 60, 0};
        s.put(OW, pair, 1);

        List<ContainerStore.Entry> hit = s.in(OW, 2, 59, -2, 3, 61, 2, null);
        assertEquals(1, hit.size());
        assertEquals(1, hit.get(0).x());
        assertEquals(0, s.in(OW, 3, 59, -2, 4, 61, 2, null).size());
    }
}
