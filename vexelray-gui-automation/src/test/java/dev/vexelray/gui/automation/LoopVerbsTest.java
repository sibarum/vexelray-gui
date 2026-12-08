package dev.vexelray.gui.automation;

import dev.vexelray.gui.core.app.LoopCounters;
import dev.vexelray.gui.core.app.LoopCounters.Park;
import dev.vexelray.runtime.automation.Capability;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code meter}, {@code wake} and {@code focus loop} (docs/plans/meter.md §2) over counters a test moves by hand: each
 * reading is a difference against the window's start, the forms refuse what they should, and a connection's focus
 * override lapses when it ends.
 */
class LoopVerbsTest {

    /** A loop that does what a test tells it, and answers a wake with one pass and a park. */
    static final class FakeLoop implements LoopCounters {
        final AtomicLong frame = new AtomicLong(1);
        final AtomicLong drawn = new AtomicLong();
        final AtomicLong presented = new AtomicLong();
        final long[] parks = new long[Park.values().length];
        volatile long parksFocused;
        volatile long wakes;
        volatile boolean parked = true;
        volatile Focus override = Focus.OS;
        final List<Long> starts = new java.util.concurrent.CopyOnWriteArrayList<>();

        synchronized void park(Park kind, boolean focused) {
            parks[kind.ordinal()]++;
            if (focused) {
                parksFocused++;
            }
        }

        synchronized void present(long startNanos) {
            starts.add(startNanos);
            presented.incrementAndGet();
            drawn.incrementAndGet();
        }

        @Override public long frame() { return frame.get(); }
        @Override public long drawn() { return drawn.get(); }
        @Override public long presented() { return presented.get(); }
        @Override public long presentedStart(long n) { return n >= 1 && n <= starts.size() ? starts.get((int) n - 1) : -1; }
        @Override public synchronized long parks(Park kind) { return parks[kind.ordinal()]; }
        @Override public long parksFocused() { return parksFocused; }
        @Override public boolean parked() { return parked; }
        @Override public long wakes() { return wakes; }
        @Override public long wakesCoalesced() { return 0; }
        @Override public boolean focused() { return override == Focus.ON; }
        @Override public Focus focusOverride() { return override; }
        @Override public void focusOverride(Focus focus) { override = focus; }

        @Override
        public void postWake() {
            wakes++;
            parked = false;
            Thread t = new Thread(() -> {
                try {
                    Thread.sleep(2);
                } catch (InterruptedException e) {
                    return;
                }
                frame.incrementAndGet();
                park(Park.FOREVER, false);
                parked = true;
            });
            t.setDaemon(true);
            t.start();
        }
    }

    @Test
    void meterReadsTheDifferenceSinceItOpened() {
        FakeLoop loop = new FakeLoop();
        loop.park(Park.FOREVER, false);
        LoopVerbs verbs = new LoopVerbs(loop);
        assertTrue(verbs.answer("meter", "start").startsWith("ok meter=open focus=off"));
        assertTrue(verbs.answer("meter", "start").startsWith("err a meter is already open"));
        loop.frame.addAndGet(5);
        loop.present(1_000_000L);
        loop.present(17_000_000L);
        loop.present(34_000_000L);
        loop.park(Park.CEILING, true);
        loop.park(Park.CEILING, false);
        String read = verbs.answer("meter", "read");
        assertTrue(read.contains(" meter=open "), read);
        assertTrue(read.contains(" iterations=5 drawn=3 presented=3 "), read);
        assertTrue(read.contains(" gaps=2 gap_median_us=16000 "), read);
        assertTrue(read.contains(" focus=mixed "), read);
        assertTrue(read.contains(" parks=ceiling:2"), read);
        assertTrue(read.contains(" probe="), read);
        String stop = verbs.answer("meter", "stop");
        assertTrue(stop.contains(" meter=closed "), stop);
        assertTrue(verbs.answer("meter", "stop").startsWith("err no meter is open"));
        assertTrue(verbs.answer("meter", "0").startsWith("err meter takes 1 to"));
        assertTrue(verbs.answer("meter", "soon").startsWith("err meter takes start"));
        String timed = verbs.answer("meter", "30");
        assertTrue(timed.startsWith("ok ms=") && timed.contains(" iterations=0 "), timed);
    }

    @Test
    void aBareWakeWhileParkedEarnsOnePass() {
        FakeLoop loop = new FakeLoop();
        String reply = new LoopVerbs(loop).answer("wake", "3");
        assertTrue(reply.startsWith("ok n=3 watch_ms=100 earned=1,1,1 drawn=0,0,0 latency_median_us="), reply);
        assertEquals(3, loop.wakes);
    }

    @Test
    void aLoopThatNeverParksRefusesTheTrialAndSaysWhy() {
        FakeLoop loop = new FakeLoop();
        loop.parked = false;
        String reply = new LoopVerbs(loop).answer("wake", "1");
        assertTrue(reply.startsWith("err the loop did not park within 1000ms"), reply);
        assertTrue(new LoopVerbs(loop).answer("wake", "101").startsWith("err wake takes a count"));
    }

    @Test
    void aFocusOverrideIsSimulatedAndLapsesWithItsConnection() {
        FakeLoop loop = new FakeLoop();
        LoopVerbs verbs = new LoopVerbs(loop);
        assertTrue(verbs.answer("focus", "loop off").startsWith("ok focus=off(simulated)"));
        assertEquals(LoopCounters.Focus.OFF, loop.override);
        assertEquals(" focus=off(simulated)", verbs.focusField());
        assertTrue(verbs.answer("focus", "loop sideways").startsWith("err focus loop takes on, off or os"));
        assertTrue(verbs.answer("focus", "loop").startsWith("ok focus=off(simulated)"));
        new LoopVerbs(loop).ended();
        assertEquals(LoopCounters.Focus.OFF, loop.override, "another connection's end leaves it be");
        verbs.ended();
        assertEquals(LoopCounters.Focus.OS, loop.override, "its own end puts it back");
        assertEquals(Capability.CONTROL, LoopVerbs.needs("focus"));
        assertEquals(Capability.DIAGNOSTICS, LoopVerbs.needs("meter"));
    }

    @Test
    void withNoCountersEveryVerbSaysSo() {
        assertTrue(new LoopVerbs(null).answer("meter", "start").startsWith("err the host handed"));
    }
}
