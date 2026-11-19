package dev.vexelray.gui.widget;

import dev.vexelray.gui.core.Timing;
import dev.vexelray.gui.core.model.RetainedNode;
import dev.vexelray.gui.core.model.SemanticNode;
import dev.vexelray.gui.core.spi.Clock;
import dev.vexelray.gui.core.spi.Seams;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.DoubleConsumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Toasts come and go in the order asked, on the tree's clock and under their own names there, and nothing in the stack
 * moves, goes or arrives while the pointer rests on it.
 */
class ToastsTest {

    /** A tree clock the test steps by hand, keeping the waits it is asked for; motions land at once. */
    private static final class Stepped implements Clock {
        long now = 1_000_000_000L;
        final List<Wait> waits = new ArrayList<>();

        record Wait(String name, long due, Runnable body, boolean[] cancelled) { }

        @Override
        public void run(Timing timing, DoubleConsumer progress, Runnable done) {
            progress.accept(1.0);
            done.run();
        }

        @Override
        public long nanos() {
            return now;
        }

        @Override
        public Runnable after(String name, Duration delay, Runnable body) {
            boolean[] cancelled = {false};
            waits.add(new Wait(name, now + delay.toNanos(), body, cancelled));
            return () -> cancelled[0] = true;
        }

        /** The names of the waits still pending: what a krono clock's whyBusy would give. */
        List<String> pending() {
            List<String> names = new ArrayList<>();
            for (Wait w : waits) {
                if (!w.cancelled[0]) {
                    names.add(w.name);
                }
            }
            return names;
        }

        void advance(Duration by) {
            now += by.toNanos();
            for (Wait w : List.copyOf(waits)) {
                if (!w.cancelled[0] && w.due <= now) {
                    waits.remove(w);
                    w.body.run();
                }
            }
        }
    }

    private static Stepped clock(HeadlessGui h) {
        Stepped c = new Stepped();
        Seams.of(h.gui).clock(c);
        return c;
    }

    private static RetainedNode card(HeadlessGui h, Toasts toasts, int i) {
        return h.retained(toasts.node()).children.get(i);
    }

    private static float cx(RetainedNode n) {
        return n.x + n.w / 2f;
    }

    private static float cy(RetainedNode n) {
        return n.y + n.h / 2f;
    }

    @Test
    void aToastGoesWhenItsTimeIsUpAndTheNextWaitingTakesItsRoom() {
        try (HeadlessGui h = new HeadlessGui()) {
            Stepped clock = clock(h);
            Toasts toasts = new Toasts(h.gui).room(1);
            toasts.show(Toasts.Toast.of("a", "First"));
            toasts.show(Toasts.Toast.of("b", "Second"));
            h.frame();
            assertEquals(List.of("a"), toasts.showing());
            assertEquals(1, toasts.waiting(), "no room: the second waits its turn");

            clock.advance(Duration.ofSeconds(4));
            assertEquals(List.of("a"), toasts.showing(), "not yet");
            clock.advance(Duration.ofSeconds(2));
            h.frame();
            assertEquals(List.of("b"), toasts.showing(), "first asked, first shown, and its time starts now");
            assertEquals(0, toasts.waiting());
            clock.advance(Toasts.TIMEOUT);
            assertEquals(List.of(), toasts.showing());
        }
    }

    @Test
    void aTimedToastWaitsOnTheTreesClockUnderItsOwnName() {
        try (HeadlessGui h = new HeadlessGui()) {
            Stepped clock = clock(h);
            Toasts toasts = new Toasts(h.gui);
            toasts.show(Toasts.Toast.of("saved", "Saved"));
            toasts.show(Toasts.Toast.of("pinned", "Pinned").sticky());
            assertEquals(List.of("toast: saved"), clock.pending(),
                    "the timed one is the clock's, by name; a sticky one is not on the clock at all");
            clock.advance(Toasts.TIMEOUT);
            assertEquals(List.of(), clock.pending(), "bounded: once it has gone, nothing is left waiting");
            assertEquals(List.of("pinned"), toasts.showing(), "and the sticky one stays until it is dismissed");
            toasts.dismiss("pinned");
            assertEquals(List.of(), toasts.showing());
        }
    }

    @Test
    void withNoClockATimedToastStaysUntilItIsDismissed() {
        try (HeadlessGui h = new HeadlessGui()) {
            Toasts toasts = new Toasts(h.gui);
            toasts.show(Toasts.Toast.of("saved", "Saved"));
            h.frames(3);
            assertEquals(List.of("saved"), toasts.showing(), "a notice that vanished at once would never be read");
        }
    }

