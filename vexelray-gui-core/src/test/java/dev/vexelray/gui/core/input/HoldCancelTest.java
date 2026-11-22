package dev.vexelray.gui.core.input;

import dev.vexelray.gui.core.model.PropKey;
import dev.vexelray.gui.core.model.RetainedNode;
import org.junit.jupiter.api.Test;
import sibarum.atchung.Atchung;
import sibarum.atchung.Topic;
import sibarum.tactroller.api.InputEvent;
import sibarum.tactroller.api.Key;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * How a key hold is cancelled (docs/plans/hold.md §5): ended for the person, every holder at once, by Escape, by the
 * window losing focus or closing, by the holding node becoming disabled, hidden or removed, and by {@code cancelHold}
 * (a paused keymap). Each test is a key row of §5.1's table; the pointer rows are step 4's.
 */
class HoldCancelTest {

    private static final Topic<ClickEvent> CLICKS = Topic.of("test.clicks", ClickEvent.class);
    private static final String TALK = "test.talk";
    private static final Shortcut SPACE = Shortcut.of(Key.SPACE);

    private final Atchung bus = Atchung.create();
    private final InputDispatcher d = new InputDispatcher(bus, "test", CLICKS);
    private final Map<Long, RetainedNode> index = new HashMap<>();
    private final RetainedNode root = node(0, null);
    private final RetainedNode panel = node(1, root);
    private final RetainedNode button = node(2, panel);
    private final RetainedNode other = node(3, root);
    private long now;

    HoldCancelTest() {
        d.nodeLookup(index::get);
        d.holdNanos(() -> now);
        d.setFocusable(2, true);
        d.setFocusable(3, true);
    }

    private RetainedNode node(long id, RetainedNode parent) {
        RetainedNode n = new RetainedNode(id);
        n.w = 10;
        n.h = 10;
        if (parent != null) {
            n.parent = parent;
            parent.children.add(n);
        }
        index.put(id, n);
        return n;
    }

    private void send(InputEvent e) {
        bus.publish(InputTopics.input("test"), e);
        d.dispatch(root);
    }

    private void down(Key k, long t) {
        send(new InputEvent.KeyPressed(k, t));
    }

    private void up(Key k, long t) {
        send(new InputEvent.KeyReleased(k, t));
    }

    /** Escape cancels the hold at Escape's own time, and reaches nothing else: not a claim on it, not the focus. */
    @Test
    void escapeCancelsAndGoesNoFurther() {
        List<String> log = new ArrayList<>();
        d.focus(3);
        d.onKey(3, e -> log.add("key " + e.key()));
        d.claim(3, Shortcut.of(Key.ESCAPE), ClaimScope.GLOBAL, () -> log.add("escape claim"));
        d.claimHold(2, SPACE, ClaimScope.GLOBAL, TALK);

        down(Key.SPACE, 0);
        down(Key.ESCAPE, 30);

        Hold h = d.hold(TALK);
        assertFalse(h.down());
        assertEquals(Hold.End.CANCELLED, h.end());
        assertEquals(30, h.heldNanos());
        assertEquals(List.of(), log, "Escape was the hold's");

        up(Key.SPACE, 90);
        assertEquals(h, d.hold(TALK), "the key was let go of: its release ends nothing more");
    }

    /** With no hold down, Escape is Escape. */
    @Test
    void escapeWithNothingHeldIsEscape() {
        List<String> log = new ArrayList<>();
        d.claim(3, Shortcut.of(Key.ESCAPE), ClaimScope.GLOBAL, () -> log.add("escape claim"));
        d.claimHold(2, SPACE, ClaimScope.GLOBAL, TALK);

        down(Key.SPACE, 0);
        up(Key.SPACE, 10);
        down(Key.ESCAPE, 20);

        assertEquals(List.of("escape claim"), log);
        assertEquals(Hold.End.RELEASED, d.hold(TALK).end());
    }

    /** One Escape cancels every hold that is down. */
    @Test
    void escapeCancelsEveryHold() {
        d.claimHold(2, SPACE, ClaimScope.GLOBAL, TALK);
        d.claimHold(2, Shortcut.of(Key.T), ClaimScope.GLOBAL, "test.pan");

        down(Key.SPACE, 0);
        down(Key.T, 0);
        down(Key.ESCAPE, 10);

        assertEquals(Hold.End.CANCELLED, d.hold(TALK).end());
        assertEquals(Hold.End.CANCELLED, d.hold("test.pan").end());
    }

    /** A backend that sends only the focus edge, no unwound releases before it: the key holder is cancelled there. */
    @Test
    void focusLostWithNoUnwoundReleaseCancels() {
        d.claimHold(2, SPACE, ClaimScope.GLOBAL, TALK);

        down(Key.SPACE, 0);
        send(new InputEvent.FocusChanged(false, 40));

        Hold h = d.hold(TALK);
        assertEquals(Hold.End.CANCELLED, h.end());
        assertEquals(40, h.heldNanos(), "at the focus edge's time");

        up(Key.SPACE, 80);
        assertEquals(h, d.hold(TALK), "a lifted release after it is nobody's");
    }

