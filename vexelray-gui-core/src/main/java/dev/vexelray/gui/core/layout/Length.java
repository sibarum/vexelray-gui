package dev.vexelray.gui.core.layout;

/**
 * A size along one axis, resolved to pixels only at layout time. Deliberately <b>no pixel unit</b>: sizes are
 * expressed relative to the root em, the viewport, or the containing box, so a UI scales with font size, zoom, DPI
 * and window size instead of being pinned to device pixels.
 *
 * <p>Fixed units resolve to a concrete pixel basis:
 * <ul>
 *   <li>{@link Rem} — {@code v · rootEmPx · zoom · dpi}: the root, the same on every node</li>
 *   <li>{@link Em} — {@code v ·} the node's own resolved text size, so a node that sets {@code textSize(rem(2))}
 *       has an em twice the root's. No cascade: text size is not inherited, so an em is never a parent's. A text
 *       size given in em resolves against the root, since it is what defines the node's em; and outside layout,
 *       with no node in hand, an em is the root em</li>
 *   <li>{@link Dp} — {@code v · dpi}: density, but not zoom</li>
 *   <li>{@link Vw} / {@link Vh} — {@code v/100 · viewport width/height}</li>
 *   <li>{@link Percent} — {@code v/100 · basis}, where the basis is supplied by the caller (for width/height it is
 *       the parent's content extent along that axis; for padding/border/gap/corner/elevation it is the node's own
 *       border-box width; for a margin it is the parent's content extent along the main axis; for
 *       {@code floatAt} it is the parent's border-box width for x and height for y; for text size it is the
 *       root em)</li>
 * </ul>
 * The flex keywords carry no fixed size: {@link #AUTO} means "size to intrinsic content"; {@link #FILL} takes all
 * remaining main-axis space (grow 1); {@link Grow} takes remaining space weighted by its factor. For scalar
 * properties (padding, margin, border, gap, corner, text size) the flex keywords are meaningless and resolve to 0.
 */
public interface Length {

    /** The node's own text size. For what follows a node's text: its padding, its gaps, an icon beside it. */
    record Em(float v) implements Length {
        @Override
        public float resolve(LayoutContext ctx, float basisPx) {
            return v * ctx.emPx();
        }

        @Override
        public boolean basisFree(LayoutContext ctx) {
            return true;
        }
    }

    /** The root em. For what is the same size whatever text sits in it. */
    record Rem(float v) implements Length {
        @Override
        public float resolve(LayoutContext ctx, float basisPx) {
            return v * ctx.remPx();
        }

        @Override
        public boolean basisFree(LayoutContext ctx) {
            return true;
        }
    }

    /**
     * Density-independent pixels: {@code v · dpi}, honouring display density but <b>not</b> zoom. One dp is one
     * pixel at density 1.
     *
     * <p>This is not a pixel unit sneaking back in. §6's rule was doing two jobs at once — never pin to the device
     * grid, <em>and</em> scale with the user's zoom — and those are separable. {@code Dp} keeps the first, which is
     * the one whose violation breaks a UI on a dense display, and opts out of the second. Same distinction as
     * Android's {@code dp} vs {@code sp}.
     *
     * <p><b>For chrome that is not proportional to text</b>: card padding, gaps between panels, margins,
     * separators. Zoom is a request to make <em>content</em> legible, and tripling the frame around the content to
     * match means the user sees less of what they zoomed in to read. Text is the other case entirely — anything
     * sizing or containing glyphs stays in {@link Rem} or {@link Em}, or at 3× you get triple-height text inside an unchanged
     * inset, nearly touching its border.
     */
    record Dp(float v) implements Length {
        @Override
        public float resolve(LayoutContext ctx, float basisPx) {
            return v * ctx.dpi();   // density only: no root em, and deliberately no zoom
        }

        @Override
        public boolean basisFree(LayoutContext ctx) {
            return true;
        }
    }

    /** Percentage of a caller-supplied basis (see the interface doc for which basis applies where). */
    record Percent(float v) implements Length {
        @Override
        public float resolve(LayoutContext ctx, float basisPx) {
            return v / 100f * basisPx;
        }
    }

    record Vw(float v) implements Length {
        @Override
        public float resolve(LayoutContext ctx, float basisPx) {
            return v / 100f * ctx.viewportW();
        }

        @Override
        public boolean basisFree(LayoutContext ctx) {
            return true;
        }
    }

    record Vh(float v) implements Length {
        @Override
        public float resolve(LayoutContext ctx, float basisPx) {
            return v / 100f * ctx.viewportH();
        }

        @Override
        public boolean basisFree(LayoutContext ctx) {
            return true;
        }
    }

    /**
     * {@code of}, {@code factor} times over: {@code factor · of}. For a size that keeps its proportion to another
     * whatever the other turns out to be, which is what a size read from the theme needs when a widget's own size
     * is a fraction of a step rather than a step: a badge's text at {@code Type.BODY.times(0.6875f)} is that fraction of
     * whatever the theme's body text is.
     *
     * <p>Exact against a unit: {@code rem(1).times(k)} resolves to the same float as {@code rem(k)}, bit for bit, since
     * both are {@code k · remPx}; so a widget literal written as a fraction of a step whose value is one unit draws
     * where the literal drew. A flex keyword stays one: {@code AUTO.times(2)} is still the layout's to decide.
     */
    record Scaled(Length of, float factor) implements Length {
        @Override
        public float resolve(LayoutContext ctx, float basisPx) {
            float px = of.resolve(ctx, basisPx);
            return px == FLEX ? FLEX : factor * px;
        }

        @Override
        public boolean basisFree(LayoutContext ctx) {
            return of.basisFree(ctx);
        }
    }

