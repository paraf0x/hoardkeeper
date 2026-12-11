package dev.hoardkeeper.scan;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class BoxScanRulesTest {

    private static final ScanBox SMALL = new ScanBox(0, 60, 0, 20, 70, 20);

    @Test
    void startsWhenEverythingHolds() {
        assertEquals(BoxScanRules.Start.STARTED, BoxScanRules.check(true, true, true, false, SMALL));
    }

    @Test
    void refusalsInTheOrderAPlayerCanFixThem() {
        assertEquals(BoxScanRules.Start.NO_WORLD, BoxScanRules.check(false, false, false, true, null));
        assertEquals(BoxScanRules.Start.OTHER_DIMENSION, BoxScanRules.check(true, false, false, true, SMALL));
        assertEquals(BoxScanRules.Start.NOT_ALLOWED, BoxScanRules.check(true, true, false, true, SMALL));
        assertEquals(BoxScanRules.Start.BUSY, BoxScanRules.check(true, true, true, true, SMALL));
        assertEquals(BoxScanRules.Start.NO_BOX, BoxScanRules.check(true, true, true, false, null));
    }

    @Test
    void aBoxWiderThanTheLimitIsRefused() {
        int edge = BoxScanRules.MAX_CHUNK_SPAN * 16;
        assertEquals(BoxScanRules.Start.STARTED,
                BoxScanRules.check(true, true, true, false, new ScanBox(0, 0, 0, edge - 1, 0, 0)));
        assertEquals(BoxScanRules.Start.TOO_LARGE,
                BoxScanRules.check(true, true, true, false, new ScanBox(0, 0, 0, edge, 0, 0)));
        assertEquals(BoxScanRules.Start.TOO_LARGE,
                BoxScanRules.check(true, true, true, false, new ScanBox(0, 0, 0, 0, 0, edge)));
    }

    @Test
    void stopReasonsMapToHowTheScanEnded() {
        assertEquals(BoxScanRules.End.COMPLETE, BoxScanRules.endOf("complete"));
        assertEquals(BoxScanRules.End.QUIET, BoxScanRules.endOf("auto-finish"));
        assertEquals(BoxScanRules.End.STOPPED, BoxScanRules.endOf("command"));
        assertEquals(BoxScanRules.End.STOPPED, BoxScanRules.endOf("addon"));
        assertEquals(BoxScanRules.End.STOPPED, BoxScanRules.endOf(null));
    }

    @Test
    void countsSplitReadFailedAndPending() {
        ContainerCandidate read = candidate(ContainerStatus.SCANNED);
        ContainerCandidate failed = candidate(ContainerStatus.FAILED);
        ContainerCandidate pending = candidate(ContainerStatus.PENDING);
        BoxScanRules.Counts c = BoxScanRules.count(List.of(read, read, failed, pending, pending, pending));
        assertEquals(new BoxScanRules.Counts(2, 1, 3, 6), c);
        assertEquals(new BoxScanRules.Counts(0, 0, 0, 0), BoxScanRules.count(List.of()));
    }

    private static ContainerCandidate candidate(ContainerStatus status) {
        ContainerCandidate c = new ContainerCandidate(new int[]{1, 60, 1}, null, ContainerKind.CHEST);
        c.status = status;
        return c;
    }
}
