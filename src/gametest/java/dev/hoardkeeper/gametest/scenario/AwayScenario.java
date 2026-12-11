package dev.hoardkeeper.gametest.scenario;

import dev.hoardkeeper.api.HoardContainer;
import dev.hoardkeeper.api.HoardQuery;
import dev.hoardkeeper.gametest.Fixtures;
import dev.hoardkeeper.gametest.Harness;
import dev.hoardkeeper.gametest.Scenario;
import dev.hoardkeeper.query.ContainerStore;
import dev.hoardkeeper.query.LiveContainers;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

import java.util.List;

/**
 * The container cache keeps what the player walked away from. A chest is opened, the player goes
 * 4000 blocks off until its chunk leaves the client, and a consumer (Mortar's construction site)
 * asks for the containers in the old area. The answer must not forget the chest: an unloaded chunk
 * reads as air, and the client's {@code hasChunk} says yes for it. A chest broken while away still
 * drops out once its chunk is back.
 */
public final class AwayScenario implements Scenario {
    private static final String OW = "minecraft:overworld";
    private static final BlockPos BROKEN = new BlockPos(-3, -60, 2);

    @Override
    public String name() {
        return "away";
    }

    @Override
    public void run(Harness h) throws Exception {
        h.openServer();
        h.setConfig(c -> c.passiveObserve = true);
        openAndWait(h, Fixtures.NEAREST_CHEST);
        openAndWait(h, BROKEN);
        HoardContainer before = find(h.onClient(mc -> HoardQuery.containersNear(OW, Fixtures.NEAREST_CHEST, 16)),
                Fixtures.NEAREST_CHEST);
        h.check("the chest is cached", before != null, "missing");
        BoundingBox box = new BoundingBox(-16, -64, -16, 16, -50, 16);
        int inHere = h.onClient(mc -> HoardQuery.containersIn(OW, box).size());
        h.check("both opened chests are in the box", inHere >= 2, inHere);

        h.teleport(Fixtures.FAR);
        h.waitFor("the chest's chunk left the client", mc -> mc.level.getChunkSource().getChunk(
                Fixtures.NEAREST_CHEST.getX() >> 4, Fixtures.NEAREST_CHEST.getZ() >> 4, ChunkStatus.FULL, false) == null,
                20 * Harness.SECOND);
        h.serverCommand("setblock " + BROKEN.getX() + " " + BROKEN.getY() + " " + BROKEN.getZ() + " minecraft:air");
        int inFar = h.onClient(mc -> HoardQuery.containersIn(OW, box).size());
        int nearFar = h.onClient(mc -> HoardQuery.containersNear(OW, Fixtures.NEAREST_CHEST, 16).size());
        h.checkEquals("containersIn from far away answers from the cache", inHere, inFar);
        h.check("containersNear from far away answers from the cache", nearFar >= 2, nearFar);
        h.check("the cache still holds the chest after the far queries",
                h.onClient(mc -> stored(Fixtures.NEAREST_CHEST)), "forgotten");

        h.teleport(Harness.ORIGIN);
        HoardContainer back = find(h.onClient(mc -> HoardQuery.containersNear(OW, Fixtures.NEAREST_CHEST, 16)),
                Fixtures.NEAREST_CHEST);
        h.check("the chest is still cached after the return, without opening it", back != null, "missing");
        if (back != null && before != null) {
            h.checkEquals("same counts after the return", before.items(), back.items());
            h.checkEquals("same last-seen time after the return", before.scannedAtMillis(), back.scannedAtMillis());
        }
        h.waitFor("the chest broken while away drops out once its chunk is back", mc ->
                find(HoardQuery.containersIn(OW, box), BROKEN) == null, 10 * Harness.SECOND);
    }

    private static boolean stored(BlockPos pos) {
        for (ContainerStore.Stored s : LiveContainers.get().store().snapshot()) {
            if (s.entry().x() == pos.getX() && s.entry().y() == pos.getY() && s.entry().z() == pos.getZ()) {
                return true;
            }
        }
        return false;
    }

    private static void openAndWait(Harness h, BlockPos pos) {
        h.rightClick(pos);
        h.ctx().waitForScreen(AbstractContainerScreen.class);
        h.waitFor("cached while open", mc -> find(HoardQuery.containersNear(OW, pos, 1), pos) != null,
                5 * Harness.SECOND);
        h.closeScreen();
    }

    private static HoardContainer find(List<HoardContainer> list, BlockPos pos) {
        for (HoardContainer c : list) {
            if (c.pos().equals(pos)) {
                return c;
            }
        }
        return null;
    }
}
