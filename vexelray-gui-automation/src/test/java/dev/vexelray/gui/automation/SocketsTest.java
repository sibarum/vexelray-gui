package dev.vexelray.gui.automation;

import dev.vexelray.runtime.automation.AutomationServer;
import dev.vexelray.runtime.automation.Capability;
import dev.vexelray.runtime.automation.Commands;
import dev.vexelray.runtime.automation.Sockets;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Control and diagnostics switched on and off while the process runs: one socket when they share a port, two when
 * they do not, each refusing the other's verbs with where they are, and one discovery file that follows.
 */
class SocketsTest {

    /** {@code recorder} is diagnostics; {@code click} drives; everything answers with its own line. */
    private static final Commands VERBS = new Commands() {
        @Override
        public String command(String line) {
            return "ok " + line;
        }

        @Override
        public boolean drives(String line) {
            return line.startsWith("click");
        }

        @Override
        public Capability needs(String line) {
            return line.startsWith("recorder") ? Capability.DIAGNOSTICS : Capability.CONTROL;
        }
    };

    private static Sockets sockets() {
        return new Sockets(VERBS, "sockets-test", "Sockets Test", null);
    }

    @Test
    void theRealVerbsSplitWhereTheRecorderAndTheLogAre() {
        Windows windows = new Windows(List::of);
        for (String line : List.of("recorder", "rows 5", "gaps", "frames worst 3", "why 12", "stream all for 10",
                "log debug", "mark tried it", "bus", "heap")) {
            assertEquals(Capability.DIAGNOSTICS, windows.needs(line), line);
        }
        for (String line : List.of("tree", "find Save", "click save", "type x", "shot a.png", "settle",
                "await ready yes", "windows", "window 2", "size", "zoom 1.5", "where")) {
            assertEquals(Capability.CONTROL, windows.needs(line), line);
        }
    }

    private static void awaitState(Sockets sockets, Capability c, Sockets.State want) throws InterruptedException {
        long until = System.nanoTime() + 5_000_000_000L;
        while (sockets.state(c) != want && System.nanoTime() < until) {
            Thread.sleep(5);
        }
        assertEquals(want, sockets.state(c));
    }

    private static String ask(int port, String line) throws IOException {
        try (Socket s = new Socket(InetAddress.getLoopbackAddress(), port)) {
            s.setSoTimeout(5_000);
            BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
            PrintWriter out = new PrintWriter(new OutputStreamWriter(s.getOutputStream(), StandardCharsets.UTF_8));
            out.println(line);
            out.flush();
            StringBuilder reply = new StringBuilder();
            for (String l; (l = in.readLine()) != null && !l.equals("."); ) {
                reply.append(reply.isEmpty() ? "" : "\n").append(l);
            }
            return reply.toString();
        }
    }

    private static Map<String, String> read(Path file) throws IOException {
        Map<String, String> facts = new HashMap<>();
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            int eq = line.indexOf('=');
            facts.put(line.substring(0, eq), line.substring(eq + 1));
        }
        return facts;
    }
}
