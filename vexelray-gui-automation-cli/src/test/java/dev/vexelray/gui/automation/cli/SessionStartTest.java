package dev.vexelray.gui.automation.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code ottermate start} and {@code stop}, and the session file between them (vexelray-gui docs/plans/otter.md §3.6):
 * start once, then each command a separate call against the live application, and a session whose application has
 * gone is said to have ended rather than quietly replaced by whatever listens on the default port.
 */
class SessionStartTest {

    @TempDir
    Path sessions;

    private ByteArrayOutputStream out = new ByteArrayOutputStream();
    private ByteArrayOutputStream err = new ByteArrayOutputStream();

    @Test
    @Timeout(90)
    void startLeavesItRunningLaterCallsAttachAndStopTakesItDown() throws Exception {
        List<String> args = new ArrayList<>(List.of("start", "--launch"));
        args.addAll(child());
        assertEquals(Session.OK, ottermate(args), stderr());
        assertTrue(stdout().startsWith("ok session on localhost:"), stdout());
        SessionFile session = SessionFile.read(sessions).orElseThrow();
        assertTrue(session.alive(), "the application outlives the start call");
        assertTrue(Files.readString(session.log()).contains("automation: localhost:" + session.port()),
                "its output goes to the session log, since nobody reads its pipe");

        assertEquals(Session.OK, ottermate(List.of("tree")), stderr());
        assertEquals("ok tree", stdout().strip(), "the reply came from the session's application");
        assertTrue(stderr().contains("driving the session"), stderr());

        assertEquals(Session.USAGE, ottermate(args), "a second start while one runs is refused");

        assertEquals(Session.OK, ottermate(List.of("stop")), stderr());
        assertTrue(stdout().startsWith("ok stopped the session"), stdout());
        assertFalse(Files.exists(session.file()), "stop removes the file");
        ProcessHandle.of(session.pid()).ifPresent(p -> assertFalse(p.isAlive(), "stop takes it down"));
    }

    @Test
    @Timeout(60)
    void aSessionWhoseApplicationHasGoneIsSaidToHaveEndedAndNotFallenThrough() throws Exception {
        Process gone = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-version").redirectErrorStream(true).start();
        gone.getInputStream().readAllBytes();
        gone.waitFor();
        new SessionFile(sessions.resolve("session"), 1, gone.pid(), -1, "java -version",
                sessions.resolve("session.log")).write();

        assertEquals(Session.UNREACHABLE, ottermate(List.of("tree")));
        assertTrue(stderr().contains("has ended"), stderr());
        assertFalse(Files.exists(sessions.resolve("session")), "the stale file is removed");
        assertEquals("", stdout(), "nothing was sent anywhere");
    }

    @Test
    void startNeedsSomethingToLaunchAndStopNeedsASession() {
        assertEquals(Session.USAGE, ottermate(List.of("start")));
        assertEquals(Session.UNREACHABLE, ottermate(List.of("stop")));
        assertTrue(stderr().contains("no session to stop"), stderr());
    }

    private static List<String> child() {
        return List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("java.class.path"), LaunchedApplication.class.getName());
    }

    private int ottermate(List<String> args) {
        out = new ByteArrayOutputStream();
        err = new ByteArrayOutputStream();
        return Ottermate.run(args.toArray(String[]::new), new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8), sessions);
    }

    private String stdout() {
        return out.toString(StandardCharsets.UTF_8);
    }

    private String stderr() {
        return err.toString(StandardCharsets.UTF_8);
    }
}
