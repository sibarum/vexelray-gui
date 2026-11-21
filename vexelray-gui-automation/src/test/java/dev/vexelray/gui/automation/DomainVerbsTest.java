package dev.vexelray.gui.automation;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@code ledger} and {@code threads} (flight-recorder.md §5): their forms, and what they say when they cannot answer. */
class DomainVerbsTest {

    @Test
    void theirArgumentsAreCheckedBeforeAnythingIsRead() {
        assertTrue(DomainVerbs.answer("threads", "soon").startsWith("err threads takes a duration in ms"));
        assertTrue(DomainVerbs.answer("threads", "0").startsWith("err threads takes 1 to 60000 ms")
                || DomainVerbs.answer("threads", "0").startsWith("err threads needs cycle counters"));
        assertTrue(DomainVerbs.answer("ledger", "x").startsWith("err ledger takes a count"));
    }

    @Test
    void threadsListsThisThreadByItsJavaNameOrSaysWhyItCannot() throws InterruptedException {
        // On a thread of its own: the primordial main thread has no Windows description.
        String[] answered = new String[1];
        Thread t = new Thread(() -> answered[0] = DomainVerbs.answer("threads", "50"), "threads-verb-test");
        t.start();
        t.join();
        String reply = answered[0];
        if (reply.startsWith("err")) {
            assertTrue(reply.startsWith("err threads needs cycle counters: "), reply);
            return;
        }
        assertTrue(reply.startsWith("ok ms="), reply);
        assertTrue(reply.contains("RUNNABLE       threads-verb-test") || reply.contains("threads-verb-test"), reply);
        assertTrue(reply.contains("unknown lane"), reply);
    }

    @Test
    void theLedgerAnswersOnlyWhileTheProbeIsOn() {
        String reply = DomainVerbs.answer("ledger", "");
        assertTrue(sibarum.probe.Probe.ON ? reply.startsWith("ok kinds=") : reply.startsWith("err the ledger is off"),
                reply);
    }
}
