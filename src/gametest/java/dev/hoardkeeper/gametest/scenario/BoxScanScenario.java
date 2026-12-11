package dev.hoardkeeper.gametest.scenario;

import dev.hoardkeeper.api.HoardContainer;
import dev.hoardkeeper.api.HoardQuery;
import dev.hoardkeeper.api.HoardScan;
import dev.hoardkeeper.gametest.ChatCapture;
import dev.hoardkeeper.gametest.Fixtures;
import dev.hoardkeeper.gametest.Harness;
import dev.hoardkeeper.gametest.Scenario;
import dev.hoardkeeper.scan.ScanController;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicReference;

/**
 * {@link HoardScan}: an add-on scans one box. Only the containers inside it are opened, each lands
 * in the container cache while the scan runs, the core stays silent when asked to, and the
 * finished callback fires once with the right end.
 *
 * <p>The box is x 2..3, y -61..-59, z -2..2 over the test base. Inside: the chest at 3,2, the barrel
 * at 3,-2, and the double chest 1,0 + 2,0 through its east half. Outside: everything at x <= 1 that
 * is not that double chest, and a chest placed at 3,-55,0, above the box.
 */
public final class BoxScanScenario implements Scenario {

    private static final BoundingBox BOX = new BoundingBox(2, -61, -2, 3, -59, 2);
    private static final BlockPos ABOVE = new BlockPos(3, -55, 0);
    private static final List<BlockPos> INSIDE = List.of(
            new BlockPos(3, -60, 2), new BlockPos(3, -60, -2), new BlockPos(1, -60, 0));
    private static final List<BlockPos> OUTSIDE = List.of(
            new BlockPos(1, -60, 2), new BlockPos(1, -60, -2), new BlockPos(-1, -60, 2),
            new BlockPos(-3, -60, 0), new BlockPos(-1, -60, 0), ABOVE);

    @Override
    public String name() {
        return "box-scan";
    }

