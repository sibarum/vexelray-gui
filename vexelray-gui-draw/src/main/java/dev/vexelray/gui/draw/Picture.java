package dev.vexelray.gui.draw;

import dev.vexelray.canvas.Color;
import dev.vexelray.fields.sdg.Sdg;
import dev.vexelray.target.ImageHandle;

import java.util.ArrayList;
import java.util.List;

/**
 * An ordered list of marks in one pixel frame — a drawing, authored once and shown wherever it is wanted.
 *
 * <p>Coordinates are in <b>pixels</b>, top-left origin, {@code y} down: the same frame the engine's
 * {@code Canvas} uses, and the same one SVG uses. A picture placed on a node is drawn in the node's own box, so
 * {@code (0, 0)} is that box's top-left corner and nothing here needs to know where on screen the box ended up.
 *
 * <h2>Why a picture rather than more nodes</h2>
 * Before this, an application that wanted marks on screen had exactly two ways to get them: one node per mark, or
 * a GPU viewport. Nodes are the layout engine, so a plot's grid lines, columns and markers each became a laid-out,
 * hit-testable, reconciled box — hundreds of them, for a picture that does not participate in layout at all and
 * changes wholesale whenever the window moves. A viewport is the other extreme: a whole render target and a
 * pipeline, for two lines and a label.
 *
 * <p>A picture is the middle that was missing. It is not laid out, not hit-tested, and not reconciled mark by
 * mark; it is a value, and replacing it is one prop write.
 *
 * <h2>Why the alphabet is small, and what bounds it</h2>
 * {@link Sink} is the closed set of operations a consumer must implement — four, and a consumer that implements
 * all four can draw any mark, including kinds written after it. {@link Mark} is <b>open</b>: an application may
 * define its own, so long as it can say what it is in terms of the sink. (The same inversion as
 * {@code Placed.Draw}/{@code Placed.Sink} in {@code -typeset}, and for the same reason: a switch over a sealed
 * draw type is hand-written dispatch.)
 *
 * <p>What the four are is not a matter of taste. <b>The alphabet is what the engine's rounded-box SDF can
 * actually draw</b> — a rounded box (so also a rectangle and a circle), that box outlined, a line at any angle
 * (a rotated box with round caps), and a run of glyphs. Nothing here is approximated on one target to suit the
 * other, which is what lets the same picture be honest on screen and in a file.
 *
 * <p>So <b>there is no filled polygon, and no curve</b>, and that is a statement about the engine rather than
 * about this module: the uber-shader has no triangle or convex-polygon kind, so a polygon could only be faked
 * on the Canvas side while SVG drew it exactly, and a picture that means two different things on two targets is
 * worse than one that cannot express the shape. Widening {@link Sink} is therefore a visible decision with a
 * prerequisite, and the prerequisite lands in the engine.
 *
 * <p><b>A diagonal is expressible</b>, which is new — the node tree is axis-aligned, so a commutative-diagram
 * arrow or a point-sampled polyline could not be drawn at all before this.
 *
 * @param marks what to paint, in submission order — first mark first, so later marks draw on top
 */
public record Picture(List<Mark> marks) {

    /** The empty picture: a node carrying it draws exactly what it would have drawn anyway. */
    public static final Picture EMPTY = new Picture(List.of());

    public Picture {
        marks = List.copyOf(marks);
    }

    /** A picture of exactly these marks. */
    public static Picture of(Mark... marks) {
        return new Picture(List.of(marks));
    }

    /** True when there is nothing to draw — what a consumer checks before pushing a clip it will not use. */
    public boolean isEmpty() {
        return marks.isEmpty();
    }

    /** Emit every mark to {@code sink}, in order. The whole of how a consumer reads a picture. */
    public void emitTo(Sink sink) {
        for (Mark m : marks) {
            m.emitTo(sink);
        }
    }

    /**
     * {@code to}, with every mark sent to it stretched along x by {@code factor} about {@code originX}: what a part
     * zooming a picture along one axis draws through, each frame, without building the picture again.
     *
     * <p><b>Positions along x stretch, and a box's width with them. Nothing else does</b>: not a stroke's thickness
     * or an outline's width, not a radius, not a text's size, and nothing along y. So a picture can say how it wants
     * to stretch by what it is made of: a fill for an extent that is in the picture's units (a span of time that
     * should grow as it is zoomed into), a line for a mark that should stay so many pixels wide wherever it lands (a
     * tick, or the least width a short span is drawn at). A line from one x to another is stretched like a box.
     *
     * <p>A {@code factor} of 1 returns {@code to} itself. It must be positive: a picture is not mirrored this way.
     */
    public static Sink stretchX(Sink to, double factor, double originX) {
        if (!(factor > 0)) {
            throw new IllegalArgumentException("a picture is stretched by a positive factor: " + factor);
        }
        return factor == 1 ? to : new StretchX(to, factor, originX);
    }

