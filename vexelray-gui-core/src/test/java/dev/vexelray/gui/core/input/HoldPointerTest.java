package dev.vexelray.gui.core.input;

import dev.vexelray.gui.core.model.PropKey;
import dev.vexelray.gui.core.model.RetainedNode;
import org.junit.jupiter.api.Test;
import sibarum.atchung.Atchung;
import sibarum.atchung.Topic;
import sibarum.tactroller.api.InputEvent;
import sibarum.tactroller.api.Key;
import sibarum.tactroller.api.MouseButton;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pointer holders (docs/plans/hold.md §5): a node holds exactly while it looks pressed. Each test is a pointer row of
 * §5.1's table, or one of the ways a pointer hold is cancelled for the person.
 */
class HoldPointerTest {

    private static final Topic<ClickEvent> CLICKS = Topic.of("test.clicks", ClickEvent.class);
    private static final String TALK = "test.talk";

    private final Atchung bus = Atchung.create();
    private final InputDispatcher d = new InputDispatcher(bus, "test", CLICKS);
    private final Map<Long, RetainedNode> index = new HashMap<>();
    private final RetainedNode root = node(0, 0, 200, null);
    private final RetainedNode button = node(1, 0, 50, root);
    private final RetainedNode other = node(2, 100, 50, root);
    private long now;

    HoldPointerTest() {
        d.nodeLookup(index::get);
        d.holdNanos(() -> now);
        d.holdOnPress(1, TALK);
    }

