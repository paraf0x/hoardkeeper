package dev.hoardkeeper.gametest.scenario;

import dev.hoardkeeper.api.HoardContainer;
import dev.hoardkeeper.api.HoardQuery;
import dev.hoardkeeper.gametest.Fixtures;
import dev.hoardkeeper.gametest.Harness;
import dev.hoardkeeper.gametest.Scenario;
import dev.hoardkeeper.query.LiveContainers;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.core.BlockPos;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

/**
 * The container cache survives a relog. Two chests are opened by hand, the connection is dropped,
 * and after the rejoin {@code HoardQuery} answers with the same counts and times without either
 * being opened again. A third chest is broken while away and drops out once its chunk is checked.
 */
public final class PersistScenario implements Scenario {
    private static final String OW = "minecraft:overworld";
    private static final BlockPos GONE_CHEST = new BlockPos(-3, -60, 2);

    @Override
    public String name() {
        return "persist";
    }

    @Override
    public void run(Harness h) throws Exception {
        h.openServer();
        h.setConfig(c -> {
            c.passiveObserve = true;
            c.persistContainerCache = true;
        });

        openAndWait(h, Fixtures.NEAREST_CHEST);
        openAndWait(h, GONE_CHEST);
        List<HoardContainer> before = near(h);
        h.checkEquals("two chests cached before the relog", 2, before.size());
        HoardContainer chest = find(before, Fixtures.NEAREST_CHEST);
        h.check("the opened chest holds diamonds", chest != null && chest.items().containsKey("minecraft:diamond"),
                chest);

        h.disconnect();
        Path dir = FabricLoader.getInstance().getGameDir().resolve("hoardkeeper");
        Path file = findCacheFile(dir);
        h.check("a container cache file was written on disconnect", file != null, dir);
        h.check("memory is empty while disconnected", h.onClient(mc -> LiveContainers.get().store().snapshot().isEmpty()),
                "snapshot");

        // One chest goes while the player is away; the file still lists it.
        h.serverCommand("setblock " + GONE_CHEST.getX() + " " + GONE_CHEST.getY() + " " + GONE_CHEST.getZ()
                + " minecraft:air");
        h.reconnect();

        h.waitFor("restored from disk before any container is opened", mc -> mc.level != null
                && !HoardQuery.containersNear(OW, Fixtures.NEAREST_CHEST, 16).isEmpty(), 10 * Harness.SECOND);
        List<HoardContainer> after = near(h);
        HoardContainer again = find(after, Fixtures.NEAREST_CHEST);
        h.check("the chest is back after the rejoin", again != null, after);
        if (again != null && chest != null) {
            h.checkEquals("same counts after the rejoin", chest.items(), again.items());
            h.checkEquals("same last-seen time after the rejoin", chest.scannedAtMillis(), again.scannedAtMillis());
            h.checkEquals("same kind after the rejoin", chest.kind(), again.kind());
        }
        h.waitFor("the broken chest drops out once its chunk is checked", mc ->
                find(HoardQuery.containersNear(OW, Fixtures.NEAREST_CHEST, 16), GONE_CHEST) == null,
                10 * Harness.SECOND);
        h.number("restoredContainers", near(h).size());
    }

    private static void openAndWait(Harness h, BlockPos pos) {
        h.rightClick(pos);
        h.ctx().waitForScreen(AbstractContainerScreen.class);
        // The query cache follows the open screen every 5 ticks after a 10 tick settle.
        h.waitFor("cached while open", mc -> find(HoardQuery.containersNear(OW, pos, 1), pos) != null,
                5 * Harness.SECOND);
        h.closeScreen();
    }

    private static List<HoardContainer> near(Harness h) {
        return h.onClient(mc -> HoardQuery.containersNear(OW, Fixtures.NEAREST_CHEST, 16));
    }

    private static HoardContainer find(List<HoardContainer> list, BlockPos pos) {
        for (HoardContainer c : list) {
            if (c.pos().equals(pos)) {
                return c;
            }
        }
        return null;
    }

    private static Path findCacheFile(Path dir) {
        if (!Files.isDirectory(dir)) {
            return null;
        }
        try (Stream<Path> s = Files.walk(dir)) {
            return s.filter(p -> p.getParent() != null && p.getParent().getFileName().toString().equals("containers")
                    && p.toString().endsWith(".json")).findFirst().orElse(null);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