    /** {@link #stretchX}'s sink. */
    private record StretchX(Sink to, double factor, double originX) implements Sink {

        private double x(double x) {
            return originX + (x - originX) * factor;
        }

        @Override
        public Color color(Ink ink) {
            return to.color(ink);
        }

        /** A soft edge across x is a span along x, so it stretches with the box; one across y does not. */
        @Override
        public void fill(double x, double y, double w, double h, double radiusTop, double radiusBottom, Soft soft,
                         Color color, String tag) {
            Soft stretched = soft.none() ? soft
                    : new Soft(soft.left() * factor, soft.top(), soft.right() * factor, soft.bottom());
            to.fill(x(x), y, w * factor, h, radiusTop, radiusBottom, stretched, color, tag);
        }

        @Override
        public void outline(double x, double y, double w, double h, double radiusTop, double radiusBottom,
                            double width, Color color, String tag) {
            to.outline(x(x), y, w * factor, h, radiusTop, radiusBottom, width, color, tag);
        }

        @Override
        public void line(double x0, double y0, double x1, double y1, double thickness, Color color, String tag) {
            to.line(x(x0), y0, x(x1), y1, thickness, color, tag);
        }

        @Override
        public void glyphs(String text, double x, double y, double sizePx, Anchor anchor, Color color, String tag) {
            to.glyphs(text, x(x), y, sizePx, anchor, color, tag);
        }

        /** A drawing's box is stretched; the drawing keeps its aspect inside it. */
        @Override
        public void drawing(double x, double y, double w, double h, Sdg drawing, List<? extends ImageHandle> pages,
                            String tag) {
            to.drawing(x(x), y, w * factor, h, drawing, pages, tag);
        }
    }

    /** This picture translated by {@code (dx, dy)} px — how a drawing places a sub-drawing. */
    public Picture shifted(double dx, double dy) {
        if (dx == 0 && dy == 0) {
            return this;
        }
        List<Mark> out = new ArrayList<>(marks.size());
        for (Mark m : marks) {
            out.add(m.shifted(dx, dy));
        }
        return new Picture(out);
    }

    /**
     * Something paintable. <b>Open</b>: define your own, so long as it can express itself on a {@link Sink}.
     */
    public interface Mark {

        /** This mark translated by {@code (dx, dy)} px. */
        Mark shifted(double dx, double dy);

        /** Express this mark as calls on {@code sink}. The one method a new mark kind has to write. */
        void emitTo(Sink sink);
    }

    /**
     * What a consumer of a picture implements — the closed alphabet every mark reduces to.
     *
     * <p><b>No default methods, deliberately.</b> A target that silently dropped one of four operations would be
     * a bug that looks like a blank area, so the compiler is the right place to catch it. (The opposite tuning
     * from an event sink, where ignoring most of the stream is the normal case.)
     *
     * <p>Every operation carries a {@code tag}: a caller-supplied name for what the mark <em>is</em>, or null.
     * It is metadata rather than geometry — {@link SvgSink} emits it as a CSS class so a host stylesheet can
     * restyle a picture it did not author, and {@link CanvasSink} ignores it. It is the same insurance as a
     * typeset run's source reference: cheap to carry, impossible to add retroactively to pictures already
     * authored.
     */
    public interface Sink {

        /**
         * The colour {@code ink} is drawn in here: itself for a colour, and for a name ({@link Ink}), the look this sink
         * draws in decides. The screen's is the tree's theme, fading with every node when the theme is swapped; an
         * export's is the theme it is exported in. Null for no ink, which a mark is then not drawn in. Every mark asks
         * this before the four operations below, which take the colour it answers.
         */
        Color color(Ink ink);

        /**
         * A filled rounded box with its top-left at {@code (x, y)}. Corner radii are per vertical half —
         * {@code radiusTop} above the centre line, {@code radiusBottom} below — so a rectangle is {@code (0, 0)},
         * a circle is a square with both radii at half its side, and a tab is {@code (r, 0)}. Each edge as soft as
         * {@code soft} says ({@link Soft}), and {@link Soft#NONE} for a fill's ordinary edge.
         */
        void fill(double x, double y, double w, double h, double radiusTop, double radiusBottom, Soft soft,
                  Color color, String tag);

        /**
         * A {@code width}-px outline hugging the <b>inside</b> edge of that same rounded box, so an outline never
         * grows the shape it describes. Not a fill-then-inset: it is one stroke, and it composites as one.
         */
        void outline(double x, double y, double w, double h, double radiusTop, double radiusBottom, double width,
                     Color color, String tag);

        /** A line from {@code (x0, y0)} to {@code (x1, y1)}, {@code thickness} px wide, with round caps. */
        void line(double x0, double y0, double x1, double y1, double thickness, Color color, String tag);

