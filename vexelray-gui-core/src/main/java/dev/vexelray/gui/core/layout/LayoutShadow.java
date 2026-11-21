package dev.vexelray.gui.core.layout;

import dev.vexelray.gui.core.model.RetainedNode;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The shadow layout: beside the layout a frame did, a full one over the same tree, and a failure on any difference
 * (docs/plans/incremental-layout.md §S6). What makes an incremental layout checkable rather than argued: whatever it
 * skipped, shifted or kept from the last pass, the tree must be left exactly as a full pass from scratch would leave
 * it. An edit whose marking missed an input shows up here as a rect, a viewport or an overflow that a full pass
 * disagrees with.
 *
 * <p><b>A test-only mode, on in every test run</b>: {@code -Dvexelray.layout.shadow=true}, which the build sets for
 * surefire in every module. Off, it costs a field read per frame.
 *
 * <p><b>It leaves no trace.</b> Everything a pass writes is recorded first, the full pass is run and compared, and
 * the record is put back, so the frame goes on with what the incremental pass made of it — the shadow never repairs
 * what it is checking, and a later frame that leans on a wrong value fails there too.
 *
 * <p>A declared model writer: it writes back what it recorded, and the full pass's writes are {@link FlexLayout}'s.
 */
public final class LayoutShadow {

    /** The property that turns it on. */
    public static final String PROPERTY = "vexelray.layout.shadow";

    private static final boolean ON = Boolean.getBoolean(PROPERTY);

    /** Rect values within this of each other are the same: an offset added is not bit for bit a position placed. */
    static final float EPS = 0.01f;

    /** How many differences a failure lists. */
    private static final int LISTED = 12;

    private LayoutShadow() {
    }

    /** Whether the shadow runs in this process. */
    public static boolean on() {
        return ON;
    }

    /**
     * Run a full layout of {@code root} beside the one the frame did, as {@code FlexLayout.layout} would be called with
     * these arguments, and fail with every difference it finds; then put the tree back as it was.
     *
     * @throws IllegalStateException naming the nodes and fields that differ, when any do
     */
    public static void check(RetainedNode root, float w, float h, float canvasW, float canvasH, LayoutContext ctx,
                             TextMeasurer tm) {
        Map<RetainedNode, Laid> before = new IdentityHashMap<>();
        record(root, before);
        List<RetainedNode> overhangs = new ArrayList<>(root.overhangs());
        FlexLayout.layoutFull(root, w, h, canvasW, canvasH, ctx, tm);
        List<String> found = new ArrayList<>();
        for (Map.Entry<RetainedNode, Laid> e : before.entrySet()) {
            e.getValue().differences(e.getKey(), found);
        }
        if (!overhangs.equals(root.overhangs())) {
            found.add("root overhangs: incremental " + ids(overhangs) + ", full " + ids(root.overhangs()));
        }
        // Put back what the frame's own pass made, so nothing after this reads the shadow's work.
        for (Map.Entry<RetainedNode, Laid> e : before.entrySet()) {
            e.getValue().restore(e.getKey());
        }
        root.overhangs().clear();
        root.overhangs().addAll(overhangs);
        if (!found.isEmpty()) {
            StringBuilder sb = new StringBuilder("shadow layout: the incremental pass left ")
                    .append(found.size()).append(found.size() == 1 ? " value" : " values")
                    .append(" a full pass disagrees with (incremental-layout.md §S6):");
            for (int i = 0; i < Math.min(LISTED, found.size()); i++) {
                sb.append("\n  ").append(found.get(i));
            }
            if (found.size() > LISTED) {
                sb.append("\n  ... and ").append(found.size() - LISTED).append(" more");
            }
            throw new IllegalStateException(sb.toString());
        }
    }

    private static String ids(List<RetainedNode> nodes) {
        List<Long> ids = new ArrayList<>(nodes.size());
        for (RetainedNode n : nodes) {
            ids.add(n.id);
        }
        return ids.toString();
    }

    private static void record(RetainedNode n, Map<RetainedNode, Laid> into) {
        into.put(n, new Laid(n));
        for (RetainedNode c : n.children) {
            record(c, into);
        }
    }

    /** Everything a layout pass writes on one node. */
    private static final class Laid {

        private static final String[] FLOATS = {"x", "y", "w", "h", "borderPx", "cornerPx", "cornerBottomPx",
            "elevationPx", "textSizePx", "emPx", "textPadXPx", "textPadYPx", "gutterPadPx", "scrollX", "scrollY",
            "viewX", "viewY", "viewW", "viewH", "contentW", "contentH", "scrollbarPx", "gutterPx"};

