package dev.vexelray.gui.core.app;

import dev.vexelray.gui.core.Gui;
import dev.vexelray.gui.core.Node;
import dev.vexelray.gui.core.layout.LayoutCount;
import dev.vexelray.gui.core.layout.LayoutCounters;
import dev.vexelray.gui.core.layout.LayoutEnums.Axis;
import dev.vexelray.gui.core.layout.Length;
import dev.vexelray.gui.core.model.RetainedNode;
import dev.vexelray.gui.core.spi.Seams;
import dev.vexelray.gui.core.style.Role;
import org.junit.jupiter.api.Test;
import sibarum.atchung.Atchung;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * What layout costs, counted (docs/plans/incremental-layout.md §S6): each bound the plan's steps promise, stated as the
 * number of nodes a frame lays out, in the style of {@link DrawOnChangeTest}. Headless, and read from
 * {@link LayoutCounters}, the same counters {@code meter} reports.
 */
class LayoutCostTest {

    static final float W = 400f;
    static final float H = 300f;

    /** Every glyph 8px wide and 16px tall, so a text's size follows its length. */
    static float mono(RetainedNode n, Axis axis, float px) {
        String s = n.textString();
        return axis == Axis.HORIZONTAL ? 8f * (s == null ? 0 : s.length()) : 16f;
    }

    /** Run one frame, and say what its layout did. */
    static LayoutCount frame(Gui gui) {
        LayoutCount before = LayoutCounters.total();
        Seams.of(gui).frame(W, H, LayoutCostTest::mono);
        return LayoutCounters.total().minus(before);
    }

    @Test
    void theFirstFrameLaysOutEveryNodeOnceAndAStillOneNone() {
        try (Gui gui = new Gui(Atchung.create())) {
            gui.root().children(gui.box().width(Length.dp(40)).height(Length.dp(20)),
                    gui.box().width(Length.dp(40)).height(Length.dp(20)),
                    gui.box().width(Length.dp(40)).height(Length.dp(20)));
            LayoutCount first = frame(gui);
            assertEquals(1, first.passes(), "one pass");
            assertEquals(4, first.laidOut(), "the root and its three children, each once");
            assertEquals(LayoutCount.NONE, frame(gui), "nothing changed, so nothing is laid out");
        }
    }

    /** A list of twenty 10px rows in a 100px column that scrolls: the scroller a wheel, a bar and scrollTo move. */
    static Node list(Gui gui) {
        Node list = gui.column().width(Length.FILL).height(Length.dp(100)).scroll(false, true);
        for (int i = 0; i < 20; i++) {
            list.append(gui.box().width(Length.FILL).height(Length.dp(10)));
        }
        gui.root().children(list);
        return list;
    }

    static RetainedNode find(RetainedNode n, long id) {
        if (n.id == id) {
            return n;
        }
        for (RetainedNode c : n.children) {
            RetainedNode f = find(c, id);
            if (f != null) {
                return f;
            }
        }
        return null;
    }

    static void publish(Gui gui, sibarum.tactroller.api.InputEvent e) {
        gui.bus().publish(gui.input(), e);
    }

    /** §S1: a wheel step moves the rows it scrolls, and lays out nothing. */
    @Test
    void aWheelStepIsAShiftAndLaysOutNothing() {
        try (Gui gui = new Gui(Atchung.create())) {
            list(gui);
            frame(gui);
            publish(gui, new sibarum.tactroller.api.InputEvent.Scrolled(0, -1, 50, 50, 0));
            LayoutCount did = frame(gui);
            assertEquals(0, did.passes(), "no layout pass");
            assertEquals(0, did.laidOut(), "a scroll is not a size");
            assertEquals(20, did.shifted(), "every row moved, once");
        }
    }

    /** §S1: so does {@code scrollTo}. */
    @Test
    void scrollToIsAShiftAndLaysOutNothing() {
        try (Gui gui = new Gui(Atchung.create())) {
            Node list = list(gui);
            frame(gui);
            list.scrollTo(Float.NaN, 30f);
            LayoutCount did = frame(gui);
            assertEquals(0, did.laidOut());
            assertEquals(20, did.shifted());
            list.scrollTo(Float.NaN, 30f);
            assertEquals(LayoutCount.NONE, frame(gui), "the same offset again moves nothing");
        }
    }

    /** §S1: a reveal used to pay for a second pass; it is a shift too. */
    @Test
    void aRevealIsAShiftAndLaysOutNothing() {
        try (Gui gui = new Gui(Atchung.create())) {
            Node list = gui.column().width(Length.FILL).height(Length.dp(100)).scroll(false, true);
            Node last = null;
            for (int i = 0; i < 20; i++) {
                last = gui.box().width(Length.FILL).height(Length.dp(10));
                list.append(last);
            }
            gui.root().children(list);
            frame(gui);
            last.scrollIntoView();
            LayoutCount did = frame(gui);
            assertEquals(0, did.laidOut());
            assertEquals(20, did.shifted());
        }
    }

