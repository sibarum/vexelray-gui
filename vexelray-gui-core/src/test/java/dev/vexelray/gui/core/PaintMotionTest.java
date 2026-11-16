package dev.vexelray.gui.core;

import dev.vexelray.gui.core.spi.Seams;
import dev.vexelray.canvas.Color;
import dev.vexelray.gui.core.layout.Length;
import dev.vexelray.gui.core.model.RetainedNode;
import dev.vexelray.gui.core.style.PaintMotion;
import org.junit.jupiter.api.Test;
import sibarum.atchung.Atchung;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Which colour writes a {@link PaintMotion} is told about: a change from one colour to another on a node's
 * background, border or text, and nothing else. What it does with them is the implementation's (gui-krono's
 * {@code Fades} is one, and is tested there).
 */
class PaintMotionTest {

    private static final Executor SAME_THREAD = Runnable::run;
    private static final Color A = Color.rgb(0.1f, 0.2f, 0.3f);
    private static final Color B = Color.rgb(0.7f, 0.6f, 0.5f);

    private static float noText(dev.vexelray.gui.core.model.RetainedNode n,
                                dev.vexelray.gui.core.layout.LayoutEnums.Axis axis, float px) {
        return 0f;
    }

    /** What it was told, as "channel from->to" lines, and whether it says it is still moving. */
    private static class Recording implements PaintMotion {
        final List<String> told = new ArrayList<>();
        boolean moving;

        @Override
        public void repainted(long node, Channel channel, Color from, Color to) {
            told.add(channel + " " + (from.equals(A) ? "A" : "B") + "->" + (to.equals(A) ? "A" : "B"));
        }

        @Override
        public Color drawn(long node, Channel channel, Color settled) {
            return settled;
        }

        @Override
        public long draw(Frame frame) {
            return moving ? frame.presentNanos() : Frame.NEVER;
        }
    }

    @Test
    void aColourChangedIsReportedAndAFirstColourIsNot() {
        try (Gui gui = new Gui(Atchung.create())) {
            Recording paint = new Recording();
            gui.paintMotion(paint);
            Node n = gui.text("x").width(Length.dp(40)).height(Length.dp(20));
            gui.root().children(n);
            n.background(A).border(Length.dp(1), A).textColor(A);
            Seams.of(gui).frame(400f, 300f, PaintMotionTest::noText);
            assertTrue(paint.told.isEmpty(), "a first colour has nowhere to come from: " + paint.told);

            n.background(B).border(Length.dp(1), B).textColor(B);
            Seams.of(gui).frame(400f, 300f, PaintMotionTest::noText);
            assertEquals(List.of("BACKGROUND A->B", "BORDER A->B", "TEXT A->B"), paint.told);

            paint.told.clear();
            n.background(B);
            Seams.of(gui).frame(400f, 300f, PaintMotionTest::noText);
            assertTrue(paint.told.isEmpty(), "writing the colour it already has changes nothing");
        }
    }

    /**
     * An opacity is a look, told as white at that alpha: from the one drawn to the one set, once the node is on screen.
     * One given before it was laid out is where it starts, so nothing is told for it.
     */
    @Test
    void anOpacityChangedOnScreenIsReportedAsAnAlpha() {
        try (Gui gui = new Gui(Atchung.create())) {
            List<String> alphas = new ArrayList<>();
            gui.paintMotion(new Recording() {
                @Override
                public void repainted(long node, Channel channel, Color from, Color to) {
                    alphas.add(channel + " " + from.a() + "->" + to.a());
                }
            });
            Node n = gui.box().width(Length.dp(40)).height(Length.dp(20)).opacity(0.5f);
            gui.root().children(n);
            Seams.of(gui).frame(400f, 300f, PaintMotionTest::noText);
            assertTrue(alphas.isEmpty(), "an opacity it was built with is where it starts: " + alphas);

            n.opacity(0f);
            Seams.of(gui).frame(400f, 300f, PaintMotionTest::noText);
            assertEquals(List.of("OPACITY 0.5->0.0"), alphas);

            alphas.clear();
            n.paintCuts(true).opacity(1f);
            Seams.of(gui).frame(400f, 300f, PaintMotionTest::noText);
            assertTrue(alphas.isEmpty(), "a node whose look is data cuts its opacity too");
        }
    }

