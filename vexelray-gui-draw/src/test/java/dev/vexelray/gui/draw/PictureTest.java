package dev.vexelray.gui.draw;

import dev.vexelray.canvas.Color;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The picture value and the sketch that builds it, checked <b>through the sink</b> rather than by reading the
 * mark records back — that is the seam every consumer sees, and a test that unwrapped the records would be
 * quietly asserting that consumers may.
 */
class PictureTest {

    /** A colour a test names to tell two marks apart. Not a palette: nothing here is drawn for a person. */
    private static final Color INK = Color.rgb(0.1f, 0.2f, 0.3f);

    /** Every operation, in the order it arrived, as text — the whole of what a consumer of a picture receives. */
    private static final class Recorder implements Picture.Sink {

        private final List<String> ops = new ArrayList<>();

        @Override
        public Color color(Ink ink) {
            return Ink.Resolver.FIXED.color(ink);
        }

        @Override
        public void fill(double x, double y, double w, double h, double rTop, double rBottom, Picture.Soft soft,
                         Color color, String tag) {
            ops.add("fill " + x + "," + y + " " + w + "x" + h + " r" + rTop + "/" + rBottom
                    + (soft.none() ? "" : " soft" + soft.left() + "/" + soft.top() + "/" + soft.right() + "/"
                    + soft.bottom()) + tagged(tag));
        }

        @Override
        public void outline(double x, double y, double w, double h, double rTop, double rBottom, double width,
                            Color color, String tag) {
            ops.add("outline " + x + "," + y + " " + w + "x" + h + " r" + rTop + "/" + rBottom + " w" + width
                    + tagged(tag));
        }

        @Override
        public void line(double x0, double y0, double x1, double y1, double thickness, Color color, String tag) {
            ops.add("line " + x0 + "," + y0 + "->" + x1 + "," + y1 + " w" + thickness + tagged(tag));
        }

        @Override
        public void glyphs(String text, double x, double y, double sizePx, Picture.Anchor anchor, Color color,
                           String tag) {
            ops.add("glyphs \"" + text + "\" " + x + "," + y + " @" + sizePx
                    + (anchor == Picture.Anchor.START ? "" : " " + anchor) + tagged(tag));
        }

        @Override
        public void drawing(double x, double y, double w, double h, dev.vexelray.fields.sdg.Sdg drawing,
                            List<? extends dev.vexelray.target.ImageHandle> pages, String tag) {
            ops.add("drawing " + x + "," + y + " " + w + "x" + h + " " + drawing.layers().size() + " layers"
                    + tagged(tag));
        }

        private static String tagged(String tag) {
            return tag == null ? "" : " [" + tag + "]";
        }
    }

    private static List<String> emitted(Picture picture) {
        Recorder r = new Recorder();
        picture.emitTo(r);
        return r.ops;
    }

