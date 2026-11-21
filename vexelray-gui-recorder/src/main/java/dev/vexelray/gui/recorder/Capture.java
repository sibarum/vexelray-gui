package dev.vexelray.gui.recorder;

import sibarum.probe.Lane;
import sibarum.probe.Probe;

import java.util.function.Supplier;

/**
 * The last stretch of time, frozen (docs/plans/export.md, *Capture*): the ring's rows from the mark less the reach up
 * to the mark, copied into a recorder of their own that nothing laps, and the tree as it was at that moment. Every
 * query answers on {@link #rows()} as it would have on the ring, and the export is computed from it alone.
 *
 * @param number    which capture of this process this is, from 1: a second capture replaces the first
 * @param rows      the frozen span
 * @param reachNs   how far back it was asked to reach
 * @param markNs    when the {@code capture} mark was written, on the probe's clock: the span's end
 * @param cutNs     how much of the reach the ring had already lost, so the span starts later than asked; 0 when none
 * @param note      what the capture was asked for with ({@code chord}, an agent's words)
 * @param window    the window whose tree was taken
 * @param tree      that window's {@code tree}, at the mark
 * @param wallNanos when it was taken, on the wall clock (nanoseconds since the epoch)
 */
public record Capture(long number, Recorder rows, long reachNs, long markNs, long cutNs, String note, String window,
                      String tree, long wallNanos) {

    /** How far back a capture reaches unless asked otherwise: export.md's debug setting, 30 s. */
    public static final long DEFAULT_REACH_MS = 30_000;

    /**
     * Take a capture, in export.md's order: write the {@code capture} mark (the span's end), freeze the span out of
     * {@code ring}, then take the tree. Any thread; copying the span is column copies and takes a few milliseconds per
     * hundred thousand rows.
     *
     * @param tree the tree of the window to keep, as {@code tree} prints it, and that window's name
     */
    public static Capture take(long number, Recorder ring, long reachMs, String note,
                               Supplier<java.util.Map.Entry<String, String>> tree) {
        long reach = Math.max(1, reachMs) * 1_000_000L;
        Probe.mark(Lane.APP, "capture", "#" + number + " reach_ms=" + reachMs + " " + note);
        long markNs = System.nanoTime() - Probe.originNanos();
        long to = ring.published();
        // Once the ring has wrapped, rows older than its oldest are gone: say how much of the reach went with them.
        long cut = 0;
        if (ring.oldest() > 0) {
            Rows oldest = ring.read(ring.oldest(), new Rows(1));
            cut = oldest.size() == 0 ? 0 : Math.max(0, oldest.monoNanos(0) - (markNs - reach));
        }
        Recorder frozen = ring.freeze(markNs - reach, to);
        java.util.Map.Entry<String, String> t = tree.get();
        return new Capture(number, frozen, reach, markNs, cut, note, t.getKey(), t.getValue(),
                java.time.Instant.now().toEpochMilli() * 1_000_000L);
    }
}