        private final float[] f;
        private final boolean overflowX;
        private final boolean overflowY;
        private final boolean overhung;
        private final List<dev.vexelray.text.TextLayout.LineSpan> lineSpans;
        private final String cutText;
        // Bookkeeping, not output: what incremental layout keeps on the node to know what it may skip. Put back, not
        // compared — the full pass writes its own.
        private final float[] book;
        private final boolean laidKnown;
        private final boolean overhangBelow;
        private final boolean needsLayout;
        private final boolean childNeedsLayout;
        private final LayoutContext laidCtx;

        Laid(RetainedNode n) {
            f = floats(n);
            overflowX = n.overflowX;
            overflowY = n.overflowY;
            overhung = n.overhung;
            lineSpans = n.lineSpans;
            cutText = n.cutText;
            book = new float[] {n.laidX, n.laidY, n.laidW, n.laidH, n.laidFloorW, n.laidFloorH, n.placedScrollX,
                n.placedScrollY};
            laidKnown = n.laidKnown;
            overhangBelow = n.overhangBelow;
            needsLayout = n.needsLayout;
            childNeedsLayout = n.childNeedsLayout;
            laidCtx = n.laidCtx;
        }

        private static float[] floats(RetainedNode n) {
            return new float[] {n.x, n.y, n.w, n.h, n.borderPx, n.cornerPx, n.cornerBottomPx, n.elevationPx,
                n.textSizePx, n.emPx, n.textPadXPx, n.textPadYPx, n.gutterPadPx, n.scrollX, n.scrollY, n.viewX,
                n.viewY, n.viewW, n.viewH, n.contentW, n.contentH, n.scrollbarPx, n.gutterPx};
        }

        void differences(RetainedNode n, List<String> into) {
            float[] full = floats(n);
            for (int i = 0; i < f.length; i++) {
                if (!(Math.abs(f[i] - full[i]) <= EPS) && Float.compare(f[i], full[i]) != 0) {
                    into.add(at(n) + FLOATS[i] + ": incremental " + f[i] + ", full " + full[i]);
                }
            }
            flag(n, "overflowX", overflowX, n.overflowX, into);
            flag(n, "overflowY", overflowY, n.overflowY, into);
            flag(n, "overhung", overhung, n.overhung, into);
            if (!Objects.equals(lineSpans, n.lineSpans)) {
                into.add(at(n) + "lineSpans: incremental " + lineSpans + ", full " + n.lineSpans);
            }
            if (!Objects.equals(cutText, n.cutText)) {
                into.add(at(n) + "cutText: incremental " + cutText + ", full " + n.cutText);
            }
        }

        private static void flag(RetainedNode n, String name, boolean was, boolean now, List<String> into) {
            if (was != now) {
                into.add(at(n) + name + ": incremental " + was + ", full " + now);
            }
        }

        private static String at(RetainedNode n) {
            String text = n.textString();
            return "node " + n.id + (n.parent == null ? " (root)" : " (in " + n.parent.id + ")")
                    + (text == null ? "" : " '" + (text.length() > 20 ? text.substring(0, 20) + "..." : text) + "'")
                    + " ";
        }

        void restore(RetainedNode n) {
            n.x = f[0];
            n.y = f[1];
            n.w = f[2];
            n.h = f[3];
            n.borderPx = f[4];
            n.cornerPx = f[5];
            n.cornerBottomPx = f[6];
            n.elevationPx = f[7];
            n.textSizePx = f[8];
            n.emPx = f[9];
            n.textPadXPx = f[10];
            n.textPadYPx = f[11];
            n.gutterPadPx = f[12];
            n.scrollX = f[13];
            n.scrollY = f[14];
            n.viewX = f[15];
            n.viewY = f[16];
            n.viewW = f[17];
            n.viewH = f[18];
            n.contentW = f[19];
            n.contentH = f[20];
            n.scrollbarPx = f[21];
            n.gutterPx = f[22];
            n.overflowX = overflowX;
            n.overflowY = overflowY;
            n.overhung = overhung;
            n.lineSpans = lineSpans;
            n.cutText = cutText;
            n.laidX = book[0];
            n.laidY = book[1];
            n.laidW = book[2];
            n.laidH = book[3];
            n.laidFloorW = book[4];
            n.laidFloorH = book[5];
            n.placedScrollX = book[6];
            n.placedScrollY = book[7];
            n.laidKnown = laidKnown;
            n.overhangBelow = overhangBelow;
            n.needsLayout = needsLayout;
            n.childNeedsLayout = childNeedsLayout;
            n.laidCtx = laidCtx;
        }
    }
}
