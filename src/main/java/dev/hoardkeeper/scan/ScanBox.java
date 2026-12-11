package dev.hoardkeeper.scan;

/**
 * An inclusive box of block coordinates that limits a scan, for an add-on that asks for exactly
 * one place (a construction site) instead of "around me". See {@link dev.hoardkeeper.api.HoardScan}.
 *
 * <p>Unlike {@link ScanArea}, height counts: a chest 40 blocks above the box is not in it. A double
 * chest counts when either half is inside, because its contents are one inventory.
 *
 * <p>Pure, no Minecraft types.
 */
public record ScanBox(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {

    /** The box spanned by two corners in any order. */
    public static ScanBox of(int x1, int y1, int z1, int x2, int y2, int z2) {
        return new ScanBox(Math.min(x1, x2), Math.min(y1, y2), Math.min(z1, z2),
                Math.max(x1, x2), Math.max(y1, y2), Math.max(z1, z2));
    }

    /** Reads what {@link #toArray()} wrote; {@code null} for anything else. */
    public static ScanBox fromArray(int[] a) {
        if (a == null || a.length != 6) {
            return null;
        }
        return of(a[0], a[1], a[2], a[3], a[4], a[5]);
    }

    public int[] toArray() {
        return new int[]{minX, minY, minZ, maxX, maxY, maxZ};
    }

    public boolean contains(int x, int y, int z) {
        return x >= minX && x <= maxX && y >= minY && y <= maxY && z >= minZ && z <= maxZ;
    }

    /** Whether a container at {@code pos} (and {@code secondary}, the other half of a double chest) is in the box. */
    public boolean covers(int[] pos, int[] secondary) {
        return inside(pos) || inside(secondary);
    }

    private boolean inside(int[] p) {
        return p != null && p.length >= 3 && contains(p[0], p[1], p[2]);
    }

    public int minChunkX() {
        return minX >> 4;
    }

    public int maxChunkX() {
        return maxX >> 4;
    }

    public int minChunkZ() {
        return minZ >> 4;
    }

    public int maxChunkZ() {
        return maxZ >> 4;
    }

    public boolean coversChunk(int cx, int cz) {
        return cx >= minChunkX() && cx <= maxChunkX() && cz >= minChunkZ() && cz <= maxChunkZ();
    }

    /** Chunk columns the box touches: what a sweep has to see before the scan can call itself complete. */
    public int chunkCount() {
        return (maxChunkX() - minChunkX() + 1) * (maxChunkZ() - minChunkZ() + 1);
    }

    /** Chunks along the box's longer horizontal axis. */
    public int chunkSpan() {
        return Math.max(maxChunkX() - minChunkX() + 1, maxChunkZ() - minChunkZ() + 1);
    }

    /**
     * The smallest chunk square around the box's middle chunk that holds every chunk of the box.
     * The session keeps it as its {@link ScanArea}, so everything that reads an area (snapshot,
     * report, status) still has one; discovery itself goes by the box.
     */
    public ScanArea coveringArea() {
        int cx = Math.floorDiv(minChunkX() + maxChunkX(), 2);
        int cz = Math.floorDiv(minChunkZ() + maxChunkZ(), 2);
        int r = Math.max(Math.max(maxChunkX() - cx, cx - minChunkX()), Math.max(maxChunkZ() - cz, cz - minChunkZ()));
        return ScanArea.ofChunks(cx * 16 + 8, cz * 16 + 8, r);
    }

    /** "box 4x3x2 at -1 60 5": size along x, y, z, then the low corner. */
    public String describe() {
        return "box " + (maxX - minX + 1) + "x" + (maxY - minY + 1) + "x" + (maxZ - minZ + 1)
                + " at " + minX + " " + minY + " " + minZ;
    }
}
