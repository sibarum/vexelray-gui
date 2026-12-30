package dev.vexelray.gui.core.layout;

import dev.vexelray.gui.core.layout.LayoutEnums.Axis;
import dev.vexelray.gui.core.layout.LayoutEnums.AlignItems;
import dev.vexelray.gui.core.layout.LayoutEnums.Direction;
import dev.vexelray.gui.core.layout.LayoutEnums.Justify;
import dev.vexelray.gui.core.model.RetainedNode;
import dev.vexelray.gui.core.text.Styling;
import dev.vexelray.gui.core.text.TextMetrics;

import java.util.List;

/**
 * The flex layout: rows and columns with border-box sizing, padding, margin, border and gap. Not a full flex
 * implementation — no wrap, and no shrink-below-basis except down to what its {@code Scroller}s and clipped boxes can give (see
 * {@code mainSizes}) — but
 * bulletproof: every size is clamped non-negative, every
 * property has a sensible default, and nothing is ever left null or NaN, so a node can never land at an unexpected
 * position or size (architecture.md §6).
 *
 * <p><b>Border-box.</b> A node's rect ({@code x,y,w,h}) is its border-box: {@code w}/{@code h} include the border
 * and padding. The content box children live in is inset by {@code border + padding} on every side. Margin is
 * space <i>outside</i> the border-box that separates a node from its siblings and its parent's content edge.
 *
 * <p><b>Units.</b> All lengths are relative ({@link Length}); percentages resolve against the parent content
 * extent along the axis (width/height) or the node's own border-box width (padding/border/gap/corner). The single
 * {@link #measure} pass derives intrinsic sizes; {@link #layout} then places everything.
 */
public final class FlexLayout {

    /** Overflow tolerance in px, so sub-pixel rounding doesn't spuriously trigger a scrollbar. */
    private static final float EPS = 0.5f;

    private FlexLayout() {
    }

    /**
     * One pass of the layout: the text measurer it measures through, what it counts, and what kind of pass it is
     * (docs/plans/incremental-layout.md §S6). Every private method takes one in place of the measurer, which it
     * delegates to, so the counting costs an increment where the work is already being done and nothing is threaded
     * through a static.
     */
    static final class Pass implements TextMeasurer {

        private static final java.util.concurrent.atomic.AtomicLong PASSES = new java.util.concurrent.atomic.AtomicLong();

        final TextMeasurer tm;
        /** Whether this pass reports what it finds ({@link NestedScroll}, {@link UnaskedScroll}); a shadow's does not. */
        final boolean reports;
        /**
         * Whether this pass reads and writes what is cached on the nodes ({@link Measures}, {@link TextCache}). A
         * shadow's does neither: it is the pass from scratch the others are checked against.
         */
        final boolean cache;
        /**
         * Whether this pass lays out only what changed (§S4): it skips a subtree given the box it had with nothing marked
         * in it, and believes what a clean node's measurements said in an earlier pass. A full pass visits every node.
         */
        final boolean incremental;
        /** This pass, among all of them: what a node's {@link Measures} are good for. */
        final long id = PASSES.incrementAndGet();
        long laidOut;
        long measured;
        long measureHits;
        long textHits;
        long shifted;

        Pass(TextMeasurer tm, boolean reports, boolean cache, boolean incremental) {
            this.tm = tm;
            this.reports = reports;
            this.cache = cache;
            this.incremental = incremental;
        }

        /** {@code tm} as a pass: itself when it is one already, so a public entry inside a pass counts into it. */
        static Pass of(TextMeasurer tm) {
            return tm instanceof Pass p ? p : new Pass(tm, true, true, false);
        }

        /** {@code n}'s text cache for this measurer at {@code px}, made if need be; null on a pass that caches nothing. */
        private TextCache text(RetainedNode n, float px) {
            if (!cache) {
                return null;
            }
            TextCache c = TextCache.at(n.textCache, tm, px);
            n.textCache = c;
            return c;
        }

        /** {@link #intrinsic} of {@code n}'s own text, through its cache. */
        float nodeIntrinsic(RetainedNode n, Axis axis, float px) {
            TextCache c = text(n, px);
            if (c != null) {
                float v = c.intrinsic(axis);
                if (!Float.isNaN(v)) {
                    textHits++;
                    return v;
                }
            }
            float v = tm.intrinsic(n, axis, px);
            if (c != null) {
                c.intrinsic(axis, v);
            }
            return v;
        }

        /** The caret advances of {@code n}'s own text {@code s}, through its cache. */
        float[] nodeAdvances(RetainedNode n, String s, float px) {
            TextCache c = text(n, px);
            if (c != null && c.advancesKnown()) {
                textHits++;
                return c.advances();
            }
            float[] a = tm.caretAdvances(Styling.of(n), s, px);
            if (c != null) {
                c.advances(a);
            }
            return a;
        }

        /** {@code n}'s own text {@code s} broken into lines at {@code wrap}, through its cache. */
        List<dev.vexelray.text.TextLayout.LineSpan> nodeLines(RetainedNode n, String s, float wrap, float px) {
            TextCache c = text(n, px);
            if (c != null) {
                List<dev.vexelray.text.TextLayout.LineSpan> got = c.spans(wrap);
                if (got != null) {
                    textHits++;
                    return got;
                }
            }
            List<dev.vexelray.text.TextLayout.LineSpan> lines = tm.lineSpans(Styling.of(n), s, wrap, px);
            if (c != null) {
                c.spans(wrap, lines);
            }
            return lines;
        }

        LayoutCount count() {
            return new LayoutCount(1, laidOut, measured, measureHits, textHits, shifted);
        }

        @Override
        public float intrinsic(RetainedNode textNode, Axis axis, float textSizePx) {
            return tm.intrinsic(textNode, axis, textSizePx);
        }

        @Override
        public int offsetAt(String text, float localX, float textSizePx) {
            return tm.offsetAt(text, localX, textSizePx);
        }

        @Override
        public float[] caretAdvances(String text, float textSizePx) {
            return tm.caretAdvances(text, textSizePx);
        }

        @Override
        public List<dev.vexelray.text.TextLayout.LineSpan> lineSpans(String text, float wrapWidth, float textSizePx) {
            return tm.lineSpans(text, wrapWidth, textSizePx);
        }

        @Override
        public float[] caretAdvances(Styling style, String text, float textSizePx) {
            return tm.caretAdvances(style, text, textSizePx);
        }

        @Override
        public List<dev.vexelray.text.TextLayout.LineSpan> lineSpans(Styling style, String text, float wrapWidth,
                                                                    float textSizePx) {
            return tm.lineSpans(style, text, wrapWidth, textSizePx);
        }
    }

    /** Lay the whole tree into a {@code w}×{@code h} viewport at origin (0,0); what the pass did. */
    public static LayoutCount layout(RetainedNode root, float w, float h, LayoutContext ctx, TextMeasurer tm) {
        return layout(root, w, h, w, h, ctx, tm);
    }

    /**
     * Lay the whole tree into a {@code w}×{@code h} window whose content needs at least a
     * {@code canvasW}×{@code canvasH} canvas.
     *
     * <p><b>The root is the window; the canvas is its content.</b> The root's own box is always the window, so
     * what is anchored to the root's frame — a docked title bar, an overlay — is anchored to the window. Its flow
     * is laid out on the canvas, and where the canvas is the larger the root overflows and scrolls like any other
     * container, rather than the window showing a crop of a tree laid out somewhere bigger than it.
     */
    public static LayoutCount layout(RetainedNode root, float w, float h, float canvasW, float canvasH,
                                     LayoutContext ctx, TextMeasurer tm) {
        return layout(root, w, h, canvasW, canvasH, ctx, tm, false);
    }

    /**
     * As {@link #layout(RetainedNode, float, float, float, float, LayoutContext, TextMeasurer)}; with
     * {@code incremental}, laying out only what the tree's dirty bits say changed (docs/plans/incremental-layout.md §S2,
     * §S4), and leaving every other subtree as the last pass left it. Whole, every node is laid out afresh: what a
     * change of window size, zoom, density or theme needs, and what a tree holding drawn positions needs.
     */
    public static LayoutCount layout(RetainedNode root, float w, float h, float canvasW, float canvasH,
                                     LayoutContext ctx, TextMeasurer tm, boolean incremental) {
        Pass pass = new Pass(tm, true, true, incremental);
        layout(root, w, h, canvasW, canvasH, ctx, pass);
        return pass.count();
    }

    /**
     * A full pass, as {@link #layout(RetainedNode, float, float, float, float, LayoutContext, TextMeasurer)}, that
     * reports nothing: what {@link LayoutShadow} compares an ordinary pass against.
     */
    static void layoutFull(RetainedNode root, float w, float h, float canvasW, float canvasH, LayoutContext ctx,
                           TextMeasurer tm) {
        layout(root, w, h, canvasW, canvasH, ctx, new Pass(tm, false, false, false));
    }

