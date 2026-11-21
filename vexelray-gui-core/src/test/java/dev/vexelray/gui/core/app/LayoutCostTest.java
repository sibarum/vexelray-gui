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
