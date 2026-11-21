package dev.vexelray.gui.core.layout;

/**
 * The measurements a layout took of one node, kept on it (docs/plans/incremental-layout.md §S3): each
 * {@code measure(n, axis, knownWidth)}, and each {@code least} one, keyed by the axis, whether it was the least size,
 * and the known width, in the context they were taken in (by value: a frame's context is a new object with the same
 * numbers).
 *
 * <p><b>When an entry is believed.</b> Always by the pass that wrote it. By a later incremental pass only while the node
 * has neither dirty bit (§S2): an edit marks the node it changed and every ancestor, so a node with no bit has had
 * nothing in its subtree change since the entry was taken, and the entry is right by construction. A full pass believes
 * only its own. A node's entries from earlier passes are dropped when a pass clears its bits ({@link #keep}), so what
 * survives a mark is exactly what was believed before it.
 *
 * <p><b>Why a marked node keeps its old entries.</b> They are what its parent placed it by. Re-measured now and found
 * the same, the parent's arrangement has not changed and the walk goes down into the node alone (§S4, {@link #old});
 * found different, the parent re-places its children.
 *
 * <p>Small and allocation-free once made. A node asked more distinct questions than it holds loses one, and then cannot
 * say its size held ({@link #lossy}) until a pass clears it.
 */
public final class Measures {

    /** Entries kept: two axes, least or not, at the few widths a node is measured at between two marks. */
    static final int CAP = 12;

    private final byte[] kind = new byte[CAP];
    private final float[] width = new float[CAP];
    private final float[] value = new float[CAP];
    private final long[] pass = new long[CAP];
    // What an entry said before the pass that last wrote it, when an earlier pass had it: what a parent placed the node
    // by, though something measured the node again in this pass before the parent asked whether it held.
    private final float[] prior = new float[CAP];
    private final boolean[] priorKnown = new boolean[CAP];
    private int size;
    private int next;
    /** The context every entry was taken in. */
    private LayoutContext ctx;
    /** Whether an entry has been overwritten to make room since the node's bits were last cleared. */
    private boolean lossy;

    Measures() {
    }

    static byte kind(LayoutEnums.Axis axis, boolean least) {
        return (byte) (axis.ordinal() * 2 + (least ? 1 : 0));
    }

    static LayoutEnums.Axis axis(byte kind) {
        return LayoutEnums.Axis.values()[kind / 2];
    }

    static boolean least(byte kind) {
        return (kind & 1) != 0;
    }

    /** Whether {@code a} and {@code b} resolve every length alike: the same object, or the same numbers and theme. */
    static boolean same(LayoutContext a, LayoutContext b) {
        return a == b || a != null && b != null && a.emPx() == b.emPx() && a.sameRoot(b);
    }

    /**
     * The entry for {@code kind} at {@code knownWidth} in {@code ctx}, or NaN: one written by pass {@code now}, or by an
     * earlier one when {@code trustOld}. An entry answered is restamped {@code now}, as asked again in this pass.
     */
    float get(long now, boolean trustOld, LayoutContext ctx, byte kind, float knownWidth) {
        if (!same(ctx, this.ctx)) {
            return Float.NaN;
        }
        for (int i = 0; i < size; i++) {
            if (this.kind[i] == kind && width[i] == knownWidth) {
                if (pass[i] == now || trustOld) {
                    if (pass[i] != now) {
                        prior[i] = value[i];
                        priorKnown[i] = true;
                        pass[i] = now;
                    }
                    return value[i];
                }
                return Float.NaN;
            }
        }
        return Float.NaN;
    }

    void put(long now, LayoutContext ctx, byte kind, float knownWidth, float v) {
        if (!same(ctx, this.ctx)) {
            lossy = size > 0;   // what was there cannot be compared with now
            this.ctx = ctx;
            size = 0;
            next = 0;
        }
        int at = -1;
        for (int i = 0; i < size; i++) {
            if (this.kind[i] == kind && width[i] == knownWidth) {
                at = i;
                break;
            }
        }
        if (at < 0) {
            if (size < CAP) {
                at = size++;
            } else {
                at = next;
                next = (next + 1) % CAP;
                lossy = true;
            }
            priorKnown[at] = false;
        } else if (pass[at] != now) {
            prior[at] = value[at];
            priorKnown[at] = true;
        }
        this.kind[at] = kind;
        width[at] = knownWidth;
        value[at] = v;
        pass[at] = now;
    }

    /** Whether the entries from before pass {@code now} can be compared: none lost, and taken in {@code ctx}. */
    boolean comparable(LayoutContext ctx) {
        return !lossy && (size == 0 || same(ctx, this.ctx));
    }

    /**
     * Copy every entry as it stood before pass {@code now} into {@code kinds}, {@code widths} and {@code values}, each at
     * least {@link #CAP} long; how many. An entry this pass has written already is given as it was before, if it was.
     */
    int old(long now, byte[] kinds, float[] widths, float[] values) {
        int k = 0;
        for (int i = 0; i < size; i++) {
            if (pass[i] != now || priorKnown[i]) {
                kinds[k] = kind[i];
                widths[k] = width[i];
                values[k] = pass[i] != now ? value[i] : prior[i];
                k++;
            }
        }
        return k;
    }

    /** Drop every entry not asked in pass {@code now}: the node's bits are being cleared, and only these are its now. */
    void keep(long now) {
        int k = 0;
        for (int i = 0; i < size; i++) {
            if (pass[i] == now) {
                kind[k] = kind[i];
                width[k] = width[i];
                value[k] = value[i];
                pass[k] = pass[i];
                priorKnown[k] = false;
                k++;
            }
        }
        size = k;
        next = 0;
        lossy = false;
    }
}
