package dev.vexelray.gui.core.input;

import org.junit.jupiter.api.Test;
import sibarum.tactroller.api.Key;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The hold's accumulator alone (docs/plans/hold.md §3, §4): a reader that sees only the last version of a frame loses
 * nothing, any holder holds it, and only a holder's own release lets it go.
 */
class HoldsTest {

    private static final String TALK = "talk";
    private static final Hold.Holder POINTER = Hold.Holder.pointer(7);
    private static final Hold.Holder SPACE = Hold.Holder.key(Key.SPACE);
    private static final Hold.Holder T = Hold.Holder.key(Key.T);

    /** A tap inside one frame: the folded state alone says it began, ended, and for how long. */
    @Test
    void aTapInsideAFrameSurvivesTheFold() {
        Holds holds = new Holds();
        holds.press(TALK, SPACE, 100);
        Hold last = holds.release(TALK, SPACE, Hold.End.RELEASED, 130).orElseThrow();

        assertEquals(1, last.starts());
        assertEquals(30, last.heldNanos());
        assertFalse(last.down());
        assertEquals(Hold.End.RELEASED, last.end());
    }

    /** Two taps in one frame are two, and their times add. */
    @Test
    void twoTapsInAFrameAreTwo() {
        Holds holds = new Holds();
        holds.press(TALK, SPACE, 100);
        holds.release(TALK, SPACE, Hold.End.RELEASED, 110);
        holds.press(TALK, SPACE, 200);
        Hold last = holds.release(TALK, SPACE, Hold.End.RELEASED, 225).orElseThrow();

        assertEquals(2, last.starts());
        assertEquals(35, last.heldNanos());
    }

    /** Time held grows while it is held, and the release takes nothing back: the total never decreases. */
    @Test
    void timeHeldNeverGoesBack() {
        Holds holds = new Holds();
        Hold open = holds.press(TALK, SPACE, 1_000).orElseThrow();
        assertTrue(open.down());
        assertEquals(0, open.heldUntil(1_000));
        assertEquals(400, open.heldUntil(1_400));

        Hold closed = holds.release(TALK, SPACE, Hold.End.RELEASED, 1_500).orElseThrow();
        assertEquals(500, closed.heldUntil(1_500));
        assertEquals(500, closed.heldUntil(9_999), "a closed hold's clock stops");
        assertTrue(closed.heldUntil(1_500) >= open.heldUntil(1_400));
    }

    /** Two hands on one control are one hold: the second joining starts nothing, the first leaving ends nothing. */
    @Test
    void overlappingHoldersAreOneHold() {
        Holds holds = new Holds();
        Hold begun = holds.press(TALK, POINTER, 0).orElseThrow();
        assertEquals(Optional.empty(), holds.press(TALK, T, 10), "joining an open hold starts nothing");
        assertEquals(Optional.empty(), holds.release(TALK, POINTER, Hold.End.RELEASED, 20),
                "the key still holds it");
        assertTrue(holds.current(TALK).down());

        Hold ended = holds.release(TALK, T, Hold.End.RELEASED, 50).orElseThrow();
        assertEquals(1, ended.starts());
        assertEquals(50, ended.heldNanos(), "from the first press to the last release");
        assertEquals(0, begun.downSince());
    }

    /** A holder cancelled while another holds is just one hand gone; the last one cancelled cancels the hold. */
    @Test
    void theLastHolderSaysHowItEnded() {
        Holds holds = new Holds();
        holds.press(TALK, POINTER, 0);
        holds.press(TALK, SPACE, 5);
        assertEquals(Optional.empty(), holds.release(TALK, SPACE, Hold.End.CANCELLED, 8),
                "focus left, but the pointer is still on the button");

        Hold ended = holds.release(TALK, POINTER, Hold.End.CANCELLED, 12).orElseThrow();
        assertEquals(Hold.End.CANCELLED, ended.end());
        assertEquals(12, ended.heldNanos(), "a cancelled hold was still held for as long as it was");
    }

    /** Cancelling lets go of every holder at once. */
    @Test
    void cancelLetsGoOfEveryHolder() {
        Holds holds = new Holds();
        holds.press(TALK, POINTER, 0);
        holds.press(TALK, SPACE, 3);
        Hold ended = holds.cancel(TALK, 9).orElseThrow();

        assertFalse(ended.down());
        assertEquals(Hold.End.CANCELLED, ended.end());
        assertEquals(Optional.empty(), holds.release(TALK, SPACE, Hold.End.RELEASED, 20),
                "the key's real release comes later and is nobody's");
        assertEquals(Optional.empty(), holds.cancel(TALK, 30), "nothing held, nothing to cancel");
    }

    /** A release from something that is not holding is not one, and a holder pressing again changes nothing. */
    @Test
    void onlyAHolderReleasesAndOnlyOnce() {
        Holds holds = new Holds();
        assertEquals(Optional.empty(), holds.release(TALK, SPACE, Hold.End.RELEASED, 1));
        holds.press(TALK, SPACE, 2);
        assertEquals(Optional.empty(), holds.press(TALK, SPACE, 3));
        assertEquals(Optional.empty(), holds.release(TALK, T, Hold.End.RELEASED, 4));
        assertTrue(holds.current(TALK).down());
        assertEquals(1, holds.current(TALK).starts());
    }

    /** Holds are kept apart by address. */
    @Test
    void addressesAreApart() {
        Holds holds = new Holds();
        holds.press(TALK, SPACE, 0);
        holds.press("peek", SPACE, 0);
        holds.release(TALK, SPACE, Hold.End.RELEASED, 10);

        assertFalse(holds.current(TALK).down());
        assertTrue(holds.current("peek").down());
        assertEquals(Hold.idle("other"), holds.current("other"));
    }

    /** nanoTime may be negative: whether a hold is open is a flag, never a sentinel time. */
    @Test
    void negativeTimesAreTimes() {
        Holds holds = new Holds();
        Hold open = holds.press(TALK, SPACE, -500).orElseThrow();
        assertTrue(open.down());
        assertEquals(300, holds.release(TALK, SPACE, Hold.End.RELEASED, -200).orElseThrow().heldNanos());
    }

    /** A synthetic release stamped before its press adds nothing, rather than taking time away. */
    @Test
    void aReleaseStampedBeforeItsPressAddsNothing() {
        Holds holds = new Holds();
        holds.press(TALK, SPACE, 1_000);
        holds.release(TALK, SPACE, Hold.End.RELEASED, 1_200);
        holds.press(TALK, SPACE, 5_000);
        assertEquals(200, holds.release(TALK, SPACE, Hold.End.RELEASED, 0).orElseThrow().heldNanos());
    }
}
