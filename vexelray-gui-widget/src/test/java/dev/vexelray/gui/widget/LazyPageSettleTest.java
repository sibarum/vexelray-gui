package dev.vexelray.gui.widget;

import dev.vexelray.gui.core.layout.Rect;
import dev.vexelray.gui.core.model.SemanticNode;
import dev.vexelray.gui.core.spi.Seams;
import org.junit.jupiter.api.Test;
import sibarum.tactroller.api.InputEvent;
import sibarum.tactroller.api.MouseButton;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>A settle after opening a lazily built page finds the page</b> (the calculator's FN-24, loudness.md E1).
 *
 * <p>The finding: {@code settle} was blind to a handler in flight, because what the loop owed was only what had been
 * published, and a {@code Rail}, {@code Tabs} or {@code Popout} page is built in response to being opened, so the
 * first {@code find} inside one raced the handler building it. The plan's fix was a counter around the handler lane.
 * The lane has since gone: handlers run in the frame's dispatch, a page is built in the widget tick from the
 * {@code OPENED} message, and {@code Owed} keeps one count across the wake, the frame and what the frame dispatched,
 * never touching zero while work is handed between them. This holds that claim on the case FN-24 was about, with
 * {@code frameOwed} standing in for {@code settle}, which waits on exactly it.
 */
class LazyPageSettleTest {

    private static boolean described(HeadlessGui h, String text) {
        for (SemanticNode n : h.gui.semanticSnapshot().nodes().values()) {
            if (text.equals(n.name()) && n.visible()) {
                return true;
            }
        }
        return false;
    }

    @Test
    void theFirstMomentNothingIsOwedAfterOpeningARailPanelIsAfterItsPageIsBuilt() {
        try (HeadlessGui h = new HeadlessGui()) {
            Rail rail = new Rail(h.gui).item("layers", h.gui.text("L"), "Layers");
            InspectorTest.pages(h, rail, java.util.Map.of("layers", into -> into.append(h.gui.text("layer rows"))));
            h.gui.root().children(rail.node(), rail.panel());
            h.frames(3);
            assertTrue(!Seams.of(h.gui).frameOwed(), "a still tree owes nothing before the click");
            assertTrue(!described(h, "layer rows"), "and the page has not been built: it is built on first opening");

            Rect tile = rail.tile("layers").layout().rect();
            int x = (int) (tile.x() + tile.w() / 2);
            int y = (int) (tile.y() + tile.h() / 2);
            // Published and woken for, as the automation driver injects a click, and no frame has taken it yet.
            h.gui.bus().publish(h.gui.input(), new InputEvent.ButtonPressed(MouseButton.LEFT, x, y, 0));
            h.gui.bus().publish(h.gui.input(), new InputEvent.ButtonReleased(MouseButton.LEFT, x, y, 0));
            h.gui.wakeForInput();
            assertTrue(Seams.of(h.gui).frameOwed(), "a click not yet taken by a frame is owed");

            int frames = 0;
            while (Seams.of(h.gui).frameOwed() && frames < 20) {
                h.frame();
                frames++;
            }
            assertTrue(!Seams.of(h.gui).frameOwed(), "the loop catches up within " + frames + " frames");
            assertTrue(described(h, "layer rows"),
                    "and the moment it says nothing is owed, the page the click opened is built and described");
        }
    }
}
