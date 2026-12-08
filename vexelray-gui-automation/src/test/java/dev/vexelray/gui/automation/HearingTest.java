package dev.vexelray.gui.automation;

import dev.vexelray.runtime.automation.AutomationServer;
import dev.vexelray.runtime.automation.Capability;
import dev.vexelray.runtime.automation.Hearing;
import dev.vexelray.runtime.automation.Timeline;
import org.junit.jupiter.api.Test;
import sibarum.atchung.Atchung;
import sibarum.atchung.Topic;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code hear}, {@code heard}, {@code await heard} and {@code unhear}: only a topic the graph declares can be named, a
 * recorder holds {@link Hearing#CAPACITY} and says what it dropped, a key narrows an addressed topic, a wait answers
 * with the message it waited for, and every subscription goes when hearing stops.
 */
class HearingTest {

    record Saved(String path) {
    }

    record Status(String window, String text) {
    }

    /** Two topics whose simple names collide, so a short name can pick out more than one. */
    record Opened(String path) {
    }

    static final class Other {
        record Opened(String path) {
        }
    }

    record Hidden(int n) {
    }

    static final Topic<Saved> SAVED = Topic.edge(Saved.class);
    static final Topic<Status> STATUS = Topic.edge(Status.class, Status::window);
    static final Topic<Opened> OPENED = Topic.edge(Opened.class);
    static final Topic<Other.Opened> OTHER_OPENED = Topic.edge(Other.Opened.class);

    static final String GRAPH = String.join("\n",
            "# vexelray bus graph 2",
            "part component dev.example.Worker lane=worker",
            "hears dev.example.Worker#onSaved topic=" + SAVED.name() + " by=mailbox capacity=64",
            "topic " + SAVED.name() + " kind=edge",
            "topic " + STATUS.name() + " kind=edge keyed",
            "topic " + OPENED.name() + " kind=edge",
            "topic " + OTHER_OPENED.name() + " kind=edge",
            "topic " + Hidden.class.getCanonicalName() + " kind=?") + "\n";

    private final Atchung bus = Atchung.create();

    private Hearing hearing() {
        return new Hearing(bus, GRAPH, List.of(SAVED, STATUS, OPENED, OTHER_OPENED));
    }

    @Test
    void nothingDeclaredMeansEveryVerbSaysSo() {
        Windows windows = new Windows(List::of);
        assertTrue(windows.command("hear Saved").startsWith("err hear: this program declares no topics to hear"));
        assertTrue(windows.command("await heard Saved").startsWith("err await: this program declares no topics"));
        assertTrue(domainLine(windows).contains(" bus.hear=no "), domainLine(windows));
    }

    @Test
    void theVerbsAreRemoteControlsReadsAndNeedNoWindow() {
        Windows windows = new Windows(List::of, Timeline.NONE, null, hearing());
        for (String line : List.of("hear", "hear Saved", "heard Saved", "await heard Saved", "unhear Saved")) {
            assertEquals(Capability.CONTROL, windows.needs(line), line);
            assertFalse(windows.drives(line), line);
        }
        assertTrue(domainLine(windows).contains(" bus.hear=yes "), domainLine(windows));
        assertTrue(windows.command("hear Saved").startsWith("ok hearing "), "answered with no window open");
        bus.publish(SAVED, new Saved("a.txt"));
        assertEquals("ok Saved[path=a.txt]", windows.session().command("await heard Saved a.txt"),
                "what one connection hears, another reads: the bus is the program's");
    }

    private static String domainLine(Windows windows) {
        return windows.describe().stream().filter(l -> l.startsWith("domain ")).findFirst().orElseThrow();
    }

    private static List<String> ask(BufferedReader in, PrintWriter out, String line) throws Exception {
        out.println(line);
        out.flush();
        List<String> reply = new ArrayList<>();
        for (String l; (l = in.readLine()) != null && !l.equals("."); ) {
            reply.add(l);
        }
        return reply;
    }
}