    /** Focus comes back with the key still down: the hold stays ended, and the person presses again. */
    @Test
    void focusComingBackDoesNotResume() {
        d.claimHold(2, SPACE, ClaimScope.GLOBAL, TALK);

        down(Key.SPACE, 0);
        send(new InputEvent.FocusChanged(false, 40));
        send(new InputEvent.FocusChanged(true, 60));

        assertFalse(d.hold(TALK).down());
        assertEquals(1, d.hold(TALK).starts());
    }

    /** The holding node disabled, itself or by an ancestor: cancelled before the next frame's input. */
    @Test
    void disablingTheHoldingNodeCancels() {
        d.claimHold(2, SPACE, ClaimScope.GLOBAL, TALK);

        down(Key.SPACE, 0);
        panel.set(PropKey.DISABLED, true);
        now = 55;
        d.dispatch(root);

        Hold h = d.hold(TALK);
        assertEquals(Hold.End.CANCELLED, h.end());
        assertEquals(55, h.heldNanos(), "stamped when the dispatcher saw it");

        up(Key.SPACE, 90);
        assertEquals(h, d.hold(TALK));
    }

    /** The holding node hidden, itself or by an ancestor: cancelled. */
    @Test
    void hidingTheHoldingNodeCancels() {
        d.claimHold(2, SPACE, ClaimScope.GLOBAL, TALK);

        down(Key.SPACE, 0);
        panel.set(PropKey.VISIBLE, false);
        now = 20;
        d.dispatch(root);

        assertEquals(Hold.End.CANCELLED, d.hold(TALK).end());
    }

    /** The holding node removed from the tree (the reconciler's removal seam): cancelled at once. */
    @Test
    void removingTheHoldingNodeCancels() {
        d.claimHold(2, SPACE, ClaimScope.GLOBAL, TALK);

        down(Key.SPACE, 0);
        now = 35;
        d.clearHandlers(2);

        assertEquals(Hold.End.CANCELLED, d.hold(TALK).end());
        assertEquals(35, d.hold(TALK).heldNanos());
        up(Key.SPACE, 50);
        down(Key.SPACE, 60);
        assertEquals(1, d.hold(TALK).starts(), "its claim went with it");
    }

    /** Another node closing does not touch a hold it has no claim in. */
    @Test
    void anotherNodeClosingDoesNothing() {
        d.claimHold(2, SPACE, ClaimScope.GLOBAL, TALK);

        down(Key.SPACE, 0);
        other.set(PropKey.DISABLED, true);
        other.set(PropKey.VISIBLE, false);
        d.dispatch(root);
        d.clearHandlers(3);

        assertTrue(d.hold(TALK).down());
    }

    /** Every holder at once: one holding node closing cancels the hold, though another node's key still holds it. */
    @Test
    void aClosedHoldersNodeCancelsEveryHolder() {
        d.claimHold(2, SPACE, ClaimScope.GLOBAL, TALK);
        d.claimHold(3, Shortcut.of(Key.T), ClaimScope.GLOBAL, TALK);

        down(Key.SPACE, 0);
        down(Key.T, 10);
        button.set(PropKey.DISABLED, true);
        d.dispatch(root);

        assertEquals(Hold.End.CANCELLED, d.hold(TALK).end());
        up(Key.T, 70);
        assertEquals(Hold.End.CANCELLED, d.hold(TALK).end(), "T was let go of with it");
    }

    /** {@code cancelHold} (a paused keymap): cancelled now, the key let go of; the claim stays, so a new press holds. */
    @Test
    void cancelHoldLetsTheKeysGoAndKeepsTheClaim() {
        d.claimHold(2, SPACE, ClaimScope.GLOBAL, TALK);

        down(Key.SPACE, 0);
        now = 15;
        d.cancelHold(TALK);
        d.dispatch(root);   // it lands before the next frame's input
        assertEquals(Hold.End.CANCELLED, d.hold(TALK).end());
        assertEquals(15, d.hold(TALK).heldNanos());

        up(Key.SPACE, 30);
        assertEquals(Hold.End.CANCELLED, d.hold(TALK).end(), "its release is nobody's");

        down(Key.SPACE, 100);
        assertTrue(d.hold(TALK).down());
        assertEquals(2, d.hold(TALK).starts());
    }

    /** Cancelling what is not held changes nothing and publishes nothing. */
    @Test
    void cancellingWhatIsNotHeldIsNothing() {
        List<Hold> heard = new ArrayList<>();
        bus.subscribe(Hold.HELD, heard::add);
        d.cancelHold(TALK);
        d.dispatch(root);   // it lands before the next frame's input
        assertEquals(Hold.idle(TALK), d.hold(TALK));
        assertEquals(List.of(), heard);
    }

    /** The window closing cancels what is held, and says so on the bus before it lets go of it. */
    @Test
    void closingCancelsAndSaysSo() {
        List<Hold> heard = new ArrayList<>();
        bus.subscribe(Hold.HELD, heard::add);
        d.claimHold(2, SPACE, ClaimScope.GLOBAL, TALK);

        down(Key.SPACE, 0);
        now = 25;
        d.close();

        assertEquals(2, heard.size());
        assertEquals(Hold.End.CANCELLED, heard.get(1).end());
        assertEquals(25, heard.get(1).heldNanos());
    }
}
