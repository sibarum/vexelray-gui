package dev.vexelray.gui.core;

import dev.vexelray.gui.core.layout.LayoutEnums.Axis;
import dev.vexelray.gui.core.model.RetainedNode;
import dev.vexelray.gui.core.spi.Seams;
import org.junit.jupiter.api.Test;
import sibarum.atchung.Atchung;
import sibarum.atchung.Subscription;
import sibarum.atchung.Topic;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A closed window is never the cause of a crash. Its tree lives on and draws no frames, so whatever waited for one would
 * pile up: an event is not heard by a closed window at all, and what is sent to one of its own widgets, or is the latest
 * of some state, is taken in without a frame ({@code Seams.stepClosed}).
 *
 * <p>An overflow halts the JVM (atchung's {@code Fatal}), so the failure here is the test run dying, not an assertion.
 */
class ClosedWindowTest {

    /** Something that happened, for whoever is there. */
    record Happened(int n) {
        static final Topic<Happened> TOPIC = Topic.edge(Happened.class);
    }

    /** What something is now. */
    record Level(String of, int now) {
        static final Topic<Level> TOPIC = Topic.state(Level.class, Level::of);
    }

    /** A command to one widget. */
    record Fill(String address, int n) implements Addressed {
        static final Topic<Fill> TOPIC = Addressed.edge(Fill.class);
    }

    private static float noText(RetainedNode n, Axis axis, float px) {
        return 0f;
    }

    private static void frame(Gui gui) {
        Seams.of(gui).frame(400f, 300f, ClosedWindowTest::noText);
    }

    @Test
    void aClosedWindowHearsNoEventHoweverMany() {
        Atchung bus = Atchung.create();
        try (Gui gui = new Gui(bus, "tool")) {
            List<Integer> heard = new ArrayList<>();
            gui.mailbox(Happened.TOPIC, h -> heard.add(h.n()), 4);
            Seams.of(gui).open(false);

            for (int i = 0; i < 100_000; i++) {
                bus.publish(Happened.TOPIC, new Happened(i));   // in one burst: no step between them
            }
            Seams.of(gui).open(true);
            frame(gui);
            assertEquals(List.of(), heard, "what happened while it was closed is not news when it opens");

            bus.publish(Happened.TOPIC, new Happened(7));
            frame(gui);
            assertEquals(List.of(7), heard, "and open, it hears again");
        }
    }

    /** Waiting when the window closed is as late as sent after: it is not heard when the window next opens. */
    @Test
    void anEventStillWaitingWhenTheWindowClosesIsNotHeard() {
        Atchung bus = Atchung.create();
        try (Gui gui = new Gui(bus, "tool")) {
            List<Integer> heard = new ArrayList<>();
            gui.mailbox(Happened.TOPIC, h -> heard.add(h.n()), 4);
            bus.publish(Happened.TOPIC, new Happened(1));
            Seams.of(gui).open(false);
            Seams.of(gui).stepClosed();
            Seams.of(gui).open(true);
            frame(gui);
            assertEquals(List.of(), heard);
        }
    }

    @Test
    void whatIsSentToItsOwnWidgetsArrivesWithoutAFrame() {
        Atchung bus = Atchung.create();
        try (Gui gui = new Gui(bus, "tool")) {
            List<Integer> filled = new ArrayList<>();
            gui.mailbox(Fill.TOPIC, gui.address("field"), f -> filled.add(f.n()));
            Seams.of(gui).open(false);

            for (int round = 0; round < 50; round++) {
                for (int i = 0; i < 1000; i++) {
                    bus.publish(Fill.TOPIC, new Fill(gui.address("field"), i));
                }
                Seams.of(gui).stepClosed();
            }
            assertEquals(50_000, filled.size(), "every one, in order, and none waiting for the window to open");
        }
    }

    @Test
    void aStateIsWhatItLastWas() {
        Atchung bus = Atchung.create();
        try (Gui gui = new Gui(bus, "tool")) {
            List<Integer> now = new ArrayList<>();
            gui.mailbox(Level.TOPIC, l -> now.add(l.now()), 1);
            Seams.of(gui).open(false);
            for (int i = 0; i < 1000; i++) {
                bus.publish(Level.TOPIC, new Level("volume", i));
            }
            Seams.of(gui).stepClosed();
            assertEquals(List.of(999), now);
        }
    }

    /** The tree is edited while it is closed, and the edits are applied rather than kept: rows in, rows out. */
    @Test
    void editsToAClosedTreeAreApplied() {
        try (Gui gui = new Gui(Atchung.create(), "tool")) {
            Node list = gui.column();
            gui.root().children(list);
            Seams.of(gui).open(false);
            for (int round = 0; round < 200; round++) {
                List<Node> rows = new ArrayList<>();
                for (int i = 0; i < 400; i++) {
                    rows.add(gui.box());
                }
                list.arrange(rows);
                Seams.of(gui).stepClosed();
            }
            Seams.of(gui).open(true);
            assertEquals(400, Seams.of(gui).frame(400f, 300f, ClosedWindowTest::noText).children.getFirst().children.size());
        }
    }

    /** The loop is parked: a message for a closed window has to say there is something to take in, each time. */
    @Test
    void eachMessageAsksForAStep() {
        Atchung bus = Atchung.create();
        try (Gui gui = new Gui(bus, "tool")) {
            gui.mailbox(Fill.TOPIC, gui.address("field"), f -> { });
            Seams.of(gui).stepClosed();
            AtomicInteger asked = new AtomicInteger();
            Seams.of(gui).onWork(asked::incrementAndGet);
            asked.set(0);
            for (int i = 0; i < 3; i++) {
                bus.publish(Fill.TOPIC, new Fill(gui.address("field"), i));
                assertEquals(i + 1, asked.get());
                Seams.of(gui).stepClosed();
            }
        }
    }

    /** A mailbox its owner paused stays paused through a close and an open, and one made while closed waits for the open. */
    @Test
    void openingDoesNotUndoAPause() {
        Atchung bus = Atchung.create();
        try (Gui gui = new Gui(bus, "tool")) {
            List<String> heard = new ArrayList<>();
            Subscription paused = gui.mailbox(Happened.TOPIC, h -> heard.add("paused"), 4);
            paused.pause();
            Seams.of(gui).open(false);
            Subscription late = gui.mailbox(Happened.TOPIC, h -> heard.add("late"), 4);
            assertFalse(late.isPaused(), "nobody paused it");
            bus.publish(Happened.TOPIC, new Happened(1));
            Seams.of(gui).open(true);
            assertTrue(paused.isPaused());
            bus.publish(Happened.TOPIC, new Happened(2));
            frame(gui);
            assertEquals(List.of("late"), heard);
        }
    }

    /** A tree that is done with leaves nothing on the bus it shared: it would be handed messages for ever. */
    @Test
    void aTreeThatIsDoneWithIsOffTheBus() {
        Atchung bus = Atchung.create();
        Gui gui = new Gui(bus, "tool");
        Subscription plain = gui.mailbox(Happened.TOPIC, h -> { }, 4);
        gui.mailbox(Fill.TOPIC, gui.address("field"), f -> { });
        AtomicInteger asked = new AtomicInteger();
        Seams.of(gui).onWork(asked::incrementAndGet);
        gui.close();
        asked.set(0);
        bus.publish(Happened.TOPIC, new Happened(1));
        bus.publish(Fill.TOPIC, new Fill("tool.field", 1));
        assertFalse(plain.isActive());
        assertEquals(0, asked.get(), "nothing reached it");
    }
}
