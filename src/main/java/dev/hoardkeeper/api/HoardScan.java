package dev.hoardkeeper.api;

import dev.hoardkeeper.scan.BoxScanRules;
import dev.hoardkeeper.scan.ContainerCandidate;
import dev.hoardkeeper.scan.ScanBox;
import dev.hoardkeeper.scan.ScanController;
import dev.hoardkeeper.scan.ScanSession;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Lets another mod run Hoardkeeper's scanner over one box: open every chest, barrel and shulker
 * box inside it, the way {@code /hoard start} does around the player. Since Hoardkeeper 1.3.0
 * ({@link #API_VERSION} 1). Client thread only, like everything the scanner does.
 *
 * <p>It is the same scanner, not a second one: the same pace between opens, the same reach (the
 * player has to come within reach of each container, nothing is opened from afar), the same rule
 * that it acts only in singleplayer and on servers named by {@code /hoard allow}. Each container
 * read goes into the container cache at once, so {@link HoardQuery#containersIn} answers for it
 * right away. A box scan is not folded into the measured map and is never offered for resume.
 *
 * <p>A box scan never replaces a scan the player started; {@link #start} answers
 * {@link Start#BUSY} instead. The player's {@code /hoard stop} stops a box scan like any other.
 */
public final class HoardScan {

    /** Bumped only for a breaking change to this class. */
    public static final int API_VERSION = 1;

    /** What {@link #start} did. */
    public enum Start {
        /** Running now. */
        STARTED,
        /** No player or no world. */
        NO_WORLD,
        /** The box is in another dimension than the player. */
        OTHER_DIMENSION,
        /** Multiplayer server not in Hoardkeeper's {@code scanServers} ({@code /hoard allow}). */
        NOT_ALLOWED,
        /** Another scan is running. */
        BUSY,
        /** {@code box} was null. */
        NO_BOX,
        /** Wider than {@link #MAX_CHUNK_SPAN} chunks along x or z. */
        TOO_LARGE
    }

    /** How a box scan ended. */
    public enum End {
        /** Every container found was read or given up on, and every chunk of the box was loaded. */
        COMPLETE,
        /** Nothing was read for Hoardkeeper's {@code autoFinishSeconds}; what was out of reach is still pending. */
        QUIET,
        /** {@link #stop} or the player's {@code /hoard stop}. */
        STOPPED,
        /** Disconnect, a server-side world change, or the player started another scan. */
        INTERRUPTED
    }

    /** One container's state in the scan. */
    public enum State {
        /** Not read yet: out of reach so far, or waiting for a retry. */
        PENDING,
        /** Read; its contents are in the container cache. */
        READ,
        /** Given up on: refused by the server, blocked (a block on the lid), or gone. */
        FAILED
    }

    /**
     * A container the scan found in the box.
     *
     * @param secondary  the other half of a double chest, else {@code null}
     * @param failReason why it failed ({@code BLOCKED}, {@code GONE}, {@code NO_RESPONSE}, ...), else {@code null}
     */
    public record Target(BlockPos pos, BlockPos secondary, State state, String failReason) {
    }

    /**
     * Where a box scan stands. {@code total} is every container found so far; it grows while chunks
     * of the box load.
     */
    public record Progress(boolean running, String purpose, BoundingBox box, int read, int failed, int pending,
                           int total) {
    }

    /** What a box scan ended with. {@code pending} containers were never in reach. */
    public record Finished(End end, String purpose, int read, int failed, int pending, List<Target> targets) {
    }

    /** Widest box in chunks along x or z. */
    public static final int MAX_CHUNK_SPAN = BoxScanRules.MAX_CHUNK_SPAN;

    private HoardScan() {
    }

    /**
     * Starts a scan of the containers inside {@code box} (inclusive; a double chest counts when one
     * half is inside).
     *
     * @param dimension  the box's dimension, such as {@code minecraft:overworld}; must be the player's
     * @param purpose    stored with the session, opaque to Hoardkeeper ({@code "box"} when blank); use
     *                   your own word, not {@code "storage"}, which an upload add-on reads as a base scan
     * @param quiet      true when the caller shows progress and outlines itself: Hoardkeeper then
     *                   writes no chat or action bar line and draws no box or HUD panel for this scan
     * @param onFinished called once on the client thread when the scan ends, however it ends; may be null
     */
    public static Start start(String dimension, BoundingBox box, String purpose, boolean quiet,
                              Consumer<Finished> onFinished) {
        ScanBox scanBox = box == null ? null
                : ScanBox.of(box.minX(), box.minY(), box.minZ(), box.maxX(), box.maxY(), box.maxZ());
        BoxScanRules.Start verdict = ScanController.get().startBox(Minecraft.getInstance(), dimension, scanBox, purpose,
                quiet, onFinished == null ? null : (end, session) -> onFinished.accept(finished(end, session)));
        return Start.valueOf(verdict.name());
    }

    /** Stops the running box scan; {@code false} when none runs. Never stops a scan the player started. */
    public static boolean stop() {
        return ScanController.get().stopBox(Minecraft.getInstance(), "addon");
    }

    /** Whether a box scan is running. */
    public static boolean running() {
        ScanSession s = ScanController.get().session();
        return ScanController.get().isRunning() && s != null && s.box != null;
    }

    /**
     * The box scan held in memory, running or just ended, or {@code null} when the scanner holds
     * none (nothing started, the player started an area scan since, or a disconnect).
     */
    public static Progress progress() {
        ScanSession s = boxSession();
        if (s == null) {
            return null;
        }
        BoxScanRules.Counts c = BoxScanRules.count(s.candidates);
        return new Progress(ScanController.get().isRunning(), s.purpose,
                new BoundingBox(s.box.minX(), s.box.minY(), s.box.minZ(), s.box.maxX(), s.box.maxY(), s.box.maxZ()),
                c.read(), c.failed(), c.pending(), c.total());
    }

    /** Every container of the box scan held in memory with its state; empty when {@link #progress} is null. */
    public static List<Target> targets() {
        ScanSession s = boxSession();
        return s == null ? List.of() : targetsOf(s);
    }

    private static ScanSession boxSession() {
        ScanSession s = ScanController.get().session();
        return s == null || s.box == null ? null : s;
    }

    private static Finished finished(BoxScanRules.End end, ScanSession session) {
        BoxScanRules.Counts c = BoxScanRules.count(session.candidates);
        return new Finished(End.valueOf(end.name()), session.purpose, c.read(), c.failed(), c.pending(),
                targetsOf(session));
    }

    private static List<Target> targetsOf(ScanSession session) {
        List<Target> out = new ArrayList<>(session.candidates.size());
        for (ContainerCandidate c : session.candidates) {
            State state = switch (c.status) {
                case SCANNED -> State.READ;
                case FAILED -> State.FAILED;
                case PENDING -> State.PENDING;
            };
            out.add(new Target(pos(c.pos), c.secondaryPos == null ? null : pos(c.secondaryPos), state,
                    c.failReason == null ? null : c.failReason.name()));
        }
        return List.copyOf(out);
    }

    private static BlockPos pos(int[] p) {
        return new BlockPos(p[0], p[1], p[2]);
    }
}