    /**
     * A child of a container that owns its children's motion is that container's to fade: Tabs dissolves its pages by
     * writing their opacity on every frame, and a window fade started under the first writes drew the arriving page at
     * the opacity it ended the last change on (1) before it snapped to the dissolve. Its grandchildren fade as usual.
     */
    @Test
    void anOpacityUnderAContainerThatOwnsChildMotionIsNotReported() {
        try (Gui gui = new Gui(Atchung.create())) {
            List<String> alphas = new ArrayList<>();
            gui.paintMotion(new Recording() {
                @Override
                public void repainted(long node, Channel channel, Color from, Color to) {
                    alphas.add(channel + " " + from.a() + "->" + to.a());
                }
            });
            Node inner = gui.box().width(Length.dp(10)).height(Length.dp(10));
            Node page = gui.box().width(Length.dp(40)).height(Length.dp(20)).children(inner);
            gui.root().children(gui.column().childMotion(false).children(page));
            Seams.of(gui).frame(400f, 300f, PaintMotionTest::noText);

            page.opacity(0f);
            Seams.of(gui).frame(400f, 300f, PaintMotionTest::noText);
            assertTrue(alphas.isEmpty(), "the container times its own children's opacity: " + alphas);

            inner.opacity(0.5f);
            Seams.of(gui).frame(400f, 300f, PaintMotionTest::noText);
            assertEquals(List.of("OPACITY 1.0->0.5"), alphas, "direct children only");
        }
    }

    /**
     * Words replaced on a label on screen are told as new words coming up from nothing, after a rest that lets go of a
     * crossfade still under way; the old words are kept for the renderer. A field's words are the user's, and are not.
     */
    @Test
    void wordsReplacedOnALabelAreToldAndAFieldsAreNot() {
        try (Gui gui = new Gui(Atchung.create())) {
            List<String> words = new ArrayList<>();
            gui.paintMotion(new Recording() {
                @Override
                public void repainted(long node, Channel channel, Color from, Color to) {
                    words.add(channel + " " + from.a() + "->" + to.a());
                }
            });
            Node label = gui.text("one");
            Node field = gui.text("typed").editable(true);
            gui.root().children(label, field);
            Seams.of(gui).frame(400f, 300f, PaintMotionTest::noText);
            assertTrue(words.isEmpty(), "first words have nothing to come up over: " + words);

            label.text("two");
            field.text("typed more");
            Seams.of(gui).frame(400f, 300f, PaintMotionTest::noText);
            assertEquals(List.of("REPLACED 0.0->0.0", "REPLACED 0.0->1.0"), words);
        }
    }

    /**
     * Words replaced again while the last were still coming up are a readout being driven: the crossfade is let go and
     * the new words are drawn at once, rather than a crossfade begun at each step that never arrives and ghosts.
     */
    @Test
    void wordsReplacedMidCrossfadeAreFollowed() {
        try (Gui gui = new Gui(Atchung.create())) {
            List<String> words = new ArrayList<>();
            gui.paintMotion(new Recording() {
                @Override
                public void repainted(long node, Channel channel, Color from, Color to) {
                    words.add(channel + " " + from.a() + "->" + to.a());
                }

                @Override
                public Color drawn(long node, Channel channel, Color settled) {
                    return channel == Channel.REPLACED ? Color.withAlpha(settled, 0.5f) : settled;   // never arrives
                }
            });
            Node label = gui.text("1");
            gui.root().children(label);
            Seams.of(gui).frame(400f, 300f, PaintMotionTest::noText);
            label.text("2");
            Seams.of(gui).frame(400f, 300f, PaintMotionTest::noText);
            words.clear();

            label.text("3");
            RetainedNode n = find(Seams.of(gui).frame(400f, 300f, PaintMotionTest::noText), label.id());
            assertEquals(List.of("REPLACED 1.0->1.0"), words, "told it rests all the way up, and no new crossfade");
            assertEquals(false, n.replacing, "so the new words are drawn as they are");
        }
    }

    private static RetainedNode find(RetainedNode from, long id) {
        if (from.id == id) {
            return from;
        }
        for (RetainedNode c : from.children) {
            RetainedNode hit = find(c, id);
            if (hit != null) {
                return hit;
            }
        }
        return null;
    }

    @Test
    void aMotionInProgressAsksForTheNextFrame() {
        try (Gui gui = new Gui(Atchung.create())) {
            Recording paint = new Recording();
            gui.paintMotion(paint);
            Seams.of(gui).frame(400f, 300f, PaintMotionTest::noText);
            Seams.of(gui).takeDrawNeeded();

            paint.moving = true;
            Seams.of(gui).frame(400f, 300f, PaintMotionTest::noText);
            assertTrue(Seams.of(gui).takeDrawNeeded(), "a fade on its way draws a different frame next");
        }
    }

    /** A node whose colour is data is repainted at once, so a pooled marker never shows its last owner's colour. */
    @Test
    void aNodeWhoseColoursAreDataIsNotReported() {
        try (Gui gui = new Gui(Atchung.create())) {
            Recording paint = new Recording();
            gui.paintMotion(paint);
            Node n = gui.text("x").width(Length.dp(40)).height(Length.dp(20)).paintCuts(true);
            gui.root().children(n);
            n.background(A).textColor(A);
            Seams.of(gui).frame(400f, 300f, PaintMotionTest::noText);

            n.background(B).textColor(B);
            Seams.of(gui).frame(400f, 300f, PaintMotionTest::noText);

            assertTrue(paint.told.isEmpty(), "nothing to fade: " + paint.told);
        }
    }
}