    private static void layout(RetainedNode root, float w, float h, float canvasW, float canvasH, LayoutContext ctx,
                               Pass tm) {
        root.x = 0f;
        root.y = 0f;
        root.w = Math.max(0f, w);
        root.h = Math.max(0f, h);
        root.overhangs().clear();   // refilled by this pass, in paint order
        // Only a canvas larger than the window is a floor. One the window's size would count the strip a scrollbar
        // reserves on the other axis as overflow — content that fitted the window not fitting beside the bar.
        layoutBox(root, ctx, tm, canvasW > root.w ? canvasW : 0f, canvasH > root.h ? canvasH : 0f);
        // Two scrollers along one axis, one filling the other, are two bars side by side that nobody asked for:
        // said here, where the window and the canvas that may have caused it are both known.
        if (tm.reports) {
            NestedScroll.report(root, root.w, root.h, canvasW, canvasH);
            // And a box scrolling sideways that never said it should: one thing that could not be narrower.
            UnaskedScroll.report(root, root.w, canvasW);
        }
    }

    /**
     * Re-resolve {@code n}'s corner and elevation to px, as its last layout would have with the props it has now
     * ({@code PropKey.resolvedOnNode}): what a change to one needs, since it moves nothing. A node never laid out is
     * left for its first layout.
     */
    public static void rescale(RetainedNode n) {
        LayoutContext own = n.layoutCtx;
        if (own == null) {
            return;
        }
        n.cornerPx = n.corner().scalarPx(own, n.w);
        n.cornerBottomPx = n.cornerBottom().scalarPx(own, n.w);
        n.elevationPx = n.elevation().scalarPx(own, n.w);
    }

    /**
     * Clamp {@code n}'s persisted scroll to what its content allows, {@code maxX} and {@code maxY}; and, under a scroll
     * lock (§8.5) while attached, pin the vertical offset to the locked edge so growth keeps the edge in view (log
     * tailing). The dispatcher toggles {@code scrollAttached} as the user scrolls off and onto the edge. What a layout
     * does to an offset, and what a shift does to one (§S1), so the two cannot disagree.
     */
    private static void clampScroll(RetainedNode n, float maxX, float maxY) {
        n.scrollX = clamp(n.scrollX, 0f, maxX);
        n.scrollY = clamp(n.scrollY, 0f, maxY);
        if (n.scrollAttached) {
            LayoutEnums.ScrollLock lock = n.scrollLock();
            if (lock == LayoutEnums.ScrollLock.TOP) {
                n.scrollY = 0f;
            } else if (lock == LayoutEnums.ScrollLock.BOTTOM) {
                n.scrollY = maxY;
            }
        }
    }

    /**
     * Move {@code n}'s flow content to the scroll offset {@code n} holds now from the one it was placed at, without a
     * layout (docs/plans/incremental-layout.md §S1). An offset is an input to no size — overflow, the scrollbar's strip
     * and the content's extent depend on the content alone — so a scroll moves the flow children and everything under
     * them by the difference, and nothing else: one walk of that subtree, no measuring. The offset is clamped first,
     * exactly as a layout clamps it. Floating and docked children stay: they are anchored to the frame, not the content.
     *
     * <p>Not a shift where something under {@code n} may grow past its slot ({@code overhang}): how far it grows is
     * clamped to the room its scrolling ancestors leave, which moves against it as it scrolls.
     *
     * @return how many nodes moved, or {@code -1} when this must be a layout instead
     */
    public static long shift(RetainedNode n) {
        if (n.layoutCtx == null) {
            return 0;   // never laid out: its first layout places it at whatever offset it holds
        }
        List<RetainedNode> kids = flowChildren(n);
        if (kids.isEmpty()) {
            return 0;   // a text leaf's offset moves its glyphs, which TextGeometry places; an empty box has none
        }
        clampScroll(n, Math.max(0f, n.contentW - n.viewW), Math.max(0f, n.contentH - n.viewH));
        float dx = n.placedScrollX - n.scrollX;
        float dy = n.placedScrollY - n.scrollY;
        if (dx == 0f && dy == 0f) {
            return 0;
        }
        for (RetainedNode c : kids) {
            if (overhangs(c)) {
                return -1;
            }
        }
        long moved = 0;
        for (RetainedNode c : kids) {
            moved += translate(c, dx, dy, true);
        }
        n.placedScrollX = n.scrollX;
        n.placedScrollY = n.scrollY;
        if (n.layoutRectKnown) {
            // As Displacement.settle would have recorded it, had this been a layout: a scroll carries, it moves nothing.
            n.layoutScrollX = n.scrollX;
            n.layoutScrollY = n.scrollY;
        }
        return moved;
    }