    /**
     * {@code of} less {@code by}, never below zero. For a corner concentric with another: the inner one is the outer
     * radius less the inset between them, so the two curves run parallel — a relation, not a value, so a theme that
     * squares the outer corner squares the inner one too ({@code Shape.LARGE.less(inset)}). Both resolve in the same
     * context and basis. A flex keyword on either side leaves the decision to the layout ({@link #FLEX}).
     */
    record Less(Length of, Length by) implements Length {
        @Override
        public float resolve(LayoutContext ctx, float basisPx) {
            float outer = of.resolve(ctx, basisPx);
            float inset = by.resolve(ctx, basisPx);
            return outer == FLEX || inset == FLEX ? FLEX : Math.max(0f, outer - inset);
        }

        @Override
        public boolean basisFree(LayoutContext ctx) {
            return of.basisFree(ctx) && by.basisFree(ctx);
        }
    }

    /**
     * {@code v}, but never less than {@code floor}: the larger of two fixed lengths. For a box that holds both text
     * and chrome — a title bar that grows with its zoomed labels but never gets shorter than the window controls it
     * also holds. A flex keyword on either side leaves the decision to the layout ({@link #FLEX}): "at least AUTO" has
     * no size to compare.
     */
    record AtLeast(Length floor, Length v) implements Length {
        @Override
        public float resolve(LayoutContext ctx, float basisPx) {
            float min = floor.resolve(ctx, basisPx);
            float px = v.resolve(ctx, basisPx);
            return min == FLEX || px == FLEX ? FLEX : Math.max(min, px);
        }
    }

    /** Flex-grow weight; basis 0, shares remaining main-axis space in proportion to {@code factor}. */
    record Grow(float factor) implements Length {
        @Override
        public float resolve(LayoutContext ctx, float basisPx) {
            return FLEX;
        }

        @Override
        public float growFactor() {
            return Math.max(0f, factor);
        }
    }

    /** Size to intrinsic content (grow 0). */
    record Auto() implements Length {
        @Override
        public float resolve(LayoutContext ctx, float basisPx) {
            return FLEX;
        }
    }

    /** Take all remaining main-axis space (equivalent to {@code Grow(1)}). */
    record FillT() implements Length {
        @Override
        public float resolve(LayoutContext ctx, float basisPx) {
            return FLEX;
        }

        @Override
        public float growFactor() {
            return 1f;
        }
    }

    Length AUTO = new Auto();
    Length FILL = new FillT();
    /** Zero size — the default for padding, margin, border, gap and corner. */
    Length ZERO = new Rem(0f);

    static Length em(float v) {
        return new Em(v);
    }

    static Length rem(float v) {
        return new Rem(v);
    }

    /** Density-independent pixels — honours DPI, ignores zoom. See {@link Dp} for when to reach for it. */
    static Length dp(float v) {
        return new Dp(v);
    }

    /** A percentage (0..100+) of the relevant basis; see the interface doc. */
    static Length percent(float v) {
        return new Percent(v);
    }

    static Length vw(float v) {
        return new Vw(v);
    }

    static Length vh(float v) {
        return new Vh(v);
    }

    /** {@code v}, but never less than {@code floor}; see {@link AtLeast}. */
    static Length atLeast(Length floor, Length v) {
        return new AtLeast(floor, v);
    }

    static Length grow(float factor) {
        return new Grow(factor);
    }

    /**
     * What {@link #resolve} answers for a length that carries no fixed size: the flex keywords, whose pixel width
     * is not theirs to decide. Named rather than written as {@code -1} at each end, because a caller testing for
     * it is asking "did this defer to the layout?" and not "is this negative?".
     */
    float FLEX = -1f;

    /**
     * Resolve a fixed length to pixels against {@code ctx} and {@code basisPx}, or return {@link #FLEX} for the
     * flex keywords (Auto/Fill/Grow) so the layout decides. {@link Percent} uses {@code basisPx}; pass {@code 0}
     * when no basis is available (e.g. during intrinsic measure) and a percent resolves to 0.
     *
     * <p>Every length answers this itself. It was one switch over every implementation, which is dispatch written
     * by hand and the reason the interface had to stay sealed — a length an application defined could not be
     * resolved, because the switch would not have had a case for it.
     */
    float resolve(LayoutContext ctx, float basisPx);

    /**
     * Resolve to pixels for a <b>scalar</b> property (padding/margin/border/gap/corner/text size): fixed units
     * resolve as usual (never negative), and the flex keywords — meaningless here — resolve to 0.
     */
    default float scalarPx(LayoutContext ctx, float basisPx) {
        float px = resolve(ctx, basisPx);
        return px > 0f ? px : 0f;
    }

    /**
     * The flex-grow weight this length implies. Zero unless a length says otherwise, which {@link FillT} and
     * {@link Grow} do — the two that have one.
     */
    default float growFactor() {
        return 0f;
    }

    /**
     * Whether this is a fixed size that needs no containing extent to resolve — {@link Em}, {@link Rem}, {@link Dp},
     * {@link Vw}, {@link Vh}, and a length that stands for one in {@code ctx} (a theme's step, a fraction of one) — so
     * that a box declaring it is that size rather than its content's. A percent needs a basis and a flex keyword has no
     * size, so neither is; nor is {@link AtLeast}, which the layout measures. False unless a length says otherwise.
     *
     * <p>Asked with the context because a length the theme decides is basis-free only if the theme's answer is.
     */
    default boolean basisFree(LayoutContext ctx) {
        return false;
    }

    /** This length {@code factor} times over; see {@link Scaled}. */
    default Length times(float factor) {
        return new Scaled(this, factor);
    }

    /** This length less {@code by}, never below zero; see {@link Less}. */
    default Length less(Length by) {
        return new Less(this, by);
    }
}
