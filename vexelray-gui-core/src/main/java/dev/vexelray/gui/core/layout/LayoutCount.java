package dev.vexelray.gui.core.layout;

/**
 * What layout work was done: by one pass, by a frame, or by the process since it started
 * ({@link LayoutCounters#total}). The numbers behind incremental layout's cost tests and its before and after
 * (docs/plans/incremental-layout.md §S6), so what a step saves is a count and not a claim.
 *
 * @param passes      layout passes run ({@code FlexLayout.layout})
 * @param laidOut     nodes whose box a pass resolved and whose children it placed: the work a pass does per node
 * @param measured    intrinsic measurements asked for, a cache hit included
 * @param measureHits of those, how many a measurement cached on the node answered
 * @param textHits    line breaks and caret advances a text cache on the node answered, rather than the measurer
 * @param shifted     nodes moved without being laid out: by a scroll, which is a shift (§S1), or with a box that moved
 *                    with nothing in it changed (§S4)
 */
public record LayoutCount(long passes, long laidOut, long measured, long measureHits, long textHits, long shifted) {

    /** Nothing done. */
    public static final LayoutCount NONE = new LayoutCount(0, 0, 0, 0, 0, 0);

    /** This and {@code o} together. */
    public LayoutCount plus(LayoutCount o) {
        return new LayoutCount(passes + o.passes, laidOut + o.laidOut, measured + o.measured,
                measureHits + o.measureHits, textHits + o.textHits, shifted + o.shifted);
    }

    /** What was done since {@code earlier}, a reading of the same counters taken before this one. */
    public LayoutCount minus(LayoutCount earlier) {
        return new LayoutCount(passes - earlier.passes, laidOut - earlier.laidOut, measured - earlier.measured,
                measureHits - earlier.measureHits, textHits - earlier.textHits, shifted - earlier.shifted);
    }

    /** As the probe's {@code layout count} row and {@code meter} print it: {@code key=value}, space-separated. */
    public String detail() {
        return "laid_out=" + laidOut + " measured=" + measured + " measure_hits=" + measureHits
                + " text_hits=" + textHits + " shifted=" + shifted;
    }
}