    /** Whether {@code n} or anything shown under it may grow past its slot. */
    private static boolean overhangs(RetainedNode n) {
        if (n.overhang()) {
            return true;
        }
        for (RetainedNode c : n.children) {
            if (c.visible() && overhangs(c)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Move {@code n} and everything shown under it by {@code (dx, dy)}: its box, its viewport, the box it was laid out
     * in (§S4), and with {@code motion} the position motion last recorded for it, which a displacement is drawn from —
     * what a scroll shift needs, since no settle follows it. A hidden node is not laid out, so not moved either. Returns
     * how many nodes moved.
     */
    private static long translate(RetainedNode n, float dx, float dy, boolean motion) {
        n.x += dx;
        n.y += dy;
        return carry(n, dx, dy, motion);
    }

    /** As {@link #translate}, for a node whose own box has been moved already: its viewport, its record, its subtree. */
    private static long carry(RetainedNode n, float dx, float dy, boolean motion) {
        n.viewX += dx;
        n.viewY += dy;
        if (n.laidKnown) {
            n.laidX += dx;
            n.laidY += dy;
        }
        if (motion && n.layoutRectKnown) {
            n.layoutX += dx;
            n.layoutY += dy;
            n.layoutViewX += dx;
            n.layoutViewY += dy;
        }
        long moved = 1;
        for (RetainedNode c : n.children) {
            if (c.visible()) {
                moved += translate(c, dx, dy, motion);
            }
        }
        return moved;
    }

    /** Resolve {@code n}'s render scalars and place its children within its content box. Recurses. */
    private static void layoutBox(RetainedNode n, LayoutContext ctx, Pass tm) {
        layoutBox(n, ctx, tm, 0f, 0f);
    }

    /**
     * As {@link #layoutBox(RetainedNode, LayoutContext, TextMeasurer)}, with the flow laid out as if {@code n}'s
     * border box were at least {@code floorW}×{@code floorH}. The box itself does not grow: the content does, and
     * overflows it.
     */
    private static void layoutBox(RetainedNode n, LayoutContext ctx, Pass tm, float floorW, float floorH) {
        // Incremental (docs/plans/incremental-layout.md §S4): a node given the box, floor and context it was last laid out
        // in, with nothing under it that may grow past its slot, is laid out already if nothing in it is marked — moved
        // with its box if its box moved — and, if only something below it is, laid out below it alone when everything
        // its children were measured by still measures the same.
        if (tm.incremental && !n.overhangBelow && sameBox(n, ctx, floorW, floorH)) {
            boolean moved = n.x != n.laidX || n.y != n.laidY;
            if (!n.needsLayout && !n.childNeedsLayout) {
                if (moved) {
                    tm.shifted += carry(n, n.x - n.laidX, n.y - n.laidY, false);
                }
                return;
            }
            if (!n.needsLayout && !moved && descend(n, ctx, tm)) {
                n.overhangBelow = overhangsBelow(n);   // a child laid out may have taken one on, or let one go
                settled(n, tm);
                return;
            }
        }
        layoutOwn(n, ctx, tm, floorW, floorH);
        n.laidKnown = true;
        n.laidX = n.x;
        n.laidY = n.y;
        n.laidW = n.w;
        n.laidH = n.h;
        n.laidFloorW = floorW;
        n.laidFloorH = floorH;
        n.laidCtx = ctx;
        n.overhangBelow = overhangsBelow(n);
        settled(n, tm);
    }

    /** Whether anything shown under {@code n} may grow past its slot, as its children last recorded it. */
    private static boolean overhangsBelow(RetainedNode n) {
        for (RetainedNode c : n.children) {
            if (c.visible() && (c.overhang() || c.overhangBelow)) {
                return true;
            }
        }
        return false;
    }

    /** Whether {@code n} is given the box, floor and context it was last laid out in; where it is aside. */
    private static boolean sameBox(RetainedNode n, LayoutContext ctx, float floorW, float floorH) {
        return n.laidKnown && n.w == n.laidW && n.h == n.laidH && floorW == n.laidFloorW && floorH == n.laidFloorH
                && Measures.same(ctx, n.laidCtx);
    }

    /** {@code n} is laid out: clear its bits, and keep only the measurements this pass took of it (Measures#keep). */
    private static void settled(RetainedNode n, Pass tm) {
        n.needsLayout = false;
        n.childNeedsLayout = false;
        if (tm.cache && n.measures != null) {
            n.measures.keep(tm.id);
        }
    }

    /**
     * Lay out below {@code n} alone, in the boxes its children already have, if no child marked has changed any
     * measurement {@code n} placed it by ({@link #held}); false, having changed nothing, if one has, and then {@code n}
     * places its children again. {@code n} itself is unmarked, so nothing it reads off a child directly changed
     * (PropKey.layoutOwn): what it placed them by is their measurements and its own props.
     */
    private static boolean descend(RetainedNode n, LayoutContext ctx, Pass tm) {
        LayoutContext in = inner(n, ctx);
        for (RetainedNode c : n.children) {
            if (c.visible() && (c.needsLayout || c.childNeedsLayout) && !held(c, in, tm)) {
                return false;
            }
        }
        for (RetainedNode c : n.children) {
            if (c.visible() && (c.needsLayout || c.childNeedsLayout)) {
                layoutBox(c, in, tm, 0f, 0f);
            }
        }
        return true;
    }

    /**
     * Whether every measurement taken of {@code c} before this pass comes out the same now: its size, as everything
     * that placed it saw it, did not change (§S4, "stop where the size did not change"). Each is taken afresh in this
     * pass, so a child found held has its measurements ready for its own layout.
     */
    private static boolean held(RetainedNode c, LayoutContext in, Pass tm) {
        Measures m = c.measures;
        if (m == null) {
            return true;   // nothing was asked of it: it was placed by its props and its parent's alone
        }
        if (!m.comparable(in)) {
            return false;
        }
        byte[] kinds = new byte[Measures.CAP];
        float[] widths = new float[Measures.CAP];
        float[] values = new float[Measures.CAP];
        int k = m.old(tm.id, kinds, widths, values);
        for (int i = 0; i < k; i++) {
            float now = measure(c, Measures.axis(kinds[i]), in, tm, widths[i], Measures.least(kinds[i]));
            if (Float.compare(now, values[i]) != 0) {
                return false;
            }
        }
        return true;
    }

    /** Lay {@code n} out in the box its parent gave it: resolve its scalars and place its children. Recurses. */
    private static void layoutOwn(RetainedNode n, LayoutContext ctx, Pass tm, float floorW, float floorH) {
        tm.laidOut++;
        // Resolve the render inputs the tree renderer needs, now that this node's border-box is known. Percent
        // padding/border/corner use the node's own border-box width as the basis (CSS convention).
        LayoutContext own = own(n, ctx);
        // What n's children resolve in: ctx, in the theme n puts its subtree in (ctx itself when it puts it in none).
        LayoutContext in = inner(n, ctx);
        n.borderPx = n.borderWidth().scalarPx(own, n.w);
        n.cornerPx = n.corner().scalarPx(own, n.w);
        n.cornerBottomPx = n.cornerBottom().scalarPx(own, n.w);
        n.elevationPx = n.elevation().scalarPx(own, n.w);
        n.textSizePx = own.emPx();
        // The text insets and the em basis, resolved here so no later stage needs a LayoutContext to know them.
        // The inset is the full box-model one — border + declared padding + (editable-only) caret gutter — so a
        // text leaf insets its glyphs by the same accounting a container insets its children.
        n.emPx = emBasis(ctx);
        n.textPadXPx = TextMetrics.resolveInsetX(own, n, n.w);
        n.textPadYPx = TextMetrics.resolveInsetY(own, n, n.w);
        n.gutterPadPx = TextMetrics.GUTTER_PAD.scalarPx(own, n.w);

        List<RetainedNode> kids = flowChildren(n);
        if (kids.isEmpty()) {
            if (n.hasText()) {
                layoutTextLeaf(n, in, tm);
                return;
            }
            n.overflowX = false;
            n.overflowY = false;
            n.viewX = n.x;
            n.viewY = n.y;
            n.viewW = n.w;
            n.viewH = n.h;
            n.contentW = 0f;
            n.contentH = 0f;
            Dock.Bands bands = docks(n, in, tm);
            n.viewY = n.y + bands.top;
            n.viewH = Math.max(0f, n.h - bands.top - bands.bottom);
            n.viewX = n.x + bands.left;
            n.viewW = Math.max(0f, n.w - bands.left - bands.right);
            placeFloating(n, in, tm);   // a box whose only children float is empty *flow*, not empty
            return;
        }

        float insetX = n.borderPx + n.paddingX().scalarPx(own, n.w);
        float insetY = n.borderPx + n.paddingY().scalarPx(own, n.w);
        float gap = n.gap().scalarPx(own, n.w);
        boolean row = n.direction() == Direction.ROW;

        Dock.Bands bands = docks(n, in, tm);
        float baseX = n.x + Math.max(insetX, bands.left);
        float baseY = n.y + Math.max(insetY, bands.top);
        float baseW = Math.max(0f, n.x + n.w - Math.max(insetX, bands.right) - baseX);
        float baseH = Math.max(0f, n.y + n.h - Math.max(insetY, bands.bottom) - baseY);
        // The floor's content box, inset the same way. A docked band counts against it, so a floor is the whole
        // box's minimum and not the minimum of what is left below the band.
        float floorContentW = Math.max(0f, n.x + floorW - insetX - baseX);
        float floorContentH = Math.max(0f, n.y + floorH - insetY - baseY);
        float roomW = Math.max(baseW, floorContentW);
        float roomH = Math.max(baseH, floorContentH);

        // Pass 1: place in the full content box (no scroll) to measure how much space the children need.
        float[] need = place(n, baseX, baseY, row ? roomW : roomH, row ? roomH : roomW, row, gap, in, tm, false);
        // Laid out on the floor, the content is at least the floor — even where a stretched child, which never
        // counts toward the extent, is all that fills it.
        float neededW = Math.max(floorContentW, row ? need[0] : need[1]);
        float neededH = Math.max(floorContentH, row ? need[1] : need[0]);

        // Overflow + reserve: a scrollbar on one axis reserves a strip on the other. Recompute once so reserving
        // vertical space can reveal horizontal overflow and vice versa. Scrollbars appear purely from overflow
        // (docs/reference/scrolling.md §1).
        // A Scroller reserves no strip: its bar, if it has one, is an element beside it that the flow already sized
        // (docs/plans/scrolling.md §4). Zero thickness is also what keeps the renderer and the dispatcher from
        // drawing or grabbing a bar on it.
        float sb = n.scroller() ? 0f : scrollbarThickness(ctx);
        // A container that never said whether it scrolls scrolls only along an axis long enough to hold a scrollbar
        // worth having: a thumb is at least two thicknesses long, so below SENSIBLE_SCROLL of them it has nowhere to
        // travel, and a pill squeezed into a chip, a button or a fixed-height row is chrome that scrolls by a few
        // pixels and narrows the content it was meant to reveal. Such a box overflows instead, as it would with
        // scroll(false, false) — what every application had been writing on each one by hand. Declared either way,
        // the declaration wins, so a short box that genuinely scrolls says scroll(..., true).
        //
        // A Scroller's content never scrolls without saying so: the Scroller is the scroller, and a second one
        // implied inside it is the nested pair scrolling.md §3 warns about.
        boolean implied = n.parent == null || !n.parent.scroller();
        boolean scrollsY = n.scrollYAllowed() && (n.scrollYDeclared() || (implied && baseH >= SENSIBLE_SCROLL * sb));
        boolean scrollsX = n.scrollXAllowed() && (n.scrollXDeclared() || (implied && baseW >= SENSIBLE_SCROLL * sb));
        boolean overY = scrollsY && neededH > baseH + EPS;
        boolean overX = scrollsX && neededW > baseW + EPS;
        float viewW = baseW - (overY ? sb : 0f);
        float viewH = baseH - (overX ? sb : 0f);
        overY = scrollsY && neededH > viewH + EPS;
        overX = scrollsX && neededW > viewW + EPS;
        viewW = Math.max(0f, baseW - (overY ? sb : 0f));
        viewH = Math.max(0f, baseH - (overX ? sb : 0f));

        // Re-measure at the reserved width. Wrapped text is height-for-width, so narrowing the box to make room
        // for a scrollbar makes the content *taller* — measuring it at the pre-scrollbar width leaves the scroll
        // range short by exactly the lines the narrowing added. This cannot oscillate: narrowing never shortens
        // wrapped content, so a box that overflowed at the full width still overflows at the reserved one.
        roomW = Math.max(viewW, floorContentW);
        roomH = Math.max(viewH, floorContentH);
        if (viewW < baseW - EPS || viewH < baseH - EPS) {
            float[] reNeed = place(n, baseX, baseY, row ? roomW : roomH, row ? roomH : roomW, row, gap, in, tm,
                    false);
            neededW = Math.max(floorContentW, row ? reNeed[0] : reNeed[1]);
            neededH = Math.max(floorContentH, row ? reNeed[1] : reNeed[0]);
        }

        // Clamp the persisted scroll to the new content, then record the viewport/content/overflow for the renderer.
        clampScroll(n, Math.max(0f, neededW - viewW), Math.max(0f, neededH - viewH));
        n.placedScrollX = n.scrollX;
        n.placedScrollY = n.scrollY;
        n.overflowX = overX;
        n.overflowY = overY;
        n.scrollbarPx = sb;
        n.viewX = baseX;
        n.viewY = baseY;
        n.viewW = viewW;
        n.viewH = viewH;
        n.contentW = neededW;
        n.contentH = neededH;

        // Place for good, in the (possibly reduced) viewport, offset by the scroll: the one placement each child is laid
        // out in. The passes above only asked how much room the children need, and a child laid out in each of them
        // was laid out up to three times, its subtree with it, at every level (incremental-layout.md §S4).
        place(n, baseX - n.scrollX, baseY - n.scrollY, row ? roomW : roomH, row ? roomH : roomW, row, gap, in, tm, true);

        // Floating children last, against the settled frame — out of the flow above, on top of it on screen.
        placeFloating(n, in, tm);
    }

    /**
     * Place {@code n}'s children starting at {@code (originX, originY)} within {@code availMain}×{@code availCross},
     * recursing into each when {@code lay}. Returns {@code {neededMain, neededCross}} — the space the children actually
     * occupy, used by the caller to detect overflow. Without {@code lay} it is only that question: the children's
     * boxes are written and nothing under them is laid out, nor grown past its slot.
     */
    private static float[] place(RetainedNode n, float originX, float originY, float availMain, float availCross,
                                 boolean row, float gap, LayoutContext ctx, Pass tm, boolean lay) {
        List<RetainedNode> kids = flowChildren(n);
        Axis cross = row ? Axis.VERTICAL : Axis.HORIZONTAL;
        boolean scrollCross = scrollsAlong(n, cross);
        int count = kids.size();
        // Wrapped text is height-for-width, not an intrinsic: a label that wraps onto three lines is three lines
        // tall. The two axes therefore resolve in opposite orders. In a COLUMN the child's width is settled by the
        // container before its height matters, so resolve the cross axis first and feed each width into the height
        // measure below. In a ROW the dependency runs the other way — width is the main size — and the cross pass
        // further down already has it.
        float[] crossPre = new float[count];
        if (!row) {
            for (int i = 0; i < count; i++) {
                crossPre[i] = crossSize(n, kids.get(i), availCross, ctx, tm, true);
            }
        }
        float[] marginMain = new float[count];
        Axis mainAxis = row ? Axis.HORIZONTAL : Axis.VERTICAL;
        float[] mainSize = mainSizes(kids, availMain, row, scrollsAlong(n, mainAxis), holdsAlong(n, mainAxis),
                gap, crossPre, marginMain, ctx, tm);
        float gaps = gap * Math.max(0, count - 1);

        float used = gaps;
        for (int i = 0; i < count; i++) {
            used += mainSize[i] + 2f * marginMain[i];
        }
        float leftover = Math.max(0f, availMain - used);
        float startPad = switch (n.justify()) {
            case START, SPACE_BETWEEN -> 0f;
            case CENTER -> leftover / 2f;
            case END -> leftover;
        };
        float extraGap = (n.justify() == Justify.SPACE_BETWEEN && count > 1) ? leftover / (count - 1) : 0f;

        float neededCross = 0f;
        float cursor = startPad;
        for (int i = 0; i < count; i++) {
            RetainedNode c = kids.get(i);
            float ms = Math.max(0f, mainSize[i]);
            float mMain = marginMain[i];

            // Cross size + position, inset by the child's margin.
            LayoutContext own = own(c, ctx);
            Length crossLen = row ? c.height() : c.width();
            float crossFixed = crossLen.resolve(own, availCross);
            float mCross = c.margin().scalarPx(own, availCross);
            float availC = Math.max(0f, availCross - 2f * mCross);
            float cs;
            float crossPos;
            // STRETCH fills the cross axis whenever the cross size is not a fixed length (AUTO or FILL/GROW all
            // stretch to the content extent), and FILL fills it under any alignment: see fillsCross.
            boolean stretched = fillsCross(n, crossLen, crossFixed);
            if (stretched) {
                cs = availC;
                // Across an axis a Scroller scrolls, its content is as wide as it is, not as the view: stretched to
                // the view only where it is narrower. A column measured that width already (crossSize).
                if (scrollCross) {
                    cs = row ? Math.max(cs, measure(c, cross, ctx, tm, ms)) : crossPre[i];
                }
                crossPos = mCross;
            } else if (!row) {
                cs = crossPre[i];   // already resolved above, and the height basis was measured against it
                crossPos = switch (n.alignItems()) {
                    case START, STRETCH -> mCross;
                    case CENTER -> mCross + Math.max(0f, (availC - cs) / 2f);
                    case END -> mCross + Math.max(0f, availC - cs);
                };
            } else {
                // Row: the cross axis is height, so this is the height-for-width measure — ms is the width.
                cs = Math.max(0f, crossFixed >= 0f ? crossFixed : measure(c, cross, ctx, tm, ms));
                if (crossFixed < 0f && cs > availC && !holdsAlong(n, cross)) {
                    // Across as well as along, what holds a Scroller gives way to its least (scrolling.md §2.1).
                    cs = Math.max(availC, least(c, cross, ctx, tm, ms));
                }
                crossPos = switch (n.alignItems()) {
                    case START, STRETCH -> mCross;
                    case CENTER -> mCross + Math.max(0f, (availC - cs) / 2f);
                    case END -> mCross + Math.max(0f, availC - cs);
                };
            }
            // Stretched children fill the cross extent by definition, so they never cause cross overflow; only
            // fixed/intrinsic cross sizes count toward the content size (otherwise reserving a scrollbar on one
            // axis would spuriously report overflow on the other). Inside a Scroller scrolling across, a stretched
            // child can be wider than the view, and that is the overflow it scrolls.
            if (!stretched || scrollCross) {
                neededCross = Math.max(neededCross, cs + 2f * mCross);
            }

            if (row) {
                c.x = originX + cursor + mMain;
                c.w = ms;
                c.y = originY + crossPos;
                c.h = cs;
            } else {
                c.y = originY + cursor + mMain;
                c.h = ms;
                c.x = originX + crossPos;
                c.w = cs;
            }
            // The slot is decided and the siblings are placed against it; an overhanging node may now grow past it.
            if (lay) {
                c.overhung = false;
                if (c.overhang()) {
                    overhang(c, ctx, tm);
                }
                layoutBox(c, ctx, tm);
            }
            cursor += 2f * mMain + ms + gap + extraGap;
        }
        return new float[]{used, neededCross};
    }

    /**
     * The main-axis size of each of {@code kids} in {@code availMain}: its fixed length, else its measured content
     * (0 for a grow child), then the free space shared out by grow factor. {@code crossPre} holds a column's
     * already-resolved child widths, which its children's heights are measured against; a row ignores it. Fills
     * {@code marginMain} with each child's main-axis margin.
     *
     * <p>Shared by {@link #place} and by {@link #measure} for a row, so a row's height is measured against the
     * very widths it will place its children at.
     *
     * <p>{@code scrolls} says the parent is a {@code Scroller} along this axis. Its room there is unbounded, so a
     * grow child's basis is its content rather than nothing: it fills the view when the content is shorter and is
     * its content's length when it is longer, which is the length that scrolls.
     *
     * <p><b>What holds a Scroller gives way.</b> Where the children ask for more than {@code availMain}, every
     * {@code AUTO} child gives up what it can, down to its <em>least</em> size: its measure with every Scroller in it
     * counted as nothing along the axes it scrolls ({@link #least}). Each gives the same share of what it can give,
     * so Scrollers give way in proportion to their content. This is CSS's {@code flex-shrink} with a min-content
     * floor (docs/plans/scrolling.md §2.1). A box with no Scroller or clipped box in it has nothing to give — its
     * least size is its size — so it holds; a Scroller wrapped in a content-sized box gives way through it.
     * A declared or grow child does not: a declared one said its size, and a grow one is already the room left.
     *
     * <p><b>What yields gives way first, in the order it said</b> ({@link Yield}): each order down to its least before
     * the next gives anything, and the Scrollers only what is still short after them.
     *
     * <p>{@code holds} says the parent scrolls along this axis ({@link #holdsAlong}), so its room there is unbounded
     * and nothing in it gives way: what does not fit is what it scrolls.
     */
    private static float[] mainSizes(List<RetainedNode> kids, float availMain, boolean row, boolean scrolls,
                                     boolean holds, float gap, float[] crossPre, float[] marginMain,
                                     LayoutContext ctx, Pass tm) {
        Axis main = row ? Axis.HORIZONTAL : Axis.VERTICAL;
        int count = kids.size();
        float[] basis = new float[count];
        float[] growF = new float[count];
        boolean[] auto = new boolean[count];
        float sumBasis = 0f;
        float sumGrow = 0f;
        for (int i = 0; i < count; i++) {
            RetainedNode c = kids.get(i);
            LayoutContext own = own(c, ctx);
            Length mainLen = row ? c.width() : c.height();
            float fixed = mainLen.resolve(own, availMain);
            basis[i] = fixed >= 0f ? fixed
                    : (mainLen.growFactor() > 0f && !scrolls ? 0f
                            : measure(c, main, ctx, tm, row ? -1f : crossPre[i]));
            growF[i] = mainLen.growFactor();
            auto[i] = fixed < 0f && growF[i] <= 0f;
            marginMain[i] = c.margin().scalarPx(own, availMain);
            sumBasis += basis[i] + 2f * marginMain[i];
            sumGrow += growF[i];
        }
        float free = availMain - sumBasis - gap * Math.max(0, count - 1);

        // Short of room: what each AUTO child can give, worked out only now, since a layout with room never asks.
        float[] slack = new float[count];
        float give = 0f;
        if (free < 0f && !holds) {
            free = -giveWay(kids, auto, basis, -free, availMain, ctx);
            float giveable = 0f;
            for (int i = 0; i < count; i++) {
                if (free < 0f && auto[i] && kids.get(i).yields() == null) {
                    float floor = least(kids.get(i), main, ctx, tm, row ? -1f : crossPre[i]);
                    slack[i] = Math.max(0f, basis[i] - floor);
                    giveable += slack[i];
                }
            }
            give = giveable > 0f ? Math.min(1f, -free / giveable) : 0f;
        }

        float[] mainSize = new float[count];
        for (int i = 0; i < count; i++) {
            mainSize[i] = basis[i] - slack[i] * give;
            if (sumGrow > 0f && free > 0f) {
                mainSize[i] += free * (growF[i] / sumGrow);
            }
        }
        return mainSize;
    }

    /**
     * Take {@code shortBy} px out of {@code basis} from the children that {@link Yield}, the lowest order first, each
     * order giving all it can before the next gives anything and sharing by what each can give. How much is still short.
     */
    private static float giveWay(List<RetainedNode> kids, boolean[] auto, float[] basis, float shortBy, float availMain,
                                 LayoutContext ctx) {
        long after = Long.MIN_VALUE;
        while (shortBy > 0f) {
            long order = Long.MAX_VALUE;
            float giveable = 0f;
            for (int i = 0; i < basis.length; i++) {
                Yield y = kids.get(i).yields();
                if (y == null || !auto[i] || y.order() <= after || y.order() > order) {
                    continue;
                }
                if (y.order() < order) {
                    order = y.order();
                    giveable = 0f;
                }
                giveable += slack(kids.get(i), y, basis[i], availMain, ctx);
            }
            if (order == Long.MAX_VALUE) {
                break;   // nobody left to give
            }
            if (giveable > 0f) {
                float give = Math.min(1f, shortBy / giveable);
                for (int i = 0; i < basis.length; i++) {
                    Yield y = kids.get(i).yields();
                    if (y != null && auto[i] && y.order() == order) {
                        basis[i] -= slack(kids.get(i), y, basis[i], availMain, ctx) * give;
                    }
                }
                shortBy = give < 1f ? 0f : shortBy - giveable;
            }
            after = order;
        }
        return Math.max(0f, shortBy);
    }

    /** What {@code c}, {@code size} px long, can give up before it is at the least it said. */
    private static float slack(RetainedNode c, Yield y, float size, float availMain, LayoutContext ctx) {
        return Math.max(0f, size - y.least().scalarPx(own(c, ctx), availMain));
    }

    /**
     * {@code size}, the {@link #least} of {@code c} along its parent's flow, or what it said it yields down to when that
     * is less: so what holds a row that yields gives way through it, as it does through a Scroller.
     */
    private static float yielded(RetainedNode c, Axis axis, float size, LayoutContext ctx) {
        Yield y = c.yields();
        Length along = axis == Axis.HORIZONTAL ? c.width() : c.height();
        return y == null || !(along instanceof Length.Auto) ? size : size - slack(c, y, size, 0f, ctx);
    }

    /**
     * Grow an {@linkplain RetainedNode#overhang() overhanging} node past the slot it was given, to what its content
     * needs, as far as the room it is in (docs/plans/scrolling.md §7.3). Its siblings were placed against the slot,
     * so nothing moves for it: it is drawn over them and hit first, which the renderer and {@code HitTest} do for any
     * node this marks {@code overhung}.
     *
     * <p>Text that wraps keeps the slot's width and grows down; anything else grows across first, and then down for
     * that width. Never smaller than the slot, so content that fits leaves the node exactly where it was. The room is
     * the window, narrowed by every ancestor that scrolls: past a scroller's box the node would be over the
     * scroller's neighbours while belonging to content that moves. A node that would cross the room's far edge moves
     * back inside it, and one larger than the room stops at it — what does not fit is the node's own to scroll.
     */
    private static void overhang(RetainedNode n, LayoutContext ctx, Pass tm) {
        float roomL = Float.NEGATIVE_INFINITY;
        float roomT = Float.NEGATIVE_INFINITY;
        float roomR = Float.POSITIVE_INFINITY;
        float roomB = Float.POSITIVE_INFINITY;
        RetainedNode root = n;
        for (RetainedNode a = n.parent; a != null; a = a.parent) {
            if (a.parent == null || holdsAlong(a, Axis.HORIZONTAL) || holdsAlong(a, Axis.VERTICAL)) {
                roomL = Math.max(roomL, a.x);
                roomT = Math.max(roomT, a.y);
                roomR = Math.min(roomR, a.x + a.w);
                roomB = Math.min(roomB, a.y + a.h);
            }
            root = a;
        }
        float roomW = Math.max(0f, roomR - roomL);
        float roomH = Math.max(0f, roomB - roomT);

        float w = n.w;
        if (fitted(n, Axis.HORIZONTAL, ctx) && !(n.hasText() && n.wrapsText())) {
            float across = n.hasText() ? widestLine(n, ctx, tm) : natural(n, Axis.HORIZONTAL, ctx, tm, -1f, false);
            w = Math.max(n.w, Math.min(roomW, across));
        }
        float h = n.h;
        if (fitted(n, Axis.VERTICAL, ctx)) {
            h = Math.max(n.h, Math.min(roomH, natural(n, Axis.VERTICAL, ctx, tm, w, false)));
        }
        if (w <= n.w + EPS && h <= n.h + EPS) {
            return;   // it fits its slot: nothing to grow, nothing to draw over
        }
        n.w = w;
        n.h = h;
        n.x = Math.max(roomL, Math.min(n.x, roomR - w));
        n.y = Math.max(roomT, Math.min(n.y, roomB - h));
        n.overhung = true;
        if (!root.overhangs().contains(n)) {
            root.overhangs().add(n);   // a scrolling parent places its children twice: once to measure, once offset
        }
    }

    /**
     * How wide an unwrapped text node is at its widest line, with its insets and its line-number gutter: what it grows
     * to across. Broken into lines by the same {@code lineSpans} the layout and the renderer use, so a field of many
     * short lines is as wide as the longest of them, not as all of them laid end to end.
     */
    private static float widestLine(RetainedNode n, LayoutContext ctx, Pass tm) {
        LayoutContext own = own(n, ctx);
        float widest = measureLines(n, 0f, own.emPx(), tm)[0];
        return widest + 2f * TextMetrics.resolveInsetX(own, n, n.w) + gutterWidth(n, own.emPx(), tm);
    }

    /**
     * Whether {@code n}'s size along {@code axis} is its own — declared in a fixed unit, or its content — rather than
     * its parent's: {@code FILL}, {@code grow}, a percentage, or a stretch across the parent. Only a fitted size is
     * one an overhang may grow past. A box its parent sized already has all the room the parent gives it, and growing
     * would cover the panes beside it: an editor filling its pane scrolls, and does not spread over the window.
     */
    private static boolean fitted(RetainedNode n, Axis axis, LayoutContext ctx) {
        Length len = axis == Axis.HORIZONTAL ? n.width() : n.height();
        if (!(len.basisFree(own(n, ctx)) || len instanceof Length.Auto)) {
            return false;
        }
        RetainedNode p = n.parent;
        boolean across = p != null && (p.direction() == Direction.ROW) == (axis == Axis.VERTICAL);
        return !across || !fillsCross(p, len, len.resolve(own(n, ctx), 0f));
    }

    /**
     * The least {@code n} can be along {@code axis}: its {@link #measure} with every Scroller in it, itself included,
     * counted as nothing along the axes it scrolls — a Scroller's content is what it scrolls, so none of it is a
     * size anything must make room for — and every {@code clip(true)} box counted as nothing, for the same reason:
     * its content is what it cuts off. Equal to the measure for a subtree with neither in it.
     */
    private static float least(RetainedNode n, Axis axis, LayoutContext ctx, Pass tm, float knownWidth) {
        return measure(n, axis, ctx, tm, knownWidth, true);
    }

    /** Whether {@code n} is a {@code Scroller} that scrolls along {@code axis}. */
    private static boolean scrollsAlong(RetainedNode n, Axis axis) {
        return n.scroller() && (axis == Axis.HORIZONTAL ? n.scrollXAllowed() : n.scrollYAllowed());
    }

    /**
     * Whether {@code n} said it scrolls along {@code axis} — a Scroller, or a box that declared {@code scroll} there
     * — so its room along it is unbounded and nothing in it gives way. An undeclared box does not count: the old
     * model scrolls one only if something is still left over once what it holds has given what it can.
     */
    private static boolean holdsAlong(RetainedNode n, Axis axis) {
        return axis == Axis.HORIZONTAL ? n.scrollXDeclared() && n.scrollXAllowed()
                : n.scrollYDeclared() && n.scrollYAllowed();
    }

    /**
     * A text leaf's own viewport, content extent and overflow — the same job {@link #layoutBox} does for a
     * container, for the one leaf kind that has content of its own.
     *
     * <p>Only <b>unwrapped</b> text can overflow horizontally: wrapping means there is nothing to the right of a
     * line to scroll to, so {@code scrollXAllowed} is already false there. The view and content it records are what a
     * field's {@code ScrollSource} publishes, so a bar docked inside the field shows the text's own scroll.
     */
    private static void layoutTextLeaf(RetainedNode n, LayoutContext ctx, Pass tm) {
        float px = n.textSizePx;
        float lineH = tm.nodeIntrinsic(n, Axis.VERTICAL, px);
        float pad = n.textPadXPx;      // resolved in layoutBox, just above
        float padY = TextMetrics.padY(n);
        // The gutter is resolved before anything measures: it narrows the text area, so it decides the wrap, which
        // decides the line count, which is what the gutter is wide enough to number. Sized from the *hard* line
        // count, which wrapping cannot change — so that is a dependency, not a cycle.
        float gutter = gutterWidth(n, n.textSizePx, tm);
        n.gutterPx = gutter;
        // A text node reserves no strip for a scrollbar: a field's bar is a float docked inside its edge, and the text
        // stops short of the band it keeps clear (Dock), like a find bar's at the top (docs/plans/scrolling.md §7.3).
        // A bar that comes and goes with the overflow (Scrollbar.collapsing) re-wraps the text a frame later, and only
        // ever taller, so it settles.
        Dock.Bands bands = docks(n, ctx, tm);
        float boxW = Math.max(1f, TextMetrics.contentWidth(n) - gutter - Math.max(0f, bands.right - pad));
        float top = Math.max(padY, bands.top);
        float boxH = Math.max(0f, n.h - top - Math.max(padY, bands.bottom));

        float[] lines = measureLines(n, boxW, px, tm);
        boolean overY = n.scrollYAllowed() && n.multiline() && lines[1] * lineH > boxH + EPS;
        boolean overX = n.scrollXAllowed() && lines[0] > boxW + EPS;
        // A one-line label that asks to be cut is drawn shorter rather than past its edge (Ellipsis): cut here, at the
        // width just settled, and its line broken again over the string that is drawn.
        n.cutText = null;
        if (n.ellipsis() != null && !n.editable() && !n.wrapsText() && n.hardLineCount() == 1
                && lines[0] > boxW + EPS) {
            lines[0] = cut(n, boxW, px, tm, lines[0]);
            overX = n.scrollXAllowed() && lines[0] > boxW + EPS;
        }

        n.overflowX = overX;
        n.overflowY = overY;
        n.scrollbarPx = 0f;
        // The viewport is the *text area*: inset by the padding the metrics use, less the bands docked floats keep
        // clear. Keeping it in that space is what lets scrollX/scrollY, a bar's range and the caret metrics all be
        // expressed against the same rectangle.
        n.viewX = n.x + pad + gutter;
        n.viewY = n.y + top;
        n.viewW = Math.max(0f, boxW);
        n.viewH = Math.max(0f, boxH);
        n.contentW = lines[0];
        n.contentH = lines[1] * lineH;

        // A text leaf with a floating child is a leaf in *flow*, not a leaf — the same distinction the empty-box
        // case above draws. Its glyphs are its content and a float takes nothing from them, so a field can carry
        // its own chrome anchored to its own box (a find bar) without a wrapper the application has to know about.
        placeFloating(n, ctx, tm);
    }

    /**
     * Cut {@code n}'s text to {@code room} px where its {@link RetainedNode#ellipsis} says, setting what is drawn and
     * its line; the drawn width. A measurer with no glyph metrics cuts nothing, and {@code widest} stands.
     */
    private static float cut(RetainedNode n, float room, float px, Pass tm, float widest) {
        String s = n.textString();
        Styling style = Styling.of(n);
        float[] adv = tm.nodeAdvances(n, s, px);
        float[] mark = tm.caretAdvances(style, dev.vexelray.gui.core.text.Ellipsis.MARK, px);
        if (adv == null || mark == null) {
            return widest;
        }
        String cut = n.ellipsis().cut(s, adv, mark[mark.length - 1], room);
        n.cutText = cut;
        n.lineSpans = tm.lineSpans(style, cut, 0f, px);
        float[] drawn = tm.caretAdvances(style, cut, px);
        return drawn[drawn.length - 1];
    }

    /**
     * Width of {@code n}'s line-number gutter, or 0 when it has none: wide enough for the highest hard-line
     * number, plus a gap either side. Uses the digit advance rather than a guess, so it is right at any text size.
     */
    private static float gutterWidth(RetainedNode n, float px, Pass tm) {
        if (!n.lineNumbers()) {
            return 0f;
        }
        float[] zero = tm.caretAdvances(Styling.base(n), "0", px);
        float digitW = zero != null && zero.length > 1 ? zero[1] : px * 0.6f;
        int digits = Integer.toString(Math.max(1, n.hardLineCount())).length();
        return digits * digitW + 2f * n.gutterPadPx;
    }

    /**
     * {@code {widestLinePx, lineCount}} for a text node at {@code textW}, measured through the same
     * {@code lineSpans} seam the compute phase and the renderer use — so the overflow decision, the height the
     * node is given, and the lines actually drawn cannot disagree.
     */
    private static float[] measureLines(RetainedNode n, float textW, float px, Pass tm) {
        String s = n.textString();
        if (s == null || s.isEmpty()) {
            n.lineSpans = null;
            return new float[]{0f, 1f};
        }
        var spans = tm.nodeLines(n, s, n.wrapsText() ? textW : 0f, px);
        n.lineSpans = spans;   // the one break-up of this text; the compute phase reads it rather than redoing it
        float[] adv = tm.nodeAdvances(n, s, px);
        float widest = 0f;
        if (adv == null) {
            widest = Math.max(0f, tm.nodeIntrinsic(n, Axis.HORIZONTAL, px));   // no glyph metrics: whole-run estimate
        } else {
            for (var span : spans) {
                widest = Math.max(widest, adv[span.end()] - adv[span.start()]);
            }
        }
        return new float[]{widest, Math.max(1, spans.size())};
    }

    /**
     * The children that take part in the flex flow. A hidden child is not placed, not measured and not counted
     * toward gaps or overflow -- it occupies no space at all, rather than occupying space invisibly. A
     * <b>floating</b> child is likewise out of the flow — it takes no space and adds no overflow — but unlike a
     * hidden one it is very much laid out: {@link #placeFloating} sizes and positions it after the flow settles.
     *
     * <p>A hidden child's rect is zeroed so nothing downstream reads last frame geometry for a node that is no
     * longer shown; everything else about it survives untouched, which is the whole point of hiding rather than
     * removing.
     */
    private static List<RetainedNode> flowChildren(RetainedNode n) {
        for (RetainedNode c : n.children) {
            if (!c.visible() || c.floating()) {
                List<RetainedNode> shown = new java.util.ArrayList<>(n.children.size());
                for (RetainedNode k : n.children) {
                    if (!k.visible()) {
                        k.x = 0f;
                        k.y = 0f;
                        k.w = 0f;
                        k.h = 0f;
                    } else if (!k.floating()) {
                        shown.add(k);
                    }
                }
                return shown;
            }
        }
        return n.children;   // the common case allocates nothing
    }

    /**
     * Size and place {@code n}'s floating children, after the flow has settled. A floating child is sized to its
     * own width/height props when fixed, to the parent's extent when it said {@link Length#FILL}, and otherwise to
     * its intrinsic content, capped at the parent; its offsets resolve against the parent's border box and are
     * clamped so the whole node stays inside it — a menu opened near an edge slides in rather than cropping.
     * Scroll deliberately does not move it: a floating node is anchored to the parent's frame, not its content.
     *
     * <p><b>{@code FILL} means the parent out of flow, not intrinsic content.</b> The other flex keywords really do
     * lose their meaning here — {@code AUTO} is intrinsic by definition, and {@code grow} is a share of leftover
     * space among siblings a float has none of — but {@code FILL} is "take all there is", and out of flow what
     * there is is the parent box, with no distribution to compute and nothing ambiguous about it. Collapsing it to
     * content instead made every overlay that wanted to cover its parent restate the size in some other basis:
     * {@code ModalScrim} says {@code vw(100)/vh(100)}, which is only right because its parent is the root, and a
     * tab page lifted out of flow for a crossfade would have had to say {@code percent(100)} and put {@code FILL}
     * back afterwards. Two workarounds for one missing meaning is the sign it was missing rather than undefined.
     */
    private static void placeFloating(RetainedNode n, LayoutContext ctx, Pass tm) {
        for (RetainedNode c : n.children) {
            if (c.visible() && c.floating() && !c.docked()) {
                placeFloat(n, c, ctx, tm);
            }
        }
    }

    /**
     * Place {@code n}'s visible docked floats, and answer how far in from each edge they reach — the bands its
     * content stops short of ({@link Dock}). Placed before the flow rather than after it, because the flow is what
     * the bands move; a float's size and place depend only on the parent's box, so nothing is lost.
     */
    private static Dock.Bands docks(RetainedNode n, LayoutContext ctx, Pass tm) {
        Dock.Bands bands = new Dock.Bands();
        for (RetainedNode c : n.children) {
            if (c.visible() && c.docked()) {
                placeFloat(n, c, ctx, tm);
                c.dockEdge().reserve(bands, n, c);
            }
        }
        return bands.clampTo(n);
    }

    /** Size and place one floating child {@code c} against {@code n}'s border box, then lay out its subtree. */
    private static void placeFloat(RetainedNode n, RetainedNode c, LayoutContext ctx, Pass tm) {
        if (c.lifted) {
            // Replaced, and fading out where it stood: the rectangle it had, unclamped, since its parent may already
            // be the size of what replaced it (Reconciler.liftReplaced).
            c.w = c.liftedW;
            c.h = c.liftedH;
            c.x = n.x + c.liftedX;
            c.y = n.y + c.liftedY;
            layoutBox(c, ctx, tm);
            return;
        }
        LayoutContext own = own(c, ctx);
        float w = c.width().resolve(own, n.w);
        if (w < 0f) {
            w = c.width() instanceof Length.FillT ? n.w : measure(c, Axis.HORIZONTAL, ctx, tm);
        }
        w = Math.min(Math.max(0f, w), n.w);
        float h = c.height().resolve(own, n.h);
        if (h < 0f) {
            h = c.height() instanceof Length.FillT ? n.h : measure(c, Axis.VERTICAL, ctx, tm, w);
        }
        h = Math.min(Math.max(0f, h), n.h);
        c.w = w;
        c.h = h;
        float askX = c.floatX().scalarPx(own, n.w);
        float askY = c.floatY().scalarPx(own, n.h);
        KeepClear clear = c.keepClear();
        if (clear != null) {
            float[] at = clear.place(askX, askY, w, h, n.w, n.h, own);
            c.x = n.x + at[0];
            c.y = n.y + at[1];
        } else {
            c.x = n.x + clamp(askX, 0f, Math.max(0f, n.w - w));
            c.y = n.y + clamp(askY, 0f, Math.max(0f, n.h - h));
        }
        layoutBox(c, ctx, tm);
    }

    /**
     * The smallest window {@code root}'s frame can hold its chrome in: what its visible <b>docked</b> floats — a title
     * bar, a status bar — need at their {@link #least} size, edge by edge ({@link Dock#floor}). Width and height, in
     * px.
     *
     * <p><b>Docked floats only, because they are what is anchored to the window.</b> The root's flow is laid out on a
     * canvas that may be larger than the window and scrolls ({@code Gui.minSize}), so nothing in it is ever cut off by
     * a narrow window; a docked bar is laid out on the window itself, so a window narrower than the bar's least size
     * lays its trailing controls out past the edge. An undocked float (a menu, a tooltip) is transient and sets no
     * floor.
     *
     * <p>The least size is the one a row already gives way to: clipped boxes and Scrollers count as their inset,
     * so a title bar that clips its identity zone needs only its window controls and whatever does not clip. A bar
     * declares its minimum by how it is built, not by a number it reports.
     */
    public static float[] frameFloor(RetainedNode root, LayoutContext ctx, TextMeasurer measurer) {
        Pass tm = new Pass(measurer, true, false, false);   // its context is the window's: nothing to keep
        Dock.Floor floor = new Dock.Floor();
        if (root != null) {
            LayoutContext in = inner(root, ctx);
            for (RetainedNode c : root.children) {
                if (c.visible() && c.docked()) {
                    LayoutContext own = own(c, in);
                    float w = least(c, Axis.HORIZONTAL, in, tm, -1f);
                    float h = least(c, Axis.VERTICAL, in, tm, w);
                    c.dockEdge().floor(floor, Math.max(0f, c.floatX().scalarPx(own, 0f)),
                            Math.max(0f, c.floatY().scalarPx(own, 0f)), w, h);
                }
            }
        }
        return new float[] {floor.width(), floor.height()};
    }

    /**
     * How many scrollbar thicknesses a container's content box must be along an axis before it scrolls there without
     * having been asked to: a minimum-length thumb (two thicknesses) plus as much again to travel.
     */
    static final float SENSIBLE_SCROLL = 4f;

    /** Scrollbar thickness in px — scales with the root em so it tracks zoom/DPI like everything else. */
    private static float scrollbarThickness(LayoutContext ctx) {
        return 0.85f * emBasis(ctx);
    }

    private static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    /**
     * Intrinsic border-box size of {@code n} along {@code axis}: a fixed length if one is set in a basis-free unit
     * (em/rem/dp/vw/vh), otherwise content — text metrics for a text node, or the children's sizes for a box — plus
     * the node's own border + padding. Percent/Auto/Fill/Grow have no intrinsic basis here, so they measure to
     * content. Always ≥ 0.
     */
    public static float measure(RetainedNode n, Axis axis, LayoutContext ctx, TextMeasurer tm) {
        return measure(n, axis, ctx, Pass.of(tm), -1f, false);
    }

    private static float measure(RetainedNode n, Axis axis, LayoutContext ctx, Pass tm) {
        return measure(n, axis, ctx, tm, -1f, false);
    }

    /**
     * As {@link #measure(RetainedNode, Axis, LayoutContext, TextMeasurer)}, but with the node's already-resolved
     * <b>border-box width</b> when the caller knows it ({@code -1} when it does not). Measuring a text node's
     * height without it can only assume one line; with it, wrapped text reports its true height.
     */
    public static float measure(RetainedNode n, Axis axis, LayoutContext ctx, TextMeasurer tm, float knownWidth) {
        return measure(n, axis, ctx, Pass.of(tm), knownWidth, false);
    }

    private static float measure(RetainedNode n, Axis axis, LayoutContext ctx, Pass tm, float knownWidth) {
        return measure(n, axis, ctx, tm, knownWidth, false);
    }

    /** The measure, or with {@code least} the {@link #least} size: Scrollers counted as nothing where they scroll. */
    private static float measure(RetainedNode n, Axis axis, LayoutContext ctx, Pass tm, float knownWidth,
                                 boolean least) {
        tm.measured++;
        // Asked before, in this pass: a pass measures each child up to three times per container (place's passes), and
        // each measure of a box recurses, so without this the cost grows with depth (incremental-layout.md §S3).
        byte kind = Measures.kind(axis, least);
        Measures cached = n.measures;
        if (tm.cache && cached != null) {
            float v = cached.get(tm.id, tm.incremental && !n.needsLayout && !n.childNeedsLayout, ctx, kind,
                    knownWidth);
            if (!Float.isNaN(v)) {
                tm.measureHits++;
                return v;
            }
        }
        Length along = axis == Axis.HORIZONTAL ? n.width() : n.height();
        LayoutContext own = own(n, ctx);
        float v = along.basisFree(own) ? Math.max(0f, along.resolve(own, 0f))
                : natural(n, axis, ctx, tm, knownWidth, least);
        if (tm.cache) {
            if (cached == null) {
                cached = new Measures();
                n.measures = cached;
            }
            cached.put(tm.id, ctx, kind, knownWidth, v);
        }
        return v;
    }

    /**
     * What {@code n}'s content needs along {@code axis}, whatever size it declared: text metrics for a text node, the
     * children for a box, plus border and padding. {@link #measure} without the declaration; what an
     * {@linkplain RetainedNode#overhang() overhanging} node grows to.
     */
    private static float natural(RetainedNode n, Axis axis, LayoutContext ctx, Pass tm, float knownWidth,
                                 boolean least) {
        LayoutContext own = own(n, ctx);
        Length padAxis = axis == Axis.HORIZONTAL ? n.paddingX() : n.paddingY();
        float inset = n.borderWidth().scalarPx(own, 0f) + padAxis.scalarPx(own, 0f);
        if (least && (scrollsAlong(n, axis) || n.clip())) {
            // What it holds along here is what it scrolls, or what it cuts off, not room it needs (CSS: a box whose
            // overflow is not visible has a min-content floor of nothing).
            return 2f * inset;
        }
        if (n.hasText()) {
            float textPx = own.emPx();
            // An editable node adds its caret gutter, so an auto-sized field measures to a width its text
            // actually fits in — the same invariant the label case gets from the inset being border+padding
            // alone. (Unclamped: the narrow-node clamp needs the final width, and over-reporting by the clamped
            // sliver is safe where under-reporting would re-open the wrap-inside-the-last-word bug.)
            float gutter = !n.editable() ? 0f
                    : (axis == Axis.HORIZONTAL ? TextMetrics.PAD_X : TextMetrics.PAD_Y).scalarPx(own, 0f);
            float size = axis == Axis.VERTICAL && knownWidth >= 0f
                    ? textBlockHeight(n, knownWidth, textPx, own, tm)
                    : tm.nodeIntrinsic(n, axis, textPx) + 2f * gutter;
            return Math.max(0f, size) + 2f * inset;
        }
        List<RetainedNode> kids = flowChildren(n);
        if (kids.isEmpty()) {
            return 2f * inset;
        }
        LayoutContext in = inner(n, ctx);
        Axis mainAxis = n.direction() == Direction.ROW ? Axis.HORIZONTAL : Axis.VERTICAL;
        // A box inside a known width knows its content width (that width less its own inset), so text nested a
        // level down still measures height-for-width. A column hands the content width to every child; a row
        // shares it out first, exactly as place will, and measures each child's height at its share — so a
        // title wrapping beside an icon makes the row as tall as the title, not one line tall.
        float contentWidth = knownWidth >= 0f
                ? Math.max(0f, knownWidth - 2f * n.borderWidth().scalarPx(own, 0f)
                        - 2f * n.paddingX().scalarPx(own, 0f))
                : -1f;
        float childWidth = mainAxis == Axis.VERTICAL ? contentWidth : -1f;
        if (axis == Axis.VERTICAL && mainAxis == Axis.HORIZONTAL && contentWidth >= 0f) {
            float[] marginMain = new float[kids.size()];
            float[] widths = mainSizes(kids, contentWidth, true, scrollsAlong(n, Axis.HORIZONTAL),
                    holdsAlong(n, Axis.HORIZONTAL),
                    n.gap().scalarPx(own, knownWidth), null, marginMain, in, tm);
            float max = 0f;
            for (int i = 0; i < kids.size(); i++) {
                RetainedNode c = kids.get(i);
                max = Math.max(max, measure(c, axis, in, tm, Math.max(0f, widths[i]), least)
                        + 2f * c.margin().scalarPx(own(c, in), 0f));
            }
            return max + 2f * inset;
        }
        if (axis == mainAxis) {
            float gap = n.gap().scalarPx(own, 0f);
            float sum = gap * Math.max(0, kids.size() - 1);
            for (RetainedNode c : kids) {
                float size = measure(c, axis, in, tm, childWidth, least);
                sum += (least ? yielded(c, axis, size, in) : size) + 2f * c.margin().scalarPx(own(c, in), 0f);
            }
            return sum + 2f * inset;
        }
        float max = 0f;
        for (RetainedNode c : kids) {
            max = Math.max(max, measure(c, axis, in, tm, childWidth, least)
                    + 2f * c.margin().scalarPx(own(c, in), 0f));
        }
        return max + 2f * inset;
    }

    /**
     * How tall a text node's content is at a border-box width of {@code nodeW}: its wrapped line count times the
     * line height. Line breaking goes through {@code TextMeasurer.lineSpans} — the same seam the compute phase
     * and the renderer use — so the height a node is given always matches the lines that end up drawn in it.
     */
    private static float textBlockHeight(RetainedNode n, float nodeW, float textPx, LayoutContext own,
                                         Pass tm) {
        float lineH = tm.nodeIntrinsic(n, Axis.VERTICAL, textPx);
        String s = n.textString();
        if (s == null || s.isEmpty()) {
            return lineH;   // an empty field is still one line tall
        }
        // Measure runs before this node's own layoutBox, so the insets are resolved here from its context rather
        // than read off the node — same Lengths, same numbers, just not yet stored.
        float wrapWidth = n.wrapsText() ? TextMetrics.contentWidth(own, n, nodeW) : 0f;
        int lineCount = Math.max(1, tm.nodeLines(n, s, wrapWidth, textPx).size());
        // An editable field's text sits inside a vertical caret gutter, so an auto-sized one must be tall enough
        // for both; a label is the block itself. Border and declared padding are the caller's to add — this is
        // content height only.
        float gutterY = n.editable() ? TextMetrics.PAD_Y.scalarPx(own, nodeW) : 0f;
        return lineCount * lineH + 2f * gutterY;
    }

    /**
     * The cross-axis size {@code c} will take inside {@code parent}. Extracted so a column can resolve it before
     * the main-axis basis loop (text height depends on it) and reuse the identical value when placing.
     *
     * <p>Two Scroller rules land here (docs/plans/scrolling.md §2.1): a child stretched across an axis its
     * Scroller parent scrolls is at least its content's width, and a child that is not stretched gives way to the
     * cross extent it is given, down to its {@link #least} size.
     */
    private static float crossSize(RetainedNode parent, RetainedNode c, float availCross, LayoutContext ctx,
                                   Pass tm, boolean column) {
        LayoutContext own = own(c, ctx);
        float mCross = c.margin().scalarPx(own, availCross);
        float availC = Math.max(0f, availCross - 2f * mCross);
        Length crossLen = column ? c.width() : c.height();
        float crossFixed = crossLen.resolve(own, availCross);
        Axis crossAxis = column ? Axis.HORIZONTAL : Axis.VERTICAL;
        if (fillsCross(parent, crossLen, crossFixed)) {
            return scrollsAlong(parent, crossAxis) ? Math.max(availC, measure(c, crossAxis, ctx, tm)) : availC;
        }
        float size = Math.max(0f, crossFixed >= 0f ? crossFixed : measure(c, crossAxis, ctx, tm));
        return crossFixed < 0f && size > availC && !holdsAlong(parent, crossAxis)
                ? Math.max(availC, least(c, crossAxis, ctx, tm, -1f)) : size;
    }

    /**
     * Whether a child takes its parent's whole cross extent: always under {@link AlignItems#STRETCH} when its cross
     * size is not fixed, and under any alignment when it said {@link Length#FILL}.
     *
     * <p><b>{@code FILL} means "take all there is" on either axis</b>, the argument {@link #placeFloating} makes for
     * floats. On the cross axis there is no leftover to share, so {@code grow} still has no meaning there; but all
     * there is, is the parent's cross extent, and alignment has nothing to place in a child that fills it. Reading
     * it as intrinsic under {@code CENTER} gave a title bar whose window buttons, declared {@code height(FILL)},
     * hovered as a letterbox inside the bar, and a caption — the drag region — shorter than the bar it is.
     */
    private static boolean fillsCross(RetainedNode parent, Length crossLen, float crossFixed) {
        return crossFixed < 0f && (parent.alignItems() == AlignItems.STRETCH || crossLen instanceof Length.FillT);
    }

    /** The pixel value of one root em: {@code rootEmPx · zoom · dpi} — the basis for a percent text size. */
    private static float emBasis(LayoutContext ctx) {
        return ctx.remPx();
    }

    /**
     * The context {@code n}'s own lengths resolve in: {@code root}, in the theme {@code n} is in, with one em being
     * {@code n}'s text size. Every length that belongs to a node (its size, margin, padding, border, gap, corner,
     * offsets) resolves in this one, which is what makes {@link Length#em} the node's own em and a theme's step the
     * node's theme's; whatever only the layout itself sizes, the scrollbar, stays on the root. {@code root} is always a
     * root context — the tree's, or the one the subtree {@code n} is in was put in — never another node's: the text
     * size itself resolves against it, so an em text size is the root's em and not a parent's.
     *
     * <p>Cached on the node and rebuilt only when the root, the theme or the text size changed, so a layout that
     * changes none of them allocates nothing here.
     */
    private static LayoutContext own(RetainedNode n, LayoutContext root) {
        LayoutContext at = inner(n, root);
        float em = Math.max(1f, n.textSize().scalarPx(at, emBasis(at)));
        LayoutContext c = n.layoutCtx;
        if (c == null || c.emPx() != em || !c.sameRoot(at)) {
            c = at.withEm(em);
            n.layoutCtx = c;
        }
        return c;
    }

    /**
     * The root context {@code n}'s subtree resolves in when the one around it is {@code root}: {@code root} itself for
     * a node that puts its subtree in no theme of its own, else {@code root} in that theme ({@code Node.theme}). What
     * {@code n}'s children are laid out in, and what {@link #own} resolves {@code n} in.
     *
     * <p>Cached on the node and rebuilt only when the root or the theme it derives changed, so a layout that changes
     * neither allocates nothing here; and a node with no theme of its own costs one map lookup.
     */
    private static LayoutContext inner(RetainedNode n, LayoutContext root) {
        if (!n.scopesTheme()) {
            return root;
        }
        dev.vexelray.gui.core.style.Theme theme = n.themeIn(root.theme());
        LayoutContext c = n.innerCtx;
        if (c == null || c.emPx() != root.emPx() || !c.sameRootIn(root, theme)) {
            c = root.withTheme(theme);
            n.innerCtx = c;
        }
        return c;
    }
}