    @Test
    void theNewestGoesOnTopSoAnArrivalMovesNothingOnShow() {
        try (HeadlessGui h = new HeadlessGui()) {
            clock(h);
            Toasts toasts = new Toasts(h.gui);
            toasts.show(Toasts.Toast.of("a", "First"));
            h.frames(2);
            RetainedNode first = card(h, toasts, 0);
            float x = first.x;
            float y = first.y;

            toasts.show(Toasts.Toast.of("b", "Second"));
            h.frames(2);
            assertEquals(2, h.retained(toasts.node()).children.size());
            RetainedNode stillFirst = h.retained(toasts.node()).children.get(1);
            assertEquals(first.id, stillFirst.id, "the older toast is below the newer");
            assertEquals(x, stillFirst.x, 0.01f, "and has not moved");
            assertEquals(y, stillFirst.y, 0.01f, "and has not moved");
            assertTrue(card(h, toasts, 0).y < y, "the newer one is above it");
        }
    }

    @Test
    void thePointerOverTheStackHoldsItAndLeavingGivesTheTimeBack() {
        try (HeadlessGui h = new HeadlessGui()) {
            Stepped clock = clock(h);
            Toasts toasts = new Toasts(h.gui);
            toasts.show(Toasts.Toast.of("a", "First"));
            h.frames(2);
            RetainedNode a = card(h, toasts, 0);
            float x = a.x;
            float y = a.y;
            clock.advance(Duration.ofSeconds(4));   // one second left

            h.hover(cx(a) - a.w / 4f, cy(a));
            assertTrue(toasts.held(), "resting on the stack holds it");
            assertEquals(List.of(), clock.pending(), "a held toast has no wait on the clock, so settle is not held");
            clock.advance(Duration.ofSeconds(30));
            toasts.show(Toasts.Toast.of("b", "Second"));
            h.frames(2);
            assertEquals(List.of("a"), toasts.showing(), "nothing leaves while the pointer rests there");
            assertEquals(1, toasts.waiting(), "and nothing arrives");
            assertEquals(1, h.retained(toasts.node()).children.size());
            assertEquals(x, card(h, toasts, 0).x, 0.01f);
            assertEquals(y, card(h, toasts, 0).y, 0.01f, "so nothing under the pointer moved");

            h.hover(5f, 5f);
            h.frame();
            assertFalse(toasts.held());
            assertEquals(List.of("a", "b"), toasts.showing(), "the waiting one arrives once the pointer has left");
            clock.advance(Duration.ofSeconds(1));
            assertEquals(List.of("a", "b"), toasts.showing(),
                    "the held one had a second left, and is given no less than the floor back");
            clock.advance(Toasts.RESUME_FLOOR.minusSeconds(1));
            assertEquals(List.of("b"), toasts.showing(), "and then it goes; the newcomer has its own time");
        }
    }

    @Test
    void theActionIsPublishedAndTakesTheToastAway() {
        try (HeadlessGui h = new HeadlessGui()) {
            clock(h);
            List<String> acted = new ArrayList<>();
            Toasts toasts = new Toasts(h.gui).name("notices");
            h.gui.mailbox(Toasts.ACTED, toasts.address(), m -> acted.add(m.key()));
            toasts.show(Toasts.Toast.of("deleted", "Deleted draft.txt").action("Undo"));
            h.frames(2);
            RetainedNode undo = card(h, toasts, 0).children.get(1);
            assertTrue(undo.w > 0f, "the action is laid out");

            h.click(cx(undo), cy(undo));
            h.frame();
            assertEquals(List.of("deleted"), acted);
            assertEquals(List.of(), toasts.showing(), "acted on, it has said what it had to");
        }
    }

    @Test
    void theSameKeySaysItAgainInPlaceAndStartsItsTimeAgain() {
        try (HeadlessGui h = new HeadlessGui()) {
            Stepped clock = clock(h);
            Toasts toasts = new Toasts(h.gui);
            toasts.show(Toasts.Toast.of("saved", "Saved"));
            clock.advance(Duration.ofSeconds(4));
            toasts.show(Toasts.Toast.of("saved", "Saved again"));
            h.frames(2);
            assertEquals(List.of("saved"), toasts.showing(), "one toast, not two saying the same");
            assertEquals("Saved again", card(h, toasts, 0).children.get(0).textString());
            clock.advance(Duration.ofSeconds(2));
            assertEquals(List.of("saved"), toasts.showing(), "its time started again");
        }
    }

    @Test
    void eachToastIsAStatusInTheReadModel() {
        try (HeadlessGui h = new HeadlessGui()) {
            clock(h);
            Toasts toasts = new Toasts(h.gui);
            toasts.show(Toasts.Toast.of("saved", "Saved"));
            h.frames(2);
            SemanticNode stack = h.gui.semanticSnapshot().node(toasts.node().id());
            assertEquals("toasts", stack.role());
            assertTrue(stack.floating());
            SemanticNode one = h.gui.semanticSnapshot().node(stack.children().get(0));
            assertEquals("status", one.role());
            assertEquals("Saved", one.name(), "named by what it says, not by its buttons");
        }
    }
}
