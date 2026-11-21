package dev.vexelray.gui.automation.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A {@code pending} reply (vexelray-gui docs/plans/check-in.md, step 4): the person holds the hand of a background run.
 * It is asked again until ottermate's own {@code --timeout}, and then the run stops with status 5, which says "wait
 * longer" where 1 would say "failed". A stale refusal after the hand comes back is an {@code err}, and stops a script.
 */
class PendingTest {

    private final ByteArrayOutputStream out = new ByteArrayOutputStream();
    private final ByteArrayOutputStream err = new ByteArrayOutputStream();

    private int ottermate(String... args) {
        return Ottermate.run(args, new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
    }

    @Test
    @Timeout(20)
    void aPendingReplyIsAskedAgainUntilTheHandComesBack() throws Exception {
        AtomicInteger asked = new AtomicInteger();
        try (FakeApplication app = FakeApplication.answering(c -> asked.incrementAndGet() < 3
                ? "pending the person holds the hand (since +4.0s)" : "ok v52 hand back after 9.0s (v14 -> v52)")) {
            assertEquals(Session.OK, ottermate("--port", String.valueOf(app.port()), "settle"));
            assertEquals("ok v52 hand back after 9.0s (v14 -> v52)", out.toString(StandardCharsets.UTF_8).strip());
            assertEquals(3, asked.get());
        }
    }

    @Test
    @Timeout(20)
    void stillPendingAtTheTimeoutIsStatusFive() throws Exception {
        try (FakeApplication app = FakeApplication.answering(c -> "pending the person holds the hand (since +4.0s)")) {
            assertEquals(Session.PERSON, ottermate("--timeout", "1", "--port", String.valueOf(app.port()), "click 1,1"));
            assertTrue(err.toString(StandardCharsets.UTF_8).contains("run it again to keep waiting"),
                    err.toString(StandardCharsets.UTF_8));
        }
    }

    @Test
    @Timeout(20)
    void aStaleRefusalStopsAScript() throws Exception {
        java.nio.file.Path script = java.nio.file.Files.createTempFile("ladder", ".txt");
        java.nio.file.Files.writeString(script, "click 1,1\nclick 2,2\n");
        try (FakeApplication app = FakeApplication.answering(c -> c.equals("click 1,1")
                ? "err stale: the person had the hand (v14 -> v52); read before acting" : "ok " + c)) {
            assertEquals(Session.FAILED, ottermate("--port", String.valueOf(app.port()), "--script", script.toString()));
            assertTrue(!out.toString(StandardCharsets.UTF_8).contains("ok click 2,2"), "the next rung did not run");
        } finally {
            java.nio.file.Files.deleteIfExists(script);
        }
    }
}
