package dev.vexelray.gui.core.layout;

import java.util.concurrent.atomic.AtomicLongArray;

/**
 * The process's layout work since it started, for every tree it lays out: what {@code LoopCounters.layout()} reads,
 * and so what {@code meter} reports (docs/plans/incremental-layout.md §S6).
 *
 * <p><b>Always on, and never reset</b>, like the loop's own counters: a reader takes a reading, takes another later,
 * and subtracts ({@link LayoutCount#minus}). A pass counts into plain fields of its own and adds them here once, when
 * it ends, so the cost is six atomic adds per pass and nothing per node.
 */
public final class LayoutCounters {

    private static final AtomicLongArray TOTAL = new AtomicLongArray(6);

    private LayoutCounters() {
    }

    /** Add what one pass, or one shift, did. Any thread; in practice each tree's GUI thread. */
    public static void add(LayoutCount c) {
        TOTAL.addAndGet(0, c.passes());
        TOTAL.addAndGet(1, c.laidOut());
        TOTAL.addAndGet(2, c.measured());
        TOTAL.addAndGet(3, c.measureHits());
        TOTAL.addAndGet(4, c.textHits());
        TOTAL.addAndGet(5, c.shifted());
    }

    /** Everything done so far. Each field is read on its own, so a reading is consistent to within one pass. */
    public static LayoutCount total() {
        return new LayoutCount(TOTAL.get(0), TOTAL.get(1), TOTAL.get(2), TOTAL.get(3), TOTAL.get(4), TOTAL.get(5));
    }
}