    @Override
    public void run(Harness h) throws Exception {
        h.openServer();
        h.setConfig(c -> {
            c.minTicksBetweenOpens = 4;
            c.autoFinishSeconds = 3;
        });
        h.serverCommand("setblock 3 -55 0 minecraft:chest[facing=north,type=single]");
        h.serverCommand("item replace block 3 -55 0 container.0 with minecraft:emerald 3");
        h.waitFor("the chest above the box is visible", mc -> mc.level.getBlockEntity(ABOVE) != null, 5 * Harness.SECOND);

        // Refusals first: nothing may start, nothing may run.
        h.checkEquals("another dimension is refused", HoardScan.Start.OTHER_DIMENSION,
                h.onClient(mc -> HoardScan.start("minecraft:the_nether", BOX, "test", true, null)));
        h.checkEquals("no box is refused", HoardScan.Start.NO_BOX,
                h.onClient(mc -> HoardScan.start(dimension(mc), null, "test", true, null)));
        h.checkEquals("a box 33 chunks wide is refused", HoardScan.Start.TOO_LARGE,
                h.onClient(mc -> HoardScan.start(dimension(mc), new BoundingBox(0, 0, 0, 33 * 16, 0, 0), "test", true, null)));
        h.check("nothing runs after the refusals", !h.onClient(mc -> ScanController.get().isRunning()), "running");

        long startedAt = System.currentTimeMillis();
        int chatBefore = h.onClient(mc -> ChatCapture.lines().size());
        List<HoardScan.Finished> finished = new ArrayList<>();
        HoardScan.Start started = h.onClient(mc -> HoardScan.start(dimension(mc), BOX, "test-site", true, finished::add));
        h.checkEquals("box scan starts", HoardScan.Start.STARTED, started);
        h.check("HoardScan.running while it runs", h.onClient(mc -> HoardScan.running()), "not running");
        h.checkEquals("a second start is refused while one runs", HoardScan.Start.BUSY,
                h.onClient(mc -> HoardScan.start(dimension(mc), BOX, "test-site", true, null)));
        h.check("progress() answers while it runs", h.onClient(mc -> HoardScan.progress() != null), "null");

        // Mid-scan: the first container read must already answer HoardQuery, before the scan ends.
        AtomicReference<Integer> cachedMidScan = new AtomicReference<>(-1);
        h.waitFor("one container read", mc -> {
            HoardScan.Progress p = HoardScan.progress();
            if (p != null && p.read() >= 1 && p.running()) {
                cachedMidScan.set(fresh(HoardQuery.containersIn(dimension(mc), BOX), startedAt).size());
                return true;
            }
            return p != null && !p.running();
        }, 20 * Harness.SECOND);
        h.screenshot("box-scan-running");
        h.waitForScanEnd();

        h.checkEquals("finished callback fired once", 1, h.onClient(mc -> finished.size()));
        HoardScan.Finished end = h.onClient(mc -> finished.isEmpty() ? null : finished.get(0));
        h.check("cache answered during the scan", cachedMidScan.get() >= 1, cachedMidScan.get());
        if (end != null) {
            h.checkEquals("ended complete", HoardScan.End.COMPLETE, end.end());
            h.checkEquals("purpose carried", "test-site", end.purpose());
            h.checkEquals("read", INSIDE.size(), end.read());
            h.checkEquals("failed", 0, end.failed());
            h.checkEquals("pending", 0, end.pending());
            Set<String> targets = new TreeSet<>();
            for (HoardScan.Target t : end.targets()) {
                targets.add(key(t.pos()));
                h.checkEquals("state of " + key(t.pos()), HoardScan.State.READ, t.state());
            }
            Set<String> expected = new TreeSet<>();
            for (BlockPos p : INSIDE) expected.add(key(p));
            h.checkEquals("exactly the containers inside the box were targets", expected, targets);
        }

        List<HoardContainer> inBox = h.onClient(mc -> HoardQuery.containersIn(dimension(mc), BOX));
        Set<String> freshInBox = new TreeSet<>();
        for (HoardContainer c : fresh(inBox, startedAt)) freshInBox.add(key(c.pos()));
        Set<String> expectedCached = new TreeSet<>();
        for (BlockPos p : INSIDE) expectedCached.add(key(p));
        // The double chest is cached under its west half (1,0), outside the box; containersIn
        // matches either half, so the box's query still finds it.
        h.checkEquals("every container inside is in the cache, read during this scan", expectedCached, freshInBox);

        List<String> readOutside = new ArrayList<>();
        for (BlockPos p : OUTSIDE) {
            List<HoardContainer> at = h.onClient(mc -> HoardQuery.containersIn(dimension(mc),
                    new BoundingBox(p.getX(), p.getY(), p.getZ(), p.getX(), p.getY(), p.getZ())));
            for (HoardContainer c : fresh(at, startedAt)) {
                if (c.pos().equals(p)) readOutside.add(key(p));
            }
        }
        h.checkEquals("no container outside the box was read", List.of(), readOutside);

        List<String> hoardLines = h.onClient(mc -> {
            List<String> all = ChatCapture.lines();
            return all.subList(Math.min(chatBefore, all.size()), all.size()).stream()
                    .filter(l -> l.contains("[Hoard]")).toList();
        });
        h.checkEquals("a quiet scan writes no [Hoard] chat line", List.of(), hoardLines);

        // Stop: a box whose chunks the client does not hold never completes on its own.
        List<HoardScan.Finished> stopped = new ArrayList<>();
        BoundingBox far = new BoundingBox(Fixtures.FAR_CHEST.getX(), -61, Fixtures.FAR_CHEST.getZ(),
                Fixtures.FAR_CHEST.getX() + 2, -59, Fixtures.FAR_CHEST.getZ() + 2);
        h.checkEquals("far box starts", HoardScan.Start.STARTED,
                h.onClient(mc -> HoardScan.start(dimension(mc), far, "test-site", false, stopped::add)));
        h.ctx().waitTicks(10);
        h.check("still running with the box unloaded", h.onClient(mc -> HoardScan.running()), "ended early");
        h.check("stop() stops it", h.onClient(mc -> HoardScan.stop()), "stop returned false");
        h.checkEquals("stopped callback", HoardScan.End.STOPPED,
                h.onClient(mc -> stopped.isEmpty() ? null : stopped.get(0).end()));
        h.check("not running after stop", !h.onClient(mc -> HoardScan.running()), "still running");
        h.check("stop() with nothing running answers false", !h.onClient(mc -> HoardScan.stop()), "true");
        h.awaitChatContaining("Start: box 3x3x3", 2 * Harness.SECOND);

        // An area scan the player started is not the add-on's to stop.
        h.command("hoard start 4");
        h.waitFor("area scan running", mc -> ScanController.get().isRunning(), 5 * Harness.SECOND);
        h.check("stop() leaves the player's area scan running",
                !h.onClient(mc -> HoardScan.stop()) && h.onClient(mc -> ScanController.get().isRunning()), "stopped it");
        h.check("progress() is null during an area scan", h.onClient(mc -> HoardScan.progress() == null), "not null");
        h.waitForScanEnd();
    }

    private static List<HoardContainer> fresh(List<HoardContainer> found, long since) {
        return found.stream().filter(c -> c.scannedAtMillis() >= since).toList();
    }

    private static String dimension(net.minecraft.client.Minecraft mc) {
        return mc.level.dimension().identifier().toString();
    }

    private static String key(BlockPos p) {
        return p.getX() + " " + p.getY() + " " + p.getZ();
    }
}
