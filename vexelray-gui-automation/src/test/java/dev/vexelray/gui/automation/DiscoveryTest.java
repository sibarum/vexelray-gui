package dev.vexelray.gui.automation;

import dev.vexelray.runtime.automation.AutomationServer;
import dev.vexelray.runtime.automation.Discovery;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The discovery file (docs/plans/discovery.md): what it says, that its lock is held while it exists, that it goes
 * when the server does, and {@code hello}.
 */
class DiscoveryTest {

    private static Map<String, String> read(Path file) throws Exception {
        Map<String, String> facts = new LinkedHashMap<>();
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            int eq = line.indexOf('=');
            facts.put(line.substring(0, eq), line.substring(eq + 1));
        }
        return facts;
    }

    @Test
    void anUnbuiltDomainSaysWhatItWaitsForInTheSameWordsHelloUses() {
        assertEquals("err not available yet: bus needs the atchung topic registry and tap", Domains.answer("bus"));
        assertTrue(Domains.line().contains(" bus=missing(the atchung topic registry and tap)"), Domains.line());
        for (String verb : Domains.MISSING.keySet()) {
            assertFalse(Automation.driving(verb, ""), verb + " reads");
        }
    }
}
