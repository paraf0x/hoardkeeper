package dev.hoardkeeper.scan;

import java.util.List;

/**
 * The rules of a box scan that need no game: may one start, how did it end, how far is it.
 * {@link ScanController} owns the state; {@link dev.hoardkeeper.api.HoardScan} hands the answers on.
 */
public final class BoxScanRules {

    /**
     * Widest box, in chunks along x or z. 32 chunks is 512 blocks, past any render distance a
     * player walks a site at; a larger box can never finish as complete and only waits out the
     * quiet countdown.
     */
    public static final int MAX_CHUNK_SPAN = 32;

    /** Why a box scan did or did not start. */
    public enum Start { STARTED, NO_WORLD, OTHER_DIMENSION, NOT_ALLOWED, BUSY, NO_BOX, TOO_LARGE }

    /** How a box scan ended. */
    public enum End {
        /** Every container found was resolved and every chunk of the box was loaded. */
        COMPLETE,
        /** Nothing was read for {@code autoFinishSeconds}; containers out of reach stay pending. */
        QUIET,
        /** Stopped by the add-on or by {@code /hoard stop}. */
        STOPPED,
        /** Disconnect, realm change, or another scan replaced it. */
        INTERRUPTED
    }

    /** {@code total} is every container the scan found in the box. */
    public record Counts(int read, int failed, int pending, int total) {
    }

    private BoxScanRules() {
    }

    /**
     * @param world         a player and a level exist
     * @param sameDimension the box's dimension is the one the player is in
     * @param mayAct        the scanner may open containers here ({@link ScanController#mayActHere})
     * @param busy          a scan is running already; a box scan never replaces the player's own
     */
    public static Start check(boolean world, boolean sameDimension, boolean mayAct, boolean busy, ScanBox box) {
        if (!world) {
            return Start.NO_WORLD;
        }
        if (!sameDimension) {
            return Start.OTHER_DIMENSION;
        }
        if (!mayAct) {
            return Start.NOT_ALLOWED;
        }
        if (busy) {
            return Start.BUSY;
        }
        if (box == null) {
            return Start.NO_BOX;
        }
        if (box.maxChunkX() - box.minChunkX() + 1 > MAX_CHUNK_SPAN
                || box.maxChunkZ() - box.minChunkZ() + 1 > MAX_CHUNK_SPAN) {
            return Start.TOO_LARGE;
        }
        return Start.STARTED;
    }

    /** The reason {@link ScanController#stop} was given, as an end. */
    public static End endOf(String stopReason) {
        if ("complete".equals(stopReason)) {
            return End.COMPLETE;
        }
        if ("auto-finish".equals(stopReason)) {
            return End.QUIET;
        }
        return End.STOPPED;
    }

    public static Counts count(List<ContainerCandidate> candidates) {
        int read = 0;
        int failed = 0;
        int pending = 0;
        for (ContainerCandidate c : candidates) {
            switch (c.status) {
                case SCANNED -> read++;
                case FAILED -> failed++;
                case PENDING -> pending++;
            }
        }
        return new Counts(read, failed, pending, candidates.size());
    }
}
