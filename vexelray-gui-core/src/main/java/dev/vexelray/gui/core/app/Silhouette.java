package dev.vexelray.gui.core.app;

import dev.vexelray.canvas.Canvas;
import dev.vexelray.canvas.Color;
import dev.vexelray.canvas.shadelet.CoreShadelets;
import dev.vexelray.canvas.shadelet.Look;
import dev.vexelray.canvas.shadelet.Shadelet;
import dev.vexelray.target.ImageHandle;

/**
 * The shape a node draws itself as, held so it can be drawn again by another painter: what follows a node's outline
 * (its focus ring) is that node's own shape, painted by a function of its distance, and never a second geometry worked
 * out beside it. A rounded box outlined this way gets its rounded outline because the box's distance is rounded, a
 * glyph gets the glyph's, and a shape added later gets its own with no outline code, by being a silhouette.
 *
 * <p>Each is a source the canvas already draws and the arguments it was drawn with; {@link #draw} names the source and
 * the painter in one look. The rect is where it stands in the renderer's frame when it was recorded.
 */
interface Silhouette {

    /**
     * Draw this shape again, moved {@code (dx, dy)}, by {@code painter} alone, with {@code instance} its per-instance
     * values; {@code vertex} is the vertex colour, which a node painter does not read but the canvas carries.
     */
    void draw(Canvas canvas, float dx, float dy, Color vertex, Shadelet.Painter painter, float... instance);

    /** Left of the rect the shape is drawn in. */
    float x();

    /** Top of the rect the shape is drawn in. */
    float y();

    /** Width of the rect the shape is drawn in. */
    float w();

    /** Height of the rect the shape is drawn in. */
    float h();

    /**
     * How far outside its edge this shape's distance is true, in canvas pixels: a painter drawn farther out than this
     * draws a shape the silhouette does not have. Unbounded for an analytic shape.
     */
    float reach();

    /** {@code painter} over {@code source}, nothing else. Looks are compared by value, so one made per draw is the same. */
    static Look look(Shadelet.Source source, Shadelet.Painter painter) {
        return Look.of(Look.Use.of(source.name()), Look.Use.of(painter.name()));
    }

    /** The node's box: its border box, its top and bottom corner radii. Analytic, so true at any distance. */
    record Box(float x, float y, float w, float h, float rTop, float rBottom) implements Silhouette {
        @Override
        public void draw(Canvas canvas, float dx, float dy, Color vertex, Shadelet.Painter painter,
                         float... instance) {
            canvas.box(x + dx, y + dy, w, h, rTop, rBottom, vertex, Silhouette.look(CoreShadelets.BOX, painter),
                    instance);
        }

        @Override
        public float reach() {
            return Float.POSITIVE_INFINITY;
        }
    }

    /**
     * A distance field drawn across the rect: one cell {@code (u0, v0)-(u1, v1)} of {@code texture}, {@code side}
     * texels square with {@code spread} of margin, the margin {@code margin} of the shape's size each side. True as far
     * out as that margin, where the field's quad ends.
     */
    record Field(float x, float y, float w, float h, ImageHandle texture, float u0, float v0, float u1, float v1,
                 int side, int spread, float margin) implements Silhouette {
        @Override
        public void draw(Canvas canvas, float dx, float dy, Color vertex, Shadelet.Painter painter,
                         float... instance) {
            canvas.field(x + dx, y + dy, w, h, texture, u0, v0, u1, v1, side, spread, margin, vertex,
                    Silhouette.look(CoreShadelets.FIELD, painter), instance);
        }

        @Override
        public float reach() {
            return margin * Math.min(w, h);
        }
    }
}