        /**
         * A single run of text, {@code x} at its start, middle or end, as {@code anchor} says, and {@code y} at its
         * <b>baseline</b>, set at {@code sizePx}. A run, not a paragraph: there is no box, no wrapping and no alignment here, because a
         * picture places its own text — the caller already knows where the label goes, which is why it is drawing
         * rather than laying out.
         */
        void glyphs(String text, double x, double y, double sizePx, Anchor anchor, Color color, String tag);

        /**
         * A drawing in signed distance graphics fitted into the box at {@code (x, y)}, its aspect kept and centred:
         * full colour, sharp at any size. {@code drawing} is the drawing with its texels, every layer's stencil and
         * paint on one page ({@code SdgPages.colocated}); {@code pages} are its pages as the screen uploads them, in
         * order, one handle per page, kept for as long as the drawing is shown (a GUI's {@code ImageSdg.pages()}).
         */
        void drawing(double x, double y, double w, double h, Sdg drawing, List<? extends ImageHandle> pages,
                     String tag);
    }

    // --- the marks -------------------------------------------------------------------------------------------

    // Each mark holds an Ink: a colour, or a name the look decides when the mark is drawn ({@link Ink}). Every one keeps
    // its Color constructors, which are the same colour in every look.

    /**
     * How soft each edge of a {@link Fill} is, px: the edge's position spread evenly over that width, centred on where
     * the edge is, so it reaches half the width out and half in and the box keeps its area. Zero is a fill's ordinary
     * edge, one pixel soft, and nothing is drawn sharper than that.
     *
     * <p>What a mark that moved during the frame is drawn with: a box that travelled is exactly a box whose edges are
     * spread over how far each went, so a part animating a mark along x gives it a soft left and right as wide as each
     * edge moved in a shutter's time. Also a fade-out edge that is not motion at all.
     */
    public record Soft(double left, double top, double right, double bottom) {

        /** Every edge a fill's own. */
        public static final Soft NONE = new Soft(0, 0, 0, 0);

        public Soft {
            if (!(left >= 0) || !(top >= 0) || !(right >= 0) || !(bottom >= 0) || Double.isInfinite(left + top
                    + right + bottom)) {
                throw new IllegalArgumentException("an edge is soft by a finite width of at least 0 px: " + left
                        + ", " + top + ", " + right + ", " + bottom);
            }
        }

        /** Soft across x only: the left and the right edges, the top and bottom a fill's. */
        public static Soft across(double left, double right) {
            return left == 0 && right == 0 ? NONE : new Soft(left, 0, right, 0);
        }

        /** True when every edge is a fill's own. */
        public boolean none() {
            return left == 0 && top == 0 && right == 0 && bottom == 0;
        }
    }

    /** A filled rounded box, each edge as soft as {@link Soft} says — see {@link Sink#fill}. */
    public record Fill(double x, double y, double w, double h, double radiusTop, double radiusBottom, Soft soft,
                       Ink ink, String tag) implements Mark {

        public Fill {
            soft = soft == null ? Soft.NONE : soft;
        }

        /** With a fill's ordinary edges. */
        public Fill(double x, double y, double w, double h, double radiusTop, double radiusBottom, Ink ink,
                    String tag) {
            this(x, y, w, h, radiusTop, radiusBottom, Soft.NONE, ink, tag);
        }

        /** In a fixed colour. */
        public Fill(double x, double y, double w, double h, double radiusTop, double radiusBottom, Color color,
                    String tag) {
            this(x, y, w, h, radiusTop, radiusBottom, Ink.of(color), tag);
        }

        /** Untagged. */
        public Fill(double x, double y, double w, double h, double radiusTop, double radiusBottom, Ink ink) {
            this(x, y, w, h, radiusTop, radiusBottom, ink, null);
        }

        /** Untagged, in a fixed colour. */
        public Fill(double x, double y, double w, double h, double radiusTop, double radiusBottom, Color color) {
            this(x, y, w, h, radiusTop, radiusBottom, Ink.of(color), null);
        }

        /** This fill with each edge as soft as {@code soft}. */
        public Fill withSoft(Soft soft) {
            return new Fill(x, y, w, h, radiusTop, radiusBottom, soft, ink, tag);
        }

        @Override
        public Mark shifted(double dx, double dy) {
            return new Fill(x + dx, y + dy, w, h, radiusTop, radiusBottom, soft, ink, tag);
        }

        @Override
        public void emitTo(Sink sink) {
            sink.fill(x, y, w, h, radiusTop, radiusBottom, soft, sink.color(ink), tag);
        }
    }