    private RetainedNode node(long id, float x, float size, RetainedNode parent) {
        RetainedNode n = new RetainedNode(id);
        n.x = x;
        n.w = size;
        n.h = size;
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

    private void press(int x, int y, long t) {
        send(new InputEvent.ButtonPressed(MouseButton.LEFT, x, y, t));
    }

    private void move(int x, int y, long t) {
        send(new InputEvent.PointerMoved(x, y, 0, 0, t));
    }

    private void lift(int x, int y, long t) {
        send(new InputEvent.ButtonReleased(MouseButton.LEFT, x, y, t));
    }

    @Test
    void holdsFromThePressToTheReleaseOverIt() {
        List<Hold> heard = new ArrayList<>();
        bus.subscribe(Hold.HELD, heard::add);

        move(10, 10, 0);
        press(10, 10, 100);
        assertTrue(d.hold(TALK).down());
        assertEquals(100, d.hold(TALK).downSince(), "from the press's own capture time");

        lift(10, 10, 350);
        Hold h = d.hold(TALK);
        assertEquals(Hold.End.RELEASED, h.end());
        assertEquals(250, h.heldNanos());
        assertEquals(2, heard.size(), "a start and an end");
    }

    /** It no longer looks pressed: the holder ends, cancelled. Back on with the button down: a new start. */
    @Test
    void slidingOffCancelsAndSlidingBackHoldsAgain() {
        press(10, 10, 0);
        move(70, 10, 40);
        assertEquals(Hold.End.CANCELLED, d.hold(TALK).end());
        assertEquals(40, d.hold(TALK).heldNanos());

        move(20, 20, 100);
        assertTrue(d.hold(TALK).down());
        assertEquals(2, d.hold(TALK).starts());

        lift(20, 20, 130);
        assertEquals(Hold.End.RELEASED, d.hold(TALK).end());
        assertEquals(70, d.hold(TALK).heldNanos());
    }

    /** Capture keeps the motion coming outside the window; the release out there ends nothing more. */
    @Test
    void leavingTheWindowCancelsAndTheReleaseOutsideIsNothing() {
        press(10, 10, 0);
        move(-40, -40, 20);
        Hold left = d.hold(TALK);
        assertEquals(Hold.End.CANCELLED, left.end());

        lift(-40, -40, 60);
        assertEquals(left, d.hold(TALK));
    }

    /** The hand is still on the button: another window taking focus does not end a pointer hold. */
    @Test
    void anotherWindowTakingFocusCarriesOn() {
        press(10, 10, 0);
        send(new InputEvent.FocusChanged(false, 30));
        assertTrue(d.hold(TALK).down());

        lift(10, 10, 80);
        assertEquals(Hold.End.RELEASED, d.hold(TALK).end());
    }

    /** Both a key and the pointer hold it, and focus is lost: the key's holder ends, and the pointer's still holds. */
    @Test
    void focusLostEndsOnlyTheKeysHolder() {
        d.claimHold(1, Shortcut.of(Key.SPACE), ClaimScope.GLOBAL, TALK);

        press(10, 10, 0);
        send(new InputEvent.KeyPressed(Key.SPACE, 10));
        send(new InputEvent.FocusChanged(false, 30));
        assertTrue(d.hold(TALK).down());
        assertEquals(1, d.hold(TALK).starts());

        lift(10, 10, 90);
        assertEquals(Hold.End.RELEASED, d.hold(TALK).end());
        assertEquals(90, d.hold(TALK).heldNanos());
    }

    /** Pressed elsewhere and slid on: it does not look pressed, so it holds nothing. */
    @Test
    void aPressFromElsewhereDoesNotHold() {
        press(110, 10, 0);
        move(10, 10, 20);
        assertFalse(d.hold(TALK).down());
        lift(10, 10, 40);
        assertEquals(Hold.idle(TALK), d.hold(TALK));
    }

    /** Escape: cancelled, and the rest of that press holds nothing, slid off and back or not. The next press holds. */
    @Test
    void escapeSpendsThePress() {
        press(10, 10, 0);
        send(new InputEvent.KeyPressed(Key.ESCAPE, 25));
        assertEquals(Hold.End.CANCELLED, d.hold(TALK).end());
        assertEquals(25, d.hold(TALK).heldNanos());

        move(70, 10, 30);
        move(10, 10, 40);
        assertFalse(d.hold(TALK).down(), "not this one");
        lift(10, 10, 50);
        assertEquals(Hold.End.CANCELLED, d.hold(TALK).end());

        press(10, 10, 100);
        assertTrue(d.hold(TALK).down());
        assertEquals(2, d.hold(TALK).starts());
    }

    @Test
    void disablingTheButtonCancels() {
        press(10, 10, 0);
        button.set(PropKey.DISABLED, true);
        now = 45;
        d.dispatch(root);

        assertEquals(Hold.End.CANCELLED, d.hold(TALK).end());
        assertEquals(45, d.hold(TALK).heldNanos());
        lift(10, 10, 60);
        assertEquals(Hold.End.CANCELLED, d.hold(TALK).end());
    }

    @Test
    void hidingTheButtonCancels() {
        press(10, 10, 0);
        root.set(PropKey.VISIBLE, false);
        d.dispatch(root);
        assertEquals(Hold.End.CANCELLED, d.hold(TALK).end());
    }

    @Test
    void removingTheButtonCancelsAndLetsGo() {
        press(10, 10, 0);
        now = 15;
        d.clearHandlers(1);
        assertEquals(Hold.End.CANCELLED, d.hold(TALK).end());

        lift(10, 10, 20);
        press(10, 10, 30);
        assertFalse(d.hold(TALK).down(), "it holds nothing any more");
    }

    /** A pointer holder and a key holder are one hold: the pointer joins what the key began, and the last ends it. */
    @Test
    void aKeyAndThePointerAreOneHold() {
        d.claimHold(1, Shortcut.of(Key.SPACE), ClaimScope.GLOBAL, TALK);

        send(new InputEvent.KeyPressed(Key.SPACE, 0));
        press(10, 10, 10);
        send(new InputEvent.KeyReleased(Key.SPACE, 20));
        assertTrue(d.hold(TALK).down(), "the pointer still holds it");
        move(70, 10, 50);

        assertEquals(1, d.hold(TALK).starts());
        assertEquals(Hold.End.CANCELLED, d.hold(TALK).end(), "the pointer was the last, and it slid off");
        assertEquals(50, d.hold(TALK).heldNanos());
    }

    /** Another node's press, with no hold of its own, holds nothing anywhere. */
    @Test
    void otherNodesAreNotHolders() {
        press(110, 10, 0);
        lift(110, 10, 10);
        assertEquals(Hold.idle(TALK), d.hold(TALK));
    }
}
