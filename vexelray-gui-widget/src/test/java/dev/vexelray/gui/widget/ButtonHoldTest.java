package dev.vexelray.gui.widget;

import dev.vexelray.gui.core.Node;
import dev.vexelray.gui.core.input.ClaimScope;
import dev.vexelray.gui.core.input.Hold;
import dev.vexelray.gui.core.input.Shortcut;
import dev.vexelray.gui.core.model.RetainedNode;
import dev.vexelray.gui.core.spi.Seams;
import org.junit.jupiter.api.Test;
import sibarum.tactroller.api.Key;

import java.util.ArrayList;
import java.util.List;
import java.util.function.DoubleConsumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A holding button (docs/plans/hold.md §6.2): held by the pointer and by Space or Enter while focused, never a
 * {@link Button#PRESSED}, looking held from any holder, rippling at a start and ringing at a cancel.
 */
class ButtonHoldTest {

    /** A ramp the test drives by hand; counts the cues it was asked to play. */
    private static final class Manual implements Ramp {
        int started;

        @Override
        public void run(DoubleConsumer progress, Runnable done) {
            started++;
        }
    }

    private static Button holding(HeadlessGui h) {
        Button b = new Button(h.gui, "Talk").holds("talk");
        h.gui.root().children(b.node());
        h.frame();
        return b;
    }

    private static float[] middle(HeadlessGui h, Node n) {
        RetainedNode r = h.retained(n);
        return new float[] {r.x + r.w / 2, r.y + r.h / 2};
    }

    @Test
    void thePointerHoldsItAndNoPressIsPublished() {
        try (HeadlessGui h = new HeadlessGui()) {
            Button b = holding(h);
            List<Hold> held = new ArrayList<>();
            List<Button.Pressed> pressed = new ArrayList<>();
            h.gui.mailbox(Hold.HELD, held::add, 1, java.util.Set.of(h.gui.address("talk")));
            h.gui.mailbox(Button.PRESSED, b.address(), pressed::add);
            float[] at = middle(h, b.node());

            h.press(at[0], at[1]).frame();
            assertTrue(b.held(), "held from the press, with no delay");

            h.release(at[0], at[1]).frame();
            assertFalse(b.held());
            assertEquals(Hold.End.RELEASED, held.get(held.size() - 1).end());
            assertEquals(List.of(), pressed, "a button does a thing once or while held, never both");
        }
    }

    @Test
    void spaceAndEnterHoldItWhileFocused() {
        try (HeadlessGui h = new HeadlessGui()) {
            Button b = holding(h);
            h.focus(b.node());

            h.down(Key.SPACE).frame().frame();
            assertTrue(b.held(), "Space holds it");
            h.up(Key.SPACE).frame().frame();
            assertFalse(b.held());

            h.down(Key.ENTER).frame().frame();
            assertTrue(b.held(), "and so does Enter");
            h.up(Key.ENTER).frame().frame();
            assertFalse(b.held());
        }
    }

    /** The look follows the command: a chord bound to the same hold, elsewhere, lights the button on screen. */
    @Test
    void aChordHoldingTheSameHoldLightsTheButton() {
        try (HeadlessGui h = new HeadlessGui()) {
            Button b = holding(h);
            Seams.of(h.gui).claimHold(h.gui.root(), Shortcut.of(Key.T), ClaimScope.GLOBAL, b.holdAddress());

            h.down(Key.T).frame().frame();
            assertTrue(b.held());
            h.up(Key.T).frame().frame();
            assertFalse(b.held());
        }
    }

    /** A start ripples once and a released hold just comes back to rest: one cue. */
    @Test
    void aReleasedHoldRipplesOnceAndNothingMore() {
        try (HeadlessGui h = new HeadlessGui()) {
            Manual ramp = new Manual();
            Button b = holding(h).ripple(new Cues(h.gui, TestClocks.drive(h, ramp)));
            h.focus(b.node());

            h.down(Key.SPACE).frame().frame();
            assertEquals(1, ramp.started, "a ripple at the start");
            h.frames(3);
            assertEquals(1, ramp.started, "and nothing during");
            h.up(Key.SPACE).frame().frame();
            assertEquals(1, ramp.started, "the person's own hand already said it ended");
        }
    }

    /** A hold the person did not end is seen to have ended: a ring, over the start's ripple. */
    @Test
    void aCancelledHoldRings() {
        try (HeadlessGui h = new HeadlessGui()) {
            Manual ramp = new Manual();
            Button b = holding(h).ripple(new Cues(h.gui, TestClocks.drive(h, ramp)));
            h.focus(b.node());

            h.down(Key.SPACE).frame().frame();
            h.down(Key.ESCAPE).frame().frame();

            assertFalse(b.held());
            assertEquals(2, ramp.started, "the start's ripple, then the cancel's ring");
        }
    }

    /** A disabled holding button cancels the hold in progress, and is not held by its keys any more. */
    @Test
    void disablingItCancels() {
        try (HeadlessGui h = new HeadlessGui()) {
            Button b = holding(h);
            List<Hold> held = new ArrayList<>();
            h.gui.mailbox(Hold.HELD, held::add, 1, java.util.Set.of(b.holdAddress()));
            h.focus(b.node());

            h.down(Key.SPACE).frame().frame();
            b.enabled(false);
            h.frame().frame();

            assertFalse(b.held());
            assertEquals(Hold.End.CANCELLED, held.get(held.size() - 1).end());
        }
    }

    /** Pressed and let go inside one frame: the start and the end arrive as one state, and both are shown. */
    @Test
    void aTapInsideAFrameStillRipples() {
        try (HeadlessGui h = new HeadlessGui()) {
            Manual ramp = new Manual();
            Button b = holding(h).ripple(new Cues(h.gui, TestClocks.drive(h, ramp)));
            h.focus(b.node());

            h.down(Key.SPACE).up(Key.SPACE).frame().frame();

            assertFalse(b.held());
            assertEquals(1, ramp.started);
        }
    }

    /**
     * The read model says it too (hold.md §7): a holding button is {@code held} while its hold is down from any holder,
     * a chord elsewhere included, so an agent can see that pressing the key lit the button.
     */
    @Test
    void theSemanticSnapshotSaysHeldFromAnyHolder() {
        try (HeadlessGui h = new HeadlessGui()) {
            Button b = holding(h);
            Seams.of(h.gui).claimHold(h.gui.root(), Shortcut.of(Key.T), ClaimScope.GLOBAL, b.holdAddress());
            long id = b.node().id();
            assertFalse(h.gui.semanticSnapshot().node(id).held());

            h.down(Key.T).frame();
            assertTrue(h.gui.semanticSnapshot().node(id).held(), "republished though nothing restyled yet");

            h.up(Key.T).frame();
            assertFalse(h.gui.semanticSnapshot().node(id).held());
        }
    }
}
