package dev.vexelray.gui.core.layout;

/**
 * The measurements a layout took of one node, kept on it (docs/plans/incremental-layout.md §S3): each
 * {@code measure(n, axis, knownWidth)}, and each {@code least} one, keyed by the axis, whether it was the least size,
 * and the known width, in the context they were taken in.
 *
 * <p>Good for one pass: an entry is answered only to the pass that wrote it ({@link #pass}). That is the whole of the
 * invalidation, and it is a superset of today's, since a pass already measures everything afresh; what it buys is that
 * a pass stops measuring the same subtree several times over ({@code place} measures every child up to three times per
 * container, and each of those measures recurses).
 *
 * <p>Small and allocation-free once made: a handful of entries, overwritten in turn when full.
 */
public final class Measures {

    /** Entries kept: a node is measured along two axes, least or not, at a few widths in one pass. */
    static final int CAP = 8;

    private final byte[] kind = new byte[CAP];
    private final float[] width = new float[CAP];
    private final float[] value = new float[CAP];
    private int size;
    private int next;
    /** The pass the entries belong to. */
    private long pass = Long.MIN_VALUE;
    /** The context they were taken in. */
    private LayoutContext ctx;

    Measures() {
    }

    static byte kind(LayoutEnums.Axis axis, boolean least) {
        return (byte) (axis.ordinal() * 2 + (least ? 1 : 0));
    }

    /** The entry for {@code kind} at {@code knownWidth} taken in pass {@code pass} in {@code ctx}, or NaN. */
    float get(long pass, LayoutContext ctx, byte kind, float knownWidth) {
        if (pass != this.pass || ctx != this.ctx) {
            return Float.NaN;
        }
        for (int i = 0; i < size; i++) {
            if (this.kind[i] == kind && width[i] == knownWidth) {
                return value[i];
            }
        }
        return Float.NaN;
    }

    void put(long pass, LayoutContext ctx, byte kind, float knownWidth, float v) {
        if (pass != this.pass || ctx != this.ctx) {
            this.pass = pass;
            this.ctx = ctx;
            size = 0;
            next = 0;
        }
        int at;
        if (size < CAP) {
            at = size++;
        } else {
            at = next;
            next = (next + 1) % CAP;
        }
        this.kind[at] = kind;
        width[at] = knownWidth;
        value[at] = v;
    }
}
