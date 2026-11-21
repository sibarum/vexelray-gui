package dev.vexelray.gui.core.model;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import sibarum.atchung.Atchung;
import sibarum.atchung.Pump;
import sibarum.atchung.Topic;
import sibarum.probe.Cause;
import sibarum.probe.Lane;
import sibarum.probe.LiveSink;
import sibarum.probe.Probe;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Export step 2's check (docs/plans/export.md, M2): a write posted from a handler two mailboxes downstream of a timer
 * carries the timer's cause on its mutation row, with nothing in the handlers, the bus or the reconciler passing it
 * by hand. Deterministic: the timer's tick is a cause begun on a timer source, and the two mailboxes are drained by
 * the test, in order, outside that cause. Runs in the mutation-lane execution, started tracing.
 */
class CausedWriteTest {

    private static final long ROOT = 1L;
    private static final long CHILD = 2L;

    private final List<Long> causes = new ArrayList<>();
    private final LiveSink sink = new LiveSink() {
        @Override
        public void row(long seq, long mono, long wall, String thread, Lane lane, String kind, String detail) {
        }

        @Override
        public void row(long seq, long mono, long wall, String thread, Lane lane, String kind, String detail,
                        long cause) {
            if (lane == Lane.LAYOUT && kind.startsWith("mutation ")) {
                synchronized (causes) {
                    causes.add(cause);
                }
            }
        }
    };

    @AfterEach
    void detach() {
        Probe.detach(sink);
    }

    @Test
    void aWriteTwoMailboxesFromATimerCarriesTheTimersCause() {
        assertTrue(Probe.tracing(Lane.LAYOUT), "this test runs in the mutation-lane execution, with the probe tracing");
        Reconciler r = new Reconciler(ROOT);
        r.apply(new Mutation.Create(ROOT, Map.of()));
        r.apply(new Mutation.Create(CHILD, Map.of()));
        r.apply(new Mutation.Insert(ROOT, CHILD, Mutation.Insert.END));

        Atchung bus = Atchung.create();
        Topic<Integer> ticked = Topic.of("test.ticked", Integer.class);
        Topic<String> shown = Topic.of("test.shown", String.class);
        Pump first = bus.pump();
        Pump second = bus.pump();
        first.subscribe(ticked, n -> bus.publish(shown, "tick " + n), 16);
        second.subscribe(shown, text -> r.apply(new Mutation.SetText(CHILD, text)), 16);

        long[] tick = {Cause.NONE};
        Cause.Source timer = Cause.source("test.timer", Cause.Kind.TIMER);
        Cause.begin(timer, () -> {
            tick[0] = Cause.current();
            bus.publish(ticked, 1);
        });
        assertNotEquals(Cause.NONE, tick[0]);
        assertEquals(Cause.Kind.TIMER, Cause.kindOf(tick[0]));

        Probe.attach(sink);
        assertEquals(Cause.NONE, Cause.current(), "the drains run outside the tick's cause");
        assertEquals(1, first.drain());
        assertEquals(1, second.drain());

        synchronized (causes) {
            assertEquals(List.of(tick[0]), causes,
                    "the write's row carries the tick's cause " + Cause.format(tick[0]));
        }
    }
}