    /** §S1: and dragging the scrollbar's thumb. */
    @Test
    void aScrollbarDragIsAShiftAndLaysOutNothing() {
        try (Gui gui = new Gui(Atchung.create())) {
            Node list = list(gui);
            RetainedNode n = find(Seams.of(gui).frame(W, H, LayoutCostTest::mono), list.id());
            float[] thumb = n.vThumbRect();
            int x = Math.round(thumb[0] + thumb[2] / 2f);
            int y = Math.round(thumb[1] + 2f);
            publish(gui, new sibarum.tactroller.api.InputEvent.ButtonPressed(
                    sibarum.tactroller.api.MouseButton.LEFT, x, y, 0));
            frame(gui);
            publish(gui, new sibarum.tactroller.api.InputEvent.PointerMoved(x, y + 20, 0, 20, 0));
            LayoutCount did = frame(gui);
            assertEquals(0, did.laidOut(), "a drag of the thumb is a scroll, and a scroll is not a size");
            assertEquals(20, did.shifted());
        }
    }

    /**
     * §S3: nested auto-sized boxes are measured once per question, however deep. Before the cache, each level's
     * {@code place} measured its children up to three times and each measure recursed, so the measuring a full pass did
     * grew with the depth of the nesting; with it, what is computed is a small multiple of the nodes, and the rest is
     * answered from the node.
     */
    @Test
    void aFullPassMeasuresEachNodeOncePerQuestion() {
        try (Gui gui = new Gui(Atchung.create())) {
            Node inner = gui.text("the innermost words, which wrap");
            for (int i = 0; i < 8; i++) {
                inner = gui.column().children(gui.row().children(inner, gui.text("beside " + i)));
            }
            gui.root().children(inner);
            LayoutCount did = frame(gui);
            long computed = did.measured() - did.measureHits();
            System.out.println("[LayoutCostTest] nested 8 deep: laid_out=" + did.laidOut() + " measured="
                    + did.measured() + " hits=" + did.measureHits() + " computed=" + computed + " text_hits="
                    + did.textHits());
            assertEquals(true, did.measureHits() > 0, "the repeated questions are answered from the node");
            assertEquals(true, computed <= 4 * did.laidOut(),
                    "at most the four questions a node is asked (two axes, least or not) per node laid out: " + did);
        }
    }

    /**
     * §S4: a label's new text inside a fixed-width cell lays out that one leaf. The cell's size does not depend on its
     * content, and the label's measured size did not change, so nothing above it is placed again.
     */
    @Test
    void aLabelsTextInAFixedWidthCellLaysOutOneNode() {
        try (Gui gui = new Gui(Atchung.create())) {
            Node label = gui.text("x = 2");
            Node cell = gui.box().width(Length.dp(120)).height(Length.dp(30)).children(label);
            Node row = gui.row().children(cell, gui.text("beside it"), gui.box().width(Length.dp(40)).height(Length.dp(20)));
            gui.root().children(row, gui.text("below"));
            frame(gui);
            label.text("x = 3");
            LayoutCount did = frame(gui);
            assertEquals(1, did.passes());
            assertEquals(1, did.laidOut(), "the label alone: " + did);
        }
    }

    /**
     * §S4: a label that grows in a fixed-size row lays out the row, whose arrangement its width changed, and itself.
     * The label after it moves along and is not laid out again; the row's own size is fixed, so the walk stops there.
     */
    @Test
    void aLabelThatGrowsLaysOutItsParentAndStopsWhereTheSizeHeld() {
        try (Gui gui = new Gui(Atchung.create())) {
            Node label = gui.text("short");
            Node after = gui.text("after");
            Node row = gui.row().width(Length.dp(300)).height(Length.dp(40)).children(gui.text("before"), label, after);
            gui.root().children(row, gui.text("below"));
            frame(gui);
            label.text("rather longer");
            LayoutCount did = frame(gui);
            assertEquals(1, did.passes());
            assertEquals(2, did.laidOut(), "the row and the label: " + did);
            assertEquals(1, did.shifted(), "the label after it, moved along with nothing in it laid out");
        }
    }

    /**
     * §S4: a row added to a list lays out the list and the new row. The rows already there keep their boxes and are
     * not visited; the list's own size is its parent's, so its parent is not visited either.
     */
    @Test
    void aRowAddedToAListLaysOutTheListAndTheNewRow() {
        try (Gui gui = new Gui(Atchung.create())) {
            Node list = list(gui);
            frame(gui);
            list.append(gui.box().width(Length.FILL).height(Length.dp(10)));
            LayoutCount did = frame(gui);
            assertEquals(1, did.passes());
            assertEquals(2, did.laidOut(), "the list and the new row: " + did);
        }
    }

    @Test
    void aColourLaysOutNothing() {
        try (Gui gui = new Gui(Atchung.create())) {
            Node box = gui.box().width(Length.dp(40)).height(Length.dp(20));
            gui.root().children(box);
            frame(gui);
            box.background(gui.theme().color(Role.DANGER));
            assertEquals(0, frame(gui).laidOut(), "a colour is not a size");
        }
    }
}
