package dev.vexelray.gui.automation;

import dev.vexelray.gui.recorder.LedgerReading;
import dev.vexelray.gui.recorder.Replies;
import dev.vexelray.gui.recorder.ThreadsReading;
import dev.vexelray.os.ProcessCpu;
import sibarum.probe.Probe;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The domain verbs whose upstream hooks have landed (flight-recorder.md §5, *Snapshots, one verb per domain*):
 * {@code ledger}, over atchung-probe's {@code Probe.ledger}, and {@code threads}, over vexelray-os's
 * {@link ProcessCpu}. The rest are still {@link Domains}' to answer. Both read, so they are diagnostics, and neither
 * needs a window.
 */
final class DomainVerbs {

    static final String HELP = String.join("\n",
            "ledger [n]               the probe's open resources by kind (opened, closed, live) and the n (10) oldest",
            "threads [ms]             every native thread: cycles over ms (1000, at most 60000), the JVM's state, name");

    private DomainVerbs() {
    }

    static boolean owns(String verb) {
        return verb.equals("ledger") || verb.equals("threads");
    }

    static String answer(String verb, String rest) {
        String arg = rest.trim();
        if (!arg.isEmpty() && (!arg.chars().allMatch(Character::isDigit) || arg.length() > 6)) {
            return "err " + verb + " takes " + (verb.equals("ledger") ? "a count" : "a duration in ms");
        }
        try {
            return verb.equals("ledger") ? ledger(arg.isEmpty() ? LedgerReading.DEFAULT_OLDEST : Integer.parseInt(arg))
                    : threads(arg.isEmpty() ? ThreadsReading.DEFAULT_MS : Long.parseLong(arg));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "err interrupted";
        }
    }

    private static String ledger(int n) {
        if (n < 0 || n > 1_000) {
            return "err ledger takes a count, 0 to 1000";
        }
        return Probe.ledger(n)
                .map(s -> Replies.text(new LedgerReading(s, System.nanoTime() - Probe.originNanos(), n)))
                .orElse("err the ledger is off: it is kept only while the probe is on (start with -Dprobe=...)");
    }

    private static String threads(long ms) throws InterruptedException {
        if (ms < 1 || ms > ThreadsReading.MAX_MS) {
            return "err threads takes 1 to " + ThreadsReading.MAX_MS + " ms, not " + ms;
        }
        LoopVerbs.Cpus cpus = LoopVerbs.cpu();
        if (cpus.cpu() == null) {
            return "err threads needs cycle counters: " + cpus.missing();
        }
        ProcessCpu cpu = cpus.cpu();
        Map<Long, Long> before = new HashMap<>();
        cpu.threads().forEach(t -> before.put(t.id(), t.cycles()));
        long process = cpu.processCycles();
        long start = System.nanoTime();
        Thread.sleep(ms);
        List<ProcessCpu.ThreadCycles> after = cpu.threads();
        long spent = cpu.processCycles() - process;
        long took = (System.nanoTime() - start) / 1_000_000L;
        Map<String, String> states = javaStates();
        List<ThreadsReading.Row> rows = new ArrayList<>();
        long owned = 0;
        for (ProcessCpu.ThreadCycles t : after) {
            long c = Math.max(0, t.cycles() - before.getOrDefault(t.id(), 0L));
            owned += c;
            rows.add(new ThreadsReading.Row(t.id(), c, states.getOrDefault(t.name(), "-"), t.name()));
        }
        rows.sort((a, b) -> Long.compare(b.cycles(), a.cycles()));
        return Replies.text(new ThreadsReading(took, spent, cpu.nominalHz(), rows, Math.max(0, spent - owned)));
    }

    /** Each Java thread's state by name, leaving out names two threads share: a name is the only join there is. */
    private static Map<String, String> javaStates() {
        Map<String, String> states = new HashMap<>();
        Map<String, Integer> seen = new HashMap<>();
        for (Thread t : Thread.getAllStackTraces().keySet()) {
            seen.merge(t.getName(), 1, Integer::sum);
            states.put(t.getName(), t.getState().name());
        }
        seen.forEach((name, n) -> {
            if (n > 1) {
                states.remove(name);
            }
        });
        return states;
    }
}
