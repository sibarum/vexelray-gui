package dev.vexelray.gui.draw;

import dev.vexelray.canvas.Canvas;
import dev.vexelray.canvas.Color;
import dev.vexelray.canvas.SdgDrawing;
import dev.vexelray.canvas.shadelet.CoreShadelets;
import dev.vexelray.canvas.shadelet.Look;
import dev.vexelray.fields.sdg.Sdg;
import dev.vexelray.target.ImageHandle;
import dev.vexelray.text.TextLayout;

import java.util.List;

/**
 * The screen target: a {@link Picture.Sink} that issues engine {@link Canvas} calls.
 *
 * <p>There is nothing to translate. Every one of the four operations is a canvas primitive already — which is not
 * a coincidence but the reason the alphabet is those four (see {@link Picture}). A picture therefore costs the
 * vertices its marks need and nothing else: it batches into the same one vertex buffer as the panel it is drawn
 * on, in submission order, so a drawing inside a window is not a second pass, a second draw call, or a texture.
 *
 * <p>The picture is drawn in <b>the canvas's current frame</b>: the caller positions and clips it by pushing a
 * translation and a clip before emitting, exactly as it would for any other run of drawing. This class adds no
 * frame of its own, so a picture's {@code (0, 0)} is wherever the caller put it.
 *
 * <p>{@code alpha} multiplies every colour, so a picture inside a fading subtree fades with it — the same
 * treatment the tree renderer gives every colour it paints.
 */
public final class CanvasSink implements Picture.Sink {

    private final Canvas canvas;
    private final TextLayout text;
    private final float alpha;
    private final Canvas.Roles roles;
    private final Ink.Resolver inks;

    /**
     * Draw into {@code canvas}, setting glyphs with {@code text}, at {@code alpha}.
     *
     * <p>{@code text} may be null — a canvas with no font atlas resolved. Then a picture's shapes draw and its
     * text does not, which is the same degradation the tree renderer already makes for a text node under a null
     * face, and the alternative (failing the frame) loses the whole window over a missing label.
     */
    public CanvasSink(Canvas canvas, TextLayout text, float alpha) {
        this(canvas, text, alpha, Canvas.Roles.NONE);
    }

    /**
     * As the constructor above, a drawing's paints that name a role taking {@code roles}' colours: the theme's, where
     * a tree renderer draws the picture. {@link Canvas.Roles#NONE} draws every paint as authored.
     */
    public CanvasSink(Canvas canvas, TextLayout text, float alpha, Canvas.Roles roles) {
        this(canvas, text, alpha, roles, Ink.Resolver.FIXED);
    }

    /**
     * As the constructor above, each mark's named colour ({@link Ink}) decided by {@code inks}: the tree renderer's, in
     * the theme the tree is drawn in. {@link Ink.Resolver#FIXED}, the others' answer, draws colours and refuses names.
     */
    public CanvasSink(Canvas canvas, TextLayout text, float alpha, Canvas.Roles roles, Ink.Resolver inks) {
        this.canvas = canvas;
        this.text = text;
        this.alpha = alpha;
        this.roles = roles == null ? Canvas.Roles.NONE : roles;
        this.inks = inks == null ? Ink.Resolver.FIXED : inks;
    }

    @Override
    public Color color(Ink ink) {
        return inks.color(ink);
    }

    /** Fully opaque. */
    public CanvasSink(Canvas canvas, TextLayout text) {
        this(canvas, text, 1f);
    }

    /** The canvas's own SDG drawing, at the picture's alpha, its pages bound as they are uploaded. */
    @Override
    public void drawing(double x, double y, double w, double h, Sdg drawing, List<? extends ImageHandle> pages,
                        String tag) {
        canvas.sdg(SdgDrawing.of(drawing), pages.toArray(new ImageHandle[0]), (float) x, (float) y, (float) w,
                (float) h, roles, alpha, null);
    }

    /**
     * A fill with ordinary edges is the canvas's own; one with a soft edge is the core set's soft fill, whose quad grows
     * by half the softest edge. The two draw the same pixels while nothing is softer than a fill's edge, so a mark that
     * comes to rest moves from one to the other with no change on screen.
     */
    @Override
    public void fill(double x, double y, double w, double h, double radiusTop, double radiusBottom, Picture.Soft soft,
                     Color color, String tag) {
        if (color == null) {
            return;
        }
        if (soft.none()) {
            canvas.fillRoundRect((float) x, (float) y, (float) w, (float) h, (float) radiusTop, (float) radiusBottom,
                    fade(color));
            return;
        }
        canvas.box((float) x, (float) y, (float) w, (float) h, (float) radiusTop, (float) radiusBottom, fade(color),
                SOFT, (float) soft.left(), (float) soft.top(), (float) soft.right(), (float) soft.bottom());
    }

    /** A soft fill: the box, filled with each edge as soft as the element says. */
    private static final Look SOFT = Look.of(Look.Use.of(CoreShadelets.BOX.name()),
            Look.Use.of(CoreShadelets.SOFT_FILL.name()));

    @Override
    public void outline(double x, double y, double w, double h, double radiusTop, double radiusBottom,
                        double width, Color color, String tag) {
        if (color == null) {
            return;
        }
        Color c = fade(color);
        canvas.box((float) x, (float) y, (float) w, (float) h, (float) radiusTop, (float) radiusBottom, c, OUTLINE,
                c.r(), c.g(), c.b(), c.a(), (float) width);
    }

    /** An outline: the box, and a ring hugging the inside of its edge, its colour and width the element's own. */
    private static final Look OUTLINE = Look.of(Look.Use.of(CoreShadelets.BOX.name()),
            Look.Use.of(CoreShadelets.NODE_STROKE.name()));

    @Override
    public void line(double x0, double y0, double x1, double y1, double thickness, Color color, String tag) {
        if (color == null) {
            return;
        }
        canvas.strokeLine((float) x0, (float) y0, (float) x1, (float) y1, (float) thickness, fade(color));
    }

    /**
     * A run on its baseline. The canvas places a block by its top-left, and the ascent of a face is a function of
     * the pixel size alone, so the conversion is one subtraction and needs no measurement of the string. A run that is
     * not anchored at its start is measured, in the face it is drawn in.
     */
    @Override
    public void glyphs(String s, double x, double y, double sizePx, Picture.Anchor anchor, Color color, String tag) {
        if (text == null || color == null || s == null || s.isEmpty()) {
            return;
        }
        float px = (float) sizePx;
        float top = (float) y - text.glyphLayout().ascent(px);
        float left = (float) x;
        if (anchor != Picture.Anchor.START) {
            float wide = text.glyphLayout().measure(s, px);
            left -= anchor == Picture.Anchor.MIDDLE ? wide * 0.5f : wide;
        }
        canvas.text(text, s, left, top, TextLayout.TextStyle.of(px).withWrap(TextLayout.WrapMode.NONE),
                fade(color));
    }

    /**
     * {@code color} at this sink's opacity. A mark with no colour is not drawn at all rather than drawn
     * transparent: the vertices of an invisible shape are still vertices, and every operation above has already
     * returned by the time this is reached.
     */
    private Color fade(Color color) {
        return alpha >= 1f ? color : Color.withAlpha(color, color.a() * alpha);
    }
}