    @Test
    void aFillCarriesItsSoftEdgesAndNoneByDefault() {
        Picture.Fill plain = new Picture.Fill(0, 0, 10, 4, 0, 0, INK);
        assertEquals(Picture.Soft.NONE, plain.soft(), "a fill's ordinary edges, unless it says otherwise");
        Picture.Fill moving = plain.withSoft(Picture.Soft.across(2, 6));
        assertEquals(List.of("fill 0.0,0.0 10.0x4.0 r0.0/0.0", "fill 5.0,0.0 10.0x4.0 r0.0/0.0 soft2.0/0.0/6.0/0.0"),
                emitted(Picture.of(plain, moving.shifted(5, 0))), "the softness survives a shift");
        assertSame(Picture.Soft.NONE, Picture.Soft.across(0, 0));
        assertThrows(IllegalArgumentException.class, () -> new Picture.Soft(-1, 0, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new Picture.Soft(Double.NaN, 0, 0, 0));
    }

    @Test
    void marksReachTheSinkInSubmissionOrder() {
        // Paint order is submission order, which is what lets a drawing say "this goes on top" by saying it last.
        Picture p = new Sketch()
                .fill(0, 0, 10, 4, INK)
                .line(0, 0, 10, 4, 1, INK)
                .text("y", 2, 3, 12, INK)
                .picture();
        assertEquals(List.of("fill 0.0,0.0 10.0x4.0 r0.0/0.0",
                        "line 0.0,0.0->10.0,4.0 w1.0",
                        "glyphs \"y\" 2.0,3.0 @12.0"),
                emitted(p));
    }

    @Test
    void aTextKeepsWhichPartOfItIsAtX() {
        Picture p = new Sketch().text("q0", 10, 3, 12, Picture.Anchor.MIDDLE, INK)
                .text("q1", 10, 3, 12, Picture.Anchor.END, INK).text("q2", 10, 3, 12, INK).picture();
        Recorder r = new Recorder();
        p.shifted(5, 0).emitTo(Picture.stretchX(r, 2, 0));
        assertEquals(List.of("glyphs \"q0\" 30.0,3.0 @12.0 MIDDLE", "glyphs \"q1\" 30.0,3.0 @12.0 END",
                "glyphs \"q2\" 30.0,3.0 @12.0"), r.ops, "through a shift and a stretch");
    }

    @Test
    void aStretchMovesPositionsAndBoxWidthsAlongXAndNothingElse() {
        // Twice as wide about x = 10: what a zoomed timeline draws through, so a span grows and a tick stays a tick.
        Picture p = Picture.of(new Picture.Fill(20, 1, 4, 6, 2, 1, INK),
                new Picture.Outline(0, 1, 4, 6, 2, 2, 1.5, INK, null),
                new Picture.Line(12, 0, 12, 8, 1, INK, null),
                new Picture.Line(10, 2, 15, 7, 3, INK, null),
                new Picture.Text("t", 14, 9, 12, INK, null));
        Recorder r = new Recorder();
        p.emitTo(Picture.stretchX(r, 2, 10));
        assertEquals(List.of("fill 30.0,1.0 8.0x6.0 r2.0/1.0",
                        "outline -10.0,1.0 8.0x6.0 r2.0/2.0 w1.5",
                        "line 14.0,0.0->14.0,8.0 w1.0",
                        "line 10.0,2.0->20.0,7.0 w3.0",
                        "glyphs \"t\" 18.0,9.0 @12.0"),
                r.ops);
        assertSame(r, Picture.stretchX(r, 1, 10), "no stretch: the sink itself");

        // A soft edge across x is a span along x, so it stretches with the box; one across y keeps its width.
        Recorder soft = new Recorder();
        Picture.of(new Picture.Fill(20, 1, 4, 6, 0, 0, new Picture.Soft(3, 1, 5, 2), Ink.of(INK), null))
                .emitTo(Picture.stretchX(soft, 2, 10));
        assertEquals(List.of("fill 30.0,1.0 8.0x6.0 r0.0/0.0 soft6.0/1.0/10.0/2.0"), soft.ops);
        assertThrows(IllegalArgumentException.class, () -> Picture.stretchX(r, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> Picture.stretchX(r, -1, 0));
    }

    @Test
    void aCircleIsARoundedBoxWithNothingStraightLeft() {
        // The alphabet has no circle, because the engine's rounded-box SDF already is one at r = half the side.
        assertEquals(List.of("fill 5.0,15.0 10.0x10.0 r5.0/5.0"),
                emitted(new Sketch().circle(10, 20, 5, INK).picture()));
    }

    @Test
    void aTagIsStampedOnEveryMarkUntilItIsChanged() {
        // The stamping idiom the canvas uses for its clip and translation: said once, not per call.
        Picture p = new Sketch()
                .tag("grid").line(0, 0, 0, 10, 1, INK).line(5, 0, 5, 10, 1, INK)
                .tag("curve").line(0, 10, 5, 2, 2, INK)
                .tag(null).text("0", 0, 12, 9, INK)
                .picture();
        assertEquals(List.of("line 0.0,0.0->0.0,10.0 w1.0 [grid]",
                        "line 5.0,0.0->5.0,10.0 w1.0 [grid]",
                        "line 0.0,10.0->5.0,2.0 w2.0 [curve]",
                        "glyphs \"0\" 0.0,12.0 @9.0"),
                emitted(p));
    }

    @Test
    void aPolylineIsOneLinePerSegment() {
        // A joined curve needs no new operation, so no consumer has to learn one: three points, two segments,
        // and the round caps the canvas draws anyway are what make the joint look joined.
        Picture p = new Sketch()
                .polyline(new double[]{0, 1, 2}, new double[]{0, 3, 1}, 1.5, INK)
                .picture();
        assertEquals(List.of("line 0.0,0.0->1.0,3.0 w1.5", "line 1.0,3.0->2.0,1.0 w1.5"), emitted(p));
    }

    @Test
    void aPolylineOfOnePointDrawsNothingAndMismatchedArraysAreRejected() {
        assertTrue(new Sketch().polyline(new double[]{1}, new double[]{2}, 1, INK).picture().isEmpty(),
                "one point is no segment: a curve of a single sample has nothing to join");
        assertThrows(IllegalArgumentException.class,
                () -> new Sketch().polyline(new double[]{0, 1}, new double[]{0}, 1, INK));
    }

    @Test
    void placingASubPictureShiftsItsMarksAndKeepsTheirTags() {
        Picture legend = new Sketch().tag("legend").fill(0, 0, 4, 2, INK).picture();
        Picture p = new Sketch().place(legend, 100, 50).picture();
        assertEquals(List.of("fill 100.0,50.0 4.0x2.0 r0.0/0.0 [legend]"), emitted(p));
        assertEquals(List.of("fill 0.0,0.0 4.0x2.0 r0.0/0.0 [legend]"), emitted(legend),
                "the sub-picture is a value, so placing it cannot have moved it");
    }

    @Test
    void shiftingByNothingIsTheSamePicture() {
        // Worth pinning: a renderer that offsets by a scroll position of zero should not be copying a list per
        // frame to say so.
        Picture p = new Sketch().fill(0, 0, 1, 1, INK).picture();
        assertSame(p, p.shifted(0, 0));
    }

    @Test
    void aSketchStaysUsableAfterTheValueIsTakenOut() {
        Sketch s = new Sketch().fill(0, 0, 1, 1, INK);
        Picture first = s.picture();
        s.fill(1, 1, 1, 1, INK);
        assertEquals(1, first.marks().size(), "the value taken out is independent of the builder");
        assertEquals(2, s.picture().marks().size());
    }

    @Test
    void anAuthoredMarkKindNoConsumerHasSeenStillDraws() {
        // The whole point of the mark being open and the sink closed: a kind written after a consumer can only
        // express itself in operations that consumer already implements, so it works there with no change.
        record Cross(double cx, double cy, double r, Color color) implements Picture.Mark {
            @Override
            public Picture.Mark shifted(double dx, double dy) {
                return new Cross(cx + dx, cy + dy, r, color);
            }

            @Override
            public void emitTo(Picture.Sink sink) {
                sink.line(cx - r, cy - r, cx + r, cy + r, 1, color, "cross");
                sink.line(cx - r, cy + r, cx + r, cy - r, 1, color, "cross");
            }
        }
        Picture p = new Sketch().add(new Cross(10, 10, 2, INK)).picture();
        assertEquals(List.of("line 8.0,8.0->12.0,12.0 w1.0 [cross]", "line 8.0,12.0->12.0,8.0 w1.0 [cross]"),
                emitted(p));
        assertEquals(List.of("line 108.0,8.0->112.0,12.0 w1.0 [cross]", "line 108.0,12.0->112.0,8.0 w1.0 [cross]"),
                emitted(p.shifted(100, 0)), "and it travels, because that is the other method it had to write");
    }

    @Test
    void theEmptyPictureSaysSo() {
        assertTrue(Picture.EMPTY.isEmpty());
        assertTrue(new Sketch().picture().isEmpty());
        assertEquals(List.of(), emitted(Picture.EMPTY));
    }
}
