package dev.vexelray.gui.automation;

import dev.vexelray.runtime.automation.Capability;
import dev.vexelray.runtime.automation.Schema;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code help <verb>} and {@code help --schema} (flight-recorder.md §5, *Describing itself*) over the window verbs, read
 * from the help lines they hand vexelray-runtime-automation's schema ({@link Verbs}).
 */
class SchemaTest {

    @Test
    void everyVerbHelpListsIsInTheSchemaWithWhatItDoesAndNeeds() {
        Map<String, Schema.Verb> verbs = Schema.verbs(new Windows(List::of));
        for (String verb : List.of("tree", "click", "key", "settle", "shot", "size", "log", "mark", "windows",
                "window", "bus", "replay", "hear", "heard", "await", "recorder", "rows", "gaps", "frames", "why",
                "diagnose", "stream", "meter", "wake", "focus", "ledger", "threads", "hand", "hello", "help")) {
            assertTrue(verbs.containsKey(verb), verb + " is missing from " + verbs.keySet());
        }
        assertTrue(verbs.get("click").acts());
        assertEquals(Capability.CONTROL, verbs.get("click").needs());
        assertTrue(!verbs.get("meter").acts());
        assertEquals(Capability.DIAGNOSTICS, verbs.get("meter").needs());
        assertTrue(verbs.get("focus").acts());
        assertEquals(Capability.CONTROL, verbs.get("focus").needs());
        assertEquals(2, verbs.get("meter").forms().size(), verbs.get("meter").forms().toString());
        assertTrue(verbs.get("meter").fields().contains("gap_median_us"));
    }

    @Test
    void theSchemaIsOneJsonObjectPerVerb() {
        String reply = Schema.answer("--schema", new Windows(List::of));
        String[] lines = reply.split("\n");
        assertTrue(lines[0].startsWith("ok verbs=" + (lines.length - 1) + " format=jsonl"), lines[0]);
        for (int i = 1; i < lines.length; i++) {
            assertTrue(lines[i].startsWith("{\"verb\":\"") && lines[i].endsWith("\"}"), lines[i]);
            assertTrue(lines[i].contains("\"does\":\"") && lines[i].contains("\"needs\":\""), lines[i]);
        }
    }

    @Test
    void oneVerbIsDescribedInFull() {
        String reply = Schema.answer("wake", new Windows(List::of));
        assertTrue(reply.startsWith("ok verb=wake does=reads needs=diagnostics reply=n,watch_ms,earned"), reply);
        assertTrue(reply.contains("\nform    wake [n]"), reply);
        assertTrue(Schema.answer("nonsense", new Windows(List::of)).startsWith("err no verb 'nonsense'"));
    }
}
