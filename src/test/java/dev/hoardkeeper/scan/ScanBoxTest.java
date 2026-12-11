package dev.hoardkeeper.scan;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScanBoxTest {

    @Test
    void ofSortsCorners() {
        ScanBox box = ScanBox.of(5, 70, -3, -2, 60, 9);
        assertEquals(new ScanBox(-2, 60, -3, 5, 70, 9), box);
    }

    @Test
    void containsIsInclusiveOnEveryFace() {
        ScanBox box = new ScanBox(0, 60, 0, 3, 62, 3);
        assertTrue(box.contains(0, 60, 0));
        assertTrue(box.contains(3, 62, 3));
        assertFalse(box.contains(-1, 60, 0));
        assertFalse(box.contains(4, 60, 0));
        assertFalse(box.contains(0, 59, 0));
        assertFalse(box.contains(0, 63, 0));
        assertFalse(box.contains(0, 60, 4));
    }

    @Test
    void heightCountsUnlikeAnAreaScan() {
        ScanBox box = new ScanBox(0, 60, 0, 3, 62, 3);
        assertFalse(box.contains(1, 100, 1), "a chest above the box is not in it");
    }

    @Test
    void aDoubleChestCountsWhenEitherHalfIsInside() {
        ScanBox box = new ScanBox(0, 60, 0, 3, 62, 3);
        assertTrue(box.covers(new int[]{3, 60, 0}, new int[]{4, 60, 0}));
        assertTrue(box.covers(new int[]{4, 60, 0}, new int[]{3, 60, 0}));
        assertFalse(box.covers(new int[]{4, 60, 0}, new int[]{5, 60, 0}));
        assertTrue(box.covers(new int[]{1, 61, 1}, null));
        assertFalse(box.covers(new int[]{9, 61, 1}, null));
        assertFalse(box.covers(null, null));
    }

    @Test
    void chunksFloorForNegativeCoordinates() {
        ScanBox box = new ScanBox(-17, 0, -1, 16, 10, 15);
        assertEquals(-2, box.minChunkX());
        assertEquals(1, box.maxChunkX());
        assertEquals(-1, box.minChunkZ());
        assertEquals(0, box.maxChunkZ());
        assertEquals(4 * 2, box.chunkCount());
        assertTrue(box.coversChunk(-2, -1));
        assertTrue(box.coversChunk(1, 0));
        assertFalse(box.coversChunk(2, 0));
        assertFalse(box.coversChunk(0, 1));
    }

    @Test
    void coveringAreaContainsEveryChunkOfTheBox() {
        ScanBox[] boxes = {
                new ScanBox(0, 0, 0, 0, 0, 0),
                new ScanBox(-40, 0, 7, 90, 5, 20),
                new ScanBox(-1000, -64, -1000, -900, 300, -700),
                new ScanBox(15, 0, 15, 16, 0, 16)};
        for (ScanBox box : boxes) {
            ScanArea area = box.coveringArea();
            assertEquals(ScanArea.Mode.CHUNKS, area.mode());
            for (int cx = box.minChunkX(); cx <= box.maxChunkX(); cx++) {
                for (int cz = box.minChunkZ(); cz <= box.maxChunkZ(); cz++) {
                    assertTrue(area.coversChunk(cx, cz), box + " chunk " + cx + "," + cz);
                }
            }
        }
    }

    @Test
    void spanInChunksIsTheLongerAxis() {
        assertEquals(1, new ScanBox(0, 0, 0, 15, 0, 15).chunkSpan());
        assertEquals(3, new ScanBox(0, 0, 0, 40, 0, 5).chunkSpan());
        assertEquals(4, new ScanBox(-1, 0, 0, 5, 0, 50).chunkSpan());
    }

    @Test
    void roundTripsThroughAnArray() {
        ScanBox box = new ScanBox(-5, -60, 2, 7, -50, 9);
        assertArrayEquals(new int[]{-5, -60, 2, 7, -50, 9}, box.toArray());
        assertEquals(box, ScanBox.fromArray(box.toArray()));
        assertNull(ScanBox.fromArray(null));
        assertNull(ScanBox.fromArray(new int[]{1, 2, 3}));
    }

    @Test
    void describeNamesSizeAndCorner() {
        assertEquals("box 4x3x2 at -1 60 5", new ScanBox(-1, 60, 5, 2, 62, 6).describe());
    }
}
