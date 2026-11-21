package dev.vexelray.gui.core.input;

import dev.vexelray.gui.core.model.RetainedNode;
import org.junit.jupiter.api.Test;
import sibarum.atchung.Atchung;
import sibarum.atchung.Topic;
import sibarum.tactroller.api.InputEvent;
import sibarum.tactroller.api.Key;
import sibarum.tactroller.api.Modifier;
import sibarum.tactroller.api.Release;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Hold claims (docs/plans/hold.md §4): resolved as any claim, but only at the press; from then the key is latched to
 * its hold, and only its own release lets go, whatever focus, claims or modifiers did meanwhile.
 */
class HoldClaimTest {

    private static final Topic<ClickEvent> CLICKS = Topic.of("test.clicks", ClickEvent.class);
    private static final String TALK = "test.talk";
    private static final Shortcut SPACE = Shortcut.of(Key.SPACE);

    /** A root with two focusable children. */
    private static RetainedNode tree() {
        RetainedNode root = new RetainedNode(0);
        for (long id = 1; id <= 2; id++) {
            RetainedNode c = new RetainedNode(id);
            c.w = 10;
            c.h = 10;
            c.parent = root;
            root.children.add(c);
        }
        root.w = 100;
        root.h = 100;
        return root;
    }

    private final Atchung bus = Atchung.create();
    private final InputDispatcher d = new InputDispatcher(bus, "test", CLICKS);
    private final RetainedNode root = tree();

    {
        d.setFocusable(1, true);
        d.setFocusable(2, true);
    }

    private void down(Key k, long t) {
        bus.publish(InputTopics.input("test"), new InputEvent.KeyPressed(k, t));
        d.dispatch(root);
    }

    private void up(Key k, long t) {
        up(k, Release.LIFTED, t);
    }

    private void up(Key k, Release why, long t) {
        bus.publish(InputTopics.input("test"), new InputEvent.KeyReleased(k, why, t));
        d.dispatch(root);
    }

    @Test
    void theKeyHoldsFromItsPressToItsRelease() {
        List<Hold> heard = new ArrayList<>();
        bus.subscribe(Hold.HELD, heard::add);
        d.claimHold(1, SPACE, ClaimScope.GLOBAL, TALK);

        down(Key.SPACE, 100);
        Hold open = d.hold(TALK);
        assertTrue(open.down());
        assertEquals(1, open.starts());
        assertEquals(100, open.downSince(), "from the press's own capture time");

        up(Key.SPACE, 400);
        Hold ended = d.hold(TALK);
        assertFalse(ended.down());
        assertEquals(300, ended.heldNanos());
        assertEquals(Hold.End.RELEASED, ended.end());
        assertEquals(List.of(open, ended), heard, "each change is published on HELD");
    }

    /** The claim was resolved at the press: focus moving away while the key is down lets go of nothing. */
    @Test
    void focusMovingAwayDoesNotLetGo() {
        d.focus(1);
        d.claimHold(1, SPACE, ClaimScope.FOCUSED, TALK);

        down(Key.SPACE, 0);
        d.focus(2);
        d.dispatch(root);
        assertTrue(d.hold(TALK).down(), "the key is still down");

        up(Key.SPACE, 50);
        assertEquals(Hold.End.RELEASED, d.hold(TALK).end(), "and its own release is still the release");
    }

    /** Modifiers count only at the press: people let go of a chord in either order. */
    @Test
    void lettingGoOfTheModifierFirstDoesNotLetGo() {
        d.claimHold(1, Shortcut.of(Key.SPACE, Modifier.CONTROL), ClaimScope.GLOBAL, TALK);

        down(Key.LEFT_CONTROL, 0);
        down(Key.SPACE, 10);
        assertTrue(d.hold(TALK).down());
        up(Key.LEFT_CONTROL, 20);
        assertTrue(d.hold(TALK).down(), "Ctrl came up first; Space still holds it");
        down(Key.LEFT_ALT, 30);
        assertTrue(d.hold(TALK).down(), "nor does a modifier pressed during it change anything");

        up(Key.SPACE, 90);
        assertEquals(80, d.hold(TALK).heldNanos());
    }

    /** Rebinding mid-hold: the claim goes, the latched key still finishes its hold, and the next press holds nothing. */
    @Test
    void releasingTheClaimMidHoldLeavesTheKeyToFinish() {
        d.claimHold(1, SPACE, ClaimScope.GLOBAL, TALK);

        down(Key.SPACE, 0);
        d.releaseClaim(1, SPACE);
        up(Key.SPACE, 40);
        assertEquals(Hold.End.RELEASED, d.hold(TALK).end());
        assertEquals(40, d.hold(TALK).heldNanos());

        down(Key.SPACE, 100);
        assertFalse(d.hold(TALK).down(), "the claim is gone, so the next press is nobody's hold");
        assertEquals(1, d.hold(TALK).starts());
    }

    /** A release unwound by focus leaving is not the person letting go: the hold is cancelled, not ended by them. */
    @Test
    void anUnwoundReleaseCancels() {
        d.claimHold(1, SPACE, ClaimScope.GLOBAL, TALK);

        down(Key.SPACE, 0);
        up(Key.SPACE, Release.UNWOUND, 25);

        Hold ended = d.hold(TALK);
        assertFalse(ended.down());
        assertEquals(Hold.End.CANCELLED, ended.end());
        assertEquals(25, ended.heldNanos(), "it was still held for as long as it was");
    }

    /** Ranked as any claim: a focused node's claim on the same chord outranks a global hold. */
    @Test
    void aNarrowerClaimOutranksAHold() {
        d.focus(2);
        List<String> log = new ArrayList<>();
        d.claimHold(1, SPACE, ClaimScope.GLOBAL, TALK);
        d.claim(2, SPACE, ClaimScope.FOCUSED, () -> log.add("space"));

        down(Key.SPACE, 0);

        assertEquals(List.of("space"), log);
        assertFalse(d.hold(TALK).down());
    }

    /** A held key is the hold's: the focused node's key handler never hears it, and it does not auto-repeat there. */
    @Test
    void theHeldKeyReachesNothingElse() {
        d.focus(2);
        List<KeyEvent> keys = new ArrayList<>();
        d.onKey(2, keys::add);
        d.claimHold(1, SPACE, ClaimScope.GLOBAL, TALK);

        down(Key.SPACE, 0);
        up(Key.SPACE, 10);

        assertEquals(List.of(), keys);
    }

    /** Two keys bound to one hold are two holders of it: one start, and it ends with the last. */
    @Test
    void twoKeysHoldingOneHoldAreOneHold() {
        d.claimHold(1, SPACE, ClaimScope.GLOBAL, TALK);
        d.claimHold(1, Shortcut.of(Key.T), ClaimScope.GLOBAL, TALK);

        down(Key.SPACE, 0);
        down(Key.T, 10);
        up(Key.SPACE, 20);
        assertTrue(d.hold(TALK).down(), "T still holds it");
        up(Key.T, 60);

        assertEquals(1, d.hold(TALK).starts());
        assertEquals(60, d.hold(TALK).heldNanos());
    }

    /** A release with no latched press is nobody's: a key held since before the claim was made ends nothing. */
    @Test
    void aReleaseWithNoLatchedPressIsNobodys() {
        d.claimHold(1, SPACE, ClaimScope.GLOBAL, TALK);
        up(Key.SPACE, 5);
        assertEquals(Hold.idle(TALK), d.hold(TALK));
    }
}