    /** An outlined rounded box — see {@link Sink#outline}. */
    public record Outline(double x, double y, double w, double h, double radiusTop, double radiusBottom,
                          double width, Ink ink, String tag) implements Mark {

        /** In a fixed colour. */
        public Outline(double x, double y, double w, double h, double radiusTop, double radiusBottom, double width,
                       Color color, String tag) {
            this(x, y, w, h, radiusTop, radiusBottom, width, Ink.of(color), tag);
        }

        /** Untagged. */
        public Outline(double x, double y, double w, double h, double radiusTop, double radiusBottom, double width,
                       Ink ink) {
            this(x, y, w, h, radiusTop, radiusBottom, width, ink, null);
        }

        /** Untagged, in a fixed colour. */
        public Outline(double x, double y, double w, double h, double radiusTop, double radiusBottom, double width,
                       Color color) {
            this(x, y, w, h, radiusTop, radiusBottom, width, Ink.of(color), null);
        }

        @Override
        public Mark shifted(double dx, double dy) {
            return new Outline(x + dx, y + dy, w, h, radiusTop, radiusBottom, width, ink, tag);
        }

        @Override
        public void emitTo(Sink sink) {
            sink.outline(x, y, w, h, radiusTop, radiusBottom, width, sink.color(ink), tag);
        }
    }

    /** A line at any angle — see {@link Sink#line}. */
    public record Line(double x0, double y0, double x1, double y1, double thickness, Ink ink,
                       String tag) implements Mark {

        /** In a fixed colour. */
        public Line(double x0, double y0, double x1, double y1, double thickness, Color color, String tag) {
            this(x0, y0, x1, y1, thickness, Ink.of(color), tag);
        }

        /** Untagged. */
        public Line(double x0, double y0, double x1, double y1, double thickness, Ink ink) {
            this(x0, y0, x1, y1, thickness, ink, null);
        }

        /** Untagged, in a fixed colour. */
        public Line(double x0, double y0, double x1, double y1, double thickness, Color color) {
            this(x0, y0, x1, y1, thickness, Ink.of(color), null);
        }

        @Override
        public Mark shifted(double dx, double dy) {
            return new Line(x0 + dx, y0 + dy, x1 + dx, y1 + dy, thickness, ink, tag);
        }

        @Override
        public void emitTo(Sink sink) {
            sink.line(x0, y0, x1, y1, thickness, sink.color(ink), tag);
        }
    }

    /**
     * Which part of a run of text its {@code x} is. A picture does not know how wide its words are, since the font is
     * the target's, so whoever wants a name centred on a point says that and the target measures it.
     */
    public enum Anchor {
        /** {@code x} is where the run starts. */
        START,
        /** {@code x} is the middle of the run. */
        MIDDLE,
        /** {@code x} is where the run ends. */
        END
    }

    /** A run of text on a baseline — see {@link Sink#glyphs}. */
    public record Text(String text, double x, double y, double sizePx, Anchor anchor, Ink ink, String tag)
            implements Mark {

        public Text {
            java.util.Objects.requireNonNull(anchor, "anchor");
        }

        /** Starting at {@code x}. */
        public Text(String text, double x, double y, double sizePx, Ink ink, String tag) {
            this(text, x, y, sizePx, Anchor.START, ink, tag);
        }

        /** In a fixed colour. */
        public Text(String text, double x, double y, double sizePx, Color color, String tag) {
            this(text, x, y, sizePx, Ink.of(color), tag);
        }

        /** Untagged. */
        public Text(String text, double x, double y, double sizePx, Ink ink) {
            this(text, x, y, sizePx, ink, null);
        }

        /** Untagged, in a fixed colour. */
        public Text(String text, double x, double y, double sizePx, Color color) {
            this(text, x, y, sizePx, Ink.of(color), null);
        }

        @Override
        public Mark shifted(double dx, double dy) {
            return new Text(text, x + dx, y + dy, sizePx, anchor, ink, tag);
        }

        @Override
        public void emitTo(Sink sink) {
            sink.glyphs(text, x, y, sizePx, anchor, sink.color(ink), tag);
        }
    }

    /** A drawing in signed distance graphics fitted into a box — see {@link Sink#drawing}. */
    public record Drawing(double x, double y, double w, double h, Sdg drawing, List<? extends ImageHandle> pages,
                          String tag) implements Mark {

        public Drawing {
            pages = List.copyOf(pages);
            if (pages.size() != drawing.pages().size()) {
                throw new IllegalArgumentException("a drawing on " + drawing.pages().size() + " pages, and "
                        + pages.size() + " handles for them");
            }
        }

        @Override
        public Mark shifted(double dx, double dy) {
            return new Drawing(x + dx, y + dy, w, h, drawing, pages, tag);
        }

        @Override
        public void emitTo(Sink sink) {
            sink.drawing(x, y, w, h, drawing, pages, tag);
        }
    }
}
